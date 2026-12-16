"""Builds one site package (docs/site-package-format.md) from NetBox's own REST API views.

Each list is read by calling the API view in-process with the exporting user, the same filters
and the same ``?fields=`` as the app's download (``NetBoxFieldRepository``). So every object has
exactly the API's shape, and the user's object permissions apply as they do to the app.
"""

import dataclasses
import datetime
import hashlib
import hmac
import json
import os
import tempfile
import uuid
from typing import Callable, Dict, Iterator, List, Optional, Sequence, Tuple
from urllib.parse import urlsplit

from django.conf import settings
from django.db import connection, transaction
from django.test import RequestFactory
from django.urls import Resolver404, resolve
from django.utils import timezone
from netbox.context import current_request
from netbox.plugins import get_plugin_config
from rest_framework.renderers import JSONRenderer

from racktrail_package import MAX_VALIDITY, PackageWriter, new_key
from racktrail_package.format import MAX_RECIPIENTS

from .models import RackTrailPhone, SitePackageExport

PLUGIN = "netbox_racktrail"

# The app's download field sets (NetBoxFieldRepository.*_FIELDS). Keep them in step: the app only
# reads these, and anything more would only make the package larger.
LOCATION_FIELDS = "id,name,site,parent"
RACK_FIELDS = "id,name,site,u_height,location"
DEVICE_FIELDS = "id,name,display,role,device_type,site,rack,position,face,primary_ip,asset_tag,location"
PORT_FIELDS = "id,name,device,cable,cable_end,link_peers,link_peers_type"
CABLE_FIELDS = "id,label,type,color,length,length_unit,description,a_terminations,b_terminations"
IP_FIELDS = "id,address,vrf,dns_name,assigned_object_type,assigned_object_id,assigned_object"
PORTS = (
    ("interface", "dcim/interfaces/", PORT_FIELDS + ",connected_endpoints"),
    ("front_port", "dcim/front-ports/", PORT_FIELDS + ",rear_ports"),
    ("rear_port", "dcim/rear-ports/", PORT_FIELDS),
)

PAGE_SIZE = 1000
ID_BATCH = 500
# The app's limits (SitePackageLimits): a larger package would only be refused on the phone.
MAX_RECORDS = 1_200_000
MAX_FILE_BYTES = 512 * 1024 * 1024
MAX_BODY_BYTES = 1024 * 1024 * 1024
# The app's background limits (DEFAULT_MAX_IMAGE_BYTES, PlanImageType).
MAX_IMAGE_BYTES = 10 * 1024 * 1024
IMAGE_SIGNATURES = (
    (b"\x89PNG\r\n\x1a\n", "image/png"),
    (b"\xff\xd8\xff", "image/jpeg"),
)


class ExportError(Exception):
    """An export that can't be made, with a message for the person who asked for it."""


@dataclasses.dataclass
class ExportResult:
    record: SitePackageExport
    path: str
    skipped_backgrounds: int


def setting(name):
    return get_plugin_config(PLUGIN, name)


def export_dir() -> str:
    folder = setting("export_dir")
    if folder:
        os.makedirs(folder, mode=0o700, exist_ok=True)
        return folder
    folder = os.path.join(tempfile.gettempdir(), "netbox-racktrail")
    os.makedirs(folder, mode=0o700, exist_ok=True)
    # A shared temporary directory: refuse a folder someone else made there first.
    if hasattr(os, "getuid") and os.stat(folder).st_uid != os.getuid():
        raise ExportError("The export folder belongs to another user. Set the plugin's export_dir.")
    return folder


def package_path(record: SitePackageExport) -> str:
    return os.path.join(export_dir(), f"{record.file_id}.rtsite")


def instance_id() -> str:
    """A stable id for this NetBox, derived from SECRET_KEY without revealing it."""
    digest = hmac.new(settings.SECRET_KEY.encode(), b"racktrail-instance-id", hashlib.sha256).digest()
    return str(uuid.UUID(bytes=digest[:16], version=4))


