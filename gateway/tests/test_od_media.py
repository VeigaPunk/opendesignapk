"""Exercise the full gateway with only the daemon HTTP transport offline."""

from __future__ import annotations

import asyncio
import base64
import hashlib
import json
import sqlite3
import threading
from concurrent.futures import ThreadPoolExecutor

import httpx
import pytest
from starlette.testclient import TestClient
from test_gateway import PNG_1X1, bearer, wait_job

from opdgw.app import create_app
from opdgw.errors import MAX_JSON_BYTES
from opdgw.jobs import Jobs

GENERATE = "/v1/od/projects/p1/media/generate"
WAIT = "/v1/od/media/tasks/t1/wait"
INPUT = {
    "surface": "image", "model": "vela/m", "prompt": "boat", "aspect": "1:1",
    "image": "refs/a.jpg", "images": ["refs/b.PNG"], "output": "media/boat.png",
}
PAID = {**INPUT, "confirm": True}
SNAPSHOT = {"taskId": "t1", "startedAt": 12, "endedAt": None, "progress": [], "nextSince": 0}
FILE = {"name": "media/boat 2.png", "size": len(PNG_1X1), "mime": "image/png", "kind": "image", "mtime": 20}
BASIC = "Basic " + base64.b64encode(b"open-design:daemon-password").decode()


class MediaDaemon:
    def __init__(self):
        self.requests = []
        self.receipt = httpx.Response(202, json={"taskId": "t1", "status": "running", "startedAt": 12})
        self.file = dict(FILE)
        self.snapshots = [
            {**SNAPSHOT, "status": "running", "progress": ["started", "submitted"], "nextSince": 2},
            {**SNAPSHOT, "status": "running", "nextSince": 2},
            {**SNAPSHOT, "status": "done", "progress": ["done"], "nextSince": 3, "file": self.file, "endedAt": 20},
        ]
        self.content = PNG_1X1
        self.waiting = threading.Event()
        self.disconnected = threading.Event()
        self.hold_wait = False

    async def handle(self, request):
        self.requests.append(request)
        if request.url.path == "/api/media/models":
            return httpx.Response(200, json={"image": [{"id": "vela/m", "baseDir": "/srv/private"}]})
        if request.url.path == "/api/projects/p1/media/tasks":
            return httpx.Response(200, json={"tasks": [{
                "taskId": "t1", "status": "done", "progressCount": 3,
                "progress": ["created /srv/private", "token=secret"],
                "file": {**FILE, "usedStubFallback": True, "providerError": "private"},
            }]})
        if request.url.path == "/api/projects/p1/media/generate":
            return self.receipt
        if request.url.path == "/api/media/tasks/t1/wait":
            if self.hold_wait:
                self.waiting.set()
                try:
                    await asyncio.wait_for(asyncio.Event().wait(), 5)
                finally:
                    self.disconnected.set()
            snapshot = self.snapshots.pop(0)
            if isinstance(snapshot, httpx.Response):
                return snapshot
            return httpx.Response(200, json=snapshot)
        if request.url.path == "/api/projects/p1/raw/media/boat 2.png":
            return httpx.Response(200, content=self.content, headers={"content-type": "image/png"})
        raise AssertionError(request.url)


@pytest.fixture
def gateway(tmp_path, monkeypatch):
    daemon = MediaDaemon()
    monkeypatch.setenv("OD_API_TOKEN", "daemon-password")
    # Never dialed: the transport is mocked, so the host only has to satisfy the daemon URL
    # policy (https off loopback).
    app = create_app(tmp_path, od_url="https://daemon.invalid", paid_per_day=1)
    monkeypatch.setattr(
        app.state.od,
        "_client",
        lambda: httpx.AsyncClient(transport=httpx.MockTransport(daemon.handle)),
    )
    with TestClient(app) as client:
        headers = bearer(client, tmp_path)
        yield client, headers, daemon


@pytest.mark.parametrize("confirm", [None, False, 1, "true", {}, []])
def test_confirmation_needs_literal_true(gateway, confirm):
    client, headers, daemon = gateway
    body = INPUT if confirm is None else {**INPUT, "confirm": confirm}
    response = client.post(GENERATE, json=body, headers=headers)
    assert response.status_code == 409
    error = response.json()["error"]
    assert error["code"] == "confirmation_required"
    detail = error["detail"]
    assert (detail["model"], detail["kind"]) == (INPUT["model"], INPUT["surface"])
    assert detail["estimate"]["kind"] == "unknown" and detail["estimate"]["currency"] == "USD"
    assert detail["estimate"]["basis"]
    assert client.app.state.jobs.budget()["usedToday"] == 0
    assert daemon.requests == []


