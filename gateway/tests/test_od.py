"""Tests for the Open Design proxy routes.

The daemon is a small local HTTP server so the tests exercise the real httpx
transport, header handling and streaming. Job and asset stores are minimal
in-memory doubles: the proxy only needs their documented interface.
"""

from __future__ import annotations

import asyncio
import io
import json
import threading
import urllib.parse
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import pytest
from starlette.applications import Starlette
from starlette.responses import JSONResponse
from starlette.testclient import TestClient

from opdgw import od
from opdgw.errors import GatewayError

# ── Local daemon fixture ────────────────────────────────────────────────────

_PROJECT_CREATED_AT = 1_797_030_763_699
_P1_CREATED_AT = 1_797_030_524_955


class _Daemon:
    def __init__(self) -> None:
        self.requests: list[dict[str, Any]] = []
        self.packaged: bool | None = None
        self.screenshot_export = True
        self.empty_export = False
        self.manifest_files: list[dict[str, Any]] | None = None
        self.url = ""
        #: Canned replies keyed by (method, path), answered before the built-in routes.
        self.replies: dict[tuple[str, str], tuple[int, dict[str, str], bytes]] = {}

    def respond(
        self,
        method: str,
        raw_path: str,
        headers: dict[str, str],
        body: bytes,
    ) -> tuple[int, dict[str, str], bytes]:
        parsed = urllib.parse.urlsplit(raw_path)
        path = parsed.path
        if (method, path) in self.replies:
            return self.replies[(method, path)]

        def json_response(
            payload: Any, status: int = 200
        ) -> tuple[int, dict[str, str], bytes]:
            return (
                status,
                {"content-type": "application/json"},
                json.dumps(payload).encode(),
            )

        if path == "/api/health":
            return json_response({"status": "ok", "version": "0.27.4"})
        if path == "/api/version":
            info: dict[str, Any] = {"version": "0.27.4"}
            if self.packaged is not None:
                info["packaged"] = self.packaged
            return json_response({"version": info})
        if path == "/api/agents":
            return json_response({"agents": []})
        if path == "/api/projects":
            if method == "GET":
                return json_response({"projects": []})
            request = json.loads(body or b"{}")
            return json_response(
                {
                    "project": {
                        "id": request["id"],
                        "name": request.get("name", "Untitled"),
                        "skillId": None,
                        "designSystemId": None,
                        "metadata": {"kind": "prototype"},
                        "createdAt": _PROJECT_CREATED_AT,
                        "updatedAt": _PROJECT_CREATED_AT,
                        "lastUserQueryAt": None,
                    },
                    "conversationId": "conversation-created",
                },
                status=201,
            )
        if path == "/api/projects/p1":
            if method == "DELETE":
                return 204, {}, b""
            return json_response(
                {
                    "project": {
                        "id": "p1",
                        "name": "Deck",
                        "skillId": None,
                        "designSystemId": None,
                        "localPath": "/srv/projects/p1",
                        "metadata": {"baseDir": "/srv/projects/p1"},
                        "createdAt": _P1_CREATED_AT,
                        "updatedAt": _P1_CREATED_AT,
                        "lastUserQueryAt": None,
                        "workspaceId": None,
                    }
                }
            )
        if path == "/api/projects/no-meta":
            return json_response(
                {"project": {"id": "no-meta", "name": "No metadata"}}
            )
        if path == "/api/projects/no-meta/files":
            return json_response({"files": []})
        if path == "/api/projects/p1/files":
            if method == "GET":
                return json_response(
                    {
                        "files": [
                            {"name": "index.html", "type": "file"},
                            {"name": "media", "type": "dir"},
                        ]
                    }
                )
            return json_response({"file": {"name": "uploaded"}})
        if path == "/api/projects/p1/conversations":
            return json_response({"conversations": []})
        if path == "/api/projects/p1/preview-url":
            return json_response(
                {
                    "url": "http://127.0.0.1:7456/api/projects/p1/preview/daemon-secret/index.html",
                    "file": "index.html",
                    "csp": "sandbox allow-scripts",
                    "iframeSandbox": "allow-scripts",
                    "opaqueOrigin": True,
                    "expiresAt": 1_700_000_000_000,
                }
            )
        if path == "/api/projects/p1/export/manifest":
            files = self.manifest_files
            if files is None:
                files = [
                    {"name": "index.html", "type": "file"},
                    {"name": "demo.mp4", "type": "file"},
                ]
            return json_response({"entryFile": "index.html", "files": files})
        if path == "/api/projects/p1/export" and method == "POST":
            export = json.loads(body or b"{}")
            format_name = export.get("format")
            if self.empty_export:
                return 200, {"content-type": "application/octet-stream"}, b""
            if format_name in {"pdf", "pptx", "image"} and not self.screenshot_export:
                return (
                    501,
                    {"content-type": "application/json"},
                    b'{"error":{"code":"UPSTREAM_UNAVAILABLE",'
                    b'"message":"screenshot export is only available in the desktop runtime"}}',
                )
            if format_name == "html":
                return (
                    200,
                    {
                        "content-type": "text/html; charset=utf-8",
                        "content-disposition": 'attachment; filename="index.html"',
                    },
                    b"<!doctype html><html><body>exported</body></html>",
                )
            if format_name == "pptx":
                return (
                    200,
                    {
                        "content-type": "application/vnd.openxmlformats-officedocument."
                        "presentationml.presentation",
                        "content-disposition": 'attachment; filename="deck.pptx"',
                    },
                    b"PK\x03\x04fakepptx",
                )
            if format_name == "image":
                return (
                    200,
                    {
                        "content-type": "image/png",
                        "content-disposition": 'attachment; filename="export.png"',
                    },
                    b"\x89PNG\r\n\x1a\nfake",
                )
            return (
                200,
                {
                    "content-type": "application/pdf",
                    "content-disposition": 'attachment; filename="deck.pdf"',
                    "set-cookie": "daemon=leak",
                    "x-internal": "secret",
                },
                b"%PDF-1.7 fake",
            )
        if path == "/api/projects/p1/archive":
            return (
                200,
                {
                    "content-type": "application/zip",
                    "content-disposition": 'attachment; filename="deck.zip"',
                },
                b"PK\x03\x04fake",
            )
        if path == "/api/projects/p1/raw/demo.mp4":
            return (
                200,
                {
                    "content-type": "video/mp4",
                    "content-disposition": 'attachment; filename="demo.mp4"',
                },
                b"\x00\x00\x00\x18ftypmp42",
            )
        if path == "/api/projects/p1/raw/index.html":
            return (
                200,
                {
                    "content-type": "text/html; charset=utf-8",
                    "set-cookie": "daemon=leak",
                    "x-internal": "secret",
                    "cache-control": "public, max-age=3600",
                },
                b"<!doctype html><html><body>preview</body></html>",
            )
        if path == "/api/runs/r1/events":
            return (
                200,
                {
                    "content-type": "text/event-stream; charset=utf-8",
                    "x-internal": "secret",
                },
                (
                    b"id: 41\nevent: agent\n"
                    b'data: {"type":"status","seq":2,"cwd":"/srv/project"}\n\n'
                    b": keepalive\n\n"
                    b"id: 42\nevent: agent\n"
                    b'data: {"type":"done_key","key":"session-secret",'
                    b'"authorization":"Bearer token"}\n\n'
                    b"id: 43\nevent: end\n"
                    b'data: {"status":"succeeded","artifactPaths":["index.html"],'
                    b'"eventsLogPath":"/srv/project/.od/events.log"}\n\n'
                ),
            )
        if path == "/api/runs":
            if method == "GET":
                return json_response({"runs": []})
            return json_response({"run": {"id": "r1"}}, status=201)
        if path == "/api/brands" and method == "POST":
            return json_response({"id": "b1", "brand": {"name": "Example"}}, status=201)
        if path == "/api/brands/b1/extract-from-html":
            return json_response({"brand": {"name": "Example", "colors": ["#fff"]}})
        if path == "/api/import/folder":
            return json_response({"project": {"id": "imp1", "name": "Imported"}})
        if path == "/api/import/claude-design":
            return json_response({"project": {"id": "zip1", "name": "Zipped"}})
        if path == "/api/design-systems/import/github":
            return json_response({"designSystem": {"id": "ds1", "name": "DS"}})
        if path == "/api/design-systems/import/local":
            return json_response({"designSystem": {"id": "ds2", "name": "Local"}})
        if path == "/api/design-systems/import/shadcn":
            return json_response({"designSystem": {"id": "ds3", "name": "Shadcn"}})
        if path == "/api/live-artifacts":
            return json_response({"artifacts": []})
        if path == "/api/live-artifacts/l1/preview":
            return 200, {"content-type": "text/html"}, b"<html>live</html>"
        if path == "/api/live-artifacts/l1/refresh" and method == "POST":
            return json_response(
                {
                    "artifact": {"id": "l1", "status": "ready"},
                    "refresh": {"id": "r1", "status": "succeeded"},
                }
            )
        if path == "/api/plugins/leaky":
            return json_response(
                {
                    "id": "leaky",
                    "type": "plugin",
                    "status": "installed",
                    "baseDir": "/srv/plugins/leaky",
                    "localPath": "/srv/plugins/leaky/local",
                    "meta": {
                        "resolvedSource": "/srv/src/leaky",
                        "fsPath": "/srv/leaky",
                        "cwd": "/srv/project",
                        "skillRoot": "/srv/skills",
                        "eventsLogPath": "/srv/project/.od/events.log",
                    },
                    "done_key": {"key": "session-like-secret"},
                    "authorization": "Bearer daemon-token",
                    "log": "ran with od-secret and Basic b3Blbi1kZXNpZ246b2Qtc2VjcmV0",
                    "caption": "Basic layout, Bearer bonds",
                    "accessToken": "secret-token",
                    "fileName": "plugin.json",
                    "artifact": {
                        "id": "a1",
                        "type": "html",
                        "status": "ready",
                        "name": "index.html",
                    },
                    "downloadUrl": f"{self.url}/api/plugins/leaky/file",
                }
            )
        if path == "/api/templates":
            return json_response(
                {
                    "templates": [
                        {
                            "id": "t1",
                            "name": "Deck",
                            "description": "Snapshot",
                            "files": [
                                {"name": "index.html", "content": "<html>snap</html>"}
                            ],
                        }
                    ]
                }
            )
        if path == "/api/design-templates":
            return json_response(
                {
                    "designTemplates": [
                        {
                            "id": "dt1",
                            "name": "Magazine",
                            "description": "Editorial poster",
                            "kind": "template",
                            "tags": ["poster"],
                            "body": "<html>list body</html>",
                        }
                    ]
                }
            )
        if path == "/api/design-templates/dt1":
            return json_response(
                {
                    "id": "dt1",
                    "name": "Magazine",
                    "description": "Editorial poster",
                    "body": "<html>full template</html>",
                    "fsPath": "/srv/templates/dt1",
                }
            )
        if path == "/api/skills/dt1/example":
            return 200, {"content-type": "text/html"}, b"<html>example</html>"
        if path == "/api/prompt-templates":
            return json_response(
                {
                    "promptTemplates": [
                        {
                            "id": "pt1",
                            "surface": "image",
                            "title": "Stone staircase",
                            "summary": "A 3D infographic",
                            "category": "Infographic",
                            "tags": ["3d"],
                            "prompt": "a long prompt body",
                        }
                    ]
                }
            )
        if path == "/api/prompt-templates/image/pt1":
            return json_response(
                {
                    "promptTemplate": {
                        "id": "pt1",
                        "surface": "image",
                        "title": "Stone staircase",
                        "prompt": "a long prompt body",
                    }
                }
            )
        if path.startswith("/api/prompt-templates/video/"):
            return (
                404,
                {"content-type": "application/json"},
                b'{"error":{"code":"NOT_FOUND","message":"prompt template not found"}}',
            )

        # Project-scoped writes used by clip with a freshly minted UUID.
        if (
            method == "POST"
            and path.startswith("/api/projects/")
            and path.endswith("/files")
        ):
            return json_response({"file": {"name": "uploaded"}})
        if method == "DELETE" and path.startswith("/api/projects/"):
            return json_response({"deleted": True})

        return (
            404,
            {"content-type": "application/json"},
            b'{"error":{"code":"NOT_FOUND","message":"nope"}}',
        )


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args: Any) -> None:
        return

    def _handle(self) -> None:
        length = int(self.headers.get("content-length") or 0)
        body = self.rfile.read(length) if length else b""
        daemon: _Daemon = self.server.daemon  # type: ignore[attr-defined]
        daemon.requests.append(
            {
                "method": self.command,
                "path": self.path,
                "headers": {key.lower(): value for key, value in self.headers.items()},
                "body": body,
            }
        )
        status, headers, payload = daemon.respond(
            self.command,
            self.path,
            {key.lower(): value for key, value in self.headers.items()},
            body,
        )
        self.send_response(status)
        for key, value in headers.items():
            self.send_header(key, value)
        self.send_header("content-length", str(len(payload)))
        self.send_header("connection", "close")
        self.end_headers()
        if payload:
            self.wfile.write(payload)

    do_GET = _handle
    do_POST = _handle
    do_DELETE = _handle
    do_PUT = _handle
    do_PATCH = _handle


