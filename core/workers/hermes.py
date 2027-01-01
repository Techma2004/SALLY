"""Hermes on your PC, through its own runs API.

The job's ID goes along as Hermes's Idempotency-Key. Hermes keeps it for a day,
so sending the same job again gives back the run it already has.
"""

from __future__ import annotations

import json
import re
import time
from threading import Event
from typing import Any

from .calls import Ask, Door, Look, Refused, mark, text

_ENDED = {"completed", "failed", "cancelled", "interrupted"}
_LISTEN_S = 2.0


class Hermes:
    name = "hermes"
    label = "Hermes"
    port = 8642
    recall_only_looks = False

    def __init__(self, address: str, key: str) -> None:
        self._door = Door(
            self.label,
            address,
            key,
            "Nothing answered at that address. Check that Hermes's gateway is running.",
        )

    def check(self) -> str:
        """Who answers, once it offers everything a job needs."""
        answer = self._door.call("GET", "/v1/capabilities")
        features = answer.get("features")
        if answer.get("platform") != "hermes-agent" or not isinstance(features, dict):
            raise Refused("Something answered there, but it isn't Hermes.")

        again = features.get("runs_idempotency")
        if (
            not features.get("run_submission")
            or not isinstance(again, dict)
            or not (again.get("supported") and again.get("durable"))
        ):
            raise Refused(
                "This Hermes can't promise that a job is started only once. Update Hermes first."
            )
        return text(answer.get("model")) or self.label

    def start(self, job: str, words: str) -> str:
        answer = self._door.call(
            "POST", "/v1/runs", {"input": words}, {"Idempotency-Key": f"sally-{job}"}
        )
        run = answer.get("run_id")
        if not isinstance(run, str) or not re.fullmatch(r"[\w-]{1,128}", run):
            raise Refused("Hermes took the job but gave it no usable name.")
        return run

    # The same key and the same words: Hermes answers with the run it has.
    recall = start

    def look(self, job: str) -> Look:
        run = self._door.call("GET", f"/v1/runs/{job}")
        status = run.get("status")

        if status in _ENDED:
            return self._ended(status, run)
        if status == "unknown":
            return Look(
                "unsure",
                error="Hermes restarted during this job and doesn't know how it ended. Open "
                "Hermes to settle it.",
            )
        if ask := self._ask(run):
            return Look("asking", ask=ask)
        if status == "queued":
            return Look("working", step="Waiting its turn in Hermes")
        if status in {"running", "stopping", "waiting_for_approval"}:
            return Look("working")
        raise Refused("Hermes answered with a state SALLY doesn't know.")

    def answer(self, job: str, ask: Ask, words: str) -> None:
        """Your words for a question, or "once" or "deny" for one step.

        Never Hermes's "session" or "always": those would say yes to steps you
        haven't seen.
        """
        if ask.kind == "approve":
            if words not in {"once", "deny"}:
                raise ValueError("An approval is once or deny.")
            self._door.call(
                "POST", f"/v1/runs/{job}/approval", {**ask.reply, "choice": words}
            )
        else:
            self._door.call(
                "POST", f"/v1/runs/{job}/clarify", {**ask.reply, "answer": words}
            )

    def stop(self, job: str) -> None:
        self._door.call("POST", f"/v1/runs/{job}/stop", {})

    def steps(
        self, job: str, seen: int, wake: Event, linger: bool
    ) -> tuple[list[str], int]:
        """What Hermes did since step ``seen``. Returns when it's quiet, or soon after."""
        found = []
        end = time.monotonic() + _LISTEN_S

        for line in self._door.lines(f"/v1/runs/{job}/events?last_seq={seen}", _LISTEN_S):
            if line.startswith("data:"):
                try:
                    event = json.loads(line[5:])
                except ValueError:
                    continue
                if not isinstance(event, dict):
                    continue
                if isinstance(event.get("seq"), int):
                    seen = max(seen, event["seq"])
                if event.get("event") == "tool.started":
                    tool = (text(event.get("tool")) or "a tool").replace("_", " ")
                    what = text(event.get("preview"))
                    found.append(f"Used {tool}: {what[:200]}" if what else f"Used {tool}")
                elif event.get("event") in {"approval.request", "clarify.request"}:
                    break
            if wake.is_set() or time.monotonic() >= end:
                break

        # Also when the line closed at once, so SALLY never asks without a pause.
        if linger:
            wake.wait(0.3 if found else max(0.5, end - time.monotonic()))
        return found, seen

    @staticmethod
    def _ask(run: dict[str, Any]) -> Ask | None:
        for prompt in run.get("pending_controls") or []:
            name = prompt.get("prompt_id")
            if not isinstance(name, str):
                continue
            reply = {
                "request_id": name,
                "execution_generation": prompt.get("execution_generation"),
            }
            if prompt.get("kind") == "clarify":
                question = text(prompt.get("question")) or "Hermes needs an answer."
                return Ask(
                    id=mark(name, question),
                    kind="question",
                    title="Hermes asks you something",
                    quote=question,
                    options=[str(choice) for choice in prompt.get("choices") or []],
                    reply=reply,
                )
            if prompt.get("jobs") or prompt.get("kind") != "approval":
                # Hermes takes this kind only with a choice for each row.
                return Ask(
                    id=mark(name),
                    kind="phone",
                    title="Finish this in Hermes",
                    quote=text(prompt.get("description")),
                    effect="Hermes needs you there for this step.",
                )
            return Hermes._approval(name, prompt, reply)

        # Hermes without session control shows its one open question like this.
        event = run.get("approval")
        if run.get("status") == "waiting_for_approval" and isinstance(event, dict):
            name = text(event.get("request_id"))
            if name is None:
                # Without a name a yes could land on the next question instead.
                return Ask(
                    id="in-hermes",
                    kind="phone",
                    title="Finish this in Hermes",
                    quote=text(event.get("command")) or text(event.get("description")),
                    effect="This Hermes can't tie your answer to one step. Answer there.",
                )
            return Hermes._approval(name, event, {"request_id": name})
        return None

    @staticmethod
    def _approval(name: str, prompt: dict[str, Any], reply: dict[str, Any]) -> Ask:
        command = text(prompt.get("command"))
        why = text(prompt.get("description"))
        quote = command or why or "Hermes didn't say what it is."
        return Ask(
            id=mark(name, quote),
            kind="approve",
            title="Let Hermes run this step?" if command else "Let Hermes do this step?",
            quote=quote,
            effect=(f"Hermes says: {why} " if command and why else "")
            + "Your yes is for this step only.",
            reply=reply,
        )

    @staticmethod
    def _ended(status: str, run: dict[str, Any]) -> Look:
        if status == "completed":
            return Look(
                "done", result=text(run.get("output")) or "Hermes finished, without a message."
            )
        if status == "cancelled":
            return Look("stopped")
        if status == "interrupted":
            return Look(
                "failed",
                error="Hermes was closed during this job. Check what it finished before you "
                "start it again.",
            )
        why = text(run.get("error")) or "Hermes couldn't finish this."
        said = text(run.get("output"))
        return Look("failed", error=f"{why}\n\nIt got this far:\n\n{said}" if said else why)
