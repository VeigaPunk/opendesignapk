"""Device pairing, bearer-token authentication and the gateway's TLS identity.

Pairing codes and device tokens are persisted in ``<data-dir>/auth.json``. The
plaintext pairing code is shown once by ``opdgw pair`` and is stored only as a
SHA-256 digest. Device tokens are likewise stored hashed; verification compares
digests in constant time.

State is written atomically and guarded by both a process lock and a file lock,
so ``opdgw pair`` and a running ``opdgw serve`` can use the same data directory.
"""

from __future__ import annotations

import fcntl
import hashlib
import hmac
import ipaddress
import json
import os
import secrets
import socket
import tempfile
import threading
import time
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import TYPE_CHECKING, Any

from starlette.concurrency import run_in_threadpool
from starlette.requests import Request
from starlette.responses import JSONResponse
from starlette.routing import Route

from . import NAME, VERSION
from .errors import GatewayError, json_body, now, page, require_str

if TYPE_CHECKING:
    from cryptography import x509

PAIR_CODE_TTL_SECONDS = 10 * 60
PAIR_FAILURE_LIMIT = 5
PAIR_FAILURE_WINDOW_SECONDS = 60.0
#: Failed pairings per window across every client address, so rotating source
#: addresses cannot multiply the per-address budget.
PAIR_FAILURE_GLOBAL_LIMIT = 20
LAST_SEEN_INTERVAL_SECONDS = 60.0

_AUTH_FILE = "auth.json"
_LOCK_FILE = ".auth.lock"
_TLS_DIR = "tls"
_CERT_FILE = "cert.pem"
_KEY_FILE = "key.pem"
_TOKEN_BYTES = 32
_DEVICE_NAME_LIMIT = 80
_HEX_DIGITS = frozenset("0123456789abcdef")


# ---------------------------------------------------------------------------
# Persistence helpers


def _ensure_private_dir(path: Path) -> None:
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    if not path.is_dir():
        raise RuntimeError(f"{path.name} is not a directory")
    try:
        os.chmod(path, 0o700)
    except OSError:
        pass


def read_json_file(path: Path, default: Any) -> Any:
    """Read a JSON file, returning ``default`` when it does not exist.

    A malformed file raises ``RuntimeError`` instead of silently discarding
    paired devices or credentials.
    """
    try:
        raw = path.read_text(encoding="utf-8")
    except FileNotFoundError:
        return default
    except OSError as exc:
        raise RuntimeError(f"cannot read {path.name}: {exc.strerror or exc}") from exc
    if not raw.strip():
        return default
    try:
        return json.loads(raw)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"{path.name} is not valid JSON") from exc


def _fsync_directory(path: Path) -> None:
    flags = os.O_RDONLY | getattr(os, "O_DIRECTORY", 0)
    try:
        fd = os.open(path, flags)
    except OSError:
        return
    try:
        os.fsync(fd)
    except OSError:
        pass
    finally:
        os.close(fd)


def _atomic_write_bytes(path: Path, data: bytes, mode: int) -> None:
    _ensure_private_dir(path.parent)
    fd, temporary_name = tempfile.mkstemp(
        prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent)
    )
    temporary = Path(temporary_name)
    try:
        os.fchmod(fd, mode)
        with os.fdopen(fd, "wb") as handle:
            fd = -1
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temporary, path)
    except BaseException:
        if fd >= 0:
            try:
                os.close(fd)
            except OSError:
                pass
        try:
            temporary.unlink()
        except OSError:
            pass
        raise
    try:
        os.chmod(path, mode)
    except OSError:
        pass
    _fsync_directory(path.parent)


def atomic_write_json(path: Path, payload: Any) -> None:
    """Write JSON with restrictive permissions, replacing the file atomically."""
    data = json.dumps(
        payload, ensure_ascii=False, separators=(",", ":"), sort_keys=True
    ).encode("utf-8")
    _atomic_write_bytes(path, data + b"\n", 0o600)


