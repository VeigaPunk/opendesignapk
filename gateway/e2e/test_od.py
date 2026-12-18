"""Live contract tests for the Open Design proxy.

The allowlist sweep reaches every route in ``opdgw.od.routes`` against the real
daemon. Daemon-truthful refusals (400/404/409/422) count as reached; a 5xx or the
gateway's own routing 404 is a contract failure.

Header stripping, the security headers, the non-allowlist guarantee and the SSE
framing/scrubbing contract use a real temporary gateway in front of a local
recording HTTP server. Scrubbing of live payloads and the preview capabilities run
against the real daemon; no paid provider call and no design run is ever submitted:
the run-create case sends an invalid submission that the daemon rejects before a
run exists.
"""

from __future__ import annotations

import json
import re
import threading
import time
import urllib.parse
import uuid
from dataclasses import dataclass, field
from datetime import UTC, datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import httpx
import pytest

from opdgw import od

from .live import Gateway, allocate_port, od_gate, temporary_gateway

OD = "/v1/od"
#: The same prefix without ``/v1``: the Gateway helpers prepend it themselves.
ODP = "/od"
ABSENT = "e2e-absent-id"
#: The sandbox every previewed design document is served under: scripts run, and only
#: HTTP(S) may leave the frame, because a WebSocket never reaches the app's pinned client.
SANDBOX_CSP = "sandbox allow-scripts; connect-src http: https:"
INDEX_HTML = (
    b'<!doctype html><html><body><h1>contract preview</h1>'
    b'<script>document.title = "preview"</script></body></html>'
)
SIBLING_HTML = b"<!doctype html><html><body><h1>sibling secret</h1></body></html>"

#: The gateway router's own 404 texts. A daemon refusal never uses either.
GATEWAY_ROUTING_404 = frozenset({"Not found.", "Unknown Open Design route"})

#: Path-bearing daemon fields that must be dropped, never re-emitted.
FORBIDDEN_PATH_KEYS = frozenset(
    {
        "basedir",
        "cwd",
        "eventslogpath",
        "fspath",
        "localpath",
        "resolveddir",
        "resolvedsource",
        "skillroot",
    }
)

#: Credential-bearing names, matching ``opdgw.od``'s normalized-key rules.
SECRET_KEYS = frozenset(
    {
        "authorization",
        "bearer",
        "cookie",
        "cookies",
        "credential",
        "credentials",
        "accesstoken",
        "refreshtoken",
        "idtoken",
        "apitoken",
        "apikey",
        "secret",
        "secretkey",
        "privatekey",
        "accesskey",
        "password",
        "passwd",
        "tooltokenexpiresat",
    }
)
SECRET_SUFFIX_RE = re.compile(r"(?:apikey|secretkey|privatekey|accesskey|token|secret|password|passwd)$")

#: Absolute host paths: no proxied value may contain one.
HOST_PATH_RE = re.compile(
    r"(?<![\w./-])/(?:home|root|tmp|var|mnt|srv|opt|usr|etc|fast|Users)(?:/[\w.@%+-]+)+"
)


def _normalized_key(key: str) -> str:
    return re.sub(r"[^a-z0-9]", "", key.lower())


def _assert_redacted(value: Any, where: str) -> None:
    if isinstance(value, dict):
        assert all(item in (None, "[redacted]") for item in value.values()), where
    else:
        assert value in (None, "[redacted]"), where


def _assert_scrubbed(value: Any, where: str = "$") -> None:
    """Recursively assert a proxied JSON value carries no host path or secret."""
    if isinstance(value, dict):
        for key, item in value.items():
            assert isinstance(key, str), where
            normalized = _normalized_key(key)
            assert normalized not in FORBIDDEN_PATH_KEYS, f"{where}: dropped path key {key!r} leaked"
            if normalized == "donekey" or normalized in SECRET_KEYS or SECRET_SUFFIX_RE.search(normalized):
                _assert_redacted(item, f"{where}.{key}")
            _assert_scrubbed(item, f"{where}.{key}")
    elif isinstance(value, list):
        for index, item in enumerate(value):
            _assert_scrubbed(item, f"{where}[{index}]")
    elif isinstance(value, str):
        match = HOST_PATH_RE.search(value)
        assert match is None, f"{where}: absolute host path leaked"


@dataclass(frozen=True)
class RouteCase:
    name: str
    method: str
    path: str
    action: str = "simple"
    target: str = ""
    body: Any = None
    content: bytes | None = None
    content_type: str | None = None


