"""AMR routes: model discovery, image/video/audio generation jobs, and text drafts.

Generation reuses ``trndsttr_media`` (the AMR client and the provenance writer);
the gateway only validates before a paid submission, hooks the provider task id,
stops polling when the job is cancelled, and stores the result as an asset.

Nothing here is called at import time. Every remote call happens inside a
request or a job thread; credentials and signed URLs never enter a DTO.
"""

from __future__ import annotations

import asyncio
import inspect
import json
import math
import os
import re
import threading
import time
from dataclasses import dataclass, field
from datetime import UTC, datetime
from typing import Any
from urllib.parse import urlsplit
from weakref import WeakKeyDictionary

import httpx
from starlette.requests import Request
from starlette.responses import JSONResponse
from starlette.routing import Route
from trndsttr_media.clients.amr import DEFAULT_BASE_URL, LOOPBACK, AMRClient, AMRError
from trndsttr_media.generate import generate_image, generate_video
from trndsttr_media.media import MediaError
from trndsttr_media.platforms import PlatformError, platforms_dir

from .errors import GatewayError, json_body, require_str
from .platform_cache import cached_load_platform

MODEL_RE = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9._/-]*\Z")
ID_RE = re.compile(r"[a-zA-Z0-9_-]{1,180}\Z")
PARAM_KEY_RE = re.compile(r"[A-Za-z0-9_]{1,64}\Z")
_HTTP_PATH_RE = re.compile(r"/[A-Za-z0-9._/{}-]*\Z")

CACHE_TTL = 600.0
RETRY_TTL = 30.0
OPENAI_READ_LIMIT = 4 << 20
NATIVE_READ_LIMIT = 16 << 20
CATALOG_FILE_LIMIT = 4 << 20
DRAFT_READ_LIMIT = 2 << 20
MAX_PROMPT_CHARS = 20000
MAX_REFERENCES = 16
MAX_PARAMS_BYTES = 64 << 10
MAX_DRAFT_TEXT = 8000

GLOBAL_LIMITS = {"title": 2200, "description": 5000, "tags": 500}
MODALITIES = {"text", "image", "video", "audio"}
IMAGE_MIMES = {"image/png", "image/jpeg", "image/webp", "image/jpg"}
IMAGE_SUFFIX_MIME = {".png": "image/png", ".jpg": "image/jpeg"}
_NORM_IMAGE_FORMAT = {"jpg": "jpeg", "jpeg": "jpeg", "png": "png"}
_CONTROLLED_PARAMS = {
    "model", "prompt", "image", "images", "video", "videos", "audio", "audios",
    "duration", "seed", "mask_asset_id", "markup_asset_id", "asset_id",
}
_SUBMIT_STEPS = {"image submit", "video submit"}
_AMR_STATUS = {
    "auth_failed": 502,
    "quota_exceeded": 402,
    "rate_limited": 429,
    "model_not_found": 404,
    "invalid_arguments": 400,
    "timeout": 502,
    "network_error": 502,
    "api_error": 502,
    "job_failed": 502,
    "asset_error": 502,
}
_KIND_ORDER = {"image": 0, "video": 1, "audio": 2, "text": 3}
_AUDIO_NATIVE_KINDS = ("audio_speech", "audio_music", "audio_sound_effects")
_DRAFT_MODELS = ("deepseek-v4.1-flash", "gpt-6-luna", "claude-haiku-5.5")
_DRAFT_MAX_TOKENS = {"prompt": 700, "metadata": 1200}
_PRICE_RE = re.compile(
    r"\$\s*(?P<min>\d+(?:\.\d+)?)\s*"
    r"(?:[–—−-]\s*\$?\s*(?P<max>\d+(?:\.\d+)?))?\s*"
    r"/\s*(?P<unit>[A-Za-z0-9][A-Za-z0-9_.-]*"
    r"(?:\s+(?:tokens?|characters?|images?|videos?|seconds?|minutes?|tasks?|credits?|"
    r"generations?|frames?|calls?|requests?))?)"
    r"(?=[)\],;.]|\s|$)"
)


# --------------------------------------------------------------------------- config


def _amr_config() -> tuple[str, str, str]:
    """Return (api_key, base_url, native_media_root) after validating the base."""
    key = os.environ.get("AMR_API_KEY", "").strip()
    if not key:
        raise GatewayError("not_configured", "AMR is not configured", status=503)
    base = (os.environ.get("AMR_BASE_URL") or DEFAULT_BASE_URL).strip().rstrip("/")
    if not base or (key and key in base):
        raise GatewayError("not_configured", "AMR base URL is invalid", status=503)
    try:
        parts = urlsplit(base)
    except ValueError:
        raise GatewayError("not_configured", "AMR base URL is invalid", status=503) from None
    loopback = parts.hostname in LOOPBACK
    valid = (
        bool(parts.hostname)
        and parts.username is None
        and parts.password is None
        and not parts.query
        and not parts.fragment
        and not any(ch.isspace() for ch in base)
        and (parts.scheme == "https" or (parts.scheme == "http" and loopback))
    )
    if not valid:
        raise GatewayError("not_configured", "AMR base URL is invalid", status=503)
    try:
        parts.port  # noqa: B018 - urlsplit raises on a malformed port only when accessed
    except ValueError:
        raise GatewayError("not_configured", "AMR base URL is invalid", status=503) from None
    return key, base, base.removesuffix("/v1") + "/api/v1/media"


def _http_error(status: int, step: str, *, not_found: str = "upstream_error") -> GatewayError:
    if status in (401, 403):
        return GatewayError("auth_failed", f"{step} failed (HTTP {status})", status=502)
    if status == 402:
        return GatewayError("quota_exceeded", f"{step} failed (HTTP {status})", status=402)
    if status == 429:
        return GatewayError("rate_limited", f"{step} failed (HTTP {status})", retryable=True, status=429)
    if status == 404 and not_found == "model_not_found":
        return GatewayError("model_not_found", f"{step} failed (HTTP 404)", status=404)
    if status >= 500:
        return GatewayError("upstream_error", f"{step} failed (HTTP {status})", retryable=True, status=502)
    return GatewayError("upstream_error", f"{step} failed (HTTP {status})", status=502)


async def _read_json(response: httpx.Response, cap: int, step: str, *, not_found: str) -> dict:
    if response.status_code != 200:
        raise _http_error(response.status_code, step, not_found=not_found)
    length = response.headers.get("content-length")
    if length:
        try:
            if int(length) > cap:
                raise GatewayError("upstream_error", f"{step} response is too large", status=502)
        except ValueError:
            pass
    total = 0
    chunks: list[bytes] = []
    async for chunk in response.aiter_bytes():
        total += len(chunk)
        if total > cap:
            raise GatewayError("upstream_error", f"{step} response is too large", status=502)
        chunks.append(chunk)
    try:
        payload = json.loads(b"".join(chunks))
    except ValueError:
        raise GatewayError("upstream_error", f"{step} returned invalid JSON", status=502) from None
    if not isinstance(payload, dict):
        raise GatewayError("upstream_error", f"{step} returned an unexpected payload", status=502)
    return payload


_async_clients: WeakKeyDictionary[asyncio.AbstractEventLoop, httpx.AsyncClient] = WeakKeyDictionary()
_async_clients_lock = threading.Lock()


def _async_client() -> httpx.AsyncClient:
    """Return the shared HTTP client bound to the running event loop."""
    loop = asyncio.get_running_loop()
    with _async_clients_lock:
        client = _async_clients.get(loop)
        if client is None:
            client = httpx.AsyncClient(
                limits=httpx.Limits(max_connections=16, max_keepalive_connections=8),
                follow_redirects=False,
                trust_env=False,
            )
            _async_clients[loop] = client
        return client


async def aclose_clients() -> None:
    """Close the shared client bound to the current event loop, if any."""
    loop = asyncio.get_running_loop()
    with _async_clients_lock:
        client = _async_clients.pop(loop, None)
    if client is not None:
        await client.aclose()


def _request_options(headers: dict[str, str] | None,
                     timeout: httpx.Timeout | float | None) -> dict[str, Any]:
    options: dict[str, Any] = {}
    if headers is not None:
        options["headers"] = headers
    if timeout is not None:
        options["timeout"] = timeout
    return options


