"""Tests for the compact Open Design catalog projection.

Unit cases cover projection edges and malformed catalogs; API cases drive the
real routes through the paired-device client with ``OpenDesign.open`` replaced
by a MockTransport upstream.
"""

from __future__ import annotations

from typing import Any

import httpx
import pytest

from opdgw import od
from opdgw.errors import GatewayError
from opdgw.od_catalog import catalog_summary

PLUGIN = {
    "id": "plugin-one",
    "title": "Plugin One",
    "source": "bundled",
    "sourceKind": "bundled",
    "installedAt": 1_797_030_299_973,
    "manifest": {"description": "A compact plugin.", "tags": ["video"]},
}
SKILL = {
    "id": "motion-design",
    "name": "motion-design",
    "description": "Apply motion craft.",
    "category": "animation-motion",
    "source": "built-in",
    "body": "# body",
}
DESIGN_SYSTEM = {
    "id": "agentic",
    "title": "Agentic",
    "summary": "Curated Agentic design system.",
    "description": "Ignored fallback.",
    "category": "Themed & Unique",
    "source": "built-in",
    "swatches": ["#000000"],
}
ITEMS = {
    "plugins": {
        "id": "plugin-one",
        "title": "Plugin One",
        "summary": "A compact plugin.",
        "source": "bundled",
        "installed": True,
    },
    "skills": {
        "id": "motion-design",
        "name": "motion-design",
        "summary": "Apply motion craft.",
        "category": "animation-motion",
        "source": "built-in",
    },
    "designSystems": {
        "id": "agentic",
        "title": "Agentic",
        "summary": "Curated Agentic design system.",
        "category": "Themed & Unique",
        "source": "built-in",
    },
}
CATALOGS = {
    "plugins": ("/v1/od/plugins", "/api/plugins", PLUGIN, "plugin-one"),
    "skills": ("/v1/od/skills", "/api/skills", SKILL, "motion-design"),
    "designSystems": (
        "/v1/od/design-systems",
        "/api/design-systems",
        DESIGN_SYSTEM,
        "agentic",
    ),
}


class _Upstream:
    def __init__(self, url: str) -> None:
        self.url = url
        self.calls: list[tuple[str, Any]] = []
        self.payloads: dict[str, Any] = {}

    async def open(self, method: str, path: str, *, query: Any = None, **kwargs: Any):
        self.calls.append((path, query))

        def respond(request: httpx.Request) -> httpx.Response:
            return httpx.Response(200, json=self.payloads[path], request=request)

        client = httpx.AsyncClient(transport=httpx.MockTransport(respond))
        try:
            response = await client.get(self.url + path)
        finally:
            await client.aclose()
        return od.UpstreamStream(response)


@pytest.fixture
def upstream(app, monkeypatch: pytest.MonkeyPatch) -> _Upstream:
    fake = _Upstream(app.state.od.daemon_url)
    monkeypatch.setattr(app.state.od, "open", fake.open)
    return fake


def _no_daemon_query(upstream: _Upstream, path: str) -> None:
    assert [call[0] for call in upstream.calls] == [path]
    assert not upstream.calls[0][1]


def test_projection_edges() -> None:
    item = catalog_summary(
        [
            {
                "id": "opaque  id",
                "name": {"en": "nested"},
                "installedAt": 1,
                "manifest": {"description": "word " * 100},
            }
        ],
        "plugins",
    )["items"][0]
    assert item["id"] == "opaque  id"
    assert set(item) == {"id", "summary", "installed"}
    assert item["installed"] is True
    assert len(item["summary"]) == 280 and item["summary"].endswith("…")
    assert catalog_summary(
        [{"id": "p", "installedAt": 1, "installed": False}], "plugins"
    )["items"][0] == {"id": "p", "installed": False}
    assert catalog_summary([{"id": "s", "installedAt": 1}], "skills")["items"][0] == {
        "id": "s"
    }
    assert catalog_summary([], "skills") == {"items": [], "total": 0}