#: Every (method, gateway path) in ``opdgw.od.routes``, called once for real.
#: Project-scoped cases use the suite's own project; catalogs use ids discovered
#: from the live list endpoints, with an absent id when the catalog is empty.
CASES: tuple[RouteCase, ...] = (
    RouteCase("delete-project", "DELETE", f"{OD}/projects/{{id}}", "delete_project", "project"),
    RouteCase("agents", "GET", f"{OD}/agents"),
    RouteCase("brands", "GET", f"{OD}/brands"),
    RouteCase("brand", "GET", f"{OD}/brands/{{id}}", target="brand"),
    RouteCase("critique-conformance", "GET", f"{OD}/critique/conformance"),
    RouteCase("design-systems", "GET", f"{OD}/design-systems"),
    RouteCase("design-system", "GET", f"{OD}/design-systems/{{id}}", target="design_system"),
    RouteCase("design-system-preview", "GET", f"{OD}/design-systems/{{id}}/preview", target="design_system"),
    RouteCase("design-system-showcase", "GET", f"{OD}/design-systems/{{id}}/showcase", target="design_system"),
    RouteCase("design-templates", "GET", f"{OD}/design-templates"),
    RouteCase("design-template", "GET", f"{OD}/design-templates/{{id}}", target="design_template"),
    RouteCase(
        "design-template-example", "GET", f"{OD}/design-templates/{{id}}/example", target="design_template"
    ),
    RouteCase("live-artifacts", "GET", f"{OD}/live-artifacts?projectId={{project}}"),
    RouteCase(
        "live-artifact-preview",
        "GET",
        f"{OD}/live-artifacts/{{id}}/preview?projectId={{project}}",
        target="live_artifact",
    ),
    RouteCase("media-models", "GET", f"{OD}/media/models"),
    RouteCase("app-config", "GET", f"{OD}/app-config"),
    RouteCase(
        "app-config-update",
        "PUT",
        f"{OD}/app-config",
        body={"unexpected": "e2e sweep"},
    ),
    RouteCase("vela-status", "GET", f"{OD}/vela/status"),
    RouteCase("media-config", "GET", f"{OD}/media/config"),
    RouteCase("orbit-status", "GET", f"{OD}/orbit/status"),
    RouteCase("connectors", "GET", f"{OD}/connectors"),
    RouteCase("connectors-status", "GET", f"{OD}/connectors/status"),
    RouteCase(
        "connectors-composio-config", "GET", f"{OD}/connectors/composio/config"
    ),
    RouteCase("mcp-servers", "GET", f"{OD}/mcp/servers"),
    RouteCase("memory-list", "GET", f"{OD}/memory"),
    RouteCase("memory-tree", "GET", f"{OD}/memory/tree"),
    RouteCase("memory-entry", "GET", f"{OD}/memory/{{id}}", target="memory"),
    RouteCase(
        "memory-update",
        "PUT",
        f"{OD}/memory/{{id}}",
        target="memory",
        body={"type": "bogus", "name": "e2e sweep"},
    ),
    RouteCase("marketplaces", "GET", f"{OD}/marketplaces"),
    RouteCase("marketplace", "GET", f"{OD}/marketplaces/{{id}}", target="marketplace"),
    RouteCase(
        "marketplace-plugins",
        "GET",
        f"{OD}/marketplaces/{{id}}/plugins",
        target="marketplace",
    ),
    RouteCase("automation-templates", "GET", f"{OD}/automation-templates"),
    RouteCase(
        "automation-template",
        "GET",
        f"{OD}/automation-templates/{{id}}",
        target="automation_template",
    ),
    RouteCase("automation-proposals", "GET", f"{OD}/automation-proposals"),
    RouteCase(
        "automation-proposal",
        "GET",
        f"{OD}/automation-proposals/{{id}}",
        target="automation_proposal",
    ),
    RouteCase(
        "automation-proposal-apply",
        "POST",
        f"{OD}/automation-proposals/{{id}}/apply",
        target="automation_proposal",
    ),
    RouteCase(
        "automation-proposal-reject",
        "POST",
        f"{OD}/automation-proposals/{{id}}/reject",
        target="automation_proposal",
        body={"reason": "e2e sweep"},
    ),
    RouteCase("routine-create", "POST", f"{OD}/routines", body={}),
    RouteCase("routine", "GET", f"{OD}/routines/{{id}}", target="routine"),
    RouteCase(
        "routine-update",
        "PATCH",
        f"{OD}/routines/{{id}}",
        target="routine",
        body={"name": "e2e sweep rename"},
    ),
    RouteCase("routine-delete", "DELETE", f"{OD}/routines/{{id}}", target="routine"),
    RouteCase(
        "routine-runs",
        "GET",
        f"{OD}/routines/{{id}}/runs?limit=5",
        target="routine",
    ),
    RouteCase("plugins", "GET", f"{OD}/plugins"),
    RouteCase("plugin", "GET", f"{OD}/plugins/{{id}}", target="plugin"),
    RouteCase("preview-file", "GET", f"{OD}/preview/{{scope}}/{{path:path}}", "preview_file"),
    RouteCase("projects", "GET", f"{OD}/projects"),
    RouteCase("project", "GET", f"{OD}/projects/{{id}}", target="project"),
    RouteCase(
        "project-update",
        "PATCH",
        f"{OD}/projects/{{id}}",
        target="project",
        body={"name": "e2e od contract project"},
    ),
    RouteCase("conversations", "GET", f"{OD}/projects/{{id}}/conversations", target="project"),
    RouteCase("deployments", "GET", f"{OD}/projects/{{id}}/deployments", target="project"),
    RouteCase("export-manifest", "GET", f"{OD}/projects/{{id}}/export/manifest", target="project"),
    RouteCase("files", "GET", f"{OD}/projects/{{id}}/files", target="project"),
    RouteCase(
        "project-file-write",
        "POST",
        f"{OD}/projects/{{id}}/files",
        target="project",
        body={"name": "../escape.txt", "content": "e2e sweep"},
    ),
    RouteCase(
        "project-file-raw",
        "GET",
        f"{OD}/projects/{{id}}/files/{{name:path}}",
        target="project",
    ),
    RouteCase(
        "project-file-text-preview",
        "GET",
        f"{OD}/projects/{{id}}/text-preview/{{name:path}}?limit=2048&cacheBust=1",
        target="project",
    ),
    RouteCase("project-upload", "POST", f"{OD}/projects/{{id}}/upload", target="project"),
    RouteCase(
        "project-archive-batch",
        "POST",
        f"{OD}/projects/{{id}}/archive/batch",
        target="project",
        body={"files": []},
    ),
    RouteCase(
        "project-file-versions",
        "GET",
        f"{OD}/projects/{{id}}/files/{{name:path}}/versions?bootstrap=0",
        target="project",
    ),
    RouteCase(
        "project-file-version",
        "GET",
        f"{OD}/projects/{{id}}/files/{{name:path}}/versions/{{versionId}}",
        target="project",
    ),
    RouteCase(
        "project-file-version-restore",
        "POST",
        f"{OD}/projects/{{id}}/files/{{name:path}}/versions/{{versionId}}/restore",
        target="project",
        body={},
    ),
    RouteCase("project-tabs", "GET", f"{OD}/projects/{{id}}/tabs", target="project"),
    RouteCase(
        "project-tabs-update",
        "PUT",
        f"{OD}/projects/{{id}}/tabs",
        target="project",
        body={"tabs": ["index.html"], "active": "index.html"},
    ),
    RouteCase(
        "project-events",
        "GET",
        f"{OD}/projects/{{id}}/events",
        "project_events",
        "project",
    ),
    RouteCase(
        "conversation-create",
        "POST",
        f"{OD}/projects/{{id}}/conversations",
        target="project",
        body={"sessionMode": "bogus"},
    ),
    RouteCase(
        "conversation-update",
        "PATCH",
        f"{OD}/projects/{{id}}/conversations/{{cid}}",
        target="project",
        body={"title": "e2e sweep"},
    ),
    RouteCase(
        "conversation-delete",
        "DELETE",
        f"{OD}/projects/{{id}}/conversations/{{cid}}",
        target="project",
    ),
    RouteCase(
        "conversation-messages",
        "GET",
        f"{OD}/projects/{{id}}/conversations/{{cid}}/messages",
        target="project",
    ),
    RouteCase(
        "conversation-message-save",
        "PUT",
        f"{OD}/projects/{{id}}/conversations/{{cid}}/messages/{{mid}}",
        target="project",
        body={"role": "user", "content": "e2e sweep"},
    ),
    RouteCase(
        "run-feedback",
        "POST",
        f"{OD}/runs/{{id}}/feedback",
        body={"rating": "positive"},
    ),
    RouteCase(
        "run-steer",
        "POST",
        f"{OD}/runs/{{id}}/steer",
        body={"text": "e2e sweep"},
    ),
    RouteCase("run-notices", "GET", f"{OD}/run-notices"),
    RouteCase(
        "critique-interrupt",
        "POST",
        f"{OD}/projects/{{id}}/critique/{{runId}}/interrupt",
        target="project",
    ),
    RouteCase(
        "figma-import",
        "POST",
        f"{OD}/projects/{{id}}/figma/import",
        target="project",
    ),
    RouteCase("project-folders", "GET", f"{OD}/projects/{{id}}/folders", target="project"),
    RouteCase(
        "project-folder-create",
        "POST",
        f"{OD}/projects/{{id}}/folders",
        action="create_folder",
        target="project",
    ),
    RouteCase(
        "project-folder-delete",
        "DELETE",
        f"{OD}/projects/{{id}}/folders",
        action="delete_folder",
        target="project",
    ),
    RouteCase(
        "file-rename",
        "POST",
        f"{OD}/projects/{{id}}/files/rename",
        target="project",
        body={"from": "e2e-missing-a.txt", "to": "e2e-missing-b.txt"},
    ),
    RouteCase(
        "file-delete",
        "DELETE",
        f"{OD}/projects/{{id}}/files/{{name:path}}",
        action="delete_missing_file",
        target="project",
    ),
    RouteCase(
        "file-preview",
        "GET",
        f"{OD}/projects/{{id}}/files/{{name:path}}/preview",
        "files_preview",
        "project",
    ),
    RouteCase("media-tasks", "GET", f"{OD}/projects/{{id}}/media/tasks", target="project"),
    # Without ``confirm: true`` the gateway refuses before the daemon sees it, so
    # the sweep exercises the route without spending anything.
    RouteCase(
        "media-generate",
        "POST",
        f"{OD}/projects/{{id}}/media/generate",
        target="project",
        body={"surface": "video", "model": "vela/magi-2", "prompt": "e2e sweep"},
    ),
    # An id the daemon has never seen: it answers 404 before any work starts.
    RouteCase("media-wait", "POST", f"{OD}/media/tasks/{{id}}/wait", body={}),
    RouteCase("preview-url", "GET", f"{OD}/projects/{{id}}/preview-url", target="project"),
    RouteCase("prompt-templates", "GET", f"{OD}/prompt-templates"),
    RouteCase("prompt-template", "GET", f"{OD}/prompt-templates/{{id}}", target="prompt_template"),
    RouteCase(
        "prompt-template-example",
        "GET",
        f"{OD}/prompt-templates/{{id}}/example",
        target="prompt_template",
    ),
    RouteCase("routines", "GET", f"{OD}/routines"),
    RouteCase("runs", "GET", f"{OD}/runs"),
    RouteCase("run", "GET", f"{OD}/runs/{{id}}", target="run"),
    RouteCase("run-events", "GET", f"{OD}/runs/{{id}}/events", "run_events", "run"),
    RouteCase("skills", "GET", f"{OD}/skills"),
    RouteCase("skill", "GET", f"{OD}/skills/{{id}}", target="skill"),
    RouteCase("skill-example", "GET", f"{OD}/skills/{{id}}/example", target="skill"),
    RouteCase("status", "GET", f"{OD}/status"),
    RouteCase("templates", "GET", f"{OD}/templates"),
    RouteCase(
        "brand-extract",
        "POST",
        f"{OD}/brands/extract",
        body={"name": "e2e sweep brand"},
    ),
    RouteCase("clip", "POST", f"{OD}/clip", "clip"),
    RouteCase(
        "design-system-import",
        "POST",
        f"{OD}/design-systems/import",
        body={"source": "bogus"},
    ),
    RouteCase(
        "import-claude-design",
        "POST",
        f"{OD}/import/claude-design",
        "import_zip",
        content=b"PK\x03\x04not-a-zip",
        content_type="application/zip",
    ),
    RouteCase(
        "import-folder",
        "POST",
        f"{OD}/import/folder",
        body={"baseDir": "/nonexistent/opd-e2e-import-folder"},
    ),
    RouteCase(
        "live-artifact-refresh",
        "POST",
        f"{OD}/live-artifacts/{{id}}/refresh?projectId={{project}}",
        target="live_artifact",
    ),
    # Applying or uninstalling a live plugin would mutate the shared daemon; an
    # absent id is refused by the daemon before either write does anything.
    RouteCase("plugin-install", "POST", f"{OD}/plugins/install", body={}),
    RouteCase("plugin-apply", "POST", f"{OD}/plugins/{{id}}/apply"),
    RouteCase("plugin-uninstall", "POST", f"{OD}/plugins/{{id}}/uninstall"),
    RouteCase("create-project", "POST", f"{OD}/projects", "create_project", body={"name": "e2e sweep create"}),
    RouteCase(
        "critique",
        "POST",
        f"{OD}/projects/{{id}}/critique",
        target="project",
        body={"fileName": "../escape.html"},
    ),
    RouteCase("deploy", "POST", f"{OD}/projects/{{id}}/deploy", target="project", body={}),
    RouteCase(
        "deploy-preflight",
        "POST",
        f"{OD}/projects/{{id}}/deploy/preflight",
        target="project",
        body={},
    ),
    RouteCase("duplicate-project", "POST", f"{OD}/projects/{{id}}/duplicate", "duplicate", "project"),
    RouteCase(
        "export",
        "POST",
        f"{OD}/projects/{{id}}/export",
        target="project",
        body={"format": "bogus"},
    ),
    RouteCase(
        "preview-scope",
        "POST",
        f"{OD}/projects/{{id}}/preview-scope",
        "preview_scope",
        "project",
    ),
    RouteCase("push", "POST", f"{OD}/projects/{{id}}/push", "push", "project"),
    RouteCase("run-routine", "POST", f"{OD}/routines/{{id}}/run", target="routine"),
    RouteCase(
        "start-run",
        "POST",
        f"{OD}/runs",
        body={"submission": {"id": "e2e-sweep", "source": "bogus"}},
    ),
    RouteCase("cancel-run", "POST", f"{OD}/runs/{{id}}/cancel", target="run"),
)

