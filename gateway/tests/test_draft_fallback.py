"""Offline checks for the ``/v1/amr/draft`` candidate fallback."""

from __future__ import annotations

import json
import sys
import threading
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

from opdgw.amr import _DRAFT_MODELS, _STRICT_JSON_INSTRUCTION  # noqa: E402

_KEY = "test-key-never-used"
_TEXT_MODELS = ("deepseek-v4.1-flash", "gpt-6-luna", "claude-haiku-5.5")


def _catalog_models(
    *, disabled: tuple[str, ...] = ()
) -> list[dict[str, Any]]:
    return [
        {
            "id": model_id,
            "enabled": model_id not in disabled,
            "architecture": {"input_modalities": ["text"], "output_modalities": ["text"]},
        }
        for model_id in _TEXT_MODELS
    ]


def _chat_payload(
    content: Any,
    *,
    reasoning: str | None = None,
    finish_reason: str | None = None,
) -> dict[str, Any]:
    message: dict[str, Any] = {"role": "assistant", "content": content}
    if reasoning is not None:
        message["reasoning_content"] = reasoning
    choice: dict[str, Any] = {"message": message}
    if finish_reason is not None:
        choice["finish_reason"] = finish_reason
    return {"choices": [choice]}


class _DraftUpstream:
    """Minimal loopback AMR fake whose chat replies are scripted per call."""

    def __init__(self) -> None:
        self.requests: list[dict[str, Any]] = []
        self.lock = threading.Lock()
        self.chat_payloads: list[dict[str, Any]] = []
        self.models = _catalog_models()

    def next_chat_payload(self) -> dict[str, Any]:
        with self.lock:
            return self.chat_payloads.pop(0) if self.chat_payloads else _chat_payload("{}")

    def respond(self, method: str, path: str) -> tuple[int, bytes]:
        if method == "GET" and path == "/v1/models":
            return 200, json.dumps({"data": self.models}).encode()
        if method == "GET" and path == "/api/v1/media/models":
            return 200, json.dumps({"models": []}).encode()
        if method == "POST" and path == "/v1/chat/completions":
            return 200, json.dumps(self.next_chat_payload()).encode()
        return 404, json.dumps(
            {"error": {"code": "NOT_FOUND", "message": "no fake route"}}
        ).encode()


