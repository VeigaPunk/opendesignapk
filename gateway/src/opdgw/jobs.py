"""Background jobs, the job index and the server-sent event stream.

``Jobs`` runs synchronous work on a small thread pool, keeps the public ``Job`` DTO index
in the gateway database, enforces the paid submission cap and fans ``job``/``asset``
events out to ``GET /v1/events`` clients. Work never runs on the event loop.
"""

from __future__ import annotations

import asyncio
import base64
import binascii
import json
import logging
import math
import os
import re
import shutil
import sqlite3
import threading
import uuid
from collections.abc import Awaitable, Callable
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from starlette.requests import Request
from starlette.responses import JSONResponse, Response, StreamingResponse
from starlette.routing import Route

from .errors import GatewayError, now, page

logger = logging.getLogger(__name__)

STATUSES = frozenset({"queued", "running", "succeeded", "failed", "canceled"})
TERMINAL_STATUSES = frozenset({"succeeded", "failed", "canceled"})
PAID_KINDS = frozenset({"amr.image", "amr.video", "amr.audio", "od.media"})

PING_SECONDS = 15.0
SSE_QUEUE_SIZE = 128
MAX_SSE_CLIENTS = 64
DEFAULT_WORKERS = 4

_MAX_INPUT_DEPTH = 8
_MAX_INPUT_ITEMS = 64
_MAX_INPUT_KEYS = 128
_MAX_INPUT_STRING = 16_384
_MAX_ERROR_STRING = 1_000

_JOB_KIND_RE = re.compile(r"^[a-z][a-z0-9]*(?:\.[a-z0-9]+)*$")
_EVENT_NAME_RE = re.compile(r"^[a-z][a-z0-9_.-]{0,31}$")
_ERROR_CODE_RE = re.compile(r"^[a-z][a-z0-9_]{0,63}$")
_CONTROL_RE = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
_SECRET_KEY_RE = re.compile(r"(?:apikey|secretkey|privatekey|accesskey|token|secret|password|passwd)$")
_PATH_RE = re.compile(
    r"(?<![\w./-])/(?:home|root|tmp|var|mnt|srv|opt|usr|etc|fast|Users)(?:/[\w.@%+-]+)+"
)
_SECRET_KEYS = frozenset(
    {
        "apikey",
        "authorization",
        "bearer",
        "cookie",
        "cookies",
        "credential",
        "credentials",
        "accesskeyid",
        "secretaccesskey",
    }
)

_SSE_HEADERS = {
    "Cache-Control": "no-cache, no-store",
    "Connection": "keep-alive",
    "X-Accel-Buffering": "no",
    "X-Content-Type-Options": "nosniff",
}

_SCHEMA = """
CREATE TABLE IF NOT EXISTS jobs (
    id TEXT PRIMARY KEY,
    kind TEXT NOT NULL,
    status TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    progress_json TEXT,
    input_json TEXT NOT NULL DEFAULT '{}',
    result_json TEXT,
    error_json TEXT,
    asset_ids_json TEXT NOT NULL DEFAULT '[]',
    provider_task_id TEXT
);
CREATE INDEX IF NOT EXISTS jobs_created_idx ON jobs(created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS jobs_kind_idx ON jobs(kind, created_at DESC);
CREATE INDEX IF NOT EXISTS jobs_status_idx ON jobs(status, created_at DESC);
CREATE TABLE IF NOT EXISTS paid_ledger (
    day TEXT PRIMARY KEY,
    used INTEGER NOT NULL DEFAULT 0
);
"""

_DROP = object()


def _utc_day() -> str:
    return datetime.now(UTC).strftime("%Y-%m-%d")


def _clean_text(value: str, limit: int) -> str:
    value = value.replace("\r\n", "\n").replace("\r", "\n")
    value = _CONTROL_RE.sub("", value)
    if len(value) > limit:
        value = value[: max(0, limit - 1)] + "…"
    return value


def _scrub_paths(value: str) -> str:
    return _PATH_RE.sub("[path]", value)


def _is_secret_key(key: str) -> bool:
    normalized = re.sub(r"[^a-z0-9]", "", key.lower())
    if not normalized:
        return True
    if normalized in _SECRET_KEYS:
        return True
    return _SECRET_KEY_RE.search(normalized) is not None