_DUMMY = SimpleNamespace(
    project="e2e-project",
    design_system="e2e-design-system",
    skill="e2e-skill",
    plugin="e2e-plugin",
    design_template="e2e-design-template",
    prompt_template="e2e-prompt-template",
    brand=ABSENT,
    live_artifact=ABSENT,
    routine=ABSENT,
    run=ABSENT,
    memory="e2e_absent_memory",
)


@dataclass
class SweepState:
    project: str
    design_system: str
    skill: str
    plugin: str
    design_template: str
    prompt_template: str
    run: str
    brand: str = ABSENT
    live_artifact: str = ABSENT
    routine: str = ABSENT
    memory: str = "e2e_absent_memory"
    created_projects: list[str] = field(default_factory=list)


@dataclass
class Result:
    status: int
    payload: Any = None
    headers: Any = field(default_factory=dict)


def _fill(case: RouteCase, state: Any) -> str:
    value = getattr(state, case.target, ABSENT) if case.target else ABSENT
    path = case.path.replace("{id}", urllib.parse.quote(value, safe=""))
    path = path.replace("{project}", urllib.parse.quote(state.project, safe=""))
    path = path.replace("{scope}", "a" * 43)
    path = path.replace("{name:path}", "index.html")
    path = path.replace("{path:path}", "index.html")
    path = path.replace("{cid}", ABSENT)
    path = path.replace("{mid}", ABSENT)
    path = path.replace("{runId}", ABSENT)
    path = path.replace("{versionId}", "e2e-absent-version")
    return path


