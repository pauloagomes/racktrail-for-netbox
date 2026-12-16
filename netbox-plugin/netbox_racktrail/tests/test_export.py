"""Exports a fictitious site and reads the package back with the reference reader."""

import datetime
import io
import os
import shutil
import tempfile

from core.models import ObjectType
from dcim.choices import InterfaceTypeChoices, PortTypeChoices
from dcim.models import (
    Cable,
    Device,
    DeviceRole,
    DeviceType,
    FrontPort,
    Interface,
    Location,
    Manufacturer,
    PortMapping,
    Rack,
    RearPort,
    Site,
)
from django.apps import apps
from django.contrib.auth import get_user_model
from django.core.files.base import ContentFile
from django.core.management import CommandError, call_command
from django.test import TestCase, override_settings
from django.urls import reverse
from django.utils import timezone
from ipam.models import IPAddress
from users.models import ObjectPermission

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

from racktrail_package import read_package

from netbox_racktrail import export
from netbox_racktrail.export import ExportError, export_site, normalize_url, purge_expired
from netbox_racktrail.models import RackTrailPhone, SitePackageExport

URL = "https://netbox.example.test/"
PNG = (
    b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01\x08\x06\x00\x00\x00\x1f\x15\xc4\x89"
    b"\x00\x00\x00\rIDATx\x9cc\xf8\x0f\x00\x00\x01\x01\x00\x05\x18\xd8N\x00\x00\x00\x00IEND\xaeB`\x82"
)
HAS_MAPS = apps.is_installed("netbox_map")


# Fictitious phones' keys, made once (RSA 3072 takes a moment). Test-only.
PHONE_KEY = rsa.generate_private_key(public_exponent=65537, key_size=3072)
OTHER_KEY = rsa.generate_private_key(public_exponent=65537, key_size=3072)


def public_der(private_key) -> bytes:
    return private_key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


def read(path, private_key=PHONE_KEY):
    with open(path, "rb") as handle:
        return list(read_package(handle, private_key))


def by_type(records):
    out = {}
    for record in records:
        out.setdefault(record["type"], []).append(record)
    return out


