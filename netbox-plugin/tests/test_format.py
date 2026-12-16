"""Tests of the site package format (issue #16). Fictitious data and test-only keys.

    cd netbox-plugin && python -m unittest discover -s tests -t .
"""

import base64
import datetime as dt
import gzip
import io
import json
import pathlib
import unittest


from racktrail_package import (
    MAGIC,
    PackageError,
    PackageWriter,
    import_uri,
    new_key,
    parse_import_uri,
    read_package,
)
from racktrail_package import format as format_module
from racktrail_package.format import file_fingerprint

VECTORS = pathlib.Path(__file__).resolve().parent / "vectors"
EXPORTED = dt.datetime(2026, 12, 16, 12, 0, tzinfo=dt.timezone.utc)


def package(key: bytes, records=(), **header) -> bytes:
    out = io.BytesIO()
    fields = dict(
        instance_url="https://netbox.example.test/",
        instance_id="test",
        site_id=1,
        site_name="Fictitious HQ",
        exported_at=EXPORTED,
        expires_at=EXPORTED + dt.timedelta(days=7),
        exported_by="field.tech",
    )
    fields.update(header)
    with PackageWriter(out, key, **fields) as writer:
        for record_type, obj in records:
            writer.record(record_type, obj)
    return out.getvalue()


class FormatTest(unittest.TestCase):
    def test_round_trip(self):
        key = new_key()
        data = package(key, [("site", {"id": 1, "name": "Fictitious HQ"}), ("device", {"id": 100, "name": "RT-01"})])
        self.assertTrue(data.startswith(MAGIC))
        records = list(read_package(io.BytesIO(data), key))
        self.assertEqual("header", records[0]["type"])
        self.assertEqual("2026-12-16T12:00:00Z", records[0]["exported_at"])
        self.assertEqual("2026-12-23T12:00:00Z", records[0]["expires_at"])
        self.assertEqual(["site", "device", "end"], [r["type"] for r in records[1:]])
        self.assertEqual(1, records[-1]["counts"]["device"])
        self.assertEqual(0, records[-1]["counts"]["cable"])

    def test_the_writer_keeps_the_order_and_one_site(self):
        key = new_key()
        with self.assertRaises(PackageError):
            package(key, [("device", {"id": 1}), ("site", {"id": 1})])
        with self.assertRaises(PackageError):
            package(key, [("site", {"id": 1}), ("site", {"id": 2})])
        with self.assertRaises(PackageError):
            package(key, [("secret", {"id": 1})])
        with self.assertRaises(PackageError):
            package(key, [("site", {"name": "no id"})])

    def test_validity_is_30_days_at_most(self):
        with self.assertRaises(PackageError):
            package(new_key(), expires_at=EXPORTED + dt.timedelta(days=31))
        with self.assertRaises(PackageError):
            package(new_key(), expires_at=EXPORTED)

    def test_body_bytes_counts_the_decompressed_body(self):
        key = new_key()
        out = io.BytesIO()
        with PackageWriter(
            out,
            key,
            instance_url="https://netbox.example.test/",
            instance_id="test",
            site_id=1,
            site_name="Fictitious HQ",
            exported_at=EXPORTED,
            expires_at=EXPORTED + dt.timedelta(days=7),
            exported_by="field.tech",
        ) as writer:
            writer.record("site", {"id": 1, "name": "Fictitious HQ"})
            writer.record("device", {"id": 100, "name": "RT-01" * 500})
        source = io.BytesIO(out.getvalue())
        source.read(len(MAGIC))
        decrypting = format_module._primitive(key).new_decrypting_stream(format_module._KeepOpen(source), MAGIC)
        body = gzip.GzipFile(fileobj=decrypting, mode="rb").read()
        self.assertEqual(len(body), writer.body_bytes)
        self.assertGreater(writer.body_bytes, len(out.getvalue()))

    def test_a_failed_export_does_not_read_as_complete(self):
        key = new_key()
        out = io.BytesIO()
        with self.assertRaises(RuntimeError):
            with PackageWriter(
                out, key, instance_url="https://netbox.example.test/", instance_id="t", site_id=1,
                site_name="S", exported_at=EXPORTED, expires_at=EXPORTED + dt.timedelta(days=1), exported_by="x",
            ) as writer:
                writer.record("site", {"id": 1})
                raise RuntimeError("database went away")
        with self.assertRaises(Exception):
            list(read_package(io.BytesIO(out.getvalue()), key))

    def test_a_wrong_key_or_a_changed_byte_fails(self):
        key = new_key()
        data = package(key, [("site", {"id": 1})])
        with self.assertRaises(Exception):
            list(read_package(io.BytesIO(data), new_key()))
        changed = bytearray(data)
        changed[len(data) // 2] ^= 1
        with self.assertRaises(Exception):
            list(read_package(io.BytesIO(bytes(changed)), key))
        with self.assertRaises(Exception):
            list(read_package(io.BytesIO(data[:-1]), key))

    def test_the_gzip_header_carries_no_name_or_time(self):
        # Decrypt by hand and look at the gzip header: MTIME 0, no FNAME flag.
        key = new_key()
        data = package(key, [("site", {"id": 1})])
        from racktrail_package.format import _KeepOpen, _primitive

        stream = _primitive(key).new_decrypting_stream(_KeepOpen(io.BytesIO(data[len(MAGIC):])), MAGIC)
        head = stream.read(10)
        self.assertEqual(b"\x1f\x8b", head[:2])
        self.assertEqual(0, head[3] & 0x08)  # FNAME
        self.assertEqual(b"\x00\x00\x00\x00", head[4:8])  # MTIME

    def test_import_uri(self):
        key = bytes(range(32))
        uri = import_uri(key, "ab" * 32)
        self.assertEqual("racktrail-import:v1?k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8&fp=" + "ab" * 32, uri)
        self.assertEqual((key, "ab" * 32), parse_import_uri(uri))
        for bad in [
            "racktrail-import:v2?k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8&fp=" + "ab" * 32,
            "racktrail-import:v1?k=short&fp=" + "ab" * 32,
            "racktrail-import:v1?k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8&fp=" + "AB" * 32,
            "racktrail-import:v1?k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8",
            "https://netbox.example.test/",
        ]:
            with self.assertRaises(PackageError):
                parse_import_uri(bad)


class VectorsTest(unittest.TestCase):
    """The same records written by this module and by the app (Kotlin) open in both."""

    def setUp(self):
        self.spec = json.loads((VECTORS / "records.json").read_text(encoding="utf-8"))

    def check(self, name):
        data = (VECTORS / f"{name}.rtsite").read_bytes()
        key, fingerprint = parse_import_uri((VECTORS / f"{name}.uri").read_text(encoding="ascii").strip())
        self.assertEqual(base64.urlsafe_b64decode(self.spec["key"] + "="), key)
        self.assertEqual(fingerprint, file_fingerprint(io.BytesIO(data)))
        records = list(read_package(io.BytesIO(data), key))
        header = records[0]
        for name_ in ("instance", "site", "exported_at", "expires_at", "exported_by"):
            self.assertEqual(self.spec["header"][name_], header[name_])
        self.assertEqual(self.spec["records"], records[1:-1])
        self.assertEqual("end", records[-1]["type"])

    def test_the_plugins_vector(self):
        self.check("python-v1")

    def test_the_apps_vector(self):
        self.check("kotlin-v1")


if __name__ == "__main__":
    unittest.main()
