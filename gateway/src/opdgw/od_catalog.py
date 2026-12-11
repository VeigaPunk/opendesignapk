"""Compact list projection for the large Open Design catalogs.

The daemon's plugin, skill and design-system lists carry full records: nested
manifests, prompt bodies, host-local paths and install metadata. A mobile list
screen only needs a small flat record, so ``?summary=1`` answers
``{items:[…], total}`` while the raw daemon array stays the default.

This module never talks to the daemon and never mutates its payload; the route
handler fetches the full catalog, projects it here and then applies the normal
proxy scrub to the result.
"""

from __future__ import annotations

import re
from typing import Any

from .errors import GatewayError

__all__ = ["catalog_summary"]

#: One description becomes one bounded line so a catalog summary stays compact.
_SUMMARY_LIMIT = 280

#: Provenance labels such as ``built-in``, ``bundled`` or ``marketplace``.
#: A label never carries a path separator, drive letter or URL scheme.
_SOURCE_LABEL = re.compile(r"[A-Za-z][A-Za-z0-9._ +-]{0,63}")

#: Absolute host paths and file URLs must never survive a projection.
_FILE_URL = re.compile(r"\bfile://\S+", re.IGNORECASE)
_HOST_PATH = re.compile(
    r"(?<![\w./-])/(?:home|root|tmp|var|mnt|srv|opt|usr|etc|fast|Users)(?:/[\w.@%+-]+)+"
)
_WINDOWS_PATH = re.compile(r"\b[A-Za-z]:\\[^\s\"']+")
_HOME_PATH = re.compile(r"(?<![\w./-])~/[^\s\"']*")
_REDACTED = "[redacted]"


def _invalid(key: str) -> GatewayError:
    return GatewayError(
        "upstream_error",
        f"Open Design daemon returned an invalid {key} catalog",
        retryable=True,
        status=502,
    )


def _text(value: Any) -> str | None:
    """Return one flat, display-safe string, or ``None`` for another JSON type."""
    if not isinstance(value, str):
        return None
    rendered = " ".join(value.split())
    if not rendered:
        return None
    rendered = _FILE_URL.sub(_REDACTED, rendered)
    rendered = _WINDOWS_PATH.sub(_REDACTED, rendered)
    rendered = _HOME_PATH.sub(_REDACTED, rendered)
    return _HOST_PATH.sub(_REDACTED, rendered)


def _compact(text: str) -> str:
    if len(text) <= _SUMMARY_LIMIT:
        return text
    return text[: _SUMMARY_LIMIT - 1].rstrip() + "…"


def _summary(item: dict[str, Any]) -> str | None:
    for candidate in (item.get("summary"), item.get("description")):
        text = _text(candidate)
        if text is not None:
            return _compact(text)
    manifest = item.get("manifest")
    if isinstance(manifest, dict):
        text = _text(manifest.get("description"))
        if text is not None:
            return _compact(text)
    return None


def _source(item: dict[str, Any]) -> str | None:
    """Return a safe provenance label.

    Plugin records put a host filesystem path in ``source`` and the useful
    label (``bundled``, ``marketplace``, …) in ``sourceKind``. Skills and
    design systems already carry a label in ``source``.
    """
    for candidate in (item.get("source"), item.get("sourceKind")):
        if not isinstance(candidate, str):
            continue
        label = candidate.strip()
        if _SOURCE_LABEL.fullmatch(label) is not None:
            return label
    return None


def _item(raw: Any, key: str) -> dict[str, Any]:
    if not isinstance(raw, dict):
        raise _invalid(key)
    identifier = _text(raw.get("id"))
    if identifier is None:
        raise _invalid(key)
    projected: dict[str, Any] = {"id": identifier}
    for field in ("name", "title"):
        value = _text(raw.get(field))
        if value is not None:
            projected[field] = value
    summary = _summary(raw)
    if summary is not None:
        projected["summary"] = summary
    category = _text(raw.get("category"))
    if category is not None:
        projected["category"] = category
    source = _source(raw)
    if source is not None:
        projected["source"] = source
    installed = raw.get("installed")
    if isinstance(installed, bool):
        projected["installed"] = installed
    return projected


def catalog_summary(payload: Any, key: str) -> dict[str, Any]:
    """Project one decoded daemon catalog payload to ``{items, total}``.

    ``payload`` is the decoded JSON object (``{key: [...]}``) or an already
    unwrapped list. ``key`` names the daemon wrapper field: ``plugins``,
    ``skills`` or ``designSystems``. Items keep only the flat contract fields
    ``id, name?, title?, summary?, category?, source?, installed?``; nested
    records, bodies and host paths are dropped rather than copied.

    Any payload that is not an object with a list under ``key`` (or a list of
    objects with string ids) is an invalid upstream shape and raises
    ``upstream_error``.
    """
    if isinstance(payload, dict):
        items = payload.get(key)
    elif isinstance(payload, list):
        items = payload
    else:
        items = None
    if not isinstance(items, list):
        raise _invalid(key)
    projected = [_item(item, key) for item in items]
    return {"items": projected, "total": len(projected)}
