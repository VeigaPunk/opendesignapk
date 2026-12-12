"""Command line entry point for the OPD Studio gateway."""

from __future__ import annotations

import argparse
import ipaddress
import os
import sys
from pathlib import Path
from urllib.parse import urlencode, urlsplit

from . import VERSION
from .auth import (
    PAIR_CODE_TTL_SECONDS,
    Auth,
    atomic_write_json,
    ensure_tls,
    local_ipv4,
    read_json_file,
    read_tls_identity,
)
from .errors import now

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 8790
DEFAULT_PAID_PER_DAY = 20
DEFAULT_DRAFT_MODEL = "deepseek-v4.1-flash"
SETTINGS_FILE = "settings.json"


def default_data_dir() -> Path:
    xdg = os.environ.get("XDG_DATA_HOME")
    base = Path(xdg) if xdg else Path.home() / ".local" / "share"
    return base / "opdgw"


def _prepare_data_dir(value: Path | None) -> Path:
    directory = (value or default_data_dir()).expanduser()
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    if not directory.is_dir():
        raise RuntimeError(f"{directory.name} is not a directory")
    try:
        os.chmod(directory, 0o700)
    except OSError:
        pass
    return directory


def is_loopback_host(host: str) -> bool:
    value = host.strip().strip("[]").rstrip(".").lower()
    if value == "localhost":
        return True
    try:
        return ipaddress.ip_address(value).is_loopback
    except ValueError:
        return False


def advertised_host(host: str) -> str:
    """Address a phone can use for the given bind address."""
    value = host.strip()
    bare = value.strip("[]").lower()
    if bare in {"", "0.0.0.0", "::"}:
        return local_ipv4() or DEFAULT_HOST
    return value.strip("[]")


def base_url(scheme: str, host: str, port: int) -> str:
    literal = host.strip().strip("[]")
    if ":" in literal:
        literal = f"[{literal}]"
    return f"{scheme}://{literal}:{port}"


def normalize_url(value: str) -> str:
    """Validate a gateway base URL and drop a trailing slash."""
    parts = urlsplit(value.strip())
    scheme = parts.scheme.lower()
    if scheme not in {"http", "https"}:
        raise ValueError("URL must use http:// or https://")
    if not parts.netloc:
        raise ValueError("URL must include a host")
    if parts.username is not None or parts.password is not None:
        raise ValueError("URL must not contain credentials")
    if parts.query or parts.fragment:
        raise ValueError("URL must not contain a query string or fragment")
    if parts.path not in {"", "/"}:
        raise ValueError("URL must be a base URL without a path")
    try:
        port = parts.port
    except ValueError as exc:
        raise ValueError("URL has an invalid port") from exc
    hostname = parts.hostname
    if not hostname:
        raise ValueError("URL must include a host")
    host_text = f"[{hostname}]" if ":" in hostname else hostname
    if port is not None:
        host_text = f"{host_text}:{port}"
    return f"{scheme}://{host_text}"


def _settings_path(data_dir: Path) -> Path:
    return data_dir / SETTINGS_FILE


def save_last_url(data_dir: Path, url: str) -> None:
    atomic_write_json(
        _settings_path(data_dir), {"url": url, "updatedAt": now()}
    )


def load_last_url(data_dir: Path) -> str | None:
    raw = read_json_file(_settings_path(data_dir), {})
    if not isinstance(raw, dict):
        return None
    value = raw.get("url")
    if not isinstance(value, str) or not value.strip():
        return None
    try:
        return normalize_url(value)
    except ValueError:
        return None


def _port(value: str) -> int:
    try:
        port = int(value)
    except ValueError as exc:
        raise argparse.ArgumentTypeError("port must be an integer") from exc
    if not 1 <= port <= 65535:
        raise argparse.ArgumentTypeError("port must be between 1 and 65535")
    return port


def _paid_per_day(value: str) -> int:
    try:
        cap = int(value)
    except ValueError as exc:
        raise argparse.ArgumentTypeError("must be an integer") from exc
    if cap < 0:
        raise argparse.ArgumentTypeError("must not be negative")
    return cap


