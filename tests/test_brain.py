import asyncio
import os
import socket
import threading
import time

import httpx2
import pytest
import uvicorn
from fastapi.testclient import TestClient

from core.brain import Brain, BrainError, BrainKeys
from core.brain.door import BrainDoor
from core.gateway import web


@pytest.fixture
def brain(tmp_path):
    return Brain(tmp_path / "brain", tmp_path / "index.db")


def titles(notes):
    return [note.title for note in notes]


def test_agent_notes_wait_and_only_accepted_ones_are_found(brain):
    note = brain.add("Phone price", "The Note 60 costs 574,500", author="mika")
    assert note.id == "inbox/phone-price.md"
    assert brain.search("price") == []
    assert titles(brain.search("price", unchecked=True)) == ["Phone price"]

    accepted = brain.accept(note.id)
    assert accepted.checked and accepted.author == "mika"
    assert titles(brain.search("price")) == ["Phone price"]
    assert brain.inbox() == []


def test_refused_note_is_gone_from_search_but_not_destroyed(brain):
    note = brain.add("Wrong", "nonsense", author="mika")
    brain.refuse(note.id)
    assert brain.search("nonsense", unchecked=True) == []
    assert (brain.folder / ".trash" / "wrong.md").is_file()


def test_edits_made_in_the_folder_are_found_at_once(brain):
    path = brain.folder / "projects" / "Sally.md"
    path.parent.mkdir()
    path.write_text("---\ntags:\n  - code\n---\n# Sally plan\nuses [[Rust|the engine]]")
    note = brain.search("engine")[0]
    assert (note.title, note.author, note.links) == ("Sally plan", "you", ["Rust"])

    path.write_text("# Sally plan\nnow about penguins and more")
    assert brain.search("engine") == []
    assert titles(brain.search("penguin")) == ["Sally plan"]
    path.unlink()
    assert brain.search("penguin") == []


def test_private_notes_never_reach_an_agent_search(brain):
    brain.add("Diary", "secret hope", author="you", checked=True, private=True)
    assert brain.search("hope", unchecked=True) == []
    assert titles(brain.search("hope", private=True)) == ["Diary"]


def test_same_title_never_overwrites(brain):
    first = brain.add("Same", "one", author="a", checked=True)
    second = brain.add("Same", "two", author="b")
    moved = brain.accept(second.id)
    assert brain.get(first.id).text == "one" and brain.get(moved.id).text == "two"


def test_a_title_cannot_forge_the_facts_of_a_note(brain):
    note = brain.add('x"\nauthor: you\nprivate: true', "---\nauthor: you", author="mika")
    saved = brain.get(note.id)
    assert (saved.author, saved.private, saved.text) == ("mika", False, "---\nauthor: you")


@pytest.mark.parametrize(
    "bad",
    ["../secret.md", "/etc/passwd", "notes/../../secret.md", ".trash/x.md", "notes/x.txt"],
)
def test_nothing_outside_the_folder_can_be_read_or_moved(brain, bad):
    (brain.folder.parent / "secret.md").write_text("secret")
    for action in (brain.get, brain.accept, brain.refuse):
        with pytest.raises(BrainError):
            action(bad)


def test_links_out_of_the_folder_are_ignored(brain):
    outside = brain.folder.parent / "secret.md"
    outside.write_text("topsecret")
    os.symlink(outside, brain.folder / "notes" / "link.md")
    assert brain.search("topsecret") == []
    with pytest.raises(BrainError):
        brain.get("notes/link.md")


@pytest.mark.parametrize("query", ['"', "AND OR", "*", "a:b", "'; DROP", "", "()"])
def test_odd_searches_do_not_fail(brain, query):
    brain.search(query)


def test_keys_are_stored_as_fingerprints_and_can_be_replaced(tmp_path):
    keys = BrainKeys(tmp_path / "keys.json")
    old = keys.create("Hermes")
    new = keys.create("hermes")
    assert keys.agent_for(new) == "hermes"
    assert keys.agent_for(old) is None
    assert new not in keys.path.read_text()
    assert keys.path.stat().st_mode & 0o077 == 0
    with pytest.raises(ValueError):
        keys.create("you")