async def _get_json(client: httpx.AsyncClient, url: str, cap: int, step: str, *,
                    headers: dict[str, str] | None = None,
                    timeout: httpx.Timeout | float | None = None) -> dict:
    try:
        async with client.stream("GET", url, **_request_options(headers, timeout)) as response:
            return await _read_json(response, cap, step, not_found="upstream_error")
    except GatewayError:
        raise
    except httpx.TimeoutException:
        raise GatewayError("upstream_unreachable", f"{step} timed out", retryable=True, status=502) from None
    except httpx.HTTPError:
        raise GatewayError("upstream_unreachable", f"{step} is unreachable", retryable=True, status=502) from None


async def _post_json(client: httpx.AsyncClient, url: str, payload: dict, cap: int, step: str,
                     *, not_found: str = "upstream_error",
                     headers: dict[str, str] | None = None,
                     timeout: httpx.Timeout | float | None = None) -> dict:
    try:
        async with client.stream(
            "POST", url, json=payload, **_request_options(headers, timeout)
        ) as response:
            return await _read_json(response, cap, step, not_found=not_found)
    except GatewayError:
        raise
    except httpx.TimeoutException:
        raise GatewayError("upstream_unreachable", f"{step} timed out", retryable=True, status=502) from None
    except httpx.HTTPError:
        raise GatewayError("upstream_unreachable", f"{step} is unreachable", retryable=True, status=502) from None


# --------------------------------------------------------------------------- catalogs


@dataclass
class _Catalog:
    expires: float = 0.0
    openai: list[dict] = field(default_factory=list)
    native: dict[str, dict] = field(default_factory=dict)
    items: list[dict] = field(default_factory=list)
    openai_ok: bool = False
    native_ok: bool = False


def _valid_model_id(value: Any, key: str = "") -> bool:
    return (
        isinstance(value, str)
        and len(value) <= 200
        and MODEL_RE.fullmatch(value) is not None
        and not (key and key in value)
    )


def _modalities(value: Any) -> list[str]:
    if not isinstance(value, list):
        return []
    return [item for item in value if isinstance(item, str) and item in MODALITIES]


def _kind_for(outputs: list[str]) -> str | None:
    for kind in ("image", "video", "text"):
        if kind in outputs:
            return kind
    return None


def _load_roles() -> dict[str, dict]:
    """Read catalog/generation.json roles; a missing catalog is not an error."""
    path = platforms_dir().parent / "catalog" / "generation.json"
    try:
        with path.open("rb") as handle:
            raw = handle.read(CATALOG_FILE_LIMIT + 1)
    except OSError:
        return {}
    if len(raw) > CATALOG_FILE_LIMIT:
        return {}
    try:
        data = json.loads(raw)
    except ValueError:
        return {}
    rows = data.get("models") if isinstance(data, dict) else None
    if not isinstance(rows, list):
        return {}
    roles: dict[str, dict] = {}
    for row in rows[:500]:
        if not isinstance(row, dict):
            continue
        model = row.get("id")
        if not _valid_model_id(model):
            continue
        values = row.get("pipeline_roles")
        notes = row.get("notes")
        roles[model] = {
            "roles": [value for value in values if isinstance(value, str)][:16]
            if isinstance(values, list) else [],
            "notes": notes if isinstance(notes, str) and len(notes) <= 500 else None,
        }
    return roles


def estimate_for(native_row: dict | None) -> dict:
    """Parse published price prose into the shared estimate shape."""
    if not isinstance(native_row, dict):
        return {"kind": "unknown", "currency": "USD", "basis": "no native catalog entry"}
    prose: list[tuple[str, str]] = []
    for source in ("description", "llm_description"):
        value = native_row.get(source)
        if isinstance(value, str) and value.strip():
            prose.append((source, value))
    for source, value in prose:
        match = _PRICE_RE.search(value)
        if match is None:
            continue
        low = float(match.group("min"))
        high = float(match.group("max")) if match.group("max") else low
        unit = " ".join(match.group("unit").split())
        raw = " ".join(match.group(0).split())
        return {
            "kind": "range" if high != low else "fixed",
            "currency": "USD",
            "min": low,
            "max": high,
            "unit": unit,
            "basis": f'catalog {source}: "{raw}"',
        }
    reason = "catalog description has no numeric price" if prose else "catalog entry has no description"
    return {"kind": "unknown", "currency": "USD", "basis": reason}


def _merge_catalog(openai_rows: list[dict], native: dict[str, dict],
                   roles: dict[str, dict]) -> list[dict]:
    merged: dict[str, dict] = {}
    for row in openai_rows:
        model = row["id"]
        kind = _kind_for(row["outputModalities"])
        if kind is None:
            continue
        merged[model] = {
            "id": model,
            "kind": kind,
            "enabled": row["enabled"],
            "inputModalities": list(row["inputModalities"]),
            "outputModalities": list(row["outputModalities"]),
            "native": None,
        }
    for model, entry in native.items():
        native_kind = entry["kind"]
        kind = "audio" if native_kind in _AUDIO_NATIVE_KINDS else native_kind
        item = merged.get(model)
        if item is None:
            item = {
                "id": model,
                "kind": kind,
                "enabled": entry["enabled"],
                "inputModalities": ["text"] if kind == "audio" else [],
                "outputModalities": [kind],
                "native": None,
            }
            merged[model] = item
        else:
            item["enabled"] = item["enabled"] and entry["enabled"]
            item["kind"] = kind
        item["native"] = {
            "endpoints": entry["endpoints"],
            "inputSchema": entry["inputSchema"],
            "capabilities": entry["capabilities"],
            "limits": entry["limits"],
        }
    items = []
    for model, item in merged.items():
        role = roles.get(model) or {}
        item["roles"] = [value for value in role.get("roles") or [] if isinstance(value, str)]
        notes = role.get("notes")
        if isinstance(notes, str) and notes:
            item["notes"] = notes
        if item["kind"] == "text":
            item["native"] = None
        item["estimate"] = estimate_for(native.get(model) if item["native"] is not None else None)
        items.append(item)
    items.sort(key=lambda item: (_KIND_ORDER.get(item["kind"], 9), item["id"]))
    return items


async def _fetch_openai(client: httpx.AsyncClient, url: str, key: str, *,
                        headers: dict[str, str] | None = None,
                        timeout: httpx.Timeout | float | None = None) -> list[dict]:
    payload = await _get_json(client, url, OPENAI_READ_LIMIT, "AMR model listing",
                              headers=headers, timeout=timeout)
    rows = payload.get("data")
    if not isinstance(rows, list):
        raise GatewayError("upstream_error", "AMR model listing is invalid", status=502)
    result = []
    for row in rows[:1000]:
        if not isinstance(row, dict) or not _valid_model_id(row.get("id"), key):
            continue
        arch = row.get("architecture") if isinstance(row.get("architecture"), dict) else {}
        result.append({
            "id": row["id"],
            "enabled": row.get("enabled") is not False,
            "inputModalities": _modalities(arch.get("input_modalities") or row.get("input_modalities")),
            "outputModalities": _modalities(arch.get("output_modalities") or row.get("output_modalities")),
        })
    return result


def _endpoint_schema(raw: dict) -> dict | None:
    for key in ("input_schema", "inputSchema"):
        body = raw.get(key)
        if isinstance(body, dict):
            return body
    return None


def _clean_endpoints(value: Any) -> tuple[list[dict], dict]:
    endpoints: list[dict] = []
    schema: dict = {}
    if not isinstance(value, list):
        return endpoints, schema
    fallback: dict = {}
    for raw in value[:20]:
        if not isinstance(raw, dict):
            continue
        method = raw.get("method")
        path = raw.get("path")
        if not isinstance(method, str) or method.upper() not in {"GET", "POST", "PUT", "DELETE"}:
            continue
        if not isinstance(path, str) or len(path) > 300 or _HTTP_PATH_RE.fullmatch(path) is None:
            continue
        endpoints.append({"method": method.upper(), "path": path})
        body = _endpoint_schema(raw)
        if method.upper() != "POST" or body is None:
            continue
        if "/images/generations" in path or "/videos/tasks" in path or "/audio/" in path:
            if not schema:
                schema = body
        elif not fallback:
            fallback = body
    return endpoints, schema or fallback


