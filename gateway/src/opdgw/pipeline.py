"""Compose, platform and media-pipeline routes (``/v1/compose``, ``/v1/platforms``, ``/v1/media``).

Long operations become Jobs; reads stay synchronous. Request bodies are normalized
here so a client never supplies a host path, an executable, a template path or a
browser/platform URL. Everything that transforms media calls the ``trndsttr_media``
library directly (never its CLI) and propagates synthetic provenance from the
background/source asset to every derived asset.
"""

from __future__ import annotations

import argparse
import copy
import json
import math
import os
import shutil
from collections.abc import Callable
from pathlib import Path
from typing import Any

from starlette.requests import Request
from starlette.responses import JSONResponse
from starlette.routing import Route
from trndsttr_media import compose, media, upload
from trndsttr_media.clients import vimeo as vimeo_client
from trndsttr_media.clients import webbridge as webbridge_client
from trndsttr_media.clients.common import ENTRY_URLS
from trndsttr_media.platforms import FRAMES, PlatformError, list_platforms, load_platform

from .errors import GatewayError, json_body, now, require_str

PLATFORM_NAMES = {
    "youtube": "YouTube",
    "vimeo": "Vimeo",
    "tiktok": "TikTok",
    "x": "X",
    "pornhub": "Pornhub",
}

TEMPLATE_LABELS = {
    "title-band": (
        "Title Band",
        "Centered translucent band with an accent rule; up to {max_lines} title lines.",
    ),
    "lower-third": (
        "Lower Third",
        "Bottom-aligned title over a dark gradient with an accent rule; up to {max_lines} title lines.",
    ),
}

UPLOAD_SURFACES = ("api", "webbridge", "agent-browser")
UPLOAD_ACTIONS = {
    "api": frozenset({"upload"}),
    "webbridge": frozenset({"upload", "status", "inspect"}),
    "agent-browser": frozenset({"upload", "status", "inspect"}),
}
LIBRARY_UPLOAD_ACTIONS = {"upload": "attach"}
UPLOAD_SESSION = "opdgw"
VIDEO_MIME = {"mp4": "video/mp4", "mov": "video/quicktime"}
METADATA_MAX_BYTES = 1 << 20
MAX_TITLE = 4000
MAX_SUBTITLE = 1000
MAX_DESCRIPTION = 20000
MAX_GENERATED_ASSETS = 32
MAX_ARTIFACT_NAME = 200

# trndsttr_media upload codes -> gateway error code, HTTP status, retryable.
UPLOAD_ERRORS: dict[str, tuple[str, int, bool]] = {
    "invalid_arguments": ("invalid_request", 400, False),
    "disclosure_unacknowledged": ("disclosure_unacknowledged", 409, False),
    "operator_required": ("confirmation_required", 409, False),
    "selector_required": ("confirmation_required", 409, False),
    "unavailable": ("not_configured", 503, False),
    "auth_failed": ("auth_failed", 502, False),
    "insufficient_scope": ("auth_failed", 502, False),
    "rate_limited": ("rate_limited", 429, True),
    "quota_exceeded": ("quota_exceeded", 402, False),
    "network_error": ("upstream_unreachable", 502, True),
    "transfer_incomplete": ("upstream_error", 502, True),
    "transfer_mismatch": ("upstream_error", 502, False),
    "api_error": ("upstream_error", 502, False),
    "transport_error": ("upstream_error", 502, False),
    "content_uri_unresolved": ("upstream_error", 502, False),
    "file_changed": ("conflict", 409, False),
}


# --------------------------------------------------------------------------- errors


def _invalid(message: str, **detail: Any) -> GatewayError:
    return GatewayError("invalid_request", message, detail=detail or None, status=400)


def _storage_failure(exc: OSError) -> GatewayError:
    detail = {"error": exc.strerror} if exc.strerror else None
    return GatewayError("internal", "asset storage is unavailable", detail=detail, status=500)


def _media_failure(exc: BaseException, replacements: dict[str, str]) -> GatewayError:
    """Translate a library failure without leaking host paths or internals."""
    message = _scrub(str(exc), replacements) or "the media operation failed"
    if isinstance(exc, PlatformError):
        return GatewayError("invalid_request", message, status=400)
    if isinstance(exc, media.MediaError):
        if "executable not found" in message or "chromium not found" in message:
            return GatewayError("not_configured", message, status=503)
        if exc.exit_code == 2:
            return GatewayError("invalid_request", message, status=400)
        return GatewayError("internal", message, status=500)
    return GatewayError("internal", "the media operation failed", status=500)


def _upload_failure(result: dict[str, Any]) -> GatewayError:
    code = result.get("code") if isinstance(result.get("code"), str) else ""
    gateway_code, status, retryable = UPLOAD_ERRORS.get(code, ("upstream_error", 502, False))
    message = result.get("message")
    if not isinstance(message, str) or not message:
        message = "the upload step failed"
    payload = {key: value for key, value in result.items() if key not in ("success", "code", "message")}
    return GatewayError(
        gateway_code,
        message,
        detail={"upload": payload} if payload else None,
        retryable=retryable,
        status=status,
    )


def _scrub(value: Any, replacements: dict[str, str]) -> Any:
    """Replace host paths (longest first) anywhere in a JSON-like value."""
    if isinstance(value, str):
        text = value
        for old in sorted(replacements, key=len, reverse=True):
            if old:
                text = text.replace(old, replacements[old])
        return text
    if isinstance(value, (list, tuple)):
        return [_scrub(item, replacements) for item in value]
    if isinstance(value, dict):
        return {key: _scrub(item, replacements) for key, item in value.items()}
    return value


def _token_replacements() -> dict[str, str]:
    """Map each configured platform upload token value to a redaction marker."""
    values = (os.environ.get(name, "").strip() for name in upload.DEFAULT_TOKEN_ENV.values())
    return {value: "[redacted]" for value in values if value}


def _scrubbed_failure(exc: GatewayError, replacements: dict[str, str]) -> GatewayError:
    """Rebuild a job failure with host paths replaced by stable placeholders."""
    detail = _scrub(exc.detail, replacements) if exc.detail is not None else None
    return GatewayError(
        exc.code,
        _scrub(exc.message, replacements),
        detail=detail,
        retryable=exc.retryable,
        status=exc.status,
    )


