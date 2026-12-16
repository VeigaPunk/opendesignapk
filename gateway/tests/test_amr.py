"""Unit tests for AMR validation and draft trimming; no network is used."""

from __future__ import annotations

import json

import pytest

from opdgw.amr import (
    AMRError,
    _duration_seconds,
    _gateway_error,
    _image_suffix,
    _merge_catalog,
    _normalize_fields,
    _platform_limits,
    _resolve_references,
    _validate_generation_params,
)
from opdgw.errors import GatewayError


def _native(**overrides):
    entry = {
        "model": "test-image",
        "kind": "image",
        "enabled": True,
        "endpoints": [{"method": "POST", "path": "/api/v1/media/images/generations"}],
        "inputSchema": {
            "type": "object",
            "properties": {
                "model": {"type": "string"},
                "prompt": {"type": "string"},
                "n": {"type": "integer", "minimum": 1, "maximum": 10},
                "output": {"type": "object"},
                "output_format": {"type": "string", "enum": ["png", "jpeg"]},
                "background": {"type": "string", "enum": ["auto", "transparent"]},
                "seed": {"type": "integer"},
            },
        },
        "capabilities": {
            "profiles": {
                "generations": {"profiles": [{"aspect_ratio": "1:1", "resolution": "1K"}]},
            },
            "parameters": {
                "output_format": {"values": ["png", "jpeg"]},
                "background": {"disallowed_formats_when": {"transparent": ["jpeg"]}},
            },
        },
        "limits": {},
    }
    entry.update(overrides)
    return entry


def test_params_reject_controlled_and_multi_image():
    with pytest.raises(GatewayError) as exc:
        _validate_generation_params({"model": "x"}, _native(), kind="image", has_refs=False, platform=None)
    assert exc.value.code == "invalid_request"
    with pytest.raises(GatewayError):
        _validate_generation_params({"n": 2}, _native(), kind="image", has_refs=False, platform=None)
    assert _validate_generation_params(
        {"n": 1}, _native(), kind="image", has_refs=False, platform=None
    ) == {"n": 1}


def test_params_validate_output_profile_and_background():
    with pytest.raises(GatewayError):
        _validate_generation_params(
            {"output": {"aspect_ratio": "16:9", "resolution": "1K"}},
            _native(), kind="image", has_refs=False, platform=None,
        )
    assert _validate_generation_params(
        {"output": {"aspect_ratio": "1:1", "resolution": "1K"}},
        _native(), kind="image", has_refs=False, platform=None,
    )["output"] == {"aspect_ratio": "1:1", "resolution": "1K"}
    with pytest.raises(GatewayError):
        _validate_generation_params(
            {"output_format": "jpeg", "background": "transparent"},
            _native(), kind="image", has_refs=False, platform=None,
        )


def test_params_reject_unsupported_output_format():
    with pytest.raises(GatewayError) as exc:
        _validate_generation_params(
            {"output_format": "webp"}, _native(), kind="image", has_refs=False, platform=None
        )
    assert exc.value.code == "invalid_request"


def test_generation_without_references_is_allowed_when_edits_are_false():
    native = _native(capabilities={"edits": False, "max_input_images": 14})
    assert _resolve_references(None, [], native, "image") == []
    with pytest.raises(GatewayError) as exc:
        _resolve_references(None, ["asset-1"], native, "image")
    assert exc.value.code == "invalid_request"


def test_image_suffix_follows_platform_formats():
    target = {"formats": ["jpg"]}
    assert _image_suffix(target, {}) == ".jpg"
    with pytest.raises(GatewayError):
        _image_suffix(target, {"output_format": "png"})
    assert _image_suffix(None, {"output_format": "jpeg"}) == ".jpg"


def test_duration_must_be_published():
    native = {"capabilities": {"durations": {"values": [4, 5]}}}
    assert _duration_seconds(4, native) == 4
    with pytest.raises(GatewayError):
        _duration_seconds(3, native)
    with pytest.raises(GatewayError):
        _duration_seconds(4.5, native)


def test_catalog_merge_keeps_both_sources():
    openai = [
        {"id": "test-image", "enabled": True, "inputModalities": ["text"], "outputModalities": ["image"]},
        {"id": "test-text", "enabled": True, "inputModalities": ["text"], "outputModalities": ["text"]},
    ]
    native = {"test-image": _native()}
    roles = {"test-image": {"roles": ["cover"], "notes": "note"}}
    items = _merge_catalog(openai, native, roles)
    assert [item["id"] for item in items] == ["test-image", "test-text"]
    image, text = items
    assert image["roles"] == ["cover"]
    assert image["notes"] == "note"
    assert image["native"]["inputSchema"]["properties"]["n"]["maximum"] == 10
    assert text["native"] is None


def test_draft_fields_are_trimmed_and_flagged():
    limits = {"title": 10, "description": None, "tags": 12}
    fields, flags = _normalize_fields(
        {
            "title": "a" * 20,
            "description": "short",
            "tags": ["one", "two", "three", "four"],
        },
        ("title", "description", "tags"),
        limits,
    )
    assert len(fields["title"]) == 10
    assert fields["tags"] == ["one", "two", "three"]
    assert {flag["field"] for flag in flags} == {"title", "tags"}
    assert all(flag["limit"] for flag in flags)


def test_platform_limits_are_read_from_profile():
    profile = {"metadata": {"title_max_chars": 100, "description_max_chars": None, "tags_max_chars": 500}}
    assert _platform_limits(profile) == {"title": 100, "description": None, "tags": 500}
    assert _platform_limits(None) == {"title": None, "description": None, "tags": None}


def test_gateway_error_redacts_the_key_inside_detail(monkeypatch):
    monkeypatch.setenv("AMR_API_KEY", "amr-key-under-test")
    exc = AMRError("api_error", "provider refused")
    exc.detail = {"providerRaw": {"echo": ["Authorization: amr-key-under-test"]}, "requiredCredits": 2}
    error = _gateway_error(exc)
    assert "amr-key-under-test" not in json.dumps(error.body)
    assert error.body["detail"] == {"providerRaw": {"echo": ["Authorization: [redacted]"]}, "requiredCredits": 2}
