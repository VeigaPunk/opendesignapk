"""Focused regression tests for the misc gateway optimizations."""

from __future__ import annotations

import asyncio
import json
import os
import shutil
import threading
from pathlib import Path

import httpx
import pytest
from trndsttr_media.platforms import list_platforms as raw_list_platforms
from trndsttr_media.platforms import platforms_dir

from opdgw import amr, pipeline, platform_cache
from opdgw.errors import GatewayError, require_str
from opdgw.jobs import Jobs


def _copy_platforms(tmp_path: Path, name: str = "platforms") -> Path:
    target = tmp_path / name
    shutil.copytree(platforms_dir(), target)
    return target


def _first_platform() -> str:
    available = raw_list_platforms()
    assert available
    return "youtube" if "youtube" in available else available[0]


def _set_marker(path: Path, marker: str) -> None:
    data = json.loads(path.read_text(encoding="utf-8"))
    data["cacheMarker"] = marker
    path.write_text(json.dumps(data), encoding="utf-8")


def test_platform_cache_hit_and_mtime_invalidation(tmp_path, monkeypatch):
    directory = _copy_platforms(tmp_path)
    platform_id = _first_platform()
    profile_path = directory / f"{platform_id}.json"
    _set_marker(profile_path, "marker-a")
    monkeypatch.setenv("TRNDSTTR_MEDIA_PLATFORMS", str(directory))

    first = platform_cache.cached_load_platform(platform_id)
    assert first["cacheMarker"] == "marker-a"
    assert platform_cache.cached_load_platform(platform_id) is first
    assert amr._load_platform_checked(platform_id) is first
    assert pipeline._load_platform(platform_id) is first
    cached_mtime = profile_path.stat().st_mtime_ns

    original_len = len(profile_path.read_text(encoding="utf-8"))
    _set_marker(profile_path, "marker-b")
    assert len(profile_path.read_text(encoding="utf-8")) == original_len
    stat = profile_path.stat()
    os.utime(profile_path, ns=(stat.st_atime_ns, stat.st_mtime_ns + 1_000_000_000))
    assert profile_path.stat().st_mtime_ns != cached_mtime

    reloaded = platform_cache.cached_load_platform(platform_id)
    assert reloaded is not first
    assert reloaded["cacheMarker"] == "marker-b"
    assert amr._load_platform_checked(platform_id) is reloaded
    assert pipeline._load_platform(platform_id) is reloaded


def test_platform_cache_list_invalidates_when_profile_added(tmp_path, monkeypatch):
    directory = _copy_platforms(tmp_path)
    platform_id = _first_platform()
    monkeypatch.setenv("TRNDSTTR_MEDIA_PLATFORMS", str(directory))

    initial = platform_cache.cached_list_platforms()
    assert platform_id in initial
    assert platform_cache.cached_list_platforms() == initial

    new_id = "added-platform"
    data = json.loads((directory / f"{platform_id}.json").read_text(encoding="utf-8"))
    data["id"] = new_id
    (directory / f"{new_id}.json").write_text(json.dumps(data), encoding="utf-8")
    dir_stat = directory.stat()
    os.utime(directory, ns=(dir_stat.st_atime_ns, dir_stat.st_mtime_ns + 1_000_000_000))

    updated = platform_cache.cached_list_platforms()
    assert new_id in updated
    assert updated == sorted(set(initial) | {new_id})
    assert pipeline._load_platform(new_id)["id"] == new_id


def test_platform_cache_keeps_directories_separate(tmp_path, monkeypatch):
    platform_id = _first_platform()
    dir_a = _copy_platforms(tmp_path, "a")
    dir_b = _copy_platforms(tmp_path, "b")
    _set_marker(dir_a / f"{platform_id}.json", "alpha")
    _set_marker(dir_b / f"{platform_id}.json", "bravo")

    monkeypatch.setenv("TRNDSTTR_MEDIA_PLATFORMS", str(dir_a))
    first = amr._load_platform_checked(platform_id)
    assert first["cacheMarker"] == "alpha"

    monkeypatch.setenv("TRNDSTTR_MEDIA_PLATFORMS", str(dir_b))
    second = amr._load_platform_checked(platform_id)
    assert second["cacheMarker"] == "bravo"
    assert second is not first

    monkeypatch.setenv("TRNDSTTR_MEDIA_PLATFORMS", str(dir_a))
    assert amr._load_platform_checked(platform_id) is first


