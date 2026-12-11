"""Tests for the compact Open Design catalog projection.

The first group exercises :func:`opdgw.od_catalog.catalog_summary` directly.
The API group runs the real proxy routes against a small local daemon double so
the query handling, full-payload pass-through, detail routes and sanitization
are checked together.
"""

from __future__ import annotations

import json
import threading
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

import pytest
from starlette.applications import Starlette
from starlette.responses import JSONResponse
from starlette.testclient import TestClient

from opdgw import od
from opdgw.errors import GatewayError
from opdgw.od_catalog import catalog_summary

# ── Direct projection tests ─────────────────────────────────────────────────


def test_plugin_summary_is_flat_and_falls_back_to_the_manifest_description() -> None:
    payload = {
        "plugins": [
            {
                "id": "plugin-one",
                "name": "plugin-one",
                "title": "Plugin One",
                "category": "video",
                "source": "/home/user/plugins/plugin-one",
                "sourceKind": "bundled",
                "installed": True,
                "manifest": {
                    "description": "A useful plugin description.",
                    "nested": {"must": "not leak"},
                },
                "resolvedSource": "/home/user/src/plugin-one",
                "fsPath": "/fast/scratch/plugin-one",
                "accessToken": "secret-token",
            }
        ]
    }

    assert catalog_summary(payload, "plugins") == {
        "items": [
            {
                "id": "plugin-one",
                "name": "plugin-one",
                "title": "Plugin One",
                "summary": "A useful plugin description.",
                "category": "video",
                "source": "bundled",
                "installed": True,
            }
        ],
        "total": 1,
    }


def test_skill_summary_uses_the_description_and_omits_non_boolean_installed() -> None:
    payload = {
        "skills": [
            {
                "id": "motion-design",
                "name": "motion-design",
                "description": "Apply motion craft.",
                "category": "animation-motion",
                "source": "built-in",
                "body": "# SKILL.md body",
                "triggers": ["motion design"],
                "installed": "yes",
            }
        ]
    }

    assert catalog_summary(payload, "skills") == {
        "items": [
            {
                "id": "motion-design",
                "name": "motion-design",
                "summary": "Apply motion craft.",
                "category": "animation-motion",
                "source": "built-in",
            }
        ],
        "total": 1,
    }


def test_design_system_summary_prefers_summary_over_description() -> None:
    payload = {
        "designSystems": [
            {
                "id": "agentic",
                "title": "Agentic",
                "summary": "Curated Agentic design system.",
                "description": "Ignored fallback.",
                "category": "Themed & Unique",
                "source": "installed",
                "swatches": ["#000000"],
                "installed": False,
            }
        ]
    }

    assert catalog_summary(payload, "designSystems") == {
        "items": [
            {
                "id": "agentic",
                "title": "Agentic",
                "summary": "Curated Agentic design system.",
                "category": "Themed & Unique",
                "source": "installed",
                "installed": False,
            }
        ],
        "total": 1,
    }


def test_unwrapped_list_and_empty_catalog_are_accepted() -> None:
    assert catalog_summary([], "plugins") == {"items": [], "total": 0}
    assert catalog_summary([{"id": "only-id"}], "plugins") == {
        "items": [{"id": "only-id"}],
        "total": 1,
    }


def test_summary_is_compacted_and_paths_are_redacted() -> None:
    long_text = "word " * 100
    payload = {
        "plugins": [
            {
                "id": "p1",
                "summary": f"See /home/user/private/file.txt, file:///tmp/x and C:\\Users\\me\\a.json. {long_text}",
                "source": "/home/user/plugins/p1",
            },
            {"id": "p2", "manifest": {"description": "Nested /home/user/private/a"}},
        ]
    }

    items = catalog_summary(payload, "plugins")["items"]

    assert items[0]["summary"].startswith(
        "See [redacted], [redacted] and [redacted]"
    )
    assert len(items[0]["summary"]) == 280
    assert items[0]["summary"].endswith("…")
    assert "source" not in items[0]
    assert items[1]["summary"] == "Nested [redacted]"


@pytest.mark.parametrize(
    "payload",
    [
        None,
        "plugins",
        3,
        {},
        {"plugins": None},
        {"plugins": {}},
        {"plugins": ["not-a-record"]},
        {"plugins": [{}]},
        {"plugins": [{"id": 7}]},
        {"plugins": [{"id": "   "}]},
    ],
)
def test_invalid_upstream_shapes_raise_upstream_error(payload: Any) -> None:
    with pytest.raises(GatewayError) as caught:
        catalog_summary(payload, "plugins")
    assert caught.value.code == "upstream_error"
    assert caught.value.status == 502
    assert caught.value.retryable is True


