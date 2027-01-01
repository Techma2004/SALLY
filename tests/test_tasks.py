import pytest
from fastapi.testclient import TestClient

from core.gateway import web
from core.gateway.gateway import Gateway
from core.memory import MemoryManager, MemoryStore
from core.tasks import TaskLimitError, TaskManager, TaskState, TaskStore, task_goals
from core.tasks import manager as manager_module
from standins import Connected, Working


def make(tmp_path):
    return TaskManager(TaskStore(tmp_path / "tasks.db"), Connected(mika=Working()))


@pytest.mark.parametrize(
    ("message", "goals"),
    [
        ("/task tidy my notes", ["tidy my notes"]),
        ("/task\n- one\n- two", ["one", "two"]),
        ("Start a task to tidy my notes", ["tidy my notes"]),
        ("/task", []),
        ("What is a task?", None),
        ("/taskbar is ugly", None),
        ("How do I start a business?", None),
    ],
)
def test_only_explicit_requests_become_tasks(message, goals):
    assert task_goals(message) == goals


def test_unfinished_tasks_are_capped(tmp_path, monkeypatch):
    monkeypatch.setattr(manager_module, "MAX_ACTIVE", 1)
    manager = make(tmp_path)
    # A job that waits for your yes counts too.
    task = manager.start("Call Dad", user_id="u", worker="mika")

    with pytest.raises(TaskLimitError):
        manager.start("Find a train", user_id="u", worker="mika")

    assert manager.stop(task.id)
    assert manager.store.get(task.id).state is TaskState.STOPPED


def test_a_job_of_the_old_practice_worker_is_closed(tmp_path):
    store = TaskStore(tmp_path / "tasks.db")
    task = store.create("count", user_id="u", worker="practice")
    store.move(task.id, TaskState.RUNNING, only_from=(TaskState.QUEUED,))
    manager = make(tmp_path)
    manager.recover()

    assert store.get(task.id).state is TaskState.STOPPED
    assert manager.label("practice") == "Practice"
    with pytest.raises(ValueError, match="Unknown worker"):
        manager.start("count", user_id="u", worker="practice")


@pytest.fixture
def client(tmp_path, monkeypatch):
    memory = MemoryManager(store=MemoryStore(db_path=str(tmp_path / "web.db")))
    from core.agent import Coordinator

    monkeypatch.setattr(web, "gateway", Gateway(Coordinator(memory=memory)))
    manager = make(tmp_path)
    monkeypatch.setattr(web, "task_manager", manager)
    monkeypatch.setattr(web, "links", manager.links)
    return TestClient(web.app, client=("127.0.0.1", 5000))


def test_chat_starts_tasks_without_the_model(client):
    reply = client.post(
        "/chat/stream", json={"message": "/task\nFind one\nFind two", "user_id": "me"}
    ).text
    assert "Mika got 2 jobs" in reply

    tasks = client.get("/tasks", params={"user_id": "me"}).json()["tasks"]
    assert {task["goal"] for task in tasks} == {"Find one", "Find two"}

    conversation = tasks[0]["conversation_id"]
    messages = client.get(
        f"/conversations/{conversation}", params={"user_id": "me"}
    ).json()["messages"]
    assert messages[-1]["id"] == tasks[0]["message_id"]


def test_one_person_cannot_see_or_stop_anothers_task(client):
    task = client.post("/tasks", json={"goal": "x", "worker": "mika", "user_id": "me"}).json()

    assert client.get("/tasks", params={"user_id": "you"}).json()["tasks"] == []
    url = f"/tasks/{task['id']}/stop"
    assert client.post(url, params={"user_id": "you"}).status_code == 404
    assert client.post(url, params={"user_id": "me"}).status_code == 200


def test_tasks_need_the_same_access_as_chat(client):
    outside = TestClient(web.app, client=("203.0.113.9", 5000))
    assert outside.get("/tasks").status_code == 403
