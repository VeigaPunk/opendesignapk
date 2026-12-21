"""Contract tests for the wave-2 amendments in ``CONTRACT.md``.

Every test is offline: one fake upstream HTTP server on loopback answers both the
AMR catalogs/generation routes and the Open Design daemon routes. The gateway is
built through the shared ``conftest.py`` fixtures so it keeps its normal auth,
middleware and job plumbing. No test needs a live daemon, AMR credentials, or a
network destination other than ``127.0.0.1``.
"""

from __future__ import annotations

import base64
import json
import shutil
import subprocess
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any

import pytest
from starlette.testclient import TestClient

# Allow `pytest` from the gateway directory without an installed editable package.
_SRC = Path(__file__).resolve().parents[1] / "src"
if _SRC.is_dir() and str(_SRC) not in sys.path:
    sys.path.insert(0, str(_SRC))

from opdgw import od as od_module  # noqa: E402 - after the src bootstrap
from opdgw import pipeline as pipeline_module  # noqa: E402 - after the src bootstrap

TERMINAL = frozenset({"succeeded", "failed", "canceled"})
PNG_1X1 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
)

#: Paths the fake upstream treats as paid generation submissions.
_SUBMIT_SUFFIXES = (
    "/images/generations",
    "/images/edits",
    "/videos/tasks",
    "/audio/speech",
    "/audio/music",
    "/audio/sound-effects",
)


def _json_bytes(payload: Any) -> bytes:
    return json.dumps(payload).encode("utf-8")


def _amr_models() -> list[dict[str, Any]]:
    return [
        {
            "id": "gpt-image-2",
            "enabled": True,
            "architecture": {"input_modalities": ["text", "image"], "output_modalities": ["image"]},
        },
        {
            "id": "happywan",
            "enabled": True,
            "architecture": {"input_modalities": ["text", "image"], "output_modalities": ["video"]},
        },
        {
            "id": "deepseek-v4.1-flash",
            "enabled": True,
            "architecture": {"input_modalities": ["text"], "output_modalities": ["text"]},
        },
    ]


def _amr_native() -> list[dict[str, Any]]:
    image_schema = {
        "type": "object",
        "properties": {
            "prompt": {"type": "string"},
            "n": {"type": "integer", "enum": [1]},
            "output_format": {"type": "string", "enum": ["png", "jpeg"]},
            "size": {"type": "string", "enum": ["1024x1024"]},
        },
    }
    video_schema = {
        "type": "object",
        "properties": {
            "prompt": {"type": "string"},
            "duration": {"type": "integer", "enum": [5]},
        },
    }
    speech_schema = {
        "type": "object",
        "required": ["parameters"],
        "properties": {
            "parameters": {
                "type": "object",
                "required": ["text"],
                "properties": {
                    "text": {"type": "string"},
                    "audio_params": {
                        "type": "object",
                        "properties": {"format": {"type": "string", "enum": ["mp3", "wav"]}},
                    },
                },
            },
            "voice": {"type": "string", "enum": ["alloy", "echo"]},
        },
    }
    return [
        {
            "model": "gpt-image-2",
            "kind": "image",
            "enabled": True,
            "description": "A test image model.",
            "endpoints": [
                {
                    "method": "POST",
                    "path": "/images/generations",
                    "input_schema": image_schema,
                }
            ],
            "capabilities": {
                "max_input_images": 4,
                "edits": True,
                "profiles": {
                    "generations": {"profiles": [{"aspect_ratio": "1:1", "resolution": "1K"}]}
                },
            },
            "limits": {"max_prompt_length": 4000},
        },
        {
            "model": "happywan",
            "kind": "video",
            "enabled": True,
            "description": "A test video model.",
            "endpoints": [
                {"method": "POST", "path": "/videos/tasks", "input_schema": video_schema}
            ],
            "capabilities": {"durations": {"values": [5]}, "resolutions": {"values": ["720p"]}},
            "limits": {"max_prompt_length": 2000},
        },
        {
            "model": "speech-1",
            "kind": "audio_speech",
            "enabled": True,
            "description": "A test speech model.",
            "endpoints": [
                {"method": "POST", "path": "/audio/speech", "input_schema": speech_schema}
            ],
            "capabilities": {},
            "limits": {"max_prompt_length": 1000},
        },
    ]


class _Upstream:
    """Route table and request log behind one loopback HTTP server."""

    def __init__(self) -> None:
        self.requests: list[dict[str, Any]] = []
        self.lock = threading.Lock()
        self.chat_replies: list[str] = []
        #: Answer for any task-status poll, so a failed generation can be
        #: exercised without a paid upstream call.
        self.task_status: dict[str, Any] | None = None
        self.json_routes: dict[tuple[str, str], Any] = {}
        self.raw_routes: dict[tuple[str, str], tuple[int, dict[str, str], bytes]] = {}
        self.amr_models = _amr_models()
        self.amr_native = _amr_native()
        self.version_payload: dict[str, Any] = {
            "version": {
                "version": "0.27.4",
                "packaged": False,
                "channel": "development",
                "capabilities": {"slideRenderer": False},
            }
        }

    def _chat_reply(self) -> str:
        with self.lock:
            return self.chat_replies.pop(0) if self.chat_replies else "{}"

    def respond(
        self,
        method: str,
        path: str,
        headers: dict[str, str],
        body: bytes,
    ) -> tuple[int, dict[str, str], bytes]:
        key = (method, path)
        if key in self.raw_routes:
            return self.raw_routes[key]
        if key in self.json_routes:
            value = self.json_routes[key]
            status, payload = value if isinstance(value, tuple) else (200, value)
            return status, {"content-type": "application/json"}, _json_bytes(payload)
        if method == "GET" and path == "/v1/models":
            return 200, {"content-type": "application/json"}, _json_bytes({"data": self.amr_models})
        if method == "GET" and path == "/api/v1/media/models":
            return 200, {"content-type": "application/json"}, _json_bytes({"models": self.amr_native})
        if method == "GET" and self.task_status and "/tasks/" in path:
            return (
                200,
                {"content-type": "application/json"},
                _json_bytes(self.task_status),
            )
        if method == "POST" and any(path.endswith(suffix) for suffix in _SUBMIT_SUFFIXES):
            return (
                200,
                {"content-type": "application/json"},
                _json_bytes({"task_id": "task_123", "status": "queued"}),
            )
        if method == "POST" and path == "/v1/chat/completions":
            content = self._chat_reply()
            payload = {"choices": [{"message": {"role": "assistant", "content": content}}]}
            return 200, {"content-type": "application/json"}, _json_bytes(payload)
        if method == "GET" and path == "/api/health":
            return 200, {"content-type": "application/json"}, _json_bytes(
                {"ok": True, "version": "0.27.4"}
            )
        if method == "GET" and path == "/api/version":
            return 200, {"content-type": "application/json"}, _json_bytes(self.version_payload)
        if method == "GET" and path == "/api/runs":
            payload = {"runs": [{"id": "run_1", "status": "running"}]}
            return 200, {"content-type": "application/json"}, _json_bytes(payload)
        if method == "GET" and path == "/api/runs/run_1":
            payload = {
                "run": {
                    "id": "run_1",
                    "status": "running",
                    "baseDir": "/srv/project",
                    "localPath": "/srv/project",
                    "cwd": "/srv",
                    "done_key": {"kind": "done_key", "key": "secret-key-123"},
                    "steps": [{"id": "step_1", "status": "done"}],
                }
            }
            return 200, {"content-type": "application/json"}, _json_bytes(payload)
        if method == "GET" and path == "/api/runs/run_1/events":
            event = {
                "id": "run_1",
                "status": "running",
                "artifact": {
                    "baseDir": "/srv/project",
                    "done_key": {"kind": "done_key", "key": "secret-key-123"},
                },
            }
            frame = f"event: update\ndata: {json.dumps(event)}\n\n".encode()
            return 200, {"content-type": "text/event-stream"}, frame
        if method == "POST" and path == "/api/import/claude-design":
            return 200, {"content-type": "application/json"}, _json_bytes({"project": {"id": "p1"}})
        if method == "GET" and path == "/api/live-artifacts":
            return 200, {"content-type": "application/json"}, _json_bytes({"artifacts": []})
        return 404, {"content-type": "application/json"}, _json_bytes(
            {"error": {"code": "NOT_FOUND", "message": "no fake route"}}
        )


