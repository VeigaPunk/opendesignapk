"""Compact projection for the large Open Design catalogs.

``?summary=1`` answers ``{items, total}``; the route handler applies the normal
proxy scrub afterwards. This module only projects fields and never calls the
daemon.
"""

from __future__ import annotations

from typing import Any

from .errors import GatewayError

__all__ = ["catalog_summary"]

_SUMMARY_LIMIT = 280


def _invalid(key: str) -> GatewayError:
    return GatewayError(
        "upstream_error",
        f"Open Design daemon returned an invalid {key} catalog",
        retryable=True,
        status=502,
    )


def _compact(value: Any) -> str | None:
    if not isinstance(value, str) or not (text := " ".join(value.split())):
        return None
    if len(text) > _SUMMARY_LIMIT:
        text = text[: _SUMMARY_LIMIT - 1].rstrip() + "…"
    return text


def _summary(item: dict[str, Any]) -> str | None:
    manifest = item.get("manifest")
    fallbacks = (
        item.get("summary"),
        item.get("description"),
        manifest.get("description") if isinstance(manifest, dict) else None,
    )
    return next((text for value in fallbacks if (text := _compact(value))), None)


def _label(value: Any) -> str | None:
    """A provenance label is a short string, never a filesystem path."""
    if not isinstance(value, str):
        return None
    value = value.strip()
    if value and len(value) <= 64 and "/" not in value and "\\" not in value:
        return value
    return None


def _project(raw: Any, key: str) -> dict[str, Any]:
    if not isinstance(raw, dict):
        raise _invalid(key)
    identifier = raw.get("id")
    if not isinstance(identifier, str) or not identifier.strip():
        raise _invalid(key)
    item: dict[str, Any] = {"id": identifier}
    for field in ("name", "title", "category"):
        value = raw.get(field)
        if isinstance(value, str) and value.strip():
            item[field] = value
    if (summary := _summary(raw)) is not None:
        item["summary"] = summary
    kinds = (raw.get("sourceKind"), raw.get("source")) if key == "plugins" else (
        raw.get("source"),
        raw.get("sourceKind"),
    )
    if (source := next((label for value in kinds if (label := _label(value))), None)):
        item["source"] = source
    installed = raw.get("installed")
    installed_at = raw.get("installedAt")
    if isinstance(installed, bool):
        item["installed"] = installed
    elif (
        key == "plugins"
        and isinstance(installed_at, (int, float))
        and not isinstance(installed_at, bool)
    ):
        item["installed"] = True
    return item


def catalog_summary(payload: Any, key: str) -> dict[str, Any]:
    """Project ``{key: [...]}`` (or a list) to ``{items, total}``.

    Malformed catalogs raise ``upstream_error``.
    """
    items = payload.get(key) if isinstance(payload, dict) else payload
    if not isinstance(items, list):
        raise _invalid(key)
    projected = [_project(item, key) for item in items]
    return {"items": projected, "total": len(projected)}
