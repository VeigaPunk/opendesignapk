"""Application factory, shared HTTP middleware and gateway status routes.

The factory wires the independently-owned route modules into one Starlette app:

* request authentication for every route except ``GET /v1/health``,
  ``POST /v1/pair`` and ``GET /v1/od/preview/...`` (the unguessable preview
  capability is the authorization);
* a streaming 1 MiB cap for JSON request bodies, including chunked bodies;
* one JSON error envelope for every non-2xx answer except the scoped preview,
  whose errors stay a bare 404 that confirms nothing;
* a lifespan that closes the job store synchronously on shutdown.

All per-application state lives on ``app.state``; no module holds cross-app data.
Upstream credentials are read from the environment by the owning modules and are
never logged or returned here.
"""

from __future__ import annotations

import gzip
import inspect
import logging
import os
import shutil
from collections.abc import AsyncIterator, Iterable
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any

from starlette.applications import Starlette
from starlette.concurrency import run_in_threadpool
from starlette.datastructures import MutableHeaders
from starlette.exceptions import HTTPException as StarletteHTTPException
from starlette.requests import ClientDisconnect, Request
from starlette.responses import JSONResponse, Response
from starlette.routing import Route
from starlette.types import ASGIApp, Message, Receive, Scope, Send
from trndsttr_media import __version__ as MEDIA_VERSION
from trndsttr_media.clients.amr import DEFAULT_BASE_URL as DEFAULT_AMR_BASE_URL
from trndsttr_media.compose import ChromiumNotFound, find_chromium

from . import NAME, VERSION
from .amr import _amr_config, aclose_clients
from .amr import routes as amr_routes
from .assets import Assets
from .assets import routes as assets_routes
from .auth import Auth
from .auth import routes as auth_routes
from .errors import MAX_JSON_BYTES, GatewayError
from .jobs import Jobs
from .jobs import routes as jobs_routes
from .od import OpenDesign
from .od import routes as od_routes
from .pipeline import routes as pipeline_routes

logger = logging.getLogger("opdgw")

DEFAULT_OD_DAEMON_URL = "http://127.0.0.1:7456"
DEFAULT_DRAFT_MODEL = "deepseek-v4.1-flash"
PREVIEW_PREFIX = "/v1/od/preview/"
#: Bodies below this gain nothing from compression; larger ones than the second leave the loop.
_GZIP_MIN_BYTES = 1024
_GZIP_THREAD_BYTES = 64 * 1024
_GZIP_LEVEL = 5
_OD_RENDERERS = ("desktop", "headless", "none")

_HEADER_NAMES = {
    "content-length": b"content-length",
    "content-type": b"content-type",
    "authorization": b"authorization",
    "accept-encoding": b"accept-encoding",
    "content-encoding": b"content-encoding",
    "etag": b"etag",
}

_STATUS_CODES = {
    400: "invalid_request",
    401: "unauthorized",
    402: "quota_exceeded",
    403: "forbidden",
    404: "not_found",
    405: "invalid_request",
    409: "conflict",
    413: "payload_too_large",
    415: "invalid_request",
    422: "invalid_request",
    429: "rate_limited",
    500: "internal",
    501: "internal",
    502: "upstream_error",
    503: "not_configured",
    504: "upstream_unreachable",
}

_STATUS_MESSAGES = {
    400: "Invalid request.",
    401: "Authentication required.",
    402: "Quota exceeded.",
    403: "Forbidden.",
    404: "Not found.",
    405: "Method not allowed.",
    409: "Conflict.",
    413: "Request body too large.",
    415: "Unsupported media type.",
    422: "Invalid request.",
    429: "Too many requests.",
    500: "Internal server error.",
    501: "Internal server error.",
    502: "Upstream error.",
    503: "Not configured.",
    504: "Upstream unreachable.",
}


def _header(headers: Iterable[tuple[bytes, bytes]], name: str) -> bytes | None:
    wanted = _HEADER_NAMES[name]
    for raw_name, raw_value in headers:
        if raw_name.lower() == wanted:
            return raw_value
    return None


def _media_type(headers: Iterable[tuple[bytes, bytes]]) -> bytes | None:
    value = _header(headers, "content-type")
    if value is None:
        return None
    return value.split(b";", 1)[0].strip().lower()


