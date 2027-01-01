"""The agents that do jobs for SALLY on other machines, and the rules for them."""

from .calls import Ask, Busy, KeyRefused, Look, NoSuchJob, Refused, Unreachable, WorkerTrouble
from .gate import brief, permission
from .hermes import Hermes
from .links import Links
from .mika import Mika
from .pick import named_worker, without_name

__all__ = [
    "Ask",
    "Busy",
    "Hermes",
    "KeyRefused",
    "Links",
    "Look",
    "Mika",
    "NoSuchJob",
    "Refused",
    "Unreachable",
    "WorkerTrouble",
    "brief",
    "named_worker",
    "permission",
    "without_name",
]
