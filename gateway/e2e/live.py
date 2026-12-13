"""HTTP helpers and process control shared by the opt-in live contract tests.

Nothing here reaches a paid provider by itself: the tests that do live behind
the ``paid`` fixture. Every helper keeps bearer tokens, pairing codes and
upstream credentials out of assertion messages.
"""

from __future__ import annotations

import hashlib
import io
import json
import os
import re
import socket
import subprocess
import sys
import time
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread
from typing import Any
from urllib.parse import urlencode

import httpx
import pytest
import segno
from starlette.routing import Route

from opdgw import amr, assets, audio, auth, jobs, od, pipeline


def od_gate(config: pytest.Config, message: str) -> None:
    """Skip a missing Open Design prerequisite, or fail under ``--require-od``.

    ``--require-od`` is the caller's assertion that a daemon and its fixtures
    must be present: a verification run may not pass by not running. The same
    condition that would skip there fails with the reason attached.
    """
    if config.getoption("--require-od"):
        pytest.fail(f"--require-od: {message}")
    pytest.skip(message)


#: Every route the gateway serves, used to sweep auth and build the report table.
ROUTES: list[Route] = [
    Route("/v1/health", lambda request: None),
    Route("/v1/status", lambda request: None),
]
for _module in (auth, jobs, assets, amr, audio, pipeline, od):
    ROUTES.extend(_module.routes)

#: Routes that are public by contract.
PUBLIC_PATHS = {"/v1/health", "/v1/pair"}

#: Capability-addressed previews authorize by scope, not by bearer.
PREVIEW_PREFIX = "/v1/od/preview/"

#: Gateway processes for auxiliary listeners; the lane owns 18810-18819.
AUX_PORT_RANGE = range(18812, 18820)

#: Cheapest published fixed-price image (seedream-5.0-flash) and a 480p/4 s
#: HappyWan video; speech and music stay at or below ten seconds.
IMAGE_MODEL = "seedream-5.0-flash"
IMAGE_PARAMS = {"output": {"aspect_ratio": "16:9", "resolution": "1K"}}
VIDEO_MODEL = "happywan"
VIDEO_PARAMS = {"resolution": "480p", "ratio": "16:9"}
SPEECH_MODEL = "byteplus-tts-2"
SPEECH_VOICE = "en_female_stokie_uranus_bigtts"
MUSIC_MODEL = "elevenlabs-music-v2"

#: Absolute host paths the proxy must never expose.
HOST_PATH_RE = re.compile(
    r"(?<![\w./-])/(?:home|root|tmp|var|mnt|srv|opt|usr|etc|fast|Users)(?:/[\w.@%+-]+)+"
)


def route_name(method: str, path: str) -> str:
    """The contract path for a request, never a capability URL."""
    for route in ROUTES:
        if method in route.methods and route.path_regex.fullmatch(path):
            return f"{method} {route.path}"
    return f"{method} {path}"


def auth_routes() -> list[tuple[str, str]]:
    """(method, path) pairs that must reject a missing bearer."""
    return [
        (method, route.path)
        for route in ROUTES
        for method in sorted(route.methods - {"HEAD"})
        if route.path not in PUBLIC_PATHS and not route.path.startswith(PREVIEW_PREFIX)
    ]


def allocate_port(start: int = AUX_PORT_RANGE.start, stop: int = AUX_PORT_RANGE.stop) -> int:
    """First free loopback port in the lane's auxiliary range."""
    for candidate in range(start, stop):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
            probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            try:
                probe.bind(("127.0.0.1", candidate))
            except OSError:
                continue
            return candidate
    raise RuntimeError(f"no free port in {start}-{stop - 1}")


def ffmpeg(*args: str) -> bytes:
    return subprocess.check_output(["ffmpeg", "-v", "error", *args, "pipe:1"], timeout=120)


def ffmpeg_file(*args: str) -> bytes:
    """Run ffmpeg that writes a single named output into a private temp file."""
    import tempfile

    with tempfile.TemporaryDirectory() as directory:
        target = Path(directory) / "out"
        subprocess.run(
            ["ffmpeg", "-v", "error", *args, str(target)],
            check=True,
            timeout=120,
            capture_output=True,
        )
        return target.read_bytes()


def probe(data: bytes) -> dict:
    result = subprocess.run(
        ["ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", "pipe:0"],
        input=data,
        capture_output=True,
        check=True,
        timeout=30,
    )
    return json.loads(result.stdout)


def probe_asset(gateway: Gateway, asset_id: str) -> dict:
    response = gateway.request("GET", f"/assets/{asset_id}/content")
    return probe(response.content)