def test_amr_platform_errors_distinguish_unknown_and_invalid(tmp_path, monkeypatch):
    directory = _copy_platforms(tmp_path)
    monkeypatch.setenv("TRNDSTTR_MEDIA_PLATFORMS", str(directory))

    for bad_id in ("no-such-platform", "bad\x00id"):
        with pytest.raises(GatewayError) as unknown:
            amr._load_platform_checked(bad_id)
        assert unknown.value.code == "invalid_request"
        assert unknown.value.message == "unknown platform"
        assert unknown.value.detail == {"platform": bad_id}
        assert unknown.value.status == 400

    broken = directory / "broken.json"
    broken.write_text("{not json", encoding="utf-8")
    with pytest.raises(GatewayError) as invalid:
        amr._load_platform_checked("broken")
    assert invalid.value.code == "internal"
    assert invalid.value.message == "platform profile is invalid"
    assert invalid.value.status == 500

    with pytest.raises(GatewayError) as pipeline_invalid:
        pipeline._load_platform("broken")
    assert pipeline_invalid.value.code == "invalid_request"
    assert pipeline_invalid.value.status == 400


def test_jobs_stream_pings_after_idle_timeout(tmp_path, monkeypatch):
    monkeypatch.setattr("opdgw.jobs.PING_SECONDS", 0.05)
    store = Jobs(tmp_path, paid_per_day=0)

    async def scenario():
        queue = store.open_stream()
        stream = store.stream(queue)
        try:
            assert (await anext(stream)).startswith("retry:")
            assert await anext(stream) == "event: ping\ndata: {}\n\n"
            assert await asyncio.wait_for(anext(stream), timeout=2) == "event: ping\ndata: {}\n\n"
            store.emit("asset", {"id": "asset-1"})
            event = await asyncio.wait_for(anext(stream), timeout=2)
            assert event == 'event: asset\ndata: {"id":"asset-1"}\n\n'
        finally:
            await stream.aclose()

    try:
        asyncio.run(scenario())
    finally:
        store.close()


class _CountingStr(str):
    strips = 0

    def strip(self, *args, **kwargs):
        type(self).strips += 1
        return super().strip(*args, **kwargs)


def test_require_str_strips_once_and_validates():
    _CountingStr.strips = 0
    assert require_str({"field": _CountingStr("  padded  ")}, "field") == "padded"
    assert _CountingStr.strips == 1

    with pytest.raises(GatewayError) as exc:
        require_str({"field": "   "}, "field")
    assert exc.value.code == "invalid_request"
    assert exc.value.detail == {"field": "field"}

    with pytest.raises(GatewayError) as exc:
        require_str({"field": 123}, "field")
    assert exc.value.code == "invalid_request"
    assert exc.value.detail == {"field": "field"}

    with pytest.raises(GatewayError) as exc:
        require_str({}, "field")
    assert exc.value.code == "invalid_request"


def test_optional_str_strips_once(monkeypatch):
    monkeypatch.delenv("AMR_API_KEY", raising=False)
    _CountingStr.strips = 0
    assert amr._optional_str(_CountingStr("  value  "), "field") == "value"
    assert _CountingStr.strips == 1
    assert amr._optional_str(None, "field") is None
    with pytest.raises(GatewayError) as exc:
        amr._optional_str("   ", "field")
    assert exc.value.code == "invalid_request"
    with pytest.raises(GatewayError):
        amr._optional_str(5, "field")


def test_amr_shared_client_is_reused_per_event_loop():
    clients: list[httpx.AsyncClient] = []
    errors: list[BaseException] = []
    barrier = threading.Barrier(2)

    async def scenario():
        try:
            first = amr._async_client()
            assert amr._async_client() is first
            clients.append(first)
            await asyncio.to_thread(barrier.wait, 5)
            assert len(clients) == 2
            assert clients[0] is not clients[1]
        except BaseException as exc:  # noqa: BLE001 - surfaced by the assertion below
            errors.append(exc)
        finally:
            await amr.aclose_clients()

    def run():
        asyncio.run(scenario())

    threads = [threading.Thread(target=run) for _ in range(2)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=10)
    assert not any(thread.is_alive() for thread in threads)
    assert errors == []
    assert len(clients) == 2
    assert clients[0] is not clients[1]
