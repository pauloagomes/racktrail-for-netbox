# RackTrail site packages for NetBox

Issue #16: export one NetBox site as an encrypted package that RackTrail imports without reaching NetBox. A package opens only on the registered phones it was exported for.

This folder holds two Python packages, installed together as `netbox-racktrail`:

- `netbox_racktrail`, the NetBox plugin that registers RackTrail phones and exports a site for them (a button on the site page, lists of phones and exports, and management commands).
- `racktrail_package`, the format's writer and reference reader (Google Tink and `cryptography`), described in [docs/site-package-format.md](../docs/site-package-format.md).

## How it works

Each phone that will import packages is registered once. The phone never needs to reach NetBox:

1. On the phone, RackTrail's **Settings › Register this phone** shows a registration code (a QR code and text) and a short fingerprint. The code holds the phone's public key; its private key never leaves the phone.
2. In NetBox, **Plugins › RackTrail phones › Register a phone** takes the code (pasted, or read with the computer's camera where the browser can) and a name, and asks you to type the fingerprint you read on the phone's screen. NetBox refuses the code unless it matches, which catches a code changed on its way.

Then, for each site:

1. On a site's page, **Export for RackTrail** asks which registered phones the package is for, how many days it stays valid (7 by default, 30 at most) and whether to include netbox-map floor plan backgrounds.
2. NetBox writes the package for those phones and offers the file once for download. No key or code is shown: only the chosen phones can open it.
3. Send the file to the technician any way you like (mail, chat, a USB stick). RackTrail imports it with or without a NetBox session.

The plugin reads the site through NetBox's own REST API views, run inside NetBox as the exporting user, with the same filters and `?fields=` as the app's download. So the package holds exactly the objects that user may view, in the API's own shape. All reads happen in one database transaction (`REPEATABLE READ` on PostgreSQL), so the package is a consistent snapshot of the site.

Encrypted files wait in a folder of their own until they expire or someone deletes them under **Plugins › Site package exports**, which lists every export (who, which site, for which phones, when, until when). Revoking a phone stops new packages for it and deletes the waiting files of exports that include it; a file already handed over stays readable on that phone until it expires, so wipe or reset a lost phone too.

## Install

Supported: NetBox 4.5 to 4.7, and optionally netbox-map 0.12 for floor plans.

```
pip install ./netbox-plugin        # from a checkout of this repository
```

In `configuration.py`:

```python
PLUGINS = ["netbox_racktrail"]  # with "netbox_map" if you use it

PLUGINS_CONFIG = {
    "netbox_racktrail": {
        # The address technicians sign in to in the app (https). Without it, the address the
        # export page was opened at, which must be https.
        "instance_url": "https://netbox.example.com/",
        "default_validity_days": 7,
        "max_validity_days": 30,
        # Where encrypted packages wait for their download. Default: a folder in the system's
        # temporary directory. Never a folder the web server serves.
        "export_dir": "/var/lib/netbox/racktrail",
        "include_backgrounds": True,
    },
}
```

Then `python manage.py migrate` and restart NetBox.

## Permissions

- **Export**: *RackTrail › site package export* with **add**, plus **view** on the site. The package also needs view on locations, racks, device types, devices, interfaces, front and rear ports, cables and IP addresses (and netbox-map floor plans and tiles, when installed); an export stops with a message naming what is missing. Object constraints apply: a user limited to some racks exports only those.
- **List and delete others' exports**: **view** and **delete** on *site package export*. Everyone sees and may delete their own.
- **Phones**: **add** on *RackTrail phone* to register one, **change** to revoke one, **view** to list them. Exporting needs no permission on phones: the export page offers every phone that isn't revoked.

## Management commands

```
python manage.py racktrail_phone add --name "Ana's phone" --code "racktrail-phone:v1?k=..." \
    --fingerprint "AB12 CD34 EF56 7890" [--user field.admin]
python manage.py racktrail_phone list
python manage.py racktrail_phone revoke "Ana's phone" [--user field.admin]

python manage.py racktrail_export --site fictitious-hq --user field.admin --phone "Ana's phone" \
    --output-dir /srv/exports --days 7 [--url https://netbox.example.com/] [--no-backgrounds]
```

`--site` takes an id, slug or name and `--phone` a registered phone's name; both may be repeated. The command prints each file, its expiry and the phones it opens on.

## Tests

The format:

```
cd netbox-plugin
python -m pip install "tink>=1.10,<2" "cryptography>=42"
python -m unittest discover -s tests -t .
```

The plugin needs a NetBox checkout with PostgreSQL and Redis (CI runs NetBox 4.5, 4.6 and 4.7):

```
pip install -r <netbox>/requirements.txt "netbox-map==0.12.0" -e ./netbox-plugin
cp netbox-plugin/testing/configuration.py <netbox>/netbox/netbox/configuration.py
cd <netbox>/netbox && python manage.py test netbox_racktrail
```

`tests/vectors/` holds packages the other side's tests open, all for one fictitious phone: the same fictitious records written by `racktrail_package` (`python-v1`) and by the app (`kotlin-v1`), and a site the plugin exported from a real NetBox (`netbox-v1`), which the app's tests import and trace offline. `phone-test-key.pem` is that phone's private key: it is test-only and public in this repository, so never register it in a real NetBox. To rewrite them:

```
python3 netbox-plugin/tests/make_vectors.py
RACKTRAIL_WRITE_VECTORS=1 ./gradlew :netbox:test --tests '*SitePackageVectorsTest*'
cd <netbox>/netbox && RACKTRAIL_WRITE_VECTORS=1 python manage.py test netbox_racktrail.tests.test_vectors
```