async def _fetch_native(client: httpx.AsyncClient, url: str, key: str, *,
                        headers: dict[str, str] | None = None,
                        timeout: httpx.Timeout | float | None = None) -> dict[str, dict]:
    payload = await _get_json(client, url, NATIVE_READ_LIMIT, "AMR native catalog",
                              headers=headers, timeout=timeout)
    rows = payload.get("models")
    if not isinstance(rows, list):
        raise GatewayError("upstream_error", "AMR native catalog is invalid", status=502)
    native: dict[str, dict] = {}
    for row in rows[:1000]:
        if not isinstance(row, dict):
            continue
        model = row.get("model")
        kind = row.get("kind")
        if not _valid_model_id(model, key) or not (
            kind in ("image", "video") or kind in _AUDIO_NATIVE_KINDS
        ):
            continue
        endpoints, schema = _clean_endpoints(row.get("endpoints"))
        if not schema:
            schema = _endpoint_schema(row) or {}
        description = row.get("description")
        llm_description = row.get("llm_description")
        native[model] = _redact_key({
            "model": model,
            "kind": kind,
            "enabled": row.get("enabled") is not False,
            "endpoints": endpoints,
            "inputSchema": schema,
            "capabilities": row.get("capabilities") if isinstance(row.get("capabilities"), dict) else {},
            "limits": row.get("limits") if isinstance(row.get("limits"), dict) else {},
            "description": description if isinstance(description, str) else "",
            "llm_description": llm_description if isinstance(llm_description, str) else "",
        }, key)
    return native


async def _catalog(app: Any, *, require_native: bool = False) -> _Catalog:
    key, base, native_root = _amr_config()
    now = time.monotonic()
    state: _Catalog | None = getattr(app.state, "amr_catalog", None)
    if state and state.expires > now and (not require_native or state.native_ok):
        return state
    lock: asyncio.Lock | None = getattr(app.state, "amr_catalog_lock", None)
    if lock is None:
        lock = asyncio.Lock()
        app.state.amr_catalog_lock = lock
    async with lock:
        state = getattr(app.state, "amr_catalog", None)
        now = time.monotonic()
        if state and state.expires > now and (not require_native or state.native_ok):
            return state
        previous = state
        openai_rows = previous.openai if previous else []
        native_map = previous.native if previous else {}
        openai_ok = previous.openai_ok if previous else False
        native_ok = previous.native_ok if previous else False
        headers = {"Accept": "application/json", "Authorization": f"Bearer {key}", "User-Agent": "opdgw"}
        timeout = httpx.Timeout(15.0)
        fresh_ok = 0
        first_error: GatewayError | None = None
        client = _async_client()
        outcomes = await asyncio.gather(
            _fetch_openai(client, base + "/models", key, headers=headers, timeout=timeout),
            _fetch_native(client, native_root + "/models?expand=schema", key,
                          headers=headers, timeout=timeout),
            return_exceptions=True,
        )
        for index, outcome in enumerate(outcomes):
            if isinstance(outcome, BaseException):
                if isinstance(outcome, GatewayError):
                    if outcome.code == "auth_failed":
                        raise outcome
                    if first_error is None:
                        first_error = outcome
                continue
            fresh_ok += 1
            if index == 0:
                openai_rows, openai_ok = outcome, True
            else:
                native_map, native_ok = outcome, True
        if not openai_ok and not native_ok:
            if first_error is not None:
                raise first_error
            raise GatewayError("upstream_unreachable", "AMR catalogs are unreachable",
                               retryable=True, status=502)
        if require_native and not native_ok:
            raise GatewayError("upstream_unreachable", "AMR native catalog is unavailable",
                               retryable=True, status=502)
        updated = _Catalog(
            expires=now + (CACHE_TTL if fresh_ok else RETRY_TTL),
            openai=openai_rows,
            native=native_map,
            items=_merge_catalog(openai_rows, native_map, _load_roles()),
            openai_ok=openai_ok,
            native_ok=native_ok,
        )
        app.state.amr_catalog = updated
        return updated


# --------------------------------------------------------------------------- helpers


def _text_value(value: Any, label: str, *, limit: int = MAX_PROMPT_CHARS) -> str:
    if not isinstance(value, str) or not value.strip():
        raise GatewayError("invalid_request", f"{label} must be a non-empty string", status=400)
    if len(value) > limit:
        raise GatewayError("invalid_request", f"{label} is too long", detail={"limit": limit}, status=400)
    _guard_secret(value, label)
    return value


def _guard_secret(value: str, label: str) -> None:
    key = os.environ.get("AMR_API_KEY", "").strip()
    if key and key in value:
        raise GatewayError("invalid_request", f"{label} must not contain credentials", status=400)


def _optional_str(value: Any, label: str, *, limit: int = 200) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str) or len(value) > limit:
        raise GatewayError("invalid_request", f"{label} must be a non-empty string", status=400)
    stripped = value.strip()
    if not stripped:
        raise GatewayError("invalid_request", f"{label} must be a non-empty string", status=400)
    _guard_secret(stripped, label)
    return stripped


def _load_platform_checked(platform_id: str | None) -> dict | None:
    if platform_id is None:
        return None
    try:
        return cached_load_platform(platform_id)
    except PlatformError as exc:
        if str(exc).startswith("unknown platform"):
            raise GatewayError("invalid_request", "unknown platform", detail={"platform": platform_id},
                               status=400) from None
        raise GatewayError("internal", "platform profile is invalid", status=500) from None


def _platform_target(platform: dict | None, kind: str) -> dict | None:
    if platform is None:
        return None
    generation = platform.get("generation") if isinstance(platform.get("generation"), dict) else {}
    targets = generation.get("targets") if isinstance(generation.get("targets"), dict) else {}
    role = "cover" if kind == "image" else "clip"
    target = targets.get(role)
    if kind == "image" and not isinstance(target, dict):
        raise GatewayError("invalid_request", "platform has no image generation target",
                           detail={"platform": platform.get("id")}, status=400)
    return target if isinstance(target, dict) else None


def _normalize_format(value: Any) -> str | None:
    return _NORM_IMAGE_FORMAT.get(value.strip().lower()) if isinstance(value, str) else None


def _image_suffix(target: dict | None, params: dict) -> str:
    accepted = set()
    if target:
        for raw in target.get("formats") or []:
            normalized = _normalize_format(raw)
            if normalized:
                accepted.add(normalized)
    requested = _normalize_format(params.get("output_format"))
    if requested:
        if accepted and requested not in accepted:
            raise GatewayError("invalid_request", "output format is not accepted by the platform",
                               detail={"outputFormat": requested}, status=400)
        return ".png" if requested == "png" else ".jpg"
    if accepted:
        if "png" in accepted:
            return ".png"
        if "jpeg" in accepted:
            return ".jpg"
        raise GatewayError("invalid_request", "platform cover format is unsupported", status=400)
    return ".png"


def _check_params_shape(params: Any) -> dict:
    if params is None:
        return {}
    if not isinstance(params, dict):
        raise GatewayError("invalid_request", "params must be an object", status=400)
    if len(params) > 40:
        raise GatewayError("invalid_request", "too many params", detail={"limit": 40}, status=400)
    for key in params:
        if not isinstance(key, str) or PARAM_KEY_RE.fullmatch(key) is None:
            raise GatewayError("invalid_request", "invalid param name", status=400)
    try:
        encoded = json.dumps(params, allow_nan=False).encode()
    except (TypeError, ValueError):
        raise GatewayError("invalid_request", "params must contain JSON values", status=400) from None
    if len(encoded) > MAX_PARAMS_BYTES:
        raise GatewayError("invalid_request", "params are too large", detail={"limit": MAX_PARAMS_BYTES},
                           status=400)
    _guard_secret(encoded.decode("utf-8", "replace"), "params")
    return dict(params)


def _schema_params_properties(schema: dict) -> dict:
    properties = schema.get("properties")
    return properties if isinstance(properties, dict) else {}


def _type_matches(value: Any, expected: str) -> bool:
    if expected == "string":
        return isinstance(value, str)
    if expected == "integer":
        return isinstance(value, int) and not isinstance(value, bool)
    if expected == "number":
        return isinstance(value, (int, float)) and not isinstance(value, bool)
    if expected == "boolean":
        return isinstance(value, bool)
    if expected == "array":
        return isinstance(value, list)
    if expected == "object":
        return isinstance(value, dict)
    if expected == "null":
        return value is None
    return True


