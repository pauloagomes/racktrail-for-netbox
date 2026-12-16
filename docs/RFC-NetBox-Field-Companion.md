# RFC: NetBox Field Companion for Device and Rack Lookup

**Status:** Draft  
**Version:** 0.2  
**Date:** 27 November 2026  
**Type:** Internal prototype proposal

## 1. Summary

Create a lightweight Android companion app for field technicians who need to locate network devices and understand their documented physical connections. The app reads inventory and cabling data from NetBox and presents it in a mobile-friendly workflow.

The prototype also includes a personal work list: technicians can save devices they need to check, mark them as checked, and remove them from the list. The initial prototype is read-only with respect to NetBox; work-list changes remain local to the device.

Offline device lookup is part of the prototype. Technicians download the sites they plan to visit so they can find a device's recorded rack and rack unit even if their phone cannot reach NetBox.

## 2. Problem

When a technician is asked to troubleshoot a network or IP connectivity issue, it can take time to find the relevant device, identify its rack and port, and trace the documented cable path. NetBox contains this information, but navigating the full interface on a phone while working in the field may be cumbersome.

Technicians may also need a simple way to keep track of devices they intend to inspect during a visit.

## 3. Goals

- Find devices by name, IP address, or asset tag.
- Filter search results by device type and site.
- Browse sites and racks and see the devices installed in each rack.
- Show a device’s type, site, rack, rack position, and interfaces.
- Follow documented connections from a port to the connected endpoint, including patch panels where represented in NetBox.
- Clearly distinguish missing documentation from an unconnected port.
- Let a technician maintain a personal work list of devices to inspect.
- Provide a mobile-first flow suitable for use at a rack.

## 4. Out of scope for the prototype

- Creating or editing devices, interfaces, cables, or rack assignments in NetBox.
- Shared work lists, team assignments, or centralized completion reporting.
- Ping or other active network diagnostics.
- Automatic discovery or verification of physical cabling.
- Replacing the NetBox web application or existing mobile clients.

## 5. Users and primary workflow

**Primary user:** A field technician or network support worker using an Android phone.

**Main workflow:**

1. Search for a device using its name, IP address, or asset tag; optionally filter by device type or site.
2. Open the device details.
3. Review the device’s site, rack, rack position, and connected ports.
4. Tap a connection to follow the documented path to the next device or patch-panel port.
5. Add the device to **My work list** if it needs inspection.
6. Mark it **Checked** after the technician has inspected it, or remove it from the list.

**Alternative workflow:** Browse a site’s racks, open a rack, select a device, then inspect its details and connections.

## 6. Proposed screens

### 6.1 Find a device

- Title: **Find a device**
- Search hint: **Enter a device name, IP address, or asset tag**
- Filters: **Device type** (default **All types**) and **Site** (default **All sites**)
- Result example: **Router 100** · **Router** · **HQ**
- Empty state: **No devices found. Check your search or filters.**

### 6.2 Sites and racks

- Title: **Racks**
- Site selector or site heading
- Search hint: **Search racks**
- Rack row example: **Core Rack 01** · **18 devices**
- Rack view shows the devices and their rack positions when that data is present.
- Empty state: **No racks found for this site.**

### 6.3 Device details

Show:

- Device name and type
- Site
- Rack and rack position, if assigned
- Interfaces and their connection endpoints
- **View rack** action when rack placement is known
- **Add to work list** / **Added to work list** action
- **Ping** as a disabled placeholder during the prototype, if included visually

For a port with no cable connection recorded, display **Connection not documented**. Do not imply that the port is physically unused.

### 6.4 My work list

- Title: **My work list**
- Each item shows device name and, when available, site and rack.
- Statuses: **To check** and **Checked**.
- Actions: **Mark checked** and **Remove from work list**.
- The initial list is stored locally on the technician’s phone and is not shared with other users.

## 7. Functional requirements

