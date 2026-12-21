"""Ids, relative paths and refusals shared by the Open Design proxy modules."""

from __future__ import annotations

import re
import urllib.parse
from typing import Any

from .errors import GatewayError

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


def _bad_request(message: str) -> GatewayError:
    return GatewayError("invalid_request", message, retryable=False, status=400)


def _not_found(message: str = "Unknown Open Design route") -> GatewayError:
    return GatewayError("not_found", message, retryable=False, status=404)


def _upstream_invalid(message: str) -> GatewayError:
    return GatewayError("upstream_error", message, retryable=True, status=502)


def _response_too_large() -> GatewayError:
    return GatewayError(
        "payload_too_large", "Open Design response is too large", retryable=False, status=413
    )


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


def _version_id(value: Any) -> str:
    if not isinstance(value, str) or not _VERSION_ID_PATTERN.fullmatch(value):
        raise _bad_request("Open Design file version id is missing or invalid")
    return value