def _check_schema_value(name: str, value: Any, schema: dict, depth: int = 0) -> None:
    if depth > 4:
        raise GatewayError("invalid_request", f"params.{name} is too deeply nested", status=400)
    if not isinstance(schema, dict):
        return
    if "const" in schema and value != schema["const"]:
        raise GatewayError("invalid_request", f"params.{name} is invalid", detail={"param": name},
                           status=400)
    if isinstance(schema.get("enum"), list) and value not in schema["enum"]:
        raise GatewayError("invalid_request", f"params.{name} has an unsupported value",
                           detail={"param": name}, status=400)
    expected = schema.get("type")
    types = expected if isinstance(expected, list) else [expected] if expected else []
    if types and not any(_type_matches(value, kind) for kind in types):
        raise GatewayError("invalid_request", f"params.{name} has the wrong type", detail={"param": name},
                           status=400)
    if isinstance(value, bool):
        return
    if isinstance(value, (int, float)):
        if isinstance(value, float) and not math.isfinite(value):
            raise GatewayError("invalid_request", f"params.{name} must be finite", detail={"param": name},
                               status=400)
        minimum = schema.get("minimum")
        maximum = schema.get("maximum")
        if isinstance(minimum, (int, float)) and value < minimum:
            raise GatewayError("invalid_request", f"params.{name} is below the minimum",
                               detail={"param": name, "minimum": minimum}, status=400)
        if isinstance(maximum, (int, float)) and value > maximum:
            raise GatewayError("invalid_request", f"params.{name} is above the maximum",
                               detail={"param": name, "maximum": maximum}, status=400)
    elif isinstance(value, str):
        minimum = schema.get("minLength")
        maximum = schema.get("maxLength")
        if isinstance(minimum, int) and len(value) < minimum:
            raise GatewayError("invalid_request", f"params.{name} is too short", detail={"param": name},
                               status=400)
        if isinstance(maximum, int) and len(value) > maximum:
            raise GatewayError("invalid_request", f"params.{name} is too long", detail={"param": name},
                               status=400)
    elif isinstance(value, list):
        minimum = schema.get("minItems")
        maximum = schema.get("maxItems")
        if isinstance(minimum, int) and len(value) < minimum:
            raise GatewayError("invalid_request", f"params.{name} has too few items",
                               detail={"param": name}, status=400)
        if isinstance(maximum, int) and len(value) > maximum:
            raise GatewayError("invalid_request", f"params.{name} has too many items",
                               detail={"param": name}, status=400)
        item_schema = schema.get("items")
        if isinstance(item_schema, dict):
            for item in value[:32]:
                _check_schema_value(name, item, item_schema, depth + 1)
    elif isinstance(value, dict):
        properties = schema.get("properties") if isinstance(schema.get("properties"), dict) else {}
        additional = schema.get("additionalProperties")
        for key, item in value.items():
            if not isinstance(key, str) or key not in properties:
                if additional is False:
                    raise GatewayError("invalid_request", f"params.{name} has an unknown field",
                                       detail={"param": name}, status=400)
                continue
            _check_schema_value(name, item, properties[key], depth + 1)


def _validate_generation_params(params: dict, native: dict, *, kind: str, has_refs: bool,
                                platform: dict | None) -> dict:
    properties = _schema_params_properties(native.get("inputSchema") or {})
    capabilities = native.get("capabilities") or {}
    parameters = capabilities.get("parameters") if isinstance(capabilities.get("parameters"), dict) else {}
    controlled = set(_CONTROLLED_PARAMS)
    if platform is not None:
        controlled.add("output")
    unsupported = sorted({key for key in params if key in controlled or key not in properties})
    if unsupported:
        raise GatewayError(
            "invalid_request",
            "params contain fields that cannot be forwarded",
            detail={"unsupported": unsupported},
            status=400,
        )
    cleaned: dict = {}
    if kind == "image":
        if "n" in params:
            value = params["n"]
            if isinstance(value, bool) or not isinstance(value, int) or value != 1:
                raise GatewayError("invalid_request", "only one image per job is supported",
                                   detail={"param": "n"}, status=400)
            cleaned["n"] = 1
        if "output" in params:
            output = params["output"]
            if not isinstance(output, dict) or set(output) != {"aspect_ratio", "resolution"}:
                raise GatewayError("invalid_request", "params.output must contain aspect_ratio and resolution",
                                   detail={"param": "output"}, status=400)
            ratio, resolution = output.get("aspect_ratio"), output.get("resolution")
            if not isinstance(ratio, str) or not isinstance(resolution, str):
                raise GatewayError("invalid_request", "params.output is invalid",
                                   detail={"param": "output"}, status=400)
            operation = "edits" if has_refs else "generations"
            profiles = (
                capabilities.get("profiles", {}).get(operation, {}).get("profiles", [])
                if isinstance(capabilities.get("profiles"), dict) else []
            )
            pairs = {
                (row.get("aspect_ratio"), row.get("resolution"))
                for row in profiles if isinstance(row, dict)
            }
            if (ratio, resolution) not in pairs:
                raise GatewayError("invalid_request", "params.output is not a published profile",
                                   detail={"param": "output"}, status=400)
            cleaned["output"] = {"aspect_ratio": ratio, "resolution": resolution}
        if "size" in params:
            if platform is not None or "output" in params:
                raise GatewayError("invalid_request", "params.size cannot be combined with output or platform",
                                   detail={"param": "size"}, status=400)
            _check_schema_value("size", params["size"], properties.get("size") or {})
            cleaned["size"] = params["size"]
        if "output_format" in params:
            normalized = _normalize_format(params["output_format"])
            if normalized is None:
                raise GatewayError("invalid_request", "output format is unsupported",
                                   detail={"param": "output_format"}, status=400)
            _check_schema_value("output_format", normalized, properties.get("output_format") or {})
            cleaned["output_format"] = normalized
    if (
        native.get("model") == "magi-2"
        and "generate_audio" in params
        and params["generate_audio"] is not True
    ):
        raise GatewayError("invalid_request", "magi-2 accepts generate_audio:true only",
                           detail={"unsupported": ["generate_audio"]}, status=400)
    for key, value in params.items():
        if key in cleaned:
            continue
        schema = properties.get(key) or {}
        if isinstance(schema.get("oneOf"), list):
            # Output is handled explicitly above; other oneOf fields are passed to the provider.
            cleaned[key] = value
            continue
        _check_schema_value(key, value, schema)
        cleaned[key] = value
    format_value = cleaned.get("output_format")
    if format_value:
        meta = parameters.get("output_format") if isinstance(parameters.get("output_format"), dict) else {}
        values = meta.get("values")
        if isinstance(values, list) and format_value not in values:
            raise GatewayError("invalid_request", "output format is unsupported by this model",
                               detail={"param": "output_format"}, status=400)
    background = cleaned.get("background")
    if isinstance(background, str):
        meta = parameters.get("background") if isinstance(parameters.get("background"), dict) else {}
        disallowed = meta.get("disallowed_formats_when")
        if isinstance(disallowed, dict) and format_value in (disallowed.get(background) or []):
            raise GatewayError("invalid_request", "output format does not support this background",
                               detail={"param": "output_format"}, status=400)
    for key, value in cleaned.items():
        meta = parameters.get(key) if isinstance(parameters.get(key), dict) else {}
        requires = meta.get("requires_format")
        if isinstance(requires, list) and value is not None and format_value not in requires:
            raise GatewayError("invalid_request", f"params.{key} requires a different output format",
                               detail={"param": key}, status=400)
    return cleaned