def check_response(response: httpx.Response, status: int | tuple[int, ...]) -> httpx.Response:
    expected = (status,) if isinstance(status, int) else status
    if response.status_code not in expected:
        reason = ""
        try:
            payload = response.json()
        except (json.JSONDecodeError, UnicodeDecodeError):
            payload = None
        if isinstance(payload, dict) and isinstance(payload.get("error"), dict):
            error = payload["error"]
            reason = f" {error.get('code')}: {error.get('message')}"
        raise AssertionError(
            f"{route_name(response.request.method, response.request.url.path)}: "
            f"expected {status}, got {response.status_code}{reason}"
        )
    return response


def parse_events(lines: Iterator[str]):
    """Yield (event, id, data) for each complete SSE frame."""
    fields: dict[str, str] = {}
    data: list[str] = []
    for line in lines:
        if not line:
            if data:
                yield fields.get("event", "message"), fields.get("id"), "\n".join(data)
            fields.clear()
            data.clear()
        elif not line.startswith(":"):
            key, _, value = line.partition(":")
            if key == "data":
                data.append(value.lstrip())
            else:
                fields[key] = value.lstrip()


def collect_events(lines: Iterator[str], predicate: Callable[[dict], bool], *, limit: int = 500):
    """(events, payload) until a JSON ``data`` frame matches ``predicate``."""
    seen: list[dict] = []
    for kind, event_id, data in parse_events(lines):
        try:
            payload = json.loads(data)
        except json.JSONDecodeError:
            payload = {"raw": data}
        item = {"event": kind, "id": event_id, "data": payload}
        seen.append(item)
        if predicate(item):
            return seen, item
        if len(seen) >= limit:
            break
    return seen, None


def pairing_symbol(code: str, url: str, fingerprint: str) -> str:
    """The terminal QR a maintainer scans: URL + one-time code + pinned leaf."""
    link = "opdapk://pair?" + urlencode({"url": url, "code": code, "fp": fingerprint})
    symbol = io.StringIO()
    segno.make(link, micro=False).terminal(out=symbol, compact=True, border=2)
    return symbol.getvalue()


def pairing_link(code: str, url: str, fingerprint: str) -> str:
    return "opdapk://pair?" + urlencode({"url": url, "code": code, "fp": fingerprint})


def wait_event(events, name: str, match=None, *, pings: int = 2) -> dict:
    """Next named event payload, tolerating unrelated frames.

    Pings bound the wait: each one is a 15 s heartbeat, so a missing event fails
    instead of hanging the run.
    """
    for _ in range(pings + 1):
        while True:
            kind, _, data = next(events)
            if kind != "ping":
                break
        if kind == name:
            payload = json.loads(data)
            if match is None or match(payload):
                return payload
    raise AssertionError(f"no {name} event within {pings} pings")


def await_ping(events, *, limit: float = 30) -> float:
    """Consume frames until a ping; returns the monotonic arrival time."""
    deadline = time.monotonic() + limit
    while time.monotonic() < deadline:
        if next(events)[0] == "ping":
            return time.monotonic()
    raise AssertionError("no ping within the deadline")


def absolute_paths(value: Any) -> list[str]:
    """Every absolute host path found in a decoded JSON value."""
    found: list[str] = []

    def walk(item: Any) -> None:
        if isinstance(item, str):
            found.extend(HOST_PATH_RE.findall(item))
        elif isinstance(item, dict):
            for key, nested in item.items():
                walk(key)
                walk(nested)
        elif isinstance(item, list):
            for nested in item:
                walk(nested)

    walk(value)
    return found