class ExportTestBase(TestCase):
    @classmethod
    def setUpTestData(cls):
        User = get_user_model()
        cls.admin = User.objects.create_user(username="field.admin", is_superuser=True)
        cls.site = Site.objects.create(name="Fictitious HQ", slug="fictitious-hq")
        cls.other_site = Site.objects.create(name="Other Site", slug="other-site")
        cls.floor = Location.objects.create(site=cls.site, name="Floor 1", slug="floor-1")
        cls.room = Location.objects.create(site=cls.site, name="Room A", slug="room-a", parent=cls.floor)
        cls.rack = Rack.objects.create(site=cls.site, location=cls.room, name="R01")
        cls.rack2 = Rack.objects.create(site=cls.site, location=cls.room, name="R02")
        maker = Manufacturer.objects.create(name="Acme", slug="acme")
        cls.switch_type = DeviceType.objects.create(manufacturer=maker, model="Switch 48", slug="switch-48", u_height=1)
        cls.panel_type = DeviceType.objects.create(manufacturer=maker, model="Panel 24", slug="panel-24", u_height=2)
        role = DeviceRole.objects.create(name="Access", slug="access")
        cls.sw1 = Device.objects.create(
            site=cls.site, location=cls.room, rack=cls.rack, position=10, face="front",
            device_type=cls.switch_type, role=role, name="sw-01",
        )
        cls.sw2 = Device.objects.create(
            site=cls.site, location=cls.room, rack=cls.rack2, position=10, face="front",
            device_type=cls.switch_type, role=role, name="sw-02",
        )
        cls.panel = Device.objects.create(
            site=cls.site, location=cls.room, rack=cls.rack, position=20, face="front",
            device_type=cls.panel_type, role=role, name="pp-01",
        )
        cls.elsewhere = Device.objects.create(
            site=cls.other_site, device_type=cls.switch_type, role=role, name="far-01",
        )
        cls.if1 = Interface.objects.create(device=cls.sw1, name="ge-0/0/1", type=InterfaceTypeChoices.TYPE_1GE_FIXED)
        cls.if2 = Interface.objects.create(device=cls.sw2, name="ge-0/0/1", type=InterfaceTypeChoices.TYPE_1GE_FIXED)
        Interface.objects.create(device=cls.elsewhere, name="ge-0/0/1", type=InterfaceTypeChoices.TYPE_1GE_FIXED)
        cls.rear = RearPort.objects.create(device=cls.panel, name="R1", type=PortTypeChoices.TYPE_8P8C, positions=1)
        cls.front = FrontPort.objects.create(device=cls.panel, name="F1", type=PortTypeChoices.TYPE_8P8C, positions=1)
        PortMapping.objects.create(
            device=cls.panel, front_port=cls.front, front_port_position=1, rear_port=cls.rear, rear_port_position=1,
        )
        cls.cable = Cable(a_terminations=[cls.if1], b_terminations=[cls.front], label="C-0001")
        cls.cable.save()
        cls.ip = IPAddress.objects.create(address="192.0.2.10/24", assigned_object=cls.if1, dns_name="sw-01.example.test")
        IPAddress.objects.create(address="198.51.100.9/24")  # unassigned: not in the package
        cls.phone = cls.make_phone("Field phone 1", PHONE_KEY)
        cls.other_phone = cls.make_phone("Field phone 2", OTHER_KEY)

    @classmethod
    def make_phone(cls, name, private_key):
        from racktrail_package import phone_id

        der = public_der(private_key)
        return RackTrailPhone.objects.create(
            name=name, model="Fictitious A1", phone_id=phone_id(der), public_key=der, registered_by_name="field.admin"
        )

    def setUp(self):
        self.media = tempfile.mkdtemp()
        self.exports = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.media, True)
        self.addCleanup(shutil.rmtree, self.exports, True)
        media = override_settings(MEDIA_ROOT=self.media)
        media.enable()
        self.addCleanup(media.disable)
        self.export_dir = self.exports
        original = export.setting

        def setting(name):
            if name == "export_dir":
                return self.export_dir
            return original(name)

        export.setting = setting
        self.addCleanup(setattr, export, "setting", original)

    def export(self, user=None, **kwargs):
        kwargs.setdefault("instance_url", URL)
        kwargs.setdefault("days", 7)
        kwargs.setdefault("phones", [self.phone])
        return export_site(user or self.admin, self.site.pk, **kwargs)


