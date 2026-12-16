"""Writes tests/vectors/netbox-v1: a package the plugin exported from a real NetBox, which the
app's tests import (SitePackageImportTest). Fictitious data, for the fictitious phone whose
test-only key is tests/vectors/phone-test-key.pem.

RACKTRAIL_WRITE_VECTORS=1 python manage.py test netbox_racktrail.tests.test_vectors
"""

import datetime
import os
import shutil
import unittest

from cryptography.hazmat.primitives import serialization
from django.apps import apps

from racktrail_package import read_package

from netbox_racktrail.export import export_site

from .test_export import URL, ExportTestBase, public_der

VECTORS = os.path.join(os.path.dirname(__file__), "..", "..", "tests", "vectors")
EXPORTED_AT = datetime.datetime(2026, 12, 16, 12, 0, tzinfo=datetime.timezone.utc)


@unittest.skipUnless(os.environ.get("RACKTRAIL_WRITE_VECTORS") == "1", "only when rewriting the vectors")
class WriteVectorTest(ExportTestBase):
    def test_write_netbox_vector(self):
        if apps.is_installed("netbox_map"):
            FloorPlan = apps.get_model("netbox_map", "FloorPlan")
            FloorPlanTile = apps.get_model("netbox_map", "FloorPlanTile")
            plan = FloorPlan.objects.create(site=self.site, name="Ground floor", grid_width=10, grid_height=8)
            FloorPlanTile.objects.create(floorplan=plan, x_position=1, y_position=2, assigned_object=self.rack)
        with open(os.path.join(VECTORS, "phone-test-key.pem"), "rb") as handle:
            test_phone = serialization.load_pem_private_key(handle.read(), None)
        phone = self.make_phone("Vector test phone", test_phone)
        result = export_site(self.admin, self.site.pk, instance_url=URL, days=30, phones=[phone],
                             include_backgrounds=False, now=EXPORTED_AT)
        shutil.copyfile(result.path, os.path.join(VECTORS, "netbox-v1.rtsite"))
        self.assertEqual(public_der(test_phone), bytes(phone.public_key))
        with open(result.path, "rb") as handle:
            self.assertEqual("end", list(read_package(handle, test_phone))[-1]["type"])
