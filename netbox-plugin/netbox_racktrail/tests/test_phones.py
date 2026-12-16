"""Registering and revoking phones (RFC §8.2). Fictitious phones and test-only keys."""

import io
import os

from core.models import ObjectType
from cryptography.hazmat.primitives.asymmetric import rsa
from django.contrib.auth import get_user_model
from django.core.management import CommandError, call_command
from django.urls import reverse
from users.models import ObjectPermission

from racktrail_package import phone_code, phone_fingerprint

from netbox_racktrail.models import RackTrailPhone, SitePackageExport
from netbox_racktrail.phones import PhoneError, normalize_fingerprint, register_phone, revoke_phone

from .test_export import ExportTestBase, public_der

NEW_KEY = rsa.generate_private_key(public_exponent=65537, key_size=3072)


class RegisterTest(ExportTestBase):
    def setUp(self):
        super().setUp()
        self.der = public_der(NEW_KEY)
        self.code = phone_code(self.der, "Fictitious B2")
        self.fingerprint = phone_fingerprint(self.der)

    def test_a_phone_registers_when_its_fingerprint_matches(self):
        phone = register_phone(self.admin, name="Ana's phone", code=self.code, fingerprint=self.fingerprint.lower().replace(" ", "-"))
        self.assertEqual("Fictitious B2", phone.model)
        self.assertEqual(self.der, bytes(phone.public_key))
        self.assertEqual(self.fingerprint, phone.fingerprint)
        self.assertEqual("field.admin", phone.registered_by_name)

    def test_a_wrong_fingerprint_or_code_is_refused(self):
        wrong = "0000 0000 0000 0000" if self.fingerprint != "0000 0000 0000 0000" else "1111 1111 1111 1111"
        with self.assertRaisesRegex(PhoneError, "doesn't match"):
            register_phone(self.admin, name="X", code=self.code, fingerprint=wrong)
        with self.assertRaisesRegex(PhoneError, "16-character"):
            register_phone(self.admin, name="X", code=self.code, fingerprint="AB12")
        with self.assertRaisesRegex(PhoneError, "isn't a RackTrail phone code"):
            register_phone(self.admin, name="X", code="racktrail-import:v1?k=x", fingerprint=self.fingerprint)
        small = public_der(rsa.generate_private_key(public_exponent=65537, key_size=2048))
        with self.assertRaises(PhoneError):
            register_phone(self.admin, name="X", code=phone_code(small), fingerprint=phone_fingerprint(small))
        self.assertEqual(2, RackTrailPhone.objects.count())

    def test_a_phone_or_name_registers_once_and_a_revoked_key_stays_revoked(self):
        with self.assertRaisesRegex(PhoneError, "already called"):
            register_phone(self.admin, name="Field phone 1", code=self.code, fingerprint=self.fingerprint)
        existing = public_der(self.phone_private())
        with self.assertRaisesRegex(PhoneError, "already registered as Field phone 1"):
            register_phone(self.admin, name="Again", code=phone_code(existing), fingerprint=phone_fingerprint(existing))
        revoke_phone(self.phone, self.admin)
        with self.assertRaisesRegex(PhoneError, "was revoked"):
            register_phone(self.admin, name="Again", code=phone_code(existing), fingerprint=phone_fingerprint(existing))

    def phone_private(self):
        from .test_export import PHONE_KEY

        return PHONE_KEY

    def test_fingerprints_are_read_loosely(self):
        self.assertEqual("AB12 CD34 EF56 7890", normalize_fingerprint(" ab12-cd34:ef56 7890 "))
        self.assertEqual("", normalize_fingerprint("AB12 CD34 EF56 789"))
        self.assertEqual("", normalize_fingerprint("GB12 CD34 EF56 7890"))


class RevokeTest(ExportTestBase):
    def test_revoking_stops_exports_and_deletes_waiting_files(self):
        mine = self.export()
        shared = self.export(phones=[self.phone, self.other_phone])
        others = self.export(phones=[self.other_phone])
        self.assertEqual(2, revoke_phone(self.phone, self.admin))
        for result in (mine, shared):
            result.record.refresh_from_db()
            self.assertIsNotNone(result.record.file_deleted)
            self.assertFalse(os.path.exists(result.path))
        others.record.refresh_from_db()
        self.assertIsNone(others.record.file_deleted)
        self.phone.refresh_from_db()
        self.assertIsNotNone(self.phone.revoked)
        self.assertEqual("field.admin", self.phone.revoked_by_name)
        self.assertEqual(0, revoke_phone(self.phone, self.admin))


