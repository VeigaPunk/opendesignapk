"""Live contract tests for compose, platform discovery and the media pipeline.

Covers CONTRACT.md's compose/platform/media sections: the template catalogue and
cover composition, the platform catalogue with amendment-14 transports, the full
probe -> plan -> render -> verify -> loudness -> metadata -> upload chain for every
upload platform, the still-image refusal, a profile-limit render failure, a real
verify limit violation, and the synthetic-media disclosure gate.
"""

from __future__ import annotations

import json

import pytest
from trndsttr_media.platforms import load_platform

from opdgw.assets import Assets

from .live import ffmpeg, temporary_gateway

#: CONTRACT.md's five upload platforms (Spotify ships in the ytchan profile directory
#: but is not one of the app's video surfaces; the live deviation is recorded below).
FIVE = ("youtube", "vimeo", "tiktok", "x", "pornhub")

DISCLOSURE_FIELDS = {
    "youtube": "status.containsSyntheticMedia",
    "vimeo": "Includes AI-generated content that appears real",
    "tiktok": "post_info.is_aigc",
    "x": "made_with_ai",
    "pornhub": "AI-generated content self-declaration (upload form)",
}

CLIP = {"start": 0.25, "duration": 1.0}


@pytest.fixture(scope="session")
def platforms(gw) -> dict[str, dict]:
    return {entry["id"]: entry for entry in gw.get("/platforms")}


@pytest.fixture(scope="module")
def synthetic_asset(gw, png, tmp_path_factory) -> dict:
    """Seed one synthetic image through the gateway's own asset store.

    The live gateway's AMR media quota is empty, so a real paid image generation (the
    shape an AMR import normally produces) is not available here.  This fixture writes
    the exact DTO an AMR import leaves behind: origin ``amr`` and a generation manifest
    whose ``synthetic`` flag is true.  The disclosure gate itself is exercised over real
    HTTP, not through a mock.
    """
    directory = tmp_path_factory.mktemp("synthetic-seed")
    source = directory / "e2e-synthetic.png"
    source.write_bytes(png)
    store = Assets(gw.data_dir, lambda *_: None)
    try:
        asset = store.add(
            source,
            name="e2e-synthetic.png",
            origin="amr",
            provenance={
                "schema_version": 1,
                "kind": "image",
                "role": "cover",
                "provider": "amr",
                "model": "e2e-seed",
                "request": {
                    "prompt": None,
                    "negative_prompt": None,
                    "width": 640,
                    "height": 360,
                    "duration_seconds": None,
                    "seed": None,
                    "references": [],
                },
                "output": {"name": "e2e-synthetic.png"},
                "synthetic": True,
                "evidence": "empirically_tested",
            },
            mime="image/png",
        )
    finally:
        store.close()
    yield asset
    gw.request("DELETE", f"/assets/{asset['id']}", 204)


def test_compose_templates_cover_and_unknown_template(gw, png):
    templates = gw.get("/compose/templates")
    assert isinstance(templates, list) and templates
    for entry in templates:
        assert set(entry) == {"id", "name", "description"}
        assert entry["id"] and entry["name"] and entry["description"]
    ids = [entry["id"] for entry in templates]
    assert len(ids) == len(set(ids))
    template = "title-band" if "title-band" in ids else ids[0]

    background = gw.upload("cover-background.png", png, "image/png")
    job = gw.job("/compose/cover", {
        "backgroundAssetId": background["id"],
        "title": "OPD Studio live cover",
        "subtitle": "compose contract",
        "template": template,
        "platform": "youtube",
    })
    assert job["kind"] == "compose.cover"
    asset = job["result"]["asset"]
    assert job["assetIds"] == [asset["id"]]
    assert asset == gw.get("/assets/" + asset["id"])
    assert (asset["kind"], asset["mime"], asset["origin"]) == ("image", "image/jpeg", "compose")
    assert asset["synthetic"] is False and asset["jobId"] == job["id"]
    assert (asset["width"], asset["height"]) == (3840, 2160)
    assert asset["provenance"]["provider"] == "local-compose"
    references = {ref["role"]: ref for ref in asset["provenance"]["request"]["references"]}
    background_ref = references["background"]
    assert background_ref["assetId"] == background["id"]
    assert background_ref["sha256"] == background["sha256"]
    assert background_ref["synthetic"] is False
    assert "template" in references

    response = gw.call("POST", "/compose/cover", json={
        "backgroundAssetId": background["id"],
        "title": "Broken template",
        "platform": "youtube",
        "template": "no-such-template",
    })
    assert response.status_code == 400
    error = response.json()["error"]
    assert error["code"] == "invalid_request"
    assert "template must be one of" in error["message"]