def _sanitize_value(value: Any, depth: int) -> Any:
    if depth > _MAX_INPUT_DEPTH:
        return _DROP
    if value is None or isinstance(value, bool):
        return value
    if isinstance(value, int):
        return value
    if isinstance(value, float):
        return value if math.isfinite(value) else None
    if isinstance(value, str):
        return _clean_text(value, _MAX_INPUT_STRING)
    if isinstance(value, (list, tuple)):
        items: list[Any] = []
        for item in value[:_MAX_INPUT_ITEMS]:
            cleaned = _sanitize_value(item, depth + 1)
            if cleaned is not _DROP:
                items.append(cleaned)
        return items
    if isinstance(value, dict):
        return _sanitize_dict(value, depth + 1)
    return _DROP


def _sanitize_dict(data: dict, depth: int) -> dict:
    if depth > _MAX_INPUT_DEPTH:
        return {}
    cleaned: dict[str, Any] = {}
    for raw_key, value in data.items():
        if not isinstance(raw_key, str):
            continue
        key = _clean_text(raw_key, 64).strip()
        if not key or _is_secret_key(key):
            continue
        if len(cleaned) >= _MAX_INPUT_KEYS:
            break
        item = _sanitize_value(value, depth + 1)
        if item is not _DROP:
            cleaned[key] = item
    return cleaned


def sanitize_input(data: Any) -> dict:
    """Return a JSON-safe copy of a job request with credentials and excess size removed."""
    if not isinstance(data, dict):
        return {}
    return _sanitize_dict(data, 0)


def _scrub_paths_in(value: Any) -> Any:
    if isinstance(value, str):
        return _scrub_paths(value)
    if isinstance(value, list):
        return [_scrub_paths_in(item) for item in value]
    if isinstance(value, dict):
        return {key: _scrub_paths_in(item) for key, item in value.items()}
    return value


def _clean_error(body: Any) -> dict:
    if not isinstance(body, dict):
        return {"code": "internal", "message": "job failed", "retryable": False}
    code = body.get("code")
    if not isinstance(code, str) or _ERROR_CODE_RE.fullmatch(code) is None:
        code = "internal"
    message = body.get("message")
    if not isinstance(message, str) or not message.strip():
        message = "job failed"
    else:
        message = _scrub_paths(_clean_text(message, _MAX_ERROR_STRING))
    cleaned = {"code": code, "message": message, "retryable": bool(body.get("retryable"))}
    detail = body.get("detail")
    if isinstance(detail, dict):
        cleaned["detail"] = _scrub_paths_in(_sanitize_dict(detail, 0))
    return cleaned


def _check_json(value: Any, depth: int = 0) -> None:
    if depth > 64:
        raise ValueError("result nesting is too deep")
    if value is None or isinstance(value, (str, bool, int)):
        return
    if isinstance(value, float):
        if not math.isfinite(value):
            raise ValueError("result contains a non-finite number")
        return
    if isinstance(value, (list, tuple)):
        for item in value:
            _check_json(item, depth + 1)
        return
    if isinstance(value, dict):
        for key, item in value.items():
            if not isinstance(key, str):
                raise ValueError("result contains a non-string key")
            _check_json(item, depth + 1)
        return
    raise ValueError("result contains an unsupported value")


def _json_text(value: Any) -> str | None:
    if value is None:
        return None
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)


def _loads(text: Any, default: Any = None) -> Any:
    if text is None:
        return default
    try:
        return json.loads(text)
    except (TypeError, ValueError):
        return default


def _encode_cursor(created_at: str, job_id: str) -> str:
    raw = json.dumps({"t": created_at, "id": job_id}, separators=(",", ":")).encode("utf-8")
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def _decode_cursor(cursor: str) -> tuple[str, str]:
    if not isinstance(cursor, str) or not cursor or len(cursor) > 512:
        raise GatewayError("invalid_request", "invalid cursor")
    try:
        raw = base64.urlsafe_b64decode(cursor + "=" * (-len(cursor) % 4))
        payload = json.loads(raw)
    except (binascii.Error, ValueError, UnicodeDecodeError):
        raise GatewayError("invalid_request", "invalid cursor") from None
    if not isinstance(payload, dict):
        raise GatewayError("invalid_request", "invalid cursor")
    created_at = payload.get("t")
    job_id = payload.get("id")
    if not isinstance(created_at, str) or not isinstance(job_id, str):
        raise GatewayError("invalid_request", "invalid cursor")
    if not created_at or not job_id or len(job_id) > 128:
        raise GatewayError("invalid_request", "invalid cursor")
    return created_at, job_id


