"""Writer and reference reader of the RackTrail site package, format version 1.

Layout of a package file (see docs/site-package-format.md):

* 8 bytes of plaintext magic, ``RTSITE\\0\\1`` (the last byte is the format version);
* then Tink streaming AEAD (AES256_GCM_HKDF_1MB) over the body, with the magic as associated data.

The body, once decrypted, is gzip-compressed UTF-8 NDJSON: one ``header`` record, the data records
in a fixed order of types, and one ``end`` record with the count of each type. The key is 32 random
bytes per export. It is never written to the file: it travels in the import URI shown as a QR code.
"""

from __future__ import annotations

import base64
import datetime as _dt
import decimal
import gzip
import hashlib
import io
import json
import os
import re
from typing import IO, Any, Dict, Iterator, Optional, Tuple

import tink
from tink import secret_key_access
from tink import streaming_aead
from tink.proto import aes_gcm_hkdf_streaming_pb2, common_pb2, tink_pb2

FORMAT = "racktrail-site-package"
VERSION = 1
MAGIC = b"RTSITE\x00" + bytes([VERSION])
KEY_BYTES = 32
SEGMENT_BYTES = 1 << 20
URI_PREFIX = "racktrail-import:v1?"

#: Longest validity of a package (expires_at - exported_at). The app refuses longer ones.
MAX_VALIDITY = _dt.timedelta(days=30)

#: Data record types, in the order they must appear. Each type is contiguous and may be empty.
RECORD_TYPES = (
    "site",
    "location",
    "rack",
    "device_type",
    "device",
    "interface",
    "front_port",
    "rear_port",
    "cable",
    "ip_address",
    "floorplan",
    "floorplan_tile",
    "background",
)

_HEADER_KEYS = ("instance", "site", "exported_at", "expires_at", "exported_by")
_TYPE_URL = "type.googleapis.com/google.crypto.tink.AesGcmHkdfStreamingKey"


class PackageError(ValueError):
    """A package or import URI that does not follow format version 1."""


def new_key() -> bytes:
    """A fresh random key for one export."""
    return os.urandom(KEY_BYTES)


def _primitive(key: bytes) -> streaming_aead.StreamingAead:
    if len(key) != KEY_BYTES:
        raise PackageError("The key must be 32 bytes")
    streaming_aead.register()
    proto_key = aes_gcm_hkdf_streaming_pb2.AesGcmHkdfStreamingKey(
        version=0,
        params=aes_gcm_hkdf_streaming_pb2.AesGcmHkdfStreamingParams(
            ciphertext_segment_size=SEGMENT_BYTES,
            derived_key_size=KEY_BYTES,
            hkdf_hash_type=common_pb2.SHA256,
        ),
        key_value=key,
    )
    keyset = tink_pb2.Keyset(
        primary_key_id=1,
        key=[
            tink_pb2.Keyset.Key(
                key_data=tink_pb2.KeyData(
                    type_url=_TYPE_URL,
                    value=proto_key.SerializeToString(),
                    key_material_type=tink_pb2.KeyData.SYMMETRIC,
                ),
                status=tink_pb2.ENABLED,
                key_id=1,
                output_prefix_type=tink_pb2.RAW,
            )
        ],
    )
    handle = tink.proto_keyset_format.parse(keyset.SerializeToString(), secret_key_access.TOKEN)
    return handle.primitive(streaming_aead.StreamingAead)


def _json_default(value: Any) -> Any:
    if isinstance(value, decimal.Decimal):
        return float(value)
    if isinstance(value, (_dt.datetime, _dt.date)):
        return value.isoformat()
    raise TypeError(f"Not JSON serialisable: {type(value).__name__}")


def _line(record: Dict[str, Any]) -> bytes:
    return json.dumps(record, separators=(",", ":"), ensure_ascii=False, default=_json_default).encode("utf-8") + b"\n"


def format_time(moment: _dt.datetime) -> str:
    """UTC, whole seconds, ``Z`` suffix: the only time format of the header."""
    if moment.tzinfo is None:
        raise PackageError("Times must be timezone-aware")
    return moment.astimezone(_dt.timezone.utc).replace(microsecond=0).strftime("%Y-%m-%dT%H:%M:%SZ")


