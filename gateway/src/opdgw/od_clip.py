"""Parsing one web clip and building the reference page it leaves in a project."""

from __future__ import annotations

import base64
import binascii
import re
import urllib.parse
import uuid
from dataclasses import dataclass
from typing import Any

from .od_common import _CONTROL, _bad_request, _safe_id, _upstream_invalid

#: JSON uploads carried in one request body (the app-level cap is 1 MiB).
_MAX_CLIP_HTML_BYTES = 16 * 1024 * 1024
_MAX_CLIP_SCREENSHOT_BYTES = 10 * 1024 * 1024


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