def _resolve_references(assets: Any, ref_ids: list[str], native: dict, kind: str) -> list[tuple[Any, dict]]:
    capabilities = native.get("capabilities") or {}
    limits = native.get("limits") or {}
    maximum = capabilities.get("max_input_images")
    if isinstance(maximum, int) and not isinstance(maximum, bool) and len(ref_ids) > maximum:
        raise GatewayError("invalid_request", "too many reference images",
                           detail={"max": maximum}, status=400)
    if ref_ids and kind == "image" and capabilities.get("edits") is False:
        raise GatewayError("invalid_request", "the model does not accept reference images",
                           detail={"model": native.get("model")}, status=400)
    supported = capabilities.get("supported_input_image_mimes")
    supported_mimes = {m.lower() for m in supported if isinstance(m, str)} if isinstance(supported, list) else None
    allowed = limits.get("allowed_mime_types")
    allowed_mimes = {m.lower() for m in allowed if isinstance(m, str)} if isinstance(allowed, list) else None
    max_bytes = limits.get("max_file_bytes")
    resolved = []
    for asset_id in ref_ids:
        asset = assets.get(asset_id)
        mime = str(asset.get("mime") or "").lower()
        if mime not in IMAGE_MIMES:
            raise GatewayError("invalid_request", "references must be PNG, JPEG or WebP images",
                               detail={"assetId": asset_id}, status=400)
        if supported_mimes is not None and mime not in supported_mimes:
            raise GatewayError("invalid_request", "reference format is not supported by this model",
                               detail={"assetId": asset_id}, status=400)
        if allowed_mimes is not None and mime not in allowed_mimes:
            raise GatewayError("invalid_request", "reference format is not supported by this model",
                               detail={"assetId": asset_id}, status=400)
        size = asset.get("bytes")
        if (
            isinstance(max_bytes, int)
            and not isinstance(max_bytes, bool)
            and isinstance(size, int)
            and size > max_bytes
        ):
            raise GatewayError("invalid_request", "reference image is too large",
                               detail={"assetId": asset_id, "maxBytes": max_bytes}, status=400)
        resolved.append((assets.path(asset_id), asset))
    return resolved


def _duration_seconds(value: Any, native: dict) -> int:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise GatewayError("invalid_request", "durationSec must be a positive whole number", status=400)
    if not math.isfinite(value) or value <= 0 or not float(value).is_integer():
        raise GatewayError("invalid_request", "durationSec must be a positive whole number", status=400)
    duration = int(value)
    values = (native.get("capabilities") or {}).get("durations", {}).get("values")
    if isinstance(values, list) and (duration == -1 or duration not in values):
        raise GatewayError("invalid_request", "durationSec is not supported by this model",
                           detail={"durationSec": duration}, status=400)
    return duration


def _confirm_gate(body: dict, model: str, kind: str, estimate: dict) -> None:
    if body.get("confirm") is True:
        return
    raise GatewayError(
        "confirmation_required",
        "confirm must be true to submit a paid AMR generation",
        detail={"model": model, "kind": kind, "estimate": estimate},
        status=409,
    )


async def _reject_unconfirmed(request: Request, body: dict, model: str, kind: str) -> None:
    """Refuse an unconfirmed paid submission with the model's published estimate.

    The catalogue read is free and cached, so it costs nothing; when it is unreachable the refusal
    still stands, with an unknown estimate.
    """
    estimate = {"kind": "unknown", "currency": "USD", "basis": "the AMR catalogue is unreachable"}
    try:
        catalog = await _catalog(request.app)
    except GatewayError:
        pass
    else:
        estimate = estimate_for(catalog.native.get(model))
    _confirm_gate(body, model, kind, estimate)


# --------------------------------------------------------------------------- job execution


def _canceled_error() -> GatewayError:
    return GatewayError(
        "conflict",
        "generation canceled; the provider task was not cancelled",
        retryable=False,
        status=409,
    )


class _GatewayAMR(AMRClient):
    """AMR client that reports the provider task id and stops polling on cancel."""

    def __init__(self, *, job: Any, params: dict) -> None:
        super().__init__()
        self._job = job
        self._params = dict(params or {})
        self._progress_started = False

    def _check_canceled(self) -> None:
        if self._job.cancelled():
            raise _canceled_error()

    def _json(self, url: str, step: str, payload: dict | None = None, **kwargs: Any) -> dict:
        if payload is not None and step in _SUBMIT_STEPS:
            self._check_canceled()
            extra, self._params = self._params, {}
            if extra:
                payload = {**payload, **extra}
        return super()._json(url, step, payload, **kwargs)

    def _sleep(self, seconds: float) -> None:
        end = time.monotonic() + max(0.0, seconds)
        while True:
            self._check_canceled()
            left = end - time.monotonic()
            if left <= 0:
                return
            time.sleep(min(0.25, left))

    def _poll(self, url: str) -> dict:
        task_id = url.rstrip("/").rsplit("/", 1)[-1]
        if ID_RE.fullmatch(task_id):
            self._job.provider(task_id)
        if not self._progress_started:
            self._progress_started = True
            self._job.progress("generating", None)
        deadline = time.monotonic() + self.poll_timeout
        delay = self.poll_interval
        while (remaining := deadline - time.monotonic()) > 0:
            self._check_canceled()
            data = self._json(url, "task status", timeout=min(self.timeout, remaining))
            status = data.get("status")
            if status == "succeeded":
                self._job.progress("downloading", 0.85)
                return data
            if status in ("failed", "error", "cancelled", "canceled", "expired"):
                raise _task_failure(data)
            if status not in (
                "queued", "pending", "running", "processing", "submitted", "in_progress"
            ):
                raise AMRError("api_error", "unrecognized task status")
            self._sleep(min(delay, max(0.0, deadline - time.monotonic())))
            delay = min(delay * 2, 10)
        raise AMRError("timeout", "generation task did not finish before the deadline")


def _scrub(message: str) -> str:
    key = os.environ.get("AMR_API_KEY", "").strip()
    text = message.replace(key, "[redacted]") if key else message
    text = re.sub(r"[\x00-\x08\x0b-\x1f\x7f]", " ", text)
    return " ".join(text.split())[:300]


#: Provider failure codes that mean the account cannot pay for this request.
_QUOTA_CODES = frozenset(
    {"insufficient_balance", "insufficient_quota", "quota_exceeded", "tier_limit_exceeded", "payment_required"}
)
_CREDITS_RE = re.compile(r"required credits:\s*(\d+(?:\.\d+)?)", re.IGNORECASE)


def _task_failure(data: dict) -> AMRError:
    """Turn a failed provider task into an error that keeps what the provider said.

    The bare "task failed or was cancelled" text hid the provider's own reason
    (``insufficient_balance`` with the credits it required), which is the one
    thing a user can act on. The code is mapped for the envelope; the provider's
    code, message and credit requirement travel in ``detail``.
    """
    raw = data.get("error")
    error = raw if isinstance(raw, dict) else {}
    provider_code = next(
        (error[key] for key in ("code", "type") if isinstance(error.get(key), str) and error[key].strip()),
        None,
    )
    provider_code = _scrub(provider_code)[:64] if provider_code else None
    provider_message = next(
        (error[key] for key in ("message", "detail") if isinstance(error.get(key), str) and error[key].strip()),
        None,
    )
    provider_message = _scrub(provider_message) if provider_message else None
    detail: dict[str, Any] = {}
    if provider_code:
        detail["providerCode"] = provider_code
    if provider_message:
        detail["providerMessage"] = provider_message
    credits = error.get("requiredCredits", error.get("required_credits"))
    if isinstance(credits, bool) or not isinstance(credits, (int, float)):
        # ``insufficient_balance`` states the amount in prose; keep it structured.
        match = _CREDITS_RE.search(provider_message or "")
        credits = float(match.group(1)) if match else None
    if credits is not None:
        detail["requiredCredits"] = credits
    code = "quota_exceeded" if provider_code in _QUOTA_CODES else "job_failed"
    text = ": ".join(part for part in (provider_code, provider_message) if part)
    exc = AMRError(code, text or "generation task failed or was cancelled")
    exc.detail = detail
    return exc


def _redact_key(value: Any, key: str) -> Any:
    """Replace the exact AMR key inside provider-supplied strings, nested or not.

    Only the configured value is replaced, so ordinary text that merely mentions
    a credential word is left as the provider wrote it.
    """
    if not key:
        return value
    if isinstance(value, str):
        return value.replace(key, "[redacted]")
    if isinstance(value, dict):
        return {name: _redact_key(item, key) for name, item in value.items()}
    if isinstance(value, list):
        return [_redact_key(item, key) for item in value]
    return value


def _scrub_detail(value: Any) -> Any:
    """Apply :func:`_scrub` to every string inside an error detail."""
    if isinstance(value, str):
        return _scrub(value)
    if isinstance(value, dict):
        return {key: _scrub_detail(item) for key, item in value.items()}
    if isinstance(value, list):
        return [_scrub_detail(item) for item in value]
    return value


