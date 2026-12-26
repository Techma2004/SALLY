from __future__ import annotations

from collections.abc import Iterable
from threading import BoundedSemaphore, Event, Lock, Thread

from .store import ACTIVE_STATES, Task, TaskState, TaskStore
from .worker import Worker

MAX_ACTIVE = 25


class TaskLimitError(RuntimeError):
    """Too many unfinished tasks."""


class TaskManager:
    """Runs saved tasks in the background, a few at a time.

    Each task gets a daemon thread, which waits for one of ``slots`` before it
    works. Threads are enough here because workers mostly wait for something
    else: a phone, another agent, or the network.
    """

    def __init__(
        self, store: TaskStore, workers: Iterable[Worker], *, slots: int = 4
    ) -> None:
        self.store = store
        self.workers = {worker.name: worker for worker in workers}
        self._slots = BoundedSemaphore(max(1, slots))
        self._stops: dict[str, Event] = {}
        self._lock = Lock()
        # Goes up on every change, so a live view knows when to look again.
        self.version = 0

    def _changed(self) -> None:
        with self._lock:
            self.version += 1

    def touch(self) -> None:
        """Something shown beside the tasks changed, such as their channel."""
        self._changed()

    def start(
        self,
        goal: str,
        *,
        user_id: str,
        worker: str = "practice",
        conversation_id: str | None = None,
        message_id: int | None = None,
    ) -> Task:
        goal = goal.strip()

        if not goal:
            raise ValueError("A task needs a goal.")

        if worker not in self.workers:
            raise ValueError(f"Unknown worker: {worker}")

        if len(self.store.in_states(ACTIVE_STATES)) >= MAX_ACTIVE:
            raise TaskLimitError(
                f"{MAX_ACTIVE} tasks are already waiting or running. "
                "Stop one or let one finish first."
            )

        task = self.store.create(
            goal,
            user_id=user_id,
            worker=worker,
            conversation_id=conversation_id,
            message_id=message_id,
        )
        self._launch(task)
        return task

    def stop(self, task_id: str) -> bool:
        """Ask a task to stop. It reads "stopping" until it really has."""
        if not self.store.move(
            task_id,
            TaskState.STOPPING,
            only_from=(TaskState.QUEUED, TaskState.RUNNING),
        ):
            return False

        self._changed()

        with self._lock:
            stop = self._stops.get(task_id)

        if stop is not None:
            stop.set()

        return True

    def recover(self) -> None:
        """Call once at startup, for tasks a previous run left unfinished."""
        for task in self.store.in_states(ACTIVE_STATES):
            worker = self.workers.get(task.worker)

            if task.state is TaskState.STOPPING and worker and worker.resumable:
                self.store.move(
                    task.id, TaskState.STOPPED, only_from=(TaskState.STOPPING,)
                )
            elif worker and (worker.resumable or task.state is TaskState.QUEUED):
                self._launch(task)
            else:
                self.store.move(
                    task.id,
                    TaskState.UNKNOWN,
                    only_from=ACTIVE_STATES,
                    error=(
                        "SALLY restarted during this task and doesn't know how "
                        "it ended. Check before you start it again."
                    ),
                )

        self._changed()

    def _launch(self, task: Task) -> None:
        with self._lock:
            if task.id in self._stops:
                return
            self._stops[task.id] = Event()

        self._changed()
        Thread(
            target=self._run, args=(task,), name=f"task-{task.id[:8]}", daemon=True
        ).start()

    def _run(self, task: Task) -> None:
        stop = self._stops[task.id]

        try:
            while not self._slots.acquire(timeout=0.2):
                if stop.is_set():
                    self._finish_stopped(task.id)
                    return

            try:
                self._work(task, stop)
            finally:
                self._slots.release()
        finally:
            with self._lock:
                self._stops.pop(task.id, None)
            self._changed()

    def _finish_stopped(self, task_id: str) -> None:
        self.store.move(task_id, TaskState.STOPPED, only_from=ACTIVE_STATES)

    def _work(self, task: Task, stop: Event) -> None:
        # From RUNNING too: that is a resumed task after a restart.
        if stop.is_set() or not self.store.move(
            task.id,
            TaskState.RUNNING,
            only_from=(TaskState.QUEUED, TaskState.RUNNING),
        ):
            self._finish_stopped(task.id)
            return

        self._changed()

        try:
            steps = self.workers[task.worker].run(
                task.id,
                task.goal,
                steps_done=len(self.store.events(task.id, "step")),
                stop=stop,
            )

            while True:
                try:
                    text = next(steps)
                except StopIteration as finished:
                    result = finished.value or None
                    break

                self.store.add_step(task.id, text)
                self._changed()
        except Exception as exc:
            self.store.move(
                task.id, TaskState.FAILED, only_from=ACTIVE_STATES, error=str(exc)
            )
            return

        if stop.is_set():
            self._finish_stopped(task.id)
            return

        if not self.store.move(
            task.id, TaskState.DONE, only_from=(TaskState.RUNNING,), result=result
        ):
            # "Stop" arrived in the instant after the last step.
            self._finish_stopped(task.id)
