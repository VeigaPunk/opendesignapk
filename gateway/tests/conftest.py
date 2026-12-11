"""Shared fixtures: one gateway app per test, on a throwaway data directory."""

from __future__ import annotations

import warnings
from pathlib import Path

import pytest
from starlette.testclient import TestClient

warnings.filterwarnings("ignore", message="Using `httpx` with `starlette.testclient`")


@pytest.fixture
def data_dir(tmp_path: Path) -> Path:
    return tmp_path / "data"


@pytest.fixture
def make_app(data_dir: Path):
    from opdgw.app import create_app

    def factory(**kwargs):
        return create_app(data_dir, **kwargs)

    return factory


@pytest.fixture
def app(make_app):
    return make_app()


@pytest.fixture
def client(app):
    with TestClient(app) as test_client:
        yield test_client


@pytest.fixture
def auth(app):
    return app.state.auth


@pytest.fixture
def device(client, auth):
    """A paired device: ``{"token", "deviceId"}``."""
    response = client.post("/v1/pair", json={"code": auth.issue_code(), "deviceName": "Test phone"})
    assert response.status_code == 200, response.text
    return response.json()


@pytest.fixture
def headers(device):
    return {"Authorization": f"Bearer {device['token']}"}
