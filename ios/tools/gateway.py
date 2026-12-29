#!/usr/bin/env python3
"""A pretend gateway for the UI tests of OPD Studio, with a certificate that only its pairing link vouches for.
Two assets, one design project and its page.  Usage: gateway.py PORT FOLDER
Writes FOLDER/pair-link.txt, and FOLDER/bad-link.txt with the fingerprint of another certificate."""
import hashlib, importlib.util, json, re, ssl, subprocess, sys, tempfile, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

spec = importlib.util.spec_from_file_location("cloud", Path(__file__).parents[2] / "tools" / "mock-cloud.py")
cloud = importlib.util.module_from_spec(spec); spec.loader.exec_module(cloud)
PORT, FOLDER = int(sys.argv[1]), Path(sys.argv[2])
CODE, TOKEN, SCOPE = "12345678", "token-of-the-tests-0123456789abcdef", "scope-0123456789abcdef"
NOW = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
PICTURE = cloud.picture(640, 400)


def asset(id, name, kind, mime, data, width, height, seconds=None):
    return {"id": id, "kind": kind, "mime": mime, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), "name": name, "width": width, "height": height,
            "durationSec": seconds, "createdAt": NOW, "origin": "upload", "synthetic": False, "provenance": None, "jobId": None}


FILES = {"a1": (PICTURE, "image/png"), "a2": (cloud.VIDEO, "video/mp4")}
ASSETS = [asset("a1", "harbour.png", "image", "image/png", PICTURE, 640, 400), asset("a2", "waves.mp4", "video", "video/mp4", cloud.VIDEO, 160, 90, 2.0)]
PROJECT = {"id": "p1", "name": "Harbour Bakery", "createdAt": 1760000000000, "updatedAt": 1760000000000, "metadata": {"kind": "prototype", "entryFile": "index.html"}, "status": {"value": "succeeded"}}
SITE = {
    "index.html": ("text/html", b"""<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Harbour Bakery</title>
<link rel="stylesheet" href="css/site.css"><h1>Bread every morning</h1><p id="note">No script yet</p><p><a href="about.html">About the bakery</a></p><script src="site.js"></script></html>"""),
    "about.html": ("text/html", b"<!doctype html><meta name=viewport content=width=device-width><title>About</title><h1>Since 1921</h1>"),
    "css/site.css": ("text/css", b"body{font:18px system-ui;margin:24px;background:#fff4e2;color:#3a2a18}h1{font-size:38px}"),
    "site.js": ("text/javascript", b"document.getElementById('note').textContent = 'Script ran on ' + getComputedStyle(document.body).backgroundColor;"),
}
ANSWERS = {
    "status": {"gateway": {"name": "Test gateway", "version": "0.3.0"}, "amr": {"configured": True}, "openDesign": {"reachable": True, "version": "1.0"},
               "pipeline": {"ffmpeg": True, "ffprobe": True, "chromium": True}, "budget": {"paidPerDay": 20, "usedToday": 1}},
    "devices": {"items": [{"id": "d1", "name": "iPhone", "current": True}]}, "jobs": {"items": []}, "platforms": [], "amr/models": {"items": []}, "compose/templates": [],
    "assets": {"items": ASSETS}, "assets/a1": ASSETS[0], "assets/a2": ASSETS[1],
    "od/status": {"reachable": True, "version": "1.0", "auth": True}, "od/projects": {"projects": [PROJECT]}, "od/projects/p1": {"project": PROJECT},
    "od/projects/p1/files": {"files": [{"name": name, "path": name, "type": "file", "size": len(data), "mime": mime} for name, (mime, data) in SITE.items()]},
    "od/projects/p1/export/manifest": {"entryFile": "index.html"}, "od/projects/p1/conversations": {"conversations": []}, "od/runs": {"runs": []},
}


class Gateway(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def reply(self, status, body, kind="application/json", **headers):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        for name, value in headers.items():
            self.send_header(name.replace("_", "-"), value)
        self.end_headers()
        self.wfile.write(data)

    def fail(self, status, code, message):
        self.reply(status, {"error": {"code": code, "message": message, "retryable": False}})

    def path_of(self):
        path = self.path.split("?")[0].removeprefix("/v1/")
        if path in ("health", "pair") or path.startswith("od/preview/") or self.headers.get("Authorization") == "Bearer " + TOKEN:
            return path
        self.fail(401, "unauthorized", "This device is not paired.")

    def do_GET(self):
        path = self.path_of()
        if path is None:
            return
        if path == "health":
            return self.reply(200, {"ok": True, "name": "Test gateway", "version": "0.3.0", "tls": True})
        if path == "events":
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Connection", "close")
            self.end_headers()
            while True:
                self.wfile.write(b"event: ping\ndata: {}\n\n"); self.wfile.flush()
                time.sleep(5)
        if found := re.fullmatch(r"assets/(\w+)/(content|thumbnail)", path):
            data, kind = FILES[found[1]] if found[2] == "content" else (PICTURE, "image/png")
            if asked := re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", "")):
                first, last = int(asked[1]), min(int(asked[2] or len(data)), len(data) - 1)
                return self.reply(206, data[first:last + 1], kind, Accept_Ranges="bytes", Content_Range=f"bytes {first}-{last}/{len(data)}")
            return self.reply(200, data, kind, Accept_Ranges="bytes")
        if path.startswith(f"od/preview/{SCOPE}/") and (file := path.split("/", 3)[3]) in SITE:
            return self.reply(200, SITE[file][1], SITE[file][0], Content_Security_Policy="sandbox allow-scripts")
        if path in ANSWERS:
            return self.reply(200, ANSWERS[path])
        self.fail(404, "not_found", "There is no " + path)

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        path = self.path_of()
        if path is None:
            return
        if path == "pair":
            if json.loads(body)["code"] != CODE:
                return self.fail(401, "unauthorized", "That pairing code is wrong or has expired.")
            return self.reply(200, {"token": TOKEN, "deviceId": "d1", "gateway": {"name": "Test gateway", "version": "0.3.0"}})
        if path == "od/projects/p1/preview-scope":
            entry = json.loads(body or b"{}").get("entry") or "index.html"
            return self.reply(200, {"scope": SCOPE, "url": f"https://127.0.0.1:{PORT}/v1/od/preview/{SCOPE}/{entry}", "expiresAt": int(time.time() * 1000) + 1_800_000})
        self.fail(404, "not_found", "There is no " + path)

    def handle(self):
        try:
            super().handle()
        except (ConnectionError, ssl.SSLError) as problem:
            print("gone:", problem, file=sys.stderr)


with tempfile.TemporaryDirectory() as folder:
    cert, key = folder + "/cert.pem", folder + "/key.pem"
    subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-days", "30", "-subj", "/CN=opdgw",
                    "-keyout", key, "-out", cert], check=True, stderr=subprocess.DEVNULL)
    pin = hashlib.sha256(ssl.PEM_cert_to_DER_cert(Path(cert).read_text())).hexdigest()
    secure = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    secure.load_cert_chain(cert, key)
server = ThreadingHTTPServer(("127.0.0.1", PORT), Gateway)
server.daemon_threads = True
server.socket = secure.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
for name, print_ in ("pair-link", pin), ("bad-link", "0" * 64):
    (FOLDER / (name + ".txt")).write_text(f"opdapk://pair?url=https%3A%2F%2F127.0.0.1%3A{PORT}&code={CODE}&fp={print_}")
server.serve_forever()