- **FR-1:** Search devices using name, IP address, or asset tag.
- **FR-2:** Filter devices by type and site.
- **FR-3:** Browse racks by site and view installed devices and rack positions.
- **FR-4:** Display device location and relevant interfaces.
- **FR-5:** Display and navigate documented cable connections.
- **FR-6:** Show an explicit missing-documentation state when connection data is absent.
- **FR-7:** Add and remove devices from a local personal work list.
- **FR-8:** Mark work-list entries as checked or to check.
- **FR-9:** Keep NetBox inventory operations read-only. The approved writes are on-demand ping (§9), which records a result via `POST /api/plugins/netbox-ping/ping-results/ping-now/`, device and rack photos (§9.1), and management of the app’s sign-in token. The token is created with `POST /api/users/tokens/provision/` from the user name and password and deleted with `DELETE /api/users/tokens/<id>/` (only the id the app created) at sign-out, on account replacement, or after a failed or cancelled sign-in. Unsuccessful revocations are retried at startup. No other write is allowed; the client enforces this with an allowlist.
- **FR-10:** While connected to NetBox, let the technician select a site and download its device location data for offline use. Where the phone can't reach NetBox, let the technician import a site package exported from the same NetBox instance (issue #16).
- **FR-11:** When NetBox is unreachable, search downloaded sites by device name, IP address, or asset tag, filter by type and site, and browse saved racks. Device details show the recorded site, rack, and rack position when available.
- **FR-12:** Show an offline indicator, the last successful sync time for the selected site, and which sites are available offline. If a search has no matches, say **No matches in downloaded sites**. If no sites are available, say **Download a site while connected to NetBox to use offline search**.
- **FR-13:** Keep the personal work list usable offline, including adding saved devices and marking them checked. If a saved device's site download has been removed, show the work-list entry and indicate that its location is unavailable offline.

## 8. Data and integration

NetBox is the source of truth for device, IP, site, rack, interface, and cable information. The Android client will retrieve only the data required by the user’s searches and screens through the NetBox API.

Before integration, confirm the installed NetBox version, API capabilities, authentication requirements, and whether the company permits a mobile client to access the instance. Use a dedicated account with read-only inventory access and grant only the permissions needed for the approved operations in FR-9. Do not embed a shared administrator token in the app. Store any user credential using Android’s secure storage facilities, require HTTPS, and avoid logging tokens or sensitive inventory responses.

Password sign-in creates one token per device (`POST /api/users/tokens/provision/`, sent once and never retried). Until it is deleted or saved as the session, the token is kept encrypted as a pending revocation; sign-out keeps the saved credentials and the cleanup marker (the session stays locked) until the token is recorded or NetBox confirms its deletion with a 2xx. A 404 on the deletion counts as revoked only when it is NetBox's JSON `{"detail": …}` for the exact token path; any other 404 is not proof and is retried. Known limit: if the provisioning response is lost (timeout or broken connection after NetBox created the token), the app never received its id or secret and cannot delete it; it expires after 90 days or the user deletes it in NetBox (description `Field Companion - <device model>`).

Prefer implementing the prototype against sample data or a non-production instance first. If the live instance is used, obtain the company’s authorization and administrator review before connecting. A read-only credential limits write operations but does not eliminate the risk of exposing sensitive network inventory.

### 8.1 Offline data

