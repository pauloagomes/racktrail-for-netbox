# RackTrail for NetBox — Android app for NetBox field technicians

RackTrail helps field technicians find NetBox devices, racks, connections, and floor-plan locations from an Android phone. It supports online inventory access, encrypted offline site copies, cable traces, on-demand pings through an optional NetBox plugin, and photo attachments for devices and racks. The app was previously called **NetBox Field Companion**. See the [RFC](docs/RFC-NetBox-Field-Companion.md) and the [interactive prototype](docs/prototipo-field-companion.html) for the original design references.

**Screenshots**

| Sign in | Device details with Ping | Photos |
|---|---|---|
| ![Sign-in screen](docs/screenshots/sign-in.png) | ![Device details with Ping](docs/screenshots/device-detail-ping.png) | ![Photos](docs/screenshots/photos.png) |

| Photo preview with stamp | Account and app version | |
|---|---|---|
| ![Photo preview with stamp](docs/screenshots/photo-preview-stamp.png) | ![Account screen showing the app version](docs/screenshots/account-version.png) | |

| Site package imported | Offline sites with See devices | Find listing a saved site (Português) |
|---|---|---|
| ![Import result with the See devices button](docs/screenshots/site-import-done.png) | ![Offline sites with the See devices button](docs/screenshots/offline-sites-see-devices.png) | ![Find listing the devices of the saved site HQ, in Brazilian Portuguese](docs/screenshots/find-site-devices-pt-br.png) |

Screenshots use sample data.

## Languages

The app follows the device language by default. In **Settings**, choose **System default**, **English**, or **Português (Brasil)**. If the device uses a language the app does not support, its English resources are used. On Android 13 and later, the in-app choice stays synchronized with the language option in Android app settings.

## Requirements

- Android 8.0 (API 26) or later.
- NetBox 4.5 or later for online inventory features.
- Optional NetBox plugins: `netbox-map` for floor plans and `netbox-ping` for server-side ping checks. The app remains usable without either plugin.
- JDK 17 and Android SDK 36 to build from source.

## Build and test

Set `JAVA_HOME` to a JDK 17 installation and `ANDROID_HOME` to an Android SDK installation that includes platform 36 and the required build tools. Then run:

```sh
./gradlew :core:test :netbox:test :app:assembleDebug :app:lintDebug
```

To install the debug APK, use Android Studio or `adb install app/build/outputs/apk/debug/app-debug.apk` with a connected Android 8.0+ device or emulator.

## Verify the APK

