from __future__ import annotations

from collections.abc import Generator
from threading import Event
from typing import Protocol


class Worker(Protocol):
    """What every worker must offer SALLY.

    ``run`` does the job, yields one short line per finished step, and returns
    the result. It must return soon after ``stop`` is set. ``steps_done`` is
    how many steps were already saved before a restart.

    ``resumable`` says whether it is safe to carry on after SALLY restarts.
    Leave it False for a worker that touches the outside world.

    Mika and Hermes will each be one class like this. Answering a worker's
    question and approving a risky step join this contract when they do.
    """

    name: str
    label: str
    resumable: bool

    def run(
        self, task_id: str, goal: str, *, steps_done: int, stop: Event
    ) -> Generator[str, None, str]: ...


class PracticeWorker:
    """Counts to ten and touches nothing. For trying out the task system."""

    name = "practice"
    label = "Practice worker"
    resumable = True

    def __init__(self, steps: int = 10, delay_s: float = 1.0) -> None:
        self.steps = steps
        self.delay_s = delay_s

    def run(
        self, task_id: str, goal: str, *, steps_done: int, stop: Event
    ) -> Generator[str, None, str]:
        for number in range(steps_done + 1, self.steps + 1):
            # wait() instead of sleep(): a stop wakes the worker at once.
            if stop.wait(self.delay_s):
                return ""

            yield f"Counted {number} of {self.steps}"

        return (
            f"Counted to {self.steps}. This was practice, so nothing was "
            "really done about the goal."
        )
