"""Which worker a "/task" line in the chat is for."""

from __future__ import annotations

import re
from collections.abc import Collection

_NAMED = re.compile(
    r"^\s*(?:(?:ask|tell|let|get|have)\s+)?@?(mika|hermes)\b"
    r"(?:\s*[:,]\s*|\s+(?:to\s+)?)",
    re.IGNORECASE,
)
# Said outright: this can only be done there.
_ON_PHONE = re.compile(r"\b(?:(?:on|from|in) (?:my|the)|my) phone\b", re.IGNORECASE)
_ON_PC = re.compile(
    r"\b(?:(?:on|from|in) (?:my|the|this)|my) (?:pc|laptop|computer)\b", re.IGNORECASE
)
# Only a hint, for when both could do it.
_PHONE_LIKE = re.compile(
    r"\b(?:sms|whatsapp|contacts?|notifications?|alarms?|screenshots?)\b", re.IGNORECASE
)


def without_name(goal: str) -> str:
    """"Mika: find a train" is the job "find a train"."""
    return _NAMED.sub("", goal, count=1).strip()


def named_worker(goal: str, ready: Collection[str]) -> str | None:
    """The worker you name, or the one that fits, out of those that are ``ready``.

    A named worker comes back even when it isn't connected, so SALLY can say so
    instead of quietly giving the job to another. None: nobody is connected.
    """
    if match := _NAMED.match(goal):
        return match[1].lower()

    phone, pc = bool(_ON_PHONE.search(goal)), bool(_ON_PC.search(goal))
    if ready and phone != pc:
        return "mika" if phone else "hermes"
    if "mika" in ready and _PHONE_LIKE.search(goal):
        return "mika"
    return next((name for name in ("hermes", "mika") if name in ready), None)
