"""Run the live contract tests against a disposable gateway and Open Design.

From the checkout root:

    uv run python gateway/scripts/e2e.py \
        --data-dir "$HOME/.local/share/opdgw-e2e" --paid \
        --od-url http://127.0.0.1:17600 \
        --od-isolated-url http://127.0.0.1:17620

``--paid`` allows real AMR generation (money) and a real design run; without it
every paid test is skipped. ``--od-isolated-url`` starts a second gateway for
the stateful Open Design tests, so the daemon named by ``--od-url`` is only read.
Every upload test stays a dry run: nothing is published.

The harness creates projects, jobs and assets in the gateway it is pointed at:
never aim it at a production library.
"""

from __future__ import annotations

import argparse
import json
import os
import signal
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

GATEWAY = Path(__file__).resolve().parents[1]


def _ensure_environment() -> None:
    try:
        import httpx  # noqa: F401
        import pytest  # noqa: F401

        import opdgw  # noqa: F401
    except ImportError:
        if os.environ.get("OPDGW_E2E_REEXEC") == "1":
            raise SystemExit(
                "the gateway project environment is missing; run "
                "`uv sync` in gateway/ and retry"
            ) from None
        environment = {**os.environ, "OPDGW_E2E_REEXEC": "1"}
        os.execvpe(
            "uv",
            ["uv", "run", "--project", str(GATEWAY), "python", *sys.argv],
            environment,
        )


