"""Allowlisted proxy for the local Open Design daemon.

The proxy exposes exactly the routes in the Open Design integration contract and
composes the daemon calls that the pinned daemon does not answer directly: status,
project file previews, preview capabilities, exports, clips, critiques, imports and
asset pushes. It never forwards an arbitrary path, never forwards caller headers
upstream and only re-emits an allowlisted set of response headers.

Preview capabilities are minted in memory by :class:`PreviewScopes`: one
unguessable token bound to one project for a short window. A sandboxed iframe
sends no header, so the capability itself authorizes reads of that project's
files; everything served through it is sandboxed and uncached.
"""

from __future__ import annotations

import asyncio
import ipaddress
import json
import logging
import math
import os
import re
import secrets
import tempfile
import threading
import time
import urllib.parse
import uuid
from collections import OrderedDict
from collections.abc import AsyncIterator, Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from typing import Any
from weakref import WeakKeyDictionary

import httpx
from python_multipart.exceptions import MultipartParseError
from python_multipart.multipart import MultipartParser, parse_options_header
from starlette.concurrency import run_in_threadpool
from starlette.requests import Request
from starlette.responses import JSONResponse, Response, StreamingResponse
from starlette.routing import Route

from .assets import Assets
from .errors import GatewayError, json_body, require_str
from .jobs import Job
from .od_catalog import catalog_summary
from .od_clip import (
    _Clip,
    _clip_project_name,
    _next_file_name,
    _optional_html,
    _optional_http_url,
    _parse_clip,
    _reference_comment,
    _reference_page,
    _require_id,
)
from .od_common import (
    _CONTROL,
    _DESIGN_SYSTEM_ID_ACTIONS,
    _ID_PATTERN,
    _bad_request,
    _is_project_relative_path,
    _memory_id,
    _not_found,
    _project_relative_path,
    _quote_path,
    _quote_segment,
    _response_too_large,
    _safe_id,
    _upstream_invalid,
    _version_id,
)
from .od_scrub import (
    _MESSAGE_CONTENT_KEYS,
    _basic_credential,
    _host_url_pattern,
    _sanitize_message,
    _scrub,
    _scrub_od_payload,
    _scrub_value,
    _token_secrets,
)
from .od_validate import (
    _FILE_VERSION_SOURCES,
    _RESPONSE_PROJECTORS,
    _SESSION_MODES,
    _TEMPLATE_LIST_KEYS,
    _check_plugin_source,
    _template_list,
    _unknown_fields_error,
    _validate_app_config_update,
    _validate_archive_batch,
    _validate_automation_rejection,
    _validate_create_conversation,
    _validate_file_version_restore,
    _validate_memory_update,
    _validate_project_file_create,
    _validate_project_file_rename,
    _validate_project_folder_create,
    _validate_project_folder_delete,
    _validate_project_update,
    _validate_run_feedback,
    _validate_steer_run,
    _validate_update_conversation,
    _validate_update_tabs,
)

__all__ = ["OpenDesign", "PreviewScopes", "routes"]

logger = logging.getLogger("opdgw.od")


DEFAULT_DAEMON_URL = "http://127.0.0.1:7456"

#: Unauthenticated route prefix for scope-addressed preview files.
PREVIEW_PATH_PREFIX = "/v1/od/preview/"

#: 32 random bytes as base64url: 43 characters, safe in a URL path segment.
_SCOPE_PATTERN = re.compile(r"^[A-Za-z0-9_-]{43}$")


#: Claude Design ZIP uploads.
_MAX_ZIP_BYTES = 100 * 1024 * 1024
#: A daemon JSON response; lists stay well below this.
_MAX_JSON_BYTES = 16 * 1024 * 1024
_MAX_SSE_BYTES = 1024 * 1024
#: JSON bodies above this are decoded, scrubbed and re-encoded on a worker thread, so one
#: large catalog or conversation never stalls the event streams sharing the loop.
_INLINE_JSON_BYTES = 64 * 1024
#: SSE line terminators: LF, CR and CRLF.
_SSE_LINE = re.compile(rb"\r\n?|\n")
#: A daemon error body only needs its first sentence.
_MAX_ERROR_BYTES = 64 * 1024
#: Exports become assets; keep one runaway render from filling the disk.
_MAX_EXPORT_BYTES = 2 * 1024 * 1024 * 1024
#: Raw project-file reads are streamed with a hard byte cap.
_MAX_PROJECT_FILE_BYTES = 256 * 1024 * 1024
#: Multipart project file write (mirrors the daemon's 20 MiB upload).
_MAX_SINGLE_FILE_BYTES = 20 * 1024 * 1024
#: Batch project upload: 12 files of up to 200 MiB each, 512 MiB total.
_MAX_PROJECT_UPLOAD_FILE_BYTES = 200 * 1024 * 1024
_MAX_PROJECT_UPLOAD_TOTAL_BYTES = 512 * 1024 * 1024
#: Figma .fig import (binary archive) cap.
_MAX_FIGMA_BYTES = 64 * 1024 * 1024
#: Spooled multipart parsing batch: parsing and file writes run off the event loop.
_MULTIPART_BATCH_BYTES = 1024 * 1024
_MULTIPART_MAX_PARTS = 32
#: Transcript reads: NDJSON is streamed with per-record/total caps; JSON is buffered
#: only up to the JSON response cap.
_MAX_MESSAGE_RECORD_BYTES = 2 * 1024 * 1024
_MAX_MESSAGES_STREAM_BYTES = 64 * 1024 * 1024
_MAX_MESSAGES_JSON_BYTES = 16 * 1024 * 1024
#: One saved conversation message body (the app-level JSON cap is 1 MiB).
_MAX_MESSAGE_CONTENT_BYTES = 1024 * 1024
_MAX_MESSAGE_EVENTS = 5000

_SCOPE_TTL_SECONDS = 30 * 60
_SCOPE_LIMIT = 256

_CALL_TIMEOUT = 30.0
_STATUS_TIMEOUT = httpx.Timeout(3.0, connect=2.0)
_STREAM_TIMEOUT = httpx.Timeout(connect=10.0, read=None, write=30.0, pool=10.0)
_SSE_TIMEOUT = httpx.Timeout(connect=10.0, read=None, write=30.0, pool=10.0)
_EXPORT_TIMEOUT = httpx.Timeout(connect=10.0, read=120.0, write=30.0, pool=10.0)
_UPLOAD_TIMEOUT = httpx.Timeout(connect=10.0, read=120.0, write=120.0, pool=10.0)

_UNSET = object()


_SECURITY_HEADERS = {
    "cache-control": "no-store",
    "x-content-type-options": "nosniff",
}

#: Sandboxed design markup. ``connect-src`` names only HTTP(S): a WebView hands those requests
#: to the app, which runs the gateway's own origin through its pinned client and leaves other
#: origins to the WebView; a WebSocket handshake reaches neither layer, so it must not leave the
#: sandbox at all.
_SANDBOX_CSP = "sandbox allow-scripts; connect-src http: https:"

_PREVIEW_SECURITY_HEADERS = {
    "cache-control": "no-store",
    "x-content-type-options": "nosniff",
    "referrer-policy": "no-referrer",
    "content-security-policy": _SANDBOX_CSP,
}

_JSON_CONTENT_TYPES = {
    "application/json",
    "text/json",
    "text/plain",
}

#: The Claude Design import takes raw ZIP bytes in exactly these representations.
_ZIP_CONTENT_TYPES = {
    "application/zip",
    "application/octet-stream",
}

#: Extensions an iframe/img tag can consume directly from the daemon's raw route.
_PREVIEW_RAW_EXTENSIONS = {
    "aac",
    "avif",
    "bmp",
    "flac",
    "gif",
    "htm",
    "html",
    "ico",
    "jpeg",
    "jpg",
    "m4a",
    "m4v",
    "mov",
    "mp3",
    "mp4",
    "oga",
    "ogg",
    "ogv",
    "opus",
    "png",
    "svg",
    "tif",
    "tiff",
    "wav",
    "webm",
    "webp",
    "xhtml",
}

_EXPORT_FORMATS = ("html", "pdf", "pptx", "mp4", "zip", "image")

#: Formats the daemon's screenshot exporter produces; a headless daemon cannot answer them.
_DESKTOP_EXPORT_FORMATS = frozenset({"pdf", "pptx", "image"})

#: A daemon without the desktop runtime answers desktop-only exports with this phrase.
_DESKTOP_RUNTIME_HINT = "desktop runtime"

_EXPORT_MIME = {
    "html": "text/html; charset=utf-8",
    "pdf": "application/pdf",
    "pptx": "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "mp4": "video/mp4",
    "zip": "application/zip",
}

_EXPORT_EXTENSION = {
    "html": "html",
    "pdf": "pdf",
    "pptx": "pptx",
    "mp4": "mp4",
    "zip": "zip",
}

_IMAGE_EXTENSIONS = {
    "image/png": "png",
    "image/jpeg": "jpg",
    "image/webp": "webp",
    "image/gif": "gif",
    "image/svg+xml": "svg",
    "image/avif": "avif",
}


# ── Upstream errors ─────────────────────────────────────────────────────────


def _daemon_error_body(payload: bytes) -> tuple[str | None, str | None]:
    """Return ``(namedCode, message)`` from a daemon error body, best effort."""
    text = payload.decode("utf-8", "replace").strip()
    if not text:
        return None, None
    try:
        parsed = json.loads(text)
    except (ValueError, UnicodeError):
        return None, text
    if not isinstance(parsed, dict):
        return None, text
    error = parsed.get("error")
    if isinstance(error, str):
        return None, error
    if isinstance(error, dict):
        message = error.get("message")
        code = error.get("code")
        return (
            code.upper() if isinstance(code, str) else None,
            message if isinstance(message, str) else None,
        )
    return None, text


def _map_upstream_error(
    status: int,
    named: str | None,
    message: str | None,
    token: str | None,
    host: str | None = None,
) -> GatewayError:
    """Translate one daemon failure into the gateway error envelope vocabulary."""
    text = _sanitize_message(
        message or f"Open Design daemon answered {status}", token, host
    )
    conflict_detail = {"daemonCode": named} if status == 409 and named else None

    if named in {"UNAUTHORIZED", "FORBIDDEN"} or status in {401, 403}:
        return GatewayError("auth_failed", text, retryable=False, status=502)
    if named == "NOT_FOUND" or status == 404:
        return GatewayError("not_found", text, retryable=False, status=404)
    if named == "BAD_REQUEST":
        return GatewayError("invalid_request", text, retryable=False, status=400)
    if status == 413:
        return GatewayError("payload_too_large", text, retryable=False, status=413)
    if status == 429:
        return GatewayError("rate_limited", text, retryable=True, status=429)
    if status == 402:
        return GatewayError("quota_exceeded", text, retryable=False, status=402)
    if status == 409:
        return GatewayError(
            "conflict", text, detail=conflict_detail, retryable=False, status=409
        )
    if named in {"TIMEOUT", "UNREACHABLE"} or status in {408, 504}:
        return GatewayError("upstream_unreachable", text, retryable=True, status=502)
    if status >= 400 and status < 500:
        return GatewayError("invalid_request", text, retryable=False, status=400)
    return GatewayError("upstream_error", text, retryable=True, status=502)


def _transport_error(timeout: bool) -> GatewayError:
    if timeout:
        return GatewayError(
            "upstream_unreachable",
            "Open Design daemon did not answer in time",
            retryable=True,
            status=502,
        )
    return GatewayError(
        "upstream_unreachable",
        "Open Design daemon is not reachable",
        retryable=True,
        status=502,
    )


# ── Small request/response helpers ──────────────────────────────────────────


def _desktop_export_unavailable(format_name: str, renderer: str) -> GatewayError:
    """The requested export needs the daemon's desktop renderer, which is not there."""
    return GatewayError(
        "not_configured",
        f"Open Design {format_name} export is only available with the desktop renderer",
        detail={"format": format_name, "renderer": renderer},
        retryable=False,
    )


def _daemon_requires_desktop(exc: GatewayError) -> bool:
    """The daemon answered a desktop-only export with its desktop-runtime refusal."""
    return _DESKTOP_RUNTIME_HINT in exc.message.lower()


async def _renderer(od: OpenDesign) -> str:
    renderer = (await od.status()).get("renderer")
    return renderer if isinstance(renderer, str) and renderer else "none"


def _decode_json_body(data: bytes) -> Any:
    try:
        return json.loads(data.decode("utf-8"))
    except (ValueError, UnicodeError):
        raise _upstream_invalid("Open Design daemon returned invalid JSON") from None


def _json_bytes(payload: Any) -> bytes:
    return json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def _has_body(request: Request) -> bool:
    declared = request.headers.get("content-length")
    if declared is not None:
        try:
            return int(declared) > 0
        except ValueError:
            return True
    return bool(request.headers.get("transfer-encoding"))


def _declared_length(request: Request) -> int | None:
    value = request.headers.get("content-length")
    if value is None:
        return None
    try:
        length = int(value)
    except ValueError:
        return None
    return length if length >= 0 else None


def _is_markup(content_type: str | None) -> bool:
    essence = (content_type or "").split(";", 1)[0].strip().lower()
    return essence.startswith(
        (
            "text/html",
            "application/xhtml+xml",
            "image/svg+xml",
            "application/xml",
            "text/xml",
        )
    )


def _response_headers(
    source: httpx.Headers, *, sandbox: bool = False
) -> dict[str, str]:
    """Re-emit only representation headers plus the proxy's own security headers."""
    headers: dict[str, str] = {}
    content_type = source.get("content-type")
    if content_type:
        headers["content-type"] = content_type
    disposition = source.get("content-disposition")
    if disposition:
        headers["content-disposition"] = disposition
    headers.update(_SECURITY_HEADERS)
    if sandbox or _is_markup(content_type):
        headers["content-security-policy"] = _SANDBOX_CSP
    return headers


async def _render_json(
    od: OpenDesign,
    status_code: int,
    upstream_headers: httpx.Headers,
    data: bytes,
    *,
    transform: Callable[[Any], Any] | None = None,
) -> Response:
    """Answer with a daemon JSON body after ``transform``, which defaults to a plain scrub."""

    def render() -> bytes:
        payload = _decode_json_body(data)
        if transform is None:
            payload = _scrub(payload, od.daemon_url, od._secrets)
        else:
            payload = transform(payload)
        return _json_bytes(payload)

    headers = _response_headers(upstream_headers)
    if data:
        headers.setdefault("content-type", "application/json; charset=utf-8")
        data = await run_in_threadpool(render) if len(data) > _INLINE_JSON_BYTES else render()
    return Response(data, status_code=status_code, headers=headers)


def _json_response(
    payload: Any, *, status_code: int = 200, od: OpenDesign | None = None
) -> JSONResponse:
    if od is not None:
        payload = _scrub(payload, od.daemon_url, od._secrets)
    return JSONResponse(payload, status_code=status_code, headers=_SECURITY_HEADERS)


def _bare_not_found() -> Response:
    """A 404 that confirms nothing: unknown, expired and unsafe scopes look alike."""
    return Response(
        b"Not Found",
        status_code=404,
        headers={
            "content-type": "text/plain; charset=utf-8",
            "cache-control": "no-store",
            "x-content-type-options": "nosniff",
        },
    )


async def _request_json(request: Request, *, required: bool = False) -> dict[str, Any]:
    if not required and not _has_body(request):
        return {}
    data = await json_body(request)
    if data is None:
        return {}
    if not isinstance(data, dict):
        raise _bad_request("Request body must be a JSON object")
    return data


def _file_name(request: Request) -> str:
    return _project_relative_path(request.path_params.get("name"))


def _project_id(request: Request) -> str:
    return _safe_id(request.path_params.get("id"))


def _content_length(headers: httpx.Headers) -> int | None:
    value = headers.get("content-length")
    if value is None:
        return None
    try:
        length = int(value)
    except ValueError:
        return None
    return length if length >= 0 else None


