"""TLS identity generation: private key permissions, fingerprint and reuse."""

from __future__ import annotations

import hashlib
import stat
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import serialization

from opdgw.auth import ensure_tls, read_tls_identity


def test_ensure_tls_writes_private_key_and_is_stable(tmp_path: Path) -> None:
    first = ensure_tls(tmp_path, host="192.168.1.10")

    assert first.cert_path.is_file()
    assert first.key_path.is_file()
    assert stat.S_IMODE(first.key_path.stat().st_mode) == 0o600
    assert stat.S_IMODE(first.cert_path.stat().st_mode) == 0o600
    assert len(first.fingerprint) == 64
    int(first.fingerprint, 16)

    certificate = x509.load_pem_x509_certificate(first.cert_path.read_bytes())
    expected = hashlib.sha256(
        certificate.public_bytes(serialization.Encoding.DER)
    ).hexdigest()
    assert first.fingerprint == expected

    private_key = serialization.load_pem_private_key(
        first.key_path.read_bytes(), password=None
    )
    assert private_key.public_key().public_numbers() == (
        certificate.public_key().public_numbers()
    )

    second = ensure_tls(tmp_path)
    assert second.fingerprint == first.fingerprint


def test_read_tls_identity_returns_none_without_files(tmp_path: Path) -> None:
    assert read_tls_identity(tmp_path) is None