Download the APK and its `.sha256` file from [GitHub Releases](https://github.com/pauloagomes/netbox-field-companion/releases). From the download directory, use the following commands with the version you downloaded. `apksigner` is part of Android SDK Build Tools.

```sh
sha256sum -c field-companion-0.2.0.apk.sha256
apksigner verify --print-certs field-companion-0.2.0.apk
```

Check that both commands succeed and that the signer certificate's SHA-256 digest matches the expected value below. Ignore case and colon separators when comparing. If the release notes include a fingerprint, use it as an additional reference.

```text
78:AB:48:97:05:78:F1:73:49:BF:F7:B0:8D:88:06:D6:58:58:B8:A6:2F:1B:4F:37:C0:2B:79:73:2D:6B:77:25
```

## License

This project is licensed under the Apache License 2.0; see [LICENSE](LICENSE) and [NOTICE](NOTICE).

Works with NetBox. NetBox is a registered trademark of NetBox Labs, Inc. RackTrail is an independent app and is not affiliated with, sponsored or endorsed by NetBox Labs.

For the original Portuguese documentation, see [docs/README.pt-BR.md](docs/README.pt-BR.md).

---

## 1. Opening the project

1. Install Android Studio Meerkat 2024.3.1 Patch 1 or newer, JDK 17, and Android SDK 36.
2. Choose *File › Open* and select the project directory. Android Studio uses the Gradle 8.11.1 version declared by the wrapper.
3. From a terminal, run `./gradlew :core:test :netbox:test :app:assembleDebug :app:lintDebug`.
4. Run the app on an emulator or device. It opens on the **Find** tab with sample data.

Versions are listed in `gradle/libs.versions.toml`: AGP 8.9.1, Kotlin 2.1.0, AppCompat 1.8.0 (per-app language support on older Android versions), Compose BOM 2024.12.01, Navigation 2.8.5, and Coroutines 1.9.0. Local storage uses Room 2.6.1 (KSP 2.1.0-1.0.29), SQLCipher `sqlcipher-android` 4.13.0, `androidx.sqlite` 2.4.0, and WorkManager 2.10.5. Instrumented tests use AndroidX Test runner 1.6.2 and ext-junit 1.2.1.

### Modules

- `:core`: pure Kotlin. Contains the `FieldRepository` contract, models, and a sample repository with tests (`./gradlew :core:test`). It runs on any JVM, including ARM machines where Android AAPT2 is unavailable.
- `:netbox`: the NetBox-backed repository and API client.
- `:app`: Compose screens and Android integration. Depends on `:core` and `:netbox`.

### CI

`.github/workflows/android.yml` runs unit tests, a debug build, and lint on every pull request and every push to `main`.

### Screenshot tests
JVM screenshot tests render the main screens with Robolectric and compare them with [Roborazzi](https://github.com/takahirom/roborazzi), so a visual change can be reviewed before the APK reaches a phone. They need no device or emulator.

- Tests: `app/src/test/java/br/com/fieldcompanion/screenshots/`. They use sample data only: generic names (`SW-CORE-01`, `HQ`), private `10.x` and TEST-NET (`192.0.2.x`) addresses, and `netbox.example.com`.
- References: `app/src/test/screenshots/*.png`, versioned in git. Each screen is drawn on a phone (411x891 dp, font scale 1.0) and on a small phone with a large font (360x640 dp, font scale 1.3, suffix `-small-font130`), in the app's dark theme. The main phone images (`sign-in.png`, `device-ping.png`, `photos.png`, `photo-preview.png`, `account.png`) have stable names and can be reused in documentation. The language selector has `language-settings-en.png` and `language-settings-pt-BR.png` references.
- Record the references: `./gradlew :app:recordRoborazziDebug`.
- Check against the references: `./gradlew :app:verifyRoborazziDebug`. It fails when a screen changes; the diff images (`*_compare.png`, `*_actual.png`) are in `app/build/outputs/roborazzi/` and the HTML report in `app/build/reports/roborazzi/`.
- `./gradlew :app:testDebugUnitTest` only renders the screens, without comparing them.
- CI runs `:app:verifyRoborazziDebug` on every pull request and, when it fails, uploads the diff images and report as the **screenshots** artifact.
- Update the references in the same commit as an intended visual change: record them, look at every changed PNG, and commit them with the code. Never re-record only to make a failing check pass.
- Limits: Robolectric does not draw the status and navigation bars. `PhotoPreviewInsetsTest` therefore simulates status and navigation bars on the Activity window and checks that the photo preview and viewer controls stay inside the visible area. The tests run on Android SDK 34, because Robolectric's SDK 35 image needs Java 21 and the build uses Java 17.


## 2. Project structure

```
core/src/main/kotlin/br/com/fieldcompanion/
├── data/
│   ├── FieldRepository.kt          # Repository contract
│   ├── model/Models.kt             # UI models mirroring NetBox dcim and netbox-map
│   ├── local/                      # LocalStore, SiteSnapshot, InMemoryLocalStore, SnapshotIndex
│   └── fake/                       # Sample data and repository using LocalStore
core/src/testFixtures/kotlin/…/local/LocalStoreContractTest.kt   # Shared LocalStore scenarios
app/src/main/java/br/com/fieldcompanion/
├── FieldCompanionApp.kt            # Repository wiring, RoomLocalStore, and WorkManager
├── MainActivity.kt                 # Hosts the RackTrail app
├── store/                          # RoomLocalStore (Room + SQLCipher), DAO, entities, Keystore key
├── work/SiteDownloadWorker.kt      # Site download through WorkManager
└── ui/
    ├── FieldApp.kt                 # Navigation, top bar, tabs, and snackbar
    ├── Load.kt, Format.kt          # Loading state and formatting (U40, "Today 14:32")
    ├── theme/Theme.kt              # Colors and typography (dark field-work theme)
    ├── components/Components.kt    # Buttons, search, filters, cards, and empty states
    └── screens/                    # Find, Device, Trace, Racks/Rack, Maps, WorkList
```

Screens interact with `FieldRepository` through `LocalRepository`. To replace sample data with live data, implement the interface and switch the repository in `FieldCompanionApp`; `RoomLocalStore` and the WorkManager scheduler can stay as they are.

## 3. Implemented screens and RFC coverage

| Screen | Features | RFC |
|---|---|---|
| **Find** | Paginated search by name, IP, or asset tag (*Load more*); role and site filters; offline sites with last-sync time; distinct online and offline empty states | 6.1, FR-1, FR-2, FR-11, FR-12 |
| **Device** | Location (rack/U, floor plan, or "not documented"), *View rack*, *View on map*, add to work list, interfaces; an uncabled port is **Connection not documented** (amber dashed outline) | 6.3, FR-4, FR-6 |
| **Cable trace** | End-to-end path through patch panels, with each cable's label, type, and color | FR-5 |
| **Racks / Rack** | Racks by site, search, interactive front elevation highlighting a device, occupancy percentage, offline status card with a shortcut to Offline sites | 6.2, FR-3, FR-10, §8.1 |
| **Maps** | netbox-map floor plans: tile grid, racks with occupancy heatmap, APs, drops (drop → patch-panel port), inter-floor links, planned items; pinch zoom, pan, tap to select, **immersive full screen**, and an accessible item list | RFC extension |
| **My work list** | Mark as checked, remove with undo, progress, and a "Location unavailable offline" notice | 6.4, FR-7, FR-8, FR-13 |

In debug builds, **Use sample data** opens the fictitious inventory, and the top indicator can simulate loss of connectivity. See section 4.7.

## 4. Implementation details

### 4.1 `NetBoxFieldRepository : FieldRepository` — implemented (`:netbox`)

Inventory access is read-only. On-demand ping (§4.8) and photo attachments (§4.9) are separate operations (FR-9). Use the HTTPS client and authentication described in section 4.3. Failures become `FieldError` (`core/.../FieldError.kt`): no network or timeout → `Offline`; HTTP 401/403 → `Unauthorized`; 404 → `NotFound`; 5xx or unreadable response → `Server(status)`. Each has a distinct message in the UI. "No results" is not an error (`null` or an empty list). Endpoint mapping:

| Method | Endpoint |
|---|---|
| `searchDevices(query, filters, limit, offset)` → `Page(items, total, hasMore)` | `GET /api/dcim/devices/?q=&site_id=&role_id=&ordering=name&limit=&offset=` (name, asset tag, and primary IP; `count` is the total). IP search is a **second request**: `GET /api/ipam/ip-addresses/?q=` (address prefix) → `assigned_object.device` from `dcim.interface` interfaces, fetched by `id` with the same filters. Results are merged by device ID, **without duplicates**: devices found through both routes remain among the name matches; IP-only matches follow, sorted by name, and count toward `total`. An empty search without filters returns an empty page (Find shows a prompt; it never loads the entire inventory). |
| `deviceRoles` | `GET /api/dcim/device-roles/` → `DeviceRole(id, slug, name)`. Search filters use a device **role** (Router, Switch…), not a model (`device_type`). |
| `unplacedCount(siteId, roleSlug)` | `GET /api/dcim/devices/?site_id=&role=<slug>`, excluding devices placed in a rack or on a floor-plan tile. |
| `deviceDetail` | `GET /api/dcim/devices/{id}/` + `GET /api/dcim/sites/{id}/` + `GET /api/dcim/{interfaces\|front-ports\|rear-ports}/?device_id=` (`cable`, `link_peers`, `connected_endpoints`). Height in U comes from `GET /api/dcim/device-types/?id=` (the device has no `u_height`). A null `face` is **Face not documented**. |
| `trace(portId, kind)` | Interfaces: `GET /api/dcim/interfaces/{id}/trace/` (list of `[endpoints, cable, endpoints]`). Front and rear ports **do not have `trace/` in NetBox 4.5** (`PassThroughPortMixin`); use `GET /api/dcim/{front-ports\|rear-ports}/{id}/paths/`, and the app shows the first complete path from the origin. A port is identified by ID and type, not by name. |
| `racks`, `rackDetail` | `GET /api/dcim/racks/?site_id=`, `GET /api/dcim/racks/{id}/` + `GET /api/dcim/devices/?rack_id=` (elevation is derived from device positions). |
| `floorPlans` | `GET /api/plugins/map/floorplans/`. If the plugin is missing (404), the list is empty, `mapPluginAvailable` becomes `false`, and Maps explains that netbox-map is unavailable. |
| `tiles` | `GET /api/plugins/map/floorplan-tiles/?floorplan_id=` |
| tile for a device/rack | The documented plugin filters do not include `assigned_object_id`; filter the site's tile list in the app by `assigned_object_type` + `assigned_object_id`. |
| `startDownload(siteId)` | **Full copy** (issue #4). Counts first (progress totals and a free-space check: twice the estimate, since the new copy sits next to the old one until the swap; `DownloadEvent.NotEnoughSpace` otherwise). Then every page of `dcim/sites/{id}/`, `dcim/locations/`, `dcim/racks/`, `dcim/devices/`, `dcim/device-types/?id=`, `dcim/interfaces/`, `dcim/front-ports/` (with the NetBox 4.5 `rear_ports` mappings), `dcim/rear-ports/` and `dcim/cables/` (both `a_terminations`/`b_terminations`), all `?site_id=`; `ipam/ip-addresses/?device_id=` in batches of 50; then floor plans, tiles and backgrounds. Large lists are written page by page into a staging area (`LocalStore.stageSite`) and swapped in with one transaction at the end. Any failure, a 401/403 at any stage, a budget overrun or `cancelDownload` keeps the previous copy and its timestamp. |
| `sitesCatalog(query, regionId, limit, offset)`, `siteRegions` | `GET /api/dcim/sites/?q=&region_id=&ordering=name&fields=` and `GET /api/dcim/regions/`. Each site carries its region, group and saved copy (`CatalogSite.download`). Online only. |
| `downloadEstimate(siteId)` | One `?limit=1` request per list (`count`): devices, racks, interfaces, front and rear ports, cables, locations and floor plans, then `DownloadEstimates` turns the counts into bytes, time and requests. IPs have no site filter in NetBox (only `device_id`), so their count is one per device. Includes the phone's free space. |

- Pagination always uses `limit`/`offset` on the saved base URL (never follows the `next` link): 100 objects per page for screens, 1,000 (NetBox's default `MAX_PAGE_SIZE`) for downloads, with `?fields=` (NetBox 4.x `requested_fields`) so each list sends only what the copy keeps. A server with a lower `MAX_PAGE_SIZE` answers shorter pages; the offset follows what it returned. Download pages are spaced by 150 ms. `exclude=config_context` for device lists. IDs are requested in batches of 50 (`?id=`).
- Throttling: during a download, HTTP 429 or 503 is retried up to 4 times, waiting `Retry-After` (seconds or an HTTP date, at most 60 s; a longer one gives up) or 1, 2, 4, 8 s, within the download's time budget (`RetryPolicy`). Screen reads show the error at once.
- Budget (`FetchLimits.DOWNLOAD`): 400 MB of JSON, 1.2 million objects (nested peers, terminations and mappings included), 6,000 requests and one hour per site (sized for about 2,000 devices × 48 ports). Going over fails the download and keeps the previous copy. Free text is cut at 1,024 characters.
- Space (`DownloadSpace`, the same rule for the estimate and the download): twice the estimate plus a 200 MiB reserve; unknown free space does not pass, and the reserve is checked again between pages.
- The job is a long-running WorkManager worker (foreground service of type dataSync) with a progress notification and a Cancel action; WorkManager would otherwise stop it after about 10 minutes.
- Offline, the device detail lists the ports saved with a full copy, and `trace` follows the saved cables through patch panels (front → rear by the port mapping and position) like NetBox's trace; from a front or rear port it starts at the interface its cable leads to, as `paths/` does. Where a path splits, the first branch is shown and marked **Path branches; showing the first** (online too). Copies saved before full downloads have no ports (`DownloadedSite.fullCopy` false) and show **Connections require access to NetBox** until refreshed.
- Not in this version: incremental refresh (`last_updated__gte`) and photo thumbnails; every refresh reads the whole site again.
- When offline (`isOnline` is false), data comes from `LocalStore` on demand: lists use lightweight reads (`sites()`, `deviceRoles()`, `floorPlans()`, `searchDevices`), and object screens read only that object's site copy (`siteOf` + `site`), caching the two most recent copies. No snapshot is loaded on app startup.
- Online search results leave `floorPlanName` empty (populating it would require reading every site's tiles); the device detail screen shows the floor plan.
- Errors: 401/403 → `Unauthorized`, 404 → `NotFound`, I/O or timeout → `Offline`, other errors → `Server(code)`; invalid JSON → `Server()`. `CancellationException` is rethrown. Tokens, headers, and response bodies are never logged or shown in messages.
- WorkManager jobs carry only the site ID and session generation (§4.3).
- Tests: `./gradlew :netbox:test` runs `NetBoxFieldRepositoryTest` against `FakeNetBox45` (MockWebServer with local HTTPS and fictitious JSON matching NetBox 4.5 and netbox-map 0.12).

netbox-map fields already represented in `Models.kt`: `grid_width`, `grid_height`, `tile_size`, `background_image`, `x_position`, `y_position`, `width`, `height`, `tile_type`, `status`, `orientation`, `label`, `assigned_object_*`, `linked_floorplan`, and `utilization`. The 0.12.x plugin requires NetBox 4.5+.

### 4.2 Offline support (FR-10 to FR-13, §8.1) — implemented

Open **Offline sites** from Account, Find or the offline card in Racks. Search the catalog by site name and filter it by region. While disconnected, the screen shows the copies already on the phone. Each saved copy shows its last sync, disk size when available, and counts of devices and racks. Download and Update show the estimated size, time and available storage before queuing the job. The screen reports each site's progress and offers Cancel. An update keeps the previous copy until its replacement is ready.

Use **Update all** to refresh saved sites one at a time. **Delete** and **Delete all** ask for confirmation and keep every item in the work list. In Account, **Download on Wi-Fi only** makes WorkManager require an unmetered connection for newly scheduled jobs.


**Site packages (issue #16).** A site can also reach the phone as an encrypted package exported from NetBox, for phones that can't reach NetBox. Each phone has its own key pair in the Android Keystore and is registered once in NetBox from the code shown under **Settings › Register this phone**; a package is encrypted for the phones chosen at export and opens only on them. `FieldRepository.importSitePackage` checks the format, that the package is for this phone, the encryption, the NetBox instance, the expiry and the data, then saves it through the download's own staging and atomic swap; any failure keeps the previous copy. The format is shared with the NetBox plugin's Python code and described in [docs/site-package-format.md](docs/site-package-format.md); cross-language test vectors live in `netbox-plugin/tests/vectors/`. The NetBox plugin `netbox_racktrail` ([netbox-plugin/README.md](netbox-plugin/README.md)) registers phones and exports a site through NetBox's own API views as the exporting user, in one transaction, for the phones chosen; it is tested on NetBox 4.5 to 4.7, and a package it exported from a real NetBox imports and traces in the app's tests. On the phone, **Offline sites → Import package** asks for the package file (any file picker, such as Files or a USB drive) and imports it. A phone with no NetBox account uses **No network to NetBox? → Import package** on the sign-in screen instead (the same section has **Register this phone**): that opens packages-only mode, read-only and limited to the NetBox instance of its first package, locked with the phone's screen lock, and each copy is deleted when its package expires. A copy imported this way is shown as **Imported** with the export time and the NetBox user who exported it, and the app offers to delete the package file once the import is done.

On-device data is accessed through the `LocalStore` interface (`core/.../data/local/LocalStore.kt`):

| Method | Purpose |
|---|---|
| `workList()` / `saveWorkList(items)` | Work list in saved order; each item includes a `snapshot`. |
| `downloads()` / `site(siteId)` | Downloaded sites (with `syncedAt`) and a site's `SiteSnapshot`. |
| `replaceSite(snapshot)` | Atomically replaces a site's copy: either the entire copy is saved, or (including on an invalid snapshot) the old copy and timestamp remain. |
| `removeSite(siteId)` | Removes the site's copy and floor-plan images; the work list is unchanged. |
| `stageSite(siteId)` → `SiteStaging` | Full copies (issue #4): `addPorts`, `addCables` (with terminations), `addPortMappings`, `addIpAddresses` in batches, then `commit(snapshot)` swaps everything in one transaction (`abort` or any failure keeps the previous copy). |
| `devicePorts`, `port`, `cable`, `terminations`, `mappingsOfFront`/`mappingsOfRear`, `deviceAddresses`, `hasConnections` | Point reads of a full copy's connections (`SiteConnections`), for the offline detail and trace. Never a whole site in memory. |
| `downloadedSites()`, `freeBytes()` | Saved sites with counts (COUNT queries) and size on the phone (rows estimated, plan images measured); free space for new copies. |
| `searchDevices(query, filters, limit, offset)` | Paginated offline search by name, asset tag, primary IP, or extra IPs (`searchIps`), with role and site filters. |
| `clearAll()` | Sign out: removes the work list, sites, images, and key. |

- `SiteSnapshot`: devices (with position, asset tag and location), search IPs, racks, locations with their parents, floor plans, tiles, local background-image path, and `syncedAt`. `validate()` rejects inconsistent copies before saving. The connections of a full copy (ports, cables, terminations, front/rear mappings, every IP with VRF and DNS name) are separate tables, written through `SiteStaging`.
- Schema 3 (issue #4) adds those tables and three columns (`sites.full_copy`, `devices.location_id`, `racks.location_id`) with `MIGRATION_2_3`, which only adds: saved copies and the work list stay (`FieldDatabaseMigrationTest`). Staged rows use `site_id = -siteId`, which no read asks for; the commit moves them to the real id in the swap transaction, and leftovers of a killed process are dropped by the next download. Room schemas are exported to `app/schemas`.
- **`RoomLocalStore`** (`app/.../store/`): Room over SQLCipher (`SupportOpenHelperFactory`). `replaceSite` uses one SQLite transaction. The database passphrase is 32 random bytes, encrypted with an Android Keystore AES-GCM key (which never leaves the device), and stored in `noBackupFilesDir`. It is never stored in code, logs, or SharedPreferences. If the Keystore key is lost, the unreadable database is deleted and recreated.
- All site tables use `(site_id, id)` keys: each site copy is independent. A device that moved to another NetBox site may appear in two copies; search, `siteOf`, and screens use the most recent one without duplicates.
- At startup, the database is checked (`PRAGMA quick_check`) during recovery; an unreadable file with a valid key is recreated empty, with a one-time notice.
- Floor-plan backgrounds live under `filesDir/plan-backgrounds`; their paths are stored in the snapshot.
- Backups: `allowBackup="false"`, `dataExtractionRules`, and `fullBackupContent` exclude the database, files, and preferences from backup and device transfer.
- WorkManager downloads and refreshes: `startDownload(siteId)` (not `suspend`) passes the site to `WorkManagerDownloadScheduler`, which creates one unique job per site (`KEEP`). `SiteDownloadWorker` calls the repository's `runDownload`. Results are emitted through `downloadEvents` (`DownloadEvent.Completed`/`Failed`) and shown by `FieldApp` in a snackbar. The repository calls `replaceSite` only with a complete copy; a mid-download failure preserves the previous copy and timestamp.
- The work list remains usable if its site is removed: each `WorkItem` stores a snapshot (name, site, rack, position/U) made when it was added. If `workListItems` cannot find the device, the screen uses the snapshot and shows "Location unavailable offline".
- `FakeFieldRepository` reports online with sample data and serves offline data from `LocalStore`. `NetBoxFieldRepository` (§4.1) downloads and builds the `SiteSnapshot`, then calls `replaceSite`; background images are described in section 4.4.
- Tests: `LocalStoreContractTest` (a `:core` test fixture) runs against `InMemoryLocalStore` (`./gradlew :core:test`) and `RoomLocalStore` (`./gradlew :app:connectedDebugAndroidTest`, on an emulator or device), along with `RoomLocalStoreSecurityTest` (encrypted file, key excluded from backup, restart, rollback, `clearAll`).
- Background-image download is implemented; sample data uses `Sketch`.

### 4.3 Credentials and security (§10)

- On first use, open **Sign in** and enter **NetBox URL**, **User name**, and **Password** (a NetBox account). The app asks NetBox to provision a token for this device (`POST /api/users/tokens/provision/`, expires in 90 days, description `Field Companion - <device model>`) and stores only the token. The password is sent once, is never saved, and is not sent before the certificate is accepted. The app's capabilities are limited by the user's NetBox permissions (for example, read-only). **Sign out** ends the local session before trying to revoke a token created by the app. If revocation fails, an encrypted pending entry is retried the next time the app opens. This also applies when sign-in fails after receiving a token. Sign-out remains incomplete until the token is recorded for revocation or NetBox confirms it was deleted: the app keeps the encrypted sign-in and locks the session, and **Clear local data** or the next startup retries. A DELETE 404 counts as revoked only when it is NetBox's own JSON response (`{"detail": …}`); a proxy or HTML 404 stays queued. If sign-in fails and the token can neither be saved for revocation nor deleted, the screen asks the user to delete `Field Companion - <device model>` in NetBox. Limit: if the provisioning `POST` response is lost (for example, a disconnect or timeout after NetBox creates the token), the app never receives the ID or secret and cannot delete it; the POST is not repeated, and the token expires after 90 days or can be deleted in NetBox. Rotating the screen or leaving it during sign-in does not send a second request or skip the wait after rejection. A manually pasted token is never deleted. After accepting a certificate, enter the password again. If NetBox rejects the credentials, wait before trying again. Accounts without a password (SSO) can choose **Use an API token instead**. In this mode, **Test connection** and **Save** require `GET /api/authentication-check/` (NetBox 4.5+) and read the version and plugin through `GET /api/status/`. The test confirms token authentication; inventory permissions are checked when their endpoints are used. The gear icon opens **Settings**. The token is masked, and `FLAG_SECURE` blocks screenshots.
- `:netbox` requires HTTPS and validates certificates using the system's standard rules. If the system rejects a certificate (self-signed, internal CA, or another host name), **Test connection** and **Save** show an **Untrusted certificate** warning with issuer, validity, and SHA-256 fingerprint for comparison with the server. **Trust and continue** pins that exact certificate, byte for byte, for that URL only, and appears only when the certificate matches the URL's host or IP; a certificate for another name cannot be accepted. The SHA-256 fingerprint is encrypted with the credentials. With a saved pin, every handshake must use that exact certificate and the host name is still verified: any other certificate, even one trusted by the system, is refused; screens show offline and the warning returns during testing. Without a pin, the system certificate chain applies. Expired certificates cannot be accepted. Changing the URL clears the exception (`CertificateTrust`, `UntrustedCertificate`).
- Debug builds (`app/src/debug`) also trust user-installed CAs (`debug-overrides`) to support testing against a local NetBox with its own CA. Release builds trust only system CAs and the pinned certificate.
- The client uses `Authorization: Token <token>` for v1 and `Authorization: Bearer nbt_<key>.<token>` for v2. Inventory requests are read-only. `NetBoxClient.isAllowed` permits the on-demand ping POST (§4.8), the photo-attachment POST (§4.9), the POST that provisions this device's token during username-and-password sign-in (`users/tokens/provision/`), and the DELETE for that same app-created token (`users/tokens/<id>/`, including pending revocation). Redirects and response-body logging are disabled. A saved token is valid only for its canonical base URL; another destination requires a new token. See the [official NetBox authentication documentation](https://netboxlabs.com/docs/netbox/integrations/rest-api/#authenticating-to-the-api).
- The URL and token are encrypted with AES-GCM using the Android Keystore and saved in `noBackupFilesDir`, with a key separate from the database key. **Sign out** requires confirmation. The app records cleanup before cancelling WorkManager downloads and deleting credentials, the database, keys, images, and work list. Interrupted cleanup resumes before any session opens. Replacing credentials requires confirmation and uses the same cleanup process for the previous account. If the real cache has no recoverable credentials, cleanup must be confirmed before another account can be used.
- If the database key is lost or the file cannot be decrypted, the app discards the unreadable copy, recreates an empty database, and shows a one-time notice.
- **Use sample data** is available only in debug builds. Fictitious inventory uses separate storage. Each download stores only the site ID and a random session identifier in WorkManager. Jobs from before the change or from another session are rejected. The NetBox session reads inventory through `NetBoxFieldRepository` (§4.1), and offline reads use the saved inventory.

### 4.4 Floor-plan background images — implemented

- A site download fetches each floor plan's `background_image` **with the token**, only over HTTPS on the same canonical host and port as the saved NetBox URL (any other URL is refused before connecting), without following redirects.
- PNG, JPEG, or WebP is accepted only when both `Content-Type` and the file signature match, up to 10 MB (`Content-Length` and streaming reads are limited). SVG, HTML, and mismatched types are refused.
- Each file is **encrypted** with AES-256-GCM (`AesGcmPlanImageCipher`, using only `javax.crypto`) under a non-exportable Android Keystore key (`PlanImageKey`, separate from the database key). Each file gets a fresh nonce, and the site and file name are authenticated as AAD: renaming or moving a file to another site makes it unreadable. Images are decrypted in memory for drawing; plaintext is never written to disk. Sign out deletes the folder and key.
- Before saving and again before decoding (including an older copy), declared image dimensions are checked: at most 8192 px per side and 40 MP.
- Writes have a clear commit boundary: before commit, new images are deleted; after commit (or when the outcome is unknown), an image is deleted only if no saved copy references it. At startup and before each download, files are reconciled with database references (orphaned `.part` files and never-saved images are removed) under the same download lock; downloads run one at a time.
- Reads stop at the smaller of the image limit and the remaining operation budget, and every byte read is charged, including bytes from a refused image. The operation deadline also limits each request timeout and applies while reading the body.
- `DirectoryPlanImages` writes to the current session's `RoomLocalStore` image directory, excluded from backup and deleted when a site is removed, on `clearAll`, and on sign out. Each download uses new names; if the copy is not saved, its new images are removed and the previous copy keeps its images.
- Images share the download operation budget (requests, bytes, and time) with JSON pages. Multiple large images cannot add up without limit; exceeding the budget fails the download and preserves the previous copy.
- A missing or refused image (404, another host, invalid type or size) does not fail the download: the floor plan shows its grid. Network loss or a rejected token still fails the download as before.
- `MapsScreen` decodes files off the main thread using a power-of-two `inSampleSize` (at most 2048 px on the longer side), then scales the image to `gridWidth × tileSize` by `gridHeight × tileSize`. Online, a floor plan uses the downloaded copy's image; without a copy, it shows only the grid. Sample data still uses `PlanBackground.Sketch`.

### Create a sign-in QR code

The scanner accepts only these in-app payloads (the QR code is not a web link and is never opened as a deep link). Prefer an API token with an expiration; use a password only as an alternative:

- **Recommended — API token:** `nfc-login:v1?url=<percent-encoded-HTTPS-URL>&token=<percent-encoded-token>`
- **Alternative — password sign-in:** `nfc-login:v1?url=<percent-encoded-HTTPS-URL>&user=<percent-encoded-user>&password=<percent-encoded-password>`

Fictitious examples using `netbox.example.com` and sample-only values:

```text
nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&token=Example%21OnlyToken
nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&user=field.user&password=Example%21Only
```

The app checks the version, HTTPS URL, field names, duplicates and payload size. Scanning fills the form and highlights the host; it does not contact NetBox until you tap **Sign in** or **Save**. The credential stays in memory while the certificate warning is open. It is discarded if you cancel, leave sign-in or the process ends. An untrusted certificate must be accepted before a password is sent.

**Linux or macOS (qrencode).** Install `qrencode` from your operating system's trusted package manager. The script below prompts for the URL, user name and credential; the password or token is hidden while typing. It encodes every field and pipes the payload directly to `qrencode`, so the secret is not in shell history or process arguments. Choose `t` for the recommended API token or `p` for the password alternative:

```sh
python3 -c '
from getpass import getpass
import sys
from urllib.parse import urlencode
print("NetBox HTTPS URL: ", end="", file=sys.stderr)
url = input()
print("API token (recommended) or password? [t/p]: ", end="", file=sys.stderr)
kind = input().strip().lower()
fields = {"url": url}
if kind == "t":
    fields["token"] = getpass("NetBox API token: ")
elif kind == "p":
    print("NetBox user name: ", end="", file=sys.stderr)
    fields["user"] = input()
    fields["password"] = getpass("NetBox password: ")
else:
    raise SystemExit("Choose t or p")
print("nfc-login:v1?" + urlencode(fields))
' | qrencode -o sign-in.png
```

**Windows (offline).** On a trusted workstation, prepare local wheels for Python `qrcode[pil]` and its dependencies in advance. Then install only from that offline wheel directory and run this script; it uses the same hidden prompt and URL encoding without sending data to a service. Choose `t` for the recommended API token or `p` for the password alternative:

```powershell
py -m pip install --no-index --find-links .\trusted-wheels "qrcode[pil]"
@'
from getpass import getpass
from urllib.parse import urlencode
import qrcode
url = input("NetBox HTTPS URL: ")
kind = input("API token (recommended) or password? [t/p]: ").strip().lower()
fields = {"url": url}
if kind == "t":
    fields["token"] = getpass("NetBox API token: ")
elif kind == "p":
    fields["user"] = input("NetBox user name: ")
    fields["password"] = getpass("NetBox password: ")
else:
    raise SystemExit("Choose t or p")
qrcode.make("nfc-login:v1?" + urlencode(fields)).save("sign-in.png")
'@ | Set-Content -Encoding utf8 .\make-sign-in-qr.py
py .\make-sign-in-qr.py
```

Never use an online QR generator. Treat both the PNG and a printed QR code as credentials, delete the image after use, and do not leave it in shared folders or backups. The app never generates a QR code or displays the scanned credential.

### 4.5 Camera label scanning — implemented

- The Find screen has a **Scan** button. `CAMERA` permission is requested only after the user taps it; if permission is denied, a message appears and manual search remains available.
- CameraX 1.4.2 (`camera-camera2`, `camera-lifecycle`, `camera-view`) and ML Kit Barcode Scanning 17.3.0 are **bundled** (the model ships in the APK, works offline, and is not downloaded from Play Services).
- `LabelCode.interpret` (`:core`, with tests) converts a scanned code into a search query: it strips the symbology prefix (`]C1`…) and control characters, and rejects links, empty codes, and codes over 64 characters. Frames are analyzed in memory only; nothing is saved or sent beyond the search.
- Online, NetBox search (`q`) covers asset tag, serial number, and name. Offline, the saved copy does not include serial numbers, so serial-number searches work only online.

### 4.6 Fonts and strings

- All visible strings are in `res/values/strings.xml` in English, matching the RFC. Screens contain no hard-coded UI text. Accessibility labels use the `a11y_` prefix; counts use `plurals`; format arguments are numbered for future localization.
- Remaining work: add Inter and JetBrains Mono font files under `res/font` and use them in `FieldFonts` in `Theme.kt`.
- On ARM hosts, `scripts/compile-check-arm.sh` generates a substitute `R` from `res/` (Android AAPT2 does not run there) for type-checking only; the real `R` is generated by the Android build.

### 4.7 Connectivity

**Try to reconnect.** Offline, the banner and the notes that block an action (ping, photos, the Offline sites catalog) have a retry button (48 dp, right-aligned). A tap runs one check now (`ConnectivityMonitor.checkNow`: `GET status/`, 5 s timeout, same client, pin and token); online again, the banner goes and screens reload; otherwise "Still can't reach NetBox" shows for 4 s. Repeat taps during a check are ignored, and nothing polls more than before. Use `OfflineNote(text, icon)` for any new offline message that blocks an action.

`ConnectivityMonitor` observes the default network with `ConnectivityManager.NetworkCallback`. In a NetBox session, it requests `GET /api/status/` when the network changes and every 60 seconds while the app is in the foreground. The **Online · NetBox** indicator reflects NetBox availability from that status. Tapping the indicator to simulate a connection loss is available only in debug builds.

JVM tests: `./gradlew :core:test :netbox:test`. On ARM hosts, `scripts/compile-check-arm.sh` also compiles the app's debug and release Kotlin sources and `androidTest` sources. Run `./gradlew :app:connectedDebugAndroidTest` on an emulator or device to verify Android storage and Keystore behavior.

### 4.8 On-demand ping (`netbox-ping` `ping-now`)

- Each IP on the device detail screen has a **Ping** button when online. Offline, it is disabled with an explanation. While a request runs, the button shows **Pinging…** and ignores repeated taps on that IP; each tap starts one attempt, with no automatic retry.
- The app calls `POST /api/plugins/netbox-ping/ping-results/ping-now/` with `{"ip_address": <IP ID>}` (the `netbox-ping` plugin's `ping-now`; the owner's PR #43 was not yet published at the time this documentation was written). The **NetBox server or jump host** performs the ping, never the phone, and the screen says so.
- RFC §9 messages include **Ping response in X ms**, **No ping response** (with a note that routes, filters, or ICMP policy can also block replies), and the check time. The app never says "device is down." Results are not added to the offline copy.
- **The POST writes to the server**: each ping updates the IP's *Ping Result*, appends to *Ping History*, feeds the plugin's up/down alerts, and may synchronize the IP's DNS name depending on `netbox-ping` configuration. Only the phone's offline copy omits the result.
- At most two pings can be in flight per session (`MAX_PINGS_IN_FLIGHT`) because each may hold a connection for up to 60 seconds; the screen asks the user to wait beyond that. Per-IP state remains on the device screen through a detail refresh (for example, when a download finishes). Leaving the screen or switching devices cancels the ping.
- If IPAM read permission is missing or the IP list fails, only the Ping section shows an error; location, map, and ports remain available.
- Network rules match the rest of the app: the validated HTTPS URL, certificate pin, hostname verification, and no redirects. Ping uses its own 60-second timeout (`NetBoxClient.PING_TIMEOUT_MILLIS`) because the plugin pings inside the request (count × timeout, plus jump-host SSH). The response has the same byte limit as other responses. The token is never logged.
- **Allowed writes**: `NetBoxClient.isAllowed` permits GET, this exact POST, the login token-provisioning POST (`users/tokens/provision/`, only from the login screen's client without a token), and DELETE of an app-created `users/tokens/<id>/` token. No query parameters are allowed. Any other write method or route is rejected in code before the request is sent.
- Responses: 200 → result; 403 → missing permission (read-only token); 404 with `ip_address` → the IP does not exist or is not visible; another 404 or 405 → plugin or `ping-now` route is missing and the buttons disappear with an explanation; 503 → jump host unavailable; timeout or network loss → offline.
- **Token permissions**: the technician uses one token, which may have write access. Recommended: a NetBox user with **view** on inventory (dcim, ipam, and netbox-map) and only **add** and **change** on *netbox_ping › Ping Result*, with **Write enabled** on the token. With a read-only token, Ping reports the missing permission while other features continue to work.
- Tests: `PingNowTest` (`./gradlew :netbox:test`) against `FakeNetBox45` over local HTTPS.

### 4.9 Device and rack photos (NetBox 4.5)

- On a device or rack detail screen, **Add photo** opens the camera or Android photo picker. The camera uses a temporary file in the app's private cache, removed when the result is received. The gallery uses access only to the selected photo. No storage permission is needed.
- The app applies the image orientation, scales the longer side to at most 2048 px, and creates a new JPEG at quality 85 without source EXIF metadata. The upload limit is 5 MiB. An upload continues across screen rotation. Network failures offer a manual retry and reload the list to check whether NetBox received the attachment.
- The exact route `POST /api/extras/image-attachments/` accepts `object_type` (`dcim.device` or `dcim.rack`), `object_id` (inventory ID), `name`, `description`, and multipart `image`. Listing uses GET on the same route filtered by type and ID. [v4.5.0 serializer](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/api/serializers_/attachments.py#L15-L35) · [v4.5.0 model](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/models/models.py#L662-L689) · [v4.5.0 filters](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/filtersets.py#L459-L469)
- The app creates thumbnails from the `image` field and opens each in full screen. JPEG, PNG, and WebP images are read into memory (up to 10 MiB each), with pixel limits, timeouts, the session token, and the same HTTPS, certificate pinning, and redirect rules as inventory. In NetBox, grant **view** and **add** permissions for *Image Attachment* as needed.
- Upload has a separate timeout (60 seconds for write and read, 120 seconds total) and belongs to the session scope: leaving the screen does not cancel the POST; signing out does. If the complete photo was sent but no response arrived (timeout, dropped connection, or 504), the app lists the object's attachments once. A new attachment with the same random reference at the end of its name confirms the upload and disables resending. If the query fails or finds no match, the app says "The photo may already have been sent." On retry, the app checks all object attachments for the same identifier and sends another POST only if the query succeeds and the reference is absent. If NetBox is still completing the first POST when the GET returns without the reference, a retry may still create a duplicate attachment.
- Thumbnails and full-screen photos use an in-memory cache (`LruCache`, 1/8 of app memory) containing only reduced bitmaps, never original bytes. Full screen shows a thumbnail while loading the larger version. NetBox 4.5 has no thumbnail field, so each original is downloaded once per size; `image_width`/`image_height` allow images above the pixel limit to be refused without downloading. The cache is cleared at sign out and when switching sessions.
- If Android terminates the app while the camera is open, the target and temporary file name are saved in instance state and the photo is resumed when the camera responds. Startup cleanup removes only captures older than one hour.
- The section reports when NetBox is offline and disables **Add photo**. An offline photo queue is future work.
- **Identification stamp.** Before upload, a preview shows the stamped photo: a translucent band along the bottom (at most about 20% of the image height, with resolution-scaled text and line wrapping), a **Stamp this photo** switch, and **Send** and **Cancel** buttons. In **Photos** (on the account screen), the **Stamp** switch (on by default) and one checkbox per field are saved on the device.
  - On by default: date and time with time zone (`28/11/2026 18:45 (UTC-3)`), device or rack name, site + facility, location, rack + U position (in rack view, name only).
  - Off by default: asset tag + serial number, tenant, technician (NetBox user; personal data), and GPS coordinates.
  - Time comes from EXIF `DateTimeOriginal`/`OffsetTimeOriginal`, read before removal and displayed in the device's time zone. Without an EXIF date (common in gallery photos), the line says `Sent at <now>`. GPS is included only when enabled and comes from the photo's own EXIF; location permission is not requested. The uploaded file has no EXIF.
  - Empty fields are omitted. Data comes from the already loaded detail, with no extra request. NetBox 4.5's nested `location` object does not include parent locations, so the stamp shows only that location's name ([serializer](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/dcim/api/serializers_/sites.py#L82-L98)).
  - The attachment gets a `name` (up to 50 characters including the upload reference suffix, such as ` #K3F9QX7P3R` matching ` #XXXXXXXXXX`; for example `SW-CORE-01 <localized date and time> #K3F9QX7P3R`) and a `description` (up to 200 characters, containing the stamp lines), per the [v4.5.0 model](https://github.com/netbox-community/netbox/blob/v4.5.0/netbox/extras/models/models.py#L662-L689). The date and number formatting follow the device locale. With the stamp disabled for a photo, the app uses the localized form of `Field photo` and no description. Enabled optional fields (technician, GPS) are also visible in NetBox to users who can view the attachment.

## 5. Acceptance criteria (RFC §11)

Status as of 2026-11-28. "JVM test" means covered by `./gradlew :core:test :netbox:test`. No device or emulator run has been completed yet; UI criteria still need that verification.

| Criterion | Status | Evidence / remaining work |
|---|---|---|
| Find a sample device by name and IP | Implemented | JVM tests (`SearchPagingTest`, `NetBoxFieldRepositoryTest`); verify on screen |
| Role and site filters restrict results | Implemented | JVM tests; verify on screen |
| Details show location and interface connections | Implemented | JVM test (`deviceDetailHasPortsLocationAndPlanTile`); verify on screen |
| Follow a documented connection to its endpoint | Implemented | JVM trace tests (interfaces and pass-through `paths/`); verify on screen |
| An uncabled port displays **Connection not documented** | Implemented | `strings.xml`; port has null `peerLabel` (JVM test); verify on screen |
| Add to **My work list**, mark, and remove | Implemented | JVM work-list tests; verify on screen |
| No writes to NetBox | Met | Client uses GET only (tests check method and headers) |
| Sample task works without browsing NetBox pages | Needs verification | Test on a device |
| Offline (airplane mode): search by name, IP, and asset tag; find site, rack, and U; open from rack list | Implemented | JVM offline tests (`offlineReadsComeFromTheStoreOneSiteAtATime`, `LocalStore` contract); verify on device with `RoomLocalStore` |
| Results show last-sync time; offline search only refers to downloaded sites | Implemented | `synced_at` and `find_no_results_offline` strings; verify on screen |
| Interrupted refresh keeps the last complete copy and timestamp; work list persists after offline restart | Implemented | JVM tests (mid-download timeout, cancellation, saved work list) and instrumented test ready; run on emulator |
| Open an AP from search → *View on map* opens the correct floor with zoom and highlight | Implemented | Verify on screen |
| A drop opens the patch panel and port | Implemented | Verify on screen |
| Full screen hides system bars and the exit button works | Needs verification | Verify on a device |
| Offline, a downloaded site's floor plan opens with its background image | Implemented | JVM download/storage test (`PlanBackgroundDownloadTest`); decoding and rendering need device verification |

## 6. Design decisions

- **Fixed dark theme**, designed for dim equipment rooms and reduced glare.
- **Amber** means "look here": selection, primary action, and undocumented data. **Green** means online or checked. **Violet** is reserved for APs on floor plans.
- Touch targets are at least 44–52 dp. Small floor-plan markers have expanded touch areas for gloved use.
- Missing NetBox data is always **dashed**; it is never shown as "free" or "unused".