def _path_replacements(data_dir: Path, pairs: list[tuple[Path | None, str]]) -> dict[str, str]:
    replacements: dict[str, str] = {}
    for path, name in pairs:
        if path is None:
            continue
        # Absolute paths only. A bare file name ("content", "index.html") is not a host path and
        # rewriting it corrupts unrelated words in results and platform text.
        absolute = str(path)
        if absolute.startswith("/") and len(absolute) > 3:
            replacements[absolute] = name
        replacements[str(data_dir)] = "<data>"
    return replacements


def _work_replacements(base: dict[str, str], directory: Path) -> dict[str, str]:
    replacements = dict(base)
    replacements[str(directory)] = "<work>"
    return replacements


# --------------------------------------------------------------------------- inputs


def _required(data: dict[str, Any], key: str, *, maximum: int | None = None) -> str:
    value = require_str(data, key)
    if not value.strip():
        raise _invalid(f"{key} must not be empty")
    if maximum is not None and len(value) > maximum:
        raise _invalid(f"{key} is too long")
    if "\x00" in value:
        raise _invalid(f"{key} must not contain NUL characters")
    return value


def _optional_text(data: dict[str, Any], key: str, maximum: int | None) -> str | None:
    value = data.get(key)
    if value is None:
        return None
    if not isinstance(value, str):
        raise _invalid(f"{key} must be a string")
    if maximum is not None and len(value) > maximum:
        raise _invalid(f"{key} is too long")
    if "\x00" in value:
        raise _invalid(f"{key} must not contain NUL characters")
    return value


def _flag(data: dict[str, Any], key: str) -> bool:
    value = data.get(key, False)
    if value is None:
        return False
    if not isinstance(value, bool):
        raise _invalid(f"{key} must be a boolean")
    return value


def _finite_number(value: Any, label: str, *, minimum: float | None = None) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise _invalid(f"{label} must be a number")
    try:
        number = float(value)
    except OverflowError:
        raise _invalid(f"{label} must be finite") from None
    if not math.isfinite(number):
        raise _invalid(f"{label} must be finite")
    if minimum is not None and number < minimum:
        raise _invalid(f"{label} must be at least {minimum:g}")
    return number


def _optional_number(data: dict[str, Any], key: str, *, minimum: float | None = None) -> float | None:
    value = data.get(key)
    if value is None:
        return None
    return _finite_number(value, key, minimum=minimum)


def _frame(data: dict[str, Any]) -> str | None:
    value = data.get("frame")
    if value is None:
        return None
    if not isinstance(value, str) or value not in FRAMES:
        raise _invalid("frame must be one of: " + ", ".join(FRAMES))
    return value


def _fit(data: dict[str, Any]) -> str | None:
    value = data.get("fit")
    if value is None:
        return None
    if not isinstance(value, str) or value not in media.FITS:
        raise _invalid("fit must be one of: " + ", ".join(media.FITS))
    return value


def _clip(data: dict[str, Any]) -> dict[str, float] | None:
    raw = data.get("clip")
    if raw is None:
        return None
    if not isinstance(raw, dict):
        raise _invalid("clip must be an object with start and duration", clip=raw)
    if set(raw) - {"start", "duration"}:
        raise _invalid("clip must contain only start and duration", clip=raw)
    try:
        start = _finite_number(raw.get("start"), "clip.start", minimum=0)
        duration = _finite_number(raw.get("duration"), "clip.duration")
    except GatewayError as exc:
        raise _invalid(exc.message, clip=raw) from None
    if duration <= 0:
        raise _invalid("clip.duration must be positive", clip=raw)
    return {"start": start, "duration": duration}


def _string_list(data: dict[str, Any], key: str, *, maximum: int) -> list[str]:
    raw = data.get(key)
    if raw is None:
        return []
    if not isinstance(raw, list):
        raise _invalid(f"{key} must be a list of strings")
    if len(raw) > maximum:
        raise _invalid(f"{key} has too many entries")
    values: list[str] = []
    for item in raw:
        if not isinstance(item, str) or not item.strip() or "\x00" in item:
            raise _invalid(f"{key} must be a list of non-empty strings")
        if len(item) > MAX_ARTIFACT_NAME:
            raise _invalid(f"{key} contains an overlong identifier")
        values.append(item)
    return list(dict.fromkeys(values))


def _trimmed_text(value: str, field: str, limit: Any,
                  trimmed: list[dict[str, Any]]) -> str:
    if isinstance(limit, int) and not isinstance(limit, bool) and len(value) > limit:
        trimmed.append({"field": field, "limit": limit, "originalChars": len(value)})
        return value[:limit]
    return value


def _trimmed_tags(tags: Any, limit: Any, trimmed: list[dict[str, Any]]) -> Any:
    if tags is None or not isinstance(tags, list) or not isinstance(limit, int):
        return tags
    if isinstance(limit, bool) or not all(isinstance(tag, str) for tag in tags):
        return tags
    joined = ",".join(tags)
    if len(joined) <= limit:
        return tags
    trimmed.append({"field": "tags", "limit": limit, "originalChars": len(joined)})
    kept: list[str] = []
    used = 0
    for tag in tags:
        separator = 1 if kept else 0
        room = limit - used - separator
        if room <= 0:
            break
        piece = tag[:room]
        if not piece.strip():
            break
        kept.append(piece)
        used += separator + len(piece)
        if len(piece) < len(tag):
            break
    return kept


def _load_platform(platform_id: str) -> dict[str, Any]:
    try:
        return load_platform(platform_id)
    except PlatformError as exc:
        message = str(exc)
        if "none found in" in message:
            message = f"unknown platform {platform_id!r}"
        raise _invalid(message) from None
    except OSError:
        raise GatewayError("not_configured", "the platform profile cannot be read", status=503) from None


def _require_file(path: Path) -> None:
    if not path.is_file():
        raise GatewayError("not_found", "the asset file is missing", status=404)


def _asset_name(asset: dict[str, Any]) -> str:
    name = asset.get("name")
    if isinstance(name, str):
        cleaned = name.replace("\\", "/").rsplit("/", 1)[-1]
        if cleaned:
            return cleaned[:MAX_ARTIFACT_NAME]
    return "asset"