def test_platforms_match_the_contract(platforms):
    missing = set(FIVE) - set(platforms)
    assert not missing, f"CONTRACT platforms missing: {sorted(missing)}"
    # Recorded deviation (2026-12-12): the ytchan profile directory also ships spotify.json,
    # so the live gateway lists Spotify beyond CONTRACT's five upload platforms.  It is not a
    # failure here; it is reported to Release for a CONTRACT amendment.
    if "spotify" in platforms:
        assert platforms["spotify"]["profile"]["id"] == "spotify"

    for platform_id in FIVE:
        entry = platforms[platform_id]
        assert entry["id"] == platform_id
        assert isinstance(entry["name"], str) and entry["name"].strip()
        assert entry["profile"]["id"] == platform_id
        assert set(entry["disclosure"]) == {"field", "operatorStep"}
        assert entry["disclosure"]["field"] == DISCLOSURE_FIELDS[platform_id]
        assert isinstance(entry["disclosure"]["operatorStep"], str)
        assert entry["disclosure"]["operatorStep"].strip()
        transports = {item["id"]: item for item in entry["transports"]}
        assert set(transports) == {"api", "webbridge", "agent-browser"}
        for transport in transports.values():
            assert isinstance(transport["available"], bool)
            if transport["available"] and transport["id"] != "api":
                assert transport["entryUrl"].startswith("https://")
            if not transport["available"]:
                assert transport["note"]
        assert transports["api"]["available"] is (platform_id == "vimeo")


