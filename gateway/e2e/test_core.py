"""Core routes: health, pairing, devices, jobs, events and the asset store."""

from __future__ import annotations

import hashlib
from datetime import datetime

import pytest

from .live import Gateway, allocate_port, await_ping, ffmpeg, probe, temporary_gateway, wait_event


def test_health_and_status(gw, pytestconfig):
    health = gw.get("/health", public=True)
    assert health["ok"] and health["tls"] == gw.url.startswith("https:")
    status = gw.get("/status")
    assert status["gateway"] == {k: health[k] for k in ("name", "version")}
    assert all(status["pipeline"][k] for k in ("ffmpeg", "ffprobe", "chromium", "mediaVersion"))
    assert status["openDesign"]["renderer"] in {"desktop", "headless", "none"}
    assert 0 <= status["budget"]["usedToday"] <= status["budget"]["paidPerDay"]
    if pytestconfig.getoption("--paid"):
        assert status["amr"]["configured"]


def test_pairing_single_use_expired_and_rate_limited(tmp_path):
    # Its own listener, so the throttle never locks the maintainer out.
    with temporary_gateway(tmp_path, allocate_port()) as client:
        consumed = client.pair()
        expired = client.pair_code(ttl_seconds=0)
        wrong = f"{(int(expired) + 1) % 100000000:08d}"
        for code in (consumed, expired, wrong, wrong, wrong):
            client.error("POST", "/pair", 401, "unauthorized", public=True,
                         json={"code": code, "deviceName": "Invalid"})
        detail = client.error("POST", "/pair", 429, "rate_limited", public=True,
                              json={"code": wrong, "deviceName": "Throttled"})
        assert detail["retryAfterSec"] >= 0


def test_pairing_pin_is_echoed_unchanged(gw):
    fingerprint = hashlib.sha256(b"library certificate").hexdigest()
    code = gw.pair_code()
    paired = gw.post("/pair", {"code": code, "deviceName": "pinned", "pinSha256": fingerprint})
    assert paired["pinSha256"] == fingerprint and paired["deviceId"]
    plain = gw.post("/pair", {"code": gw.pair_code(), "deviceName": "plain"})
    assert "pinSha256" not in plain


def test_devices_list_and_revoke(gw):
    other = Gateway(gw.url, gw.data_dir, gw.record)
    try:
        other.pair()
        devices = gw.get("/devices?limit=200")["items"]
        by_id = {device["id"]: device for device in devices}
        assert [i for i, d in by_id.items() if d["current"]] == [gw.device]
        assert by_id[other.device]["lastSeenAt"] and by_id[other.device]["name"] == "Live contract tests"
        assert gw.request("DELETE", f"/devices/{other.device}").json()["revoked"]
        other.error("GET", "/status", 401, "unauthorized")
        gw.error("DELETE", "/devices/absent", 404, "not_found")
    finally:
        other.http.close()


def test_jobs_list_detail_cancel_and_pagination(gw, movie):
    asset = gw.upload("jobs.mp4", movie, "video/mp4")
    first = gw.request("POST", "/media/probe", 202, json={"assetId": asset["id"]}).json()
    for field in ("id", "kind", "status", "createdAt", "updatedAt", "assetIds", "providerTaskId"):
        assert field in first, first
    datetime.fromisoformat(first["createdAt"])
    assert first["input"] == {"assetId": asset["id"]}
    gw.wait(first["id"])

    for _ in range(2):
        gw.wait(gw.request("POST", "/media/probe", 202, json={"assetId": asset["id"]}).json()["id"])
    page = gw.get("/jobs?kind=media.probe&status=succeeded&limit=2")
    assert len(page["items"]) == 2 and isinstance(page["nextCursor"], str)
    rest = gw.get("/jobs?kind=media.probe&status=succeeded&limit=2&cursor=" + page["nextCursor"])
    assert rest["items"] and {i["id"] for i in page["items"]}.isdisjoint({i["id"] for i in rest["items"]})
    assert all(i["kind"] == "media.probe" and i["status"] == "succeeded" for i in rest["items"])
    gw.error("GET", "/jobs?limit=0", 400, "invalid_request")
    gw.error("GET", "/jobs?cursor=not-a-cursor", 400, "invalid_request")
    gw.error("GET", "/jobs/absent", 404, "not_found")


