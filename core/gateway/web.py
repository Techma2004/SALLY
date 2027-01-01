from __future__ import annotations

import asyncio
import json
import logging
import os
import threading
import time
from contextlib import asynccontextmanager
from functools import lru_cache
from pathlib import Path
from typing import Literal

import psutil
from fastapi import BackgroundTasks, Depends, FastAPI, HTTPException, Query, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import FileResponse, HTMLResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field
from starlette.routing import Route

from core.brain import Brain, BrainError, BrainKeys
from core.brain.door import BrainDoor
from core.chats import MAIN, ChannelStore
from core.config import PROJECT_ROOT, settings
from core.gateway.gateway import Gateway
from core.gateway.security import enforce_rate_limit, require_local_or_api_key
from core.gateway.whatsapp import WhatsAppGateway
from core.tasks import (
    NotOpenError,
    Task,
    TaskLimitError,
    TaskManager,
    TaskStore,
    task_goals,
)
from core.tasks.parse import MAX_GOAL_CHARS, MAX_GOALS
from core.workers import Links, WorkerTrouble, named_worker, permission, without_name

_PROTECTED = [Depends(require_local_or_api_key), Depends(enforce_rate_limit)]


ROOT = PROJECT_ROOT
WEB_DIST = ROOT / "web" / "dist"

gateway = Gateway()
whatsapp_gateway = WhatsAppGateway(gateway)
WEB_PORT = settings.server.port
# Where Mika and Hermes are, and their keys.
links = Links(gateway.coordinator.memory.store.db_path.with_name("workers.json"))
task_manager = TaskManager(
    TaskStore(gateway.coordinator.memory.store.db_path),
    links,
)


# The index sits beside the memory database and can be deleted at any time.
brain = Brain(
    PROJECT_ROOT / settings.brain.folder,
    gateway.coordinator.memory.store.db_path.with_name("brain-index.db"),
)
brain_door = BrainDoor(brain, BrainKeys(PROJECT_ROOT / settings.brain.keys_path))


logger = logging.getLogger(__name__)
_GATEWAY_ERROR = "SALLY gateway error. The server log has the details."

def _preload_model() -> None:
    try:
        from core.llm import get_llm

        get_llm()
    except Exception as exc:  # model missing or failed to load
        print(f"SALLY: model preload failed: {exc}")


@asynccontextmanager
async def lifespan(_app: FastAPI):
    # Opt-in (LLM_PRELOAD=true): load the model in the background at startup
    # so the first message does not pay the model-load delay.
    if os.getenv("LLM_PRELOAD", "false").strip().lower() in {"1", "true", "yes"}:
        threading.Thread(target=_preload_model, daemon=True).start()

    # Pick up tasks that were unfinished when SALLY last closed.
    await run_in_threadpool(task_manager.recover)

    async with brain_door.open():
        yield


app = FastAPI(
    lifespan=lifespan,
    title="SALLY Gateway",
    version=settings.sally.version,
    description="Unified HTTP gateway for SALLY.",
)

cors_raw = os.getenv(
    "SALLY_CORS_ORIGINS",
    "http://localhost:5173,http://127.0.0.1:5173",
)
cors_origins = [origin.strip() for origin in cors_raw.split(",") if origin.strip()]

app.add_middleware(
    CORSMiddleware,
    allow_origins=cors_origins,
    allow_methods=["*"],
    allow_headers=["*"],
)


class ChatRequest(BaseModel):
    message: str = Field(min_length=1)
    user_id: str = "web"
    source: str = "web"
    conversation_id: str | None = None
    # Where a new chat goes. An existing chat stays in its own channel.
    channel: str = MAIN
    # The message this one answers, in the same chat.
    reply_to: int | None = None
    # "Try again": the last answer in the chat, to be replaced by a new one.
    retry_of: int | None = None


class ChatResponse(BaseModel):
    answer: str
    status: str
    task_id: str
    agent_name: str
    source: str
    conversation_id: str
    elapsed_ms: float
    route: str
    error: str | None = None
    trace: dict | None = None


class TaskRequest(BaseModel):
    goal: str = Field(min_length=1, max_length=MAX_GOAL_CHARS)
    user_id: str = "web"
    worker: str
    channel: str = MAIN


class DecideRequest(BaseModel):
    ask_id: str
    allow: bool
    user_id: str = "web"


class AnswerRequest(BaseModel):
    ask_id: str
    text: str = Field(min_length=1, max_length=2_000)
    user_id: str = "web"


class LinkRequest(BaseModel):
    address: str = Field(default="", max_length=2_000)
    key: str = Field(max_length=8_000)


