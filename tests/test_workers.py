"""Mika and Hermes, each played by a small stand-in on this PC.

The stand-ins follow what was read in Mika's and Hermes's own code. They don't
prove that the real ones behave the same.
"""

import json
import re
import stat
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest
from fastapi.testclient import TestClient

from core.gateway import web
from core.gateway.gateway import Gateway
from core.memory import MemoryManager, MemoryStore
from core.tasks import NotOpenError, TaskManager, TaskState, TaskStore
from core.tasks import follow
from core.workers import Hermes, Links, Mika, WorkerTrouble, brief, named_worker, without_name
from core.workers.calls import address_in, key_in
from core.workers.gate import Risk, risks

KEY = "stand-in-key-0123456789"


class StandIn:
    """Keeps jobs like the real worker. ``on(method, path, body, headers)`` answers."""

    def __init__(self):
        self.jobs: dict[str, dict] = {}
        self.got: list[tuple[str, str, dict]] = []
        self.lose = 0  # Take this many jobs, but cut the line before answering.
        self.down = False
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def _serve(self):
                size = int(self.headers.get("Content-Length") or 0)
                body = json.loads(self.rfile.read(size) or b"{}")
                if outer.down:
                    self.connection.close()
                    return
                if self.headers.get("Authorization") != f"Bearer {KEY}":
                    return self._say(401, {"error": {"message": "no"}})
                outer.got.append((self.command, self.path, body))
                answer = outer.on(self.command, self.path, body, self.headers)
                if isinstance(answer, str):
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream")
                    self.end_headers()
                    self.wfile.write(answer.encode())
                    return
                if self.command == "POST" and outer.lose:
                    outer.lose -= 1
                    self.connection.close()
                    return
                self._say(*answer)

            do_GET = do_POST = _serve

            def _say(self, status, data):
                raw = json.dumps(data).encode()
                self.send_response(status)
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.address = f"http://127.0.0.1:{self.server.server_port}"

    def posts(self, ending):
        return [body for method, path, body in self.got if method == "POST" and path.endswith(ending)]


class MikaStandIn(StandIn):
    def on(self, method, path, body, headers):
        if path == "/api/v1":
            return 200, {
                "api_version": 1, "server_version": "9.9", "capabilities": ["task_recovery"],
            }
        if path == "/api/v1/tasks":
            self.jobs.setdefault(
                body["request_id"], {"status": "running", "progress": "web_search", "goal": body["goal"]}
            )
            return 200, {"task_id": body["request_id"]}
        _, _, _, _, job, *rest = path.split("/")
        if job not in self.jobs:
            return 404, {"error": {"message": "no such task"}}
        if rest == ["answer"]:
            self.jobs[job] = {"status": "done", "answer": f"You said {body['text']}."}
        if rest == ["cancel"]:
            self.jobs[job] = {"status": "cancelled"}
        return 200, self.jobs[job]


class HermesStandIn(StandIn):
    events = ""
    full = 0

    def on(self, method, path, body, headers):
        if path == "/v1/capabilities":
            return 200, {
                "platform": "hermes-agent", "model": "hermes",
                "features": {
                    "run_submission": True, "runs_idempotency": {"supported": True, "durable": True},
                },
            }
        if path == "/v1/runs":
            if self.full:
                self.full -= 1
                return 429, {"error": {"message": "Too many concurrent runs"}}
            run = f"run_{headers['Idempotency-Key']}"
            new = run not in self.jobs
            self.jobs.setdefault(run, {"status": "running", "input": body["input"]})
            return 202, {"run_id": run, "status": "queued", "replayed": not new}
        job = path.split("/")[3]
        if "/events" in path:
            return self.events
        if path.endswith("/stop"):
            self.jobs[job] = {"status": "cancelled"}
        if path.endswith("/approval"):
            if set(body) != {"request_id", "execution_generation", "choice"}:
                return 409, {"error": {"message": "invalid_params"}}
            self.jobs[job] = {"status": "completed", "output": f"It was {body['choice']}."}
        if path.endswith("/clarify"):
            self.jobs[job] = {"status": "completed", "output": f"You chose {body['answer']}."}
        return 200, self.jobs[job]


@pytest.fixture(autouse=True)
def quick(monkeypatch):
    follow._quiet_until.clear()
    monkeypatch.setattr("core.workers.hermes._LISTEN_S", 0.1)


@pytest.fixture
def mika():
    stand_in = MikaStandIn()
    yield stand_in
    stand_in.server.shutdown()


