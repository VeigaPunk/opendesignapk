"""Live Open Design workflows: exports, push, clip, critique and deploy.

A design run is deliberately absent from the executing tests: the daemon's
``/api/agents`` exposes provider-backed CLIs and priced AMR models only, so a run
would spend money. The skipped tests carry the intended contract and the reason.
"""

from __future__ import annotations

import hashlib
import io
import json
import os
import threading
import time
import uuid
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import httpx
import pytest

from .live import allocate_port, od_gate

#: The project DTO a clip answers, exactly as the proxy composes it.
CLIP_PROJECT_KEYS = {
    "id",
    "name",
    "skillId",
    "designSystemId",
    "createdAt",
    "updatedAt",
}

CLIP_PAGE = (
    b"<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
    b"<title>E2E clip page</title></head><body><h1>Clipped locally</h1>"
    b"</body></html>"
)

TERMINAL_RUN_STATUSES = {"succeeded", "failed", "canceled"}

#: The daemon's heartbeat interval for every SSE response (server.ts
#: SSE_KEEPALIVE_INTERVAL_MS = 25_000). A longer run must surface the comment.
SSE_KEEPALIVE_SECONDS = 25


@pytest.fixture(scope="module")
def clip_page_url():
    """A real loopback page, so the clip URL is reachable without the network."""

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(CLIP_PAGE)))
            self.end_headers()
            self.wfile.write(CLIP_PAGE)

        def log_message(self, fmt, *args):
            pass

    port = allocate_port()
    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield f"http://127.0.0.1:{port}/page.html"
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


@pytest.fixture
def tracked_projects(gw):
    """Every project a test creates, deleted even when an assertion fails."""
    project_ids: list[str] = []
    yield project_ids
    for project_id in project_ids:
        gw.request("DELETE", f"/od/projects/{project_id}", (200, 204, 404))


def create_project(gw, tracked: list[str], name: str | None = None) -> dict:
    name = name or f"E2E workflow {uuid.uuid4().hex[:8]}"
    payload = gw.request(
        "POST", "/od/projects", (200, 201), json={"name": name}
    ).json()
    project = payload["project"]
    assert project["id"] and project["name"] == name, payload
    tracked.append(project["id"])
    return project


def clip_project(
    gw, tracked: list[str], url: str, name: str | None = None
) -> dict:
    name = name or f"E2E clip {uuid.uuid4().hex[:8]}"
    payload = gw.post(
        "/od/clip", {"url": url, "target": {"newProjectName": name}}
    )
    project = payload.get("project")
    assert isinstance(project, dict), payload
    assert set(project) == CLIP_PROJECT_KEYS, project
    assert project["id"] and project["name"] == name, project
    assert isinstance(project["createdAt"], (int, float)), project
    assert isinstance(project["updatedAt"], (int, float)), project
    tracked.append(project["id"])
    return project


@pytest.fixture
def clipped_project(gw, tracked_projects, clip_page_url):
    return clip_project(gw, tracked_projects, clip_page_url)


def export_job_ids(gw) -> set[str]:
    return {
        job["id"] for job in gw.get("/jobs?kind=od.export&limit=200")["items"]
    }


