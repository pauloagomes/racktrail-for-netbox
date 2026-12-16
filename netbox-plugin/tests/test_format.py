"""Tests of the site package format (issue #16). Fictitious data and test-only keys.

    cd netbox-plugin && python -m unittest discover -s tests -t .
"""

import datetime as dt
import gzip
import io
import json
import pathlib
import unittest


from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec, rsa

from racktrail_package import (
    MAGIC,
    PackageError,
    PackageWriter,
    new_key,
    parse_phone_code,
    phone_code,
    phone_fingerprint,
    phone_id,
    read_package,
)
from racktrail_package import format as format_module

VECTORS = pathlib.Path(__file__).resolve().parent / "vectors"
EXPORTED = dt.datetime(2026, 12, 16, 12, 0, tzinfo=dt.timezone.utc)


def public_der(private_key) -> bytes:
    return private_key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


# Two fictitious phones, made once (RSA 3072 takes a moment).
PHONE = rsa.generate_private_key(public_exponent=65537, key_size=3072)
OTHER = rsa.generate_private_key(public_exponent=65537, key_size=3072)


def package(phones=(PHONE,), records=(), key=None, **header) -> bytes:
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
    with PackageWriter(out, [public_der(p) for p in phones], key=key, **fields) as writer:
        for record_type, obj in records:
            writer.record(record_type, obj)
    return out.getvalue()


