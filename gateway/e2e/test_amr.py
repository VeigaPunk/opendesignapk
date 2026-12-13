"""AMR routes: catalog, paid gates and the real provider outcome of a submission.

Every paid submission is asserted truthfully: with credits the job succeeds and
its asset is inspected; with an empty wallet the job fails carrying the
provider's own code, message and credit requirement. Nothing is retried, and a
refusal never creates an asset.
"""

from __future__ import annotations

import hashlib
import sqlite3
from datetime import UTC, datetime

from .live import allocate_port, probe, temporary_gateway, wait_event

IMAGE_MODEL = "nano-banana-2-lite"  # $0.042/image, the cheapest published image model
VIDEO_MODEL = "magi-2"  # $0.048/s at 1080p; the catalogue publishes no 480p video model
SPEECH_MODEL = "byteplus-tts-2"  # $0.03/1K characters
MUSIC_MODEL = "elevenlabs-music-v2"  # $0.15/minute, minimum 10 s
SFX_MODEL = "elevenlabs-sound-v3"


def job_ids(gw) -> set[str]:
    return {job["id"] for job in gw.get("/jobs?limit=200")["items"]}


def seed_ledger(data_dir, used: int = 1) -> None:
    with sqlite3.connect(data_dir / "gateway.db") as db:
        db.execute("INSERT INTO paid_ledger(day, used) VALUES (?, ?)",
                   (datetime.now(UTC).date().isoformat(), used))


def test_models_cover_every_kind(gw, amr_catalogue):
    catalogue = {}
    for kind in ("image", "video", "audio", "text"):
        items = gw.get(f"/amr/models?kind={kind}")["items"]
        assert items, kind
        catalogue[kind] = {item["id"]: item for item in items}
        for item in items:
            assert item["kind"] == kind, item
            assert isinstance(item["enabled"], bool)
            assert isinstance(item["roles"], list) and all(isinstance(role, str) for role in item["roles"])
            assert isinstance(item["inputModalities"], list) and isinstance(item["outputModalities"], list)
            if kind == "text":
                assert item["native"] is None
            elif item["native"] is not None:
                assert {"endpoints", "inputSchema", "capabilities", "limits"} <= set(item["native"])
    assert IMAGE_MODEL in catalogue["image"] and VIDEO_MODEL in catalogue["video"]
    assert {SPEECH_MODEL, MUSIC_MODEL, SFX_MODEL} <= set(catalogue["audio"])
    assert "deepseek-v4.1-flash" in catalogue["text"]

    estimate = catalogue["image"][IMAGE_MODEL]["estimate"]
    assert estimate["kind"] in {"fixed", "range", "unknown"} and estimate["currency"] == "USD"
    if estimate["kind"] != "unknown":
        assert estimate["min"] > 0 and estimate["basis"]
    # The expanded native catalogue is cached, so both calls answer alike.
    assert gw.get("/amr/models?kind=image")["items"] == gw.get("/amr/models?kind=image")["items"]
    gw.error("GET", "/amr/models?kind=pictures", 400, "invalid_request")


def test_confirmation_required_never_submits(gw):
    before = job_ids(gw)
    detail = gw.error("POST", "/amr/images", 409, "confirmation_required",
                      json={"model": IMAGE_MODEL, "prompt": "A still lake", "platform": "youtube"})
    assert detail["model"] == IMAGE_MODEL and detail["kind"] == "image"
    estimate = detail["estimate"]
    assert estimate["kind"] in {"fixed", "range", "unknown"} and estimate["currency"] == "USD"

    for target, body in (
        ("/amr/videos", {"model": VIDEO_MODEL, "prompt": "A lake", "platform": "youtube",
                         "durationSec": 4, "params": {"resolution": "1080p"}}),
        ("/amr/audio", {"model": MUSIC_MODEL, "params": {"prompt": "Calm piano", "music_length_ms": 10000}}),
    ):
        detail = gw.error("POST", target, 409, "confirmation_required", json=body)
        assert detail["model"] == body["model"] and detail["estimate"]["currency"] == "USD"

    # Only the literal boolean true confirms, and a refusal never starts a job.
    gw.error("POST", "/amr/images", 409, "confirmation_required",
             json={"model": IMAGE_MODEL, "prompt": "A still lake", "confirm": "true"})
    assert job_ids(gw) == before


