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

from opdgw import od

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


# ── Newly allowlisted Open Design surfaces ──────────────────────────────────


def _reply(state: Any, method: str, path: str, payload: Any, status: int = 200) -> None:
    state.replies[(method, path)] = (
        status,
        {"content-type": "application/json"},
        json.dumps(payload).encode(),
    )


@pytest.mark.parametrize(
    ("gateway_path", "upstream_path", "content_type", "body"),
    [
        (
            "/v1/od/design-systems/user:foo",
            "/api/design-systems/user%3Afoo",
            "application/json",
            b'{"id":"user:foo"}',
        ),
        (
            "/v1/od/design-systems/user:foo/preview",
            "/api/design-systems/user%3Afoo/preview",
            "text/html",
            b"<html>user preview</html>",
        ),
        (
            "/v1/od/design-systems/user:foo/showcase",
            "/api/design-systems/user%3Afoo/showcase",
            "text/html",
            b"<html>user showcase</html>",
        ),
    ],
)
def test_design_system_user_namespace_ids_reach_the_daemon(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
    gateway_path: str,
    upstream_path: str,
    content_type: str,
    body: bytes,
) -> None:
    state, url = daemon
    state.replies[("GET", upstream_path)] = (
        200,
        {"content-type": content_type},
        body,
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get(gateway_path, headers=DEVICE_HEADERS)
    assert response.status_code == 200, response.text
    assert response.content == body
    assert len(state.requests) == 1
    request = state.requests[0]
    assert (request["method"], request["path"]) == ("GET", upstream_path)
    _assert_daemon_credentials(request)


def test_colon_ids_stay_rejected_outside_design_systems(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        for path in (
            "/v1/od/projects/p:foo",
            "/v1/od/design-systems/user:",
            "/v1/od/design-systems/user:..",
        ):
            response = http.get(path)
            assert response.status_code == 400, (path, response.text)
    assert state.requests == []


def test_app_config_projection_and_update_validation(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    leaky = {
        "config": {
            "telemetry": {"metrics": True, "content": False, "extra": "drop"},
            "privacyDecisionAt": "2026-01-01T00:00:00.000Z",
            "agentId": "agent-1",
            "customInstructions": "Answer briefly",
            "odNextStrategyMode": "auto",
            "agentCliEnv": {"OPENAI_API_KEY": "sk-secret"},
            "projectLocations": [{"id": "default", "path": "/srv/project/projects"}],
            "recentLinkedDirs": ["/srv/project/linked"],
            "installationId": "install-1",
            "orbit": {"enabled": True},
        }
    }
    safe = {
        "config": {
            "telemetry": {"metrics": True, "content": False},
            "privacyDecisionAt": "2026-01-01T00:00:00.000Z",
            "agentId": "agent-1",
            "customInstructions": "Answer briefly",
            "odNextStrategyMode": "auto",
        }
    }
    _reply(state, "GET", "/api/app-config", leaky)
    _reply(state, "PUT", "/api/app-config", leaky)
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        got = http.get("/v1/od/app-config", headers=DEVICE_HEADERS)
        assert got.status_code == 200, got.text
        assert got.json() == safe
        for leaked in (
            "sk-secret",
            "/srv/project",
            "agentCliEnv",
            "projectLocations",
            "recentLinkedDirs",
            "installationId",
            "orbit",
        ):
            assert leaked not in got.text, leaked

        update = {
            "telemetry": {"metrics": False, "content": True},
            "customInstructions": "Think step by step",
            "privacyDecisionAt": 1700000000000,
        }
        put = http.put("/v1/od/app-config", json=update, headers=DEVICE_HEADERS)
        assert put.status_code == 200, put.text
        assert put.json() == safe

        for bad in (
            {"agentCliEnv": {"OPENAI_API_KEY": "sk-secret"}},
            {"telemetry": {"metrics": "yes"}},
            {"telemetry": {"metrics": True, "vendor": "x"}},
            {"telemetry": []},
            {"customInstructions": "x" * 16001},
            {"customInstructions": None},
            {"privacyDecisionAt": "x" * 65},
            {"privacyDecisionAt": True},
        ):
            refused = http.put("/v1/od/app-config", json=bad)
            assert refused.status_code == 400, (bad, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"
        missing = http.put("/v1/od/app-config", headers=DEVICE_HEADERS)
        assert missing.status_code == 400, missing.text
        assert missing.json()["error"]["code"] == "invalid_request"

    assert [(request["method"], request["path"]) for request in state.requests] == [
        ("GET", "/api/app-config"),
        ("PUT", "/api/app-config"),
    ]
    sent = json.loads(state.requests[1]["body"])
    assert sent == update
    for request in state.requests:
        _assert_daemon_credentials(request)


def test_vela_status_projection_sanitizes_and_omits_identity(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    payload = {
        "loggedIn": True,
        "sessionState": "authenticated",
        "loginInFlight": False,
        "profile": "prod",
        "credentialRevision": "rev-1",
        "user": {
            "id": "user-secret-id",
            "email": "owner@example.com",
            "name": "Owner Name",
            "image": "https://example.com/avatar.png",
            "plan": "go",
            "balanceUsd": "12.34",
        },
        "account": {"plan": "go", "balanceUsd": "12.34", "internal": "drop"},
        "authStages": [
            {"stage": "device_auth", "route": "direct"},
            "poll_ok",
            "/srv/project/secret",
            "token=abc",
        ],
        "loginError": "login failed at /srv/project/secret token=abc",
        "configPath": "/srv/project/.config/amr/config.json",
        "consoleOrigin": "https://console.example",
        "activationUrl": "https://verify.example/device",
        "userCode": "ABCD-EFGH",
        "authAttemptId": "attempt-1",
        "authRoute": "direct",
        "registrationInvite": {"accountId": "a", "deviceAuthorizationId": "d"},
    }
    _reply(state, "GET", "/api/integrations/vela/status", payload)
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get(
            "/v1/od/vela/status?refresh=1", headers=DEVICE_HEADERS
        )
        assert response.status_code == 200, response.text
        assert response.json() == {
            "loggedIn": True,
            "sessionState": "authenticated",
            "loginInFlight": False,
            "profile": "prod",
            "user": {"plan": "go", "balanceUsd": "12.34"},
            "account": {"plan": "go", "balanceUsd": "12.34"},
            "authStages": ["device_auth", "poll_ok"],
            "loginError": "login failed at [path] token=[redacted]",
        }
        for leaked in (
            "owner@example.com",
            "Owner Name",
            "user-secret-id",
            "avatar.png",
            "configPath",
            "console.example",
            "verify.example",
            "ABCD-EFGH",
            "attempt-1",
            "/srv/project",
            "token=abc",
        ):
            assert leaked not in response.text, leaked

        accepted_true = http.get("/v1/od/vela/status?refresh=true")
        assert accepted_true.status_code == 200
        for query in ("refresh=0", "refresh=yes", "other=1"):
            refused = http.get(f"/v1/od/vela/status?{query}")
            assert refused.status_code == 400, (query, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"

    assert [request["path"] for request in state.requests] == [
        "/api/integrations/vela/status?refresh=1",
        "/api/integrations/vela/status?refresh=true",
    ]
    for request in state.requests:
        _assert_daemon_credentials(request)


def test_media_config_projection_strips_secrets_and_paths(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    payload = {
        "providers": {
            "openai": {
                "configured": True,
                "source": "stored",
                "apiKeyTail": "1234",
                "baseUrl": "https://user:pass@api.example/v1?token=secret&region=us",
                "model": "gpt-image",
                "apiKey": "sk-full-secret",
                "headers": {"Authorization": "Bearer header-secret"},
                "note": "/srv/project/media.json",
            },
            "vela": {
                "configured": False,
                "source": "unset",
                "apiKeyTail": "",
                "baseUrl": "",
            },
        },
        "aliases": {
            "effective": {"hero": "openai/gpt-image"},
            "env": {"note": "see /srv/project/env"},
            "stored": {},
            "secret": "alias-secret",
        },
        "configPath": "/srv/project/.config/open-design/media-config.json",
    }
    _reply(state, "GET", "/api/media/config", payload)
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get("/v1/od/media/config", headers=DEVICE_HEADERS)
    assert response.status_code == 200, response.text
    body = response.json()
    assert set(body) == {"providers", "aliases"}
    assert body["providers"] == {
        "openai": {
            "configured": True,
            "source": "stored",
            "apiKeyTail": "1234",
            "baseUrl": "https://api.example/v1?token=[redacted]&region=us",
            "model": "gpt-image",
        },
        "vela": {
            "configured": False,
            "source": "unset",
            "apiKeyTail": "",
            "baseUrl": "",
        },
    }
    assert body["aliases"] == {
        "effective": {"hero": "openai/gpt-image"},
        "env": {"note": "see [redacted]"},
        "stored": {},
    }
    for leaked in (
        "sk-full-secret",
        "header-secret",
        "alias-secret",
        "user:pass",
        "token=secret",
        "/srv/project",
        "configPath",
        "apiKey\"",
    ):
        assert leaked not in response.text, leaked


def test_orbit_status_connectors_and_mcp_projections(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    _reply(
        state,
        "GET",
        "/api/orbit/status",
        {
            "config": {
                "enabled": True,
                "time": "08:00",
                "templateSkillId": "orbit-general",
                "workspaceScope": {
                    "workspaceId": "w1",
                    "workspaceMemberId": "member-secret",
                },
            },
            "running": False,
            "nextRunAt": "2026-01-01T08:00:00.000Z",
            "lastRun": {
                "id": "r1",
                "summary": "checked /srv/project/report",
                "error": "/srv/project/err",
            },
            "lastRunsByTemplate": {"orbit-general": {"id": "r2", "summary": "ok"}},
            "extra": "drop",
        },
    )
    _reply(
        state,
        "GET",
        "/api/connectors",
        {
            "connectors": [
                {
                    "id": "github",
                    "name": "GitHub",
                    "provider": "composio",
                    "category": "Developer",
                    "description": "Search repos",
                    "status": "available",
                    "accountLabel": "octocat",
                    "lastError": "failed reading /srv/project/token.txt token=abc",
                    "tools": [
                        {"name": "search", "inputSchemaJson": {"secret": "schema-secret"}},
                        {"name": "issues"},
                    ],
                    "auth": {"provider": "composio", "configured": True},
                    "fsPath": "/srv/project/github",
                }
            ]
        },
    )
    _reply(
        state,
        "GET",
        "/api/connectors/status",
        {
            "statuses": {
                "github": {
                    "status": "available",
                    "lastError": "failed at /srv/project/state token=leak",
                    "accessToken": "status-token-secret",
                }
            }
        },
    )
    _reply(
        state,
        "GET",
        "/api/connectors/composio/config",
        {
            "configured": True,
            "apiKeyTail": "1234",
            "apiKey": "sk-composio-secret",
            "configPath": "/srv/project/composio.json",
        },
    )
    _reply(
        state,
        "GET",
        "/api/mcp/servers",
        {
            "servers": [
                {
                    "id": "local",
                    "label": "Local",
                    "templateId": "t1",
                    "transport": "stdio",
                    "enabled": True,
                    "authMode": "none",
                    "command": "/usr/bin/node",
                    "args": ["--secret-arg"],
                    "env": {"API_KEY": "sk-env-secret"},
                    "headers": {"Authorization": "Bearer header-secret"},
                },
                {
                    "id": "remote",
                    "label": "Remote",
                    "transport": "http",
                    "enabled": False,
                    "authMode": "oauth",
                    "url": "https://user:pass@mcp.example/sse?token=abc&x=1",
                    "headers": {"X-Auth": "mcp-header-secret"},
                    "credential": "mcp-credential-secret",
                },
            ],
            "templates": [{"id": "t1", "secret": "template-secret"}],
        },
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        orbit = http.get("/v1/od/orbit/status", headers=DEVICE_HEADERS)
        connectors = http.get("/v1/od/connectors", headers=DEVICE_HEADERS)
        statuses = http.get("/v1/od/connectors/status", headers=DEVICE_HEADERS)
        composio = http.get(
            "/v1/od/connectors/composio/config", headers=DEVICE_HEADERS
        )
        mcp = http.get("/v1/od/mcp/servers", headers=DEVICE_HEADERS)

    assert orbit.status_code == 200, orbit.text
    orbit_body = orbit.json()
    assert orbit_body == {
        "config": {
            "enabled": True,
            "time": "08:00",
            "templateSkillId": "orbit-general",
        },
        "running": False,
        "nextRunAt": "2026-01-01T08:00:00.000Z",
        "lastRun": {
            "id": "r1",
            "summary": "checked [redacted]",
            "error": "[redacted]",
        },
        "lastRunsByTemplate": {"orbit-general": {"id": "r2", "summary": "ok"}},
    }
    for leaked in ("member-secret", "workspaceScope", "/srv/project", "extra"):
        assert leaked not in orbit.text, leaked

    assert connectors.status_code == 200, connectors.text
    assert connectors.json() == {
        "connectors": [
            {
                "id": "github",
                "name": "GitHub",
                "provider": "composio",
                "category": "Developer",
                "description": "Search repos",
                "status": "available",
                "toolCount": 2,
                "accountLabel": "octocat",
                "lastError": "failed reading [path] token=[redacted]",
            }
        ]
    }
    for leaked in (
        "schema-secret",
        "inputSchemaJson",
        "tools",
        "auth",
        "fsPath",
        "/srv/project/github",
    ):
        assert leaked not in connectors.text, leaked

    assert statuses.status_code == 200, statuses.text
    assert statuses.json() == {
        "statuses": {
            "github": {
                "status": "available",
                "lastError": "failed at [path] token=[redacted]",
                "accessToken": "[redacted]",
            }
        }
    }
    assert "status-token-secret" not in statuses.text

    assert composio.status_code == 200, composio.text
    assert composio.json()["configured"] is True
    assert composio.json()["apiKeyTail"] == "1234"
    assert "sk-composio-secret" not in composio.text
    assert "/srv/project" not in composio.text

    assert mcp.status_code == 200, mcp.text
    assert mcp.json() == {
        "servers": [
            {
                "id": "local",
                "label": "Local",
                "templateId": "t1",
                "transport": "stdio",
                "enabled": True,
                "authMode": "none",
            },
            {
                "id": "remote",
                "label": "Remote",
                "transport": "http",
                "enabled": False,
                "authMode": "oauth",
                "url": "https://mcp.example/sse?token=[redacted]&x=1",
            },
        ]
    }
    for leaked in (
        "command",
        "args",
        "--secret-arg",
        "sk-env-secret",
        "header-secret",
        "mcp-header-secret",
        "mcp-credential-secret",
        "templates",
        "template-secret",
        "user:pass",
        "token=abc",
    ):
        assert leaked not in mcp.text, leaked

    assert len(state.requests) == 5
    for request in state.requests:
        _assert_daemon_credentials(request)


def test_memory_projection_and_put_validation(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    _reply(
        state,
        "GET",
        "/api/memory",
        {
            "enabled": True,
            "chatExtractionEnabled": False,
            "profileEnabled": True,
            "rewriteEnabled": True,
            "verifyEnabled": True,
            "rootDir": "/srv/project/.open-design/memory",
            "index": "# Memory\n",
            "entries": [
                {
                    "id": "user_role",
                    "name": "Role",
                    "description": "see /srv/project/note",
                    "type": "user",
                    "updatedAt": 1700000000000,
                    "accessToken": "memory-secret",
                }
            ],
            "extraction": None,
        },
    )
    _reply(
        state,
        "GET",
        "/api/memory/tree",
        {
            "enabled": True,
            "rootDir": "/srv/project/.open-design/memory",
            "tree": [{"id": "folder:user", "name": "User"}],
        },
    )
    _reply(
        state,
        "GET",
        "/api/memory/user_profile",
        {
            "entry": {
                "id": "user_profile",
                "name": "Me",
                "description": "Profile",
                "type": "profile",
                "body": "Hello",
            },
            "rootDir": "/srv/project/.open-design/memory",
        },
    )
    _reply(
        state,
        "PUT",
        "/api/memory/user_profile",
        {
            "entry": {
                "id": "user_profile",
                "name": "Me",
                "description": "desc",
                "type": "profile",
                "body": "hello",
            },
            "rootDir": "/srv/project/.open-design/memory",
        },
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    valid = {
        "type": "profile",
        "name": "Me",
        "description": "desc",
        "body": "hello",
    }
    with TestClient(app) as http:
        listed = http.get("/v1/od/memory", headers=DEVICE_HEADERS)
        assert listed.status_code == 200, listed.text
        listed_body = listed.json()
        assert "rootDir" not in listed_body
        assert listed_body["enabled"] is True
        assert listed_body["entries"][0]["description"] == "see [redacted]"
        assert listed_body["entries"][0]["accessToken"] == "[redacted]"
        assert "/srv/project" not in listed.text
        assert "memory-secret" not in listed.text

        tree = http.get("/v1/od/memory/tree", headers=DEVICE_HEADERS)
        assert tree.status_code == 200, tree.text
        assert "rootDir" not in tree.json()
        assert tree.json()["tree"] == [{"id": "folder:user", "name": "User"}]

        detail = http.get("/v1/od/memory/user_profile", headers=DEVICE_HEADERS)
        assert detail.status_code == 200, detail.text
        assert detail.json() == {
            "entry": {
                "id": "user_profile",
                "name": "Me",
                "description": "Profile",
                "type": "profile",
                "body": "Hello",
            }
        }
        assert "rootDir" not in detail.text

        updated = http.put(
            "/v1/od/memory/user_profile", json=valid, headers=DEVICE_HEADERS
        )
        assert updated.status_code == 200, updated.text
        assert updated.json() == {"entry": {"id": "user_profile", **valid}}
        assert "rootDir" not in updated.text

        invalid_bodies = [
            {"type": "bogus", "name": "Me"},
            {"name": "Me"},
            {"type": "user", "name": ""},
            {"type": "user", "name": "   "},
            {"type": "user", "name": "x" * 201},
            {"type": "user", "name": "Me", "description": "x" * 2001},
            {"type": "user", "name": "Me", "description": 5},
            {"type": "user", "name": "Me", "body": 5},
            {"type": "user", "name": "Me", "extra": "drop"},
        ]
        for bad in invalid_bodies:
            refused = http.put("/v1/od/memory/valid_id", json=bad)
            assert refused.status_code == 400, (bad, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"
        missing = http.put("/v1/od/memory/valid_id")
        assert missing.status_code == 400, missing.text
        assert missing.json()["error"]["code"] == "invalid_request"

        for path in (
            "/v1/od/memory/Bad-ID",
            f"/v1/od/memory/{'a' * 97}",
            "/v1/od/memory/user:profile",
        ):
            bad_id = http.get(path)
            assert bad_id.status_code == 400, (path, bad_id.text)
            bad_put = http.put(path, json=valid)
            assert bad_put.status_code == 400, (path, bad_put.text)
        reserved = http.put("/v1/od/memory/tree", json=valid)
        assert reserved.status_code == 404, reserved.text
        rejected_query = http.get("/v1/od/memory?evil=1")
        assert rejected_query.status_code == 400, rejected_query.text

    assert [(r["method"], r["path"]) for r in state.requests] == [
        ("GET", "/api/memory"),
        ("GET", "/api/memory/tree"),
        ("GET", "/api/memory/user_profile"),
        ("PUT", "/api/memory/user_profile"),
    ]
    assert json.loads(state.requests[3]["body"]) == valid
    for request in state.requests:
        _assert_daemon_credentials(request)


def test_marketplaces_projection_and_plugins_passthrough_scrub(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    row = {
        "id": "community",
        "url": "https://user:pass@example.com/marketplace.json?token=secret",
        "specVersion": "1.0.0",
        "version": "0.2.10",
        "trust": "restricted",
        "addedAt": "2026-01-01T00:00:00Z",
        "refreshedAt": "2026-01-02T00:00:00Z",
        "manifest": {
            "name": "community",
            "title": "Community",
            "description": "Plugins",
            "plugins": [
                {"name": "p1", "fsPath": "/srv/project/p1"},
                {"name": "p2"},
            ],
            "secret": "manifest-secret",
        },
        "fsPath": "/srv/project/store",
        "extra": "drop",
    }
    _reply(
        state,
        "GET",
        "/api/marketplaces",
        {"marketplaces": [row]},
    )
    _reply(state, "GET", "/api/marketplaces/community", row)
    _reply(
        state,
        "GET",
        "/api/marketplaces/community/plugins",
        {
            "plugins": [
                {
                    "name": "p1",
                    "fsPath": "/srv/project/p1",
                    "accessToken": "plugin-token-secret",
                    "description": "see /srv/project/readme",
                }
            ]
        },
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        listed = http.get("/v1/od/marketplaces", headers=DEVICE_HEADERS)
        detail = http.get("/v1/od/marketplaces/community", headers=DEVICE_HEADERS)
        plugins = http.get(
            "/v1/od/marketplaces/community/plugins", headers=DEVICE_HEADERS
        )
    assert listed.status_code == 200, listed.text
    expected_row = {
        "id": "community",
        "url": "https://example.com/marketplace.json?token=[redacted]",
        "specVersion": "1.0.0",
        "version": "0.2.10",
        "trust": "restricted",
        "addedAt": "2026-01-01T00:00:00Z",
        "refreshedAt": "2026-01-02T00:00:00Z",
        "pluginCount": 2,
        "manifest": {
            "name": "community",
            "title": "Community",
            "description": "Plugins",
        },
    }
    assert listed.json() == {"marketplaces": [expected_row]}
    assert detail.status_code == 200, detail.text
    assert detail.json() == expected_row
    for leaked in (
        "plugins",
        "manifest-secret",
        "user:pass",
        "token=secret",
        "/srv/project",
        "extra",
    ):
        assert leaked not in listed.text, leaked
        assert leaked not in detail.text, leaked
    assert plugins.status_code == 200, plugins.text
    assert plugins.json() == {
        "plugins": [
            {
                "name": "p1",
                "accessToken": "[redacted]",
                "description": "see [redacted]",
            }
        ]
    }
    assert "plugin-token-secret" not in plugins.text
    assert "/srv/project" not in plugins.text


def test_automation_routes_passthrough_scrub_and_reject_validation(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    _reply(
        state,
        "GET",
        "/api/automation-templates",
        {
            "templates": [
                {"id": "t1", "title": "T", "body": "read /srv/project/secret"}
            ]
        },
    )
    _reply(
        state,
        "GET",
        "/api/automation-templates/t1",
        {
            "template": {
                "id": "t1",
                "title": "T",
                "description": "see /srv/project/note",
                "fsPath": "/srv/project/t1",
            }
        },
    )
    _reply(
        state,
        "GET",
        "/api/automation-proposals",
        {
            "proposals": [
                {
                    "id": "pr1",
                    "status": "pending-review",
                    "summary": "see /srv/project/proposal",
                }
            ]
        },
    )
    _reply(
        state,
        "GET",
        "/api/automation-proposals/pr1",
        {
            "proposal": {
                "id": "pr1",
                "status": "pending-review",
                "patch": {"after": "/srv/project/after"},
            }
        },
    )
    _reply(
        state,
        "POST",
        "/api/automation-proposals/pr1/apply",
        {"proposal": {"id": "pr1", "status": "applied"}, "result": {"action": "update"}},
    )
    _reply(
        state,
        "POST",
        "/api/automation-proposals/pr1/reject",
        {"proposal": {"id": "pr1", "status": "rejected"}},
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        templates = http.get("/v1/od/automation-templates", headers=DEVICE_HEADERS)
        template = http.get("/v1/od/automation-templates/t1", headers=DEVICE_HEADERS)
        proposals = http.get(
            "/v1/od/automation-proposals?status=pending-review",
            headers=DEVICE_HEADERS,
        )
        proposal = http.get(
            "/v1/od/automation-proposals/pr1", headers=DEVICE_HEADERS
        )
        applied = http.post(
            "/v1/od/automation-proposals/pr1/apply", headers=DEVICE_HEADERS
        )
        applied_empty = http.post(
            "/v1/od/automation-proposals/pr1/apply", json={}, headers=DEVICE_HEADERS
        )
        rejected = http.post(
            "/v1/od/automation-proposals/pr1/reject", headers=DEVICE_HEADERS
        )
        rejected_reason = http.post(
            "/v1/od/automation-proposals/pr1/reject",
            json={"reason": "too noisy"},
            headers=DEVICE_HEADERS,
        )
        for bad in (
            {"reason": "x" * 2001},
            {"reason": 5},
            {"reason": "ok", "extra": "x"},
            {"extra": "x"},
        ):
            refused = http.post(
                "/v1/od/automation-proposals/pr1/reject", json=bad
            )
            assert refused.status_code == 400, (bad, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"
        non_object = http.post(
            "/v1/od/automation-proposals/pr1/reject",
            content=b"[]",
            headers={"Content-Type": "application/json"},
        )
        assert non_object.status_code == 400, non_object.text
        bad_query = http.get("/v1/od/automation-proposals?bad=1")
        assert bad_query.status_code == 400, bad_query.text

    assert templates.status_code == 200, templates.text
    assert templates.json()["templates"][0]["body"] == "read [redacted]"
    assert template.status_code == 200, template.text
    assert template.json()["template"]["description"] == "see [redacted]"
    assert "fsPath" not in template.json()["template"]
    assert proposals.status_code == 200, proposals.text
    assert proposals.json()["proposals"][0]["summary"] == "see [redacted]"
    assert any(
        request["path"] == "/api/automation-proposals?status=pending-review"
        for request in state.requests
    )
    assert proposal.status_code == 200, proposal.text
    assert proposal.json()["proposal"]["patch"]["after"] == "[redacted]"
    assert applied.status_code == 200, applied.text
    assert applied_empty.status_code == 200, applied_empty.text
    assert rejected.status_code == 200, rejected.text
    assert rejected_reason.status_code == 200, rejected_reason.text
    assert "proposal" in rejected_reason.json()

    apply_requests = [
        request
        for request in state.requests
        if request["path"] == "/api/automation-proposals/pr1/apply"
    ]
    assert [request["method"] for request in apply_requests] == ["POST", "POST"]
    assert apply_requests[0]["body"] == b""
    assert json.loads(apply_requests[1]["body"]) == {}
    reject_requests = [
        request
        for request in state.requests
        if request["path"] == "/api/automation-proposals/pr1/reject"
    ]
    assert reject_requests[0]["body"] == b""
    assert json.loads(reject_requests[1]["body"]) == {"reason": "too noisy"}


def test_routine_crud_bodies_queries_and_204(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    _reply(
        state,
        "POST",
        "/api/routines",
        {
            "routine": {
                "id": "rt1",
                "name": "Daily",
                "prompt": "use /srv/project/secret",
                "enabled": True,
            }
        },
        status=201,
    )
    _reply(
        state,
        "GET",
        "/api/routines/rt1",
        {
            "routine": {
                "id": "rt1",
                "prompt": "see /srv/project/secret",
                "enabled": True,
            }
        },
    )
    _reply(
        state,
        "PATCH",
        "/api/routines/rt1",
        {"routine": {"id": "rt1", "name": "Renamed"}},
    )
    state.replies[("DELETE", "/api/routines/rt1")] = (204, {}, b"")
    _reply(
        state,
        "GET",
        "/api/routines/rt1/runs",
        {"runs": [{"id": "run1", "summary": "see /srv/project/secret"}]},
    )
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    create = {
        "name": "Daily",
        "prompt": "p",
        "schedule": {"kind": "hourly", "minute": 0},
        "target": {"mode": "create_each_run"},
    }
    update = {"name": "Renamed"}
    with TestClient(app) as http:
        created = http.post("/v1/od/routines", json=create, headers=DEVICE_HEADERS)
        assert created.status_code == 201, created.text
        assert created.json()["routine"]["prompt"] == "use [redacted]"
        no_body = http.post("/v1/od/routines", headers=DEVICE_HEADERS)
        assert no_body.status_code == 400, no_body.text
        non_object = http.post(
            "/v1/od/routines",
            content=b"[]",
            headers={"Content-Type": "application/json"},
        )
        assert non_object.status_code == 400, non_object.text

        detail = http.get("/v1/od/routines/rt1", headers=DEVICE_HEADERS)
        assert detail.status_code == 200, detail.text
        assert detail.json()["routine"]["prompt"] == "see [redacted]"

        patched = http.patch(
            "/v1/od/routines/rt1", json=update, headers=DEVICE_HEADERS
        )
        assert patched.status_code == 200, patched.text
        assert patched.json()["routine"]["name"] == "Renamed"
        missing_patch = http.patch("/v1/od/routines/rt1", headers=DEVICE_HEADERS)
        assert missing_patch.status_code == 400, missing_patch.text

        deleted = http.delete("/v1/od/routines/rt1", headers=DEVICE_HEADERS)
        assert deleted.status_code == 204, deleted.text
        assert deleted.content == b""

        runs = http.get(
            "/v1/od/routines/rt1/runs?limit=10", headers=DEVICE_HEADERS
        )
        assert runs.status_code == 200, runs.text
        assert runs.json()["runs"][0]["summary"] == "see [redacted]"
        for query in (
            "limit=0",
            "limit=101",
            "limit=abc",
            "limit=-1",
            "limit=1.5",
            "limit=",
            "limit=1000",
            "limit=%2B5",
            "other=1",
        ):
            refused = http.get(f"/v1/od/routines/rt1/runs?{query}")
            assert refused.status_code == 400, (query, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"

    assert [(request["method"], request["path"]) for request in state.requests] == [
        ("POST", "/api/routines"),
        ("GET", "/api/routines/rt1"),
        ("PATCH", "/api/routines/rt1"),
        ("DELETE", "/api/routines/rt1"),
        ("GET", "/api/routines/rt1/runs?limit=10"),
    ]
    assert json.loads(state.requests[0]["body"]) == create
    assert json.loads(state.requests[2]["body"]) == update
    assert state.requests[2]["headers"]["content-type"] == "application/json"
    assert state.requests[3]["body"] == b""
    for request in state.requests:
        _assert_daemon_credentials(request)


@pytest.mark.parametrize(
    ("method", "path"),
    [
        ("GET", "/v1/od/connectors?refresh=1"),
        ("GET", "/v1/od/mcp/servers?projectId=p1"),
        ("GET", "/v1/od/media/config?x=1"),
        ("GET", "/v1/od/orbit/status?x=1"),
        ("GET", "/v1/od/marketplaces?x=1"),
        ("GET", "/v1/od/automation-templates?x=1"),
        ("POST", "/v1/od/routines?x=1"),
        ("PUT", "/v1/od/app-config?x=1"),
        ("PATCH", "/v1/od/projects/p1?x=1"),
        ("GET", "/v1/od/projects/p1/folders?x=1"),
        ("POST", "/v1/od/projects/p1/folders?x=1"),
        ("DELETE", "/v1/od/projects/p1/folders?x=1"),
        ("POST", "/v1/od/projects/p1/files/rename?x=1"),
        ("DELETE", "/v1/od/projects/p1/files/a.html?x=1"),
    ],
)
def test_new_routes_refuse_undocumented_queries_before_the_daemon(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
    method: str,
    path: str,
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.request(method, path, json={} if method == "PUT" else None)
    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_request"
    assert state.requests == []


def test_new_body_routes_keep_the_json_cap_and_reject_malformed_bodies(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    json_headers = {"Content-Type": "application/json"}
    with TestClient(app) as http:
        too_large = http.put(
            "/v1/od/app-config",
            content=b" " * (1024 * 1024 + 1),
            headers=json_headers,
        )
        assert too_large.status_code == 413, too_large.text
        assert too_large.json()["error"]["code"] == "payload_too_large"

        malformed = http.patch(
            "/v1/od/routines/rt1", content=b"not-json", headers=json_headers
        )
        assert malformed.status_code == 400, malformed.text
        assert malformed.json()["error"]["code"] == "invalid_request"

        non_object = http.put(
            "/v1/od/app-config", content=b"[]", headers=json_headers
        )
        assert non_object.status_code == 400, non_object.text
        assert non_object.json()["error"]["code"] == "invalid_request"
    assert state.requests == []


def test_project_update_file_rename_delete_and_folders(
    daemon: Any,  # noqa: F811 - pytest fixture
    tmp_path: Path,
) -> None:
    state, url = daemon
    _reply(
        state,
        "PATCH",
        "/api/projects/p1",
        {"project": {"id": "p1", "name": "Renamed", "localPath": "/srv/projects/p1"}},
    )
    _reply(
        state,
        "POST",
        "/api/projects/p1/files/rename",
        {
            "file": {"name": "pages/home.html"},
            "oldName": "index.html",
            "newName": "pages/home.html",
        },
    )
    _reply(state, "DELETE", "/api/projects/p1/raw/pages/old.html", {"ok": True})
    _reply(
        state,
        "GET",
        "/api/projects/p1/folders",
        {
            "folders": [
                {"name": "media", "path": "media", "type": "dir", "size": 0, "mtime": 1}
            ]
        },
    )
    _reply(
        state,
        "POST",
        "/api/projects/p1/folders",
        {
            "folder": {
                "name": "media",
                "path": "media",
                "type": "dir",
                "size": 0,
                "mtime": 1,
            }
        },
    )
    _reply(state, "DELETE", "/api/projects/p1/folders", {"ok": True})
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        patched = http.patch(
            "/v1/od/projects/p1",
            json={
                "name": "  Renamed  ",
                "designSystemId": "user:brand",
                "skillId": None,
            },
            headers=DEVICE_HEADERS,
        )
        assert patched.status_code == 200, patched.text
        assert patched.json() == {"project": {"id": "p1", "name": "Renamed"}}
        assert "localPath" not in patched.text

        renamed = http.post(
            "/v1/od/projects/p1/files/rename",
            json={"from": "index.html", "to": "pages/home.html"},
            headers=DEVICE_HEADERS,
        )
        assert renamed.status_code == 200, renamed.text
        assert renamed.json()["newName"] == "pages/home.html"

        deleted = http.delete(
            "/v1/od/projects/p1/files/pages/old.html", headers=DEVICE_HEADERS
        )
        assert deleted.status_code == 200, deleted.text
        assert deleted.json() == {"ok": True}

        folders = http.get("/v1/od/projects/p1/folders", headers=DEVICE_HEADERS)
        assert folders.status_code == 200, folders.text
        assert folders.json()["folders"][0]["path"] == "media"

        created = http.post(
            "/v1/od/projects/p1/folders",
            json={"name": "media"},
            headers=DEVICE_HEADERS,
        )
        assert created.status_code == 200, created.text
        assert created.json()["folder"]["name"] == "media"

        removed = http.request(
            "DELETE",
            "/v1/od/projects/p1/folders",
            json={"path": "media"},
            headers=DEVICE_HEADERS,
        )
        assert removed.status_code == 200, removed.text
        assert removed.json() == {"ok": True}

        before = len(state.requests)
        invalid = (
            ("PATCH", "/v1/od/projects/p1", None),
            ("PATCH", "/v1/od/projects/p1", {}),
            ("PATCH", "/v1/od/projects/p1", {"metadata": {"baseDir": "/srv"}}),
            ("PATCH", "/v1/od/projects/p1", {"pendingPrompt": "hi"}),
            ("PATCH", "/v1/od/projects/p1", {"name": "   "}),
            ("PATCH", "/v1/od/projects/p1", {"name": "x" * 201}),
            ("PATCH", "/v1/od/projects/p1", {"designSystemId": "bad id"}),
            ("PATCH", "/v1/od/projects/p1", {"skillId": "user:not-allowed"}),
            (
                "POST",
                "/v1/od/projects/p1/files/rename",
                {"from": "../escape.html", "to": "a.html"},
            ),
            ("POST", "/v1/od/projects/p1/files/rename", {"from": "   ", "to": "a.html"}),
            ("POST", "/v1/od/projects/p1/files/rename", {"from": "a.html"}),
            (
                "POST",
                "/v1/od/projects/p1/files/rename",
                {"from": "a.html", "to": "b.html", "extra": 1},
            ),
            ("DELETE", "/v1/od/projects/p1/files/a%2F..%2Fsecret", None),
            ("POST", "/v1/od/projects/p1/folders", {}),
            ("POST", "/v1/od/projects/p1/folders", {"name": "../escape"}),
            ("POST", "/v1/od/projects/p1/folders", {"name": "media", "extra": 1}),
            ("DELETE", "/v1/od/projects/p1/folders", None),
            ("DELETE", "/v1/od/projects/p1/folders", {"path": "../escape"}),
            ("DELETE", "/v1/od/projects/p1/folders", {"path": "   "}),
            (
                "DELETE",
                "/v1/od/projects/p1/folders",
                {"path": "media", "extra": 1},
            ),
        )
        for method, path, body in invalid:
            if body is None:
                response = http.request(method, path, headers=DEVICE_HEADERS)
            else:
                response = http.request(
                    method, path, json=body, headers=DEVICE_HEADERS
                )
            assert response.status_code == 400, (method, path, body, response.text)
            assert response.json()["error"]["code"] == "invalid_request"
        assert len(state.requests) == before

    assert [(request["method"], request["path"]) for request in state.requests] == [
        ("PATCH", "/api/projects/p1"),
        ("POST", "/api/projects/p1/files/rename"),
        ("DELETE", "/api/projects/p1/raw/pages/old.html"),
        ("GET", "/api/projects/p1/folders"),
        ("POST", "/api/projects/p1/folders"),
        ("DELETE", "/api/projects/p1/folders"),
    ]
    assert json.loads(state.requests[0]["body"]) == {
        "name": "Renamed",
        "designSystemId": "user:brand",
        "skillId": None,
    }
    assert json.loads(state.requests[1]["body"]) == {
        "from": "index.html",
        "to": "pages/home.html",
    }
    assert state.requests[2]["body"] == b""
    assert state.requests[3]["body"] == b""
    assert json.loads(state.requests[4]["body"]) == {"name": "media"}
    assert state.requests[5]["headers"]["content-type"] == "application/json"
    assert json.loads(state.requests[5]["body"]) == {"path": "media"}
    for request in state.requests:
        _assert_daemon_credentials(request)


# ── Amendment 19: project files, conversations and run UX ────────────────────


def _route_state(daemon: Any, tmp_path: Path) -> tuple[Any, str, Any, TestClient]:  # noqa: F811
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    http = TestClient(app)
    http.__enter__()
    return state, url, app, http


def test_project_file_json_write_allowlist_scrub_and_bounds(
    daemon: Any, tmp_path: Path  # noqa: F811 - pytest fixture
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("POST", "/api/projects/p1/files")] = (
            200,
            {"content-type": "application/json"},
            json.dumps(
                {
                    "file": {"name": "pages/a.html", "localPath": "/srv/p1/pages/a.html"},
                    "version": {"id": "v1", "prompt": "od-secret"},
                    "versionWarning": {"message": "lost /srv/p1/file"},
                }
            ).encode(),
        )
        body = {
            "name": "pages/a.html",
            "content": "PGgxPng=",
            "encoding": "base64",
            "overwrite": False,
            "artifact": False,
            "artifactManifest": {"kind": "html"},
            "versionLabel": "v1",
            "versionPrompt": "od-secret",
            "parentVersionId": "v0",
            "versionSource": "ai",
            "source": "manual",
        }
        response = http.post(
            "/v1/od/projects/p1/files", json=body, headers=DEVICE_HEADERS
        )
        assert response.status_code == 200, response.text
        assert response.json() == {
            "file": {"name": "pages/a.html"},
            "version": {"id": "v1", "prompt": "[redacted]"},
            "versionWarning": {"message": "lost [redacted]"},
        }
        assert len(state.requests) == 1
        request = state.requests[0]
        assert (request["method"], request["path"]) == ("POST", "/api/projects/p1/files")
        assert json.loads(request["body"]) == body
        _assert_daemon_credentials(request)

        optional = {"name": "a.txt", "content": "x", "versionPrompt": None, "versionLabel": None, "parentVersionId": None}
        assert http.post("/v1/od/projects/p1/files", json=optional).status_code == 200
        assert json.loads(state.requests[-1]["body"]) == {"name": "a.txt", "content": "x"}

        before = len(state.requests)
        invalid = [
            {},
            {"name": "a.txt"},
            {"name": "../escape.txt", "content": "x"},
            {"name": "/abs.txt", "content": "x"},
            {"name": "a.txt", "content": "x", "encoding": "utf16"},
            {"name": "a.txt", "content": "x", "overwrite": "no"},
            {"name": "a.txt", "content": "x", "artifact": 1},
            {"name": "a.txt", "content": "x", "artifactManifest": []},
            {"name": "a.txt", "content": "x", "versionLabel": "x" * 513},
            {"name": "a.txt", "content": "x", "versionPrompt": "x" * 16385},
            {"name": "a.txt", "content": "x", "parentVersionId": "bad id"},
            {"name": "a.txt", "content": "x", "versionSource": "sync"},
            {"name": "a.txt", "content": "x", "extra": 1},
        ]
        for body in invalid:
            response = http.post("/v1/od/projects/p1/files", json=body)
            assert response.status_code == 400, (body, response.text)
            assert response.json()["error"]["code"] == "invalid_request"
        too_large = http.post(
            "/v1/od/projects/p1/files",
            content=json.dumps({"name": "a.txt", "content": "x" * (1024 * 1024)}).encode(),
            headers={"content-type": "application/json"},
        )
        assert too_large.status_code == 413, too_large.text
        assert too_large.json()["error"]["code"] == "payload_too_large"
        assert len(state.requests) == before
    finally:
        http.__exit__(None, None, None)


def test_project_file_multipart_write_spools_and_cleans_up(
    daemon: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch  # noqa: F811
) -> None:
    state, url, app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("POST", "/api/projects/p1/files")] = (
            200,
            {"content-type": "application/json"},
            json.dumps({"file": {"name": "assets/hero.txt"}}).encode(),
        )
        response = http.post(
            "/v1/od/projects/p1/files",
            data={"name": "assets/hero.txt", "versionSource": "manual"},
            files={"file": ("hero.txt", b"hello-upload", "text/plain")},
            headers=DEVICE_HEADERS,
        )
        assert response.status_code == 200, response.text
        assert response.json() == {"file": {"name": "assets/hero.txt"}}
        assert len(state.requests) == 1
        request = state.requests[0]
        assert request["headers"]["content-type"].startswith("multipart/form-data")
        assert request["body"].index(b'name="name"') < request["body"].index(b'name="file"')
        assert b"assets/hero.txt" in request["body"]
        assert b"hello-upload" in request["body"]
        _assert_daemon_credentials(request)
        tmp = app.state.data_dir / "tmp"
        assert not list(tmp.iterdir())

        before = len(state.requests)
        bad_name = http.post(
            "/v1/od/projects/p1/files",
            data={"name": "../escape.txt"},
            files={"file": ("hero.txt", b"x", "text/plain")},
        )
        assert bad_name.status_code == 400, bad_name.text
        extra_field = http.post(
            "/v1/od/projects/p1/files",
            data={"unknown": "x"},
            files={"file": ("hero.txt", b"x", "text/plain")},
        )
        assert extra_field.status_code == 400, extra_field.text
        two_files = http.post(
            "/v1/od/projects/p1/files",
            files=[("file", ("a.txt", b"a", "text/plain")), ("file", ("b.txt", b"b", "text/plain"))],
        )
        assert two_files.status_code == 400, two_files.text
        missing_file = http.post(
            "/v1/od/projects/p1/files", data={"name": "a.txt"}
        )
        assert missing_file.status_code == 400, missing_file.text
        monkeypatch.setattr(od, "_MAX_SINGLE_FILE_BYTES", 8)
        too_big = http.post(
            "/v1/od/projects/p1/files",
            files={"file": ("big.txt", b"x" * 16, "text/plain")},
        )
        assert too_big.status_code == 413, too_big.text
        assert too_big.json()["error"]["code"] == "payload_too_large"
        assert len(state.requests) == before
        assert not list(tmp.iterdir())
    finally:
        http.__exit__(None, None, None)


def test_project_file_raw_read_streams_sandboxed_and_capped(
    daemon: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        markup = b"<!doctype html><html><body>raw</body></html>"
        state.replies[("GET", "/api/projects/p1/files/pages/a%20b.html")] = (
            200,
            {
                "content-type": "text/html; charset=utf-8",
                "content-disposition": 'inline; filename="a b.html"',
                "set-cookie": "daemon=leak",
            },
            markup,
        )
        response = http.get("/v1/od/projects/p1/files/pages/a%20b.html", headers=DEVICE_HEADERS)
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
        assert state.requests[-1]["path"] == "/api/projects/p1/files/pages/a%20b.html"
        _assert_daemon_credentials(state.requests[-1])

        refused = http.get("/v1/od/projects/p1/files/pages/a%20b.html?x=1")
        assert refused.status_code == 400

        state.replies[("GET", "/api/projects/p1/files/big.bin")] = (
            200,
            {"content-type": "application/octet-stream"},
            b"x" * 16,
        )
        monkeypatch.setattr(od, "_MAX_PROJECT_FILE_BYTES", 8)
        capped = http.get("/v1/od/projects/p1/files/big.bin")
        assert capped.status_code == 413, capped.text
        assert capped.json()["error"]["code"] == "payload_too_large"

        encoded = http.get("/v1/od/projects/p1/files/pages/%2e%2e/secret.txt")
        assert encoded.status_code == 400
        assert encoded.json()["error"]["code"] == "invalid_request"
    finally:
        http.__exit__(None, None, None)


def test_text_preview_query_rules_and_scrub(daemon: Any, tmp_path: Path) -> None:  # noqa: F811
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("GET", "/api/projects/p1/text-preview/docs/a.md")] = (
            200,
            {"content-type": "application/json"},
            json.dumps(
                {
                    "text": (
                        "hi /home/user/project/index.html od-secret "
                        f"{url}/api/projects/p1/raw/x?token=abc"
                    ),
                    "truncated": False,
                    "size": 2,
                    "limit": 2048,
                    "mime": "text/markdown",
                    "kind": "text",
                    "poweredPreview": {"required": False, "scannedBytes": 0, "complete": True},
                }
            ).encode(),
        )
        response = http.get(
            "/v1/od/projects/p1/text-preview/docs/a.md?limit=2048&cacheBust=123",
            headers=DEVICE_HEADERS,
        )
        assert response.status_code == 200, response.text
        assert response.json()["text"] == (
            "hi /home/user/project/index.html [redacted] [redacted]"
        )
        assert state.requests[-1]["path"] == "/api/projects/p1/text-preview/docs/a.md?limit=2048"
        _assert_daemon_credentials(state.requests[-1])
        before = len(state.requests)
        for query in (
            "limit=1023",
            "limit=524289",
            "limit=abc",
            "limit=",
            "cacheBust=abc",
            "cacheBust=-1",
            "other=1",
        ):
            refused = http.get(f"/v1/od/projects/p1/text-preview/docs/a.md?{query}")
            assert refused.status_code == 400, (query, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"
        assert len(state.requests) == before
    finally:
        http.__exit__(None, None, None)


def test_project_upload_multipart_forwards_dir_before_files(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("POST", "/api/projects/p1/upload")] = (
            200,
            {"content-type": "application/json"},
            json.dumps(
                {
                    "files": [
                        {
                            "name": "media/a.txt",
                            "path": "media/a.txt",
                            "size": 2,
                            "mtime": 1,
                            "originalName": "a.txt",
                            "localPath": "/srv/p1/media/a.txt",
                        }
                    ]
                }
            ).encode(),
        )
        response = http.post(
            "/v1/od/projects/p1/upload",
            data={"dir": "media"},
            files=[
                ("files", ("a.txt", b"aa", "text/plain")),
                ("files", ("b.txt", b"bb", "text/plain")),
            ],
            headers=DEVICE_HEADERS,
        )
        assert response.status_code == 200, response.text
        assert response.json() == {
            "files": [
                {
                    "name": "media/a.txt",
                    "path": "media/a.txt",
                    "size": 2,
                    "mtime": 1,
                    "originalName": "a.txt",
                }
            ]
        }
        assert len(state.requests) == 1
        request = state.requests[0]
        assert request["path"] == "/api/projects/p1/upload"
        assert request["headers"]["content-type"].startswith("multipart/form-data")
        body = request["body"]
        assert body.index(b'name="dir"') < body.index(b'name="files"')
        assert body.count(b'name="files"') == 2
        assert b"aa" in body and b"bb" in body
        _assert_daemon_credentials(request)
        tmp = app.state.data_dir / "tmp"
        assert not list(tmp.iterdir())

        before = len(state.requests)
        thirteen = [("files", (f"f{i}.txt", b"x", "text/plain")) for i in range(13)]
        too_many = http.post("/v1/od/projects/p1/upload", files=thirteen)
        assert too_many.status_code == 400, too_many.text
        bad_dir = http.post(
            "/v1/od/projects/p1/upload",
            data={"dir": "../escape"},
            files=[("files", ("a.txt", b"x", "text/plain"))],
        )
        assert bad_dir.status_code == 400, bad_dir.text
        no_files = http.post("/v1/od/projects/p1/upload", data={"dir": "media"})
        assert no_files.status_code == 400, no_files.text
        not_multipart = http.post("/v1/od/projects/p1/upload", json={})
        assert not_multipart.status_code == 400, not_multipart.text
        unknown = http.post(
            "/v1/od/projects/p1/upload",
            data={"extra": "1"},
            files=[("files", ("a.txt", b"x", "text/plain"))],
        )
        assert unknown.status_code == 400, unknown.text
        assert len(state.requests) == before
        assert not list(tmp.iterdir())
    finally:
        http.__exit__(None, None, None)


def test_archive_batch_streams_zip_and_validates_files(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("POST", "/api/projects/p1/archive/batch")] = (
            200,
            {
                "content-type": "application/zip",
                "content-disposition": 'attachment; filename="deck.zip"',
                "set-cookie": "daemon=leak",
                "x-internal": "secret",
            },
            b"PK\x03\x04zip",
        )
        body = {"files": ["index.html", "pages/a b.html"]}
        response = http.post(
            "/v1/od/projects/p1/archive/batch", json=body, headers=DEVICE_HEADERS
        )
        assert response.status_code == 200, response.text
        assert response.content == b"PK\x03\x04zip"
        assert response.headers["content-type"] == "application/zip"
        assert response.headers["content-disposition"] == 'attachment; filename="deck.zip"'
        assert "content-security-policy" not in response.headers
        for name in ("set-cookie", "x-internal"):
            assert name not in response.headers
        request = state.requests[-1]
        assert request["path"] == "/api/projects/p1/archive/batch"
        assert json.loads(request["body"]) == body
        _assert_daemon_credentials(request)

        before = len(state.requests)
        for invalid in (
            {"files": []},
            {"files": "index.html"},
            {"files": [1]},
            {"files": ["../escape.html"]},
            {"files": ["/abs.html"]},
            {"files": ["index.html"], "extra": 1},
            {},
        ):
            refused = http.post("/v1/od/projects/p1/archive/batch", json=invalid)
            assert refused.status_code == 400, (invalid, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"
        assert len(state.requests) == before

        state.replies[("POST", "/api/projects/p1/archive/batch")] = (
            404,
            {"content-type": "application/json"},
            b'{"error":{"code":"FILE_NOT_FOUND","message":"file not found at /srv/p1/x"}}',
        )
        missing = http.post(
            "/v1/od/projects/p1/archive/batch", json={"files": ["missing.txt"]}
        )
        assert missing.status_code == 404, missing.text
        assert missing.json()["error"]["code"] == "not_found"
        assert "/srv/" not in missing.text
    finally:
        http.__exit__(None, None, None)


def test_file_versions_and_restore_validate_params_and_body(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("GET", "/api/projects/p1/files/index.html/versions")] = (
            200,
            {"content-type": "application/json"},
            json.dumps({"file": {"name": "index.html"}, "versions": []}).encode(),
        )
        listed = http.get(
            "/v1/od/projects/p1/files/index.html/versions?bootstrap=0",
            headers=DEVICE_HEADERS,
        )
        assert listed.status_code == 200, listed.text
        assert state.requests[-1]["path"] == (
            "/api/projects/p1/files/index.html/versions?bootstrap=0"
        )
        _assert_daemon_credentials(state.requests[-1])
        before = len(state.requests)
        for query in ("bootstrap=2", "bootstrap=true", "x=1"):
            refused = http.get(f"/v1/od/projects/p1/files/index.html/versions?{query}")
            assert refused.status_code == 400, (query, refused.text)
        assert len(state.requests) == before

        state.replies[("GET", "/api/projects/p1/files/index.html/versions/v1")] = (
            200,
            {"content-type": "application/json"},
            json.dumps(
                {
                    "version": {"id": "v1", "localPath": "/srv/p1/x"},
                    "content": "od-secret /home/user/project/index.html",
                }
            ).encode(),
        )
        version = http.get(
            "/v1/od/projects/p1/files/index.html/versions/v1", headers=DEVICE_HEADERS
        )
        assert version.status_code == 200, version.text
        assert version.json() == {
            "version": {"id": "v1"},
            "content": "[redacted] /home/user/project/index.html",
        }
        assert state.requests[-1]["path"] == (
            "/api/projects/p1/files/index.html/versions/v1"
        )
        bad_version = http.get("/v1/od/projects/p1/files/index.html/versions/v1.2")
        assert bad_version.status_code == 400, bad_version.text
        assert bad_version.json()["error"]["code"] == "invalid_request"

        state.replies[("POST", "/api/projects/p1/files/index.html/versions/v1/restore")] = (
            200,
            {"content-type": "application/json"},
            json.dumps({"file": {"name": "index.html"}, "version": {"id": "v2"}}).encode(),
        )
        restored = http.post(
            "/v1/od/projects/p1/files/index.html/versions/v1/restore",
            json={"prompt": "  retry  "},
            headers=DEVICE_HEADERS,
        )
        assert restored.status_code == 200, restored.text
        assert json.loads(state.requests[-1]["body"]) == {"prompt": "retry"}
        empty = http.post("/v1/od/projects/p1/files/index.html/versions/v1/restore")
        assert empty.status_code == 200, empty.text
        assert json.loads(state.requests[-1]["body"]) == {}

        before = len(state.requests)
        invalid = [
            {"prompt": "x" * 2049},
            {"prompt": 5},
            {"prompt": "ok", "extra": 1},
        ]
        for body in invalid:
            response = http.post(
                "/v1/od/projects/p1/files/index.html/versions/v1/restore", json=body
            )
            assert response.status_code == 400, (body, response.text)
        bad_restore = http.post(
            "/v1/od/projects/p1/files/index.html/versions/bad.id/restore", json={}
        )
        assert bad_restore.status_code == 400
        assert len(state.requests) == before
    finally:
        http.__exit__(None, None, None)


def test_tabs_get_put_validation_and_legacy_plain_error(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        tabs_state = {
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
            "hasSavedState": True,
        }
        state.replies[("GET", "/api/projects/p1/tabs")] = (
            200,
            {"content-type": "application/json"},
            json.dumps(tabs_state).encode(),
        )
        state.replies[("PUT", "/api/projects/p1/tabs")] = (
            200,
            {"content-type": "application/json"},
            json.dumps({**tabs_state, "localPath": "/srv/p1/x"}).encode(),
        )
        fetched = http.get("/v1/od/projects/p1/tabs", headers=DEVICE_HEADERS)
        assert fetched.status_code == 200, fetched.text
        assert fetched.json() == tabs_state
        body = {
            "tabs": ["index.html", "pages/a.html"],
            "active": "index.html",
            "browserTabs": tabs_state["browserTabs"],
        }
        updated = http.put("/v1/od/projects/p1/tabs", json=body, headers=DEVICE_HEADERS)
        assert updated.status_code == 200, updated.text
        assert updated.json() == tabs_state
        request = state.requests[-1]
        assert (request["method"], request["path"]) == ("PUT", "/api/projects/p1/tabs")
        assert json.loads(request["body"]) == body
        _assert_daemon_credentials(request)

        before = len(state.requests)
        invalid = [
            {"tabs": "index.html"},
            {"tabs": [1]},
            {"tabs": [f"f{i}" for i in range(65)]},
            {"tabs": ["/etc/passwd"]},
            {"tabs": ["C:\\secret"]},
            {"tabs": ["../escape"]},
            {"tabs": ["bad\nname"]},
            {"tabs": ["https://example.com/x"]},
            {"active": 5},
            {"browserTabs": {}},
            {"browserTabs": [{"id": "t", "label": "l"}] * 33},
            {"browserTabs": [{"id": "t", "label": "l", "url": "javascript:alert(1)"}]},
            {"browserTabs": [{"id": "t", "label": "l", "iconUrl": "data:image/png;base64,AA"}]},
            {"browserTabs": [{"id": "t", "label": "l", "extra": 1}]},
            {"tab": []},
        ]
        for body in invalid:
            refused = http.put("/v1/od/projects/p1/tabs", json=body)
            assert refused.status_code == 400, (body, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"
        refused_query = http.get("/v1/od/projects/p1/tabs?x=1")
        assert refused_query.status_code == 400
        assert len(state.requests) == before

        state.replies[("GET", "/api/projects/p1/tabs")] = (
            404,
            {"content-type": "application/json"},
            b'{"error":"project not found at /srv/p1/x"}',
        )
        missing = http.get("/v1/od/projects/p1/tabs")
        assert missing.status_code == 404, missing.text
        assert missing.json()["error"]["code"] == "not_found"
        assert missing.json()["error"]["message"] == "project not found at [path]"

        state.replies[("PUT", "/api/projects/p1/tabs")] = (
            400,
            {"content-type": "application/json"},
            b'{"error":"tabs must be string[]"}',
        )
        legacy = http.put("/v1/od/projects/p1/tabs", json={"tabs": ["index.html"]})
        assert legacy.status_code == 400, legacy.text
        assert legacy.json()["error"]["code"] == "invalid_request"
        assert legacy.json()["error"]["message"] == "tabs must be string[]"
    finally:
        http.__exit__(None, None, None)


def test_project_events_sse_scrubs_and_ignores_cursor(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("GET", "/api/projects/p1/events")] = (
            200,
            {"content-type": "text/event-stream; charset=utf-8", "x-internal": "secret"},
            (
                b'event: ready\ndata: {"projectId":"p1"}\n\n'
                b'event: file-changed\ndata: {"type":"file-changed","path":"/srv/p1/x",'
                b'"baseDir":"/srv/p1","note":"od-secret"}\n\n'
            ),
        )
        response = http.get(
            "/v1/od/projects/p1/events",
            headers={**DEVICE_HEADERS, "Last-Event-ID": "7"},
        )
        assert response.status_code == 200, response.text
        assert response.headers["content-type"].startswith("text/event-stream")
        assert "x-internal" not in response.headers
        assert "event: ready" in response.text
        assert "/srv/" not in response.text
        assert "od-secret" not in response.text
        assert "baseDir" not in response.text
        request = state.requests[-1]
        assert request["path"] == "/api/projects/p1/events"
        assert request["headers"]["accept"] == "text/event-stream"
        assert "last-event-id" not in request["headers"]
        _assert_daemon_credentials(request)

        before = len(state.requests)
        refused_query = http.get("/v1/od/projects/p1/events?x=1")
        assert refused_query.status_code == 400
        refused_body = http.request("GET", "/v1/od/projects/p1/events", content=b"{}")
        assert refused_body.status_code == 400
        assert len(state.requests) == before
    finally:
        http.__exit__(None, None, None)


def test_conversation_create_patch_delete_validation(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("POST", "/api/projects/p1/conversations")] = (
            200,
            {"content-type": "application/json"},
            json.dumps({"conversation": {"id": "c1", "title": "Chat", "localPath": "/srv/x"}}).encode(),
        )
        body = {
            "title": "Chat",
            "sessionMode": "chat",
            "seedFromConversationId": "c0",
            "forkAfterMessageId": "m0",
            "seedMessages": [{"id": "m1", "role": "user", "content": "hi"}],
            "forkFallbackMessage": {"id": "m2", "role": "user", "content": "fallback"},
            "forkFallbackPredecessorMessageId": None,
        }
        created = http.post(
            "/v1/od/projects/p1/conversations", json=body, headers=DEVICE_HEADERS
        )
        assert created.status_code == 200, created.text
        assert created.json() == {"conversation": {"id": "c1", "title": "Chat"}}
        request = state.requests[-1]
        assert (request["method"], request["path"]) == (
            "POST",
            "/api/projects/p1/conversations",
        )
        assert json.loads(request["body"]) == body
        _assert_daemon_credentials(request)

        before = len(state.requests)
        invalid = [
            {"sessionMode": "bogus"},
            {"title": "x" * 401},
            {"seedMessages": [{}] * 201},
            {"seedMessages": ["x"]},
            {"seedFromConversationId": "../x"},
            {"forkAfterMessageId": ".."},
            {"forkFallbackMessage": {"id": "m2", "role": "user"}},
            {"forkFallbackMessage": {"id": "m2", "role": "user", "content": "x", "extra": 1}},
            {"forkFallbackPredecessorMessageId": "bad id"},
            {"extra": 1},
        ]
        for invalid_body in invalid:
            refused = http.post("/v1/od/projects/p1/conversations", json=invalid_body)
            assert refused.status_code == 400, (invalid_body, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"
        assert len(state.requests) == before

        state.replies[("PATCH", "/api/projects/p1/conversations/c1")] = (
            200,
            {"content-type": "application/json"},
            json.dumps({"conversation": {"id": "c1", "title": None, "sessionMode": "plan"}}).encode(),
        )
        patched = http.patch(
            "/v1/od/projects/p1/conversations/c1",
            json={"title": None, "sessionMode": "plan"},
            headers=DEVICE_HEADERS,
        )
        assert patched.status_code == 200, patched.text
        assert json.loads(state.requests[-1]["body"]) == {"title": None, "sessionMode": "plan"}
        before = len(state.requests)
        for invalid_body in (
            {},
            {"title": "x" * 401},
            {"sessionMode": "bogus"},
            {"title": "ok", "extra": 1},
        ):
            refused = http.patch("/v1/od/projects/p1/conversations/c1", json=invalid_body)
            assert refused.status_code == 400, (invalid_body, refused.text)
        bad_cid = http.patch("/v1/od/projects/p1/conversations/bad%20id", json={"title": "ok"})
        assert bad_cid.status_code == 400, bad_cid.text
        assert len(state.requests) == before

        state.replies[("DELETE", "/api/projects/p1/conversations/c1")] = (
            200,
            {"content-type": "application/json"},
            b'{"ok":true}',
        )
        deleted = http.delete(
            "/v1/od/projects/p1/conversations/c1", headers=DEVICE_HEADERS
        )
        assert deleted.status_code == 200, deleted.text
        assert deleted.json() == {"ok": True}
        assert state.requests[-1]["body"] == b""
        refused_body = http.request(
            "DELETE",
            "/v1/od/projects/p1/conversations/c1",
            content=b"{}",
            headers={"content-type": "application/json"},
        )
        assert refused_body.status_code == 400
        refused_query = http.delete("/v1/od/projects/p1/conversations/c1?x=1")
        assert refused_query.status_code == 400
    finally:
        http.__exit__(None, None, None)


def test_conversation_messages_json_and_ndjson_stream(
    daemon: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        upstream = "/api/projects/p1/conversations/c1/messages"
        state.replies[("GET", upstream)] = (
            200,
            {"content-type": "application/json"},
            json.dumps(
                {
                    "messages": [
                        {
                            "id": "m1",
                            "content": (
                                "hi /home/user/project/index.html od-secret "
                                f"{url}/api/projects/p1/raw/x?token=abc"
                            ),
                            "events": [
                                {
                                    "kind": "tool",
                                    "text": "/home/user/project/index.html",
                                    "baseDir": "/srv/p1/x",
                                }
                            ],
                            "localPath": "/srv/p1/x",
                            "done_key": {"key": "secret"},
                        }
                    ]
                }
            ).encode(),
        )
        listed = http.get(
            "/v1/od/projects/p1/conversations/c1/messages", headers=DEVICE_HEADERS
        )
        assert listed.status_code == 200, listed.text
        assert listed.json() == {
            "messages": [
                {
                    "id": "m1",
                    "content": "hi /home/user/project/index.html [redacted] [redacted]",
                    "events": [
                        {
                            "kind": "tool",
                            "text": "/home/user/project/index.html",
                        }
                    ],
                    "done_key": {"key": "[redacted]"},
                }
            ]
        }
        assert state.requests[-1]["headers"]["accept"] == "application/json"
        _assert_daemon_credentials(state.requests[-1])

        state.replies[("GET", upstream)] = (
            200,
            {"content-type": "application/x-ndjson; charset=utf-8", "set-cookie": "leak"},
            (
                b"{\"type\":\"message\",\"message\":{\"id\":\"m1\",\"localPath\":\"/srv/p1/x\","
                b"\"note\":\"od-secret\",\"content\":\"see /home/user/project/index.html\","
                b"\"events\":[{\"kind\":\"text\",\"text\":\"/home/user/project/index.html\"}],"
                b"\"accessToken\":\"daemon-access\"}}\n"
                b"{\"type\":\"end\",\"count\":1}\n"
            ),
        )
        streamed = http.get(
            "/v1/od/projects/p1/conversations/c1/messages",
            headers={**DEVICE_HEADERS, "Accept": "application/x-ndjson"},
        )
        assert streamed.status_code == 200, streamed.text
        assert streamed.headers["content-type"].startswith("application/x-ndjson")
        assert "set-cookie" not in streamed.headers
        assert state.requests[-1]["headers"]["accept"] == "application/x-ndjson"
        lines = [json.loads(line) for line in streamed.text.splitlines() if line]
        assert lines == [
            {
                "type": "message",
                "message": {
                    "id": "m1",
                    "note": "[redacted]",
                    "content": "see /home/user/project/index.html",
                    "events": [
                        {"kind": "text", "text": "/home/user/project/index.html"}
                    ],
                    "accessToken": "[redacted]",
                },
            },
            {"type": "end", "count": 1},
        ]

        before = len(state.requests)
        refused_query = http.get(
            "/v1/od/projects/p1/conversations/c1/messages?x=1"
        )
        assert refused_query.status_code == 400
        bad_cid = http.get("/v1/od/projects/p1/conversations/bad%20id/messages")
        assert bad_cid.status_code == 400
        assert len(state.requests) == before

        state.replies[("GET", upstream)] = (
            200,
            {"content-type": "application/x-ndjson"},
            b'{"type":"end","count":0}',
        )
        trailing = http.get(
            "/v1/od/projects/p1/conversations/c1/messages",
            headers={"Accept": "application/x-ndjson"},
        )
        assert trailing.status_code == 200, trailing.text
        assert json.loads(trailing.text) == {"type": "end", "count": 0}

        state.replies[("GET", upstream)] = (
            200,
            {"content-type": "application/x-ndjson"},
            b'{"type":"message","message":{"id":"m1","note":"x"}}\n{"type":"end","count":1}\n',
        )
        monkeypatch.setattr(od, "_MAX_MESSAGE_RECORD_BYTES", 20)
        capped = http.get(
            "/v1/od/projects/p1/conversations/c1/messages",
            headers={"Accept": "application/x-ndjson"},
        )
        assert capped.status_code == 200
        assert capped.content == b""
    finally:
        http.__exit__(None, None, None)


def test_content_fields_keep_path_like_text_but_strip_secrets_and_daemon_urls(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        content = (
            "Open /home/user/project/index.html; "
            f"secret od-secret; signed {url}/api/projects/p1/raw/index.html?sig=abc"
        )
        expected = (
            "Open /home/user/project/index.html; secret [redacted]; signed [redacted]"
        )
        state.replies[("GET", "/api/projects/p1/text-preview/index.html")] = (
            200,
            {"content-type": "application/json"},
            json.dumps({"text": content, "size": len(content)}).encode(),
        )
        preview = http.get(
            "/v1/od/projects/p1/text-preview/index.html",
            headers={**DEVICE_HEADERS, "Authorization": "Bearer device-token"},
        )
        assert preview.status_code == 200, preview.text
        assert preview.json()["text"] == expected

        state.replies[("GET", "/api/projects/p1/conversations/c1/messages")] = (
            200,
            {"content-type": "application/json"},
            json.dumps({"messages": [{"id": "m1", "content": content}]}).encode(),
        )
        messages = http.get(
            "/v1/od/projects/p1/conversations/c1/messages",
            headers=DEVICE_HEADERS,
        )
        assert messages.status_code == 200, messages.text
        assert messages.json() == {"messages": [{"id": "m1", "content": expected}]}
    finally:
        http.__exit__(None, None, None)


def test_save_message_validation_and_forwarding(
    daemon: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        upstream = "/api/projects/p1/conversations/c1/messages/m1"
        state.replies[("PUT", upstream)] = (
            200,
            {"content-type": "application/json"},
            json.dumps(
                {
                    "message": {
                        "id": "m1",
                        "content": (
                            "hello /home/user/project/index.html od-secret "
                            f"{url}/api/projects/p1/raw/x?token=abc"
                        ),
                        "events": [
                            {"kind": "text", "text": "/home/user/project/index.html"}
                        ],
                        "localPath": "/srv/x",
                    }
                }
            ).encode(),
        )
        body = {
            "id": "m1",
            "role": "assistant",
            "content": "hello",
            "events": [{"kind": "text", "text": "hi"}],
            "createdAt": 123,
            "producedFiles": [{"name": "index.html", "path": "index.html"}],
            "preTurnFileNames": ["index.html"],
            "telemetryFinalized": True,
        }
        saved = http.put(
            "/v1/od/projects/p1/conversations/c1/messages/m1",
            json=body,
            headers=DEVICE_HEADERS,
        )
        assert saved.status_code == 200, saved.text
        assert saved.json() == {
            "message": {
                "id": "m1",
                "content": "hello /home/user/project/index.html [redacted] [redacted]",
                "events": [{"kind": "text", "text": "/home/user/project/index.html"}],
            }
        }
        request = state.requests[-1]
        assert (request["method"], request["path"]) == ("PUT", upstream)
        assert json.loads(request["body"]) == body
        _assert_daemon_credentials(request)

        before = len(state.requests)
        invalid = [
            {"id": "m2", "role": "user", "content": "hi"},
            {"role": "user", "content": "hi", "projectId": "p1"},
            {"role": "system", "content": "hi"},
            {"role": "user", "content": 5},
            {"role": "user", "content": "hi", "events": "bad"},
            {"role": "user", "content": "hi", "sessionMode": "bogus"},
            {"role": "user", "content": "hi", "producedFiles": [{"name": "../x"}]},
            {"role": "user", "content": "hi", "preTurnFileNames": ["/etc/passwd"]},
            {"role": "user", "content": "hi", "agentId": "../x"},
            {"role": "user", "content": "hi", "runId": "a/b"},
            {"role": "user", "content": "hi", "events": [1]},
        ]
        for invalid_body in invalid:
            refused = http.put(
                "/v1/od/projects/p1/conversations/c1/messages/m1", json=invalid_body
            )
            assert refused.status_code == 400, (invalid_body, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"
        monkeypatch.setattr(od, "_MAX_MESSAGE_EVENTS", 2)
        too_many = http.put(
            "/v1/od/projects/p1/conversations/c1/messages/m1",
            json={"role": "user", "content": "hi", "events": [{}, {}, {}]},
        )
        assert too_many.status_code == 400, too_many.text
        bad_mid = http.put(
            "/v1/od/projects/p1/conversations/c1/messages/bad%20id",
            json={"role": "user", "content": "hi"},
        )
        assert bad_mid.status_code == 400, bad_mid.text
        too_large = http.put(
            "/v1/od/projects/p1/conversations/c1/messages/m1",
            content=json.dumps({"role": "user", "content": "x" * (1024 * 1024)}).encode(),
            headers={"content-type": "application/json"},
        )
        assert too_large.status_code == 413, too_large.text
        assert len(state.requests) == before
    finally:
        http.__exit__(None, None, None)


def test_run_feedback_validation_and_conflict_context(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("POST", "/api/runs/r1/feedback")] = (
            202,
            {"content-type": "application/json"},
            b'{"status":"skipped_no_sink"}',
        )
        body = {
            "rating": "positive",
            "reasonCodes": ["other", "other", "matched_request"],
            "hasCustomReason": True,
            "customReason": "nice",
        }
        response = http.post(
            "/v1/od/runs/r1/feedback", json=body, headers=DEVICE_HEADERS
        )
        assert response.status_code == 202, response.text
        assert response.json() == {"status": "skipped_no_sink"}
        request = state.requests[-1]
        assert (request["method"], request["path"]) == ("POST", "/api/runs/r1/feedback")
        assert json.loads(request["body"]) == {
            "rating": "positive",
            "reasonCodes": ["other", "matched_request"],
            "hasCustomReason": True,
            "customReason": "nice",
        }
        _assert_daemon_credentials(request)

        before = len(state.requests)
        for key in ("projectId", "conversationId", "assistantMessageId"):
            refused = http.post(
                "/v1/od/runs/r1/feedback",
                json={"rating": "positive", key: None},
            )
            assert refused.status_code == 400, (key, refused.text)
            error = refused.json()["error"]
            assert error["code"] == "invalid_request"
            assert error["detail"]["daemonCode"] == "INVALID_FEEDBACK_CONTEXT"
        for invalid in (
            {"rating": "meh"},
            {"rating": "positive", "reasonCodes": ["unknown"]},
            {"rating": "positive", "reasonCodes": ["other"] * 17},
            {"rating": "positive", "hasCustomReason": "yes"},
            {"rating": "positive", "customReason": "x" * 2001},
            {"rating": "positive", "extra": 1},
        ):
            refused = http.post("/v1/od/runs/r1/feedback", json=invalid)
            assert refused.status_code == 400, (invalid, refused.text)
        missing_body = http.post("/v1/od/runs/r1/feedback")
        assert missing_body.status_code == 400
        bad_run = http.post(
            "/v1/od/runs/bad%20id/feedback", json={"rating": "positive"}
        )
        assert bad_run.status_code == 400
        assert len(state.requests) == before
    finally:
        http.__exit__(None, None, None)


def test_run_steer_validation_and_409_daemon_code(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("POST", "/api/runs/r1/steer")] = (
            200,
            {"content-type": "application/json"},
            b'{"ok":true,"delivered":true,"messageId":"m1","run":{"id":"r1"}}',
        )
        response = http.post(
            "/v1/od/runs/r1/steer", json={"text": "  do it  "}, headers=DEVICE_HEADERS
        )
        assert response.status_code == 200, response.text
        assert response.json()["delivered"] is True
        request = state.requests[-1]
        assert (request["method"], request["path"]) == ("POST", "/api/runs/r1/steer")
        assert json.loads(request["body"]) == {"text": "do it"}
        _assert_daemon_credentials(request)

        state.replies[("POST", "/api/runs/r1/steer")] = (
            409,
            {"content-type": "application/json"},
            b'{"error":{"code":"RUN_STEERING_CLOSED","message":"run already finished"}}',
        )
        conflict = http.post("/v1/od/runs/r1/steer", json={"text": "later"})
        assert conflict.status_code == 409, conflict.text
        error = conflict.json()["error"]
        assert error["code"] == "conflict"
        assert error["detail"]["daemonCode"] == "RUN_STEERING_CLOSED"
        assert error["message"] == "run already finished"

        before = len(state.requests)
        for invalid in (
            {"text": ""},
            {"text": "   "},
            {"text": "x" * 16385},
            {"text": 5},
            {"text": "ok", "extra": 1},
        ):
            refused = http.post("/v1/od/runs/r1/steer", json=invalid)
            assert refused.status_code == 400, (invalid, refused.text)
        missing_body = http.post("/v1/od/runs/r1/steer")
        assert missing_body.status_code == 400
        bad_run = http.post("/v1/od/runs/bad%20id/steer", json={"text": "hi"})
        assert bad_run.status_code == 400
        assert len(state.requests) == before
    finally:
        http.__exit__(None, None, None)


def test_run_notices_query_and_loopback_headers(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        state.replies[("GET", "/api/run-notices")] = (
            200,
            {"content-type": "application/json"},
            json.dumps(
                {
                    "epoch": "e1",
                    "latestSeq": 3,
                    "notices": [
                        {
                            "seq": 1,
                            "runId": "r1",
                            "projectId": "p1",
                            "projectName": "n",
                            "localPath": "/srv/p1/x",
                        }
                    ],
                }
            ).encode(),
        )
        response = http.get(
            "/v1/od/run-notices?after=2",
            headers={**DEVICE_HEADERS, "Host": "evil.example"},
        )
        assert response.status_code == 200, response.text
        assert response.json() == {
            "epoch": "e1",
            "latestSeq": 3,
            "notices": [
                {"seq": 1, "runId": "r1", "projectId": "p1", "projectName": "n"}
            ],
        }
        request = state.requests[-1]
        assert request["path"] == "/api/run-notices?after=2"
        assert request["headers"]["host"].startswith("127.0.0.1")
        assert "origin" not in request["headers"]
        _assert_daemon_credentials(request)

        before = len(state.requests)
        for query in ("after=-1", "after=1.5", "after=", "after=abc", "after=9007199254740992", "x=1"):
            refused = http.get(f"/v1/od/run-notices?{query}")
            assert refused.status_code == 400, (query, refused.text)
            assert refused.json()["error"]["code"] == "invalid_request"
        assert len(state.requests) == before
    finally:
        http.__exit__(None, None, None)


def test_critique_interrupt_validation_and_status_passthrough(
    daemon: Any, tmp_path: Path  # noqa: F811
) -> None:
    state, url, _app, http = _route_state(daemon, tmp_path)
    try:
        upstream = "/api/projects/p1/critique/run9/interrupt"
        state.replies[("POST", upstream)] = (
            202,
            {"content-type": "application/json"},
            b'{"runId":"run9","accepted":true,"prevStatus":"running"}',
        )
        response = http.post(
            "/v1/od/projects/p1/critique/run9/interrupt", headers=DEVICE_HEADERS
        )
        assert response.status_code == 202, response.text
        assert response.json()["accepted"] is True
        request = state.requests[-1]
        assert (request["method"], request["path"]) == ("POST", upstream)
        assert request["body"] == b""
        _assert_daemon_credentials(request)

        state.replies[("POST", upstream)] = (
            409,
            {"content-type": "application/json"},
            b'{"error":{"code":"CONFLICT","message":"run is already in terminal status: failed"}}',
        )
        conflict = http.post("/v1/od/projects/p1/critique/run9/interrupt")
        assert conflict.status_code == 409, conflict.text
        assert conflict.json()["error"]["code"] == "conflict"
        assert conflict.json()["error"]["detail"]["daemonCode"] == "CONFLICT"

        state.replies[("POST", upstream)] = (
            404,
            {"content-type": "application/json"},
            b'{"error":{"code":"NOT_FOUND","message":"critique run not found"}}',
        )
        missing = http.post("/v1/od/projects/p1/critique/run9/interrupt")
        assert missing.status_code == 404, missing.text
        assert missing.json()["error"]["code"] == "not_found"

        before = len(state.requests)
        body_refused = http.post(
            "/v1/od/projects/p1/critique/run9/interrupt", json={}
        )
        assert body_refused.status_code == 400
        query_refused = http.post("/v1/od/projects/p1/critique/run9/interrupt?x=1")
        assert query_refused.status_code == 400
        bad_run = http.post("/v1/od/projects/p1/critique/bad%20id/interrupt")
        assert bad_run.status_code == 400
        bad_project = http.post("/v1/od/projects/bad%20id/critique/run9/interrupt")
        assert bad_project.status_code == 400
        assert len(state.requests) == before
    finally:
        http.__exit__(None, None, None)


def test_figma_import_multipart_spools_truncates_and_rejects_url(
    daemon: Any, tmp_path: Path, monkeypatch: pytest.MonkeyPatch  # noqa: F811
) -> None:
    state, url, app, http = _route_state(daemon, tmp_path)
    try:
        result_payload = {
            "snapshotDir": "figma",
            "files": [f"figma/f{i}.json" for i in range(2005)],
            "inventory": {
                "decoded": True,
                "warnings": [f"w{i}" for i in range(250)],
                "colors": ["#fff"],
                "fonts": [],
            },
            "contextPath": "figma/DESIGN-context.md",
            "suggestedPrompt": "p" * 17000,
            "label": "logo.fig",
            "baseDir": "/srv/p1/figma",
        }
        state.replies[("POST", "/api/projects/p1/figma/import")] = (
            200,
            {"content-type": "application/json"},
            json.dumps(result_payload).encode(),
        )
        response = http.post(
            "/v1/od/projects/p1/figma/import",
            data={"notes": "keep spacing", "subdir": "custom"},
            files={"file": ("logo.fig", b"fig-bytes", "application/octet-stream")},
            headers=DEVICE_HEADERS,
        )
        assert response.status_code == 200, response.text
        result = response.json()
        assert len(result["files"]) == 2000
        assert len(result["inventory"]["warnings"]) == 200
        assert len(result["suggestedPrompt"]) == 16000
        assert "baseDir" not in result
        request = state.requests[-1]
        assert request["path"] == "/api/projects/p1/figma/import"
        body = request["body"]
        assert b'name="notes"' in body and b"keep spacing" in body
        assert b'name="file"' in body and b"fig-bytes" in body
        assert b"subdir" not in body
        _assert_daemon_credentials(request)
        tmp = app.state.data_dir / "tmp"
        assert not list(tmp.iterdir())

        before = len(state.requests)
        url_import = http.post(
            "/v1/od/projects/p1/figma/import",
            files={"figmaUrl": (None, "https://figma.com/file/x")},
        )
        assert url_import.status_code == 409, url_import.text
        assert url_import.json()["error"]["detail"]["daemonCode"] == (
            "FIGMA_URL_NEEDS_MIGRATION"
        )
        missing_file = http.post("/v1/od/projects/p1/figma/import", data={"notes": "x"})
        assert missing_file.status_code == 400, missing_file.text
        not_multipart = http.post("/v1/od/projects/p1/figma/import", json={})
        assert not_multipart.status_code == 400, not_multipart.text
        monkeypatch.setattr(od, "_MAX_FIGMA_BYTES", 8)
        too_big = http.post(
            "/v1/od/projects/p1/figma/import",
            files={"file": ("big.fig", b"x" * 16, "application/octet-stream")},
        )
        assert too_big.status_code == 413, too_big.text
        assert len(state.requests) == before
        assert not list(tmp.iterdir())
    finally:
        http.__exit__(None, None, None)