def test_projection_never_returns_nested_values() -> None:
    item = catalog_summary(
        {
            "skills": [
                {
                    "id": "s1",
                    "name": {"en": "nested"},
                    "summary": {"en": "nested"},
                    "description": ["nested"],
                    "category": {"en": "nested"},
                    "source": {"kind": "nested"},
                    "installed": 1,
                    "manifest": "not-an-object",
                }
            ]
        },
        "skills",
    )["items"][0]

    assert item == {"id": "s1"}


# ── Local daemon double ─────────────────────────────────────────────────────

PLUGIN = {
    "id": "plugin-one",
    "title": "Plugin One",
    "sourceKind": "bundled",
    "source": "bundled",
    "manifest": {
        "description": "A compact plugin.",
        "tags": ["video"],
    },
    "capabilitiesGranted": ["prompt:inject"],
    "installedAt": 1_797_030_299_973,
}

SKILL = {
    "id": "motion-design",
    "name": "motion-design",
    "description": "Apply motion craft.",
    "category": "animation-motion",
    "source": "built-in",
    "triggers": ["motion design"],
    "hasBody": True,
}

DESIGN_SYSTEM = {
    "id": "agentic",
    "title": "Agentic",
    "summary": "Curated Agentic design system.",
    "category": "Themed & Unique",
    "source": "built-in",
    "swatches": ["#000000"],
    "isEditable": False,
}

DETAILS = {
    "/api/plugins/plugin-one": {
        **PLUGIN,
        "version": "0.1.0",
        "manifest": {**PLUGIN["manifest"], "version": "0.1.0"},
    },
    "/api/skills/motion-design": {
        **SKILL,
        "body": "# Motion design\n\nFull skill body.",
    },
    "/api/design-systems/agentic": {
        **DESIGN_SYSTEM,
        "body": "# Agentic\n\nFull design-system body.",
    },
}


class _DaemonState:
    def __init__(self) -> None:
        self.requests: list[dict[str, str]] = []
        self.plugins: list[dict[str, Any]] = [PLUGIN]
        self.skills: list[dict[str, Any]] = [SKILL]
        self.design_systems: list[dict[str, Any]] = [DESIGN_SYSTEM]
        self.url = ""


class _DaemonHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args: Any) -> None:
        return

    def _handle(self) -> None:
        parsed = urllib.parse.urlsplit(self.path)
        state: _DaemonState = self.server.state  # type: ignore[attr-defined]
        state.requests.append(
            {"method": self.command, "path": parsed.path, "query": parsed.query}
        )
        collections = {
            "/api/plugins": ("plugins", state.plugins),
            "/api/skills": ("skills", state.skills),
            "/api/design-systems": ("designSystems", state.design_systems),
        }
        payload: Any
        status = 200
        if parsed.path in collections:
            key, records = collections[parsed.path]
            payload = {key: records}
        elif parsed.path in DETAILS:
            payload = DETAILS[parsed.path]
        else:
            status = 404
            payload = {"error": {"code": "NOT_FOUND", "message": "nope"}}
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(body)))
        self.send_header("connection", "close")
        self.end_headers()
        self.wfile.write(body)

    do_GET = _handle


@pytest.fixture()
def daemon() -> Any:
    state = _DaemonState()
    server = ThreadingHTTPServer(("127.0.0.1", 0), _DaemonHandler)
    server.daemon_threads = True
    server.state = state  # type: ignore[attr-defined]
    state.url = f"http://127.0.0.1:{server.server_address[1]}"
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield state, state.url
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


def _client(daemon_url: str) -> TestClient:
    app = Starlette(routes=od.routes)
    app.state.od = od.OpenDesign(daemon_url, "od-secret")

    async def gateway_error(request: Any, exc: GatewayError) -> JSONResponse:
        return JSONResponse({"error": exc.body}, status_code=exc.status)

    app.add_exception_handler(GatewayError, gateway_error)
    return TestClient(app)


# ── API tests ───────────────────────────────────────────────────────────────


