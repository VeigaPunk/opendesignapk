"""OD project media: confirmation, budget, provider refusals and stub import.

The media generate, wait and catalogue routes are on main. ``gw`` exercises the
catalogue and the confirmation and budget refusals; a recording upstream and an
optional stub daemon cover generate and wait without buying anything.

No real generation is bought by default: the confirmation and budget tests
point the gateway at a recording local upstream that must stay untouched.

The cloud-refusal test submits image and video work to the shared daemon's
cloud account and stays free only while that account refuses both surfaces. It
needs ``--od-media`` (with ``--paid``) and skips without them.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import threading
import time
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace

import httpx
import pytest

from .live import allocate_port, await_ping, od_gate, temporary_gateway, wait_event

#: Ports the isolated daemon may bind; never the shared lanes' ports.
STUB_PORTS = range(17620, 17630)

#: The JSON body cap from the contract: one byte over it must be refused.
MAX_JSON_BYTES = 1 << 20

GENERATE = "/od/projects/p1/media/generate"
WAIT = "/od/media/tasks/t1/wait"

CONFIRM_BODY = {"surface": "image", "model": "vela/gpt-image-2", "prompt": "a calm blue square"}


def fresh_root(scratch: Path, name: str) -> Path:
    """An empty gateway data directory, so paid ledgers never leak between runs."""
    root = scratch / name
    shutil.rmtree(root, ignore_errors=True)
    root.mkdir(parents=True)
    return root


@pytest.fixture(scope="session")
def scratch(pytestconfig) -> Path:
    """Scratch beside the gateway data directory, or wherever the operator says."""
    configured = os.environ.get("OPDGW_E2E_SCRATCH")
    if configured:
        root = Path(configured)
    else:
        root = Path(pytestconfig.getoption("--data-dir")).resolve().parent / "odmedia"
    root.mkdir(parents=True, exist_ok=True)
    return root


@pytest.fixture(scope="session")
def stub_source(pytestconfig) -> Path:
    """An Open Design checkout whose daemon can write labelled media stubs."""
    configured = os.environ.get("OPDGW_OD_RUNTIME")
    if not configured:
        od_gate(
            pytestconfig,
            "set OPDGW_OD_RUNTIME to a built Open Design checkout "
            "(apps/daemon/dist/cli.js)",
        )
    return Path(configured)


@pytest.fixture(scope="session")
def cloud_daemon(gw) -> str:
    """The daemon behind the gateway under test; its account refuses cloud media."""
    return gw.get("/od/status")["daemonUrl"]


@contextmanager
def _backend_gateway(root: Path, source: Path, *, daemon: str | None = None,
                     paid_per_day: int = 1, attempts: int = 6):
    """A disposable gateway that imports ``source``'s package through PYTHONPATH.

    Lanes share the auxiliary port range, so another process can win a port
    between the probe and the child's bind. Only that exact race is retried.
    """
    existing = os.environ.get("PYTHONPATH")
    path = str(source / "src") + (os.pathsep + existing if existing else "")
    error: AssertionError | None = None
    for _ in range(attempts):
        manager = temporary_gateway(
            root, allocate_port(), daemon=daemon, paid_per_day=paid_per_day,
            extra_env={"PYTHONPATH": path},
        )
        try:
            gateway = manager.__enter__()
        except AssertionError as exc:
            if "taken by another listener" not in str(exc):
                raise
            error = exc
            shutil.rmtree(root, ignore_errors=True)
            continue
        try:
            yield gateway
        finally:
            manager.__exit__(None, None, None)
        return
    raise AssertionError(f"no free auxiliary port after {attempts} attempts") from error


class RecordingDaemon:
    """A local upstream that records every request and refuses media work."""

    def __init__(self) -> None:
        self.url = ""
        self.requests: list[dict] = []
        self._lock = threading.Lock()

    def record(self, method: str, path: str, body: bytes) -> None:
        with self._lock:
            self.requests.append({"method": method, "path": path, "body": body})

    def clear(self) -> None:
        with self._lock:
            self.requests.clear()

    def paths(self) -> list[str]:
        with self._lock:
            return [request["path"] for request in self.requests]

    @contextmanager
    def serve(self):
        recorder = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def _answer(self) -> None:
                length = int(self.headers.get("content-length") or 0)
                body = self.rfile.read(length) if length else b""
                recorder.record(self.command, self.path, body)
                if self.command == "POST" and self.path == "/api/projects/p1/media/generate":
                    status, payload = 202, {
                        "taskId": "recorder-task-1", "status": "running", "startedAt": 1,
                    }
                elif self.command == "POST" and self.path == "/api/media/tasks/recorder-task-1/wait":
                    status, payload = 200, {
                        "taskId": "recorder-task-1", "status": "failed", "startedAt": 1,
                        "endedAt": 2, "progress": [], "nextSince": 0,
                        "error": {"message": "recorded provider refusal", "nextStep": "contact-support"},
                    }
                else:
                    status, payload = 404, {"error": "the recording upstream refuses unexpected work"}
                data = json.dumps(payload).encode()
                self.send_response(status)
                self.send_header("content-type", "application/json")
                self.send_header("content-length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            do_GET = _answer
            do_POST = _answer

            def log_message(self, format: str, *args) -> None:  # noqa: A002 - stdlib signature
                return

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            self.url = f"http://127.0.0.1:{server.server_address[1]}"
            yield self
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=5)


@pytest.fixture(scope="session")
def media_source(backup_source, pytestconfig):
    """Skip (fail under ``--require-od``) when the checkout lacks the OD-media routes."""
    module = backup_source / "src" / "opdgw" / "od.py"
    text = module.read_text(encoding="utf-8") if module.is_file() else ""
    if '"/v1/od/projects/{id}/media/generate"' not in text:
        od_gate(pytestconfig, f"OD-media routes are not in {backup_source} yet")
    return backup_source


@pytest.fixture(scope="module")
def backend(media_source, scratch):
    """One backend gateway whose OD upstream records requests instead of working."""
    recorder = RecordingDaemon()
    root = fresh_root(scratch, "recording-gateway")
    with recorder.serve(), _backend_gateway(
        root, media_source, daemon=recorder.url, paid_per_day=4,
    ) as gateway:
        gateway.pair()
        try:
            yield SimpleNamespace(gw=gateway, recorder=recorder, source=media_source)
        finally:
            if gateway.headers and gateway.device:
                try:
                    gateway.request("DELETE", f"/devices/{gateway.device}")
                except AssertionError:
                    pass


def _free_stub_port() -> int:
    for port in STUB_PORTS:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
            try:
                probe.bind(("127.0.0.1", port))
            except OSError:
                continue
            return port
    raise RuntimeError(f"no free Open Design stub port in {STUB_PORTS.start}-{STUB_PORTS.stop - 1}")


@pytest.fixture(scope="session")
def stub_daemon(media_source, scratch, stub_source, pytestconfig):
    """An isolated Open Design daemon whose unintegrated providers write stubs."""
    cli = stub_source / "apps" / "daemon" / "dist" / "cli.js"
    if not cli.is_file():
        od_gate(pytestconfig, f"no built Open Design daemon under {stub_source}")
    fnm_bin = Path.home() / ".local" / "share" / "fnm" / "aliases" / "default" / "bin"
    env = {**os.environ}
    env["PATH"] = f"{fnm_bin}{os.pathsep}{env.get('PATH', '')}"
    node = shutil.which("node", path=env["PATH"])
    if node is None:
        od_gate(pytestconfig, "node is not installed under fnm")

    stub_data = scratch / "odstub"
    shutil.rmtree(stub_data, ignore_errors=True)
    stub_data.mkdir(parents=True)
    # Consent seeded before the first request: telemetry must never leave the machine.
    (stub_data / "app-config.json").write_text(
        json.dumps({"telemetry": {"metrics": False, "content": False}}), encoding="utf-8"
    )
    port = _free_stub_port()
    env.update({
        "OD_DATA_DIR": str(stub_data),
        "OD_MEDIA_ALLOW_STUBS": "1",
        "OD_NEXT_TASK_OBSERVABILITY_MODE": "off",
        "TMPDIR": str(scratch / "tmp"),
    })
    (scratch / "tmp").mkdir(parents=True, exist_ok=True)
    log_path = scratch / "odstub-serve.log"
    with log_path.open("wb") as log:
        process = subprocess.Popen(
            [node, str(cli), "--port", str(port), "--host", "127.0.0.1", "--no-open"],
            cwd=stub_source, env=env, stdout=log, stderr=subprocess.STDOUT,
            start_new_session=True,
        )
    url = f"http://127.0.0.1:{port}"
    try:
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise AssertionError(
                    f"the Open Design stub daemon exited {process.returncode}:\n"
                    f"{log_path.read_text(errors='replace')[-3000:]}"
                )
            try:
                if httpx.get(url + "/api/health", timeout=2, trust_env=False).status_code == 200:
                    break
            except httpx.HTTPError:
                pass
            time.sleep(0.25)
        else:
            raise AssertionError(f"the Open Design stub daemon never answered on {port}")
        yield url
    finally:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=10)


def _gate_or_raise(config: pytest.Config, response: httpx.Response, label: str) -> None:
    """Gate only a documented daemon refusal; everything else is a failure."""
    if response.status_code < 400:
        return
    try:
        error = response.json()["error"]
    except (json.JSONDecodeError, KeyError, TypeError):
        error = {}
    if error.get("code") in {"upstream_error", "not_configured"}:
        od_gate(config, f"{label}: the daemon refused ({error.get('code')}): {error.get('message')}")
    raise AssertionError(f"{label}: {response.status_code} {error or response.text[:500]}")


def _submit(gateway, project_id: str, *, surface: str, model: str, prompt: str, **extra) -> dict:
    body = {"surface": surface, "model": model, "prompt": prompt, "confirm": True, **extra}
    response = gateway.request("POST", f"/od/projects/{project_id}/media/generate", 202, json=body)
    return response.json()


def _job_frames(events, job_id: str) -> list[dict]:
    """Every ``job`` frame for one id, through its terminal frame."""
    seen: list[dict] = []
    for _ in range(16):
        payload = wait_event(events, "job")
        if payload.get("id") != job_id:
            continue
        seen.append(payload)
        if payload["status"] in {"succeeded", "failed", "canceled"}:
            break
    return seen


def test_media_posts_authenticate_before_body_and_need_literal_confirmation(backend):
    gw, recorder = backend.gw, backend.recorder
    recorder.clear()
    oversized = b" " * (MAX_JSON_BYTES + 1)
    headers = {"content-type": "application/json"}

    # A missing bearer is refused before the body is read on both POSTs, so an
    # oversized body answers 401 rather than the 413 body cap.
    for path in (GENERATE, WAIT):
        response = gw.call("POST", path, public=True, content=oversized, headers=headers)
        assert response.status_code == 401, (path, response.status_code)
        assert response.json()["error"]["code"] == "unauthorized"

    # With a bearer the same body hits the documented 1 MiB cap.
    for path in (GENERATE, WAIT):
        response = gw.call("POST", path, content=oversized, headers=headers)
        assert response.status_code == 413, (path, response.status_code)
        assert response.json()["error"]["code"] == "payload_too_large"
    assert recorder.requests == []

    # Confirmation is the literal JSON boolean true, never a truthy string.
    for confirm in (None, False, "true"):
        body = dict(CONFIRM_BODY) if confirm is None else {**CONFIRM_BODY, "confirm": confirm}
        detail = gw.error("POST", GENERATE, 409, "confirmation_required", json=body)
        assert detail["model"] == CONFIRM_BODY["model"]
        assert detail["kind"] == "image"
        assert detail["estimate"]["kind"] == "unknown"
        assert detail["estimate"]["currency"] == "USD"
        assert detail["estimate"]["basis"]
    assert recorder.requests == []

    # A confirmed submit is a 202 receipt; the upstream may only be contacted
    # once and its refusal settles a failed job instead of a retry.
    response = gw.request("POST", GENERATE, 202, json={**CONFIRM_BODY, "confirm": True})
    receipt = response.json()
    assert set(receipt) == {"job", "taskId"}
    job = receipt["job"]
    assert job["kind"] == "od.media"
    assert job["status"] in {"queued", "running"}
    assert receipt["taskId"] == job["providerTaskId"] == "recorder-task-1"
    assert job["input"] == {"projectId": "p1", **CONFIRM_BODY}
    generate_calls = [r for r in recorder.requests if r["path"].endswith("/media/generate")]
    assert len(generate_calls) == 1
    assert json.loads(generate_calls[0]["body"]) == CONFIRM_BODY

    settled = gw.wait(job["id"], expected="failed", timeout=30)
    assert settled["error"]["code"] == "upstream_error"
    assert settled["error"]["detail"] == {"nextStep": "contact-support"}
    assert settled["assetIds"] == []
    assert len([r for r in recorder.requests if r["path"].endswith("/media/generate")]) == 1
    waits = [r for r in recorder.requests if r["path"].endswith("/recorder-task-1/wait")]
    assert waits and json.loads(waits[0]["body"]) == {"since": 0, "timeoutMs": 25000}


def test_confirmed_submit_is_refused_with_zero_paid_budget(backend, scratch):
    recorder = backend.recorder
    recorder.clear()
    root = fresh_root(scratch, "zero-budget")
    with _backend_gateway(
        root, backend.source, daemon=recorder.url, paid_per_day=0,
    ) as gw:
        gw.pair()
        response = gw.call("POST", GENERATE, json={**CONFIRM_BODY, "confirm": True})
        assert response.status_code == 429
        error = response.json()["error"]
        assert error["code"] == "budget_exceeded"
        assert error["detail"] == {"paidPerDay": 0, "usedToday": 0}
        assert gw.get("/jobs")["items"] == []
        assert gw.get("/status")["budget"] == {"paidPerDay": 0, "usedToday": 0}
    # Only status probes may reach the upstream; no generation was dispatched.
    assert [request for request in recorder.requests if request["method"] == "POST"] == []


def test_cloud_generation_refusals_are_failed_jobs_with_provider_verdicts(
    od_media, backend, scratch, cloud_daemon,
):
    root = fresh_root(scratch, "cloud-refusals")
    with _backend_gateway(
        root, backend.source, daemon=cloud_daemon, paid_per_day=3,
    ) as gw:
        gw.pair()
        created = gw.request(
            "POST", "/od/projects", (200, 201), json={"name": "OD media cloud refusals"},
        ).json()
        project_id = created["project"]["id"]
        try:
            catalogue = gw.get(f"/od/media/models?cloud=true&projectId={project_id}")
            assert isinstance(catalogue["image"], list)
            assert isinstance(catalogue["video"], list)
            # The account's cloud image catalogue can be empty (tier
            # entitlement); the daemon's default cloud image model still
            # produces the provider's definitive verdict.
            image_model = catalogue["image"][0]["id"] if catalogue["image"] else "vela/gpt-image-2"
            video_model = catalogue["video"][0]["id"] if catalogue["video"] else "vela/magi-2"

            image = _submit(gw, project_id, surface="image", model=image_model, prompt="a calm blue square")
            image_job = gw.wait(image["job"]["id"], expected="failed", timeout=180)
            assert image_job["kind"] == "od.media"
            assert image_job["providerTaskId"] == image["taskId"]
            assert image_job["assetIds"] == [] and image_job["result"] is None
            image_error = image_job["error"]
            assert image_error["code"] == "upstream_error"
            assert image_error["retryable"] is False
            assert image_error["detail"]["code"] == "tier_request_kind_not_entitled"
            assert image_error["detail"]["nextStep"] == "contact-support"
            assert image_error["message"].strip()

            video = _submit(gw, project_id, surface="video", model=video_model, prompt="a calm blue square")
            video_job = gw.wait(video["job"]["id"], expected="failed", timeout=180)
            assert video_job["providerTaskId"] == video["taskId"]
            assert video_job["assetIds"] == [] and video_job["result"] is None
            video_error = video_job["error"]
            assert video_error["code"] == "upstream_error"
            assert video_error["retryable"] is False
            # The shared daemon's Vela video path cannot request magi-2's
            # native audio, so the provider answers invalid_request/400; a
            # direct `vela video gen --generate-audio` answers the account's
            # insufficient_balance/402. Either way the job carries a provider
            # verdict and is never retried.
            assert re.search(r"insufficient_balance|invalid_request", video_error["message"]), (
                video_error["message"]
            )
            assert video_error["detail"]["nextStep"] in {"contact-support", "recharge"}

            # One terminal task per submission: no automatic resubmission.
            tasks = gw.get(f"/od/projects/{project_id}/media/tasks?includeDone=true")["tasks"]
            assert {task["taskId"] for task in tasks} == {image["taskId"], video["taskId"]}
            assert {task["status"] for task in tasks} == {"failed"}
            assert gw.get(f"/od/projects/{project_id}/media/tasks")["tasks"] == []
        finally:
            gw.request("DELETE", f"/od/projects/{project_id}", (200, 204, 404))


def test_stub_media_imports_a_labelled_placeholder_asset(media_source, stub_daemon, scratch):
    root = fresh_root(scratch, "stub-gateway")
    prompt = "a small blue placeholder"
    output = "media/stub-placeholder.png"
    with _backend_gateway(
        root, media_source, daemon=stub_daemon, paid_per_day=1,
    ) as gw:
        gw.pair()
        created = gw.request(
            "POST", "/od/projects", (200, 201), json={"name": "OD media stub import"},
        ).json()
        project_id = created["project"]["id"]
        try:
            with gw.events() as events:
                await_ping(events)  # prove the SSE subscription exists before work starts
                # flux-schnell is the cheapest local image entry; its provider
                # has no renderer, so the daemon writes the intentional stub.
                body = {
                    "surface": "image", "model": "flux-schnell", "prompt": prompt,
                    "output": output, "confirm": True,
                }
                response = gw.request(
                    "POST", f"/od/projects/{project_id}/media/generate", 202, json=body,
                )
                receipt = response.json()
                job = receipt["job"]
                task_id = receipt["taskId"]
                assert job["kind"] == "od.media"
                assert task_id == job["providerTaskId"]
                assert job["input"] == {
                    "projectId": project_id, "surface": "image", "model": "flux-schnell",
                    "prompt": prompt, "output": output,
                }
                assert "confirm" not in job["input"]

                snapshot = None
                since = 0
                deadline = time.monotonic() + 120
                while time.monotonic() < deadline:
                    snapshot = gw.request(
                        "POST", f"/od/media/tasks/{task_id}/wait", 200,
                        json={"since": since, "timeoutMs": 25000},
                    ).json()
                    assert snapshot["taskId"] == task_id
                    if snapshot["status"] in {"done", "failed", "interrupted"}:
                        break
                    assert type(snapshot["nextSince"]) is int and snapshot["nextSince"] >= since
                    since = snapshot["nextSince"]
                assert snapshot is not None and snapshot["status"] == "done", snapshot
                assert isinstance(snapshot["progress"], list)
                file = snapshot["file"]
                assert file["name"] == output
                assert file["mime"] == "image/png"
                assert file["size"] > 0
                assert file["intentionalStub"] is True
                assert file["usedStubFallback"] is False

                settled = gw.wait(job["id"], timeout=60)
                result = settled["result"]
                assert set(result) == {"taskId", "projectId", "assetIds", "files", "placeholder"}
                assert result["taskId"] == task_id
                assert result["projectId"] == project_id
                assert result["placeholder"] is True
                assert len(result["files"]) == 1
                entry = result["files"][0]
                assert entry == {
                    "name": "stub-placeholder.png", "path": output,
                    "mime": "image/png", "bytes": file["size"],
                }
                asset_id, = result["assetIds"]
                assert settled["assetIds"] == [asset_id]

                asset = gw.get(f"/assets/{asset_id}")
                assert asset["origin"] == "od-media"
                assert asset["synthetic"] is True
                assert asset["jobId"] == job["id"]
                assert asset["kind"] == "image" and asset["mime"] == "image/png"
                assert asset["bytes"] == file["size"]
                assert asset["provenance"] == {
                    "source": "open-design", "projectId": project_id, "taskId": task_id,
                    "model": "flux-schnell", "kind": "image", "prompt": prompt,
                    "file": {
                        "name": output, "kind": "image", "mime": "image/png",
                        "size": file["size"], "mtime": file["mtime"],
                    },
                    "intentionalStub": True, "usedStubFallback": False,
                }
                content = gw.request("GET", f"/assets/{asset_id}/content")
                assert content.headers["content-type"] == "image/png"
                assert len(content.content) == file["size"]
                assert asset["sha256"] == hashlib.sha256(content.content).hexdigest()

                done_rows = gw.get(
                    f"/od/projects/{project_id}/media/tasks?includeDone=true",
                )["tasks"]
                row, = done_rows
                assert row["taskId"] == task_id and row["status"] == "done"
                assert row["surface"] == "image" and row["model"] == "flux-schnell"
                assert row["file"]["name"] == output
                assert "providerNote" not in row["file"] and "providerError" not in row["file"]
                assert isinstance(row["progressCount"], int)
                assert gw.get(f"/od/projects/{project_id}/media/tasks")["tasks"] == []

                frames = _job_frames(events, job["id"])
                assert frames, "no job event reached the SSE stream"
                assert all(frame["kind"] == "od.media" for frame in frames)
                assert any(frame["status"] == "running" and frame["progress"] for frame in frames)
                assert frames[-1]["status"] == "succeeded"
                assert frames[-1]["providerTaskId"] == task_id
                assert all("confirm" not in frame["input"] for frame in frames)
        finally:
            gw.request("DELETE", f"/od/projects/{project_id}", (200, 204, 404))


def test_media_models_and_project_tasks_exist_on_the_gateway(gw, pytestconfig):
    models_response = gw.call("GET", "/od/media/models")
    _gate_or_raise(pytestconfig, models_response, "media models")
    models = models_response.json()
    assert isinstance(models["providers"], list) and models["providers"]
    for kind in ("image", "video"):
        assert isinstance(models[kind], list) and models[kind], kind
        for item in models[kind][:5]:
            assert isinstance(item["id"], str) and item["id"]
            assert isinstance(item["caps"], list) and item["caps"]
            assert isinstance(item["provider"], str) and item["provider"]

    created = gw.call("POST", "/od/projects", json={"name": "OD media lists"})
    _gate_or_raise(pytestconfig, created, "project creation")
    project_id = created.json()["project"]["id"]
    try:
        listed = gw.call("GET", f"/od/projects/{project_id}/media/tasks")
        _gate_or_raise(pytestconfig, listed, "media tasks")
        assert isinstance(listed.json()["tasks"], list)
        included = gw.call("GET", f"/od/projects/{project_id}/media/tasks?includeDone=true")
        _gate_or_raise(pytestconfig, included, "media tasks with includeDone")
        for row in included.json()["tasks"]:
            assert isinstance(row["taskId"], str) and row["taskId"]
            assert row["status"] in {"queued", "running", "done", "failed", "interrupted"}
            assert isinstance(row["progressCount"], int)
    finally:
        gw.request("DELETE", f"/od/projects/{project_id}", (200, 204, 404))
