#!/usr/bin/env python3
"""A pretend model provider for trying OPD Code without a real key. Python's standard library only.

It speaks the app's four wire formats on one port, lists models for each, and answers a request for a
page by building a small real site over several steps. The first version has a mistake on purpose, a
misspelt function that only a check of the running page reveals; the answer then reads the report and
repairs it. The key is anything except "wrong", which is refused like a real one.

    python3 tools/mock-provider.py            # listens on 127.0.0.1:8787
    adb reverse tcp:8787 tcp:8787             # lets a phone or an emulator reach it as localhost

Then add a key in the app with "Other (OpenAI-compatible)" and one of these addresses:

    http://localhost:8787/v1        Chat completions, or Responses when that format is chosen
    http://localhost:8787           Messages ("Other (Anthropic-compatible)")
    http://localhost:8787/v1beta    Gemini

For the usage meters, choose "omp pass" or "Vercel" instead and put http://localhost:8787/v1 under "Name
and address". A pretend omp pass also answers web searches, with made-up pages; the words "no credit" in a
search make it refuse, so that the next service is asked.

Words in the request change what happens: "ask" asks a question first, "slow" streams slowly enough to
press Stop, "search" looks things up on the web first, "skill NAME" picks that skill first, "limit" answers 429 once, "drop" cuts the first stream off, "refuse" declines.
"""

import argparse
import itertools
import json
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HTML = """<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Marlow Tea Room</title>
  <link rel="stylesheet" href="css/site.css">
</head>
<body>
  <header>
    <a class="name" href="index.html">Marlow Tea Room</a>
    <nav><a href="index.html">Menu</a> <a href="visit.html">Visit</a></nav>
  </header>
  <main>
    <h1>Tea, properly made, by the river.</h1>
    <p class="lead">Loose leaf, warm scones, and a window seat if you come before ten.</p>
    <div class="filter" role="group" aria-label="Filter the menu">
      <button data-kind="all" aria-pressed="true">Everything</button>
      <button data-kind="tea" aria-pressed="false">Tea</button>
      <button data-kind="food" aria-pressed="false">Food</button>
    </div>
    <ul id="menu"></ul>
  </main>
  <footer>Open Tuesday to Sunday, eight until five.</footer>
  <script src="js/menu.js"></script>
</body>
</html>
"""

VISIT = """<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Visit Marlow Tea Room</title>
  <link rel="stylesheet" href="css/site.css">
</head>
<body>
  <header>
    <a class="name" href="index.html">Marlow Tea Room</a>
    <nav><a href="index.html">Menu</a> <a href="visit.html">Visit</a></nav>
  </header>
  <main>
    <h1>Follow the towpath.</h1>
    <p class="lead">We are the green door past the lock. Dogs are welcome inside, and bicycles lean on the fence.</p>
  </main>
  <footer>Open Tuesday to Sunday, eight until five.</footer>
</body>
</html>
"""

CSS = """:root {
  --paper: #f6f3ea;
  --ink: #20302a;
  --leaf: #2f6b4f;
  --line: #d5d0c0;
}
* { box-sizing: border-box; }
body { margin: 0; background: var(--paper); color: var(--ink); font: 17px/1.6 Georgia, serif; }
header, main, footer { max-width: 720px; margin: 0 auto; padding: 20px; }
header { display: flex; justify-content: space-between; align-items: center; border-bottom: 1px solid var(--line); }
.name { font-weight: 700; color: var(--leaf); text-decoration: none; }
nav a { color: var(--ink); display: inline-block; padding: 10px; }
h1 { font-size: clamp(32px, 9vw, 56px); line-height: 1.08; margin: 24px 0 12px; }
.lead { font-size: 19px; }
.filter { display: flex; gap: 8px; margin: 24px 0 8px; }
button { min-height: 44px; padding: 0 16px; border: 1px solid var(--leaf); border-radius: 22px; background: none; color: var(--leaf); font: inherit; }
button[aria-pressed="true"] { background: var(--leaf); color: var(--paper); }
ul { list-style: none; margin: 0; padding: 0; }
li { display: flex; justify-content: space-between; padding: 14px 0; border-bottom: 1px solid var(--line); }
"""