def _iso_utc(epoch_seconds: float) -> str:
    return (
        datetime.fromtimestamp(epoch_seconds, tz=UTC).isoformat().replace("+00:00", "Z")
    )


def _read_version(payload: Any) -> str | None:
    if not isinstance(payload, dict):
        return None
    direct = payload.get("version")
    if isinstance(direct, str) and direct:
        return direct
    if isinstance(direct, dict):
        nested = direct.get("version")
        if isinstance(nested, str) and nested:
            return nested
    return None


def _read_packaged(payload: Any) -> bool | None:
    """Read the daemon's ``packaged`` runtime fact from its ``/api/version`` payload."""
    if not isinstance(payload, dict):
        return None
    version = payload.get("version")
    if not isinstance(version, dict):
        return None
    packaged = version.get("packaged")
    return packaged if isinstance(packaged, bool) else None


def _filename_from_disposition(value: str) -> str:
    match = re.search(r"filename\*\s*=\s*UTF-8''([^;]+)", value, flags=re.IGNORECASE)
    candidate: str | None = None
    if match:
        try:
            candidate = urllib.parse.unquote(
                match.group(1), encoding="utf-8", errors="strict"
            )
        except (UnicodeError, ValueError):
            candidate = None
    if candidate is None:
        match = re.search(r'filename\s*=\s*"([^"]*)"', value, flags=re.IGNORECASE)
        if match:
            candidate = match.group(1)
        else:
            match = re.search(r"filename\s*=\s*([^;]+)", value, flags=re.IGNORECASE)
            candidate = match.group(1).strip() if match else None
    if candidate is None:
        return ""
    cleaned = candidate.replace("\\", "/").rsplit("/", 1)[-1]
    cleaned = _CONTROL.sub("", cleaned).strip()
    if not cleaned or cleaned in {".", ".."}:
        return ""
    return cleaned[:200]


def _export_mime(format_name: str, content_type: str | None) -> str:
    essence = (content_type or "").split(";", 1)[0].strip().lower()
    if essence and essence != "application/octet-stream":
        return essence
    return _EXPORT_MIME.get(format_name, "application/octet-stream")


def _export_extension(format_name: str, mime: str) -> str:
    if format_name == "image":
        return _IMAGE_EXTENSIONS.get(mime, "png")
    return _EXPORT_EXTENSION.get(format_name, "bin")


def _export_name(
    headers: httpx.Headers,
    project_id: str,
    format_name: str,
    mime: str,
) -> str:
    disposition = headers.get("content-disposition")
    if disposition:
        name = _filename_from_disposition(disposition)
        if name:
            return name
    stem = re.sub(r"[^A-Za-z0-9._-]+", "-", project_id).strip(".-") or "open-design"
    return f"{stem[:80]}.{_export_extension(format_name, mime)}"


# ── Preview capabilities ────────────────────────────────────────────────────


@dataclass
class _Scope:
    project_id: str
    expires_at: float


class PreviewScopes:
    """Short-lived, project-bound preview capabilities held in memory."""

    def __init__(
        self,
        *,
        ttl: float = _SCOPE_TTL_SECONDS,
        limit: int = _SCOPE_LIMIT,
        clock: Callable[[], float] | None = None,
    ) -> None:
        self._ttl = ttl
        self._limit = limit
        self._clock = clock or time.time
        self._entries: OrderedDict[str, _Scope] = OrderedDict()

    def mint(self, project_id: str) -> tuple[str, float]:
        scope = secrets.token_urlsafe(32)
        expires_at = self._clock() + self._ttl
        self._entries[scope] = _Scope(project_id, expires_at)
        self._entries.move_to_end(scope)
        while len(self._entries) > self._limit:
            self._entries.popitem(last=False)
        return scope, expires_at

    def resolve(self, scope: str) -> str | None:
        if not isinstance(scope, str) or not _SCOPE_PATTERN.fullmatch(scope):
            return None
        entry = self._entries.get(scope)
        if entry is None:
            return None
        if entry.expires_at <= self._clock():
            self._entries.pop(scope, None)
            return None
        self._entries.move_to_end(scope)
        return entry.project_id


# ── Daemon client ───────────────────────────────────────────────────────────


class UpstreamStream:
    """One open daemon response on a shared per-event-loop client."""

    __slots__ = ("_response", "headers", "status_code")

    def __init__(self, response: httpx.Response) -> None:
        self._response = response
        self.headers = response.headers
        self.status_code = response.status_code

    async def iter_bytes(self) -> AsyncIterator[bytes]:
        async for chunk in self._response.aiter_bytes():
            yield chunk

    async def read(self, limit: int) -> bytes:
        return await _read_bounded(self._response, limit)

    async def aclose(self) -> None:
        await self._response.aclose()


async def _read_bounded(response: httpx.Response, limit: int) -> bytes:
    declared = _content_length(response.headers)
    if declared is not None and declared > limit:
        raise _upstream_invalid("Open Design response is too large")
    chunks: list[bytes] = []
    total = 0
    async for chunk in response.aiter_bytes():
        total += len(chunk)
        if total > limit:
            raise _upstream_invalid("Open Design response is too large")
        chunks.append(chunk)
    return b"".join(chunks)


def _read_bounded_sync(response: httpx.Response, limit: int) -> bytes:
    declared = _content_length(response.headers)
    if declared is not None and declared > limit:
        raise _upstream_invalid("Open Design response is too large")
    chunks: list[bytes] = []
    total = 0
    for chunk in response.iter_bytes():
        total += len(chunk)
        if total > limit:
            raise _upstream_invalid("Open Design response is too large")
        chunks.append(chunk)
    return b"".join(chunks)


async def _read_capped(response: httpx.Response, limit: int) -> bytes:
    """Read at most ``limit`` bytes from an error body, never raising for size."""
    chunks: list[bytes] = []
    total = 0
    try:
        async for chunk in response.aiter_bytes():
            remaining = limit - total
            if remaining <= 0:
                break
            chunks.append(chunk[:remaining])
            total += len(chunks[-1])
    except (httpx.HTTPError, ValueError):
        pass
    return b"".join(chunks)


def _is_loopback_host(host: str | None) -> bool:
    """True for ``localhost`` and loopback IP literals; DNS names are never resolved."""
    if not host:
        return False
    if host == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


#: One shared synchronous client for multipart uploads (worker threads may share it).
_SYNC_CLIENT_LOCK = threading.Lock()
_SYNC_CLIENT: httpx.Client | None = None


def _upload_client() -> httpx.Client:
    global _SYNC_CLIENT
    client = _SYNC_CLIENT
    if client is None:
        with _SYNC_CLIENT_LOCK:
            client = _SYNC_CLIENT
            if client is None:
                client = httpx.Client(
                    timeout=None,
                    follow_redirects=False,
                    trust_env=False,
                    limits=httpx.Limits(
                        max_connections=32, max_keepalive_connections=16
                    ),
                )
                _SYNC_CLIENT = client
    return client


def _normalize_daemon_url(raw: str) -> tuple[str, str | None]:
    """Return ``(baseUrl, error)``; the base URL never carries credentials or a query."""
    value = (raw or "").strip()
    if not value:
        return DEFAULT_DAEMON_URL, None
    if _CONTROL.search(value) or re.search(r"\s", value):
        return _display_daemon_url(value), "Open Design daemon URL is not valid"
    try:
        parsed = urllib.parse.urlsplit(value)
    except ValueError:
        return _display_daemon_url(value), "Open Design daemon URL is not valid"
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        return _display_daemon_url(
            value
        ), "Open Design daemon URL must be an http(s) URL"
    if (
        parsed.username is not None
        or parsed.password is not None
        or parsed.query
        or parsed.fragment
    ):
        return _display_daemon_url(
            value
        ), "Open Design daemon URL must not carry credentials, a query or a fragment"
    # The daemon token travels in every proxied request header, so plain http is only
    # accepted where it cannot leave the host.
    if parsed.scheme == "http" and not _is_loopback_host(parsed.hostname):
        return _display_daemon_url(value), (
            "Open Design daemon URL must use https for a non-loopback host; "
            "plain http is only accepted for localhost or a loopback IP"
        )
    base = f"{parsed.scheme}://{parsed.netloc}{parsed.path.rstrip('/')}"
    return base, None


def _display_daemon_url(raw: str) -> str:
    value = (raw or "").strip()
    try:
        parsed = urllib.parse.urlsplit(value)
        if parsed.scheme in {"http", "https"} and parsed.netloc:
            host = parsed.netloc.rsplit("@", 1)[-1]
            return f"{parsed.scheme}://{host}{parsed.path.rstrip('/')}"[:300]
    except ValueError:
        pass
    without_fragment = re.split(r"[?#]", value, maxsplit=1)[0]
    without_credentials = re.sub(
        r"^([A-Za-z][A-Za-z0-9+.-]*://)[^/]*@", r"\1", without_fragment
    )
    return (without_credentials or "invalid Open Design daemon URL")[:300]


def _validate_daemon_path(path: str) -> None:
    """Defense in depth: every outbound path stays on the daemon's ``/api/`` surface."""
    invalid = _upstream_invalid("Open Design daemon path is not valid")
    if (
        not path.startswith("/api/")
        or "\\" in path
        or "#" in path
        or _CONTROL.search(path)
    ):
        raise invalid
    pathname = path.split("?", 1)[0]
    if "//" in pathname:
        raise invalid
    for segment in pathname.split("/")[1:]:
        decoded = urllib.parse.unquote(segment)
        if (
            not decoded
            or decoded in {".", ".."}
            or "\\" in decoded
            or _CONTROL.search(decoded)
            or any(piece in {"", ".", ".."} for piece in decoded.split("/"))
        ):
            raise invalid


class OpenDesign:
    """Async client for one Open Design daemon.

    One instance per application; it owns no event-loop-bound resources, so its
    job workers may call :meth:`call`, :meth:`upload` or :meth:`open` from their
    own threads.
    """

    def __init__(
        self,
        url: str | None = None,
        token: str | None = None,
        *,
        preview_scopes: PreviewScopes | None = None,
    ) -> None:
        raw_url = (
            url
            if url is not None
            else (os.environ.get("OD_DAEMON_URL") or DEFAULT_DAEMON_URL)
        )
        self.daemon_url, self._config_error = _normalize_daemon_url(raw_url)
        if token is None:
            token = os.environ.get("OD_API_TOKEN")
        candidate = token.strip() if isinstance(token, str) else ""
        if candidate and (not candidate.isascii() or re.search(r"\s", candidate)):
            self._token = None
            self._config_error = self._config_error or "Open Design token is invalid"
        else:
            self._token = candidate or None
        self._secrets = _token_secrets(self._token)
        self.preview_scopes = preview_scopes or PreviewScopes()
        self._clients: WeakKeyDictionary[asyncio.AbstractEventLoop, httpx.AsyncClient] = (
            WeakKeyDictionary()
        )
        self._clients_lock = threading.Lock()

    @property
    def has_token(self) -> bool:
        return self._token is not None

    def _ensure_configured(self) -> None:
        if self._config_error is not None:
            raise GatewayError(
                "not_configured",
                self._config_error,
                retryable=False,
                status=503,
            )

    def _client(self) -> httpx.AsyncClient:
        """Return the shared client for the running event loop.

        Job workers run their own ``asyncio.run`` loops, so clients are keyed by
        loop and never shared across loops. Timeouts stay per request.
        """
        loop = asyncio.get_running_loop()
        with self._clients_lock:
            client = self._clients.get(loop)
            if client is None:
                client = httpx.AsyncClient(
                    timeout=None,
                    follow_redirects=False,
                    trust_env=False,
                    limits=httpx.Limits(
                        max_connections=64, max_keepalive_connections=20
                    ),
                )
                self._clients[loop] = client
            return client

    async def aclose(self) -> None:
        """Close the shared client bound to the running event loop, if any."""
        try:
            loop = asyncio.get_running_loop()
        except RuntimeError:
            return
        with self._clients_lock:
            client = self._clients.pop(loop, None)
        if client is not None:
            await client.aclose()

    def _headers(
        self,
        *,
        accept: str | None,
        content_type: str | None = None,
        last_event_id: str | None = None,
    ) -> dict[str, str]:
        headers: dict[str, str] = {}
        if accept:
            headers["accept"] = accept
        if content_type:
            headers["content-type"] = content_type
        if last_event_id:
            headers["last-event-id"] = last_event_id
        if self._token is not None:
            headers["authorization"] = f"Bearer {self._token}"
        return headers

    def _upstream_error(self, status: int, body: bytes) -> GatewayError:
        named, message = _daemon_error_body(body)
        return _map_upstream_error(status, named, message, self._token, self.daemon_url)

    async def open(
        self,
        method: str,
        path: str,
        *,
        query: list[tuple[str, str]] | None = None,
        body: Any = _UNSET,
        accept: str | None = None,
        last_event_id: str | None = None,
        timeout: httpx.Timeout | float | None = None,
    ) -> UpstreamStream:
        """Send one allowlisted daemon request and return its open response."""
        self._ensure_configured()
        _validate_daemon_path(path)
        method = method.upper()
        headers = self._headers(accept=accept, last_event_id=last_event_id)
        # Only this route reserves Bearer for run-scoped tool grants. Never
        # forward the phone's credentials or retry a rejected call anonymously.
        if self._token and re.fullmatch(r"/api/media/tasks/[^/]+/wait", path):
            headers["authorization"] = f"Basic {_basic_credential(self._token)}"
        content: bytes | None = None
        if body is not _UNSET and body is not None:
            try:
                content = json.dumps(
                    body, ensure_ascii=False, separators=(",", ":")
                ).encode("utf-8")
            except (TypeError, ValueError, UnicodeError):
                raise _bad_request("Request body is not JSON-serializable") from None
            headers["content-type"] = "application/json"

        client = self._client()
        request = client.build_request(
            method,
            self.daemon_url + path,
            params=query,
            headers=headers,
            content=content,
            timeout=timeout if timeout is not None else _STREAM_TIMEOUT,
        )
        try:
            response = await client.send(request, stream=True)
        except httpx.TimeoutException:
            raise _transport_error(True) from None
        except httpx.HTTPError:
            raise _transport_error(False) from None
        if not 200 <= response.status_code < 300:
            try:
                error_body = await _read_capped(response, _MAX_ERROR_BYTES)
            finally:
                await response.aclose()
            raise self._upstream_error(response.status_code, error_body)
        return UpstreamStream(response)

    async def wait_media(self, task_id: str, since: int, timeout_ms: int | float) -> dict:
        snapshot = await _json_call(
            self, "POST", f"/api/media/tasks/{_quote_segment(task_id)}/wait",
            {"since": since, "timeoutMs": timeout_ms},
        )
        cursor = snapshot.get("nextSince")
        progress = snapshot.get("progress")
        if (
            snapshot.get("taskId") != task_id
            or snapshot.get("status") not in ("queued", "running", "done", "failed", "interrupted")
            or type(cursor) is not int or not 0 <= cursor <= 2**53 - 1
            or not isinstance(progress, list) or not all(isinstance(line, str) for line in progress)
        ):
            raise _upstream_invalid("Open Design returned an invalid media task snapshot")
        self._scrub_media_task(snapshot)
        return _scrub(snapshot, self.daemon_url, self._secrets)

    def _scrub_media_task(self, task: dict) -> None:
        file = task.get("file")
        if file is not None:
            if not isinstance(file, dict) or not _media_path(file.get("name")):
                raise _upstream_invalid("Open Design returned an invalid media file")
            # Provider diagnostics may include a full command or a signed URL.
            file.pop("providerError", None)
            file.pop("providerNote", None)
            if isinstance(file.get("warnings"), list):
                file["warnings"] = [
                    _sanitize_message(line, self._token, self.daemon_url)
                    for line in file["warnings"] if isinstance(line, str)
                ]
        if isinstance(task.get("progress"), list):
            task["progress"] = [
                _sanitize_message(line, self._token, self.daemon_url)
                for line in task["progress"] if isinstance(line, str) and line.strip()
            ]
        error = task.get("error")
        if isinstance(error, dict) and isinstance(error.get("message"), str):
            message = error["message"]
            # Vela's process errors echo the entire command (including the prompt)
            # first. Show the actual diagnostic, not a truncated invocation.
            if message.startswith("Command failed:"):
                message = next(
                    (line for line in message.splitlines() if line.startswith("Error: ")),
                    "Open Design media command failed",
                )
            error["message"] = _sanitize_message(message, self._token, self.daemon_url)

    async def call(
        self,
        method: str,
        path: str,
        *,
        query: list[tuple[str, str]] | None = None,
        body: Any = _UNSET,
        timeout: httpx.Timeout | float | None = None,
    ) -> tuple[int, httpx.Headers, bytes]:
        """Send one request and read a bounded, non-streaming response."""
        stream = await self.open(
            method,
            path,
            query=query,
            body=body,
            accept="application/json",
            timeout=timeout if timeout is not None else _CALL_TIMEOUT,
        )
        status = stream.status_code
        headers = stream.headers
        try:
            data = await stream.read(_MAX_JSON_BYTES)
        finally:
            await stream.aclose()
        return status, headers, data

    async def upload(
        self,
        path: str,
        *,
        fields: list[tuple[str, str]] | None = None,
        file_field: str,
        file_name: str,
        mime: str,
        content: bytes | None = None,
        file_path: Path | None = None,
        timeout: httpx.Timeout | float | None = None,
    ) -> tuple[int, httpx.Headers, bytes]:
        """POST one multipart form (name fields first, then the file) to the daemon.

        Multipart bodies are produced by httpx's synchronous encoder, so the
        upload runs in a worker thread and never blocks the event loop.
        """
        if (content is None) == (file_path is None):
            raise ValueError("exactly one of content or file_path is required")
        return await self.upload_many(
            path,
            fields=fields,
            files=[(file_field, file_name, mime, content, file_path)],
            timeout=timeout,
        )

    async def upload_many(
        self,
        path: str,
        *,
        fields: list[tuple[str, str]] | None = None,
        files: list[tuple[str, str, str, bytes | None, Path | None]],
        timeout: httpx.Timeout | float | None = None,
    ) -> tuple[int, httpx.Headers, bytes]:
        """POST one multipart form with ordered text fields and one or more files.

        Each file entry is ``(field_name, file_name, mime, content, file_path)``
        with exactly one of ``content`` or ``file_path`` set. Fields are encoded
        before files, so the daemon sees ``dir`` ahead of the uploaded parts.
        """
        self._ensure_configured()
        _validate_daemon_path(path)
        for _field, _name, _mime, content, file_path in files:
            if (content is None) == (file_path is None):
                raise ValueError("exactly one of content or file_path is required")
        return await asyncio.to_thread(
            self._upload_sync,
            path,
            fields or [],
            files,
            timeout if timeout is not None else _UPLOAD_TIMEOUT,
        )

    def _upload_sync(
        self,
        path: str,
        fields: list[tuple[str, str]],
        files: list[tuple[str, str, str, bytes | None, Path | None]],
        timeout: httpx.Timeout | float,
    ) -> tuple[int, httpx.Headers, bytes]:
        headers = self._headers(accept="application/json")
        client = _upload_client()
        handles: list[Any] = []
        try:
            encoded: list[tuple[str, tuple[str, Any, str]]] = []
            for field_name, file_name, mime, content, file_path in files:
                source: Any = content
                if file_path is not None:
                    handle = file_path.open("rb")
                    handles.append(handle)
                    source = handle
                encoded.append((field_name, (file_name, source, mime)))
            try:
                with client.stream(
                    "POST",
                    self.daemon_url + path,
                    data=dict(fields),
                    files=encoded,
                    headers=headers,
                    timeout=timeout,
                ) as response:
                    body = _read_bounded_sync(response, _MAX_JSON_BYTES)
                    status_code = response.status_code
                    response_headers = response.headers
                    if not 200 <= status_code < 300:
                        raise self._upstream_error(status_code, body)
                    return status_code, response_headers, body
            except httpx.TimeoutException:
                raise _transport_error(True) from None
            except httpx.HTTPError:
                raise _transport_error(False) from None
        finally:
            for handle in handles:
                handle.close()

    async def status(self) -> dict[str, Any]:
        """Reachability, renderer capability, version and auth; never throws for a down daemon.

        ``renderer`` is ``desktop`` for a packaged daemon (its Electron runtime owns
        the screenshot exporter), ``headless`` for any other reachable daemon, and
        ``none`` when no daemon answered.
        """
        summary: dict[str, Any] = {
            "reachable": False,
            "daemonUrl": self.daemon_url,
            "version": None,
            "auth": self.has_token,
            "renderer": "none",
        }
        if self._config_error is not None:
            return summary
        health, version_payload = await asyncio.gather(
            self._probe("/api/health"),
            self._probe("/api/version"),
            return_exceptions=True,
        )
        health_ok = not isinstance(health, BaseException)
        version_ok = not isinstance(version_payload, BaseException)
        if not health_ok and not version_ok:
            return summary
        summary["reachable"] = True
        version = _read_version(health) if health_ok else None
        if version is None and version_ok:
            version = _read_version(version_payload)
        summary["version"] = version
        packaged = _read_packaged(version_payload) if version_ok else None
        summary["renderer"] = "desktop" if packaged is True else "headless"
        return summary

    async def _probe(self, path: str) -> Any:
        _, _, data = await self.call("GET", path, timeout=_STATUS_TIMEOUT)
        return _decode_json_body(data)


