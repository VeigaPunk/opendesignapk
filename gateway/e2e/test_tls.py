"""A non-loopback bind serves TLS; pairing pins the leaf certificate it serves."""

from __future__ import annotations

import hashlib
import socket
import ssl

import httpx
import pytest

from .live import allocate_port, temporary_gateway


def served_leaf_fingerprint(port: int) -> str:
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    with socket.create_connection(("127.0.0.1", port), timeout=10) as sock, context.wrap_socket(sock) as tls:
        return hashlib.sha256(tls.getpeercert(binary_form=True)).hexdigest()


def test_self_signed_listener_pins_the_served_leaf(tmp_path):
    port = allocate_port()
    with temporary_gateway(tmp_path, port, tls=True) as client:
        fingerprint = served_leaf_fingerprint(port)
        # The CLI builds the QR from the certificate in the data directory; the
        # comparison proves it is byte for byte the certificate the listener serves.
        client.pair(fingerprint, cli=True)
        assert client.get("/health", public=True)["tls"] is True
        assert client.get("/status")["gateway"]["version"]

        with pytest.raises(httpx.HTTPError):
            httpx.get(f"http://127.0.0.1:{port}/v1/health", timeout=5, trust_env=False)

    # The identity is reused on restart rather than regenerated per launch.
    with temporary_gateway(tmp_path, port, tls=True) as restarted:
        assert served_leaf_fingerprint(port) == fingerprint
        assert restarted.get("/health", public=True)["tls"] is True
