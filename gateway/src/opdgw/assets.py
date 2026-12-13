"""Asset store: streamed multipart uploads, SQLite metadata and media serving.

The store owns everything under ``<data_dir>/assets``. Client file names are
display strings only; on-disk paths are generated ids and fixed names, so a
multipart ``filename`` can never choose a path. Uploads are parsed with
python-multipart and written straight to a temporary file while they arrive;
nothing is buffered in memory beyond a small batch used to move parsing work
off the event loop.
"""

from __future__ import annotations

import base64
import errno
import hashlib
import json
import mimetypes
import os
import re
import secrets
import shutil
import sqlite3
import stat
import subprocess
import tempfile
import threading
from collections.abc import Callable
from email.utils import formatdate
from pathlib import Path
from typing import Any

from python_multipart.exceptions import MultipartParseError
from python_multipart.multipart import MultipartParser, parse_options_header
from starlette.concurrency import run_in_threadpool
from starlette.requests import Request
from starlette.responses import (
    FileResponse,
    JSONResponse,
    MalformedRangeHeader,
    RangeNotSatisfiable,
    Response,
)
from starlette.routing import Route
from trndsttr_media import media as tm_media

from .errors import GatewayError, now, page

MAX_FILE_BYTES = 4 * 1024**3
MAX_BODY_BYTES = MAX_FILE_BYTES + 4 * 1024 * 1024
MAX_NAME_CHARS = 255
MAX_NAME_BYTES = 1024
MAX_FIELD_BYTES = 4096
MAX_HEADER_BYTES = 8 * 1024
MAX_HEADERS_PER_PART = 16
MAX_PARTS = 16
MAX_PROVENANCE_BYTES = 1024 * 1024
PARSE_BATCH_BYTES = 1024 * 1024
THUMBNAIL_MAX_SIDE = 512
THUMBNAIL_TIMEOUT = 60
PROBE_TIMEOUT = 20

ORIGINS = frozenset({"upload", "amr", "compose", "render", "metadata", "od-export", "od-media"})
DOCUMENT_MIMES = frozenset(
    {
        "application/pdf",
        "application/json",
        "application/rtf",
        "application/msword",
        "application/epub+zip",
        "application/x-subrip",
        "application/xml",
        "application/zip",
    }
)
ACTIVE_CONTENT_MIMES = frozenset(
    {"image/svg+xml", "text/html", "application/xhtml+xml", "application/xml", "text/xml"}
)
IMAGE_FORMATS = "image2,png_pipe,jpeg_pipe,webp_pipe,gif,bmp_pipe,tiff_pipe,ico,avif,heic"
IMAGE_CONTAINER_FORMATS = f"{IMAGE_FORMATS},mov"
VIDEO_FORMATS = "mov,matroska,webm,avi,flv,mpegts,mpeg,asf,ogg"
AUDIO_FORMATS = "aac,ac3,eac3,amr,asf,mp3,wav,flac,ogg,mov,matroska,webm"

# Scale down only: min() keeps small images at their own size, while the
# force_original_aspect_ratio pass keeps the longest side at or below the cap.
THUMBNAIL_FILTER = (
    f"scale=w='min({THUMBNAIL_MAX_SIDE},iw)':h='min({THUMBNAIL_MAX_SIDE},ih)':"
    "force_original_aspect_ratio=decrease:flags=lanczos"
)

_ID_RE = re.compile(r"^[A-Za-z0-9_-]{8,64}$")
_FILTER_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
_MIME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,127}/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,127}$")
_MIME_ALIASES = {
    "audio/wave": "audio/wav",
    "audio/x-flac": "audio/flac",
    "audio/x-mpegurl": "application/vnd.apple.mpegurl",
    "audio/x-wav": "audio/wav",
    "image/jpg": "image/jpeg",
    "image/svg": "image/svg+xml",
    "application/x-zip-compressed": "application/zip",
}

SCHEMA = """
CREATE TABLE IF NOT EXISTS assets (
    id TEXT PRIMARY KEY,
    kind TEXT NOT NULL,
    mime TEXT NOT NULL,
    bytes INTEGER NOT NULL,
    sha256 TEXT NOT NULL,
    name TEXT NOT NULL,
    width INTEGER,
    height INTEGER,
    duration_sec REAL,
    created_at TEXT NOT NULL,
    origin TEXT NOT NULL,
    synthetic INTEGER NOT NULL DEFAULT 0,
    provenance TEXT,
    job_id TEXT
);
CREATE INDEX IF NOT EXISTS assets_created ON assets (created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS assets_kind ON assets (kind);
CREATE INDEX IF NOT EXISTS assets_origin ON assets (origin);
CREATE INDEX IF NOT EXISTS assets_synthetic ON assets (synthetic);
"""


def _invalid(message: str, detail: dict[str, Any] | None = None) -> GatewayError:
    return GatewayError("invalid_request", message, detail=detail)


def _normalize_mime(value: str) -> str:
    value = value.strip().lower()
    if ";" in value:
        value = value.split(";", 1)[0].strip()
    return _MIME_ALIASES.get(value, value)


def _guess_mime(name: str) -> str | None:
    guessed, _ = mimetypes.guess_type(name)
    return _normalize_mime(guessed) if guessed else None