@pytest.mark.parametrize("platform_id", FIVE)
def test_media_pipeline_chain(gw, platforms, movie, platform_id):
    profile = platforms[platform_id]["profile"]
    frame = profile["default_frame"]
    target = profile["profiles"][frame]
    source = gw.upload(f"{platform_id}-source.mp4", movie, "video/mp4")
    assert source["kind"] == "video" and source["synthetic"] is False

    probe_job = gw.job("/media/probe", {"assetId": source["id"]})
    assert probe_job["kind"] == "media.probe"
    assert probe_job["input"] == {"assetId": source["id"]}
    probed = probe_job["result"]
    assert probed["format"]["duration"] == pytest.approx(2.0, abs=0.2)
    assert probed["streams"]

    body = {
        "assetId": source["id"],
        "platform": platform_id,
        "frame": frame,
        "fit": "contain",
        "clip": dict(CLIP),
    }
    plan_job = gw.job("/media/plan", body)
    assert plan_job["kind"] == "media.plan"
    assert plan_job["assetIds"] == []
    plan = plan_job["result"]
    assert plan["kind"] == "media-plan" and plan["platform"] == platform_id
    assert plan["decisions"]["frame"] == frame
    assert plan["decisions"]["target"] == target
    assert plan["decisions"]["clip"] == CLIP
    assert plan["action"] == "transcode"
    assert plan["expected"]["duration"] == pytest.approx(CLIP["duration"], abs=0.2)

    render_job = gw.job("/media/render", body)
    assert render_job["kind"] == "media.render"
    assert render_job["input"]["clip"] == CLIP and render_job["input"]["frame"] == frame
    rendered = render_job["result"]["asset"]
    assert render_job["result"]["posterAsset"] is None
    assert render_job["assetIds"] == [rendered["id"]]
    assert rendered["origin"] == "render" and rendered["kind"] == "video"
    assert rendered["mime"] == "video/mp4" and rendered["synthetic"] is False
    assert rendered["jobId"] == render_job["id"]
    assert (rendered["width"], rendered["height"]) == (target["width"], target["height"])
    assert rendered["durationSec"] == pytest.approx(CLIP["duration"], abs=0.2)
    assert rendered["provenance"]["generatedFrom"] == [source["id"]]
    assert rendered["provenance"]["gateway_source"]["assetId"] == source["id"]
    assert rendered["provenance"]["gateway_source"]["synthetic"] is False
    assert render_job["result"]["manifest"] == rendered["provenance"]

    verify_job = gw.job("/media/verify", {"assetId": rendered["id"], "platform": platform_id})
    assert verify_job["result"]["kind"] == "media-verify"
    assert verify_job["result"]["platform"] == platform_id
    assert verify_job["result"]["ok"] is True
    assert verify_job["result"]["checks"]
    assert all(check["ok"] for check in verify_job["result"]["checks"])

    loudness_job = gw.job("/media/loudness", {"assetId": rendered["id"]})
    assert loudness_job["kind"] == "media.loudness"
    assert loudness_job["result"]["kind"] == "media-loudness"
    assert loudness_job["result"]["filter"] == "ebur128=peak=true"
    assert isinstance(loudness_job["result"]["integrated_lufs"], float)
    assert isinstance(loudness_job["result"]["true_peak_dbfs"], float)

    title = f"Pipeline {platform_id}"
    tags = ["e2e", platform_id]
    metadata_job = gw.job("/media/metadata", {
        "assetId": rendered["id"],
        "platform": platform_id,
        "title": title,
        "description": "Live contract test.",
        "tags": tags,
    })
    assert metadata_job["kind"] == "media.metadata"
    document = metadata_job["result"]["asset"]
    assert document["kind"] == "document" and document["origin"] == "metadata"
    assert document["mime"] == "application/json"
    assert metadata_job["assetIds"] == [document["id"]]
    assert metadata_job["result"]["trimmed"] == []
    assert metadata_job["result"]["metadata"]["title"] == title
    assert metadata_job["result"]["metadata"]["tags"] == tags

    upload = {
        "surface": "api" if platform_id == "vimeo" else "webbridge",
        "action": "upload",
        "platform": platform_id,
        "assetId": rendered["id"],
        "metadataAssetId": document["id"],
        "execute": False,
        "ackDisclosure": True,
        "title": title,
        "description": "Live contract test.",
    }
    if platform_id == "pornhub":
        # Expected refusal from the vendored library/transport table: the Pornhub profile has
        # no public upload API and no verified browser upload URL, so even a dry run cannot be
        # planned through this gateway on this host.  Assert the documented refusal codes.
        base = {key: value for key, value in upload.items() if key != "surface"}
        api = gw.request("POST", "/media/upload", 202, json={**base, "surface": "api"})
        failed = gw.wait(api.json()["id"], expected="failed")
        assert failed["error"]["code"] == "not_configured"
        assert "not implemented" in failed["error"]["message"]
        assert failed["error"]["detail"]["upload"]["platform"] == "pornhub"
        assert failed["assetIds"] == [] and failed["result"] is None

        browser = gw.request("POST", "/media/upload", 202, json={**base, "surface": "webbridge"})
        failed = gw.wait(browser.json()["id"], expected="failed")
        assert failed["error"]["code"] == "confirmation_required"
        assert "no verified upload URL" in failed["error"]["message"]
        return

    uploaded = gw.job("/media/upload", upload)
    assert uploaded["kind"] == "media.upload"
    assert uploaded["input"]["execute"] is False
    result = uploaded["result"]
    assert result["success"] is True and result["code"] == "dry_run"
    assert result["platform"] == platform_id
    assert result["assetId"] == rendered["id"]
    # Observed quirk (reported, not pinned): a non-synthetic dry run reports the storage file
    # name "content", while the synthetic path rewrites it to the asset's display name.
    assert result["file"]["bytes"] == rendered["bytes"]
    if platform_id == "vimeo":
        assert result["token_env"] == "VIMEO_ACCESS_TOKEN"
        assert isinstance(result["requests"], list) and result["requests"]
    else:
        assert result["entry_url"].startswith("https://")
        assert result["steps"] and result["handoff_required"]