def _result(response: httpx.Response) -> Result:
    try:
        payload = response.json()
    except (ValueError, UnicodeDecodeError):
        payload = None
    return Result(response.status_code, payload, response.headers)


def _project_id(payload: Any) -> str | None:
    if not isinstance(payload, dict):
        return None
    project = payload.get("project")
    if isinstance(project, dict) and isinstance(project.get("id"), str):
        return project["id"]
    if isinstance(payload.get("id"), str):
        return payload["id"]
    return None


def _first_id(items: Any) -> str:
    if isinstance(items, list):
        for item in items:
            if isinstance(item, dict) and isinstance(item.get("id"), str) and item["id"]:
                return item["id"]
    return ABSENT


def _first_run(gw: Gateway) -> str:
    """The first run the daemon lists, finished runs of a restarted daemon included.

    The unfiltered list holds only the runs this daemon process started; a run that
    finished before a restart is still listed under its project.
    """
    run_id = _first_id(gw.get(f"{ODP}/runs").get("runs") or [])
    if run_id != ABSENT:
        return run_id
    for project in gw.get(f"{ODP}/projects").get("projects") or []:
        project_id = project.get("id") if isinstance(project, dict) else None
        if isinstance(project_id, str) and project_id:
            query = urllib.parse.urlencode({"projectId": project_id})
            run_id = _first_id(gw.get(f"{ODP}/runs?{query}").get("runs") or [])
            if run_id != ABSENT:
                return run_id
    return ABSENT


def _gateway_path(path: str) -> str:
    return path.removeprefix("/v1")


def _create_project(gw: Gateway, name: str) -> dict[str, Any]:
    response = gw.request("POST", f"{ODP}/projects", (200, 201), json={"name": name})
    payload = response.json()
    project = payload.get("project")
    assert isinstance(project, dict), payload
    assert isinstance(project.get("id"), str) and project["id"], payload
    return project


def _push_file(
    gw: Gateway,
    project_id: str,
    name: str,
    content: bytes,
    mime: str,
) -> dict[str, Any]:
    asset = gw.upload(name, content, mime)
    try:
        created = gw.request(
            "POST", f"{ODP}/projects/{project_id}/push", 202, json={"assetId": asset["id"], "name": name}
        ).json()
        job = gw.wait(created["id"], timeout=120)
        assert job["result"]["file"] == name, job["result"]
        assert job["result"]["bytes"] == len(content), job["result"]
        return job
    finally:
        gw.request("DELETE", f"/assets/{asset['id']}", 204)


def _valid_scope_payload(gw: Gateway, payload: Any) -> bool:
    if not isinstance(payload, dict):
        return False
    scope = payload.get("scope")
    url = payload.get("url")
    expires = payload.get("expiresAt")
    if not isinstance(scope, str) or len(scope) != 43:
        return False
    if not isinstance(url, str) or not url.startswith(f"{gw.url}{OD}/preview/{scope}/"):
        return False
    if not isinstance(expires, str) or not expires.endswith("Z"):
        return False
    try:
        datetime.fromisoformat(expires.replace("Z", "+00:00"))
    except ValueError:
        return False
    return True


@pytest.fixture(scope="session")
def od_project(gw, od_url):
    project = _create_project(gw, "e2e od contract project")
    project_id = project["id"]
    try:
        _push_file(gw, project_id, "index.html", INDEX_HTML, "text/html")
        files = gw.get(f"{ODP}/projects/{project_id}/files")["files"]
        assert any(entry.get("name") == "index.html" for entry in files), files
        yield project_id
    finally:
        gw.request("DELETE", f"{ODP}/projects/{project_id}", (200, 204, 404))


@pytest.fixture(scope="session")
def sibling_project(gw, od_url):
    project = _create_project(gw, "e2e od sibling project")
    project_id = project["id"]
    try:
        _push_file(gw, project_id, "sibling.html", SIBLING_HTML, "text/html")
        yield project_id
    finally:
        gw.request("DELETE", f"{ODP}/projects/{project_id}", (200, 204, 404))


@pytest.fixture(scope="session")
def od_ids(gw, od_url):
    systems = gw.get(f"{ODP}/design-systems?summary=1").get("items") or []
    skills = gw.get(f"{ODP}/skills?summary=1").get("items") or []
    plugins = gw.get(f"{ODP}/plugins?summary=1").get("items") or []
    design_templates = gw.get(f"{ODP}/design-templates").get("designTemplates") or []
    prompt_templates = gw.get(f"{ODP}/prompt-templates").get("promptTemplates") or []
    return {
        "design_system": _first_id(systems),
        "skill": _first_id(skills),
        "plugin": _first_id(plugins),
        "design_template": _first_id(design_templates),
        "prompt_template": _first_id(prompt_templates),
        "run": _first_run(gw),
    }


@pytest.fixture(scope="session")
def sweep_state(gw, od_project, sibling_project, od_ids):
    state = SweepState(project=od_project, **od_ids)
    yield state
    for project_id in state.created_projects:
        gw.request("DELETE", f"{ODP}/projects/{project_id}", (200, 204, 404))


def _assert_reached(case: RouteCase, result: Result) -> None:
    if 200 <= result.status < 300:
        return
    if result.status >= 500:
        code = None
        if isinstance(result.payload, dict) and isinstance(result.payload.get("error"), dict):
            code = result.payload["error"].get("code")
        pytest.fail(f"{case.method} {case.path}: gateway answered {result.status} ({code})")
    assert result.status in {400, 404, 409, 422}, (
        f"{case.method} {case.path}: unexpected status {result.status}"
    )
    payload = result.payload
    assert isinstance(payload, dict), f"{case.method} {case.path}: non-JSON error"
    error = payload.get("error")
    assert isinstance(error, dict), f"{case.method} {case.path}: no error envelope"
    assert isinstance(error.get("code"), str) and error["code"], case.name
    assert isinstance(error.get("retryable"), bool), case.name
    assert isinstance(error.get("message"), str) and error["message"], case.name
    assert error["message"] not in GATEWAY_ROUTING_404, (
        f"{case.method} {case.path}: allowlisted route is missing from the gateway table"
    )


def _simple(gw: Gateway, case: RouteCase, state: SweepState) -> Result:
    path = _fill(case, state)
    kwargs: dict[str, Any] = {}
    if case.body is not None:
        kwargs["json"] = case.body
    if case.content is not None:
        kwargs["content"] = case.content
        kwargs["headers"] = {"Content-Type": case.content_type or "application/octet-stream"}
    response = gw.call(case.method, _gateway_path(path), **kwargs)
    return _result(response)