def test_events_ping_asset_job_and_resume(gw, movie):
    with gw.events() as events:
        first_ping = await_ping(events)
        second_ping = await_ping(events)
        assert 12 <= second_ping - first_ping < 25
        asset = gw.upload("events.mp4", movie, "video/mp4")
        published = wait_event(events, "asset")
        assert published["id"] == asset["id"]
        job = gw.request("POST", "/media/render", 202,
                         json={"assetId": asset["id"], "platform": "youtube"}).json()
        canceled = gw.post(f"/jobs/{job['id']}/cancel", {})
        assert canceled["status"] == "canceled", canceled
        settled = wait_event(events, "job", match=lambda payload: payload["id"] == job["id"])
        assert settled["status"] in {"queued", "running", "canceled"}

    # The stream has no durable cursor by contract: reconnect, refetch what was
    # missed offline, and prove the new subscription still receives live work.
    missed = gw.job("/media/probe", {"assetId": asset["id"]})
    with gw.events() as events:
        await_ping(events)
        page = gw.get("/jobs?kind=media.probe&status=succeeded&limit=1")
        assert page["items"][0]["id"] == missed["id"]
        assert gw.get(f"/jobs/{job['id']}")["status"] == "canceled"
        assert asset in gw.get("/assets?kind=video")["items"]
        latest = gw.request("POST", "/media/probe", 202, json={"assetId": asset["id"]}).json()
        assert wait_event(events, "job", lambda p: p["id"] == latest["id"])["id"] == latest["id"]
        gw.wait(latest["id"])


@pytest.mark.parametrize("kind", ["image", "video", "audio"])
def test_library_upload_filters_range_thumbnail_delete(gw, png, movie, kind):
    if kind == "audio":
        data = ffmpeg("-f", "lavfi", "-i", "sine=duration=0.5", "-f", "mp3")
        name, mime = "tone.mp3", "audio/mpeg"
    elif kind == "image":
        data, name, mime = png, "pattern.png", "image/png"
    else:
        data, name, mime = movie, "pattern.mp4", "video/mp4"
    asset = gw.upload("../../" + name, data, mime, data={"name": "..\\../" + name})
    assert (asset["kind"], asset["name"], asset["synthetic"]) == (kind, name, False)
    assert asset["provenance"] is None and asset["jobId"] is None
    path = "/assets/" + asset["id"]
    assert gw.get(path) == asset
    filtered = gw.get(f"/assets?kind={kind}&origin=upload&synthetic=false")["items"]
    assert asset in filtered
    assert all(a["kind"] == kind and a["origin"] == "upload" and not a["synthetic"] for a in filtered)
    part = gw.request("GET", path + "/content", 206, headers={"Range": "bytes=3-23"})
    assert part.content == data[3:24] and part.headers["content-type"] == mime
    assert part.headers["content-range"] == f"bytes 3-23/{len(data)}"
    if kind == "audio":
        gw.error("GET", path + "/thumbnail", 404, "not_found")
    else:
        thumb = gw.request("GET", path + "/thumbnail")
        assert thumb.headers["content-type"] == "image/jpeg"
        stream = probe(thumb.content)["streams"][0]
        assert stream["codec_name"] == "mjpeg" and 0 < max(stream["width"], stream["height"]) <= 512
    gw.request("DELETE", path, 204)
    gw.error("GET", path, 404, "not_found")
    gw.error("GET", path + "/content", 404, "not_found")


def test_asset_pagination(gw, png):
    for index in range(3):
        gw.upload(f"page-{index}.png", png, "image/png")
    page = gw.get("/assets?origin=upload&limit=1")
    assert len(page["items"]) == 1 and isinstance(page["nextCursor"], str)
    rest = gw.get("/assets?origin=upload&limit=2&cursor=" + page["nextCursor"])
    assert page["items"][0]["id"] not in {item["id"] for item in rest["items"]}
    gw.error("GET", "/assets?limit=0", 400, "invalid_request")
