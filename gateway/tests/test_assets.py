"""Tests for the asset store: uploads, persistence, ranges, thumbnails and paths."""

from __future__ import annotations

import base64
import hashlib
import importlib
import json
import shutil
import struct
from pathlib import Path

import pytest
from starlette.applications import Starlette
from starlette.responses import JSONResponse
from starlette.testclient import TestClient

errors_module = pytest.importorskip("opdgw.errors")
asset_module = importlib.import_module("opdgw.assets")
Assets = asset_module.Assets
GatewayError = errors_module.GatewayError

PNG_1X1 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
)


def wav_bytes() -> bytes:
    frames = b"\x00\x00" * 80
    return (
        b"RIFF"
        + struct.pack("<I", 36 + len(frames))
        + b"WAVEfmt "
        + struct.pack("<IHHIIHH", 16, 1, 1, 8000, 16000, 2, 16)
        + b"data"
        + struct.pack("<I", len(frames))
        + frames
    )


@pytest.fixture()
def data_dir(tmp_path: Path) -> Path:
    return tmp_path / "data"


@pytest.fixture()
def events() -> list[tuple[str, dict]]:
    return []


@pytest.fixture()
def store(data_dir: Path, events: list[tuple[str, dict]]):
    instance = Assets(data_dir, lambda event, dto: events.append((event, dto)))
    try:
        yield instance
    finally:
        instance.close()


@pytest.fixture()
def client(store: Assets):
    app = Starlette(routes=asset_module.routes)
    app.state.assets = store

    async def gateway_error(request, exc: Exception) -> JSONResponse:
        assert isinstance(exc, GatewayError)
        return JSONResponse({"error": exc.body}, status_code=exc.status)

    app.add_exception_handler(GatewayError, gateway_error)
    with TestClient(app) as test_client:
        yield test_client


def error_of(response) -> dict:
    body = response.json()
    assert set(body) == {"error"}, body
    return body["error"]


def test_linked_asset_directory_cannot_serve_other_content(client, store, tmp_path):
    asset = client.post("/v1/assets", files={"file": ("tiny.png", PNG_1X1)}).json()
    directory = store.path(asset["id"]).parent
    directory.rename(tmp_path / "original")
    outside = tmp_path / "outside"
    outside.mkdir()
    (outside / "content").write_bytes(b"private")
    (outside / "thumbnail.jpg").write_bytes(b"private")
    directory.symlink_to(outside)
    for suffix in ("content", "thumbnail"):
        response = client.get(f"/v1/assets/{asset['id']}/{suffix}")
        assert response.status_code == 404 and b"private" not in response.content
    assert client.delete(f"/v1/assets/{asset['id']}").status_code == 404
    assert (outside / "content").read_bytes() == b"private"


def test_upload_metadata_content_range_and_delete(client: TestClient, store: Assets, events):
    response = client.post(
        "/v1/assets",
        files={"file": ("tiny.png", PNG_1X1, "image/png")},
        data={"name": "tiny.png"},
    )
    assert response.status_code == 201, response.text
    asset = response.json()
    asset_id = asset["id"]
    assert asset["kind"] == "image"
    assert asset["mime"] == "image/png"
    assert asset["bytes"] == len(PNG_1X1)
    assert asset["sha256"] == hashlib.sha256(PNG_1X1).hexdigest()
    assert asset["name"] == "tiny.png"
    assert asset["origin"] == "upload"
    assert asset["synthetic"] is False
    assert asset["provenance"] is None
    assert asset["width"] == 1 and asset["height"] == 1
    assert asset["durationSec"] is None
    assert events[-1][0] == "asset" and events[-1][1]["id"] == asset_id

    listing = client.get("/v1/assets?kind=image&origin=upload")
    assert listing.status_code == 200
    assert asset_id in {item["id"] for item in listing.json()["items"]}

    detail = client.get(f"/v1/assets/{asset_id}")
    assert detail.status_code == 200 and detail.json()["id"] == asset_id

    content = client.get(f"/v1/assets/{asset_id}/content")
    assert content.status_code == 200
    assert content.headers["content-type"].startswith("image/png")
    assert content.content == PNG_1X1

    ranged = client.get(f"/v1/assets/{asset_id}/content", headers={"Range": "bytes=0-15"})
    assert ranged.status_code == 206
    assert ranged.content == PNG_1X1[:16]
    assert ranged.headers["content-range"] == f"bytes 0-15/{len(PNG_1X1)}"
    assert ranged.headers["content-length"] == "16"

    unsatisfiable = client.get(f"/v1/assets/{asset_id}/content", headers={"Range": "bytes=999999-"})
    assert unsatisfiable.status_code == 416
    assert error_of(unsatisfiable)["code"] == "invalid_request"

    malformed = client.get(f"/v1/assets/{asset_id}/content", headers={"Range": "bytes=abc"})
    assert malformed.status_code == 400
    assert error_of(malformed)["code"] == "invalid_request"

    deleted = client.delete(f"/v1/assets/{asset_id}")
    assert deleted.status_code == 204
    assert client.get(f"/v1/assets/{asset_id}").status_code == 404
    assert client.get(f"/v1/assets/{asset_id}/content").status_code == 404
    assert not (store.root / asset_id).exists()