@pytest.mark.parametrize("route", [GENERATE, WAIT])
def test_auth_before_body_and_json_cap(gateway, route):
    client, headers, daemon = gateway

    def unread():
        raise AssertionError("unauthenticated body was read")
        yield b""

    assert client.post(route, content=unread()).status_code == 401
    body = b" " * (MAX_JSON_BYTES + 1)
    assert client.post(route, content=iter([body]), headers=headers).status_code == 413
    assert daemon.requests == []


@pytest.mark.parametrize("patch", [
    {"surface": "music"}, {"model": ""}, {"image": "../private.png"}, {"output": "x%2fy.png"},
    {"compositionDir": "C:/host"}, {"images": ["a.webp"] * 16}, {"images": ["a.txt"]},
    {"loop": 1}, {"duration": True}, {"projectId": "wrong"}, {"audioKind": "bad"},
    {"model": "https://example.org/m"}, {"image": "file:secret.png"}, {"output": "~host/file.png"},
])
def test_invalid_media_request_cannot_spend(gateway, patch):
    client, headers, daemon = gateway
    assert client.post(GENERATE, json={**PAID, **patch}, headers=headers).status_code == 400
    assert client.app.state.jobs.budget()["usedToday"] == 0
    assert not daemon.requests


def test_media_lists_keep_project_metadata_without_credentials(gateway):
    client, headers, daemon = gateway
    models = client.get("/v1/od/media/models?cloud=true&projectId=p1", headers=headers)
    assert models.json() == {"image": [{"id": "vela/m"}]}
    tasks = client.get("/v1/od/projects/p1/media/tasks?includeDone=1", headers=headers)
    assert "private" not in tasks.text and "secret" not in tasks.text
    task, = tasks.json()["tasks"]
    assert task["file"] == {**FILE, "usedStubFallback": True}
    assert task["progressCount"] == 3
    assert [r.url.raw_path for r in daemon.requests] == [
        b"/api/media/models?cloud=true&projectId=p1", b"/api/projects/p1/media/tasks?includeDone=1"
    ]


def test_wait_missing_task_and_empty_body(gateway):
    client, headers, daemon = gateway
    daemon.snapshots = [httpx.Response(404, json={"error": "task not found"})]
    response = client.post(WAIT, headers=headers)
    assert response.status_code == 404 and response.json()["error"]["code"] == "not_found"
    request, = daemon.requests
    assert json.loads(request.content) == {"since": 0, "timeoutMs": 25000}


@pytest.mark.parametrize("bad", [{"taskId": "wrong"}, {"status": "unknown"}, {"nextSince": -1}, {"progress": {}}])
def test_invalid_wait_snapshot_fails_job_instead_of_polling(gateway, bad):
    client, headers, daemon = gateway
    daemon.snapshots[0].update(bad)
    receipt = client.post(GENERATE, headers=headers, json=PAID).json()
    job = wait_job(client, headers, receipt["job"]["id"])
    assert job["status"] == "failed" and job["error"]["code"] == "upstream_error"
    assert len(daemon.requests) == 2


def test_project_not_found_releases_reservation(gateway):
    client, headers, daemon = gateway
    daemon.receipt = httpx.Response(404, json={"error": {"code": "PROJECT_NOT_FOUND", "message": "not found"}})
    response = client.post(GENERATE, json=PAID, headers=headers)
    assert response.status_code == 404 and response.json()["error"]["code"] == "not_found"
    assert client.app.state.jobs.budget()["usedToday"] == 0
    assert client.get("/v1/jobs", headers=headers).json()["items"] == []
    assert len(daemon.requests) == 1


def test_ambiguous_receipt_never_retried_or_refunded(gateway):
    client, headers, daemon = gateway
    daemon.receipt = httpx.Response(202, json={"taskId": "../invalid"})
    assert client.post(GENERATE, json=PAID, headers=headers).status_code == 502
    exhausted = client.post(GENERATE, json=PAID, headers=headers)
    assert exhausted.status_code == 429 and exhausted.json()["error"]["code"] == "budget_exceeded"
    assert len(daemon.requests) == 1


