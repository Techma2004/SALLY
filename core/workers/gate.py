"""Decides whether SALLY must ask you before a job starts.

Plain rules, the same as in the phone app, so they work without an AI model and
nobody can talk them round. They lean towards asking: only a job that clearly
just looks something up starts by itself. What a worker writes is never read
here, so a worker can't approve its own job.
"""

from __future__ import annotations

import re
import uuid
from enum import Enum

from .calls import Ask


class Risk(Enum):
    PAY = (
        "spend money",
        "It could spend money. SALLY doesn't pay for you: a payment is yours to finish.",
    )
    CALL = ("make a call", "It would call someone.")
    REACH = (
        "reach another person",
        "Other people could see it, and it can't be taken back.",
    )
    DELETE = ("delete something", "What it deletes may be gone for good.")
    INSTALL = (
        "install or download something",
        "It would add or change software or files.",
    )
    UNSURE = (
        "do this",
        "I can't tell whether this only looks something up, so I'm asking first.",
    )

    @property
    def title(self) -> str:
        return self.value[0]

    @property
    def effect(self) -> str:
        return self.value[1]


def _words(text: str) -> re.Pattern[str]:
    return re.compile(rf"\b(?:{'|'.join(text.split(';'))})\b", re.IGNORECASE)


_RULES = (
    (
        Risk.PAY,
        _words(
            "pay(?:s|ing|ment)?;buy(?:ing)?;purchase;order(?:ing)?;book(?:ing)?;reserve;subscribe;"
            "renew;donate;transfer;top[ -]?up;recharge;withdraw;deposit;check ?out;bet;tip"
        ),
    ),
    (
        Risk.CALL,
        _words(
            r"call(?:ing)?;dial;ring;phone (?!number|battery|settings|storage|model)\w+;video ?call"
        ),
    ),
    (
        Risk.REACH,
        _words(
            r"send(?! me\b);text(?! me\b);message;sms;reply;respond;answer (?:him|her|them);"
            r"e-?mail(?! me\b);post;publish;comment;tweet;share;forward;invite;dm;notify;"
            r"tell(?! me\b);inform;remind(?! me\b);greet;submit;upload;apply;rsvp;react;like;"
            r"follow;accept;join;let \w+ know;push;deploy"
        ),
    ),
    (
        Risk.DELETE,
        _words(
            "delete;remove;erase;clear;wipe;uninstall;trash;empty;reset;format;discard;"
            "unsubscribe;block;cancel;overwrite;purge;rm;drop;clean(?: up)?"
        ),
    ),
    (Risk.INSTALL, _words("install;reinstall;download;update;upgrade;sideload")),
    (
        Risk.UNSURE,
        _words(
            "change;edit;rename;move;set;turn (?:on|off);enable;disable;switch;create;make;add;"
            "save;write;type;fill;sign;log ?in;schedule;tap;press;click;play;take;record;start;"
            # These matter more on a PC.
            "run;do it;stop;kill;close;shut;restart;reboot;execute;commit;merge;replace;fix;"
            "sort;tidy;organi[sz]e;copy;convert;rewrite;build;sudo"
        ),
    ),
)

_POLITE = re.compile(
    r"^\s*(?:(?:please|pls|kindly|abeg|hey|hi|ok|okay|mika|hermes|sally|can you|could you|"
    r"would you|will you|i want you to|help me(?: to)?|go(?: and)?)\b[\s,:]*)+",
    re.IGNORECASE,
)
_LOOKING = re.compile(
    r"^(?:find|search|look|check|read|show|list|what(?:'?s|s)?|which|who(?:'?s)?|when(?:'?s)?|"
    r"where(?:'?s)?|how|why|is|are|does|did|count|compare|summari[sz]e|tell me|give me|get me|"
    r"get the|open|explain|translate|calculate|see|view|scan|describe|research|google|browse)\b",
    re.IGNORECASE,
)


def risks(goal: str) -> list[Risk]:
    """What you'd want to know before this starts. Empty: it only looks something up."""
    found = [risk for risk, words in _RULES if words.search(goal)]
    real = [risk for risk in found if risk is not Risk.UNSURE]

    if real:
        return real
    if not found and _LOOKING.match(_POLITE.sub("", goal)):
        return []
    return [Risk.UNSURE]


def permission(goal: str, label: str) -> Ask | None:
    """The question to ask before ``label`` may start, or None to start at once."""
    found = risks(goal)

    if not found:
        return None

    return Ask(
        id=uuid.uuid4().hex,
        kind="start",
        title=f"Let {label} {' and '.join(risk.title for risk in found)}?",
        quote=goal,
        effect=" ".join(risk.effect for risk in found),
    )


def brief(goal: str, *, allowed: bool) -> str:
    """The exact words a worker gets: yours, and how far your answer reaches."""
    return goal + (
        "\n\n(From Sally: the user allowed this job once, as written above. Do nothing beyond "
        "it. If it needs more than that, stop and ask.)"
        if allowed
        else "\n\n(From Sally: this job is only for reading or looking something up. If it would "
        "need to send, post, call, pay, delete, install or change anything, don't. Stop and say "
        "what it needs.)"
    )
