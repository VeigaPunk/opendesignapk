"""What the Open Design proxy removes from daemon data before a phone sees it.

Host file paths, the daemon address and its credentials are dropped or replaced here, in JSON
bodies, event streams and error messages alike.
"""

from __future__ import annotations

import base64
import functools
import re
import urllib.parse
from typing import TYPE_CHECKING, Any

from .od_common import _CONTROL

if TYPE_CHECKING:
    from .od import OpenDesign

#: Daemon JSON fields that carry a host filesystem location; the value is dropped.
_PATH_KEYS = frozenset(
    {
        "basedir",
        "cwd",
        "eventslogpath",
        "fspath",
        "localpath",
        "resolveddir",
        "resolvedsource",
        "rootdir",
        "skillroot",
    }
)

#: Credential-bearing fields, matched on the normalized key, plus a suffix rule for
#: the camelCase forms (``accessToken``, ``clientSecret``, ``x-api-key``, …).
_SECRET_KEYS = frozenset(
    {
        "authorization",
        "bearer",
        "cookie",
        "cookies",
        "credential",
        "credentials",
        "tooltokenexpiresat",
    }
)
_SECRET_KEY_RE = re.compile(
    r"(?:apikey|secretkey|privatekey|accesskey|token|secret|password|passwd)$"
)

#: Absolute host paths: any value that contains one is redacted in place.
_HOST_PATH_RE = re.compile(
    r"(?<![\w./-])/(?:home|root|tmp|var|mnt|srv|opt|usr|etc|fast|Users)(?:/[\w.@%+-]+)+"
)

_REDACTED = "[redacted]"

#: Credential-shaped query parameters redacted inside projected URLs.
_URL_SECRET_PARAMS = frozenset(
    {
        "accesstoken",
        "apikey",
        "auth",
        "authorization",
        "code",
        "idtoken",
        "key",
        "password",
        "passwd",
        "refreshtoken",
        "secret",
        "sig",
        "signature",
        "state",
        "token",
    }
)

_NON_ALNUM_RE = re.compile(r"[^a-z0-9]")


def _normalized_key(key: str) -> str:
    lower = key.lower()
    if lower.isascii() and lower.isalnum():
        return lower
    return _NON_ALNUM_RE.sub("", lower)


#: How :func:`_scrub_value` treats an object member, decided by its key alone.
_KEEP, _DROP, _REDACT, _DONE_KEY, _BARE_KEY = range(5)
#: Longer keys are classified without being remembered, so the cache stays small.
_MAX_CACHED_KEY = 64


def _classify_key(raw_key: str) -> tuple[str, int]:
    key = _normalized_key(raw_key)
    if key in _PATH_KEYS:
        return key, _DROP
    if key in _SECRET_KEYS or _SECRET_KEY_RE.search(key):
        return key, _REDACT
    if key == "donekey":
        return key, _DONE_KEY
    return key, _BARE_KEY if key == "key" else _KEEP


#: Payloads repeat a small set of field names thousands of times.
_classify_cached_key = functools.lru_cache(maxsize=2048)(_classify_key)


def _is_secret_query_key(key: str) -> bool:
    normalized = _normalized_key(key)
    return normalized in _URL_SECRET_PARAMS or normalized.endswith(
        ("token", "secret", "password", "passwd", "apikey")
    )


def _scrub_url(value: Any) -> Any:
    """Drop URL userinfo and redact credential-shaped query values."""
    if not isinstance(value, str) or not value:
        return value
    if _CONTROL.search(value):
        return _REDACTED
    try:
        parts = urllib.parse.urlsplit(value)
        port = parts.port
    except ValueError:
        return _REDACTED
    if parts.scheme not in {"http", "https"} or not parts.netloc:
        return _REDACTED
    host = parts.hostname or ""
    if not host:
        return _REDACTED
    if ":" in host and not host.startswith("["):
        host = f"[{host}]"
    netloc = host + (f":{port}" if port is not None else "")
    query = parts.query
    if query:
        pairs = urllib.parse.parse_qsl(query, keep_blank_values=True)
        query = urllib.parse.urlencode(
            [
                (
                    key,
                    _REDACTED if _is_secret_query_key(key) else val,
                )
                for key, val in pairs
            ],
            safe="[]",
        )
    return urllib.parse.urlunsplit(
        (parts.scheme, netloc, parts.path, query, parts.fragment)
    )


@functools.lru_cache(maxsize=64)
def _host_url_pattern(host: str | None) -> re.Pattern[str] | None:
    """Match daemon-host URLs that expose the daemon's own API or static-file paths."""
    if not host:
        return None
    netloc = urllib.parse.urlsplit(host).netloc
    if not netloc:
        return None
    return re.compile(
        r"(?:https?://)?" + re.escape(netloc) + r"/(?:api|home)/[^\s\"'<>]*"
    )


def _basic_credential(token: str) -> str:
    """The ``Basic`` credential the gateway sends to the media-task wait route."""
    return base64.b64encode(f"open-design:{token}".encode()).decode()


def _token_secrets(token: str | None) -> tuple[str, ...]:
    """Exact credential strings the gateway sends upstream for this token."""
    return (_basic_credential(token), token) if token else ()


