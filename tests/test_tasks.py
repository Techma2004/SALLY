import time

import pytest
from fastapi.testclient import TestClient

from core.gateway import web
from core.gateway.gateway import Gateway
from core.memory import MemoryManager, MemoryStore
from core.tasks import (
    PracticeWorker,
    TaskLimitError,
    TaskManager,
    TaskState,
    TaskStore,
    task_goals,
)
from core.tasks import manager as manager_module


def wait_for(check, timeout=5.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if check():
            return
        time.sleep(0.01)
    raise AssertionError("timed out")


def make(tmp_path, worker=None, slots=4):
    store = TaskStore(tmp_path / "tasks.db")
    return TaskManager(store, [worker or PracticeWorker(delay_s=0)], slots=slots)


def state(manager, task):
    return manager.store.get(task.id).state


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


def test_task_runs_and_saves_every_step(tmp_path):
    manager = make(tmp_path)
    task = manager.start("count", user_id="u")
    wait_for(lambda: state(manager, task) is TaskState.DONE)

    assert len(manager.store.events(task.id, "step")) == 10
    assert "practice" in manager.store.get(task.id).result
    assert [e.text for e in manager.store.events(task.id, "state")] == [
        "queued",
        "running",
        "done",
    ]


def test_stop_really_stops(tmp_path):
    manager = make(tmp_path, PracticeWorker(delay_s=0.05))
    task = manager.start("count", user_id="u")
    wait_for(lambda: manager.store.events(task.id, "step"))

    assert manager.stop(task.id)
    wait_for(lambda: state(manager, task) is TaskState.STOPPED)
    steps = len(manager.store.events(task.id, "step"))
    time.sleep(0.15)

    assert len(manager.store.events(task.id, "step")) == steps < 10
    assert not manager.stop(task.id)


def test_slots_limit_running_tasks_and_a_queued_task_can_stop(tmp_path):
    manager = make(tmp_path, PracticeWorker(delay_s=30), slots=1)
    first = manager.start("a", user_id="u")
    wait_for(lambda: state(manager, first) is TaskState.RUNNING)
    second = manager.start("b", user_id="u")
    time.sleep(0.05)

    assert state(manager, second) is TaskState.QUEUED
    manager.stop(second.id)
    wait_for(lambda: state(manager, second) is TaskState.STOPPED)
    manager.stop(first.id)
    wait_for(lambda: state(manager, first) is TaskState.STOPPED)


def test_practice_task_continues_after_a_restart(tmp_path):
    store = TaskStore(tmp_path / "tasks.db")
    task = store.create("count", user_id="u", worker="practice")
    store.move(task.id, TaskState.RUNNING, only_from=(TaskState.QUEUED,))
    for number in range(1, 5):
        store.add_step(task.id, f"Counted {number} of 10")

    manager = make(tmp_path)  # a new process opening the same file
    manager.recover()
    wait_for(lambda: state(manager, task) is TaskState.DONE)

    texts = [event.text for event in store.events(task.id, "step")]
    assert texts == [f"Counted {number} of 10" for number in range(1, 11)]


def test_work_that_may_have_reached_the_world_is_never_repeated(tmp_path):
    class Phone(PracticeWorker):
        name = "phone"
        resumable = False

    store = TaskStore(tmp_path / "tasks.db")
    task = store.create("send it", user_id="u", worker="phone")
    store.move(task.id, TaskState.RUNNING, only_from=(TaskState.QUEUED,))

    manager = make(tmp_path, Phone(delay_s=0))
    manager.recover()

    assert state(manager, task) is TaskState.UNKNOWN
    assert store.events(task.id, "step") == []


def test_a_crashing_worker_fails_its_own_task_only(tmp_path):
    class Broken(PracticeWorker):
        def run(self, task_id, goal, *, steps_done, stop):
            if goal == "bad":
                raise RuntimeError("no signal")
            return (yield from super().run(task_id, goal, steps_done=steps_done, stop=stop))

    manager = make(tmp_path, Broken(delay_s=0), slots=1)
    bad = manager.start("bad", user_id="u")
    good = manager.start("good", user_id="u")
    wait_for(lambda: state(manager, good) is TaskState.DONE)

    assert state(manager, bad) is TaskState.FAILED
    assert manager.store.get(bad.id).error == "no signal"


def test_unfinished_tasks_are_capped(tmp_path, monkeypatch):
    monkeypatch.setattr(manager_module, "MAX_ACTIVE", 1)
    manager = make(tmp_path, PracticeWorker(delay_s=30))
    task = manager.start("a", user_id="u")

    with pytest.raises(TaskLimitError):
        manager.start("b", user_id="u")

    manager.stop(task.id)


@pytest.fixture
def client(tmp_path, monkeypatch):
    memory = MemoryManager(store=MemoryStore(db_path=str(tmp_path / "web.db")))
    from core.agent import Coordinator

    monkeypatch.setattr(web, "gateway", Gateway(Coordinator(memory=memory)))
    monkeypatch.setattr(web, "task_manager", make(tmp_path))
    return TestClient(web.app, client=("127.0.0.1", 5000))


def test_chat_starts_tasks_without_the_model(client):
    reply = client.post(
        "/chat/stream", json={"message": "/task\none\ntwo", "user_id": "me"}
    ).text
    assert "Started 2 jobs" in reply

    tasks = client.get("/tasks", params={"user_id": "me"}).json()["tasks"]
    assert {task["goal"] for task in tasks} == {"one", "two"}

    conversation = tasks[0]["conversation_id"]
    messages = client.get(
        f"/conversations/{conversation}", params={"user_id": "me"}
    ).json()["messages"]
    assert messages[-1]["id"] == tasks[0]["message_id"]


def test_one_person_cannot_see_or_stop_anothers_task(client):
    task = client.post("/tasks", json={"goal": "x", "user_id": "me"}).json()

    assert client.get("/tasks", params={"user_id": "you"}).json()["tasks"] == []
    url = f"/tasks/{task['id']}/stop"
    assert client.post(url, params={"user_id": "you"}).status_code == 404
    assert client.post(url, params={"user_id": "me"}).status_code == 200


def test_tasks_need_the_same_access_as_chat(client):
    outside = TestClient(web.app, client=("203.0.113.9", 5000))
    assert outside.get("/tasks").status_code == 403