SCRIPT = """const dishes = [
  { name: 'Assam, second flush', price: '3.40', kind: 'tea' },
  { name: 'Smoked Lapsang', price: '3.80', kind: 'tea' },
  { name: 'Buttermilk scone and jam', price: '4.20', kind: 'food' },
  { name: 'Toasted teacake', price: '2.90', kind: 'food' },
];

function show(kind) {
  const list = document.getElementById('menu');
  list.innerHTML = '';
  dishes.filter(dish => kind === 'all' || dish.kind === kind).forEach(dish => {
    const item = document.createElement('li');
    item.innerHTML = '<span>' + dish.name + '</span><span>£' + dish.price + '</span>';
    list.append(item);
  });
}

document.querySelectorAll('[data-kind]').forEach(button => {
  button.addEventListener('click', () => {
    document.querySelectorAll('[data-kind]').forEach(other => other.setAttribute('aria-pressed', other === button));
    show(button.dataset.kind);
  });
});

shwo('all');
"""

MODELS = [("tea-maker-2", "Tea Maker 2", 200_000, 32_000), ("tea-maker-mini", "Tea Maker Mini", 64_000, 8_000)]
LIMITED = set()
IDS = itertools.count(1)


def call(tool, **arguments):
    return {"id": f"call_{next(IDS)}", "name": tool, "arguments": arguments}


def plan(request, results):
    """What to do next, from what was asked and what came back since: (thought, text, calls)."""
    done = [name for name, _ in results]
    last = results[-1][1] if results else ""
    if "refuse" in request:
        return "", "", None
    if not results and "ask" in request.split():
        return "", "One thing first.", [call("ask_user", question="Which colour should lead?", choices=["Leaf green", "Deep blue"])]
    if not results and "search" in request.split():
        return "Tea rooms change. I should look this up.", "I will look around first.", [
            call("web_search", queries=["tea room menu prices", "scone recipe site:example.org", "towpath opening hours"]),
        ]
    picked = re.search(r"\bskill ([\w-]+)", request)
    if not results and picked:
        return "One of the skills is made for this.", "", [call("use_skill", name=picked[1])]
    if "write_file" not in done and "edit_file" not in done:
        return "The tea room needs a menu people can filter and a page on how to get there.", "I will build the menu page first.", [
            call("write_file", path="index.html", content=HTML),
            call("write_file", path="css/site.css", content=CSS),
        ]
    if done.count("write_file") == 2:
        return "", "", [call("write_file", path="js/menu.js", content=SCRIPT), call("write_file", path="visit.html", content=VISIT)]
    if done[-1] == "write_file":
        return "Everything is written. I should look at the page.", "", [call("check_preview", path="index.html", width="phone")]
    if done[-1] == "check_preview" and re.search(r"shwo|not defined|Script errors", last):
        # The first try quotes the line wrongly, as models do; the tool's answer says how to go on.
        return "", "The check found a misspelt function.", [call("edit_file", path="js/menu.js", old_text='shwo("all");', new_text="show('all');")]
    if done[-1] == "edit_file" and "not found" in last:
        return "", "", [call("edit_file", path="js/menu.js", old_text="shwo('all');", new_text="show('all');")]
    if done[-1] == "edit_file":
        return "", "", [call("check_preview", path="index.html", width="phone")]
    return "", (
        "Your tea room site is ready:\n\n- **index.html** has the menu, with buttons for tea and food\n"
        "- **visit.html** says how to get there\n\nTell me your real dishes and prices and I will put them in."
    ), []


FILES = [("index.html", HTML), ("css/site.css", CSS), ("js/menu.js", SCRIPT.replace("shwo", "show")), ("visit.html", VISIT)]


def fenced():
    return "Here is the site.\n\n" + "\n\n".join(f"```file:{path}\n{text}```" for path, text in FILES) + "\n\nOpen Preview to see it."


def as_text(content):
    if isinstance(content, list):
        return "\n".join(part.get("text", "") for part in content if isinstance(part, dict))
    return content or ""


class Conversation:
    """The last request of the person and the tool results since, whichever format they came in."""

    def __init__(self):
        self.request, self.results, self.names = "", [], {}

    def said(self, text):
        # Notes the app writes itself start with a bracket and are not a new request.
        lines = [part for part in text.split("\n\n") if part.strip() and not part.lstrip().startswith("[")]
        if lines:
            self.request, self.results = "\n".join(lines).lower(), []

    def result(self, name, text):
        self.results.append((name, text))


def read_chat(body):
    talk = Conversation()
    for message in body["messages"]:
        if message["role"] == "user":
            talk.said(as_text(message["content"]))
        for made in message.get("tool_calls") or []:
            talk.names[made["id"]] = made["function"]["name"]
        if message["role"] == "tool":
            talk.result(talk.names.get(message["tool_call_id"], ""), as_text(message["content"]))
    return talk