def _scrub_value(
    value: Any,
    url_pattern: re.Pattern[str] | None,
    secrets: tuple[str, ...] = (),
    *,
    preserve_paths: bool = False,
    content_fields: frozenset[str] = frozenset(),
) -> Any:
    """Scrub one JSON value; content fields keep path-like prose intact.

    ``preserve_paths`` skips the generic absolute-host-path rewrite for string
    values inside an explicitly content-bearing field (message content, events,
    text previews, file version contents) while still removing gateway
    credentials, daemon-host URLs, path keys and credential-shaped keys.
    """

    def scrub_text(text: str, keep_paths: bool) -> str:
        # Only the exact credentials the gateway sends: a pattern would also
        # rewrite ordinary design text such as "Basic layout".
        for secret in secrets:
            text = text.replace(secret, _REDACTED)
        # Both patterns need a slash, which most ids, labels and statuses do not have.
        if "/" not in text:
            return text
        if url_pattern is not None:
            text = url_pattern.sub(_REDACTED, text)
        return text if keep_paths else _HOST_PATH_RE.sub(_REDACTED, text)

    def walk(node: Any, keep_paths: bool) -> Any:
        if isinstance(node, str):
            return scrub_text(node, keep_paths)
        if isinstance(node, list):
            return [walk(item, keep_paths) for item in node]
        if not isinstance(node, dict):
            return node
        done_key_event = node.get("kind") == "done_key" or node.get("type") == "done_key"
        cleaned: dict[str, Any] = {}
        for raw_key, item in node.items():
            if not isinstance(raw_key, str):
                continue
            classify = _classify_cached_key if len(raw_key) <= _MAX_CACHED_KEY else _classify_key
            key, treatment = classify(raw_key)
            if treatment == _DROP:
                continue
            if treatment == _REDACT or (treatment == _BARE_KEY and done_key_event):
                cleaned[raw_key] = _REDACTED if isinstance(item, str) else None
            elif treatment == _DONE_KEY:
                if isinstance(item, dict):
                    nested = walk(item, keep_paths)
                    if "key" in nested:
                        nested["key"] = _REDACTED
                    cleaned[raw_key] = nested
                elif isinstance(item, str):
                    cleaned[raw_key] = _REDACTED
            else:
                cleaned[raw_key] = walk(item, keep_paths or key in content_fields)
        return cleaned

    return walk(value, preserve_paths)


_MESSAGE_CONTENT_KEYS = frozenset({"content", "events"})
_RESPONSE_CONTENT_KEYS: dict[str, frozenset[str]] = {
    "textPreview": frozenset({"text"}),
    "fileVersion": frozenset({"content"}),
    "saveMessage": _MESSAGE_CONTENT_KEYS,
}


def _scrub_od_payload(payload: Any, action: str, od: OpenDesign) -> Any:
    """Scrub a proxied response, keeping legitimate path-like prose in content fields."""
    content_fields = _RESPONSE_CONTENT_KEYS.get(action)
    if content_fields is None:
        return _scrub(payload, od.daemon_url, od._secrets)
    return _scrub_value(
        payload,
        _host_url_pattern(od.daemon_url),
        od._secrets,
        content_fields=content_fields,
    )


def _scrub(
    payload: Any, host: str | None = None, secrets: tuple[str, ...] = ()
) -> Any:
    """Strip host paths and credentials from one daemon JSON value.

    Ids, types, statuses, artifact names and relative file names are preserved;
    only the listed path keys, credential fields, ``done_key`` identities,
    absolute host paths / daemon-host URLs and the exact daemon credentials in
    ``secrets`` (see :func:`_token_secrets`) inside string values are removed or
    redacted.
    """
    return _scrub_value(payload, _host_url_pattern(host), secrets)


_AUTH_HEADER_RE = re.compile(r"\b(Bearer|Basic)\s+\S+", re.IGNORECASE)
_SECRET_ASSIGN_RE = re.compile(
    r"\b(token|api[_-]?key|secret|password)\b\s*[:=]\s*[^\s,;]+", re.IGNORECASE
)
_JSON_SECRET_RE = re.compile(r'("(?:key|token|secret)"\s*:\s*")[^"]+(")')
_FILE_URL_RE = re.compile(r"\bfile://[^\s\"']+", re.IGNORECASE)
_WIN_PATH_RE = re.compile(r"\b[A-Za-z]:\\[^\s\"']+")
_TILDE_PATH_RE = re.compile(r"~/[^\s\"']*")
_POSIX_PATH_RE = re.compile(r"/(?:[A-Za-z0-9._@%+~-]+/)+[A-Za-z0-9._@%+~-]*")


def _sanitize_message(
    message: str, token: str | None = None, host: str | None = None
) -> str:
    """Remove credentials, control characters and host paths from an error text."""
    text = _CONTROL.sub(" ", message)
    if token:
        text = text.replace(token, "[redacted]")
    text = _AUTH_HEADER_RE.sub(r"\1 [redacted]", text)
    text = _SECRET_ASSIGN_RE.sub(r"\1=[redacted]", text)
    text = _JSON_SECRET_RE.sub(r"\1[redacted]\2", text)
    text = _FILE_URL_RE.sub("[path]", text)
    text = _WIN_PATH_RE.sub("[path]", text)
    text = _TILDE_PATH_RE.sub("[path]", text)
    text = _POSIX_PATH_RE.sub("[path]", text)
    if host:
        pattern = _host_url_pattern(host)
        if pattern is not None:
            text = pattern.sub(_REDACTED, text)
    text = " ".join(text.split())
    if not text:
        return "Open Design request failed"
    return text[:200]
