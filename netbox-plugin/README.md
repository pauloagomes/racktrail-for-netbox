# RackTrail site packages for NetBox

Issue #16: export one NetBox site as an encrypted package that RackTrail imports without reaching NetBox. A package opens only on the registered phones it was exported for.

This folder holds `racktrail_package`, the format's writer and reference reader in Python (Google Tink and `cryptography`), described in [docs/site-package-format.md](../docs/site-package-format.md). The NetBox plugin that exports a site with it (a per-site download and a management command) comes in a follow-up pull request.

## Tests

```
cd netbox-plugin
python -m pip install "tink>=1.10,<2" "cryptography>=42"
python -m unittest discover -s tests -t .
```

`tests/vectors/` holds the same fictitious site written by this module (`python-v1`) and by the app (`kotlin-v1`), both for one fictitious phone. `phone-test-key.pem` is that phone's private key: it is test-only and public in this repository, so never register it in a real NetBox. Both test suites open both files. To rewrite them:

```
python3 netbox-plugin/tests/make_vectors.py
RACKTRAIL_WRITE_VECTORS=1 ./gradlew :netbox:test --tests '*SitePackageVectorsTest*'
```
