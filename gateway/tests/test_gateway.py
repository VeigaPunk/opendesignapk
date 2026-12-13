"""Contract tests for the OPD Studio gateway, driven through Starlette's TestClient.

Every test stays offline: the Open Design daemon points at a closed loopback port, the AMR
base URL points at another closed loopback port, and each paid or publishing gate is asserted
before any provider call could start. No test reads a real credential.
"""

from __future__ import annotations

import base64
import hashlib
import json
import secrets
import sys
import time
import uuid
from datetime import datetime
from pathlib import Path
from typing import Any

import pytest
from starlette.testclient import TestClient

# Allow `pytest` from the gateway directory without an installed editable package.
_SRC = Path(__file__).resolve().parents[1] / "src"
if _SRC.is_dir() and str(_SRC) not in sys.path:
    sys.path.insert(0, str(_SRC))

from opdgw.app import create_app  # noqa: E402 - after the src bootstrap
from opdgw.auth import Auth  # noqa: E402 - after the src bootstrap

PNG_1X1 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
)
TERMINAL = frozenset({"succeeded", "failed", "canceled"})
OFFLINE_URL = "http://127.0.0.1:9"


@pytest.fixture
def data_dir(tmp_path: Path) -> Path:
    return tmp_path / "data"


@pytest.fixture
def app(data_dir: Path, monkeypatch: pytest.MonkeyPatch):
    # A key is present so a gate test never trips over "not configured"; the base URL points at a
    # closed loopback port so even a regression that bypasses a gate sends nothing off the host.
    monkeypatch.setenv("AMR_API_KEY", "test-key-never-used")
    monkeypatch.setenv("AMR_BASE_URL", OFFLINE_URL + "/v1")
    monkeypatch.delenv("VIMEO_ACCESS_TOKEN", raising=False)
    return create_app(data_dir, od_url=OFFLINE_URL, tls=False, paid_per_day=20)


@pytest.fixture
def client(app):
    with TestClient(app) as test_client:
        yield test_client


def issue_code(data_dir: Path, ttl_seconds: float | None = None) -> str:
    data_dir.mkdir(parents=True, exist_ok=True)
    auth = Auth(data_dir)
    return auth.issue_code() if ttl_seconds is None else auth.issue_code(ttl_seconds=ttl_seconds)


def pair_device(client: TestClient, data_dir: Path, name: str = "pytest device") -> dict[str, Any]:
    response = client.post("/v1/pair", json={"code": issue_code(data_dir), "deviceName": name})
    assert response.status_code == 200, response.text
    body = response.json()
    assert isinstance(body.get("token"), str) and body["token"]
    assert isinstance(body.get("deviceId"), str) and body["deviceId"]
    assert body["gateway"]["name"] == "OPD Studio"
    return body


def bearer(client: TestClient, data_dir: Path, name: str = "pytest device") -> dict[str, str]:
    return {"Authorization": f"Bearer {pair_device(client, data_dir, name)['token']}"}


def error_envelope(response) -> dict[str, Any]:
    body = response.json()
    assert set(body) == {"error"}, body
    error = body["error"]
    assert isinstance(error.get("code"), str) and error["code"]
    assert isinstance(error.get("message"), str) and error["message"]
    assert isinstance(error.get("retryable"), bool)
    return error


def list_items(response) -> list[dict[str, Any]]:
    """Accept the documented `{items, nextCursor}` envelope and a bare list for device lists."""
    body = response.json()
    if isinstance(body, list):
        return body
    if isinstance(body, dict):
        for key in ("items", "devices"):
            if isinstance(body.get(key), list):
                return body[key]
        lists = [value for value in body.values() if isinstance(value, list)]
        if len(lists) == 1:
            return lists[0]
    raise AssertionError(f"unexpected list body: {body!r}")


def wait_job(client: TestClient, headers: dict[str, str], job_id: str, timeout: float = 15.0) -> dict[str, Any]:
    deadline = time.monotonic() + timeout
    last: dict[str, Any] | None = None
    while time.monotonic() < deadline:
        response = client.get(f"/v1/jobs/{job_id}", headers=headers)
        assert response.status_code == 200, response.text
        last = response.json()
        if last["status"] in TERMINAL:
            return last
        time.sleep(0.02)
    raise AssertionError(f"job {job_id} did not settle within {timeout}s: {last!r}")