def _interruption(kind: str, reason: str) -> dict:
    paid = kind in PAID_KINDS
    message = f"gateway {reason} before the job finished"
    if paid:
        message += "; the provider task may still finish and incur charges"
    return {"code": "internal", "message": message, "retryable": not paid}


def _row_to_dto(row: sqlite3.Row) -> dict:
    return {
        "id": row["id"],
        "kind": row["kind"],
        "status": row["status"],
        "createdAt": row["created_at"],
        "updatedAt": row["updated_at"],
        "progress": _loads(row["progress_json"]),
        "input": _loads(row["input_json"], {}),
        "result": _loads(row["result_json"]),
        "error": _loads(row["error_json"]),
        "assetIds": _loads(row["asset_ids_json"], []),
        "providerTaskId": row["provider_task_id"],
    }


class Job:
    """The handle a work function uses to report progress, assets and provider state."""

    def __init__(
        self,
        jobs: Jobs,
        job_id: str,
        kind: str,
        created_at: str,
        input_data: dict,
        directory: Path,
        provider_task_id: str | None = None,
    ) -> None:
        self._jobs = jobs
        self.id = job_id
        self.kind = kind
        self.directory = directory
        self._input = input_data
        self._created_at = created_at
        self._updated_at = created_at
        self._status = "queued"
        self._progress: dict | None = None
        self._result: dict | None = None
        self._error: dict | None = None
        self._asset_ids: list[str] = []
        self._provider_task_id = provider_task_id
        self._waiting: asyncio.Task | None = None
        self._cancel = threading.Event()
        self._lock = threading.Lock()

    @property
    def input(self) -> dict:
        """The sanitized request body, for work that wants to echo its input."""
        return self._input

    def dto(self) -> dict:
        with self._lock:
            return self._dto_locked()

    def cancelled(self) -> bool:
        with self._lock:
            return self._status == "canceled" or self._cancel.is_set()

    async def wait_for_provider(self, wait: Callable[[], Awaitable[dict]]) -> dict:
        """Interrupt an in-flight long poll on cancel, without canceling the provider."""
        with self._lock:
            if self._cancel.is_set():
                return {}
            self._waiting = asyncio.current_task()
        try:
            return await wait()
        except asyncio.CancelledError:
            if not self._cancel.is_set():
                raise
            return {}
        finally:
            with self._lock:
                self._waiting = None

    def _stop_locked(self) -> None:
        self._cancel.set()
        if self._waiting:
            self._waiting.get_loop().call_soon_threadsafe(self._waiting.cancel)

    def progress(self, phase: str, fraction: float | None = None) -> None:
        if not isinstance(phase, str) or not phase.strip():
            raise GatewayError("invalid_request", "progress phase must be a non-empty string")
        phase = _clean_text(phase.strip(), 64) or "working"
        if fraction is not None:
            if isinstance(fraction, bool) or not isinstance(fraction, (int, float)):
                fraction = None
            else:
                fraction = float(fraction)
                fraction = min(1.0, max(0.0, fraction)) if math.isfinite(fraction) else None
        with self._lock:
            if self._status in TERMINAL_STATUSES:
                return
            next_progress = {"phase": phase, "fraction": fraction}
            if self._progress == next_progress:
                return
            self._progress = next_progress
            self._updated_at = now()
            self._publish_locked(self._dto_locked())

    def provider(self, task_id: str) -> None:
        if not isinstance(task_id, str):
            raise GatewayError("invalid_request", "provider task id must be a string")
        task_id = _clean_text(task_id.strip(), 256)
        with self._lock:
            if self._status in TERMINAL_STATUSES:
                return
            if not task_id:
                raise GatewayError("invalid_request", "provider task id must not be empty")
            if self._provider_task_id == task_id:
                return
            self._provider_task_id = task_id
            self._updated_at = now()
            self._publish_locked(self._dto_locked())

    def attach(self, asset_id: str) -> None:
        if not isinstance(asset_id, str):
            raise GatewayError("invalid_request", "asset id must be a string")
        asset_id = _clean_text(asset_id.strip(), 128)
        with self._lock:
            if self._status in TERMINAL_STATUSES:
                return
            if not asset_id:
                raise GatewayError("invalid_request", "asset id must not be empty")
            if asset_id in self._asset_ids:
                return
            if len(self._asset_ids) >= 64:
                raise GatewayError("invalid_request", "too many assets attached to one job")
            self._asset_ids.append(asset_id)
            self._updated_at = now()
            self._publish_locked(self._dto_locked())

    def _dto_locked(self) -> dict:
        return {
            "id": self.id,
            "kind": self.kind,
            "status": self._status,
            "createdAt": self._created_at,
            "updatedAt": self._updated_at,
            "progress": dict(self._progress) if self._progress is not None else None,
            "input": self._input,
            "result": self._result,
            "error": self._error,
            "assetIds": list(self._asset_ids),
            "providerTaskId": self._provider_task_id,
        }

    def _publish_locked(self, dto: dict) -> None:
        self._jobs._write_dto(dto)
        self._jobs.emit("job", dto)

    def _begin(self) -> bool:
        with self._lock:
            if self._status != "queued":
                return False
            self._status = "running"
            self._updated_at = now()
            self._publish_locked(self._dto_locked())
            return True

    def _succeed(self, result: dict) -> None:
        with self._lock:
            if self._status in TERMINAL_STATUSES:
                return
            self._status = "succeeded"
            self._result = result
            self._progress = None
            self._updated_at = now()
            self._publish_locked(self._dto_locked())

    def _fail(self, body: Any) -> None:
        with self._lock:
            if self._status in TERMINAL_STATUSES:
                return
            self._status = "failed"
            self._error = _clean_error(body)
            self._progress = None
            self._updated_at = now()
            self._publish_locked(self._dto_locked())

    def _interrupt(self) -> None:
        with self._lock:
            if self._status in TERMINAL_STATUSES:
                return
            self._stop_locked()
            self._status = "failed"
            self._error = _interruption(self.kind, "stopped")
            self._progress = None
            self._updated_at = now()
            self._publish_locked(self._dto_locked())

    def _request_cancel(self) -> dict:
        with self._lock:
            if self._status in TERMINAL_STATUSES:
                return self._dto_locked()
            self._stop_locked()
            self._status = "canceled"
            self._result = {
                "cancelNote": "Gateway stopped waiting. Any provider task was not canceled and may incur charges.",
                "providerCanceled": False,
            }
            self._progress = None
            self._updated_at = now()
            dto = self._dto_locked()
            self._publish_locked(dto)
            return dto


