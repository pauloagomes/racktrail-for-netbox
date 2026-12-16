"""Writer and reference reader of the RackTrail site package, format version 1.

Layout of a package file (see docs/site-package-format.md):

* 8 bytes of plaintext magic, ``RTSITE\\0\\1`` (the last byte is the format version);
* a 2-byte big-endian length, then the recipient block: JSON that lists, for each phone the package
  is for, the phone id and the package key wrapped with that phone's RSA key (RSA-OAEP, SHA-256,
  MGF1 with SHA-1);
* then Tink streaming AEAD (AES256_GCM_HKDF_1MB) over the body, with every byte before it (magic,
  length and recipient block) as associated data.

The body, once decrypted, is gzip-compressed UTF-8 NDJSON: one ``header`` record, the data records
in a fixed order of types, and one ``end`` record with the count of each type. The package key is
32 random bytes per export and is never written in the clear: only the registered phones the
export was for can unwrap it.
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
import struct
import urllib.parse
from typing import IO, Any, Dict, Iterator, List, Optional, Sequence, Tuple

import tink
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from tink import secret_key_access
from tink import streaming_aead
from tink.proto import aes_gcm_hkdf_streaming_pb2, common_pb2, tink_pb2

FORMAT = "racktrail-site-package"
VERSION = 1
MAGIC = b"RTSITE\x00" + bytes([VERSION])
KEY_BYTES = 32
SEGMENT_BYTES = 1 << 20
PHONE_CODE_PREFIX = "racktrail-phone:v1?"
MAX_MODEL_CHARS = 64

#: Longest recipient block, and most phones one package can be for.
MAX_RECIPIENT_BYTES = 16 * 1024
MAX_RECIPIENTS = 64
MIN_RSA_BITS = 3072
MAX_RSA_BITS = 4096

# What the Android Keystore supports from Android 6: OAEP with SHA-256, MGF1 with SHA-1.
_OAEP = padding.OAEP(mgf=padding.MGF1(hashes.SHA1()), algorithm=hashes.SHA256(), label=None)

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
    """A package or phone code that does not follow format version 1."""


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


def phone_id(public_key: bytes) -> str:
    """How packages name a phone: SHA-256 of its public key (DER SubjectPublicKeyInfo), hex."""
    return hashlib.sha256(public_key).hexdigest()


def phone_fingerprint(public_key: bytes) -> str:
    """What the administrator compares with the phone's screen: ``AB12 CD34 EF56 7890``."""
    digits = phone_id(public_key)[:16].upper()
    return " ".join(digits[i : i + 4] for i in range(0, 16, 4))


def load_phone_key(public_key: bytes) -> rsa.RSAPublicKey:
    """The RSA public key of a phone; :class:`PackageError` unless it is one the app makes."""
    try:
        loaded = serialization.load_der_public_key(public_key)
    except (ValueError, TypeError) as error:
        raise PackageError("Not a public key") from error
    if not isinstance(loaded, rsa.RSAPublicKey) or not MIN_RSA_BITS <= loaded.key_size <= MAX_RSA_BITS:
        raise PackageError(f"Phone keys are RSA {MIN_RSA_BITS} to {MAX_RSA_BITS} bits")
    canonical = loaded.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    if canonical != public_key:
        raise PackageError("Not a public key in DER SubjectPublicKeyInfo form")
    return loaded


def phone_code(public_key: bytes, model: Optional[str] = None) -> str:
    """The registration code a phone shows (the app writes it; this is for tests and tools)."""
    encoded = base64.urlsafe_b64encode(public_key).rstrip(b"=").decode("ascii")
    name = (model or "").strip()[:MAX_MODEL_CHARS]
    return PHONE_CODE_PREFIX + "k=" + encoded + ("&m=" + urllib.parse.quote(name, safe="") if name else "")


def parse_phone_code(text: str) -> Tuple[bytes, Optional[str]]:
    """Public key and phone model of a registration code; :class:`PackageError` when it is not one."""
    text = text.strip()
    if not text.startswith(PHONE_CODE_PREFIX) or len(text) > 4096:
        raise PackageError("Not a RackTrail phone code")
    values: Dict[str, str] = {}
    for part in text[len(PHONE_CODE_PREFIX):].split("&"):
        name, sep, value = part.partition("=")
        if not sep or name not in ("k", "m") or name in values:
            raise PackageError("Invalid phone code")
        values[name] = value
    if not re.fullmatch(r"[A-Za-z0-9_-]+", values.get("k", "")):
        raise PackageError("Invalid phone code")
    try:
        key = base64.urlsafe_b64decode(values["k"] + "=" * (-len(values["k"]) % 4))
    except ValueError as error:
        raise PackageError("Invalid phone code") from error
    load_phone_key(key)
    model = None
    if "m" in values:
        try:
            model = urllib.parse.unquote(values["m"], errors="strict").strip()[:MAX_MODEL_CHARS] or None
        except UnicodeDecodeError as error:
            raise PackageError("Invalid phone code") from error
    return key, model


