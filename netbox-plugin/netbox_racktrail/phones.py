"""Registering and revoking the phones that site packages are encrypted for (RFC §8.2).

A phone shows a registration code (its public key) and a fingerprint on its screen. NetBox
registers the code only when the administrator types that fingerprint, so a code swapped on the
way (a forwarded message, a QR code on someone else's screen) is refused.
"""

import datetime
import re
from typing import Optional

from django.db import IntegrityError, transaction
from django.utils import timezone

from racktrail_package import PackageError, parse_phone_code, phone_fingerprint, phone_id

from .export import delete_file
from .models import RackTrailPhone, SitePackageExport


class PhoneError(Exception):
    """A registration or revocation that can't be made, with a message for the administrator."""


def normalize_fingerprint(text: str) -> str:
    """``ab12-cd34 ef56 7890`` and ``AB12CD34EF567890`` both read as ``AB12 CD34 EF56 7890``."""
    digits = re.sub(r"[\s:-]", "", text or "").upper()
    if not re.fullmatch(r"[0-9A-F]{16}", digits):
        return ""
    return " ".join(digits[i : i + 4] for i in range(0, 16, 4))


def register_phone(user, *, name: str, code: str, fingerprint: str) -> RackTrailPhone:
    """Registers the phone of ``code`` as ``name`` once ``fingerprint`` matches it."""
    name = (name or "").strip()
    if not name:
        raise PhoneError("Give the phone a name, such as the technician's name and the phone model.")
    try:
        public_key, model = parse_phone_code(code or "")
    except PackageError:
        raise PhoneError("This isn't a RackTrail phone code. Copy it from the app's Register this phone screen.")
    typed = normalize_fingerprint(fingerprint)
    if not typed:
        raise PhoneError("Type the 16-character fingerprint shown on the phone.")
    if typed != phone_fingerprint(public_key):
        raise PhoneError(
            "The fingerprint doesn't match this code. Compare it with the phone's screen again, and "
            "copy the code from the phone itself, not from a forwarded message."
        )
    pid = phone_id(public_key)
    existing = RackTrailPhone.objects.filter(phone_id=pid).first()
    if existing is not None:
        if existing.revoked:
            raise PhoneError(
                f"This phone key was revoked (as {existing.name}). On the phone, make a new key in "
                "RackTrail and register the new code."
            )
        raise PhoneError(f"This phone is already registered as {existing.name}.")
    if RackTrailPhone.objects.filter(name=name).exists():
        raise PhoneError(f"Another phone is already called {name}.")
    try:
        with transaction.atomic():
            return RackTrailPhone.objects.create(
                name=name,
                model=model or "",
                phone_id=pid,
                public_key=public_key,
                registered_by=user,
                registered_by_name=user.get_username() if user else "",
            )
    except IntegrityError:
        raise PhoneError("This phone or name was registered a moment ago. Reload the list.")


def revoke_phone(phone: RackTrailPhone, user, now: Optional[datetime.datetime] = None) -> int:
    """Revokes ``phone``: no new packages for it, and the waiting files of its packages are
    deleted. Packages already on the phone stay readable there until they expire. Returns how
    many files were deleted."""
    now = now or timezone.now()
    with transaction.atomic():
        locked = RackTrailPhone.objects.select_for_update().get(pk=phone.pk)
        if locked.revoked:
            return 0
        locked.revoked = now
        locked.revoked_by_name = user.get_username() if user else ""
        locked.save(update_fields=["revoked", "revoked_by_name"])
    deleted = 0
    for record in SitePackageExport.objects.filter(phones=phone, file_deleted__isnull=True):
        delete_file(record, now)
        deleted += 1
    phone.revoked = locked.revoked
    phone.revoked_by_name = locked.revoked_by_name
    return deleted