def normalize_url(url: str) -> str:
    """The app's NetBoxClient.normalizeUrl: https, no credentials, query or fragment, ends in '/'."""
    parts = urlsplit(url.strip())
    if parts.scheme != "https" or not parts.hostname or "@" in parts.netloc or parts.query or parts.fragment:
        raise ExportError(
            "RackTrail only signs in to NetBox over HTTPS. Set the plugin's instance_url to the "
            "address technicians use in the app."
        )
    path = parts.path.rstrip("/")
    if path.endswith("/api"):
        path = path[: -len("/api")].rstrip("/")
    host = parts.hostname.lower()
    if ":" in host:
        host = f"[{host}]"
    port = parts.port
    netloc = host if port in (None, 443) else f"{host}:{port}"
    return f"https://{netloc}{path}/"


def validity(days) -> datetime.timedelta:
    maximum = min(int(setting("max_validity_days")), MAX_VALIDITY.days)
    try:
        days = int(days)
    except (TypeError, ValueError):
        raise ExportError("The validity must be a whole number of days.")
    if not 1 <= days <= maximum:
        raise ExportError(f"A package can be valid for 1 to {maximum} days.")
    return datetime.timedelta(days=days)


def purge_expired(now: Optional[datetime.datetime] = None) -> int:
    """Deletes the files of expired packages. Returns how many were deleted."""
    now = now or timezone.now()
    removed = 0
    for record in SitePackageExport.objects.filter(file_deleted__isnull=True, expires_at__lte=now):
        delete_file(record, now)
        removed += 1
    return removed


def delete_file(record: SitePackageExport, now: Optional[datetime.datetime] = None) -> None:
    try:
        os.remove(package_path(record))
    except FileNotFoundError:
        pass
    record.file_deleted = now or timezone.now()
    record.save(update_fields=["file_deleted"])


class _Api:
    """Calls NetBox REST API list and detail views in-process, as ``user``."""

    def __init__(self, user, instance_url: str):
        parts = urlsplit(instance_url)
        self._user = user
        self._prefix = "/" + settings.BASE_PATH + "api/"
        self._factory = RequestFactory(HTTP_HOST=parts.netloc, SERVER_PORT=str(parts.port or 443))

    def _call(self, path: str, params: Dict[str, str]):
        full = self._prefix + path
        try:
            match = resolve(full)
        except Resolver404:
            return None
        request = self._factory.get(full, data=params, secure=True)
        request.user = self._user
        token = current_request.set(request)
        try:
            response = match.func(request, *match.args, **match.kwargs)
        finally:
            current_request.reset(token)
        if response.status_code == 200:
            # Rendered as the API sends it (translated labels, decimals, dates), then read back.
            return json.loads(JSONRenderer().render(response.data))
        if response.status_code in (401, 403):
            raise ExportError(f"Your NetBox user can't read /api/{path}. RackTrail needs view permission on it.")
        if response.status_code == 404:
            return None
        raise ExportError(f"NetBox answered {response.status_code} to /api/{path}.")

    def exists(self, path: str) -> bool:
        try:
            resolve(self._prefix + path)
            return True
        except Resolver404:
            return False

    def get(self, path: str):
        return self._call(path, {})

    def list(self, path: str, params: List[Tuple[str, str]], fields: Optional[str] = None) -> Iterator[dict]:
        """Every object of a list, in id order, a page at a time (keyset pages: ``id__gt``)."""
        last = 0
        while True:
            query = {}
            for name, value in params:
                query.setdefault(name, []).append(value)
            query.update({"limit": [str(PAGE_SIZE)], "ordering": ["id"], "id__gt": [str(last)]})
            if fields:
                query["fields"] = [fields]
            data = self._call(path, query)
            if data is None:
                raise ExportError(f"/api/{path} is not available in this NetBox.")
            results = data["results"]
            for obj in results:
                yield obj
            if not results or not data.get("next"):
                return
            last = results[-1]["id"]


def _batches(ids: List[int], size: int = ID_BATCH) -> Iterator[List[int]]:
    for start in range(0, len(ids), size):
        yield ids[start : start + size]