# --------------------------------------------------------------------------- provenance


def _asset_synthetic(asset: dict[str, Any]) -> bool:
    """Synthetic per the shared rule: flagged asset, AMR origin, or provenance says so."""
    if asset.get("synthetic") is True or asset.get("origin") == "amr":
        return True
    provenance = asset.get("provenance")
    if not isinstance(provenance, dict):
        return False
    if provenance.get("synthetic") is True:
        return True
    request = provenance.get("request")
    references = request.get("references") if isinstance(request, dict) else None
    if isinstance(references, list):
        for reference in references:
            if isinstance(reference, dict) and reference.get("synthetic") is True:
                return True
    source = provenance.get("gateway_source")
    return isinstance(source, dict) and source.get("synthetic") is True


def _generation_manifest(asset: dict[str, Any]) -> dict[str, Any]:
    """A schema_version 1 manifest for ``media.build_metadata``, derived from an asset DTO."""
    provenance = asset.get("provenance")
    manifest: dict[str, Any] = copy.deepcopy(provenance) if isinstance(provenance, dict) else {}
    manifest["schema_version"] = 1
    manifest.setdefault("kind", asset.get("kind"))
    manifest.setdefault("role", None)
    manifest.setdefault("platform", None)
    manifest.setdefault("provider", asset.get("origin"))
    manifest.setdefault("model", None)
    request = manifest.get("request")
    if not isinstance(request, dict):
        manifest["request"] = {
            "prompt": None,
            "negative_prompt": None,
            "width": None,
            "height": None,
            "duration_seconds": None,
            "seed": None,
            "references": [],
        }
    manifest.setdefault("provider_task_id", None)

    output = manifest.get("output")
    if not isinstance(output, dict):
        output = {}
    name = str(asset.get("name") or output.get("name") or "asset").replace("\\", "/").rsplit("/", 1)[-1]
    output["name"] = name or "asset"
    if isinstance(asset.get("sha256"), str):
        output["sha256"] = asset["sha256"]
    output.setdefault("sha256", None)
    output.setdefault("bytes", asset.get("bytes"))
    output.setdefault("width", asset.get("width"))
    output.setdefault("height", asset.get("height"))
    output.setdefault("duration_seconds", asset.get("durationSec"))
    output.setdefault("postprocess", [])
    manifest["output"] = output

    manifest["synthetic"] = bool(manifest.get("synthetic") is True or _asset_synthetic(asset))
    manifest.setdefault("started_at", asset.get("createdAt"))
    manifest.setdefault("finished_at", asset.get("createdAt"))
    manifest.setdefault("evidence", "gateway")
    return manifest


def _render_provenance(report: dict[str, Any], asset: dict[str, Any], synthetic: bool,
                       display_name: str) -> dict[str, Any]:
    provenance = copy.deepcopy(report)
    provenance["synthetic"] = synthetic
    provenance["generatedFrom"] = [asset.get("id")]
    provenance["gateway_source"] = {
        "assetId": asset.get("id"),
        "name": _asset_name(asset),
        "sha256": asset.get("sha256"),
        "synthetic": synthetic,
    }
    source = provenance.get("input")
    if isinstance(source, dict):
        source["name"] = _asset_name(asset)
        source["assetId"] = asset.get("id")
    output = provenance.get("output")
    if isinstance(output, dict):
        output["name"] = display_name
    return provenance


def _poster_provenance(report: dict[str, Any], asset: dict[str, Any], synthetic: bool,
                       display_name: str, poster_path: Path, poster_at: float) -> dict[str, Any]:
    poster = report.get("poster")
    poster = poster if isinstance(poster, dict) else {}
    sha = poster.get("sha256")
    if not isinstance(sha, str):
        sha = media.sha256_file(poster_path)
    stamp = now()
    return {
        "schema_version": 1,
        "kind": "image",
        "role": "poster",
        "platform": report.get("platform"),
        "provider": "ffmpeg",
        "model": None,
        "request": {
            "prompt": None,
            "negative_prompt": None,
            "width": poster.get("width"),
            "height": poster.get("height"),
            "duration_seconds": None,
            "seed": None,
            "references": [{"name": _asset_name(asset), "sha256": asset.get("sha256"), "role": "source"}],
        },
        "provider_task_id": None,
        "output": {
            "name": display_name,
            "sha256": sha,
            "bytes": poster_path.stat().st_size,
            "width": poster.get("width"),
            "height": poster.get("height"),
            "duration_seconds": None,
            "postprocess": [f"ffmpeg frame at {poster_at:g}s"],
        },
        "synthetic": synthetic,
        "generatedFrom": [asset.get("id")],
        "started_at": stamp,
        "finished_at": stamp,
        "evidence": "empirically_tested",
        "gateway_source": {
            "assetId": asset.get("id"),
            "name": _asset_name(asset),
            "sha256": asset.get("sha256"),
            "synthetic": synthetic,
        },
    }


# --------------------------------------------------------------------------- disclosure


def _disclosure_block(profile: dict[str, Any]) -> dict[str, Any] | None:
    generation = profile.get("generation")
    block = generation.get("disclosure") if isinstance(generation, dict) else None
    return block if isinstance(block, dict) else None


def _operator_step(platform_id: str, block: dict[str, Any] | None) -> str | None:
    if not block:
        return None
    if block.get("surface") == "none":
        return ("No synthetic-media field is declared; disclose the AI-generated content in the "
                "description or caption before publishing.")
    steps = {
        "youtube": ("In YouTube Studio, open Attributes and set 'AI use' to 'Yes' "
                    "(altered or synthetic content) before publishing."),
        "vimeo": ("In Vimeo video settings, open Content and tick 'Includes AI-generated content that "
                  "appears real', then choose Audio and/or Visuals."),
        "tiktok": ("In the TikTok app, open More options and turn on AI-generated content before publishing."),
        "x": ("No AI toggle is documented; disclose the AI-generated content in the post text before publishing."),
        "pornhub": ("In the Pornhub upload form, select the AI-generated content self-declaration "
                    "before publishing."),
    }
    if platform_id in steps:
        return steps[platform_id]
    field = block.get("field")
    if not field:
        return None
    value = json.dumps(block.get("value"), ensure_ascii=False)
    return f"Set '{field}' to {value} in the platform UI before publishing."


