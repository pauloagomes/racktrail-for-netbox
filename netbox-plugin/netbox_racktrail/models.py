import uuid

from django.conf import settings
from django.db import models
from django.urls import reverse
from utilities.querysets import RestrictedQuerySet

from racktrail_package import phone_fingerprint


class RackTrailPhone(models.Model):
    """A phone that may receive site packages: its public key, registered after an administrator
    compared its fingerprint with the phone's screen.

    The private key never leaves the phone. A revoked phone gets no new packages; packages it
    already has stay readable on it until they expire.
    """

    created = models.DateTimeField(auto_now_add=True)
    name = models.CharField(max_length=100, unique=True)
    model = models.CharField(max_length=64, blank=True)
    phone_id = models.CharField(max_length=64, unique=True)
    public_key = models.BinaryField()
    registered_by = models.ForeignKey(
        settings.AUTH_USER_MODEL, on_delete=models.SET_NULL, null=True, blank=True, related_name="+"
    )
    registered_by_name = models.CharField(max_length=150)
    revoked = models.DateTimeField(null=True, blank=True)
    revoked_by_name = models.CharField(max_length=150, blank=True)

    objects = RestrictedQuerySet.as_manager()

    class Meta:
        ordering = ("name", "pk")
        verbose_name = "RackTrail phone"
        verbose_name_plural = "RackTrail phones"

    def __str__(self):
        return self.name

    @property
    def fingerprint(self) -> str:
        return phone_fingerprint(bytes(self.public_key))

    def get_absolute_url(self):
        return reverse("plugins:netbox_racktrail:phone_list")


class SitePackageExport(models.Model):
    """One export: who exported which site, for which phones, and when it expires.

    The package key is never stored in clear: the file carries it wrapped for each phone. The
    encrypted file waits in the export folder for its download and is deleted when it expires or
    when someone deletes it (``file_deleted``).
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
    phones = models.ManyToManyField(RackTrailPhone, related_name="exports", blank=True)
    # The phones' names at export time, for the list.
    phone_names = models.JSONField(default=list)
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