@pytest.mark.parametrize(
    ("gateway_path", "daemon_path", "expected"),
    [
        (
            "/v1/od/plugins?summary=1",
            "/api/plugins",
            {
                "items": [
                    {
                        "id": "plugin-one",
                        "title": "Plugin One",
                        "summary": "A compact plugin.",
                        "source": "bundled",
                    }
                ],
                "total": 1,
            },
        ),
        (
            "/v1/od/skills?summary=1",
            "/api/skills",
            {
                "items": [
                    {
                        "id": "motion-design",
                        "name": "motion-design",
                        "summary": "Apply motion craft.",
                        "category": "animation-motion",
                        "source": "built-in",
                    }
                ],
                "total": 1,
            },
        ),
        (
            "/v1/od/design-systems?summary=1",
            "/api/design-systems",
            {
                "items": [
                    {
                        "id": "agentic",
                        "title": "Agentic",
                        "summary": "Curated Agentic design system.",
                        "category": "Themed & Unique",
                        "source": "built-in",
                    }
                ],
                "total": 1,
            },
        ),
    ],
)
def test_summary_one_projects_each_catalog(
    daemon: Any,
    gateway_path: str,
    daemon_path: str,
    expected: dict[str, Any],
) -> None:
    state, url = daemon
    with _client(url) as http:
        response = http.get(gateway_path)

    assert response.status_code == 200, response.text
    assert response.json() == expected
    request = state.requests[-1]
    assert request["path"] == daemon_path
    assert "summary" not in request["query"]


@pytest.mark.parametrize(
    ("gateway_path", "daemon_path", "key", "expected"),
    [
        ("/v1/od/plugins", "/api/plugins", "plugins", PLUGIN),
        ("/v1/od/skills", "/api/skills", "skills", SKILL),
        (
            "/v1/od/design-systems",
            "/api/design-systems",
            "designSystems",
            DESIGN_SYSTEM,
        ),
    ],
)
@pytest.mark.parametrize("query", ["", "?summary=0"])
def test_summary_zero_and_absent_keep_the_full_catalog(
    daemon: Any,
    gateway_path: str,
    daemon_path: str,
    key: str,
    expected: dict[str, Any],
    query: str,
) -> None:
    state, url = daemon
    with _client(url) as http:
        response = http.get(gateway_path + query)

    assert response.status_code == 200, response.text
    assert response.json() == {key: [expected]}
    request = state.requests[-1]
    assert request["path"] == daemon_path
    assert "summary" not in request["query"]


@pytest.mark.parametrize(
    ("gateway_path", "daemon_path", "expected"),
    [
        ("/v1/od/plugins/plugin-one", "/api/plugins/plugin-one", DETAILS["/api/plugins/plugin-one"]),
        (
            "/v1/od/skills/motion-design",
            "/api/skills/motion-design",
            DETAILS["/api/skills/motion-design"],
        ),
        (
            "/v1/od/design-systems/agentic",
            "/api/design-systems/agentic",
            DETAILS["/api/design-systems/agentic"],
        ),
    ],
)
def test_detail_routes_stay_full_records(
    daemon: Any,
    gateway_path: str,
    daemon_path: str,
    expected: dict[str, Any],
) -> None:
    state, url = daemon
    with _client(url) as http:
        response = http.get(gateway_path)

    assert response.status_code == 200, response.text
    assert response.json() == expected
    request = state.requests[-1]
    assert request["path"] == daemon_path
    assert "summary" not in request["query"]


def test_catalog_projection_and_full_payload_are_sanitized(
    daemon: Any,
) -> None:
    state, url = daemon
    state.plugins = [
        {
            "id": "leaky",
            "title": "Leaky",
            "summary": "Path: /home/user/private/file.txt",
            "source": "/home/user/plugins/leaky",
            "sourceKind": "local",
            "fsPath": "/fast/scratch/leaky",
            "resolvedSource": "/home/user/src/leaky",
            "accessToken": "secret-token",
            "downloadUrl": f"{url}/api/plugins/leaky/file",
            "manifest": {"description": "Nested /home/user/private/plugin.json"},
        }
    ]
    with _client(url) as http:
        summary = http.get("/v1/od/plugins?summary=1")
        full = http.get("/v1/od/plugins")

    assert summary.status_code == 200, summary.text
    item = summary.json()["items"][0]
    assert item == {
        "id": "leaky",
        "title": "Leaky",
        "summary": "Path: [redacted]",
        "source": "local",
    }
    for body in (summary.text, full.text):
        assert "/home/" not in body
        assert "/fast/" not in body
        assert "secret-token" not in body
        assert f"{url}/api" not in body
    assert '"manifest"' not in summary.text
    assert "manifest" not in item

    full_item = full.json()["plugins"][0]
    assert "fsPath" not in full_item
    assert "resolvedSource" not in full_item
    assert full_item["accessToken"] == "[redacted]"
    assert full_item["downloadUrl"] == "[redacted]"
    assert full_item["manifest"]["description"] == "Nested [redacted]"
    assert "manifest" not in item