@pytest.fixture()
def daemon() -> Any:
    state = _Daemon()
    server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
    server.daemon_threads = True
    server.daemon = state  # type: ignore[attr-defined]
    state.url = f"http://127.0.0.1:{server.server_address[1]}"
    thread = threading.Thread(
        target=server.serve_forever, args=(0.01,), daemon=True
    )
    thread.start()
    try:
        yield state, state.url
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


# ── Store doubles ───────────────────────────────────────────────────────────


class _Job:
    _next = 0

    def __init__(self, directory: Path) -> None:
        _Job._next += 1
        self.id = f"job-{_Job._next}"
        self.directory = directory
        self.progress_calls: list[tuple[str, float | None]] = []
        self.asset_ids: list[str] = []
        self.provider_ids: list[str] = []

    def progress(self, phase: str, fraction: float | None = None) -> None:
        self.progress_calls.append((phase, fraction))

    def provider(self, task_id: str) -> None:
        self.provider_ids.append(task_id)

    def cancelled(self) -> bool:
        return False

    def attach(self, asset_id: str) -> None:
        self.asset_ids.append(asset_id)


class _Assets:
    _next = 0

    def __init__(self, root: Path) -> None:
        self.root = root
        self.root.mkdir(parents=True, exist_ok=True)
        self.files: dict[str, dict[str, Any]] = {}
        self.added: list[dict[str, Any]] = []

    def register(self, name: str, content: bytes, mime: str) -> dict[str, Any]:
        _Assets._next += 1
        asset_id = f"asset-{_Assets._next}"
        path = self.root / f"{asset_id}-{name}"
        path.write_bytes(content)
        meta = {"id": asset_id, "name": name, "mime": mime, "bytes": len(content)}
        self.files[asset_id] = {"path": path, "meta": meta}
        return meta

    def get(self, asset_id: str) -> dict[str, Any]:
        try:
            return self.files[asset_id]["meta"]
        except KeyError:
            raise GatewayError("not_found", "Asset not found", status=404) from None

    def path(self, asset_id: str) -> Path:
        try:
            return self.files[asset_id]["path"]
        except KeyError:
            raise GatewayError("not_found", "Asset not found", status=404) from None

    def add(
        self,
        path: Path,
        *,
        name: str,
        origin: str,
        job_id: str | None = None,
        provenance: dict[str, Any] | None = None,
        synthetic: bool = False,
        mime: str | None = None,
    ) -> dict[str, Any]:
        _Assets._next += 1
        asset_id = f"asset-{_Assets._next}"
        destination = self.root / f"{asset_id}-{name}"
        Path(path).replace(destination)
        meta = {
            "id": asset_id,
            "name": name,
            "mime": mime,
            "origin": origin,
            "jobId": job_id,
            "provenance": provenance,
            "synthetic": synthetic,
        }
        self.files[asset_id] = {"path": destination, "meta": meta}
        self.added.append({**meta, "bytes": destination.stat().st_size})
        return meta