def test_shared_budget_reserved_before_dispatch(gateway):
    client, headers, daemon = gateway
    daemon.hold_wait = True
    with ThreadPoolExecutor(max_workers=2) as workers:
        results = list(workers.map(lambda _: client.post(GENERATE, json=PAID, headers=headers), range(2)))
    assert sorted(r.status_code for r in results) == [202, 429]
    assert client.app.state.jobs.budget() == {"usedToday": 1, "paidPerDay": 1}
    assert sum(r.url.path.endswith("/generate") for r in daemon.requests) == 1
    assert client.post("/v1/amr/images", json={"model": "m", "prompt": "boat", "confirm": True}, headers=headers).status_code == 429


@pytest.mark.parametrize("flag", [None, "intentionalStub", "usedStubFallback"])
def test_media_job_wait_import_provenance_events(gateway, flag):
    client, headers, daemon = gateway
    if flag:
        daemon.file[flag] = True
    daemon.file["providerError"] = "token=private"
    jobs = client.app.state.jobs
    queue = client.portal.call(jobs.open_stream)
    stream = jobs.stream(queue)
    response = client.post(GENERATE, json=PAID, headers={**headers, "Origin": "http://bad", "Cookie": "s=secret"})
    assert response.status_code == 202
    receipt = response.json()
    job = receipt["job"]
    assert job["kind"] == "od.media" and receipt["taskId"] == job["providerTaskId"] == "t1"
    assert job["input"] == {"projectId": "p1", **INPUT}
    settled = wait_job(client, headers, job["id"])
    assert settled["status"] == "succeeded", settled
    submit, *waits, raw = daemon.requests
    assert json.loads(submit.content) == INPUT
    assert submit.headers["authorization"] == raw.headers["authorization"] == "Bearer daemon-password"
    assert all(r.headers["authorization"] == BASIC for r in waits)
    assert all("origin" not in r.headers and "cookie" not in r.headers for r in daemon.requests)
    assert all(r.headers["host"] == "daemon.invalid" for r in daemon.requests)
    assert [json.loads(r.content) for r in waits] == [{"since": n, "timeoutMs": 25000} for n in (0, 2, 2)]
    assert raw.url.raw_path == b"/api/projects/p1/raw/media/boat%202.png"
    asset_id, = settled["assetIds"]
    assert settled["result"] == {
        "taskId": "t1", "projectId": "p1", "assetIds": [asset_id], "placeholder": bool(flag),
        "files": [{"name": "boat 2.png", "path": FILE["name"], "bytes": len(PNG_1X1), "mime": "image/png"}],
    }
    asset = client.get(f"/v1/assets/{asset_id}", headers=headers).json()
    assert asset["origin"] == "od-media" and asset["synthetic"] is True and asset["jobId"] == job["id"]
    assert asset["provenance"] == {
        "source": "open-design", "projectId": "p1", "taskId": "t1", "model": INPUT["model"], "kind": "image",
        "prompt": "boat", "file": FILE, "intentionalStub": flag == "intentionalStub", "usedStubFallback": flag == "usedStubFallback",
    }
    assert asset["sha256"] == hashlib.sha256(PNG_1X1).hexdigest()
    assert client.get(f"/v1/assets/{asset_id}/content", headers=headers).content == PNG_1X1
    assert client.get("/v1/assets?origin=od-media&synthetic=true", headers=headers).json()["items"] == [asset]
    events = []
    while not queue.empty():
        events.append(client.portal.call(anext, stream))
    client.portal.call(stream.aclose)
    assert any(e.startswith("event: asset") and asset_id in e for e in events)
    assert any(e.startswith("event: job") and "generating" in e for e in events)
    assert events[-1].startswith("event: job") and '"status":"succeeded"' in events[-1]
    assert all("private" not in e for e in events)


@pytest.mark.parametrize("status", ["failed", "interrupted"])
def test_failure_next_step_and_no_resubmission(gateway, status):
    client, headers, daemon = gateway
    daemon.snapshots = [{**SNAPSHOT, "status": status, "error": {
        "message": "credential daemon-password at /srv/secret/file", "nextStep": "confirm-paid-resubmission",
        "retryable": True, "code": "MEDIA_ERROR",
    }}]
    receipt = client.post(GENERATE, headers=headers, json=PAID).json()
    job = wait_job(client, headers, receipt["job"]["id"])
    assert job["status"] == "failed" and job["assetIds"] == []
    assert job["error"]["code"] == "upstream_error" and not job["error"]["retryable"]
    assert job["error"]["detail"]["nextStep"] == "confirm-paid-resubmission"
    assert "daemon-password" not in str(job) and "/srv" not in str(job)
    assert len(daemon.requests) == 2


