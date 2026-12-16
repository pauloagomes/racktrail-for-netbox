# RackTrail site packages for NetBox

Issue #16: export one NetBox site as an encrypted package that RackTrail imports without reaching NetBox.

This folder holds two Python packages, installed together as `netbox-racktrail`:

- `netbox_racktrail`, the NetBox plugin that exports a site (a button on the site page, a list of exports and a management command).
- `racktrail_package`, the format's writer and reference reader (Google Tink only), described in [docs/site-package-format.md](../docs/site-package-format.md).

## How an export works

1. On a site's page, **Export for RackTrail** asks how many days the package stays valid (7 by default, 30 at most) and whether to include netbox-map floor plan backgrounds.
2. NetBox writes the package with a new random key and shows the key once, as a QR code (the import code). The key is never stored on the server.
3. The technician downloads the file, scans the QR code in RackTrail, and imports the file while signed in to the same NetBox. Share the file and the code separately: anyone with both can read the site's inventory until the package expires.

The plugin reads the site through NetBox's own REST API views, run inside NetBox as the exporting user, with the same filters and `?fields=` as the app's download. So the package holds exactly the objects that user may view, in the API's own shape. All reads happen in one database transaction (`REPEATABLE READ` on PostgreSQL), so the package is a consistent snapshot of the site.

Encrypted files wait in a folder of their own until they expire or someone deletes them under **Plugins › Site package exports**, which lists every export (who, which site, when, until when, the file's fingerprint).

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

## Management command

```
python manage.py racktrail_export --site fictitious-hq --user field.admin \
    --output-dir /srv/exports --days 7 [--url https://netbox.example.com/] [--no-backgrounds]
```

`--site` takes an id, slug or name and may be repeated. The command prints each file and its import code: hand them over separately.

## Tests

The format:

```
cd netbox-plugin
python -m pip install "tink>=1.10,<2"
python -m unittest discover -s tests -t .
```

The plugin needs a NetBox checkout with PostgreSQL and Redis (CI runs NetBox 4.5, 4.6 and 4.7):

```
pip install -r <netbox>/requirements.txt "netbox-map==0.12.0" -e ./netbox-plugin
cp netbox-plugin/testing/configuration.py <netbox>/netbox/netbox/configuration.py
cd <netbox>/netbox && python manage.py test netbox_racktrail
```

`tests/vectors/` holds packages the other side's tests open, with their import codes and a test-only key: the same fictitious records written by `racktrail_package` (`python-v1`) and by the app (`kotlin-v1`), and a site the plugin exported from a real NetBox (`netbox-v1`), which the app's tests import and trace offline. To rewrite them:

```
python3 netbox-plugin/tests/make_vectors.py
RACKTRAIL_WRITE_VECTORS=1 ./gradlew :netbox:test --tests '*SitePackageVectorsTest*'
cd <netbox>/netbox && RACKTRAIL_WRITE_VECTORS=1 python manage.py test netbox_racktrail.tests.test_vectors
```