def _stream_run_events(gw: Gateway, path: str) -> Result:
    with gw.http.stream(
        "GET", path, headers=gw.headers, timeout=httpx.Timeout(15, read=15)
    ) as response:
        if response.status_code >= 400:
            response.read()
            return _result(response)
        return Result(response.status_code, None, response.headers)


def _perform(gw: Gateway, case: RouteCase, state: SweepState) -> Result:
    if case.action == "simple":
        return _simple(gw, case, state)

    if case.action == "files_preview":
        result = _simple(gw, case, state)
        if result.status == 200:
            assert result.headers["content-type"].startswith("text/html")
            assert result.headers["content-security-policy"] == SANDBOX_CSP
            assert result.headers["referrer-policy"] == "no-referrer"
        return result

    if case.action == "preview_scope":
        response = gw.call(
            "POST", f"{ODP}/projects/{state.project}/preview-scope", json={"entry": "index.html"}
        )
        payload = _result(response).payload
        assert _valid_scope_payload(gw, payload), "preview-scope payload is incomplete"
        return _result(response)

    if case.action == "preview_file":
        minted = gw.request(
            "POST", f"{ODP}/projects/{state.project}/preview-scope", json={"entry": "index.html"}
        ).json()
        assert _valid_scope_payload(gw, minted), "preview-scope payload is incomplete"
        response = gw.http.get(minted["url"])
        assert response.status_code == 200, "preview capability did not serve the entry file"
        assert response.content == INDEX_HTML, "preview capability served different bytes"
        assert response.headers["content-security-policy"] == SANDBOX_CSP
        assert response.headers["referrer-policy"] == "no-referrer"
        return _result(response)

    if case.action == "delete_project":
        project = _create_project(gw, "e2e sweep delete")
        project_id = project["id"]
        state.created_projects.append(project_id)
        result = _result(gw.call("DELETE", f"{ODP}/projects/{project_id}"))
        if result.status in (200, 204):
            state.created_projects.remove(project_id)
            missing = gw.call("GET", f"{ODP}/projects/{project_id}")
            assert missing.status_code == 404, "deleted project is still readable"
        return result

    if case.action == "create_project":
        result = _simple(gw, case, state)
        if result.status in (200, 201):
            project_id = _project_id(result.payload)
            assert project_id, "created project response has no id"
            state.created_projects.append(project_id)
        return result

    if case.action == "duplicate":
        result = _simple(gw, case, state)
        if result.status in (200, 201):
            project_id = _project_id(result.payload)
            assert project_id, "duplicate response has no project id"
            state.created_projects.append(project_id)
        return result

    if case.action == "clip":
        name = f"e2e sweep clip {uuid.uuid4().hex[:8]}"
        response = gw.call(
            "POST",
            f"{ODP}/clip",
            json={
                "url": "https://example.com/",
                "title": name,
                "html": "<!doctype html><html><body>sweep clip</body></html>",
                "target": {"newProjectName": name},
            },
        )
        result = _result(response)
        assert result.status == 200, "clip did not answer a project"
        project_id = _project_id(result.payload)
        assert project_id, "clip response has no project id"
        state.created_projects.append(project_id)
        return result

    if case.action == "create_folder":
        name = f"e2e-sweep-{uuid.uuid4().hex[:8]}"
        result = _result(
            gw.call(
                "POST",
                f"{ODP}/projects/{state.project}/folders",
                json={"name": name},
            )
        )
        if result.status in (200, 201):
            cleanup = _result(
                gw.call(
                    "DELETE",
                    f"{ODP}/projects/{state.project}/folders",
                    json={"path": name},
                )
            )
            assert 200 <= cleanup.status < 300, "created folder could not be deleted"
        return result

    if case.action == "delete_folder":
        name = f"e2e-sweep-{uuid.uuid4().hex[:8]}"
        created = _result(
            gw.call(
                "POST",
                f"{ODP}/projects/{state.project}/folders",
                json={"name": name},
            )
        )
        assert 200 <= created.status < 300, "folder create failed before delete"
        return _result(
            gw.call(
                "DELETE",
                f"{ODP}/projects/{state.project}/folders",
                json={"path": name},
            )
        )

    if case.action == "delete_missing_file":
        name = f"e2e-missing-{uuid.uuid4().hex[:8]}.txt"
        return _result(
            gw.call(
                "DELETE",
                f"{ODP}/projects/{state.project}/files/{name}",
            )
        )

    if case.action == "import_zip":
        return _simple(gw, case, state)

    if case.action == "push":
        name = f"sweep-{uuid.uuid4().hex}.txt"
        content = b"e2e contract sweep"
        asset = gw.upload(name, content, "text/plain")
        try:
            result = _result(
                gw.call(
                    "POST",
                    f"{ODP}/projects/{state.project}/push",
                    json={"assetId": asset["id"], "name": name},
                )
            )
            assert result.status == 202, "push did not answer a job"
            job = gw.wait(result.payload["id"], timeout=120)
            assert job["result"]["file"] == name, job["result"]
            assert job["result"]["bytes"] == len(content), job["result"]
            return result
        finally:
            gw.request("DELETE", f"/assets/{asset['id']}", 204)

    if case.action in {"run_events", "project_events"}:
        return _stream_run_events(gw, _fill(case, state))

    raise AssertionError(f"unknown sweep action {case.action}")


def test_hardcoded_allowlist_matches_the_proxy_route_table():
    table = {
        (method, route.path) for route in od.routes for method in route.methods - {"HEAD"}
    }
    listed = {(case.method, case.path.split("?", 1)[0]) for case in CASES}
    assert listed == table


@pytest.mark.parametrize("case", CASES, ids=[case.name for case in CASES])
def test_allowlisted_route_reaches_the_daemon(gw, sweep_state, case):
    concrete = _fill(case, _DUMMY).split("?", 1)[0]
    assert any(
        case.method in route.methods and route.path_regex.fullmatch(concrete)
        for route in od.routes
    ), f"{case.method} {case.path} is not in the gateway route table"
    result = _perform(gw, case, sweep_state)
    _assert_reached(case, result)


# ── Recording upstream: non-allowlist paths and header stripping ─────────────