class ExportContentTest(ExportTestBase):
    def test_the_package_holds_the_site_as_the_api_shows_it(self):
        result = self.export()
        records = read(result.path)
        header = records[0]
        self.assertEqual("header", header["type"])
        self.assertEqual(URL, header["instance"]["url"])
        self.assertEqual({"id": self.site.pk, "name": "Fictitious HQ"}, header["site"])
        self.assertEqual("field.admin", header["exported_by"])
        exported = datetime.datetime.fromisoformat(header["exported_at"].replace("Z", "+00:00"))
        expires = datetime.datetime.fromisoformat(header["expires_at"].replace("Z", "+00:00"))
        self.assertEqual(datetime.timedelta(days=7), expires - exported)

        types = by_type(records)
        objects = {t: [r["object"] for r in rs] for t, rs in types.items() if t not in ("header", "end")}
        self.assertEqual([self.site.pk], [o["id"] for o in objects["site"]])
        self.assertEqual({self.floor.pk, self.room.pk}, {o["id"] for o in objects["location"]})
        self.assertEqual({self.rack.pk, self.rack2.pk}, {o["id"] for o in objects["rack"]})
        self.assertEqual({self.switch_type.pk, self.panel_type.pk}, {o["id"] for o in objects["device_type"]})
        self.assertEqual({self.sw1.pk, self.sw2.pk, self.panel.pk}, {o["id"] for o in objects["device"]})
        self.assertEqual({self.if1.pk, self.if2.pk}, {o["id"] for o in objects["interface"]})
        self.assertEqual([self.front.pk], [o["id"] for o in objects["front_port"]])
        self.assertEqual([self.rear.pk], [o["id"] for o in objects["rear_port"]])
        self.assertEqual([self.cable.pk], [o["id"] for o in objects["cable"]])
        self.assertEqual([self.ip.pk], [o["id"] for o in objects["ip_address"]])

        # Exactly the app's field sets, as the REST API renders them.
        self.assertEqual(set(export.DEVICE_FIELDS.split(",")), set(objects["device"][0]))
        self.assertEqual(set(export.CABLE_FIELDS.split(",")), set(objects["cable"][0]))
        self.client.force_login(self.admin)
        api = self.client.get(
            f"/api/dcim/devices/{self.sw1.pk}/", {"fields": export.DEVICE_FIELDS}, HTTP_HOST="netbox.example.test",
            secure=True,
        ).json()
        self.assertEqual(api, next(o for o in objects["device"] if o["id"] == self.sw1.pk))
        self.assertEqual(
            [{"position": 1, "rear_port": self.rear.pk, "rear_port_position": 1}], objects["front_port"][0]["rear_ports"]
        )
        self.assertEqual([self.if1.pk], [t["object_id"] for t in objects["cable"][0]["a_terminations"]])
        self.assertEqual(f"{URL}api/dcim/sites/{self.site.pk}/", objects["site"][0]["url"])

        end = records[-1]
        self.assertEqual("end", end["type"])
        self.assertEqual(1, end["counts"]["site"])
        self.assertEqual(3, end["counts"]["device"])
        self.assertEqual(end["counts"], result.record.counts)

    def test_the_record_lists_its_phones_and_keeps_no_key(self):
        captured = []
        original = export.new_key

        def capture():
            captured.append(original())
            return captured[-1]

        export.new_key = capture
        try:
            result = self.export(phones=[self.phone, self.other_phone])
        finally:
            export.new_key = original
        record = SitePackageExport.objects.get()
        self.assertEqual(record, result.record)
        self.assertEqual(os.path.getsize(result.path), record.size)
        self.assertEqual(["Field phone 1", "Field phone 2"], record.phone_names)
        self.assertEqual({self.phone, self.other_phone}, set(record.phones.all()))
        stored = repr(SitePackageExport.objects.values().get())
        self.assertNotIn(captured[0].hex(), stored)
        with open(result.path, "rb") as handle:
            self.assertNotIn(captured[0], handle.read())
        self.assertEqual("field.admin", record.username)
        self.assertEqual(oct(0o600), oct(os.stat(result.path).st_mode & 0o777))
        self.assertEqual("end", read(result.path, OTHER_KEY)[-1]["type"])

    def test_a_package_opens_only_on_its_phones(self):
        result = self.export()
        from racktrail_package import PackageError

        with self.assertRaises(PackageError):
            read(result.path, OTHER_KEY)
        stranger = rsa.generate_private_key(public_exponent=65537, key_size=3072)
        with self.assertRaises(PackageError):
            read(result.path, stranger)

    def test_a_package_needs_active_phones(self):
        with self.assertRaisesRegex(ExportError, "at least one"):
            self.export(phones=[])
        revoked = self.make_phone("Lost phone", rsa.generate_private_key(public_exponent=65537, key_size=3072))
        revoked.revoked = timezone.now()
        revoked.save()
        with self.assertRaisesRegex(ExportError, "revoked"):
            self.export(phones=[self.phone, revoked])
        self.assertFalse(SitePackageExport.objects.exists())

    def test_each_export_is_its_own_file(self):
        first = self.export()
        second = self.export()
        self.assertNotEqual(first.record.file_id, second.record.file_id)
        with open(first.path, "rb") as a, open(second.path, "rb") as b:
            self.assertNotEqual(a.read(), b.read())

    def test_only_https_base_urls(self):
        self.assertEqual("https://netbox.example.test/", normalize_url("https://NetBox.example.test/api/"))
        self.assertEqual("https://netbox.example.test:8443/nb/", normalize_url("https://netbox.example.test:8443/nb"))
        for bad in ("http://netbox.example.test/", "https://user:pw@netbox.example.test/", "https://netbox.example.test/?a=1"):
            with self.assertRaises(ExportError):
                normalize_url(bad)
        with self.assertRaises(ExportError):
            self.export(instance_url="http://netbox.example.test/")
        self.assertFalse(SitePackageExport.objects.exists())

    def test_validity_is_bounded(self):
        for days in (0, 31, "x"):
            with self.assertRaises(ExportError):
                self.export(days=days)
        self.assertFalse(SitePackageExport.objects.exists())
        now = timezone.now().replace(microsecond=0)
        record = export_site(self.admin, self.site.pk, instance_url=URL, days=30, phones=[self.phone], now=now).record
        self.assertEqual(now + datetime.timedelta(days=30), record.expires_at)

    def test_a_failed_export_leaves_no_file(self):
        original = export._collect

        def broken(*args, **kwargs):
            raise RuntimeError("boom")

        export._collect = broken
        try:
            with self.assertRaises(RuntimeError):
                self.export()
        finally:
            export._collect = original
        self.assertEqual([], os.listdir(self.exports))
        self.assertFalse(SitePackageExport.objects.exists())

    def test_a_body_larger_than_the_app_reads_is_refused(self):
        original = export.MAX_BODY_BYTES
        export.MAX_BODY_BYTES = 1000
        try:
            with self.assertRaises(ExportError):
                self.export()
        finally:
            export.MAX_BODY_BYTES = original
        self.assertEqual([], os.listdir(self.exports))
        self.assertFalse(SitePackageExport.objects.exists())

    def test_expired_files_are_deleted(self):
        result = self.export(days=1)
        self.assertEqual(0, purge_expired())
        self.assertEqual(1, purge_expired(timezone.now() + datetime.timedelta(days=2)))
        self.assertFalse(os.path.exists(result.path))
        self.assertIsNotNone(SitePackageExport.objects.get().file_deleted)


