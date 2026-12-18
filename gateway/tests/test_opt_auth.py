"""Focused checks for lazy cryptography imports and the split auth hot path."""

from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path

import pytest

# Allow `pytest` from the gateway directory without an installed editable package.
_SRC = Path(__file__).resolve().parents[1] / "src"
if _SRC.is_dir() and str(_SRC) not in sys.path:
    sys.path.insert(0, str(_SRC))

from opdgw.auth import Auth  # noqa: E402 - after the src bootstrap
from opdgw.errors import GatewayError  # noqa: E402 - after the src bootstrap


def persisted_last_seen(data_dir: Path, device_id: str) -> str:
    state = json.loads((data_dir / "auth.json").read_text(encoding="utf-8"))
    return next(
        device["lastSeenAt"]
        for device in state["devices"]
        if device["id"] == device_id
    )


def test_importing_auth_and_app_does_not_load_cryptography() -> None:
    env = os.environ.copy()
    existing = env.get("PYTHONPATH", "")
    env["PYTHONPATH"] = os.pathsep.join(
        [str(_SRC), *(part for part in existing.split(os.pathsep) if part)]
    )
    result = subprocess.run(
        [
            sys.executable,
            "-c",
            "import sys, opdgw.auth, opdgw.app; print('cryptography' in sys.modules)",
        ],
        env=env,
        capture_output=True,
        text=True,
        check=True,
    )
    assert result.stdout.strip() == "False", result.stderr


def test_verify_leaves_last_seen_for_touch_and_authorize_still_touches(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    stamps = ["2027-01-01T00:00:00.000Z"]
    monkeypatch.setattr("opdgw.auth.now", lambda: stamps[0])
    data_dir = tmp_path / "data"
    auth = Auth(data_dir)
    paired = auth.pair(auth.issue_code(), "watched phone")
    token = paired["token"]
    device_id = paired["deviceId"]
    created_stamp = stamps[0]
    assert persisted_last_seen(data_dir, device_id) == created_stamp

    stamps[0] = "2027-01-01T00:01:00.000Z"
    assert auth.verify(token) == device_id
    assert persisted_last_seen(data_dir, device_id) == created_stamp
    assert auth.touch_due(device_id) is True
    assert auth.touch_due("dev_missing") is False

    auth.touch(device_id)
    assert persisted_last_seen(data_dir, device_id) == stamps[0]
    assert auth.touch_due(device_id) is False

    stamps[0] = "2027-01-01T00:02:00.000Z"
    assert auth.authorize(token) == device_id
    assert persisted_last_seen(data_dir, device_id) == stamps[0]
    assert auth.touch_due(device_id) is False

    # A freshly paired device is not due until the interval has elapsed.
    fresh = auth.pair(auth.issue_code(), "fresh phone")
    assert auth.touch_due(fresh["deviceId"]) is False
    assert auth.verify(fresh["token"]) == fresh["deviceId"]
    assert auth.authorize(fresh["token"]) == fresh["deviceId"]
    assert persisted_last_seen(data_dir, fresh["deviceId"]) == stamps[0]

    # Revocation still rejects both entry points and reports no due touch.
    assert auth.revoke(device_id) is True
    with pytest.raises(GatewayError) as verify_error:
        auth.verify(token)
    assert verify_error.value.status == 401
    with pytest.raises(GatewayError) as authorize_error:
        auth.authorize(token)
    assert authorize_error.value.status == 401
    assert auth.touch_due(device_id) is False
