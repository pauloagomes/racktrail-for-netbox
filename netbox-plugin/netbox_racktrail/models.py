import uuid

from django.conf import settings
from django.db import models
from django.urls import reverse
from utilities.querysets import RestrictedQuerySet


class SitePackageExport(models.Model):
    """One export: who exported which site, when it expires and the file's fingerprint.

    The key is never stored. The encrypted file waits in the export folder for its download and
    is deleted when it expires or when someone deletes it (``file_deleted``).
    """

    created = models.DateTimeField(auto_now_add=True)
    file_id = models.UUIDField(default=uuid.uuid4, unique=True, editable=False)
    site = models.ForeignKey("dcim.Site", on_delete=models.SET_NULL, null=True, blank=True, related_name="+")
    site_name = models.CharField(max_length=100)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL, on_delete=models.SET_NULL, null=True, blank=True, related_name="+"
    )
    username = models.CharField(max_length=150)
    instance_url = models.CharField(max_length=300)
    expires_at = models.DateTimeField()
    fingerprint = models.CharField(max_length=64)
    size = models.PositiveBigIntegerField()
    counts = models.JSONField(default=dict)
    file_deleted = models.DateTimeField(null=True, blank=True)

    objects = RestrictedQuerySet.as_manager()

    class Meta:
        ordering = ("-created", "-pk")
        verbose_name = "site package export"
        verbose_name_plural = "site package exports"

    def __str__(self):
        return f"{self.site_name} ({self.created:%Y-%m-%d %H:%M})"

    def get_absolute_url(self):
        return reverse("plugins:netbox_racktrail:export_list")