def test_upload_names_are_display_only(client: TestClient, store: Assets):
    first = client.post(
        "/v1/assets",
        files={"file": ("../../etc/passwd", PNG_1X1, "image/png")},
    )
    assert first.status_code == 201, first.text
    assert first.json()["name"] == "passwd"

    second = client.post(
        "/v1/assets",
        files={"file": ("x.png", PNG_1X1, "image/png")},
        data={"name": "../evil.png"},
    )
    assert second.status_code == 201, second.text
    assert second.json()["name"] == "evil.png"
    stored = store.path(second.json()["id"])
    assert stored.is_file()
    assert store.root in stored.parents
    assert not (store.data_dir / "evil.png").exists()

    with pytest.raises(GatewayError) as raised:
        store.get("../../etc/passwd")
    assert raised.value.status == 404


def test_upload_enforces_the_file_cap(client: TestClient, store: Assets, monkeypatch: pytest.MonkeyPatch):
    before = len(store.list()["items"])
    monkeypatch.setattr(asset_module, "MAX_FILE_BYTES", 100)
    response = client.post(
        "/v1/assets",
        files={"file": ("big.bin", b"x" * 200, "application/octet-stream")},
    )
    assert response.status_code == 413, response.text
    assert error_of(response)["code"] == "payload_too_large"
    assert len(store.list()["items"]) == before
    assert not list(store.tmp_dir.iterdir())


def test_store_rejects_files_over_the_cap(store: Assets, tmp_path: Path):
    source = tmp_path / "large.bin"
    with source.open("wb") as handle:
        handle.truncate(asset_module.MAX_FILE_BYTES + 1)
    with pytest.raises(GatewayError) as raised:
        store.add(source, name="large.bin", origin="upload")
    assert raised.value.status == 413
    assert source.exists()


def test_provenance_sidecar_and_synthetic(store: Assets, tmp_path: Path):
    source = tmp_path / "generated.png"
    source.write_bytes(PNG_1X1)
    provenance = {"synthetic": True, "model": "test-model", "prompt": "a cover"}
    asset = store.add(
        source,
        name="generated.png",
        origin="amr",
        job_id="job_1",
        provenance=provenance,
        synthetic=True,
        mime="image/png",
    )
    assert not source.exists()
    assert asset["synthetic"] is True
    assert asset["provenance"] == provenance
    assert asset["jobId"] == "job_1"

    content = store.path(asset["id"])
    sidecar = content.with_name(content.name + ".generation.json")
    assert sidecar.is_file()
    assert json.loads(sidecar.read_text(encoding="utf-8")) == provenance

    store.delete(asset["id"])
    assert not sidecar.exists()


def test_list_pagination_and_filters(store: Assets, tmp_path: Path):
    for index in range(3):
        source = tmp_path / f"note-{index}.txt"
        source.write_text(f"note {index}", encoding="utf-8")
        store.add(source, name=f"note-{index}.txt", origin="render")

    first = store.list(limit=2)
    assert len(first["items"]) == 2
    assert first["nextCursor"]
    second = store.list(limit=2, cursor=first["nextCursor"])
    assert len(second["items"]) == 1
    assert second["nextCursor"] is None
    assert {item["id"] for item in first["items"]}.isdisjoint({item["id"] for item in second["items"]})

    documents = store.list(kind="document", origin="render", synthetic=False)
    assert len(documents["items"]) == 3
    with pytest.raises(GatewayError) as raised:
        store.list(cursor="not-a-cursor")
    assert raised.value.status == 400


def test_thumbnail_for_image_and_audio_404(client: TestClient):
    if shutil.which("ffmpeg") is None:
        pytest.skip("ffmpeg is not installed")

    image = client.post(
        "/v1/assets",
        files={"file": ("tiny.png", PNG_1X1, "image/png")},
    ).json()
    thumbnail = client.get(f"/v1/assets/{image['id']}/thumbnail")
    assert thumbnail.status_code == 200, thumbnail.text
    assert thumbnail.headers["content-type"].startswith("image/jpeg")
    assert thumbnail.content.startswith(b"\xff\xd8")

    audio = client.post(
        "/v1/assets",
        files={"file": ("tone.wav", wav_bytes(), "audio/wav")},
    ).json()
    assert audio["kind"] == "audio"
    unavailable = client.get(f"/v1/assets/{audio['id']}/thumbnail")
    assert unavailable.status_code == 404
    assert error_of(unavailable)["code"] == "not_found"


def test_playlist_upload_is_not_probed_or_served_as_video(client: TestClient):
    response = client.post(
        "/v1/assets",
        files={
            "file": (
                "clip.mp4",
                b"#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:1,\n/etc/passwd\n",
                "video/mp4",
            )
        },
    )
    assert response.status_code == 201, response.text
    asset = response.json()
    assert asset["kind"] == "other"
    assert asset["mime"] == "application/vnd.apple.mpegurl"


def test_asset_metadata_survives_a_store_reopen(data_dir: Path, tmp_path: Path):
    source = tmp_path / "persisted.png"
    source.write_bytes(PNG_1X1)
    first = Assets(data_dir, lambda event, dto: None)
    try:
        asset = first.add(source, name="persisted.png", origin="upload")
    finally:
        first.close()

    second = Assets(data_dir, lambda event, dto: None)
    try:
        restored = second.get(asset["id"])
        assert restored == asset
        assert second.path(asset["id"]).read_bytes() == PNG_1X1
    finally:
        second.close()