def _disclosure_summary(profile: dict[str, Any]) -> dict[str, Any]:
    block = _disclosure_block(profile)
    return {
        "field": block.get("field") if block else None,
        "operatorStep": _operator_step(profile.get("id", ""), block),
    }


def _disclosure_detail(profile: dict[str, Any]) -> dict[str, Any]:
    block = _disclosure_block(profile) or {}
    return {
        "field": block.get("field"),
        "value": block.get("value"),
        "surface": block.get("surface"),
        "operatorStep": _operator_step(profile.get("id", ""), block),
    }


def _nested_payload(field: str, value: Any) -> dict[str, Any]:
    payload: Any = value
    for part in reversed(field.split(".")):
        payload = {part: payload}
    return payload


def _synthetic_section(profile: dict[str, Any], asset: dict[str, Any], acknowledged: bool) -> dict[str, Any]:
    block = _disclosure_block(profile) or {}
    provenance = asset.get("provenance")
    provenance = provenance if isinstance(provenance, dict) else {}
    section: dict[str, Any] = {
        "declared": True,
        "platform": profile.get("id"),
        "surface": block.get("surface"),
        "field": block.get("field"),
        "value": block.get("value"),
        "operator_step": _operator_step(profile.get("id", ""), block),
        "acknowledged": acknowledged,
        "evidence": "operator_required",
        "assets": [{
            "role": provenance.get("role"),
            "model": provenance.get("model"),
            "sha256": asset.get("sha256"),
        }],
    }
    if block.get("surface") == "api" and isinstance(block.get("field"), str):
        section["planned_api_payload"] = _nested_payload(block["field"], block.get("value"))
    return section


def _merge_synthetic(result: dict[str, Any], profile: dict[str, Any], asset: dict[str, Any],
                     acknowledged: bool) -> None:
    """Add the media asset to a synthetic_media section produced from a metadata document."""
    existing = result.get("synthetic_media")
    if not isinstance(existing, dict):
        result["synthetic_media"] = _synthetic_section(profile, asset, acknowledged)
        return
    items = existing.get("assets")
    if not isinstance(items, list):
        items = []
        existing["assets"] = items
    sha = asset.get("sha256")
    if sha and not any(isinstance(item, dict) and item.get("sha256") == sha for item in items):
        provenance = asset.get("provenance")
        provenance = provenance if isinstance(provenance, dict) else {}
        items.append({"role": provenance.get("role"), "model": provenance.get("model"), "sha256": sha})
    if "acknowledged" not in existing:
        existing["acknowledged"] = acknowledged


# --------------------------------------------------------------------------- platforms


def _transports(platform_id: str, profile: dict[str, Any]) -> list[dict[str, Any]]:
    docs = (profile.get("api") or {}).get("docs_url")
    entry = ENTRY_URLS.get(platform_id)
    api_available = platform_id == "vimeo"
    browser_available = isinstance(entry, str) and entry.startswith("https://")
    transports = [{
        "id": "api",
        "available": api_available,
        "docs": docs if isinstance(docs, str) else None,
        "note": None if api_available else "No native upload client is available for this platform.",
    }]
    for transport_id in ("webbridge", "agent-browser"):
        transports.append({
            "id": transport_id,
            "available": browser_available,
            "entryUrl": entry,
            "note": None if browser_available else "No verified upload page; open the uploader first.",
        })
    return transports


async def list_platforms_route(request: Request) -> JSONResponse:
    entries = []
    for platform_id in list_platforms():
        try:
            profile = load_platform(platform_id)
        except (PlatformError, OSError):
            raise GatewayError(
                "internal",
                "a platform profile is invalid",
                detail={"platform": platform_id},
                status=500,
            ) from None
        entries.append({
            "id": platform_id,
            "name": PLATFORM_NAMES.get(platform_id, platform_id.replace("-", " ").title()),
            "profile": profile,
            "disclosure": _disclosure_summary(profile),
            "transports": _transports(platform_id, profile),
        })
    return JSONResponse(entries)


# --------------------------------------------------------------------------- compose


def _template_entries() -> list[dict[str, Any]]:
    entries = []
    for name in compose.available_templates():
        try:
            _, _, params = compose.load_template(name)
        except media.MediaError:
            continue
        label, description = TEMPLATE_LABELS.get(
            name,
            (name.replace("-", " ").title(),
             "Cover layout with up to {max_lines} title lines and an optional subtitle."),
        )
        entries.append({
            "id": name,
            "name": label,
            "description": description.format(max_lines=int(params["max_lines"])),
        })
    return entries


async def compose_templates_route(request: Request) -> JSONResponse:
    return JSONResponse(_template_entries())


def _cover_suffix(profile: dict[str, Any], platform_id: str) -> str:
    target = ((profile.get("generation") or {}).get("targets") or {}).get("cover")
    if not isinstance(target, dict):
        raise _invalid(f"{platform_id} has no cover target")
    formats = {str(value).lower() for value in target.get("formats") or []}
    if not formats:
        return ".jpg"
    if {"jpg", "jpeg"} & formats:
        return ".jpg"
    if "png" in formats:
        return ".png"
    raise _invalid(f"{platform_id} accepts no cover format this gateway can compose")


def _stage_background(job: Any, source: Path, asset: dict[str, Any], synthetic: bool,
                      replacements: dict[str, str]) -> Path:
    suffix = source.suffix.lower()
    if suffix not in {".png", ".jpg", ".jpeg", ".webp"}:
        suffix = ".png"
    staged = job.directory / f"background{suffix}"
    try:
        try:
            os.link(source, staged)
        except OSError:
            shutil.copyfile(source, staged)
        manifest = _generation_manifest(asset)
        manifest["synthetic"] = synthetic
        output = manifest.setdefault("output", {})
        output["name"] = staged.name
        digest = asset.get("sha256")
        output["sha256"] = digest if isinstance(digest, str) and digest else media.sha256_file(staged)
        output["bytes"] = staged.stat().st_size
        media.write_json_atomic(staged.with_name(staged.name + ".generation.json"), manifest)
    except OSError as exc:
        raise _storage_failure(exc) from None
    except media.MediaError as exc:
        raise _media_failure(exc, replacements) from None
    return staged