def _is_json(headers: Iterable[tuple[bytes, bytes]]) -> bool:
    media_type = _media_type(headers)
    if media_type is None:
        return False
    return media_type == b"application/json" or media_type.endswith(b"+json")


def _accepts_gzip(headers: Iterable[tuple[bytes, bytes]]) -> bool:
    for part in (_header(headers, "accept-encoding") or b"").lower().split(b","):
        coding, _, weight = part.partition(b";")
        if coding.strip() == b"gzip":
            return weight.replace(b" ", b"") not in {b"q=0", b"q=0.0", b"q=0.00", b"q=0.000"}
    return False


def _declared_length(headers: Iterable[tuple[bytes, bytes]]) -> int | None:
    value = _header(headers, "content-length")
    if value is None:
        return None
    try:
        text = value.decode("ascii").strip()
    except UnicodeDecodeError:
        return None
    if not text.isdigit():
        return None
    return int(text) if len(text) <= 20 else MAX_JSON_BYTES + 1


def _json_too_large() -> GatewayError:
    return GatewayError(
        "payload_too_large",
        "JSON request body exceeds 1 MiB.",
        detail={"limitBytes": MAX_JSON_BYTES},
        status=413,
    )


def _is_preview_path(path: str) -> bool:
    """The capability handler must return the same bare 404 even for malformed paths."""
    return path.startswith(PREVIEW_PREFIX)


def _is_public(method: str, path: str) -> bool:
    if method == "GET":
        return path == "/v1/health" or _is_preview_path(path)
    return method == "POST" and path == "/v1/pair"


def _bearer_token(headers: Iterable[tuple[bytes, bytes]]) -> str | None:
    value = _header(headers, "authorization")
    if value is None:
        return None
    scheme, separator, token = value.decode("latin-1").partition(" ")
    if not separator or scheme.lower() != "bearer":
        return None
    token = token.strip()
    return token or None


class _LimitedReceive:
    """Count request-body bytes and reject a JSON body that grows past the cap."""

    def __init__(self, receive: Receive, limit: int) -> None:
        self._receive = receive
        self._limit = limit
        self._seen = 0

    async def __call__(self) -> Message:
        message = await self._receive()
        if message["type"] == "http.request":
            self._seen += len(message.get("body", b""))
            if self._seen > self._limit:
                raise _json_too_large()
        return message


class AuthMiddleware:
    """Require the paired-device bearer on every non-public route."""

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] == "http" and not _is_public(scope["method"], scope["path"]):
            token = _bearer_token(scope["headers"])
            if token is None:
                raise GatewayError(
                    "unauthorized", "A bearer token is required.", status=401
                )
            auth = scope["app"].state.auth
            device_id = auth.verify(token)
            if not isinstance(device_id, str) or not device_id:
                raise GatewayError("unauthorized", "The bearer token is invalid.", status=401)
            if auth.touch_due(device_id):
                await run_in_threadpool(auth.touch, device_id)
            scope.setdefault("state", {})["device_id"] = device_id
        await self.app(scope, receive, send)


class JsonBodyLimitMiddleware:
    """Cap declared JSON bodies before reading and streamed ones while reading."""

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http" or not _is_json(scope["headers"]):
            await self.app(scope, receive, send)
            return
        declared = _declared_length(scope["headers"])
        if declared is not None and declared > MAX_JSON_BYTES:
            raise _json_too_large()
        await self.app(scope, _LimitedReceive(receive, MAX_JSON_BYTES), send)


