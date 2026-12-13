"""Refusals: every route needs a bearer, bodies are bounded, nothing escapes a root."""

from __future__ import annotations

import json
import re
from http.client import HTTPConnection

import pytest

from .live import auth_routes


@pytest.mark.parametrize(("method", "path"), auth_routes())
def test_requires_bearer_everywhere(gw, method, path):
    target = path.removeprefix("/v1")
    target = re.sub(r"\{[^}]+\}", "absent", target)
    detail = gw.error(method, target, 401, "unauthorized", public=True)
    assert detail is None or isinstance(detail, dict)


def test_oversized_and_malformed_bodies(gw):
    gw.error("POST", "/media/probe", 413, "payload_too_large", json={"assetId": "a" * (1 << 20)})
    gw.error("POST", "/media/probe", 400, "invalid_request",
             content=b"{not json", headers={"Content-Type": "application/json"})
    gw.error("POST", "/pair", 413, "payload_too_large", public=True,
             content=b'{"code":"' + b"0" * (1 << 20) + b'"}',
             headers={"Content-Type": "application/json"})


def test_unknown_routes_answer_the_envelope(gw):
    gw.error("GET", "/does-not-exist", 404, "not_found")
    gw.error("POST", "/does-not-exist", 404, "not_found")


def test_no_route_redirects_into_content(gw):
    """Like the app's client, this harness never follows a redirect."""
    response = gw.call("GET", "/status/")
    assert response.status_code in {307, 404}, response.status_code
    if response.status_code == 307:
        location = response.headers["location"]
        assert location.startswith("/v1/status") and "//" not in location.removeprefix("/")
    assert response.history == []


def test_path_traversal_never_reads_outside_the_store(gw):
    for path in (
        "/assets/..%2F..%2F..%2Fetc%2Fpasswd/content",
        "/assets/%2e%2e%2f%2e%2e%2fetc%2fpasswd",
        "/assets/%2e%2e%2fauth.json/content",
    ):
        escaped = gw.call("GET", path)
        assert escaped.status_code in {400, 404}, (path, escaped.status_code)
        assert b"root:" not in escaped.content and b"token" not in escaped.content.lower()
    bare = gw.call("GET", "/od/preview/not-a-scope/..%2F..%2Fetc%2Fpasswd", public=True)
    assert bare.status_code in {400, 401, 404} and b"root:" not in bare.content


def test_declared_upload_length_is_refused_before_spooling(gw):
    """The 4 GiB cap is enforced from the declaration, so nothing fills the disk."""
    url = gw.http.base_url
    connection = HTTPConnection(url.host, url.port or 80, timeout=10)
    try:
        connection.putrequest("POST", "/v1/assets")
        connection.putheader("Authorization", gw.headers["Authorization"])
        connection.putheader("Content-Type", "multipart/form-data; boundary=e2e")
        connection.putheader("Content-Length", str(5 << 30))
        connection.endheaders()
        response = connection.getresponse()
        assert response.status == 413, response.status
        assert json.load(response)["error"]["code"] == "payload_too_large"
    finally:
        connection.close()


def test_authorization_is_not_accepted_from_other_headers(gw):
    gw.error("GET", "/status", 401, "unauthorized", public=True,
             headers={"Authorization": "Bearer not-a-token"})
    gw.error("GET", "/status", 401, "unauthorized", public=True,
             headers={"X-Gateway-Token": gw.headers["Authorization"].removeprefix("Bearer ")})
    gw.error("GET", "/status", 401, "unauthorized", public=True,
             headers={"Cookie": "token=" + gw.headers["Authorization"].removeprefix("Bearer ")})
