from __future__ import annotations

import json
import os
from pathlib import Path
from threading import Lock
from typing import Any

from .calls import WorkerTrouble, address_in, key_in
from .hermes import Hermes
from .mika import Mika

KINDS = {kind.name: kind for kind in (Mika, Hermes)}


class Links:
    """The address and key of each connected worker.

    Kept in one file that only your own account can read, and never in the
    database, a log or an answer. Nothing here gives a key back.
    """

    def __init__(self, path: str | Path) -> None:
        self.path = Path(path)
        self._lock = Lock()
        self._open: dict[str, Mika | Hermes] = {}
        self._read()

    def _load(self) -> dict[str, dict[str, str]]:
        try:
            saved = json.loads(self.path.read_text(encoding="utf-8"))
        except (FileNotFoundError, ValueError):
            return {}
        return saved if isinstance(saved, dict) else {}

    def _read(self) -> None:
        self._open = {
            name: KINDS[name](one["address"], one["key"])
            for name, one in self._load().items()
            if name in KINDS and isinstance(one, dict) and {"address", "key"} <= one.keys()
        }

    def _save(self, links: dict[str, dict[str, str]]) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        temporary = self.path.with_suffix(".tmp")
        temporary.unlink(missing_ok=True)
        descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "w", encoding="utf-8") as file:
            json.dump(links, file, indent=2)
        temporary.replace(self.path)
        self._read()

    def get(self, name: str) -> Mika | Hermes | None:
        return self._open.get(name)

    def about(self) -> dict[str, dict[str, Any]]:
        saved = self._load()
        return {
            name: {
                "connected": name in self._open,
                "address": saved.get(name, {}).get("address", "").removeprefix("http://"),
                "port": kind.port,
            }
            for name, kind in KINDS.items()
        }

    def connect(self, name: str, address: str, key: str) -> str:
        """Tests the address and key, and saves them only if they work."""
        kind = KINDS[name]
        place = address_in(address, kind.port)
        if place is None:
            raise WorkerTrouble(
                "Use an address on this PC or your own network, like "
                f"{'127.0.0.1' if name == 'hermes' else '192.168.1.20'}:{kind.port}."
            )
        secret = key_in(key)
        if secret is None:
            raise WorkerTrouble(
                f"That doesn't look like {kind.label}'s key. Copy it there and paste it here."
            )

        found = kind(place, secret).check()
        with self._lock:
            self._save({**self._load(), name: {"address": place, "key": secret}})
        return found

    def disconnect(self, name: str) -> None:
        with self._lock:
            links = self._load()
            if links.pop(name, None) is not None:
                self._save(links)
