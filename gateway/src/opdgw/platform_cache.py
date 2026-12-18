"""mtime-keyed cache for validated platform profiles shared by the gateway routes."""

from __future__ import annotations

import threading
from pathlib import Path
from typing import Any

from trndsttr_media.platforms import list_platforms as _list_platforms
from trndsttr_media.platforms import load_platform as _load_platform
from trndsttr_media.platforms import platforms_dir

_lock = threading.Lock()
_listings: dict[tuple[str, int], tuple[str, ...]] = {}
_profiles: dict[tuple[str, str, int, int], dict[str, Any]] = {}


def _resolve_directory(directory: Path | str | None) -> Path:
    base = Path(directory) if directory is not None else Path(platforms_dir())
    return base.resolve()


def cached_list_platforms(directory: Path | str | None = None) -> list[str]:
    """Return platform ids, caching the directory listing until its mtime changes."""
    resolved = _resolve_directory(directory)
    if not resolved.is_dir():
        return []
    try:
        stamp = resolved.stat().st_mtime_ns
    except OSError:
        return []
    key = (str(resolved), stamp)
    with _lock:
        cached = _listings.get(key)
    if cached is not None:
        return list(cached)
    listed = _list_platforms(resolved)
    try:
        after = resolved.stat().st_mtime_ns
    except OSError:
        return list(listed)
    if after == stamp:
        with _lock:
            for old in [item for item in _listings if item[0] == key[0] and item != key]:
                del _listings[old]
            _listings[key] = tuple(listed)
    return list(listed)


def cached_load_platform(platform_id: str, directory: Path | str | None = None) -> dict[str, Any]:
    """Return a validated profile, cached by directory, id, mtime and size.

    Failures are never cached, so a broken profile is re-read on every call. Callers must
    treat the returned mapping as read-only.
    """
    resolved = _resolve_directory(directory)
    path = resolved / f"{platform_id}.json"
    try:
        before_stat = path.stat()
    except (OSError, ValueError):
        before_stat = None
    before = (before_stat.st_mtime_ns, before_stat.st_size) if before_stat is not None else None
    if before is not None:
        key = (str(resolved), platform_id, before[0], before[1])
        with _lock:
            cached = _profiles.get(key)
        if cached is not None:
            return cached
    profile = _load_platform(platform_id, resolved)
    try:
        after_stat = path.stat()
    except (OSError, ValueError):
        after_stat = None
    after = (after_stat.st_mtime_ns, after_stat.st_size) if after_stat is not None else None
    if before is not None and after == before:
        key = (str(resolved), platform_id, after[0], after[1])
        with _lock:
            for old in [item for item in _profiles if item[:2] == key[:2] and item != key]:
                del _profiles[old]
            _profiles[key] = profile
    return profile