class _RecordingUpstream:
    def __init__(self) -> None:
        self.base_url = ""
        self.requests: list[dict[str, Any]] = []
        self.lock = threading.Lock()

    def handle(
        self,
        method: str,
        raw_path: str,
        headers: dict[str, str],
        body: bytes,
    ) -> tuple[int, dict[str, str], bytes]:
        path = urllib.parse.urlsplit(raw_path).path
        with self.lock:
            self.requests.append(
                {"method": method, "path": raw_path, "headers": headers, "body": body}
            )
        leak = {
            "content-type": "application/json",
            "set-cookie": "upstream=leak; Path=/",
            "x-upstream-secret": "do-not-forward",
        }
        if path == "/api/health":
            return 200, {"content-type": "application/json"}, b'{"status":"ok","version":"9.9.9"}'
        if path == "/api/version":
            return (
                200,
                {"content-type": "application/json"},
                b'{"version":{"version":"9.9.9","packaged":false}}',
            )
        if path == "/api/projects":
            if method == "POST":
                request = json.loads(body or b"{}")
                payload = {
                    "project": {
                        "id": request.get("id", "recorded-project"),
                        "name": request.get("name", "Recorded"),
                        "skillId": None,
                        "designSystemId": None,
                        "createdAt": 1_797_000_000_000,
                        "updatedAt": 1_797_000_000_000,
                    },
                    "conversationId": "recorded-conversation",
                }
                return 201, leak, json.dumps(payload).encode()
            return 200, leak, b'{"projects": []}'
        if path == "/api/design-systems/ds1/preview":
            leak.pop("content-type", None)
            leak["content-type"] = "text/html; charset=utf-8"
            return 200, leak, b"<!doctype html><html><body>recorded preview</body></html>"
        if path == "/api/projects/p1/raw/index.html":
            leak.pop("content-type", None)
            leak["content-type"] = "text/html; charset=utf-8"
            return 200, leak, b"<!doctype html><html><body>recorded raw</body></html>"
        if path == "/api/runs":
            payload = {
                "runs": [
                    {
                        "id": "recorded-run",
                        "projectId": "recorded-project",
                        "status": "running",
                        "createdAt": 1_797_000_000_000,
                        "eventsLogPath": (
                            "/srv/project/.local/share/opendesign/runs/recorded-run/events.jsonl"
                        ),
                        "cwd": "/srv/project/opendesign",
                    }
                ]
            }
            return 200, {"content-type": "application/json"}, json.dumps(payload).encode()
        if path == "/api/runs/recorded-run/events":
            return (
                200,
                {"content-type": "text/event-stream"},
                b'id: 41\nevent: token\ndata: {"delta":"writing /srv/project/app/index.html"}\n\n'
                b'id: 42\nevent: done\ndata: {"status":"ok","cwd":"/srv/project/opendesign",'
                b'"apiKey":"not-a-real-credential","path":"/srv/project/secret.txt"}\n\n',
            )
        if path == "/api/runs/oversized-run/events":
            frame_a = b'id: 1\nevent: token\ndata: {"delta":"start"}\n\n'
            frame_b = (
                b'id: 2\nevent: token\ndata: {"delta":"'
                + b"a" * (1024 * 1024 + 4096)
                + b'"}\n\n'
            )
            frame_c = b'id: 3\nevent: done\ndata: {"status":"ok"}\n\n'
            return 200, {"content-type": "text/event-stream"}, frame_a + frame_b + frame_c
        return (
            404,
            {"content-type": "application/json"},
            b'{"error":{"code":"NOT_FOUND","message":"recording upstream has no such route"}}',
        )


class _RecordingHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args: Any) -> None:
        return

    def _serve(self) -> None:
        length = int(self.headers.get("content-length") or 0)
        body = self.rfile.read(length) if length else b""
        headers = {key.lower(): value for key, value in self.headers.items()}
        upstream: _RecordingUpstream = self.server.state  # type: ignore[attr-defined]
        status, response_headers, payload = upstream.handle(self.command, self.path, headers, body)
        self.send_response(status)
        for key, value in response_headers.items():
            self.send_header(key, value)
        self.send_header("content-length", str(len(payload)))
        self.send_header("connection", "close")
        self.end_headers()
        if payload:
            self.wfile.write(payload)
        self.close_connection = True

    do_GET = _serve
    do_POST = _serve
    do_DELETE = _serve
    do_PUT = _serve
    do_PATCH = _serve


@pytest.fixture()
def recording_upstream():
    state = _RecordingUpstream()
    server = ThreadingHTTPServer(("127.0.0.1", 0), _RecordingHandler)
    server.daemon_threads = True
    server.state = state  # type: ignore[attr-defined]
    state.base_url = f"http://127.0.0.1:{server.server_address[1]}"
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield state
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


@pytest.fixture()
def recorded_gateway(tmp_path, recording_upstream):
    with temporary_gateway(
        tmp_path / "recorded", allocate_port(), daemon=recording_upstream.base_url
    ) as client:
        client.pair()
        yield client, recording_upstream


def test_non_allowlisted_paths_never_contact_the_daemon(recorded_gateway):
    client, upstream = recorded_gateway
    upstream.requests.clear()
    for path in ("/od/unknown", "/od/projects/x/secrets"):
        response = client.call("GET", path)
        assert response.status_code == 404, path
        payload = response.json()
        error = payload["error"]
        assert error["code"] == "not_found", path
        assert isinstance(error["message"], str) and error["message"], path
        assert isinstance(error["retryable"], bool), path
        assert response.headers["cache-control"] == "no-store", path
        assert response.headers["x-content-type-options"] == "nosniff", path
    assert upstream.requests == []


def test_inbound_and_upstream_headers_do_not_cross(recorded_gateway):
    client, upstream = recorded_gateway
    token = client.headers["Authorization"].removeprefix("Bearer ")
    assert token
    leak_headers = {
        "Cookie": "session=leak",
        "Origin": "https://evil.example",
        "X-Custom": "custom-leak",
    }

    upstream.requests.clear()
    response = client.call("GET", "/od/projects", headers=leak_headers)
    assert response.status_code == 200
    assert response.headers["cache-control"] == "no-store"
    assert response.headers["x-content-type-options"] == "nosniff"
    assert "set-cookie" not in response.headers
    assert "x-upstream-secret" not in response.headers
    assert "upstream=leak" not in response.text
    reads = [request for request in upstream.requests if request["path"] == "/api/projects"]
    assert len(reads) == 1
    sent = reads[0]["headers"]
    assert {"cookie", "origin", "x-custom"}.isdisjoint(sent)
    # The temporary gateway runs without OD_API_TOKEN, so no Authorization at all.
    assert "authorization" not in sent
    assert [name for name, value in sent.items() if token in value] == []

    upstream.requests.clear()
    response = client.call("POST", "/od/projects", json={"name": "recorded"}, headers=leak_headers)
    assert response.status_code == 201
    assert response.headers["cache-control"] == "no-store"
    assert "set-cookie" not in response.headers
    assert "x-upstream-secret" not in response.headers
    writes = [
        request
        for request in upstream.requests
        if request["path"] == "/api/projects" and request["method"] == "POST"
    ]
    assert len(writes) == 1
    sent = writes[0]["headers"]
    assert {"cookie", "origin", "x-custom"}.isdisjoint(sent)
    assert "authorization" not in sent
    assert [name for name, value in sent.items() if token in value] == []

    upstream.requests.clear()
    response = client.call("GET", "/od/design-systems/ds1/preview", headers=leak_headers)
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/html")
    assert response.headers["content-security-policy"] == SANDBOX_CSP
    assert response.headers["referrer-policy"] == "no-referrer"
    assert response.headers["cache-control"] == "no-store"
    assert response.headers["x-content-type-options"] == "nosniff"
    assert "set-cookie" not in response.headers
    assert "x-upstream-secret" not in response.headers
    sent = upstream.requests[-1]["headers"]
    assert {"cookie", "origin", "x-custom"}.isdisjoint(sent)
    assert "authorization" not in sent

    upstream.requests.clear()
    response = client.call("GET", "/od/projects/p1/files/index.html/preview", headers=leak_headers)
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/html")
    assert response.headers["content-security-policy"] == SANDBOX_CSP
    assert response.headers["referrer-policy"] == "no-referrer"
    assert response.headers["cache-control"] == "no-store"
    assert "set-cookie" not in response.headers
    assert "x-upstream-secret" not in response.headers
    assert upstream.requests[-1]["path"] == "/api/projects/p1/raw/index.html"
    sent = upstream.requests[-1]["headers"]
    assert {"cookie", "origin", "x-custom"}.isdisjoint(sent)
    assert "authorization" not in sent


