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
import base64
import binascii
import functools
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

__all__ = ["OpenDesign", "PreviewScopes", "routes"]

logger = logging.getLogger("opdgw.od")


DEFAULT_DAEMON_URL = "http://127.0.0.1:7456"

#: Unauthenticated route prefix for scope-addressed preview files.
PREVIEW_PATH_PREFIX = "/v1/od/preview/"

#: 32 random bytes as base64url: 43 characters, safe in a URL path segment.
_SCOPE_PATTERN = re.compile(r"^[A-Za-z0-9_-]{43}$")

#: One project id / run id / skill id, as constrained by the daemon.
_ID_PATTERN = re.compile(r"^[A-Za-z0-9._-]{1,128}$")
_VERSION_ID_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,128}$")

#: Design-system ids may carry the daemon's ``user:`` namespace prefix.
_DESIGN_SYSTEM_ID_PATTERN = re.compile(r"^[A-Za-z0-9._-]+(?::[A-Za-z0-9._-]+)?$")
_DESIGN_SYSTEM_ID_ACTIONS = frozenset(
    {"designSystem", "designSystemPreview", "designSystemShowcase"}
)

#: Memory entry ids are lowercase slugs; the daemon derives/validates the same shape.
_MEMORY_ID_PATTERN = re.compile(r"^[a-z0-9_]{1,96}$")

#: A project-relative file path may not contain a second encoding layer.
_PERCENT_ESCAPE = re.compile(r"%[0-9a-f]{2}", re.IGNORECASE)

_CONTROL = re.compile(r"[\x00-\x1f\x7f]")

#: JSON uploads carried in one request body (the app-level cap is 1 MiB).
_MAX_CLIP_HTML_BYTES = 16 * 1024 * 1024
_MAX_CLIP_SCREENSHOT_BYTES = 10 * 1024 * 1024
#: Claude Design ZIP uploads.
_MAX_ZIP_BYTES = 100 * 1024 * 1024
#: A daemon JSON response; lists stay well below this.
_MAX_JSON_BYTES = 16 * 1024 * 1024
_MAX_SSE_BYTES = 1024 * 1024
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

#: Feedback reason codes accepted by the daemon (`routes/chat.ts`).
_FEEDBACK_REASON_CODES = frozenset(
    {
        "matched_request",
        "strong_visual",
        "useful_structure",
        "easy_to_continue",
        "followed_design_system",
        "missed_request",
        "weak_visual",
        "could_not_run",
        "too_slow",
        "incomplete_output",
        "hard_to_use",
        "missed_design_system",
        "other",
    }
)
_FEEDBACK_FORBIDDEN_KEYS = ("projectId", "conversationId", "assistantMessageId")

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

#: Daemon JSON fields that carry a host filesystem location; the value is dropped.
_PATH_KEYS = frozenset(
    {
        "basedir",
        "cwd",
        "eventslogpath",
        "fspath",
        "localpath",
        "resolveddir",
        "resolvedsource",
        "rootdir",
        "skillroot",
    }
)

#: Credential-bearing fields, matched on the normalized key, plus a suffix rule for
#: the camelCase forms (``accessToken``, ``clientSecret``, ``x-api-key``, …).
_SECRET_KEYS = frozenset(
    {
        "authorization",
        "bearer",
        "cookie",
        "cookies",
        "credential",
        "credentials",
        "tooltokenexpiresat",
    }
)
_SECRET_KEY_RE = re.compile(
    r"(?:apikey|secretkey|privatekey|accesskey|token|secret|password|passwd)$"
)

#: Absolute host paths: any value that contains one is redacted in place.
_HOST_PATH_RE = re.compile(
    r"(?<![\w./-])/(?:home|root|tmp|var|mnt|srv|opt|usr|etc|fast|Users)(?:/[\w.@%+-]+)+"
)

_REDACTED = "[redacted]"

#: Credential-shaped query parameters redacted inside projected URLs.
_URL_SECRET_PARAMS = frozenset(
    {
        "accesstoken",
        "apikey",
        "auth",
        "authorization",
        "code",
        "idtoken",
        "key",
        "password",
        "passwd",
        "refreshtoken",
        "secret",
        "sig",
        "signature",
        "state",
        "token",
    }
)


_NON_ALNUM_RE = re.compile(r"[^a-z0-9]")


def _normalized_key(key: str) -> str:
    lower = key.lower()
    if lower.isascii() and lower.isalnum():
        return lower
    return _NON_ALNUM_RE.sub("", lower)


def _is_secret_query_key(key: str) -> bool:
    normalized = _normalized_key(key)
    return normalized in _URL_SECRET_PARAMS or normalized.endswith(
        ("token", "secret", "password", "passwd", "apikey")
    )


def _scrub_url(value: Any) -> Any:
    """Drop URL userinfo and redact credential-shaped query values."""
    if not isinstance(value, str) or not value:
        return value
    if _CONTROL.search(value):
        return _REDACTED
    try:
        parts = urllib.parse.urlsplit(value)
        port = parts.port
    except ValueError:
        return _REDACTED
    if parts.scheme not in {"http", "https"} or not parts.netloc:
        return _REDACTED
    host = parts.hostname or ""
    if not host:
        return _REDACTED
    if ":" in host and not host.startswith("["):
        host = f"[{host}]"
    netloc = host + (f":{port}" if port is not None else "")
    query = parts.query
    if query:
        pairs = urllib.parse.parse_qsl(query, keep_blank_values=True)
        query = urllib.parse.urlencode(
            [
                (
                    key,
                    _REDACTED if _is_secret_query_key(key) else val,
                )
                for key, val in pairs
            ],
            safe="[]",
        )
    return urllib.parse.urlunsplit(
        (parts.scheme, netloc, parts.path, query, parts.fragment)
    )


@functools.lru_cache(maxsize=64)
def _host_url_pattern(host: str | None) -> re.Pattern[str] | None:
    """Match daemon-host URLs that expose the daemon's own API or static-file paths."""
    if not host:
        return None
    netloc = urllib.parse.urlsplit(host).netloc
    if not netloc:
        return None
    return re.compile(
        r"(?:https?://)?" + re.escape(netloc) + r"/(?:api|home)/[^\s\"'<>]*"
    )


def _basic_credential(token: str) -> str:
    """The ``Basic`` credential the gateway sends to the media-task wait route."""
    return base64.b64encode(f"open-design:{token}".encode()).decode()


def _token_secrets(token: str | None) -> tuple[str, ...]:
    """Exact credential strings the gateway sends upstream for this token."""
    return (_basic_credential(token), token) if token else ()


def _scrub_value(
    value: Any,
    url_pattern: re.Pattern[str] | None,
    secrets: tuple[str, ...] = (),
    *,
    preserve_paths: bool = False,
    content_fields: frozenset[str] = frozenset(),
) -> Any:
    """Scrub one JSON value; content fields keep path-like prose intact.

    ``preserve_paths`` skips the generic absolute-host-path rewrite for string
    values inside an explicitly content-bearing field (message content, events,
    text previews, file version contents) while still removing gateway
    credentials, daemon-host URLs, path keys and credential-shaped keys.
    """
    if isinstance(value, dict):
        done_key_event = value.get("kind") == "done_key" or value.get("type") == "done_key"
        cleaned: dict[str, Any] = {}
        for raw_key, item in value.items():
            if not isinstance(raw_key, str):
                continue
            key = _normalized_key(raw_key)
            if key in _PATH_KEYS:
                continue
            if key in _SECRET_KEYS or _SECRET_KEY_RE.search(key):
                cleaned[raw_key] = _REDACTED if isinstance(item, str) else None
                continue
            if done_key_event and key == "key":
                cleaned[raw_key] = _REDACTED if isinstance(item, str) else None
                continue
            if key == "donekey":
                if isinstance(item, dict):
                    nested = _scrub_value(
                        item,
                        url_pattern,
                        secrets,
                        preserve_paths=preserve_paths,
                        content_fields=content_fields,
                    )
                    if isinstance(nested, dict) and "key" in nested:
                        nested["key"] = _REDACTED
                    cleaned[raw_key] = nested
                elif isinstance(item, str):
                    cleaned[raw_key] = _REDACTED
                continue
            cleaned[raw_key] = _scrub_value(
                item,
                url_pattern,
                secrets,
                preserve_paths=preserve_paths or key in content_fields,
                content_fields=content_fields,
            )
        return cleaned
    if isinstance(value, list):
        return [
            _scrub_value(
                item,
                url_pattern,
                secrets,
                preserve_paths=preserve_paths,
                content_fields=content_fields,
            )
            for item in value
        ]
    if isinstance(value, str):
        text = value
        # Only the exact credentials the gateway sends: a pattern would also
        # rewrite ordinary design text such as "Basic layout".
        for secret in secrets:
            text = text.replace(secret, _REDACTED)
        if url_pattern is not None:
            text = url_pattern.sub(_REDACTED, text)
        if preserve_paths:
            return text
        return _HOST_PATH_RE.sub(_REDACTED, text)
    return value