class GzipJsonMiddleware:
    """Compress complete JSON answers for clients that accept gzip.

    Only whole ``application/json`` bodies are touched. Event streams, NDJSON, stored asset
    bytes and range responses keep their framing, and the pairing answer, which carries the one
    token the gateway ever sends, is never compressed.
    """

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if (
            scope["type"] != "http"
            or scope["path"] == "/v1/pair"
            or not _accepts_gzip(scope["headers"])
        ):
            await self.app(scope, receive, send)
            return

        held: Message | None = None

        async def compressing_send(message: Message) -> None:
            nonlocal held
            if message["type"] == "http.response.start":
                headers = message.get("headers", ())
                # An entity tag names stored bytes that a client may resume by range.
                if _is_json(headers) and not any(
                    _header(headers, name) for name in ("content-encoding", "etag")
                ):
                    held = message
                    return
            elif held is not None:
                start, held = held, None
                body = message.get("body", b"")
                if not message.get("more_body") and len(body) >= _GZIP_MIN_BYTES:
                    if len(body) > _GZIP_THREAD_BYTES:
                        body = await run_in_threadpool(gzip.compress, body, _GZIP_LEVEL)
                    else:
                        body = gzip.compress(body, _GZIP_LEVEL)
                    headers = MutableHeaders(raw=list(start["headers"]))
                    headers["Content-Encoding"] = "gzip"
                    headers["Content-Length"] = str(len(body))
                    headers.add_vary_header("Accept-Encoding")
                    start = {**start, "headers": headers.raw}
                    message = {**message, "body": body}
                await send(start)
            await send(message)

        await self.app(scope, receive, compressing_send)


def _error_for_status(status: int) -> GatewayError:
    code = _STATUS_CODES.get(status)
    if code is None:
        code = "upstream_error" if status >= 500 else "invalid_request"
    message = _STATUS_MESSAGES.get(status, "Request failed.")
    return GatewayError(code, message, status=status)


def _error_response(error: GatewayError) -> JSONResponse:
    response = JSONResponse({"error": error.body}, status_code=error.status)
    response.headers["Cache-Control"] = "no-store"
    response.headers["X-Content-Type-Options"] = "nosniff"
    return response


def _log_internal(scope: Scope, exc: BaseException) -> None:
    """Log the failure class only; messages, headers and bodies may hold secrets."""
    path = scope.get("path", "")
    if path.startswith(PREVIEW_PREFIX):
        path = PREVIEW_PREFIX + "<redacted>"
    path = "".join(ch if ch.isprintable() else "?" for ch in path[:256])
    logger.error(
        "unhandled %s on %s %s",
        type(exc).__name__,
        scope.get("method", ""),
        path,
    )


class ErrorMiddleware:
    """Answer unhandled failures with the envelope and convert plain HTTP errors.

    Starlette's own exception handlers already turn routed ``HTTPException``s into
    the envelope; this middleware covers failures raised before the router (auth,
    body limit) and any response a route emits as a non-JSON error. Scoped preview
    errors pass through untouched so they stay a bare 404.
    """

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        path = scope.get("path", "")
        started = False
        suppressed = False

        async def guarded_send(message: Message) -> None:
            nonlocal started, suppressed
            if suppressed:
                return
            if message["type"] == "http.response.start":
                if (
                    message.get("status", 0) >= 400
                    and not _is_preview_path(path)
                    and not _is_json(message.get("headers", ()))
                ):
                    started = True
                    suppressed = True
                    await _error_response(_error_for_status(message["status"]))(
                        scope, receive, send
                    )
                    return
                started = True
            await send(message)

        try:
            await self.app(scope, receive, guarded_send)
        except ClientDisconnect:
            return
        except GatewayError as exc:
            if started:
                _log_internal(scope, exc)
                return
            await _error_response(exc)(scope, receive, send)
        except Exception as exc:
            _log_internal(scope, exc)
            if started:
                return
            await _error_response(
                GatewayError("internal", "Internal server error.", status=500)
            )(scope, receive, send)


async def _gateway_error_handler(request: Request, exc: Exception) -> Response:
    if not isinstance(exc, GatewayError):
        return _error_response(
            GatewayError("internal", "Internal server error.", status=500)
        )
    if _is_preview_path(request.url.path):
        return Response(status_code=404)
    return _error_response(exc)


async def _http_error_handler(request: Request, exc: Exception) -> Response:
    if not isinstance(exc, StarletteHTTPException):
        return _error_response(
            GatewayError("internal", "Internal server error.", status=500)
        )
    if _is_preview_path(request.url.path) and exc.status_code >= 400:
        return Response(status_code=404)
    return _error_response(_error_for_status(exc.status_code))


def _amr_status() -> dict[str, Any]:
    try:
        _, base_url, _ = _amr_config()
    except GatewayError:
        # Never publish an invalid URL: it can contain credentials or a signed query.
        return {"configured": False, "baseUrl": DEFAULT_AMR_BASE_URL}
    return {"configured": True, "baseUrl": base_url}


