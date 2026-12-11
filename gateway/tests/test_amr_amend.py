"""Offline checks for the amended AMR DTO, params forwarding, drafts and estimates."""

from __future__ import annotations

import pytest

from opdgw.amr import (
    _clean_endpoints,
    _draft_model,
    _duration_seconds,
    _json_object,
    _merge_catalog,
    _validate_generation_params,
    estimate_for,
)
from opdgw.errors import GatewayError


def _image_native(**overrides):
    entry = {
        "model": "test-image",
        "kind": "image",
        "enabled": True,
        "endpoints": [{"method": "POST", "path": "/api/v1/media/images/generations"}],
        "inputSchema": {
            "properties": {
                "model": {"type": "string"},
                "prompt": {"type": "string"},
                "n": {"type": "integer", "minimum": 1, "maximum": 10},
                "output": {"type": "object"},
                "seed": {"type": "integer"},
                "quality": {"type": "string", "enum": ["low", "high"]},
            }
        },
        "capabilities": {
            "profiles": {"generations": {"profiles": [{"aspect_ratio": "1:1", "resolution": "1K"}]}}
        },
        "limits": {},
        "description": "Test image model ($0.0091–$0.222/image).",
        "llm_description": "",
    }
    entry.update(overrides)
    return entry


def test_estimate_from_published_prose():
    assert estimate_for({"description": "Range ($0.0091–$0.222/image)."}) == {
        "kind": "range",
        "currency": "USD",
        "min": 0.0091,
        "max": 0.222,
        "unit": "image",
        "basis": 'catalog description: "$0.0091–$0.222/image"',
    }
    assert estimate_for({"description": "Per second ($0.048—$0.052/s)."})["unit"] == "s"
    assert estimate_for({"description": "Flat ($0.30/task)."})["kind"] == "fixed"
    assert estimate_for({"description": "Characters ($0.03/1K characters)."})["unit"] == "1K characters"
    assert estimate_for({"description": "Credit-billed."})["kind"] == "unknown"
    assert estimate_for(None) == {
        "kind": "unknown",
        "currency": "USD",
        "basis": "no native catalog entry",
    }


def test_merge_catalog_reports_audio_roles_and_native():
    openai = [
        {
            "id": "test-image",
            "enabled": True,
            "inputModalities": ["text", "image"],
            "outputModalities": ["image"],
        },
        {
            "id": "test-text",
            "enabled": True,
            "inputModalities": ["text"],
            "outputModalities": ["text"],
        },
    ]
    native = {
        "test-image": _image_native(),
        "voice-model": {
            "model": "voice-model",
            "kind": "audio_speech",
            "enabled": True,
            "endpoints": [{"method": "POST", "path": "/api/v1/media/audio/speech"}],
            "inputSchema": {"properties": {"voice": {"type": "string"}}},
            "capabilities": {},
            "limits": {},
            "description": "Speech ($0.03/1K characters).",
            "llm_description": "",
        },
    }
    roles = {
        "test-image": {"roles": ["cover", "thumbnail"], "notes": "catalog note"},
    }
    items = {item["id"]: item for item in _merge_catalog(openai, native, roles)}

    image = items["test-image"]
    assert image["roles"] == ["cover", "thumbnail"]
    assert image["notes"] == "catalog note"
    assert image["estimate"]["kind"] == "range"
    assert set(image) == {
        "id", "kind", "enabled", "inputModalities", "outputModalities", "roles", "notes", "native",
        "estimate",
    }

    audio = items["voice-model"]
    assert audio["kind"] == "audio"
    assert audio["outputModalities"] == ["audio"]
    assert audio["roles"] == []
    assert audio["native"]["inputSchema"] == {"properties": {"voice": {"type": "string"}}}
    assert audio["estimate"]["kind"] == "fixed"

    text = items["test-text"]
    assert text["roles"] == []
    assert text["native"] is None
    assert text["estimate"]["kind"] == "unknown"


def test_params_unsupported_fields_are_reported_together():
    with pytest.raises(GatewayError) as exc:
        _validate_generation_params(
            {"seed": 1, "bogus": 2, "other": 3},
            _image_native(), kind="image", has_refs=False, platform=None,
        )
    assert exc.value.code == "invalid_request"
    assert exc.value.detail == {"unsupported": ["bogus", "other", "seed"]}