async def compose_cover_route(request: Request) -> JSONResponse:
    data = await json_body(request)
    background_id = _required(data, "backgroundAssetId", maximum=MAX_ARTIFACT_NAME)
    title = _required(data, "title", maximum=MAX_TITLE)
    subtitle = _optional_text(data, "subtitle", MAX_SUBTITLE)
    platform_id = _required(data, "platform", maximum=64)
    profile = _load_platform(platform_id)
    suffix = _cover_suffix(profile, platform_id)

    templates = compose.available_templates()
    template = _optional_text(data, "template", MAX_ARTIFACT_NAME)
    if template is None:
        template = compose.DEFAULT_TEMPLATE
    if template not in templates:
        raise _invalid("template must be one of: " + ", ".join(templates))

    assets = request.app.state.assets
    asset = assets.get(background_id)
    if asset.get("kind") != "image":
        raise _invalid("backgroundAssetId must name an image asset")
    background = assets.path(background_id)
    _require_file(background)

    synthetic = _asset_synthetic(asset)
    display_name = f"{platform_id}-cover{suffix}"
    data_dir = request.app.state.data_dir
    replacements = _path_replacements(data_dir, [(background, _asset_name(asset))])
    mime = "image/png" if suffix == ".png" else "image/jpeg"

    def work(job: Any) -> dict[str, Any]:
        if job.cancelled():
            return {}
        work_rep = _work_replacements(replacements, job.directory)
        job.progress("compose", 0.05)
        staged = _stage_background(job, background, asset, synthetic, work_rep)
        output = job.directory / display_name
        try:
            manifest = compose.compose_cover(
                profile, staged, title, output, subtitle=subtitle or None, template=template,
            )
        except media.MediaError as exc:
            raise _media_failure(exc, work_rep) from None
        request_data = manifest.get("request")
        references = request_data.get("references") if isinstance(request_data, dict) else None
        if isinstance(references, list):
            for reference in references:
                if isinstance(reference, dict) and reference.get("role") == "background":
                    reference["name"] = _asset_name(asset)
                    reference["assetId"] = asset.get("id")
                    reference["synthetic"] = synthetic
        if synthetic:
            manifest["synthetic"] = True
        job.progress("store", 0.9)
        saved = assets.add(
            output,
            name=display_name,
            origin="compose",
            job_id=job.id,
            provenance=manifest,
            synthetic=bool(manifest.get("synthetic")),
            mime=mime,
        )
        job.attach(saved["id"])
        return {"asset": saved, "manifest": _scrub(manifest, work_rep)}

    job_data = {
        "backgroundAssetId": background_id,
        "title": title,
        "subtitle": subtitle,
        "template": template,
        "platform": platform_id,
    }
    return _submit(request, "compose.cover", job_data, work, replacements)


# --------------------------------------------------------------------------- media jobs


def _submit(request: Request, kind: str, data: dict[str, Any],
            work: Callable[[Any], dict[str, Any]], replacements: dict[str, str]) -> JSONResponse:
    def guarded(job: Any) -> dict[str, Any]:
        work_rep = _work_replacements(replacements, job.directory)
        try:
            result = work(job)
        except GatewayError as exc:
            raise _scrubbed_failure(exc, work_rep) from None
        return _scrub(result, work_rep)

    job = request.app.state.jobs.submit(kind, data, guarded)
    return JSONResponse(job, status_code=202)


async def media_probe_route(request: Request) -> JSONResponse:
    data = await json_body(request)
    asset_id = _required(data, "assetId", maximum=MAX_ARTIFACT_NAME)
    assets = request.app.state.assets
    asset = assets.get(asset_id)
    path = assets.path(asset_id)
    _require_file(path)
    replacements = _path_replacements(
        request.app.state.data_dir, [(path, _asset_name(asset))],
    )

    def work(job: Any) -> dict[str, Any]:
        if job.cancelled():
            return {}
        work_rep = _work_replacements(replacements, job.directory)
        job.progress("probe", 0.1)
        try:
            return media.probe(path)
        except media.MediaError as exc:
            raise _media_failure(exc, work_rep) from None

    return _submit(request, "media.probe", {"assetId": asset_id}, work, replacements)


def _plan_work(path: Path, asset: dict[str, Any], profile: dict[str, Any], frame: str | None,
               fit: str, clip: dict[str, float] | None, poster_at: float | None,
               replacements: dict[str, str]) -> Callable[[Any], dict[str, Any]]:
    def work(job: Any) -> dict[str, Any]:
        if job.cancelled():
            return {}
        work_rep = _work_replacements(replacements, job.directory)
        job.progress("plan", 0.1)
        try:
            info = media.probe(path)
            return media.plan_media(
                info,
                profile,
                frame=frame,
                fit=fit,
                clip=clip,
                poster_at=poster_at,
                input_name=_asset_name(asset),
            )
        except media.MediaError as exc:
            raise _media_failure(exc, work_rep) from None

    return work


async def media_plan_route(request: Request) -> JSONResponse:
    data = await json_body(request)
    asset_id = _required(data, "assetId", maximum=MAX_ARTIFACT_NAME)
    platform_id = _required(data, "platform", maximum=64)
    profile = _load_platform(platform_id)
    frame = _frame(data)
    fit = _fit(data) or "contain"
    clip = _clip(data)
    poster_at = _optional_number(data, "posterAt", minimum=0)

    assets = request.app.state.assets
    asset = assets.get(asset_id)
    _require_video_source(asset)
    path = assets.path(asset_id)
    _require_file(path)
    replacements = _path_replacements(
        request.app.state.data_dir, [(path, _asset_name(asset))],
    )
    work = _plan_work(path, asset, profile, frame, fit, clip, poster_at, replacements)
    job_data = {
        "assetId": asset_id,
        "platform": platform_id,
        "frame": frame,
        "fit": fit,
        "clip": clip,
        "posterAt": poster_at,
    }
    return _submit(request, "media.plan", job_data, work, replacements)