# ── Route table ─────────────────────────────────────────────────────────────

#: Daemon route behind every straight proxy action. Composed actions are absent.
_DAEMON_PATHS: dict[str, str] = {
    "agents": "/api/agents",
    "projects": "/api/projects",
    "createProject": "/api/projects",
    "project": "/api/projects/:id",
    "updateProject": "/api/projects/:id",
    "deleteProject": "/api/projects/:id",
    "files": "/api/projects/:id/files",
    "renameProjectFile": "/api/projects/:id/files/rename",
    "deleteProjectFile": "/api/projects/:id/raw/:name",
    "projectFolders": "/api/projects/:id/folders",
    "createProjectFolder": "/api/projects/:id/folders",
    "deleteProjectFolder": "/api/projects/:id/folders",
    "conversations": "/api/projects/:id/conversations",
    "createConversation": "/api/projects/:id/conversations",
    "updateConversation": "/api/projects/:id/conversations/:cid",
    "deleteConversation": "/api/projects/:id/conversations/:cid",
    "saveMessage": "/api/projects/:id/conversations/:cid/messages/:mid",
    "projectFile": "/api/projects/:id/files/:name",
    "textPreview": "/api/projects/:id/text-preview/:name",
    "fileVersions": "/api/projects/:id/files/:name/versions",
    "fileVersion": "/api/projects/:id/files/:name/versions/:versionId",
    "restoreFileVersion": "/api/projects/:id/files/:name/versions/:versionId/restore",
    "tabs": "/api/projects/:id/tabs",
    "updateTabs": "/api/projects/:id/tabs",
    "projectEvents": "/api/projects/:id/events",
    "interruptCritique": "/api/projects/:id/critique/:runId/interrupt",
    "duplicateProject": "/api/projects/:id/duplicate",
    "previewUrl": "/api/projects/:id/preview-url",
    "runs": "/api/runs",
    "startRun": "/api/runs",
    "run": "/api/runs/:id",
    "cancelRun": "/api/runs/:id/cancel",
    "runEvents": "/api/runs/:id/events",
    "runFeedback": "/api/runs/:id/feedback",
    "steerRun": "/api/runs/:id/steer",
    "runNotices": "/api/run-notices",
    "exportManifest": "/api/projects/:id/export/manifest",
    "deployPreflight": "/api/projects/:id/deploy/preflight",
    "deploy": "/api/projects/:id/deploy",
    "deployments": "/api/projects/:id/deployments",
    "designSystems": "/api/design-systems",
    "designSystem": "/api/design-systems/:id",
    "designSystemPreview": "/api/design-systems/:id/preview",
    "designSystemShowcase": "/api/design-systems/:id/showcase",
    "skills": "/api/skills",
    "skill": "/api/skills/:id",
    "skillExample": "/api/skills/:id/example",
    "plugins": "/api/plugins",
    "plugin": "/api/plugins/:id",
    "installPlugin": "/api/plugins/install",
    "applyPlugin": "/api/plugins/:id/apply",
    "uninstallPlugin": "/api/plugins/:id/uninstall",
    "templates": "/api/templates",
    "designTemplates": "/api/design-templates",
    "designTemplate": "/api/design-templates/:id",
    "designTemplateExample": "/api/skills/:id/example",
    "promptTemplates": "/api/prompt-templates",
    "brands": "/api/brands",
    "brand": "/api/brands/:id",
    "liveArtifacts": "/api/live-artifacts",
    "liveArtifactPreview": "/api/live-artifacts/:id/preview",
    "refreshLiveArtifact": "/api/live-artifacts/:id/refresh",
    "mediaModels": "/api/media/models",
    "mediaTasks": "/api/projects/:id/media/tasks",
    "conformance": "/api/critique/conformance",
    "routines": "/api/routines",
    "runRoutine": "/api/routines/:id/run",
    "appConfig": "/api/app-config",
    "updateAppConfig": "/api/app-config",
    "velaStatus": "/api/integrations/vela/status",
    "mediaConfig": "/api/media/config",
    "orbitStatus": "/api/orbit/status",
    "connectors": "/api/connectors",
    "connectorStatuses": "/api/connectors/status",
    "composioConfig": "/api/connectors/composio/config",
    "mcpServers": "/api/mcp/servers",
    "memories": "/api/memory",
    "memoryTree": "/api/memory/tree",
    "memory": "/api/memory/:id",
    "marketplaces": "/api/marketplaces",
    "marketplace": "/api/marketplaces/:id",
    "marketplacePlugins": "/api/marketplaces/:id/plugins",
    "automationTemplates": "/api/automation-templates",
    "automationTemplate": "/api/automation-templates/:id",
    "automationProposals": "/api/automation-proposals",
    "automationProposal": "/api/automation-proposals/:id",
    "applyAutomationProposal": "/api/automation-proposals/:id/apply",
    "rejectAutomationProposal": "/api/automation-proposals/:id/reject",
    "createRoutine": "/api/routines",
    "routine": "/api/routines/:id",
    "updateRoutine": "/api/routines/:id",
    "deleteRoutine": "/api/routines/:id",
    "routineRuns": "/api/routines/:id/runs",
}

#: Query keys each action may forward. Nothing else reaches the daemon.
_QUERY_KEYS: dict[str, tuple[str, ...]] = {
    "projects": ("view", "owner", "visibility"),
    "project": ("ensureDir",),
    "files": ("since",),
    "previewUrl": ("file",),
    "textPreview": ("limit", "cacheBust"),
    "fileVersions": ("bootstrap",),
    "runs": ("projectId", "conversationId", "status"),
    "runEvents": ("after",),
    "runNotices": ("after",),
    "liveArtifacts": ("projectId",),
    "liveArtifactPreview": ("projectId",),
    "refreshLiveArtifact": ("projectId",),
    "mediaModels": ("cloud", "projectId"),
    "mediaTasks": ("includeDone",),
    "conformance": ("windowDays", "shippedThreshold", "cleanParseThreshold"),
    "velaStatus": ("refresh",),
    "automationProposals": ("status",),
    "routineRuns": ("limit",),
}

#: Query keys a live-artifact action cannot work without.
_REQUIRED_QUERY_KEYS: dict[str, tuple[str, ...]] = {
    "liveArtifacts": ("projectId",),
    "liveArtifactPreview": ("projectId",),
    "refreshLiveArtifact": ("projectId",),
}


_CRITIQUE_FIELDS = (
    "agentId",
    "conversationId",
    "designSystemId",
    "effort",
    "model",
    "serviceTier",
    "skillId",
    "skillIds",
)

_SUMMARY_CATALOGS = frozenset({"plugins", "skills", "designSystems"})


# ── New route projections and body validators ───────────────────────────────

_SAVE_MESSAGE_KEYS = frozenset(
    {
        "id",
        "role",
        "content",
        "agentId",
        "agentName",
        "events",
        "createdAt",
        "runId",
        "runStatus",
        "resultDeliveryState",
        "resumable",
        "lastRunEventId",
        "startedAt",
        "endedAt",
        "sessionMode",
        "runContext",
        "strategyTaskExecutionId",
        "taskDisplay",
        "strategyTaskRunIndex",
        "strategyTaskPrefixLength",
        "strategyTaskPrefixEventCount",
        "strategyTaskBlocked",
        "strategyTaskBlockedText",
        "strategyTaskDelivered",
        "taskAnalytics",
        "clientRequestId",
        "appliedPluginSnapshot",
        "attachments",
        "commentAttachments",
        "sendFailed",
        "forkedInto",
        "cancelOrigin",
        "producedFiles",
        "artifactRefs",
        "traceObjectFiles",
        "preTurnFileNames",
        "feedback",
        "telemetryFinalized",
        "createOnly",
    }
)
_REQUIRED_BODY_ACTIONS = frozenset(
    {
        "updateAppConfig",
        "createRoutine",
        "updateRoutine",
        "updateProject",
        "renameProjectFile",
        "createProjectFolder",
        "updateConversation",
        "saveMessage",
        "runFeedback",
        "steerRun",
    }
)
#: POST/PUT actions whose JSON body is optional; an absent body forwards ``{}``.
_DEFAULT_BODY_ACTIONS = frozenset(
    {"createConversation", "restoreFileVersion", "updateTabs"}
)
#: New read routes that accept no request body at all.
_NO_BODY_ACTIONS = frozenset(
    {
        "deleteConversation",
        "fileVersions",
        "fileVersion",
        "tabs",
        "interruptCritique",
        "runNotices",
        "textPreview",
    }
)


def _validate_save_message(data: dict[str, Any], mid: str) -> dict[str, Any]:
    unknown = sorted(set(data) - _SAVE_MESSAGE_KEYS)
    if unknown:
        raise _unknown_fields_error("conversation message", unknown)
    if "id" in data and data["id"] != mid:
        raise _bad_request("conversation message id does not match the route")
    role = data.get("role")
    if not isinstance(role, str) or role not in {"user", "assistant"}:
        raise _bad_request("conversation message role must be user or assistant")
    content = data.get("content")
    if not isinstance(content, str):
        raise _bad_request("conversation message content must be a string")
    if len(content.encode("utf-8")) > _MAX_MESSAGE_CONTENT_BYTES:
        raise _bad_request(
            f"conversation message content exceeds {_MAX_MESSAGE_CONTENT_BYTES // (1024 * 1024)} MiB"
        )
    forwarded = dict(data)
    for key in ("agentId", "runId", "lastRunEventId", "strategyTaskExecutionId"):
        if key in forwarded and forwarded[key] is not None:
            value = forwarded[key]
            if (
                not isinstance(value, str)
                or not 1 <= len(value) <= 128
                or _CONTROL.search(value)
                or any(ch in value for ch in "/\\")
                or any(part.strip(".") == "" for part in value.split(":"))
                or not re.fullmatch(r"[A-Za-z0-9._:-]+", value)
            ):
                raise _bad_request(
                    f"conversation message {key} is missing or invalid"
                )
    if "sessionMode" in forwarded and forwarded["sessionMode"] is not None:
        if forwarded["sessionMode"] not in _SESSION_MODES:
            raise _bad_request("sessionMode must be one of design, chat, or plan")
    for key in ("resumable", "sendFailed", "telemetryFinalized", "createOnly",
                "strategyTaskBlocked", "strategyTaskDelivered"):
        if key in forwarded and not isinstance(forwarded[key], bool):
            raise _bad_request(f"conversation message {key} must be a boolean")
    for key in ("createdAt", "startedAt", "endedAt"):
        if key in forwarded and forwarded[key] is not None:
            value = forwarded[key]
            if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value):
                raise _bad_request(f"conversation message {key} must be a finite number")
    for key in ("runContext", "taskAnalytics", "appliedPluginSnapshot",
                "feedback", "forkedInto", "taskDisplay"):
        if key in forwarded and forwarded[key] is not None and not isinstance(forwarded[key], dict):
            raise _bad_request(f"conversation message {key} must be a JSON object")
    for key in ("attachments", "commentAttachments", "producedFiles",
                "artifactRefs", "traceObjectFiles"):
        if key in forwarded and forwarded[key] is not None:
            value = forwarded[key]
            if not isinstance(value, list) or not all(isinstance(item, dict) for item in value):
                raise _bad_request(f"conversation message {key} must be an array of objects")
            if key in {"producedFiles", "traceObjectFiles"}:
                for item in value:
                    for path_key in ("name", "path"):
                        if path_key in item and item[path_key] is not None:
                            _project_relative_path(item[path_key])
    if "preTurnFileNames" in forwarded and forwarded["preTurnFileNames"] is not None:
        names = forwarded["preTurnFileNames"]
        if not isinstance(names, list) or not all(isinstance(item, str) for item in names):
            raise _bad_request("conversation message preTurnFileNames must be an array of strings")
        for item in names:
            _project_relative_path(item)
    if "events" in forwarded and forwarded["events"] is not None:
        events = forwarded["events"]
        if not isinstance(events, list) or len(events) > _MAX_MESSAGE_EVENTS:
            raise _bad_request(
                f"conversation message events must be an array of at most {_MAX_MESSAGE_EVENTS} objects"
            )
        if not all(isinstance(item, dict) for item in events):
            raise _bad_request("conversation message events entries must be JSON objects")
    return forwarded