class Gateway:
    """A paired client for one running gateway."""

    def __init__(self, url: str, data_dir: Path, record=None, *, verify: bool = True):
        self.url = url.rstrip("/")
        self.data_dir = Path(data_dir)
        self.record = record
        self.http = httpx.Client(
            base_url=self.url,
            timeout=httpx.Timeout(180, connect=10),
            verify=verify,
            trust_env=False,
            follow_redirects=False,
            event_hooks={"response": [record]} if record else None,
        )
        self.headers: dict[str, str] = {}
        self.device: str | None = None

    def close(self) -> None:
        self.http.close()

    def pair_code(self, ttl_seconds: float | None = None) -> str:
        """Mint a one-time pairing code in the data directory the server uses."""
        manager = auth.Auth(self.data_dir)
        if ttl_seconds is None:
            return manager.issue_code()
        return manager.issue_code(ttl_seconds=ttl_seconds)

    def pair(self, fingerprint: str = "none", *, cli: bool = False,
             name: str = "Live contract tests") -> str:
        """Pair a device; returns the one-time code that was consumed.

        ``cli`` compares the terminal QR with an independently built symbol,
        which is how the TLS test proves the fingerprint the daemon serves.
        """
        if cli:
            output = subprocess.check_output(
                [
                    str(Path(sys.executable).with_name("opdgw")),
                    "pair",
                    "--url",
                    self.url,
                    "--data-dir",
                    str(self.data_dir),
                ],
                text=True,
                timeout=20,
                env={**os.environ, "NO_COLOR": "1"},
            )
            match = re.search(r"Pairing code: (\d{8})\b", output)
            if not match:
                raise AssertionError("opdgw pair printed no pairing code")
            code = match.group(1)
            if not output.rstrip().endswith(pairing_symbol(code, self.url, fingerprint).rstrip()):
                raise AssertionError("pairing QR does not encode the served certificate and URL")
        else:
            code = auth.Auth(self.data_dir).issue_code()
        body = {"code": code, "deviceName": name}
        if fingerprint != "none":
            body["pinSha256"] = fingerprint
        result = self.post("/pair", body)
        if fingerprint != "none":
            assert result["pinSha256"] == fingerprint
        self.device = result["deviceId"]
        self.headers = {"Authorization": "Bearer " + result["token"]}
        return code

    def request(self, method: str, path: str, status: int | tuple[int, ...] = 200, *,
                public: bool = False, headers: dict[str, str] | None = None, **kwargs):
        supplied = {} if public else self.headers
        response = self.http.request(
            method, "/v1" + path, headers=supplied | (headers or {}), **kwargs
        )
        return check_response(response, status)

    def call(self, method: str, path: str, *, public: bool = False, **kwargs) -> httpx.Response:
        """Unasserted request for tests that inspect raw status/headers."""
        supplied = {} if public else self.headers
        return self.http.request(
            method,
            "/v1" + path,
            headers=supplied | kwargs.pop("headers", {}),
            **kwargs,
        )

    def get(self, path: str, **kwargs):
        return self.request("GET", path, **kwargs).json()

    def post(self, path: str, body, status: int | tuple[int, ...] = 200):
        return self.request("POST", path, status, json=body).json()

    def error(self, method: str, path: str, status: int, code: str, **kwargs) -> dict | None:
        error = self.request(method, path, status, **kwargs).json()["error"]
        assert error["code"] == code, error
        assert error["message"] and isinstance(error["retryable"], bool), error
        detail = error.get("detail")
        return detail if isinstance(detail, dict) else detail

    def upload(self, name: str, content: bytes, mime: str, **kwargs) -> dict:
        asset = self.request(
            "POST", "/assets", 201, files={"file": (name, content, mime)}, **kwargs
        ).json()
        assert asset["sha256"] == hashlib.sha256(content).hexdigest(), asset
        assert asset["origin"] == "upload" and asset["bytes"] == len(content), asset
        return asset

    def wait(self, job_id: str, expected: str = "succeeded", timeout: float = 480) -> dict:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            job = self.get(f"/jobs/{job_id}")
            if job["status"] in {"succeeded", "canceled", "failed"}:
                assert job["status"] == expected, (job["kind"], job["status"], job["error"])
                return job
            time.sleep(0.35 if job["kind"].startswith(("media.", "compose.")) else 1)
        raise TimeoutError(f"job {job_id} still active; never resubmit automatically")

    def settle(self, job_id: str, timeout: float = 480) -> dict:
        """Wait for any terminal state; provider refusals are a legitimate outcome."""
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            job = self.get(f"/jobs/{job_id}")
            if job["status"] in {"succeeded", "failed", "canceled"}:
                return job
            time.sleep(1)
        raise TimeoutError(f"job {job_id} still active; never resubmit automatically")

    def job(self, path: str, body, expected: str = "succeeded", timeout: float = 480) -> dict:
        created = self.request("POST", path, 202, json=body).json()
        return self.wait(created["id"], expected, timeout)

    @contextmanager
    def events(self, path: str = "/events", **headers):
        with self.http.stream(
            "GET",
            "/v1" + path,
            headers=self.headers | headers,
            timeout=httpx.Timeout(120, connect=10),
        ) as response:
            check_response(response, 200)
            assert response.headers["content-type"].startswith("text/event-stream")
            yield parse_events(response.iter_lines())


@dataclass
class RecordedRequest:
    method: str
    path: str
    headers: dict[str, str]
    body: bytes


