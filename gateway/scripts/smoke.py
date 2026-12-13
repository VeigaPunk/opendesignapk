#!/usr/bin/env python3
"""Live smoke run against a local `opdgw` server.

The script pairs a throwaway device, then exercises the gateway end to end:
health, pairing, status, the Open Design proxy (status, projects, preview scope),
the AMR model catalogue, cover composition, and the media pipeline
(probe -> plan -> render -> verify -> metadata -> upload dry run) on a small
FFmpeg-generated clip. It never submits a paid generation and never executes an
upload; every job is polled to a terminal state.

Prerequisites:
  * the gateway is running, by default at http://127.0.0.1:8790
  * `--data-dir` names the same directory passed to `opdgw serve`, so the script
    can mint a one-time pairing code with `opdgw.auth.Auth`
  * the Open Design daemon configured in the gateway is the disposable test
    daemon on 127.0.0.1:7476 (the script refuses OD mutations otherwise)

Output never includes a bearer token, pairing code, or upstream credential.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import tempfile
import time
import uuid
from datetime import UTC, datetime
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit

import httpx

_SRC = Path(__file__).resolve().parents[1] / "src"
if _SRC.is_dir() and str(_SRC) not in sys.path:
    sys.path.insert(0, str(_SRC))

from opdgw.auth import Auth  # noqa: E402 - after the src bootstrap

TERMINAL = frozenset({"succeeded", "failed", "canceled"})
TEST_DAEMON_PORT = 7476
RETIRED_DAEMON_PORT = 7456


class SmokeFailure(RuntimeError):
    """A smoke check failed; the message is safe to print."""


class Gateway:
    def __init__(self, base_url: str, *, insecure: bool) -> None:
        self.base_url = base_url.rstrip("/")
        self.http = httpx.Client(
            base_url=self.base_url,
            timeout=httpx.Timeout(30.0, connect=5.0),
            verify=not insecure,
            follow_redirects=False,
        )
        self.token: str | None = None

    def close(self) -> None:
        self.http.close()

    def request(self, method: str, path: str, *, auth: bool = True, expect: tuple[int, ...] = (200,),
                **kwargs: Any) -> httpx.Response:
        headers = dict(kwargs.pop("headers", {}))
        if auth:
            if not self.token:
                raise SmokeFailure("not paired yet")
            headers["Authorization"] = f"Bearer {self.token}"
        try:
            response = self.http.request(method, path, headers=headers, **kwargs)
        except httpx.HTTPError as exc:
            raise SmokeFailure(f"{method} {path}: {type(exc).__name__}") from None
        if response.status_code not in expect:
            raise SmokeFailure(f"{method} {path}: HTTP {response.status_code} {_summarize(response)}")
        return response

    def get(self, path: str, **kwargs: Any) -> httpx.Response:
        return self.request("GET", path, **kwargs)

    def post(self, path: str, **kwargs: Any) -> httpx.Response:
        return self.request("POST", path, **kwargs)

    def submit(self, path: str, payload: dict[str, Any], **kwargs: Any) -> httpx.Response:
        """Start a Job: long work answers 202 with the Job body."""
        return self.post(path, expect=(202,), json=payload, **kwargs)

    def delete(self, path: str, **kwargs: Any) -> httpx.Response:
        return self.request("DELETE", path, **kwargs)

    def pair(self, data_dir: Path) -> None:
        try:
            code = Auth(data_dir).issue_code()
        except Exception as exc:  # noqa: BLE001 - reported without a traceback or secret
            raise SmokeFailure(
                f"cannot issue a pairing code from {data_dir} ({type(exc).__name__}); "
                "--data-dir must be the directory the running server uses"
            ) from None
        response = self.post(
            "/v1/pair",
            auth=False,
            expect=(200,),
            json={"code": code, "deviceName": "opdgw smoke"},
        )
        body = response.json()
        token = body.get("token")
        if not isinstance(token, str) or not token:
            raise SmokeFailure("pair response has no token")
        self.token = token
        print(f"pair: device {body.get('deviceId')} paired")

    def job(self, label: str, response: httpx.Response, *, timeout: float) -> dict[str, Any]:
        if response.status_code != 202:
            raise SmokeFailure(f"{label}: expected HTTP 202, got {response.status_code}")
        created = response.json()
        job_id = created.get("id")
        if not isinstance(job_id, str):
            raise SmokeFailure(f"{label}: job response has no id")
        print(f"{label}: job {job_id} accepted")
        deadline = time.monotonic() + timeout
        last_phase: str | None = None
        while time.monotonic() < deadline:
            job = self.get(f"/v1/jobs/{job_id}").json()
            status = job.get("status")
            progress = job.get("progress") or {}
            phase = progress.get("phase") if isinstance(progress, dict) else None
            if phase and phase != last_phase:
                print(f"{label}: {phase}")
                last_phase = phase
            if status in TERMINAL:
                if status != "succeeded":
                    error = job.get("error") or {}
                    raise SmokeFailure(
                        f"{label}: job {job_id} {status} ({error.get('code')}: {error.get('message')})"
                    )
                return job
            time.sleep(0.3)
        raise SmokeFailure(f"{label}: job {job_id} did not settle within {timeout:g}s")

    def upload_asset(self, path: Path, mime: str) -> dict[str, Any]:
        response = self.request(
            "POST",
            "/v1/assets",
            expect=(200, 201),
            files={"file": (path.name, path.read_bytes(), mime)},
            data={"name": path.name},
        )
        asset = response.json()
        if not isinstance(asset.get("id"), str):
            raise SmokeFailure("asset upload response has no id")
        print(f"asset: {path.name} -> {asset['id']} ({asset.get('kind')}, {asset.get('bytes')} bytes)")
        return asset


def _summarize(response: httpx.Response) -> str:
    try:
        body = response.json()
    except ValueError:
        return f"({len(response.content)} bytes)"
    error = body.get("error") if isinstance(body, dict) else None
    if isinstance(error, dict):
        return f"({error.get('code')}: {error.get('message')})"
    return json.dumps(body)[:200]


def _items(body: Any, key: str) -> list[dict[str, Any]]:
    if isinstance(body, list):
        return body
    if isinstance(body, dict) and isinstance(body.get(key), list):
        return body[key]
    return []


def _run_ffmpeg(argv: list[str]) -> None:
    result = subprocess.run(argv, capture_output=True, text=True, check=False)
    if result.returncode != 0:
        detail = (result.stderr or "").strip().splitlines()
        raise SmokeFailure(f"ffmpeg exited {result.returncode}: {detail[-1] if detail else 'no output'}")


def make_test_image(path: Path) -> None:
    _run_ffmpeg([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
        "-f", "lavfi", "-i", "color=c=0x2e4a8a:s=640x360:d=1",
        "-frames:v", "1", str(path),
    ])


def make_test_clip(path: Path) -> None:
    _run_ffmpeg([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
        "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=30",
        "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
        "-t", "3", "-c:v", "libx264", "-preset", "veryfast", "-crf", "23", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "96k", "-shortest", str(path),
    ])


def check_od_bridge(smoke: Gateway, asset_id: str) -> None:
    """Push an asset into a project, preview it through a scope, export the project."""
    project_id = f"smoke-bridge-{uuid.uuid4().hex[:10]}"
    try:
        created = smoke.post(
            "/v1/od/projects",
            expect=(200, 201),
            json={"id": project_id, "name": "OPD Studio smoke bridge"},
        )
        project_id = ((created.json() or {}).get("project") or {}).get("id") or project_id
        pushed = smoke.job(
            "od.push",
            smoke.submit(f"/v1/od/projects/{project_id}/push", {"assetId": asset_id, "name": "cover.jpg"}),
            timeout=120,
        )
        if not pushed.get("result"):
            raise SmokeFailure("od.push produced no result")
        files = _items(smoke.get(f"/v1/od/projects/{project_id}/files").json(), "files")
        names = [item.get("name") for item in files if isinstance(item, dict)]
        if "cover.jpg" not in names:
            raise SmokeFailure(f"pushed file missing from the project files: {names}")
        print(f"od: asset pushed into {project_id} ({len(names)} file(s))")

        minted = smoke.post(
            f"/v1/od/projects/{project_id}/preview-scope",
            expect=(200, 201),
            json={"entry": "cover.jpg"},
        ).json()
        path = urlsplit(str(minted.get("url"))).path
        served = smoke.get(path, auth=False, expect=(200,))
        if not served.content:
            raise SmokeFailure("scoped preview served no bytes")
        print(f"od: preview scope served cover.jpg ({len(served.content)} bytes)")

        exported = smoke.job(
            "od.export",
            smoke.submit(f"/v1/od/projects/{project_id}/export", {"format": "zip"}),
            timeout=180,
        )
        if not exported.get("assetIds"):
            raise SmokeFailure("od.export stored no asset")
        asset = smoke.get(f"/v1/assets/{exported['assetIds'][0]}").json()
        if asset.get("origin") != "od-export":
            raise SmokeFailure(f"export asset origin is {asset.get('origin')!r}")
        print(f"od: export asset {asset['id']} ({asset.get('mime')}, {asset.get('bytes')} bytes)")
    finally:
        try:
            smoke.delete(f"/v1/od/projects/{project_id}", expect=(200, 204, 404))
            print(f"od: project {project_id} deleted")
        except SmokeFailure as exc:
            print(f"od: cleanup warning: {exc}", file=sys.stderr)


def check_daemon(status: dict[str, Any]) -> str:
    open_design = status.get("openDesign") or {}
    daemon_url = open_design.get("daemonUrl")
    if not isinstance(daemon_url, str) or not daemon_url:
        raise SmokeFailure("status has no Open Design daemon URL")
    parts = urlsplit(daemon_url)
    try:
        port = parts.port
    except ValueError:
        port = None
    if parts.hostname not in {"127.0.0.1", "localhost", "::1"}:
        raise SmokeFailure(f"refusing OD mutations: daemon {daemon_url} is not loopback")
    if port != TEST_DAEMON_PORT:
        extra = " (the retired :7456 daemon must not be used)" if port == RETIRED_DAEMON_PORT else ""
        raise SmokeFailure(
            f"refusing OD mutations: daemon {daemon_url} is not the test daemon on :{TEST_DAEMON_PORT}{extra}"
        )
    if not open_design.get("reachable"):
        raise SmokeFailure(f"Open Design daemon {daemon_url} is not reachable")
    print(f"status: OD daemon {daemon_url} (version {open_design.get('version')})")
    return daemon_url


def run(smoke: Gateway, data_dir: Path, work: Path) -> None:
    health = smoke.get("/v1/health", auth=False).json()
    if health.get("ok") is not True:
        raise SmokeFailure("health is not ok")
    print(f"health: {health.get('name')} {health.get('version')} (tls={health.get('tls')})")

    smoke.pair(data_dir)

    status = smoke.get("/v1/status").json()
    check_daemon(status)
    renderer = (status.get("openDesign") or {}).get("renderer")
    if renderer not in {"desktop", "headless", "none"}:
        raise SmokeFailure(f"status reports an unusable Open Design renderer: {renderer!r}")
    print(f"status: OD renderer {renderer}")
    budget = status.get("budget") or {}
    print(f"status: paid budget {budget.get('usedToday')}/{budget.get('paidPerDay')}")

    od_status = smoke.get("/v1/od/status").json()
    if not od_status.get("reachable"):
        raise SmokeFailure("OD status route reports the daemon unreachable")
    print(f"od: status ok, version {od_status.get('version')}")

    projects = _items(smoke.get("/v1/od/projects").json(), "projects")
    print(f"od: {len(projects)} existing project(s)")

    project_id = f"smoke-{uuid.uuid4().hex[:12]}"
    project_name = f"OPD Studio smoke {datetime.now(UTC):%Y-%m-%d %H:%M:%S}"
    try:
        created = smoke.post("/v1/od/projects", expect=(200, 201), json={"id": project_id, "name": project_name})
        project = (created.json() or {}).get("project") or {}
        project_id = project.get("id") or project_id
        print(f"od: project {project_id} created")

        minted = smoke.post(
            f"/v1/od/projects/{project_id}/preview-scope",
            expect=(200, 201),
            json={"entry": "index.html"},
        ).json()
        scope = minted.get("scope")
        url = minted.get("url")
        if not isinstance(scope, str) or len(scope) < 32:
            raise SmokeFailure("preview-scope response has no scope")
        if not isinstance(url, str) or "/v1/od/preview/" not in url:
            raise SmokeFailure("preview-scope URL is not gateway-addressed")
        print(f"od: preview scope minted for {project_id}")
        page = smoke.get(urlsplit(url).path, auth=False, expect=(200, 404))
        print(f"od: preview entry answered HTTP {page.status_code} (project has no index.html yet)")
    finally:
        if project_id:
            try:
                smoke.delete(f"/v1/od/projects/{project_id}", expect=(200, 204, 404))
                print(f"od: project {project_id} deleted")
            except SmokeFailure as exc:
                print(f"od: cleanup warning: {exc}", file=sys.stderr)

    catalog = smoke.get("/v1/amr/models?kind=image", expect=(200, 503))
    if catalog.status_code == 503:
        print("amr: model catalogue skipped (AMR is not configured)", file=sys.stderr)
    else:
        models = _items(catalog.json(), "items")
        if not models:
            raise SmokeFailure("AMR model catalogue is empty")
        print(f"amr: {len(models)} image model(s)")
        for kind in ("video", "audio", "text"):
            rows = _items(smoke.get(f"/v1/amr/models?kind={kind}").json(), "items")
            print(f"amr: {len(rows)} {kind} model(s)")
        text_models = _items(smoke.get("/v1/amr/models?kind=text").json(), "items")
        if not text_models:
            raise SmokeFailure("the text model catalogue is empty")
        if not all(item.get("native") is None for item in text_models):
            raise SmokeFailure("a text model carries a native generation entry")
        image_estimate = next((item.get("estimate") for item in models if item.get("estimate")), None)
        if not isinstance(image_estimate, dict) or image_estimate.get("kind") not in {"fixed", "range", "unknown"}:
            raise SmokeFailure("model items carry no estimate")
        print(f"amr: estimate sample {image_estimate.get('kind')} {image_estimate.get('min')}..{image_estimate.get('max')}")

    templates = _items(smoke.get("/v1/compose/templates").json(), "items")
    names = [item.get("id") for item in templates if isinstance(item, dict)]
    template = "title-band" if "title-band" in names else (names[0] if names else None)
    if not isinstance(template, str):
        raise SmokeFailure("no cover templates are available")
    print(f"compose: {len(names)} template(s), using {template!r}")

    image_path = work / "smoke-background.png"
    make_test_image(image_path)
    background = smoke.upload_asset(image_path, "image/png")
    compose = smoke.submit(
        "/v1/compose/cover",
        {
            "backgroundAssetId": background["id"],
            "title": "OPD Studio smoke",
            "subtitle": "host pipeline check",
            "template": template,
            "platform": "youtube",
        },
    )
    compose_job = smoke.job("compose.cover", compose, timeout=180)
    if not compose_job.get("assetIds"):
        raise SmokeFailure("compose job produced no asset")
    print(f"compose: cover asset {compose_job['assetIds'][0]}")

    cover_asset = compose_job["assetIds"][0]
    check_od_bridge(smoke, cover_asset)

    clip_path = work / "smoke-clip.mp4"
    make_test_clip(clip_path)
    clip = smoke.upload_asset(clip_path, "video/mp4")

    probed = smoke.job("media.probe", smoke.submit("/v1/media/probe", {"assetId": clip["id"]}), timeout=120)
    result = probed.get("result") or {}
    streams = result.get("streams") if isinstance(result, dict) else None
    kinds = {stream.get("codec_type") for stream in streams or [] if isinstance(stream, dict)}
    if not {"video", "audio"} <= kinds:
        raise SmokeFailure(f"probe did not report video and audio streams: {sorted(kinds)}")
    print(f"probe: {len(result.get('streams', []))} stream(s), container {result.get('format', {}).get('format_name')}")

    plan_body = {"assetId": clip["id"], "platform": "youtube", "frame": "landscape", "fit": "cover"}
    planned = smoke.job("media.plan", smoke.submit("/v1/media/plan", plan_body), timeout=120)
    plan_result = planned.get("result")
    if not isinstance(plan_result, dict) or not plan_result:
        raise SmokeFailure("plan job returned no plan")
    print(f"plan: action {plan_result.get('action')}")

    rendered = smoke.job("media.render", smoke.submit("/v1/media/render", plan_body), timeout=300)
    if not rendered.get("assetIds"):
        raise SmokeFailure("render job produced no asset")
    rendered_id = rendered["assetIds"][0]
    rendered_asset = smoke.get(f"/v1/assets/{rendered_id}").json()
    print(f"render: asset {rendered_id} ({rendered_asset.get('kind')}, {rendered_asset.get('bytes')} bytes)")

    verified = smoke.job(
        "media.verify",
        smoke.submit("/v1/media/verify", {"assetId": rendered_id, "platform": "youtube"}),
        timeout=180,
    )
    print(f"verify: checks {len((verified.get('result') or {}).get('checks', []))}")

    metadata = smoke.job(
        "media.metadata",
        smoke.submit(
            "/v1/media/metadata",
            {
                "assetId": rendered_id,
                "platform": "youtube",
                "title": "OPD Studio smoke",
                "description": "Local render generated by gateway/scripts/smoke.py",
                "tags": ["smoke", "opd-studio"],
            },
        ),
        timeout=180,
    )
    if not metadata.get("assetIds"):
        raise SmokeFailure("metadata job produced no asset")
    print(f"metadata: document asset {metadata['assetIds'][0]}")

    upload = smoke.job(
        "media.upload",
        smoke.submit(
            "/v1/media/upload",
            {
                "surface": "api",
                "action": "upload",
                "platform": "vimeo",
                "assetId": rendered_id,
                "execute": False,
                "title": "OPD Studio smoke",
            },
        ),
        timeout=180,
    )
    serialized = json.dumps(upload.get("result"))
    if "dry_run" not in serialized:
        raise SmokeFailure("upload dry run did not report dry_run")
    print("upload: dry run reported; nothing was sent")


EPILOG = """
Examples, from the gateway checkout:

    uv run opdgw serve --port 18791 --data-dir "$HOME/.local/state/opdgw-smoke" \\
        --od-url http://127.0.0.1:7476 &
    uv run python scripts/smoke.py \\
        --base-url http://127.0.0.1:18791 --data-dir "$HOME/.local/state/opdgw-smoke"