def _recipient_block(phones: Sequence[bytes], key: bytes) -> bytes:
    if not 1 <= len(phones) <= MAX_RECIPIENTS:
        raise PackageError(f"A package is for 1 to {MAX_RECIPIENTS} phones")
    ids = [phone_id(phone) for phone in phones]
    if len(set(ids)) != len(ids):
        raise PackageError("A phone is listed twice")
    recipients = [
        {"phone": pid, "key": base64.b64encode(load_phone_key(phone).encrypt(key, _OAEP)).decode("ascii")}
        for phone, pid in zip(phones, ids)
    ]
    block = json.dumps({"recipients": recipients}, separators=(",", ":")).encode("utf-8")
    if len(block) > MAX_RECIPIENT_BYTES:
        raise PackageError("Too many phones")
    return block


def _preamble(block: bytes) -> bytes:
    return MAGIC + struct.pack(">H", len(block)) + block


def _no_duplicates(pairs: List[Tuple[str, Any]]) -> Dict[str, Any]:
    result: Dict[str, Any] = {}
    for name, value in pairs:
        if name in result:
            raise PackageError("Repeated key in the recipient block")
        result[name] = value
    return result


def _recipients(block: bytes) -> Dict[str, bytes]:
    try:
        parsed = json.loads(block.decode("utf-8"), object_pairs_hook=_no_duplicates)
        entries = parsed["recipients"]
    except (UnicodeDecodeError, ValueError, KeyError, TypeError) as error:
        raise PackageError("Unreadable recipient block") from error
    if not isinstance(entries, list) or not 1 <= len(entries) <= MAX_RECIPIENTS:
        raise PackageError("Unreadable recipient block")
    recipients: Dict[str, bytes] = {}
    for entry in entries:
        if not isinstance(entry, dict) or not isinstance(entry.get("phone"), str) or not isinstance(entry.get("key"), str):
            raise PackageError("Unreadable recipient block")
        if not re.fullmatch(r"[0-9a-f]{64}", entry["phone"]) or entry["phone"] in recipients:
            raise PackageError("Unreadable recipient block")
        try:
            recipients[entry["phone"]] = base64.b64decode(entry["key"], validate=True)
        except ValueError as error:
            raise PackageError("Unreadable recipient block") from error
    return recipients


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
    """Writes one package to ``destination`` (a binary file opened for writing), for the phones whose
    public keys (DER SubjectPublicKeyInfo) are ``phones``.

    Use as a context manager: the ``end`` record and the final encrypted segment are written on a
    clean exit only, so a failed export never leaves a file that decrypts as complete.
    """

    def __init__(
        self,
        destination: IO[bytes],
        phones: Sequence[bytes],
        *,
        instance_url: str,
        instance_id: str,
        site_id: int,
        site_name: str,
        exported_at: _dt.datetime,
        expires_at: _dt.datetime,
        exported_by: str,
        extra: Optional[Dict[str, Any]] = None,
        key: Optional[bytes] = None,
    ):
        if expires_at <= exported_at:
            raise PackageError("expires_at must be after exported_at")
        if expires_at - exported_at > MAX_VALIDITY:
            raise PackageError("A package may be valid for 30 days at most")
        self._destination = destination
        self._key = key if key is not None else new_key()
        self._preamble = _preamble(_recipient_block(list(phones), self._key))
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
        self._destination.write(self._preamble)
        self._encrypting = _primitive(self._key).new_encrypting_stream(_KeepOpen(self._destination), self._preamble)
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


def read_package(source: IO[bytes], phone_key: rsa.RSAPrivateKey) -> Iterator[Dict[str, Any]]:
    """Reference reader, for tests and checks: yields the header, every record, then ``end``.

    ``phone_key`` is the private key of one phone the package is for. Raises :class:`PackageError`
    for anything outside the format or a package for other phones, and Tink's errors when the
    ciphertext does not authenticate. The app's reader (Kotlin) applies the same rules plus its
    size limits and checks against the session.
    """
    if source.read(len(MAGIC)) != MAGIC:
        raise PackageError("Not a RackTrail site package, or another version")
    length_bytes = source.read(2)
    if len(length_bytes) != 2:
        raise PackageError("Unreadable recipient block")
    (length,) = struct.unpack(">H", length_bytes)
    block = source.read(length)
    if not 1 <= length <= MAX_RECIPIENT_BYTES or len(block) != length:
        raise PackageError("Unreadable recipient block")
    own = phone_id(
        phone_key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    )
    wrapped = _recipients(block).get(own)
    if wrapped is None:
        raise PackageError("The package is not for this phone")
    try:
        key = phone_key.decrypt(wrapped, _OAEP)
    except ValueError as error:
        raise PackageError("The package key does not unwrap") from error
    decrypting = _primitive(key).new_decrypting_stream(_KeepOpen(source), _preamble(block))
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