def _gateway_error(exc: AMRError) -> GatewayError:
    code = exc.code if exc.code in _AMR_STATUS else "upstream_error"
    detail = getattr(exc, "detail", None)
    return GatewayError(
        code,
        _scrub(str(exc)),
        detail=_scrub_detail(detail) if isinstance(detail, dict) and detail else None,
        retryable=code in ("timeout", "network_error", "rate_limited"),
        status=_AMR_STATUS.get(code, 502),
    )


def _asset_slug(value: str) -> str:
    slug = re.sub(r"[^A-Za-z0-9._-]+", "-", value).strip("-._")
    return slug[:48] or "model"


def _asset_name(model: str, job_id: str, suffix: str) -> str:
    stamp = datetime.now(UTC).strftime("%Y%m%dT%H%M%SZ")
    ident = re.sub(r"[^A-Za-z0-9]", "", str(job_id))[:8] or "job"
    return f"amr-{_asset_slug(model)}-{ident}-{stamp}{suffix}"


def _video_output(path: Any) -> tuple[str, str]:
    try:
        with path.open("rb") as handle:
            head = handle.read(64)
    except OSError:
        return "video/mp4", ".mp4"
    if len(head) >= 12 and head[4:8] == b"ftyp":
        if head[8:12] == b"qt  ":
            return "video/quicktime", ".mov"
        return "video/mp4", ".mp4"
    if head.startswith(b"\x1aE\xdf\xa3"):
        return "video/webm", ".webm"
    return "video/mp4", ".mp4"


def _enrich_manifest(manifest: dict, name: str, references: list[dict], params: dict) -> dict:
    enriched = dict(manifest)
    request = dict(manifest.get("request") or {})
    request["references"] = references
    request["params"] = params
    enriched["request"] = request
    output = dict(manifest.get("output") or {})
    output["name"] = name
    enriched["output"] = output
    return enriched


def _run_generation(
    job: Any,
    *,
    kind: str,
    model: str,
    prompt: str,
    platform: dict | None,
    references: list[tuple[Any, dict]],
    seed: int | None,
    duration: int | None,
    params: dict,
    suffix: str,
    assets: Any,
) -> dict:
    if job.cancelled():
        raise _canceled_error()
    client = _GatewayAMR(job=job, params=params)
    out = job.directory / f"output{suffix}"
    job.progress("submitting", 0.05)
    try:
        if kind == "image":
            manifest = generate_image(
                platform, "cover", prompt, model, out,
                references=tuple(path for path, _ in references), seed=seed, client=client,
            )
        else:
            manifest = generate_video(
                platform, prompt, model, out,
                duration_seconds=duration, references=tuple(path for path, _ in references),
                seed=seed, client=client,
            )
    except GatewayError:
        raise
    except AMRError as exc:
        raise _gateway_error(exc) from None
    except MediaError:
        raise GatewayError("internal", "local media processing failed", status=500) from None
    except OSError:
        raise GatewayError("internal", "media storage failed", status=500) from None
    except Exception:  # noqa: BLE001 - downstream library errors may contain host paths
        raise GatewayError("internal", "AMR generation failed", status=500) from None
    job.progress("storing", 0.95)
    if kind == "image":
        mime = IMAGE_SUFFIX_MIME.get(suffix, "image/png")
        final_suffix = suffix
    else:
        mime, final_suffix = _video_output(out)
    name = _asset_name(model, job.id, final_suffix)
    provenance = _enrich_manifest(
        manifest,
        name,
        [
            {
                "assetId": asset.get("id"),
                "name": _scrub(str(asset.get("name") or "")),
                "sha256": asset.get("sha256"),
                "mime": asset.get("mime"),
            }
            for _, asset in references
        ],
        params,
    )
    try:
        asset = assets.add(
            out, name=name, origin="amr", job_id=job.id,
            provenance=provenance, synthetic=True, mime=mime,
        )
    except GatewayError:
        raise
    except Exception:  # noqa: BLE001 - storage errors may contain host paths
        raise GatewayError("internal", "asset storage failed", status=500) from None
    job.attach(asset["id"])
    return {
        "assetId": asset["id"],
        "assetIds": [asset["id"]],
        "model": model,
        "providerTaskId": provenance.get("provider_task_id"),
        "provenance": provenance,
    }


# --------------------------------------------------------------------------- generation routes


def _ref_ids(body: dict) -> list[str]:
    raw = body.get("refAssetIds")
    if raw is None:
        return []
    if not isinstance(raw, list):
        raise GatewayError("invalid_request", "refAssetIds must be a list", status=400)
    result: list[str] = []
    for value in raw[: MAX_REFERENCES + 1]:
        if not isinstance(value, str) or ID_RE.fullmatch(value) is None:
            raise GatewayError("invalid_request", "refAssetIds contains an invalid asset id", status=400)
        _guard_secret(value, "refAssetIds")
        if value not in result:
            result.append(value)
    if len(result) > MAX_REFERENCES:
        raise GatewayError("invalid_request", "too many reference images",
                           detail={"max": MAX_REFERENCES}, status=400)
    return result


def _seed_value(body: dict) -> int | None:
    value = body.get("seed")
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, int) or not -2147483648 <= value <= 2147483647:
        raise GatewayError("invalid_request", "seed must be a 32-bit integer", status=400)
    return value


async def _generation(request: Request, kind: str) -> JSONResponse:
    body = await json_body(request)
    model = require_str(body, "model")
    if not _valid_model_id(model):
        raise GatewayError("invalid_request", "model is invalid", status=400)
    _guard_secret(model, "model")
    prompt = _text_value(body.get("prompt"), "prompt")
    platform_id = _optional_str(body.get("platform"), "platform")
    # The budget gate answers before any AMR request, so an over-budget submission costs nothing
    # and works while the provider is unreachable.
    if body.get("confirm") is not True:
        await _reject_unconfirmed(request, body, model, kind)
    budget = request.app.state.jobs.budget()
    if inspect.isawaitable(budget):
        budget = await budget
    if isinstance(budget, dict):
        paid = budget.get("paidPerDay")
        used = budget.get("usedToday")
        if (
            isinstance(paid, int)
            and not isinstance(paid, bool)
            and isinstance(used, int)
            and not isinstance(used, bool)
            and used >= paid
        ):
            raise GatewayError(
                "budget_exceeded",
                "daily paid generation budget is exhausted",
                detail={"paidPerDay": paid, "usedToday": used},
                status=429,
            )
    catalog = await _catalog(request.app, require_native=True)
    native = catalog.native.get(model)
    if native is None or native.get("kind") != kind or not native.get("enabled", True):
        raise GatewayError("model_not_found", f"model {model} is not available for {kind} generation",
                           detail={"model": model, "kind": kind}, status=404)
    platform = _load_platform_checked(platform_id)
    target = _platform_target(platform, kind)
    ref_ids = _ref_ids(body)
    params = _check_params_shape(body.get("params"))
    if kind == "video":
        if body.get("seed") is not None:
            raise GatewayError("invalid_request", "video generation does not support seed",
                               detail={"unsupported": ["seed"]}, status=400)
        seed = None
    else:
        seed = _seed_value(body)
    duration = _duration_seconds(body.get("durationSec"), native) if kind == "video" else None
    if kind == "video" and duration is not None and isinstance(target, dict):
        max_seconds = target.get("max_seconds")
        if isinstance(max_seconds, int) and not isinstance(max_seconds, bool) and duration > max_seconds:
            raise GatewayError("invalid_request", "durationSec exceeds the platform clip limit",
                               detail={"maxSeconds": max_seconds}, status=400)
    limitations = native.get("limits") or {}
    max_prompt = limitations.get("max_prompt_length")
    if isinstance(max_prompt, int) and not isinstance(max_prompt, bool) and len(prompt) > max_prompt:
        raise GatewayError("invalid_request", "prompt is too long", detail={"limit": max_prompt}, status=400)
    if seed is not None:
        seed_schema = _schema_params_properties(native.get("inputSchema") or {}).get("seed")
        if not isinstance(seed_schema, dict):
            raise GatewayError("invalid_request", "seed is not supported by this model",
                               detail={"unsupported": ["seed"]}, status=400)
        _check_schema_value("seed", seed, seed_schema)
    params = _validate_generation_params(
        params, native, kind=kind, has_refs=bool(ref_ids), platform=platform
    )
    references = _resolve_references(request.app.state.assets, ref_ids, native, kind)
    suffix = _image_suffix(target, params) if kind == "image" else ".mp4"
    jobs = request.app.state.jobs
    assets = request.app.state.assets
    input_data: dict[str, Any] = {"model": model, "prompt": prompt, "platform": platform_id}
    if ref_ids:
        input_data["refAssetIds"] = ref_ids
    if seed is not None:
        input_data["seed"] = seed
    if params:
        input_data["params"] = params
    if kind == "video":
        input_data["durationSec"] = duration
    input_data = {field_name: value for field_name, value in input_data.items() if value is not None}

    def work(job: Any) -> dict:
        return _run_generation(
            job,
            kind=kind,
            model=model,
            prompt=prompt,
            platform=platform,
            references=references,
            seed=seed,
            duration=duration,
            params=params,
            suffix=suffix,
            assets=assets,
        )

    job = jobs.submit(f"amr.{kind}", input_data, work)
    return JSONResponse(job, status_code=202)


