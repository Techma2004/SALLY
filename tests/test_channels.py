import json
import sqlite3

import pytest
from fastapi.testclient import TestClient

from core.agent.types import AgentResult, AgentStatus
from core.chats import MAIN, ChannelStore
from core.gateway import web
from core.gateway.gateway import Gateway
from core.memory import MemoryManager, MemoryStore
from core.tasks import TaskManager, TaskStore
from standins import Connected, Working


class EchoCoordinator:
    def __init__(self, memory):
        self.memory = memory
        self.histories = []
        self.fail = False

    def describe_route(self, objective):
        return "chat → conversation"

    def run(self, objective, *, context=None, history=None):
        if self.fail:
            raise RuntimeError("the model is asleep")
        self.histories.append(history)
        return AgentResult(
            task_id="t",
            agent_name="conversation",
            status=AgentStatus.COMPLETE,
            output=f"answer {len(self.histories)}",
            steps=1,
            history=[],
        )

    def stream(self, objective, *, context=None, history=None, cancel=None):
        yield {"type": "final", "result": self.run(objective, history=history)}


@pytest.fixture
def open_sally(tmp_path, monkeypatch):
    """Opens Sally on the same files each time, like a restart."""

    def start():
        path = tmp_path / "sally.db"
        memory = MemoryManager(store=MemoryStore(db_path=str(path)))
        coordinator = EchoCoordinator(memory)
        web._channel_store.cache_clear()
        monkeypatch.setattr(web, "gateway", Gateway(coordinator=coordinator))
        links = Connected(mika=Working())
        monkeypatch.setattr(web, "links", links)
        monkeypatch.setattr(web, "task_manager", TaskManager(TaskStore(path), links))
        client = TestClient(web.app, client=("127.0.0.1", 5000))
        client.coordinator = coordinator
        return client

    yield start
    web._channel_store.cache_clear()


def say(client, message, **extra):
    return client.post("/chat", json={"message": message, **extra}).json()


def messages(client, chat):
    return client.get(f"/conversations/{chat}").json()["messages"]


def chats(client):
    found = client.get("/conversations").json()["conversations"]
    return {item["id"]: item for item in found}


def test_chats_from_before_channels_land_in_main(open_sally, tmp_path):
    store = MemoryStore(db_path=str(tmp_path / "sally.db"))
    old = store.create_conversation("web", title="Before channels")
    store.add_conversation_message(old.id, role="user", content="Hello")
    with sqlite3.connect(tmp_path / "sally.db") as connection:
        before = connection.execute("SELECT sql FROM sqlite_master WHERE name = 'conversations'").fetchone()

    client = open_sally()

    assert chats(client)[old.id]["channel"] == MAIN
    assert chats(client)[old.id]["pinned"] is False
    assert messages(client, old.id)[0]["content"] == "Hello"
    say(client, "Still here", conversation_id=old.id)
    assert len(messages(client, old.id)) == 3
    with sqlite3.connect(tmp_path / "sally.db") as connection:
        after = connection.execute("SELECT sql FROM sqlite_master WHERE name = 'conversations'").fetchone()
    assert after == before


def test_everything_survives_a_restart(open_sally):
    client = open_sally()
    channel = client.post("/channels", json={"name": "  Final   year "}).json()
    assert channel["name"] == "Final year"

    chat = say(client, "First", channel=channel["id"])["conversation_id"]
    answer = messages(client, chat)[1]["id"]
    say(client, "About that", conversation_id=chat, reply_to=answer)
    client.patch(f"/messages/{answer}", json={"reaction": "👍"})
    client.patch(f"/conversations/{chat}", json={"pinned": True, "title": "Plans"})
    client.put(
        f"/channels/{channel['id']}/draft", json={"text": "Not sent", "reply_to": answer}
    )

    client = open_sally()

    assert [item["name"] for item in client.get("/channels").json()["channels"]] == [
        "Main",
        "Final year",
    ]
    assert client.get("/channels").json()["channels"][1]["draft"] == {
        "text": "Not sent",
        "reply_to": answer,
    }
    saved = chats(client)[chat]
    assert (saved["title"], saved["pinned"], saved["channel"]) == (
        "Plans",
        True,
        channel["id"],
    )
    shown = messages(client, chat)
    assert shown[1]["reaction"] == "👍"
    assert shown[2]["reply_to"] == answer


def test_the_model_reads_the_message_you_reply_to_last(open_sally):
    client = open_sally()
    chat = say(client, "One")["conversation_id"]
    first = messages(client, chat)[1]["id"]
    say(client, "Two", conversation_id=chat)
    say(client, "Explain", conversation_id=chat, reply_to=first)

    assert client.coordinator.histories[-1][-1] == {
        "role": "assistant",
        "content": "answer 1",
    }


def test_a_reply_must_be_in_the_same_chat(open_sally):
    client = open_sally()
    one = say(client, "One")["conversation_id"]
    other = say(client, "Two")["conversation_id"]
    elsewhere = messages(client, one)[0]["id"]

    refused = client.post(
        "/chat",
        json={"message": "Hm", "conversation_id": other, "reply_to": elsewhere},
    )
    assert refused.status_code == 404
    assert len(messages(client, other)) == 2


