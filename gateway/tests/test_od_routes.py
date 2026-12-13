"""Request-level tests for the Open Design routes that pass a call to the daemon.

Each test sends a real request through the gateway's Open Design routes to the
loopback daemon from ``test_od`` and checks what the daemon received (method,
path, query, body, credentials) and what the device gets back.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest
from starlette.testclient import TestClient
from test_od import _build_app, daemon  # noqa: F401 - the fixture is used by name

#: Credentials and browser context a phone could send; none may reach the daemon.
DEVICE_HEADERS = {
    "Authorization": "Bearer device-token",
    "Cookie": "session=private",
    "Origin": "https://evil.example",
    "X-Internal-Test": "leak",
}


def _leaky(url: str) -> dict[str, Any]:
    """A daemon payload carrying every kind of value the gateway must scrub."""
    return {
        "item": {
            "id": "x1",
            "status": "ready",
            "name": "index.html",
            "baseDir": "/srv/projects/p1",
            "accessToken": "daemon-access",
            "log": "signed with od-secret",
            "link": f"{url}/api/projects/p1/raw/index.html",
            "file": "/srv/projects/p1/index.html",
            "caption": "Basic layout, Bearer bonds",
        }
    }


SCRUBBED = {
    "item": {
        "id": "x1",
        "status": "ready",
        "name": "index.html",
        "accessToken": "[redacted]",
        "log": "signed with [redacted]",
        "link": "[redacted]",
        "file": "[redacted]",
        "caption": "Basic layout, Bearer bonds",
    }
}


def _assert_daemon_credentials(request: dict[str, Any]) -> None:
    headers = request["headers"]
    assert headers["authorization"] == "Bearer od-secret"
    for name in ("cookie", "origin", "x-internal-test"):
        assert name not in headers, name


# (method, gateway path, request JSON or None, daemon path with query, daemon status)
_JSON_ROUTES = [
    ("GET", "/v1/od/agents", None, "/api/agents", 200),
    ("POST", "/v1/od/projects", {"id": "p9", "name": "Deck"}, "/api/projects", 201),
    ("DELETE", "/v1/od/projects/p1", None, "/api/projects/p1", 200),
    ("GET", "/v1/od/projects/p1/files?since=5", None, "/api/projects/p1/files?since=5", 200),
    ("GET", "/v1/od/projects/p1/conversations", None, "/api/projects/p1/conversations", 200),
    ("POST", "/v1/od/projects/p1/duplicate", {"name": "Copy"}, "/api/projects/p1/duplicate", 201),
    ("POST", "/v1/od/runs", {"projectId": "p1", "message": "Make a deck"}, "/api/runs", 202),
    ("POST", "/v1/od/runs/r1/cancel", None, "/api/runs/r1/cancel", 200),
    ("GET", "/v1/od/projects/p1/export/manifest", None, "/api/projects/p1/export/manifest", 200),
    (
        "POST",
        "/v1/od/projects/p1/deploy/preflight",
        {"providerId": "vercel"},
        "/api/projects/p1/deploy/preflight",
        200,
    ),
    ("POST", "/v1/od/projects/p1/deploy", {"providerId": "vercel"}, "/api/projects/p1/deploy", 202),
    ("GET", "/v1/od/projects/p1/deployments", None, "/api/projects/p1/deployments", 200),
    ("POST", "/v1/od/plugins/pl1/apply", {"projectId": "p1"}, "/api/plugins/pl1/apply", 200),
    ("POST", "/v1/od/plugins/pl1/uninstall", None, "/api/plugins/pl1/uninstall", 200),
    ("GET", "/v1/od/brands", None, "/api/brands", 200),
    ("GET", "/v1/od/brands/b1", None, "/api/brands/b1", 200),
    (
        "GET",
        "/v1/od/critique/conformance?windowDays=7",
        None,
        "/api/critique/conformance?windowDays=7",
        200,
    ),
    ("GET", "/v1/od/routines", None, "/api/routines", 200),
    ("POST", "/v1/od/routines/rt1/run", None, "/api/routines/rt1/run", 202),
]


@pytest.mark.parametrize(
    ("method", "path", "body", "upstream", "status"),
    _JSON_ROUTES,
    ids=[f"{method} {path}" for method, path, *_ in _JSON_ROUTES],
)
def test_json_routes_forward_one_scrubbed_call(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
    method: str,
    path: str,
    body: dict[str, Any] | None,
    upstream: str,
    status: int,
) -> None:
    state, url = daemon
    upstream_path = upstream.split("?", 1)[0]
    state.replies[(method, upstream_path)] = (
        status,
        {"content-type": "application/json", "set-cookie": "daemon=leak", "x-internal": "secret"},
        json.dumps(_leaky(url)).encode(),
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.request(method, path, json=body, headers=DEVICE_HEADERS)

    assert response.status_code == status, response.text
    assert response.json() == SCRUBBED
    assert "set-cookie" not in response.headers
    assert "x-internal" not in response.headers
    assert len(state.requests) == 1
    request = state.requests[0]
    assert (request["method"], request["path"]) == (method, upstream)
    _assert_daemon_credentials(request)
    if body is None:
        assert request["body"] == b""
    else:
        assert json.loads(request["body"]) == body


def test_create_project_mints_an_id_and_rejects_an_unsafe_one(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        minted = http.post("/v1/od/projects", json={"name": "Deck"})
        unsafe = http.post("/v1/od/projects", json={"id": "../p1", "name": "Deck"})

    assert minted.status_code == 201, minted.text
    sent = json.loads(state.requests[0]["body"])
    assert sent["name"] == "Deck"
    assert len(sent["id"]) == 36
    assert minted.json()["project"]["id"] == sent["id"]
    assert unsafe.status_code == 400
    assert len(state.requests) == 1


def test_delete_project_passes_an_empty_204_through(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.delete("/v1/od/projects/p1")
    assert response.status_code == 204
    assert response.content == b""
    assert [(r["method"], r["path"]) for r in state.requests] == [("DELETE", "/api/projects/p1")]


@pytest.mark.parametrize(
    ("method", "path"),
    [
        ("GET", "/v1/od/agents?verbose=1"),
        ("GET", "/v1/od/projects/p1/conversations?limit=5"),
        ("GET", "/v1/od/critique/conformance?projectId=p1"),
        ("POST", "/v1/od/routines/rt1/run?force=1"),
    ],
)
def test_json_routes_refuse_undocumented_queries_before_the_daemon(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
    method: str,
    path: str,
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.request(method, path)
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_request"
    assert state.requests == []


def test_daemon_errors_reach_the_device_without_the_token_or_host_paths(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    state.replies[("POST", "/api/projects/p1/deploy")] = (
        409,
        {"content-type": "application/json"},
        json.dumps(
            {
                "error": {
                    "code": "CONFLICT",
                    "message": "deploy refused for od-secret at /srv/projects/p1/out",
                }
            }
        ).encode(),
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post("/v1/od/projects/p1/deploy", json={"providerId": "vercel"})
    assert response.status_code == 409, response.text
    assert "od-secret" not in response.text
    assert "/srv/projects" not in response.text
    assert "deploy refused" in response.json()["error"]["message"]


# ── Raw sandboxed previews ──────────────────────────────────────────────────


@pytest.mark.parametrize(
    ("path", "upstream"),
    [
        ("/v1/od/design-systems/ds1/preview", "/api/design-systems/ds1/preview"),
        ("/v1/od/design-systems/ds1/showcase", "/api/design-systems/ds1/showcase"),
        ("/v1/od/skills/sk1/example", "/api/skills/sk1/example"),
    ],
)
def test_raw_previews_stream_sandboxed_markup(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
    path: str,
    upstream: str,
) -> None:
    state, url = daemon
    markup = b"<!doctype html><html><body>preview</body></html>"
    state.replies[("GET", upstream)] = (
        200,
        {
            "content-type": "text/html; charset=utf-8",
            "set-cookie": "daemon=leak",
            "x-internal": "secret",
            "access-control-allow-origin": "*",
        },
        markup,
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get(path, headers=DEVICE_HEADERS)
        refused = http.get(f"{path}?theme=dark")

    assert response.status_code == 200, response.text
    assert response.content == markup
    assert response.headers["content-type"] == "text/html; charset=utf-8"
    assert "sandbox" in response.headers["content-security-policy"]
    assert response.headers["referrer-policy"] == "no-referrer"
    for name in ("set-cookie", "x-internal", "access-control-allow-origin"):
        assert name not in response.headers, name
    assert refused.status_code == 400
    assert len(state.requests) == 1
    request = state.requests[0]
    assert (request["method"], request["path"]) == ("GET", upstream)
    _assert_daemon_credentials(request)


# ── Plugin install (SSE) ────────────────────────────────────────────────────


def test_plugin_install_streams_scrubbed_events(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    state.replies[("POST", "/api/plugins/install")] = (
        200,
        {"content-type": "text/event-stream; charset=utf-8", "x-internal": "secret"},
        (
            b"id: 1\nevent: progress\n"
            b'data: {"phase":"fetch","baseDir":"/srv/plugins/pl1","note":"od-secret"}\n\n'
            b": keepalive\n\n"
            b"id: 2\nevent: done\n"
            b'data: {"plugin":{"id":"pl1","status":"installed","fsPath":"/srv/plugins/pl1"}}\n\n'
        ),
    )
    source = {"source": "https://github.com/example/plugin"}
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post(
            "/v1/od/plugins/install",
            json=source,
            headers={**DEVICE_HEADERS, "Last-Event-ID": "1"},
        )

    assert response.status_code == 200, response.text
    assert response.headers["content-type"].startswith("text/event-stream")
    assert "x-internal" not in response.headers
    events = [block for block in response.text.split("\n\n") if block]
    assert events[0].splitlines()[:2] == ["id: 1", "event: progress"]
    first = json.loads(events[0].split("data: ", 1)[1])
    assert first == {"phase": "fetch", "note": "[redacted]"}
    done = next(block for block in events if block.startswith("id: 2"))
    assert json.loads(done.split("data: ", 1)[1]) == {
        "plugin": {"id": "pl1", "status": "installed"}
    }
    assert "/srv/" not in response.text
    assert len(state.requests) == 1
    request = state.requests[0]
    assert (request["method"], request["path"]) == ("POST", "/api/plugins/install")
    assert json.loads(request["body"]) == source
    assert request["headers"]["accept"] == "text/event-stream"
    # A resume cursor belongs to run events only; install restarts from scratch.
    assert "last-event-id" not in request["headers"]
    _assert_daemon_credentials(request)


@pytest.mark.parametrize(
    "source",
    ["//server/share/plugin", "/srv\\plugin", "./plugin\\..\\other", "~\\plugin"],
)
def test_plugin_install_refuses_share_shaped_folder_sources(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
    source: str,
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post(
            "/v1/od/plugins/install", json={"source": source}, headers=DEVICE_HEADERS
        )

    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_request"
    assert state.requests == []


def test_plugin_install_forwards_a_plain_folder_source(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    state.replies[("POST", "/api/plugins/install")] = (
        200,
        {"content-type": "text/event-stream; charset=utf-8"},
        b'id: 1\nevent: done\ndata: {"plugin":{"id":"pl1","status":"installed"}}\n\n',
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post(
            "/v1/od/plugins/install",
            json={"source": "/srv/plugins/pl1"},
            headers=DEVICE_HEADERS,
        )

    assert response.status_code == 200, response.text
    assert json.loads(state.requests[0]["body"]) == {"source": "/srv/plugins/pl1"}


# ── Brand extraction (composed) ─────────────────────────────────────────────


def test_brand_extract_from_a_url_creates_one_brand(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    state.replies[("POST", "/api/brands")] = (
        201,
        {"content-type": "application/json"},
        json.dumps({"id": "b1", "brand": {"name": "Example Co"}, "baseDir": "/srv/b1"}).encode(),
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post(
            "/v1/od/brands/extract",
            json={"name": "  Example \n Co ", "url": "https://example.com/"},
            headers=DEVICE_HEADERS,
        )

    assert response.status_code == 200, response.text
    assert response.json() == {"id": "b1", "brand": {"name": "Example Co"}}
    assert len(state.requests) == 1
    request = state.requests[0]
    assert (request["method"], request["path"]) == ("POST", "/api/brands")
    assert json.loads(request["body"]) == {
        "url": "https://example.com/",
        "description": "Example Co",
    }
    _assert_daemon_credentials(request)


def test_brand_extract_from_html_finalizes_the_created_brand(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    state.replies[("POST", "/api/brands/b1/extract-from-html")] = (
        200,
        {"content-type": "application/json"},
        json.dumps(_leaky(url)).encode(),
    )
    html = "<html><body style='color:#123456'>Brand</body></html>"
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post(
            "/v1/od/brands/extract",
            json={"name": "Example", "html": html},
            headers=DEVICE_HEADERS,
        )

    assert response.status_code == 200, response.text
    assert response.json() == SCRUBBED
    calls = [(request["method"], request["path"]) for request in state.requests]
    assert calls == [("POST", "/api/brands"), ("POST", "/api/brands/b1/extract-from-html")]
    created, finalized = (json.loads(request["body"]) for request in state.requests)
    assert created == {"designMd": "# Example\n", "description": "Example"}
    assert finalized == {"html": html}
    for request in state.requests:
        _assert_daemon_credentials(request)


@pytest.mark.parametrize(
    "body",
    [
        {"url": "https://example.com/"},
        {"name": "   ", "url": "https://example.com/"},
        {"name": "Example"},
        {"name": "Example", "url": "file:///etc/passwd"},
    ],
)
def test_brand_extract_refuses_incomplete_input_before_the_daemon(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
    body: dict[str, Any],
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post("/v1/od/brands/extract", json=body)
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_request"
    assert state.requests == []