def _pipeline_status() -> dict[str, Any]:
    try:
        find_chromium()
    except ChromiumNotFound:
        chromium = False
    else:
        chromium = True
    return {
        "ffmpeg": shutil.which("ffmpeg") is not None,
        "ffprobe": shutil.which("ffprobe") is not None,
        "chromium": chromium,
        "mediaVersion": MEDIA_VERSION,
    }


async def health(request: Request) -> JSONResponse:
    return JSONResponse(
        {
            "ok": True,
            "name": NAME,
            "version": VERSION,
            "tls": bool(getattr(request.app.state, "tls", False)),
        }
    )


async def status(request: Request) -> JSONResponse:
    state = request.app.state
    open_design: dict[str, Any] = {
        "reachable": False,
        "daemonUrl": state.od.daemon_url,
        "version": None,
        "renderer": "none",
    }
    try:
        summary = await state.od.status()
    except Exception as exc:  # a down daemon must not break the status route
        logger.warning("open design status unavailable: %s", type(exc).__name__)
    else:
        if isinstance(summary, dict):
            open_design["reachable"] = bool(summary.get("reachable"))
            daemon_url = summary.get("daemonUrl")
            if isinstance(daemon_url, str) and daemon_url:
                open_design["daemonUrl"] = daemon_url
            version = summary.get("version")
            open_design["version"] = version if isinstance(version, str) else None
            renderer = summary.get("renderer")
            if renderer in _OD_RENDERERS:
                open_design["renderer"] = renderer

    budget = state.jobs.budget()
    if inspect.isawaitable(budget):
        budget = await budget

    return JSONResponse(
        {
            "gateway": {"name": NAME, "version": VERSION},
            "amr": _amr_status(),
            "openDesign": open_design,
            "pipeline": _pipeline_status(),
            "budget": {
                "paidPerDay": budget.get("paidPerDay"),
                "usedToday": budget.get("usedToday"),
            },
        }
    )


@asynccontextmanager
async def _lifespan(app: Starlette) -> AsyncIterator[None]:
    try:
        yield
    finally:
        try:
            app.state.jobs.close()
            app.state.assets.close()
        finally:
            await app.state.od.aclose()
            await aclose_clients()


def create_app(
    data_dir: Path,
    *,
    od_url: str | None = None,
    tls: bool = False,
    paid_per_day: int = 20,
    draft_model: str = DEFAULT_DRAFT_MODEL,
) -> Starlette:
    """Build the gateway application bound to ``data_dir``."""
    root = Path(data_dir).expanduser().resolve()
    root.mkdir(parents=True, exist_ok=True)

    daemon_url = (
        (od_url or os.environ.get("OD_DAEMON_URL") or DEFAULT_OD_DAEMON_URL)
        .strip()
        .rstrip("/")
    ) or DEFAULT_OD_DAEMON_URL
    od_token = (os.environ.get("OD_API_TOKEN") or "").strip() or None

    app = Starlette(
        routes=[
            Route("/v1/health", health, methods=["GET"]),
            Route("/v1/status", status, methods=["GET"]),
            *auth_routes,
            *jobs_routes,
            *assets_routes,
            *amr_routes,
            *pipeline_routes,
            *od_routes,
        ],
        lifespan=_lifespan,
        exception_handlers={
            GatewayError: _gateway_error_handler,
            StarletteHTTPException: _http_error_handler,
        },
    )

    app.router.redirect_slashes = False

    state = app.state
    state.data_dir = root
    state.od_url = daemon_url
    state.od_token = od_token
    state.tls = bool(tls)
    state.draft_model = draft_model
    state.auth = Auth(root)
    state.jobs = Jobs(root, paid_per_day)
    state.assets = Assets(root, state.jobs.emit)
    state.od = OpenDesign(state.od_url, state.od_token)

    # Added innermost first: the last middleware added runs first.
    app.add_middleware(GzipJsonMiddleware)
    app.add_middleware(JsonBodyLimitMiddleware)
    app.add_middleware(AuthMiddleware)
    app.add_middleware(ErrorMiddleware)
    return app
