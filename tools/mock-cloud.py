#!/usr/bin/env python3
"""A pretend Open Design Cloud for trying OPD Studio's standalone mode without a real key.

Python's standard library only. It serves the media catalogue, accepts the one key given on the command
line, and plays image, video and audio tasks to an end. Nothing is generated and nothing is charged.

    python3 tools/mock-cloud.py --key pretend-key-1234      # listens on 127.0.0.1:8899
    adb reverse tcp:8899 tcp:8899                           # lets a phone or an emulator reach it
    ./gradlew :app:installDebug -PopdCloudUrl=http://127.0.0.1:8899

Then choose "Use an Open Design key" in the app and paste the same key. Any other key is refused.

A task waits two seconds, runs for four and succeeds. Words in the prompt change that:

    "broke"     the task is accepted and then fails with insufficient_balance
    "refuse"    the request itself is refused with insufficient_balance (HTTP 402)
    "slow"      the task waits in the queue for two minutes, long enough to cancel it
    "lost"      the first answer to the request is dropped, so the app has to send it again

The answers follow the public documentation. Shapes it does not show (the model list's envelope, the
fields of a finished task beyond assets[0].url and error.code) are this script's guesses, as they are
the app's, so passing here does not prove them.
"""

import argparse
import base64
import io
import json
import math
import struct
import threading
import time
import uuid
import wave
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

CATALOGUE = Path(__file__).resolve().parent.parent / "research" / "cloud-fixtures" / "catalog.json"
MEDIA = "/api/v1/media/"
LOCK = threading.Lock()
TASKS, SENT, UPLOADS = {}, {}, {}

# Two seconds of a test pattern, 160x90, made with ffmpeg's own generator.
VIDEO = base64.b64decode(
    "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"
)


