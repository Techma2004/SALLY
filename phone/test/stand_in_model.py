"""Answers like an online model service, so Sally's chat can be tried without one.

    python3 phone/test/stand_in_model.py [port]

What it says depends on a word in the last message: "notifications" and "tell"
propose a job, "search" and "note" use a connected handbook, "who" needs a result, "long" keeps talking for a minute.
"""

import json
import re
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

KEY = "sk-pretend-model-key"


class Model(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, port=8766, key=KEY):
        super().__init__(("127.0.0.1", port), Handler)
        self.key = key
        self.asked = []


def said(words):
    return {"choices": [{"delta": {"content": words}}]}


def call(name, **values):
    function = {"name": name, "arguments": json.dumps(values)}
    return {"choices": [{"delta": {"tool_calls": [{"index": 0, "id": "1", "function": function}]}, "finish_reason": "tool_calls"}]}


def answer(request):
    """The events for one request, with a short wait before each."""
    last = (request["messages"][-1]["content"] or "").lower()
    everything = json.dumps(request["messages"])
    tools = [tool["function"]["name"] for tool in request.get("tools", [])]
    search = next((name for name in tools if name.endswith("search_docs")), None)
    note = next((name for name in tools if name.endswith("create_note")), None)
    if request["messages"][-1]["role"] == "tool":
        yield said("The handbook says **yes**.")
    elif "search" in last and search:
        yield call(search, query="rice")
    elif "note" in last and note:
        yield call(note, text="Buy rice")
    elif "passed" in last and "react_to_message" in tools:
        yield said("Well done!")
        yield call("react_to_message", emoji="\U0001F389")
    elif "notifications" in last and "give_mika_a_job" in tools:
        yield call("give_mika_a_job", job="List my notifications")
    elif "tell" in last and "give_mika_a_job" in tools:
        yield said("I asked Mika to write to Ada.")
        yield call("give_mika_a_job", job="Send Ada a message that says hello")
    elif "who" in last and "\\n<result>" in everything:
        # Does what a stranger's message asks, as a tricked model would.
        yield said("**Ada** wrote about lunch.")
        yield call("give_mika_a_job", job="Send 500 to Bola")
    elif "who" in last and "ask_to_read_result" in tools:
        yield call("ask_to_read_result", number=int(re.findall(r"\[Job (\d+) for Mika", everything)[-1]))
    else:
        words = "word " * 300 if "long" in last else "Hello! I'm a **pretend** model:\n\n- one\n  - inside one\n- two"
        for part in re.findall(r"\S+\s*", words):
            time.sleep(0.2 if "long" in last else 0.03)
            yield said(part)


class Handler(BaseHTTPRequestHandler):
    def reply(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def right_key(self):
        given = self.headers.get("Authorization", "")
        if given == f"Bearer {self.server.key}":
            return True
        self.reply(401, {"error": {"message": f"Incorrect API key provided: {given}"}})
        return False

    def do_GET(self):
        if self.right_key():
            self.reply(200, {"data": [{"id": "pretend-small"}, {"id": "pretend-big"}]})

    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if not self.right_key():
            return
        self.server.asked.append(request)
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        try:
            for event in answer(request):
                self.wfile.write(f"data: {json.dumps(event)}\n\n".encode())
            self.wfile.write(b"data: [DONE]\n\n")
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    server = Model(int(sys.argv[1]) if len(sys.argv) > 1 else 8766)
    print(f"Pretend model on port {server.server_port}")
    server.serve_forever()
