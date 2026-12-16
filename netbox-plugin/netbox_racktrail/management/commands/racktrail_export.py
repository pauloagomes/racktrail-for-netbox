import os
import shutil

from dcim.models import Site
from django.contrib.auth import get_user_model
from django.core.management.base import BaseCommand, CommandError

from ...export import ExportError, download_name, export_site, setting
from ...models import RackTrailPhone


class Command(BaseCommand):
    help = (
        "Export sites as encrypted RackTrail packages, as a NetBox user (who sees only what that "
        "user may view), for registered phones. Each package opens only on those phones."
    )

    def add_arguments(self, parser):
        parser.add_argument("--site", action="append", required=True, help="Site id, slug or name (repeatable)")
        parser.add_argument("--user", required=True, help="NetBox username the export runs as")
        parser.add_argument(
            "--phone", action="append", required=True, help="Name of a registered phone the package is for (repeatable)"
        )
        parser.add_argument("--output-dir", required=True, help="Folder for the .rtsite files")
        parser.add_argument("--days", type=int, default=None, help="Validity in days (default: the plugin's)")
        parser.add_argument("--url", default=None, help="NetBox base URL technicians use in the app (https)")
        parser.add_argument("--no-backgrounds", action="store_true", help="Leave floor plan backgrounds out")

    def handle(self, *args, **options):
        User = get_user_model()
        try:
            user = User.objects.get(username=options["user"], is_active=True)
        except User.DoesNotExist:
            raise CommandError(f"No active user {options['user']!r}")
        url = options["url"] or setting("instance_url")
        if not url:
            raise CommandError("Give --url, or set the plugin's instance_url")
        folder = options["output_dir"]
        if not os.path.isdir(folder):
            raise CommandError(f"{folder} is not a folder")
        days = options["days"] or setting("default_validity_days")
        phones = []
        for name in options["phone"]:
            phone = RackTrailPhone.objects.filter(name=name).first()
            if phone is None:
                raise CommandError(f"No registered phone {name!r} (see: manage.py racktrail_phone list)")
            if phone.revoked:
                raise CommandError(f"The phone {name!r} is revoked")
            phones.append(phone)

        visible = Site.objects.restrict(user, "view")
        sites = []
        for value in options["site"]:
            lookup = {"pk": int(value)} if value.isdigit() else None
            matches = visible.filter(**lookup) if lookup else (visible.filter(slug=value) or visible.filter(name=value))
            if len(matches) != 1:
                raise CommandError(f"No site {value!r} that {user} can see")
            sites.append(matches[0])

        for site in sites:
            try:
                result = export_site(
                    user,
                    site.pk,
                    instance_url=url,
                    days=days,
                    phones=phones,
                    include_backgrounds=False if options["no_backgrounds"] else None,
                )
            except ExportError as e:
                raise CommandError(f"{site}: {e}")
            target = os.path.join(folder, download_name(result.record))
            # Never replace a file already there.
            try:
                fd = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            except FileExistsError:
                raise CommandError(f"{target} already exists")
            with os.fdopen(fd, "wb") as out, open(result.path, "rb") as source:
                shutil.copyfileobj(source, out)
            self.stdout.write(f"{site}: {target}")
            self.stdout.write(f"  valid until {result.record.expires_at:%Y-%m-%d %H:%M} UTC")
            self.stdout.write(f"  opens on: {', '.join(result.record.phone_names)}")