def _filtered_query(request: Request, action: str) -> list[tuple[str, str]]:
    items = request.query_params.multi_items()
    required = _REQUIRED_QUERY_KEYS.get(action, ())
    present = {name for name, _ in items}
    for key in required:
        if key not in present:
            raise _bad_request(
                f"Open Design action {action} requires query parameter {key}"
            )
    if not items:
        return []
    if action in _SUMMARY_CATALOGS:
        # The projection is local. Never pass this flag to the daemon.
        if len(items) != 1 or items[0] not in (("summary", "0"), ("summary", "1")):
            raise _bad_request("Catalog lists accept only summary=0 or summary=1")
        return []
    allowed = _QUERY_KEYS.get(action)
    if allowed is None:
        raise _bad_request(f"Open Design action {action} accepts no query parameters")
    unknown = [key for key, _ in items if key not in allowed]
    if unknown:
        plural = "" if len(unknown) == 1 else "s"
        raise _bad_request(
            f"Open Design action {action} does not accept query parameter{plural} {', '.join(unknown)}"
        )
    total = 0
    result: list[tuple[str, str]] = []
    for key, value in items:
        if key in required and not value.strip():
            raise _bad_request(
                f"Open Design action {action} requires query parameter {key}"
            )
        if len(value) > 2048:
            raise _bad_request("Open Design query parameter is too long")
        if action == "velaStatus" and key == "refresh" and value not in {"1", "true"}:
            raise _bad_request(
                "Open Design action velaStatus accepts refresh=1 or refresh=true only"
            )
        if action == "routineRuns" and key == "limit":
            if not re.fullmatch(r"[0-9]{1,3}", value) or not 1 <= int(value) <= 100:
                raise _bad_request(
                    "Open Design routine run limit must be an integer from 1 to 100"
                )
        if action == "textPreview" and key == "cacheBust":
            if not re.fullmatch(r"[0-9]{1,16}", value):
                raise _bad_request(
                    "Open Design text-preview cacheBust must be a non-negative integer"
                )
            total += len(key) + len(value)
            if total > 8192:
                raise _bad_request("Open Design query is too long")
            continue
        if action == "textPreview" and key == "limit":
            if not re.fullmatch(r"[0-9]{1,7}", value) or not 1024 <= int(value) <= 524288:
                raise _bad_request(
                    "Open Design text-preview limit must be an integer from 1024 to 524288"
                )
        if action == "fileVersions" and key == "bootstrap":
            if value not in {"0", "1"}:
                raise _bad_request(
                    "Open Design file version bootstrap must be 0 or 1"
                )
        if action == "runNotices" and key == "after":
            if not re.fullmatch(r"[0-9]{1,16}", value) or int(value) > 2**53 - 1:
                raise _bad_request(
                    "Open Design run-notice cursor must be a non-negative integer"
                )
        total += len(key) + len(value)
        result.append((key, value))
    if total > 8192:
        raise _bad_request("Open Design query is too long")
    return result


def _fill_path(template: str, action: str, request: Request) -> str:
    if ":" not in template:
        return template
    path = template
    if ":id" in path:
        raw = request.path_params.get("id")
        if action == "memory":
            value = _memory_id(raw, action=action)
        else:
            value = _safe_id(
                raw, action=action, allow_colon=action in _DESIGN_SYSTEM_ID_ACTIONS
            )
        path = path.replace(":id", _quote_segment(value))
    if ":name" in path:
        name = _project_relative_path(request.path_params.get("name"))
        path = path.replace(":name", _quote_path(name))
    for param in (":cid", ":mid", ":runId"):
        if param in path:
            value = _safe_id(request.path_params.get(param[1:]))
            path = path.replace(param, _quote_segment(value))
    if ":versionId" in path:
        version_id = _version_id(request.path_params.get("versionId"))
        path = path.replace(":versionId", _quote_segment(version_id))
    return path


async def _relay(
    stream: UpstreamStream, headers: dict[str, str], *, limit: int | None = None
) -> Response:
    """Pass a daemon body through chunk by chunk, closing the upstream response at the end."""
    if stream.status_code in {204, 205}:
        await stream.aclose()
        return Response(b"", status_code=stream.status_code, headers=headers)

    async def body() -> AsyncIterator[bytes]:
        total = 0
        try:
            async for chunk in stream.iter_bytes():
                total += len(chunk)
                if limit is not None and total > limit:
                    raise _response_too_large()
                yield chunk
        finally:
            await stream.aclose()

    return StreamingResponse(body(), status_code=stream.status_code, headers=headers)


async def _raw_response(
    stream: UpstreamStream, *, sandbox: bool, limit: int | None = None
) -> Response:
    headers = _response_headers(stream.headers, sandbox=sandbox)
    if sandbox:
        headers["referrer-policy"] = "no-referrer"
    declared = _content_length(stream.headers)
    if limit is not None and declared is not None and declared > limit:
        await stream.aclose()
        raise _response_too_large()
    return await _relay(stream, headers, limit=limit)


def _sse_event(
    lines: list[str],
    url_pattern: re.Pattern[str] | None,
    token: str | None,
    secrets: tuple[str, ...],
) -> bytes:
    """Re-emit one SSE event, scrubbing its JSON data while keeping framing and ids."""
    data_indices = [
        index for index, line in enumerate(lines) if line.startswith("data:")
    ]
    if not data_indices:
        return ("\n".join(lines) + "\n\n").encode("utf-8")
    parts: list[str] = []
    for index in data_indices:
        value = lines[index][5:]
        parts.append(value[1:] if value.startswith(" ") else value)
    try:
        payload = json.loads("\n".join(parts))
    except (ValueError, RecursionError):
        # Preserve framing (especially id and keepalive) without leaking a raw
        # process diagnostic just because it was not a JSON document.
        for index, part in zip(data_indices, parts, strict=True):
            if part:
                lines[index] = "data: " + _sanitize_message(_scrub_value(part, url_pattern, secrets), token)
        return ("\n".join(lines) + "\n\n").encode("utf-8")
    first = data_indices[0]
    rendered: list[str] = []
    for index, line in enumerate(lines):
        if index == first:
            rendered.append(
                "data: " + _json_bytes(_scrub_value(payload, url_pattern, secrets)).decode()
            )
        elif index in data_indices:
            continue
        else:
            rendered.append(line)
    return ("\n".join(rendered) + "\n\n").encode("utf-8")


async def _scrubbed_sse(
    chunks: AsyncIterator[bytes], url_pattern: re.Pattern[str] | None, token: str | None
) -> AsyncIterator[bytes]:
    """Bound each event and handle LF, CR and CRLF, including split delimiters."""
    secrets = _token_secrets(token)
    buffer = bytearray()
    lines: list[str] = []
    size = 0
    pending_cr = False
    async for chunk in chunks:
        if not chunk:
            continue
        start = int(pending_cr and chunk.startswith(b"\n"))
        pending_cr = chunk.endswith(b"\r")
        for end in _SSE_LINE.finditer(chunk, start):
            size += end.end() - start
            if size > _MAX_SSE_BYTES:
                return
            buffer.extend(chunk[start:end.start()])
            start = end.end()
            if buffer:
                lines.append(buffer.decode("utf-8", "replace"))
                buffer.clear()
            else:
                if lines:
                    yield _sse_event(lines, url_pattern, token, secrets)
                    lines.clear()
                size = 0
        size += len(chunk) - start
        if size > _MAX_SSE_BYTES:
            return
        buffer.extend(chunk[start:])
    # Never emit a partial event on disconnect: clients resume after the
    # previous complete id, not after a truncated payload.


async def _sse_response(stream: UpstreamStream, od: OpenDesign) -> Response:
    headers = _response_headers(stream.headers)
    if "content-type" not in headers:
        headers["content-type"] = "text/event-stream; charset=utf-8"
    headers["x-content-type-options"] = "nosniff"
    url_pattern = _host_url_pattern(od.daemon_url)

    async def body() -> AsyncIterator[bytes]:
        try:
            async for event in _scrubbed_sse(stream.iter_bytes(), url_pattern, od._token):
                yield event
        finally:
            await stream.aclose()

    return StreamingResponse(body(), status_code=stream.status_code, headers=headers)


# ── Handlers ────────────────────────────────────────────────────────────────


def _od(request: Request) -> OpenDesign:
    return request.app.state.od


async def _handle_status(request: Request) -> Response:
    return _json_response(await _od(request).status())


