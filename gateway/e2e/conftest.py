"""Fixtures for the opt-in live contract tests.

Invoke through ``gateway/scripts/e2e.py``; a bare ``pytest -q`` never collects
this directory (``pyproject.toml`` testpaths is ``tests``).
"""

from __future__ import annotations

import hashlib
import socket
import ssl
from collections import defaultdict
from pathlib import Path

import pytest

from .live import Gateway, allocate_port, ffmpeg, route_name

#: Another lane's checkout may expose the OD-media routes before they land on
#: main; tests skip with a reason when it is absent.
DEFAULT_BACKEND_SOURCE = Path("/fast/scratch/opdapk/wt/e2e-gw-backend/gateway")


def pytest_addoption(parser):
    group = parser.getgroup("live")
    group.addoption("--base-url", help="Disposable running gateway, e.g. http://127.0.0.1:18810")
    group.addoption("--data-dir", type=Path, help="The same local data directory passed to opdgw serve")
    group.addoption("--od-url", help="Expected Open Design daemon base URL")
    group.addoption("--paid", action="store_true", help="Allow real paid AMR generation and design runs")
    group.addoption("--od-media", action="store_true",
                    help="Opt into an OD media submission (needs a daemon with OD_MEDIA_ALLOW_STUBS=1)")
    group.addoption("--backend-source", type=Path, default=DEFAULT_BACKEND_SOURCE,
                    help="Gateway checkout that already carries the OD-media routes")
    group.addoption("--report", type=Path,
                    help="Write the per-route PASS/FAIL table as Markdown here")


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
    if report.failed and last_route:
        failed.add(last_route)


def route_rows() -> list[tuple[str, str, str]]:
    return [
        (route, "FAIL" if route in failed else "PASS", ", ".join(map(str, sorted(statuses))))
        for route, statuses in sorted(responses.items())
    ]


def pytest_terminal_summary(terminalreporter, exitstatus, config):
    rows = route_rows()
    terminalreporter.write_sep("=", f"Live routes exercised: {len(rows)} (expected refusals count as PASS)")
    for route, result, statuses in rows:
        terminalreporter.write_line(f"{result}  {route:58} {statuses}")
    report = config.getoption("--report")
    if report:
        report.parent.mkdir(parents=True, exist_ok=True)
        lines = ["| Result | Route | Statuses |", "| --- | --- | --- |"]
        lines += [f"| {result} | `{route}` | {statuses} |" for route, result, statuses in rows]
        report.write_text("\n".join(lines) + "\n", encoding="utf-8")
        terminalreporter.write_line(f"route table: {report}")


def pytest_report_header(config):
    return [
        f"live gateway: {config.getoption('--base-url')} (data {config.getoption('--data-dir')})",
        f"open design: {config.getoption('--od-url') or 'auto'}",
        f"paid calls: {'ENABLED' if config.getoption('--paid') else 'disabled'}",
    ]


@pytest.fixture(scope="session")
def gw(pytestconfig):
    url = pytestconfig.getoption("--base-url")
    root = pytestconfig.getoption("--data-dir")
    if not url or not root:
        pytest.skip("live gateway required: provide --base-url and --data-dir")
    if not (root / "gateway.db").is_file():
        pytest.fail("--data-dir must be the disposable data directory of the running gateway")
    gateway = Gateway(url, root, record)
    try:
        gateway.pair()
        yield gateway
    finally:
        if gateway.headers and gateway.device:
            try:
                gateway.request("DELETE", f"/devices/{gateway.device}")
            except AssertionError:
                pass
        gateway.http.close()


@pytest.fixture(scope="session")
def paid(pytestconfig):
    if not pytestconfig.getoption("--paid"):
        pytest.skip("real provider call requires --paid")


@pytest.fixture(scope="session")
def od_media_opt_in(pytestconfig):
    if not pytestconfig.getoption("--od-media"):
        pytest.skip("OD media submission requires --od-media")
    if not pytestconfig.getoption("--paid"):
        pytest.skip("OD media submission spends provider budget: also pass --paid")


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
def backup_source(pytestconfig):
    source = pytestconfig.getoption("--backend-source")
    if source is None or not (source / "src" / "opdgw").is_dir():
        pytest.skip(f"OD-media routes are not on main and {source} does not exist")
    return source


@pytest.fixture(scope="session")
def aux_port():
    return allocate_port()


@pytest.fixture(scope="session")
def png():
    return ffmpeg("-f", "lavfi", "-i", "testsrc=size=640x360", "-frames:v", "1",
                  "-f", "image2pipe", "-c:v", "png")


@pytest.fixture(scope="session")
def png_9x16():
    return ffmpeg("-f", "lavfi", "-i", "testsrc=size=360x640", "-frames:v", "1",
                  "-f", "image2pipe", "-c:v", "png")


@pytest.fixture(scope="session")
def movie():
    return ffmpeg("-f", "lavfi", "-i", "testsrc2=size=320x180:rate=24:duration=2",
                  "-f", "lavfi", "-i", "sine=duration=2:sample_rate=48000",
                  "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                  "-c:a", "aac", "-movflags", "frag_keyframe+empty_moov", "-f", "mp4")


@pytest.fixture(scope="session")
def movie_1080p():
    """A real 1080p upload for platform plans that require a minimum."""
    return ffmpeg("-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=30:duration=2",
                  "-f", "lavfi", "-i", "sine=duration=2:sample_rate=48000",
                  "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                  "-c:a", "aac", "-movflags", "frag_keyframe+empty_moov", "-f", "mp4")


@pytest.fixture(scope="session")
def project(gw, od_url):
    result = gw.request("POST", "/od/projects", (200, 201), json={"name": "Live contract test"}).json()
    pid = result["project"]["id"] if isinstance(result.get("project"), dict) else result["id"]
    try:
        yield pid
    finally:
        gw.request("DELETE", f"/od/projects/{pid}", (200, 204, 404))


def fetch_leaf_fingerprint(host: str, port: int) -> str:
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    with socket.create_connection((host, port), timeout=10) as sock, context.wrap_socket(sock) as tls:
        return hashlib.sha256(tls.getpeercert(binary_form=True)).hexdigest()


def free_port() -> int:
    return allocate_port()
