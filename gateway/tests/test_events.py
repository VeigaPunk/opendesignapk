"""HTTP-level tests for the ``GET /v1/events`` stream.

The stream never ends on its own, so each test reads it on a helper thread,
acts while it is subscribed, then closes the job store, which ends every open
stream. Every wait is bounded: a regression fails the test instead of hanging it.
"""

from __future__ import annotations

import json
import threading
import time
from collections.abc import Callable

import pytest
from starlette.testclient import TestClient
from test_gateway import PNG_1X1

from opdgw import jobs as jobs_module


def _stream_while(client: TestClient, app, headers: dict, during: Callable[[], None]):
    """Hold one ``/v1/events`` request open while ``during`` runs; return its response."""
    jobs = app.state.jobs
    box: dict = {}

    def read() -> None:
        box["response"] = client.get("/v1/events", headers=headers)

    reader = threading.Thread(target=read, daemon=True)
    reader.start()
    deadline = time.monotonic() + 5
    while not jobs._subscribers:
        assert reader.is_alive(), box.get("response")
        assert time.monotonic() < deadline, "the event stream never subscribed"
        time.sleep(0.01)
    during()
    jobs.close()
    reader.join(timeout=5)
    assert not reader.is_alive(), "the event stream did not end when the store closed"
    return box["response"]


def _frames(text: str) -> list[str]:
    return [frame for frame in text.split("\n\n") if frame]


def _events(text: str, name: str) -> list[dict]:
    prefix = f"event: {name}\ndata: "
    return [json.loads(frame[len(prefix):]) for frame in _frames(text) if frame.startswith(prefix)]


def _upload(client: TestClient, headers: dict, name: str) -> dict:
    response = client.post("/v1/assets", files={"file": (name, PNG_1X1)}, headers=headers)
    assert response.status_code == 201, response.text
    return response.json()


def test_events_open_with_retry_and_ping_then_carry_asset_events(
    client: TestClient, app, headers: dict, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(jobs_module, "PING_SECONDS", 0.05)
    uploaded: list[dict] = []

    def during() -> None:
        time.sleep(0.3)
        uploaded.append(_upload(client, headers, "live.png"))

    response = _stream_while(client, app, headers, during)
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/event-stream")
    assert "no-cache" in response.headers["cache-control"]
    frames = _frames(response.text)
    assert frames[:2] == ["retry: 3000", "event: ping\ndata: {}"]
    assert frames.count("event: ping\ndata: {}") >= 3
    assets = _events(response.text, "asset")
    assert [asset["id"] for asset in assets] == [uploaded[0]["id"]]
    assert assets[0]["name"] == "live.png"
    # The contract carries no durable cursor: no frame may claim an event id.
    assert not any(line.startswith("id:") for line in response.text.splitlines())


def test_reconnect_with_last_event_id_gets_live_events_only(
    client: TestClient, app, headers: dict
):
    missed = _upload(client, headers, "missed.png")
    live: list[dict] = []

    def during() -> None:
        live.append(_upload(client, headers, "live.png"))

    response = _stream_while(client, app, {**headers, "Last-Event-ID": "12345"}, during)
    assert response.status_code == 200
    assert _frames(response.text)[:2] == ["retry: 3000", "event: ping\ndata: {}"]
    ids = [asset["id"] for asset in _events(response.text, "asset")]
    assert ids == [live[0]["id"]]
    assert missed["id"] not in response.text


@pytest.mark.parametrize("authorization", [None, "Bearer not-a-device-token", "Basic Zm9vOmJhcg=="])
def test_events_require_a_paired_bearer(client: TestClient, app, authorization: str | None):
    headers = {} if authorization is None else {"Authorization": authorization}
    response = client.get("/v1/events", headers=headers)
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"
    assert not app.state.jobs._subscribers