def _free(port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
        probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            probe.bind(("127.0.0.1", port))
        except OSError:
            return False
        return True


def _health(url: str, timeout: float = 2.0) -> bool:
    try:
        with urllib.request.urlopen(url + "/v1/health", timeout=timeout) as response:
            payload = json.loads(response.read())
            return bool(payload.get("ok"))
    except (urllib.error.URLError, OSError, ValueError):
        return False


def _serve_command(gateway: Path, port: int, data_dir: Path, daemon: str | None,
                   paid_per_day: int) -> list[str]:
    console = gateway / ".venv" / "bin" / "opdgw"
    if console.is_file():
        base = [str(console)]
    else:
        base = ["uv", "run", "--project", str(gateway), "opdgw"]
    command = [*base, "serve", "--port", str(port), "--data-dir", str(data_dir)]
    if daemon:
        command += ["--od-url", daemon]
    command += ["--paid-per-day", str(paid_per_day)]
    return command


class Listener:
    """One disposable gateway process."""

    def __init__(self, gateway: Path, port: int, data_dir: Path, daemon: str | None,
                 log: Path, paid_per_day: int = 20) -> None:
        self.port = port
        self.data_dir = data_dir
        self.log = log
        self.url = f"http://127.0.0.1:{port}"
        if not _free(port):
            raise SystemExit(f"port {port} is already in use")
        data_dir.mkdir(parents=True, exist_ok=True)
        log.parent.mkdir(parents=True, exist_ok=True)
        self._stream = log.open("wb")
        self.process = subprocess.Popen(
            _serve_command(gateway, port, data_dir, daemon, paid_per_day),
            cwd=gateway,
            stdout=self._stream,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )

    def ready(self, timeout: float = 30) -> Listener:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.process.poll() is not None:
                tail = self.log.read_text(errors="replace")[-3000:]
                raise SystemExit(f"gateway on {self.port} exited:\n{tail}")
            if _health(self.url):
                return self
            time.sleep(0.1)
        raise SystemExit(f"gateway on {self.port} did not become ready; see {self.log}")

    def stop(self) -> None:
        if self.process.poll() is None:
            try:
                os.killpg(self.process.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
            try:
                self.process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                try:
                    os.killpg(self.process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                self.process.wait(timeout=10)
        self._stream.close()


def _run_pytest(arguments: list[str], log: Path) -> int:
    command = [sys.executable, "-m", "pytest", *arguments]
    log.parent.mkdir(parents=True, exist_ok=True)
    with log.open("w", encoding="utf-8") as stream:
        process = subprocess.Popen(
            command,
            cwd=GATEWAY,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
        )
        assert process.stdout is not None
        for line in process.stdout:
            sys.stdout.write(line)
            stream.write(line)
        return process.wait()


def _junit_rows(path: Path) -> list[tuple[str, str, float]]:
    if not path.is_file():
        return []
    tree = ET.parse(path)
    rows: list[tuple[str, str, float]] = []
    for case in tree.iter("testcase"):
        name = f"{case.get('classname', '')}.{case.get('name', '')}".lstrip(".")
        status = "PASS"
        if case.find("failure") is not None or case.find("error") is not None:
            status = "FAIL"
        elif case.find("skipped") is not None:
            status = "SKIP"
        rows.append((name, status, float(case.get("time") or 0)))
    return rows


def _write_summary(artifacts: Path, rows: list[tuple[str, str, float]], exit_code: int) -> None:
    lines = [
        "# Live end-to-end run",
        "",
        f"exit code: {exit_code}",
        "",
        "| Result | Test | Seconds |",
        "| --- | --- | --- |",
    ]
    lines += [f"| {status} | `{name}` | {seconds:.1f} |" for name, status, seconds in rows]
    routes = artifacts / "routes.md"
    if routes.is_file():
        lines += ["", "## Routes", "", routes.read_text(encoding="utf-8").rstrip()]
    (artifacts / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(
        prog="gateway/scripts/e2e.py", description=__doc__.splitlines()[0]
    )
    parser.add_argument("--base-url", help="Use an already running disposable gateway")
    parser.add_argument("--data-dir", type=Path, required=True,
                        help="Data directory for the gateway (created when managed)")
    parser.add_argument("--paid", action="store_true", help="Allow real provider spending")
    parser.add_argument("--od-url", help="Open Design daemon the main gateway points at")
    parser.add_argument("--od-isolated-url",
                        help="Disposable Open Design daemon for the stateful proxy tests")
    parser.add_argument("--port", type=int, default=18810, help="Managed gateway port")
    parser.add_argument("--od-port", type=int, default=18811,
                        help="Managed isolated-Open-Design gateway port")
    parser.add_argument("--gateway-dir", type=Path, default=GATEWAY,
                        help="Gateway checkout used for managed listeners")
    parser.add_argument("--artifacts", type=Path,
                        help="Directory for run logs and reports (default: <data-dir>/e2e-artifacts)")
    parser.add_argument("--pytest-arg", action="append", default=[],
                        help="Extra pytest argument (repeatable)")
    args = parser.parse_args(argv)

    gateway_dir = args.gateway_dir.resolve()
    if not (gateway_dir / "src" / "opdgw").is_dir():
        parser.error(f"{gateway_dir} is not a gateway checkout")

    artifacts = (args.artifacts or args.data_dir / "e2e-artifacts").resolve()
    artifacts.mkdir(parents=True, exist_ok=True)

    listeners: list[Listener] = []
    base_url = args.base_url
    od_gateway_url: str | None = None
    od_gateway_data: Path | None = None
    try:
        if not base_url:
            listener = Listener(
                gateway_dir, args.port, args.data_dir, args.od_url,
                artifacts / f"gateway-{args.port}.log",
            ).ready()
            listeners.append(listener)
            base_url = listener.url
        if args.od_isolated_url:
            od_gateway_data = args.data_dir.parent / f"{args.data_dir.name}-od"
            listener = Listener(
                gateway_dir, args.od_port, od_gateway_data, args.od_isolated_url,
                artifacts / f"gateway-{args.od_port}.log",
            ).ready()
            listeners.append(listener)
            od_gateway_url = listener.url

        junit = artifacts / "junit.xml"
        routes = artifacts / "routes.md"
        arguments = [
            str(gateway_dir / "e2e"),
            "-v",
            "-ra",
            "--tb=short",
            "--junitxml",
            str(junit),
            "--report",
            str(routes),
            "--base-url",
            base_url,
            "--data-dir",
            str(args.data_dir),
        ]
        if args.paid:
            arguments.append("--paid")
        if args.od_url:
            arguments += ["--od-url", args.od_url]
        if od_gateway_url and od_gateway_data:
            arguments += [
                "--od-gateway", od_gateway_url,
                "--od-gateway-data-dir", str(od_gateway_data),
            ]
        arguments += args.pytest_arg

        exit_code = _run_pytest(arguments, artifacts / "run.log")
    finally:
        for listener in reversed(listeners):
            listener.stop()

    rows = _junit_rows(junit)
    _write_summary(artifacts, rows, exit_code)
    print()
    print(f"{'RESULT':6} {'TEST':70} {'SECONDS':>7}")
    for name, status, seconds in rows:
        print(f"{status:6} {name[:70]:70} {seconds:7.1f}")
    counts: dict[str, int] = {}
    for _, status, _ in rows:
        counts[status] = counts.get(status, 0) + 1
    print()
    print("artifacts:", artifacts)
    print("results:", ", ".join(f"{key}={value}" for key, value in sorted(counts.items())))
    return exit_code


if __name__ == "__main__":
    _ensure_environment()
    raise SystemExit(main(sys.argv[1:]))
