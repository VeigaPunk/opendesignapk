"""AMR audio generation: speech, music and sound effects.

The native audio routes sit beside the image and video routes: a paid POST
returns a provider task that is polled until it succeeds, then the generated
file is stored as a synthetic ``amr`` asset with a generation manifest.

The request is validated against the model's published native ``input_schema``;
nothing is forwarded that the schema does not describe, and a submission never
happens without an explicit confirmation and a free slot in the daily budget.
"""

from __future__ import annotations

import base64
import hashlib
import json
import re
import time
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from starlette.requests import Request
from starlette.responses import JSONResponse
from starlette.routing import Route
from trndsttr_media.clients.amr import AMRClient, AMRError, trace_task

from .amr import (
    _amr_config,
    _canceled_error,
    _catalog,
    _check_schema_value,
    _gateway_error,
    _guard_secret,
    estimate_for,
)
from .errors import GatewayError, json_body, require_str

MODEL_RE = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9._/-]*\Z")
PARAM_KEY_RE = re.compile(r"[A-Za-z0-9_]{1,64}\Z")

MAX_MODEL_CHARS = 200
MAX_PARAMS_KEYS = 40
MAX_PARAMS_BYTES = 64 << 10
MAX_PARAM_DEPTH = 6

#: Native catalog kind -> path segment below ``/audio``.
AUDIO_ROUTE = {
    "audio_speech": "speech",
    "audio_music": "music",
    "audio_sound_effects": "sound-effects",
}

#: Native catalog kind -> required prompt field inside ``parameters``.
PROMPT_FIELD = {
    "audio_speech": "text",
    "audio_music": "prompt",
    "audio_sound_effects": "text",
}

_PENDING_STATUSES = frozenset(
    {"queued", "pending", "running", "processing", "submitted", "in_progress"}
)
_FAILED_STATUSES = frozenset({"failed", "error", "cancelled", "canceled", "expired"})

_EXACT_SUFFIX = {
    "mp3": ".mp3",
    "wav": ".wav",
    "pcm": ".pcm",
    "ogg": ".ogg",
    "ogg_opus": ".ogg_opus",
    "opus": ".ogg_opus",
    "mpeg": ".mp3",
}
_TOKEN_SUFFIX = {
    "mp3": ".mp3",
    "mpeg": ".mp3",
    "wav": ".wav",
    "pcm": ".pcm",
    "ogg": ".ogg",
    "opus": ".ogg_opus",
}
_SUFFIX_MIME = {
    ".mp3": "audio/mpeg",
    ".wav": "audio/wav",
    ".pcm": "audio/pcm",
    ".ogg": "audio/ogg",
    ".ogg_opus": "audio/ogg",
}