def read_responses(body):
    talk = Conversation()
    for item in body["input"]:
        if item.get("type") == "function_call":
            talk.names[item["call_id"]] = item["name"]
        elif item.get("type") == "function_call_output":
            talk.result(talk.names.get(item["call_id"], ""), as_text(item["output"]))
        elif item.get("role") == "user":
            talk.said(as_text(item["content"]))
    return talk


def read_messages(body):
    talk = Conversation()
    for message in body["messages"]:
        blocks = message["content"] if isinstance(message["content"], list) else [{"type": "text", "text": message["content"]}]
        for block in blocks:
            if block["type"] == "tool_use":
                talk.names[block["id"]] = block["name"]
            elif block["type"] == "tool_result":
                talk.result(talk.names.get(block["tool_use_id"], ""), as_text(block["content"]))
            elif block["type"] == "text" and message["role"] == "user":
                talk.said(block["text"])
    return talk


def read_gemini(body):
    talk = Conversation()
    for content in body["contents"]:
        for part in content["parts"]:
            if "functionResponse" in part:
                talk.result(part["functionResponse"]["name"], json.dumps(part["functionResponse"]["response"]))
            elif "text" in part and content["role"] == "user":
                talk.said(part["text"])
    return talk


def pieces(text, size):
    return [text[at:at + size] for at in range(0, len(text), size)]


def usage(body, output):
    return len(json.dumps(body)) // 4, max(1, len(output) // 4)


def write_chat(body, thought, text, calls):
    sent, made = usage(body, text + json.dumps(calls))

    def chunk(delta, finish=None):
        return None, {"object": "chat.completion.chunk", "choices": [{"index": 0, "delta": delta, "finish_reason": finish}]}

    for part in pieces(thought, 24):
        yield chunk({"reasoning_content": part})
    for part in pieces(text, 12):
        yield chunk({"content": part})
    for index, item in enumerate(calls or []):
        yield chunk({"tool_calls": [{"index": index, "id": item["id"], "type": "function", "function": {"name": item["name"], "arguments": ""}}]})
        for part in pieces(json.dumps(item["arguments"]), 160):
            yield chunk({"tool_calls": [{"index": index, "function": {"arguments": part}}]})
    yield chunk({}, "content_filter" if calls is None else "tool_calls" if calls else "stop")
    yield None, {"choices": [], "usage": {"prompt_tokens": sent, "completion_tokens": made}}
    yield None, "[DONE]"


def write_responses(body, thought, text, calls):
    sent, made = usage(body, text + json.dumps(calls))
    output = []

    def event(kind, **fields):
        return kind, {"type": kind, **fields}

    if thought:
        item = {"type": "reasoning", "id": f"rs_{next(IDS)}", "summary": [{"type": "summary_text", "text": thought}], "encrypted_content": "mock"}
        for part in pieces(thought, 24):
            yield event("response.reasoning_summary_text.delta", output_index=len(output), item_id=item["id"], delta=part)
        yield event("response.output_item.done", output_index=len(output), item=item)
        output.append(item)
    if text:
        item = {"type": "message", "id": f"msg_{next(IDS)}", "role": "assistant", "status": "completed", "content": [{"type": "output_text", "text": text, "annotations": []}]}
        for part in pieces(text, 12):
            yield event("response.output_text.delta", output_index=len(output), item_id=item["id"], delta=part)
        yield event("response.output_item.done", output_index=len(output), item=item)
        output.append(item)
    for made_call in calls or []:
        item = {"type": "function_call", "id": f"fc_{next(IDS)}", "call_id": made_call["id"], "name": made_call["name"], "arguments": ""}
        yield event("response.output_item.added", output_index=len(output), item=dict(item))
        item["arguments"] = json.dumps(made_call["arguments"])
        for part in pieces(item["arguments"], 160):
            yield event("response.function_call_arguments.delta", output_index=len(output), item_id=item["id"], delta=part)
        yield event("response.output_item.done", output_index=len(output), item=item)
        output.append(item)
    if calls is None:
        refusal = {"type": "message", "id": f"msg_{next(IDS)}", "role": "assistant", "content": [{"type": "refusal", "refusal": "I cannot help with that."}]}
        yield event("response.output_item.done", output_index=0, item=refusal)
        output.append(refusal)
    yield event("response.completed", response={"status": "completed", "output": output, "usage": {"input_tokens": sent, "output_tokens": made}})