@pytest.mark.parametrize("patch", [{"name": "../bad"}, {"name": "a%2fb"}, {"size": 200}, {"name": ""}])
def test_refuses_unsafe_or_changed_file(gateway, patch):
    client, headers, daemon = gateway
    daemon.file.update(patch)
    receipt = client.post(GENERATE, headers=headers, json=PAID).json()
    job = wait_job(client, headers, receipt["job"]["id"])
    assert job["status"] == "failed" and job["error"]["code"] == "upstream_error"
    assert not client.get("/v1/assets", headers=headers).json()["items"]
    if "name" in patch:
        assert all(request.method != "GET" for request in daemon.requests)


@pytest.mark.parametrize(("timeout", "sent"), [(-1, 0), (30000, 25000), (123, 123)])
def test_wait_passthrough_clamped_scrubbed_and_authenticated(gateway, timeout, sent):
    client, headers, daemon = gateway
    daemon.snapshots[0].update({"cwd": "/srv/private", "accessToken": "secret"})
    response = client.post(WAIT, headers=headers, json={"since": 1, "timeoutMs": timeout})
    request, = daemon.requests
    assert request.headers["authorization"] == BASIC
    assert json.loads(request.content) == {"since": 1, "timeoutMs": sent}
    assert response.json() == {**SNAPSHOT, "status": "running", "progress": ["started", "submitted"], "nextSince": 2, "accessToken": "[redacted]"}
    assert client.app.state.jobs.budget()["usedToday"] == 0


@pytest.mark.parametrize("body", [{"since": -1}, {"since": 1.5}, {"timeoutMs": True}, {"projectId": "wrong"}])
def test_bad_wait_input(gateway, body):
    client, headers, daemon = gateway
    assert client.post(WAIT, headers=headers, json=body).status_code == 400
    assert not daemon.requests


def test_wait_reports_diagnostic_not_command(gateway):
    client, headers, daemon = gateway
    daemon.snapshots = [{**SNAPSHOT, "status": "failed", "error": {
        "message": "Command failed: /srv/vela video gen --prompt private\nError: invalid request (HTTP 400)",
        "nextStep": "contact-support",
    }}]
    result = client.post(WAIT, headers=headers, json={}).json()
    assert result["error"] == {"message": "Error: invalid request (HTTP 400)", "nextStep": "contact-support"}


def test_no_daemon_token_means_no_upstream_credentials(gateway, monkeypatch):
    client, headers, daemon = gateway
    monkeypatch.setattr(client.app.state.od, "_token", None)
    job = client.post(GENERATE, headers=headers, json=PAID).json()["job"]
    assert wait_job(client, headers, job["id"])["status"] == "succeeded"
    assert all("authorization" not in r.headers for r in daemon.requests)


def test_wait_never_downgrades_basic(gateway):
    client, headers, daemon = gateway
    daemon.snapshots = [httpx.Response(403, json={"error": f"bad {BASIC}"})]
    response = client.post(WAIT, headers=headers, json={})
    request, = daemon.requests
    assert request.headers["authorization"] == BASIC
    assert response.status_code == 502 and response.json()["error"]["code"] == "auth_failed"
    assert BASIC not in response.text


def test_cancel_aborts_inflight_wait(gateway):
    client, headers, daemon = gateway
    daemon.hold_wait = True
    receipt = client.post(GENERATE, headers=headers, json=PAID).json()
    assert daemon.waiting.wait(2)
    route = "/v1/jobs/" + receipt["job"]["id"]
    canceled = client.post(route + "/cancel", headers=headers).json()
    assert canceled["status"] == "canceled" and canceled["result"]["providerCanceled"] is False
    assert daemon.disconnected.wait(2)
    assert client.get(route, headers=headers).json() == canceled
    assert len(daemon.requests) == 2 and canceled["assetIds"] == []


def test_restart_retains_receipt_and_disallows_blind_retry(tmp_path):
    Jobs(tmp_path).close()
    conn = sqlite3.connect(tmp_path / "gateway.db")
    try:
        conn.execute("INSERT INTO jobs (id, kind, status, created_at, updated_at, provider_task_id, progress_json) "
                     "VALUES ('j','od.media','running','start','start','t1','{}')")
        conn.commit()
    finally:
        conn.close()
    store = Jobs(tmp_path)
    try:
        job = store.get("j")
        assert job["status"] == "failed" and job["providerTaskId"] == "t1" and job["progress"] is None
        assert not job["error"]["retryable"] and "may still finish" in job["error"]["message"]
    finally:
        store.close()