def seed_asset(client: TestClient, directory: Path, *, name: str = "seed.png", **kwargs: Any) -> dict[str, Any]:
    source = directory / f"{uuid.uuid4().hex}-{name}"
    source.parent.mkdir(parents=True, exist_ok=True)
    source.write_bytes(PNG_1X1)
    return client.app.state.assets.add(source, name=name, **kwargs)


def write_auth_state(data_dir: Path, devices: list[dict[str, Any]]) -> None:
    data_dir.mkdir(parents=True, exist_ok=True)
    (data_dir / "auth.json").write_text(
        json.dumps({"version": 1, "devices": devices, "pairCode": None}),
        encoding="utf-8",
    )


def persisted_devices(data_dir: Path) -> list[dict[str, Any]]:
    state = json.loads((data_dir / "auth.json").read_text(encoding="utf-8"))
    return state["devices"]


def persisted_last_seen(data_dir: Path, device_id: str) -> str:
    return next(
        device["lastSeenAt"]
        for device in persisted_devices(data_dir)
        if device["id"] == device_id
    )


# --------------------------------------------------------------------------- auth and pairing


def test_health_is_open_and_other_routes_require_a_bearer(client: TestClient):
    health = client.get("/v1/health")
    assert health.status_code == 200, health.text
    body = health.json()
    assert body["ok"] is True
    assert body["name"] == "OPD Studio"
    assert body["version"] == "0.1.0"
    assert body["tls"] is False

    missing = client.get("/v1/jobs")
    assert missing.status_code == 401
    assert error_envelope(missing)["code"] == "unauthorized"

    wrong = client.get("/v1/jobs", headers={"Authorization": "Bearer not-a-token"})
    assert wrong.status_code == 401
    assert error_envelope(wrong)["code"] == "unauthorized"


def test_pairing_lists_the_device_and_revoke_cuts_only_that_token(client: TestClient, data_dir: Path):
    first = pair_device(client, data_dir, "phone one")
    second = pair_device(client, data_dir, "phone two")
    first_headers = {"Authorization": f"Bearer {first['token']}"}
    second_headers = {"Authorization": f"Bearer {second['token']}"}

    listing = client.get("/v1/devices", headers=first_headers)
    assert listing.status_code == 200, listing.text
    devices = list_items(listing)
    by_id = {device["id"]: device for device in devices}
    assert first["deviceId"] in by_id and second["deviceId"] in by_id
    assert by_id[first["deviceId"]]["name"] == "phone one"

    revoked = client.delete(f"/v1/devices/{first['deviceId']}", headers=first_headers)
    assert revoked.status_code in (200, 204), revoked.text

    assert client.get("/v1/jobs", headers=first_headers).status_code == 401
    assert client.get("/v1/jobs", headers=second_headers).status_code == 200


def test_pairing_and_device_responses_forbid_caching(client: TestClient, data_dir: Path):
    """A response that carries a device credential must stay out of every cache."""
    paired = client.post(
        "/v1/pair", json={"code": issue_code(data_dir), "deviceName": "cache probe"}
    )
    assert paired.status_code == 200, paired.text
    assert paired.headers["cache-control"] == "no-store"
    assert paired.headers["x-content-type-options"] == "nosniff"

    headers = {"Authorization": f"Bearer {paired.json()['token']}"}
    listing = client.get("/v1/devices", headers=headers)
    assert listing.status_code == 200, listing.text
    assert listing.headers["cache-control"] == "no-store"
    assert listing.headers["x-content-type-options"] == "nosniff"

    revoked = client.delete(f"/v1/devices/{paired.json()['deviceId']}", headers=headers)
    assert revoked.status_code == 200, revoked.text
    assert revoked.headers["cache-control"] == "no-store"
    assert revoked.headers["x-content-type-options"] == "nosniff"


def test_pairing_code_is_single_use(client: TestClient, data_dir: Path):
    code = issue_code(data_dir)
    first = client.post("/v1/pair", json={"code": code, "deviceName": "first"})
    assert first.status_code == 200, first.text

    reused = client.post("/v1/pair", json={"code": code, "deviceName": "second"})
    assert reused.status_code == 401
    assert error_envelope(reused)["code"] == "unauthorized"

    # A fresh code still pairs after the failed attempt.
    fresh = client.post("/v1/pair", json={"code": issue_code(data_dir), "deviceName": "third"})
    assert fresh.status_code == 200, fresh.text