class _Jobs:
    def __init__(self, assets: _Assets, root: Path) -> None:
        self.assets = assets
        self.root = root
        self.root.mkdir(parents=True, exist_ok=True)

    def submit(self, kind: str, data: dict[str, Any], work: Any) -> dict[str, Any]:
        job = _Job(self.root / f"{kind}-next")
        job.directory.mkdir(parents=True, exist_ok=True)
        with ThreadPoolExecutor(max_workers=1) as pool:
            try:
                result = pool.submit(work, job).result(timeout=30)
                status = "succeeded"
                error = None
            except GatewayError as exc:
                result = None
                status = "failed"
                error = exc.body
        dto = {
            "id": job.id,
            "kind": kind,
            "status": status,
            "createdAt": "2026-12-11T00:00:00Z",
            "updatedAt": "2026-12-11T00:00:01Z",
            "progress": None,
            "input": data,
            "result": result,
            "error": error,
            "assetIds": job.asset_ids,
            "providerTaskId": None,
        }
        job.directory.rmdir() if not any(job.directory.iterdir()) else None
        return dto

    def emit(self, event: str, dto: dict[str, Any]) -> None:
        return


def _build_app(
    daemon_url: str,
    root: Path,
    *,
    token: str | None = "od-secret",
) -> tuple[Starlette, od.OpenDesign, _Assets, _Daemon]:
    client = od.OpenDesign(daemon_url, token)
    assets = _Assets(root / "assets")
    jobs = _Jobs(assets, root / "jobs")
    app = Starlette(routes=od.routes)
    app.state.data_dir = root / "data"
    app.state.data_dir.mkdir(parents=True, exist_ok=True)
    app.state.od = client
    app.state.assets = assets
    app.state.jobs = jobs

    async def gateway_error(request: Any, exc: GatewayError) -> JSONResponse:
        return JSONResponse({"error": exc.body}, status_code=exc.status)

    app.add_exception_handler(GatewayError, gateway_error)
    return app, client, assets, jobs


# ── Tests ───────────────────────────────────────────────────────────────────