async def _handle_preview_scope(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    data = await _request_json(request)
    entry = data.get("entry", "index.html")
    if not _is_project_relative_path(entry):
        raise _bad_request("entry must be a project-relative file path")
    scope, expires_at = od.preview_scopes.mint(project_id)
    base = str(request.base_url).rstrip("/")
    url = f"{base}{PREVIEW_PATH_PREFIX}{scope}/{_quote_path(entry)}"
    return _json_response(
        {
            "scope": scope,
            "url": url,
            "expiresAt": _iso_utc(expires_at),
        }
    )


def _scope_path(raw: str) -> str | None:
    """Validate an already-decoded preview path; unsafe input stays indistinguishable.

    A preview path lands on the daemon's project ``raw/`` surface, so it must be the same
    shape as any other project-relative path: that validator also rejects Windows drive
    letters, which a Windows daemon would otherwise resolve as an absolute path.
    """
    return raw if _is_project_relative_path(raw) else None


async def _handle_preview_file(request: Request) -> Response:
    od = _od(request)
    if re.search(rb"%(?:2f|5c)", request.scope.get("raw_path", b""), re.IGNORECASE):
        return _bare_not_found()
    scope = request.path_params.get("scope", "")
    project_id = od.preview_scopes.resolve(scope)
    if project_id is None:
        return _bare_not_found()
    relative = _scope_path(request.path_params.get("path", ""))
    if relative is None:
        return _bare_not_found()
    path = f"/api/projects/{_quote_segment(project_id)}/raw/{_quote_path(relative)}"
    try:
        stream = await od.open("GET", path, accept="*/*", timeout=_STREAM_TIMEOUT)
    except GatewayError as error:
        if error.body.get("code") == "not_found" or error.status == 400:
            return _bare_not_found()
        raise
    headers = dict(_PREVIEW_SECURITY_HEADERS)
    content_type = stream.headers.get("content-type")
    if content_type:
        headers["content-type"] = content_type
    return await _relay(stream, headers)


async def _handle_file_preview(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    name = _file_name(request)
    extension = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    encoded = _quote_path(name)
    if extension in _PREVIEW_RAW_EXTENSIONS:
        path = f"/api/projects/{_quote_segment(project_id)}/raw/{encoded}"
    else:
        path = f"/api/projects/{_quote_segment(project_id)}/files/{_quote_segment(name)}/preview"
    stream = await od.open("GET", path, accept="*/*", timeout=_STREAM_TIMEOUT)
    return await _raw_response(stream, sandbox=True)


async def _handle_preview_url(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    path = _fill_path(_DAEMON_PATHS["previewUrl"], "previewUrl", request)
    query = _filtered_query(request, "previewUrl")
    _, _, data = await od.call("GET", path, query=query)
    payload = _decode_json_body(data)
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design preview-url returned no file")
    file_name = payload.get("file")
    if not _is_project_relative_path(file_name):
        raise _upstream_invalid("Open Design preview-url returned no file")
    rewritten = dict(payload)
    rewritten["file"] = file_name
    rewritten["url"] = (
        f"/v1/od/projects/{_quote_segment(project_id)}/files/"
        f"{_quote_segment(file_name)}/preview"
    )
    return _json_response(rewritten, od=od)


async def _handle_raw_proxy(request: Request, action: str) -> Response:
    od = _od(request)
    path = _fill_path(_DAEMON_PATHS[action], action, request)
    query = _filtered_query(request, action)
    if action in _NO_BODY_ACTIONS and _has_body(request):
        raise _bad_request("Open Design route takes no request body")
    stream = await od.open(
        "GET", path, query=query, accept="*/*", timeout=_STREAM_TIMEOUT
    )
    limit = _MAX_PROJECT_FILE_BYTES if action == "projectFile" else None
    return await _raw_response(stream, sandbox=True, limit=limit)


_SSE_ACTIONS = frozenset({"runEvents", "projectEvents", "installPlugin"})


async def _handle_sse_proxy(request: Request, action: str, method: str) -> Response:
    od = _od(request)
    if action not in _SSE_ACTIONS:
        raise _not_found()
    path = _fill_path(_DAEMON_PATHS[action], action, request)
    query = _filtered_query(request, action)
    last_event_id = request.headers.get("last-event-id")
    if action == "runEvents":
        for cursor in (last_event_id, request.query_params.get("after")):
            if cursor and (not re.fullmatch(r"[0-9]{1,16}", cursor) or int(cursor) > 2**53 - 1):
                raise _bad_request("Open Design run event cursor must be a non-negative integer")
    else:
        last_event_id = None
    if action == "projectEvents" and _has_body(request):
        raise _bad_request("Open Design project events take no request body")
    body: Any = _UNSET
    if method == "POST" and _has_body(request):
        body = await _request_json(request, required=True)
        if action == "installPlugin":
            _check_plugin_source(body)
    stream = await od.open(
        method,
        path,
        query=query,
        body=body,
        accept="text/event-stream",
        last_event_id=last_event_id,
        timeout=_SSE_TIMEOUT,
    )
    return await _sse_response(stream, od)


#: Request bodies checked field by field; every other action forwards its JSON object as is.
_BODY_VALIDATORS: dict[str, Callable[[dict[str, Any]], dict[str, Any]]] = {
    "createConversation": _validate_create_conversation,
    "createProjectFolder": _validate_project_folder_create,
    "memory": _validate_memory_update,
    "rejectAutomationProposal": _validate_automation_rejection,
    "renameProjectFile": _validate_project_file_rename,
    "restoreFileVersion": _validate_file_version_restore,
    "runFeedback": _validate_run_feedback,
    "steerRun": _validate_steer_run,
    "updateAppConfig": _validate_app_config_update,
    "updateConversation": _validate_update_conversation,
    "updateProject": _validate_project_update,
    "updateTabs": _validate_update_tabs,
}


async def _proxy_body(request: Request, action: str, method: str) -> Any:
    """The validated body to forward for one proxied call, or ``_UNSET`` for none."""
    if action == "createProject":
        project = dict(await _request_json(request, required=False))
        supplied = project.get("id")
        if supplied is None or supplied == "":
            project["id"] = str(uuid.uuid4())
        else:
            project["id"] = _safe_id(supplied)
        return project
    if action == "deleteProjectFolder":
        return _validate_project_folder_delete(await _request_json(request, required=True))
    if method not in {"POST", "PUT", "PATCH"}:
        return _UNSET
    if action in _REQUIRED_BODY_ACTIONS or action == "memory" or _has_body(request):
        supplied_body = await _request_json(request, required=True)
    elif action in _DEFAULT_BODY_ACTIONS:
        supplied_body = {}
    else:
        return _UNSET
    if action == "saveMessage":
        return _validate_save_message(supplied_body, _safe_id(request.path_params.get("mid")))
    validate = _BODY_VALIDATORS.get(action)
    return supplied_body if validate is None else validate(supplied_body)


async def _handle_proxy(request: Request, action: str, method: str) -> Response:
    od = _od(request)
    path = _fill_path(_DAEMON_PATHS[action], action, request)
    query = _filtered_query(request, action)
    if action == "refreshLiveArtifact" and _has_body(request):
        raise _bad_request("Open Design live-artifact refresh takes no request body")
    if action in _NO_BODY_ACTIONS and _has_body(request):
        raise _bad_request("Open Design route takes no request body")
    body = await _proxy_body(request, action, method)
    status_code, upstream_headers, data = await od.call(method, path, query=query, body=body)
    summary = action in _SUMMARY_CATALOGS and request.query_params.get("summary") == "1"

    def transform(payload: Any) -> Any:
        if action == "mediaTasks":
            tasks = payload.get("tasks") if isinstance(payload, dict) else None
            if not isinstance(tasks, list) or not all(isinstance(task, dict) for task in tasks):
                raise _upstream_invalid("Open Design returned an invalid media task list")
            for task in tasks:
                od._scrub_media_task(task)
        list_key = _TEMPLATE_LIST_KEYS.get(action)
        if list_key is not None:
            payload = _template_list(payload, list_key)
        elif summary:
            payload = catalog_summary(payload, action)
        projector = _RESPONSE_PROJECTORS.get(action)
        if projector is not None:
            payload = projector(payload, od)
        return _scrub_od_payload(payload, action, od)

    return await _render_json(od, status_code, upstream_headers, data, transform=transform)


async def _handle_export(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    data = await _request_json(request, required=True)
    format_name, file_name = _export_args(data)
    renderer: str | None = None
    if format_name in _DESKTOP_EXPORT_FORMATS:
        renderer = await _renderer(od)
        if renderer != "desktop":
            raise _desktop_export_unavailable(format_name, renderer)
    jobs = request.app.state.jobs
    assets = request.app.state.assets
    input_dto: dict[str, Any] = {"projectId": project_id, "format": format_name}
    if file_name is not None:
        input_dto["fileName"] = file_name

    def work(job: Any) -> dict[str, Any]:
        return asyncio.run(
            _run_od_job(
                od,
                _export_job(
                    od, assets, job, project_id, format_name, file_name, renderer
                ),
            )
        )

    job = jobs.submit("od.export", input_dto, work)
    return JSONResponse(job, status_code=202, headers=_SECURITY_HEADERS)


def _export_args(data: dict[str, Any]) -> tuple[str, str | None]:
    format_name = data.get("format")
    if not isinstance(format_name, str) or format_name not in _EXPORT_FORMATS:
        raise _bad_request(f"format must be one of {', '.join(_EXPORT_FORMATS)}")
    raw_name = data.get("fileName")
    if raw_name is None:
        return format_name, None
    if not _is_project_relative_path(raw_name):
        raise _bad_request(
            'export file must be a project-relative path without "." or ".." segments'
        )
    if format_name == "mp4" and not raw_name.lower().endswith(".mp4"):
        raise _bad_request(
            f'format mp4 delivers a rendered .mp4 file; "{raw_name}" is not one'
        )
    return format_name, raw_name


async def _export_manifest(od: OpenDesign, project_id: str) -> dict[str, Any]:
    path = f"/api/projects/{_quote_segment(project_id)}/export/manifest"
    _, _, data = await od.call("GET", path)
    payload = _decode_json_body(data)
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design export manifest is not a JSON object")
    return payload


async def _export_target(
    od: OpenDesign,
    project_id: str,
    format_name: str,
    file_name: str | None,
) -> tuple[str, str, Any]:
    """Resolve the daemon call that produces the requested export bytes."""
    base = f"/api/projects/{_quote_segment(project_id)}"
    if format_name == "zip":
        return "GET", f"{base}/archive", _UNSET
    if format_name == "mp4":
        video = file_name
        if video is None:
            manifest = await _export_manifest(od, project_id)
            files = manifest.get("files")
            if isinstance(files, list):
                for entry in files:
                    if (
                        isinstance(entry, dict)
                        and isinstance(entry.get("name"), str)
                        and entry["name"].lower().endswith(".mp4")
                        and entry.get("type") != "dir"
                        and _is_project_relative_path(entry["name"])
                    ):
                        video = entry["name"]
                        break
            if video is None:
                raise GatewayError(
                    "not_found",
                    f"project {project_id} has no rendered .mp4 file; render a video first, or pass fileName",
                    retryable=False,
                    status=404,
                )
        return "GET", f"{base}/raw/{_quote_path(video)}", _UNSET
    selected = file_name
    if selected is None:
        manifest = await _export_manifest(od, project_id)
        entry = manifest.get("entryFile")
        if not isinstance(entry, str) or not _is_project_relative_path(entry):
            raise _bad_request(
                f"project {project_id} has no entry file to export; pass fileName"
            )
        selected = entry
    body = {"format": format_name, "fileName": selected}
    return "POST", f"{base}/export", body


async def _export_job(
    od: OpenDesign,
    assets: Any,
    job: Any,
    project_id: str,
    format_name: str,
    file_name: str | None,
    renderer: str | None = None,
) -> dict[str, Any]:
    job.progress("prepare", 0.0)
    method, path, body = await _export_target(od, project_id, format_name, file_name)
    job.progress("download", 0.05)
    try:
        stream = await od.open(
            method,
            path,
            body=body,
            accept="*/*",
            timeout=_EXPORT_TIMEOUT,
        )
    except GatewayError as exc:
        if format_name in _DESKTOP_EXPORT_FORMATS and _daemon_requires_desktop(exc):
            raise _desktop_export_unavailable(format_name, renderer or "none") from None
        raise
    mime = _export_mime(format_name, stream.headers.get("content-type"))
    name = _export_name(stream.headers, project_id, format_name, mime)
    destination = Path(job.directory) / name
    total = await _download_output(job, stream, destination, "export")
    job.progress("store", 0.95)
    asset = assets.add(
        destination,
        name=name,
        origin="od-export",
        job_id=job.id,
        provenance={
            "projectId": project_id,
            "format": format_name,
            "fileName": name,
        },
        synthetic=False,
        mime=mime,
    )
    asset_id = asset["id"]
    job.attach(asset_id)
    job.progress("done", 1.0)
    return {
        "projectId": project_id,
        "format": format_name,
        "fileName": name,
        "contentType": mime,
        "bytes": total,
        "assetId": asset_id,
    }


async def _download_output(job: Job, stream: UpstreamStream, destination: Path, label: str) -> int:
    try:
        declared = _content_length(stream.headers)
        if declared is not None and declared > _MAX_EXPORT_BYTES:
            raise GatewayError(
                "payload_too_large",
                f"Open Design {label} is too large to store",
                retryable=False,
                status=413,
            )
        total = 0
        last_fraction = 0.05
        with destination.open("wb") as handle:
            async for chunk in stream.iter_bytes():
                if job.cancelled():
                    raise GatewayError(
                        "conflict", "Job was canceled", retryable=False, status=409
                    )
                total += len(chunk)
                if total > _MAX_EXPORT_BYTES:
                    raise GatewayError(
                        "payload_too_large",
                        f"Open Design {label} is too large to store",
                        retryable=False,
                        status=413,
                    )
                handle.write(chunk)
                if declared:
                    fraction = min(0.9, total / declared)
                    if fraction - last_fraction >= 0.05:
                        job.progress("download", fraction)
                        last_fraction = fraction
    finally:
        await stream.aclose()
    if total == 0:
        raise _upstream_invalid(f"Open Design returned an empty {label}")
    return total


def _safe_mime(value: Any) -> str:
    if isinstance(value, str):
        essence = value.split(";", 1)[0].strip().lower()
        if re.fullmatch(r"[a-z0-9][a-z0-9.+-]*/[a-z0-9][a-z0-9.+-]*", essence):
            return essence
    return "application/octet-stream"


def _push_name(asset: dict[str, Any], requested: Any) -> str:
    if requested is not None:
        return _project_relative_path(requested)
    raw = asset.get("name")
    text = str(raw) if raw is not None else "asset"
    cleaned = _filename_from_disposition(text)
    return cleaned or "asset"


async def _handle_push(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    data = await _request_json(request, required=True)
    asset_id = require_str(data, "assetId")
    requested = data.get("name")
    if requested is not None and not isinstance(requested, str):
        raise _bad_request("name must be a string")
    assets = request.app.state.assets
    asset = assets.get(asset_id)
    if not isinstance(asset, dict):
        raise GatewayError("not_found", "Asset not found", retryable=False, status=404)
    name = _push_name(asset, requested)
    jobs = request.app.state.jobs
    input_dto: dict[str, Any] = {"projectId": project_id, "assetId": asset_id}
    if requested is not None:
        input_dto["name"] = name

    def work(job: Any) -> dict[str, Any]:
        return asyncio.run(
            _run_od_job(
                od, _push_job(od, assets, job, project_id, asset_id, name)
            )
        )

    job = jobs.submit("od.push", input_dto, work)
    return JSONResponse(job, status_code=202, headers=_SECURITY_HEADERS)


async def _push_job(
    od: OpenDesign,
    assets: Any,
    job: Any,
    project_id: str,
    asset_id: str,
    name: str,
) -> dict[str, Any]:
    asset = assets.get(asset_id)
    source = assets.path(asset_id)
    mime = _safe_mime(asset.get("mime") if isinstance(asset, dict) else None)
    try:
        size = source.stat().st_size
    except OSError:
        raise GatewayError(
            "not_found", "Asset content is not available", status=404
        ) from None
    if job.cancelled():
        raise GatewayError("conflict", "Job was canceled", retryable=False, status=409)
    job.progress("upload", 0.1)
    path = f"/api/projects/{_quote_segment(project_id)}/files"
    await od.upload(
        path,
        fields=[("name", name)],
        file_field="file",
        file_name=name,
        mime=mime,
        file_path=source,
        timeout=_UPLOAD_TIMEOUT,
    )
    if job.cancelled():
        raise GatewayError("conflict", "Job was canceled", retryable=False, status=409)
    job.progress("done", 1.0)
    return {
        "projectId": project_id,
        "assetId": asset_id,
        "file": name,
        "bytes": size,
    }


# ── Project media ───────────────────────────────────────────────────────────


_MEDIA_WAIT_MS = 25_000
_MEDIA_TEXT_FIELDS = {
    "surface", "model", "prompt", "output", "aspect", "quality", "resolution",
    "voice", "audioKind", "language", "compositionDir", "image",
}
_MEDIA_NUMBER_FIELDS = {"length", "duration", "promptInfluence"}


def _media_path(value: Any) -> bool:
    return (
        _is_project_relative_path(value) and value == value.strip()
        and not re.match(r"^(?:~|[a-z][\w+.-]*:)", value, re.IGNORECASE)
    )


def _validate_media(data: dict) -> None:
    if data.get("surface") not in ("image", "video", "audio"):
        raise _bad_request("surface must be image, video, or audio")
    model = data.get("model")
    if not _is_project_relative_path(model) or re.search(r"\s|[?#]|://|^(?:~|data:|file:|https?:)", model, re.I):
        raise _bad_request("A media model id is required, not a URL or host path")
    unknown = data.keys() - _MEDIA_TEXT_FIELDS - _MEDIA_NUMBER_FIELDS - {"loop", "images"}
    if unknown:
        raise GatewayError("invalid_request", "Unsupported Open Design media field",
                           detail={"unsupported": sorted(unknown)})
    for key in _MEDIA_TEXT_FIELDS & data.keys():
        if not isinstance(data[key], str):
            raise _bad_request(f"{key} must be a string")
    for key in _MEDIA_NUMBER_FIELDS & data.keys():
        if type(data[key]) not in (int, float):
            raise _bad_request(f"{key} must be a number")
    if "loop" in data and not isinstance(data["loop"], bool):
        raise _bad_request("loop must be a boolean")
    if "audioKind" in data and data["audioKind"] not in ("music", "speech", "sfx"):
        raise _bad_request("audioKind must be music, speech, or sfx")
    for key in ("output", "compositionDir"):
        if key in data and not _media_path(data[key]):
            raise _bad_request(f"{key} must be a project-relative path")
    references = data.get("images", [])
    if not isinstance(references, list) or len(references) + ("image" in data) > 16:
        raise _bad_request("images must be an array, with at most 16 references including image")
    if "image" in data:
        references = [data["image"], *references]
    for reference in references:
        if not _media_path(reference) or not reference.lower().endswith((".png", ".jpg", ".jpeg", ".webp", ".gif")):
            raise _bad_request("Reference images must be project PNG, JPEG, WebP or GIF files")


async def _handle_media_generate(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    _filtered_query(request, "mediaGenerate")
    data = await _request_json(request, required=True)
    if data.pop("confirm", None) is not True:
        raise GatewayError(
            "confirmation_required",
            "Confirm provider use and possible charges before generating project media.",
            detail=_scrub({
                "model": data.get("model") if isinstance(data.get("model"), str) else None,
                "kind": data.get("surface") if isinstance(data.get("surface"), str) else None,
                "estimate": {
                    "kind": "unknown", "currency": "USD",
                    "basis": "Open Design does not publish a USD price in its media catalog.",
                },
            }, od.daemon_url),
        )
    _validate_media(data)
    assets = request.app.state.assets
    jobs = request.app.state.jobs

    async def dispatch() -> str:
        receipt = await _json_call(
            od, "POST", f"/api/projects/{_quote_segment(project_id)}/media/generate", data
        )
        task_id = receipt.get("taskId")
        if not isinstance(task_id, str) or not _ID_PATTERN.fullmatch(task_id) or not task_id.strip("."):
            raise GatewayError("upstream_error", "Open Design returned no valid media task id")
        return task_id

    def work(job: Job, task_id: str) -> dict:
        return asyncio.run(
            _run_od_job(
                od, job.wait_for_provider(lambda: _media_job(od, assets, job, task_id))
            )
        )

    job = await jobs.submit_remote(
        "od.media", _scrub({"projectId": project_id, **data}, od.daemon_url, od._secrets), dispatch, work
    )
    return _json_response({"job": job, "taskId": job["providerTaskId"]}, status_code=202)


async def _handle_media_wait(request: Request) -> Response:
    od = _od(request)
    task_id = _safe_id(request.path_params.get("id"))
    _filtered_query(request, "mediaWait")
    data = await _request_json(request)
    since = data.get("since", 0)
    timeout = data.get("timeoutMs", _MEDIA_WAIT_MS)
    if data.keys() - {"since", "timeoutMs"}:
        raise _bad_request("Only since and timeoutMs are supported")
    if type(since) is not int or not 0 <= since <= 2**53 - 1 or type(timeout) not in (int, float):
        raise _bad_request("since must be a non-negative safe integer and timeoutMs a number")
    return _json_response(await od.wait_media(task_id, since, max(0, min(timeout, _MEDIA_WAIT_MS))))


async def _media_job(od: OpenDesign, assets: Assets, job: Job, task_id: str) -> dict:
    job.progress("waiting")
    since = 0
    try:
        while not job.cancelled():
            snapshot = await od.wait_media(task_id, since, _MEDIA_WAIT_MS)
            if job.cancelled():
                return {}
            status = snapshot.get("status")
            if status in ("failed", "interrupted"):
                error = snapshot.get("error")
                error = error if isinstance(error, dict) else {}
                message = error.get("message") or f"Open Design media task {status}"
                detail = {key: error[key] for key in ("code", "subject", "nextStep") if key in error}
                raise GatewayError("upstream_error", message, detail=detail)
            if status == "done":
                return await _import_media(od, assets, job, task_id, snapshot.get("file"))
            cursor = snapshot["nextSince"]
            if cursor < since:
                raise _upstream_invalid("Open Design returned invalid media task progress")
            if cursor > since:
                # Keep provider diagnostics out of the job index and event stream.
                job.progress(f"generating · {cursor}")
            since = cursor
    except GatewayError as exc:
        raise GatewayError("upstream_error", exc.message, detail=exc.detail) from None
    except httpx.HTTPError:
        raise GatewayError("upstream_error", "Open Design media transfer was interrupted") from None
    return {}


async def _import_media(od: OpenDesign, assets: Assets, job: Job, task_id: str, file: Any) -> dict:
    # The daemon's WaitMediaTaskResponse has one file per task. Its name is
    # project-relative and can differ from output after a provider extension swap.
    if file is None:
        raise _upstream_invalid("Open Design returned no valid media file")
    relative = file["name"]
    project_id = job.input["projectId"]
    job.progress("download", 0.05)
    path = f"/api/projects/{_quote_segment(project_id)}/raw/{_quote_path(relative)}"
    stream = await od.open("GET", path, accept="*/*", timeout=_EXPORT_TIMEOUT)
    destination = job.directory / "output"
    total = await _download_output(job, stream, destination, "media file")
    if "size" in file and file["size"] != total:
        raise _upstream_invalid("Open Design media file size changed before import")
    if job.cancelled():
        return {}
    job.progress("store", 0.95)
    intentional = file.get("intentionalStub") is True
    fallback = file.get("usedStubFallback") is True
    provenance = {
        "source": "open-design", "projectId": project_id, "taskId": task_id,
        "model": job.input["model"], "kind": job.input["surface"], "prompt": job.input.get("prompt", ""),
        "file": {key: file[key] for key in ("name", "kind", "mime", "size", "mtime") if key in file},
        "intentionalStub": intentional, "usedStubFallback": fallback,
    }
    asset = assets.add(
        destination, name=relative.rsplit("/", 1)[-1], origin="od-media", synthetic=True,
        job_id=job.id, provenance=provenance, mime=_safe_mime(file.get("mime")),
    )
    job.attach(asset["id"])
    return {
        "taskId": task_id, "projectId": project_id, "assetIds": [asset["id"]],
        "files": [{"name": asset["name"], "path": relative, "mime": asset["mime"], "bytes": total}],
        "placeholder": intentional or fallback,
    }


# ── Composed writes ─────────────────────────────────────────────────────────


async def _json_call(
    od: OpenDesign,
    method: str,
    path: str,
    body: Any = _UNSET,
    *,
    query: list[tuple[str, str]] | None = None,
    timeout: httpx.Timeout | float | None = None,
) -> dict[str, Any]:
    _, _, data = await od.call(method, path, query=query, body=body, timeout=timeout)
    payload = _decode_json_body(data)
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design daemon returned an unexpected JSON value")
    return payload


def _require_project(value: Any, what: str) -> dict[str, Any]:
    if (
        not isinstance(value, dict)
        or not isinstance(value.get("id"), str)
        or not isinstance(value.get("name"), str)
    ):
        raise _upstream_invalid(f"Open Design {what} response is missing the project")
    return value


def _clip_project(value: Any, what: str) -> dict[str, Any]:
    """The exact project DTO a clip answers: ids, name and the daemon's timestamps.

    Clip is a daemon write, so the wrapper carries the created/existing project's
    real metadata; host paths, workspace details and plugin metadata never leave the
    daemon boundary. ``skillId``/``designSystemId`` are nullable in the daemon.
    """
    project = _require_project(value, what)
    for key in ("skillId", "designSystemId"):
        optional = project.get(key)
        if optional is not None and not isinstance(optional, str):
            raise _upstream_invalid(
                f"Open Design {what} project has a non-string {key}"
            )
    for key in ("createdAt", "updatedAt"):
        stamp = project.get(key)
        if isinstance(stamp, bool) or not isinstance(stamp, (int, float)):
            raise _upstream_invalid(f"Open Design {what} project is missing {key}")
    return {
        "id": project["id"],
        "name": project["name"],
        "skillId": project.get("skillId"),
        "designSystemId": project.get("designSystemId"),
        "createdAt": project["createdAt"],
        "updatedAt": project["updatedAt"],
    }


def _require_brand(value: Any) -> dict[str, Any]:
    if (
        not isinstance(value, dict)
        or not isinstance(value.get("name"), str)
        or not value["name"]
    ):
        raise _upstream_invalid(
            "Open Design brand extraction response is missing the brand kit"
        )
    return value


async def _upload_project_file(
    od: OpenDesign,
    project_id: str,
    name: str,
    content: bytes,
    mime: str,
) -> None:
    await od.upload(
        f"/api/projects/{_quote_segment(project_id)}/files",
        fields=[("name", name)],
        file_field="file",
        file_name=name,
        mime=mime,
        content=content,
    )


async def _clip_as_brand(od: OpenDesign, clip: _Clip) -> Response:
    created = await _json_call(
        od,
        "POST",
        "/api/brands",
        {"url": clip.url, "description": clip.title},
    )
    if clip.html is None:
        return _json_response({})
    brand_id = _require_id(created, "brand extraction")
    finalized = await _json_call(
        od,
        "POST",
        f"/api/brands/{_quote_segment(brand_id)}/extract-from-html",
        {"html": clip.html, "baseUrl": clip.url},
    )
    return _json_response(
        {"brand": _require_brand(finalized.get("brand"))}, od=od
    )


async def _clip_to_project(od: OpenDesign, clip: _Clip) -> Response:
    project_id = clip.target.project_id
    created = project_id is None
    used: set[str] = set()
    if created:
        project_id = str(uuid.uuid4())
    assert project_id is not None

    try:
        if created:
            response = await _json_call(
                od,
                "POST",
                "/api/projects",
                {"id": project_id, "name": _clip_project_name(clip)},
            )
            project = _clip_project(response.get("project"), "created project")
        else:
            project_response, files_response = await asyncio.gather(
                _json_call(od, "GET", f"/api/projects/{_quote_segment(project_id)}"),
                _json_call(
                    od, "GET", f"/api/projects/{_quote_segment(project_id)}/files"
                ),
            )
            project = _clip_project(project_response.get("project"), "project")
            files = files_response.get("files")
            if not isinstance(files, list):
                raise _upstream_invalid(
                    "Open Design project files response is missing its files list"
                )
            for entry in files:
                if (
                    isinstance(entry, dict)
                    and isinstance(entry.get("name"), str)
                    and entry.get("type") != "dir"
                ):
                    used.add(entry["name"])

        stem = "index" if created else "clip"
        page_name = _next_file_name(used, stem, ".html")
        if clip.html is None:
            page = _reference_page(clip.title, clip.url, clip.selection_html)
        else:
            page = _reference_comment(clip.title, clip.url) + clip.html
        await _upload_project_file(
            od, project_id, page_name, page.encode("utf-8"), "text/html; charset=utf-8"
        )

        if clip.selection_html is not None:
            selection_name = _next_file_name(
                used,
                "selection" if created else "clip-selection",
                ".html",
            )
            selection = _reference_comment(clip.title, clip.url) + clip.selection_html
            await _upload_project_file(
                od,
                project_id,
                selection_name,
                selection.encode("utf-8"),
                "text/html; charset=utf-8",
            )

        if clip.screenshot_png is not None:
            screenshot_name = _next_file_name(
                used,
                "screenshot" if created else "clip-screenshot",
                ".png",
            )
            await _upload_project_file(
                od, project_id, screenshot_name, clip.screenshot_png, "image/png"
            )

        return _json_response({"project": project}, od=od)
    except BaseException:
        if created:
            try:
                await _json_call(
                    od, "DELETE", f"/api/projects/{_quote_segment(project_id)}"
                )
            except Exception as exc:  # noqa: BLE001 - rollback must not mask the upload failure
                logger.warning("clip rollback failed: %s", type(exc).__name__)
        raise


async def _handle_clip(request: Request) -> Response:
    od = _od(request)
    data = await _request_json(request, required=True)
    clip = _parse_clip(data)
    if clip.target.as_brand:
        return await _clip_as_brand(od, clip)
    return await _clip_to_project(od, clip)


async def _handle_extract_brand(request: Request) -> Response:
    od = _od(request)
    data = await _request_json(request, required=True)
    name = data.get("name")
    if not isinstance(name, str) or not " ".join(name.split()).strip():
        raise _bad_request("name is required")
    name = " ".join(name.split())[:200]
    url = _optional_http_url(data.get("url"), "url")
    html = _optional_html(data.get("html"), "html")
    if url is None and html is None:
        raise _bad_request("extractBrand requires url or html")

    created = await _json_call(
        od,
        "POST",
        "/api/brands",
        {"url": url, "description": name}
        if url is not None
        else {"designMd": f"# {name}\n", "description": name},
    )
    if html is None:
        return _json_response(created, od=od)
    brand_id = _require_id(created, "brand extraction")
    finalized = await _json_call(
        od,
        "POST",
        f"/api/brands/{_quote_segment(brand_id)}/extract-from-html",
        {"html": html, **({"baseUrl": url} if url is not None else {})},
    )
    return _json_response(finalized, od=od)


_DESIGN_SYSTEM_IMPORTS = {
    "github": "/api/design-systems/import/github",
    "local": "/api/design-systems/import/local",
    "shadcn": "/api/design-systems/import/shadcn",
}


def _is_host_absolute_path(value: Any) -> bool:
    """A single-slash absolute host path the daemon can open as a local folder.

    A leading ``//`` or any backslash is refused: a Windows daemon reads those
    as network shares (``\\\\server\\share``) rather than a local directory.
    """
    return (
        isinstance(value, str)
        and value.startswith("/")
        and not value.startswith("//")
        and "\\" not in value
        and not _CONTROL.search(value)
        and len(value) <= 4096
    )


async def _handle_design_system_import(request: Request) -> Response:
    od = _od(request)
    data = await _request_json(request, required=True)
    source = data.get("source")
    if not isinstance(source, str) or source not in _DESIGN_SYSTEM_IMPORTS:
        raise _bad_request(
            f"design-system source must be one of {', '.join(_DESIGN_SYSTEM_IMPORTS)}"
        )
    forwarded = dict(data)
    forwarded.pop("source", None)
    if source == "github":
        if forwarded.get("branch") is None and isinstance(forwarded.get("ref"), str):
            forwarded["branch"] = forwarded["ref"]
        forwarded.pop("ref", None)
    elif source == "local":
        local_path = forwarded.get("baseDir")
        if local_path is None:
            local_path = forwarded.get("path")
        if local_path is None:
            local_path = forwarded.get("localPath")
        if not _is_host_absolute_path(local_path):
            raise _bad_request(
                "design-system local import requires an absolute baseDir path"
            )
        forwarded["baseDir"] = local_path
        forwarded.pop("path", None)
        forwarded.pop("localPath", None)
    payload = await _json_call(od, "POST", _DESIGN_SYSTEM_IMPORTS[source], forwarded)
    return _json_response(payload, od=od)


async def _handle_import_folder(request: Request) -> Response:
    od = _od(request)
    data = await _request_json(request, required=True)
    base_dir = data.get("baseDir")
    if base_dir is None:
        base_dir = data.get("path")
    if not _is_host_absolute_path(base_dir):
        raise _bad_request("folder import requires an absolute baseDir or path")
    forwarded = dict(data)
    forwarded["baseDir"] = base_dir
    forwarded.pop("path", None)
    payload = await _json_call(od, "POST", "/api/import/folder", forwarded)
    return _json_response(payload, od=od)


async def _run_od_job(od: OpenDesign, coroutine: Any) -> Any:
    """Await one job coroutine and close the job loop's shared daemon client."""
    try:
        return await coroutine
    finally:
        await od.aclose()


async def _spool_zip(request: Request) -> Path:
    declared = _declared_length(request)
    if declared is not None and declared > _MAX_ZIP_BYTES:
        raise GatewayError(
            "payload_too_large",
            f"Request body exceeds {_MAX_ZIP_BYTES // (1024 * 1024)} MiB",
            retryable=False,
            status=413,
        )
    content_type = (
        (request.headers.get("content-type") or "").split(";", 1)[0].strip().lower()
    )
    if content_type and content_type not in _ZIP_CONTENT_TYPES:
        raise _bad_request("Expected a ZIP request body")

    data_dir = Path(request.app.state.data_dir)
    temporary = data_dir / "tmp"
    temporary.mkdir(parents=True, exist_ok=True)
    handle, name = tempfile.mkstemp(prefix="od-import-", suffix=".zip", dir=temporary)
    destination = Path(name)
    total = 0
    try:
        with os.fdopen(handle, "wb") as file:
            async for chunk in request.stream():
                total += len(chunk)
                if total > _MAX_ZIP_BYTES:
                    raise GatewayError(
                        "payload_too_large",
                        f"Request body exceeds {_MAX_ZIP_BYTES // (1024 * 1024)} MiB",
                        retryable=False,
                        status=413,
                    )
                await run_in_threadpool(file.write, chunk)
        if total == 0:
            raise _bad_request("Claude Design ZIP file required")
        return destination
    except BaseException:
        destination.unlink(missing_ok=True)
        raise


async def _handle_import_claude_design(request: Request) -> Response:
    od = _od(request)
    temporary = await _spool_zip(request)
    try:
        status_code, headers, body = await od.upload(
            "/api/import/claude-design",
            file_field="file",
            file_name="claude-design.zip",
            mime="application/zip",
            file_path=temporary,
            timeout=_UPLOAD_TIMEOUT,
        )
    finally:
        temporary.unlink(missing_ok=True)
    return await _render_json(od, status_code, headers, body)


async def _handle_critique(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    data = await _request_json(request, required=True)
    file_name = data.get("fileName")
    if file_name is not None:
        file_name = _project_relative_path(file_name)
    message = data.get("message")
    brief = " ".join(message.split())[:2000] if isinstance(message, str) else ""
    noticeable = (
        f'the artifact "{file_name}"'
        if file_name is not None
        else "this project's current artifact"
    )
    focus = f" Focus: {brief}" if brief else ""
    critique = (
        f"Run a 5-dimension design critique on {noticeable}: score philosophy, hierarchy, "
        "detail, functionality, and innovation; cite evidence and report Keep / Fix / Quick-wins."
        f"{focus}"
    )
    forwarded = {key: data[key] for key in _CRITIQUE_FIELDS if key in data}
    payload = await _json_call(
        od,
        "POST",
        "/api/runs",
        {"projectId": project_id, "message": critique, **forwarded},
    )
    return _json_response(payload, od=od)


async def _handle_prompt_template(request: Request) -> Response:
    """Serve one prompt preset from the daemon's ``:surface/:id`` detail route.

    The gateway route carries a single id, so the two documented surfaces are
    probed in order; a template is filed under exactly one of them.
    """
    od = _od(request)
    template_id = _safe_id(request.path_params.get("id"))
    encoded = _quote_segment(template_id)
    try:
        payload = await _json_call(od, "GET", f"/api/prompt-templates/image/{encoded}")
    except GatewayError as error:
        if error.body.get("code") != "not_found":
            raise
        payload = await _json_call(od, "GET", f"/api/prompt-templates/video/{encoded}")
    return _json_response(payload, od=od)


# ── Multipart project workspace routes ──────────────────────────────────────


@dataclass
class _SpooledFile:
    field: str
    filename: str
    content_type: str
    path: Path
    size: int


@dataclass
class _MultipartResult:
    fields: dict[str, str]
    files: dict[str, list[_SpooledFile]]

    def cleanup(self) -> None:
        for parts in self.files.values():
            for part in parts:
                part.path.unlink(missing_ok=True)


def _upload_filename(raw: str | None, fallback: str = "file") -> str:
    if not raw:
        return fallback
    name = raw.replace("\\", "/").rsplit("/", 1)[-1].strip()
    if not name:
        return fallback
    if _CONTROL.search(name) or len(name) > 512:
        raise _bad_request("multipart filename is invalid")
    return name


class _MultipartReceiver:
    """Spool one bounded multipart form into ``<data_dir>/tmp``."""

    def __init__(
        self,
        tmp_dir: Path,
        *,
        text_fields: dict[str, int],
        file_fields: dict[str, tuple[int, int]],
        max_total: int,
        max_parts: int,
    ) -> None:
        self.tmp_dir = tmp_dir
        self.text_fields = text_fields
        self.file_fields = file_fields
        self.max_total = max_total
        self.max_parts = max_parts
        self.parts = 0
        self.total = 0
        self.fields: dict[str, str] = {}
        self.files: dict[str, list[_SpooledFile]] = {}
        self._created: list[Path] = []
        self._headers: list[tuple[str, str]] = []
        self._header_name = bytearray()
        self._header_value = bytearray()
        self._header_bytes = 0
        self._field_kind: str | None = None
        self._field_name: str | None = None
        self._field_filename: str | None = None
        self._field_mime = "application/octet-stream"
        self._field_value: bytearray | None = None
        self._field_limit = 0
        self._file_handle: Any = None
        self._file_path: Path | None = None
        self._file_size = 0
        self._file_limit = 0
        self._ended = False

    def callbacks(self) -> dict[str, Callable[..., None]]:
        return {
            "on_part_begin": self._part_begin,
            "on_header_field": self._header_field,
            "on_header_value": self._header_value_cb,
            "on_header_end": self._header_end,
            "on_headers_finished": self._headers_finished,
            "on_part_data": self._part_data,
            "on_part_end": self._part_end,
            "on_end": self._end,
        }

    def _part_begin(self) -> None:
        self.parts += 1
        if self.parts > self.max_parts:
            raise _bad_request("multipart form has too many parts")
        self._headers = []
        self._header_name.clear()
        self._header_value.clear()
        self._header_bytes = 0
        self._field_kind = None
        self._field_name = None
        self._field_filename = None
        self._field_mime = "application/octet-stream"
        self._field_value = None

    def _header_field(self, data: bytes, start: int, end: int) -> None:
        self._header_bytes += end - start
        if self._header_bytes > 8 * 1024:
            raise _bad_request("multipart headers are too large")
        self._header_name.extend(data[start:end])

    def _header_value_cb(self, data: bytes, start: int, end: int) -> None:
        self._header_bytes += end - start
        if self._header_bytes > 8 * 1024:
            raise _bad_request("multipart headers are too large")
        self._header_value.extend(data[start:end])

    def _header_end(self) -> None:
        name = self._header_name.decode("latin-1").strip().lower()
        value = self._header_value.decode("latin-1").strip()
        if name:
            self._headers.append((name, value))
        self._header_name.clear()
        self._header_value.clear()

    def _headers_finished(self) -> None:
        if len(self._headers) > 16:
            raise _bad_request("too many multipart headers")
        disposition = next(
            (value for name, value in self._headers if name == "content-disposition"),
            None,
        )
        if disposition is None:
            raise _bad_request("multipart part has no content-disposition")
        try:
            kind, params = parse_options_header(disposition)
        except (ValueError, TypeError):
            raise _bad_request("malformed multipart content-disposition") from None
        if isinstance(kind, bytes):
            kind = kind.decode("latin-1")
        if kind.lower() != "form-data":
            raise _bad_request("multipart parts must be form-data")
        raw_field = params.get(b"name")
        if raw_field is None:
            raise _bad_request("multipart part has no name")
        field_name = raw_field.decode("utf-8", "replace")
        raw_filename = params.get(b"filename")
        if raw_filename is not None:
            if len(raw_filename) > 1024:
                raise _bad_request("multipart filename is too long")
            filename = _upload_filename(raw_filename.decode("utf-8", "replace"))
        else:
            filename = None
        content_type = next(
            (value for name, value in self._headers if name == "content-type"), None
        )
        if field_name in self.file_fields:
            if filename is None:
                raise _bad_request("multipart file part has no filename")
            max_files, max_bytes = self.file_fields[field_name]
            existing = self.files.get(field_name, [])
            if len(existing) >= max_files:
                raise _bad_request(
                    f"multipart form accepts at most {max_files} file(s) for {field_name}"
                )
            descriptor, temporary = tempfile.mkstemp(
                dir=self.tmp_dir, prefix="od-upload-", suffix=".part"
            )
            path = Path(temporary)
            self._created.append(path)
            try:
                os.fchmod(descriptor, 0o600)
                handle = os.fdopen(descriptor, "wb", buffering=1024 * 1024)
            except BaseException:
                os.close(descriptor)
                path.unlink(missing_ok=True)
                raise
            self._field_kind = "file"
            self._field_name = field_name
            self._field_filename = filename
            self._field_mime = content_type or "application/octet-stream"
            self._file_handle = handle
            self._file_path = path
            self._file_size = 0
            self._file_limit = max_bytes
            return
        if field_name in self.text_fields:
            if filename is not None:
                raise _bad_request("unexpected file part in multipart form")
            if field_name in self.fields:
                raise _bad_request(
                    f"multipart field {field_name} is duplicated"
                )
            self._field_kind = "text"
            self._field_name = field_name
            self._field_value = bytearray()
            self._field_limit = self.text_fields[field_name] * 4 + 64
            return
        raise _unknown_fields_error("multipart form", [field_name[:64]])

    def _part_data(self, data: bytes, start: int, end: int) -> None:
        length = end - start
        if length <= 0:
            return
        if self._file_handle is not None:
            if self._file_size + length > self._file_limit:
                raise GatewayError(
                    "payload_too_large",
                    "uploaded file exceeds the size limit",
                    retryable=False,
                    status=413,
                )
            self.total += length
            if self.total > self.max_total:
                raise GatewayError(
                    "payload_too_large",
                    "multipart request body is too large",
                    retryable=False,
                    status=413,
                )
            self._file_handle.write(memoryview(data)[start:end])
            self._file_size += length
            return
        if self._field_value is not None:
            if len(self._field_value) + length > self._field_limit:
                raise _bad_request("multipart text field is too large")
            self._field_value.extend(data[start:end])

    def _part_end(self) -> None:
        if self._file_handle is not None:
            self._file_handle.close()
            self._file_handle = None
        if self._field_kind == "file" and self._field_path() is not None:
            assert self._field_name is not None
            assert self._field_filename is not None
            assert self._file_path is not None
            self.files.setdefault(self._field_name, []).append(
                _SpooledFile(
                    field=self._field_name,
                    filename=self._field_filename,
                    content_type=self._field_mime,
                    path=self._file_path,
                    size=self._file_size,
                )
            )
            self._file_path = None
        elif self._field_kind == "text" and self._field_value is not None:
            assert self._field_name is not None
            try:
                text = bytes(self._field_value).decode("utf-8")
            except UnicodeDecodeError:
                raise _bad_request("multipart text field is not valid UTF-8") from None
            if len(text) > self.text_fields[self._field_name]:
                raise _bad_request("multipart text field is too large")
            self.fields[self._field_name] = text
        self._field_kind = None
        self._field_name = None
        self._field_value = None
        self._file_size = 0

    def _field_path(self) -> Path | None:
        return self._file_path

    def _end(self) -> None:
        self._ended = True

    def abort(self) -> None:
        if self._file_handle is not None:
            try:
                self._file_handle.close()
            except OSError:
                pass
            self._file_handle = None
        for path in self._created:
            path.unlink(missing_ok=True)
        self._created.clear()


def _is_multipart_request(request: Request) -> bool:
    content_type = request.headers.get("content-type") or ""
    return content_type.split(";", 1)[0].strip().lower() == "multipart/form-data"


async def _parse_multipart(
    request: Request,
    *,
    text_fields: dict[str, int],
    file_fields: dict[str, tuple[int, int]],
    max_total: int,
    max_parts: int = _MULTIPART_MAX_PARTS,
) -> _MultipartResult:
    content_type = request.headers.get("content-type")
    if not content_type:
        raise _bad_request("multipart/form-data body is required")
    try:
        media_type, params = parse_options_header(content_type)
    except (ValueError, TypeError):
        raise _bad_request("malformed Content-Type header") from None
    if isinstance(media_type, bytes):
        media_type = media_type.decode("latin-1")
    if media_type.lower() != "multipart/form-data":
        raise _bad_request("multipart/form-data body is required")
    boundary = params.get(b"boundary")
    if not boundary or len(boundary) > 200:
        raise _bad_request("multipart boundary is missing")
    declared = _declared_length(request)
    if declared is not None and declared > max_total:
        raise GatewayError(
            "payload_too_large",
            "multipart request body is too large",
            retryable=False,
            status=413,
        )
    tmp_dir = Path(request.app.state.data_dir) / "tmp"
    tmp_dir.mkdir(parents=True, exist_ok=True)
    receiver = _MultipartReceiver(
        tmp_dir,
        text_fields=text_fields,
        file_fields=file_fields,
        max_total=max_total,
        max_parts=max_parts,
    )
    try:
        parser = MultipartParser(
            boundary,
            receiver.callbacks(),
            max_header_count=16,
            max_header_size=8 * 1024,
        )
    except ValueError:
        raise _bad_request("invalid multipart boundary") from None
    batch = bytearray()
    total = 0
    try:
        async for chunk in request.stream():
            if not chunk:
                continue
            total += len(chunk)
            if total > max_total:
                raise GatewayError(
                    "payload_too_large",
                    "multipart request body is too large",
                    retryable=False,
                    status=413,
                )
            batch.extend(chunk)
            if len(batch) >= _MULTIPART_BATCH_BYTES:
                payload = bytes(batch)
                batch.clear()
                await run_in_threadpool(parser.write, payload)
        if batch:
            await run_in_threadpool(parser.write, bytes(batch))
            batch.clear()
        await run_in_threadpool(parser.finalize)
    except GatewayError:
        receiver.abort()
        raise
    except (MultipartParseError, ValueError):
        receiver.abort()
        raise _bad_request("malformed multipart body") from None
    except BaseException:
        receiver.abort()
        raise
    if not receiver._ended:
        receiver.abort()
        raise _bad_request("incomplete multipart body")
    return _MultipartResult(receiver.fields, receiver.files)


async def _handle_project_file_create(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    _filtered_query(request, "projectFileCreate")
    path = f"/api/projects/{_quote_segment(project_id)}/files"
    if _is_multipart_request(request):
        result = await _parse_multipart(
            request,
            text_fields={
                "name": 1024,
                "versionSource": 16,
                "source": 16,
                "versionPrompt": 16384,
                "versionLabel": 512,
                "parentVersionId": 128,
            },
            file_fields={"file": (1, _MAX_SINGLE_FILE_BYTES)},
            max_total=_MAX_SINGLE_FILE_BYTES + 256 * 1024,
            max_parts=8,
        )
        try:
            fields: list[tuple[str, str]] = []
            if "name" in result.fields:
                fields.append(("name", _project_relative_path(result.fields["name"])))
            for key in ("versionSource", "source"):
                if key in result.fields:
                    value = result.fields[key]
                    if value not in _FILE_VERSION_SOURCES:
                        raise _bad_request(
                            "project file version source must be one of ai, manual, restore"
                        )
                    fields.append((key, value))
            if "versionPrompt" in result.fields:
                fields.append(("versionPrompt", result.fields["versionPrompt"]))
            if "versionLabel" in result.fields:
                fields.append(("versionLabel", result.fields["versionLabel"]))
            if "parentVersionId" in result.fields:
                fields.append(
                    ("parentVersionId", _version_id(result.fields["parentVersionId"]))
                )
            parts = result.files.get("file") or []
            if len(parts) != 1:
                raise _bad_request("multipart file field is required")
            part = parts[0]
            status_code, headers, body = await od.upload_many(
                path,
                fields=fields,
                files=[
                    (
                        "file",
                        part.filename,
                        _safe_mime(part.content_type),
                        None,
                        part.path,
                    )
                ],
                timeout=_UPLOAD_TIMEOUT,
            )
        finally:
            result.cleanup()
    else:
        payload = _validate_project_file_create(await _request_json(request, required=True))
        status_code, headers, body = await od.call("POST", path, body=payload)
    return await _render_json(od, status_code, headers, body)


async def _handle_project_upload(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    _filtered_query(request, "projectUpload")
    if not _is_multipart_request(request):
        raise _bad_request("multipart/form-data body is required")
    result = await _parse_multipart(
        request,
        text_fields={"dir": 1024},
        file_fields={"files": (12, _MAX_PROJECT_UPLOAD_FILE_BYTES)},
        max_total=_MAX_PROJECT_UPLOAD_TOTAL_BYTES,
        max_parts=16,
    )
    try:
        fields: list[tuple[str, str]] = []
        if "dir" in result.fields:
            fields.append(("dir", _project_relative_path(result.fields["dir"])))
        parts = result.files.get("files") or []
        if not parts:
            raise _bad_request("multipart files field is required")
        status_code, headers, body = await od.upload_many(
            f"/api/projects/{_quote_segment(project_id)}/upload",
            fields=fields,
            files=[
                (
                    "files",
                    part.filename,
                    _safe_mime(part.content_type),
                    None,
                    part.path,
                )
                for part in parts
            ],
            timeout=_UPLOAD_TIMEOUT,
        )
    finally:
        result.cleanup()
    return await _render_json(od, status_code, headers, body)


async def _handle_archive_batch(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    _filtered_query(request, "archiveBatch")
    data = await _request_json(request, required=True)
    payload = _validate_archive_batch(data)
    stream = await od.open(
        "POST",
        f"/api/projects/{_quote_segment(project_id)}/archive/batch",
        body=payload,
        accept="*/*",
        timeout=_EXPORT_TIMEOUT,
    )
    return await _raw_response(stream, sandbox=False, limit=_MAX_EXPORT_BYTES)


def _prefers_ndjson(accept: str | None) -> bool:
    if not accept:
        return False
    best: tuple[float, int, str] | None = None
    for index, part in enumerate(accept.split(",")):
        token, *params = part.strip().split(";")
        token = token.strip().lower()
        if token not in {"application/json", "application/x-ndjson"}:
            continue
        quality = 1.0
        for param in params:
            name, _, value = param.strip().partition("=")
            if name.strip().lower() == "q":
                try:
                    quality = float(value)
                except ValueError:
                    quality = 0.0
        candidate = (quality, -index, token)
        if best is None or candidate > best:
            best = candidate
    return best is not None and best[2] == "application/x-ndjson" and best[0] > 0


async def _bounded_lines(chunks: AsyncIterator[bytes]) -> AsyncIterator[bytes]:
    """Split an NDJSON body into lines, stopping at the stream or unfinished-record budget."""
    total = 0
    buffer = bytearray()
    async for chunk in chunks:
        total += len(chunk)
        if total > _MAX_MESSAGES_STREAM_BYTES:
            return
        scanned = len(buffer)
        buffer.extend(chunk)
        while (newline := buffer.find(b"\n", scanned)) >= 0:
            line = bytes(buffer[:newline])
            del buffer[: newline + 1]
            scanned = 0
            yield line
        if len(buffer) > _MAX_MESSAGE_RECORD_BYTES:
            return
    if buffer:
        yield bytes(buffer)


async def _handle_conversation_messages(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    conversation_id = _safe_id(request.path_params.get("cid"))
    _filtered_query(request, "conversationMessages")
    if _has_body(request):
        raise _bad_request("Open Design route takes no request body")
    path = (
        f"/api/projects/{_quote_segment(project_id)}/conversations/"
        f"{_quote_segment(conversation_id)}/messages"
    )
    ndjson = _prefers_ndjson(request.headers.get("accept"))
    stream = await od.open(
        "GET",
        path,
        accept="application/x-ndjson" if ndjson else "application/json",
        timeout=_STREAM_TIMEOUT,
    )

    def scrub_messages(payload: Any) -> Any:
        return _scrub_value(
            payload,
            _host_url_pattern(od.daemon_url),
            od._secrets,
            content_fields=_MESSAGE_CONTENT_KEYS,
        )

    content_type = stream.headers.get("content-type", "")
    if content_type.split(";", 1)[0].strip().lower() != "application/x-ndjson":
        try:
            data = await stream.read(_MAX_MESSAGES_JSON_BYTES)
        finally:
            await stream.aclose()
        return await _render_json(
            od, stream.status_code, stream.headers, data, transform=scrub_messages
        )

    def render(line: bytes) -> bytes:
        return _json_bytes(scrub_messages(json.loads(line.decode("utf-8")))) + b"\n"

    async def body() -> AsyncIterator[bytes]:
        """Relay scrubbed records; an oversized or malformed one ends the stream."""
        try:
            async for line in _bounded_lines(stream.iter_bytes()):
                if not line.strip():
                    continue
                if len(line) > _MAX_MESSAGE_RECORD_BYTES:
                    return
                try:
                    if len(line) > _INLINE_JSON_BYTES:
                        record = await run_in_threadpool(render, line)
                    else:
                        record = render(line)
                except (ValueError, UnicodeError):
                    return
                if len(record) > _MAX_MESSAGE_RECORD_BYTES:
                    return
                yield record
        finally:
            await stream.aclose()

    return StreamingResponse(
        body(), status_code=stream.status_code, headers=_response_headers(stream.headers)
    )


def _project_figma_import(payload: Any) -> Any:
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design Figma import response is invalid")
    projected = dict(payload)
    files = projected.get("files")
    if isinstance(files, list) and len(files) > 2000:
        projected["files"] = files[:2000]
    prompt = projected.get("suggestedPrompt")
    if isinstance(prompt, str) and len(prompt) > 16000:
        projected["suggestedPrompt"] = prompt[:16000]
    inventory = projected.get("inventory")
    if isinstance(inventory, dict):
        cleaned = dict(inventory)
        for key, limit in (("warnings", 200), ("colors", 500), ("fonts", 200)):
            value = cleaned.get(key)
            if isinstance(value, list) and len(value) > limit:
                cleaned[key] = value[:limit]
        projected["inventory"] = cleaned
    return projected


async def _handle_figma_import(request: Request) -> Response:
    od = _od(request)
    project_id = _project_id(request)
    _filtered_query(request, "figmaImport")
    if not _is_multipart_request(request):
        raise _bad_request("multipart/form-data body is required")
    result = await _parse_multipart(
        request,
        text_fields={"notes": 8192, "subdir": 1024, "figmaUrl": 2048},
        file_fields={"file": (1, _MAX_FIGMA_BYTES)},
        max_total=_MAX_FIGMA_BYTES + 64 * 1024,
        max_parts=8,
    )
    try:
        figma_url = (result.fields.get("figmaUrl") or "").strip()
        if figma_url:
            raise GatewayError(
                "conflict",
                "Figma URL imports must run through the Figma migration flow; upload a .fig file",
                detail={"daemonCode": "FIGMA_URL_NEEDS_MIGRATION"},
                retryable=False,
                status=409,
            )
        parts = result.files.get("file") or []
        if len(parts) != 1:
            raise _bad_request("multipart file field is required")
        part = parts[0]
        fields: list[tuple[str, str]] = []
        notes = result.fields.get("notes")
        if notes:
            fields.append(("notes", notes))
        status_code, headers, body = await od.upload_many(
            f"/api/projects/{_quote_segment(project_id)}/figma/import",
            fields=fields,
            files=[
                (
                    "file",
                    part.filename,
                    _safe_mime(part.content_type),
                    None,
                    part.path,
                )
            ],
            timeout=_UPLOAD_TIMEOUT,
        )
    finally:
        result.cleanup()
    return await _render_json(
        od,
        status_code,
        headers,
        body,
        transform=lambda payload: _scrub(
            _project_figma_import(payload), od.daemon_url, od._secrets
        ),
    )


# ── Route definitions ───────────────────────────────────────────────────────

#: Straight proxy actions: (method, gateway path, daemon action).
_PROXY_SPECS: tuple[tuple[str, str, str], ...] = (
    ("GET", "/v1/od/agents", "agents"),
    ("GET", "/v1/od/projects", "projects"),
    ("POST", "/v1/od/projects", "createProject"),
    ("GET", "/v1/od/projects/{id}", "project"),
    ("PATCH", "/v1/od/projects/{id}", "updateProject"),
    ("DELETE", "/v1/od/projects/{id}", "deleteProject"),
    ("GET", "/v1/od/projects/{id}/files", "files"),
    ("POST", "/v1/od/projects/{id}/files/rename", "renameProjectFile"),
    ("DELETE", "/v1/od/projects/{id}/files/{name:path}", "deleteProjectFile"),
    ("GET", "/v1/od/projects/{id}/folders", "projectFolders"),
    ("POST", "/v1/od/projects/{id}/folders", "createProjectFolder"),
    ("DELETE", "/v1/od/projects/{id}/folders", "deleteProjectFolder"),
    ("GET", "/v1/od/projects/{id}/conversations", "conversations"),
    ("POST", "/v1/od/projects/{id}/duplicate", "duplicateProject"),
    ("GET", "/v1/od/runs", "runs"),
    ("POST", "/v1/od/runs", "startRun"),
    ("GET", "/v1/od/runs/{id}", "run"),
    ("POST", "/v1/od/runs/{id}/cancel", "cancelRun"),
    ("GET", "/v1/od/projects/{id}/export/manifest", "exportManifest"),
    ("POST", "/v1/od/projects/{id}/deploy/preflight", "deployPreflight"),
    ("POST", "/v1/od/projects/{id}/deploy", "deploy"),
    ("GET", "/v1/od/projects/{id}/deployments", "deployments"),
    ("GET", "/v1/od/design-systems", "designSystems"),
    ("GET", "/v1/od/design-systems/{id}", "designSystem"),
    ("GET", "/v1/od/skills", "skills"),
    ("GET", "/v1/od/skills/{id}", "skill"),
    ("GET", "/v1/od/plugins", "plugins"),
    ("GET", "/v1/od/plugins/{id}", "plugin"),
    ("POST", "/v1/od/plugins/{id}/apply", "applyPlugin"),
    ("POST", "/v1/od/plugins/{id}/uninstall", "uninstallPlugin"),
    ("GET", "/v1/od/templates", "templates"),
    ("GET", "/v1/od/design-templates", "designTemplates"),
    ("GET", "/v1/od/design-templates/{id}", "designTemplate"),
    ("GET", "/v1/od/prompt-templates", "promptTemplates"),
    ("GET", "/v1/od/brands", "brands"),
    ("GET", "/v1/od/brands/{id}", "brand"),
    ("GET", "/v1/od/live-artifacts", "liveArtifacts"),
    ("POST", "/v1/od/live-artifacts/{id}/refresh", "refreshLiveArtifact"),
    ("GET", "/v1/od/media/models", "mediaModels"),
    ("GET", "/v1/od/projects/{id}/media/tasks", "mediaTasks"),
    ("GET", "/v1/od/critique/conformance", "conformance"),
    ("GET", "/v1/od/routines", "routines"),
    ("POST", "/v1/od/routines/{id}/run", "runRoutine"),
    # New Open Design surfaces: literal routes before parameterized ones.
    ("GET", "/v1/od/app-config", "appConfig"),
    ("PUT", "/v1/od/app-config", "updateAppConfig"),
    ("GET", "/v1/od/vela/status", "velaStatus"),
    ("GET", "/v1/od/media/config", "mediaConfig"),
    ("GET", "/v1/od/orbit/status", "orbitStatus"),
    ("GET", "/v1/od/connectors", "connectors"),
    ("GET", "/v1/od/connectors/status", "connectorStatuses"),
    ("GET", "/v1/od/connectors/composio/config", "composioConfig"),
    ("GET", "/v1/od/mcp/servers", "mcpServers"),
    ("GET", "/v1/od/memory", "memories"),
    ("GET", "/v1/od/memory/tree", "memoryTree"),
    ("GET", "/v1/od/marketplaces", "marketplaces"),
    ("GET", "/v1/od/automation-templates", "automationTemplates"),
    ("GET", "/v1/od/automation-proposals", "automationProposals"),
    ("POST", "/v1/od/routines", "createRoutine"),
    ("GET", "/v1/od/memory/{id}", "memory"),
    ("PUT", "/v1/od/memory/{id}", "memory"),
    ("GET", "/v1/od/marketplaces/{id}", "marketplace"),
    ("GET", "/v1/od/marketplaces/{id}/plugins", "marketplacePlugins"),
    ("GET", "/v1/od/automation-templates/{id}", "automationTemplate"),
    ("GET", "/v1/od/automation-proposals/{id}", "automationProposal"),
    ("POST", "/v1/od/automation-proposals/{id}/apply", "applyAutomationProposal"),
    ("POST", "/v1/od/automation-proposals/{id}/reject", "rejectAutomationProposal"),
    ("GET", "/v1/od/routines/{id}", "routine"),
    ("PATCH", "/v1/od/routines/{id}", "updateRoutine"),
    ("DELETE", "/v1/od/routines/{id}", "deleteRoutine"),
    ("GET", "/v1/od/routines/{id}/runs", "routineRuns"),
    # Amendment 19: project file workspace, conversations and run UX surfaces.
    ("GET", "/v1/od/projects/{id}/text-preview/{name:path}", "textPreview"),
    ("GET", "/v1/od/projects/{id}/files/{name:path}/versions", "fileVersions"),
    (
        "GET",
        "/v1/od/projects/{id}/files/{name:path}/versions/{versionId}",
        "fileVersion",
    ),
    (
        "POST",
        "/v1/od/projects/{id}/files/{name:path}/versions/{versionId}/restore",
        "restoreFileVersion",
    ),
    ("GET", "/v1/od/projects/{id}/tabs", "tabs"),
    ("PUT", "/v1/od/projects/{id}/tabs", "updateTabs"),
    ("POST", "/v1/od/projects/{id}/conversations", "createConversation"),
    ("PATCH", "/v1/od/projects/{id}/conversations/{cid}", "updateConversation"),
    ("DELETE", "/v1/od/projects/{id}/conversations/{cid}", "deleteConversation"),
    (
        "PUT",
        "/v1/od/projects/{id}/conversations/{cid}/messages/{mid}",
        "saveMessage",
    ),
    ("POST", "/v1/od/runs/{id}/feedback", "runFeedback"),
    ("POST", "/v1/od/runs/{id}/steer", "steerRun"),
    ("GET", "/v1/od/run-notices", "runNotices"),
    (
        "POST",
        "/v1/od/projects/{id}/critique/{runId}/interrupt",
        "interruptCritique",
    ),
)


def _proxy_endpoint(action: str, method: str) -> Callable[[Request], Any]:
    async def endpoint(request: Request) -> Response:
        return await _handle_proxy(request, action, method)

    endpoint.__name__ = f"od_{action}"
    return endpoint


def _raw_endpoint(action: str) -> Callable[[Request], Any]:
    async def endpoint(request: Request) -> Response:
        return await _handle_raw_proxy(request, action)

    endpoint.__name__ = f"od_{action}"
    return endpoint


def _sse_endpoint(action: str, method: str) -> Callable[[Request], Any]:
    async def endpoint(request: Request) -> Response:
        return await _handle_sse_proxy(request, action, method)

    endpoint.__name__ = f"od_{action}"
    return endpoint


routes: list[Route] = [
    # Composed and literal routes first, so a literal segment never reads as an id.
    Route("/v1/od/status", _handle_status, methods=["GET"]),
    Route(
        "/v1/od/projects/{id}/preview-scope", _handle_preview_scope, methods=["POST"]
    ),
    Route("/v1/od/preview/{scope}/{path:path}", _handle_preview_file, methods=["GET"]),
    Route(
        "/v1/od/projects/{id}/files/{name:path}/preview",
        _handle_file_preview,
        methods=["GET"],
    ),
    Route("/v1/od/projects/{id}/preview-url", _handle_preview_url, methods=["GET"]),
    Route("/v1/od/projects/{id}/export", _handle_export, methods=["POST"]),
    Route("/v1/od/projects/{id}/push", _handle_push, methods=["POST"]),
    Route("/v1/od/projects/{id}/media/generate", _handle_media_generate, methods=["POST"]),
    Route("/v1/od/media/tasks/{id}/wait", _handle_media_wait, methods=["POST"]),
    Route("/v1/od/projects/{id}/critique", _handle_critique, methods=["POST"]),
    Route(
        "/v1/od/design-systems/import", _handle_design_system_import, methods=["POST"]
    ),
    Route(
        "/v1/od/plugins/install",
        _sse_endpoint("installPlugin", "POST"),
        methods=["POST"],
    ),
    Route("/v1/od/brands/extract", _handle_extract_brand, methods=["POST"]),
    Route(
        "/v1/od/import/claude-design", _handle_import_claude_design, methods=["POST"]
    ),
    Route("/v1/od/import/folder", _handle_import_folder, methods=["POST"]),
    Route("/v1/od/clip", _handle_clip, methods=["POST"]),
    Route(
        "/v1/od/runs/{id}/events", _sse_endpoint("runEvents", "GET"), methods=["GET"]
    ),
    Route(
        "/v1/od/design-systems/{id}/preview",
        _raw_endpoint("designSystemPreview"),
        methods=["GET"],
    ),
    Route(
        "/v1/od/design-systems/{id}/showcase",
        _raw_endpoint("designSystemShowcase"),
        methods=["GET"],
    ),
    Route("/v1/od/skills/{id}/example", _raw_endpoint("skillExample"), methods=["GET"]),
    Route(
        "/v1/od/design-templates/{id}/example",
        _raw_endpoint("designTemplateExample"),
        methods=["GET"],
    ),
    # The daemon has no separate prompt-template example asset; its detail
    # payload is the full preset (prompt plus preview media), so /example serves it.
    Route(
        "/v1/od/prompt-templates/{id}/example",
        _handle_prompt_template,
        methods=["GET"],
    ),
    Route(
        "/v1/od/prompt-templates/{id}",
        _handle_prompt_template,
        methods=["GET"],
    ),
    Route(
        "/v1/od/live-artifacts/{id}/preview",
        _raw_endpoint("liveArtifactPreview"),
        methods=["GET"],
    ),
    # Amendment 19: composed/raw/SSE routes before the straight proxy table.
    Route("/v1/od/projects/{id}/files", _handle_project_file_create, methods=["POST"]),
    Route("/v1/od/projects/{id}/upload", _handle_project_upload, methods=["POST"]),
    Route(
        "/v1/od/projects/{id}/archive/batch",
        _handle_archive_batch,
        methods=["POST"],
    ),
    Route(
        "/v1/od/projects/{id}/conversations/{cid}/messages",
        _handle_conversation_messages,
        methods=["GET"],
    ),
    Route(
        "/v1/od/projects/{id}/events",
        _sse_endpoint("projectEvents", "GET"),
        methods=["GET"],
    ),
    Route(
        "/v1/od/projects/{id}/figma/import",
        _handle_figma_import,
        methods=["POST"],
    ),
    *(
        Route(path, _proxy_endpoint(action, method), methods=[method])
        for method, path, action in _PROXY_SPECS
    ),
]

# The raw project-file read shadows nested literal routes, so it is registered last.
routes.append(
    Route(
        "/v1/od/projects/{id}/files/{name:path}",
        _raw_endpoint("projectFile"),
        methods=["GET"],
    )
)