def test_expired_pairing_code_is_rejected(client: TestClient, data_dir: Path):
    response = client.post("/v1/pair", json={"code": issue_code(data_dir, ttl_seconds=0), "deviceName": "late"})
    assert response.status_code == 401
    assert error_envelope(response)["code"] == "unauthorized"

    # The expiry is not sticky: a new code pairs immediately.
    valid = client.post("/v1/pair", json={"code": issue_code(data_dir), "deviceName": "on time"})
    assert valid.status_code == 200, valid.text


def test_five_wrong_pairing_codes_then_rate_limited(client: TestClient):
    responses = [
        client.post("/v1/pair", json={"code": "00000000", "deviceName": "intruder"})
        for _ in range(6)
    ]
    statuses = [response.status_code for response in responses]
    assert statuses[:5] == [401] * 5, statuses
    assert all(error_envelope(response)["code"] == "unauthorized" for response in responses[:5])
    assert statuses[5] == 429, statuses
    error = error_envelope(responses[5])
    assert error["code"] == "rate_limited"
    assert error["detail"]["retryAfterSec"] >= 0


def test_global_pairing_cap_spans_client_addresses(app, data_dir: Path):
    # Four addresses stay under the per-address limit, but together reach the global cap.
    for n in range(1, 5):
        probe = TestClient(app, client=(f"198.51.100.{n}", 50000))
        for _ in range(5):
            response = probe.post("/v1/pair", json={"code": "00000000", "deviceName": "spread"})
            assert response.status_code == 401, response.text
            assert error_envelope(response)["code"] == "unauthorized"
    code = issue_code(data_dir)
    fresh = TestClient(app, client=("203.0.113.9", 50000))
    blocked = fresh.post("/v1/pair", json={"code": code, "deviceName": "fresh"})
    assert blocked.status_code == 429, blocked.text
    error = error_envelope(blocked)
    assert error["code"] == "rate_limited"
    assert error["retryable"] is True
    assert 1 <= error["detail"]["retryAfterSec"] <= 61
    # The cap is checked before the code, so the valid code is still unused.
    state = json.loads((data_dir / "auth.json").read_text())
    assert state["pairCode"] is not None
    assert state["devices"] == []


def test_pairing_pin_is_optional_and_echoed_unchanged(client: TestClient, data_dir: Path):
    pin = hashlib.sha256(b"gateway leaf certificate").hexdigest().upper()
    pinned = client.post(
        "/v1/pair",
        json={"code": issue_code(data_dir), "deviceName": "pinned phone", "pinSha256": pin},
    )
    assert pinned.status_code == 200, pinned.text
    assert pinned.json()["pinSha256"] == pin

    plain = client.post(
        "/v1/pair", json={"code": issue_code(data_dir), "deviceName": "plain phone"}
    )
    assert plain.status_code == 200, plain.text
    assert "pinSha256" not in plain.json()


def test_invalid_pin_is_rejected_without_consuming_the_pairing_code(
    client: TestClient, data_dir: Path
):
    code = issue_code(data_dir)
    for pin in ("", "abc", "g" * 64, "a" * 63, 123):
        response = client.post(
            "/v1/pair",
            json={"code": code, "deviceName": "bad pin", "pinSha256": pin},
        )
        assert response.status_code == 400, (pin, response.text)
        assert error_envelope(response)["code"] == "invalid_request"

    accepted = client.post(
        "/v1/pair",
        json={"code": code, "deviceName": "valid pin", "pinSha256": "b" * 64},
    )
    assert accepted.status_code == 200, accepted.text