async def amr_images(request: Request) -> JSONResponse:
    return await _generation(request, "image")


async def amr_videos(request: Request) -> JSONResponse:
    return await _generation(request, "video")


# --------------------------------------------------------------------------- models route


async def amr_models(request: Request) -> JSONResponse:
    kind = request.query_params.get("kind")
    if kind is not None and kind not in ("image", "video", "audio", "text"):
        raise GatewayError("invalid_request", "kind must be image, video, audio or text", status=400)
    catalog = await _catalog(request.app)
    items = catalog.items
    if kind is not None:
        items = [item for item in items if item["kind"] == kind]
    return JSONResponse({"items": items})


# --------------------------------------------------------------------------- draft route


def _platform_limits(platform: dict | None) -> dict[str, int | None]:
    metadata = platform.get("metadata") if platform else None
    metadata = metadata if isinstance(metadata, dict) else {}
    limits: dict[str, int | None] = {}
    for field_name in ("title", "description", "tags"):
        raw = metadata.get(f"{field_name}_max_chars")
        limits[field_name] = raw if isinstance(raw, int) and not isinstance(raw, bool) and raw > 0 else None
    return limits


def _allowed_fields(platform: dict | None, limits: dict[str, int | None]) -> tuple[str, ...]:
    if platform is None:
        return ("title", "description", "tags")
    allowed = ["title"]
    if limits["description"] is not None:
        allowed.append("description")
    if limits["tags"] is not None:
        allowed.append("tags")
    return tuple(allowed)


def _limit_for(field_name: str, limits: dict[str, int | None]) -> int:
    configured = limits.get(field_name)
    ceiling = GLOBAL_LIMITS[field_name]
    return min(configured, ceiling) if configured else ceiling


def _trim_text(field_name: str, value: str, limit: int, flags: list[dict]) -> str:
    value = value.strip()
    if len(value) > limit:
        flags.append({"field": field_name, "limit": limit, "originalChars": len(value)})
        return value[:limit].rstrip()
    return value


def _trim_tags(value: Any, limit: int, flags: list[dict]) -> list[str] | None:
    if isinstance(value, str):
        raw_items = value.split(",")
    elif isinstance(value, list):
        raw_items = [item for item in value if isinstance(item, str)]
    else:
        return None
    items: list[str] = []
    seen: set[str] = set()
    for raw in raw_items[:200]:
        tag = raw.strip().lstrip("#").strip()
        if tag and tag not in seen:
            seen.add(tag)
            items.append(tag)
    if not items:
        return []
    total = sum(len(tag) for tag in items)
    original = total
    while items and total > limit:
        if len(items) == 1:
            items[0] = items[0][:limit].rstrip()
            total = len(items[0])
            break
        total -= len(items.pop())
    if total != original:
        flags.append({"field": "tags", "limit": limit, "originalChars": original})
    return items


def _normalize_fields(payload: dict, allowed: tuple[str, ...],
                      limits: dict[str, int | None]) -> tuple[dict, list[dict]]:
    fields: dict[str, Any] = {}
    flags: list[dict] = []
    if "title" in allowed and isinstance(payload.get("title"), str):
        fields["title"] = _trim_text("title", payload["title"], _limit_for("title", limits), flags)
    if "description" in allowed and isinstance(payload.get("description"), str):
        fields["description"] = _trim_text(
            "description", payload["description"], _limit_for("description", limits), flags
        )
    if "tags" in allowed:
        tags = _trim_tags(payload.get("tags"), _limit_for("tags", limits), flags)
        if tags is not None:
            fields["tags"] = tags
    return {key: value for key, value in fields.items() if value not in ("", [])}, flags


def _strip_fences(text: str) -> str:
    stripped = text.strip()
    if not stripped.startswith("```"):
        return stripped
    lines = stripped.splitlines()
    if lines and lines[0].startswith("```"):
        lines = lines[1:]
    if lines and lines[-1].strip() == "```":
        lines = lines[:-1]
    return "\n".join(lines).strip()


def _json_load(text: str) -> dict | None:
    try:
        value = json.loads(text)
    except ValueError:
        return None
    return value if isinstance(value, dict) else None


def _first_json_object(text: str) -> str | None:
    start = text.find("{")
    if start < 0:
        return None
    depth = 0
    in_string = False
    escaped = False
    for index in range(start, len(text)):
        char = text[index]
        if in_string:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                in_string = False
            continue
        if char == '"':
            in_string = True
        elif char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return text[start:index + 1]
    return text[start:]


def _strip_trailing_commas(text: str) -> str:
    out: list[str] = []
    in_string = False
    escaped = False
    index = 0
    while index < len(text):
        char = text[index]
        if in_string:
            out.append(char)
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                in_string = False
            index += 1
            continue
        if char == '"':
            in_string = True
            out.append(char)
            index += 1
            continue
        if char == ",":
            look = index + 1
            while look < len(text) and text[look].isspace():
                look += 1
            if look < len(text) and text[look] in "}]":
                index += 1
                continue
        out.append(char)
        index += 1
    return "".join(out)


def _balance_json(text: str) -> str:
    stack: list[str] = []
    in_string = False
    escaped = False
    for char in text:
        if in_string:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                in_string = False
            continue
        if char == '"':
            in_string = True
        elif char == "{":
            stack.append("}")
        elif char == "[":
            stack.append("]")
        elif char in "}]" and stack and stack[-1] == char:
            stack.pop()
    return text + "".join(reversed(stack))


def _json_object(text: str) -> dict | None:
    candidate = _strip_fences(text)
    value = _json_load(candidate)
    if value is not None:
        return value
    extracted = _first_json_object(candidate)
    if extracted is None:
        return None
    value = _json_load(extracted)
    if value is not None:
        return value
    return _json_load(_balance_json(_strip_trailing_commas(extracted)))


def _assistant_text(payload: dict) -> str:
    choices = payload.get("choices")
    if not isinstance(choices, list) or not choices or not isinstance(choices[0], dict):
        raise GatewayError("upstream_error", "AMR text response is invalid", status=502)
    message = choices[0].get("message")
    if not isinstance(message, dict):
        raise GatewayError("upstream_error", "AMR text response is invalid", status=502)
    content = message.get("content")
    parts: list[str] = []
    if isinstance(content, str):
        parts.append(content)
    elif isinstance(content, list):
        for part in content:
            if (
                isinstance(part, dict)
                and part.get("type") in (None, "text", "output_text")
                and isinstance(part.get("text"), str)
            ):
                parts.append(part["text"])
    text = "".join(parts).strip()
    if not text:
        raise GatewayError("upstream_error", "AMR text model returned no text", status=502)
    return text


def _draft_system(task: str, platform_id: str | None, allowed: tuple[str, ...],
                  limits: dict[str, int | None]) -> str:
    if task == "prompt":
        return (
            "You write one production-ready image or video generation prompt. "
            "Return only the prompt text: no title, no quotes, no markdown, no explanation. "
            "Describe subject, composition, lighting, style and mood concretely, and avoid text in the image."
        )
    names = ", ".join(allowed)
    lines = [
        "You draft metadata for a short video upload.",
        f'Return a strict JSON object with exactly these keys where applicable: {names}.',
        "title is a string, description is a string, tags is an array of short keyword strings.",
        "Do not wrap the JSON in markdown and do not add commentary.",
    ]
    if platform_id:
        lines.append(f"Platform: {platform_id}.")
    for field_name in allowed:
        limit = _limit_for(field_name, limits)
        lines.append(f"{field_name} limit: {limit} characters.")
    return " ".join(lines)