def test_try_again_replaces_the_answer_only_when_a_new_one_is_saved(open_sally):
    client = open_sally()
    chat = say(client, "Question")["conversation_id"]
    question, old = messages(client, chat)

    client.coordinator.fail = True
    broken = client.post(
        "/chat",
        json={"message": "Question", "conversation_id": chat, "retry_of": old["id"]},
    )
    assert broken.status_code == 500
    assert messages(client, chat) == [question, old]

    client.coordinator.fail = False
    with client.stream(
        "POST",
        "/chat/stream",
        json={"message": "Question", "conversation_id": chat, "retry_of": old["id"]},
    ) as response:
        events = [json.loads(line[6:]) for line in response.iter_lines() if line]

    now = messages(client, chat)
    assert [item["content"] for item in now] == ["Question", "answer 2"]
    assert events[0]["user_message_id"] == question["id"]
    assert events[-1]["message_id"] == now[1]["id"]
    assert client.coordinator.histories[-1] == []

    say(client, "Next", conversation_id=chat)
    late = client.post(
        "/chat",
        json={"message": "x", "conversation_id": chat, "retry_of": now[1]["id"]},
    )
    assert late.status_code == 409


def test_deleting_a_channel_keeps_its_chats_and_jobs(open_sally):
    client = open_sally()
    channel = client.post("/channels", json={"name": "Lab"}).json()["id"]
    chat = say(client, "In the lab", channel=channel)["conversation_id"]
    say(client, "/task Find a train", conversation_id=chat)
    client.post("/tasks", json={"goal": "Alone", "worker": "mika", "channel": channel})
    client.put(f"/channels/{channel}/draft", json={"text": "Hm"})

    tasks = client.get("/tasks").json()["tasks"]
    assert {task["goal"]: task["channel"] for task in tasks} == {
        "Alone": channel,
        "Find a train": channel,
    }

    assert client.delete(f"/channels/{channel}").status_code == 200
    assert chats(client)[chat]["channel"] == MAIN
    assert {task["channel"] for task in client.get("/tasks").json()["tasks"]} == {MAIN}
    assert len(client.get("/channels").json()["channels"]) == 1
    assert client.delete(f"/channels/{MAIN}").status_code == 404


def test_deleting_a_chat_takes_its_marks_with_it(open_sally, tmp_path):
    client = open_sally()
    chat = say(client, "One")["conversation_id"]
    answer = messages(client, chat)[1]["id"]
    client.patch(f"/messages/{answer}", json={"reaction": "❤️"})
    client.patch(f"/conversations/{chat}", json={"pinned": True})
    client.delete(f"/conversations/{chat}")

    with sqlite3.connect(tmp_path / "sally.db") as connection:
        for table in ("message_marks", "conversation_places"):
            assert connection.execute(f"SELECT COUNT(*) FROM {table}").fetchone() == (0,)


def test_one_person_cannot_touch_anothers_things(open_sally):
    client = open_sally()
    mine = client.post("/channels", json={"name": "Mine"}).json()["id"]
    chat = say(client, "Hello")["conversation_id"]
    answer = messages(client, chat)[1]["id"]
    other = {"user_id": "someone-else"}

    assert client.patch(f"/channels/{mine}", json={"name": "x", **other}).status_code == 404
    assert client.delete(f"/channels/{mine}?user_id=someone-else").status_code == 404
    assert client.put(f"/channels/{mine}/draft", json={"text": "x", **other}).status_code == 404
    assert client.patch(f"/messages/{answer}", json={"reaction": "👍", **other}).status_code == 404
    assert client.patch(f"/conversations/{chat}", json={"pinned": True, **other}).status_code == 404
    assert client.post("/tasks", json={"goal": "x", "worker": "mika", "channel": mine, **other}).status_code == 404


def test_names_drafts_and_reactions_are_checked(open_sally):
    client = open_sally()
    assert client.post("/channels", json={"name": "   "}).status_code == 400
    assert client.post("/chat", json={"message": "x", "channel": "nowhere"}).status_code == 404

    client.put("/channels/main/draft", json={"text": "Half a"})
    client.put("/channels/main/draft", json={"text": "  "})
    assert client.get("/channels").json()["channels"][0]["draft"] is None

    chat = say(client, "Hello")["conversation_id"]
    answer = messages(client, chat)[1]["id"]
    assert client.patch(f"/messages/{answer}", json={"reaction": "<b>"}).status_code == 422
    client.patch(f"/messages/{answer}", json={"reaction": "👍"})
    client.patch(f"/messages/{answer}", json={"reaction": None})
    assert messages(client, chat)[1]["reaction"] is None
    assert client.patch(f"/conversations/{chat}", json={"title": " "}).status_code == 400


def test_a_pinned_chat_stays_listed_when_it_is_old(open_sally):
    client = open_sally()
    old = say(client, "Old")["conversation_id"]
    client.patch(f"/conversations/{old}", json={"pinned": True})
    for number in range(3):
        say(client, f"New {number}")

    listed = client.get("/conversations?limit=2").json()["conversations"]
    assert old in {item["id"] for item in listed}
    assert ChannelStore(client.coordinator.memory.store.db_path).pinned("web") == [old]