@contextmanager
def _lock_file(path: Path) -> Iterator[None]:
    fd = os.open(path, os.O_CREAT | os.O_RDWR, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        yield
    finally:
        try:
            fcntl.flock(fd, fcntl.LOCK_UN)
        finally:
            os.close(fd)


# ---------------------------------------------------------------------------
# Authentication


def _digest(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def _valid_digest(value: Any) -> bool:
    return (
        isinstance(value, str)
        and len(value) == 64
        and all(character in _HEX_DIGITS for character in value)
    )


def _parse_timestamp(value: str) -> datetime | None:
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    return parsed if parsed.tzinfo is not None else parsed.replace(tzinfo=UTC)


def _last_seen_due(last_seen_at: str) -> bool:
    previous = _parse_timestamp(last_seen_at)
    current = _parse_timestamp(now())
    if previous is None or current is None:
        return True
    return (current - previous).total_seconds() >= LAST_SEEN_INTERVAL_SECONDS


def _clean_device_name(value: Any) -> str:
    if not isinstance(value, str):
        raise GatewayError(
            "invalid_request", "deviceName must be a string.", status=400
        )
    printable = "".join(
        character for character in value if character.isprintable() or character == " "
    )
    name = " ".join(printable.split())
    if not name:
        raise GatewayError(
            "invalid_request", "deviceName must not be empty.", status=400
        )
    return name[:_DEVICE_NAME_LIMIT]


def _unauthorized() -> GatewayError:
    return GatewayError(
        "unauthorized",
        "The device token is missing, invalid, or revoked.",
        status=401,
    )


def _parse_devices(raw: Any) -> list[dict[str, str]]:
    devices: list[dict[str, str]] = []
    seen: set[str] = set()
    if not isinstance(raw, list):
        return devices
    for item in raw:
        if not isinstance(item, dict):
            continue
        device_id = item.get("id")
        name = item.get("name")
        token_hash = item.get("tokenHash")
        created_at = item.get("createdAt")
        if not all(
            isinstance(field, str) and field
            for field in (device_id, name, token_hash, created_at)
        ):
            continue
        if not _valid_digest(token_hash) or device_id in seen:
            continue
        seen.add(device_id)
        last_seen_at = item.get("lastSeenAt")
        if not isinstance(last_seen_at, str) or not last_seen_at:
            last_seen_at = created_at
        devices.append(
            {
                "id": device_id,
                "name": name[:_DEVICE_NAME_LIMIT],
                "tokenHash": token_hash,
                "createdAt": created_at,
                "lastSeenAt": last_seen_at,
            }
        )
    return devices


def _parse_pair_code(raw: Any) -> dict[str, Any] | None:
    if not isinstance(raw, dict):
        return None
    code_hash = raw.get("hash")
    created_at = raw.get("createdAt")
    expires_at = raw.get("expiresAt")
    if (
        _valid_digest(code_hash)
        and isinstance(created_at, str)
        and created_at
        and isinstance(expires_at, (int, float))
    ):
        return {
            "hash": code_hash,
            "createdAt": created_at,
            "expiresAt": float(expires_at),
        }
    return None


class Auth:
    """Pairing codes, device tokens and device records for one data directory."""

    def __init__(self, data_dir: Path | str):
        self.data_dir = Path(data_dir).expanduser()
        _ensure_private_dir(self.data_dir)
        self._state_path = self.data_dir / _AUTH_FILE
        self._lock_path = self.data_dir / _LOCK_FILE
        self._lock = threading.RLock()
        self._failures: dict[str, list[float]] = {}
        # Kept apart from ``_failures`` so the per-address eviction never drops it.
        self._global_failures: list[float] = []
        with self._lock:
            self._load_locked()

    # -- state handling ----------------------------------------------------

    @contextmanager
    def _file_lock(self) -> Iterator[None]:
        with _lock_file(self._lock_path):
            yield

    def _load_locked(self) -> None:
        raw = read_json_file(self._state_path, {})
        if not isinstance(raw, dict):
            raw = {}
        self._devices = _parse_devices(raw.get("devices"))
        pair_code = _parse_pair_code(raw.get("pairCode"))
        if pair_code is not None and time.time() >= pair_code["expiresAt"]:
            pair_code = None
        self._pair_code = pair_code

    def _write_state_locked(
        self,
        devices: list[dict[str, str]],
        pair_code: dict[str, Any] | None,
    ) -> None:
        atomic_write_json(
            self._state_path,
            {"version": 1, "devices": devices, "pairCode": pair_code},
        )

    # -- rate limiting -----------------------------------------------------

    def _prune_failures_locked(self) -> None:
        current = time.monotonic()
        for key in list(self._failures):
            fresh = [
                stamp
                for stamp in self._failures[key]
                if current - stamp < PAIR_FAILURE_WINDOW_SECONDS
            ]
            if fresh:
                self._failures[key] = fresh
            else:
                del self._failures[key]
        self._prune_global_failures_locked(current)
        if len(self._failures) > 4096:
            for key in list(self._failures)[:-4096]:
                del self._failures[key]

    def _prune_global_failures_locked(self, current: float) -> None:
        self._global_failures = [
            stamp
            for stamp in self._global_failures
            if current - stamp < PAIR_FAILURE_WINDOW_SECONDS
        ]

    @staticmethod
    def _retry_after(current: float, oldest: float) -> int:
        return max(1, int(PAIR_FAILURE_WINDOW_SECONDS - (current - oldest)) + 1)

    def _check_rate_limit_locked(self, key: str) -> None:
        current = time.monotonic()
        stamps = [
            stamp
            for stamp in self._failures.get(key, [])
            if current - stamp < PAIR_FAILURE_WINDOW_SECONDS
        ]
        if stamps:
            self._failures[key] = stamps
        else:
            self._failures.pop(key, None)
        self._prune_global_failures_locked(current)
        retry_after = 0
        if len(stamps) >= PAIR_FAILURE_LIMIT:
            retry_after = self._retry_after(current, stamps[0])
        if len(self._global_failures) >= PAIR_FAILURE_GLOBAL_LIMIT:
            retry_after = max(
                retry_after, self._retry_after(current, self._global_failures[0])
            )
        if retry_after:
            raise GatewayError(
                "rate_limited",
                "Too many pairing attempts; try again shortly.",
                detail={"retryAfterSec": retry_after},
                retryable=True,
                status=429,
            )

    def _record_failure_locked(self, key: str) -> None:
        stamp = time.monotonic()
        self._failures.setdefault(key, []).append(stamp)
        self._global_failures.append(stamp)
        self._prune_failures_locked()

    def _device_locked(self, device_id: str) -> dict[str, str]:
        for device in self._devices:
            if device["id"] == device_id:
                return device
        raise _unauthorized()

    def _touch_locked(self, device_id: str) -> None:
        """Persist ``lastSeenAt`` once the stored date is a minute old.

        The caller holds the process lock; the file lock protects the reload and
        write so a concurrent revocation cannot be overwritten by a stale
        snapshot. The age comes from the persisted date, so a restarted gateway
        advances a stale device on its first authenticated request.
        """
        if not _last_seen_due(self._device_locked(device_id)["lastSeenAt"]):
            return
        with self._file_lock():
            self._load_locked()
            if not _last_seen_due(self._device_locked(device_id)["lastSeenAt"]):
                return
            devices = [
                {**device, "lastSeenAt": now()}
                if device["id"] == device_id
                else device
                for device in self._devices
            ]
            self._write_state_locked(devices, self._pair_code)
            self._devices = devices

    # -- public API --------------------------------------------------------

    def issue_code(self, ttl_seconds: float = PAIR_CODE_TTL_SECONDS) -> str:
        """Issue an eight-digit, single-use pairing code and persist its digest."""
        try:
            ttl = float(ttl_seconds)
        except (TypeError, ValueError) as exc:
            raise ValueError("ttl_seconds must be a number") from exc
        if ttl < 0:
            raise ValueError("ttl_seconds must not be negative")

        code = f"{secrets.randbelow(100_000_000):08d}"
        record = {
            "hash": _digest(code),
            "createdAt": now(),
            "expiresAt": time.time() + ttl,
        }
        with self._lock, self._file_lock():
            self._load_locked()
            self._write_state_locked(self._devices, record)
            self._pair_code = record
        return code

    def pair(
        self, code: str, device_name: str, client: str = "-"
    ) -> dict[str, str]:
        """Exchange a valid pairing code for a device token.

        The code is consumed on success. Invalid or expired codes raise an
        ``unauthorized`` gateway error; too many recent failures raise
        ``rate_limited``.
        """
        candidate = code.strip() if isinstance(code, str) else ""
        name = _clean_device_name(device_name)
        key = client or "-"

        with self._lock:
            self._check_rate_limit_locked(key)
            with self._file_lock():
                self._load_locked()
                record = self._pair_code
                matched = False
                if (
                    record is not None
                    and len(candidate) <= 64
                    and time.time() < record["expiresAt"]
                ):
                    matched = hmac.compare_digest(
                        _digest(candidate), record["hash"]
                    )
                if not matched:
                    self._record_failure_locked(key)
                    raise GatewayError(
                        "unauthorized",
                        "Pairing code is invalid or expired.",
                        status=401,
                    )

                token = secrets.token_urlsafe(_TOKEN_BYTES)
                device_id = "dev_" + secrets.token_urlsafe(12)
                stamp = now()
                device = {
                    "id": device_id,
                    "name": name,
                    "tokenHash": _digest(token),
                    "createdAt": stamp,
                    "lastSeenAt": stamp,
                }
                devices = [*self._devices, device]
                self._write_state_locked(devices, None)
                self._devices = devices
                self._pair_code = None
            # Only this address's cooldown ends; failures from other addresses
            # stay in the global window.
            self._failures.pop(key, None)
        return {"token": token, "deviceId": device_id}

    def verify(self, token: str) -> str:
        """Return the device id for a valid bearer token, or raise 401.

        Purely in-memory: the device's ``lastSeenAt`` is left to :meth:`touch`.
        """
        if not isinstance(token, str) or not token or len(token) > 256:
            raise _unauthorized()
        digest = _digest(token)
        with self._lock:
            for device in self._devices:
                if hmac.compare_digest(digest, device["tokenHash"]):
                    return device["id"]
        raise _unauthorized()

    def touch_due(self, device_id: str) -> bool:
        """Return whether a known device's ``lastSeenAt`` needs refreshing."""
        with self._lock:
            for device in self._devices:
                if device["id"] == device_id:
                    return _last_seen_due(device["lastSeenAt"])
            return False

    def touch(self, device_id: str) -> None:
        """Persist ``lastSeenAt`` when it is due, under the file lock."""
        with self._lock:
            self._touch_locked(device_id)

    def authorize(self, token: str) -> str:
        """Return the device id for a valid bearer token, or raise 401."""
        device_id = self.verify(token)
        self.touch(device_id)
        return device_id

    def list_devices(
        self, current_device_id: str | None = None
    ) -> list[dict[str, Any]]:
        with self._lock:
            return [
                {
                    "id": device["id"],
                    "name": device["name"],
                    "createdAt": device["createdAt"],
                    "lastSeenAt": device["lastSeenAt"],
                    "current": device["id"] == current_device_id,
                }
                for device in self._devices
            ]

    def revoke(self, device_id: str) -> bool:
        if not isinstance(device_id, str) or not device_id:
            return False
        with self._lock, self._file_lock():
            self._load_locked()
            remaining = [
                device
                for device in self._devices
                if device["id"] != device_id
            ]
            if len(remaining) == len(self._devices):
                return False
            self._write_state_locked(remaining, self._pair_code)
            self._devices = remaining
            return True


# ---------------------------------------------------------------------------
# TLS identity


@dataclass(frozen=True)
class TLSIdentity:
    cert_path: Path
    key_path: Path
    fingerprint: str


def local_ipv4() -> str | None:
    """Best-effort LAN IPv4 address, without sending any traffic."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        # A UDP connect only selects a route; no packet is transmitted.
        sock.connect(("192.0.2.1", 9))
        address = sock.getsockname()[0]
    except OSError:
        return None
    finally:
        sock.close()
    if not address or address.startswith("127."):
        return None
    return address


def _dns_name(value: str) -> str | None:
    candidate = value.strip().rstrip(".").lower()
    if not candidate or candidate in {"*", "0.0.0.0", "::"}:
        return None
    try:
        encoded = candidate.encode("idna").decode("ascii")
    except UnicodeError:
        return None
    if not encoded or len(encoded) > 253:
        return None
    return encoded


def _subject_alt_names(host: str | None) -> x509.SubjectAlternativeName:
    from cryptography import x509

    dns_names = {"localhost"}
    ip_addresses = {
        ipaddress.ip_address("127.0.0.1"),
        ipaddress.ip_address("::1"),
    }
    for candidate in (
        host,
        socket.gethostname(),
        socket.getfqdn(),
        local_ipv4(),
    ):
        if not candidate:
            continue
        value = candidate.strip().strip("[]")
        if not value:
            continue
        try:
            ip_addresses.add(ipaddress.ip_address(value))
        except ValueError:
            name = _dns_name(value)
            if name:
                dns_names.add(name)

    entries: list[x509.GeneralName] = [
        x509.DNSName(name) for name in sorted(dns_names)
    ]
    entries.extend(
        x509.IPAddress(address)
        for address in sorted(ip_addresses, key=str)
    )
    return x509.SubjectAlternativeName(entries)


def _fingerprint(certificate: x509.Certificate) -> str:
    from cryptography.hazmat.primitives import serialization

    der = certificate.public_bytes(serialization.Encoding.DER)
    return hashlib.sha256(der).hexdigest()


def read_tls_identity(data_dir: Path | str) -> TLSIdentity | None:
    """Load an existing certificate/key pair, or return ``None``."""
    from cryptography import x509
    from cryptography.exceptions import UnsupportedAlgorithm
    from cryptography.hazmat.primitives import serialization

    directory = Path(data_dir).expanduser()
    cert_path = directory / _TLS_DIR / _CERT_FILE
    key_path = directory / _TLS_DIR / _KEY_FILE
    try:
        certificate = x509.load_pem_x509_certificate(cert_path.read_bytes())
        private_key = serialization.load_pem_private_key(
            key_path.read_bytes(), password=None
        )
    except (OSError, ValueError, TypeError, UnsupportedAlgorithm):
        return None
    try:
        if (
            private_key.public_key().public_numbers()
            != certificate.public_key().public_numbers()
        ):
            return None
    except AttributeError:
        return None
    for path in (key_path, cert_path):
        try:
            os.chmod(path, 0o600)
        except OSError:
            pass
    return TLSIdentity(
        cert_path=cert_path,
        key_path=key_path,
        fingerprint=_fingerprint(certificate),
    )


def ensure_tls(data_dir: Path | str, *, host: str | None = None) -> TLSIdentity:
    """Create a self-signed certificate once, or return the existing identity.

    The key and certificate are written with mode ``0600``. The returned
    fingerprint is the lowercase SHA-256 hex digest of the leaf certificate's
    DER encoding.
    """
    directory = Path(data_dir).expanduser()
    existing = read_tls_identity(directory)
    if existing is not None:
        return existing

    tls_dir = directory / _TLS_DIR
    _ensure_private_dir(tls_dir)

    # Serialize generation so concurrent starts cannot pair one key with
    # another certificate.
    with _lock_file(tls_dir / ".lock"):
        existing = read_tls_identity(directory)
        if existing is not None:
            return existing
        return _generate_tls(tls_dir, host)


def _generate_tls(tls_dir: Path, host: str | None) -> TLSIdentity:
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import rsa
    from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID

    private_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    subject = x509.Name(
        [x509.NameAttribute(NameOID.COMMON_NAME, "OPD Studio gateway")]
    )
    issued_at = datetime.now(UTC)
    certificate = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(subject)
        .public_key(private_key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(issued_at - timedelta(days=1))
        .not_valid_after(issued_at + timedelta(days=3650))
        .add_extension(
            x509.BasicConstraints(ca=False, path_length=None), critical=True
        )
        .add_extension(
            x509.KeyUsage(
                True,
                False,
                True,
                False,
                False,
                False,
                False,
                None,
                None,
            ),
            critical=True,
        )
        .add_extension(
            x509.ExtendedKeyUsage([ExtendedKeyUsageOID.SERVER_AUTH]),
            critical=False,
        )
        .add_extension(_subject_alt_names(host), critical=False)
        .sign(private_key, hashes.SHA256())
    )

    cert_path = tls_dir / _CERT_FILE
    key_path = tls_dir / _KEY_FILE
    _atomic_write_bytes(
        key_path,
        private_key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption(),
        ),
        0o600,
    )
    _atomic_write_bytes(
        cert_path,
        certificate.public_bytes(serialization.Encoding.PEM),
        0o600,
    )
    return TLSIdentity(
        cert_path=cert_path,
        key_path=key_path,
        fingerprint=_fingerprint(certificate),
    )


# ---------------------------------------------------------------------------
# Routes

#: Every route that hands out or reports a device credential answers with these, so no
#: cache keeps the token and no browser reinterprets the JSON body.
_CREDENTIAL_HEADERS = {
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
}


def _credential_response(
    payload: dict[str, Any], *, status_code: int = 200
) -> JSONResponse:
    return JSONResponse(payload, status_code=status_code, headers=_CREDENTIAL_HEADERS)


def _client_key(request: Request) -> str:
    client = request.client
    if client is not None and client.host:
        return client.host
    return "-"


async def pair_device(request: Request) -> JSONResponse:
    payload = await json_body(request)
    code = require_str(payload, "code")
    device_name = require_str(payload, "deviceName")
    pin_sha256 = payload.get("pinSha256")
    if pin_sha256 is not None and (
        not isinstance(pin_sha256, str)
        or not _valid_digest(pin_sha256.lower())
    ):
        raise GatewayError(
            "invalid_request",
            "pinSha256 must be a 64-character hex string.",
            status=400,
        )
    result = await run_in_threadpool(
        request.app.state.auth.pair, code, device_name, _client_key(request)
    )
    body = {
        "token": result["token"],
        "deviceId": result["deviceId"],
        "gateway": {"name": NAME, "version": VERSION},
    }
    if pin_sha256 is not None:
        body["pinSha256"] = pin_sha256
    return _credential_response(body)


async def list_devices(request: Request) -> JSONResponse:
    limit, cursor = page(request)
    start = 0
    if cursor:
        try:
            start = int(cursor)
        except ValueError as exc:
            raise GatewayError(
                "invalid_request", "Invalid pagination cursor.", status=400
            ) from exc
        if start < 0:
            raise GatewayError(
                "invalid_request", "Invalid pagination cursor.", status=400
            )
    current_device_id = getattr(request.state, "device_id", None)
    items = request.app.state.auth.list_devices(current_device_id)
    window = items[start : start + limit]
    next_cursor = (
        str(start + limit) if start + limit < len(items) else None
    )
    return _credential_response({"items": window, "nextCursor": next_cursor})


async def revoke_device(request: Request) -> JSONResponse:
    device_id = request.path_params["device_id"]
    revoked = await run_in_threadpool(request.app.state.auth.revoke, device_id)
    if not revoked:
        raise GatewayError("not_found", "Paired device not found.", status=404)
    return _credential_response({"deviceId": device_id, "revoked": True})


routes = [
    Route("/v1/pair", pair_device, methods=["POST"]),
    Route("/v1/devices", list_devices, methods=["GET"]),
    Route("/v1/devices/{device_id}", revoke_device, methods=["DELETE"]),
]