def _image_type(data: bytes) -> Optional[str]:
    for signature, content_type in IMAGE_SIGNATURES:
        if data.startswith(signature):
            return content_type
    if len(data) >= 12 and data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp"
    return None


def _read_background(plan, maximum: int) -> Optional[Tuple[str, bytes]]:
    """The plan's background as (content type, bytes), or None when the app wouldn't take it."""
    image = getattr(plan, "background_image", None)
    if not image:
        return None
    try:
        with image.open("rb") as handle:
            data = handle.read(maximum + 1)
    except (OSError, ValueError):
        return None
    if len(data) > maximum:
        return None
    content_type = _image_type(data)
    return (content_type, data) if content_type else None


def _collect(writer: PackageWriter, api: _Api, user, site_id: int, include_backgrounds: bool,
             count: Callable[[int], None]) -> int:
    """Writes every record of the site, inside _run_collect's transaction."""
    site = api.get(f"dcim/sites/{site_id}/")
    if site is None:
        raise ExportError("This site doesn't exist or your NetBox user can't see it.")
    writer.record("site", site)
    count(1)
    by_site = [("site_id", str(site_id))]

    for record_type, path, fields in (
        ("location", "dcim/locations/", LOCATION_FIELDS),
        ("rack", "dcim/racks/", RACK_FIELDS),
    ):
        for obj in api.list(path, by_site, fields):
            writer.record(record_type, obj)
            count(1)

    devices = list(api.list("dcim/devices/", by_site + [("exclude", "config_context")], DEVICE_FIELDS))
    count(len(devices))
    type_ids = sorted({d["device_type"]["id"] for d in devices if d.get("device_type")})
    for batch in _batches(type_ids):
        for obj in api.list("dcim/device-types/", [("id", str(i)) for i in batch]):
            writer.record("device_type", obj)
            count(1)
    for obj in devices:
        writer.record("device", obj)
    device_ids = [d["id"] for d in devices]
    del devices

    for record_type, path, fields in PORTS:
        for obj in api.list(path, by_site, fields):
            writer.record(record_type, obj)
            count(1)
    for obj in api.list("dcim/cables/", by_site, CABLE_FIELDS):
        writer.record("cable", obj)
        count(1)
    for batch in _batches(device_ids):
        for obj in api.list("ipam/ip-addresses/", [("device_id", str(i)) for i in batch], IP_FIELDS):
            writer.record("ip_address", obj)
            count(1)

    skipped = 0
    if api.exists("plugins/map/floorplans/"):
        plan_ids = []
        for obj in api.list("plugins/map/floorplans/", by_site):
            writer.record("floorplan", obj)
            plan_ids.append(obj["id"])
            count(1)
        for batch in _batches(plan_ids):
            for obj in api.list("plugins/map/floorplan-tiles/", [("floorplan_id", str(i)) for i in batch]):
                writer.record("floorplan_tile", obj)
                count(1)
        if include_backgrounds and plan_ids:
            from django.apps import apps

            plans = apps.get_model("netbox_map", "FloorPlan").objects.restrict(user, "view").filter(pk__in=plan_ids)
            for plan in plans.order_by("pk"):
                if not plan.background_image:
                    continue
                background = _read_background(plan, MAX_IMAGE_BYTES)
                if background is None:
                    skipped += 1
                    continue
                writer.background(plan.pk, background[0], background[1])
                count(1)
    return skipped


def _snapshot() -> bool:
    """True when the export's transaction can be REPEATABLE READ: PostgreSQL, and not already
    inside a transaction (the isolation level has to be the transaction's first statement)."""
    return connection.vendor == "postgresql" and not connection.in_atomic_block


