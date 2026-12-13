"""Fixtures for the opt-in live contract tests.

Invoke through ``gateway/scripts/e2e.py``; a bare ``pytest -q`` never collects
this directory (``pyproject.toml`` testpaths is ``tests``).
"""

from __future__ import annotations

import hashlib
import json
import os
import socket
import ssl
import time
from collections import defaultdict
from pathlib import Path

import httpx
import pytest

from .live import (
    ROUTES,
    Gateway,
    allocate_port,
    ffmpeg,
    route_name,
)

INDEX_HTML = b"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>Live contract</title></head>
<body><h1 id="title">Open Design live test</h1></body></html>
"""


def pytest_addoption(parser):
    group = parser.getgroup("live")
    group.addoption(
        "--base-url",
        default=os.environ.get("E2E_BASE_URL"),
        help="Disposable running gateway, e.g. http://127.0.0.1:18810",
    )
    group.addoption(
        "--data-dir",
        type=Path,
        default=Path(os.environ["E2E_DATA_DIR"]) if os.environ.get("E2E_DATA_DIR") else None,
        help="The same local data directory passed to opdgw serve",
    )
    group.addoption(
        "--od-url",
        default=os.environ.get("E2E_OD_URL"),
        help="Expected Open Design daemon base URL",
    )
    group.addoption("--paid", action="store_true", help="Allow real provider spending")
    group.addoption(
        "--od-media",
        action="store_true",
        help="Submit an Open Design media task (needs --paid)",
    )
    group.addoption(
        "--backend-source",
        type=Path,
        default=Path(os.environ["OPDGW_BACKEND_SOURCE"]) if os.environ.get("OPDGW_BACKEND_SOURCE") else None,
        help="Gateway checkout carrying the OD-media routes (default: this checkout)",
    )
    group.addoption(
        "--od-gateway",
        default=os.environ.get("E2E_OD_BASE_URL"),
        help="Gateway whose --od-url points at a disposable Open Design daemon",
    )
    group.addoption(
        "--od-gateway-data-dir",
        type=Path,
        default=Path(os.environ["E2E_OD_DATA_DIR"]) if os.environ.get("E2E_OD_DATA_DIR") else None,
        help="Data directory of the disposable Open Design gateway",
    )
    group.addoption(
        "--report", type=Path, help="Write the per-route PASS/FAIL table as Markdown here"
    )


# Group requests by contract path, never by secret-bearing capability URLs.
responses: dict[str, set[int]] = defaultdict(set)
failed: set[str] = set()
last_route: str | None = None


def record(response):
    global last_route
    last_route = route_name(response.request.method, response.request.url.path)
    responses[last_route].add(response.status_code)


def pytest_runtest_setup(item):
    global last_route
    last_route = None


def pytest_runtest_logreport(report):
    # A route is only FAIL when its own exchange was refused; an assertion
    # about a job's outcome after polling must not indict the polling route.
    if report.failed and last_route:
        text = str(report.longrepr)
        if last_route in text and "expected" in text:
            failed.add(last_route)


def route_rows() -> list[tuple[str, str, str]]:
    return [
        (route, "FAIL" if route in failed else "PASS", ", ".join(map(str, sorted(statuses))))
        for route, statuses in sorted(responses.items())
    ]


def unexercised_routes() -> list[str]:
    return sorted(
        {f"{method} {route.path}" for route in ROUTES for method in sorted(route.methods - {"HEAD"})}
        - set(responses)
    )


def pytest_terminal_summary(terminalreporter, exitstatus, config):
    rows = route_rows()
    missing = unexercised_routes()
    terminalreporter.write_sep("=", f"Live routes exercised: {len(rows)} (expected refusals count as PASS)")
    for route, result, statuses in rows:
        terminalreporter.write_line(f"{result}  {route:58} {statuses}")
    if missing:
        terminalreporter.write_line(f"never exercised ({len(missing)}):")
        for route in missing:
            terminalreporter.write_line(f"  --  {route}")
    report = config.getoption("--report")
    if report:
        report.parent.mkdir(parents=True, exist_ok=True)
        header = [
            f"# Live route report — {time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())}",
            "",
            f"- gateway: {config.getoption('--base-url')} (data `{config.getoption('--data-dir')}`)",
            f"- open design: {config.getoption('--od-url') or 'auto'}",
            f"- paid calls: {'ENABLED' if config.getoption('--paid') else 'disabled'}",
            "",
        ]
        lines = header + ["| Result | Route | Statuses |", "| --- | --- | --- |"]
        lines += [f"| {result} | `{route}` | {statuses} |" for route, result, statuses in rows]
        lines += ["", f"Never exercised ({len(missing)}):", ""]
        lines += [f"- `{route}`" for route in missing] or ["- none"]
        report.write_text("\n".join(lines) + "\n", encoding="utf-8")
        terminalreporter.write_line(f"route table: {report}")


def pytest_report_header(config):
    return [
        f"live gateway: {config.getoption('--base-url')} (data {config.getoption('--data-dir')})",
        f"open design: {config.getoption('--od-url') or 'auto'}",
        f"design gateway: {config.getoption('--od-gateway') or 'absent'}",
        f"paid calls: {'ENABLED' if config.getoption('--paid') else 'disabled'}",
    ]


def _paired(url: str, data_dir: Path | None) -> Gateway:
    if not data_dir or not (data_dir / "gateway.db").is_file():
        raise AssertionError("the data directory must belong to the running gateway")
    gateway = Gateway(url, data_dir, record)
    gateway.pair()
    return gateway


def _teardown(gateway: Gateway) -> None:
    if gateway.headers and gateway.device:
        try:
            gateway.request("DELETE", f"/devices/{gateway.device}")
        except AssertionError:
            pass
    gateway.http.close()


@pytest.fixture(scope="session")
def gw(pytestconfig):
    url = pytestconfig.getoption("--base-url")
    root = pytestconfig.getoption("--data-dir")
    if not url or not root:
        pytest.skip("live gateway required: provide --base-url and --data-dir")
    gateway = _paired(url, root)
    try:
        yield gateway
    finally:
        _teardown(gateway)


@pytest.fixture(scope="session")
def paid(pytestconfig):
    if not pytestconfig.getoption("--paid"):
        pytest.skip("real provider call requires --paid")


@pytest.fixture(scope="session")
def od_gw(pytestconfig):
    url = pytestconfig.getoption("--od-gateway")
    root = pytestconfig.getoption("--od-gateway-data-dir")
    if not url:
        pytest.skip("stateful Open Design tests need --od-gateway and --od-gateway-data-dir")
    gateway = _paired(url, root)
    try:
        yield gateway
    finally:
        _teardown(gateway)


@pytest.fixture(scope="session")
def od_url(gw, pytestconfig):
    status = gw.get("/od/status")
    expected = pytestconfig.getoption("--od-url")
    if expected:
        assert status["daemonUrl"] == expected.rstrip("/"), status
    if not status["reachable"]:
        if expected:
            pytest.fail("the configured Open Design daemon is unreachable")
        pytest.skip("Open Design is not reachable")
    return status["daemonUrl"]


@pytest.fixture(scope="session")
def daemon_url(od_gw, pytestconfig):
    status = od_gw.get("/od/status")
    expected = pytestconfig.getoption("--od-url")
    if expected:
        assert status["daemonUrl"] == expected.rstrip("/"), status
    if not status["reachable"]:
        pytest.fail("the disposable Open Design daemon is unreachable")
    return status["daemonUrl"]


@pytest.fixture(scope="session")
def backup_source(pytestconfig):
    source = pytestconfig.getoption("--backend-source")
    if source is None:
        source = Path(__file__).resolve().parents[1]
    if not (source / "src" / "opdgw").is_dir():
        pytest.skip(f"OD-media routes need a gateway checkout; {source} is not one")
    return source


@pytest.fixture(scope="session")
def aux_port():
    return allocate_port()



@pytest.fixture(scope="session")
def artifacts(pytestconfig):
    report = pytestconfig.getoption("--report")
    root = report.parent if report else Path(pytestconfig.getoption("--data-dir") or ".") / "e2e"
    root.mkdir(parents=True, exist_ok=True)
    return root


@pytest.fixture(scope="session")
def png():
    return ffmpeg(
        "-f", "lavfi", "-i", "testsrc=size=640x360", "-frames:v", "1",
        "-f", "image2pipe", "-c:v", "png",
    )


@pytest.fixture(scope="session")
def png_9x16():
    return ffmpeg(
        "-f", "lavfi", "-i", "testsrc=size=360x640", "-frames:v", "1",
        "-f", "image2pipe", "-c:v", "png",
    )


@pytest.fixture(scope="session")
def movie():
    return ffmpeg(
        "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=24:duration=2",
        "-f", "lavfi", "-i", "sine=duration=2:sample_rate=48000",
        "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-movflags", "frag_keyframe+empty_moov", "-f", "mp4",
    )


@pytest.fixture(scope="session")
def movie_1080p():
    """A real 1080p upload for platform plans that require a minimum."""
    return ffmpeg(
        "-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=30:duration=2",
        "-f", "lavfi", "-i", "sine=duration=2:sample_rate=48000",
        "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-movflags", "frag_keyframe+empty_moov", "-f", "mp4",
    )


@pytest.fixture(scope="session")
def movie_source():
    """Six seconds of 1080p with audio: long enough for every platform profile."""
    return ffmpeg(
        "-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=30:duration=6",
        "-f", "lavfi", "-i", "sine=frequency=440:duration=6:sample_rate=48000",
        "-c:v", "libx264", "-preset", "ultrafast", "-crf", "28", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "96k", "-shortest",
        "-movflags", "frag_keyframe+empty_moov", "-f", "mp4",
    )


@pytest.fixture(scope="session")
def movie_short():
    """A clip too short to be mistaken for a complete upload."""
    return ffmpeg(
        "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=24:duration=0.4",
        "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
        "-movflags", "frag_keyframe+empty_moov", "-f", "mp4",
    )


@pytest.fixture(scope="session")
def audio_mp3():
    return ffmpeg("-f", "lavfi", "-i", "sine=duration=1", "-f", "mp3")


@pytest.fixture(scope="session")
def project(od_gw, daemon_url):
    result = od_gw.request(
        "POST", "/od/projects", (200, 201), json={"name": "Live contract project"}
    ).json()
    project_id = result["project"]["id"] if isinstance(result.get("project"), dict) else result["id"]
    try:
        yield project_id
    finally:
        od_gw.request("DELETE", f"/od/projects/{project_id}", (200, 204, 404))


@pytest.fixture(scope="session")
def project_with_file(od_gw, project, png):
    """A project that owns ``index.html`` and ``screenshot.png``."""
    html = od_gw.upload("index.html", INDEX_HTML, "text/html")
    image = od_gw.upload("screenshot.png", png, "image/png")
    for asset_id, name in ((html["id"], "index.html"), (image["id"], "screenshot.png")):
        job = od_gw.request(
            "POST",
            f"/od/projects/{project}/push",
            202,
            json={"assetId": asset_id, "name": name},
        ).json()
        od_gw.wait(job["id"])
    return project


def fetch_leaf_fingerprint(host: str, port: int) -> str:
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    with socket.create_connection((host, port), timeout=10) as sock, context.wrap_socket(sock) as tls:
        return hashlib.sha256(tls.getpeercert(binary_form=True)).hexdigest()


def free_port() -> int:
    return allocate_port()


def json_body(response: httpx.Response) -> dict:
    return json.loads(response.content)


__all__ = ["INDEX_HTML", "fetch_leaf_fingerprint", "free_port", "json_body"]
