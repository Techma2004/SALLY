"""Mika on your phone, through its own task API, version 1.

A job keeps SALLY's ID in Mika, so after a lost answer SALLY asks about that ID
instead of sending the job again.
"""

from __future__ import annotations

from threading import Event
from typing import Any

from .calls import Ask, Busy, Door, KeyRefused, Look, Refused, mark, text

_WORKING = {
    "starting": None,
    "running": None,
    "queued": "Waiting its turn on the phone",
    "paused": "Paused on the phone",
}


class Mika:
    name = "mika"
    label = "Mika"
    port = 8765
    # Asking about a lost job never starts it.
    recall_only_looks = True

    def __init__(self, address: str, key: str) -> None:
        self._door = Door(
            self.label,
            address,
            key,
            "Nothing answered at that address. Check that your phone is awake and on the same "
            'Wi-Fi, and that "Connect through Wi-Fi" is on in Mika.',
        )

    def _call(self, method: str, path: str, body: dict | None = None) -> dict[str, Any]:
        try:
            return self._door.call(
                method, f"/api/v1{path}", body, {"X-Mika-Client": "Sally"}
            )
        except Busy as exc:
            # Mika's 429 is about wrong keys, not about free places.
            raise KeyRefused(
                "Too many wrong tries. Mika opens again in about a minute."
            ) from exc

    def check(self) -> str:
        """Mika's version, once she answers and can look jobs up again."""
        answer = self._call("GET", "")
        abilities = answer.get("capabilities")
        if answer.get("api_version") != 1 or not isinstance(abilities, list):
            raise Refused("Something answered there, but it isn't Mika's task API.")
        if "task_recovery" not in abilities:
            raise Refused(
                "This Mika is too old: it can't look a job up again after a lost connection. "
                "Update Mika first."
            )
        return text(answer.get("server_version")) or "unknown"

    def start(self, job: str, words: str) -> str:
        self._call("POST", "/tasks", {"goal": words, "request_id": job})
        return job

    def recall(self, job: str, words: str) -> str:
        """Her name for a job whose start got no answer, if she has it at all."""
        self._call("GET", f"/tasks/{job}")
        return job

    def look(self, job: str) -> Look:
        task = self._call("GET", f"/tasks/{job}")
        status = task.get("status")
        progress = text(task.get("progress"))

        if status in _WORKING:
            return Look("working", step=progress or _WORKING[status])
        if status == "waiting_for_answer":
            question = text(task.get("question")) or "Mika needs an answer."
            return Look(
                "asking",
                ask=Ask(
                    id=mark(question),
                    kind="question",
                    title="Mika asks you something",
                    quote=question,
                    options=[str(option) for option in task.get("options") or []],
                ),
            )
        if status == "waiting_on_phone":
            why = ": ".join(
                part
                for part in (
                    text(task.get("app")),
                    text(task.get("message")) or text(task.get("reason")) or progress,
                )
                if part
            )
            return Look(
                "asking",
                ask=Ask(
                    id=mark(f"phone {why}"),
                    kind="phone",
                    title="Finish this on your phone",
                    quote=why or None,
                    effect="Mika needs you for this step. SALLY can't do it for you.",
                ),
            )
        if status == "done":
            return Look("done", result=self._result(task))
        if status == "failed":
            if task.get("failure_kind") == "interrupted":
                return Look(
                    "failed",
                    error="Mika was closed during this job. Check what it finished before you "
                    "start it again.",
                )
            return Look("failed", error=text(task.get("reason")))
        if status == "cancelled":
            return Look("stopped")
        raise Refused("Mika answered with a state SALLY doesn't know.")

    def answer(self, job: str, ask: Ask, words: str) -> None:
        self._call("POST", f"/tasks/{job}/answer", {"text": words})

    def stop(self, job: str) -> None:
        self._call("POST", f"/tasks/{job}/cancel", {})

    def steps(
        self, job: str, seen: int, wake: Event, linger: bool
    ) -> tuple[list[str], int]:
        """Mika tells her step in ``look``, so here SALLY only waits a little."""
        if linger:
            wake.wait(1.5)
        return [], seen

    @staticmethod
    def _result(task: dict[str, Any]) -> str:
        parts = [text(task.get("answer")) or "Mika finished, without a message."]
        if task.get("verified") is False:
            parts.append("Mika couldn't confirm that it worked, so check it.")
        if unconfirmed := task.get("unconfirmed"):
            parts.append("Not confirmed: " + "; ".join(str(one) for one in unconfirmed))
        if files := [one for one in task.get("files") or [] if isinstance(one, dict)]:
            names = ", ".join(str(one.get("name")) for one in files)
            parts.append(f"Files in the phone's Downloads: {names}")
        return "\n\n".join(parts)