class _KeepOpen(io.RawIOBase):
    """Forwards to a caller's stream that Tink must not close (Tink closes the streams it wraps)."""

    def __init__(self, target: IO[bytes]):
        self._target = target

    def writable(self) -> bool:
        return True

    def readable(self) -> bool:
        return True

    def readinto(self, buffer) -> int:
        data = self._target.read(len(buffer))
        buffer[: len(data)] = data
        return len(data)

    def write(self, data) -> int:
        self._target.write(data)
        return len(data)

    def flush(self) -> None:
        self._target.flush()


class PackageWriter:
    """Writes one package to ``destination`` (a binary file opened for writing).

    Use as a context manager: the ``end`` record and the final encrypted segment are written on a
    clean exit only, so a failed export never leaves a file that decrypts as complete.
    """

    def __init__(
        self,
        destination: IO[bytes],
        key: bytes,
        *,
        instance_url: str,
        instance_id: str,
        site_id: int,
        site_name: str,
        exported_at: _dt.datetime,
        expires_at: _dt.datetime,
        exported_by: str,
        extra: Optional[Dict[str, Any]] = None,
    ):
        if expires_at <= exported_at:
            raise PackageError("expires_at must be after exported_at")
        if expires_at - exported_at > MAX_VALIDITY:
            raise PackageError("A package may be valid for 30 days at most")
        self._destination = destination
        self._key = key
        self._header = {
            "type": "header",
            "format": FORMAT,
            "version": VERSION,
            "instance": {"url": instance_url, "id": instance_id},
            "site": {"id": int(site_id), "name": site_name},
            "exported_at": format_time(exported_at),
            "expires_at": format_time(expires_at),
            "exported_by": exported_by,
        }
        if extra:
            for name in extra:
                if name in self._header:
                    raise PackageError(f"Extra header field {name!r} would replace a standard one")
            self._header.update(extra)
        self._counts = {name: 0 for name in RECORD_TYPES}
        self._position = 0
        self._body_bytes = 0
        self._encrypting = None
        self._gzip = None

    def __enter__(self) -> "PackageWriter":
        self._destination.write(MAGIC)
        self._encrypting = _primitive(self._key).new_encrypting_stream(_KeepOpen(self._destination), MAGIC)
        # mtime=0 and no file name: the gzip header carries nothing about the export.
        self._gzip = gzip.GzipFile(fileobj=self._encrypting, mode="wb", mtime=0, filename="")
        self._write(_line(self._header))
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        if exc_type is None:
            self._write(_line({"type": "end", "counts": {k: v for k, v in self._counts.items()}}))
            self._gzip.close()
            self._encrypting.close()
        # On an error the encrypting stream is left unclosed: its final segment is never written,
        # so the partial file fails authentication instead of reading as a shorter export.

    def _write(self, line: bytes) -> None:
        self._body_bytes += len(line)
        self._gzip.write(line)

    @property
    def body_bytes(self) -> int:
        """Bytes of the decompressed body written so far, header included: what the app's
        ``maxBodyBytes`` limits."""
        return self._body_bytes

    @property
    def counts(self) -> Dict[str, int]:
        """Records written so far, by type (the ``end`` record's counts)."""
        return dict(self._counts)

    def _advance(self, record_type: str) -> None:
        if record_type not in self._counts:
            raise PackageError(f"Unknown record type {record_type!r}")
        index = RECORD_TYPES.index(record_type)
        if index < self._position:
            raise PackageError(f"{record_type!r} records must come before {RECORD_TYPES[self._position]!r}")
        self._position = index
        self._counts[record_type] += 1

    def record(self, record_type: str, obj: Dict[str, Any]) -> None:
        """One NetBox object, as the REST API represents it with the app's field set."""
        if record_type == "background":
            raise PackageError("Use background() for plan images")
        if not isinstance(obj, dict) or not isinstance(obj.get("id"), int):
            raise PackageError("A record object needs an integer id")
        if record_type == "site" and self._counts["site"]:
            raise PackageError("A package holds one site")
        self._advance(record_type)
        self._write(_line({"type": record_type, "object": obj}))

    def background(self, floorplan_id: int, content_type: str, data: bytes) -> None:
        """The background image of one floor plan of the package."""
        self._advance("background")
        self._write(
            _line(
                {
                    "type": "background",
                    "floorplan": int(floorplan_id),
                    "content_type": content_type,
                    "data": base64.b64encode(data).decode("ascii"),
                }
            )
        )


