from django.contrib.auth import get_user_model
from django.core.management.base import BaseCommand, CommandError

from ...models import RackTrailPhone
from ...phones import PhoneError, register_phone, revoke_phone


class Command(BaseCommand):
    help = "Register, list or revoke the phones RackTrail site packages are encrypted for."

    def add_arguments(self, parser):
        actions = parser.add_subparsers(dest="action", required=True)
        add = actions.add_parser("add", help="Register a phone from the code it shows")
        add.add_argument("--name", required=True, help="Name for the phone")
        add.add_argument("--code", required=True, help="The phone's racktrail-phone:v1 code")
        add.add_argument("--fingerprint", required=True, help="The fingerprint shown on the phone's screen")
        add.add_argument("--user", default=None, help="NetBox username recorded as registering it")
        actions.add_parser("list", help="List registered phones")
        revoke = actions.add_parser("revoke", help="Revoke a phone: no new packages, waiting files deleted")
        revoke.add_argument("name", help="Name of the phone")
        revoke.add_argument("--user", default=None, help="NetBox username recorded as revoking it")

    def _user(self, username):
        if not username:
            return None
        User = get_user_model()
        try:
            return User.objects.get(username=username, is_active=True)
        except User.DoesNotExist:
            raise CommandError(f"No active user {username!r}")

    def handle(self, *args, **options):
        action = options["action"]
        if action == "add":
            try:
                phone = register_phone(
                    self._user(options["user"]),
                    name=options["name"],
                    code=options["code"],
                    fingerprint=options["fingerprint"],
                )
            except PhoneError as e:
                raise CommandError(str(e))
            self.stdout.write(f"Registered {phone.name} ({phone.fingerprint})")
        elif action == "list":
            for phone in RackTrailPhone.objects.all():
                state = f"revoked {phone.revoked:%Y-%m-%d}" if phone.revoked else "active"
                model = f" [{phone.model}]" if phone.model else ""
                self.stdout.write(f"{phone.name}{model}  {phone.fingerprint}  {state}")
        else:
            phone = RackTrailPhone.objects.filter(name=options["name"]).first()
            if phone is None:
                raise CommandError(f"No registered phone {options['name']!r}")
            if phone.revoked:
                raise CommandError(f"{phone.name} is already revoked")
            deleted = revoke_phone(phone, self._user(options["user"]))
            self.stdout.write(f"Revoked {phone.name}; deleted {deleted} waiting package file(s)")