@pytest.mark.parametrize(
    "payload",
    [
        None,
        "plugins",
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
    assert (caught.value.code, caught.value.status, caught.value.retryable) == (
        "upstream_error",
        502,
        True,
    )


@pytest.mark.parametrize("key", list(CATALOGS))
def test_summary_one_projects_each_catalog(
    client, headers, upstream: _Upstream, key: str
) -> None:
    gateway_path, path, record, _ = CATALOGS[key]
    upstream.payloads[path] = {key: [record]}
    response = client.get(gateway_path + "?summary=1", headers=headers)

    assert response.status_code == 200, response.text
    assert response.json() == {"items": [ITEMS[key]], "total": 1}
    _no_daemon_query(upstream, path)


@pytest.mark.parametrize("key", list(CATALOGS))
@pytest.mark.parametrize("query", ["", "?summary=0"])
def test_full_payload_passes_through(
    client, headers, upstream: _Upstream, key: str, query: str
) -> None:
    gateway_path, path, record, _ = CATALOGS[key]
    upstream.payloads[path] = {key: [record]}
    response = client.get(gateway_path + query, headers=headers)

    assert response.status_code == 200, response.text
    assert response.json() == {key: [record]}
    _no_daemon_query(upstream, path)


@pytest.mark.parametrize("key", list(CATALOGS))
def test_detail_routes_stay_full_records(
    client, headers, upstream: _Upstream, key: str
) -> None:
    gateway_path, path, record, detail_id = CATALOGS[key]
    upstream.payloads[f"{path}/{detail_id}"] = record
    response = client.get(f"{gateway_path}/{detail_id}", headers=headers)

    assert response.status_code == 200, response.text
    assert response.json() == record
    _no_daemon_query(upstream, f"{path}/{detail_id}")


@pytest.mark.parametrize(
    "query",
    [
        "?summary=1&summary=0",
        "?summary=2",
        "?summary=true",
        "?summary=",
        "?summary",
        "?summary=1&bogus=1",
    ],
)
def test_invalid_summary_queries_are_rejected_before_the_daemon(
    client, headers, upstream: _Upstream, query: str
) -> None:
    upstream.payloads["/api/plugins"] = {"plugins": [PLUGIN]}
    response = client.get("/v1/od/plugins" + query, headers=headers)

    assert response.status_code == 400, response.text
    assert response.json()["error"]["code"] == "invalid_request"
    assert upstream.calls == []


def test_sanitization_runs_after_projection(
    client, headers, upstream: _Upstream
) -> None:
    leaky = {
        "id": "leaky",
        "title": "Leaky",
        "summary": "Path /srv/private/file.txt",
        "source": "/srv/plugins/leaky",
        "sourceKind": "local",
        "manifest": {"description": "Nested /srv/private/plugin.json"},
        "fsPath": "/srv/leaky",
        "resolvedSource": "/srv/src/leaky",
        "accessToken": "secret-token",
        "downloadUrl": f"{upstream.url}/api/plugins/leaky/file",
    }
    upstream.payloads["/api/plugins"] = {"plugins": [leaky]}
    summary = client.get("/v1/od/plugins?summary=1", headers=headers)
    full = client.get("/v1/od/plugins", headers=headers)

    assert summary.status_code == 200, summary.text
    assert summary.json()["items"] == [
        {
            "id": "leaky",
            "title": "Leaky",
            "summary": "Path [redacted]",
            "source": "local",
        }
    ]
    full_item = full.json()["plugins"][0]
    assert "fsPath" not in full_item and "resolvedSource" not in full_item
    assert full_item["accessToken"] == "[redacted]"
    assert full_item["downloadUrl"] == "[redacted]"
    assert full_item["manifest"]["description"] == "Nested [redacted]"
    for body in (summary.text, full.text):
        assert "/srv/" not in body and "/srv/" not in body
        assert "secret-token" not in body and f"{upstream.url}/api" not in body


def test_invalid_upstream_catalog_is_a_502(client, headers, upstream: _Upstream) -> None:
    upstream.payloads["/api/plugins"] = {"plugins": {}}
    response = client.get("/v1/od/plugins?summary=1", headers=headers)

    assert response.status_code == 502, response.text
    assert response.json()["error"]["code"] == "upstream_error"