def _asset_context(asset: dict) -> str:
    parts = [
        f"asset kind: {asset.get('kind')}",
        f"asset name: {_scrub(str(asset.get('name') or ''))}",
    ]
    width, height = asset.get("width"), asset.get("height")
    if isinstance(width, int) and isinstance(height, int):
        parts.append(f"dimensions: {width}x{height}")
    duration = asset.get("durationSec")
    if isinstance(duration, (int, float)) and not isinstance(duration, bool) and math.isfinite(duration):
        parts.append(f"duration: {duration}s")
    if asset.get("synthetic") is True:
        parts.append("synthetic: true")
    provenance = asset.get("provenance")
    if isinstance(provenance, dict):
        request = provenance.get("request")
        source_prompt = request.get("prompt") if isinstance(request, dict) else None
        if isinstance(source_prompt, str) and source_prompt.strip():
            source_prompt = _scrub(source_prompt)[:600]
            parts.append(f"source prompt: {source_prompt}")
    return "\n".join(parts)


def _draft_user(task: str, context: dict, asset_context: str | None) -> str:
    lines = []
    if isinstance(context.get("title"), str) and context["title"].strip():
        lines.append(f"Working title: {context['title'].strip()}")
    if isinstance(context.get("notes"), str) and context["notes"].strip():
        lines.append(f"Notes: {context['notes'].strip()}")
    if asset_context:
        lines.append(asset_context)
    if task == "prompt":
        if not lines:
            lines.append("Create a versatile prompt for a short-form video cover image.")
    else:
        if not lines:
            lines.append("Create metadata for a short-form video.")
    return "\n".join(lines)


_STRICT_JSON_INSTRUCTION = (
    "The previous reply was not valid JSON. Return exactly one JSON object and nothing else: "
    "no markdown fences and no commentary."
)


def _draft_models(app: Any, available: set[str]) -> list[str]:
    configured = getattr(app.state, "draft_model", None)
    candidates = [configured.strip()] if isinstance(configured, str) and configured.strip() else []
    candidates.extend(_DRAFT_MODELS)
    return [candidate for candidate in dict.fromkeys(candidates) if candidate in available]


def _draft_model(app: Any, available: set[str]) -> str | None:
    return next(iter(_draft_models(app, available)), None)


def _trim_draft_text(text: str, flags: list[dict]) -> str:
    if len(text) > MAX_DRAFT_TEXT:
        flags.append({"field": "text", "limit": MAX_DRAFT_TEXT, "originalChars": len(text)})
        return text[:MAX_DRAFT_TEXT].rstrip()
    return text


async def _draft_candidate(
    client: httpx.AsyncClient,
    url: str,
    *,
    task: str,
    model: str,
    system: str,
    user: str,
    headers: dict[str, str] | None = None,
    timeout: httpx.Timeout | float | None = None,
) -> tuple[str, dict | None, GatewayError | None]:
    """Run one model's attempts; return ``(text, parsed, error)``.

    A non-``None`` error means this candidate produced no usable text or invalid
    metadata JSON after its retries, so the caller may try the next candidate.
    Transport and provider HTTP errors propagate unchanged.
    """
    attempts = 2 if task == "metadata" else 1
    for attempt in range(attempts):
        instruction = system if attempt == 0 else f"{system} {_STRICT_JSON_INSTRUCTION}"
        payload = {
            "model": model,
            "messages": [
                {"role": "system", "content": instruction},
                {"role": "user", "content": user},
            ],
            "max_tokens": _DRAFT_MAX_TOKENS[task],
            "stream": False,
        }
        response = await _post_json(
            client, url, payload, DRAFT_READ_LIMIT,
            "AMR text model", not_found="model_not_found",
            headers=headers, timeout=timeout,
        )
        try:
            text = _assistant_text(response)
        except GatewayError as error:
            return "", None, error
        if task != "metadata":
            return text, None, None
        parsed = _json_object(text)
        if parsed is not None:
            return text, parsed, None
    return "", None, GatewayError(
        "upstream_error", "AMR text model did not return valid JSON", status=502
    )


async def amr_draft(request: Request) -> JSONResponse:
    body = await json_body(request)
    task = require_str(body, "task")
    if task not in ("metadata", "prompt"):
        raise GatewayError("invalid_request", "task must be metadata or prompt", status=400)
    platform_id = _optional_str(body.get("platform"), "platform")
    platform = _load_platform_checked(platform_id)
    context = body.get("context")
    if context is None:
        context = {}
    if not isinstance(context, dict):
        raise GatewayError("invalid_request", "context must be an object", status=400)
    for field_name, limit in (("title", 2000), ("notes", 8000)):
        value = context.get(field_name)
        if value is not None and (not isinstance(value, str) or len(value) > limit):
            raise GatewayError("invalid_request", f"context.{field_name} is invalid", status=400)
        if isinstance(value, str):
            _guard_secret(value, f"context.{field_name}")
    asset_id = context.get("assetId")
    asset_context = None
    if asset_id is not None:
        if not isinstance(asset_id, str) or ID_RE.fullmatch(asset_id) is None:
            raise GatewayError("invalid_request", "context.assetId is invalid", status=400)
        _guard_secret(asset_id, "context.assetId")
        asset_context = _asset_context(request.app.state.assets.get(asset_id))
    limits = _platform_limits(platform)
    allowed = _allowed_fields(platform, limits)
    catalog = await _catalog(request.app)
    if not catalog.openai_ok:
        raise GatewayError("upstream_unreachable", "AMR text catalog is unavailable",
                           retryable=True, status=502)
    text_models = [
        item
        for item in catalog.items
        if item["kind"] == "text" and item.get("enabled", True) and "text" in item["inputModalities"]
    ]
    available = {item["id"] for item in text_models}
    requested = body.get("model")
    if requested is not None:
        if not _valid_model_id(requested):
            raise GatewayError("invalid_request", "model is invalid", status=400)
        _guard_secret(requested, "model")
        if requested not in available:
            raise GatewayError("model_not_found", f"model {requested} is not a text model",
                               detail={"model": requested, "kind": "text"}, status=404)
        models = [requested]
    else:
        models = _draft_models(request.app, available)
        if not models:
            raise GatewayError("upstream_error", "no AMR text model is available", status=502)
    key, base, _ = _amr_config()
    system = _draft_system(task, platform_id, allowed, limits)
    user = _draft_user(task, context, asset_context)
    headers = {"Accept": "application/json", "Authorization": f"Bearer {key}", "User-Agent": "opdgw"}
    timeout = httpx.Timeout(60.0)
    client = _async_client()
    model = ""
    parsed: dict | None = None
    text = ""
    last_error: GatewayError | None = None
    for candidate in models:
        candidate_text, candidate_parsed, error = await _draft_candidate(
            client, base + "/chat/completions", task=task, model=candidate,
            system=system, user=user, headers=headers, timeout=timeout,
        )
        if error is not None:
            last_error = error
            continue
        model, text, parsed = candidate, candidate_text, candidate_parsed
        break
    else:
        raise last_error or GatewayError(
            "upstream_error", "AMR text model returned no text", status=502
        )
    text = _redact_key(text, key)
    parsed = _redact_key(parsed, key)
    flags: list[dict] = []
    result: dict[str, Any] = {"model": model, "text": _trim_draft_text(text, flags)}
    if task == "metadata":
        fields, field_flags = _normalize_fields(parsed, allowed, limits)
        flags.extend(field_flags)
        if flags:
            fields["trimmed"] = flags
        if fields:
            result["fields"] = fields
    elif flags:
        result["fields"] = {"trimmed": flags}
    return JSONResponse(result)


# Imported after the helpers above: the audio routes import them, so the names
# must already exist when this module loads.
from .audio import routes as audio_routes  # noqa: E402

routes = [
    Route("/v1/amr/models", amr_models, methods=["GET"]),
    Route("/v1/amr/images", amr_images, methods=["POST"]),
    Route("/v1/amr/videos", amr_videos, methods=["POST"]),
    Route("/v1/amr/draft", amr_draft, methods=["POST"]),
    *audio_routes,
]