def _handler(upstream: _Upstream) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"

        def do_GET(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
            self._serve("GET")

        def do_POST(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
            self._serve("POST")

        def do_PUT(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
            self._serve("PUT")

        def do_PATCH(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
            self._serve("PATCH")

        def do_DELETE(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
            self._serve("DELETE")

        def _serve(self, method: str) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            length = int(self.headers.get("content-length") or 0)
            body = self.rfile.read(length) if length else b""
            record = {
                "method": method,
                "path": parsed.path,
                "query": urllib.parse.parse_qs(parsed.query, keep_blank_values=True),
                "headers": {key.lower(): value for key, value in self.headers.items()},
                "body": body,
            }
            with upstream.lock:
                upstream.requests.append(record)
            status, headers, payload = upstream.respond(method, parsed.path, record["headers"], body)
            self.send_response(status)
            for name, value in headers.items():
                self.send_header(name, value)
            self.send_header("content-length", str(len(payload)))
            self.end_headers()
            if payload:
                self.wfile.write(payload)

        def log_message(self, *args: Any) -> None:
            return None

    return Handler


@pytest.fixture
def upstream(monkeypatch: pytest.MonkeyPatch):
    server = _Upstream()
    httpd = ThreadingHTTPServer(("127.0.0.1", 0), _handler(server))
    httpd.daemon_threads = True
    thread = threading.Thread(
        target=httpd.serve_forever, args=(0.01,), name="fake-upstream", daemon=True
    )
    thread.start()
    base = f"http://127.0.0.1:{httpd.server_address[1]}"
    monkeypatch.setenv("AMR_API_KEY", "test-key-never-used")
    monkeypatch.setenv("AMR_BASE_URL", f"{base}/v1")
    monkeypatch.setenv("OD_DAEMON_URL", base)
    try:
        yield server
    finally:
        httpd.shutdown()
        httpd.server_close()
        thread.join(timeout=5)


@pytest.fixture(autouse=True)
def _offline_upstream(upstream: _Upstream) -> _Upstream:
    """Start the fake AMR/OD upstream before any conftest app fixture is built."""
    return upstream


def error_of(response) -> dict[str, Any]:
    body = response.json()
    assert set(body) == {"error"}, body
    error = body["error"]
    assert {"code", "message", "retryable"} <= set(error)
    return error


def pair(client: TestClient) -> dict[str, str]:
    code = client.app.state.auth.issue_code()
    response = client.post("/v1/pair", json={"code": code, "deviceName": "amendment"})
    assert response.status_code == 200, response.text
    return {"Authorization": f"Bearer {response.json()['token']}"}


def wait_job(
    client: TestClient, headers: dict[str, str], job_id: str, timeout: float = 60.0
) -> dict[str, Any]:
    deadline = time.monotonic() + timeout
    last: dict[str, Any] | None = None
    while time.monotonic() < deadline:
        response = client.get(f"/v1/jobs/{job_id}", headers=headers)
        assert response.status_code == 200, response.text
        last = response.json()
        if last["status"] in TERMINAL:
            return last
        time.sleep(0.02)
    raise AssertionError(f"job {job_id} did not settle within {timeout}s: {last!r}")


def paid_submits(upstream: _Upstream) -> list[dict[str, Any]]:
    return [
        request
        for request in upstream.requests
        if request["method"] == "POST"
        and any(request["path"].endswith(suffix) for suffix in _SUBMIT_SUFFIXES)
    ]


def write_mp4(path: Path) -> None:
    subprocess.run(
        [
            "ffmpeg",
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-f",
            "lavfi",
            "-i",
            "color=c=black:s=320x180:d=1:r=10",
            "-pix_fmt",
            "yuv420p",
            "-c:v",
            "libx264",
            "-preset",
            "ultrafast",
            str(path),
        ],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        timeout=30,
    )


def require_ffmpeg() -> None:
    if shutil.which("ffmpeg") is None or shutil.which("ffprobe") is None:
        pytest.skip("ffmpeg/ffprobe are not installed")


# --------------------------------------------------------------------------- AMR models


def test_models_merge_all_kinds_into_the_amended_dto(client: TestClient, headers: dict):
    response = client.get("/v1/amr/models", headers=headers)
    assert response.status_code == 200, response.text
    items = response.json()["items"]
    by_id = {item["id"]: item for item in items}
    assert {"gpt-image-2", "happywan", "speech-1", "deepseek-v4.1-flash"} <= set(by_id)
    assert {"image", "video", "audio", "text"} <= {item["kind"] for item in items}

    for item in items:
        assert isinstance(item["id"], str)
        assert isinstance(item["enabled"], bool)
        assert isinstance(item["inputModalities"], list)
        assert isinstance(item["outputModalities"], list)
        assert isinstance(item["roles"], list)
        assert all(isinstance(role, str) for role in item["roles"])
        estimate = item["estimate"]
        assert estimate["kind"] in {"fixed", "range", "unknown"}
        assert estimate["currency"] == "USD"

    text = by_id["deepseek-v4.1-flash"]
    assert text["kind"] == "text"
    assert text["native"] is None
    for model in ("gpt-image-2", "happywan", "speech-1"):
        native = by_id[model]["native"]
        assert isinstance(native, dict), model
        assert {"endpoints", "inputSchema", "capabilities", "limits"} <= set(native)


def test_models_accepts_every_amended_kind_and_rejects_unknown(
    client: TestClient, headers: dict
):
    for kind in ("image", "video", "audio", "text"):
        response = client.get(f"/v1/amr/models?kind={kind}", headers=headers)
        assert response.status_code == 200, (kind, response.text)
        items = response.json()["items"]
        assert items
        assert {item["kind"] for item in items} == {kind}

    unknown = client.get("/v1/amr/models?kind=document", headers=headers)
    assert unknown.status_code == 400
    assert error_of(unknown)["code"] == "invalid_request"


def test_models_cache_serves_second_call_without_upstream(
    client: TestClient, headers: dict, upstream: _Upstream
):
    first = client.get("/v1/amr/models", headers=headers)
    assert first.status_code == 200, first.text

    def listing_requests() -> int:
        paths = ("/v1/models", "/api/v1/media/models")
        return len([request for request in upstream.requests if request["path"] in paths])

    fetched = listing_requests()
    assert fetched >= 1
    second = client.get("/v1/amr/models", headers=headers)
    assert second.status_code == 200
    assert second.json() == first.json()
    assert listing_requests() == fetched


@pytest.mark.parametrize("field", ["description", "llm_description", "capabilities"])
def test_models_never_echo_the_amr_key_from_the_provider_catalog(
    client: TestClient, headers: dict, upstream: _Upstream, field: str
):
    echoed = "test-key-never-used"
    row = next(row for row in upstream.amr_native if row["model"] == "gpt-image-2")
    row["description"] = "A test image model."
    if field == "capabilities":
        row["capabilities"] = {**row["capabilities"], "note": f"auth {echoed}"}
    else:
        # A price phrase whose unit is the key: the estimate quotes it verbatim.
        row[field] = f"Costs $0.04 / {echoed} per call"

    response = client.get("/v1/amr/models?kind=image", headers=headers)
    assert response.status_code == 200, response.text
    assert echoed not in response.text
    item = next(item for item in response.json()["items"] if item["id"] == "gpt-image-2")
    assert item["native"]["capabilities"]["max_input_images"] == 4


@pytest.mark.parametrize(
    ("task", "reply", "location"),
    [
        ("prompt", "A poster. Key: test-key-never-used", "text"),
        (
            "metadata",
            json.dumps({"title": "Launch test-key-never-used", "description": "d", "tags": ["test-key-never-used"]}),
            "fields",
        ),
    ],
)
def test_draft_never_echoes_the_amr_key_from_the_model_reply(
    client: TestClient, headers: dict, upstream: _Upstream, task: str, reply: str, location: str
):
    upstream.chat_replies.append(reply)
    response = client.post(
        "/v1/amr/draft",
        json={"task": task, "platform": "youtube", "context": {"title": "Working title"}},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    assert "test-key-never-used" not in response.text
    assert "[redacted]" in json.dumps(response.json()[location])


# --------------------------------------------------------------------------- AMR paid gates


def test_image_confirmation_required_carries_the_amended_estimate(
    client: TestClient, headers: dict
):
    response = client.post(
        "/v1/amr/images",
        json={"model": "gpt-image-2", "prompt": "a cover"},
        headers=headers,
    )
    assert response.status_code == 409, response.text
    error = error_of(response)
    assert error["code"] == "confirmation_required"
    estimate = error["detail"]["estimate"]
    assert estimate["kind"] in {"fixed", "range", "unknown"}
    assert estimate["currency"] == "USD"


def test_exhausted_budget_blocks_image_submit(make_app, upstream: _Upstream):
    app = make_app(paid_per_day=0)
    with TestClient(app) as client:
        headers = pair(client)
        response = client.post(
            "/v1/amr/images",
            json={"model": "gpt-image-2", "prompt": "a cover", "confirm": True},
            headers=headers,
        )
        assert response.status_code == 429, response.text
        assert error_of(response)["code"] == "budget_exceeded"
    assert paid_submits(upstream) == []


def test_image_param_without_a_forwarding_path_is_rejected_before_submit(
    client: TestClient, headers: dict, upstream: _Upstream
):
    response = client.post(
        "/v1/amr/images",
        json={
            "model": "gpt-image-2",
            "prompt": "a cover",
            "params": {"quality": "high"},
            "confirm": True,
        },
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = error_of(response)
    assert error["code"] == "invalid_request"
    assert "quality" in error["detail"]["unsupported"]
    assert paid_submits(upstream) == []


def test_video_param_without_a_forwarding_path_is_rejected_before_submit(
    client: TestClient, headers: dict, upstream: _Upstream
):
    response = client.post(
        "/v1/amr/videos",
        json={
            "model": "happywan",
            "prompt": "a clip",
            "durationSec": 5,
            "params": {"seed": 1},
            "confirm": True,
        },
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = error_of(response)
    assert error["code"] == "invalid_request"
    assert "seed" in error["detail"]["unsupported"]
    assert paid_submits(upstream) == []


# --------------------------------------------------------------------------- provider failure fidelity


@pytest.mark.parametrize(
    ("submit", "body"),
    [
        ("/v1/amr/images", {"model": "gpt-image-2", "prompt": "a cover"}),
        (
            "/v1/amr/audio",
            {"model": "speech-1", "params": {"text": "hello"}, "voice": "alloy"},
        ),
    ],
)
def test_failed_task_keeps_the_provider_reason(
    client: TestClient, headers: dict, upstream: _Upstream, submit: str, body: dict
):
    upstream.task_status = {
        "status": "failed",
        "error": {"code": "insufficient_balance", "message": "Required credits: 400."},
    }
    response = client.post(submit, json={**body, "confirm": True}, headers=headers)
    assert response.status_code == 202, response.text
    job = wait_job(client, headers, response.json()["id"])
    assert job["status"] == "failed", job
    error = job["error"]
    assert error["code"] == "quota_exceeded", error
    assert error["detail"] == {
        "providerCode": "insufficient_balance",
        "providerMessage": "Required credits: 400.",
        "requiredCredits": 400,
    }
    assert job["providerTaskId"] == "task_123"


def test_failed_task_without_a_provider_message_reports_only_the_code(
    client: TestClient, headers: dict, upstream: _Upstream
):
    # Audio tasks answer a bare {"code","retryable"} — there is no message or
    # credit figure to preserve, and inventing one would be fiction.
    upstream.task_status = {"status": "failed", "error": {"code": "insufficient_balance", "retryable": True}}
    response = client.post(
        "/v1/amr/audio",
        json={"model": "speech-1", "params": {"text": "hello"}, "voice": "alloy", "confirm": True},
        headers=headers,
    )
    job = wait_job(client, headers, response.json()["id"])
    assert job["error"]["code"] == "quota_exceeded"
    assert job["error"]["detail"] == {"providerCode": "insufficient_balance"}


def test_failed_task_with_an_unknown_reason_stays_job_failed(
    client: TestClient, headers: dict, upstream: _Upstream
):
    upstream.task_status = {"status": "failed", "error": {"code": "render_gone", "message": "no frames"}}
    response = client.post(
        "/v1/amr/images", json={"model": "gpt-image-2", "prompt": "a cover", "confirm": True}, headers=headers
    )
    job = wait_job(client, headers, response.json()["id"])
    assert job["error"]["code"] == "job_failed"
    assert job["error"]["detail"] == {"providerCode": "render_gone", "providerMessage": "no frames"}


def test_submit_time_402_is_quota_exceeded(client: TestClient, headers: dict, upstream: _Upstream):
    upstream.json_routes[("POST", "/api/v1/media/images/generations")] = (
        402,
        {"error": {"code": "insufficient_balance", "message": "Required credits: 180."}},
    )
    response = client.post(
        "/v1/amr/images", json={"model": "gpt-image-2", "prompt": "a cover", "confirm": True}, headers=headers
    )
    job = wait_job(client, headers, response.json()["id"])
    assert job["status"] == "failed"
    assert job["error"]["code"] == "quota_exceeded"
    assert job["error"]["message"].endswith("failed (HTTP 402)")


# --------------------------------------------------------------------------- AMR audio


def test_audio_confirmation_required_names_audio_kind(client: TestClient, headers: dict):
    response = client.post(
        "/v1/amr/audio",
        json={"model": "speech-1", "params": {"text": "hello"}, "voice": "alloy"},
        headers=headers,
    )
    assert response.status_code == 409, response.text
    error = error_of(response)
    assert error["code"] == "confirmation_required"
    assert error["detail"]["kind"] == "audio"


def test_audio_rejects_a_model_outside_the_audio_catalogue(
    client: TestClient, headers: dict
):
    response = client.post(
        "/v1/amr/audio",
        json={"model": "gpt-image-2", "params": {"text": "hello"}, "confirm": True},
        headers=headers,
    )
    assert response.status_code == 404, response.text
    assert error_of(response)["code"] == "model_not_found"


def test_audio_speech_without_voice_is_invalid(client: TestClient, headers: dict):
    response = client.post(
        "/v1/amr/audio",
        json={"model": "speech-1", "params": {"text": "hello"}, "confirm": True},
        headers=headers,
    )
    assert response.status_code == 400, response.text
    assert error_of(response)["code"] == "invalid_request"


def test_audio_exhausted_budget_blocks_submit(make_app, upstream: _Upstream):
    app = make_app(paid_per_day=0)
    with TestClient(app) as client:
        headers = pair(client)
        response = client.post(
            "/v1/amr/audio",
            json={
                "model": "speech-1",
                "params": {"text": "hello"},
                "voice": "alloy",
                "confirm": True,
            },
            headers=headers,
        )
        assert response.status_code == 429, response.text
        assert error_of(response)["code"] == "budget_exceeded"
    assert paid_submits(upstream) == []


# --------------------------------------------------------------------------- drafting


def test_draft_repairs_fenced_json_with_trailing_comma_and_reports_trims(
    client: TestClient, headers: dict, upstream: _Upstream
):
    title = "x" * 150
    payload = json.dumps({"title": title, "description": "A description", "tags": ["one", "two"]})
    fenced = "```json\n" + payload[:-1] + ",}\n```"
    upstream.chat_replies.append(fenced)

    response = client.post(
        "/v1/amr/draft",
        json={"task": "metadata", "platform": "youtube", "context": {"title": "Working title"}},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    fields = response.json()["fields"]
    assert fields["title"] == "x" * 100
    trimmed = [item for item in fields["trimmed"] if item["field"] == "title"]
    assert trimmed
    assert trimmed[0]["limit"] == 100
    assert trimmed[0]["originalChars"] == 150


def test_draft_unparsable_reply_is_an_upstream_error(
    client: TestClient, headers: dict, upstream: _Upstream
):
    upstream.chat_replies.extend(["not a JSON object", "still not a JSON object"])
    response = client.post(
        "/v1/amr/draft",
        json={"task": "metadata", "platform": "youtube", "context": {"title": "Working title"}},
        headers=headers,
    )
    assert response.status_code == 502, response.text
    assert error_of(response)["code"] == "upstream_error"


# --------------------------------------------------------------------------- status


def test_status_renderer_follows_the_daemon_version_payload(
    client: TestClient, headers: dict, upstream: _Upstream
):
    upstream.version_payload = {
        "version": {
            "version": "0.27.4",
            "packaged": False,
            "capabilities": {"slideRenderer": False},
        }
    }
    first = client.get("/v1/status", headers=headers)
    assert first.status_code == 200, first.text
    body = first.json()
    assert {"gateway", "amr", "openDesign", "pipeline", "budget"} <= set(body)
    assert {"name", "version"} <= set(body["gateway"])
    assert {"configured", "baseUrl"} <= set(body["amr"])
    assert {"ffmpeg", "ffprobe", "chromium", "mediaVersion"} <= set(body["pipeline"])
    assert {"paidPerDay", "usedToday"} <= set(body["budget"])
    open_design = body["openDesign"]
    assert {"reachable", "daemonUrl", "version", "renderer"} <= set(open_design)
    assert open_design["reachable"] is True
    assert open_design["version"] == "0.27.4"
    assert open_design["renderer"] == "headless"

    upstream.version_payload = {
        "version": {
            "version": "0.27.5",
            "packaged": True,
            "capabilities": {"slideRenderer": True},
        }
    }
    second = client.get("/v1/status", headers=headers)
    assert second.status_code == 200, second.text
    assert second.json()["openDesign"]["renderer"] == "desktop"


def test_status_renderer_is_none_without_a_daemon(make_app):
    app = make_app(od_url="http://127.0.0.1:9")
    with TestClient(app) as client:
        headers = pair(client)
        response = client.get("/v1/status", headers=headers)
        assert response.status_code == 200, response.text
    open_design = response.json()["openDesign"]
    assert open_design["reachable"] is False
    assert open_design["renderer"] == "none"


# --------------------------------------------------------------------------- Open Design proxy


def test_od_runs_forwards_the_amended_query(
    client: TestClient, headers: dict, upstream: _Upstream
):
    response = client.get("/v1/od/runs?projectId=p&status=running", headers=headers)
    assert response.status_code == 200, response.text
    forwarded = [request for request in upstream.requests if request["path"] == "/api/runs"]
    assert forwarded
    assert forwarded[-1]["query"] == {"projectId": ["p"], "status": ["running"]}


def test_od_runs_rejects_unknown_query_parameters(client: TestClient, headers: dict):
    response = client.get("/v1/od/runs?bogus=1", headers=headers)
    assert response.status_code == 400, response.text
    assert error_of(response)["code"] == "invalid_request"


def test_od_live_artifacts_require_project_id(
    client: TestClient, headers: dict, upstream: _Upstream
):
    before = len(
        [request for request in upstream.requests if request["path"] == "/api/live-artifacts"]
    )
    response = client.get("/v1/od/live-artifacts", headers=headers)
    assert response.status_code == 400, response.text
    assert error_of(response)["code"] == "invalid_request"
    forwarded = [
        request for request in upstream.requests if request["path"] == "/api/live-artifacts"
    ]
    assert len(forwarded) == before


def test_od_proxied_json_scrubs_host_paths_and_done_key(client: TestClient, headers: dict):
    response = client.get("/v1/od/runs/run_1", headers=headers)
    assert response.status_code == 200, response.text
    text = response.text
    assert "/srv/" not in text
    assert "/srv/" not in text
    assert "secret-key-123" not in text
    run = response.json()["run"]
    assert run["id"] == "run_1"
    assert run["status"] == "running"


def test_od_sse_events_are_scrubbed_and_keep_framing(
    client: TestClient, headers: dict
):
    response = client.get("/v1/od/runs/run_1/events", headers=headers)
    assert response.status_code == 200, response.text
    text = response.text
    assert "event: update" in text
    data_lines = [line for line in text.splitlines() if line.startswith("data:")]
    assert data_lines
    event = json.loads(data_lines[0][len("data:") :].strip())
    assert event["id"] == "run_1"
    assert event["status"] == "running"
    assert "/srv/" not in text
    assert "secret-key-123" not in text


def test_zip_import_reaches_the_daemon_as_a_file_field(
    client: TestClient, headers: dict, upstream: _Upstream
):
    response = client.post(
        "/v1/od/import/claude-design",
        content=b"PK\x03\x04",
        headers={**headers, "content-type": "application/zip"},
    )
    assert response.status_code == 200, response.text
    uploads = [
        request for request in upstream.requests if request["path"] == "/api/import/claude-design"
    ]
    assert len(uploads) == 1
    request = uploads[0]
    assert request["headers"]["content-type"].startswith("multipart/form-data")
    assert b'name="file"' in request["body"]
    assert b"PK\x03\x04" in request["body"]


def test_zip_import_over_the_cap_is_413(
    client: TestClient, headers: dict, upstream: _Upstream, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(od_module, "_MAX_ZIP_BYTES", 8)
    before = len(upstream.requests)
    response = client.post(
        "/v1/od/import/claude-design",
        content=b"x" * 16,
        headers={**headers, "content-type": "application/zip"},
    )
    assert response.status_code == 413, response.text
    assert error_of(response)["code"] == "payload_too_large"
    assert len(upstream.requests) == before


def test_zip_import_rejects_a_non_zip_content_type(
    client: TestClient, headers: dict, upstream: _Upstream
):
    before = len(upstream.requests)
    response = client.post(
        "/v1/od/import/claude-design",
        content=b"{}",
        headers={**headers, "content-type": "application/json"},
    )
    assert response.status_code == 400, response.text
    assert error_of(response)["code"] == "invalid_request"
    assert len(upstream.requests) == before


def test_platforms_describe_upload_availability(client: TestClient, headers: dict):
    response = client.get("/v1/platforms", headers=headers)
    assert response.status_code == 200
    platforms = {platform["id"]: platform for platform in response.json()}
    for platform in platforms.values():
        transports = {item["id"]: item for item in platform["transports"]}
        assert transports.keys() == {"api", "webbridge", "agent-browser"}
        for item in transports.values():
            assert isinstance(item["available"], bool)
            if not item["available"]:
                assert item["note"]
            elif item["id"] != "api":
                assert item["entryUrl"].startswith("https://")
        if platform["id"] == "vimeo":
            assert transports["api"]["available"] is True
    assert "vimeo" in platforms


# --------------------------------------------------------------------------- media render


def test_render_rejects_a_string_clip(client: TestClient, headers: dict):
    response = client.post(
        "/v1/media/render",
        json={"assetId": "missing", "platform": "youtube", "clip": "1:2"},
        headers=headers,
    )
    assert response.status_code == 400, response.text
    error = error_of(response)
    assert error["code"] == "invalid_request"
    assert "clip" in error["detail"]


def test_render_accepts_an_object_clip_and_reaches_a_job(
    app, client: TestClient, headers: dict, tmp_path: Path
):
    require_ffmpeg()
    source = tmp_path / "clip.mp4"
    write_mp4(source)
    asset = app.state.assets.add(source, name="clip.mp4", origin="upload", mime="video/mp4")
    response = client.post(
        "/v1/media/render",
        json={
            "assetId": asset["id"],
            "platform": "youtube",
            "clip": {"start": 0, "duration": 0.5},
        },
        headers=headers,
    )
    assert response.status_code == 202, response.text
    job = response.json()
    assert job["kind"] == "media.render"
    detail = wait_job(client, headers, job["id"])
    assert detail["input"]["clip"] == {"start": 0.0, "duration": 0.5}


def test_failed_render_settles_with_checks(
    app, client: TestClient, headers: dict, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    # The bytes never reach FFmpeg (render is replaced below); the asset only has to be a video.
    source = tmp_path / "clip.mp4"
    source.write_bytes(PNG_1X1)
    asset = app.state.assets.add(source, name="clip.mp4", origin="upload", mime="video/mp4")

    def failing_render(*args: Any, **kwargs: Any) -> tuple[int, dict[str, Any]]:
        return 1, {"checks": [{"name": "max_bytes", "ok": False, "detail": "too large"}]}

    monkeypatch.setattr(pipeline_module.media, "render", failing_render)
    response = client.post(
        "/v1/media/render",
        json={"assetId": asset["id"], "platform": "youtube"},
        headers=headers,
    )
    assert response.status_code == 202, response.text
    detail = wait_job(client, headers, response.json()["id"])
    assert detail["status"] == "failed"
    assert detail["error"]["code"] == "invalid_request"
    checks = detail["error"]["detail"]["checks"]
    assert checks[0]["name"] == "max_bytes"
    assert checks[0]["ok"] is False


@pytest.mark.parametrize("route", ["/v1/media/plan", "/v1/media/render"])
def test_plan_and_render_refuse_a_still_image(
    app, client: TestClient, headers: dict, tmp_path: Path, route: str
):
    """A PNG would render to a 0-second MP4 that passes every upper-bound check."""
    source = tmp_path / "cover.png"
    source.write_bytes(PNG_1X1)
    asset = app.state.assets.add(source, name="cover.png", origin="upload", mime="image/png")
    response = client.post(route, json={"assetId": asset["id"], "platform": "youtube"}, headers=headers)
    assert response.status_code == 400, response.text
    error = error_of(response)
    assert error["code"] == "invalid_request"
    assert error["detail"]["assetKind"] == "image"
    assert client.get("/v1/jobs", headers=headers).json()["items"] == []


# --------------------------------------------------------------------------- media verify


def test_verify_settles_with_a_false_verdict_in_the_result(
    app, client: TestClient, headers: dict, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    # Probe and checks are replaced below, so no ffmpeg, provider or network is involved.
    source = tmp_path / "clip.mp4"
    source.write_bytes(PNG_1X1)
    asset = app.state.assets.add(source, name="clip.mp4", origin="upload", mime="video/mp4")

    def checks(*args: Any, **kwargs: Any) -> list[dict[str, Any]]:
        return [
            {"name": "max_bytes", "ok": True, "detail": "87663 <= 1024 bytes"},
            {"name": "max_duration", "ok": False, "detail": "601.0s <= 600s"},
        ]

    monkeypatch.setattr(pipeline_module.media, "probe", lambda *args, **kwargs: {"kind": "video"})
    monkeypatch.setattr(pipeline_module.media, "verify_probe", checks)
    response = client.post(
        "/v1/media/verify",
        json={"assetId": asset["id"], "platform": "tiktok"},
        headers=headers,
    )
    assert response.status_code == 202, response.text
    job = response.json()
    assert job["kind"] == "media.verify"
    detail = wait_job(client, headers, job["id"])
    # A violated limit is a verdict, not a failed Job: the checks stay in the result.
    assert detail["status"] == "succeeded", detail.get("error")
    assert detail.get("error") is None
    result = detail["result"]
    assert result["kind"] == "media-verify"
    assert result["schema_version"] == 1
    assert result["platform"] == "tiktok"
    assert result["ok"] is False
    failed = [check for check in result["checks"] if check["ok"] is False]
    assert [check["name"] for check in failed] == ["max_duration"]
    assert failed[0]["detail"] == "601.0s <= 600s"


# --------------------------------------------------------------------------- media metadata


def test_metadata_trims_an_over_limit_title(
    app, client: TestClient, headers: dict, tmp_path: Path
):
    require_ffmpeg()
    source = tmp_path / "metadata.mp4"
    write_mp4(source)
    asset = app.state.assets.add(source, name="metadata.mp4", origin="upload", mime="video/mp4")
    title = "x" * 150
    response = client.post(
        "/v1/media/metadata",
        json={"assetId": asset["id"], "platform": "youtube", "title": title},
        headers=headers,
    )
    assert response.status_code == 202, response.text
    detail = wait_job(client, headers, response.json()["id"])
    assert detail["status"] == "succeeded", detail.get("error")
    result = detail["result"]
    trimmed = [item for item in result["trimmed"] if item["field"] == "title"]
    assert trimmed
    assert trimmed[0]["limit"] == 100
    assert trimmed[0]["originalChars"] == 150
    assert result["metadata"]["title"] == "x" * 100


# --------------------------------------------------------------------------- media upload


def test_upload_api_surface_accepts_a_null_action_as_a_dry_run(
    app, client: TestClient, headers: dict, tmp_path: Path
):
    source = tmp_path / "upload.png"
    source.write_bytes(PNG_1X1)
    asset = app.state.assets.add(source, name="upload.png", origin="upload")
    response = client.post(
        "/v1/media/upload",
        json={
            "surface": "api",
            "action": None,
            "platform": "vimeo",
            "assetId": asset["id"],
            "title": "Dry run clip",
        },
        headers=headers,
    )
    assert response.status_code == 202, response.text
    detail = wait_job(client, headers, response.json()["id"])
    assert detail["status"] == "succeeded", detail.get("error")
    assert detail["result"]["code"] == "dry_run"


@pytest.mark.parametrize("platform", ["youtube", "vimeo", "tiktok"])
def test_api_dry_run_isolates_platform_credentials(
    app, client: TestClient, headers: dict, tmp_path: Path, monkeypatch, platform: str
):
    # The other platform's token must not satisfy the selected platform's auth check.
    monkeypatch.delenv("YOUTUBE_ACCESS_TOKEN", raising=False)
    monkeypatch.delenv("VIMEO_ACCESS_TOKEN", raising=False)
    other = "YOUTUBE_ACCESS_TOKEN" if platform == "vimeo" else "VIMEO_ACCESS_TOKEN"
    monkeypatch.setenv(other, "unrelated-account")
    source = tmp_path / "upload.png"
    source.write_bytes(PNG_1X1)
    asset = app.state.assets.add(source, name="upload.png", origin="upload")
    response = client.post(
        "/v1/media/upload",
        headers=headers,
        json={
            "surface": "api", "action": "upload", "platform": platform, "assetId": asset["id"],
            "title": "Dry run", "execute": False,
        },
    )
    assert response.status_code == 202, response.text
    job = wait_job(client, headers, response.json()["id"])
    assert other not in str(job) and "unrelated-account" not in str(job)
    if platform == "vimeo":
        assert job["status"] == "succeeded", job
        assert job["result"]["code"] == "dry_run"
        assert job["result"]["token_env"] == "VIMEO_ACCESS_TOKEN"
        assert job["result"]["token_env_present"] is False
        return
    assert job["status"] == "failed", job
    error = job["error"]
    assert error["code"] == "not_configured"
    detail = error["detail"]["upload"]
    assert detail["platform"] == platform
    if platform == "youtube":
        assert "YOUTUBE_ACCESS_TOKEN" in error["message"] and "nothing was sent" in error["message"]
        assert detail["token_env"] == "YOUTUBE_ACCESS_TOKEN"
        assert "youtube.upload" in detail["reason"]
    else:
        assert "tiktok API upload is not implemented" in error["message"]
        assert "video.publish" in detail["reason"]


@pytest.mark.parametrize("platform", ["youtube", "vimeo"])
def test_api_dry_run_reports_the_platform_token_when_configured(
    app, client: TestClient, headers: dict, tmp_path: Path, monkeypatch, platform: str
):
    # The selected platform's own variable satisfies the dry run and comes back in the result.
    target = f"{platform.upper()}_ACCESS_TOKEN"
    other = "VIMEO_ACCESS_TOKEN" if platform == "youtube" else "YOUTUBE_ACCESS_TOKEN"
    monkeypatch.delenv(other, raising=False)
    monkeypatch.setenv(target, "selected-account")
    source = tmp_path / "upload.png"
    source.write_bytes(PNG_1X1)
    # YouTube's API path only receives a containsSyntheticMedia declaration from synthetic provenance.
    synthetic = platform == "youtube"
    asset = app.state.assets.add(
        source, name="upload.png", origin="amr" if synthetic else "upload", synthetic=synthetic
    )
    response = client.post(
        "/v1/media/upload",
        headers=headers,
        json={
            "surface": "api",
            "action": "upload",
            "platform": platform,
            "assetId": asset["id"],
            "title": "Dry run",
            "execute": False,
            "ackDisclosure": synthetic,
        },
    )
    assert response.status_code == 202, response.text
    job = wait_job(client, headers, response.json()["id"])
    assert job["status"] == "succeeded", job.get("error")
    assert job["result"]["code"] == "dry_run"
    assert job["result"]["token_env"] == target
    assert job["result"]["token_env_present"] is True
    assert "selected-account" not in str(job)


def test_upload_failure_text_never_carries_a_platform_token(
    app, client: TestClient, headers: dict, tmp_path: Path, monkeypatch
):
    monkeypatch.setenv("VIMEO_ACCESS_TOKEN", "vimeo-token-under-test")
    monkeypatch.setenv("YOUTUBE_ACCESS_TOKEN", "youtube-token-under-test")

    def rejected(arguments, deps):
        return {
            "success": False,
            "code": "api_error",
            "message": "rejected Authorization: bearer vimeo-token-under-test",
            "reason": "echoed youtube-token-under-test",
            "platform": arguments.platform,
        }

    monkeypatch.setattr(pipeline_module.upload, "execute_upload", rejected)
    source = tmp_path / "upload.png"
    source.write_bytes(PNG_1X1)
    asset = app.state.assets.add(source, name="upload.png", origin="upload")
    response = client.post(
        "/v1/media/upload",
        headers=headers,
        json={
            "surface": "api", "action": "upload", "platform": "vimeo", "assetId": asset["id"],
            "title": "Dry run", "execute": False,
        },
    )
    assert response.status_code == 202, response.text
    job = wait_job(client, headers, response.json()["id"])
    assert job["status"] == "failed", job
    text = json.dumps(job)
    assert "vimeo-token-under-test" not in text and "youtube-token-under-test" not in text
    assert job["error"]["message"] == "rejected Authorization: bearer [redacted]"
    assert job["error"]["detail"]["upload"]["reason"] == "echoed [redacted]"


def test_compose_templates_list_unique_described_entries(client: TestClient, headers: dict):
    response = client.get("/v1/compose/templates", headers=headers)
    assert response.status_code == 200, response.text
    templates = response.json()
    assert isinstance(templates, list) and templates
    for entry in templates:
        assert set(entry) == {"id", "name", "description"}
        assert all(isinstance(entry[key], str) and entry[key] for key in entry)
    ids = [entry["id"] for entry in templates]
    assert len(ids) == len(set(ids))


@pytest.mark.parametrize(
    ("change", "fragment"),
    [
        ({"template": "no-such-template"}, "template must be one of"),
        ({"platform": "no-such-platform"}, "no-such-platform"),
        ({"title": ""}, "title"),
        ({"video": True}, "backgroundAssetId must name an image asset"),
    ],
)
def test_compose_cover_refuses_bad_input_before_a_job(
    app, client: TestClient, headers: dict, tmp_path: Path, change: dict, fragment: str
):
    source = tmp_path / "background.png"
    source.write_bytes(PNG_1X1)
    video = change.pop("video", False)
    asset = app.state.assets.add(
        source, name="background.png", origin="upload", mime="video/mp4" if video else None
    )
    body = {"backgroundAssetId": asset["id"], "title": "Cover", "platform": "youtube", **change}
    response = client.post("/v1/compose/cover", json=body, headers=headers)
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_request"
    assert fragment in error["message"]
    jobs = client.get("/v1/jobs", headers=headers).json()
    assert not [job for job in jobs["items"] if job["kind"] == "compose.cover"]


def test_upload_webbridge_requires_an_action(client: TestClient, headers: dict):
    response = client.post(
        "/v1/media/upload",
        json={
            "surface": "webbridge",
            "action": None,
            "platform": "youtube",
            "assetId": "missing",
        },
        headers=headers,
    )
    assert response.status_code == 400, response.text
    assert error_of(response)["code"] == "invalid_request"


def test_synthetic_upload_needs_the_disclosure_acknowledgement(
    app, client: TestClient, headers: dict, tmp_path: Path
):
    source = tmp_path / "synthetic.png"
    source.write_bytes(PNG_1X1)
    asset = app.state.assets.add(
        source, name="synthetic.png", origin="amr", synthetic=True
    )
    body = {
        "surface": "api",
        "action": None,
        "platform": "vimeo",
        "assetId": asset["id"],
        "title": "Synthetic dry run",
    }
    blocked = client.post("/v1/media/upload", json=body, headers=headers)
    assert blocked.status_code == 409, blocked.text
    assert error_of(blocked)["code"] == "disclosure_unacknowledged"

    allowed = client.post(
        "/v1/media/upload", json={**body, "ackDisclosure": True}, headers=headers
    )
    assert allowed.status_code == 202, allowed.text
    detail = wait_job(client, headers, allowed.json()["id"])
    assert detail["status"] == "succeeded", detail.get("error")
    assert detail["result"]["code"] == "dry_run"


def test_image_confirmation_required_carries_the_catalog_estimate(
    client: TestClient, headers: dict, upstream: _Upstream
):
    """An unconfirmed paid submit names the model's published price, not an unknown one."""
    for row in upstream.amr_native:
        if row.get("model") == "gpt-image-2":
            row["description"] = "A test image model. $0.0111-$0.2222/image."
    response = client.post(
        "/v1/amr/images",
        json={"model": "gpt-image-2", "prompt": "a cover"},
        headers=headers,
    )
    assert response.status_code == 409, response.text
    estimate = error_of(response)["detail"]["estimate"]
    assert estimate["kind"] == "range"
    assert estimate["min"] == 0.0111
    assert estimate["max"] == 0.2222
    assert estimate["unit"].rstrip(".") == "image"


def test_settled_job_reports_no_progress(client: TestClient, headers: dict):
    """A terminal job keeps no stale phase."""
    response = client.post(
        "/v1/media/loudness",
        json={"assetId": "as_missing"},
        headers=headers,
    )
    assert response.status_code in {202, 404}, response.text
    if response.status_code == 202:
        job = client.get(f"/v1/jobs/{response.json()['id']}", headers=headers).json()
        if job["status"] in {"succeeded", "failed", "canceled"}:
            assert job["progress"] is None


# --------------------------------------------------------------------------- Amendment 19


def _raw_route(
    upstream: _Upstream,
    method: str,
    path: str,
    body: bytes,
    content_type: str = "application/json",
    status: int = 200,
    extra: dict[str, str] | None = None,
) -> None:
    headers = {"content-type": content_type, **(extra or {})}
    upstream.raw_routes[(method, path)] = (status, headers, body)


def test_od_project_events_sse_is_scrubbed_without_cursor(
    client: TestClient, headers: dict, upstream: _Upstream
):
    _raw_route(
        upstream,
        "GET",
        "/api/projects/p1/events",
        (
            b'event: ready\ndata: {"projectId":"p1"}\n\n'
            b'event: file-changed\ndata: {"type":"file-changed","path":"/srv/p1/x",'
            b'"baseDir":"/srv/p1","accessToken":"daemon-access"}\n\n'
        ),
        content_type="text/event-stream; charset=utf-8",
        extra={"x-internal": "secret"},
    )
    response = client.get(
        "/v1/od/projects/p1/events",
        headers={
            **headers,
            "Last-Event-ID": "9",
            "Cookie": "private=1",
            "Origin": "https://evil.example",
        },
    )
    assert response.status_code == 200, response.text
    assert response.headers["content-type"].startswith("text/event-stream")
    assert "x-internal" not in response.headers
    assert "event: ready" in response.text
    assert "/srv/" not in response.text
    assert "baseDir" not in response.text
    assert "daemon-access" not in response.text
    request = next(r for r in upstream.requests if r["path"] == "/api/projects/p1/events")
    assert request["headers"]["accept"] == "text/event-stream"
    for name in ("last-event-id", "cookie", "origin"):
        assert name not in request["headers"]
    assert request["headers"]["host"].startswith("127.0.0.1")

    before = len(upstream.requests)
    assert client.get("/v1/od/projects/p1/events?x=1", headers=headers).status_code == 400
    assert (
        client.request("GET", "/v1/od/projects/p1/events", content=b"{}", headers=headers).status_code
        == 400
    )
    assert len(upstream.requests) == before


def test_od_raw_project_file_streams_sandboxed_and_capped(
    client: TestClient, headers: dict, upstream: _Upstream, monkeypatch: pytest.MonkeyPatch
):
    markup = b"<!doctype html><html><body>raw</body></html>"
    _raw_route(
        upstream,
        "GET",
        "/api/projects/p1/files/pages/a%20b.html",
        markup,
        content_type="text/html; charset=utf-8",
        extra={
            "content-disposition": 'inline; filename="a b.html"',
            "set-cookie": "daemon=leak",
        },
    )
    response = client.get("/v1/od/projects/p1/files/pages/a%20b.html", headers=headers)
    assert response.status_code == 200, response.text
    assert response.content == markup
    assert response.headers["content-type"] == "text/html; charset=utf-8"
    assert response.headers["content-security-policy"] == (
        "sandbox allow-scripts; connect-src http: https:"
    )
    assert response.headers["referrer-policy"] == "no-referrer"
    assert response.headers["cache-control"] == "no-store"
    assert response.headers["content-disposition"] == 'inline; filename="a b.html"'
    assert "set-cookie" not in response.headers
    request = upstream.requests[-1]
    assert request["path"] == "/api/projects/p1/files/pages/a%20b.html"
    assert request["headers"]["accept"] == "*/*"
    assert client.get("/v1/od/projects/p1/files/pages/a%20b.html?x=1", headers=headers).status_code == 400

    _raw_route(
        upstream,
        "GET",
        "/api/projects/p1/files/big.bin",
        b"x" * 16,
        content_type="application/octet-stream",
    )
    monkeypatch.setattr(od_module, "_MAX_PROJECT_FILE_BYTES", 8)
    capped = client.get("/v1/od/projects/p1/files/big.bin", headers=headers)
    assert capped.status_code == 413, capped.text
    assert error_of(capped)["code"] == "payload_too_large"


def test_od_tabs_put_get_and_legacy_plain_errors(
    client: TestClient, headers: dict, upstream: _Upstream
):
    state = {"tabs": ["index.html"], "active": "index.html", "hasSavedState": True}
    upstream.json_routes[("GET", "/api/projects/p1/tabs")] = state
    upstream.json_routes[("PUT", "/api/projects/p1/tabs")] = {
        **state,
        "localPath": "/srv/p1/x",
    }
    fetched = client.get("/v1/od/projects/p1/tabs", headers=headers)
    assert fetched.status_code == 200, fetched.text
    assert fetched.json() == state
    body = {
        "tabs": ["index.html", "pages/a.html"],
        "active": "index.html",
        "browserTabs": [
            {
                "id": "t1",
                "label": "Docs",
                "title": "Docs",
                "url": "https://example.com/a",
                "iconUrl": "https://example.com/i.png",
                "insertAfter": None,
            }
        ],
    }
    updated = client.put("/v1/od/projects/p1/tabs", json=body, headers=headers)
    assert updated.status_code == 200, updated.text
    assert updated.json() == state
    put_requests = [
        r for r in upstream.requests if r["method"] == "PUT" and r["path"] == "/api/projects/p1/tabs"
    ]
    assert len(put_requests) == 1
    assert json.loads(put_requests[0]["body"]) == body
    before = len(upstream.requests)
    for invalid in (
        {"tabs": ["/etc/passwd"]},
        {"tabs": [".."]},
        {"browserTabs": [{"id": "t", "label": "l", "url": "javascript:alert(1)"}]},
        {"tabs": "index.html"},
        {"extra": 1},
    ):
        refused = client.put("/v1/od/projects/p1/tabs", json=invalid, headers=headers)
        assert refused.status_code == 400, (invalid, refused.text)
        assert error_of(refused)["code"] == "invalid_request"
    assert len(upstream.requests) == before

    _raw_route(
        upstream,
        "GET",
        "/api/projects/p1/tabs",
        b'{"error":"project not found at /srv/p1/x"}',
        status=404,
    )
    missing = client.get("/v1/od/projects/p1/tabs", headers=headers)
    assert missing.status_code == 404, missing.text
    assert error_of(missing)["code"] == "not_found"
    assert error_of(missing)["message"] == "project not found at [path]"

    _raw_route(
        upstream,
        "PUT",
        "/api/projects/p1/tabs",
        b'{"error":"tabs must be string[]"}',
        status=400,
    )
    legacy = client.put(
        "/v1/od/projects/p1/tabs", json={"tabs": ["index.html"]}, headers=headers
    )
    assert legacy.status_code == 400, legacy.text
    assert error_of(legacy)["code"] == "invalid_request"
    assert error_of(legacy)["message"] == "tabs must be string[]"


def test_od_multipart_file_write_and_upload_spool(
    client: TestClient, headers: dict, upstream: _Upstream, app
):
    _raw_route(
        upstream,
        "POST",
        "/api/projects/p1/files",
        b'{"file":{"name":"notes/a.txt","localPath":"/srv/p1/notes/a.txt"}}',
    )
    written = client.post(
        "/v1/od/projects/p1/files",
        data={"name": "notes/a.txt", "versionSource": "manual"},
        files={"file": ("a.txt", b"hello-upload", "text/plain")},
        headers=headers,
    )
    assert written.status_code == 200, written.text
    assert written.json() == {"file": {"name": "notes/a.txt"}}
    request = upstream.requests[-1]
    assert request["path"] == "/api/projects/p1/files"
    assert request["headers"]["content-type"].startswith("multipart/form-data")
    assert request["body"].index(b'name="name"') < request["body"].index(b'name="file"')
    assert b"notes/a.txt" in request["body"] and b"hello-upload" in request["body"]
    assert not list((app.state.data_dir / "tmp").iterdir())

    _raw_route(
        upstream,
        "POST",
        "/api/projects/p1/upload",
        b'{"files":[{"name":"media/b.txt","path":"media/b.txt","size":2,"mtime":1,'
        b'"originalName":"b.txt","localPath":"/srv/p1/media/b.txt"}]}',
    )
    uploaded = client.post(
        "/v1/od/projects/p1/upload",
        data={"dir": "media"},
        files=[
            ("files", ("a.txt", b"aa", "text/plain")),
            ("files", ("b.txt", b"bb", "text/plain")),
        ],
        headers=headers,
    )
    assert uploaded.status_code == 200, uploaded.text
    assert uploaded.json() == {
        "files": [
            {
                "name": "media/b.txt",
                "path": "media/b.txt",
                "size": 2,
                "mtime": 1,
                "originalName": "b.txt",
            }
        ]
    }
    request = upstream.requests[-1]
    assert request["path"] == "/api/projects/p1/upload"
    assert request["body"].index(b'name="dir"') < request["body"].index(b'name="files"')
    assert request["body"].count(b'name="files"') == 2
    assert b"aa" in request["body"] and b"bb" in request["body"]
    assert not list((app.state.data_dir / "tmp").iterdir())


def test_od_messages_ndjson_stream_is_scrubbed_and_capped(
    client: TestClient, headers: dict, upstream: _Upstream, monkeypatch: pytest.MonkeyPatch
):
    path = "/api/projects/p1/conversations/c1/messages"
    _raw_route(
        upstream,
        "GET",
        path,
        (
            b'{"type":"message","message":{"id":"m1","localPath":"/srv/p1/x",'
            b'"content":"/home/user/project/index.html",'
            b'"accessToken":"daemon-access"}}\n'
            b'{"type":"end","count":1}\n'
        ),
        content_type="application/x-ndjson; charset=utf-8",
        extra={"set-cookie": "daemon=leak"},
    )
    response = client.get(
        "/v1/od/projects/p1/conversations/c1/messages",
        headers={**headers, "Accept": "application/x-ndjson"},
    )
    assert response.status_code == 200, response.text
    assert response.headers["content-type"].startswith("application/x-ndjson")
    assert "set-cookie" not in response.headers
    request = upstream.requests[-1]
    assert request["headers"]["accept"] == "application/x-ndjson"
    lines = [json.loads(line) for line in response.text.splitlines() if line]
    assert lines == [
        {
            "type": "message",
            "message": {
                "id": "m1",
                "content": "/home/user/project/index.html",
                "accessToken": "[redacted]",
            },
        },
        {"type": "end", "count": 1},
    ]
    assert "/srv/" not in response.text
    assert "daemon-access" not in response.text

    monkeypatch.setattr(od_module, "_MAX_MESSAGE_RECORD_BYTES", 20)
    capped = client.get(
        "/v1/od/projects/p1/conversations/c1/messages",
        headers={**headers, "Accept": "application/x-ndjson"},
    )
    assert capped.status_code == 200
    assert capped.content == b""


def test_od_feedback_steer_and_figma_contracts(
    client: TestClient, headers: dict, upstream: _Upstream
):
    before = len(upstream.requests)
    refused = client.post(
        "/v1/od/runs/r1/feedback",
        json={"rating": "positive", "projectId": "p1"},
        headers=headers,
    )
    assert refused.status_code == 400, refused.text
    error = error_of(refused)
    assert error["code"] == "invalid_request"
    assert error["detail"]["daemonCode"] == "INVALID_FEEDBACK_CONTEXT"
    assert len(upstream.requests) == before

    upstream.json_routes[("POST", "/api/runs/r1/feedback")] = (
        202,
        {"status": "skipped_no_sink"},
    )
    feedback = client.post(
        "/v1/od/runs/r1/feedback",
        json={"rating": "negative", "reasonCodes": ["too_slow", "other"]},
        headers=headers,
    )
    assert feedback.status_code == 202, feedback.text
    assert feedback.json() == {"status": "skipped_no_sink"}
    request = upstream.requests[-1]
    assert json.loads(request["body"]) == {
        "rating": "negative",
        "reasonCodes": ["too_slow", "other"],
    }

    upstream.json_routes[("POST", "/api/runs/r1/steer")] = (
        409,
        {"error": {"code": "RUN_STEERING_CLOSED", "message": "run already finished"}},
    )
    conflict = client.post("/v1/od/runs/r1/steer", json={"text": "later"}, headers=headers)
    assert conflict.status_code == 409, conflict.text
    error = error_of(conflict)
    assert error["code"] == "conflict"
    assert error["detail"]["daemonCode"] == "RUN_STEERING_CLOSED"
    assert error["message"] == "run already finished"

    _raw_route(
        upstream,
        "POST",
        "/api/projects/p1/figma/import",
        json.dumps(
            {
                "snapshotDir": "figma",
                "files": [f"figma/f{i}.json" for i in range(2005)],
                "inventory": {"decoded": True, "warnings": [f"w{i}" for i in range(250)]},
                "contextPath": "figma/DESIGN-context.md",
                "suggestedPrompt": "p" * 17000,
                "label": "logo.fig",
                "baseDir": "/srv/p1/figma",
            }
        ).encode(),
    )
    imported = client.post(
        "/v1/od/projects/p1/figma/import",
        data={"notes": "keep spacing", "subdir": "custom"},
        files={"file": ("logo.fig", b"fig-bytes", "application/octet-stream")},
        headers=headers,
    )
    assert imported.status_code == 200, imported.text
    result = imported.json()
    assert len(result["files"]) == 2000
    assert len(result["inventory"]["warnings"]) == 200
    assert len(result["suggestedPrompt"]) == 16000
    assert "baseDir" not in result
    request = upstream.requests[-1]
    assert request["path"] == "/api/projects/p1/figma/import"
    assert b"keep spacing" in request["body"] and b"fig-bytes" in request["body"]
    assert b"subdir" not in request["body"]
    assert not list((client.app.state.data_dir / "tmp").iterdir())

    before = len(upstream.requests)
    url_import = client.post(
        "/v1/od/projects/p1/figma/import",
        files={"figmaUrl": (None, "https://figma.com/file/x")},
        headers=headers,
    )
    assert url_import.status_code == 409, url_import.text
    assert error_of(url_import)["detail"]["daemonCode"] == "FIGMA_URL_NEEDS_MIGRATION"
    assert len(upstream.requests) == before