def _require_video_source(asset: dict[str, Any]) -> None:
    """Plan and render turn a video into a platform deliverable; a still has no duration.

    FFmpeg accepts a PNG as a one-frame input and writes a 0-second MP4 that passes every
    upper-bound check, so the refusal has to happen here, before any work starts.
    """
    kind = asset.get("kind")
    if kind in ("image", "audio", "document"):
        noun = {"image": "A still image", "audio": "An audio file", "document": "A document"}[kind]
        raise GatewayError(
            "invalid_request",
            f"{noun} is not a video source; generate or upload a video clip first.",
            detail={"assetKind": kind},
            status=400,
        )


def _render_container(profile: dict[str, Any], platform_id: str) -> str:
    accepted = set(profile.get("accepted_containers") or [])
    if not accepted or "mp4" in accepted:
        return "mp4"
    if "mov" in accepted:
        return "mov"
    raise _invalid(f"{platform_id} accepts no renderable container")


async def media_render_route(request: Request) -> JSONResponse:
    data = await json_body(request)
    asset_id = _required(data, "assetId", maximum=MAX_ARTIFACT_NAME)
    platform_id = _required(data, "platform", maximum=64)
    profile = _load_platform(platform_id)
    frame = _frame(data)
    fit = _fit(data) or "contain"
    clip = _clip(data)
    poster_at = _optional_number(data, "posterAt", minimum=0)
    container = _render_container(profile, platform_id)
    effective_frame = frame or profile.get("default_frame") or "render"

    assets = request.app.state.assets
    asset = assets.get(asset_id)
    _require_video_source(asset)
    path = assets.path(asset_id)
    _require_file(path)
    synthetic = _asset_synthetic(asset)
    display_name = f"{platform_id}-{effective_frame}.{container}"
    replacements = _path_replacements(
        request.app.state.data_dir, [(path, _asset_name(asset))],
    )

    def work(job: Any) -> dict[str, Any]:
        if job.cancelled():
            return {}
        work_rep = _work_replacements(replacements, job.directory)
        job.progress("render", 0.05)
        output = job.directory / f"render.{container}"
        poster_path = job.directory / "poster.png" if poster_at is not None else None
        try:
            code, report = media.render(
                path,
                output,
                profile,
                frame=frame,
                fit=fit,
                clip=clip,
                poster_at=poster_at,
                poster_out=poster_path,
                overwrite=False,
            )
        except media.MediaError as exc:
            raise _media_failure(exc, work_rep) from None
        checks = report.get("checks") if isinstance(report, dict) else None
        checks = checks if isinstance(checks, list) else []
        failed = code != 0 or not all(
            isinstance(check, dict) and check.get("ok") is True for check in checks
        )
        if failed:
            raise GatewayError(
                "invalid_request",
                "the rendered output did not pass platform verification",
                detail={"checks": _scrub(checks, work_rep)},
                status=400,
            )
        job.progress("store", 0.9)
        provenance = _scrub(_render_provenance(report, asset, synthetic, display_name), work_rep)
        saved = assets.add(
            output,
            name=display_name,
            origin="render",
            job_id=job.id,
            provenance=provenance,
            synthetic=synthetic,
            mime=VIDEO_MIME[container],
        )
        job.attach(saved["id"])

        poster_asset = None
        if poster_at is not None:
            if poster_path is None or not poster_path.is_file():
                raise GatewayError("internal", "the poster frame was not produced", status=500)
            poster_name = f"{platform_id}-poster.png"
            poster_provenance = _poster_provenance(
                report, asset, synthetic, poster_name, poster_path, poster_at,
            )
            poster_asset = assets.add(
                poster_path,
                name=poster_name,
                origin="render",
                job_id=job.id,
                provenance=poster_provenance,
                synthetic=synthetic,
                mime="image/png",
            )
            job.attach(poster_asset["id"])
        return {"asset": saved, "posterAsset": poster_asset, "manifest": provenance}

    job_data = {
        "assetId": asset_id,
        "platform": platform_id,
        "frame": frame,
        "fit": fit,
        "clip": clip,
        "posterAt": poster_at,
    }
    return _submit(request, "media.render", job_data, work, replacements)


async def media_verify_route(request: Request) -> JSONResponse:
    data = await json_body(request)
    asset_id = _required(data, "assetId", maximum=MAX_ARTIFACT_NAME)
    platform_id = _required(data, "platform", maximum=64)
    profile = _load_platform(platform_id)
    assets = request.app.state.assets
    asset = assets.get(asset_id)
    path = assets.path(asset_id)
    _require_file(path)
    replacements = _path_replacements(
        request.app.state.data_dir, [(path, _asset_name(asset))],
    )

    def work(job: Any) -> dict[str, Any]:
        if job.cancelled():
            return {}
        work_rep = _work_replacements(replacements, job.directory)
        job.progress("verify", 0.2)
        try:
            info = media.probe(path)
            checks = media.verify_probe(info, profile, size=path.stat().st_size)
        except media.MediaError as exc:
            raise _media_failure(exc, work_rep) from None
        except OSError as exc:
            raise _storage_failure(exc) from None
        return {
            "kind": "media-verify",
            "schema_version": 1,
            "platform": profile.get("id"),
            "input": {"name": _asset_name(asset)},
            "ok": all(check.get("ok") for check in checks),
            "checks": _scrub(checks, work_rep),
        }

    return _submit(request, "media.verify", {"assetId": asset_id, "platform": platform_id}, work, replacements)


async def media_loudness_route(request: Request) -> JSONResponse:
    data = await json_body(request)
    asset_id = _required(data, "assetId", maximum=MAX_ARTIFACT_NAME)
    assets = request.app.state.assets
    asset = assets.get(asset_id)
    path = assets.path(asset_id)
    _require_file(path)
    replacements = _path_replacements(
        request.app.state.data_dir, [(path, _asset_name(asset))],
    )

    def work(job: Any) -> dict[str, Any]:
        if job.cancelled():
            return {}
        work_rep = _work_replacements(replacements, job.directory)
        job.progress("loudness", 0.2)
        try:
            result = media.loudness(path)
        except media.MediaError as exc:
            raise _media_failure(exc, work_rep) from None
        source = result.get("input")
        if isinstance(source, dict):
            source["name"] = _asset_name(asset)
        return _scrub(result, work_rep)

    return _submit(request, "media.loudness", {"assetId": asset_id}, work, replacements)