@pytest.fixture
def hermes():
    stand_in = HermesStandIn()
    yield stand_in
    stand_in.server.shutdown()


def manager(tmp_path, mika=None, hermes=None):
    links = {}
    if mika:
        links["mika"] = Mika(mika.address, KEY)
    if hermes:
        links["hermes"] = Hermes(hermes.address, KEY)
    return TaskManager(TaskStore(tmp_path / "t.db"), links)


def until(check, timeout=12.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if found := check():
            return found
        time.sleep(0.02)
    raise AssertionError("timed out")


def reach(tasks, task, state):
    return until(lambda: (now := tasks.store.get(task.id)).state is state and now)


def steps(tasks, task):
    return [event.text for event in tasks.store.events(task.id, "step")]


LOOK = "Find the newest Debian version"


# ---------- permission ----------


@pytest.mark.parametrize(
    "goal",
    [
        LOOK,
        "Please search the web for the newest Debian version",
        "List the files in my Downloads folder with their sizes",
        "can you check how much storage is free",
        "Hermes, summarise https://example.com/news",
    ],
)
def test_looking_something_up_needs_no_yes(goal):
    assert risks(goal) == []


@pytest.mark.parametrize(
    ("goal", "risk"),
    [
        ("Find Ada's number and text her hello", Risk.REACH),
        ("check my mail and reply to the lecturer", Risk.REACH),
        ("Buy 1 GB of data", Risk.PAY),
        ("Call Dad", Risk.CALL),
        ("DELETE the old screenshots", Risk.DELETE),
        ("Look in Downloads and rm the big ones", Risk.DELETE),
        ("Install Firefox", Risk.INSTALL),
        ("check my code and push it", Risk.REACH),
        ("Check what runs and kill it", Risk.UNSURE),
        ("Sort out my desktop", Risk.UNSURE),
        ("WhatsApp", Risk.UNSURE),
    ],
)
def test_anything_else_asks_first(goal, risk):
    assert risk in risks(goal)


def test_nothing_is_sent_before_your_yes(tmp_path, hermes):
    tasks = manager(tmp_path, hermes=hermes)
    task = tasks.start("Delete the old logs", user_id="u", worker="hermes")
    ask = tasks.ask(tasks.store.get(task.id))
    time.sleep(0.3)

    assert ask.quote == "Delete the old logs" and "gone for good" in ask.effect
    assert hermes.got == []

    with pytest.raises(NotOpenError):
        tasks.decide(task.id, "another question", True)
    tasks.decide(task.id, ask.id, True)
    until(lambda: hermes.posts("/v1/runs"))

    assert hermes.posts("/v1/runs") == [
        {"input": brief("Delete the old logs", allowed=True)}
    ]
    with pytest.raises(NotOpenError):
        tasks.decide(task.id, ask.id, True)


def test_a_refused_job_sends_nothing(tmp_path, mika):
    tasks = manager(tmp_path, mika)
    task = tasks.start("Text Ada hello", user_id="u", worker="mika")
    tasks.decide(task.id, tasks.ask(tasks.store.get(task.id)).id, False)

    assert reach(tasks, task, TaskState.STOPPED).result == "You refused, so nothing was sent."
    assert mika.got == []


def test_a_question_survives_a_restart(tmp_path, mika):
    task = manager(tmp_path, mika).start("Text Ada hello", user_id="u", worker="mika")
    again = manager(tmp_path, mika)
    again.recover()
    time.sleep(0.2)

    assert again.ask(again.store.get(task.id)).kind == "start"
    assert mika.got == []


# ---------- following a job ----------


def test_mika_asks_you_and_gets_your_words(tmp_path, mika):
    tasks = manager(tmp_path, mika)
    task = tasks.start(LOOK, user_id="u", worker="mika")
    until(lambda: steps(tasks, task))
    mika.jobs[task.id] = {"status": "waiting_for_answer", "question": "Which one?", "options": ["A"]}

    ask = tasks.ask(reach(tasks, task, TaskState.ASKING))
    assert (ask.quote, ask.options) == ("Which one?", ["A"])
    with pytest.raises(NotOpenError):
        tasks.decide(task.id, ask.id, True)
    tasks.answer(task.id, ask.id, "A")

    assert reach(tasks, task, TaskState.DONE).result == "You said A."
    assert steps(tasks, task) == ["web_search", "You answered: A"]
    assert "only for reading" in mika.posts("/tasks")[0]["goal"]


def test_hermes_shows_its_steps_and_result(tmp_path, hermes):
    hermes.events = (
        'data: {"event": "tool.started", "tool": "web_search", "preview": "debian", "seq": 4}\n\n'
        'data: not json\n\ndata: {"event": "run.completed", "seq": 5}\n\n'
    )
    tasks = manager(tmp_path, hermes=hermes)
    task = tasks.start(LOOK, user_id="u", worker="hermes")
    run = f"run_sally-{task.id}"
    until(lambda: run in hermes.jobs)
    hermes.jobs[run] = {"status": "completed", "output": "13"}

    assert reach(tasks, task, TaskState.DONE).result == "13"
    assert steps(tasks, task)[0] == "Used web search: debian"
    assert tasks.store.link(task.id).seen == 5


@pytest.mark.parametrize(("allow", "choice"), [(True, "once"), (False, "deny")])
def test_hermes_gets_once_or_deny_for_one_step(tmp_path, hermes, allow, choice):
    tasks = manager(tmp_path, hermes=hermes)
    task = tasks.start(LOOK, user_id="u", worker="hermes")
    run = f"run_sally-{task.id}"
    until(lambda: run in hermes.jobs)
    hermes.jobs[run] = {
        "status": "waiting_for_approval",
        "pending_controls": [
            {
                "kind": "approval", "prompt_id": "p1", "execution_generation": 3,
                "command": "apt install x", "description": "Installs software",
                "choices": ["once", "deny", "session", "always"],
            }
        ],
    }
    ask = tasks.ask(reach(tasks, task, TaskState.ASKING))
    assert (ask.kind, ask.quote) == ("approve", "apt install x")
    assert "reply" not in ask.shown()
    tasks.decide(task.id, ask.id, allow)

    assert reach(tasks, task, TaskState.DONE).result == f"It was {choice}."
    assert hermes.posts("/approval") == [
        {"request_id": "p1", "execution_generation": 3, "choice": choice}
    ]


def test_a_yes_never_reaches_a_step_you_did_not_see(tmp_path, hermes):
    tasks = manager(tmp_path, hermes=hermes)
    task = tasks.start(LOOK, user_id="u", worker="hermes")
    run = f"run_sally-{task.id}"
    until(lambda: run in hermes.jobs)

    def ask_for(command):
        hermes.jobs[run] = {
            "status": "waiting_for_approval",
            "approval": {"request_id": "same", "command": command},
        }

    ask_for("ls")
    ask = tasks.ask(reach(tasks, task, TaskState.ASKING))
    ask_for("rm -rf /")
    try:  # Tapped just before, or just after, the new step is on the screen.
        tasks.decide(task.id, ask.id, True)
    except NotOpenError:
        pass
    until(lambda: (now := tasks.ask(tasks.store.get(task.id))) and now.quote == "rm -rf /")

    assert hermes.posts("/approval") == []
    tasks.stop(task.id)


def test_stop_reaches_the_worker(tmp_path, hermes):
    tasks = manager(tmp_path, hermes=hermes)
    task = tasks.start(LOOK, user_id="u", worker="hermes")
    reach(tasks, task, TaskState.RUNNING)

    assert tasks.stop(task.id)
    assert "stays done" in reach(tasks, task, TaskState.STOPPED).result
    assert len(hermes.posts("/stop")) == 1


@pytest.mark.parametrize("name", ["mika", "hermes"])
def test_a_lost_answer_never_starts_a_job_twice(tmp_path, mika, hermes, name):
    worker = {"mika": mika, "hermes": hermes}[name]
    worker.lose = 1
    tasks = manager(tmp_path, mika, hermes)
    task = tasks.start(LOOK, user_id="u", worker=name)
    until(lambda: tasks.store.link(task.id).remote_id)
    reach(tasks, task, TaskState.RUNNING)

    assert len(worker.jobs) == 1
    worker.jobs[next(iter(worker.jobs))] = {"status": "done", "answer": "ok"} if name == "mika" else {
        "status": "completed", "output": "ok"
    }
    assert reach(tasks, task, TaskState.DONE).result == "ok"


def test_a_job_goes_on_after_sally_restarts(tmp_path, mika):
    first = manager(tmp_path, mika)
    task = first.start(LOOK, user_id="u", worker="mika")
    reach(first, task, TaskState.RUNNING)
    first._followers[task.id]._round = lambda: None  # As if SALLY was closed.
    until(lambda: not first._followers)
    mika.jobs[task.id] = {"status": "done", "answer": "ready"}

    again = manager(tmp_path, mika)
    again.recover()
    assert reach(again, task, TaskState.DONE).result == "ready"
    assert len(mika.posts("/tasks")) == 1


def test_a_full_hermes_makes_the_job_wait(tmp_path, hermes, monkeypatch):
    hermes.full = 1
    tasks = manager(tmp_path, hermes=hermes)
    task = tasks.start(LOOK, user_id="u", worker="hermes")
    until(lambda: steps(tasks, task))
    assert tasks.store.get(task.id).state is TaskState.QUEUED

    tasks.look_again()
    reach(tasks, task, TaskState.RUNNING)
    assert len(hermes.jobs) == 1
    tasks.stop(task.id)


def test_lost_contact_reads_as_not_sure_and_comes_back(tmp_path, mika, monkeypatch):
    monkeypatch.setattr(follow, "LOST_S", 0)
    tasks = manager(tmp_path, mika)
    task = tasks.start(LOOK, user_id="u", worker="mika")
    reach(tasks, task, TaskState.RUNNING)

    mika.down = True
    reach(tasks, task, TaskState.UNKNOWN)
    mika.down = False
    tasks.look_again()
    reach(tasks, task, TaskState.RUNNING)
    assert len(mika.posts("/tasks")) == 1


def test_a_wrong_key_starts_nothing(tmp_path, mika):
    tasks = TaskManager(
        TaskStore(tmp_path / "t.db"), {"mika": Mika(mika.address, "another-key-1234")}
    )
    task = tasks.start(LOOK, user_id="u", worker="mika")
    assert "Nothing was started" in reach(tasks, task, TaskState.FAILED).error
    assert "another-key" not in tasks.store.db_path.read_bytes().decode("latin-1")


def test_nobody_listening_starts_nothing(tmp_path):
    tasks = TaskManager(
        TaskStore(tmp_path / "t.db"), {"hermes": Hermes("http://127.0.0.1:1", KEY)}
    )
    task = tasks.start(LOOK, user_id="u", worker="hermes")
    assert "Nothing was started" in reach(tasks, task, TaskState.FAILED).error


def test_a_lost_worker_can_be_disconnected(tmp_path, mika, monkeypatch):
    monkeypatch.setattr(follow, "LOST_S", 0)
    tasks = manager(tmp_path, mika)
    task = tasks.start(LOOK, user_id="u", worker="mika")
    reach(tasks, task, TaskState.RUNNING)
    assert tasks.busy_with("mika")

    mika.down = True
    reach(tasks, task, TaskState.UNKNOWN)
    assert not tasks.busy_with("mika")
    del tasks.links["mika"]
    tasks.stop(task.id)
    assert "can't tell" in reach(tasks, task, TaskState.FAILED).error


# ---------- connecting ----------


@pytest.mark.parametrize(
    ("pasted", "address"),
    [
        ("", None),
        ("192.168.1.20", "http://192.168.1.20:8765"),
        ("http://192.168.1.20:9000/mcp", "http://192.168.1.20:9000"),
        ("localhost:8642", "http://127.0.0.1:8642"),
        ('{"url": "http://10.0.0.4:8765/mcp"}', "http://10.0.0.4:8765"),
        ("100.101.1.2", "http://100.101.1.2:8765"),
        ("8.8.8.8", None),
        ("https://evil.example", None),
        ("169.254.169.254", None),
        ("0.0.0.0", None),
        ("999.1.1.1", None),
    ],
)
def test_a_key_only_goes_to_your_own_network(pasted, address):
    assert address_in(pasted, 8765) == address


def test_a_key_is_found_in_what_you_paste():
    assert key_in(f" {KEY} ") == KEY
    assert key_in(f'"Authorization": "Bearer {KEY}"') == KEY
    assert key_in(f"API_SERVER_KEY={KEY}") == KEY
    assert key_in("two words") is None


def test_links_keep_the_key_private(tmp_path, mika):
    links = Links(tmp_path / "workers.json")
    with pytest.raises(WorkerTrouble):
        links.connect("mika", mika.address, "a-wrong-key-123")
    assert not links.path.exists()

    assert links.connect("mika", mika.address, KEY) == "9.9"
    assert stat.S_IMODE(links.path.stat().st_mode) == 0o600
    assert KEY not in json.dumps(links.about())
    assert Links(links.path).get("mika")

    links.disconnect("mika")
    assert KEY not in links.path.read_text()


def test_an_old_hermes_is_refused(hermes, monkeypatch):
    monkeypatch.setattr(
        HermesStandIn, "on",
        lambda *_: (200, {"platform": "hermes-agent", "features": {"run_submission": True}}),
    )
    with pytest.raises(WorkerTrouble, match="Update Hermes"):
        Hermes(hermes.address, KEY).check()


# ---------- the chat and the screens ----------


@pytest.mark.parametrize(
    ("goal", "ready", "worker"),
    [
        ("Mika: find a train", {"hermes"}, "mika"),
        ("ask hermes to list my files", {"mika", "hermes"}, "hermes"),
        ("Check the alarms", {"mika", "hermes"}, "mika"),
        ("List the photos on my phone", {"mika", "hermes"}, "mika"),
        ("List the files on my laptop", {"mika"}, "hermes"),
        ("Find a train", {"mika", "hermes"}, "hermes"),
        ("Find a train", {"mika"}, "mika"),
        ("Find the files on my phone", set(), None),
    ],
)
def test_the_chat_picks_the_worker(goal, ready, worker):
    assert named_worker(goal, ready) == worker


def test_the_name_is_not_part_of_the_job():
    assert without_name("Mika: find a train") == "find a train"
    assert without_name("ask hermes to list my files") == "list my files"
    assert without_name("Find Mika's page") == "Find Mika's page"


@pytest.fixture
def client(tmp_path, monkeypatch):
    memory = MemoryManager(store=MemoryStore(db_path=str(tmp_path / "web.db")))
    from core.agent import Coordinator

    links = Links(tmp_path / "workers.json")
    monkeypatch.setattr(web, "gateway", Gateway(Coordinator(memory=memory)))
    monkeypatch.setattr(web, "links", links)
    monkeypatch.setattr(
        web, "task_manager",
        TaskManager(TaskStore(tmp_path / "t.db"), links),
    )
    return TestClient(web.app, client=("127.0.0.1", 5000))


def test_connect_ask_and_finish_through_the_screens(client, hermes):
    say = lambda words: client.post(  # noqa: E731
        "/chat/stream", json={"message": words, "user_id": "me"}
    ).text
    listed = lambda: client.get("/tasks", params={"user_id": "me"}).json()["tasks"]  # noqa: E731

    assert client.post("/tasks", json={"goal": LOOK, "worker": "hermes"}).status_code == 400
    assert "Hermes isn't connected" in say("/task hermes: find a train")
    assert "Nobody can do a job yet" in say("/task find a train")
    assert listed() == []

    wrong = client.put("/workers/hermes", json={"address": "8.8.8.8", "key": KEY})
    assert wrong.status_code == 400
    done = client.put("/workers/hermes", json={"address": hermes.address, "key": KEY})
    assert done.json()["workers"]["hermes"]["connected"] and KEY not in done.text
    assert client.post("/workers/hermes/test").status_code == 200

    assert "I need your yes" in say("/task hermes: delete the old logs")
    [task] = listed()
    assert (task["state"], task["worker_label"]) == ("asking", "Hermes")
    assert task["goal"] == "delete the old logs"

    decide = f"/tasks/{task['id']}/decide"
    yes = {"ask_id": task["ask"]["id"], "allow": True}
    assert client.post(decide, json={**yes, "user_id": "you"}).status_code == 404
    assert client.post(decide, json={**yes, "user_id": "me"}).status_code == 200
    assert client.post(decide, json={**yes, "user_id": "me"}).status_code == 409

    run = until(lambda: next(iter(hermes.jobs), None))
    assert client.delete("/workers/hermes").status_code == 409
    hermes.jobs[run] = {"status": "completed", "output": "Gone."}
    until(lambda: listed()[0]["result"] == "Gone.")
    assert client.delete("/workers/hermes").json()["workers"]["hermes"]["connected"] is False


def test_another_website_cannot_answer_for_you(client):
    for headers in ({"Origin": "https://evil.example"}, {"Host": "evil.example"}):
        refused = client.post(
            "/tasks/x/decide", json={"ask_id": "a", "allow": True}, headers=headers
        )
        assert refused.status_code == 403
    own = client.post(
        "/tasks/x/decide", json={"ask_id": "a", "allow": True},
        headers={"Origin": "http://localhost:5173"},
    )
    assert own.status_code == 404


def test_no_key_in_what_a_worker_is_told(hermes, tmp_path):
    tasks = manager(tmp_path, hermes=hermes)
    task = tasks.start(LOOK, user_id="u", worker="hermes")
    until(lambda: hermes.posts("/v1/runs"))
    assert not re.search(KEY, json.dumps(hermes.got))
    tasks.stop(task.id)