def read_run_events(gw, run_id: str, *, deadline: float, last_event_id: int | None = None) -> dict:
    """Read one run's SSE stream until its terminal ``end`` frame.

    Keeps comment lines (``: keepalive``) and the exact framing, because the
    gateway must pass both through. The deadline is absolute monotonic time.
    """
    headers = dict(gw.headers)
    if last_event_id is not None:
        headers["Last-Event-ID"] = str(last_event_id)
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise AssertionError(f"no time left to read run {run_id} events")
    frames: list[dict] = []
    keepalives: list[str] = []
    fields: dict[str, str] = {}
    data: list[str] = []
    started = time.monotonic()
    try:
        with gw.http.stream(
            "GET",
            f"/v1/od/runs/{run_id}/events",
            headers=headers,
            timeout=httpx.Timeout(remaining, connect=10),
        ) as response:
            if response.status_code != 200:
                raise AssertionError(
                    f"run events answered {response.status_code}: {response.read()[:300]!r}"
                )
            content_type = response.headers.get("content-type", "")
            assert content_type.startswith("text/event-stream"), content_type
            for line in response.iter_lines():
                if time.monotonic() > deadline:
                    break
                if not line:
                    if data:
                        payload = "\n".join(data)
                        try:
                            parsed = json.loads(payload)
                        except ValueError:
                            parsed = None
                        frame = {
                            "event": fields.get("event", "message"),
                            "id": fields.get("id"),
                            "data": payload,
                            "json": parsed,
                        }
                        assert frame["id"] is not None, frame
                        assert frame["id"].isdigit(), frame
                        frames.append(frame)
                        if frame["event"] == "end":
                            return {
                                "frames": frames,
                                "keepalives": keepalives,
                                "lastId": max(int(item["id"]) for item in frames),
                                "terminal": frame,
                                "duration": time.monotonic() - started,
                            }
                    fields.clear()
                    data.clear()
                elif line.startswith(":"):
                    keepalives.append(line)
                else:
                    key, _, value = line.partition(":")
                    if key == "data":
                        data.append(value.lstrip())
                    else:
                        fields[key] = value.lstrip()
    except httpx.TimeoutException as exc:
        raise AssertionError(f"run {run_id} events timed out: {exc}") from None
    raise AssertionError(
        f"run {run_id} closed before its end frame after {len(frames)} frames; "
        f"last id {frames[-1]['id'] if frames else None}"
    )


def test_exports_manifest_html_and_zip(gw, clipped_project, clip_page_url):
    project_id = clipped_project["id"]
    manifest = gw.get(f"/od/projects/{project_id}/export/manifest")
    assert manifest["schema"] == "open-design.project-export-manifest.v1"
    assert manifest["projectId"] == project_id
    assert manifest["projectName"] == clipped_project["name"]
    assert manifest["entryFile"] == "index.html"
    entry = next(
        item for item in manifest["files"] if item["name"] == manifest["entryFile"]
    )
    assert entry["type"] == "file"
    assert entry["included"] is True
    assert entry["role"] == "entry"
    assert isinstance(manifest["artifacts"], list)

    for format_name, mime in (
        ("html", "text/html"),
        ("zip", "application/zip"),
    ):
        created = gw.request(
            "POST",
            f"/od/projects/{project_id}/export",
            202,
            json={"format": format_name},
        ).json()
        assert created["kind"] == "od.export"
        assert created["status"] in {"queued", "running", "succeeded"}, created
        assert created["input"]["projectId"] == project_id
        assert created["input"]["format"] == format_name
        job = gw.wait(created["id"], "succeeded", timeout=120)
        result = job["result"]
        assert result["projectId"] == project_id
        assert result["format"] == format_name
        assert result["contentType"].startswith(mime)
        assert result["bytes"] > 0
        assert job["assetIds"] == [result["assetId"]]

        asset = gw.get(f"/assets/{result['assetId']}")
        assert asset["origin"] == "od-export"
        assert asset["synthetic"] is False
        assert asset["jobId"] == job["id"]
        assert asset["bytes"] == result["bytes"]
        assert asset["mime"].startswith(mime)
        assert asset["provenance"] == {
            "projectId": project_id,
            "format": format_name,
            "fileName": result["fileName"],
        }
        content = gw.request("GET", f"/assets/{asset['id']}/content")
        body = content.content
        assert len(body) == asset["bytes"]
        assert hashlib.sha256(body).hexdigest() == asset["sha256"]
        assert content.headers["content-type"].startswith(asset["mime"])
        if format_name == "html":
            assert result["fileName"] == "index.html"
            assert b"<!doctype html>" in body.lower()
            assert clip_page_url.encode() in body
        else:
            assert result["fileName"].endswith(".zip")
            assert body[:4] == b"PK\x03\x04"
            assert "index.html" in zipfile.ZipFile(io.BytesIO(body)).namelist()