def test_render_fails_when_the_output_exceeds_the_profile_limit(tmp_path, aux_port, movie):
    profile = load_platform("youtube")
    profile["max_bytes"] = 1
    profiles = tmp_path / "profiles"
    profiles.mkdir()
    (profiles / "youtube.json").write_text(json.dumps(profile), encoding="utf-8")

    with temporary_gateway(
        tmp_path / "gateway",
        aux_port,
        extra_env={"TRNDSTTR_MEDIA_PLATFORMS": str(profiles)},
    ) as client:
        client.pair()
        source = client.upload("limit.mp4", movie, "video/mp4")
        created = client.request("POST", "/media/render", 202, json={
            "assetId": source["id"],
            "platform": "youtube",
            "frame": "landscape",
            "clip": dict(CLIP),
        }).json()
        failed = client.wait(created["id"], expected="failed")

    assert failed["error"]["code"] == "invalid_request"
    assert "did not pass platform verification" in failed["error"]["message"]
    checks = failed["error"]["detail"]["checks"]
    max_bytes = [check for check in checks if check["name"] == "max_bytes"]
    assert max_bytes and max_bytes[0]["ok"] is False
    assert failed["assetIds"] == [] and failed["result"] is None


def test_verify_reports_a_real_duration_violation(gw):
    long = ffmpeg(
        "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=1:duration=601",
        "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
        "-movflags", "frag_keyframe+empty_moov", "-f", "mp4",
    )
    asset = gw.upload("long.mp4", long, "video/mp4")
    assert asset["durationSec"] > 600

    job = gw.job("/media/verify", {"assetId": asset["id"], "platform": "tiktok"})
    result = job["result"]
    assert result["ok"] is False
    failed = [check for check in result["checks"] if not check["ok"]]
    assert [check["name"] for check in failed] == ["max_duration"]
    assert "600" in failed[0]["detail"]


def test_plan_and_render_refuse_a_still_image(gw, png):
    asset = gw.upload("still.png", png, "image/png")
    assert asset["kind"] == "image"

    for path in ("/media/plan", "/media/render"):
        response = gw.call("POST", path, json={"assetId": asset["id"], "platform": "youtube"})
        assert response.status_code == 400
        error = response.json()["error"]
        assert error["code"] == "invalid_request"
        assert error["detail"]["assetKind"] == "image"
        assert "not a video source" in error["message"]


def test_synthetic_upload_needs_the_disclosure_acknowledgement(gw, synthetic_asset):
    assert synthetic_asset["synthetic"] is True
    assert synthetic_asset["origin"] == "amr"
    body = {
        "surface": "webbridge",
        "action": "upload",
        "platform": "youtube",
        "assetId": synthetic_asset["id"],
        "execute": False,
    }
    detail = gw.error("POST", "/media/upload", 409, "disclosure_unacknowledged", json=body)
    assert detail["source"] == "asset"
    assert detail["assetId"] == synthetic_asset["id"]
    assert detail["platform"] == "youtube"
    disclosure = detail["disclosure"]
    assert disclosure["field"] == "status.containsSyntheticMedia"
    assert disclosure["surface"] == "api"
    assert isinstance(disclosure["operatorStep"], str) and disclosure["operatorStep"].strip()

    allowed = gw.job("/media/upload", {**body, "ackDisclosure": True})
    assert allowed["result"]["code"] == "dry_run"
    assert allowed["result"]["synthetic_media"]["declared"] is True
    assert allowed["result"]["synthetic_media"]["acknowledged"] is True