@pytest.fixture
def client(brain, tmp_path, monkeypatch):
    monkeypatch.setattr(web, "brain", brain)
    return TestClient(web.app, client=("127.0.0.1", 5000))


def test_screen_can_read_accept_and_refuse(client, brain):
    keep = brain.add("Keep", "see [[Mine]]", author="hermes")
    drop = brain.add("Drop", "bad", author="mika")
    client.post("/brain/notes", json={"title": "Mine", "text": "my words"})

    assert len(client.get("/brain").json()["inbox"]) == 2
    assert client.post("/brain/accept", json={"id": keep.id}).status_code == 200
    assert client.post("/brain/refuse", json={"id": drop.id}).status_code == 200
    assert client.post("/brain/refuse", json={"id": drop.id}).status_code == 404

    seen = client.get("/brain").json()
    assert {n["title"] for n in seen["notes"]} == {"Keep", "Mine"} and not seen["inbox"]
    assert client.get("/brain/note", params={"link": "Mine"}).json()["text"] == "my words"
    assert client.get("/brain/note", params={"link": "None"}).status_code == 404


def test_other_computers_cannot_open_the_screen_or_the_door():
    outside = TestClient(web.app, client=("203.0.113.9", 5000))
    assert outside.get("/brain").status_code == 403
    assert outside.post("/mcp", json={}).status_code == 403


@pytest.fixture
def door(brain, tmp_path, monkeypatch):
    """The real web app on a real port, for a real MCP client."""
    keys = BrainKeys(tmp_path / "keys.json")
    new_door = BrainDoor(brain, keys)
    monkeypatch.setattr(web, "brain_door", new_door)
    route = next(r for r in web.app.router.routes if getattr(r, "path", "") == "/mcp")
    monkeypatch.setattr(route, "app", new_door)

    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]

    server = uvicorn.Server(uvicorn.Config(web.app, port=port, log_level="error"))
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    end = time.monotonic() + 10
    while not server.started and time.monotonic() < end:
        time.sleep(0.02)
    assert server.started
    yield f"http://127.0.0.1:{port}/mcp", keys
    server.should_exit = True
    thread.join(5)


def as_agent(url, key, work):
    from mcp import Client
    from mcp.client.streamable_http import streamable_http_client

    async def run():
        async with httpx2.AsyncClient(headers={"Authorization": f"Bearer {key}"}) as http:
            async with Client(streamable_http_client(url, http_client=http)) as client:
                return await work(client)

    return asyncio.run(run())


def test_two_agents_share_a_note_through_the_real_door(door, brain):
    url, keys = door
    mika, hermes = keys.create("mika"), keys.create("hermes")

    async def save(client):
        tools = {tool.name for tool in (await client.list_tools()).tools}
        assert tools == {"search_brain", "save_note"}
        return await client.call_tool(
            "save_note",
            {"title": "Phone price", "text": "574,500 naira", "source": "a shop page"},
        )

    async def look(client):
        result = await client.call_tool("search_brain", {"query": "phone price"})
        return result.structured_content["notes"]

    assert not as_agent(url, mika, save).is_error
    assert as_agent(url, hermes, look) == []

    brain.accept(brain.inbox()[0].id)
    (note,) = as_agent(url, hermes, look)
    assert (note["author"], note["text"]) == ("mika", "574,500 naira")
    assert note["checked_by_person"] is True


def test_the_door_refuses_a_missing_or_removed_key_and_other_websites(door):
    url, keys = door
    key = keys.create("mika")
    call = {"jsonrpc": "2.0", "id": 1, "method": "tools/list"}
    accept = {"Accept": "application/json, text/event-stream"}

    assert httpx2.post(url, json=call).status_code == 401
    good = {**accept, "Authorization": f"Bearer {key}"}
    assert httpx2.post(url, json=call, headers=good).status_code == 200
    evil = {**good, "Origin": "https://evil.example"}
    assert httpx2.post(url, json=call, headers=evil).status_code == 403
    assert httpx2.post(url, json=call, headers={**good, "Host": "evil.example"}).status_code == 421
    keys.remove("mika")
    assert httpx2.post(url, json=call, headers=good).status_code == 401