def test_headless_only_formats_and_invalid_format(gw, clipped_project, pytestconfig):
    renderer = gw.get("/od/status")["renderer"]
    if renderer == "desktop":
        od_gate(
            pytestconfig,
            "daemon renderer is 'desktop'; pdf, pptx and image are desktop-only there",
        )
    if renderer != "headless":
        pytest.fail(
            f"a reachable daemon must report 'headless' or 'desktop', not {renderer!r}"
        )
    before = export_job_ids(gw)
    project_id = clipped_project["id"]
    for format_name in ("pdf", "pptx", "image"):
        detail = gw.error(
            "POST",
            f"/od/projects/{project_id}/export",
            503,
            "not_configured",
            json={"format": format_name},
        )
        assert detail == {"format": format_name, "renderer": "headless"}, detail

    response = gw.call(
        "POST",
        f"/od/projects/{project_id}/export",
        json={"format": "exe"},
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_request"
    assert "format" in error["message"].lower()
    assert export_job_ids(gw) == before


def test_push_asset_into_project(gw, png, tracked_projects):
    project = create_project(gw, tracked_projects)
    project_id = project["id"]
    asset = gw.upload(f"e2e-push-{uuid.uuid4().hex[:8]}.png", png, "image/png")

    created = gw.request(
        "POST",
        f"/od/projects/{project_id}/push",
        202,
        json={"assetId": asset["id"], "name": "e2e/push.png"},
    ).json()
    assert created["kind"] == "od.push"
    assert created["input"] == {
        "projectId": project_id,
        "assetId": asset["id"],
        "name": "e2e/push.png",
    }
    job = gw.wait(created["id"], "succeeded", timeout=120)
    assert job["result"] == {
        "projectId": project_id,
        "assetId": asset["id"],
        "file": "e2e/push.png",
        "bytes": asset["bytes"],
    }

    files = gw.get(f"/od/projects/{project_id}/files")["files"]
    entry = next(item for item in files if item["name"] == "e2e/push.png")
    assert entry["type"] == "file"
    assert entry["size"] == asset["bytes"]
    assert entry["mime"] == "image/png"

    gw.error(
        "POST",
        f"/od/projects/{project_id}/push",
        404,
        "not_found",
        json={"assetId": "as_missing"},
    )
    detail = gw.error(
        "POST",
        f"/od/projects/{project_id}/push",
        400,
        "invalid_request",
        json={},
    )
    assert detail == {"field": "assetId"}


def test_clip_creates_project_and_targets_existing(
    gw, tracked_projects, clip_page_url
):
    project = clip_project(
        gw, tracked_projects, clip_page_url, f"E2E clip {uuid.uuid4().hex[:8]}"
    )
    fetched = gw.get(f"/od/projects/{project['id']}")
    assert fetched["project"]["id"] == project["id"]
    assert fetched["project"]["name"] == project["name"]
    files = gw.get(f"/od/projects/{project['id']}/files")["files"]
    assert any(item["name"] == "index.html" for item in files), files

    targeted = gw.post(
        "/od/clip",
        {"url": clip_page_url, "target": {"projectId": project["id"]}},
    )
    assert set(targeted["project"]) == CLIP_PROJECT_KEYS
    assert targeted["project"]["id"] == project["id"]
    assert targeted["project"]["name"] == project["name"]
    names = {
        item["name"]
        for item in gw.get(f"/od/projects/{project['id']}/files")["files"]
    }
    assert {"index.html", "clip.html"} <= names, names


def test_clip_refuses_non_http_url(gw):
    gw.error(
        "POST",
        "/od/clip",
        400,
        "invalid_request",
        json={"url": "javascript:alert(1)"},
    )
    gw.error(
        "POST",
        "/od/clip",
        400,
        "invalid_request",
        json={"url": "data:text/html,<h1>x</h1>"},
    )


def test_critique_invalid_file_never_starts_a_run(gw, tracked_projects):
    project = create_project(gw, tracked_projects)
    path = f"/od/runs?projectId={project['id']}"
    assert gw.get(path)["runs"] == []
    gw.error(
        "POST",
        f"/od/projects/{project['id']}/critique",
        400,
        "invalid_request",
        json={"fileName": "../secret"},
    )
    assert gw.get(path)["runs"] == []


def test_deploy_preflight_and_unconfigured_refusal(
    gw, clipped_project, od_url, pytestconfig
):
    project_id = clipped_project["id"]
    assert gw.get(f"/od/projects/{project_id}/deployments") == {"deployments": []}
    preflight = gw.post(
        f"/od/projects/{project_id}/deploy/preflight",
        {"fileName": "index.html"},
    )
    assert preflight["entry"] == "index.html"
    assert isinstance(preflight["providerId"], str) and preflight["providerId"]
    files = preflight["files"]
    assert files
    assert all({"path", "size", "mime", "sourcePath"} <= set(item) for item in files)
    assert "index.html" in {item["path"] for item in files}
    assert preflight["totalFiles"] == len(files)
    assert preflight["totalBytes"] == sum(item["size"] for item in files)
    assert isinstance(preflight["warnings"], list)

    # Never publish from a test: only post /deploy once the daemon itself says
    # the provider has no credentials. A configured provider is gated, never
    # published to. The probe goes to the daemon directly, so it carries the
    # same OD_API_TOKEN the managed gateway inherits from this environment.
    daemon_token = (os.environ.get("OD_API_TOKEN") or "").strip()
    probe_headers = {"authorization": f"Bearer {daemon_token}"} if daemon_token else {}
    last_error: httpx.HTTPError | None = None
    for attempt in (0, 1):
        try:
            config_response = httpx.get(
                f"{od_url}/api/deploy/config",
                headers=probe_headers,
                timeout=5,
                trust_env=False,
            )
        except httpx.HTTPError as exc:
            last_error = exc
            if attempt == 0:
                time.sleep(0.5)
            continue
        break
    else:
        od_gate(
            pytestconfig,
            f"cannot reach {od_url}/api/deploy/config: {last_error}",
        )
    if config_response.status_code in (401, 403) and not daemon_token:
        od_gate(
            pytestconfig,
            "the daemon requires a token for /api/deploy/config; set OD_API_TOKEN "
            "for the harness",
        )
    if config_response.status_code == 404:
        od_gate(
            pytestconfig,
            "the daemon has no /api/deploy/config route; cannot prove the "
            "provider is unconfigured",
        )
    if config_response.status_code != 200:
        pytest.fail(
            f"/api/deploy/config answered {config_response.status_code}: "
            f"{config_response.text[:300]}"
        )
    try:
        config = config_response.json()
    except ValueError:
        pytest.fail("/api/deploy/config answered 200 with a non-JSON body")
    if not isinstance(config, dict):
        pytest.fail(f"/api/deploy/config answered 200 with a non-object body: {config!r}")
    if config.get("configured") is True:
        od_gate(pytestconfig, "the deploy provider is configured; a test must never publish")
    if config.get("configured") is not False:
        pytest.fail(
            "/api/deploy/config answered 200 without a boolean configured flag: "
            f"{config!r}"
        )

    response = gw.call(
        "POST",
        f"/od/projects/{project_id}/deploy",
        json={"fileName": "index.html"},
    )
    assert response.status_code == 400, response.text
    error = response.json()["error"]
    assert error["code"] == "invalid_request"
    assert "token" in error["message"].lower(), error
    assert gw.get(f"/od/projects/{project_id}/deployments") == {"deployments": []}


def test_run_events_refuse_unknown_ids_and_oversized_cursors(gw):
    gw.error("GET", "/od/runs/no-such-run", 404, "not_found")
    gw.error("GET", "/od/runs/no-such-run/events", 404, "not_found")
    gw.error(
        "GET",
        "/od/runs/no-such-run/events",
        400,
        "invalid_request",
        headers={"Last-Event-ID": "9" * 9000},
    )
    listing = gw.get(f"/od/runs?projectId=missing-{uuid.uuid4().hex}")
    assert listing["runs"] == []
    assert isinstance(listing["awaitingInputProjectIds"], list)


def test_paid_design_run_events_and_critique(gw, clipped_project, paid):
    """One real design run plus one real critique start, both on the live daemon.

    Cost basis: the lead-designated cheapest model, ``amr`` /
    ``deepseek-v4.1-flash``, published at $0.12 input / $0.48 output per
    million tokens. This test submits exactly two runs, once each, and never
    retries: one design run (streamed to its terminal frame) and one critique
    start (canceled as soon as its acceptance shape is read).
    The design prompt asks the agent to run ``sleep 26`` so the stream outlives
    the daemon's 25 s SSE keepalive.
    """
    project_id = clipped_project["id"]
    run_id: str | None = None
    terminal_status: str | None = None
    try:
        created = gw.request(
            "POST",
            "/od/runs",
            202,
            json={
                "projectId": project_id,
                "message": (
                    "Write a minimal index.html at the project root with one centered "
                    "heading 'E2E OK'. Then use the Bash tool to run `sleep 26`, and "
                    "reply DONE. Do not ask questions."
                ),
                "agentId": "amr",
                "model": "deepseek-v4.1-flash",
            },
        ).json()
        assert {
            "runId",
            "conversationId",
            "assistantMessageId",
            "clientRequestId",
            "reused",
            "resumed",
        } <= set(created), created
        assert isinstance(created["runId"], str) and created["runId"]
        assert created["reused"] is False, created
        run_id = created["runId"]

        deadline = time.monotonic() + 115
        first = read_run_events(gw, run_id, deadline=deadline)
        ids = [int(frame["id"]) for frame in first["frames"]]
        assert ids == sorted(ids), ids
        assert len(ids) == len(set(ids)), ids
        assert first["frames"][-1]["event"] == "end", first["frames"][-1]
        terminal = first["frames"][-1]
        assert isinstance(terminal["json"], dict), terminal
        terminal_status = terminal["json"]["status"]
        assert terminal_status in TERMINAL_RUN_STATUSES, terminal
        if first["duration"] >= SSE_KEEPALIVE_SECONDS + 1:
            assert first["keepalives"], (
                "the daemon emitted no keepalive over a "
                f"{first['duration']:.1f}s stream, or the proxy dropped it"
            )

        status = gw.get(f"/od/runs/{run_id}")
        assert status["status"] == terminal_status, status["status"]

        cursor = first["lastId"]
        assert cursor == ids[-1], (cursor, ids[-1])
        resumed = read_run_events(
            gw, run_id, deadline=deadline, last_event_id=cursor
        )
        resumed_ids = [int(frame["id"]) for frame in resumed["frames"]]
        assert resumed_ids, resumed
        assert all(item >= cursor for item in resumed_ids), resumed_ids
        assert len(resumed_ids) == len(set(resumed_ids)), resumed_ids
        for frame in resumed["frames"]:
            if int(frame["id"]) == cursor:
                # The daemon documents this one terminal-cursor re-send.
                assert frame["event"] == "end", frame
        assert resumed["frames"][-1]["event"] == "end", resumed["frames"][-1]
        assert resumed["frames"][-1]["json"]["status"] == terminal_status
    finally:
        if run_id is not None:
            current = gw.call("GET", f"/od/runs/{run_id}")
            if (
                current.status_code == 200
                and current.json().get("status") not in TERMINAL_RUN_STATUSES
            ):
                gw.call("POST", f"/od/runs/{run_id}/cancel")

    critique = gw.post(
        f"/od/projects/{project_id}/critique",
        {
            "fileName": "index.html",
            "message": "Keep it minimal; one heading is enough.",
            "agentId": "amr",
            "model": "deepseek-v4.1-flash",
        },
    )
    critique_id = critique.get("runId")
    assert isinstance(critique_id, str) and critique_id, critique
    cancel = gw.request("POST", f"/od/runs/{critique_id}/cancel", 200).json()
    assert cancel["ok"] is True, cancel
    assert cancel["run"]["id"] == critique_id, cancel["run"]
    assert (
        cancel["run"]["cancelRequested"] is True
        or cancel["run"]["status"] in TERMINAL_RUN_STATUSES
    ), cancel["run"]
    assert {
        "runId",
        "conversationId",
        "assistantMessageId",
        "clientRequestId",
        "reused",
        "resumed",
    } <= set(critique), critique
    assert critique["reused"] is False, critique
    assert isinstance(critique["resumed"], bool), critique
