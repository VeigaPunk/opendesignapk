"""Core routes: health, pairing, devices, jobs, events and the asset store."""

from __future__ import annotations

import hashlib
import json
from datetime import datetime

import pytest

from .live import Gateway, allocate_port, await_ping, probe, temporary_gateway, wait_event


def test_health_and_status(gw, pytestconfig):
    health = gw.get("/health", public=True)
    assert health["ok"] and health["tls"] == gw.url.startswith("https:")
    status = gw.get("/status")
    assert status["gateway"] == {key: health[key] for key in ("name", "version")}
    assert all(status["pipeline"][key] for key in ("ffmpeg", "ffprobe", "chromium", "mediaVersion"))
    assert status["openDesign"]["renderer"] in {"desktop", "headless", "none"}
    assert isinstance(status["openDesign"]["reachable"], bool)
    assert status["openDesign"]["daemonUrl"].startswith(("http://", "https://"))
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
            client.error(
                "POST", "/pair", 401, "unauthorized", public=True,
                json={"code": code, "deviceName": "Invalid"},
            )
        detail = client.error(
            "POST", "/pair", 429, "rate_limited", public=True,
            json={"code": wrong, "deviceName": "Throttled"},
        )
        assert detail["retryAfterSec"] >= 0


def test_pairing_pin_is_echoed_unchanged(gw):
    fingerprint = hashlib.sha256(b"library certificate").hexdigest()
    code = gw.pair_code()
    paired = gw.post("/pair", {"code": code, "deviceName": "pinned", "pinSha256": fingerprint})
    assert paired["pinSha256"] == fingerprint and paired["deviceId"]
    plain = gw.post("/pair", {"code": gw.pair_code(), "deviceName": "plain"})
    assert "pinSha256" not in plain
    gw.error(
        "POST", "/pair", 400, "invalid_request",
        json={"code": gw.pair_code(), "deviceName": "bad pin", "pinSha256": "not-hex"},
    )


def test_devices_list_and_revoke(gw):
    other = Gateway(gw.url, gw.data_dir, gw.record)
    try:
        other.pair()
        devices = gw.get("/devices?limit=200")["items"]
        by_id = {device["id"]: device for device in devices}
        assert [device_id for device_id, device in by_id.items() if device["current"]] == [gw.device]
        assert by_id[other.device]["lastSeenAt"] and by_id[other.device]["name"]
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
    assert rest["items"] and {item["id"] for item in page["items"]}.isdisjoint(
        {item["id"] for item in rest["items"]}
    )
    assert all(item["kind"] == "media.probe" and item["status"] == "succeeded" for item in rest["items"])
    gw.error("GET", "/jobs?limit=0", 400, "invalid_request")
    gw.error("GET", "/jobs?status=working", 400, "invalid_request")
    gw.error("GET", "/jobs?cursor=not-a-cursor", 400, "invalid_request")
    gw.error("GET", "/jobs/absent", 404, "not_found")
    gw.error("POST", "/jobs/absent/cancel", 404, "not_found")

    # Cancel reaches queued work: submit a burst and cancel every member before
    # the pool can run them all; at least one must settle as canceled.
    created = [
        gw.request("POST", "/media/probe", 202, json={"assetId": asset["id"]}).json()
        for _ in range(8)
    ]
    canceled = 0
    for job in created:
        dto = gw.post(f"/jobs/{job['id']}/cancel", {})
        assert dto["id"] == job["id"] and dto["status"] in {
            "queued", "running", "succeeded", "canceled", "failed",
        }
        if dto["status"] == "canceled":
            canceled += 1
            # A cancellation stops the gateway's waiting and says so: the
            # provider task itself is not cancelled. The note is the contract.
            note = dto["result"]
            assert isinstance(note, dict), dto
            assert note["providerCanceled"] is False, dto
            assert "not canceled" in note["cancelNote"], dto
            assert dto["progress"] is None
    assert canceled >= 1, "a burst of queued jobs must have at least one cancellation"
    for job in created:
        gw.settle(job["id"])
    # A finished job stays finished when cancel is repeated.
    finished = gw.get(f"/jobs/{first['id']}")
    assert gw.post(f"/jobs/{first['id']}/cancel", {})["status"] == finished["status"]


