import uuid

import django.db.models.deletion
from django.conf import settings
from django.db import migrations, models


class Migration(migrations.Migration):
    initial = True

    dependencies = [
        # Present in every NetBox the plugin supports (4.5 to 4.7).
        ("dcim", "0200_populate_mac_addresses"),
        migrations.swappable_dependency(settings.AUTH_USER_MODEL),
    ]

    operations = [
        migrations.CreateModel(
            name="RackTrailPhone",
            fields=[
                ("id", models.BigAutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")),
                ("created", models.DateTimeField(auto_now_add=True)),
                ("name", models.CharField(max_length=100, unique=True)),
                ("model", models.CharField(blank=True, max_length=64)),
                ("phone_id", models.CharField(max_length=64, unique=True)),
                ("public_key", models.BinaryField()),
                ("registered_by_name", models.CharField(max_length=150)),
                ("revoked", models.DateTimeField(blank=True, null=True)),
                ("revoked_by_name", models.CharField(blank=True, max_length=150)),
                (
                    "registered_by",
                    models.ForeignKey(
                        blank=True,
                        null=True,
                        on_delete=django.db.models.deletion.SET_NULL,
                        related_name="+",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
            options={
                "verbose_name": "RackTrail phone",
                "verbose_name_plural": "RackTrail phones",
                "ordering": ("name", "pk"),
            },
        ),
        migrations.CreateModel(
            name="SitePackageExport",
            fields=[
                ("id", models.BigAutoField(auto_created=True, primary_key=True, serialize=False, verbose_name="ID")),
                ("created", models.DateTimeField(auto_now_add=True)),
                ("file_id", models.UUIDField(default=uuid.uuid4, editable=False, unique=True)),
                ("site_name", models.CharField(max_length=100)),
                ("username", models.CharField(max_length=150)),
                ("instance_url", models.CharField(max_length=300)),
                ("expires_at", models.DateTimeField()),
                ("phone_names", models.JSONField(default=list)),
                ("size", models.PositiveBigIntegerField()),
                ("counts", models.JSONField(default=dict)),
                ("file_deleted", models.DateTimeField(blank=True, null=True)),
                (
                    "site",
                    models.ForeignKey(
                        blank=True,
                        null=True,
                        on_delete=django.db.models.deletion.SET_NULL,
                        related_name="+",
                        to="dcim.site",
                    ),
                ),
                (
                    "user",
                    models.ForeignKey(
                        blank=True,
                        null=True,
                        on_delete=django.db.models.deletion.SET_NULL,
                        related_name="+",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
                (
                    "phones",
                    models.ManyToManyField(blank=True, related_name="exports", to="netbox_racktrail.racktrailphone"),
                ),
            ],
            options={
                "verbose_name": "site package export",
                "verbose_name_plural": "site package exports",
                "ordering": ("-created", "-pk"),
            },
        ),
    ]