def _utc() -> str:
    return datetime.now(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def _check_param_shape(value: Any, depth: int = 0) -> None:
    if depth > MAX_PARAM_DEPTH:
        raise GatewayError("invalid_request", "params are too deeply nested", status=400)
    if isinstance(value, dict):
        for key, item in value.items():
            if PARAM_KEY_RE.fullmatch(key) is None:
                raise GatewayError("invalid_request", "invalid param name", status=400)
            _check_param_shape(item, depth + 1)
    elif isinstance(value, list):
        for item in value:
            _check_param_shape(item, depth + 1)


def _guard_params(value: Any) -> None:
    if isinstance(value, str):
        _guard_secret(value, "params")
    elif isinstance(value, dict):
        for key, item in value.items():
            _guard_secret(key, "params")
            _guard_params(item)
    elif isinstance(value, list):
        for item in value:
            _guard_params(item)


def _params_object(body: dict) -> dict:
    raw = body.get("params")
    if not isinstance(raw, dict):
        raise GatewayError(
            "invalid_request", "params must be a JSON object", detail={"field": "params"}, status=400
        )
    if len(raw) > MAX_PARAMS_KEYS:
        raise GatewayError(
            "invalid_request", "too many params", detail={"limit": MAX_PARAMS_KEYS}, status=400
        )
    _check_param_shape(raw)
    _guard_params(raw)
    try:
        encoded = json.dumps(raw, allow_nan=False, ensure_ascii=False).encode()
    except ValueError:
        raise GatewayError(
            "invalid_request", "params must contain finite JSON values", status=400
        ) from None
    if len(encoded) > MAX_PARAMS_BYTES:
        raise GatewayError(
            "invalid_request", "params are too large", detail={"limit": MAX_PARAMS_BYTES}, status=400
        )
    return raw


def _collect_unsupported(value: Any, schema: dict, prefix: str, out: list[str]) -> None:
    if not isinstance(value, dict) or not isinstance(schema, dict):
        return
    properties = schema.get("properties")
    if not isinstance(properties, dict):
        return
    for key, item in value.items():
        path = f"{prefix}.{key}" if prefix else key
        if key not in properties:
            out.append(path)
        else:
            _collect_unsupported(item, properties[key], path, out)


def _require_fields(value: Any, schema: dict, prefix: str) -> None:
    if not isinstance(value, dict) or not isinstance(schema, dict):
        return
    properties = schema.get("properties") if isinstance(schema.get("properties"), dict) else {}
    required = schema.get("required")
    if isinstance(required, list):
        missing = [f"{prefix}.{key}" if prefix else key for key in required if key not in value]
        if missing:
            raise GatewayError(
                "invalid_request",
                "params is missing required fields",
                detail={"missing": missing},
                status=400,
            )
    for key, item in value.items():
        child = properties.get(key)
        if isinstance(child, dict):
            _require_fields(item, child, f"{prefix}.{key}" if prefix else key)


def _validate_parameters(params: dict, native: dict) -> None:
    input_schema = native.get("inputSchema")
    properties = input_schema.get("properties") if isinstance(input_schema, dict) else None
    schema = properties.get("parameters") if isinstance(properties, dict) else None
    if not isinstance(schema, dict) or not isinstance(schema.get("properties"), dict):
        raise GatewayError(
            "upstream_error", "the AMR catalog has no schema for this audio model", status=502
        )
    unsupported: list[str] = []
    _collect_unsupported(params, schema, "", unsupported)
    if unsupported:
        raise GatewayError(
            "invalid_request",
            "params contains unsupported fields",
            detail={"unsupported": sorted(unsupported)},
            status=400,
        )
    _require_fields(params, schema, "")
    for key, value in params.items():
        _check_schema_value(key, value, schema["properties"][key])


def _audio_kind(native: dict) -> str | None:
    """Return the native audio kind, or None when the row is not an audio model."""
    kind = native.get("kind")
    if kind in AUDIO_ROUTE:
        return kind
    if kind not in (None, "audio"):
        return None
    found: set[str] = set()
    for endpoint in native.get("endpoints") or []:
        if not isinstance(endpoint, dict) or endpoint.get("method") != "POST":
            continue
        path = endpoint.get("path")
        if not isinstance(path, str):
            continue
        segment = path.rstrip("/").rsplit("/", 1)[-1]
        for raw_kind, route in AUDIO_ROUTE.items():
            if segment == route:
                found.add(raw_kind)
    return found.pop() if len(found) == 1 else None


def _voice_value(body: dict, kind: str, native: dict) -> str | None:
    voice = body.get("voice")
    if kind != "audio_speech":
        if voice is not None:
            raise GatewayError(
                "invalid_request",
                "voice is only supported for speech models",
                detail={"unsupported": ["voice"]},
                status=400,
            )
        return None
    if not isinstance(voice, str) or not voice.strip():
        raise GatewayError(
            "invalid_request", "voice is required for speech generation", detail={"field": "voice"},
            status=400,
        )
    voice = voice.strip()
    _guard_secret(voice, "voice")
    input_schema = native.get("inputSchema")
    properties = input_schema.get("properties") if isinstance(input_schema, dict) else None
    voice_schema = properties.get("voice") if isinstance(properties, dict) else None
    enum = voice_schema.get("enum") if isinstance(voice_schema, dict) else None
    if not isinstance(enum, list) or voice not in enum:
        raise GatewayError(
            "invalid_request", "voice is not published by this model", detail={"param": "voice"},
            status=400,
        )
    return voice


def _format_suffix(value: Any, field: str) -> str:
    if value is None:
        return ".mp3"
    fmt = value.strip().lower()
    suffix = _EXACT_SUFFIX.get(fmt)
    if suffix is None:
        suffix = _TOKEN_SUFFIX.get(fmt.split("_", 1)[0])
    if suffix is None:
        raise GatewayError(
            "invalid_request", "output format is unsupported", detail={"param": field}, status=400
        )
    return suffix


def _output_suffix(kind: str, params: dict) -> str:
    if kind == "audio_speech":
        audio_params = params.get("audio_params")
        value = audio_params.get("format") if isinstance(audio_params, dict) else None
        return _format_suffix(value, "audio_params.format")
    if kind == "audio_sound_effects":
        return _format_suffix(params.get("output_format"), "output_format")
    return ".mp3"


def _slug(value: str) -> str:
    slug = re.sub(r"[^A-Za-z0-9._-]+", "-", value).strip("-._")
    return slug[:48] or "model"


def _asset_name(model: str, job_id: str, suffix: str) -> str:
    stamp = datetime.now(UTC).strftime("%Y%m%dT%H%M%SZ")
    ident = re.sub(r"[^A-Za-z0-9]", "", str(job_id))[:8] or "job"
    return f"amr-{_slug(model)}-{ident}-{stamp}{suffix}"


def _digest(path: Path) -> tuple[int, str]:
    digest = hashlib.sha256()
    size = 0
    with path.open("rb") as handle:
        while chunk := handle.read(1 << 20):
            size += len(chunk)
            digest.update(chunk)
    return size, digest.hexdigest()


class _AudioAMR(AMRClient):
    """AMR client that reports the provider task and stops polling on cancel."""

    def __init__(self, *, job: Any) -> None:
        super().__init__()
        self._job = job
        self._progress_started = False

    def _check_canceled(self) -> None:
        if self._job.cancelled():
            raise _canceled_error()

    def _sleep(self, seconds: float) -> None:
        end = time.monotonic() + max(0.0, seconds)
        while True:
            self._check_canceled()
            left = end - time.monotonic()
            if left <= 0:
                return
            time.sleep(min(0.25, left))

    def _poll(self, url: str) -> dict:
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
            if status in _FAILED_STATUSES:
                raise AMRError("job_failed", "audio generation task failed or was cancelled")
            if status not in _PENDING_STATUSES:
                raise AMRError("api_error", "unrecognized task status")
            self._sleep(min(delay, max(0.0, deadline - time.monotonic())))
            delay = min(delay * 2, 10)
        raise AMRError("timeout", "audio generation task did not finish before the deadline")

    def generate(
        self, *, kind: str, model: str, voice: str | None, parameters: dict, out: Path
    ) -> str | None:
        self._check_canceled()
        body: dict[str, Any] = {"model": model, "parameters": dict(parameters)}
        if kind == "audio_speech":
            body["voice"] = voice
        try:
            submitted = self._json(f"{self._native}/audio/{AUDIO_ROUTE[kind]}", "audio submit", body)
        except AMRError as exc:
            if exc.status == 404:
                raise AMRError("model_not_found", "audio submit failed (HTTP 404)", status=404) from None
            raise
        task_id = self._id(submitted, "task_id") if "task_id" in submitted else None
        with trace_task(task_id):
            if task_id is not None:
                self._job.provider(task_id)
                submitted = self._poll(f"{self._native}/audio/tasks/{task_id}")
            entries = submitted.get("assets") or submitted.get("data")
            if not isinstance(entries, list) or not entries or not isinstance(entries[0], dict):
                raise AMRError("api_error", "no generated audio returned")
            encoded = entries[0].get("b64_json")
            if isinstance(encoded, str) and encoded:
                try:
                    out.write_bytes(base64.b64decode(encoded, validate=True))
                except ValueError:
                    raise AMRError("api_error", "invalid base64 audio") from None
            else:
                self._download(self._storage(entries[0].get("url")), out)
        return task_id


def _run_audio(
    job: Any,
    *,
    model: str,
    kind: str,
    voice: str | None,
    params: dict,
    suffix: str,
    assets: Any,
) -> dict:
    if job.cancelled():
        raise _canceled_error()
    out = job.directory / f"output{suffix}"
    started = _utc()
    job.progress("submitting", 0.05)
    try:
        client = _AudioAMR(job=job)
        task_id = client.generate(
            kind=kind, model=model, voice=voice, parameters=params, out=out
        )
        size, digest = _digest(out)
        if size <= 0:
            raise AMRError("asset_error", "generated audio is empty")
    except GatewayError:
        raise
    except AMRError as exc:
        raise _gateway_error(exc) from None
    except OSError:
        raise GatewayError("internal", "audio storage failed", status=500) from None
    except Exception:  # noqa: BLE001 - downstream library errors may contain host paths
        raise GatewayError("internal", "AMR audio generation failed", status=500) from None
    finished = _utc()
    job.progress("storing", 0.95)
    name = _asset_name(model, job.id, suffix)
    manifest = {
        "schema_version": 1,
        "kind": "audio",
        "role": None,
        "provider": "amr",
        "model": model,
        "request": {"parameters": dict(params), "voice": voice},
        "provider_task_id": task_id,
        "output": {
            "name": name,
            "sha256": digest,
            "bytes": size,
            "width": None,
            "height": None,
            "duration_seconds": None,
            "postprocess": [],
        },
        "synthetic": True,
        "started_at": started,
        "finished_at": finished,
        "evidence": "empirically_tested",
    }
    try:
        asset = assets.add(
            out,
            name=name,
            origin="amr",
            job_id=job.id,
            provenance=manifest,
            synthetic=True,
            mime=_SUFFIX_MIME[suffix],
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
        "providerTaskId": task_id,
        "provenance": manifest,
    }


def _confirm_gate(body: dict, model: str, native: dict) -> None:
    if body.get("confirm") is True:
        return
    raise GatewayError(
        "confirmation_required",
        "confirm must be true to submit a paid AMR audio generation",
        detail={"model": model, "kind": "audio", "estimate": estimate_for(native)},
        status=409,
    )


def _budget_gate(jobs: Any) -> None:
    budget = jobs.budget()
    if budget["usedToday"] >= budget["paidPerDay"]:
        raise GatewayError(
            "budget_exceeded",
            "daily paid generation budget is exhausted",
            detail={"paidPerDay": budget["paidPerDay"], "usedToday": budget["usedToday"]},
            status=429,
        )


async def amr_audio(request: Request) -> JSONResponse:
    body = await json_body(request)
    model = require_str(body, "model")
    if len(model) > MAX_MODEL_CHARS or MODEL_RE.fullmatch(model) is None:
        raise GatewayError("invalid_request", "model is invalid", status=400)
    _guard_secret(model, "model")
    _amr_config()
    _budget_gate(request.app.state.jobs)
    catalog = await _catalog(request.app, require_native=True)
    native = catalog.native.get(model)
    kind = _audio_kind(native) if isinstance(native, dict) else None
    if kind is None or native.get("enabled") is False:
        raise GatewayError(
            "model_not_found",
            f"model {model} is not available for audio generation",
            detail={"model": model, "kind": "audio"},
            status=404,
        )
    _confirm_gate(body, model, native)
    voice = _voice_value(body, kind, native)
    params = _params_object(body)
    _validate_parameters(params, native)
    prompt = params[PROMPT_FIELD[kind]]
    limits = native.get("limits") or {}
    max_prompt = limits.get("max_prompt_length")
    if isinstance(max_prompt, int) and not isinstance(max_prompt, bool) and len(prompt) > max_prompt:
        raise GatewayError(
            "invalid_request", "prompt is too long", detail={"limit": max_prompt}, status=400
        )
    suffix = _output_suffix(kind, params)
    input_data: dict[str, Any] = {"model": model, "params": params}
    if voice is not None:
        input_data["voice"] = voice
    jobs = request.app.state.jobs
    assets = request.app.state.assets

    def work(job: Any) -> dict:
        return _run_audio(
            job,
            model=model,
            kind=kind,
            voice=voice,
            params=params,
            suffix=suffix,
            assets=assets,
        )

    job = jobs.submit("amr.audio", input_data, work)
    return JSONResponse(job, status_code=202)


routes = [Route("/v1/amr/audio", amr_audio, methods=["POST"])]