def _handler(upstream: _DraftUpstream) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"

        def do_GET(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
            self._serve("GET")

        def do_POST(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
            self._serve("POST")

        def _serve(self, method: str) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            length = int(self.headers.get("content-length") or 0)
            body = self.rfile.read(length) if length else b""
            record = {"method": method, "path": parsed.path, "body": body}
            with upstream.lock:
                upstream.requests.append(record)
            status, payload = upstream.respond(method, parsed.path)
            self.send_response(status)
            self.send_header("content-type", "application/json")
            self.send_header("content-length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def log_message(self, *args: Any) -> None:
            return None

    return Handler


@pytest.fixture
def upstream(monkeypatch: pytest.MonkeyPatch):
    server = _DraftUpstream()
    httpd = ThreadingHTTPServer(("127.0.0.1", 0), _handler(server))
    httpd.daemon_threads = True
    thread = threading.Thread(
        target=httpd.serve_forever, args=(0.01,), name="fake-draft-upstream", daemon=True
    )
    thread.start()
    base = f"http://127.0.0.1:{httpd.server_address[1]}"
    monkeypatch.setenv("AMR_API_KEY", _KEY)
    monkeypatch.setenv("AMR_BASE_URL", f"{base}/v1")
    monkeypatch.setenv("OD_DAEMON_URL", base)
    try:
        yield server
    finally:
        httpd.shutdown()
        httpd.server_close()
        thread.join(timeout=5)


@pytest.fixture(autouse=True)
def _offline_upstream(upstream: _DraftUpstream) -> _DraftUpstream:
    """Start the fake upstream before any conftest app fixture is built."""
    return upstream


def chat_requests(upstream: _DraftUpstream) -> list[dict[str, Any]]:
    return [
        json.loads(request["body"])
        for request in upstream.requests
        if request["method"] == "POST" and request["path"] == "/v1/chat/completions"
    ]


def error_of(response) -> dict[str, Any]:
    body = response.json()
    assert set(body) == {"error"}, body
    return body["error"]


def test_draft_prompt_falls_back_when_first_candidate_returns_no_text(
    client: TestClient, headers: dict, upstream: _DraftUpstream
):
    upstream.chat_payloads.extend(
        [
            _chat_payload("", reasoning="secret reasoning", finish_reason="length"),
            _chat_payload("A lighthouse at dusk, cinematic."),
        ]
    )
    response = client.post(
        "/v1/amr/draft",
        json={"task": "prompt", "platform": "youtube", "context": {"title": "Lake"}},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["model"] == "gpt-6-luna"
    assert payload["text"] == "A lighthouse at dusk, cinematic."
    sent = chat_requests(upstream)
    assert [item["model"] for item in sent] == ["deepseek-v4.1-flash", "gpt-6-luna"]
    assert sent[0]["max_tokens"] == 700
    assert "secret reasoning" not in response.text


def test_draft_metadata_retries_within_candidate_then_falls_back(
    client: TestClient, headers: dict, upstream: _DraftUpstream
):
    long_title = "T" * 150
    valid = json.dumps(
        {
            "title": long_title,
            "description": "  A description  ",
            "tags": ["one", "  two  ", "one"],
        }
    )
    upstream.chat_payloads.extend(
        [
            _chat_payload("not json"),
            _chat_payload("still not json"),
            _chat_payload(valid),
        ]
    )
    response = client.post(
        "/v1/amr/draft",
        json={"task": "metadata", "platform": "youtube", "context": {"title": "Lake"}},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["model"] == "gpt-6-luna"
    fields = payload["fields"]
    assert fields["title"] == "T" * 100
    assert fields["description"] == "A description"
    assert fields["tags"] == ["one", "two"]
    trimmed = [item for item in fields["trimmed"] if item["field"] == "title"]
    assert trimmed and trimmed[0]["limit"] == 100 and trimmed[0]["originalChars"] == 150
    sent = chat_requests(upstream)
    assert [item["model"] for item in sent] == [
        "deepseek-v4.1-flash",
        "deepseek-v4.1-flash",
        "gpt-6-luna",
    ]
    assert _STRICT_JSON_INSTRUCTION not in sent[0]["messages"][0]["content"]
    assert _STRICT_JSON_INSTRUCTION in sent[1]["messages"][0]["content"]
    assert sent[0]["max_tokens"] == 1200
    assert sent[1]["max_tokens"] == 1200


def test_draft_metadata_moves_on_after_empty_candidate(
    client: TestClient, headers: dict, upstream: _DraftUpstream
):
    upstream.chat_payloads.extend(
        [
            _chat_payload(None, reasoning="thinking only", finish_reason="length"),
            _chat_payload(
                json.dumps({"title": "  Trimmed  ", "description": "D", "tags": "alpha, beta"})
            ),
        ]
    )
    response = client.post(
        "/v1/amr/draft",
        json={"task": "metadata", "platform": "youtube", "context": {"title": "Lake"}},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["model"] == "gpt-6-luna"
    assert payload["fields"]["title"] == "Trimmed"
    assert payload["fields"]["tags"] == ["alpha", "beta"]
    assert [item["model"] for item in chat_requests(upstream)] == [
        "deepseek-v4.1-flash",
        "gpt-6-luna",
    ]
    assert "thinking only" not in response.text


@pytest.mark.parametrize("task", ["prompt", "metadata"])
def test_draft_explicit_model_does_not_fall_back(
    client: TestClient, headers: dict, upstream: _DraftUpstream, task: str
):
    upstream.chat_payloads.extend(
        [
            _chat_payload("", reasoning=f"{_KEY} secret", finish_reason="length"),
            _chat_payload("fallback should never be used"),
        ]
    )
    response = client.post(
        "/v1/amr/draft",
        json={
            "task": task,
            "model": "deepseek-v4.1-flash",
            "platform": "youtube",
            "context": {"title": "Lake"},
        },
        headers=headers,
    )
    assert response.status_code == 502, response.text
    error = error_of(response)
    assert error["code"] == "upstream_error"
    assert error["message"] == "AMR text model returned no text"
    assert _KEY not in response.text
    assert "secret" not in response.text
    assert [item["model"] for item in chat_requests(upstream)] == ["deepseek-v4.1-flash"]


def test_draft_skips_candidates_missing_or_disabled_in_the_catalog(
    client: TestClient, headers: dict, upstream: _DraftUpstream
):
    upstream.models = _catalog_models(disabled=("gpt-6-luna",))
    client.app.state.draft_model = "not-in-catalog"
    upstream.chat_payloads.extend(
        [
            _chat_payload("", reasoning="empty first model", finish_reason="length"),
            _chat_payload(f"draft leaking {_KEY}"),
        ]
    )
    response = client.post(
        "/v1/amr/draft",
        json={"task": "prompt", "platform": "youtube", "context": {"title": "Lake"}},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["model"] == "claude-haiku-5.5"
    assert _KEY not in response.text
    assert "[redacted]" in payload["text"]
    assert [item["model"] for item in chat_requests(upstream)] == [
        "deepseek-v4.1-flash",
        "claude-haiku-5.5",
    ]


def test_draft_tries_configured_model_first_then_fallbacks_in_order(
    client: TestClient, headers: dict, upstream: _DraftUpstream
):
    client.app.state.draft_model = "claude-haiku-5.5"
    upstream.chat_payloads.extend(
        [
            _chat_payload("", finish_reason="length"),
            _chat_payload("Fallback prompt."),
        ]
    )
    response = client.post(
        "/v1/amr/draft",
        json={"task": "prompt", "platform": "youtube", "context": {"title": "Lake"}},
        headers=headers,
    )
    assert response.status_code == 200, response.text
    assert response.json()["model"] == "deepseek-v4.1-flash"
    assert [item["model"] for item in chat_requests(upstream)] == [
        "claude-haiku-5.5",
        "deepseek-v4.1-flash",
    ]


def test_draft_all_candidates_failing_returns_clean_upstream_error(
    client: TestClient, headers: dict, upstream: _DraftUpstream
):
    upstream.chat_payloads.extend(
        [
            _chat_payload("", reasoning=f"thought {_KEY}", finish_reason="length"),
            _chat_payload(None, reasoning=f"thought {_KEY}", finish_reason="length"),
            _chat_payload(
                [{"type": "reasoning", "text": f"thought {_KEY}"}], finish_reason="length"
            ),
        ]
    )
    response = client.post(
        "/v1/amr/draft",
        json={"task": "prompt", "platform": "youtube", "context": {"title": "Lake"}},
        headers=headers,
    )
    assert response.status_code == 502, response.text
    error = error_of(response)
    assert error["code"] == "upstream_error"
    assert error["message"] == "AMR text model returned no text"
    assert _KEY not in response.text
    assert "thought" not in response.text
    assert [item["model"] for item in chat_requests(upstream)] == list(_DRAFT_MODELS)
