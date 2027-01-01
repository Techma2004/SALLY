"""What every outside worker shares: careful requests, and plain words for trouble."""

from __future__ import annotations

import hashlib
import ipaddress
import json
import re
from dataclasses import asdict, dataclass, field
from typing import Any, Literal

import requests

MAX_BODY = 1_000_000
_TIMEOUT = (4, 12)


class WorkerTrouble(RuntimeError):
    """Why a worker couldn't be asked, in words for you."""


class Refused(WorkerTrouble):
    """It said no, so nothing happened."""


class Busy(Refused):
    """It has no free place right now, so nothing happened."""


class KeyRefused(WorkerTrouble):
    """It didn't take the key. Asking again soon could lock the door."""


class NoSuchJob(WorkerTrouble):
    """It doesn't have this job."""


class Unreachable(WorkerTrouble):
    """No answer came. ``maybe_arrived``: the request may still have got there."""

    def __init__(self, message: str, *, maybe_arrived: bool) -> None:
        super().__init__(message)
        self.maybe_arrived = maybe_arrived


@dataclass(frozen=True)
class Ask:
    """Something a job waits for.

    ``start``: may it begin? ``approve``: the worker wants a yes for one step.
    ``question``: the worker asks you. ``phone``: yours to finish over there.
    """

    id: str
    kind: Literal["start", "approve", "question", "phone"]
    title: str
    quote: str | None = None  # Your own or the worker's words.
    effect: str | None = None
    options: list[str] = field(default_factory=list)
    # What the worker needs back with your answer. Never shown.
    reply: dict[str, Any] = field(default_factory=dict)

    def dump(self) -> str:
        return json.dumps(asdict(self))

    @classmethod
    def load(cls, text: str | None) -> Ask | None:
        return cls(**json.loads(text)) if text else None

    def shown(self) -> dict[str, Any]:
        shown = asdict(self)
        del shown["reply"]
        return shown


@dataclass(frozen=True)
class Look:
    """What a worker says about a job right now."""

    state: Literal["working", "asking", "done", "failed", "stopped", "unsure"]
    step: str | None = None
    ask: Ask | None = None
    result: str | None = None
    error: str | None = None


def mark(*words: str) -> str:
    """A name for one question. Other words get another name, so your answer can
    only reach the question you saw."""
    return hashlib.sha256("\n".join(words).encode()).hexdigest()[:16]


def text(value: Any) -> str | None:
    """A worker's own words, or None when there are none."""
    return value.strip() or None if isinstance(value, str) else None


_TAILSCALE = ipaddress.ip_network("100.64.0.0/10")
_ADDRESS = re.compile(
    r"(?:\b(?P<scheme>https?)://)?(?P<host>localhost|\[::1\]|\d{1,3}(?:\.\d{1,3}){3})(?::(?P<port>\d{1,5}))?",
    re.IGNORECASE,
)


def address_in(pasted: str, port: int) -> str | None:
    """The address in whatever was pasted, if a key may be sent there.

    Only this PC and your own network: the key travels unencrypted, so it must
    never go out to the internet.
    """
    match = _ADDRESS.search(pasted.strip())
    if match is None:
        return None

    host = match["host"].lower()
    if host == "localhost":
        host = "127.0.0.1"

    try:
        ip = ipaddress.ip_address(host.strip("[]"))
    except ValueError:
        return None

    own = ip.is_loopback or (
        ip.is_private and not ip.is_link_local and not ip.is_unspecified
    )
    chosen = int(match["port"] or port)
    if not (own or ip in _TAILSCALE) or not 1 <= chosen <= 65535:
        return None
    return f"http://{host}:{chosen}"


def key_in(pasted: str) -> str | None:
    """The key in whatever was pasted: the bare key, "Bearer …", or a settings line."""
    words = pasted.strip()
    found = re.search(r"Bearer\s+([^\s\"'\\]+)", words, re.IGNORECASE) or re.match(
        r"(?:export\s+)?[A-Z_]+_KEY\s*=\s*[\"']?([^\s\"']+)", words
    )
    key = found[1] if found else words.strip("\"'")
    return key if 8 <= len(key) <= 4096 and all(33 <= ord(c) <= 126 for c in key) else None


class Door:
    """One worker's address and key. Never follows a redirect and uses no proxy,
    so the key goes to that address and nowhere else."""

    def __init__(self, name: str, address: str, key: str, closed: str) -> None:
        self.name = name
        self.address = address
        self._key = key
        self._closed = closed  # What to check when nothing answers.

    def _open(self, method: str, path: str, **options: Any) -> requests.Response:
        with requests.Session() as session:
            session.trust_env = False
            return session.request(
                method,
                self.address + path,
                allow_redirects=False,
                headers={
                    "Authorization": f"Bearer {self._key}",
                    "Accept": "application/json",
                    "Connection": "close",
                    **options.pop("headers", {}),
                },
                stream=True,
                timeout=options.pop("timeout", _TIMEOUT),
                **options,
            )

    def call(
        self,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
        headers: dict[str, str] | None = None,
    ) -> dict[str, Any]:
        try:
            with self._open(method, path, json=body, headers=headers or {}) as response:
                raw = b""
                for part in response.iter_content(65_536):
                    raw += part
                    if len(raw) > MAX_BODY:
                        raise Unreachable(
                            f"{self.name} sent more than SALLY can read.",
                            maybe_arrived=method == "POST",
                        )
                status = response.status_code
        except requests.ConnectTimeout as exc:
            raise Unreachable(self._closed, maybe_arrived=False) from exc
        except requests.ConnectionError as exc:
            # Refused before anything was sent, or cut off halfway.
            refused = "refused" in repr(exc).lower() or "unreachable" in repr(exc).lower()
            raise Unreachable(
                self._closed if refused else f"{self.name} didn't answer in time.",
                maybe_arrived=method == "POST" and not refused,
            ) from exc
        except requests.RequestException as exc:
            # Never the error's own text: it could repeat part of the request.
            raise Unreachable(
                f"{self.name} didn't answer in time.", maybe_arrived=method == "POST"
            ) from exc

        try:
            answer = json.loads(raw)
        except ValueError:
            answer = None
        if 200 <= status < 300 and isinstance(answer, dict):
            return answer
        raise self._trouble(status, answer, method)

    def lines(self, path: str, quiet: float):
        """Lines as they come, until the worker is quiet for ``quiet`` seconds."""
        try:
            with self._open(
                "GET", path, headers={"Accept": "text/event-stream"}, timeout=(4, quiet)
            ) as response:
                if response.status_code == 200:
                    yield from response.iter_lines(chunk_size=1, decode_unicode=True)
        except requests.RequestException:
            return

    def _trouble(self, status: int, answer: Any, method: str) -> WorkerTrouble:
        error = answer.get("error") if isinstance(answer, dict) else None
        said = text(error.get("message")) if isinstance(error, dict) else None

        if status == 401:
            return KeyRefused(
                f"{self.name} didn't accept the key. Copy it again and connect once more."
            )
        if status == 403:
            return KeyRefused(f"{self.name} doesn't let SALLY in.")
        if status == 404:
            return NoSuchJob(f"{self.name} doesn't have this job.")
        if status == 410:
            return NoSuchJob(f"This job was deleted in {self.name}.")
        if status == 429:
            return Busy(f"{self.name} is busy.")
        if 300 <= status < 500 or status == 503:
            return Refused(
                f"{self.name} says: {said[:300]}" if said else f"{self.name} refused this ({status})."
            )
        return Unreachable(
            f"{self.name} gave an answer SALLY can't use ({status}).",
            maybe_arrived=method == "POST",
        )
