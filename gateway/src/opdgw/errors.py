"""Error envelope, request parsing and pagination helpers shared by every route.

Every non-2xx answer is the contract envelope::

    {"error": {"code": "<snake_case>", "message": "<human>",
               "retryable": <bool>, "detail": {...}?}}

The helpers here never echo credentials, request bodies or upstream diagnostics into
messages or logs; route handlers raise :class:`GatewayError` with a safe message.
"""

from __future__ import annotations

import json
import math
from datetime import UTC, datetime
from typing import Any

from starlette.requests import Request

__all__ = [
    "DEFAULT_PAGE_LIMIT",
    "MAX_CURSOR_LENGTH",
    "MAX_JSON_BYTES",
    "MAX_PAGE_LIMIT",
    "GatewayError",
    "json_body",
    "now",
    "page",
    "require_str",
]

#: JSON request bodies are capped at 1 MiB, independent of Content-Length.
MAX_JSON_BYTES = 1024 * 1024

DEFAULT_PAGE_LIMIT = 50
MAX_PAGE_LIMIT = 200
MAX_CURSOR_LENGTH = 1024

#: Contract error code -> HTTP status.
CODE_STATUS: dict[str, int] = {
    "unauthorized": 401,
    "forbidden": 403,
    "not_found": 404,
    "invalid_request": 400,
    "confirmation_required": 409,
    "budget_exceeded": 429,
    "conflict": 409,
    "payload_too_large": 413,
    "not_configured": 503,
    "upstream_unreachable": 502,
    "upstream_error": 502,
    "auth_failed": 502,
    "quota_exceeded": 402,
    "rate_limited": 429,
    "model_not_found": 404,
    "disclosure_unacknowledged": 409,
    "internal": 500,
    # Codes raised by the trndsttr-media clients; kept so a wrapped error keeps a
    # sensible status even when the caller does not pass one explicitly.
    "invalid_arguments": 400,
    "api_error": 502,
    "asset_error": 502,
    "network_error": 502,
    "timeout": 504,
    "job_failed": 502,
    "operator_required": 409,
    "selector_required": 409,
    "unavailable": 503,
    "insufficient_scope": 403,
    "transport_error": 502,
    "content_uri_unresolved": 502,
}

_DEFAULT_MESSAGE = "Request failed."


class GatewayError(Exception):
    """An error with a stable machine code and a display-safe message.

    ``body`` is the inner ``error`` object of the contract envelope; ``status`` is
    the HTTP status. When ``status`` is omitted the code's contract status is used
    and unknown codes fall back to 500.
    """

    def __init__(
        self,
        code: str,
        message: str,
        *,
        detail: dict[str, Any] | None = None,
        retryable: bool = False,
        status: int | None = None,
    ) -> None:
        if not isinstance(code, str) or not code:
            raise ValueError("GatewayError requires a non-empty string code")
        text = str(message).strip() or _DEFAULT_MESSAGE
        self.code = code
        self.message = text
        self.detail = detail
        self.retryable = bool(retryable)
        self.status = int(status) if status is not None else CODE_STATUS.get(code, 500)
        body: dict[str, Any] = {"code": code, "message": text, "retryable": self.retryable}
        if detail is not None:
            body["detail"] = detail
        self.body = body
        super().__init__(text)


def _too_large() -> GatewayError:
    return GatewayError(
        "payload_too_large",
        "JSON request body exceeds 1 MiB.",
        detail={"limitBytes": MAX_JSON_BYTES},
        status=413,
    )


def _declared_length(raw: str | None) -> int | None:
    if raw is None:
        return None
    raw = raw.strip()
    if not raw.isascii() or not raw.isdigit():
        return None
    return int(raw) if len(raw) <= 20 else MAX_JSON_BYTES + 1


def _reject_constant(value: str) -> None:
    raise ValueError(f"unsupported JSON constant: {value}")


def _finite_float(value: str) -> float:
    number = float(value)
    if not math.isfinite(number):
        raise ValueError("non-finite JSON number")
    return number


async def _read_limited(request: Request) -> bytes:
    """Read the request body without ever buffering more than the JSON cap."""
    chunks: list[bytes] = []
    total = 0
    async for chunk in request.stream():
        total += len(chunk)
        if total > MAX_JSON_BYTES:
            raise _too_large()
        if chunk:
            chunks.append(chunk)
    return b"".join(chunks)


async def json_body(request: Request) -> dict[str, Any]:
    """Parse an object-shaped JSON request body, capped at 1 MiB.

    The cap is enforced while streaming, so a chunked body cannot bypass it. An
    empty, malformed or non-object body is an ``invalid_request``.
    """
    declared = _declared_length(request.headers.get("content-length"))
    if declared is not None and declared > MAX_JSON_BYTES:
        raise _too_large()
    raw = await _read_limited(request)
    if not raw.strip():
        raise GatewayError("invalid_request", "A JSON object body is required.")
    try:
        data = json.loads(raw.decode("utf-8"), parse_constant=_reject_constant, parse_float=_finite_float)
        # Python accepts unpaired escaped surrogates that SQLite and UTF-8 responses cannot encode.
        if b"\\ud" in raw or b"\\uD" in raw:
            json.dumps(data, ensure_ascii=False).encode("utf-8")
    except (ValueError, RecursionError):
        raise GatewayError("invalid_request", "The request body is not valid JSON.") from None
    if not isinstance(data, dict):
        raise GatewayError("invalid_request", "The request body must be a JSON object.")
    return data


def require_str(data: dict[str, Any], key: str) -> str:
    """Return a trimmed non-empty string field or raise ``invalid_request``."""
    value = data.get(key)
    stripped = value.strip() if isinstance(value, str) else ""
    if not stripped:
        raise GatewayError(
            "invalid_request",
            f"'{key}' is required.",
            detail={"field": key},
        )
    return stripped


def now() -> str:
    """Current UTC time as an ISO-8601 string with millisecond precision."""
    return (
        datetime.now(UTC)
        .isoformat(timespec="milliseconds")
        .replace("+00:00", "Z")
    )


def page(request: Request) -> tuple[int, str | None]:
    """Return ``(limit, cursor)`` for a list route.

    ``limit`` defaults to 50 and is clamped to 200; a non-positive or non-integer
    value is an ``invalid_request``. An empty cursor means "from the start".
    """
    raw_limit = request.query_params.get("limit")
    if raw_limit is None or not raw_limit.strip():
        limit = DEFAULT_PAGE_LIMIT
    else:
        try:
            limit = int(raw_limit.strip(), 10)
        except ValueError:
            raise GatewayError("invalid_request", "'limit' must be a whole number.") from None
        if limit < 1:
            raise GatewayError("invalid_request", "'limit' must be at least 1.")
        limit = min(limit, MAX_PAGE_LIMIT)
    cursor = (request.query_params.get("cursor") or "").strip() or None
    if cursor is not None and len(cursor) > MAX_CURSOR_LENGTH:
        raise GatewayError("invalid_request", "'cursor' is too long.")
    return limit, cursor