@dataclass
class StubDaemon:
    """A tiny daemon stand-in that records exactly what the proxy sent."""

    url: str
    requests: list[RecordedRequest] = field(default_factory=list)
    status: int = 200
    body: bytes = b"{}"
    headers: dict[str, str] = field(default_factory=lambda: {"content-type": "application/json"})
    responder: Callable[[RecordedRequest], tuple[int, dict[str, str], bytes]] | None = None

    def paths(self) -> list[str]:
        return [request.path for request in self.requests]


@contextmanager
def stub_daemon() -> Iterator[StubDaemon]:
    """An HTTP server that answers every request, and remembers the headers."""
    state = StubDaemon(url="")

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def _answer(self) -> None:
            length = int(self.headers.get("content-length") or 0)
            body = self.rfile.read(length) if length else b""
            request = RecordedRequest(
                self.command, self.path, {key.lower(): value for key, value in self.headers.items()},
                body,
            )
            state.requests.append(request)
            if state.responder is not None:
                status, headers, payload = state.responder(request)
            else:
                status, headers, payload = state.status, state.headers, state.body
            self.send_response(status)
            for key, value in headers.items():
                self.send_header(key, value)
            self.send_header("content-length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        do_GET = _answer
        do_POST = _answer
        do_PUT = _answer
        do_DELETE = _answer

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002 - stdlib signature
            return

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    state.url = f"http://127.0.0.1:{server.server_address[1]}"
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield state
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


def http_status(host: str, port: int, path: str = "/v1/health", timeout: float = 5) -> bytes:
    """Send plain HTTP to a listener and return the raw reply (or b"" on refusal)."""
    try:
        with socket.create_connection((host, port), timeout=timeout) as connection:
            connection.sendall(
                f"GET {path} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n".encode()
            )
            chunks = []
            while True:
                chunk = connection.recv(65536)
                if not chunk:
                    break
                chunks.append(chunk)
            return b"".join(chunks)
    except OSError:
        return b""


@contextmanager
def temporary_gateway(
    root: Path,
    port: int,
    *,
    tls: bool = False,
    daemon: str | None = None,
    ttl: float | None = None,
    paid_per_day: int = 1,
    amr_key: str | None = None,
    extra_env: dict[str, str] | None = None,
    wait: float = 20,
) -> Iterator[Gateway]:
    """A separate gateway process and state directory for destructive limits.

    It never inherits the real AMR key unless ``amr_key`` is given (tests pass a
    dummy value to reach a budget gate behind the configuration check).
    """
    root = Path(root)
    root.mkdir(parents=True, exist_ok=True)
    env = {key: value for key, value in os.environ.items() if key != "AMR_API_KEY"}
    env.pop("OD_API_TOKEN", None)
    env.setdefault("TMPDIR", str(root / "tmp"))
    (root / "tmp").mkdir(exist_ok=True)
    if amr_key:
        env["AMR_API_KEY"] = amr_key
    if extra_env:
        env |= extra_env
    gateway_root = Path(__file__).resolve().parents[1]
    interpreter = sys.executable
    if ttl is not None:
        command = [interpreter, "-m", "e2e.expiry", str(root), str(port), daemon or "", str(ttl)]
        cwd = gateway_root
    else:
        command = [
            interpreter,
            "-m",
            "opdgw.cli",
            "serve",
            "--port",
            str(port),
            "--data-dir",
            str(root),
            "--paid-per-day",
            str(paid_per_day),
        ]
        if tls:
            command.extend(["--host", "0.0.0.0"])
        if daemon:
            command.extend(["--od-url", daemon])
        cwd = gateway_root
    url = f"{'https' if tls else 'http'}://127.0.0.1:{port}"
    log_path = root / "serve.log"
    with log_path.open("wb") as log:
        process = subprocess.Popen(
            command,
            env=env,
            cwd=cwd,
            stdout=log,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )
    client = Gateway(url, root, verify=not tls)
    try:
        deadline = time.monotonic() + wait
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise AssertionError(
                    f"temporary gateway exited {process.returncode}:\n"
                    f"{log_path.read_text(errors='replace')[-2000:]}"
                )
            try:
                if client.get("/health", public=True)["ok"]:
                    # A parallel run may hold the port; only our own process
                    # answering /health proves the listener belongs to this run.
                    time.sleep(0.2)
                    if process.poll() is not None:
                        raise AssertionError(
                            f"port {port} was taken by another listener: the temporary "
                            f"gateway exited {process.returncode}"
                        )
                    break
            except (httpx.ConnectError, httpx.ReadError, httpx.RemoteProtocolError):
                pass
            time.sleep(0.1)
        else:
            raise AssertionError(f"temporary gateway did not answer on {port}")
        yield client
    finally:
        client.http.close()
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=10)
