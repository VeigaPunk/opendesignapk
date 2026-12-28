#!/usr/bin/env python3
"""A model server for the UI tests: OpenAI's chat format, answers written in advance.  Usage: fixture.py PORT

What it says depends on the person's last message and on how many tools have answered since. The last
answer repeats what the tools reported, so that a test can read it on the screen."""
import json, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PAGE = """<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Harbour Bakery</title>
<link rel="stylesheet" href="css/site.css"><h1>Bread every morning</h1><p id="note">No script yet</p>
<p><a href="about.html">About the bakery</a></p><p><a href="https://example.com/">Leave the page</a></p>
<img src="https://example.com/bun.png" alt="A bun"><img src="http://127.0.0.1:%d/private" alt="Private">
<script src="site.js"></script></html>"""
SCRIPT = """localStorage.setItem('opened', 1 + Number(localStorage.getItem('opened') || 0));
document.getElementById('note').textContent = 'Script ran';
fetch('css/site.css').then((r) => r.text()).then((t) => { document.getElementById('note').textContent += ', fetched ' + t.length; });
console.error('The oven is cold');"""
CSS = "body{font:18px system-ui;margin:24px;background:#fff4e2;color:#3a2a18}h1{font-size:38px}img{width:40px;height:40px}"


def steps(ask, port):
    if "bakery" in ask:
        return [[("write_file", {"path": "index.html", "content": PAGE % port}), ("write_file", {"path": "css/site.css", "content": CSS}),
                 ("write_file", {"path": "site.js", "content": SCRIPT}), ("write_file", {"path": "about.html", "content": "<!doctype html><title>About</title><h1>Since 1921</h1>"})],
                [("check_preview", {"path": "index.html", "width": "phone"})]]
    if "adds up" in ask:
        return [[("write_file", {"path": "sum.js", "content": "let t = 0;\nfor (const n of [40, 2]) t += n;\nconsole.log('total ' + t);\n"})], [("run_code", {"path": "sum.js"})]]
    if "python" in ask:
        return [[("write_file", {"path": "main.py", "content": "import sys\nprint('sum', sum(range(10)), sys.version_info.major)\n"})], [("run_code", {"path": "main.py"})]]
    if "ask me" in ask:
        return [[("ask_user", {"question": "Which colour?", "choices": ["Blue", "Green"]})]]
    return []


class Model(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def reply(self, status, body, kind="application/json"):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/v1/models":
            if "wrong" in self.headers.get("Authorization", ""):
                return self.reply(401, b'{"error":{"message":"Incorrect API key"}}')
            return self.reply(200, b'{"data":[{"id":"maker-1"},{"id":"maker-2"}]}')
        self.reply(404, b"{}")

    def do_POST(self):
        asked = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        messages = asked["messages"]
        last = max(i for i, m in enumerate(messages) if m["role"] == "user")
        words = messages[last]["content"]
        words = words if isinstance(words, str) else " ".join(p.get("text", "") for p in words)
        told = [m["content"] for m in messages[last:] if m["role"] == "tool"]
        rounds = sum(1 for m in messages[last:] if m.get("tool_calls"))
        plan = steps(words.lower(), self.server.server_port)
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True

        def say(delta, end=None, **more):
            self.wfile.write(b"data: " + json.dumps({"choices": [{"index": 0, "delta": delta, "finish_reason": end}], **more}).encode() + b"\n\n")
            self.wfile.flush()

        if rounds < len(plan):
            for index, (name, given) in enumerate(plan[rounds]):
                text = json.dumps(given)
                say({"tool_calls": [{"index": index, "id": f"call_{rounds}_{index}", "type": "function", "function": {"name": name, "arguments": ""}}]})
                for at in range(0, len(text), 200):
                    say({"tool_calls": [{"index": index, "function": {"arguments": text[at:at + 200]}}]})
                    time.sleep(0.03)
            say({}, "tool_calls")
        else:
            end = told[-1] if told else "nothing"
            for word in f"All **done**. The last step said: {end}".split(" "):
                say({"content": word + " "})
                time.sleep(0.04 if "slowly" not in words else 0.5)
            say({}, "stop", usage={"prompt_tokens": 1200, "completion_tokens": 80})
        self.wfile.write(b"data: [DONE]\n\n")


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), Model).serve_forever()