class FormatTest(unittest.TestCase):
    def test_round_trip(self):
        data = package(records=[("site", {"id": 1, "name": "Fictitious HQ"}), ("device", {"id": 100, "name": "RT-01"})])
        self.assertTrue(data.startswith(MAGIC))
        records = list(read_package(io.BytesIO(data), PHONE))
        self.assertEqual("header", records[0]["type"])
        self.assertEqual("2026-12-16T12:00:00Z", records[0]["exported_at"])
        self.assertEqual("2026-12-23T12:00:00Z", records[0]["expires_at"])
        self.assertEqual(["site", "device", "end"], [r["type"] for r in records[1:]])
        self.assertEqual(1, records[-1]["counts"]["device"])
        self.assertEqual(0, records[-1]["counts"]["cable"])

    def test_the_writer_keeps_the_order_and_one_site(self):
        with self.assertRaises(PackageError):
            package(records=[("device", {"id": 1}), ("site", {"id": 1})])
        with self.assertRaises(PackageError):
            package(records=[("site", {"id": 1}), ("site", {"id": 2})])
        with self.assertRaises(PackageError):
            package(records=[("secret", {"id": 1})])
        with self.assertRaises(PackageError):
            package(records=[("site", {"name": "no id"})])

    def test_validity_is_30_days_at_most(self):
        with self.assertRaises(PackageError):
            package(expires_at=EXPORTED + dt.timedelta(days=31))
        with self.assertRaises(PackageError):
            package(expires_at=EXPORTED)

    def test_body_bytes_counts_the_decompressed_body(self):
        key = new_key()
        out = io.BytesIO()
        with PackageWriter(
            out,
            [public_der(PHONE)],
            key=key,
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
        data = out.getvalue()
        preamble = data[: len(MAGIC) + 2 + int.from_bytes(data[len(MAGIC) : len(MAGIC) + 2], "big")]
        source = io.BytesIO(data[len(preamble) :])
        decrypting = format_module._primitive(key).new_decrypting_stream(format_module._KeepOpen(source), preamble)
        body = gzip.GzipFile(fileobj=decrypting, mode="rb").read()
        self.assertEqual(len(body), writer.body_bytes)
        self.assertGreater(writer.body_bytes, len(out.getvalue()))

    def test_a_failed_export_does_not_read_as_complete(self):
        out = io.BytesIO()
        with self.assertRaises(RuntimeError):
            with PackageWriter(
                out, [public_der(PHONE)], instance_url="https://netbox.example.test/", instance_id="t", site_id=1,
                site_name="S", exported_at=EXPORTED, expires_at=EXPORTED + dt.timedelta(days=1), exported_by="x",
            ) as writer:
                writer.record("site", {"id": 1})
                raise RuntimeError("database went away")
        with self.assertRaises(Exception):
            list(read_package(io.BytesIO(out.getvalue()), PHONE))

    def test_another_phone_or_a_changed_byte_fails(self):
        data = package(records=[("site", {"id": 1})])
        with self.assertRaises(PackageError):
            list(read_package(io.BytesIO(data), OTHER))
        changed = bytearray(data)
        changed[len(data) // 2] ^= 1
        with self.assertRaises(Exception):
            list(read_package(io.BytesIO(bytes(changed)), PHONE))
        with self.assertRaises(Exception):
            list(read_package(io.BytesIO(data[:-1]), PHONE))

    def test_a_package_for_two_phones_opens_on_both(self):
        data = package(phones=(PHONE, OTHER), records=[("site", {"id": 1})])
        for phone in (PHONE, OTHER):
            self.assertEqual("end", list(read_package(io.BytesIO(data), phone))[-1]["type"])
        with self.assertRaises(PackageError):
            package(phones=(PHONE, PHONE))
        with self.assertRaises(PackageError):
            package(phones=())

    def test_the_recipient_block_is_authenticated(self):
        # Another phone's entry added after export: the block is associated data of the body.
        data = package(records=[("site", {"id": 1})])
        length = int.from_bytes(data[len(MAGIC) : len(MAGIC) + 2], "big")
        start = len(MAGIC) + 2
        block = json.loads(data[start : start + length])
        extra = json.loads(package(phones=(OTHER,))[start:].split(b"]}", 1)[0] + b"]}")
        block["recipients"] += extra["recipients"]
        new_block = json.dumps(block, separators=(",", ":")).encode()
        tampered = MAGIC + len(new_block).to_bytes(2, "big") + new_block + data[start + length :]
        with self.assertRaises(Exception):
            list(read_package(io.BytesIO(tampered), PHONE))

    def test_only_rsa_3072_to_4096_phone_keys(self):
        for key in (
            rsa.generate_private_key(public_exponent=65537, key_size=2048),
            ec.generate_private_key(ec.SECP256R1()),
        ):
            with self.assertRaises(PackageError):
                package(phones=(key,))

    def test_the_gzip_header_carries_no_name_or_time(self):
        # Decrypt by hand and look at the gzip header: MTIME 0, no FNAME flag.
        key = new_key()
        data = package(records=[("site", {"id": 1})], key=key)
        from racktrail_package.format import _KeepOpen, _primitive

        preamble = len(MAGIC) + 2 + int.from_bytes(data[len(MAGIC) : len(MAGIC) + 2], "big")
        stream = _primitive(key).new_decrypting_stream(_KeepOpen(io.BytesIO(data[preamble:])), data[:preamble])
        head = stream.read(10)
        self.assertEqual(b"\x1f\x8b", head[:2])
        self.assertEqual(0, head[3] & 0x08)  # FNAME
        self.assertEqual(b"\x00\x00\x00\x00", head[4:8])  # MTIME

    def test_phone_codes(self):
        der = public_der(PHONE)
        code = phone_code(der, "Galaxy A54 5G & Co")
        self.assertTrue(code.startswith("racktrail-phone:v1?k="))
        self.assertTrue(code.endswith("&m=Galaxy%20A54%205G%20%26%20Co"))
        self.assertEqual((der, "Galaxy A54 5G & Co"), parse_phone_code(code))
        self.assertEqual((der, None), parse_phone_code(phone_code(der)))
        digits = phone_id(der)[:16].upper()
        self.assertEqual(" ".join([digits[0:4], digits[4:8], digits[8:12], digits[12:16]]), phone_fingerprint(der))
        small = public_der(rsa.generate_private_key(public_exponent=65537, key_size=2048))
        for bad in [
            "racktrail-phone:v2?k=" + code.split("k=")[1],
            "racktrail-phone:v1?k=AAAA",
            "racktrail-phone:v1?m=x",
            phone_code(small),
            code + "&x=1",
            "https://netbox.example.test/",
        ]:
            with self.assertRaises(PackageError):
                parse_phone_code(bad)


class VectorsTest(unittest.TestCase):
    """The same records written by this module and by the app (Kotlin) open in both."""

    def setUp(self):
        self.spec = json.loads((VECTORS / "records.json").read_text(encoding="utf-8"))
        # Test-only key of a fictitious phone, committed with the vectors.
        self.phone = serialization.load_pem_private_key((VECTORS / "phone-test-key.pem").read_bytes(), None)

    def check(self, name):
        data = (VECTORS / f"{name}.rtsite").read_bytes()
        self.assertEqual(self.spec["phone"], phone_id(public_der(self.phone)))
        records = list(read_package(io.BytesIO(data), self.phone))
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
