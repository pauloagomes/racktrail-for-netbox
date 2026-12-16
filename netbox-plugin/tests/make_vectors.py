"""Writes the Python test vector of the site package format (run once; the file is committed).

    python3 netbox-plugin/tests/make_vectors.py

The Kotlin vector is written by the app's tests (SitePackageVectorsTest, with
RACKTRAIL_WRITE_VECTORS=1). Both packages hold the records of vectors/records.json and are for the
fictitious phone whose test-only key is vectors/phone-test-key.pem.
"""

import base64
import datetime as dt
import io
import json
import pathlib
import sys

from cryptography.hazmat.primitives import serialization

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

from racktrail_package import PackageWriter  # noqa: E402


def parse_time(text: str) -> dt.datetime:
    return dt.datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc)


def test_phone(vectors: pathlib.Path):
    """The test-only phone's private key (never a real phone's)."""
    return serialization.load_pem_private_key((vectors / "phone-test-key.pem").read_bytes(), None)


def public_der(private_key) -> bytes:
    return private_key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


def write(spec: dict, phone: bytes, out: io.BufferedIOBase) -> None:
    header = spec["header"]
    with PackageWriter(
        out,
        [phone],
        instance_url=header["instance"]["url"],
        instance_id=header["instance"]["id"],
        site_id=header["site"]["id"],
        site_name=header["site"]["name"],
        exported_at=parse_time(header["exported_at"]),
        expires_at=parse_time(header["expires_at"]),
        exported_by=header["exported_by"],
    ) as writer:
        for record in spec["records"]:
            if record["type"] == "background":
                writer.background(record["floorplan"], record["content_type"], base64.b64decode(record["data"]))
            else:
                writer.record(record["type"], record["object"])


def main() -> None:
    vectors = HERE / "vectors"
    spec = json.loads((vectors / "records.json").read_text(encoding="utf-8"))
    target = vectors / "python-v1.rtsite"
    with open(target, "wb") as out:
        write(spec, public_der(test_phone(vectors)), out)
    print(target)


if __name__ == "__main__":
    main()