class Jobs:
    """Persistent job index, thread pool and bounded event fanout for one data directory."""

    def __init__(self, data_dir: Path, paid_per_day: int = 20, *, max_workers: int = DEFAULT_WORKERS) -> None:
        self.data_dir = Path(data_dir)
        self._jobs_root = self.data_dir / "jobs"
        self._jobs_root.mkdir(parents=True, exist_ok=True, mode=0o700)
        if self._jobs_root.is_symlink():
            raise ValueError("job storage must not be a symlink")
        self._paid_per_day = max(0, int(paid_per_day))
        self._lock = threading.RLock()
        self._active: dict[str, Job] = {}
        self._subscribers: dict[asyncio.Queue, asyncio.AbstractEventLoop] = {}
        self._closing = False
        self._closed = False

        db_path = self.data_dir / "gateway.db"
        try:
            fd = os.open(db_path, os.O_RDWR | os.O_CREAT | os.O_EXCL, 0o600)
        except FileExistsError:
            pass
        except OSError:
            logger.warning("could not pre-create the gateway database")
        else:
            os.close(fd)

        self._conn = sqlite3.connect(
            str(db_path), timeout=15.0, check_same_thread=False, isolation_level=None
        )
        self._conn.row_factory = sqlite3.Row
        try:
            self._conn.execute("PRAGMA journal_mode=WAL")
            self._conn.execute("PRAGMA synchronous=NORMAL")
            self._conn.execute("PRAGMA busy_timeout=15000")
            self._conn.executescript(_SCHEMA)
        except sqlite3.Error:
            self._conn.close()
            raise
        self._recover()
        self._executor = ThreadPoolExecutor(
            max_workers=max(1, int(max_workers)), thread_name_prefix="opdgw-job"
        )

    # -- public API -----------------------------------------------------

    def budget(self) -> dict:
        with self._lock:
            used = 0
            if not self._closed:
                row = self._conn.execute(
                    "SELECT used FROM paid_ledger WHERE day = ?", (_utc_day(),)
                ).fetchone()
                used = int(row["used"]) if row is not None else 0
        return {"paidPerDay": self._paid_per_day, "usedToday": used}

    def submit(self, kind: str, data: dict, work: Callable[[Job], dict]) -> dict:
        """Index a job and run ``work`` on the pool; returns the current Job DTO at once."""
        return self._submit(kind, data, work, provider_task_id=None)

    async def submit_remote(
        self,
        kind: str,
        data: dict,
        dispatch: Callable[[], Awaitable[str]],
        work: Callable[[Job, str], dict],
    ) -> dict:
        """Reserve before the paid call; persist its receipt before starting the waiter."""
        day = _utc_day()
        with self._lock:
            self._ensure_open()
            self._charge(day)
        try:
            task_id = await dispatch()
        except GatewayError as exc:
            # Refund definitive refusals only. A timeout or malformed receipt can
            # conceal a successful submission; never spend that slot twice.
            if 400 <= exc.status < 500 or exc.code in ("auth_failed", "not_configured"):
                with self._lock:
                    self._conn.execute("UPDATE paid_ledger SET used = used - 1 WHERE day = ?", (day,))
            raise
        return self._submit(kind, data, lambda job: work(job, task_id), provider_task_id=task_id)

    def _submit(
        self, kind: str, data: dict, work: Callable[[Job], dict], *, provider_task_id: str | None
    ) -> dict:
        self._ensure_open()
        if not isinstance(kind, str) or len(kind) > 64 or _JOB_KIND_RE.fullmatch(kind) is None:
            raise GatewayError("invalid_request", "invalid job kind")
        if not isinstance(data, dict):
            raise GatewayError("invalid_request", "job input must be an object")
        if not callable(work):
            raise GatewayError("internal", "job work must be callable")

        job_id = uuid.uuid4().hex
        created_at = now()
        job_input = sanitize_input(data)
        directory = self._jobs_root / job_id
        paid = kind in PAID_KINDS and provider_task_id is None
        day = _utc_day()

        with self._lock:
            if self._closing or self._closed:
                raise GatewayError("internal", "gateway is shutting down", retryable=True)
            try:
                directory.mkdir(parents=False, exist_ok=False, mode=0o700)
            except OSError:
                raise GatewayError(
                    "internal", "could not create the job workspace", retryable=True
                ) from None
            job = Job(self, job_id, kind, created_at, job_input, directory, provider_task_id)
            dto = job.dto()
            try:
                self._insert_submission(dto, paid=paid, day=day)
            except GatewayError:
                shutil.rmtree(directory, ignore_errors=True)
                raise
            except sqlite3.Error:
                shutil.rmtree(directory, ignore_errors=True)
                logger.warning("job %s could not be recorded", job_id)
                raise GatewayError("internal", "could not record the job", retryable=True) from None
            self._active[job_id] = job
            try:
                self._executor.submit(self._run, job, work)
            except RuntimeError:
                self._active.pop(job_id, None)
                job._fail(
                    {"code": "internal", "message": "gateway is shutting down", "retryable": True}
                )
                shutil.rmtree(directory, ignore_errors=True)
                raise GatewayError("internal", "gateway is shutting down", retryable=True) from None
        return job.dto()

    def get(self, job_id: str) -> dict:
        self._ensure_open()
        if not isinstance(job_id, str) or not job_id or len(job_id) > 128:
            raise GatewayError("not_found", "job not found")
        with self._lock:
            row = self._conn.execute("SELECT * FROM jobs WHERE id = ?", (job_id,)).fetchone()
        if row is None:
            raise GatewayError("not_found", "job not found")
        return _row_to_dto(row)

    def list(
        self,
        *,
        kind: str | None = None,
        status: str | None = None,
        limit: int = 50,
        cursor: str | None = None,
    ) -> dict:
        self._ensure_open()
        if kind is not None:
            if not isinstance(kind, str) or len(kind) > 64:
                raise GatewayError("invalid_request", "invalid kind filter")
            kind = kind.strip() or None
        if status is not None:
            if status not in STATUSES:
                raise GatewayError("invalid_request", "invalid status filter")
        try:
            limit = int(limit)
        except (TypeError, ValueError):
            raise GatewayError("invalid_request", "invalid limit") from None
        limit = max(1, min(200, limit))

        clauses: list[str] = []
        args: list[Any] = []
        if kind is not None:
            clauses.append("kind = ?")
            args.append(kind)
        if status is not None:
            clauses.append("status = ?")
            args.append(status)
        if cursor:
            created_at, job_id = _decode_cursor(cursor)
            clauses.append("(created_at < ? OR (created_at = ? AND id < ?))")
            args.extend((created_at, created_at, job_id))
        sql = "SELECT * FROM jobs"
        if clauses:
            sql += " WHERE " + " AND ".join(clauses)
        sql += " ORDER BY created_at DESC, id DESC LIMIT ?"
        args.append(limit + 1)

        with self._lock:
            rows = self._conn.execute(sql, args).fetchall()
        items = [_row_to_dto(row) for row in rows[:limit]]
        next_cursor = None
        if len(rows) > limit:
            last = rows[limit - 1]
            next_cursor = _encode_cursor(last["created_at"], last["id"])
        return {"items": items, "nextCursor": next_cursor}

    def cancel(self, job_id: str) -> dict:
        """Signal a job to stop. A provider task is never claimed as cancelled."""
        self._ensure_open()
        if not isinstance(job_id, str) or not job_id or len(job_id) > 128:
            raise GatewayError("not_found", "job not found")
        with self._lock:
            job = self._active.get(job_id)
            row = self._conn.execute("SELECT * FROM jobs WHERE id = ?", (job_id,)).fetchone()
        if job is not None:
            return job._request_cancel()
        if row is None:
            raise GatewayError("not_found", "job not found")
        dto = _row_to_dto(row)
        if dto["status"] in TERMINAL_STATUSES:
            return dto
        with self._lock:
            self._conn.execute(
                "UPDATE jobs SET status = 'canceled', updated_at = ? "
                "WHERE id = ? AND status NOT IN ('succeeded', 'failed', 'canceled')",
                (now(), job_id),
            )
            row = self._conn.execute("SELECT * FROM jobs WHERE id = ?", (job_id,)).fetchone()
        dto = _row_to_dto(row) if row is not None else dto
        self.emit("job", dto)
        return dto

    def close(self) -> None:
        """Stop accepting work, settle queued/running jobs and close the database."""
        with self._lock:
            if self._closed:
                return
            self._closing = True
            active = list(self._active.values())
        for job in active:
            job._interrupt()
        with self._lock:
            if self._closed:
                return
            self._closed = True
            try:
                self._fail_unfinished("stopped")
            except sqlite3.Error:
                pass
            try:
                self._conn.close()
            except sqlite3.Error:
                pass
            self._active.clear()
            subscribers = list(self._subscribers.items())
            self._subscribers.clear()
        try:
            self._executor.shutdown(wait=False, cancel_futures=True)
        except Exception:
            logger.warning("job pool did not shut down cleanly")
        for queue, loop in subscribers:
            try:
                loop.call_soon_threadsafe(self._deliver, queue, None)
            except RuntimeError:
                pass

    # -- events ---------------------------------------------------------

    def emit(self, event: str, dto: dict) -> None:
        """Publish an event to every stream. Safe to call from worker threads."""
        if not isinstance(event, str) or _EVENT_NAME_RE.fullmatch(event) is None:
            return
        if not isinstance(dto, dict):
            return
        with self._lock:
            if self._closed:
                return
            subscribers = list(self._subscribers.items())
        if not subscribers:
            return
        try:
            data = json.dumps(dto, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        except (TypeError, ValueError):
            logger.warning("dropped a non-serializable %s event", event)
            return
        chunk = f"event: {event}\ndata: {data}\n\n"
        for queue, loop in subscribers:
            try:
                loop.call_soon_threadsafe(self._deliver, queue, chunk)
            except RuntimeError:
                pass

    def open_stream(self) -> asyncio.Queue:
        """Create a bounded subscriber queue; call on the event loop thread."""
        queue: asyncio.Queue = asyncio.Queue(maxsize=SSE_QUEUE_SIZE)
        loop = asyncio.get_running_loop()
        with self._lock:
            if self._closed or self._closing:
                raise GatewayError("internal", "gateway is shutting down", retryable=True)
            if len(self._subscribers) >= MAX_SSE_CLIENTS:
                raise GatewayError("rate_limited", "too many event streams", retryable=True)
            self._subscribers[queue] = loop
        return queue

    async def stream(self, queue: asyncio.Queue | None = None):
        """Yield SSE chunks for a subscriber queue, pinging after every idle interval."""
        if queue is None:
            queue = self.open_stream()
        loop = asyncio.get_running_loop()
        try:
            yield "retry: 3000\n\n"
            yield "event: ping\ndata: {}\n\n"
            deadline = loop.time() + PING_SECONDS
            while True:
                remaining = max(0.0, deadline - loop.time())
                try:
                    async with asyncio.timeout(remaining):
                        chunk = await queue.get()
                except TimeoutError:
                    yield "event: ping\ndata: {}\n\n"
                    deadline = loop.time() + PING_SECONDS
                    continue
                if chunk is None:
                    return
                yield chunk
                if loop.time() >= deadline:
                    yield "event: ping\ndata: {}\n\n"
                    deadline = loop.time() + PING_SECONDS
        finally:
            with self._lock:
                self._subscribers.pop(queue, None)

    # -- internals ------------------------------------------------------

    def _ensure_open(self) -> None:
        if self._closing or self._closed:
            raise GatewayError("internal", "gateway is shutting down", retryable=True)

    def _charge(self, day: str) -> None:
        # One atomic statement, shared by up-front reservations and local submissions.
        if self._paid_per_day > 0 and self._conn.execute(
            "INSERT INTO paid_ledger (day, used) VALUES (?, 1) "
            "ON CONFLICT(day) DO UPDATE SET used = used + 1 WHERE used < ?",
            (day, self._paid_per_day),
        ).rowcount:
            return
        raise GatewayError(
            "budget_exceeded", "the daily paid generation limit is reached", detail=self.budget()
        )

    def _insert_submission(self, dto: dict, *, paid: bool, day: str) -> None:
        cursor = self._conn.cursor()
        try:
            cursor.execute("BEGIN IMMEDIATE")
            if paid:
                self._charge(day)
            cursor.execute(
                "INSERT INTO jobs ("
                "id, kind, status, created_at, updated_at, progress_json, input_json, "
                "result_json, error_json, asset_ids_json, provider_task_id"
                ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (
                    dto["id"],
                    dto["kind"],
                    dto["status"],
                    dto["createdAt"],
                    dto["updatedAt"],
                    _json_text(dto["progress"]),
                    _json_text(dto["input"]),
                    _json_text(dto["result"]),
                    _json_text(dto["error"]),
                    json.dumps(dto["assetIds"], separators=(",", ":")),
                    dto["providerTaskId"],
                ),
            )
            cursor.execute("COMMIT")
        except BaseException:
            try:
                cursor.execute("ROLLBACK")
            except sqlite3.Error:
                pass
            raise

    def _write_dto(self, dto: dict) -> None:
        with self._lock:
            if self._closed:
                return
            try:
                self._conn.execute(
                    "UPDATE jobs SET status = ?, updated_at = ?, progress_json = ?, "
                    "result_json = ?, error_json = ?, asset_ids_json = ?, provider_task_id = ? "
                    "WHERE id = ?",
                    (
                        dto["status"],
                        dto["updatedAt"],
                        _json_text(dto["progress"]),
                        _json_text(dto["result"]),
                        _json_text(dto["error"]),
                        json.dumps(dto["assetIds"], separators=(",", ":")),
                        dto["providerTaskId"],
                        dto["id"],
                    ),
                )
            except (sqlite3.Error, TypeError, ValueError):
                logger.warning("job %s could not be persisted", dto.get("id"))

    def _run(self, job: Job, work: Callable[[Job], dict]) -> None:
        try:
            if not job._begin():
                return
            try:
                result = work(job)
            except GatewayError as exc:
                job._fail(exc.body)
            except Exception as exc:  # noqa: BLE001 - the job envelope must not leak tracebacks
                logger.warning("job %s failed with %s", job.id, type(exc).__name__)
                job._fail(
                    {"code": "internal", "message": "job failed unexpectedly", "retryable": True}
                )
            else:
                if result is None:
                    result = {}
                if not isinstance(result, dict):
                    job._fail(
                        {
                            "code": "internal",
                            "message": "job returned an invalid result",
                            "retryable": True,
                        }
                    )
                else:
                    try:
                        _check_json(result)
                    except ValueError:
                        job._fail(
                            {
                                "code": "internal",
                                "message": "job returned an invalid result",
                                "retryable": True,
                            }
                        )
                    else:
                        job._succeed(result)
        finally:
            shutil.rmtree(job.directory, ignore_errors=True)
            with self._lock:
                self._active.pop(job.id, None)

    def _fail_unfinished(self, reason: str) -> None:
        unfinished = self._conn.execute(
            "SELECT DISTINCT kind FROM jobs WHERE status IN ('queued', 'running')"
        ).fetchall()
        for row in unfinished:
            kind = row["kind"]
            self._conn.execute(
                "UPDATE jobs SET status = 'failed', progress_json = NULL, updated_at = ?, error_json = ? "
                "WHERE kind = ? AND status IN ('queued', 'running')",
                (now(), _json_text(_interruption(kind, reason)), kind),
            )

    def _recover(self) -> None:
        with self._lock:
            self._fail_unfinished("restarted")
            if self._jobs_root.is_dir():
                for child in self._jobs_root.iterdir():
                    try:
                        if child.is_symlink() or child.is_file():
                            child.unlink(missing_ok=True)
                        elif child.is_dir():
                            shutil.rmtree(child, ignore_errors=True)
                    except OSError:
                        pass

    @staticmethod
    def _deliver(queue: asyncio.Queue, chunk: str | None) -> None:
        try:
            queue.put_nowait(chunk)
        except asyncio.QueueFull:
            try:
                queue.get_nowait()
            except asyncio.QueueEmpty:
                pass
            try:
                queue.put_nowait(chunk)
            except asyncio.QueueFull:
                pass


# -- routes -------------------------------------------------------------


def _query_value(request: Request, name: str) -> str | None:
    value = request.query_params.get(name)
    if value is None:
        return None
    value = _clean_text(value, 64).strip()
    return value or None


async def jobs_list(request: Request) -> Response:
    jobs: Jobs = request.app.state.jobs
    limit, cursor = page(request)
    return JSONResponse(
        jobs.list(
            kind=_query_value(request, "kind"),
            status=_query_value(request, "status"),
            limit=limit,
            cursor=cursor,
        )
    )


async def job_detail(request: Request) -> Response:
    jobs: Jobs = request.app.state.jobs
    return JSONResponse(jobs.get(request.path_params["id"]))


async def job_cancel(request: Request) -> Response:
    jobs: Jobs = request.app.state.jobs
    return JSONResponse(jobs.cancel(request.path_params["id"]))


async def events(request: Request) -> Response:
    jobs: Jobs = request.app.state.jobs
    queue = jobs.open_stream()
    return StreamingResponse(
        jobs.stream(queue), media_type="text/event-stream", headers=_SSE_HEADERS
    )


routes = [
    Route("/v1/events", events, methods=["GET"]),
    Route("/v1/jobs", jobs_list, methods=["GET"]),
    Route("/v1/jobs/{id}", job_detail, methods=["GET"]),
    Route("/v1/jobs/{id}/cancel", job_cancel, methods=["POST"]),
]