def _sanitize_name(raw: str | None, fallback: str = "asset") -> str:
    """Return a bounded display name; it is never used as a path."""
    if not isinstance(raw, str) or not raw:
        raw = fallback
    name = raw.replace("\x00", "")
    # Treat both separators as separators, independent of the host OS.
    name = name.replace("\\", "/").rsplit("/", 1)[-1]
    name = "".join(ch for ch in name if ch.isprintable() and ch not in "\r\n\t").strip()
    if name in {"", ".", ".."}:
        name = fallback
    name = name[:MAX_NAME_CHARS]
    while len(name.encode("utf-8")) > MAX_NAME_BYTES:
        name = name[:-1]
    return name or "asset"


def _kind_for_mime(mime: str) -> str:
    family = mime.split("/", 1)[0]
    if family in {"image", "video", "audio"}:
        return family
    if mime != "application/vnd.apple.mpegurl" and (
        mime in DOCUMENT_MIMES or mime.startswith(("text/", "application/vnd."))
    ):
        return "document"
    return "other"


def _jpeg_dimensions(head: bytes) -> tuple[int, int] | None:
    pos = 2
    limit = len(head)
    while pos + 9 <= limit:
        if head[pos] != 0xFF:
            pos += 1
            continue
        while pos < limit and head[pos] == 0xFF:
            pos += 1
        if pos >= limit:
            break
        marker = head[pos]
        pos += 1
        if marker in (0xD8, 0xD9) or 0xD0 <= marker <= 0xD7:
            continue
        if marker == 0xDA:  # start of scan before any frame header
            break
        if pos + 2 > limit:
            break
        segment = int.from_bytes(head[pos : pos + 2], "big")
        if segment < 2:
            break
        if marker in {0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF}:
            if pos + 7 <= limit:
                height = int.from_bytes(head[pos + 3 : pos + 5], "big")
                width = int.from_bytes(head[pos + 5 : pos + 7], "big")
                if width > 0 and height > 0:
                    return width, height
            break
        pos += segment
    return None


