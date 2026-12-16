# Site package format, version 1

A site package carries one NetBox site's full offline copy from NetBox to a phone that can't reach NetBox (issue #16). An administrator exports it from NetBox for one or more **registered phones**; the technician imports the file in RackTrail, which needs no connection to NetBox. The package opens only on the phones it was exported for. Decisions and rules: RFC §8.2.

Two implementations share this format and are tested against each other:

- `netbox-plugin/racktrail_package/format.py`: the writer used by the NetBox plugin, and a reference reader (Python, Google Tink, `cryptography`).
- `netbox/src/main/kotlin/.../SitePackage.kt`: the app's reader, and a writer for tests (Kotlin, Tink for Android, the JDK's RSA).

The test vectors in `netbox-plugin/tests/vectors/` hold the same records written by each side for a test-only phone key (`phone-test-key.pem`); each side's tests open both files. `netbox-v1` is a site the plugin exported from a real NetBox for that phone, which the app's tests import.

## Phones

Each phone makes its own RSA key pair (3072 bits) in the Android Keystore. The private key never leaves the phone.

- **Phone id**: the SHA-256 of the phone's public key in DER `SubjectPublicKeyInfo` form, 64 lowercase hex digits.
- **Fingerprint**: the first 16 hex digits of the id, uppercase, in four groups: `AB12 CD34 EF56 7890`. People compare it; programs compare the whole id.
- **Registration code**, shown by the app as a QR code and as text:

  ```
  racktrail-phone:v1?k=<public key DER, base64url without padding>&m=<phone model, percent-encoded UTF-8, optional>
  ```

  The key is RSA, 3072 to 4096 bits, public exponent 65537. The code is public: it lets NetBox encrypt for the phone, not read anything. NetBox registers it only after the administrator types the fingerprint shown on the phone.

## File layout

| Bytes | Content |
|---|---|
| 0–7 | Magic `RTSITE\0` followed by the format version (`0x01`). |
| 8–9 | `N`, the length of the recipient block: unsigned 16-bit, big-endian, 1 to 16384. |
| 10 to 9+`N` | The recipient block (below), UTF-8 JSON. |
| 10+`N`– | [Tink streaming AEAD](https://developers.google.com/tink/streaming-aead) `AES256_GCM_HKDF_1MB` over the body: a 256-bit key, HKDF-SHA256, 256-bit derived keys, 1 MiB ciphertext segments. The associated data is every byte before it (magic, length and recipient block), so a changed recipient block fails authentication. |

The package key is 32 random bytes made for each export. It is never written in clear. The recipient block carries it once per phone, encrypted with that phone's public key:

```json
{"recipients":[{"phone":"<phone id, 64 hex digits>","key":"<wrapped key, base64>"}]}
```

- 1 to 64 recipients, each phone id at most once. Readers ignore other fields.
- `key` is RSA-OAEP with SHA-256, MGF1 with SHA-1 (what the Android Keystore supports on every Android version the app runs on) and an empty label. Its length is the size of the phone's modulus.

A phone finds its own entry by its id and unwraps the key with its private key. A phone that isn't in the list can't read anything but the list.

## Body

Once decrypted, the body is gzip (one member, `MTIME` 0, no file name) of UTF-8 NDJSON: one JSON object per line, each line ending with `\n`.

1. **Header**, the first line:

   ```json
   {"type":"header","format":"racktrail-site-package","version":1,
    "instance":{"url":"https://netbox.example.test/","id":"..."},
    "site":{"id":1,"name":"Fictitious HQ"},
    "exported_at":"2026-12-16T12:00:00Z","expires_at":"2026-12-23T12:00:00Z",
    "exported_by":"field.tech"}
   ```

   Times are UTC, whole seconds, with a `Z`. `expires_at` is after `exported_at` and at most 30 days later (the plugin's default is 7 days). `instance.url` is the NetBox base URL the plugin was reached at. Readers ignore header fields they don't know.

2. **Data records**, `{"type": T, "object": {...}}`, where the object is the NetBox REST API representation of one object, with at least the fields the app's download asks for with `?fields=` (`NetBoxFieldRepository.*_FIELDS`). Types come in this order, each type's records together (a type may have none):

   `site` (exactly one, the header's site), `location`, `rack`, `device_type` (the types of the package's devices, for their height), `device`, `interface`, `front_port`, `rear_port`, `cable`, `ip_address`, `floorplan`, `floorplan_tile` (netbox-map), `background`.

   A `background` record is `{"type":"background","floorplan":<plan id>,"content_type":"image/png","data":"<base64>"}`: the background image of one plan of the package, at most one per plan.

3. **End**, the last line: `{"type":"end","counts":{"site":1,"location":2,...}}` with the number of records of every type. Nothing may follow it.

Because the end record and Tink's last segment both have to be present and valid, a file cut short or changed anywhere is refused, never read as a smaller site.

## What the app checks

In this order, before anything is written to the phone:

| Check | Refused as |
|---|---|
| The magic and the version | `NOT_A_PACKAGE`, `UNSUPPORTED_VERSION` |
| The phone has a key (the technician opened the registration screen once) | `PHONE_NOT_SET_UP` |
| The recipient block is well formed and lists this phone | `UNREADABLE`, `NOT_FOR_THIS_PHONE` |
| The key unwraps, and every segment authenticates with it (a changed or cut file) | `UNREADABLE` |
| The header's NetBox URL is the session's (packages-only mode: the URL of its first package) | `OTHER_INSTANCE` |
| Not expired (the phone's clock, never earlier than the latest time the app has seen) | `EXPIRED` |
| Size: file 512 MiB, body 1 GiB, 1.2 million records, 16 MiB per line | `TOO_LARGE` |
| Record order, counts, JSON, ids, and the same rules a download applies (rack and device geometry, tiles, links between objects) | `INVALID_DATA` |

The records then go through the download's own mapping and staging, and end in the same atomic swap: if anything fails, the previous copy and its sync time stay. The copy's sync time is the export time. When the phone already holds a newer copy of the site, the app asks before replacing it. Free space is checked as for a download (four times the file's size, twice, plus the reserve) and again while rows are written.

Not checked in version 1: who exported the package (shown to the technician as `exported_by`), whether the export is still the newest one, and whether the phone was revoked after the export.

## Compatibility

A reader refuses a version it doesn't know (`UNSUPPORTED_VERSION`), from the magic or from the header. A new record type, or a change in the meaning of a field, needs a new version. Adding fields to API objects or to the header does not.