class PermissionTest(ExportTestBase):
    def user_with(self, *perms, constraints=None):
        user = get_user_model().objects.create_user(username="field.tech")
        for model, actions, constraint in perms:
            permission = ObjectPermission.objects.create(
                name=f"{model.__name__} {actions}", actions=actions, constraints=constraint,
            )
            permission.object_types.add(ObjectType.objects.get_for_model(model))
            permission.users.add(user)
        return user

    def viewer(self, device_constraint=None):
        perms = [
            (m, ["view"], None)
            for m in (Site, Location, Rack, DeviceType, Interface, FrontPort, RearPort, Cable, IPAddress)
        ]
        perms.append((Device, ["view"], device_constraint))
        perms.append((SitePackageExport, ["add"], None))
        if HAS_MAPS:
            for name in ("FloorPlan", "FloorPlanTile"):
                perms.append((apps.get_model("netbox_map", name), ["view"], None))
        return self.user_with(*perms)

    def test_a_package_holds_only_what_the_user_may_view(self):
        user = self.viewer(device_constraint={"rack__name": "R01"})
        result = self.export(user=user)
        devices = by_type(read(result.path))["device"]
        self.assertEqual({self.sw1.pk, self.panel.pk}, {r["object"]["id"] for r in devices})
        self.assertEqual("field.tech", result.record.username)

    def test_a_missing_view_permission_stops_the_export(self):
        user = self.user_with((Site, ["view"], None), (SitePackageExport, ["add"], None))
        with self.assertRaisesRegex(ExportError, "dcim/locations"):
            self.export(user=user)
        self.assertEqual([], os.listdir(self.exports))

    def test_a_site_the_user_cant_see_is_not_exported(self):
        user = self.viewer()
        ObjectPermission.objects.filter(object_types=ObjectType.objects.get_for_model(Site)).update(
            constraints={"slug": "other-site"}
        )
        with self.assertRaisesRegex(ExportError, "can't see"):
            self.export(user=user)