def test_params_output_pair_and_platform_control():
    native = _image_native()
    with pytest.raises(GatewayError):
        _validate_generation_params(
            {"output": {"aspect_ratio": "16:9", "resolution": "1K"}},
            native, kind="image", has_refs=False, platform=None,
        )
    assert _validate_generation_params(
        {"output": {"aspect_ratio": "1:1", "resolution": "1K"}, "quality": "high"},
        native, kind="image", has_refs=False, platform=None,
    ) == {"output": {"aspect_ratio": "1:1", "resolution": "1K"}, "quality": "high"}
    with pytest.raises(GatewayError) as exc:
        _validate_generation_params(
            {"output": {"aspect_ratio": "1:1", "resolution": "1K"}},
            native, kind="image", has_refs=False, platform={"id": "tiktok"},
        )
    assert exc.value.detail == {"unsupported": ["output"]}


def test_video_params_and_magi_audio():
    video = {
        "model": "test-video",
        "kind": "video",
        "enabled": True,
        "inputSchema": {
            "properties": {
                "model": {"type": "string"},
                "prompt": {"type": "string"},
                "duration": {"type": "integer"},
                "ratio": {"type": "string"},
                "videos": {"type": "array"},
                "audios": {"type": "array"},
            }
        },
        "capabilities": {"durations": {"values": [4, 5]}},
        "limits": {},
    }
    with pytest.raises(GatewayError) as exc:
        _validate_generation_params(
            {"videos": [], "audios": []}, video, kind="video", has_refs=False, platform=None,
        )
    assert exc.value.detail == {"unsupported": ["audios", "videos"]}
    assert _validate_generation_params(
        {"ratio": "16:9"}, video, kind="video", has_refs=False, platform=None,
    ) == {"ratio": "16:9"}

    magi = {
        **video,
        "model": "magi-2",
        "inputSchema": {
            "properties": {
                **video["inputSchema"]["properties"],
                "generate_audio": {"type": "boolean", "enum": [True]},
            }
        },
    }
    with pytest.raises(GatewayError) as exc:
        _validate_generation_params(
            {"generate_audio": False}, magi, kind="video", has_refs=False, platform=None,
        )
    assert exc.value.detail == {"unsupported": ["generate_audio"]}


def test_duration_rejects_sentinel_and_unpublished_values():
    native = {"capabilities": {"durations": {"values": [4, 5]}}}
    assert _duration_seconds(4, native) == 4
    for value in (-1, 3, 4.5):
        with pytest.raises(GatewayError):
            _duration_seconds(value, native)


def test_json_repair_is_conservative():
    assert _json_object('```json\n{"title": "a",}\n```') == {"title": "a"}
    assert _json_object('Here: {"title": {"nested": "keep,}"}, } end') == {"title": {"nested": "keep,}"}}
    assert _json_object('{"title": "a"') == {"title": "a"}
    assert _json_object('{"a": 1} {"b": 2}') == {"a": 1}
    assert _json_object("not json") is None


def test_endpoints_read_camel_and_snake_schema_keys():
    _, schema = _clean_endpoints(
        [
            {"method": "GET", "path": "/api/v1/media/audio/tasks/{taskId}"},
            {"method": "POST", "path": "/api/v1/media/audio/speech", "inputSchema": {"properties": {"voice": {}}}},
        ]
    )
    assert schema == {"properties": {"voice": {}}}
    _, schema = _clean_endpoints(
        [
            {"method": "POST", "path": "/api/v1/media/videos/tasks", "input_schema": {"properties": {"duration": {}}}},
        ]
    )
    assert schema == {"properties": {"duration": {}}}


def test_draft_model_uses_catalog_fallbacks_and_configuration():
    class App:
        class State:
            draft_model = None

        state = State()

    app = App()
    assert _draft_model(app, {"claude-haiku-5.5", "gpt-6-luna"}) == "gpt-6-luna"
    assert _draft_model(app, {"claude-haiku-5.5"}) == "claude-haiku-5.5"
    assert _draft_model(app, set()) is None
    app.state.draft_model = "configured-text"
    assert _draft_model(app, {"configured-text", "deepseek-v4.1-flash"}) == "configured-text"