async def media_metadata_route(request: Request) -> JSONResponse:
    data = await json_body(request)
    asset_id = _required(data, "assetId", maximum=MAX_ARTIFACT_NAME)
    platform_id = _required(data, "platform", maximum=64)
    profile = _load_platform(platform_id)
    title = _required(data, "title")
    description = _optional_text(data, "description", None)
    tags = data.get("tags")
    chapters = data.get("chapters")
    generated_ids = _string_list(data, "generatedAssetIds", maximum=MAX_GENERATED_ASSETS)
    limits = profile.get("metadata") or {}
    trimmed: list[dict[str, Any]] = []
    title_value = _trimmed_text(title, "title", limits.get("title_max_chars"), trimmed)
    description_value = None if description is None else _trimmed_text(
        description, "description", limits.get("description_max_chars"), trimmed,
    )
    tags_value = _trimmed_tags(tags, limits.get("tags_max_chars"), trimmed)

    assets = request.app.state.assets
    asset = assets.get(asset_id)
    path = assets.path(asset_id)
    _require_file(path)
    manifests = [_generation_manifest(assets.get(generated_id)) for generated_id in generated_ids]
    replacements = _path_replacements(
        request.app.state.data_dir, [(path, _asset_name(asset))],
    )
    display_name = f"{platform_id}-metadata.json"

    def work(job: Any) -> dict[str, Any]:
        if job.cancelled():
            return {}
        work_rep = _work_replacements(replacements, job.directory)
        job.progress("metadata", 0.1)
        try:
            info = media.probe(path)
            document = media.build_metadata(
                info,
                profile,
                input_name=_asset_name(asset),
                title=title_value,
                description=description_value,
                chapters=chapters,
                tags=tags_value,
                generated=manifests,
            )
            source = document.get("input")
            if isinstance(source, dict):
                source["assetId"] = asset_id
        except media.MediaError as exc:
            raise _media_failure(exc, work_rep) from None
        output = job.directory / "metadata.json"
        try:
            media.write_json_atomic(output, document)
        except OSError as exc:
            raise _storage_failure(exc) from None
        job.progress("store", 0.9)
        saved = assets.add(
            output,
            name=display_name,
            origin="metadata",
            job_id=job.id,
            provenance=document,
            synthetic=False,
            mime="application/json",
        )
        job.attach(saved["id"])
        return {"asset": saved, "metadata": _scrub(document, work_rep), "trimmed": trimmed}

    job_data = {
        "assetId": asset_id,
        "platform": platform_id,
        "title": title,
        "description": description,
        "tags": tags,
        "chapters": chapters,
        "generatedAssetIds": generated_ids,
    }
    return _submit(request, "media.metadata", job_data, work, replacements)


# --------------------------------------------------------------------------- upload


def _metadata_declares_synthetic(document: dict[str, Any] | None) -> bool:
    if not isinstance(document, dict):
        return False
    section = document.get("synthetic_media")
    return isinstance(section, dict) and section.get("declared") is True


def _load_metadata_document(path: Path, platform_id: str) -> dict[str, Any]:
    try:
        if path.stat().st_size > METADATA_MAX_BYTES:
            raise _invalid("metadataAssetId must name a small JSON metadata document")
        document = json.loads(path.read_text(encoding="utf-8"))
    except GatewayError:
        raise
    except (OSError, UnicodeDecodeError, ValueError):
        raise _invalid("metadataAssetId must name a JSON metadata document") from None
    if not isinstance(document, dict):
        raise _invalid("metadataAssetId must name a JSON metadata document")
    if "kind" in document and document["kind"] != "media-metadata":
        raise _invalid("metadataAssetId is not a metadata document")
    declared_platform = document.get("platform")
    if declared_platform is not None and declared_platform != platform_id:
        raise _invalid("the metadata document belongs to another platform")
    return document


def _chromium_for_agent_browser() -> str | None:
    for name in compose.CHROMIUM_CANDIDATES:
        found = shutil.which(name)
        if found:
            return found
    return None


def _merge_upload_synthetic(result: dict[str, Any], profile: dict[str, Any], asset: dict[str, Any],
                            acknowledged: bool) -> None:
    _merge_synthetic(result, profile, asset, acknowledged)
    file_info = result.get("file")
    if isinstance(file_info, dict) and isinstance(file_info.get("name"), str):
        file_info["name"] = _asset_name(asset)