class ViewTest(ExportTestBase):
    def test_export_page_download_and_list(self):
        self.client.force_login(self.admin)
        page = reverse("plugins:netbox_racktrail:site_export", kwargs={"pk": self.site.pk})
        self.assertContains(self.client.get(page), "Field phone 1")
        response = self.client.post(page, {"days": 3, "include_backgrounds": "on", "phones": [self.phone.pk]})
        self.assertEqual(200, response.status_code)
        self.assertContains(response, "opens only on 1 phone")
        self.assertNotContains(response, "<svg")
        record = SitePackageExport.objects.get()
        download = self.client.get(reverse("plugins:netbox_racktrail:export_download", kwargs={"file_id": record.file_id}))
        self.assertEqual(200, download.status_code)
        self.assertIn("no-store", download["Cache-Control"])
        self.assertIn("attachment", download["Content-Disposition"])
        data = b"".join(download.streaming_content)
        path = os.path.join(self.media, "downloaded.rtsite")
        with open(path, "wb") as handle:
            handle.write(data)
        records = read(path)
        self.assertEqual(self.site.pk, records[0]["site"]["id"])

        listing = self.client.get(reverse("plugins:netbox_racktrail:export_list"))
        self.assertContains(listing, "Fictitious HQ")
        self.assertContains(listing, "Field phone 1")

        self.client.post(reverse("plugins:netbox_racktrail:export_delete_file", kwargs={"file_id": record.file_id}))
        record.refresh_from_db()
        self.assertIsNotNone(record.file_deleted)
        self.assertEqual(
            404,
            self.client.get(reverse("plugins:netbox_racktrail:export_download", kwargs={"file_id": record.file_id})).status_code,
        )

    def test_the_site_page_offers_the_export_with_the_permission_only(self):
        self.client.force_login(self.admin)
        page = reverse("dcim:site", kwargs={"pk": self.site.pk})
        self.assertContains(self.client.get(page), "Export for RackTrail")
        viewer = get_user_model().objects.create_user(username="viewer")
        permission = ObjectPermission.objects.create(name="sites", actions=["view"])
        permission.object_types.add(ObjectType.objects.get_for_model(Site))
        permission.users.add(viewer)
        self.client.force_login(viewer)
        self.assertNotContains(self.client.get(page), "Export for RackTrail")
        export_page = reverse("plugins:netbox_racktrail:site_export", kwargs={"pk": self.site.pk})
        self.assertEqual(403, self.client.get(export_page).status_code)
        self.assertEqual(403, self.client.post(export_page, {"days": 7, "phones": [self.phone.pk]}).status_code)

    def test_someone_elses_package_is_not_downloadable(self):
        record = self.export().record
        other = get_user_model().objects.create_user(username="someone")
        permission = ObjectPermission.objects.create(name="exports", actions=["add"])
        permission.object_types.add(ObjectType.objects.get_for_model(SitePackageExport))
        permission.users.add(other)
        self.client.force_login(other)
        url = reverse("plugins:netbox_racktrail:export_download", kwargs={"file_id": record.file_id})
        self.assertEqual(404, self.client.get(url).status_code)
        delete = reverse("plugins:netbox_racktrail:export_delete_file", kwargs={"file_id": record.file_id})
        self.assertEqual(404, self.client.post(delete).status_code)

    def test_a_longer_validity_than_allowed_is_refused(self):
        self.client.force_login(self.admin)
        page = reverse("plugins:netbox_racktrail:site_export", kwargs={"pk": self.site.pk})
        response = self.client.post(page, {"days": 31, "phones": [self.phone.pk]})
        self.assertContains(response, "30 days at most")
        response = self.client.post(page, {"days": 7})
        self.assertContains(response, "This field is required")
        self.assertFalse(SitePackageExport.objects.exists())

    def test_without_registered_phones_the_page_asks_for_one(self):
        RackTrailPhone.objects.update(revoked=timezone.now())
        self.client.force_login(self.admin)
        page = reverse("plugins:netbox_racktrail:site_export", kwargs={"pk": self.site.pk})
        response = self.client.get(page)
        self.assertContains(response, "No phone is registered yet")
        self.assertContains(response, reverse("plugins:netbox_racktrail:phone_add"))
        response = self.client.post(page, {"days": 7, "phones": [self.phone.pk]})
        self.assertFalse(SitePackageExport.objects.exists())