class ChannelRequest(BaseModel):
    name: str = Field(min_length=1, max_length=200)
    user_id: str = "web"


class DraftRequest(BaseModel):
    text: str = Field(max_length=20_000)
    reply_to: int | None = None
    user_id: str = "web"


class ConversationUpdate(BaseModel):
    title: str | None = Field(default=None, max_length=500)
    pinned: bool | None = None
    channel: str | None = None
    user_id: str = "web"


class ReactionRequest(BaseModel):
    reaction: Literal["❤️", "👍", "👎", "😂", "‼️", "❓"] | None = None
    user_id: str = "web"


class NoteRequest(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    text: str = Field(min_length=1, max_length=20_000)
    private: bool = False


class NoteChoice(BaseModel):
    id: str = Field(min_length=1, max_length=500)


class SettingsUpdate(BaseModel):
    values: dict[str, object]


def _route_label(trace: dict | None, fallback: str) -> str:
    """The route that actually ran (the rules may have been overridden)."""
    if trace and trace.get("route"):
        route = trace["route"]
        return f"{route['type']} \u2192 {route['target']}: {route['reason']}"

    return fallback


def _user_id(value: str) -> str:
    value = value.strip()
    return value[:160] or "anonymous"


def _title(message: str) -> str:
    clean = " ".join(message.split())
    return clean[:80] + ("…" if len(clean) > 80 else "")


@lru_cache(maxsize=4)
def _channel_store(db_path: str) -> ChannelStore:
    return ChannelStore(db_path)


def _channels() -> ChannelStore:
    return _channel_store(str(gateway.coordinator.memory.store.db_path))


def _check_channel(channel_id: str, user_id: str) -> str:
    if not _channels().has(channel_id, user_id):
        raise HTTPException(status_code=404, detail="Channel not found.")
    return channel_id


def _conversation_dict(conversation, place=(MAIN, False)) -> dict[str, object]:
    channel, pinned = place
    return {
        "channel": channel,
        "pinned": pinned,
        "id": conversation.id,
        "title": conversation.title,
        "created_at": conversation.created_at.isoformat(),
        "updated_at": conversation.updated_at.isoformat(),
    }


def _message_dict(message, marks=(None, None)) -> dict[str, object]:
    reply_to, reaction = marks
    return {
        "reply_to": reply_to,
        "reaction": reaction,
        "id": message.id,
        "role": message.role,
        "content": message.content,
        "created_at": message.created_at.isoformat(),
    }


def _task_dict(task: Task, channel: str = MAIN) -> dict[str, object]:
    ask = task_manager.ask(task)

    return {
        "channel": channel,
        "ask": ask.shown() if ask else None,
        "id": task.id,
        "goal": task.goal,
        "worker": task.worker,
        "worker_label": task_manager.label(task.worker),
        "state": task.state.value,
        "result": task.result,
        "error": task.error,
        "conversation_id": task.conversation_id,
        "message_id": task.message_id,
        "created_at": task.created_at,
        "updated_at": task.updated_at,
        "steps": [
            {"text": event.text, "created_at": event.created_at}
            for event in task_manager.store.events(task.id, "step")
        ],
    }


def _task_list(user_id: str) -> list[dict[str, object]]:
    """A job is in its chat's channel, or in the one it was started from."""
    chats = _channels().places(user_id)
    alone = _channels().task_places()

    return [
        _task_dict(
            task,
            chats[task.conversation_id][0]
            if task.conversation_id in chats
            else alone.get(task.id, MAIN),
        )
        for task in task_manager.store.list(user_id)
    ]


def _start_from_chat(
    goals: list[str], user_id: str, conversation_id: str
) -> tuple[str, int]:
    """Start the goals of a "/task" message. Returns (answer, message id)."""
    memory = gateway.coordinator.memory
    ready = {name for name, link in links.about().items() if link["connected"]}
    jobs = [(named_worker(goal, ready), without_name(goal) or goal) for goal in goals]
    missing = {name for name, _ in jobs if name not in ready} - {None}

    if not goals:
        answer = "What should I work on? Write it after /task, one job per line."
    elif len(goals) > MAX_GOALS:
        answer = f"I can start up to {MAX_GOALS} jobs from one message."
        jobs = []
    elif not ready and not missing:
        answer = (
            "Nobody can do a job yet. Connect Mika or Hermes under Workers, then send this again."
        )
        jobs = []
    elif missing:
        names = " and ".join(sorted(task_manager.label(name) for name in missing))
        answer = (
            f"{names} {'is' if len(missing) == 1 else 'are'}n't connected, so I started nothing. "
            "Connect under Workers, then send this again."
        )
        jobs = []
    else:
        names = {name: task_manager.label(name) for name, _ in jobs}
        asks = sum(
            permission(goal, names[name]) is not None
            for name, goal in jobs
        )
        who = " and ".join(sorted(names.values()))
        if asks:
            what = "this" if len(jobs) == 1 else f"{asks} of {len(jobs)} jobs"
            answer = f"I need your yes for {what} before {who} can start."
        elif len(jobs) == 1:
            answer = f"{who} has it. You can keep chatting while it runs."
        else:
            answer = f"{who} got {len(jobs)} jobs. You can keep chatting while they run."

    message = memory.add_conversation_message(
        conversation_id, role="assistant", content=answer
    )

    for name, goal in jobs:
        task_manager.start(
            goal,
            worker=name,
            user_id=user_id,
            conversation_id=conversation_id,
            message_id=message.id,
        )

    return answer, message.id


def _sse(payload: dict[str, object]) -> str:
    return f"data: {json.dumps(payload)}\n\n"


def _open_conversation(request: ChatRequest, user_id: str):
    """
    Find or create the conversation, load its recent history, and store the
    new user message. Returns (conversation, history, user message id).

    "Try again" stores nothing yet: the question is already there, and the old
    answer stays until a new one is saved.
    """
    memory = gateway.coordinator.memory
    channels = _channels()

    conversation = None
    if request.conversation_id:
        conversation = memory.get_conversation(
            request.conversation_id,
            user_id,
        )
        if conversation is None:
            raise HTTPException(status_code=404, detail="Conversation not found.")

    earlier = memory.conversation_messages(conversation.id) if conversation else []

    if request.retry_of is not None:
        roles = [item.role for item in earlier[-2:]]
        if roles != ["user", "assistant"] or earlier[-1].id != request.retry_of:
            raise HTTPException(
                status_code=409, detail="Only the newest answer can be tried again."
            )
        question = earlier[-2]
        return conversation, _history(earlier[:-2]), question.id

    quoted = None
    if request.reply_to is not None:
        quoted = next((item for item in earlier if item.id == request.reply_to), None)
        if quoted is None:
            raise HTTPException(status_code=404, detail="That message isn't in this chat.")

    if conversation is None:
        channel = _check_channel(request.channel, user_id)
        conversation = memory.create_conversation(
            user_id,
            title=_title(request.message),
        )
        if channel != MAIN:
            channels.place(conversation.id, channel_id=channel)

    message = memory.add_conversation_message(
        conversation.id,
        role="user",
        content=request.message,
    )

    if quoted:
        channels.mark_reply(message.id, quoted.id)

    return conversation, _history(earlier, quoted), message.id


def _history(messages, quoted=None) -> list[dict[str, str]]:
    """The last few messages. One you reply to comes last, so it's what "it" means."""
    recent = messages[-8:]
    if quoted and (not recent or recent[-1].id != quoted.id):
        recent = [*recent[-7:], quoted]
    return [{"role": item.role, "content": item.content} for item in recent]


def _save_answer(request: ChatRequest, conversation_id: str, answer: str) -> int:
    message = gateway.coordinator.memory.add_conversation_message(
        conversation_id, role="assistant", content=answer
    )
    if request.retry_of is not None:
        _channels().delete_message(request.retry_of, conversation_id)
    return message.id


@app.post("/chat", response_model=ChatResponse, dependencies=_PROTECTED)
def chat(request: ChatRequest) -> ChatResponse:
    user_id = _user_id(request.user_id)

    conversation, history, _ = _open_conversation(request, user_id)

    started = time.perf_counter()

    goals = task_goals(request.message)
    if goals is not None:
        try:
            answer, _ = _start_from_chat(goals, user_id, conversation.id)
        except TaskLimitError as exc:
            raise HTTPException(status_code=429, detail=str(exc)) from exc

        return ChatResponse(
            answer=answer,
            status="complete",
            task_id="task-start",
            agent_name="tasks",
            source=request.source,
            conversation_id=conversation.id,
            elapsed_ms=round((time.perf_counter() - started) * 1000, 2),
            route="task",
        )

    route = gateway.coordinator.describe_route(request.message)

    try:
        result = gateway.handle(
            request.message,
            user_id=user_id,
            source=request.source,
            history=history,
        )
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    except Exception as exc:
        logger.exception("Gateway request failed")
        raise HTTPException(status_code=500, detail=_GATEWAY_ERROR) from exc

    if result.answer:
        _save_answer(request, conversation.id, result.answer)

    return ChatResponse(
        answer=result.answer,
        status=result.status.value,
        task_id=result.task_id,
        agent_name=result.agent_name,
        source=result.source,
        conversation_id=conversation.id,
        elapsed_ms=round((time.perf_counter() - started) * 1000, 2),
        route=_route_label(result.trace, route),
        error=result.error,
        trace=result.trace,
    )


@app.post("/chat/stream", dependencies=_PROTECTED)
async def chat_stream(
    payload: ChatRequest,
    request: Request,
) -> StreamingResponse:
    """Server-sent events: start, token*, then done (or error)."""
    if not payload.message.strip():
        raise HTTPException(status_code=400, detail="Message cannot be empty.")

    user_id = _user_id(payload.user_id)

    conversation, history, question_id = await run_in_threadpool(
        _open_conversation,
        payload,
        user_id,
    )

    started = time.perf_counter()
    cancel = threading.Event()
    goals = task_goals(payload.message)
    route = (
        "task"
        if goals is not None
        else gateway.coordinator.describe_route(payload.message)
    )

    start = {
        "type": "start",
        "conversation_id": conversation.id,
        "user_message_id": question_id,
        "route": route,
    }

    async def task_events():
        """Answer at once; the work carries on after this response ends."""
        yield _sse(start)

        try:
            answer, message_id = await run_in_threadpool(
                _start_from_chat, goals, user_id, conversation.id
            )
        except Exception as exc:
            yield _sse({"type": "error", "detail": str(exc)})
            return

        yield _sse(
            {
                "type": "done",
                "answer": answer,
                "status": "complete",
                "task_id": f"tasks-{message_id}",
                "agent_name": "tasks",
                "conversation_id": conversation.id,
                "message_id": message_id,
                "elapsed_ms": round((time.perf_counter() - started) * 1000, 2),
                "route": route,
                "error": None,
                "trace": None,
            }
        )

    async def events():
        yield _sse(start)

        iterator = gateway.stream(
            payload.message,
            user_id=user_id,
            source=payload.source,
            history=history,
            cancel=cancel,
        )
        finished = object()

        try:
            while True:
                event = await run_in_threadpool(next, iterator, finished)

                if event is finished:
                    break

                if await request.is_disconnected():
                    break

                if event["type"] == "token":
                    yield _sse(event)
                    continue

                response = event["response"]
                message_id = None

                if response.answer:
                    message_id = await run_in_threadpool(
                        _save_answer, payload, conversation.id, response.answer
                    )

                yield _sse(
                    {
                        "type": "done",
                        "answer": response.answer,
                        "status": response.status.value,
                        "task_id": response.task_id,
                        "agent_name": response.agent_name,
                        "conversation_id": conversation.id,
                        "message_id": message_id,
                        "elapsed_ms": round(
                            (time.perf_counter() - started) * 1000,
                            2,
                        ),
                        "route": _route_label(response.trace, route),
                        "error": response.error,
                        "trace": response.trace,
                    }
                )
        except Exception:
            # The details stay in the server log, not in the reply.
            logger.exception("Gateway stream failed")
            yield _sse({"type": "error", "detail": _GATEWAY_ERROR})
        finally:
            # Tells the generation thread to stop at the next token, which
            # also releases the model lock for the next request.
            cancel.set()

    return StreamingResponse(
        events() if goals is None else task_events(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


@app.post("/conversations", dependencies=_PROTECTED)
def create_conversation(
    user_id: str = "web",
    title: str = "New Conversation",
) -> dict[str, object]:
    conversation = gateway.coordinator.memory.create_conversation(
        _user_id(user_id),
        title=title,
    )
    return _conversation_dict(conversation)


@app.get("/conversations", dependencies=_PROTECTED)
def list_conversations(
    user_id: str = "web",
    limit: int = 20,
) -> dict[str, object]:
    owner = _user_id(user_id)
    memory = gateway.coordinator.memory
    places = _channels().places(owner)
    conversations = memory.recent_conversations(
        owner,
        limit=max(1, min(limit, 100)),
    )

    # A pinned chat stays in the list however old it is.
    listed = {conversation.id for conversation in conversations}
    for conversation_id, (_, pinned) in places.items():
        if pinned and conversation_id not in listed:
            conversations.append(memory.get_conversation(conversation_id, owner))

    return {
        "conversations": [
            _conversation_dict(conversation, places.get(conversation.id, (MAIN, False)))
            for conversation in conversations
        ]
    }


@app.patch("/conversations/{conversation_id}", dependencies=_PROTECTED)
def update_conversation(
    conversation_id: str, payload: ConversationUpdate
) -> dict[str, object]:
    """Rename a chat, pin it, or move it to another channel."""
    owner = _user_id(payload.user_id)
    memory = gateway.coordinator.memory
    channels = _channels()

    if memory.get_conversation(conversation_id, owner) is None:
        raise HTTPException(status_code=404, detail="Conversation not found.")

    if payload.title is not None:
        try:
            channels.rename_chat(conversation_id, payload.title, owner)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc

    if payload.channel is not None or payload.pinned is not None:
        if payload.channel is not None:
            _check_channel(payload.channel, owner)
        channels.place(
            conversation_id, channel_id=payload.channel, pinned=payload.pinned
        )
        task_manager.touch()

    return _conversation_dict(
        memory.get_conversation(conversation_id, owner),
        channels.places(owner).get(conversation_id, (MAIN, False)),
    )


@app.patch("/messages/{message_id}", dependencies=_PROTECTED)
def react_to_message(message_id: int, payload: ReactionRequest) -> dict[str, object]:
    if not _channels().react(message_id, payload.reaction, _user_id(payload.user_id)):
        raise HTTPException(status_code=404, detail="Message not found.")
    return {"id": message_id, "reaction": payload.reaction}


def _channel_dict(channel) -> dict[str, object]:
    return {
        "id": channel.id,
        "name": channel.name,
        "draft": channel.draft
        and {"text": channel.draft.text, "reply_to": channel.draft.reply_to},
    }


@app.get("/channels", dependencies=_PROTECTED)
def list_channels(user_id: str = "web") -> dict[str, object]:
    return {
        "channels": [
            _channel_dict(channel) for channel in _channels().list(_user_id(user_id))
        ]
    }


@app.post("/channels", dependencies=_PROTECTED)
def create_channel(payload: ChannelRequest) -> dict[str, object]:
    try:
        channel = _channels().create(payload.name, _user_id(payload.user_id))
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    return _channel_dict(channel)


@app.patch("/channels/{channel_id}", dependencies=_PROTECTED)
def rename_channel(channel_id: str, payload: ChannelRequest) -> dict[str, object]:
    try:
        found = _channels().rename(channel_id, payload.name, _user_id(payload.user_id))
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    if not found:
        raise HTTPException(status_code=404, detail="Channel not found.")
    return {"id": channel_id}


@app.delete("/channels/{channel_id}", dependencies=_PROTECTED)
def delete_channel(channel_id: str, user_id: str = "web") -> dict[str, object]:
    """The channel goes. Its chats and jobs move to the main channel."""
    if not _channels().delete(channel_id, _user_id(user_id)):
        raise HTTPException(status_code=404, detail="Channel not found.")
    task_manager.touch()
    return {"id": channel_id}


# Not counted in the request limit: it's one small write each time you pause,
# and typing must never use up the requests that sending needs.
@app.put(
    "/channels/{channel_id}/draft", dependencies=[Depends(require_local_or_api_key)]
)
def save_draft(channel_id: str, payload: DraftRequest) -> dict[str, object]:
    owner = _user_id(payload.user_id)
    _check_channel(channel_id, owner)
    _channels().save_draft(channel_id, owner, payload.text, payload.reply_to)
    return {"id": channel_id}


@app.get("/conversations/{conversation_id}", dependencies=_PROTECTED)
def get_conversation(
    conversation_id: str,
    user_id: str = "web",
) -> dict[str, object]:
    memory = gateway.coordinator.memory
    conversation = memory.get_conversation(
        conversation_id,
        _user_id(user_id),
    )
    if conversation is None:
        raise HTTPException(status_code=404, detail="Conversation not found.")

    messages = memory.conversation_messages(conversation.id)
    marks = _channels().marks(message.id for message in messages)
    place = _channels().places(_user_id(user_id)).get(conversation.id, (MAIN, False))

    return {
        "conversation": _conversation_dict(conversation, place),
        "messages": [
            _message_dict(message, marks.get(message.id, (None, None)))
            for message in messages
        ],
    }


@app.post("/tasks", dependencies=_PROTECTED)
def create_task(payload: TaskRequest) -> dict[str, object]:
    owner = _user_id(payload.user_id)
    channel = _check_channel(payload.channel, owner)

    try:
        task = task_manager.start(
            payload.goal,
            user_id=owner,
            worker=payload.worker,
        )
    except TaskLimitError as exc:
        raise HTTPException(status_code=429, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc

    _channels().place_task(task.id, channel)
    task_manager.touch()
    return _task_dict(task, channel)


@app.get("/tasks", dependencies=_PROTECTED)
def list_tasks(user_id: str = Query(default="web")) -> dict[str, object]:
    return {"tasks": _task_list(_user_id(user_id))}


@app.get("/tasks/stream", dependencies=_PROTECTED)
async def stream_tasks(
    request: Request,
    user_id: str = Query(default="web"),
) -> StreamingResponse:
    """Server-sent events: the task list now, then again after each change."""
    owner = _user_id(user_id)

    async def events():
        seen = None
        quiet_since = time.monotonic()

        while not await request.is_disconnected():
            version = task_manager.version

            if version != seen:
                seen = version
                quiet_since = time.monotonic()
                tasks = await run_in_threadpool(_task_list, owner)
                yield _sse({"type": "tasks", "tasks": tasks})
            elif time.monotonic() - quiet_since > 15:
                quiet_since = time.monotonic()
                yield ": still here\n\n"

            await asyncio.sleep(0.4)

    return StreamingResponse(
        events(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache"},
    )


@app.post("/tasks/{task_id}/stop", dependencies=_PROTECTED)
def stop_task(
    task_id: str,
    user_id: str = Query(default="web"),
) -> dict[str, object]:
    owner = _user_id(user_id)

    if task_manager.store.get(task_id, owner) is None:
        raise HTTPException(status_code=404, detail="Task not found.")

    # False only means it had already ended; the reply shows how.
    task_manager.stop(task_id)

    return _task_dict(task_manager.store.get(task_id, owner))


def _own_task(task_id: str, user_id: str) -> str:
    if task_manager.store.get(task_id, _user_id(user_id)) is None:
        raise HTTPException(status_code=404, detail="Task not found.")
    return task_id


@app.post("/tasks/{task_id}/decide", dependencies=_PROTECTED)
def decide_task(task_id: str, payload: DecideRequest) -> dict[str, bool]:
    """Your yes or no to the question you saw."""
    try:
        task_manager.decide(
            _own_task(task_id, payload.user_id), payload.ask_id, payload.allow
        )
    except NotOpenError as exc:
        raise HTTPException(status_code=409, detail=str(exc)) from exc
    return {"ok": True}


@app.post("/tasks/{task_id}/answer", dependencies=_PROTECTED)
def answer_task(task_id: str, payload: AnswerRequest) -> dict[str, bool]:
    try:
        task_manager.answer(
            _own_task(task_id, payload.user_id), payload.ask_id, payload.text
        )
    except NotOpenError as exc:
        raise HTTPException(status_code=409, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    return {"ok": True}


@app.post("/tasks/check", dependencies=_PROTECTED)
def check_tasks() -> dict[str, bool]:
    """Look at every open job again now."""
    task_manager.look_again()
    return {"ok": True}


@app.get("/workers", dependencies=_PROTECTED)
def list_workers() -> dict[str, dict[str, object]]:
    """Which outside workers are connected. Never their keys."""
    return links.about()


def _known_link(name: str) -> str:
    if name not in links.about():
        raise HTTPException(status_code=404, detail="SALLY doesn't know that worker.")
    return name


@app.put("/workers/{name}", dependencies=_PROTECTED)
def connect_worker(name: str, payload: LinkRequest) -> dict[str, object]:
    """Tests the address and key, and saves them only if they work."""
    _known_link(name)
    try:
        found = links.connect(name, payload.address, payload.key)
    except WorkerTrouble as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    task_manager.look_again(new_key=name)
    return {"found": found, "workers": links.about()}


@app.post("/workers/{name}/test", dependencies=_PROTECTED)
def test_worker(name: str) -> dict[str, object]:
    link = links.get(_known_link(name))
    if link is None:
        raise HTTPException(status_code=400, detail="It isn't connected yet.")
    try:
        found = link.check()
    except WorkerTrouble as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    task_manager.look_again(new_key=name)
    return {"found": found, "workers": links.about()}


@app.delete("/workers/{name}", dependencies=_PROTECTED)
def disconnect_worker(name: str) -> dict[str, object]:
    if task_manager.busy_with(_known_link(name)):
        raise HTTPException(
            status_code=409,
            detail=f"{task_manager.label(name)} still works on a job. Stop it, or wait for it "
            "to end.",
        )
    links.disconnect(name)
    return {"workers": links.about()}


def _note_dict(note, *, full: bool = False) -> dict[str, object]:
    return {
        "id": note.id,
        "title": note.title,
        "text": note.text if full else note.text[:240],
        "author": note.author,
        "created": note.created,
        "source": note.source,
        "private": note.private,
        "checked": note.checked,
    }


@app.get("/brain", dependencies=_PROTECTED)
def brain_overview(q: str = Query(default="", max_length=300)) -> dict[str, object]:
    # This is the person's own screen, so their private notes are included.
    notes = brain.search(q, private=True) if q.strip() else brain.recent()

    return {
        "folder": str(brain.folder),
        "agents": brain_door.keys.names(),
        "notes": [_note_dict(note) for note in notes],
        "inbox": [_note_dict(note, full=True) for note in brain.inbox()],
    }


@app.get("/brain/note", dependencies=_PROTECTED)
def brain_note(
    id: str = Query(default="", max_length=500),
    link: str = Query(default="", max_length=200),
) -> dict[str, object]:
    try:
        note = brain.find_link(link) if link else brain.get(id)
    except BrainError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc

    if note is None:
        raise HTTPException(status_code=404, detail=f"No note is called “{link}” yet.")

    return _note_dict(note, full=True)


@app.post("/brain/notes", dependencies=_PROTECTED)
def write_note(payload: NoteRequest) -> dict[str, object]:
    try:
        note = brain.add(
            payload.title,
            payload.text,
            author="you",
            checked=True,
            private=payload.private,
        )
    except BrainError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc

    return _note_dict(note, full=True)


@app.post("/brain/accept", dependencies=_PROTECTED)
def accept_note(payload: NoteChoice) -> dict[str, object]:
    try:
        return _note_dict(brain.accept(payload.id), full=True)
    except BrainError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc


@app.post("/brain/refuse", dependencies=_PROTECTED)
def refuse_note(payload: NoteChoice) -> dict[str, str]:
    try:
        brain.refuse(payload.id)
    except BrainError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc

    return {"status": "refused"}


# Before the web app's catch-all page route, which would hide it.
app.router.routes.append(Route("/mcp", endpoint=brain_door))


@app.get("/help", dependencies=_PROTECTED)
def help_page() -> dict[str, object]:
    from core.help import help_topics

    return help_topics(gateway.coordinator.runtime.tools)


@app.get("/settings", dependencies=_PROTECTED)
def get_settings() -> dict[str, object]:
    from core import settings_schema
    from core.config import settings

    return settings_schema.describe(settings)


@app.put("/settings", dependencies=_PROTECTED)
def update_settings(payload: SettingsUpdate) -> dict[str, object]:
    from core import settings_schema
    from core.config import settings

    try:
        clean = settings_schema.validate(payload.values)
        settings_schema.write_env(clean)
    except settings_schema.SettingsError as exc:
        raise HTTPException(
            status_code=422,
            detail={"message": "Some settings were not saved.", "errors": exc.errors},
        ) from exc

    return {"saved": sorted(clean), **settings_schema.describe(settings)}


@app.post("/settings/restart", dependencies=_PROTECTED)
def restart_sally() -> dict[str, str]:
    from core import settings_schema

    settings_schema.restart_process()

    return {"status": "restarting"}


@app.delete("/conversations/{conversation_id}", dependencies=_PROTECTED)
def delete_conversation(
    conversation_id: str,
    user_id: str = "web",
) -> dict[str, str]:
    deleted = gateway.coordinator.memory.delete_conversation(
        conversation_id,
        _user_id(user_id),
    )
    if not deleted:
        raise HTTPException(status_code=404, detail="Conversation not found.")

    return {"status": "deleted"}


@app.get("/tools", dependencies=_PROTECTED)
def tools() -> dict[str, object]:
    registry = gateway.coordinator.runtime.tools
    return {
        "tools": [
            {
                "name": name,
                "description": registry.metadata(name).description,
                "safety": registry.metadata(name).safety,
                "requires_inference": registry.requires_inference(name),
            }
            for name in registry.names()
        ]
    }


def _model_path_exists() -> bool:
    model_path = Path(settings.llm.model_path)
    if not model_path.is_absolute():
        model_path = ROOT / model_path
    return model_path.exists()


@app.get("/health")
def health() -> dict[str, object]:
    return {
        "status": "ok",
        "name": settings.sally.name,
        "version": settings.sally.version,
        "web_dist": WEB_DIST.exists(),
        "model_exists": _model_path_exists(),
        "web_port": WEB_PORT,
    }


@app.get("/system/stats", dependencies=_PROTECTED)
def system_stats() -> dict[str, object]:
    vm = psutil.virtual_memory()
    disk = psutil.disk_usage(str(ROOT))
    db_path = Path(settings.memory.db_path)
    if not db_path.is_absolute():
        db_path = ROOT / db_path

    db_size_mb = (
        db_path.stat().st_size / (1024 * 1024)
        if db_path.exists()
        else 0.0
    )

    return {
        "ram_percent": vm.percent,
        "ram_used_gb": round(vm.used / (1024**3), 2),
        "ram_total_gb": round(vm.total / (1024**3), 2),
        "cpu_percent": psutil.cpu_percent(interval=None),
        "disk_percent": disk.percent,
        "disk_used_gb": round(disk.used / (1024**3), 2),
        "disk_total_gb": round(disk.total / (1024**3), 2),
        "memory_db_mb": round(db_size_mb, 2),
        "memory_db_path": str(db_path),
        "model": settings.llm.model_path,
        "model_exists": _model_path_exists(),
        "context_tokens": settings.llm.n_ctx,
        "web_port": WEB_PORT,
    }


@app.get("/memory", dependencies=_PROTECTED)
def memory_search(
    q: str,
    limit: int = 5,
) -> dict[str, object]:
    query = q.strip()
    if not query:
        raise HTTPException(status_code=400, detail="Query cannot be empty.")

    memories = gateway.coordinator.memory.search(
        query,
        limit=max(1, min(limit, 50)),
    )

    return {
        "query": query,
        "results": [
            {
                "id": memory.id,
                "content": memory.content,
                "type": memory.memory_type.value,
                "importance": memory.importance,
                "created_at": memory.created_at.isoformat(),
            }
            for memory in memories
        ],
    }


@app.get("/memory/recent", dependencies=_PROTECTED)
def recent_memory(limit: int = 20) -> dict[str, object]:
    memories = gateway.coordinator.memory.recent(
        limit=max(1, min(limit, 100)),
    )
    return {
        "results": [
            {
                "id": memory.id,
                "content": memory.content,
                "type": memory.memory_type.value,
                "importance": memory.importance,
                "created_at": memory.created_at.isoformat(),
            }
            for memory in memories
        ]
    }


@app.delete("/memory/{memory_id}", dependencies=_PROTECTED)
def forget_memory(memory_id: str) -> dict[str, str]:
    if not gateway.coordinator.memory.forget(memory_id):
        raise HTTPException(status_code=404, detail="Memory not found.")

    return {"status": "deleted"}


@app.get("/webhooks/whatsapp")
def whatsapp_webhook_verify(
    mode: str | None = Query(default=None, alias="hub.mode"),
    verify_token: str | None = Query(default=None, alias="hub.verify_token"),
    challenge: str | None = Query(default=None, alias="hub.challenge"),
) -> str:
    try:
        return whatsapp_gateway.verify_webhook(mode, verify_token, challenge)
    except RuntimeError as exc:
        raise HTTPException(status_code=503, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc


@app.post("/webhooks/whatsapp")
async def whatsapp_webhook(
    request: Request,
    background_tasks: BackgroundTasks,
) -> dict[str, object]:
    body = await request.body()
    if not whatsapp_gateway.verify_signature(
        body,
        request.headers.get("X-Hub-Signature-256"),
    ):
        raise HTTPException(status_code=403, detail="Invalid WhatsApp webhook signature.")

    payload = await request.json()
    messages = whatsapp_gateway.extract_messages(payload)

    for message in messages:
        background_tasks.add_task(whatsapp_gateway.process_message, message)

    return {"status": "ok", "messages_queued": len(messages)}


if WEB_DIST.exists():
    assets_dir = WEB_DIST / "assets"
    if assets_dir.exists():
        app.mount("/assets", StaticFiles(directory=assets_dir), name="assets")

    @app.get("/", response_class=HTMLResponse)
    def home() -> FileResponse:
        return FileResponse(WEB_DIST / "index.html")

    _WEB_ROOT = os.path.realpath(WEB_DIST)

    @app.get("/{path:path}", response_class=HTMLResponse)
    def spa(path: str) -> FileResponse:
        # Reject anything that escapes the web/dist directory (path
        # traversal via "..", absolute paths, symlink tricks, etc.)
        # instead of trusting the client-supplied path.
        candidate = os.path.realpath(os.path.join(_WEB_ROOT, path))

        if candidate.startswith(_WEB_ROOT + os.sep) and os.path.isfile(candidate):
            return FileResponse(candidate)

        return FileResponse(WEB_DIST / "index.html")
else:
    @app.get("/", response_class=HTMLResponse)
    def home() -> str:
        return (
            "<h1>SALLY Gateway</h1>"
            "<p>Web build not found. Run "
            "<code>cd web && npm run build</code>.</p>"
        )