def write_messages(body, thought, text, calls):
    sent, made = usage(body, text + json.dumps(calls))
    index = 0

    def event(kind, **fields):
        return kind, {"type": kind, **fields}

    yield event("message_start", message={"id": "msg", "role": "assistant", "content": [], "usage": {"input_tokens": sent, "output_tokens": 1}})
    if text:
        yield event("content_block_start", index=index, content_block={"type": "text", "text": ""})
        for part in pieces(text, 12):
            yield event("content_block_delta", index=index, delta={"type": "text_delta", "text": part})
        yield event("content_block_stop", index=index)
        index += 1
    for item in calls or []:
        yield event("content_block_start", index=index, content_block={"type": "tool_use", "id": item["id"], "name": item["name"], "input": {}})
        for part in pieces(json.dumps(item["arguments"]), 160):
            yield event("content_block_delta", index=index, delta={"type": "input_json_delta", "partial_json": part})
        yield event("content_block_stop", index=index)
        index += 1
    stop = "refusal" if calls is None else "tool_use" if calls else "end_turn"
    yield event("message_delta", delta={"stop_reason": stop}, usage={"output_tokens": made})
    yield event("message_stop")


def write_gemini(body, thought, text, calls):
    sent, made = usage(body, text + json.dumps(calls))

    def chunk(parts, **fields):
        return None, {"candidates": [{"content": {"role": "model", "parts": parts}, **fields}]}

    for part in pieces(thought, 24):
        yield chunk([{"text": part, "thought": True}])
    for part in pieces(text, 12):
        yield chunk([{"text": part}])
    for item in calls or []:
        yield chunk([{"functionCall": {"id": item["id"], "name": item["name"], "args": item["arguments"]}, "thoughtSignature": "bW9jaw=="}])
    _, last = chunk([], finishReason="SAFETY" if calls is None else "STOP")
    last["usageMetadata"] = {"promptTokenCount": sent, "candidatesTokenCount": made}
    yield None, last


def model_list(path, headers):
    if path.startswith("/v1beta"):
        return {"models": [{
            "name": f"models/{id_}", "displayName": name, "inputTokenLimit": context, "outputTokenLimit": out, "thinking": True,
            "supportedGenerationMethods": ["generateContent"],
        } for id_, name, context, out in MODELS]}
    if headers.get("anthropic-version"):
        return {"has_more": False, "data": [{
            "type": "model", "id": id_, "display_name": name, "max_input_tokens": context, "max_tokens": out, "created_at": "2026-01-01T00:00:00Z",
        } for id_, name, context, out in MODELS]}
    return {"object": "list", "data": [{
        "id": id_, "object": "model", "name": name, "context_length": context, "max_output_tokens": out,
        "supported_parameters": ["tools"], "architecture": {"input_modalities": ["text", "image"]},
        "pricing": {"prompt": "0.000001", "completion": "0.000004"},
    } for id_, name, context, out in MODELS]}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        if self.refused():
            return
        path = self.path.split("?")[0]
        if path.endswith("/models"):
            self.reply(200, model_list(path, self.headers))
        elif path == "/v1/usage":
            now = int(time.time())
            self.reply(200, {"plan": {"name": "Pretend pass", "status": "active"}, "windows": {
                "rolling5h": {"usedFraction": 0.42, "resetsAt": now + 7_800, "state": "ok"},
                "weekly7d": {"usedFraction": 0.93, "resetsAt": now + 190_000, "state": "ok"},
            }})
        elif path == "/v1/credits":
            self.reply(200, {"balance": "12.40", "total_used": "7.60"})
        else:
            self.reply(404, {"error": {"message": f"There is nothing at {path}"}})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))))
        if self.refused():
            return
        path = self.path.split("?")[0]
        formats = {
            "/chat/completions": (read_chat, write_chat), "/responses": (read_responses, write_responses),
            "/messages": (read_messages, write_messages), ":streamGenerateContent": (read_gemini, write_gemini),
        }
        if path == "/v1/search":
            self.search(body)
            return
        found = next((pair for end, pair in formats.items() if path.endswith(end)), None)
        if not found:
            self.reply(404, {"error": {"message": f"There is nothing at {path}"}})
            return
        read, write = found
        talk = read(body)
        first = not talk.results and talk.request not in LIMITED
        if "limit" in talk.request and first:
            LIMITED.add(talk.request)
            self.reply(429, {"error": {"message": "Too many requests for this pretend account."}}, {"Retry-After": "3"})
            return
        cut = "drop" in talk.request and first
        if cut:
            LIMITED.add(talk.request)
        thought, text, calls = plan(talk.request, talk.results) if body.get("tools") else ("", fenced(), [])
        self.stream(write(body, thought, text, calls), 0.25 if "slow" in talk.request else 0.015, cut)

    def search(self, body):
        """Parallel's search as the pass hands it through."""
        words = body["search_queries"][0]
        print("search:", json.dumps(body))
        if "no credit" in words:
            self.reply(402, {"error": {"message": "This pretend pass has no credit left."}})
            return
        policy = (body.get("advanced_settings") or {}).get("source_policy") or {}
        host = (policy.get("include_domains") or ["example.com"])[0]
        self.reply(200, {"search_id": "search_mock", "results": [{
            "url": f"https://{host}/{re.sub('[^a-z0-9]+', '-', words.lower())}-{number}", "title": f"{words.capitalize()}, page {number}",
            "publish_date": "2026-12-01", "excerpts": [f"What page {number} says about {words}."],
        } for number in (1, 2, 3)]})

    def refused(self):
        key = self.headers.get("x-api-key") or self.headers.get("x-goog-api-key") or self.headers.get("Authorization", "").removeprefix("Bearer ")
        if key.strip() == "wrong":
            self.reply(401, {"error": {"type": "authentication_error", "message": "This key is not valid."}})
            return True
        return False

    def reply(self, status, body, headers=None):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(data)

    def stream(self, events, pause, cut):
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True
        try:
            for count, (name, data) in enumerate(events):
                if cut and count == 3:
                    return
                line = f"event: {name}\n" if name else ""
                self.wfile.write((line + "data: " + (data if isinstance(data, str) else json.dumps(data)) + "\n\n").encode())
                self.wfile.flush()
                time.sleep(pause)
        except (BrokenPipeError, ConnectionResetError):
            print("The app closed the connection.")


