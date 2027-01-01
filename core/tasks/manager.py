from __future__ import annotations

from threading import Lock, RLock, Thread
from typing import Protocol

from core.workers.calls import Ask
from core.workers.gate import brief, permission
from core.workers.links import KINDS

from .follow import Follower, key_changed
from .store import ACTIVE_STATES, OPEN_STATES, Task, TaskState, TaskStore, now

MAX_ACTIVE = 25


class TaskLimitError(RuntimeError):
    """Too many unfinished tasks."""


class NotOpenError(RuntimeError):
    """You answered a question that isn't open any more."""


class Connected(Protocol):
    """Where the connected outside workers come from."""

    def get(self, name: str): ...


class TaskManager:
    """Hands saved tasks to Mika and Hermes, and follows them to their end.

    The workers do the work on their own, in their own queue, also while SALLY
    is closed. Each task only gets a daemon thread here, which mostly waits.
    """

    def __init__(self, store: TaskStore, links: Connected | None = None) -> None:
        self.store = store
        self.links: Connected = {} if links is None else links
        self._followers: dict[str, Follower] = {}
        # Held while a job's state and its question change together.
        self._choice = RLock()
        self._lock = Lock()
        # Goes up on every change, so a live view knows when to look again.
        self.version = 0

    def _changed(self) -> None:
        with self._lock:
            self.version += 1

    def touch(self) -> None:
        """Something shown beside the tasks changed, such as their channel."""
        self._changed()

    def label(self, worker: str) -> str:
        return KINDS[worker].label if worker in KINDS else worker.capitalize()

    def ask(self, task: Task) -> Ask | None:
        """What the task asks you now."""
        if task.state is not TaskState.ASKING:
            return None
        return Ask.load(self.store.link(task.id).ask)

    def start(
        self,
        goal: str,
        *,
        user_id: str,
        worker: str,
        conversation_id: str | None = None,
        message_id: int | None = None,
    ) -> Task:
        goal = goal.strip()

        if not goal:
            raise ValueError("A task needs a goal.")

        if worker not in KINDS:
            raise ValueError(f"Unknown worker: {worker}")

        if self.links.get(worker) is None:
            raise ValueError(f"Connect {self.label(worker)} first, under Workers.")

        if len(self.store.in_states((*ACTIVE_STATES, TaskState.ASKING))) >= MAX_ACTIVE:
            raise TaskLimitError(
                f"{MAX_ACTIVE} tasks are already waiting or running. "
                "Stop one or let one finish first."
            )

        ask = permission(goal, self.label(worker))
        task = self.store.create(
            goal,
            user_id=user_id,
            worker=worker,
            conversation_id=conversation_id,
            message_id=message_id,
            brief=None if ask else brief(goal, allowed=False),
            ask=ask.dump() if ask else None,
        )
        if ask is None:
            self._follow(task)
        else:
            self._changed()
        return task

    # ---------- your answers ----------

    def _open_ask(self, task_id: str, ask_id: str, kinds: tuple[str, ...]) -> Ask:
        task = self.store.get(task_id)
        ask = self.ask(task) if task else None
        if ask is None or ask.id != ask_id or ask.kind not in kinds:
            raise NotOpenError("That question isn't open any more.")
        return ask

    def decide(self, task_id: str, ask_id: str, allow: bool) -> None:
        """Your yes or no: to start a job, or to one step of it.

        ``ask_id`` ties it to the question you saw.
        """
        with self._choice:
            ask = self._open_ask(task_id, ask_id, ("start", "approve"))
            task = self.store.get(task_id)

            if ask.kind == "approve":
                self._give(task_id, ask, "once" if allow else "deny")
                self.store.add_step(
                    task_id, "You allowed this step once" if allow else "You refused this step"
                )
            elif allow:
                self.store.set_link(
                    task_id, ask=None, brief=brief(task.goal, allowed=True)
                )
                self.store.move(task_id, TaskState.QUEUED, only_from=(TaskState.ASKING,))
                self._follow(task)
            else:
                self.store.move(
                    task_id,
                    TaskState.STOPPED,
                    only_from=(TaskState.ASKING,),
                    result="You refused, so nothing was sent.",
                )
        self._changed()

    def answer(self, task_id: str, ask_id: str, text: str) -> None:
        """Your answer to a worker's own question."""
        words = text.strip()
        if not words:
            raise ValueError("Write an answer first.")
        with self._choice:
            ask = self._open_ask(task_id, ask_id, ("question",))
            self._give(task_id, ask, words)
            self.store.add_step(task_id, f"You answered: {words}"[:400])
        self._changed()

    def _give(self, task_id: str, ask: Ask, words: str) -> None:
        self.store.set_link(task_id, answer=words, answer_to=ask.id)
        self.store.move(task_id, TaskState.RUNNING, only_from=(TaskState.ASKING,))
        self._wake(task_id)

    def look_again(self, *, new_key: str | None = None) -> None:
        """Ask every worker again now, also where SALLY had given up."""
        if new_key:
            key_changed(new_key)
        with self._lock:
            followers = list(self._followers.values())
        for follower in followers:
            follower.look_again()

    def busy_with(self, worker: str) -> bool:
        return any(
            task.worker == worker and self.store.link(task.id).sent_at
            # Not one that SALLY lost: then you could never disconnect.
            for task in self.store.in_states(
                (TaskState.QUEUED, TaskState.RUNNING, TaskState.ASKING)
            )
        )

    # ---------- what a follower needs ----------

    def claim(self, task_id: str) -> bool:
        """Writes down that a job goes out now. False: you stopped it just before."""
        with self._choice:
            task = self.store.get(task_id)
            if task is None or task.state is not TaskState.QUEUED:
                return False
            self.store.set_link(task_id, sent_at=now())
            return True

    def show_ask(self, task_id: str, ask: Ask) -> None:
        with self._choice:
            task = self.store.get(task_id)
            shown = self.ask(task)
            if task.state is TaskState.STOPPING or (shown and shown.id == ask.id):
                return
            self.store.set_link(task_id, ask=ask.dump(), answer=None)
            self.store.move(task_id, TaskState.ASKING, only_from=OPEN_STATES)
        self._changed()

    def _wake(self, task_id: str) -> None:
        with self._lock:
            follower = self._followers.get(task_id)
        if follower is not None:
            follower.wake.set()

    def stop(self, task_id: str) -> bool:
        """Ask a task to stop. It reads "stopping" until it really has."""
        with self._choice:
            if self.store.link(task_id).sent_at:
                moved = self.store.move(
                    task_id,
                    TaskState.STOPPING,
                    only_from=(
                        TaskState.QUEUED,
                        TaskState.RUNNING,
                        TaskState.ASKING,
                        TaskState.UNKNOWN,
                    ),
                )
                self.store.set_link(task_id, answer=None)
            else:
                moved = self.store.move(
                    task_id,
                    TaskState.STOPPED,
                    only_from=OPEN_STATES,
                    result="Stopped before it started.",
                )
        if moved:
            self._wake(task_id)
            self._changed()
        return moved

    def recover(self) -> None:
        """Call once at startup, for tasks a previous run left unfinished."""
        for task in self.store.in_states(OPEN_STATES):
            if task.worker not in KINDS:
                # Left by the practice worker that SALLY had before.
                self.store.move(
                    task.id,
                    TaskState.STOPPED,
                    only_from=OPEN_STATES,
                    result="The worker that did this is gone from SALLY.",
                )
                continue

            # Its worker went on without SALLY, so she asks how it's doing.
            # A job that still waits for your first yes keeps waiting.
            ask = self.ask(task)
            if ask is None or ask.kind != "start":
                self._follow(task)

        self._changed()

    def _follow(self, task: Task) -> None:
        with self._lock:
            if task.id in self._followers:
                return
            follower = self._followers[task.id] = Follower(self, task.id, task.worker)

        def run() -> None:
            try:
                follower.run()
            except Exception:  # A fault of SALLY's own. The worker may go on.
                self.store.move(
                    task.id,
                    TaskState.UNKNOWN,
                    only_from=OPEN_STATES,
                    error="Something went wrong in SALLY, so she lost track of this job. "
                    f"Check in {follower.label} how it ended.",
                )
                raise
            finally:
                with self._lock:
                    self._followers.pop(task.id, None)
                self._changed()

        self._changed()
        Thread(target=run, name=f"follow-{task.id[:8]}", daemon=True).start()