def test_params_must_have_a_forwarding_path(gw, amr_catalogue):
    # A confirmed submission is validated against the catalogue before any paid
    # provider request, so each refusal below costs nothing and must not create a job.
    before = job_ids(gw)
    detail = gw.error("POST", "/amr/images", 400, "invalid_request",
                      json={"model": IMAGE_MODEL, "prompt": "A lake", "confirm": True,
                            "params": {"model": "other"}})
    assert detail["unsupported"] == ["model"]
    detail = gw.error("POST", "/amr/videos", 400, "invalid_request",
                      json={"model": VIDEO_MODEL, "prompt": "A lake", "durationSec": 4, "seed": 3,
                            "confirm": True})
    assert detail["unsupported"] == ["seed"]
    detail = gw.error("POST", "/amr/videos", 400, "invalid_request",
                      json={"model": VIDEO_MODEL, "prompt": "A lake", "durationSec": 7, "confirm": True})
    assert detail["durationSec"] == 7
    gw.error("POST", "/amr/videos", 400, "invalid_request",
             json={"model": VIDEO_MODEL, "prompt": "A lake", "durationSec": 4.5, "confirm": True})
    gw.request("POST", "/amr/images", 404, json={"model": VIDEO_MODEL, "prompt": "A lake", "confirm": True})
    gw.request("POST", "/amr/images", 404, json={"model": "no-such-model", "prompt": "A lake",
                                                 "confirm": True})
    assert job_ids(gw) == before


def test_daily_cap_blocks_before_the_provider(tmp_path):
    # A dummy key makes the gateway "configured" without ever being able to spend;
    # the exhausted ledger must refuse before any catalogue or provider call.
    with temporary_gateway(tmp_path, allocate_port(), amr_key="sk-amr-dummy-never-sent",
                           paid_per_day=1) as client:
        client.pair()
        seed_ledger(client.data_dir)
        assert client.get("/status")["budget"] == {"paidPerDay": 1, "usedToday": 1}
        for target, body in (
            ("/amr/images", {"model": IMAGE_MODEL, "prompt": "Lake"}),
            ("/amr/videos", {"model": VIDEO_MODEL, "prompt": "Lake", "durationSec": 4}),
            ("/amr/audio", {"model": MUSIC_MODEL, "params": {"prompt": "Lake"}}),
        ):
            detail = client.error("POST", target, 429, "budget_exceeded", json={**body, "confirm": True})
            assert detail == {"paidPerDay": 1, "usedToday": 1}
        assert client.get("/jobs")["items"] == []


def test_draft_metadata_and_prompt(gw, paid):
    title = "x" * 150
    drafted = gw.post("/amr/draft", {"task": "metadata", "platform": "youtube",
                                     "context": {"title": title, "notes": "A short test video about a lake."}})
    assert drafted["model"] and isinstance(drafted["text"], str) and drafted["text"].strip()
    fields = drafted["fields"]
    assert {"title", "description", "tags"} <= set(fields)
    assert len(fields["title"]) <= 100, fields  # youtube title_max_chars
    assert isinstance(fields["tags"], list) and all(isinstance(tag, str) for tag in fields["tags"])
    for flag in fields.get("trimmed") or []:
        assert {"field", "limit", "originalChars"} <= set(flag)

    prompt = gw.post("/amr/draft", {"task": "prompt", "platform": "youtube",
                                    "context": {"title": "A lake at sunrise"}})
    assert isinstance(prompt["text"], str) and prompt["text"].strip()
    gw.error("POST", "/amr/draft", 400, "invalid_request", json={"task": "poem"})


def assert_truthful_outcome(gw, job: dict, *, kind: str, model: str, max_seconds: float | None = None):
    """A paid submission either produced its asset or states why the provider refused."""
    if job["status"] == "succeeded":
        assert job["assetIds"], job
        asset = gw.get(f"/assets/{job['assetIds'][0]}")
        assert asset["origin"] == "amr" and asset["synthetic"] is True, asset
        provenance = asset["provenance"] or {}
        assert provenance.get("model") == model, provenance
        assert asset["sha256"] and asset["bytes"] > 0
        content = gw.request("GET", f"/assets/{asset['id']}/content").content
        assert hashlib.sha256(content).hexdigest() == asset["sha256"]
        part = gw.request("GET", f"/assets/{asset['id']}/content", 206,
                          headers={"Range": "bytes=0-15"})
        assert part.content == content[:16]
        if kind == "image":
            assert asset["kind"] == "image" and asset["width"] and asset["height"]
        else:
            probed = probe(content)
            assert asset["kind"] in {"video", "audio", "other"} and probed["streams"]
            if kind == "video":
                video = next(s for s in probed["streams"] if s["codec_type"] == "video")
                assert (video["width"], video["height"]) == (1920, 1080), video
            if max_seconds is not None:
                assert float(probed["format"]["duration"]) <= max_seconds + 0.5, probed["format"]
        return asset

    assert job["status"] == "failed", job
    error = job["error"]
    detail = error.get("detail") or {}
    if error["code"] == "rate_limited":
        # The provider refused the submission itself (HTTP 429). Nothing ran,
        # nothing was charged, and the gateway must retry only on request.
        assert error["retryable"] is True, error
        assert "HTTP 429" in error["message"], error
        assert job["assetIds"] == [] and job["result"] is None
        return None
    assert error["code"] == "quota_exceeded", (
        f"provider refusal was flattened instead of preserved: {error}"
    )
    assert error["retryable"] is False
    assert detail.get("providerCode") == "insufficient_balance", detail
    # Some providers state the amount in prose, others only the code; the
    # gateway may relay what it observed but must never invent a number.
    if detail.get("providerMessage"):
        assert "Required credits" in detail["providerMessage"], detail
        assert detail.get("requiredCredits", 0) > 0, detail
    else:
        assert set(detail) == {"providerCode"}, detail
    assert job["assetIds"] == [] and job["result"] is None
    return None