def test_devices_mark_only_the_calling_device_current(client: TestClient, data_dir: Path):
    first = pair_device(client, data_dir, "phone one")
    second = pair_device(client, data_dir, "phone two")
    first_headers = {"Authorization": f"Bearer {first['token']}"}
    second_headers = {"Authorization": f"Bearer {second['token']}"}

    first_listing = client.get("/v1/devices", headers=first_headers)
    assert first_listing.status_code == 200, first_listing.text
    first_items = {item["id"]: item for item in list_items(first_listing)}
    assert first_items[first["deviceId"]]["current"] is True
    assert first_items[second["deviceId"]]["current"] is False
    assert first_items[first["deviceId"]]["lastSeenAt"] == first_items[first["deviceId"]]["createdAt"]
    assert first_items[first["deviceId"]]["lastSeenAt"].endswith("Z")
    assert datetime.fromisoformat(
        first_items[first["deviceId"]]["lastSeenAt"].replace("Z", "+00:00")
    ).tzinfo is not None

    second_listing = client.get("/v1/devices", headers=second_headers)
    assert second_listing.status_code == 200, second_listing.text
    second_items = {item["id"]: item for item in list_items(second_listing)}
    assert second_items[second["deviceId"]]["current"] is True
    assert second_items[first["deviceId"]]["current"] is False

    assert client.get("/v1/devices").status_code == 401
    assert (
        client.get(
            "/v1/devices", headers={"Authorization": "Bearer not-a-token"}
        ).status_code
        == 401
    )


