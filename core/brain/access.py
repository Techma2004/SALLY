from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
import secrets
from pathlib import Path


class BrainKeys:
    """One key for each agent. Only a fingerprint of a key is stored.

    The key says who is calling, so an agent can't sign a note with another
    agent's name, and one agent can be cut off without touching the rest.
    """

    def __init__(self, path: str | Path) -> None:
        self.path = Path(path)

    def _load(self) -> dict[str, str]:
        try:
            return json.loads(self.path.read_text(encoding="utf-8"))
        except FileNotFoundError:
            return {}

    def _save(self, keys: dict[str, str]) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        temporary = self.path.with_suffix(".tmp")
        descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(descriptor, "w", encoding="utf-8") as file:
            json.dump(keys, file, indent=2)
        temporary.replace(self.path)

    def create(self, agent: str) -> str:
        """A new key for ``agent``. Its old key, if any, stops working."""
        agent = agent.strip().lower()

        if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,30}", agent) or agent == "you":
            raise ValueError("Use a short name such as hermes or mika.")

        key = secrets.token_urlsafe(32)
        self._save({**self._load(), agent: self._fingerprint(key)})
        return key

    def remove(self, agent: str) -> bool:
        keys = self._load()
        existed = keys.pop(agent.strip().lower(), None) is not None
        if existed:
            self._save(keys)
        return existed

    def names(self) -> list[str]:
        return sorted(self._load())

    def agent_for(self, key: str) -> str | None:
        fingerprint = self._fingerprint(key)
        found = None
        for agent, stored in self._load().items():
            if hmac.compare_digest(stored, fingerprint):
                found = agent
        return found

    @staticmethod
    def _fingerprint(key: str) -> str:
        # The key is 32 random bytes, so a plain hash can't be guessed back.
        return hashlib.sha256(key.encode()).hexdigest()