def command_serve(args: argparse.Namespace) -> int:
    data_dir = _prepare_data_dir(args.data_dir)
    host = args.host.strip() or DEFAULT_HOST
    use_tls = args.tls == "auto" and not is_loopback_host(host)

    cert_path: str | None = None
    key_path: str | None = None
    if use_tls:
        identity = ensure_tls(data_dir, host=advertised_host(host))
        cert_path = str(identity.cert_path)
        key_path = str(identity.key_path)
    elif not is_loopback_host(host):
        print(
            "warning: serving outside loopback without TLS; "
            "device tokens will be sent in clear text",
            file=sys.stderr,
        )

    from .app import create_app

    application = create_app(
        data_dir,
        od_url=args.od_url,
        tls=use_tls,
        paid_per_day=args.paid_per_day,
        draft_model=args.draft_model,
    )
    save_last_url(
        data_dir,
        base_url("https" if use_tls else "http", advertised_host(host), args.port),
    )

    import uvicorn

    uvicorn.run(
        application,
        host=host,
        port=args.port,
        access_log=False,
        proxy_headers=False,
        server_header=False,
        ssl_certfile=cert_path,
        ssl_keyfile=key_path,
        # uvicorn closes an idle keep-alive connection after 5 s by default. A client that sends
        # the next request on such a connection reads an empty reply and fails with
        # "unexpected end of stream", which is what a reused connection to this gateway hit.
        # The app's client gives up on a read after 30 s, so hold the connection for 65 s.
        timeout_keep_alive=65,
    )
    return 0


def command_pair(args: argparse.Namespace) -> int:
    data_dir = _prepare_data_dir(args.data_dir)
    if args.url:
        url = normalize_url(args.url)
    else:
        url = load_last_url(data_dir) or base_url(
            "http", DEFAULT_HOST, DEFAULT_PORT
        )

    parts = urlsplit(url)
    if parts.scheme == "https":
        identity = read_tls_identity(data_dir)
        if identity is None:
            raise RuntimeError(
                "no TLS certificate found in the data directory; "
                "start `opdgw serve` first or pair with an http URL"
            )
        fingerprint = identity.fingerprint
    else:
        fingerprint = "none"
        if parts.hostname and not is_loopback_host(parts.hostname):
            print(
                "warning: pairing over plain HTTP outside loopback; "
                "the device token would travel unencrypted",
                file=sys.stderr,
            )

    code = Auth(data_dir).issue_code()
    link = "opdapk://pair?" + urlencode(
        {"url": url, "code": code, "fp": fingerprint}
    )

    import segno

    print(f"Pairing code: {code}")
    print(f"Gateway: {url}")
    print(
        f"Code expires in {PAIR_CODE_TTL_SECONDS // 60} minutes "
        "and can be used once."
    )
    print()
    qr = segno.make(link, micro=False)
    qr.terminal(out=sys.stdout, compact=True, border=2)
    sys.stdout.flush()
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="opdgw", description="OPD Studio host gateway"
    )
    parser.add_argument(
        "--version", action="version", version=f"%(prog)s {VERSION}"
    )
    subcommands = parser.add_subparsers(dest="command", required=True)

    serve = subcommands.add_parser("serve", help="run the gateway server")
    serve.add_argument("--host", default=DEFAULT_HOST)
    serve.add_argument("--port", type=_port, default=DEFAULT_PORT)
    serve.add_argument("--data-dir", type=Path, default=None)
    serve.add_argument(
        "--tls",
        choices=("auto", "off"),
        default="auto",
        help="auto enables TLS for non-loopback hosts (default: auto)",
    )
    serve.add_argument(
        "--od-url",
        default=None,
        help="Open Design daemon URL (default: OD_DAEMON_URL or loopback)",
    )
    serve.add_argument(
        "--paid-per-day", type=_paid_per_day, default=DEFAULT_PAID_PER_DAY
    )
    serve.add_argument(
        "--draft-model",
        default=DEFAULT_DRAFT_MODEL,
        help=f"AMR text model for drafting (default: {DEFAULT_DRAFT_MODEL})",
    )
    serve.set_defaults(handler=command_serve)

    pair = subcommands.add_parser(
        "pair", help="issue a pairing code and print its terminal QR"
    )
    pair.add_argument("--data-dir", type=Path, default=None)
    pair.add_argument(
        "--url",
        default=None,
        help="gateway base URL (default: last serve URL, else loopback)",
    )
    pair.set_defaults(handler=command_pair)
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        return int(args.handler(args))
    except KeyboardInterrupt:
        return 130
    except ValueError as exc:
        print(f"opdgw: {exc}", file=sys.stderr)
        return 2
    except (OSError, RuntimeError) as exc:
        print(f"opdgw: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