def test_status_and_inbound_secrets_do_not_reach_the_daemon(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get(
            "/v1/od/status",
            headers={
                "Authorization": "Bearer device-token",
                "Cookie": "session=private",
                "Origin": "https://evil.example",
                "X-Internal-Test": "leak",
            },
        )
    assert response.status_code == 200
    assert response.json() == {
        "reachable": True,
        "daemonUrl": url,
        "version": "0.27.4",
        "auth": True,
        "renderer": "headless",
    }
    probes = {request["path"]: request for request in state.requests}
    assert set(probes) == {"/api/health", "/api/version"}
    for request in probes.values():
        assert request["headers"]["authorization"] == "Bearer od-secret"
        assert "cookie" not in request["headers"]
        assert "origin" not in request["headers"]
        assert "x-internal-test" not in request["headers"]
    assert response.json()["daemonUrl"] == url


def test_status_reports_the_desktop_renderer_for_a_packaged_daemon(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    state.packaged = True
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get("/v1/od/status")
    assert response.status_code == 200
    assert response.json()["renderer"] == "desktop"
    assert response.json()["version"] == "0.27.4"


def test_unknown_routes_and_reserved_ids_never_reach_the_daemon(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    before = len(state.requests)
    with TestClient(app) as http:
        for method, path in (
            ("GET", "/v1/od/not-a-route"),
            ("GET", "/v1/od/projects/p1/workspace-scope"),
            ("POST", "/v1/od/runs/r1/unknown-action"),
            ("GET", "/v1/od/plugins/events"),
            ("GET", "/v1/od/plugins/stats"),
            ("GET", "/v1/od/runs/active-count"),
            ("GET", "/v1/od/brands/extract"),
            ("GET", "/v1/od/design-systems/import"),
            ("GET", "/v1/od/design-templates/anything/extra"),
            ("GET", "/v1/od/projects/p1/raw/index.html"),
            ("DELETE", "/v1/od/projects/p1/folders/extra"),
            ("GET", "/v1/od/memory/index"),
            ("GET", "/v1/od/memory/config"),
            ("PUT", "/v1/od/memory/tree"),
        ):
            response = http.request(method, path)
            assert response.status_code == 404, (method, path, response.text)
    assert len(state.requests) == before


def test_query_allowlist_is_enforced(daemon: Any, tmp_path: Path) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        rejected = http.get("/v1/od/projects?evil=1")
        assert rejected.status_code == 400
        assert rejected.json()["error"]["code"] == "invalid_request"
        rejected_project = http.get("/v1/od/projects/p1?evil=1")
        assert rejected_project.status_code == 400
        accepted = http.get("/v1/od/projects?view=grid")
        assert accepted.status_code == 200
    assert any("view=grid" in request["path"] for request in state.requests)
    assert not any("evil=1" in request["path"] for request in state.requests)


def test_daemon_response_headers_are_stripped_and_markup_is_sandboxed(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get(
            "/v1/od/projects/p1/files/index.html/preview",
            headers={"X-Internal-Test": "leak", "Cookie": "private=1"},
        )
    assert response.status_code == 200
    assert response.text == "<!doctype html><html><body>preview</body></html>"
    assert response.headers["content-type"] == "text/html; charset=utf-8"
    assert response.headers["content-security-policy"] == (
        "sandbox allow-scripts; connect-src http: https:"
    )
    assert response.headers["cache-control"] == "no-store"
    assert response.headers["x-content-type-options"] == "nosniff"
    assert "set-cookie" not in response.headers
    assert "x-internal" not in response.headers
    assert "x-internal-test" not in response.headers
    upstream = state.requests[-1]
    assert upstream["headers"]["authorization"] == "Bearer od-secret"
    assert "cookie" not in upstream["headers"]


def test_sandboxed_previews_cannot_open_websockets(daemon: Any, tmp_path: Path) -> None:
    """WebSocket handshakes never reach the app's pinned client, so CSP must refuse them."""
    _state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        minted = http.post(
            "/v1/od/projects/p1/preview-scope", json={"entry": "index.html"}
        )
        assert minted.status_code == 200
        scope_path = urllib.parse.urlsplit(minted.json()["url"]).path
        served = http.get(scope_path)
        file_preview = http.get("/v1/od/projects/p1/files/index.html/preview")
    for response in (served, file_preview):
        assert response.status_code == 200
        directives = {
            part.split()[0]: part.split()[1:]
            for part in response.headers["content-security-policy"].split(";")
            if part.strip()
        }
        assert directives["sandbox"] == ["allow-scripts"]
        assert directives["connect-src"] == ["http:", "https:"]


def test_preview_url_is_rewritten_away_from_the_daemon(
    daemon: Any, tmp_path: Path
) -> None:
    _state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get("/v1/od/projects/p1/preview-url")
    assert response.status_code == 200
    payload = response.json()
    assert payload["url"] == "/v1/od/projects/p1/files/index.html/preview"
    assert "daemon-secret" not in response.text
    assert "127.0.0.1" not in response.text
    assert payload["file"] == "index.html"


def test_preview_scope_lifecycle_expiry_and_traversal(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    app, od_client, _assets, _jobs = _build_app(url, tmp_path)
    clock = {"now": 1_000.0}
    od_client.preview_scopes = od.PreviewScopes(clock=lambda: clock["now"])

    with TestClient(app) as http:
        minted = http.post(
            "/v1/od/projects/p1/preview-scope",
            json={"entry": "index.html"},
        )
        assert minted.status_code == 200
        payload = minted.json()
        assert len(payload["scope"]) == 43
        assert payload["url"].startswith("http://testserver/v1/od/preview/")
        assert payload["url"].endswith("/index.html")
        assert payload["expiresAt"].endswith("Z")

        path = urllib.parse.urlsplit(payload["url"]).path
        served = http.get(path)
        assert served.status_code == 200
        assert b"preview" in served.content
        assert served.headers["content-security-policy"] == (
            "sandbox allow-scripts; connect-src http: https:"
        )
        assert served.headers["referrer-policy"] == "no-referrer"
        assert served.headers["cache-control"] == "no-store"
        assert "set-cookie" not in served.headers
        assert any(
            request["path"] == "/api/projects/p1/raw/index.html"
            for request in state.requests
        )

        before = len(state.requests)
        for unsafe in (
            "../secret",
            "a/../secret",
            "/absolute/secret",
            "nested%2fsecret",
            "nested%252fsecret",
            "C:/Windows/win.ini",
            "c:foo",
            "Z:/etc/passwd",
            "a\\b",
            "a\x00b",
            "",
        ):
            assert od._scope_path(unsafe) is None, unsafe

        for traversal in (
            f"/v1/od/preview/{payload['scope']}/..%2Fsecret",
            f"/v1/od/preview/{payload['scope']}/%2e%2e%2fsecret",
            f"/v1/od/preview/{payload['scope']}/C%3A/Windows/win.ini",
            "/v1/od/preview/short/index.html",
            f"/v1/od/preview/{'a' * 43}/index.html",
        ):
            response = http.get(traversal)
            assert response.status_code == 404, traversal
        assert len(state.requests) == before, [r["path"] for r in state.requests]

        clock["now"] += 30 * 60 + 1
        expired = http.get(path)
        assert expired.status_code == 404
        assert expired.text == "Not Found"
        unknown_scope = http.get(f"/v1/od/preview/{'a' * 43}/index.html")
        assert unknown_scope.status_code == 404
        assert unknown_scope.text == "Not Found"


def test_export_job_stores_the_download_as_an_asset(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    state.packaged = True
    app, _client, assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        pdf = http.post(
            "/v1/od/projects/p1/export", json={"format": "pdf", "unexpected": "drop"}
        )
        assert pdf.status_code == 202
        assert pdf.json()["kind"] == "od.export"
        assert pdf.json()["status"] == "succeeded"
        assert pdf.json()["result"]["format"] == "pdf"
        assert pdf.json()["result"]["fileName"] == "deck.pdf"
        assert pdf.json()["assetIds"]

        pptx = http.post("/v1/od/projects/p1/export", json={"format": "pptx"})
        assert pptx.status_code == 202
        assert pptx.json()["status"] == "succeeded"
        assert pptx.json()["result"]["fileName"] == "deck.pptx"
        assert (
            pptx.json()["result"]["contentType"]
            == "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        )

        image = http.post("/v1/od/projects/p1/export", json={"format": "image"})
        assert image.status_code == 202
        assert image.json()["status"] == "succeeded"
        assert image.json()["result"]["fileName"] == "export.png"
        assert image.json()["result"]["contentType"] == "image/png"

        mp4 = http.post("/v1/od/projects/p1/export", json={"format": "mp4"})
        assert mp4.status_code == 202
        assert mp4.json()["result"]["fileName"] == "demo.mp4"
        assert mp4.json()["result"]["contentType"] == "video/mp4"

        invalid = http.post("/v1/od/projects/p1/export", json={"format": "exe"})
        assert invalid.status_code == 400
        traversal = http.post(
            "/v1/od/projects/p1/export", json={"format": "pdf", "fileName": "../secret"}
        )
        assert traversal.status_code == 400

    added = {entry["name"]: entry for entry in assets.added}
    assert added["deck.pdf"]["origin"] == "od-export"
    assert added["deck.pdf"]["mime"] == "application/pdf"
    assert added["deck.pdf"]["provenance"]["projectId"] == "p1"
    assert added["deck.pptx"]["mime"].endswith("presentationml.presentation")
    assert added["export.png"]["mime"] == "image/png"
    assert added["demo.mp4"]["mime"] == "video/mp4"
    export_request = next(
        request
        for request in state.requests
        if request["method"] == "POST" and request["path"] == "/api/projects/p1/export"
    )
    body = json.loads(export_request["body"])
    assert body == {"format": "pdf", "fileName": "index.html"}
    assert any(
        request["path"] == "/api/projects/p1/raw/demo.mp4" for request in state.requests
    )


def test_desktop_only_exports_fail_synchronously_on_headless_daemons(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    app, _client, assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        for format_name in ("pdf", "pptx", "image"):
            response = http.post(
                "/v1/od/projects/p1/export", json={"format": format_name}
            )
            assert response.status_code == 503, format_name
            error = response.json()["error"]
            assert error["code"] == "not_configured"
            assert error["retryable"] is False
            assert error["detail"] == {
                "format": format_name,
                "renderer": "headless",
            }
    assert assets.added == []
    assert not any(
        request["method"] == "POST" and request["path"] == "/api/projects/p1/export"
        for request in state.requests
    )


def test_desktop_only_export_reports_none_when_no_daemon_answers(
    tmp_path: Path,
) -> None:
    app, _client, assets, _jobs = _build_app("http://127.0.0.1:9", tmp_path)
    with TestClient(app) as http:
        response = http.post("/v1/od/projects/p1/export", json={"format": "image"})
    assert response.status_code == 503
    assert response.json()["error"]["code"] == "not_configured"
    assert response.json()["error"]["detail"] == {"format": "image", "renderer": "none"}
    assert assets.added == []


def test_desktop_export_reports_not_configured_when_the_daemon_requires_desktop(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    state.packaged = True
    state.screenshot_export = False
    app, _client, assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        for format_name in ("pdf", "pptx", "image"):
            response = http.post(
                "/v1/od/projects/p1/export", json={"format": format_name}
            )
            assert response.status_code == 202, format_name
            job = response.json()
            assert job["status"] == "failed"
            assert job["assetIds"] == []
            error = job["error"]
            assert error["code"] == "not_configured"
            assert error["retryable"] is False
            assert error["detail"] == {"format": format_name, "renderer": "desktop"}
    assert assets.added == []


def test_headless_export_delivers_html_zip_and_mp4(
    daemon: Any, tmp_path: Path
) -> None:
    _state, url = daemon
    app, _client, assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        for format_name, expected_name, expected_mime in (
            ("html", "index.html", "text/html"),
            ("zip", "deck.zip", "application/zip"),
            ("mp4", "demo.mp4", "video/mp4"),
        ):
            response = http.post(
                "/v1/od/projects/p1/export", json={"format": format_name}
            )
            assert response.status_code == 202, format_name
            job = response.json()
            assert job["status"] == "succeeded", format_name
            assert job["result"]["fileName"] == expected_name
            assert job["result"]["contentType"] == expected_mime
            assert job["assetIds"]
    assert [entry["name"] for entry in assets.added] == [
        "index.html",
        "deck.zip",
        "demo.mp4",
    ]


def test_mp4_export_skips_unsafe_manifest_file_names(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    state.manifest_files = [
        {"name": "C:/Windows/evil.mp4", "type": "file"},
        {"name": "../escape.mp4", "type": "file"},
        {"name": "demo.mp4", "type": "file"},
    ]
    app, _client, assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        exported = http.post("/v1/od/projects/p1/export", json={"format": "mp4"})
    assert exported.status_code == 202
    job = exported.json()
    assert job["status"] == "succeeded"
    assert job["result"]["fileName"] == "demo.mp4"
    assert [entry["name"] for entry in assets.added] == ["demo.mp4"]
    raw_paths = [
        request["path"] for request in state.requests if "/raw/" in request["path"]
    ]
    assert raw_paths == ["/api/projects/p1/raw/demo.mp4"]


def test_mp4_export_without_a_safe_manifest_name_fails_closed(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    state.manifest_files = [{"name": "C:/Windows/evil.mp4", "type": "file"}]
    app, _client, assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        exported = http.post("/v1/od/projects/p1/export", json={"format": "mp4"})
    assert exported.status_code == 202
    job = exported.json()
    assert job["status"] == "failed"
    assert job["error"]["code"] == "not_found"
    assert assets.added == []
    assert not any("/raw/" in request["path"] for request in state.requests)


def test_empty_export_never_registers_an_asset(daemon: Any, tmp_path: Path) -> None:
    state, url = daemon
    state.packaged = True
    state.empty_export = True
    app, _client, assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        for format_name in ("html", "pdf"):
            response = http.post(
                "/v1/od/projects/p1/export", json={"format": format_name}
            )
            assert response.status_code == 202, format_name
            job = response.json()
            assert job["status"] == "failed", format_name
            assert job["error"]["code"] == "upstream_error"
            assert job["assetIds"] == []
    assert assets.added == []


def test_push_job_uploads_the_asset_multipart(daemon: Any, tmp_path: Path) -> None:
    state, url = daemon
    app, _client, assets, _jobs = _build_app(url, tmp_path)
    asset = assets.register("clip.mp4", b"asset-bytes", "video/mp4")
    with TestClient(app) as http:
        response = http.post(
            "/v1/od/projects/p1/push",
            json={"assetId": asset["id"], "name": "media/clip.mp4"},
        )
        assert response.status_code == 202
        assert response.json()["kind"] == "od.push"
        assert response.json()["status"] == "succeeded"
        assert response.json()["result"]["file"] == "media/clip.mp4"

        missing = http.post("/v1/od/projects/p1/push", json={"assetId": "missing"})
        assert missing.status_code == 404

    uploads = [
        request
        for request in state.requests
        if request["method"] == "POST" and request["path"] == "/api/projects/p1/files"
    ]
    assert uploads
    body = uploads[-1]["body"]
    assert b'name="name"' in body
    assert b"media/clip.mp4" in body
    assert b'name="file"' in body
    assert b"asset-bytes" in body


def test_proxy_allowlist_matches_contract():
    # Appendix A (54 omp method/path pairs), then the two preview capabilities,
    # asset push, the four additional template reads and the later Settings,
    # connectors, MCP, memory, marketplace, automation and routine surfaces.
    # No wildcard proxy.
    expected = {
        "GET": """
            /status /agents /projects /projects/{id} /projects/{id}/files
            /projects/{id}/folders
            /projects/{id}/files/{name:path}/preview /projects/{id}/conversations
            /projects/{id}/preview-url /runs /runs/{id} /runs/{id}/events
            /projects/{id}/export/manifest /projects/{id}/deployments
            /design-systems /design-systems/{id} /design-systems/{id}/preview
            /design-systems/{id}/showcase /skills /skills/{id} /skills/{id}/example
            /plugins /plugins/{id} /templates /design-templates /prompt-templates
            /brands /brands/{id} /live-artifacts /live-artifacts/{id}/preview
            /media/models /projects/{id}/media/tasks /critique/conformance /routines
            /preview/{scope}/{path:path} /design-templates/{id} /design-templates/{id}/example
            /prompt-templates/{id} /prompt-templates/{id}/example
            /app-config /vela/status /media/config /orbit/status
            /connectors /connectors/status /connectors/composio/config
            /mcp/servers /memory /memory/tree /memory/{id}
            /marketplaces /marketplaces/{id} /marketplaces/{id}/plugins
            /automation-templates /automation-templates/{id}
            /automation-proposals /automation-proposals/{id}
            /routines/{id} /routines/{id}/runs
            /projects/{id}/files/{name:path}/versions
            /projects/{id}/files/{name:path}/versions/{versionId}
            /projects/{id}/tabs /projects/{id}/events /run-notices
            /projects/{id}/conversations/{cid}/messages
            /projects/{id}/text-preview/{name:path}
            /projects/{id}/files/{name:path}
        """,
        "POST": """
            /projects /projects/{id}/duplicate /runs /runs/{id}/cancel
            /projects/{id}/files/rename /projects/{id}/folders
            /projects/{id}/export /projects/{id}/deploy/preflight /projects/{id}/deploy
            /design-systems/import /plugins/install /plugins/{id}/apply /plugins/{id}/uninstall
            /brands/extract /live-artifacts/{id}/refresh /projects/{id}/media/generate
            /media/tasks/{id}/wait /import/claude-design /import/folder
            /projects/{id}/critique /routines/{id}/run /clip
            /projects/{id}/preview-scope /projects/{id}/push
            /automation-proposals/{id}/apply /automation-proposals/{id}/reject /routines
            /projects/{id}/files /projects/{id}/upload /projects/{id}/archive/batch
            /projects/{id}/conversations
            /projects/{id}/files/{name:path}/versions/{versionId}/restore
            /runs/{id}/feedback /runs/{id}/steer
            /projects/{id}/critique/{runId}/interrupt /projects/{id}/figma/import
        """,
        "PUT": """
            /app-config /memory/{id} /projects/{id}/tabs
            /projects/{id}/conversations/{cid}/messages/{mid}
        """,
        "PATCH": "/projects/{id} /routines/{id} /projects/{id}/conversations/{cid}",
        "DELETE": """
            /projects/{id} /projects/{id}/files/{name:path} /projects/{id}/folders
            /routines/{id} /projects/{id}/conversations/{cid}
        """,
    }
    actual = [(method, route.path) for route in od.routes for method in route.methods if method != "HEAD"]
    assert len(actual) == 115
    assert set(actual) == {
        (method, "/v1/od" + name) for method, names in expected.items() for name in names.split()
    }


def test_sse_scrubs_text_and_resumes_only_after_complete_events(monkeypatch):
    async def chunks():
        yield b"id: 3\r\nevent: agent\r"
        yield b"\ndata: loading /srv/private key token=secret\rdata: Bearer leak\r\r"
        yield b"id: 4\ndata: finishing daemon-password\n\nid: 5\ndata: incomplete"

    async def consume():
        return b"".join([frame async for frame in od._scrubbed_sse(chunks(), None, "daemon-password")])

    result = asyncio.run(consume())
    assert result.startswith(b"id: 3\nevent: agent\ndata: loading ")
    assert b"id: 4\ndata: finishing [redacted]\n\n" in result
    for private in (b"/srv", b"private", b"secret", b"leak", b"daemon-password", b"id: 5"):
        assert private not in result
    monkeypatch.setattr(od, "_MAX_SSE_BYTES", 20)
    assert asyncio.run(consume()) == b""


def test_run_events_rejects_invalid_resume_id_before_dispatch(daemon: Any, tmp_path: Path):
    state, url = daemon
    app, *_ = _build_app(url, tmp_path)
    with TestClient(app) as http:
        for cursor in ("-1", "1.5", "abc", "9007199254740992"):
            response = http.get("/v1/od/runs/r1/events", headers={"Last-Event-ID": cursor})
            assert response.status_code == 400
    assert not state.requests


def test_run_events_stream_and_last_event_id(daemon: Any, tmp_path: Path) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get(
            "/v1/od/runs/r1/events",
            headers={"Last-Event-ID": "41", "Accept": "text/event-stream"},
        )
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/event-stream")
    assert "event: agent" in response.text
    assert "id: 41" in response.text
    assert "id: 42" in response.text
    assert "id: 43" in response.text
    assert ": keepalive" in response.text
    assert "x-internal" not in response.headers
    assert "/srv" not in response.text
    data_lines = [
        line.removeprefix("data: ")
        for line in response.text.splitlines()
        if line.startswith("data: ")
    ]
    payloads = [json.loads(line) for line in data_lines]
    assert [payload.get("type") for payload in payloads] == [
        "status",
        "done_key",
        None,
    ]
    assert payloads[0]["seq"] == 2
    assert "cwd" not in payloads[0]
    assert payloads[1]["key"] == "[redacted]"
    assert payloads[1]["authorization"] == "[redacted]"
    assert payloads[2]["status"] == "succeeded"
    assert payloads[2]["artifactPaths"] == ["index.html"]
    assert "eventsLogPath" not in payloads[2]
    request = next(
        request
        for request in state.requests
        if request["path"] == "/api/runs/r1/events"
    )
    assert request["headers"]["last-event-id"] == "41"
    assert request["headers"]["authorization"] == "Bearer od-secret"


def test_clip_validates_input_and_writes_a_safe_reference_page(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        bad_url = http.post("/v1/od/clip", json={"url": "javascript:alert(1)"})
        assert bad_url.status_code == 400
        bad_target = http.post(
            "/v1/od/clip",
            json={"url": "https://example.com", "target": {"projectId": "../x"}},
        )
        assert bad_target.status_code == 400
        bad_target_url = http.post(
            "/v1/od/clip",
            json={
                "url": "https://example.com",
                "target": {"projectId": "p1", "asBrand": True},
            },
        )
        assert bad_target_url.status_code == 400

        created = http.post(
            "/v1/od/clip",
            json={
                "url": "https://example.com/page",
                "title": 'X"><script>alert(1)</script>',
            },
        )
        assert created.status_code == 200
        project = created.json()["project"]
        assert set(project) == {
            "id",
            "name",
            "skillId",
            "designSystemId",
            "createdAt",
            "updatedAt",
        }
        assert project["id"]
        assert project["name"].startswith('X"><script>')
        assert project["skillId"] is None
        assert project["designSystemId"] is None
        assert project["createdAt"] == _PROJECT_CREATED_AT
        assert project["updatedAt"] == _PROJECT_CREATED_AT

        brand = http.post(
            "/v1/od/clip",
            json={"url": "https://example.com", "target": {"asBrand": True}},
        )
        assert brand.status_code == 200
        assert brand.json() == {}

        targeted = http.post(
            "/v1/od/clip",
            json={"url": "https://example.com", "target": {"projectId": "p1"}},
        )
        assert targeted.status_code == 200
        assert targeted.json()["project"] == {
            "id": "p1",
            "name": "Deck",
            "skillId": None,
            "designSystemId": None,
            "createdAt": _P1_CREATED_AT,
            "updatedAt": _P1_CREATED_AT,
        }
        assert "baseDir" not in json.dumps(targeted.json())
        assert "localPath" not in json.dumps(targeted.json())

    project_request = next(
        request
        for request in state.requests
        if request["method"] == "POST" and request["path"] == "/api/projects"
    )
    project_body = json.loads(project_request["body"])
    assert project_body["name"].startswith('X"><script>')
    upload = next(
        request
        for request in state.requests
        if request["method"] == "POST"
        and request["path"].endswith("/files")
        and b"index.html" in request["body"]
    )
    page = upload["body"]
    assert b"&lt;script&gt;" in page
    assert b"<script>alert(1)</script>" not in page


def test_clip_rejects_a_project_without_real_daemon_timestamps(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post(
            "/v1/od/clip",
            json={"url": "https://example.com", "target": {"projectId": "no-meta"}},
        )
    assert response.status_code == 502
    assert response.json()["error"]["code"] == "upstream_error"
    assert not any(
        request["method"] == "POST" and request["path"].endswith("/files")
        for request in state.requests
    )


def test_critique_starts_a_run_without_forwarding_unknown_fields(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post(
            "/v1/od/projects/p1/critique",
            json={
                "fileName": "index.html",
                "message": "Too noisy",
                "model": "m1",
                "unexpected": "drop",
            },
        )
        assert response.status_code == 200
        traversal = http.post(
            "/v1/od/projects/p1/critique", json={"fileName": "../secret"}
        )
        assert traversal.status_code == 400
    request = next(
        request
        for request in state.requests
        if request["method"] == "POST" and request["path"] == "/api/runs"
    )
    body = json.loads(request["body"])
    assert body["projectId"] == "p1"
    assert body["model"] == "m1"
    assert "unexpected" not in body
    assert "5-dimension" in body["message"]
    assert "Too noisy" in body["message"]
    assert "index.html" in body["message"]


def test_zip_and_folder_imports_are_forwarded_with_bounded_input(
    daemon: Any, tmp_path: Path, monkeypatch: Any
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        zipped = http.post(
            "/v1/od/import/claude-design",
            content=b"PK\x03\x04fake",
            headers={"Content-Type": "application/zip"},
        )
        assert zipped.status_code == 200
        octet = http.post(
            "/v1/od/import/claude-design",
            content=b"PK\x03\x04octet",
            headers={"Content-Type": "application/octet-stream"},
        )
        assert octet.status_code == 200
        absent = http.post(
            "/v1/od/import/claude-design",
            content=io.BytesIO(b"PK\x03\x04raw"),
        )
        assert absent.status_code == 200
        empty = http.post(
            "/v1/od/import/claude-design",
            content=b"",
            headers={"Content-Type": "application/zip"},
        )
        assert empty.status_code == 400
        wrong_type = http.post(
            "/v1/od/import/claude-design",
            content=b"PK",
            headers={"Content-Type": "text/plain"},
        )
        assert wrong_type.status_code == 400

        monkeypatch.setattr(od, "_MAX_ZIP_BYTES", 8)
        oversized = http.post(
            "/v1/od/import/claude-design",
            content=b"PK\x03\x04" + b"x" * 16,
            headers={"Content-Type": "application/zip"},
        )
        assert oversized.status_code == 413
        assert oversized.json()["error"]["code"] == "payload_too_large"

        def chunks() -> Any:
            yield b"PK\x03\x04"
            yield b"x" * 16

        streamed = http.post(
            "/v1/od/import/claude-design",
            content=chunks(),
            headers={"Content-Type": "application/zip"},
        )
        assert streamed.status_code == 413
        assert streamed.json()["error"]["code"] == "payload_too_large"
        assert not list((tmp_path / "data" / "tmp").glob("od-import-*"))

        relative = http.post("/v1/od/import/folder", json={"path": "relative/dir"})
        assert relative.status_code == 400
        absolute = http.post(
            "/v1/od/import/folder", json={"path": "/srv/project"}
        )
        assert absolute.status_code == 200
        local = http.post(
            "/v1/od/design-systems/import",
            json={"source": "local", "path": "/srv/system"},
        )
        assert local.status_code == 200
        local_relative = http.post(
            "/v1/od/design-systems/import",
            json={"source": "local", "path": "srv/system"},
        )
        assert local_relative.status_code == 400

    zip_request = next(
        request
        for request in state.requests
        if request["path"] == "/api/import/claude-design"
    )
    assert b"claude-design.zip" in zip_request["body"]
    assert b"PK\x03\x04fake" in zip_request["body"]
    assert any(
        request["path"] == "/api/import/claude-design"
        and b"PK\x03\x04raw" in request["body"]
        for request in state.requests
    )
    folder_request = next(
        request for request in state.requests if request["path"] == "/api/import/folder"
    )
    folder_body = json.loads(folder_request["body"])
    assert folder_body == {"baseDir": "/srv/project"}
    local_request = next(
        request
        for request in state.requests
        if request["path"] == "/api/design-systems/import/local"
    )
    local_body = json.loads(local_request["body"])
    assert local_body["baseDir"] == "/srv/system"
    assert "path" not in local_body


@pytest.mark.parametrize(
    "path",
    [
        "//server/share/project",
        "///srv/project",
        "/srv\\project",
        "/srv/project\\..\\other",
    ],
)
@pytest.mark.parametrize(
    ("route", "body"),
    [
        ("/v1/od/import/folder", {}),
        ("/v1/od/design-systems/import", {"source": "local"}),
    ],
)
def test_import_paths_a_windows_host_reads_as_network_shares_are_refused(
    daemon: Any, tmp_path: Path, route: str, body: dict[str, Any], path: str
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.post(route, json={**body, "path": path})
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_request"
    assert "absolute" in error["message"]
    assert state.requests == []


def test_zip_spool_accepts_an_absent_content_type(tmp_path: Path) -> None:
    data_dir = tmp_path / "data"
    chunks = [b"PK\x03\x04raw"]

    class Request:
        headers: dict[str, str] = {}

        async def stream(self) -> Any:
            for chunk in chunks:
                yield chunk

    request = Request()
    request.app = SimpleNamespace(  # type: ignore[attr-defined]
        state=SimpleNamespace(data_dir=data_dir)
    )
    path = asyncio.run(od._spool_zip(request))
    try:
        assert path.parent == data_dir / "tmp"
        assert path.read_bytes() == b"PK\x03\x04raw"
    finally:
        path.unlink()


def test_daemon_client_is_shared_per_loop_and_closed_explicitly(daemon: Any) -> None:
    state, url = daemon
    client = od.OpenDesign(url, "od-secret")

    async def same_loop() -> None:
        first = client._client()
        assert client._client() is first
        stream = await client.open("GET", "/api/agents", accept="application/json", timeout=5)
        await stream.read(1024)
        await stream.aclose()
        assert not first.is_closed
        with pytest.raises(GatewayError):
            await client.call("GET", "/api/does-not-exist", timeout=5)
        assert client._client() is first
        await client.aclose()
        assert first.is_closed
        second = client._client()
        assert second is not first
        await client.aclose()

    asyncio.run(same_loop())
    assert any(request["path"] == "/api/agents" for request in state.requests)
    clients: list[Any] = []
    barrier = threading.Barrier(2)

    def worker() -> None:
        async def scenario() -> None:
            shared = client._client()
            clients.append(shared)
            barrier.wait()
            assert client._client() is shared
            await client.aclose()

        asyncio.run(scenario())

    threads = [threading.Thread(target=worker) for _ in range(2)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=10)
    assert len(clients) == 2
    assert clients[0] is not clients[1]


def test_invalid_token_is_rejected_without_touching_the_daemon(tmp_path: Path) -> None:
    app, od_client, _assets, _jobs = _build_app(
        "http://127.0.0.1:9", tmp_path, token="bad\r\ntoken"
    )
    assert od_client.has_token is False
    with TestClient(app) as http:
        status = http.get("/v1/od/status")
        projects = http.get("/v1/od/projects")
    assert status.status_code == 200
    assert status.json()["auth"] is False
    assert status.json()["reachable"] is False
    assert status.json()["renderer"] == "none"
    assert projects.status_code == 503
    assert projects.json()["error"]["code"] == "not_configured"


def test_unconfigured_daemon_url_is_reported_without_throwing(tmp_path: Path) -> None:
    app, _od_client, _assets, _jobs = _build_app("ftp://127.0.0.1:7456", tmp_path)
    with TestClient(app) as http:
        status = http.get("/v1/od/status")
        projects = http.get("/v1/od/projects")
    assert status.status_code == 200
    assert status.json()["reachable"] is False
    assert status.json()["version"] is None
    assert status.json()["renderer"] == "none"
    assert projects.status_code == 503
    assert projects.json()["error"]["code"] == "not_configured"


@pytest.mark.parametrize(
    "raw",
    (
        "http://192.0.2.10:7456",
        "http://10.0.0.1:7456",
        "http://0.0.0.0:7456",
        "http://daemon.example:7456",
        "http://[2001:db8::1]:7456",
    ),
)
def test_plain_http_daemon_url_is_refused_off_loopback(raw: str) -> None:
    base, error = od._normalize_daemon_url(raw)
    assert error is not None, raw
    assert "https" in error
    assert "loopback" in error
    assert base == raw


@pytest.mark.parametrize(
    "raw",
    (
        "http://127.0.0.1:7456",
        "http://127.1.2.3:7456",
        "http://localhost:7456",
        "http://[::1]:7456",
        "https://192.0.2.10:7456",
        "https://daemon.example:7456",
    ),
)
def test_daemon_url_accepts_loopback_http_and_any_https(raw: str) -> None:
    base, error = od._normalize_daemon_url(raw)
    assert error is None, raw
    assert base == raw


def test_remote_plain_http_daemon_is_refused_before_any_request(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    port = urllib.parse.urlsplit(url).port
    # 0.0.0.0 is not loopback, but a request to it would still reach the local daemon, so
    # nothing arriving at the daemon can only mean the configuration check refused it.
    app, _client, _assets, _jobs = _build_app(f"http://0.0.0.0:{port}", tmp_path)
    with TestClient(app) as http:
        projects = http.get("/v1/od/projects")
        status = http.get("/v1/od/status")
    assert projects.status_code == 503
    error = projects.json()["error"]
    assert error["code"] == "not_configured"
    assert error["retryable"] is False
    assert "https" in error["message"]
    assert status.status_code == 200
    assert status.json()["reachable"] is False
    assert state.requests == []


def test_proxied_json_is_scrubbed_of_host_paths_and_secrets(
    daemon: Any, tmp_path: Path
) -> None:
    _state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        response = http.get("/v1/od/plugins/leaky")
    assert response.status_code == 200
    payload = response.json()
    assert payload["id"] == "leaky"
    assert payload["type"] == "plugin"
    assert payload["status"] == "installed"
    assert payload["fileName"] == "plugin.json"
    assert payload["artifact"] == {
        "id": "a1",
        "type": "html",
        "status": "ready",
        "name": "index.html",
    }
    assert payload["done_key"] == {"key": "[redacted]"}
    assert payload["authorization"] == "[redacted]"
    assert payload["accessToken"] == "[redacted]"
    assert payload["downloadUrl"] == "[redacted]"
    assert "baseDir" not in payload
    assert "localPath" not in payload
    assert payload["meta"] == {}
    text = json.dumps(payload)
    for leaked in (
        "/srv",
        "/srv",
        "session-like-secret",
        "daemon-token",
        "secret-token",
    ):
        assert leaked not in text


def test_daemon_token_is_redacted_from_proxied_json_and_sse_values(
    daemon: Any, tmp_path: Path
) -> None:
    _state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path, token="od-secret")
    with TestClient(app) as http:
        response = http.get("/v1/od/plugins/leaky")
    assert response.status_code == 200
    assert "od-secret" not in response.text
    assert response.json()["log"] == "ran with [redacted] and Basic [redacted]"
    # Ordinary design text that merely looks like an auth scheme passes through.
    assert response.json()["caption"] == "Basic layout, Bearer bonds"

    async def chunks():
        yield b'id: 7\ndata: {"message":"Bearer od-secret","note":"od-secret","title":"Basic layout"}\n\n'

    async def consume():
        return b"".join([frame async for frame in od._scrubbed_sse(chunks(), None, "od-secret")])

    result = asyncio.run(consume())
    assert b"od-secret" not in result
    assert json.loads(result.split(b"data: ", 1)[1]) == {
        "message": "Bearer [redacted]",
        "note": "[redacted]",
        "title": "Basic layout",
    }


def test_template_details_and_examples_are_explicit(daemon: Any, tmp_path: Path) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        design_list = http.get("/v1/od/design-templates")
        assert design_list.status_code == 200
        listed = design_list.json()["designTemplates"][0]
        assert listed["name"] == "Magazine"
        assert "body" not in listed
        templates = http.get("/v1/od/templates")
        assert "files" not in templates.json()["templates"][0]
        prompts = http.get("/v1/od/prompt-templates")
        prompt_item = prompts.json()["promptTemplates"][0]
        assert prompt_item["title"] == "Stone staircase"
        assert "prompt" not in prompt_item

        design = http.get("/v1/od/design-templates/dt1")
        assert design.status_code == 200
        assert design.json()["body"] == "<html>full template</html>"
        assert "fsPath" not in design.json()
        example = http.get("/v1/od/design-templates/dt1/example")
        assert example.status_code == 200
        assert example.text == "<html>example</html>"
        assert example.headers["content-security-policy"] == (
            "sandbox allow-scripts; connect-src http: https:"
        )

        prompt = http.get("/v1/od/prompt-templates/pt1")
        assert prompt.status_code == 200
        assert prompt.json()["promptTemplate"]["prompt"] == "a long prompt body"
        prompt_example = http.get("/v1/od/prompt-templates/pt1/example")
        assert prompt_example.json() == prompt.json()
        missing = http.get("/v1/od/prompt-templates/absent")
        assert missing.status_code == 404
        assert missing.json()["error"]["code"] == "not_found"

    paths = [request["path"] for request in state.requests]
    assert "/api/design-templates/dt1" in paths
    assert "/api/skills/dt1/example" in paths
    assert "/api/prompt-templates/image/pt1" in paths
    assert "/api/prompt-templates/image/absent" in paths
    assert "/api/prompt-templates/video/absent" in paths
    assert "/api/prompt-templates/video/pt1" not in paths


def test_runs_and_live_artifacts_forward_only_documented_queries(
    daemon: Any, tmp_path: Path
) -> None:
    state, url = daemon
    app, _client, _assets, _jobs = _build_app(url, tmp_path)
    with TestClient(app) as http:
        runs = http.get(
            "/v1/od/runs?projectId=p1&conversationId=c1&status=succeeded"
        )
        assert runs.status_code == 200
        rejected_runs = http.get("/v1/od/runs?after=10")
        assert rejected_runs.status_code == 400
        assert rejected_runs.json()["error"]["code"] == "invalid_request"

        missing = http.get("/v1/od/live-artifacts")
        assert missing.status_code == 400
        listed = http.get("/v1/od/live-artifacts?projectId=p1")
        assert listed.status_code == 200
        preview_missing = http.get("/v1/od/live-artifacts/l1/preview")
        assert preview_missing.status_code == 400
        preview = http.get("/v1/od/live-artifacts/l1/preview?projectId=p1")
        assert preview.status_code == 200
        variant = http.get(
            "/v1/od/live-artifacts/l1/preview?projectId=p1&variant=template"
        )
        assert variant.status_code == 400
        refresh_missing = http.post("/v1/od/live-artifacts/l1/refresh")
        assert refresh_missing.status_code == 400
        refresh = http.post("/v1/od/live-artifacts/l1/refresh?projectId=p1")
        assert refresh.status_code == 200
        refresh_body = http.post(
            "/v1/od/live-artifacts/l1/refresh?projectId=p1", json={}
        )
        assert refresh_body.status_code == 400

    assert any(
        request["path"]
        == "/api/runs?projectId=p1&conversationId=c1&status=succeeded"
        for request in state.requests
    )
    assert any(
        request["path"] == "/api/live-artifacts?projectId=p1"
        for request in state.requests
    )
    assert not any("after=10" in request["path"] for request in state.requests)
    assert not any(
        "variant=template" in request["path"] for request in state.requests
    )