def file_fingerprint(source: IO[bytes]) -> str:
    """SHA-256 of a whole package file, lowercase hex (the ``fp`` of the import URI)."""
    digest = hashlib.sha256()
    for chunk in iter(lambda: source.read(1 << 16), b""):
        digest.update(chunk)
    return digest.hexdigest()


def import_uri(key: bytes, fingerprint: str) -> str:
    """The text of the import QR code: the key and the fingerprint of the file it opens."""
    if len(key) != KEY_BYTES or not re.fullmatch(r"[0-9a-f]{64}", fingerprint):
        raise PackageError("Invalid key or fingerprint")
    encoded = base64.urlsafe_b64encode(key).rstrip(b"=").decode("ascii")
    return f"{URI_PREFIX}k={encoded}&fp={fingerprint}"


def parse_import_uri(text: str) -> Tuple[bytes, str]:
    """Key and fingerprint of an import URI; :class:`PackageError` when it is not one."""
    if not text.startswith(URI_PREFIX):
        raise PackageError("Not a RackTrail import code")
    values: Dict[str, str] = {}
    for part in text[len(URI_PREFIX):].split("&"):
        name, sep, value = part.partition("=")
        if not sep or name not in ("k", "fp") or name in values:
            raise PackageError("Invalid import code")
        values[name] = value
    if set(values) != {"k", "fp"} or not re.fullmatch(r"[A-Za-z0-9_-]{43}", values["k"]):
        raise PackageError("Invalid import code")
    if not re.fullmatch(r"[0-9a-f]{64}", values["fp"]):
        raise PackageError("Invalid import code")
    key = base64.urlsafe_b64decode(values["k"] + "=")
    if len(key) != KEY_BYTES:
        raise PackageError("Invalid import code")
    return key, values["fp"]


def read_package(source: IO[bytes], key: bytes) -> Iterator[Dict[str, Any]]:
    """Reference reader, for tests and checks: yields the header, every record, then ``end``.

    Raises :class:`PackageError` for anything outside the format, and Tink's errors when the
    ciphertext does not authenticate. The app's reader (Kotlin) applies the same rules plus its
    size limits and checks against the session.
    """
    if source.read(len(MAGIC)) != MAGIC:
        raise PackageError("Not a RackTrail site package, or another version")
    decrypting = _primitive(key).new_decrypting_stream(_KeepOpen(source), MAGIC)
    body = gzip.GzipFile(fileobj=decrypting, mode="rb")
    reader = io.TextIOWrapper(body, encoding="utf-8", newline="\n")
    first = reader.readline()
    if not first:
        raise PackageError("Empty package")
    header = json.loads(first)
    if header.get("type") != "header" or header.get("format") != FORMAT or header.get("version") != VERSION:
        raise PackageError("Missing or unsupported header")
    for name in _HEADER_KEYS:
        if name not in header:
            raise PackageError(f"Header without {name!r}")
    yield header
    counts = {name: 0 for name in RECORD_TYPES}
    position = 0
    for line in reader:
        record = json.loads(line)
        record_type = record.get("type")
        if record_type == "end":
            if record.get("counts") != counts:
                raise PackageError("Record counts do not match the end record")
            if reader.read(1):
                raise PackageError("Data after the end record")
            yield record
            return
        if record_type not in counts:
            raise PackageError(f"Unknown record type {record_type!r}")
        index = RECORD_TYPES.index(record_type)
        if index < position:
            raise PackageError("Records out of order")
        position = index
        counts[record_type] += 1
        yield record
    raise PackageError("Package without an end record")