def _webp_dimensions(head: bytes) -> tuple[int, int] | None:
    if len(head) < 30:
        return None
    chunk = head[12:16]
    if chunk == b"VP8 " and head[23:26] == b"\x9d\x01\x2a":
        width = int.from_bytes(head[26:28], "little") & 0x3FFF
        height = int.from_bytes(head[28:30], "little") & 0x3FFF
        return (width, height) if width and height else None
    if chunk == b"VP8L" and len(head) >= 25 and head[20] == 0x2F:
        bits = int.from_bytes(head[21:25], "little")
        return (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1
    if chunk == b"VP8X" and len(head) >= 30:
        width = int.from_bytes(head[24:27], "little") + 1
        height = int.from_bytes(head[27:30], "little") + 1
        return width, height
    return None


def _svg_dimensions(head: bytes) -> tuple[int, int] | None:
    text = head[:65536].decode("utf-8", "ignore")
    match = re.search(r"<svg\b[^>]*>", text, re.IGNORECASE)
    if match is None:
        return None
    tag = match.group(0)

    def number(attribute: str) -> int | None:
        found = re.search(rf"\b{attribute}\s*=\s*[\"']([^\"']+)[\"']", tag, re.IGNORECASE)
        if found is None:
            return None
        value = found.group(1).strip().lower()
        if value.endswith("px"):
            value = value[:-2].strip()
        try:
            parsed = float(value)
        except ValueError:
            return None
        if parsed <= 0 or not parsed.is_integer():
            return None
        return int(parsed)

    width, height = number("width"), number("height")
    if width and height:
        return width, height
    viewbox = re.search(r"\bviewBox\s*=\s*[\"']([^\"']+)[\"']", tag, re.IGNORECASE)
    if viewbox:
        parts = viewbox.group(1).replace(",", " ").split()
        if len(parts) == 4:
            try:
                w, h = float(parts[2]), float(parts[3])
            except ValueError:
                return None
            if w > 0 and h > 0 and w.is_integer() and h.is_integer():
                return int(w), int(h)
    return None


def _image_dimensions(head: bytes, mime: str) -> tuple[int, int] | None:
    if mime == "image/png" and len(head) >= 24 and head[12:16] == b"IHDR":
        width = int.from_bytes(head[16:20], "big")
        height = int.from_bytes(head[20:24], "big")
        return (width, height) if width and height else None
    if mime == "image/jpeg":
        return _jpeg_dimensions(head)
    if mime == "image/gif" and len(head) >= 10 and head[:6] in (b"GIF87a", b"GIF89a"):
        width = int.from_bytes(head[6:8], "little")
        height = int.from_bytes(head[8:10], "little")
        return (width, height) if width and height else None
    if mime == "image/webp":
        return _webp_dimensions(head)
    if mime == "image/bmp" and len(head) >= 26 and head[:2] == b"BM":
        width = int.from_bytes(head[18:22], "little", signed=True)
        height = int.from_bytes(head[22:26], "little", signed=True)
        return (abs(width), abs(height)) if width and height else None
    if mime == "image/svg+xml":
        return _svg_dimensions(head)
    return None


def _sniff_mime(head: bytes, name: str) -> str:
    suffix = Path(name).suffix.lower()
    if suffix in {".m3u8", ".m3u"}:
        return "application/vnd.apple.mpegurl"
    if head.startswith(b"\xef\xbb\xbf"):
        head_text = head[3:]
    else:
        head_text = head
    if head_text.lstrip(b"\r\n\t ").startswith(b"#EXTM3U"):
        return "application/vnd.apple.mpegurl"

    if head.startswith(b"\x89PNG\r\n\x1a\n"):
        return "image/png"
    if head.startswith(b"\xff\xd8\xff"):
        return "image/jpeg"
    if head[:6] in (b"GIF87a", b"GIF89a"):
        return "image/gif"
    if head.startswith(b"RIFF") and len(head) >= 12:
        form = head[8:12]
        if form == b"WEBP":
            return "image/webp"
        if form == b"WAVE":
            return "audio/wav"
        if form == b"AVI ":
            return "video/x-msvideo"
    if head.startswith(b"BM") and len(head) >= 26:
        return "image/bmp"
    if head[:4] in (b"II*\x00", b"MM\x00*"):
        return "image/tiff"
    if head.startswith(b"OggS"):
        return "video/ogg" if suffix == ".ogv" else "audio/ogg"
    if head.startswith(b"fLaC"):
        return "audio/flac"
    if head.startswith(b"ID3") or (
        len(head) >= 2 and head[0] == 0xFF and (head[1] & 0xE0) == 0xE0 and (head[1] & 0x06) != 0
    ):
        return "audio/mpeg"
    if head.startswith(b"%PDF-"):
        return "application/pdf"

    if head.startswith(b"\x1aE\xdf\xa3"):
        if b"webm" in head[:4096].lower():
            return "audio/webm" if suffix == ".weba" else "video/webm"
        return "audio/x-matroska" if suffix == ".mka" else "video/x-matroska"

    if len(head) >= 12 and head[4:8] == b"ftyp":
        brand = head[8:12]
        guessed = _guess_mime(name)
        if brand in (b"avif", b"avis"):
            return "image/avif"
        if brand in (b"heic", b"heix", b"hevc", b"hevx", b"mif1", b"msf1"):
            if suffix in {".avif", ".heif"} and guessed in {"image/avif", "image/heif"}:
                return guessed
            return "image/heic"
        if brand == b"qt  ":
            return "video/quicktime"
        if brand.startswith(b"3g"):
            return "video/3gpp"
        if brand in (b"M4A ", b"M4B ", b"M4P "):
            return "audio/mp4"
        if guessed in {"audio/mp4", "audio/x-m4a", "audio/aac"}:
            return guessed
        return "video/mp4"

    text = head[:65536].decode("utf-8", "ignore").lstrip("\ufeff \t\r\n")
    if text.startswith("<svg") or (text.startswith("<?xml") and "<svg" in text[:8192].lower()):
        return "image/svg+xml"

    if head.startswith(b"PK\x03\x04"):
        guessed = _guess_mime(name)
        if guessed and (guessed.startswith("application/vnd.") or guessed in {"application/epub+zip"}):
            return guessed
        return "application/zip"

    guessed = _guess_mime(name)
    return guessed or "application/octet-stream"


def _analyse(path: Path) -> tuple[int, str, bytes]:
    digest = hashlib.sha256()
    head = bytearray()
    size = 0
    with open(path, "rb") as handle:
        while block := handle.read(1024 * 1024):
            if len(head) < 65536:
                head.extend(block[: 65536 - len(head)])
            digest.update(block)
            size += len(block)
    return size, digest.hexdigest(), bytes(head)


def _probe(path: Path, kind: str, mime: str | None = None) -> tuple[int | None, int | None, float | None]:
    formats = {"image": IMAGE_FORMATS, "video": VIDEO_FORMATS, "audio": AUDIO_FORMATS}.get(kind)
    if kind == "image" and mime in {"image/avif", "image/heic", "image/heif"}:
        # AVIF/HEIC still use the MOV demuxer; other images never need it.
        formats = IMAGE_CONTAINER_FORMATS
    if formats is None:
        return None, None, None

    def runner(argv: list[str], **kwargs: Any) -> subprocess.CompletedProcess:
        safe = list(argv)
        safe[1:1] = ["-protocol_whitelist", "file", "-format_whitelist", formats]
        kwargs.setdefault("timeout", PROBE_TIMEOUT)
        kwargs.setdefault("stdin", subprocess.DEVNULL)
        return tm_media.run_argv(safe, **kwargs)

    try:
        info = tm_media.probe(path, runner=runner)
    except (tm_media.MediaError, OSError, subprocess.SubprocessError):
        return None, None, None

    width = height = None
    if kind in {"image", "video"}:
        stream = tm_media.video_stream(info)
        if stream is not None:
            try:
                width, height = tm_media.display_dims(stream)
            except (KeyError, TypeError, ValueError):
                width = height = None
    duration = tm_media.media_duration(info) if kind in {"video", "audio"} else None
    return width, height, duration


def _move_file(source: Path, destination: Path) -> None:
    """Rename into place, falling back to a same-directory copy across devices."""
    try:
        os.replace(source, destination)
        return
    except OSError as exc:
        if exc.errno != errno.EXDEV:
            raise
    temporary = destination.with_name(f".content.{secrets.token_hex(6)}.part")
    try:
        with open(source, "rb") as reader, open(temporary, "xb") as writer:
            os.fchmod(writer.fileno(), 0o600)
            shutil.copyfileobj(reader, writer, 1024 * 1024)
            writer.flush()
            os.fsync(writer.fileno())
        os.replace(temporary, destination)
    finally:
        temporary.unlink(missing_ok=True)
    try:
        source.unlink()
    except OSError:
        pass


def _write_text(path: Path, text: str) -> None:
    descriptor, temporary = tempfile.mkstemp(dir=path.parent, prefix=f".{path.name}.", suffix=".tmp")
    temp_path = Path(temporary)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
            os.fchmod(handle.fileno(), 0o600)
            handle.write(text)
            handle.flush()
        os.replace(temp_path, path)
    except BaseException:
        temp_path.unlink(missing_ok=True)
        raise


def _encode_cursor(created_at: str, asset_id: str) -> str:
    raw = json.dumps([created_at, asset_id], separators=(",", ":")).encode("utf-8")
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def _decode_cursor(cursor: str) -> tuple[str, str]:
    try:
        padded = cursor + "=" * (-len(cursor) % 4)
        decoded = json.loads(base64.urlsafe_b64decode(padded.encode("ascii")))
        created_at, asset_id = decoded
        if not isinstance(created_at, str) or not isinstance(asset_id, str):
            raise TypeError
        if not _ID_RE.fullmatch(asset_id) or len(created_at) > 64:
            raise ValueError
        return created_at, asset_id
    except (ValueError, TypeError, UnicodeError, json.JSONDecodeError):
        raise _invalid("invalid cursor") from None


class _MultipartUpload:
    """Collect a single bounded ``file`` part and optional bounded ``name`` field."""

    def __init__(self, tmp_dir: Path):
        self.tmp_dir = tmp_dir
        self.parts = 0
        self._headers: list[tuple[str, str]] = []
        self._header_name = bytearray()
        self._header_value = bytearray()
        self._header_bytes = 0
        self._file_handle: Any = None
        self._file_path: Path | None = None
        self._file_bytes = 0
        self._file_seen = False
        self._file_name: str | None = None
        self._display_name: str | None = None
        self._field_value: bytearray | None = None
        self._field_name: str | None = None
        self._collect_field = False
        self._ended = False

    def callbacks(self) -> dict[str, Callable[..., None]]:
        return {
            "on_part_begin": self._part_begin,
            "on_header_field": self._header_field,
            "on_header_value": self._header_value_cb,
            "on_header_end": self._header_end,
            "on_headers_finished": self._headers_finished,
            "on_part_data": self._part_data,
            "on_part_end": self._part_end,
            "on_end": self._end,
        }

    def _part_begin(self) -> None:
        self.parts += 1
        if self.parts > MAX_PARTS:
            raise _invalid("too many multipart parts")
        self._headers = []
        self._header_name.clear()
        self._header_value.clear()
        self._header_bytes = 0
        self._field_name = None
        self._field_value = None
        self._collect_field = False

    def _header_field(self, data: bytes, start: int, end: int) -> None:
        self._header_bytes += end - start
        if self._header_bytes > MAX_HEADER_BYTES:
            raise _invalid("multipart headers are too large")
        self._header_name.extend(data[start:end])

    def _header_value_cb(self, data: bytes, start: int, end: int) -> None:
        self._header_bytes += end - start
        if self._header_bytes > MAX_HEADER_BYTES:
            raise _invalid("multipart headers are too large")
        self._header_value.extend(data[start:end])

    def _header_end(self) -> None:
        name = self._header_name.decode("latin-1").strip().lower()
        value = self._header_value.decode("latin-1").strip()
        if name:
            self._headers.append((name, value))
        self._header_name.clear()
        self._header_value.clear()

    def _headers_finished(self) -> None:
        if len(self._headers) > MAX_HEADERS_PER_PART:
            raise _invalid("too many multipart headers")
        disposition = next((value for name, value in self._headers if name == "content-disposition"), None)
        if disposition is None:
            raise _invalid("multipart part has no content-disposition")
        try:
            kind, params = parse_options_header(disposition)
        except (ValueError, TypeError):
            raise _invalid("malformed multipart content-disposition") from None
        if isinstance(kind, bytes):
            kind = kind.decode("latin-1")
        if kind.lower() != "form-data":
            raise _invalid("multipart parts must be form-data")
        field = params.get(b"name")
        if field is None:
            raise _invalid("multipart part has no name")
        field_name = field.decode("utf-8", "replace")
        filename = params.get(b"filename")
        if filename is not None:
            decoded = filename.decode("utf-8", "replace")
            if len(decoded) > MAX_NAME_BYTES:
                raise _invalid("multipart filename is too long")
            self._file_name = decoded
        content_type = next((value for name, value in self._headers if name == "content-type"), None)

        if field_name == "file" and (filename is not None or content_type is not None):
            if self._file_seen:
                raise _invalid("upload contains more than one file part")
            self._file_seen = True
            descriptor, temporary = tempfile.mkstemp(dir=self.tmp_dir, prefix="upload-", suffix=".part")
            try:
                os.fchmod(descriptor, 0o600)
                self._file_handle = os.fdopen(descriptor, "wb", buffering=1024 * 1024)
            except BaseException:
                os.close(descriptor)
                Path(temporary).unlink(missing_ok=True)
                raise
            self._file_path = Path(temporary)
            self._file_bytes = 0
        elif filename is not None:
            raise _invalid("unexpected file part")
        elif field_name == "file":
            raise _invalid("file part has no filename")
        elif field_name == "name":
            if self._display_name is not None:
                raise _invalid("multipart name field is duplicated")
            self._field_name = "name"
            self._field_value = bytearray()
            self._collect_field = True
        else:
            raise _invalid("unexpected multipart field", {"field": field_name[:64]})

    def _part_data(self, data: bytes, start: int, end: int) -> None:
        length = end - start
        if self._file_handle is not None:
            if self._file_bytes + length > MAX_FILE_BYTES:
                raise GatewayError("payload_too_large", "file exceeds the 4 GiB limit")
            self._file_handle.write(memoryview(data)[start:end])
            self._file_bytes += length
            return
        if self._collect_field and self._field_value is not None:
            if len(self._field_value) + length > MAX_FIELD_BYTES:
                raise _invalid("multipart text field is too large")
            self._field_value.extend(data[start:end])

    def _part_end(self) -> None:
        if self._file_handle is not None:
            self._file_handle.close()
            self._file_handle = None
        if self._collect_field and self._field_value is not None and self._field_name == "name":
            self._display_name = self._field_value.decode("utf-8", "replace")
        self._field_value = None
        self._collect_field = False
        self._field_name = None

    def _end(self) -> None:
        self._ended = True

    def result(self) -> tuple[Path, str]:
        if not self._ended:
            raise _invalid("incomplete multipart body")
        if self._file_handle is not None:
            self._file_handle.close()
            self._file_handle = None
        if self._file_path is None or not self._file_path.is_file():
            raise _invalid("multipart body has no file part")
        if self._file_bytes <= 0:
            self._file_path.unlink(missing_ok=True)
            raise _invalid("uploaded file is empty")
        raw_name = self._display_name
        if not raw_name or not raw_name.strip():
            raw_name = self._file_name
        name = _sanitize_name(raw_name, "upload")
        return self._file_path, name

    def abort(self) -> None:
        if self._file_handle is not None:
            try:
                self._file_handle.close()
            except OSError:
                pass
            self._file_handle = None
        if self._file_path is not None:
            self._file_path.unlink(missing_ok=True)
            self._file_path = None


def _content_length(request: Request) -> int | None:
    raw = request.headers.get("content-length")
    if raw is None:
        return None
    try:
        length = int(raw)
    except ValueError:
        raise _invalid("invalid Content-Length header") from None
    if length < 0:
        raise _invalid("invalid Content-Length header")
    return length


async def _parse_upload(request: Request, tmp_dir: Path) -> tuple[Path, str]:
    content_type = request.headers.get("content-type")
    if not content_type:
        raise _invalid("multipart/form-data body is required")
    try:
        media_type, params = parse_options_header(content_type)
    except (ValueError, TypeError):
        raise _invalid("malformed Content-Type header") from None
    if isinstance(media_type, bytes):
        media_type = media_type.decode("latin-1")
    if media_type.lower() != "multipart/form-data":
        raise _invalid("multipart/form-data body is required")
    boundary = params.get(b"boundary")
    if not boundary or len(boundary) > 200:
        raise _invalid("multipart boundary is missing")
    length = _content_length(request)
    if length is not None and length > MAX_BODY_BYTES:
        raise GatewayError("payload_too_large", "upload exceeds the 4 GiB file limit")

    receiver = _MultipartUpload(tmp_dir)
    try:
        parser = MultipartParser(
            boundary,
            receiver.callbacks(),
            max_header_count=MAX_HEADERS_PER_PART,
            max_header_size=MAX_HEADER_BYTES,
        )
    except ValueError as exc:
        raise _invalid("invalid multipart boundary") from exc

    batch = bytearray()
    total = 0
    try:
        async for chunk in request.stream():
            if not chunk:
                continue
            total += len(chunk)
            if total > MAX_BODY_BYTES:
                raise GatewayError("payload_too_large", "upload exceeds the 4 GiB file limit")
            batch.extend(chunk)
            if len(batch) >= PARSE_BATCH_BYTES:
                payload = bytes(batch)
                batch.clear()
                await run_in_threadpool(parser.write, payload)
        if batch:
            await run_in_threadpool(parser.write, bytes(batch))
            batch.clear()
        parser.finalize()
    except GatewayError:
        receiver.abort()
        raise
    except (MultipartParseError, ValueError) as exc:
        receiver.abort()
        raise _invalid("malformed multipart body") from exc
    except BaseException:
        receiver.abort()
        raise
    try:
        return receiver.result()
    except BaseException:
        receiver.abort()
        raise


def _if_range_matches(value: str, info: os.stat_result) -> bool:
    if value.startswith("W/"):
        return False
    last_modified = formatdate(info.st_mtime, usegmt=True)
    digest = hashlib.md5(f"{info.st_mtime}-{info.st_size}".encode(), usedforsecurity=False).hexdigest()
    return value in (last_modified, f'"{digest}"')


def _check_range(request: Request, info: os.stat_result) -> None:
    header = request.headers.get("range")
    if header is None:
        return
    if_range = request.headers.get("if-range")
    if if_range is not None and not _if_range_matches(if_range, info):
        return
    try:
        # Use Starlette's own parser so this pre-check cannot disagree with the
        # response, whose malformed/unsatisfiable answers are plain text.
        FileResponse._parse_range_header(header, info.st_size)
    except MalformedRangeHeader as exc:
        raise _invalid("invalid Range header", {"reason": str(exc) or "malformed"}) from None
    except RangeNotSatisfiable:
        raise GatewayError(
            "invalid_request",
            "requested range is not satisfiable",
            detail={"size": info.st_size},
            status=416,
        ) from None


class Assets:
    def __init__(self, data_dir: Path, emit: Callable[[str, dict[str, Any]], None]):
        self.data_dir = Path(data_dir)
        self.root = self.data_dir / "assets"
        self.tmp_dir = self.data_dir / "tmp"
        self._emit = emit
        self.root.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.tmp_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
        for directory in (self.root, self.tmp_dir):
            if directory.is_symlink():
                raise ValueError("asset storage directories must not be symlinks")
            try:
                os.chmod(directory, 0o700)
            except OSError:
                pass
        self._lock = threading.RLock()
        self._db = sqlite3.connect(self.data_dir / "assets.sqlite3", check_same_thread=False, timeout=30)
        for suffix in ("", "-wal", "-shm"):
            try:
                os.chmod(self.data_dir / f"assets.sqlite3{suffix}", 0o600)
            except OSError:
                pass
        self._db.row_factory = sqlite3.Row
        with self._lock:
            self._db.execute("PRAGMA journal_mode=WAL")
            self._db.execute("PRAGMA synchronous=NORMAL")
            self._db.execute("PRAGMA busy_timeout=30000")
            self._db.executescript(SCHEMA)
            self._db.commit()

    # ------------------------------------------------------------------ reads

    def _row(self, asset_id: str) -> sqlite3.Row:
        if not isinstance(asset_id, str) or not _ID_RE.fullmatch(asset_id):
            raise GatewayError("not_found", "asset not found")
        with self._lock:
            row = self._db.execute("SELECT * FROM assets WHERE id = ?", (asset_id,)).fetchone()
        if row is None:
            raise GatewayError("not_found", "asset not found")
        return row

    def _dto(self, row: sqlite3.Row) -> dict[str, Any]:
        provenance = json.loads(row["provenance"]) if row["provenance"] else None
        return {
            "id": row["id"],
            "kind": row["kind"],
            "mime": row["mime"],
            "bytes": int(row["bytes"]),
            "sha256": row["sha256"],
            "name": row["name"],
            "width": row["width"],
            "height": row["height"],
            "durationSec": row["duration_sec"],
            "createdAt": row["created_at"],
            "origin": row["origin"],
            "synthetic": bool(row["synthetic"]),
            "provenance": provenance,
            "jobId": row["job_id"],
        }

    def _directory(self, asset_id: str) -> Path:
        if not _ID_RE.fullmatch(asset_id):
            raise GatewayError("not_found", "asset not found")
        directory = self.root / asset_id
        if self.root.is_symlink() or directory.is_symlink():
            raise GatewayError("not_found", "asset content is not available")
        return directory

    def get(self, asset_id: str) -> dict[str, Any]:
        return self._dto(self._row(asset_id))

    def path(self, asset_id: str) -> Path:
        row = self._row(asset_id)
        content = self._directory(row["id"]) / "content"
        if content.is_symlink() or not content.is_file():
            raise GatewayError("not_found", "asset content is not available")
        return content

    def content(self, asset_id: str) -> tuple[dict[str, Any], Path, os.stat_result]:
        row = self._row(asset_id)
        content = self._directory(row["id"]) / "content"
        try:
            info = content.stat()
        except FileNotFoundError:
            raise GatewayError("not_found", "asset content is not available") from None
        if content.is_symlink() or not stat.S_ISREG(info.st_mode):
            raise GatewayError("not_found", "asset content is not available")
        return self._dto(row), content, info

    def list(
        self,
        *,
        kind: str | None = None,
        origin: str | None = None,
        synthetic: bool | None = None,
        limit: int = 50,
        cursor: str | None = None,
    ) -> dict[str, Any]:
        try:
            limit = int(limit)
        except (TypeError, ValueError):
            limit = 50
        limit = max(1, min(limit, 200))
        clauses: list[str] = []
        params: list[Any] = []
        if kind is not None:
            clauses.append("kind = ?")
            params.append(kind)
        if origin is not None:
            clauses.append("origin = ?")
            params.append(origin)
        if synthetic is not None:
            clauses.append("synthetic = ?")
            params.append(1 if synthetic else 0)
        if cursor:
            created_at, asset_id = _decode_cursor(cursor)
            clauses.append("(created_at < ? OR (created_at = ? AND id < ?))")
            params.extend([created_at, created_at, asset_id])
        query = "SELECT * FROM assets"
        if clauses:
            query += " WHERE " + " AND ".join(clauses)
        query += " ORDER BY created_at DESC, id DESC LIMIT ?"
        params.append(limit + 1)
        with self._lock:
            rows = self._db.execute(query, params).fetchall()
        more = len(rows) > limit
        rows = rows[:limit]
        items = [self._dto(row) for row in rows]
        next_cursor = _encode_cursor(rows[-1]["created_at"], rows[-1]["id"]) if more and rows else None
        return {"items": items, "nextCursor": next_cursor}

    # ----------------------------------------------------------------- writes

    def add(
        self,
        path: Path,
        *,
        name: str,
        origin: str,
        job_id: str | None = None,
        provenance: dict[str, Any] | None = None,
        synthetic: bool = False,
        mime: str | None = None,
    ) -> dict[str, Any]:
        if not isinstance(origin, str) or origin not in ORIGINS:
            detail = {"origin": origin} if isinstance(origin, str) else None
            raise _invalid("unknown asset origin", detail)
        if job_id is not None and (not isinstance(job_id, str) or not job_id.strip()):
            raise _invalid("job id must be a non-empty string")
        if mime is not None and not isinstance(mime, str):
            raise _invalid("MIME type must be a string")
        try:
            source = Path(os.path.abspath(path))
        except TypeError:
            raise _invalid("source path is invalid") from None
        if source.is_symlink():
            raise _invalid("source must not be a symlink")
        try:
            source_info = source.stat()
        except OSError:
            raise _invalid("source file is not available") from None
        if not stat.S_ISREG(source_info.st_mode):
            raise _invalid("source is not a regular file")
        if source_info.st_size <= 0:
            raise _invalid("source file is empty")
        if source_info.st_size > MAX_FILE_BYTES:
            raise GatewayError("payload_too_large", "file exceeds the 4 GiB limit")

        display_name = _sanitize_name(name, source.name or "asset")
        if job_id is not None:
            job_id = job_id.strip()
        provenance_text = self._provenance(provenance)
        synthetic = bool(synthetic) or bool(provenance and provenance.get("synthetic") is True)

        size, digest, head = _analyse(source)
        if size <= 0:
            raise _invalid("source file is empty")
        if size > MAX_FILE_BYTES:
            raise GatewayError("payload_too_large", "file exceeds the 4 GiB limit")
        mime_type = self._resolve_mime(mime, head, display_name)
        kind = _kind_for_mime(mime_type)
        width = height = None
        duration = None
        if kind == "image":
            dimensions = _image_dimensions(head, mime_type)
            if dimensions is None:
                width, height, _ = _probe(source, kind, mime_type)
            else:
                width, height = dimensions
        elif kind in {"video", "audio"}:
            width, height, duration = _probe(source, kind, mime_type)
            if kind == "audio":
                width = height = None

        asset_id = self._new_id()
        directory = self.root / asset_id
        content = directory / "content"
        moved = False
        try:
            _move_file(source, content)
            moved = True
            os.chmod(content, 0o600)
            if provenance_text is not None:
                _write_text(directory / "content.generation.json", provenance_text)
            created_at = now()
            with self._lock:
                try:
                    self._db.execute(
                        "INSERT INTO assets (id, kind, mime, bytes, sha256, name, width, height, "
                        "duration_sec, created_at, origin, synthetic, provenance, job_id) "
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        (
                            asset_id,
                            kind,
                            mime_type,
                            size,
                            digest,
                            display_name,
                            width,
                            height,
                            duration,
                            created_at,
                            origin,
                            1 if synthetic else 0,
                            provenance_text,
                            job_id,
                        ),
                    )
                    self._db.commit()
                except BaseException:
                    self._db.rollback()
                    raise
        except BaseException:
            if moved:
                try:
                    _move_file(content, source)
                except OSError:
                    pass
            shutil.rmtree(directory, ignore_errors=True)
            raise

        dto = {
            "id": asset_id,
            "kind": kind,
            "mime": mime_type,
            "bytes": size,
            "sha256": digest,
            "name": display_name,
            "width": width,
            "height": height,
            "durationSec": duration,
            "createdAt": created_at,
            "origin": origin,
            "synthetic": synthetic,
            "provenance": json.loads(provenance_text) if provenance_text else None,
            "jobId": job_id,
        }
        self._emit("asset", dto)
        return dto

    def _new_id(self) -> str:
        for _ in range(5):
            asset_id = "as_" + secrets.token_urlsafe(18)
            directory = self.root / asset_id
            try:
                directory.mkdir(mode=0o700)
                os.chmod(directory, 0o700)
            except FileExistsError:
                continue
            except OSError:
                shutil.rmtree(directory, ignore_errors=True)
                raise
            return asset_id
        raise GatewayError("internal", "could not allocate asset storage", retryable=True)

    def _provenance(self, provenance: dict[str, Any] | None) -> str | None:
        if provenance is None:
            return None
        if not isinstance(provenance, dict):
            raise _invalid("provenance must be a JSON object")
        try:
            text = json.dumps(provenance, ensure_ascii=False, allow_nan=False, indent=2) + "\n"
        except (TypeError, ValueError):
            raise _invalid("provenance is not valid JSON") from None
        if len(text.encode("utf-8")) > MAX_PROVENANCE_BYTES:
            raise _invalid("provenance is too large")
        return text

    def _resolve_mime(self, mime: str | None, head: bytes, name: str) -> str:
        if mime is not None:
            normalized = _normalize_mime(mime)
            if not _MIME_RE.fullmatch(normalized):
                raise _invalid("invalid MIME type")
            if normalized != "application/octet-stream":
                return normalized
        return _sniff_mime(head, name)

    def delete(self, asset_id: str) -> None:
        row = self._row(asset_id)
        directory = self._directory(row["id"])
        with self._lock:
            try:
                self._db.execute("DELETE FROM assets WHERE id = ?", (row["id"],))
                self._db.commit()
            except BaseException:
                self._db.rollback()
                raise
        shutil.rmtree(directory, ignore_errors=True)

    # ------------------------------------------------------------- thumbnails

    def thumbnail(self, asset_id: str) -> Path:
        row = self._row(asset_id)
        if row["kind"] not in {"image", "video"}:
            raise GatewayError("not_found", "thumbnail is not available for this asset")
        if row["mime"] == "image/svg+xml":
            # Rasterizing untrusted SVG can dereference local files through
            # <image>/<use>/CSS urls, so SVG gets no generated thumbnail.
            raise GatewayError("not_found", "thumbnail is not available for this asset")
        directory = self._directory(row["id"])
        thumbnail = directory / "thumbnail.jpg"
        try:
            if not thumbnail.is_symlink() and thumbnail.is_file() and thumbnail.stat().st_size > 0:
                return thumbnail
        except OSError:
            pass
        self._make_thumbnail(row, thumbnail)
        return thumbnail

    def _make_thumbnail(self, row: sqlite3.Row, destination: Path) -> None:
        content = self._directory(row["id"]) / "content"
        if content.is_symlink() or not content.is_file():
            raise GatewayError("not_found", "asset content is not available")
        ffmpeg = shutil.which("ffmpeg")
        if ffmpeg is None:
            raise GatewayError("not_configured", "ffmpeg is not available")
        temporary = destination.with_name(f".thumbnail.{secrets.token_hex(6)}.jpg")
        kind = row["kind"]
        base = [
            ffmpeg,
            "-hide_banner",
            "-nostdin",
            "-nostats",
            "-v",
            "error",
            "-y",
            "-protocol_whitelist",
            "file",
        ]
        if kind == "video":
            base += ["-format_whitelist", VIDEO_FORMATS]
            duration = float(row["duration_sec"] or 0)
            seek = max(0.0, duration * 0.10)
        else:
            formats = (
                IMAGE_CONTAINER_FORMATS
                if row["mime"] in {"image/avif", "image/heic", "image/heif"}
                else IMAGE_FORMATS
            )
            base += ["-format_whitelist", formats]
            seek = 0.0
        tail = [
            "-i",
            str(content),
            "-map",
            "0:V:0",
            "-frames:v",
            "1",
            "-an",
            "-sn",
            "-dn",
            "-map_metadata",
            "-1",
            "-vf",
            THUMBNAIL_FILTER,
            "-q:v",
            "3",
            "-f",
            "image2",
            "-update",
            "1",
            str(temporary),
        ]

        def render(with_seek: bool) -> subprocess.CompletedProcess:
            argv = list(base)
            if with_seek and seek > 0:
                argv += ["-ss", f"{seek:.3f}"]
            argv += tail
            return subprocess.run(
                argv,
                check=False,
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=THUMBNAIL_TIMEOUT,
            )

        try:
            try:
                result = render(True)
                if result.returncode != 0 and seek > 0:
                    result = render(False)
            except subprocess.TimeoutExpired:
                raise GatewayError("internal", "thumbnail generation timed out", retryable=True) from None
            except OSError as exc:
                raise GatewayError("not_configured", "ffmpeg is not available") from exc
            if result.returncode != 0:
                raise GatewayError("not_found", "thumbnail is not available for this asset")
            try:
                if temporary.stat().st_size <= 0:
                    raise GatewayError("not_found", "thumbnail is not available for this asset")
            except FileNotFoundError:
                raise GatewayError("not_found", "thumbnail is not available for this asset") from None
            os.chmod(temporary, 0o600)
            os.replace(temporary, destination)
        finally:
            temporary.unlink(missing_ok=True)

    def close(self) -> None:
        with self._lock:
            self._db.close()


# --------------------------------------------------------------------- routes


def _filter(request: Request, name: str) -> str | None:
    value = request.query_params.get(name)
    if value is None or value == "":
        return None
    if not _FILTER_RE.fullmatch(value):
        raise _invalid(f"invalid {name} filter", {"value": value[:64]})
    return value


def _boolean(request: Request, name: str) -> bool | None:
    value = request.query_params.get(name)
    if value is None or value == "":
        return None
    lowered = value.lower()
    if lowered in {"true", "1"}:
        return True
    if lowered in {"false", "0"}:
        return False
    raise _invalid(f"invalid {name} filter", {"value": value[:32]})


def _assets(request: Request) -> Assets:
    return request.app.state.assets


async def list_assets(request: Request) -> JSONResponse:
    limit, cursor = page(request)
    result = _assets(request).list(
        kind=_filter(request, "kind"),
        origin=_filter(request, "origin"),
        synthetic=_boolean(request, "synthetic"),
        limit=limit,
        cursor=cursor,
    )
    return JSONResponse(result)


async def get_asset(request: Request) -> JSONResponse:
    return JSONResponse(_assets(request).get(request.path_params["asset_id"]))


async def delete_asset(request: Request) -> Response:
    await run_in_threadpool(_assets(request).delete, request.path_params["asset_id"])
    return Response(status_code=204)


async def upload_asset(request: Request) -> JSONResponse:
    assets = _assets(request)
    path, name = await _parse_upload(request, assets.tmp_dir)
    try:
        dto = await run_in_threadpool(assets.add, path, name=name, origin="upload")
    except BaseException:
        path.unlink(missing_ok=True)
        raise
    return JSONResponse(dto, status_code=201)


async def get_asset_content(request: Request) -> Response:
    assets = _assets(request)
    asset_id = request.path_params["asset_id"]
    dto, path, info = assets.content(asset_id)
    _check_range(request, info)
    headers = {
        "x-content-type-options": "nosniff",
        "content-disposition": "inline" if dto["kind"] in {"image", "video", "audio"} else "attachment",
    }
    if dto["mime"] in ACTIVE_CONTENT_MIMES:
        headers["content-security-policy"] = "default-src 'none'; sandbox"
    return FileResponse(path, media_type=dto["mime"], headers=headers, stat_result=info)


async def get_asset_thumbnail(request: Request) -> Response:
    assets = _assets(request)
    path = await run_in_threadpool(assets.thumbnail, request.path_params["asset_id"])
    try:
        info = path.stat()
    except FileNotFoundError:
        raise GatewayError("not_found", "thumbnail is not available for this asset") from None
    return FileResponse(
        path,
        media_type="image/jpeg",
        headers={"x-content-type-options": "nosniff", "cache-control": "private, max-age=3600"},
        stat_result=info,
    )


routes = [
    Route("/v1/assets", list_assets, methods=["GET"]),
    Route("/v1/assets", upload_asset, methods=["POST"]),
    Route("/v1/assets/{asset_id}", get_asset, methods=["GET"]),
    Route("/v1/assets/{asset_id}", delete_asset, methods=["DELETE"]),
    Route("/v1/assets/{asset_id}/content", get_asset_content, methods=["GET"]),
    Route("/v1/assets/{asset_id}/thumbnail", get_asset_thumbnail, methods=["GET"]),
]