class CommandTest(ExportTestBase):
    def run_export(self, target, out, phones=("Field phone 1",), **kwargs):
        kwargs.setdefault("site", ["fictitious-hq"])
        kwargs.setdefault("user", "field.admin")
        args = [arg for name in phones for arg in ("--phone", name)]
        call_command("racktrail_export", *args, output_dir=target, days=2, stdout=out, **kwargs)

    def test_the_command_writes_packages_for_named_phones(self):
        out = io.StringIO()
        target = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, target, True)
        self.run_export(target, out)
        self.assertIn("opens on: Field phone 1", out.getvalue())
        self.assertNotIn("import code", out.getvalue())
        files = os.listdir(target)
        self.assertEqual(1, len(files))
        records = read(os.path.join(target, files[0]))
        self.assertEqual("Fictitious HQ", records[0]["site"]["name"])
        # A second export of the same site in the same minute gets its own file.
        self.run_export(target, out, phones=("Field phone 1", "Field phone 2"))
        self.assertEqual(2, len(os.listdir(target)))
        for name in os.listdir(target):
            self.assertEqual(0o600, os.stat(os.path.join(target, name)).st_mode & 0o777)
        with self.assertRaises(CommandError):
            self.run_export(target, out, site=["nowhere"])
        with self.assertRaises(CommandError):
            self.run_export(target, out, user="nobody")
        with self.assertRaisesRegex(CommandError, "No registered phone"):
            self.run_export(target, out, phones=("Unknown phone",))
        self.other_phone.revoked = timezone.now()
        self.other_phone.save()
        with self.assertRaisesRegex(CommandError, "revoked"):
            self.run_export(target, out, phones=("Field phone 2",))


if HAS_MAPS:

    class FloorPlanTest(ExportTestBase):
        def test_plans_tiles_and_backgrounds(self):
            FloorPlan = apps.get_model("netbox_map", "FloorPlan")
            FloorPlanTile = apps.get_model("netbox_map", "FloorPlanTile")
            plan = FloorPlan.objects.create(site=self.site, name="Ground floor")
            plan.background_image.save("ground.png", ContentFile(PNG))
            text_plan = FloorPlan.objects.create(site=self.site, name="Roof")
            text_plan.background_image.save("roof.png", ContentFile(b"not an image"))
            FloorPlan.objects.create(site=self.other_site, name="Elsewhere")
            tile = FloorPlanTile.objects.create(floorplan=plan, x_position=1, y_position=2, assigned_object=self.rack)
            result = self.export()
            types = by_type(read(result.path))
            self.assertEqual({plan.pk, text_plan.pk}, {r["object"]["id"] for r in types["floorplan"]})
            self.assertEqual([tile.pk], [r["object"]["id"] for r in types["floorplan_tile"]])
            self.assertEqual(1, len(types["background"]))
            self.assertEqual(plan.pk, types["background"][0]["floorplan"])
            self.assertEqual("image/png", types["background"][0]["content_type"])
            self.assertEqual(1, result.skipped_backgrounds)

            without = self.export(include_backgrounds=False)
            self.assertNotIn("background", by_type(read(without.path)))