def self_test(port):
    """Walks all four formats through the whole site without the app."""
    import urllib.request

    def post(path, body):
        request = urllib.request.Request(f"http://127.0.0.1:{port}{path}", json.dumps(body).encode(), {"Content-Type": "application/json"})
        with urllib.request.urlopen(request) as answer:
            return answer.read().decode()

    tools = [{"name": "write_file"}]
    for path, body in {
        "/v1/chat/completions": {"messages": [{"role": "user", "content": "a page"}], "tools": tools},
        "/v1/responses": {"input": [{"role": "user", "content": [{"type": "input_text", "text": "a page"}]}], "tools": tools},
        "/v1/messages": {"messages": [{"role": "user", "content": "a page"}], "tools": tools},
        "/v1beta/models/tea-maker-2:streamGenerateContent": {"contents": [{"role": "user", "parts": [{"text": "a page"}]}], "tools": tools},
    }.items():
        assert "write_file" in post(path, body), path
    found = json.loads(post("/v1/search", {"objective": "tea", "search_queries": ["tea"], "mode": "fast"}))
    assert found["results"][0]["excerpts"], found
    assert plan("search for tea", [])[2][0]["name"] == "web_search"
    assert plan("use the skill menu-page", [])[2][0]["arguments"] == {"name": "menu-page"}
    results, steps = [], []
    while True:
        _, _, calls = plan("a page", results)
        if not calls:
            break
        for item in calls:
            steps.append(item["name"])
            answer = "ok"
            if item["name"] == "check_preview" and "edit_file" not in steps:
                answer = "Script errors (1): Uncaught ReferenceError: shwo is not defined"
            if item["name"] == "edit_file" and '"' in item["arguments"]["old_text"]:
                answer = "old_text was not found in js/menu.js"
            results.append((item["name"], answer))
    assert steps == ["write_file"] * 4 + ["check_preview", "edit_file", "edit_file", "check_preview"], steps
    print("All four formats answer, and the site is finished in", len(steps), "tool calls.")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--self-test", action="store_true", help="check all formats and exit")
    options = parser.parse_args()
    server = ThreadingHTTPServer(("127.0.0.1", 0 if options.self_test else options.port), Handler)
    if options.self_test:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self_test(server.server_address[1])
        return
    print(f"Listening on http://127.0.0.1:{options.port} (stop with Ctrl+C)")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