# ── Real-daemon sanctions and scrubbing ─────────────────────────────────────


def test_od_status_reports_the_live_daemon(gw, od_url):
    status = gw.get(f"{ODP}/status")
    for key in ("reachable", "daemonUrl", "version", "auth", "renderer"):
        assert key in status
    assert status["reachable"] is True
    assert status["daemonUrl"] == od_url.rstrip("/")
    assert isinstance(status["version"], str) and status["version"]
    assert isinstance(status["auth"], bool)
    assert status["renderer"] in {"desktop", "headless"}


def test_project_create_get_delete_round_trip(gw):
    response = gw.request("POST", f"{ODP}/projects", (200, 201), json={"name": "e2e od lifecycle"})
    created = response.json()
    project = created["project"]
    project_id = project["id"]
    try:
        assert project["name"] == "e2e od lifecycle"
        assert project["skillId"] is None
        assert project["designSystemId"] is None
        for stamp in ("createdAt", "updatedAt"):
            assert isinstance(project[stamp], int) and not isinstance(project[stamp], bool)
        assert isinstance(created["conversationId"], str) and created["conversationId"]
        detail = gw.get(f"{ODP}/projects/{project_id}")["project"]
        assert detail["id"] == project_id
        assert detail["name"] == "e2e od lifecycle"
        files = gw.get(f"{ODP}/projects/{project_id}/files")["files"]
        assert isinstance(files, list)
    finally:
        deleted = gw.request("DELETE", f"{ODP}/projects/{project_id}", (200, 204))
        assert deleted.status_code in (200, 204)
    gw.error("GET", f"{ODP}/projects/{project_id}", 404, "not_found")
    gw.error("DELETE", f"{ODP}/projects/{ABSENT}", 404, "not_found")


def test_od_media_surfaces_are_reachable(gw, od_project):
    models = gw.get(f"{ODP}/media/models")
    providers = models.get("providers")
    assert isinstance(providers, list) and providers
    for provider in providers:
        assert isinstance(provider.get("id"), str) and provider["id"]
        assert isinstance(provider.get("integrated"), bool)
    assert isinstance(models.get("image"), list)
    assert isinstance(models.get("video"), list)
    tasks = gw.get(f"{ODP}/projects/{od_project}/media/tasks")
    assert isinstance(tasks.get("tasks"), list)
    done = gw.get(f"{ODP}/projects/{od_project}/media/tasks?includeDone=true")
    assert isinstance(done.get("tasks"), list)


def _assert_no_host_root(text: str, label: str, gw) -> None:
    """No absolute path root, and none of this run's directories, may leak."""
    for root in {str(Path.home()), str(gw.data_dir), str(Path(gw.data_dir).parent)}:
        assert root not in text, f"{label}: leaked {root}"
    assert not re.search(r'"(?:/(?:home|fast|srv|var|opt|root|Users|tmp)/)', text), label


def _read_run_events(gw: Gateway, run_id: str) -> tuple[int, str, list[str]]:
    """Stream a run's events; status, content type and up to three data payloads."""
    data_lines: list[str] = []
    with gw.http.stream(
        "GET", f"{OD}/runs/{run_id}/events", headers=gw.headers, timeout=httpx.Timeout(15, read=15)
    ) as response:
        content_type = response.headers.get("content-type", "")
        if response.status_code != 200:
            response.read()
            return response.status_code, content_type, data_lines
        try:
            for line in response.iter_lines():
                if line.startswith("data:"):
                    data_lines.append(line[5:].strip())
                    if len(data_lines) >= 3:
                        break
        except httpx.ReadTimeout:
            pass
        return response.status_code, content_type, data_lines


def test_proxied_json_is_scrubbed_of_paths_and_secrets(gw, od_project, od_ids):
    payloads = {
        "projects": gw.get(f"{ODP}/projects"),
        "project": gw.get(f"{ODP}/projects/{od_project}"),
        "files": gw.get(f"{ODP}/projects/{od_project}/files"),
        "runs": gw.get(f"{ODP}/runs"),
    }
    files = payloads["files"]["files"]
    assert any(entry.get("name") == "index.html" for entry in files), files
    plugin_id = od_ids["plugin"]
    if plugin_id != ABSENT:
        response = gw.call("GET", f"{ODP}/plugins/{plugin_id}")
        assert response.status_code in {200, 404}, response.status_code
        if response.status_code == 200:
            payloads["plugin"] = response.json()
    for label, payload in payloads.items():
        text = json.dumps(payload)
        _assert_no_host_root(text, label, gw)
        _assert_scrubbed(payload, label)


def test_proxied_sse_is_scrubbed(gw, od_url, pytestconfig):
    # ``od_url`` gates on a reachable daemon before the list call below runs.
    run_id = _first_run(gw)
    if run_id == ABSENT:
        od_gate(pytestconfig, "no Open Design run exists to stream; one real design run needs --paid")
    status, content_type, data_lines = _read_run_events(gw, run_id)
    if status == 404:
        retry_id = _first_run(gw)
        if retry_id == ABSENT:
            od_gate(pytestconfig, f"run {run_id} disappeared between listing and opening its stream")
        status, content_type, data_lines = _read_run_events(gw, retry_id)
        if status == 404:
            label = f"run {run_id}" if retry_id == run_id else f"runs {run_id} and {retry_id}"
            od_gate(
                pytestconfig,
                f"{label} disappeared between listing and opening the stream (race)",
            )
    assert status == 200, f"run events answered {status}, not 200"
    assert content_type.startswith("text/event-stream"), content_type
    assert data_lines, "SSE stream carried no data frame"
    for index, frame in enumerate(data_lines):
        _assert_no_host_root(frame, f"sse frame {index}", gw)
    raw = "\n".join(data_lines)
    _assert_no_host_root(raw, "sse frame", gw)
    # An alternation, not a literal path, keeps this source free of host paths.
    assert not re.search(r"/(?:home|Users)/", raw), "SSE frame leaked a home path"
    parsed = 0
    for data in data_lines:
        try:
            payload = json.loads(data)
        except (ValueError, UnicodeError):
            continue
        parsed += 1
        _assert_scrubbed(payload, "sse")
    assert parsed, "SSE data frames were not JSON"