def test_events_ping_asset_job_and_resume(gw, movie, artifacts):
    transcript = []
    asset = gw.upload("events-start.mp4", movie, "video/mp4")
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
        assert canceled["id"] == job["id"]
        settled = wait_event(events, "job", match=lambda payload: payload["id"] == job["id"])
        assert settled["status"] in {"queued", "running", "succeeded", "canceled", "failed"}
        transcript.append(settled)
    # The stream carries no durable cursor by contract: reconnect with the
    # header a browser sends anyway, refetch what was missed offline, and prove
    # the new subscription still receives live work.
    missed = gw.job("/media/probe", {"assetId": asset["id"]})
    with gw.events(**{"Last-Event-ID": "12345"}) as events:
        await_ping(events)
        page = gw.get("/jobs?kind=media.probe&status=succeeded&limit=1")
        assert page["items"][0]["id"] == missed["id"]
        assert asset in gw.get("/assets?kind=video")["items"]
        latest = gw.request("POST", "/media/probe", 202, json={"assetId": asset["id"]}).json()
        assert wait_event(events, "job", lambda payload: payload["id"] == latest["id"])["id"] == latest["id"]
        gw.wait(latest["id"])
    (artifacts / "events.json").write_text(json_dumps(transcript), encoding="utf-8")


def json_dumps(value) -> str:
    return json.dumps(value, indent=2) + "\n"


@pytest.mark.parametrize("kind", ["image", "video", "audio"])
def test_asset_upload_filters_range_thumbnail_delete(gw, png, movie, audio_mp3, kind):
    if kind == "audio":
        data, name, mime = audio_mp3, "tone.mp3", "audio/mpeg"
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
    assert all(
        item["kind"] == kind and item["origin"] == "upload" and not item["synthetic"]
        for item in filtered
    )
    part = gw.request("GET", path + "/content", 206, headers={"Range": "bytes=3-23"})
    assert part.content == data[3:24] and part.headers["content-type"] == mime
    assert part.headers["content-range"] == f"bytes 3-23/{len(data)}"
    multi = gw.request("GET", path + "/content", 206,
                       headers={"Range": "bytes=3-23,30-40"})
    assert multi.headers["content-type"].startswith("multipart/byteranges")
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
    gw.error("GET", path + "/thumbnail", 404, "not_found")


def test_asset_ranges_are_bounded(gw, png):
    asset = gw.upload("ranges.png", png, "image/png")
    path = "/assets/" + asset["id"] + "/content"
    malformed = gw.request("GET", path, 400, headers={"Range": "bytes=abc"})
    assert malformed.json()["error"]["code"] == "invalid_request"
    unsatisfiable = gw.request("GET", path, 416, headers={"Range": "bytes=999999-"})
    assert unsatisfiable.json()["error"]["detail"]["size"] == len(png)
    full = gw.request("GET", path, 200, headers={"If-Range": '"not-the-etag"', "Range": "bytes=0-3"})
    assert full.content == png
    # Suffix ranges are part of the same single-range contract.
    suffix = gw.request("GET", path, 206, headers={"Range": "bytes=-4"})
    assert suffix.content == png[-4:]


def test_asset_pagination(gw, png):
    for index in range(3):
        gw.upload(f"page-{index}.png", png, "image/png")
    page = gw.get("/assets?origin=upload&limit=1")
    assert len(page["items"]) == 1 and isinstance(page["nextCursor"], str)
    rest = gw.get("/assets?origin=upload&limit=2&cursor=" + page["nextCursor"])
    assert page["items"][0]["id"] not in {item["id"] for item in rest["items"]}
    gw.error("GET", "/assets?limit=0", 400, "invalid_request")
    gw.error("GET", "/assets?kind=../../etc", 400, "invalid_request")
    gw.error("GET", "/assets?synthetic=maybe", 400, "invalid_request")
