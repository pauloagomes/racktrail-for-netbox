# Site package format, version 1

A site package carries one NetBox site's full offline copy from NetBox to a phone that can't reach NetBox (issue #16). An administrator exports it from NetBox; the technician imports it in RackTrail from a file, together with the **import code** shown as a QR code next to the download. The phone needs no connection to NetBox to import it, but it must be signed in to the same NetBox instance (option A of the issue).

Two implementations share this format and are tested against each other:

- `netbox-plugin/racktrail_package/format.py`: the writer used by the NetBox plugin, and a reference reader (Python, Google Tink).
- `netbox/src/main/kotlin/.../SitePackage.kt`: the app's reader, and a writer for tests (Kotlin, Tink for Android).

The test vectors in `netbox-plugin/tests/vectors/` hold the same records written by each side; each side's tests open both files. `netbox-v1` is a site the plugin exported from a real NetBox, which the app's tests import.

## File layout

| Bytes | Content |
|---|---|
| 0–7 | Magic `RTSITE\0` followed by the format version (`0x01`). Plaintext. |
| 8– | [Tink streaming AEAD](https://developers.google.com/tink/streaming-aead) `AES256_GCM_HKDF_1MB` over the body: a 256-bit key, HKDF-SHA256, 256-bit derived keys, 1 MiB ciphertext segments. The associated data is the 8-byte magic. |

The key is 32 random bytes made for each export. It is never written to the file. The import code carries it, together with the SHA-256 of the whole file:

```
racktrail-import:v1?k=<key, base64url without padding, 43 characters>&fp=<SHA-256 of the file, 64 lowercase hex digits>
```

Anyone who holds the file **and** the code can read the site's inventory until the package expires. Share them over different channels (for example the file by a file transfer, the code shown on screen or printed).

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
| The file's SHA-256 matches the import code | `WRONG_FILE` |
| The magic and the version | `NOT_A_PACKAGE`, `UNSUPPORTED_VERSION` |
| Every segment authenticates with the key (a wrong key, a changed or cut file) | `UNREADABLE` |
| The header's NetBox URL is the session's | `OTHER_INSTANCE` |
| Not expired (the phone's clock) | `EXPIRED` |
| Size: file 512 MiB, body 1 GiB, 1.2 million records, 16 MiB per line | `TOO_LARGE` |
| Record order, counts, JSON, ids, and the same rules a download applies (rack and device geometry, tiles, links between objects) | `INVALID_DATA` |

The records then go through the download's own mapping and staging, and end in the same atomic swap: if anything fails, the previous copy and its sync time stay. The copy's sync time is the export time. When the phone already holds a newer copy of the site, the app asks before replacing it. Free space is checked as for a download (four times the file's size, twice, plus the reserve) and again while rows are written.

Not checked in version 1: who exported the package (shown to the technician as `exported_by`), and whether the export is still the newest one.

## Compatibility

A reader refuses a version it doesn't know (`UNSUPPORTED_VERSION`), from the magic or from the header. A new record type, or a change in the meaning of a field, needs a new version. Adding fields to API objects or to the header does not.