def test_recorded_run_sse_is_scrubbed(recorded_gateway):
    client, upstream = recorded_gateway

    runs = client.get(f"{ODP}/runs")
    assert [run["id"] for run in runs["runs"]] == ["recorded-run"]
    record = runs["runs"][0]
    assert "eventsLogPath" not in record
    assert "cwd" not in record
    _assert_no_host_root(json.dumps(runs), "recorded runs", client)

    with client.http.stream(
        "GET",
        f"/v1{ODP}/runs/recorded-run/events",
        headers=client.headers | {"Last-Event-ID": "41"},
        timeout=httpx.Timeout(15, read=15),
    ) as response:
        assert response.status_code == 200
        assert response.headers["content-type"].startswith("text/event-stream")
        body = b"".join(response.iter_bytes())
    assert b"id: 41" in body
    assert b"id: 42" in body
    assert b"[redacted]" in body
    for leaked in (b"/srv/project", b"not-a-real-credential"):
        assert leaked not in body, leaked
    parsed = 0
    for line in body.splitlines():
        if not line.startswith(b"data:"):
            continue
        try:
            payload = json.loads(line[5:].strip())
        except (ValueError, UnicodeError):
            continue
        parsed += 1
        _assert_scrubbed(payload, "sse")
    assert parsed >= 2, "recorded SSE data frames were not scrubbed JSON"

    forwarded = [
        request
        for request in upstream.requests
        if request["path"].startswith("/api/runs/recorded-run/events")
    ]
    assert forwarded
    assert forwarded[-1]["headers"]["last-event-id"] == "41"

    response = client.call("GET", f"{ODP}/runs/oversized-run/events")
    assert response.status_code == 200
    assert len(response.content) < 1024 * 1024
    assert b"id: 1" in response.content
    assert b"id: 2" not in response.content
    assert b"id: 3" not in response.content

    before = len(upstream.requests)
    bad = client.call(
        "GET", f"{ODP}/runs/recorded-run/events", headers={"Last-Event-ID": "not-a-cursor"}
    )
    assert bad.status_code == 400
    assert bad.json()["error"]["code"] == "invalid_request"
    assert len(upstream.requests) == before


# ── Preview capabilities ────────────────────────────────────────────────────


def test_preview_scope_serves_without_bearer_and_denies_siblings(gw, od_project, sibling_project):
    minted = gw.request(
        "POST", f"{ODP}/projects/{od_project}/preview-scope", json={"entry": "index.html"}
    ).json()
    assert _valid_scope_payload(gw, minted), "preview-scope payload is incomplete"
    expires = datetime.fromisoformat(minted["expiresAt"].replace("Z", "+00:00"))
    remaining = (expires - datetime.now(UTC)).total_seconds()
    assert 25 * 60 <= remaining <= 31 * 60, "preview scope lifetime is not 30 minutes"

    served = gw.http.get(minted["url"])
    assert served.status_code == 200, "preview capability did not serve without a bearer"
    assert served.content == INDEX_HTML
    assert served.headers["content-security-policy"] == SANDBOX_CSP
    assert served.headers["referrer-policy"] == "no-referrer"
    assert served.headers["cache-control"] == "no-store"
    assert served.headers["x-content-type-options"] == "nosniff"

    sibling_files = gw.get(f"{ODP}/projects/{sibling_project}/files")["files"]
    assert any(entry.get("name") == "sibling.html" for entry in sibling_files)
    denied = gw.http.get(urllib.parse.urljoin(minted["url"], "sibling.html"))
    assert denied.status_code == 404, "a sibling project's file crossed the scope"
    assert denied.text == "Not Found"
    assert "content-security-policy" not in denied.headers


def test_preview_scope_rejects_unknown_malformed_and_unsafe_paths(gw):
    unknown = "a" * 43
    for path in (
        f"{OD}/preview/{unknown}/index.html",
        f"{OD}/preview/short/index.html",
        f"{OD}/preview/{unknown}/b{'b' * 43}/index.html",
        f"{OD}/preview/{unknown}/%252e%252e%252findex.html",
        f"{OD}/preview/{unknown}/nested%2fsecret.html",
        f"{OD}/preview/{unknown}/a%5Cb.html",
    ):
        response = gw.call("GET", _gateway_path(path), public=True)
        assert response.status_code == 404, path
        assert response.text == "Not Found", path
        assert response.headers["cache-control"] == "no-store", path
        assert response.headers["x-content-type-options"] == "nosniff", path
        assert "content-security-policy" not in response.headers, path


def test_preview_scope_expires_after_its_ttl(tmp_path, od_project, od_url):
    with temporary_gateway(
        tmp_path / "expiry", allocate_port(), daemon=od_url, ttl=2
    ) as client:
        client.pair()
        minted = client.post(
            f"{ODP}/projects/{od_project}/preview-scope", {"entry": "index.html"}
        )
        assert _valid_scope_payload(client, minted), "preview-scope payload is incomplete"
        served = client.http.get(minted["url"])
        assert served.status_code == 200, "the short-lived scope did not serve before its TTL"
        assert served.headers["content-security-policy"] == SANDBOX_CSP
        time.sleep(2.5)
        expired = client.http.get(minted["url"])
        assert expired.status_code == 404, "the preview scope outlived its TTL"
        assert expired.text == "Not Found"


def test_preview_scope_cap_evicts_the_oldest(gw, od_project):
    first = gw.post(f"{ODP}/projects/{od_project}/preview-scope", {"entry": "index.html"})
    assert _valid_scope_payload(gw, first), "preview-scope payload is incomplete"
    last = first
    for _ in range(256):
        last = gw.post(f"{ODP}/projects/{od_project}/preview-scope", {"entry": "index.html"})
        assert _valid_scope_payload(gw, last), "preview-scope payload is incomplete"
    evicted = gw.http.get(first["url"])
    assert evicted.status_code == 404, "the 257th scope did not evict the oldest"
    assert evicted.text == "Not Found"
    live = gw.http.get(last["url"])
    assert live.status_code == 200, "the newest scope was not usable after the cap"
    assert live.content == INDEX_HTML
    assert live.headers["content-security-policy"] == SANDBOX_CSP