Download one site at a time from the **Racks** screen using **Download for offline use**, or choose any site from the **Offline sites** catalog (issue #4). A download is a **full copy**: devices (IDs, names, roles, positions, asset tags, locations), racks, locations with their hierarchy, interfaces, front and rear ports with their mappings, cables with both terminations, every IP address assigned to the site's devices (with VRF and DNS name), floor plans, tiles and backgrounds. Offline, device details show the ports and cables, and the cable trace runs on the saved copy. Copies saved before full downloads show **Connections require access to NetBox** until refreshed. For downloaded devices that lack rack or position data, identify the missing field as **Not documented in downloaded data**.

Before downloading, the app shows an estimate built from NetBox's `count` (`?limit=1` per list) and the phone's free space, and refuses a download that would not fit. Downloads read pages of up to 1,000 objects with `?fields=`, space the pages, wait out HTTP 429/503 (`Retry-After`, capped and bounded), and write in batches into a staging area that is swapped in atomically: a failure, a permission error (403) at any stage, a budget overrun or a cancellation keeps the previous copy and its sync time. The copy stays in the encrypted database. Incremental refresh (`last_updated__gte`, with deletions from the change log) is a later phase.

Allow **Update** while connected and **Delete** for a saved copy. Replace each site's saved data only after its entire refresh completes. If a refresh fails, keep the previous complete copy and its recorded sync time. Keep the downloaded inventory encrypted in app-private storage and clear it on sign-out. Confirm the company's retention and mobile-device requirements before storing production data.

**Site packages (issue #16; decisions and rules in §8.2).** Where a phone can't reach NetBox (a network that blocks it, a site without coverage), an administrator exports one site from NetBox as an encrypted package for the phones registered to receive it. The app imports it without any connection, signed in to the same NetBox instance or in packages-only mode, which needs no account; the package expires after 7 days by default, 30 at most. The import checks everything before writing, uses the download's own mapping and atomic swap, and records the export time as the copy's sync time. Format and checks: [site-package-format.md](site-package-format.md). The NetBox plugin lives in `netbox-plugin/` (NetBox 4.5 to 4.7): phone registration and export. In the app, **Settings › Register this phone** shows the phone's registration code and fingerprint, **Offline sites → Import package** takes the file from the system file picker, asks before replacing a copy newer than the package, and offers to delete the file afterwards; **No network to NetBox? → Import package** on the sign-in screen opens packages-only mode. An imported copy shows **Imported** with its import time, the export time and the exporting NetBox user until the next download replaces it. Exporting needs a dedicated permission (add on *site package export*) besides view on the inventory, and every export is listed with who made it, when, until when and for which phones.

**Offline sites management (issue #4).** Account, Find and the offline card on Racks open the same management screen. The online catalog is paginated and filtered by name or region. A saved copy is shown with its sync time, size and inventory counts. Download confirmation shows size and time estimates and available space. Updating or deleting one or all copies asks for confirmation. Deleting copies keeps the work list. Jobs show per-site stage and percentage with Cancel, and Account can require an unmetered connection for newly queued work.

### 8.2 Site packages (issue #16)

A site package lets a technician carry one site's inventory to a phone that never reaches NetBox: a network that blocks it, a site without coverage, a phone that is never allowed on the management network. This section records the decisions on the issue's open questions and the rules both sides follow; the byte-level format is in [site-package-format.md](site-package-format.md).

**Decisions**

| Question | Decision | Why |
|---|---|---|
| Session model | **Option B, with registered phones.** A phone that can't reach NetBox uses the app in **packages-only mode**: no NetBox account, read-only, only the sites imported from packages. The first package ties the mode to its NetBox instance; packages from another instance are refused, and leaving the mode deletes the copies. A phone signed in to NetBox can import packages from its own instance too. | The phone may never connect to the server, so a session can't be required. Option B without registration would make the file and its import code a credential that opens on any phone; binding each package to registered phones removes that. |
| Phone registration | Each phone has its own key pair, made in the Android Keystore. The app shows the public key as a **registration code** (a QR code and text) with a short fingerprint; an administrator adds it in the plugin under a name, typing the fingerprint shown on the phone to confirm it. Packages are encrypted for the phones chosen at export, and open only on them. | The private key never leaves the phone's Keystore, so a copied file opens nowhere else. Registration needs no network on the phone: the code is public and can travel by any channel, and the typed fingerprint catches a code swapped on the way. |
| Plugin or standalone exporter | **NetBox plugin** `netbox_racktrail`, with **Export for RackTrail** on the site page, a list of registered phones, and the `racktrail_export` and `racktrail_phone` management commands. | Best experience for administrators. The plugin reads through NetBox's own REST API views, so the objects are what the app already maps from a download; the Python side only writes them. Cross-language test vectors and a package exported from a real NetBox keep both sides in step. |
| Expiry and retention | A package is valid for **7 days by default and 30 at most** (plugin settings `default_validity_days`, `max_validity_days`). The server deletes its copy of the file at expiry. In packages-only mode the imported copy is **deleted when its package expires** (while the app is open, or before it shows anything the next time it opens); with a NetBox session it is kept like a downloaded copy, until it is updated, deleted or the user signs out. | In packages-only mode nothing else ever ends a copy: there is no account to sign out of or revoke. |
| Who may export and register | A dedicated permission, **add** on *site package export*, on top of **view** on the inventory, to export; **add** on *RackTrail phone* to register a phone, and **change** to revoke one. A package holds only what the exporting user may view, and every export is listed with its user, site, phones and expiry. | Exporting a whole site is a bulk read that leaves NetBox, and registering a phone decides where packages can be read, so both are granted on purpose, not with view access alone. |

**Phone key and registration**

- The app makes an RSA 3072 key pair in the Android Keystore (hardware-backed where the phone has it), for decryption with OAEP (SHA-256). The private key can't be exported, and from Android 9 it works only while the phone is unlocked. The app asks for a screen lock (PIN, pattern or password) before it makes the key.
- The phone's id is the SHA-256 of its public key. Its fingerprint, the first 16 hex digits in four groups (`AB12 CD34 EF56 7890`), is shown on the phone and in NetBox.
- The registration code is `racktrail-phone:v1?k=<public key, base64url>&m=<phone model>`. The app shows it as a QR code and can share it as text; the plugin takes it pasted or read with a camera, and refuses it unless the fingerprint typed by the administrator matches.
- Revoking a phone stops new exports to it and deletes the files still waiting on the server for it. Packages already handed over stay readable on it until they expire.
- Uninstalling the app, clearing its data or removing the phone's screen lock can delete the key; the phone then shows a new code and must be registered again.

**Package**

- One random 256-bit key per export, never stored in NetBox. The file carries it wrapped (RSA-OAEP) once for each chosen phone, at most 64.
- The file is an 8-byte magic, the list of recipient phones, then Tink streaming AEAD (`AES256_GCM_HKDF_1MB`) over gzip-compressed NDJSON, authenticated together with the magic and the recipient list. The first line is the header (format version, NetBox URL and instance id, site, export and expiry times, exporting user), then the site's records in a fixed order, then an `end` record with counts. Truncation and any changed byte fail authentication.
- The export reads every object in one database transaction (repeatable read on PostgreSQL), so a package is a consistent snapshot of the site, which the paged download can't promise.
- Limits, the same on both sides: 512 MiB file, 1 GiB decompressed body, 1,200,000 records, 10 MiB per floor plan background. The plugin refuses an export the app would refuse, and leaves out (and reports) a background the app wouldn't take.

**Import on the phone**

- The technician picks the file with the system file picker. There is no import code: the package opens only with the key of a phone it was exported for.
- Before anything is written, the app checks the format and version, that the package is for this phone, the key, the NetBox instance, the expiry and the data, the same checks a download's data goes through. Each failure has its own message and leaves the copy already on the phone untouched. No plaintext is written to disk: records go straight into the download's staging area and are swapped in at the end.
- A package older than the copy on the phone is imported only after the technician confirms.
- The copy records the export time as its sync time, and its card says **Imported** with the import time, the exporting user and, in packages-only mode, when it expires. After a successful import the app offers to delete the package file.
- Packages-only mode is locked with the phone's own screen lock or biometrics when the app starts and after 5 minutes in the background.
- Expiry uses the phone's clock, but the app keeps the latest time it has seen: setting the clock back neither revives an expired package nor delays the deletion of a copy.

**Risks**

- A registered phone that is lost while unlocked, or with a known screen lock, exposes the sites imported on it until they expire; revoking it only stops new exports. Short validity limits this.
- An exported package outlives the exporting user's token and permissions; expiry is the only limit.
- A changed clock can still make a package look expired too early, or let one be imported before the phone has seen the real time; the latest-time rule only stops turning the clock back.
- Keys on phones without secure hardware are kept by the Android Keystore in software.

## 9. Ping and diagnostics

Ping is not part of the first functional prototype. NetBox documents inventory; it does not itself establish that a device is currently reachable. A future ping feature would require a service or network path able to reach the target, permission to run diagnostics, and a clear explanation of where the check originates.

A ping result must not be presented as definitive device health: success means a response was received from the checking location, while failure can result from routing, filtering, ICMP policy, or device state. If later approved, show the check time, source, and result, and use wording such as **No ping response** rather than **Device is down**.

**Approved (on-demand ping).** The device screen offers a **Ping** button per IP address while online. It calls the netbox-ping plugin's `ping-now` action (owner's PR DenDanskeMine/netbox-ping#43), so the check runs on the NetBox server or its jump host, never on the phone, and the screen says so. Results read **Ping response in X ms** or **No ping response**, with the check time; they are not saved in the offline copy. One attempt per tap, no automatic retry. The technician keeps a single token, which may have write access; the recommended NetBox user has view on the inventory and only add/change on netbox_ping › Ping Result. With a read-only token the button reports the missing permission and nothing else changes. Without the plugin or its `ping-now` route the buttons are hidden with an explanation.

### 9.1 Device and rack photos

Device and rack details list Image Attachments with thumbnails and a full-screen viewer while online. **Adicionar foto** offers the camera and Android photo picker. The app applies the source orientation, reduces the longest side to at most 2048 px, and encodes JPEG at quality 85 without copying EXIF metadata. The camera’s temporary file is removed after processing or cancellation.

NetBox 4.5 accepts a multipart POST at `/api/extras/image-attachments/` with `object_type`, `object_id`, `name`, `description`, and `image`. The app permits only `dcim.device` and `dcim.rack` for positive IDs supplied by inventory details. Listing uses GET with `object_type` and `object_id` filters. The media URL uses the same authenticated HTTPS client, with certificate pinning when configured and bounded reads. [Serializer](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/api/serializers_/attachments.py#L15-L35) · [Model](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/models/models.py#L662-L689) · [Filters](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/filtersets.py#L459-L469)

Uploads have their own timeouts (60 s write and read, 120 s per call) and run in the session scope, so leaving the screen does not cancel the POST. When the whole body was sent without an answer (timeout, dropped connection, or 504), the app lists the object's attachments once; a new attachment with the same random reference at the end of its name confirms the upload and suppresses retry. A failed lookup or no confirmed match leaves the result uncertain. A manual retry looks for the reference with any attachment ID, and only sends another POST if the lookup succeeds and the reference is absent. Thumbnails and the viewer share an in-memory cache of reduced bitmaps (1/8 of the heap); NetBox 4.5 exposes no thumbnail, only `image_width`/`image_height`, which are used to skip oversize images without downloading them. A camera capture pending when the process is killed is resumed from the saved state; start-up cleanup removes only capture files older than one hour.

Offline, the photo section shows a connection notice and disables adding photos. An offline photo queue (*fila offline de fotos*) remains future work.

Before upload, a preview shows the photo with an identification stamp: a semi-transparent bottom band of at most about 20% of the image height, with text scaled to the resolution and wrapped. The user can turn the stamp off for that photo and then send or cancel. Settings keep a main stamp switch (on by default) and one switch per field on the device. Date and time with offset, object name, site and facility, location, and rack with U position are on by default. Asset tag and serial, tenant, technician (the NetBox user name, personal data under LGPD), and GPS coordinates are off by default. The time is EXIF DateTimeOriginal/OffsetTimeOriginal read before EXIF removal; without it the stamp says *Enviada em* with the current time. GPS is read only from the photo's own EXIF, never from location permission, and the uploaded file still carries no EXIF. Empty fields are omitted and no extra NetBox request is made. NetBox 4.5's nested location has no parent, so only the location name is stamped. The attachment `name` (≤ 50 characters) and `description` (≤ 200 characters) carry the same data for search.

## 10. Security and privacy

- Require HTTPS with normal certificate validation.
- Use a dedicated NetBox account with the narrowest feasible permissions. Inventory access is read-only. A token needs write access for on-demand ping, adding device or rack photos, and revoking itself if the app created it.
- Never place API secrets in source control, app logs, analytics, screenshots, or shared work-list data.
- Export a site package only for phones that are registered and still in use, and revoke a phone as soon as it is lost. A package opens only with the key of a phone it was exported for, a key that never leaves that phone's Android Keystore, so the file may travel by any route; it should still be deleted once it has been imported.
- Store credentials in Android secure storage and provide a way to clear them.
- Avoid collecting or transmitting personal technician data beyond what the app needs.
- Confirm company security, mobile-device, and data-handling policies before using production inventory.

## 11. Acceptance criteria for the prototype

- A user can search for a known sample device by name and by IP.
- Type and site filters narrow the device results correctly.
- A device details screen displays its location and interface connections from the sample NetBox data.
- A user can follow at least one documented connection to its endpoint.
- Missing cable data is labeled **Connection not documented**.
- A user can add a device to **My work list**, mark it checked, and remove it.
- Writes are limited to the operations in FR-9. Verify photo capture, selection, upload, and viewing on both a device and a rack in a test NetBox.
- A technician can complete the sample task—find a device and locate its rack and connected port—without needing to navigate unrelated NetBox pages.

- After downloading a sample site, put the phone in airplane mode and reopen the app. Search by name, IP, and asset tag and locate the sample device's site, rack, and rack unit. Open the same device through the saved rack list.
- Verify that results show the last successful sync time and that a device outside downloaded sites produces a message scoped to those sites.
- Interrupt a refresh and verify that the last complete download remains searchable with its original sync time. Confirm that work-list status changes persist after restarting the app offline.

## 12. Open questions

1. Which NetBox version will the prototype target?
2. Does the current inventory consistently record device placement, interfaces, and cables through patch panels?
3. Should the work list reset after a visit, persist until cleared, or support named visits later?
4. Is the work list strictly personal, or will technicians eventually need shared assignments?
5. What authentication method and device-management requirements does the company require for Android access?
6. What is the representative real-world trace path (for example, IP → router interface → patch panel → rack)?

7. Which sites should be included in the offline pilot, and how long may a downloaded copy be kept on the phone? Site packages (issue #16) expire after 7 days by default and 30 at most; the copy imported from one is kept like a downloaded copy while signed in, and deleted at expiry in packages-only mode.

## 13. Suggested implementation sequence

1. Build the three primary views with representative sample data: search, rack browse, and device details.
2. Add the local personal work list and its status actions.
3. Add per-site downloads and validate the lookup workflow with a technician using a realistic example in airplane mode.
4. Confirm data quality, access approval, and security requirements.
5. Connect to a test NetBox instance, or to production only after explicit authorization and administrator review.
6. Reassess whether a dedicated mobile app adds value beyond existing NetBox mobile tools before expanding scope.
