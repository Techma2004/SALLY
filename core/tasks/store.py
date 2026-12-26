from __future__ import annotations

import sqlite3
import uuid
from collections.abc import Iterable, Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timezone
from enum import Enum
from pathlib import Path


class TaskState(str, Enum):
    QUEUED = "queued"
    RUNNING = "running"
    STOPPING = "stopping"
    DONE = "done"
    FAILED = "failed"
    STOPPED = "stopped"
    # SALLY lost sight of the work (for example, she was restarted) and does
    # not know how it ended. Never retried automatically: that could repeat a
    # step such as sending a message.
    UNKNOWN = "unknown"


ACTIVE_STATES = (TaskState.QUEUED, TaskState.RUNNING, TaskState.STOPPING)


@dataclass(frozen=True)
class Task:
    id: str
    user_id: str
    goal: str
    worker: str
    state: TaskState
    result: str | None
    error: str | None
    conversation_id: str | None
    message_id: int | None
    created_at: str
    updated_at: str


@dataclass(frozen=True)
class TaskEvent:
    id: int
    task_id: str
    kind: str  # "state" or "step"
    text: str
    created_at: str


def _now() -> str:
    return datetime.now(timezone.utc).isoformat()


class TaskStore:
    """Tasks and everything that happened to them, in SQLite.

    A task is written here before any work begins and every change is an
    event, so a crash or a closed browser loses nothing.
    """

    def __init__(self, db_path: str | Path) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)

        with self._connect() as connection:
            connection.execute("PRAGMA journal_mode=WAL")
            connection.executescript(
                """
                CREATE TABLE IF NOT EXISTS tasks (
                    id TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL,
                    goal TEXT NOT NULL,
                    worker TEXT NOT NULL,
                    state TEXT NOT NULL,
                    result TEXT,
                    error TEXT,
                    conversation_id TEXT,
                    message_id INTEGER,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS task_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    task_id TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    text TEXT NOT NULL,
                    created_at TEXT NOT NULL,
                    FOREIGN KEY(task_id) REFERENCES tasks(id) ON DELETE CASCADE
                );

                CREATE INDEX IF NOT EXISTS idx_tasks_user_created
                ON tasks(user_id, created_at DESC);

                CREATE INDEX IF NOT EXISTS idx_task_events_task
                ON task_events(task_id, id);
                """
            )

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        connection = sqlite3.connect(self.db_path, timeout=10)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA foreign_keys=ON")
        connection.execute("PRAGMA busy_timeout=5000")

        try:
            yield connection
            connection.commit()
        except BaseException:
            connection.rollback()
            raise
        finally:
            connection.close()

    @staticmethod
    def _task(row: sqlite3.Row) -> Task:
        return Task(**{**dict(row), "state": TaskState(row["state"])})

    @staticmethod
    def _add_event(
        connection: sqlite3.Connection, task_id: str, kind: str, text: str
    ) -> None:
        connection.execute(
            "INSERT INTO task_events (task_id, kind, text, created_at) "
            "VALUES (?, ?, ?, ?)",
            (task_id, kind, text, _now()),
        )

    def create(
        self,
        goal: str,
        *,
        user_id: str,
        worker: str,
        conversation_id: str | None = None,
        message_id: int | None = None,
    ) -> Task:
        now = _now()
        task = Task(
            id=uuid.uuid4().hex,
            user_id=user_id,
            goal=goal,
            worker=worker,
            state=TaskState.QUEUED,
            result=None,
            error=None,
            conversation_id=conversation_id,
            message_id=message_id,
            created_at=now,
            updated_at=now,
        )

        with self._connect() as connection:
            connection.execute(
                "INSERT INTO tasks (id, user_id, goal, worker, state, "
                "conversation_id, message_id, created_at, updated_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (
                    task.id,
                    user_id,
                    goal,
                    worker,
                    task.state.value,
                    conversation_id,
                    message_id,
                    now,
                    now,
                ),
            )
            self._add_event(connection, task.id, "state", task.state.value)

        return task

    def get(self, task_id: str, user_id: str | None = None) -> Task | None:
        with self._connect() as connection:
            row = connection.execute(
                "SELECT * FROM tasks WHERE id = ?", (task_id,)
            ).fetchone()

        if row is None or (user_id is not None and row["user_id"] != user_id):
            return None

        return self._task(row)

    def list(self, user_id: str, limit: int = 50) -> list[Task]:
        with self._connect() as connection:
            rows = connection.execute(
                "SELECT * FROM tasks WHERE user_id = ? "
                "ORDER BY created_at DESC, rowid DESC LIMIT ?",
                (user_id, limit),
            ).fetchall()

        return [self._task(row) for row in rows]

    def in_states(self, states: Iterable[TaskState]) -> list[Task]:
        values = [state.value for state in states]
        marks = ",".join("?" * len(values))

        with self._connect() as connection:
            rows = connection.execute(
                f"SELECT * FROM tasks WHERE state IN ({marks}) ORDER BY created_at, rowid",
                values,
            ).fetchall()

        return [self._task(row) for row in rows]

    def move(
        self,
        task_id: str,
        to: TaskState,
        *,
        only_from: Iterable[TaskState],
        result: str | None = None,
        error: str | None = None,
    ) -> bool:
        """Change state only if the task is still in one of ``only_from``.

        The check and the change are one SQL statement, so "stop" and "done"
        arriving together can't both win.
        """
        allowed = [state.value for state in only_from]
        marks = ",".join("?" * len(allowed))

        with self._connect() as connection:
            changed = connection.execute(
                "UPDATE tasks SET state = ?, result = COALESCE(?, result), "
                "error = COALESCE(?, error), updated_at = ? "
                f"WHERE id = ? AND state IN ({marks})",
                (to.value, result, error, _now(), task_id, *allowed),
            ).rowcount

            if changed:
                self._add_event(connection, task_id, "state", to.value)

        return bool(changed)

    def add_step(self, task_id: str, text: str) -> None:
        with self._connect() as connection:
            self._add_event(connection, task_id, "step", text)
            connection.execute(
                "UPDATE tasks SET updated_at = ? WHERE id = ?", (_now(), task_id)
            )

    def events(self, task_id: str, kind: str | None = None) -> list[TaskEvent]:
        query = "SELECT * FROM task_events WHERE task_id = ?"
        values: list[str] = [task_id]

        if kind is not None:
            query += " AND kind = ?"
            values.append(kind)

        with self._connect() as connection:
            rows = connection.execute(query + " ORDER BY id", values).fetchall()

        return [TaskEvent(**dict(row)) for row in rows]