def check_phones(phones: Sequence[RackTrailPhone]) -> List[RackTrailPhone]:
    """The phones a package is for: 1 to 64 registered phones, none revoked, each once."""
    chosen = list(dict.fromkeys(phones))
    if not chosen:
        raise ExportError("Choose at least one registered phone: the package opens only on the phones it is for.")
    if len(chosen) > MAX_RECIPIENTS:
        raise ExportError(f"A package can be for {MAX_RECIPIENTS} phones at most.")
    current = {p.pk: p for p in RackTrailPhone.objects.filter(pk__in=[p.pk for p in chosen], revoked__isnull=True)}
    for phone in chosen:
        if phone.pk not in current:
            raise ExportError(f"The phone {phone.name} is revoked or no longer registered.")
    return [current[p.pk] for p in chosen]


def export_site(user, site_id: int, *, instance_url: str, days, phones: Sequence[RackTrailPhone],
                include_backgrounds: Optional[bool] = None, now: Optional[datetime.datetime] = None) -> ExportResult:
    """Exports one site as ``user`` for ``phones`` and records it. The package key is never
    stored: the file carries it wrapped for each phone."""
    url = normalize_url(instance_url)
    lifetime = validity(days)
    phones = check_phones(phones)
    if include_backgrounds is None:
        include_backgrounds = bool(setting("include_backgrounds"))
    now = (now or timezone.now()).replace(microsecond=0)
    purge_expired(now)

    api = _Api(user, url)
    site_name = _site_name(api, site_id)
    record = SitePackageExport(
        site_id=site_id,
        site_name=site_name,
        user=user,
        username=user.get_username(),
        instance_url=url,
        expires_at=now + lifetime,
        phone_names=[p.name for p in phones],
        size=0,
    )
    path = package_path(record)
    partial = path + ".partial"
    key = new_key()
    total = 0

    writer = None

    def count(n: int) -> None:
        nonlocal total
        total += n
        if total > MAX_RECORDS:
            raise ExportError("This site has more objects than the app can import in one package.")
        if writer is not None:
            too_large(writer)

    def too_large(w) -> None:
        # The app also limits the decompressed body, which compressible inventory can exceed
        # while the file itself stays small.
        if w.body_bytes > MAX_BODY_BYTES:
            raise ExportError("This site's package would be larger than the app can import.")

    try:
        with open(partial, "wb") as handle:
            os.chmod(partial, 0o600)
            writer = PackageWriter(
                handle,
                [bytes(p.public_key) for p in phones],
                key=key,
                instance_url=url,
                instance_id=instance_id(),
                site_id=site_id,
                site_name=site_name,
                exported_at=now,
                expires_at=now + lifetime,
                exported_by=user.get_username(),
            )
            with writer:
                skipped = _run_collect(writer, api, user, site_id, include_backgrounds, count)
            too_large(writer)
            counts = writer.counts
        size = os.path.getsize(partial)
        if size > MAX_FILE_BYTES:
            raise ExportError("This site's package would be larger than the app can import.")
        os.replace(partial, path)
    except BaseException:
        try:
            os.remove(partial)
        except FileNotFoundError:
            pass
        raise

    record.size = size
    record.counts = counts
    with transaction.atomic():
        record.save()
        record.phones.set(phones)
    return ExportResult(record=record, path=path, skipped_backgrounds=skipped)


def _site_name(api: _Api, site_id: int) -> str:
    site = api.get(f"dcim/sites/{site_id}/")
    if site is None:
        raise ExportError("This site doesn't exist or your NetBox user can't see it.")
    return site["name"]


def _run_collect(writer, api, user, site_id, include_backgrounds, count) -> int:
    """One transaction for every read, so the package is a consistent snapshot of the site (the
    app's paged download can't promise that)."""
    snapshot = _snapshot()
    with transaction.atomic():
        if snapshot:
            with connection.cursor() as cursor:
                cursor.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        return _collect(writer, api, user, site_id, include_backgrounds, count)


def download_name(record: SitePackageExport) -> str:
    safe = "".join(c if c.isalnum() or c in "-_" else "-" for c in record.site_name).strip("-")[:60] or "site"
    # The export's own id keeps two exports of one site (or of two sites whose names clean up to the
    # same text) from sharing a name.
    return f"racktrail-{safe}-{record.created:%Y%m%d-%H%M}-{record.file_id.hex[:8]}.rtsite"