class PhoneViewTest(ExportTestBase):
    def user_with(self, *actions):
        user = get_user_model().objects.create_user(username="user-" + "-".join(actions) if actions else "nobody")
        if actions:
            permission = ObjectPermission.objects.create(name="phones " + " ".join(actions), actions=list(actions))
            permission.object_types.add(ObjectType.objects.get_for_model(RackTrailPhone))
            permission.users.add(user)
        return user

    def test_registering_through_the_page(self):
        self.client.force_login(self.admin)
        add = reverse("plugins:netbox_racktrail:phone_add")
        page = self.client.get(add)
        self.assertContains(page, "Register this phone")
        self.assertContains(page, "BarcodeDetector")
        der = public_der(NEW_KEY)
        response = self.client.post(add, {"name": "Bia's phone", "code": phone_code(der), "fingerprint": "0000 0000 0000 0000"})
        self.assertContains(response, "doesn&#x27;t match")
        self.assertFalse(RackTrailPhone.objects.filter(name="Bia's phone").exists())
        response = self.client.post(add, {"name": "Bia's phone", "code": phone_code(der), "fingerprint": phone_fingerprint(der)})
        self.assertRedirects(response, reverse("plugins:netbox_racktrail:phone_list"), fetch_redirect_response=False)
        listing = self.client.get(reverse("plugins:netbox_racktrail:phone_list"))
        self.assertContains(listing, "Bia&#x27;s phone")
        self.assertContains(listing, phone_fingerprint(der))

    def test_permissions(self):
        add = reverse("plugins:netbox_racktrail:phone_add")
        listing = reverse("plugins:netbox_racktrail:phone_list")
        revoke = reverse("plugins:netbox_racktrail:phone_revoke", kwargs={"pk": self.phone.pk})
        self.client.force_login(self.user_with())
        self.assertEqual(403, self.client.get(listing).status_code)
        self.assertEqual(403, self.client.get(add).status_code)
        self.assertEqual(403, self.client.post(revoke).status_code)
        self.client.force_login(self.user_with("view"))
        self.assertContains(self.client.get(listing), "Field phone 1")
        self.assertEqual(403, self.client.get(add).status_code)
        self.assertNotContains(self.client.get(listing), "Revoke</button>")
        self.assertEqual(403, self.client.post(revoke).status_code)
        self.client.force_login(self.user_with("view", "change"))
        self.assertContains(self.client.get(listing), "Revoke</button>")
        self.client.post(revoke)
        self.phone.refresh_from_db()
        self.assertIsNotNone(self.phone.revoked)


class PhoneCommandTest(ExportTestBase):
    def test_add_list_and_revoke(self):
        der = public_der(NEW_KEY)
        out = io.StringIO()
        call_command("racktrail_phone", "add", "--name", "Caio's phone", "--code", phone_code(der, "Fictitious C3"),
                     "--fingerprint", phone_fingerprint(der), "--user", "field.admin", stdout=out)
        self.assertIn("Registered Caio's phone", out.getvalue())
        with self.assertRaisesRegex(CommandError, "doesn't match"):
            call_command("racktrail_phone", "add", "--name", "Other", "--code", phone_code(der),
                         "--fingerprint", "0000 0000 0000 0000", stdout=out)
        out = io.StringIO()
        call_command("racktrail_phone", "list", stdout=out)
        self.assertIn("Caio's phone [Fictitious C3]  " + phone_fingerprint(der) + "  active", out.getvalue())
        result = self.export(phones=[RackTrailPhone.objects.get(name="Caio's phone")])
        out = io.StringIO()
        call_command("racktrail_phone", "revoke", "Caio's phone", stdout=out)
        self.assertIn("deleted 1 waiting package file", out.getvalue())
        self.assertIsNotNone(SitePackageExport.objects.get(pk=result.record.pk).file_deleted)
        with self.assertRaisesRegex(CommandError, "already revoked"):
            call_command("racktrail_phone", "revoke", "Caio's phone", stdout=out)