def test_legacy_device_falls_back_then_first_request_advances(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    data_dir = tmp_path / "legacy-data"
    token = secrets.token_urlsafe(32)
    created_at = "2025-02-03T04:05:06.000Z"
    write_auth_state(
        data_dir,
        [
            {
                "id": "dev_legacy",
                "name": "legacy phone",
                "tokenHash": hashlib.sha256(token.encode("utf-8")).hexdigest(),
                "createdAt": created_at,
            }
        ],
    )
    stamp = "2026-12-11T12:00:00.000Z"
    monkeypatch.setattr("opdgw.auth.now", lambda: stamp)
    app = create_app(data_dir, od_url=OFFLINE_URL, tls=False)

    # Before any request, the legacy row presents createdAt as lastSeenAt.
    assert app.state.auth.list_devices("dev_legacy") == [
        {
            "id": "dev_legacy",
            "name": "legacy phone",
            "createdAt": created_at,
            "lastSeenAt": created_at,
            "current": True,
        }
    ]

    with TestClient(app) as client:
        response = client.get(
            "/v1/devices", headers={"Authorization": f"Bearer {token}"}
        )
        assert response.status_code == 200, response.text
        item = list_items(response)[0]
        assert item["lastSeenAt"] == stamp
        assert item["createdAt"] == created_at
    assert persisted_last_seen(data_dir, "dev_legacy") == stamp


def test_restarted_gateway_advances_a_stale_device(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    data_dir = tmp_path / "restarted-data"
    token = secrets.token_urlsafe(32)
    stale = "2026-12-11T00:00:00.000Z"
    stamp = "2026-12-11T00:01:01.000Z"
    write_auth_state(
        data_dir,
        [
            {
                "id": "dev_restarted",
                "name": "restarted phone",
                "tokenHash": hashlib.sha256(token.encode("utf-8")).hexdigest(),
                "createdAt": "2026-01-01T00:00:00.000Z",
                "lastSeenAt": stale,
            }
        ],
    )
    monkeypatch.setattr("opdgw.auth.now", lambda: stamp)
    app = create_app(data_dir, od_url=OFFLINE_URL, tls=False)
    assert app.state.auth.list_devices("dev_restarted")[0]["lastSeenAt"] == stale

    with TestClient(app) as client:
        response = client.get(
            "/v1/devices", headers={"Authorization": f"Bearer {token}"}
        )
        assert response.status_code == 200, response.text
        assert list_items(response)[0]["lastSeenAt"] == stamp
    assert persisted_last_seen(data_dir, "dev_restarted") == stamp


def test_last_seen_updates_are_throttled_per_device(
    client: TestClient, data_dir: Path, monkeypatch: pytest.MonkeyPatch
):
    stamps = ["2027-01-01T00:00:00.000Z"]
    monkeypatch.setattr("opdgw.auth.now", lambda: stamps[0])

    first = pair_device(client, data_dir, "watched phone")
    second = pair_device(client, data_dir, "other phone")
    first_headers = {"Authorization": f"Bearer {first['token']}"}
    second_headers = {"Authorization": f"Bearer {second['token']}"}

    assert persisted_last_seen(data_dir, first["deviceId"]) == stamps[0]
    assert persisted_last_seen(data_dir, second["deviceId"]) == stamps[0]

    stamps[0] = "2027-01-01T00:00:30.000Z"
    assert client.get("/v1/devices", headers=first_headers).status_code == 200
    assert persisted_last_seen(data_dir, first["deviceId"]) == "2027-01-01T00:00:00.000Z"

    stamps[0] = "2027-01-01T00:01:00.000Z"
    listing = client.get("/v1/devices", headers=first_headers)
    assert listing.status_code == 200, listing.text
    first_row = {item["id"]: item for item in list_items(listing)}[first["deviceId"]]
    assert first_row["lastSeenAt"] == stamps[0]
    assert persisted_last_seen(data_dir, first["deviceId"]) == stamps[0]
    assert persisted_last_seen(data_dir, second["deviceId"]) == "2027-01-01T00:00:00.000Z"

    stamps[0] = "2027-01-01T00:01:01.000Z"
    assert client.get("/v1/devices").status_code == 401
    assert (
        client.get(
            "/v1/devices", headers={"Authorization": "Bearer not-a-token"}
        ).status_code
        == 401
    )
    assert persisted_last_seen(data_dir, first["deviceId"]) == "2027-01-01T00:01:00.000Z"

    stamps[0] = "2027-01-01T00:01:59.000Z"
    assert client.get("/v1/jobs", headers=first_headers).status_code == 200
    assert persisted_last_seen(data_dir, first["deviceId"]) == "2027-01-01T00:01:00.000Z"

    stamps[0] = "2027-01-01T00:02:00.000Z"
    assert client.get("/v1/jobs", headers=first_headers).status_code == 200
    assert persisted_last_seen(data_dir, first["deviceId"]) == stamps[0]

    stamps[0] = "2027-01-01T00:02:01.000Z"
    assert client.get("/v1/devices", headers=second_headers).status_code == 200
    assert persisted_last_seen(data_dir, second["deviceId"]) == stamps[0]
    assert persisted_last_seen(data_dir, first["deviceId"]) == "2027-01-01T00:02:00.000Z"


# --------------------------------------------------------------------------- errors


def test_error_envelope_for_validation_unknown_route_and_oversized_json(client: TestClient, data_dir: Path):
    headers = bearer(client, data_dir)

    missing_field = client.post("/v1/media/probe", json={}, headers=headers)
    assert missing_field.status_code == 400
    assert error_envelope(missing_field)["code"] == "invalid_request"

    malformed = client.post(
        "/v1/media/probe",
        content=b"{not json",
        headers={**headers, "Content-Type": "application/json"},
    )
    assert malformed.status_code == 400
    assert error_envelope(malformed)["code"] == "invalid_request"

    unknown = client.get("/v1/does-not-exist", headers=headers)
    assert unknown.status_code == 404
    assert error_envelope(unknown)["code"] == "not_found"

    oversized = client.post(
        "/v1/pair",
        content=b'{"code":"' + b"0" * (1_100_000) + b'"}',
        headers={"Content-Type": "application/json"},
    )
    assert oversized.status_code == 413
    assert error_envelope(oversized)["code"] == "payload_too_large"


# --------------------------------------------------------------------------- jobs


def test_job_list_detail_and_cancel(client: TestClient, data_dir: Path):
    headers = bearer(client, data_dir)

    def work(job) -> dict[str, Any]:
        while not job.cancelled():
            time.sleep(0.01)
        return {"stopped": True}

    submitted = client.app.state.jobs.submit("media.probe", {"assetId": "missing"}, work)
    job_id = submitted["id"]
    assert submitted["kind"] == "media.probe"
    assert submitted["status"] in {"queued", "running"}
    assert submitted["input"] == {"assetId": "missing"}
    for field in ("createdAt", "updatedAt", "assetIds", "providerTaskId"):
        assert field in submitted
    datetime.fromisoformat(submitted["createdAt"])

    detail = client.get(f"/v1/jobs/{job_id}", headers=headers)
    assert detail.status_code == 200, detail.text
    assert detail.json()["id"] == job_id

    listing = client.get("/v1/jobs?kind=media.probe", headers=headers)
    assert listing.status_code == 200, listing.text
    page = listing.json()
    assert page["nextCursor"] is None or isinstance(page["nextCursor"], str)
    assert job_id in {item["id"] for item in page["items"]}

    cancelled = client.post(f"/v1/jobs/{job_id}/cancel", headers=headers)
    assert cancelled.status_code in (200, 202), cancelled.text
    settled = wait_job(client, headers, job_id)
    assert settled["status"] == "canceled", settled

    canceled_list = client.get("/v1/jobs?status=canceled", headers=headers)
    assert canceled_list.status_code == 200
    assert job_id in {item["id"] for item in canceled_list.json()["items"]}

    unknown = client.get(f"/v1/jobs/{uuid.uuid4().hex}", headers=headers)
    assert unknown.status_code == 404
    assert error_envelope(unknown)["code"] == "not_found"


# --------------------------------------------------------------------------- assets


def test_asset_upload_content_range_delete_and_path_traversal(client: TestClient, data_dir: Path):
    headers = bearer(client, data_dir)

    upload = client.post(
        "/v1/assets",
        headers=headers,
        files={"file": ("tiny.png", PNG_1X1, "image/png")},
        data={"name": "tiny.png"},
    )
    assert upload.status_code in (200, 201), upload.text
    asset = upload.json()
    asset_id = asset["id"]
    assert asset["kind"] == "image"
    assert asset["mime"] == "image/png"
    assert asset["bytes"] == len(PNG_1X1)
    assert asset["sha256"] == hashlib.sha256(PNG_1X1).hexdigest()
    assert asset["name"] == "tiny.png"
    assert asset["origin"] == "upload"
    assert asset["synthetic"] is False
    assert asset["provenance"] is None

    listing = client.get("/v1/assets?kind=image&origin=upload", headers=headers)
    assert listing.status_code == 200, listing.text
    assert asset_id in {item["id"] for item in listing.json()["items"]}

    detail = client.get(f"/v1/assets/{asset_id}", headers=headers)
    assert detail.status_code == 200
    assert detail.json()["id"] == asset_id

    content = client.get(f"/v1/assets/{asset_id}/content", headers=headers)
    assert content.status_code == 200, content.text
    assert content.headers["content-type"].startswith("image/png")
    assert content.content == PNG_1X1

    ranged = client.get(f"/v1/assets/{asset_id}/content", headers={**headers, "Range": "bytes=0-15"})
    assert ranged.status_code == 206, ranged.text
    assert ranged.content == PNG_1X1[:16]
    assert ranged.headers["content-range"] == f"bytes 0-15/{len(PNG_1X1)}"
    assert ranged.headers["content-length"] == "16"

    for path in (
        "/v1/assets/..%2F..%2F..%2Fetc%2Fpasswd/content",
        "/v1/assets/%2e%2e%2f%2e%2e%2fetc%2fpasswd",
    ):
        escaped = client.get(path, headers=headers)
        assert escaped.status_code in (400, 404), (path, escaped.status_code, escaped.text[:200])
        assert b"root:" not in escaped.content

    unknown_scope = client.get(f"/v1/od/preview/{'A' * 43}/index.html")
    assert unknown_scope.status_code == 404

    # A malformed path must not reveal a different authorization rule or a live capability.
    scope = client.post("/v1/od/projects/p1/preview-scope", headers=headers, json={}).json()["scope"]
    for unsafe in ("..%2F..%2Fetc%2Fpasswd", "a//b", "a%2fb", "%2e%2e/secret", "%00", "a%5cb"):
        preview_escape = client.get(f"/v1/od/preview/{scope}/{unsafe}")
        assert preview_escape.status_code == 404
        assert preview_escape.content == unknown_scope.content

    deleted = client.delete(f"/v1/assets/{asset_id}", headers=headers)
    assert deleted.status_code in (200, 204), deleted.text
    assert client.get(f"/v1/assets/{asset_id}", headers=headers).status_code == 404
    assert client.get(f"/v1/assets/{asset_id}/content", headers=headers).status_code == 404


# --------------------------------------------------------------------------- disclosure gate


def test_synthetic_upload_needs_disclosure_acknowledgement(client: TestClient, data_dir: Path, tmp_path: Path):
    headers = bearer(client, data_dir)
    synthetic = seed_asset(
        client,
        tmp_path,
        name="synthetic.png",
        origin="amr",
        synthetic=True,
        provenance={"synthetic": True, "model": "test-model"},
        mime="image/png",
    )
    assert synthetic["synthetic"] is True

    blocked = client.post(
        "/v1/media/upload",
        headers=headers,
        json={
            "surface": "api",
            "action": "upload",
            "platform": "vimeo",
            "assetId": synthetic["id"],
            "execute": True,
            "privacy": "nobody",
            "title": "disclosure gate test",
        },
    )
    assert blocked.status_code == 409, blocked.text
    error = error_envelope(blocked)
    assert error["code"] == "disclosure_unacknowledged"
    assert error["detail"]["platform"] == "vimeo"

    acknowledged = client.post(
        "/v1/media/upload",
        headers=headers,
        json={
            "surface": "api",
            "action": "upload",
            "platform": "vimeo",
            "assetId": synthetic["id"],
            "execute": False,
            "ackDisclosure": True,
            "title": "disclosure gate test",
        },
    )
    assert acknowledged.status_code == 202, acknowledged.text
    dry_run = wait_job(client, headers, acknowledged.json()["id"])
    assert dry_run["status"] == "succeeded", dry_run
    if isinstance(dry_run.get("result"), dict) and "code" in dry_run["result"]:
        assert dry_run["result"]["code"] == "dry_run", dry_run


def test_status_never_exposes_invalid_amr_credentials(client, data_dir, monkeypatch):
    monkeypatch.setenv("AMR_BASE_URL", "https://user@example.org/v1?key=hidden")
    response = client.get("/v1/status", headers=bearer(client, data_dir))
    assert not response.json()["amr"]["configured"]
    assert "user@" not in response.text and "hidden" not in response.text


@pytest.mark.parametrize("bad", [b"1e9999", br'"\ud800"', b"[" * 2000 + b"]" * 2000])
def test_bad_json_values_are_invalid_requests(client, data_dir, bad):
    response = client.post("/v1/od/projects/p1/media/generate", headers=bearer(client, data_dir),
                           content=b'{"confirm":true,"model":"m","surface":"video","length":' + bad + b"}")
    assert response.status_code == 400
    assert error_envelope(response)["code"] == "invalid_request"


def test_unconfigured_audio_still_requires_confirmation(client, data_dir, monkeypatch):
    monkeypatch.delenv("AMR_API_KEY", raising=False)
    response = client.post("/v1/amr/audio", headers=bearer(client, data_dir),
                           json={"model": "speech-1", "confirm": 1})
    assert response.status_code == 409
    assert error_envelope(response)["code"] == "confirmation_required"


# --------------------------------------------------------------------------- paid gates


def test_image_generation_needs_explicit_confirmation(client: TestClient, data_dir: Path):
    headers = bearer(client, data_dir)
    body = {"model": "gpt-image-2", "prompt": "a test frame", "platform": "youtube"}

    response = client.post("/v1/amr/images", json=body, headers=headers)
    assert response.status_code == 409, response.text
    error = error_envelope(response)
    assert error["code"] == "confirmation_required"
    assert error["detail"]["model"] == "gpt-image-2"
    assert "estimate" in error["detail"]
    assert error["detail"]["kind"] in {"image", "amr.image"}


def test_budget_gate_blocks_a_confirmed_paid_submission(data_dir: Path, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setenv("AMR_API_KEY", "test-key-never-used")
    monkeypatch.setenv("AMR_BASE_URL", OFFLINE_URL + "/v1")
    monkeypatch.delenv("VIMEO_ACCESS_TOKEN", raising=False)
    app = create_app(data_dir, od_url=OFFLINE_URL, tls=False, paid_per_day=0)
    with TestClient(app) as client:
        headers = bearer(client, data_dir)
        response = client.post(
            "/v1/amr/images",
            json={"model": "gpt-image-2", "prompt": "a test frame", "platform": "youtube", "confirm": True},
            headers=headers,
        )
        assert response.status_code == 429, response.text
        error = error_envelope(response)
        assert error["code"] == "budget_exceeded"
        assert client.get("/v1/jobs", headers=headers).json()["items"] == []


def test_scrub_replaces_absolute_paths_but_not_bare_file_names():
    from opdgw import pipeline

    data_dir = Path("/srv/opdgw-data")
    metadata = data_dir / "assets" / "as_1" / "content"
    replacements = pipeline._path_replacements(data_dir, [(metadata, "vimeo-metadata.json")])
    scrubbed = pipeline._scrub(
        {
            "field": "Includes AI-generated content that appears real",
            "operatorStep": "Open Content and tick it",
            "input": str(metadata),
            "dir": str(data_dir),
        },
        replacements,
    )
    assert scrubbed["input"] == "vimeo-metadata.json"
    assert scrubbed["dir"] == "<data>"
    assert scrubbed["field"] == "Includes AI-generated content that appears real"
    assert scrubbed["operatorStep"] == "Open Content and tick it"