_MESSAGE_CONTENT_KEYS = frozenset({"content", "events"})
_RESPONSE_CONTENT_KEYS: dict[str, frozenset[str]] = {
    "textPreview": frozenset({"text"}),
    "fileVersion": frozenset({"content"}),
    "saveMessage": _MESSAGE_CONTENT_KEYS,
}


def _scrub_od_payload(payload: Any, action: str, od: OpenDesign) -> Any:
    """Scrub a proxied response, keeping legitimate path-like prose in content fields."""
    content_fields = _RESPONSE_CONTENT_KEYS.get(action)
    if content_fields is None:
        return _scrub(payload, od.daemon_url, od._secrets)
    return _scrub_value(
        payload,
        _host_url_pattern(od.daemon_url),
        od._secrets,
        content_fields=content_fields,
    )


def _scrub(
    payload: Any, host: str | None = None, secrets: tuple[str, ...] = ()
) -> Any:
    """Strip host paths and credentials from one daemon JSON value.

    Ids, types, statuses, artifact names and relative file names are preserved;
    only the listed path keys, credential fields, ``done_key`` identities,
    absolute host paths / daemon-host URLs and the exact daemon credentials in
    ``secrets`` (see :func:`_token_secrets`) inside string values are removed or
    redacted.
    """
    return _scrub_value(payload, _host_url_pattern(host), secrets)


# ── Upstream errors ─────────────────────────────────────────────────────────


_AUTH_HEADER_RE = re.compile(r"\b(Bearer|Basic)\s+\S+", re.IGNORECASE)
_SECRET_ASSIGN_RE = re.compile(
    r"\b(token|api[_-]?key|secret|password)\b\s*[:=]\s*[^\s,;]+", re.IGNORECASE
)
_JSON_SECRET_RE = re.compile(r'("(?:key|token|secret)"\s*:\s*")[^"]+(")')
_FILE_URL_RE = re.compile(r"\bfile://[^\s\"']+", re.IGNORECASE)
_WIN_PATH_RE = re.compile(r"\b[A-Za-z]:\\[^\s\"']+")
_TILDE_PATH_RE = re.compile(r"~/[^\s\"']*")
_POSIX_PATH_RE = re.compile(r"/(?:[A-Za-z0-9._@%+~-]+/)+[A-Za-z0-9._@%+~-]*")


def _sanitize_message(
    message: str, token: str | None = None, host: str | None = None
) -> str:
    """Remove credentials, control characters and host paths from an error text."""
    text = _CONTROL.sub(" ", message)
    if token:
        text = text.replace(token, "[redacted]")
    text = _AUTH_HEADER_RE.sub(r"\1 [redacted]", text)
    text = _SECRET_ASSIGN_RE.sub(r"\1=[redacted]", text)
    text = _JSON_SECRET_RE.sub(r"\1[redacted]\2", text)
    text = _FILE_URL_RE.sub("[path]", text)
    text = _WIN_PATH_RE.sub("[path]", text)
    text = _TILDE_PATH_RE.sub("[path]", text)
    text = _POSIX_PATH_RE.sub("[path]", text)
    if host:
        pattern = _host_url_pattern(host)
        if pattern is not None:
            text = pattern.sub(_REDACTED, text)
    text = " ".join(text.split())
    if not text:
        return "Open Design request failed"
    return text[:200]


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


def _bad_request(message: str) -> GatewayError:
    return GatewayError("invalid_request", message, retryable=False, status=400)


def _not_found(message: str = "Unknown Open Design route") -> GatewayError:
    return GatewayError("not_found", message, retryable=False, status=404)


def _upstream_invalid(message: str) -> GatewayError:
    return GatewayError("upstream_error", message, retryable=True, status=502)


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


def _scrubbed_json_bytes(data: bytes, od: OpenDesign) -> bytes:
    """Re-serialize a daemon JSON body with host paths and credentials removed."""
    if not data:
        return b""
    return _json_bytes(_scrub(_decode_json_body(data), od.daemon_url, od._secrets))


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


def _json_headers(extra: dict[str, str] | None = None) -> dict[str, str]:
    headers = dict(_SECURITY_HEADERS)
    if extra:
        headers.update(extra)
    return headers


def _json_response(
    payload: Any, *, status_code: int = 200, od: OpenDesign | None = None
) -> JSONResponse:
    if od is not None:
        payload = _scrub(payload, od.daemon_url, od._secrets)
    return JSONResponse(payload, status_code=status_code, headers=_json_headers())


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


def _safe_id(
    value: Any, *, action: str | None = None, allow_colon: bool = False
) -> str:
    if action in _DESIGN_SYSTEM_ID_ACTIONS:
        allow_colon = True
    pattern = _DESIGN_SYSTEM_ID_PATTERN if allow_colon else _ID_PATTERN
    if (
        not isinstance(value, str)
        or not 1 <= len(value) <= 128
        or any(part.strip(".") == "" for part in value.split(":"))
        or not pattern.fullmatch(value)
    ):
        raise _bad_request("Open Design id is missing or invalid")
    if action is not None and (action, value.lower()) in _RESERVED_PARAMS:
        raise _not_found()
    return value


def _memory_id(value: Any, *, action: str = "memory") -> str:
    if not isinstance(value, str) or not _MEMORY_ID_PATTERN.fullmatch(value):
        raise _bad_request("Open Design memory id is missing or invalid")
    if (action, value.lower()) in _RESERVED_PARAMS:
        raise _not_found()
    return value


def _is_project_relative_path(value: Any) -> bool:
    if (
        not isinstance(value, str)
        or not value
        or not value.strip()
        or len(value) > 1024
        or value.startswith("/")
        or re.match(r"^[a-zA-Z]:", value)
        or "\\" in value
        or _CONTROL.search(value)
    ):
        return False
    for segment in value.split("/"):
        if not segment or segment in {".", ".."}:
            return False
        if _PERCENT_ESCAPE.search(segment):
            return False
    return True


def _project_relative_path(value: Any) -> str:
    if not _is_project_relative_path(value):
        raise _bad_request(
            'Open Design file name must be a project-relative path without "." or ".." segments'
        )
    return value


def _quote_segment(value: str) -> str:
    return urllib.parse.quote(value, safe="")


def _quote_path(value: str) -> str:
    return "/".join(_quote_segment(segment) for segment in value.split("/"))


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
        stream = await self.open(
            "GET",
            path,
            accept="application/json",
            timeout=_STATUS_TIMEOUT,
        )
        try:
            data = await stream.read(_MAX_JSON_BYTES)
        finally:
            await stream.aclose()
        try:
            return json.loads(data.decode("utf-8"))
        except (ValueError, UnicodeError):
            raise _upstream_invalid("Open Design daemon returned invalid JSON") from None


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

