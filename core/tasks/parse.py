"""Decide whether a chat message asks for background work.

Deliberately strict: only an explicit "/task ..." or "start a task ..." does,
so an ordinary chat message can never start work by accident.
"""

from __future__ import annotations

import re

MAX_GOALS = 5
MAX_GOAL_CHARS = 500

_TASK_PATTERN = re.compile(
    r"^\s*(?:/tasks?\b|(?:please\s+)?start\s+(?:a|this|these)\s+tasks?\b(?:\s+to\b)?)\s*:?\s*",
    re.IGNORECASE,
)


def task_goals(message: str) -> list[str] | None:
    """The goals in a task request, one per line. None: not a task request."""
    match = _TASK_PATTERN.match(message)

    if match is None:
        return None

    lines = (line.strip(" \t-*•") for line in message[match.end() :].splitlines())
    return [line[:MAX_GOAL_CHARS] for line in lines if line]
