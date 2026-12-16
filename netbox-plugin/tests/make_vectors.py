"""Writes the Python test vector of the site package format (run once; the file is committed).

    python3 netbox-plugin/tests/make_vectors.py

The Kotlin vector is written by the app's tests (SitePackageVectorsTest, with
-Dracktrail.writeVectors=true). Both packages hold the records of vectors/records.json.
"""

import base64
import datetime as dt
import io
import json
import pathlib
import sys

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

from racktrail_package import PackageWriter, import_uri  # noqa: E402
from racktrail_package.format import file_fingerprint  # noqa: E402


def parse_time(text: str) -> dt.datetime:
    return dt.datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc)


def write(spec: dict, out: io.BufferedIOBase) -> None:
    key = base64.urlsafe_b64decode(spec["key"] + "=")
    header = spec["header"]
    with PackageWriter(
        out,
        key,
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
        write(spec, out)
    with open(target, "rb") as source:
        fingerprint = file_fingerprint(source)
    key = base64.urlsafe_b64decode(spec["key"] + "=")
    (vectors / "python-v1.uri").write_text(import_uri(key, fingerprint) + "\n", encoding="ascii")
    print(target)


if __name__ == "__main__":
    main()
