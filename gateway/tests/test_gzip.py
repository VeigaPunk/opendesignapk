"""Gzip negotiation: whole JSON answers only, and never the pairing token."""

from __future__ import annotations

import gzip
import json


def _raw(client, path, headers):
    with client.stream("GET", path, headers=headers) as response:
        return response, b"".join(response.iter_raw())


def _seed_jobs(app, count=20):
    for index in range(count):
        app.state.jobs.submit("media.probe", {"index": index, "note": "x" * 80}, lambda job: {})


def test_large_json_is_compressed_only_when_accepted(app, client, headers):
    _seed_jobs(app)
    path = "/v1/jobs?limit=200"
    response, body = _raw(client, path, {**headers, "Accept-Encoding": "gzip"})
    assert response.headers["content-encoding"] == "gzip"
    assert response.headers["vary"] == "Accept-Encoding"
    assert int(response.headers["content-length"]) == len(body)
    packed = json.loads(gzip.decompress(body))
    assert len(packed["items"]) == 20

    for refused in ("identity", "gzip;q=0", "br"):
        response, plain = _raw(client, path, {**headers, "Accept-Encoding": refused})
        assert "content-encoding" not in response.headers
        assert [job["id"] for job in json.loads(plain)["items"]] == [job["id"] for job in packed["items"]]
        assert len(body) < len(plain) / 2


def test_small_json_and_errors_stay_plain(client, headers):
    for path in ("/v1/health", "/v1/jobs/missing"):
        response, body = _raw(client, path, {**headers, "Accept-Encoding": "gzip"})
        assert "content-encoding" not in response.headers
        json.loads(body)


def test_json_asset_bytes_and_ranges_are_untouched(client, headers):
    document = json.dumps({"rows": ["value"] * 1000}).encode()
    created = client.post(
        "/v1/assets", headers=headers, files={"file": ("doc.json", document, "application/json")}
    )
    assert created.status_code == 201, created.text
    path = f"/v1/assets/{created.json()['id']}/content"
    accept = {**headers, "Accept-Encoding": "gzip"}
    response, body = _raw(client, path, accept)
    assert "content-encoding" not in response.headers
    assert body == document
    response, body = _raw(client, path, {**accept, "Range": "bytes=0-9"})
    assert response.status_code == 206
    assert body == document[:10]


def test_pairing_answer_is_never_compressed(client, auth, monkeypatch):
    monkeypatch.setattr("opdgw.app._GZIP_MIN_BYTES", 1)
    response = client.post(
        "/v1/pair",
        json={"code": auth.issue_code(), "deviceName": "Phone"},
        headers={"Accept-Encoding": "gzip"},
    )
    assert response.status_code == 200
    assert "content-encoding" not in response.headers