async def media_upload_route(request: Request) -> JSONResponse:
    data = await json_body(request)
    surface = _required(data, "surface", maximum=64)
    if surface not in UPLOAD_SURFACES:
        raise _invalid("surface must be one of: " + ", ".join(UPLOAD_SURFACES))
    allowed_actions = UPLOAD_ACTIONS[surface]
    choices = ", ".join(sorted(allowed_actions))
    if data.get("action") is None:
        if surface != "api":
            raise _invalid(f"action is required for the {surface} surface; allowed: {choices}")
        action = None
    else:
        action = _required(data, "action", maximum=64)
        if action not in allowed_actions:
            if surface == "api":
                raise _invalid(f"action must be null or one of: {choices} for the {surface} surface")
            raise _invalid(f"action must be one of: {choices} for the {surface} surface")
    library_action = LIBRARY_UPLOAD_ACTIONS.get(action, action) if surface != "api" else action
    platform_id = _required(data, "platform", maximum=64)
    profile = _load_platform(platform_id)

    assets = request.app.state.assets
    asset_id = _required(data, "assetId", maximum=MAX_ARTIFACT_NAME)
    asset = assets.get(asset_id)
    asset_path = assets.path(asset_id)
    _require_file(asset_path)

    metadata_id = _optional_text(data, "metadataAssetId", MAX_ARTIFACT_NAME)
    metadata_asset = None
    metadata_path = None
    metadata_document = None
    if metadata_id is not None:
        if not metadata_id.strip():
            raise _invalid("metadataAssetId must not be empty")
        metadata_asset = assets.get(metadata_id)
        metadata_path = assets.path(metadata_id)
        _require_file(metadata_path)
        metadata_document = _load_metadata_document(metadata_path, platform_id)

    execute = _flag(data, "execute")
    acknowledged = _flag(data, "ackDisclosure")
    privacy = _optional_text(data, "privacy", 32)
    title = _optional_text(data, "title", MAX_TITLE)
    description = _optional_text(data, "description", MAX_DESCRIPTION)

    if surface == "api" and platform_id == "vimeo":
        if title is None or not title.strip():
            raise _invalid("title is required for a Vimeo API upload")
        limits = profile.get("metadata") or {}
        title_limit = limits.get("title_max_chars")
        if isinstance(title_limit, int) and len(title) > title_limit:
            raise _invalid(f"title is {len(title)} characters; Vimeo allows {title_limit}")
        description_limit = limits.get("description_max_chars")
        if description is not None and isinstance(description_limit, int) \
                and len(description) > description_limit:
            raise _invalid(f"description is {len(description)} characters; Vimeo allows {description_limit}")
        if privacy is not None and privacy not in vimeo_client.PRIVACY_VIEWS:
            raise _invalid("privacy must be one of: " + ", ".join(vimeo_client.PRIVACY_VIEWS))
        if privacy == "password":
            raise _invalid("privacy 'password' needs a password field, which this endpoint does not accept")
        if execute and privacy is None:
            raise _invalid("privacy is required for a live Vimeo API upload")
    if surface != "api" and action != "upload" and execute:
        raise _invalid("execute only applies to the upload action")

    synthetic_asset = _asset_synthetic(asset)
    synthetic_metadata = _metadata_declares_synthetic(metadata_document) or (
        metadata_asset is not None and _asset_synthetic(metadata_asset)
    )
    upload_intent = surface == "api" or action == "upload"
    if upload_intent and not acknowledged and (synthetic_asset or synthetic_metadata):
        source = "asset" if synthetic_asset else "metadata"
        raise GatewayError(
            "disclosure_unacknowledged",
            "the upload uses synthetic media; acknowledge the platform's disclosure step first",
            detail={
                "platform": platform_id,
                "source": source,
                "assetId": asset_id,
                "metadataAssetId": metadata_id,
                "disclosure": _disclosure_detail(profile),
            },
            status=409,
        )

    pairs: list[tuple[Path | None, str]] = [(asset_path, _asset_name(asset))]
    if metadata_path is not None and metadata_asset is not None:
        pairs.append((metadata_path, _asset_name(metadata_asset)))
    replacements = _path_replacements(request.app.state.data_dir, pairs)
    executable_path = _chromium_for_agent_browser() if surface == "agent-browser" else None
    if executable_path:
        replacements[executable_path] = "<browser>"

    def work(job: Any) -> dict[str, Any]:
        if job.cancelled():
            return {}
        work_rep = _work_replacements(replacements, job.directory)
        metadata_snapshot = None
        if metadata_document is not None:
            metadata_snapshot = job.directory / "metadata.json"
            try:
                media.write_json_atomic(metadata_snapshot, metadata_document)
            except OSError as exc:
                raise _storage_failure(exc) from None
        job.progress(action or "upload", 0.05)
        # The gateway already knows the asset's kind; "auto" would probe the file a second time.
        kind = asset.get("kind") if isinstance(asset, dict) else None
        kind = kind if kind in ("video", "audio") else "auto"
        arguments = argparse.Namespace(
            upload_surface=surface,
            action=library_action,
            kind=kind,
            category_id=None,
            synthetic_media="true" if synthetic_asset else None,
            json=True,
            adb="adb",
            andypip=False,
            any_app=False,
            device=None,
            package="",
            platform=platform_id,
            file=str(asset_path),
            title=title,
            description=description,
            privacy=privacy,
            metadata_json=None,
            token_env=upload.DEFAULT_TOKEN_ENV.get(platform_id) if surface == "api" else None,
            check_status=False,
            metadata_file=str(metadata_snapshot) if metadata_snapshot is not None else None,
            ack_disclosure=acknowledged,
            execute=execute,
            yes=execute,
            daemon_url=webbridge_client.DEFAULT_DAEMON,
            session=UPLOAD_SESSION,
            selector=None,
            entry_url=None,
            agent_browser_bin="agent-browser",
            headed=False,
            executable_path=executable_path,
        )
        try:
            result = upload.execute_upload(arguments, upload.Deps())
        except OSError as exc:
            raise _storage_failure(exc) from None
        if not isinstance(result, dict):
            raise GatewayError("upstream_error", "the upload surface returned an unexpected reply", status=502)
        # The library's messages and reasons come back into the job record; never let a
        # platform token value travel with them.
        clean = _scrub(result, {**work_rep, **_token_replacements()})
        if clean.get("success") is not True:
            raise _upload_failure(clean)
        if synthetic_asset:
            _merge_upload_synthetic(clean, profile, asset, acknowledged)
        clean["assetId"] = asset_id
        job.progress("upload", 0.95)
        return clean

    job_data = {
        "surface": surface,
        "action": action,
        "platform": platform_id,
        "assetId": asset_id,
        "metadataAssetId": metadata_id,
        "execute": execute,
        "ackDisclosure": acknowledged,
        "privacy": privacy,
        "title": title,
        "description": description,
    }
    return _submit(request, "media.upload", job_data, work, replacements)


# --------------------------------------------------------------------------- routes

routes: list[Route] = [
    Route("/v1/compose/templates", compose_templates_route, methods=["GET"], name="compose.templates"),
    Route("/v1/compose/cover", compose_cover_route, methods=["POST"], name="compose.cover"),
    Route("/v1/platforms", list_platforms_route, methods=["GET"], name="platforms"),
    Route("/v1/media/probe", media_probe_route, methods=["POST"], name="media.probe"),
    Route("/v1/media/plan", media_plan_route, methods=["POST"], name="media.plan"),
    Route("/v1/media/render", media_render_route, methods=["POST"], name="media.render"),
    Route("/v1/media/verify", media_verify_route, methods=["POST"], name="media.verify"),
    Route("/v1/media/loudness", media_loudness_route, methods=["POST"], name="media.loudness"),
    Route("/v1/media/metadata", media_metadata_route, methods=["POST"], name="media.metadata"),
    Route("/v1/media/upload", media_upload_route, methods=["POST"], name="media.upload"),
]