Prerequisites:
  * the gateway is already running and reachable at --base-url
    (default http://127.0.0.1:8790)
  * --data-dir is the same directory passed to `opdgw serve`; the script only
    reads the database there to mint a one-time pairing code
  * the gateway's Open Design daemon is the disposable test daemon on
    127.0.0.1:7476; the script refuses OD mutations against any other daemon
    (7456 is the retired smoke daemon and is rejected)

Cost and side effects:
  * never submits a paid generation and never executes an upload (execute:false)
  * reads no environment variables; all input comes from the flags above
  * exit code 0 on PASS, 1 on FAIL, with the reason printed to stderr
"""


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="gateway/scripts/smoke.py",
        description=__doc__.splitlines()[0],
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=EPILOG,
    )
    parser.add_argument(
        "--base-url",
        default="http://127.0.0.1:8790",
        help="gateway base URL (default: %(default)s)",
    )
    parser.add_argument(
        "--data-dir",
        default=str(Path.home() / ".local" / "share" / "opdgw"),
        help="the server's --data-dir (default: %(default)s; used only to mint a pairing code)",
    )
    parser.add_argument("--insecure", action="store_true", help="skip TLS verification for a self-signed HTTPS URL")
    args = parser.parse_args(argv)

    data_dir = Path(args.data_dir).expanduser()
    smoke = Gateway(args.base_url, insecure=args.insecure or args.base_url.startswith("https://"))
    started = time.monotonic()
    try:
        with tempfile.TemporaryDirectory(prefix="opdgw-smoke-") as scratch:
            run(smoke, data_dir, Path(scratch))
    except SmokeFailure as exc:
        print(f"smoke: FAIL {exc}", file=sys.stderr)
        return 1
    finally:
        smoke.close()
    print(f"smoke: PASS in {time.monotonic() - started:.1f}s")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