def picture(width=512, height=512):
    """A PNG of two blended colours."""
    rows = b"".join(
        b"\0" + b"".join(bytes((40 + 180 * x // width, 90, 200 - 150 * y // height)) for x in range(width)) for y in range(height)
    )

    def chunk(name, data):
        return struct.pack(">I", len(data)) + name + data + struct.pack(">I", zlib.crc32(name + data))

    header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def tone(seconds=2, rate=16000):
    """A WAV with one soft note."""
    out = io.BytesIO()
    with wave.open(out, "wb") as sound:
        sound.setnchannels(1)
        sound.setsampwidth(2)
        sound.setframerate(rate)
        sound.writeframes(b"".join(struct.pack("<h", int(6000 * math.sin(2 * math.pi * 440 * n / rate))) for n in range(seconds * rate)))
    return out.getvalue()


FILES = {"images": (picture(), "image/png"), "videos": (VIDEO, "video/mp4"), "audio": (tone(), "audio/wav")}


def models():
    return json.loads(CATALOGUE.read_text(encoding="utf-8"))["models"]


def failure(code, message, **more):
    return {"error": {"code": code, "message": message, "type": "invalid_request_error", **more}}


NO_MONEY = failure("insufficient_balance", "The workspace balance is too low. Required credits: 400")


def state(task):
    age = time.time() - task["at"]
    if task["cancelled"]:
        return "cancelled"
    if age < (120 if "slow" in task["words"] else 2):
        return "queued"
    if age < (126 if "slow" in task["words"] else 6):
        return "running"
    return "failed" if "broke" in task["words"] else "succeeded"


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    key = ""

    def do_GET(self):
        path = self.path.split("?")[0]
        if path == "/api/v1/public/media/catalog":
            return self.send(200, CATALOGUE.read_bytes(), "application/json")
        if path.startswith("/signed/"):
            # A signed address takes no key, and the app must not offer one.
            if self.headers.get("Authorization"):
                return self.reply(400, failure("unexpected_authorization", "The key was sent to a signed address."))
            data, mime = FILES[path.split("/")[2]]
            return self.send(200, data, mime)
        if self.refused():
            return None
        parts = path.removeprefix(MEDIA).split("/")
        if parts == ["models"]:
            rows = [{"model": m["model"], "kind": m["kind"], "enabled": True, "endpoints": m["endpoints"], "limits": m["limits"]} for m in models()]
            return self.reply(200, {"models": rows})
        if len(parts) >= 3 and parts[1] == "tasks" and parts[2] in TASKS:
            task = TASKS[parts[2]]
            now = state(task)
            if parts[3:] == ["content"]:
                if now != "succeeded":
                    return self.reply(409, {"error": "video_content_not_ready"})
                return self.reply(302, {}, {"Location": self.signed(task)})
            answer = {"task_id": parts[2], "status": now}
            if now == "failed":
                answer |= NO_MONEY
            if now == "succeeded" and task["family"] != "videos":
                answer["assets"] = [{"asset_id": "asset-" + parts[2], "url": self.signed(task)}]
            return self.reply(200, answer)
        return self.reply(404, {"error": "video_task_not_found" if parts[0] == "videos" else "not_found"})

    def do_POST(self):
        body = json.loads(self.body() or b"{}")
        if self.refused():
            return None
        parts = self.path.split("?")[0].removeprefix(MEDIA).split("/")
        if parts == ["uploads"]:
            asset = "upload-" + uuid.uuid4().hex[:12]
            UPLOADS[asset] = "waiting"
            address = f"http://{self.headers['Host']}/upload/{asset}"
            return self.reply(201, {"asset_id": asset, "upload_url": address, "upload_expires_in_seconds": 600})
        if len(parts) == 3 and parts[0] == "uploads" and parts[2] == "commit":
            if UPLOADS.get(parts[1]) != "stored":
                return self.reply(409, failure("upload_missing", "Nothing was uploaded for this asset."))
            UPLOADS[parts[1]] = "committed"
            return self.reply(200, {"asset_id": parts[1], "status": "committed"})
        if parts[0] in FILES and len(parts) == 2:
            return self.submit(parts[0], body)
        return self.reply(404, {"error": "not_found"})

    def submit(self, family, body):
        once = self.headers.get("Idempotency-Key", "")
        if not once or len(once) > 128:
            return self.reply(400, failure("invalid_idempotency_key", "Send an Idempotency-Key of at most 128 characters."))
        words = json.dumps(body, ensure_ascii=False).lower()
        for image in body.get("images", []):
            name = image["asset_id"] if isinstance(image, dict) else image
            if UPLOADS.get(name) != "committed":
                return self.reply(400, failure("invalid_asset", "A reference image was not uploaded."))
        if "refuse" in words:
            return self.reply(402, NO_MONEY)
        with LOCK:
            known = SENT.get(once)
            if known and known[0] != body:
                return self.reply(409, failure("idempotency_key_reused", "This key belongs to a different request."))
            if not known:
                task = "task-" + uuid.uuid4().hex[:12]
                TASKS[task] = {"family": family, "words": words, "at": time.time(), "cancelled": False}
                SENT[once] = (body, task)
                print(f"New {family} task {task}: {body.get('model')}")
            task = SENT[once][1]
        if not known and "lost" in words:
            self.close_connection = True
            return None
        return self.reply(202, {"task_id": task, "status": "queued"})

    def do_PUT(self):
        self.body()
        name = self.path.removeprefix("/upload/")
        if self.headers.get("Authorization") or name not in UPLOADS:
            return self.reply(400, failure("bad_upload", "This address takes the file and nothing else."))
        UPLOADS[name] = "stored"
        return self.reply(200, {})

    def do_DELETE(self):
        if self.refused():
            return None
        parts = self.path.removeprefix(MEDIA).split("/")
        task = TASKS.get(parts[2]) if len(parts) == 3 and parts[0] in ("images", "videos") else None
        if not task:
            return self.reply(404, {"error": "video_task_not_found"})
        if state(task) not in ("queued", "cancelled"):
            return self.reply(409, {"error": "video_task_not_queued"})
        task["cancelled"] = True
        return self.reply(200, {"task_id": parts[2], "status": "cancelled"})

    def signed(self, task):
        return f"http://{self.headers['Host']}/signed/{task['family']}/{uuid.uuid4().hex}"

    def refused(self):
        given = self.headers.get("Authorization", "")
        if given in ("Bearer " + key for key in self.key.split(",")):
            return False
        code, words = ("invalid_api_key", "This key is not valid.") if given else ("missing_api_key", "Send a key.")
        self.reply(401, failure(code, words))
        return True

    def body(self):
        return self.rfile.read(int(self.headers.get("Content-Length", 0)))

    def reply(self, status, body, headers=None):
        self.send(status, json.dumps(body).encode(), "application/json", headers)

    def send(self, status, data, mime, headers=None):
        self.send_response(status)
        for name, value in {"Content-Type": mime, "Content-Length": str(len(data)), **(headers or {})}.items():
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(data)


def self_test(port, key):
    """Plays one task of each kind to its end, and one failure, without the app."""
    import urllib.error
    import urllib.request

    def ask(method, path, body=None, auth=key, once=None):
        headers = {"Content-Type": "application/json"}
        if auth:
            headers["Authorization"] = "Bearer " + auth
        if once:
            headers["Idempotency-Key"] = once
        address = path if path.startswith("http") else f"http://127.0.0.1:{port}{path}"
        data = json.dumps(body).encode() if body is not None else None
        try:
            with urllib.request.urlopen(urllib.request.Request(address, data, headers, method=method)) as answer:
                return answer.status, answer.read()
        except urllib.error.HTTPError as error:
            return error.code, error.read()

    assert ask("GET", MEDIA + "models", auth="another-key")[0] == 401
    assert len(json.loads(ask("GET", MEDIA + "models")[1])["models"]) == len(models())
    sent = {}
    for name, route, prompt in (("image", "images/generations", "a"), ("video", "videos/tasks", "b"), ("audio", "audio/speech", "c"), ("fails", "images/generations", "broke")):
        status, answer = ask("POST", MEDIA + route, {"model": "m", "prompt": prompt}, once=name)
        again = ask("POST", MEDIA + route, {"model": "m", "prompt": prompt}, once=name)[1]
        assert status == 202 and answer == again, name
        sent[name] = f"{MEDIA}{route.split('/')[0]}/tasks/{json.loads(answer)['task_id']}"
    time.sleep(6.5)
    done = {name: json.loads(ask("GET", path)[1]) for name, path in sent.items()}
    assert [row["status"] for row in done.values()] == ["succeeded"] * 3 + ["failed"], done
    assert ask("GET", done["image"]["assets"][0]["url"], auth=None)[1].startswith(b"\x89PNG")
    assert ask("GET", done["audio"]["assets"][0]["url"], auth=None)[1].startswith(b"RIFF")
    assert done["fails"]["error"]["code"] == "insufficient_balance"
    print("An image, a video and an audio task succeed, and one fails for lack of balance.")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--key", help="the key to accept, at least 8 characters; several, separated by commas, to try more than one account")
    parser.add_argument("--port", type=int, default=8899)
    parser.add_argument("--self-test", action="store_true", help="play one task of each kind and exit")
    options = parser.parse_args()
    if not options.self_test and any(len(key) < 8 for key in (options.key or "").split(",")):
        parser.error("give the key to accept with --key, at least 8 characters")
    Handler.key = options.key or "pretend-key-1234"
    server = ThreadingHTTPServer(("127.0.0.1", 0 if options.self_test else options.port), Handler)
    if options.self_test:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self_test(server.server_address[1], Handler.key)
        return
    print(f"Listening on http://127.0.0.1:{options.port} (stop with Ctrl+C)")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