#: Parameterized routes whose literal value is a different daemon route.
_RESERVED_PARAMS: set[tuple[str, str]] = {
    ("plugin", "events"),
    ("plugin", "stats"),
    ("plugin", "install"),
    ("run", "active-count"),
    ("brand", "extract"),
    ("designSystem", "import"),
    ("memory", "tree"),
    ("memory", "index"),
    ("memory", "config"),
    ("memory", "extract"),
    ("memory", "events"),
    ("memory", "extractions"),
    ("memory", "verifications"),
    ("memory", "rules"),
    ("memory", "connectors"),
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

#: Template catalogs whose list responses must never carry a prompt or template body.
_TEMPLATE_LIST_KEYS = {
    "templates": "templates",
    "designTemplates": "designTemplates",
    "promptTemplates": "promptTemplates",
}
_TEMPLATE_BODY_KEYS = frozenset({"body", "files", "html", "prompt"})


def _template_list(payload: dict[str, Any], key: str) -> dict[str, Any]:
    items = payload.get(key)
    if not isinstance(items, list):
        return payload
    projected = dict(payload)
    projected[key] = [
        {
            name: value
            for name, value in item.items()
            if name not in _TEMPLATE_BODY_KEYS
        }
        if isinstance(item, dict)
        else item
        for item in items
    ]
    return projected


# ── New route projections and body validators ───────────────────────────────

_APP_CONFIG_SAFE_KEYS = (
    "privacyDecisionAt",
    "agentId",
    "customInstructions",
    "odNextStrategyMode",
)
_APP_CONFIG_UPDATE_KEYS = frozenset(
    {"telemetry", "customInstructions", "privacyDecisionAt"}
)
_APP_CONFIG_TELEMETRY_KEYS = ("metrics", "content")
_MEMORY_ENTRY_TYPES = frozenset(
    {"profile", "user", "feedback", "project", "reference", "rule"}
)
_MEMORY_UPDATE_KEYS = frozenset({"type", "name", "description", "body"})
_PROJECT_UPDATE_KEYS = frozenset({"name", "designSystemId", "skillId"})
_PROJECT_FILE_RENAME_KEYS = frozenset({"from", "to"})
_PROJECT_FOLDER_CREATE_KEYS = frozenset({"name"})
_PROJECT_FOLDER_DELETE_KEYS = frozenset({"path"})
_PROJECT_FILE_CREATE_KEYS = frozenset(
    {
        "name",
        "content",
        "encoding",
        "overwrite",
        "versionLabel",
        "versionPrompt",
        "parentVersionId",
        "versionSource",
        "source",
        "artifact",
        "artifactManifest",
    }
)
_ARCHIVE_BATCH_KEYS = frozenset({"files"})
_TABS_UPDATE_KEYS = frozenset({"tabs", "active", "browserTabs"})
_BROWSER_TAB_KEYS = frozenset(
    {"id", "label", "title", "url", "iconUrl", "insertAfter"}
)
_CREATE_CONVERSATION_KEYS = frozenset(
    {
        "title",
        "sessionMode",
        "seedFromConversationId",
        "forkAfterMessageId",
        "seedMessages",
        "forkFallbackMessage",
        "forkFallbackPredecessorMessageId",
    }
)
_UPDATE_CONVERSATION_KEYS = frozenset({"title", "sessionMode"})
_FORK_FALLBACK_KEYS = frozenset({"id", "role", "content"})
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
_SESSION_MODES = frozenset({"design", "chat", "plan"})
_FILE_VERSION_SOURCES = frozenset({"ai", "manual", "restore"})
_FEEDBACK_KEYS = frozenset({"rating", "reasonCodes", "hasCustomReason", "customReason"})
_STEER_KEYS = frozenset({"text"})
_RESTORE_VERSION_KEYS = frozenset({"prompt"})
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
_VELA_AUTH_STAGE_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,64}$")


def _unknown_fields_error(what: str, unknown: list[str]) -> GatewayError:
    fields = _sanitize_message(", ".join(unknown))
    return _bad_request(f"{what} does not accept field(s): {fields}")


