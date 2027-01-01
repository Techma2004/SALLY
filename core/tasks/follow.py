from __future__ import annotations

import time
from datetime import datetime, timedelta, timezone
from threading import Event
from typing import TYPE_CHECKING

from core.workers.calls import (
    Ask,
    Busy,
    KeyRefused,
    Look,
    NoSuchJob,
    Refused,
    Unreachable,
    WorkerTrouble,
)

from .store import OPEN_STATES, TaskState

if TYPE_CHECKING:
    from .manager import TaskManager

LOST_S = 15.0
QUIET_S = 61.0
GIVE_UP_S = 30 * 60.0
# A lost start is sent again only while the worker surely still knows its name.
SEND_AGAIN = timedelta(hours=1)
STILL_FINISHING = "{} got the stop and is still finishing its current step."

# After a refused key every try counts against SALLY, so all its jobs hold.
_quiet_until: dict[str, float] = {}


def key_changed(worker: str) -> None:
    _quiet_until.pop(worker, None)


class Follower:
    """One job's talk with its worker, from the first word to the result.

    A job is written down as sent before it goes out, and after that SALLY only
    ever asks about that same job. So nothing is done twice, also when she is
    closed halfway or an answer gets lost.
    """

    def __init__(self, manager: TaskManager, task_id: str, worker: str) -> None:
        self.manager = manager
        self.store = manager.store
        self.id = task_id
        self.worker = worker
        self.label = manager.label(worker)
        self.wake = Event()
        self._fails = 0
        self._missing = 0
        self._lost_since: float | None = None
        self._stop_since: float | None = None
        self._answered: tuple[str, float] | None = None

    def look_again(self) -> None:
        self._lost_since = None
        self.wake.set()

    def run(self) -> None:
        while (wait := self._round()) is not None:
            self.wake.wait(wait)
            self.wake.clear()

    # ---------- one round ----------

    def _round(self) -> float | None:
        """Moves the job on, and says how long to wait. None: it has ended."""
        task = self.store.get(self.id)
        if task is None or task.state not in OPEN_STATES:
            return None

        now = time.monotonic()
        if self._lost_since is not None and now - self._lost_since > GIVE_UP_S:
            return GIVE_UP_S  # Until you look again.

        link = self.manager.links.get(self.worker)
        saved = self.store.link(self.id)
        quiet = _quiet_until.get(self.worker, 0) - now

        if link is None or quiet > 0:
            if link is None and saved.sent_at and task.state is TaskState.STOPPING:
                self._fail(
                    f"{self.label} isn't connected any more, so I can't tell whether this job "
                    "stopped. Check there."
                )
                return None
            if saved.sent_at:
                self._unsure(
                    f"{self.label} isn't connected any more. Connect it again to see how this "
                    "job is doing."
                    if link is None
                    else None
                )
            elif task.state is TaskState.STOPPING:
                self._end(TaskState.STOPPED, result="Stopped before it started.")
            elif link is None:
                self._fail(f"{self.label} isn't connected, so nothing was sent.")
            return max(quiet, 5.0)

        first = saved.sent_at is None
        if first and task.state is TaskState.STOPPING:
            self._end(TaskState.STOPPED, result="Stopped before it started.")
            return None
        try:
            if first:
                return self._send(link, saved.brief or task.goal)
            if saved.remote_id is None:
                return self._find(link, saved, task)

            look = link.look(saved.remote_id)
            self._fails = self._missing = 0
            self._lost_since = None
            return self._take(link, look, saved.remote_id)
        except WorkerTrouble as trouble:
            return self._handle(trouble, first)

    def _send(self, link, words: str) -> float | None:
        if not self.manager.claim(self.id):
            return 0  # Stopped in this very moment.
        try:
            remote = link.start(self.id, words)
        except Busy:
            # It surely did nothing, so the job simply goes back in the queue.
            self.store.set_link(self.id, sent_at=None)
            self._step(f"{self.label} is busy, so this job waits.")
            return 5.0
        self.store.set_link(self.id, remote_id=remote)
        self._move(TaskState.RUNNING, (TaskState.QUEUED,))
        return 0.3

    def _find(self, link, saved, task) -> float | None:
        """The start got no answer, so SALLY doesn't know if the worker has the job."""
        sent = datetime.fromisoformat(saved.sent_at)
        old = datetime.now(timezone.utc) - sent > SEND_AGAIN
        # Hermes can only be asked by sending the job again. Not after a Stop.
        if old or (task.state is TaskState.STOPPING and not link.recall_only_looks):
            self._fail(
                f"{self.label} never answered, so I don't know whether this job started. "
                "Check there before you start it again."
            )
            return None
        self.store.set_link(self.id, remote_id=link.recall(self.id, saved.brief or task.goal))
        return 0.1

    def _take(self, link, look: Look, remote: str) -> float | None:
        # You may have tapped Stop while the worker was answering.
        stopping = self.store.get(self.id).state is TaskState.STOPPING

        if look.state == "done":
            late = "It had already finished when you asked it to stop.\n\n" if stopping else ""
            self._catch_up(link, remote, linger=False)
            self._end(TaskState.DONE, result=late + (look.result or ""))
            return None
        if look.state == "failed":
            self._fail(look.error or f"{self.label} couldn't finish this.")
            return None
        if look.state == "stopped":
            self._end(
                TaskState.STOPPED,
                result="Stopped. What it did before that stays done."
                if stopping
                else f"Stopped in {self.label}.",
            )
            return None
        if look.state == "unsure":
            self._unsure(look.error)
            return 15.0
        if stopping:
            return self._stop(link, remote)
        if look.state == "asking":
            return self._ask(link, look.ask, remote)

        if look.step:
            self._step(look.step)
        self._move(TaskState.RUNNING, (TaskState.QUEUED, TaskState.UNKNOWN, TaskState.ASKING))
        self._catch_up(link, remote)
        return 0

    def _catch_up(self, link, remote: str, *, linger: bool = True) -> None:
        seen = self.store.link(self.id).seen
        steps, now = link.steps(remote, seen, self.wake, linger)
        for step in steps:
            self._step(step)
        if now != seen:
            self.store.set_link(self.id, seen=now)

    def _ask(self, link, ask: Ask, remote: str) -> float:
        saved = self.store.link(self.id)
        if saved.answer is not None and saved.answer_to == ask.id:
            # Forgotten only after it arrived. A lost answer goes out again only
            # while the worker still asks this same question.
            try:
                link.answer(remote, ask, saved.answer)
            except Refused as refused:
                self._step(str(refused))
            self.store.set_link(self.id, answer=None)
            self._answered = (ask.id, time.monotonic())
            return 0.7
        if self._answered and self._answered[0] == ask.id:
            # The worker may need a moment before it lets go of the question.
            if time.monotonic() - self._answered[1] < 6:
                return 0.7
            self._answered = None
        self.manager.show_ask(self.id, ask)
        return 2.5

    def _stop(self, link, remote: str) -> float:
        if not self.store.link(self.id).stop_sent:
            link.stop(remote)
            self.store.set_link(self.id, stop_sent=1)
            self._stop_since = time.monotonic()
            return 0.7
        if self._stop_since is None:
            self._stop_since = time.monotonic()
        elif time.monotonic() - self._stop_since >= 20:
            self._step(STILL_FINISHING.format(self.label))
        return 1.5

    # ---------- trouble ----------

    def _handle(self, trouble: WorkerTrouble, first: bool) -> float | None:
        nothing = f"{trouble} Nothing was started."

        if isinstance(trouble, KeyRefused):
            _quiet_until[self.worker] = time.monotonic() + QUIET_S
            if first:
                self._fail(nothing)
                return None
            self._unsure(str(trouble))
            return QUIET_S

        if isinstance(trouble, NoSuchJob):
            if first:
                self._fail(nothing)
                return None
            # It may still be on its way, so one "no" isn't enough.
            self._missing += 1
            if self._missing < 3:
                return 3.0
            if self.store.link(self.id).remote_id is None:
                never = f"It never reached {self.label}, so nothing was done."
                if self.store.get(self.id).state is TaskState.STOPPING:
                    self._end(TaskState.STOPPED, result=never)
                else:
                    self._fail(f"{never} You can safely run it again.")
                return None
            self._fail(
                f"{self.label} doesn't have this job, so I can't tell how it ended. Check before "
                "you start it again."
            )
            return None

        if isinstance(trouble, Unreachable):
            if first and not trouble.maybe_arrived:
                self._fail(nothing)
                return None
            if self._lost_since is None:
                self._lost_since = time.monotonic()
            if first or time.monotonic() - self._lost_since >= LOST_S:
                self._unsure(
                    f"I lost contact with {self.label}, so I don't know how this job is doing. "
                    "I'll keep asking about this same job."
                )
        elif first:
            self._fail(nothing)
            return None
        else:
            self._unsure(str(trouble))

        self._fails += 1
        return min(30.0, 1.5 * 2 ** min(self._fails, 5))

    # ---------- records ----------

    def _step(self, words: str) -> None:
        if self.store.add_step(self.id, words[:400], once=True):
            self.manager.touch()

    def _move(self, to: TaskState, only_from) -> None:
        if self.store.move(self.id, to, only_from=only_from):
            self.manager.touch()

    def _unsure(self, why: str | None) -> None:
        if why:
            self._step(why)
        self._move(TaskState.UNKNOWN, (TaskState.QUEUED, TaskState.RUNNING, TaskState.ASKING))

    def _end(self, state: TaskState, *, result: str) -> None:
        self.store.move(self.id, state, only_from=OPEN_STATES, result=result)
        self.store.set_link(self.id, ask=None, answer=None)

    def _fail(self, why: str) -> None:
        self.store.move(self.id, TaskState.FAILED, only_from=OPEN_STATES, error=why)
        self.store.set_link(self.id, ask=None, answer=None)