def submit(gw, path: str, body: dict, *, kind: str, model: str, prompt_field: str = "prompt"):
    """Submit once, settle, and prove the gateway neither retried nor double-counted."""
    budget_before = gw.get("/status")["budget"]["usedToday"]
    created = gw.request("POST", path, 202, json={**body, "confirm": True}).json()
    assert created["kind"] == kind and created["status"] in {"queued", "running"}, created
    job = gw.settle(created["id"], timeout=240)
    assert job["providerTaskId"] is None or isinstance(job["providerTaskId"], str), job
    budget = gw.get("/status")["budget"]
    assert budget["usedToday"] == budget_before + 1, budget
    prompt = body.get(prompt_field) or body["params"].get(prompt_field)
    matching = [item for item in gw.get(f"/jobs?kind={kind}&limit=200")["items"]
                if (item["input"].get(prompt_field) or item["input"].get("params", {}).get(prompt_field))
                == prompt]
    assert [item["id"] for item in matching] == [created["id"]], matching
    return created, job


def test_paid_image_reports_the_provider_outcome(gw, paid):
    created, job = submit(gw, "/amr/images",
                          {"model": IMAGE_MODEL, "prompt": "A calm lake at sunrise, photorealistic",
                           "platform": "youtube"}, kind="amr.image", model=IMAGE_MODEL)
    assert_truthful_outcome(gw, job, kind="image", model=IMAGE_MODEL)


def test_paid_video_reports_the_provider_outcome(gw, paid):
    # The catalogue publishes 1080p only for magi-2 (no 480p video model exists),
    # and 4 s is its shortest published duration ($0.048/s ≈ $0.20).
    body = {"model": VIDEO_MODEL, "prompt": "A lake, gentle camera push",
            "platform": "youtube", "durationSec": 4, "params": {"resolution": "1080p"}}
    with gw.events() as events:
        created, job = submit(gw, "/amr/videos", body, kind="amr.video", model=VIDEO_MODEL)
        awaited = wait_event(events, "job", lambda payload: payload["id"] == created["id"])
        assert awaited["kind"] == "amr.video"
    assert_truthful_outcome(gw, job, kind="video", model=VIDEO_MODEL, max_seconds=5)


def test_paid_speech_reports_the_provider_outcome(gw, paid):
    created, job = submit(gw, "/amr/audio",
                          {"model": SPEECH_MODEL, "voice": "en_female_stokie_uranus_bigtts",
                           "params": {"text": "A calm lake at sunrise, wind in the pines."}},
                          kind="amr.audio", model=SPEECH_MODEL, prompt_field="text")
    assert_truthful_outcome(gw, job, kind="audio", model=SPEECH_MODEL, max_seconds=10)


def test_paid_music_reports_the_provider_outcome(gw, paid):
    created, job = submit(gw, "/amr/audio",
                          {"model": MUSIC_MODEL,
                           "params": {"prompt": "Quiet ambient piano, slow", "music_length_ms": 10000}},
                          kind="amr.audio", model=MUSIC_MODEL, prompt_field="prompt")
    assert_truthful_outcome(gw, job, kind="audio", model=MUSIC_MODEL, max_seconds=10.5)


def test_paid_sound_effect_reports_the_provider_outcome(gw, paid):
    created, job = submit(gw, "/amr/audio",
                          {"model": SFX_MODEL, "params": {"text": "A soft short whoosh",
                                                          "duration_seconds": 4}},
                          kind="amr.audio", model=SFX_MODEL, prompt_field="text")
    assert_truthful_outcome(gw, job, kind="audio", model=SFX_MODEL, max_seconds=10)