def _project_app_config(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(payload.get("config"), dict):
        raise _upstream_invalid("Open Design app-config response is invalid")
    config = payload["config"]
    projected: dict[str, Any] = {}
    telemetry = config.get("telemetry")
    if isinstance(telemetry, dict):
        projected["telemetry"] = {
            key: telemetry[key]
            for key in _APP_CONFIG_TELEMETRY_KEYS
            if isinstance(telemetry.get(key), bool)
        }
    for key in _APP_CONFIG_SAFE_KEYS:
        if key not in config:
            continue
        value = config[key]
        if value is None or (
            isinstance(value, (str, int, float)) and not isinstance(value, bool)
        ):
            projected[key] = value
    return {"config": projected}


def _check_app_config_telemetry(value: Any) -> dict[str, bool]:
    if not isinstance(value, dict):
        raise _bad_request("app-config telemetry must be a JSON object")
    unknown = sorted(set(value) - set(_APP_CONFIG_TELEMETRY_KEYS))
    if unknown:
        raise _unknown_fields_error("app-config telemetry", unknown)
    cleaned: dict[str, bool] = {}
    for key in _APP_CONFIG_TELEMETRY_KEYS:
        if key not in value:
            continue
        if not isinstance(value[key], bool):
            raise _bad_request(f"app-config telemetry.{key} must be a boolean")
        cleaned[key] = value[key]
    return cleaned


def _validate_app_config_update(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _APP_CONFIG_UPDATE_KEYS)
    if unknown:
        raise _unknown_fields_error("app-config", unknown)
    forwarded: dict[str, Any] = {}
    if "telemetry" in data:
        forwarded["telemetry"] = _check_app_config_telemetry(data["telemetry"])
    if "customInstructions" in data:
        value = data["customInstructions"]
        if not isinstance(value, str) or len(value) > 16000:
            raise _bad_request(
                "app-config customInstructions must be a string of at most 16000 characters"
            )
        forwarded["customInstructions"] = value
    if "privacyDecisionAt" in data:
        value = data["privacyDecisionAt"]
        if isinstance(value, str):
            valid = len(value) <= 64
        elif isinstance(value, bool):
            valid = False
        elif isinstance(value, int):
            valid = abs(value) < 10**64
        elif isinstance(value, float):
            valid = math.isfinite(value) and abs(value) < 1e64
        else:
            valid = False
        if not valid:
            raise _bad_request(
                "app-config privacyDecisionAt must be a string or number of at most 64"
            )
        forwarded["privacyDecisionAt"] = value
    return forwarded


def _project_vela_status(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design vela status response is invalid")
    projected: dict[str, Any] = {}
    for key in ("loggedIn", "loginInFlight"):
        if isinstance(payload.get(key), bool):
            projected[key] = payload[key]
    if "sessionState" in payload and (
        payload["sessionState"] is None or isinstance(payload["sessionState"], str)
    ):
        projected["sessionState"] = payload["sessionState"]
    if "profile" in payload and (
        payload["profile"] is None or isinstance(payload["profile"], str)
    ):
        projected["profile"] = payload["profile"]
    if "user" in payload:
        user = payload["user"]
        if user is None:
            projected["user"] = None
        elif isinstance(user, dict):
            projected["user"] = {
                key: user[key]
                for key in ("plan", "balanceUsd")
                if key in user
                and (
                    user[key] is None
                    or isinstance(user[key], (str, int, float))
                )
            }
    if "account" in payload:
        account = payload["account"]
        if account is None:
            projected["account"] = None
        elif isinstance(account, dict):
            projected["account"] = {
                key: account[key]
                for key in ("plan", "balanceUsd")
                if key in account
                and (
                    account[key] is None
                    or isinstance(account[key], (str, int, float))
                )
            }
    stages = payload.get("authStages")
    if isinstance(stages, list):
        safe_stages: list[str] = []
        for stage in stages:
            if isinstance(stage, dict):
                stage = stage.get("stage")
            if isinstance(stage, str) and _VELA_AUTH_STAGE_RE.fullmatch(stage):
                safe_stages.append(stage)
        if safe_stages:
            projected["authStages"] = safe_stages
    if "loginError" in payload:
        error = payload["loginError"]
        if isinstance(error, str):
            projected["loginError"] = _sanitize_message(
                error, od._token, od.daemon_url
            )
        elif error is None:
            projected["loginError"] = None
    return projected


def _project_media_config(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design media config response is invalid")
    providers_out: dict[str, Any] = {}
    providers = payload.get("providers")
    if isinstance(providers, dict):
        for provider_id, entry in providers.items():
            if not isinstance(provider_id, str) or not isinstance(entry, dict):
                continue
            projected: dict[str, Any] = {}
            if isinstance(entry.get("configured"), bool):
                projected["configured"] = entry["configured"]
            if isinstance(entry.get("source"), str):
                projected["source"] = entry["source"]
            if isinstance(entry.get("apiKeyTail"), str):
                projected["apiKeyTail"] = entry["apiKeyTail"]
            if isinstance(entry.get("baseUrl"), str):
                projected["baseUrl"] = _scrub_url(entry["baseUrl"])
            if isinstance(entry.get("model"), str):
                projected["model"] = entry["model"]
            providers_out[provider_id] = projected
    aliases = payload.get("aliases")
    aliases_out = {
        key: aliases[key]
        if isinstance(aliases, dict) and isinstance(aliases.get(key), dict)
        else {}
        for key in ("effective", "env", "stored")
    }
    return {"providers": providers_out, "aliases": aliases_out}


def _project_orbit_status(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design orbit status response is invalid")
    config_in = payload.get("config")
    config_out: dict[str, Any] = {}
    if isinstance(config_in, dict):
        for key in ("enabled", "time", "templateSkillId"):
            if key in config_in and (
                config_in[key] is None or isinstance(config_in[key], (str, bool))
            ):
                config_out[key] = config_in[key]
    out: dict[str, Any] = {"config": config_out}
    for key in ("running", "nextRunAt", "lastRun", "lastRunsByTemplate"):
        if key in payload:
            out[key] = payload[key]
    return out


def _project_connector_statuses(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(payload.get("statuses"), dict):
        return payload
    cleaned: dict[str, Any] = {}
    for connector_id, status in payload["statuses"].items():
        if not isinstance(connector_id, str):
            continue
        if isinstance(status, dict):
            item = dict(status)
            if isinstance(item.get("lastError"), str):
                item["lastError"] = _sanitize_message(
                    item["lastError"], od._token, od.daemon_url
                )
            cleaned[connector_id] = item
        else:
            cleaned[connector_id] = status
    projected = dict(payload)
    projected["statuses"] = cleaned
    return projected


def _project_connectors(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(
        payload.get("connectors"), list
    ):
        raise _upstream_invalid("Open Design connector list response is invalid")
    connectors: list[dict[str, Any]] = []
    for item in payload["connectors"]:
        if not isinstance(item, dict):
            continue
        projected: dict[str, Any] = {}
        for key in ("id", "name", "provider", "category", "status"):
            if isinstance(item.get(key), str):
                projected[key] = item[key]
        if isinstance(item.get("description"), str):
            projected["description"] = item["description"]
        tools = item.get("tools")
        if isinstance(tools, list):
            projected["toolCount"] = len(tools)
        elif isinstance(item.get("toolCount"), int) and not isinstance(
            item.get("toolCount"), bool
        ):
            projected["toolCount"] = item["toolCount"]
        else:
            projected["toolCount"] = 0
        if isinstance(item.get("accountLabel"), str):
            projected["accountLabel"] = item["accountLabel"]
        if isinstance(item.get("lastError"), str):
            projected["lastError"] = _sanitize_message(
                item["lastError"], od._token, od.daemon_url
            )
        connectors.append(projected)
    return {"connectors": connectors}


def _project_mcp_servers(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(payload.get("servers"), list):
        raise _upstream_invalid("Open Design MCP server response is invalid")
    servers: list[dict[str, Any]] = []
    for item in payload["servers"]:
        if not isinstance(item, dict):
            continue
        projected: dict[str, Any] = {}
        for key in ("id", "label", "templateId", "transport", "authMode"):
            if isinstance(item.get(key), str):
                projected[key] = item[key]
        if isinstance(item.get("enabled"), bool):
            projected["enabled"] = item["enabled"]
        if isinstance(item.get("url"), str):
            projected["url"] = _scrub_url(item["url"])
        servers.append(projected)
    return {"servers": servers}


def _drop_key_recursive(value: Any, key: str) -> Any:
    if isinstance(value, dict):
        return {
            name: _drop_key_recursive(item, key)
            for name, item in value.items()
            if isinstance(name, str) and name.lower() != key
        }
    if isinstance(value, list):
        return [_drop_key_recursive(item, key) for item in value]
    return value


def _project_memory(payload: Any, od: OpenDesign) -> Any:
    return _drop_key_recursive(payload, "rootdir")


def _validate_memory_update(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _MEMORY_UPDATE_KEYS)
    if unknown:
        raise _unknown_fields_error("memory entry", unknown)
    entry_type = data.get("type")
    if not isinstance(entry_type, str) or entry_type not in _MEMORY_ENTRY_TYPES:
        raise _bad_request(
            "memory entry type must be one of "
            + ", ".join(sorted(_MEMORY_ENTRY_TYPES))
        )
    name = data.get("name")
    if not isinstance(name, str) or not name.strip() or len(name) > 200:
        raise _bad_request(
            "memory entry name must be a non-empty string of at most 200 characters"
        )
    forwarded: dict[str, Any] = {"type": entry_type, "name": name}
    if "description" in data:
        description = data["description"]
        if not isinstance(description, str) or len(description) > 2000:
            raise _bad_request(
                "memory entry description must be a string of at most 2000 characters"
            )
        forwarded["description"] = description
    if "body" in data:
        body = data["body"]
        if not isinstance(body, str):
            raise _bad_request("memory entry body must be a string")
        forwarded["body"] = body
    return forwarded


def _project_binding_id(value: Any, field: str, *, allow_colon: bool) -> str | None:
    if value is None or value == "":
        return None
    pattern = _DESIGN_SYSTEM_ID_PATTERN if allow_colon else _ID_PATTERN
    if (
        not isinstance(value, str)
        or not 1 <= len(value) <= 128
        or any(part.strip(".") == "" for part in value.split(":"))
        or not pattern.fullmatch(value)
    ):
        raise _bad_request(f"project {field} must be a valid id or null")
    return value


def _validate_project_update(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_UPDATE_KEYS)
    if unknown:
        raise _unknown_fields_error("project update", unknown)
    if not data:
        raise _bad_request("project update requires name, designSystemId or skillId")
    forwarded: dict[str, Any] = {}
    if "name" in data:
        name = data["name"]
        if not isinstance(name, str):
            raise _bad_request(
                "project name must be a non-empty string of at most 200 characters"
            )
        trimmed = name.strip()
        if not trimmed or len(trimmed) > 200:
            raise _bad_request(
                "project name must be a non-empty string of at most 200 characters"
            )
        forwarded["name"] = trimmed
    if "designSystemId" in data:
        forwarded["designSystemId"] = _project_binding_id(
            data["designSystemId"], "designSystemId", allow_colon=True
        )
    if "skillId" in data:
        forwarded["skillId"] = _project_binding_id(
            data["skillId"], "skillId", allow_colon=False
        )
    return forwarded


def _validate_project_file_rename(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_FILE_RENAME_KEYS)
    if unknown:
        raise _unknown_fields_error("project file rename", unknown)
    if "from" not in data or "to" not in data:
        raise _bad_request("project file rename requires from and to")
    return {
        "from": _project_relative_path(data["from"]),
        "to": _project_relative_path(data["to"]),
    }


def _validate_project_folder_create(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_FOLDER_CREATE_KEYS)
    if unknown:
        raise _unknown_fields_error("project folder", unknown)
    name = data.get("name")
    if not isinstance(name, str) or not name.strip() or not _is_project_relative_path(name):
        raise _bad_request(
            'project folder name must be a project-relative path without "." or ".." segments'
        )
    return {"name": name}


def _validate_project_folder_delete(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_FOLDER_DELETE_KEYS)
    if unknown:
        raise _unknown_fields_error("project folder delete", unknown)
    if "path" not in data:
        raise _bad_request("project folder delete requires path")
    return {"path": _project_relative_path(data["path"])}


def _validate_project_file_create(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_FILE_CREATE_KEYS)
    if unknown:
        raise _unknown_fields_error("project file", unknown)
    name = _project_relative_path(data.get("name"))
    content = data.get("content")
    if not isinstance(content, str):
        raise _bad_request("project file requires name and content")
    forwarded: dict[str, Any] = {"name": name, "content": content}
    if "encoding" in data and data["encoding"] is not None:
        if data["encoding"] != "base64":
            raise _bad_request("project file encoding must be base64 when present")
        forwarded["encoding"] = "base64"
    for key in ("overwrite", "artifact"):
        if key in data:
            if not isinstance(data[key], bool):
                raise _bad_request(f"project file {key} must be a boolean")
            forwarded[key] = data[key]
    if "artifactManifest" in data and data["artifactManifest"] is not None:
        if not isinstance(data["artifactManifest"], dict):
            raise _bad_request("project file artifactManifest must be a JSON object")
        forwarded["artifactManifest"] = data["artifactManifest"]
    if data.get("versionLabel") is not None:
        value = data["versionLabel"]
        if not isinstance(value, str) or len(value) > 512:
            raise _bad_request(
                "project file versionLabel must be a string of at most 512 characters"
            )
        forwarded["versionLabel"] = value
    if data.get("versionPrompt") is not None:
        value = data["versionPrompt"]
        if not isinstance(value, str) or len(value) > 16384:
            raise _bad_request(
                "project file versionPrompt must be a string of at most 16384 characters"
            )
        forwarded["versionPrompt"] = value
    if data.get("parentVersionId") is not None:
        forwarded["parentVersionId"] = _version_id(data["parentVersionId"])
    for key in ("versionSource", "source"):
        if data.get(key) is not None:
            value = data[key]
            if not isinstance(value, str) or value not in _FILE_VERSION_SOURCES:
                raise _bad_request(
                    "project file version source must be one of ai, manual, restore"
                )
            forwarded[key] = value
    return forwarded


def _validate_archive_batch(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _ARCHIVE_BATCH_KEYS)
    if unknown:
        raise _unknown_fields_error("archive batch", unknown)
    files = data.get("files")
    if not isinstance(files, list) or not files:
        raise _bad_request("archive batch files must be a non-empty array")
    if len(files) > 512:
        raise _bad_request("archive batch accepts at most 512 files")
    return {"files": [_project_relative_path(item) for item in files]}


def _safe_tab_string(value: Any, what: str) -> str:
    if (
        not isinstance(value, str)
        or not 1 <= len(value) <= 512
        or _CONTROL.search(value)
    ):
        raise _bad_request(
            f"{what} must be a non-empty string of at most 512 characters"
        )
    if (
        value.startswith(("/", "~", "//"))
        or "\\" in value
        or "://" in value
        or re.match(r"^[A-Za-z]:", value)
        or any(segment == ".." for segment in value.split("/"))
        or re.search(r"%(?:2f|5c)", value, re.IGNORECASE)
    ):
        raise _bad_request(f"{what} must not be an absolute or host path")
    return value


def _tab_url(value: Any, what: str, *, limit: int = 2048) -> str:
    if not isinstance(value, str) or not value.strip():
        raise _bad_request(f"{what} must be an absolute http(s) URL")
    trimmed = value.strip()
    if len(trimmed) > limit or _CONTROL.search(trimmed):
        raise _bad_request(f"{what} must be an absolute http(s) URL")
    try:
        parsed = urllib.parse.urlsplit(trimmed)
    except ValueError:
        raise _bad_request(f"{what} must be an absolute http(s) URL") from None
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        raise _bad_request(f"{what} must be an absolute http(s) URL")
    return urllib.parse.urlunsplit(parsed)


def _validate_browser_tabs(raw: Any) -> list[dict[str, Any]]:
    if not isinstance(raw, list) or len(raw) > 32:
        raise _bad_request("browserTabs must be an array of at most 32 objects")
    cleaned: list[dict[str, Any]] = []
    for entry in raw:
        if not isinstance(entry, dict):
            raise _bad_request("each browserTabs entry must be a JSON object")
        unknown = sorted(set(entry) - _BROWSER_TAB_KEYS)
        if unknown:
            raise _unknown_fields_error("browser tab", unknown)
        identifier = entry.get("id")
        label = entry.get("label")
        if (
            not isinstance(identifier, str)
            or not identifier.strip()
            or len(identifier) > 128
            or _CONTROL.search(identifier)
        ):
            raise _bad_request("browser tab id must be a non-empty string of at most 128 characters")
        if (
            not isinstance(label, str)
            or not label.strip()
            or len(label) > 512
            or _CONTROL.search(label)
        ):
            raise _bad_request(
                "browser tab label must be a non-empty string of at most 512 characters"
            )
        item: dict[str, Any] = {"id": identifier, "label": label}
        if "title" in entry:
            title = entry["title"]
            if (
                not isinstance(title, str)
                or not title.strip()
                or len(title) > 512
                or _CONTROL.search(title)
            ):
                raise _bad_request(
                    "browser tab title must be a non-empty string of at most 512 characters"
                )
            item["title"] = title
        if "url" in entry:
            item["url"] = _tab_url(entry["url"], "browser tab url")
        if "iconUrl" in entry:
            item["iconUrl"] = _tab_url(entry["iconUrl"], "browser tab iconUrl")
        if "insertAfter" in entry:
            insert_after = entry["insertAfter"]
            if insert_after is not None:
                if (
                    not isinstance(insert_after, str)
                    or len(insert_after) > 128
                    or _CONTROL.search(insert_after)
                ):
                    raise _bad_request(
                        "browser tab insertAfter must be a tab id or null"
                    )
            item["insertAfter"] = insert_after
        cleaned.append(item)
    return cleaned


def _validate_update_tabs(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _TABS_UPDATE_KEYS)
    if unknown:
        raise _unknown_fields_error("project tabs", unknown)
    forwarded: dict[str, Any] = {}
    if "tabs" in data:
        tabs = data["tabs"]
        if not isinstance(tabs, list) or len(tabs) > 64:
            raise _bad_request("tabs must be an array of at most 64 strings")
        forwarded["tabs"] = [_safe_tab_string(item, "tab") for item in tabs]
    if "active" in data:
        active = data["active"]
        if active is None:
            forwarded["active"] = None
        else:
            forwarded["active"] = _safe_tab_string(active, "active tab")
    if "browserTabs" in data:
        forwarded["browserTabs"] = _validate_browser_tabs(data["browserTabs"])
    return forwarded


def _validate_create_conversation(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _CREATE_CONVERSATION_KEYS)
    if unknown:
        raise _unknown_fields_error("conversation", unknown)
    forwarded: dict[str, Any] = {}
    if "title" in data:
        title = data["title"]
        if title is not None and (not isinstance(title, str) or len(title) > 400):
            raise _bad_request(
                "conversation title must be a string of at most 400 characters"
            )
        forwarded["title"] = title
    if "sessionMode" in data:
        mode = data["sessionMode"]
        if not isinstance(mode, str) or mode not in _SESSION_MODES:
            raise _bad_request("sessionMode must be one of design, chat, or plan")
        forwarded["sessionMode"] = mode
    if "seedFromConversationId" in data:
        forwarded["seedFromConversationId"] = _safe_id(
            data["seedFromConversationId"]
        )
    if "forkAfterMessageId" in data:
        forwarded["forkAfterMessageId"] = _safe_id(data["forkAfterMessageId"])
    if "seedMessages" in data:
        messages = data["seedMessages"]
        if not isinstance(messages, list) or len(messages) > 200:
            raise _bad_request("seedMessages must be an array of at most 200 objects")
        if not all(isinstance(item, dict) for item in messages):
            raise _bad_request("seedMessages entries must be JSON objects")
        forwarded["seedMessages"] = messages
    if "forkFallbackMessage" in data:
        fallback = data["forkFallbackMessage"]
        if not isinstance(fallback, dict):
            raise _bad_request("forkFallbackMessage must be a JSON object")
        unknown = sorted(set(fallback) - _FORK_FALLBACK_KEYS)
        if unknown:
            raise _unknown_fields_error("forkFallbackMessage", unknown)
        for key in ("id", "role", "content"):
            if not isinstance(fallback.get(key), str):
                raise _bad_request(
                    "forkFallbackMessage requires string id, role and content"
                )
        message_id = _safe_id(fallback["id"])
        forwarded["forkFallbackMessage"] = {
            "id": message_id,
            "role": fallback["role"],
            "content": fallback["content"],
        }
    if "forkFallbackPredecessorMessageId" in data:
        predecessor = data["forkFallbackPredecessorMessageId"]
        forwarded["forkFallbackPredecessorMessageId"] = (
            None if predecessor is None else _safe_id(predecessor)
        )
    return forwarded


def _validate_update_conversation(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _UPDATE_CONVERSATION_KEYS)
    if unknown:
        raise _unknown_fields_error("conversation update", unknown)
    if not data:
        raise _bad_request("conversation update requires title or sessionMode")
    forwarded: dict[str, Any] = {}
    if "title" in data:
        title = data["title"]
        if title is not None and (not isinstance(title, str) or len(title) > 400):
            raise _bad_request(
                "conversation title must be a string of at most 400 characters or null"
            )
        forwarded["title"] = title
    if "sessionMode" in data:
        mode = data["sessionMode"]
        if not isinstance(mode, str) or mode not in _SESSION_MODES:
            raise _bad_request("sessionMode must be one of design, chat, or plan")
        forwarded["sessionMode"] = mode
    return forwarded


def _validate_file_version_restore(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _RESTORE_VERSION_KEYS)
    if unknown:
        raise _unknown_fields_error("file version restore", unknown)
    prompt = data.get("prompt")
    if prompt is None:
        return {}
    if not isinstance(prompt, str):
        raise _bad_request("file version restore prompt must be a string")
    trimmed = prompt.strip()
    if not trimmed:
        return {}
    if len(trimmed.encode("utf-8")) > 2048:
        raise _bad_request(
            "file version restore prompt must be at most 2048 bytes"
        )
    return {"prompt": trimmed}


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


def _validate_run_feedback(data: dict[str, Any]) -> dict[str, Any]:
    for key in _FEEDBACK_FORBIDDEN_KEYS:
        if key in data:
            raise GatewayError(
                "invalid_request",
                "feedback project, conversation, and message identity are derived from the run",
                detail={"daemonCode": "INVALID_FEEDBACK_CONTEXT"},
                retryable=False,
                status=400,
            )
    unknown = sorted(set(data) - _FEEDBACK_KEYS)
    if unknown:
        raise _unknown_fields_error("feedback", unknown)
    rating = data.get("rating")
    if rating not in {"positive", "negative"}:
        raise _bad_request("rating must be positive or negative")
    forwarded: dict[str, Any] = {"rating": rating}
    if "reasonCodes" in data:
        codes = data["reasonCodes"]
        if not isinstance(codes, list) or len(codes) > 16:
            raise _bad_request("feedback reasonCodes must be an array of at most 16 strings")
        cleaned: list[str] = []
        for code in codes:
            if not isinstance(code, str) or len(code) > 64 or code not in _FEEDBACK_REASON_CODES:
                raise _bad_request("feedback reasonCodes contains an unsupported reason code")
            if code not in cleaned:
                cleaned.append(code)
        forwarded["reasonCodes"] = cleaned
    if "hasCustomReason" in data:
        if not isinstance(data["hasCustomReason"], bool):
            raise _bad_request("feedback hasCustomReason must be a boolean")
        forwarded["hasCustomReason"] = data["hasCustomReason"]
    if "customReason" in data:
        reason = data["customReason"]
        if not isinstance(reason, str) or len(reason) > 2000:
            raise _bad_request(
                "feedback customReason must be a string of at most 2000 characters"
            )
        forwarded["customReason"] = reason
    return forwarded


def _validate_steer_run(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _STEER_KEYS)
    if unknown:
        raise _unknown_fields_error("run steer", unknown)
    text = data.get("text")
    if not isinstance(text, str):
        raise _bad_request("text is required and must be a non-empty string")
    trimmed = text.strip()
    if not trimmed:
        raise _bad_request("text is required and must be a non-empty string")
    if len(trimmed.encode("utf-8")) > 16384:
        raise _bad_request("run steer text must be at most 16 KiB")
    return {"text": trimmed}


def _validate_automation_rejection(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - {"reason"})
    if unknown:
        raise _unknown_fields_error("automation rejection", unknown)
    if "reason" not in data:
        return {}
    reason = data["reason"]
    if not isinstance(reason, str) or len(reason) > 2000:
        raise _bad_request(
            "automation rejection reason must be a string of at most 2000 characters"
        )
    return {"reason": reason}


def _project_marketplace_row(row: Any) -> Any:
    if not isinstance(row, dict):
        raise _upstream_invalid("Open Design marketplace response is invalid")
    manifest_in = row.get("manifest")
    manifest_out: dict[str, Any] = {}
    plugin_count = 0
    if isinstance(manifest_in, dict):
        for key in ("name", "title", "description"):
            if isinstance(manifest_in.get(key), str):
                manifest_out[key] = manifest_in[key]
        plugins = manifest_in.get("plugins")
        if isinstance(plugins, list):
            plugin_count = len(plugins)
    projected: dict[str, Any] = {}
    for key in (
        "id",
        "url",
        "specVersion",
        "version",
        "trust",
        "addedAt",
        "refreshedAt",
    ):
        if key not in row:
            continue
        value = row[key]
        if key == "url" and isinstance(value, str):
            projected[key] = _scrub_url(value)
        elif value is None or isinstance(value, (str, int, float, bool)):
            projected[key] = value
    projected["pluginCount"] = plugin_count
    projected["manifest"] = manifest_out
    return projected


def _project_marketplaces(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(
        payload.get("marketplaces"), list
    ):
        raise _upstream_invalid("Open Design marketplace list response is invalid")
    return {
        "marketplaces": [
            _project_marketplace_row(row) for row in payload["marketplaces"]
        ]
    }


def _project_marketplace(payload: Any, od: OpenDesign) -> Any:
    if isinstance(payload, dict) and isinstance(payload.get("marketplace"), dict):
        payload = payload["marketplace"]
    return _project_marketplace_row(payload)


def _project_marketplace_plugins(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(payload.get("plugins"), list):
        raise _upstream_invalid("Open Design marketplace plugins response is invalid")
    return {"plugins": payload["plugins"]}


_RESPONSE_PROJECTORS: dict[str, Callable[[Any, OpenDesign], Any]] = {
    "appConfig": _project_app_config,
    "updateAppConfig": _project_app_config,
    "velaStatus": _project_vela_status,
    "mediaConfig": _project_media_config,
    "orbitStatus": _project_orbit_status,
    "connectors": _project_connectors,
    "connectorStatuses": _project_connector_statuses,
    "mcpServers": _project_mcp_servers,
    "memories": _project_memory,
    "memoryTree": _project_memory,
    "memory": _project_memory,
    "marketplaces": _project_marketplaces,
    "marketplace": _project_marketplace,
    "marketplacePlugins": _project_marketplace_plugins,
}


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


def _version_id(value: Any) -> str:
    if not isinstance(value, str) or not _VERSION_ID_PATTERN.fullmatch(value):
        raise _bad_request("Open Design file version id is missing or invalid")
    return value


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


async def _read_json(stream: UpstreamStream) -> Any:
    return _decode_json_body(await stream.read(_MAX_JSON_BYTES))


async def _raw_response(
    stream: UpstreamStream, *, sandbox: bool, limit: int | None = None
) -> Response:
    headers = _response_headers(stream.headers, sandbox=sandbox)
    if sandbox:
        headers["referrer-policy"] = "no-referrer"
    if limit is not None:
        declared = _content_length(stream.headers)
        if declared is not None and declared > limit:
            await stream.aclose()
            raise GatewayError(
                "payload_too_large",
                "Open Design response is too large",
                retryable=False,
                status=413,
            )
    if stream.status_code in {204, 205}:
        await stream.aclose()
        return Response(b"", status_code=stream.status_code, headers=headers)

    async def body() -> AsyncIterator[bytes]:
        total = 0
        try:
            async for chunk in stream.iter_bytes():
                if limit is not None:
                    total += len(chunk)
                    if total > limit:
                        raise GatewayError(
                            "payload_too_large",
                            "Open Design response is too large",
                            retryable=False,
                            status=413,
                        )
                yield chunk
        finally:
            await stream.aclose()

    return StreamingResponse(body(), status_code=stream.status_code, headers=headers)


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
    if stream.status_code in {204, 205}:
        await stream.aclose()
        return Response(b"", status_code=stream.status_code, headers=headers)

    async def body() -> AsyncIterator[bytes]:
        try:
            async for chunk in stream.iter_bytes():
                yield chunk
        finally:
            await stream.aclose()

    return StreamingResponse(body(), status_code=stream.status_code, headers=headers)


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
    stream = await od.open(
        "GET",
        path,
        query=query,
        accept="application/json",
        timeout=_CALL_TIMEOUT,
    )
    try:
        payload = await _read_json(stream)
    finally:
        await stream.aclose()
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


def _check_plugin_source(body: Any) -> None:
    """Refuse a plugin folder source a Windows daemon would read as a network share.

    The daemon installs from a folder on its own computer when the source starts
    with ``/``, ``./``, ``../`` or ``~``; such a source follows the folder-import
    rule (no leading ``//``, no backslash). Marketplace names and URLs pass.
    """
    source = body.get("source") if isinstance(body, dict) else None
    if not isinstance(source, str) or not source.startswith(("/", "./", "../", "~")):
        return
    if source.startswith("//") or "\\" in source or _CONTROL.search(source):
        raise _bad_request(
            "a plugin folder source must not start with // or contain a backslash"
        )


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


async def _handle_proxy(request: Request, action: str, method: str) -> Response:
    od = _od(request)
    path = _fill_path(_DAEMON_PATHS[action], action, request)
    query = _filtered_query(request, action)
    if action == "refreshLiveArtifact" and _has_body(request):
        raise _bad_request("Open Design live-artifact refresh takes no request body")
    if action in _NO_BODY_ACTIONS and _has_body(request):
        raise _bad_request("Open Design route takes no request body")
    body: Any = _UNSET
    if action == "createProject":
        project = dict(await _request_json(request, required=False))
        supplied = project.get("id")
        if supplied is None or supplied == "":
            project["id"] = str(uuid.uuid4())
        else:
            project["id"] = _safe_id(supplied)
        body = project
    elif action == "deleteProjectFolder":
        body = _validate_project_folder_delete(
            await _request_json(request, required=True)
        )
    elif method in {"POST", "PUT", "PATCH"}:
        required = action in _REQUIRED_BODY_ACTIONS or (
            action == "memory" and method == "PUT"
        )
        if required:
            supplied_body = await _request_json(request, required=True)
        elif _has_body(request):
            supplied_body = await _request_json(request, required=True)
        elif action in _DEFAULT_BODY_ACTIONS:
            supplied_body = {}
        else:
            supplied_body = None
        if supplied_body is not None:
            if action == "updateAppConfig":
                body = _validate_app_config_update(supplied_body)
            elif action == "updateProject":
                body = _validate_project_update(supplied_body)
            elif action == "renameProjectFile":
                body = _validate_project_file_rename(supplied_body)
            elif action == "createProjectFolder":
                body = _validate_project_folder_create(supplied_body)
            elif action == "memory" and method == "PUT":
                body = _validate_memory_update(supplied_body)
            elif action == "rejectAutomationProposal":
                body = _validate_automation_rejection(supplied_body)
            elif action == "createConversation":
                body = _validate_create_conversation(supplied_body)
            elif action == "updateConversation":
                body = _validate_update_conversation(supplied_body)
            elif action == "restoreFileVersion":
                body = _validate_file_version_restore(supplied_body)
            elif action == "updateTabs":
                body = _validate_update_tabs(supplied_body)
            elif action == "saveMessage":
                body = _validate_save_message(
                    supplied_body,
                    _safe_id(request.path_params.get("mid")),
                )
            elif action == "runFeedback":
                body = _validate_run_feedback(supplied_body)
            elif action == "steerRun":
                body = _validate_steer_run(supplied_body)
            else:
                body = supplied_body
    stream = await od.open(
        method,
        path,
        query=query,
        body=body,
        accept="application/json",
        timeout=_CALL_TIMEOUT,
    )
    status_code = stream.status_code
    upstream_headers = stream.headers
    try:
        data = await stream.read(_MAX_JSON_BYTES)
    finally:
        await stream.aclose()
    if data:
        payload = _decode_json_body(data)
        if action == "mediaTasks":
            tasks = payload.get("tasks") if isinstance(payload, dict) else None
            if not isinstance(tasks, list) or not all(isinstance(task, dict) for task in tasks):
                raise _upstream_invalid("Open Design returned an invalid media task list")
            for task in tasks:
                od._scrub_media_task(task)
        list_key = _TEMPLATE_LIST_KEYS.get(action)
        if list_key is not None:
            payload = _template_list(payload, list_key)
        elif action in _SUMMARY_CATALOGS and request.query_params.get("summary") == "1":
            payload = catalog_summary(payload, action)
        projector = _RESPONSE_PROJECTORS.get(action)
        if projector is not None:
            payload = projector(payload, od)
        data = _json_bytes(_scrub_od_payload(payload, action, od))
    headers = _response_headers(upstream_headers)
    if "content-type" not in headers and data:
        headers["content-type"] = "application/json; charset=utf-8"
    return Response(data, status_code=status_code, headers=headers)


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
    return JSONResponse(job, status_code=202, headers=_json_headers())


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
    stream = await od.open(
        "GET", path, accept="application/json", timeout=_CALL_TIMEOUT
    )
    try:
        payload = await _read_json(stream)
    finally:
        await stream.aclose()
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
    return JSONResponse(job, status_code=202, headers=_json_headers())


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
    stream = await od.open(
        method,
        path,
        query=query,
        body=body,
        accept="application/json",
        timeout=timeout if timeout is not None else _CALL_TIMEOUT,
    )
    try:
        payload = await _read_json(stream)
    finally:
        await stream.aclose()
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


def _require_id(payload: dict[str, Any], what: str) -> str:
    value = payload.get("id")
    if not isinstance(value, str) or not value:
        raise _upstream_invalid(f"Open Design {what} response is missing its id")
    return value


@dataclass(frozen=True)
class _ClipTarget:
    project_id: str | None
    new_project_name: str | None
    as_brand: bool


@dataclass(frozen=True)
class _Clip:
    url: str
    title: str
    html: str | None
    selection_html: str | None
    screenshot_png: bytes | None
    target: _ClipTarget


_PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


def _optional_http_url(value: Any, field: str) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise _bad_request(f"{field} must be a string")
    trimmed = value.strip()
    if not trimmed:
        return None
    if len(trimmed) > 8192 or _CONTROL.search(trimmed):
        raise _bad_request(f"{field} is too long")
    try:
        parsed = urllib.parse.urlsplit(trimmed)
    except ValueError:
        raise _bad_request(f"{field} must be an absolute http(s) URL") from None
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        raise _bad_request(f"{field} must be an absolute http(s) URL")
    return urllib.parse.urlunsplit(parsed)


def _require_http_url(value: Any, field: str) -> str:
    url = _optional_http_url(value, field)
    if url is None:
        raise _bad_request(f"{field} is required")
    return url


def _optional_html(value: Any, field: str) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise _bad_request(f"{field} must be a string")
    if not value.strip():
        return None
    if len(value.encode("utf-8")) > _MAX_CLIP_HTML_BYTES:
        raise _bad_request(
            f"{field} exceeds {_MAX_CLIP_HTML_BYTES // (1024 * 1024)} MiB"
        )
    return value


def _optional_png(value: Any) -> bytes | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise _bad_request("screenshotPng must be a base64 PNG string")
    payload = value.strip()
    if not payload:
        return None
    if payload.lower().startswith("data:"):
        match = re.fullmatch(
            r"data:image/png;base64,(.*)", payload, flags=re.IGNORECASE | re.DOTALL
        )
        if not match:
            raise _bad_request(
                "screenshotPng must be a PNG data URL (data:image/png;base64,…) or bare base64 PNG bytes"
            )
        payload = match.group(1)
    payload = re.sub(r"\s+", "", payload)
    if not payload:
        raise _bad_request("screenshotPng is empty")
    try:
        data = base64.b64decode(payload, validate=True)
    except (binascii.Error, ValueError):
        raise _bad_request("screenshotPng is not valid base64") from None
    if not data:
        raise _bad_request("screenshotPng is empty")
    if len(data) > _MAX_CLIP_SCREENSHOT_BYTES:
        raise _bad_request(
            f"screenshotPng exceeds {_MAX_CLIP_SCREENSHOT_BYTES // (1024 * 1024)} MiB"
        )
    if not data.startswith(_PNG_SIGNATURE):
        raise _bad_request("screenshotPng is not a PNG image")
    return data


def _parse_clip_target(value: Any) -> _ClipTarget:
    if value is None:
        return _ClipTarget(None, None, False)
    if not isinstance(value, dict):
        raise _bad_request("target must be a JSON object")
    project_id: str | None = None
    if value.get("projectId") is not None:
        raw_project = value["projectId"]
        if isinstance(raw_project, str):
            raw_project = raw_project.strip()
        project_id = _safe_id(raw_project)
    new_project_name: str | None = None
    if value.get("newProjectName") is not None:
        if not isinstance(value["newProjectName"], str):
            raise _bad_request("target.newProjectName must be a string")
        normalized = " ".join(value["newProjectName"].split())
        if normalized:
            new_project_name = normalized[:120]
    as_brand = value.get("asBrand", False)
    if not isinstance(as_brand, bool):
        raise _bad_request("target.asBrand must be a boolean")
    if as_brand and project_id is not None:
        raise _bad_request("target.asBrand cannot be combined with target.projectId")
    return _ClipTarget(project_id, new_project_name, as_brand)


def _clip_title(value: Any, url: str) -> str:
    hostname = urllib.parse.urlsplit(url).hostname or ""
    fallback = hostname or "Web clip"
    if value is None:
        return fallback
    if not isinstance(value, str):
        raise _bad_request("title must be a string")
    title = " ".join(value.split())
    return title[:300] if title else fallback


def _parse_clip(data: dict[str, Any]) -> _Clip:
    url = _require_http_url(data.get("url"), "url")
    title = _clip_title(data.get("title"), url)
    html = _optional_html(data.get("html"), "html")
    selection_html = _optional_html(data.get("selectionHtml"), "selectionHtml")
    screenshot_png = _optional_png(data.get("screenshotPng"))
    target = _parse_clip_target(data.get("target"))
    return _Clip(url, title, html, selection_html, screenshot_png, target)


def _clip_project_name(clip: _Clip) -> str:
    candidate = clip.target.new_project_name or clip.title
    name = " ".join(candidate.split())[:120]
    return name or "Web clip"


def _next_file_name(used: set[str], stem: str, extension: str) -> str:
    candidate = f"{stem}{extension}"
    index = 2
    while candidate in used:
        candidate = f"{stem}-{index}{extension}"
        index += 1
        if index > 999:
            candidate = f"{stem}-{uuid.uuid4().hex}{extension}"
            break
    used.add(candidate)
    return candidate


def _escape_html(value: str) -> str:
    return (
        value.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace('"', "&quot;")
        .replace("'", "&#39;")
    )


def _escape_comment(value: str) -> str:
    return _escape_html(" ".join(value.split())).replace("--", "- -")


def _reference_comment(title: str, url: str) -> str:
    return (
        f"<!-- Open Design clip | title: {_escape_comment(title)} "
        f"| url: {_escape_comment(url)} -->\n"
    )


def _reference_page(title: str, url: str, selection_html: str | None) -> str:
    escaped_title = _escape_html(title)
    escaped_url = _escape_html(url)
    lines = [
        "<!doctype html>",
        '<html lang="en">',
        "<head>",
        '<meta charset="utf-8">',
        '<meta name="viewport" content="width=device-width, initial-scale=1">',
        f"<title>{escaped_title}</title>",
        f'<meta name="od-clip-url" content="{escaped_url}">',
        "</head>",
        "<body>",
        f'<p>Clipped from <a href="{escaped_url}">{escaped_title}</a></p>',
    ]
    if selection_html is not None:
        lines.append(f"<div data-od-clip-selection>{selection_html}</div>")
    lines.extend(["</body>", "</html>", ""])
    return "\n".join(lines)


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
    response_headers = _response_headers(headers)
    return Response(
        _scrubbed_json_bytes(body, od),
        status_code=status_code,
        headers=response_headers,
    )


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


async def _send_json_proxy(
    od: OpenDesign,
    method: str,
    path: str,
    body: Any = _UNSET,
    *,
    query: list[tuple[str, str]] | None = None,
    timeout: httpx.Timeout | float | None = None,
    projector: Callable[[Any, OpenDesign], Any] | None = None,
) -> Response:
    stream = await od.open(
        method,
        path,
        query=query,
        body=body,
        accept="application/json",
        timeout=timeout if timeout is not None else _CALL_TIMEOUT,
    )
    status_code = stream.status_code
    upstream_headers = stream.headers
    try:
        data = await stream.read(_MAX_JSON_BYTES)
    finally:
        await stream.aclose()
    if data:
        payload = _decode_json_body(data)
        if projector is not None:
            payload = projector(payload, od)
        data = _json_bytes(_scrub(payload, od.daemon_url, od._secrets))
    headers = _response_headers(upstream_headers)
    if "content-type" not in headers and data:
        headers["content-type"] = "application/json; charset=utf-8"
    return Response(data, status_code=status_code, headers=headers)


def _upload_json_response(
    od: OpenDesign,
    status_code: int,
    upstream_headers: httpx.Headers,
    body: bytes,
    *,
    projector: Callable[[Any, OpenDesign], Any] | None = None,
) -> Response:
    data = b""
    if body:
        payload = _decode_json_body(body)
        if projector is not None:
            payload = projector(payload, od)
        data = _json_bytes(_scrub(payload, od.daemon_url, od._secrets))
    headers = _response_headers(upstream_headers)
    if "content-type" not in headers and data:
        headers["content-type"] = "application/json; charset=utf-8"
    return Response(data, status_code=status_code, headers=headers)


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
        return _upload_json_response(od, status_code, headers, body)
    data = await _request_json(request, required=True)
    payload = _validate_project_file_create(data)
    return await _send_json_proxy(od, "POST", path, payload)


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
    return _upload_json_response(od, status_code, headers, body)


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
    status_code = stream.status_code
    headers = _response_headers(stream.headers)
    url_pattern = _host_url_pattern(od.daemon_url)
    secrets = od._secrets
    content_type = headers.get("content-type", "")
    if content_type.split(";", 1)[0].strip().lower() == "application/x-ndjson":
        if "content-type" not in headers:
            headers["content-type"] = "application/x-ndjson"

        async def body() -> AsyncIterator[bytes]:
            total = 0
            buffer = bytearray()
            try:
                async for chunk in stream.iter_bytes():
                    if not chunk:
                        continue
                    total += len(chunk)
                    if total > _MAX_MESSAGES_STREAM_BYTES:
                        return
                    buffer.extend(chunk)
                    while True:
                        newline = buffer.find(b"\n")
                        if newline < 0:
                            if len(buffer) > _MAX_MESSAGE_RECORD_BYTES:
                                return
                            break
                        line = bytes(buffer[:newline])
                        del buffer[: newline + 1]
                        if not line.strip():
                            continue
                        if len(line) > _MAX_MESSAGE_RECORD_BYTES:
                            return
                        try:
                            record = json.loads(line.decode("utf-8"))
                        except (ValueError, UnicodeError):
                            return
                        rendered = (
                            _json_bytes(
                                _scrub_value(
                                    record,
                                    url_pattern,
                                    secrets,
                                    content_fields=_MESSAGE_CONTENT_KEYS,
                                )
                            )
                            + b"\n"
                        )
                        if len(rendered) > _MAX_MESSAGE_RECORD_BYTES:
                            return
                        yield rendered
                if buffer.strip():
                    if len(buffer) > _MAX_MESSAGE_RECORD_BYTES:
                        return
                    try:
                        record = json.loads(bytes(buffer).decode("utf-8"))
                    except (ValueError, UnicodeError):
                        return
                    rendered = (
                        _json_bytes(
                            _scrub_value(
                                record,
                                url_pattern,
                                secrets,
                                content_fields=_MESSAGE_CONTENT_KEYS,
                            )
                        )
                        + b"\n"
                    )
                    if len(rendered) > _MAX_MESSAGE_RECORD_BYTES:
                        return
                    yield rendered
            finally:
                await stream.aclose()

        return StreamingResponse(body(), status_code=status_code, headers=headers)
    try:
        data = await stream.read(_MAX_MESSAGES_JSON_BYTES)
    finally:
        await stream.aclose()
    if data:
        payload = _decode_json_body(data)
        if isinstance(payload, dict) and isinstance(payload.get("messages"), list):
            payload = {
                **payload,
                "messages": [
                    _scrub_value(
                        item,
                        url_pattern,
                        secrets,
                        content_fields=_MESSAGE_CONTENT_KEYS,
                    )
                    for item in payload["messages"]
                ],
            }
        else:
            payload = _scrub_value(
                payload,
                url_pattern,
                secrets,
                content_fields=_MESSAGE_CONTENT_KEYS,
            )
        data = _json_bytes(payload)
    if "content-type" not in headers and data:
        headers["content-type"] = "application/json; charset=utf-8"
    return Response(data, status_code=status_code, headers=headers)


def _project_figma_import(payload: Any, od: OpenDesign) -> Any:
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
    return _upload_json_response(
        od, status_code, headers, body, projector=_project_figma_import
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
