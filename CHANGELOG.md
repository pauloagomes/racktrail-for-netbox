# Changelog

## [Unreleased]

## [0.4.2] - 2026-12-18

### Added

- Privacy policy for the app ([PRIVACY.md](PRIVACY.md)).
- A **Privacy policy** link under the app version on the sign-in and account screen opens the policy.

## [0.4.1] - 2026-12-17

### Added

- **See devices** leads from a site copy to its devices: on each saved site in Offline sites and in the import's result (also from Settings and in packages-only mode), it opens Find filtered by that site. Offline, the saved sites on Find can be tapped to list their devices (a second tap clears the filter).

### Fixed

- Tapping the tab that is already open goes back to its first screen. It restored the tab's saved screens, so Offline sites (or a pushed device, rack or trace) stayed on screen and **Find** seemed to do nothing.
- Floor plans with a large background image (downloaded or from a site package) stay sharp when zoomed in. The whole image was decoded at most 2048 pixels on its longest side and enlarged, and the zoom stopped at 4x. Now the visible part is decoded from the full-size image once the map stops moving, and the zoom goes up to about two screen pixels per image pixel (at most 12x). The package still carries the original image, so its size doesn't change.
- CI: the NetBox plugin job pulls its Postgres and Redis images from the ECR Public mirror, because anonymous Docker Hub pulls failed with HTTP 429.

## [0.4.0] - 2026-12-16

### Added

- Site packages, part 1 (#16): the encrypted package format (Tink streaming AES-256-GCM, gzip NDJSON of NetBox API objects, the package key wrapped with RSA-OAEP for each registered phone it is for), phone ids, fingerprints and registration codes, the app's reader and `importSitePackage`, which checks that the package is for this phone, the encryption, NetBox instance, expiry and data before saving through the download's staging and atomic swap. The Python writer for the NetBox plugin and cross-language test vectors; a CI job runs the Python tests. The export plugin and the import screen follow.
- Site packages, part 2 (#16): the NetBox plugin `netbox_racktrail` (NetBox 4.5 to 4.7, optional netbox-map). **RackTrail phones** registers a phone from the code it shows once the administrator types the fingerprint on its screen (also `racktrail_phone add|list|revoke`); revoking a phone stops new packages for it and deletes their waiting files. **Export for RackTrail** on the site page and a `racktrail_export --phone` management command read the site through NetBox's own REST API views as the exporting user, in one transaction, and encrypt the package for the chosen phones; no key is shown or stored. Exporting needs add on *site package export*; every export is listed with its user, site, expiry and phones, and files are deleted when they expire. CI runs the plugin's tests on NetBox 4.5, 4.6 and 4.7, and a package the plugin exported imports in the app's tests.
- Site packages, part 3 (#16): **Settings › Register this phone** makes the phone's key in the Android Keystore (it needs a screen lock) and shows the registration code as a QR code and text, with its fingerprint, for an administrator to register in NetBox. **Import package** on the Offline sites screen picks the package file and imports it, asking before it replaces a newer copy. Without a NetBox account, **No network to NetBox?** on the sign-in screen offers **Register this phone** and **Import package**, which opens packages-only mode: read-only, tied to the NetBox instance of its first package, locked with the phone's screen lock or biometrics at start and after 5 minutes in the background, and each copy is deleted once its package expires, going by the latest time the phone has seen. An imported copy is labelled **Imported** with its export time, the exporting user and, in packages-only mode, its expiry (database version 4 adds three columns to `sites`). CI now runs the app's unit and screenshot tests and checks that the Room schemas match the entities.

### Changed

- Downloads and package imports share the mapping and saving of a site copy (`NetBoxFieldRepository`); no behaviour change for downloads.

## [0.3.2] - 2026-12-03

### Changed

- Rename the app to RackTrail for NetBox (short name: RackTrail); update the in-app brand notice and documentation.

## [0.3.1] - 2026-12-02

### Changed

- Compile against and target Android 16 (API 36) for Google Play.

### Fixed

- Release verification caches Gradle dependencies and retries once after a transient Maven Central HTTP error.
- The full-screen map window test checks the displayed dialog's layout parameters on Android 16.
- Emulator CI cold-boots a fresh device and waits for Android system services before starting instrumented tests.

## [0.3.0] - 2026-12-02

### Added

- Scan an in-app sign-in QR code for an HTTPS NetBox URL and credentials, with offline creation instructions and a certificate-trust flow that does not send a password before acceptance. (#8)
- Keep the Linux/macOS QR generator prompts out of the encoded payload by writing them to stderr.
- The release workflow verifies and attaches the signed APK, signed Android App Bundle (AAB), and their checksums to an existing GitHub Release, or creates a draft with the version notes and certificate fingerprint.

### Fixed

- Recommends expiring API tokens before password credentials in sign-in QR instructions.
- Fixes QR scanner hosting on initial sign-in and hides QR actions from the signed-in account screen until that flow is supported.
- Keeps QR scan and help actions available in password and token sign-in modes after failed attempts.

## [0.2.0]

### Fixed (offline trace and downloads)
- The background space check counts the encrypted file size (header, nonce and GCM tag), not the plain image. Test: `PlanBackgroundDownloadTest` at the exact limit. (#4)
- Tracing offline from a front port on a branched cable keeps that port: from the origin, every split takes the branch that leads back to the port asked for (else the trace starts at that port), and the other branches are still announced. Test: `OfflineTraceTest`. (#3)
- Saving a plan background keeps the 200 MiB reserve: free space is checked against the image size plus the reserve before each write, and below it the download stops and keeps the previous copy. The estimate counts each floor plan at the largest accepted background. Tests: `PlanBackgroundDownloadTest`. (#4)
- From a front or rear port, the offline trace follows every pass-through port (front↔rear in a panel, rear↔rear over a cable) to the interfaces at both ends, with a loop guard, and starts at the lower-id end, so rear-to-rear panels no longer cut the path in half. Tests: `OfflineTraceTest`. (#3)
- The trace screen asks the repository offline too, so a downloaded site shows its saved cable path (`OfflineTrace`) and only a site that is not downloaded says "Cable traces require access to NetBox". Tests: `OfflineTraceScreenshotTest` (screenshot `trace-offline`). (#2)

### Fixed
- Android emulator tests now check photo controls through the Activity’s Compose tree, accept normalized JPEGs without EXIF orientation, and expose the site image cleanup test to JUnit.
- The Room rollback test now injects a write failure after removing a site’s previous rows and verifies that SQLite restores the entire saved copy and its sync time.

### Added (offline retry)
- "Try to reconnect" on the offline banner and on the offline notes that block an action (ping, photos, the Offline sites catalog): one check of NetBox per tap (`GET status/` with the session's client, pin and token, 5 s at most), a progress indicator meanwhile (repeat taps ignored), and "Still can't reach NetBox" for 4 s on failure, announced by TalkBack. Reached, the online state turns true and screens reload as when the network comes back. No new polling. `ConnectionRetry` (core), `ConnectivityMonitor.checkNow`, `OfflineNote` / `RetryConnectionButton`. Tests: `ConnectionRetryTest`, `OfflineRetryScreenshotTest` (offline, checking, failed).
- Reachability checks are coordinated (`ReachabilityProbes`): each probe is numbered with the network it started on, and only the latest on the active network publishes, so a late result from the previous Wi-Fi, or one after the network was lost, is dropped. A tap during a running probe joins it. Taps within 2 s of the last check send nothing, and a new attempt cancels the previous failure timer. Tests: `ReachabilityProbesTest`, `ConnectionRetryTest`.

### Fixed
- Download notifications and their channel use the app language. Changing language also regenerates the photo preview from its clean image and keeps the sign-in draft in memory through activity recreation.
- Saving a verified connection clears the pasted token from the account draft. A photo with a failed stamp can be sent only after a successful retry or after turning off the stamp.
- APK resources are limited to English and Brazilian Portuguese, including library strings.

### Added (offline sites, data part — issue #4)
- Contract for the Offline sites screens: `sitesCatalog`/`siteRegions`, `downloadEstimate` (NetBox `count` via `?limit=1`, bytes, time, requests, free space), `cancelDownload`, `downloadProgress` (stage, done/total, percent), `downloadedSites` (sync time, size, counts), `removeAllDownloads`, `refreshAll`; `DownloadEvent.Cancelled` and `NotEnoughSpace`. Implemented by `FakeFieldRepository` and `NetBoxFieldRepository`. Tests: `OfflineSitesContractTest`.
- Full site copy: locations with their hierarchy, interfaces, front and rear ports with the NetBox 4.5 mappings, cables with both terminations and every IP of each device, written page by page into a staging area (`LocalStore.stageSite`) and swapped in with one transaction. Offline, the device detail shows ports and cables, and the trace follows the saved cables (same text as NetBox's trace). Tests: `FullSiteDownloadTest` (fields, pagination with a smaller server `MAX_PAGE_SIZE`, 429/503 with `Retry-After`, 403 at each stage, budget, cancellation, atomic swap, free space, catalog, offline trace equal to the online one), `LocalStoreContractTest` (staging, abort, inconsistent commit).
- Room schema 3 with `MIGRATION_2_3` (additive: new tables and three nullable or defaulted columns; saved copies and the work list stay). Schemas exported to `app/schemas`. Test: `FieldDatabaseMigrationTest` (Robolectric: a schema 2 database built from `2.json`, opened by Room with the migration, which checks every table against schema 3).

### Fixed (review of the offline-sites integration)
- Site downloads run as a long-running WorkManager job: a dataSync foreground service (manifest: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `SystemForegroundService` typed `dataSync`) with its own notification channel, progress (step and percent) and a Cancel action, so a full copy is not cut at WorkManager's ~10 minutes. Without the notification permission the download still runs. Test: `SiteDownloadWorkerTest` (11 virtual minutes; `work-testing` 2.10.5, test only).
- One free-space rule for the screen and the download (`DownloadSpace`): twice the estimate plus a 200 MiB reserve. Unknown free space no longer passes (`DownloadEvent.NotEnoughSpace.freeSpaceKnown`), and the reserve is checked between pages: below it, the download stops and keeps the previous copy.
- Memory: port mappings and IPs are written to staging page by page (search IPs are derived from the staged IPs at the commit), nested objects (link peers, endpoints, terminations, mappings) count against the download's item budget, and free text (names, labels, descriptions, DNS names) is cut at 1,024 characters.
- Update all uses one foreground worker and one notification for the whole batch. Individual requests stay queued while it runs. Cancel from the notification keeps completed updates and the current site's saved copy. Cancel from a site row skips only that site. The queue remembers finished sites if the worker restarts. Tests: `QueuedSiteDownloadWorkerTest`.
- Downloads from older test APKs are moved to the new queue with their original Wi-Fi restriction. A migrated request waiting for Wi-Fi leaves other requests eligible to run. Tagged and saved sites are migrated when the session opens. Older jobs with only a generic tag are found by their unique names as catalog sites become known, or migrated by the old worker when eligible.
- Signing out cancels queued downloads after any in-progress migration of an older request.
- A batch retries during a same-account certificate change and stops when its session generation is gone. If the process dies between the atomic copy swap and the queue checkpoint, the site may download again. The saved copy remains usable.
- Download notifications appear after the session and download lock are ready. They are private on the lock screen, and Cancel reaches the scheduled request even when the app session is unavailable. Tests: `SiteDownloadWorkerTest`, `QueuedSiteDownloadWorkerTest`.
- Trace: where a path splits (several far ends of a cable, a front port mapped to several rear ports), the first branch is shown and marked "Path branches; showing the first", online and offline. Test: `OfflineTraceTest`.
- `Retry-After` beyond a day (or past `Long`) gives up instead of overflowing into a negative wait. Tests in `FullSiteDownloadTest`.

### Changed (downloads)
- Download pages of 1,000 with `?fields=`, 150 ms apart; `FetchLimits.DOWNLOAD` raised to 400 MB, 1.2 million objects, 6,000 requests and one hour for a full site. HTTP 429/503 during a download is retried up to 4 times (`Retry-After` up to 60 s, else 1–8 s backoff); screen reads are not retried.

### Added (offline sites, screens — issue #4)
- Offline sites management from Account, Find and the Racks download card. It shows the searchable catalog, saved copy details, download estimates and cancellable progress, with confirmation before updating or deleting copies.
- An Account preference can require an unmetered connection for newly scheduled offline downloads.
- Offline sites reads queued, waiting and running downloads from WorkManager, so a job kept across an app restart still shows up (with "Waiting for Wi‑Fi" when it waits for an unmetered network) and can be cancelled. Deleting a site with an active job asks first and cancels it before deleting the copy. Jobs scheduled by older versions (no session tag) are found by unique name for the sites on screen. Tests: `WorkManagerDownloadSchedulerTest` (WorkManager test helper), `ScheduledDownloadTest`; screenshot `offline-sites-waiting-wifi`.
- Before the first download on Android 13+, the screen offers the notification permission once, with a short reason. Downloads continue when it is denied.
- The download estimate uses the same free-space rule as the download (`DownloadSpace`): Download stays disabled when the copy does not fit, with how much space to free, or when the free space can't be read.

### Changed
- Open-source readiness: Apache-2.0 license, English docs, contribution and security guides
- Photo stamp labels and the default attachment name now use English resource strings, ready for a future pt-BR translation.
- Pin Bouncy Castle to 1.87 in test dependencies (CVE fixes).
- Add complete pt-BR translation (#7).
- Add an in-account language selector synchronized with Android app-language settings.
- Complete the Brazilian Portuguese translation of offline site management, including download notifications and space messages.

### Fixed

- Photo screenshot tests no longer wait on a timer: photos decode on the composition's thread in tests (`LocalPhotoDecodeContext`), so the Compose test clock covers the decode.
- Photo preview, full-screen viewing and barcode scanning run in the Activity window so their controls use the same system insets as the rest of the app. The upload preview reserves space for Cancel and Send, with 48 dp touch targets, and scrolls the stamp settings and notices when space is limited.

### Added (app versioning)

- One app version in `version.properties`, a derived Android version code and a debug name with the Git commit when available.
- The account screen shows the version name and code. Release builds accept private signing configuration, and debug builds accept a shared debug keystore for compatible test updates. A missing shared debug keystore warns and falls back to the SDK default.

### Added (photos)
- Device and rack details support online NetBox Image Attachments from the camera or Android photo picker, with thumbnails and full-screen viewing. Photos are resized and re-encoded without source EXIF metadata. Uploads survive rotation and a connection failure offers a manual retry.
- Photo identification stamp: before upload, a preview shows the photo with a semi-transparent bottom band (at most ~20% of the height, text sized to the resolution and wrapped) and lets the user turn the stamp off for that photo, then Send or Cancel. Settings > Photos > Stamp has a main switch (on by default) and one box per field; on by default: date and time with offset, device or rack name, site + facility, location, rack + U position; off by default: asset tag + serial, tenant, technician (NetBox user), GPS. The time comes from EXIF DateTimeOriginal/OffsetTimeOriginal read before EXIF removal, otherwise "Sent at <now>". GPS comes only from the photo's own EXIF; the uploaded file still has no EXIF. Empty fields are omitted. The attachment `name` (≤ 50 chars, e.g. `SW-CORE-01 2026-11-28 18:45`, followed by a reference suffix such as ` #K3F9QX7P3R`) and `description` (≤ 200 chars, the stamped lines) are filled from the same data, without any extra NetBox request. Tests: `PhotoStampTest`, `ImageAttachmentsTest.submitsSearchNameAndDescriptionInTheSameMultipart`, `PhotoImageTest.stampDrawsABottomBandAndStillRemovesExif` (androidTest, compiled only).

### Changed (app icon)

- Ícone do app: rack com slot em destaque.

### Fixed (sign-in colors)

- Corrige mensagens invisíveis na tela de login.

### Fixed (change review of photo attachments)
- Thumbnails no longer download the original on every scroll or viewer opening: reduced bitmaps are cached (LruCache, 1/8 of the heap) and shared with the full-screen viewer; `image_width`/`image_height` skip oversize images without downloading. The cache is cleared on sign-out and account replacement.
- A camera capture survives process death with only the inventory fields selected in the stamp settings. The preview warns when inventory details are unavailable; start-up cleanup keeps capture files younger than one hour. Sign-out and account replacement erase any temporary captures and discard pending capture state. Test: `PhotoCaptureRestoreTest` (androidTest).
- Restored sessions retrieve the authenticated technician from NetBox when online and keep the name in memory. An open preview updates its stamp when the technician name arrives and reports when it is still unavailable.
- Uploads have their own timeouts (60 s write/read, 120 s call), are not cancelled when the screen is left, and after a sent body without answer the attachment list is checked. A new attachment with the same random reference at the end of its name confirms the upload without offering a resend; an inconclusive check warns that the photo may already be in NetBox. A manual retry looks up the reference again and only posts if the lookup confirms it is absent. The app distinguishes a failed lookup before retry from an unconfirmed POST and refreshes the list after any unconfirmed POST. Tests: `ImageAttachmentsTest`.
- The final JPEG is checked byte by byte for APP1/Exif and GPS segments. Test: `PhotoImageTest` (androidTest).

### Fixed (security review: token revocation and sign-in attempts)
- Sign-out no longer drops an app-created token when the encrypted revocation list can't be written: it revokes the token right away, and if NetBox doesn't confirm, the credentials and the cleanup marker stay (session locked, "Sign-out is not finished") until Clear local data or the next start records or revokes it. Tests: `TokenRevocationsTest`.
- Sign-in: if recording a just-created token fails and the DELETE fails too, the app tries to record it once more and reports the unconfirmed revocation (retried at start-up, or delete `Field Companion - <device>` in NetBox) instead of a generic error; no token or secret is shown and the POST is never resent. A lost provisioning response remains a documented limit (README, RFC). Tests: `PasswordSignInTest`.
- A 404 on DELETE counts as revoked only when it is NetBox's own JSON answer (`{"detail": …}`) for the exact token path; an HTML or proxy 404, a cut body or a 5xx keeps the entry for the next start. Tests: `PasswordSignInTest.netBoxsOwn404OnDeleteCountsAsRevoked`, `aProxyOrUnreadable404OnDeleteKeepsTheTokenForTheNextStart`.
- The password sign-in now runs in the session (`SignInAttempts`), not in the screen: recreating the screen while the POST runs doesn't send a second provisioning request, and the wait after a 401/403 can't be skipped. Test: `SignInAttemptsTest`.

### Fixed
- Rotating the phone keeps the current ping and its result. Leaving the device screen or switching devices still cancels the ping.
- Ping normalizes IPv6 literals so alternate spellings of the same address also receive routing table labels.
- Ping labels repeated addresses with their NetBox VRF, including the global routing table. Equal VRF names are distinguished by VRF ID. Entries in the same routing table also show their IP record ID. Each button still targets its own IP record.
- Ping marks an IP as primary only if its NetBox id matches the device primary IP. Addresses shared by interfaces in different VRFs no longer share the primary label.

### Changed (merge of feat/field-finish into feat/ping-now)
- The write allowlist (`NetBoxClient.isAllowed`) now covers the owner's user-name/password sign-in: the sign-in client without a token may only `POST users/tokens/provision/`; a signed-in client may GET, `POST` netbox-ping `ping-now`, and `DELETE users/tokens/<id>/` only for the token id the app itself created, including pending revocations. Paths are compared whole, without query; anything else is refused before it leaves. RFC FR-9 and README updated: the app writes only the ping and its own sign-in token.
- `NetBoxClient` keeps one request function (`call`) with the method, body, ping transport and error passthrough from both branches.

### Fixed (Change Reviewer, eb6e6a8)
- The device detail no longer waits for the IP list: `FieldRepository.deviceIps(deviceId)` is a separate read with its own budget, and the Ping section shows Loading, the list or "unavailable" on its own. A slow or refused IPAM never holds back location, map and ports, and a reload of the detail neither reloads the IPs nor restarts running pings.

### Fixed (reviews of the on-demand ping, 68fd82b)
- The device's IPs are read apart from the detail, with their own budget: without IPAM read access, or when that list fails, only the Ping section says so; location, map and ports still load.
- A `ping-now` 404 is classified only after its whole body is read: a cut body, a timeout or an oversized answer is a failure (the button stays), not a missing route.
- Pings live in a `PingTracker` at the device screen, per device and IP: a reload of the detail (e.g. a download finishing) no longer cancels a running ping or loses its result, so no second tap duplicates the record on the server. Leaving the screen or switching device cancels it.
- At most 2 pings run at once per session (`PingOutcome.Busy` beyond that), so slow pings can't fill the HTTP client used by the reads.
- IP ids that NetBox can't have (≤ 0) are dropped from the list, and `pingNow` returns a failure for them instead of throwing on the UI coroutine.
- README: the POST records the result and history on the server and may sync the DNS name, even though the phone doesn't keep it offline.

### Added (on-demand ping)
- Ping button per IP on the device screen, online only, through netbox-ping `ping-now` (`POST /api/plugins/netbox-ping/ping-results/ping-now/`). The ping runs on the NetBox server or its jump host and the screen says so; results read "Ping response in X ms" or "No ping response" with the check time (RFC §9), one attempt per tap, never saved offline.
- `FieldRepository.ping` / `pingAvailable`, `PingOutcome` (answered, no answer, no permission, IP not found, plugin or route missing, jump host unavailable, failed) and `DeviceDetail.ips` (with NetBox ids).
- `NetBoxClient.pingNow` with its own 60 s timeout on the same pinned, host-checked, no-redirect transport.

### Fixed (password sign-in and sign-out)
- Token-mode connection checks ignore repeat taps while a check or session save is active.
- Sign-out records local cleanup before contacting NetBox. An interrupted cleanup is completed at startup before the session or cache can be reopened.
- Password entry clears when submitting or switching sign-in modes. Trusting a new certificate requires re-entering the password. NetBox authentication refusals trigger a growing delay before another attempt.
- A token created with a password is encrypted as pending revocation before verification and adopted after credentials are saved. Failed or cancelled sign-ins try to revoke the token with a 10-second timeout. Pending revocations are retried at startup.

### Fixed (security review of the trusted-certificate commits)
- With a pin saved for the URL, every handshake requires that exact leaf certificate (SHA-256) within its validity dates; any other certificate is refused even when the system trusts it, so a valid substitute can't receive the token without the "Untrusted certificate" warning (Offline on screens, the warning again on Test). Without a pin, the system chain applies as before.
- The host name or IP is always verified, also with a pin. "Trust and continue" appears only when the certificate matches the URL's host; for another name the warning says it can't be accepted.

### Fixed (layout, seen on a phone)
- Full-screen map: the dialog window now covers exactly the screen (`useWholeScreen`: MATCH_PARENT and `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`). With the bars hidden, the default cutout mode moved the window below the camera cutout (black band on top) but kept the screen's full height, so the selected item's card and buttons ended below the screen.
- Find with the keyboard open: the keyboard was counted twice (the bottom bar's `safeDrawing` inset already includes the IME, and the screen area added `imePadding`), leaving the search in a strip above an empty block. It is now counted once, by the bottom bar.

### Added
- Sign in with a NetBox user name and password (the default; an API token stays as **Use an API token instead** for accounts without a password). `NetBoxClient.signIn` calls `POST /api/users/tokens/provision/` for a token (`write_enabled`, 90 days, described `Field Companion - <device model>`), verifies it and keeps only the token and its id (`NetBoxCredentials.ownedTokenId`, fifth line of the encrypted file; older files still read). The password is sent once and never stored, and an untrusted certificate stops the request before it is sent. What the app can do is what the user may do in NetBox. **Sign out** (and replacing the account) deletes a token the app created (`DELETE /api/users/tokens/<id>/`, 10 s, best effort); a pasted token is never deleted. A token that fails verification is queued for revocation. Tests: `PasswordSignInTest`, and the new file format in `AndroidCredentialStoreTest`.
- Untrusted certificates (self-signed, internal CA, another host name) can be accepted on purpose: Test connection and Save show an **Untrusted certificate** warning with issuer, validity and SHA-256 fingerprint, and **Trust and continue** pins that exact certificate for that URL only (stored encrypted with the credentials). Any other certificate is still refused (Offline on screens, the warning again on Test); expired certificates cannot be accepted; changing the URL drops the exception. Settings shows when a pinned certificate is in use. Tests: `CertificateTrustTest` (JVM) and `AndroidCredentialStoreTest` (old and new file formats).
- Debug builds also trust user-installed CAs (`app/src/debug`, `debug-overrides`), to test against a local NetBox behind its own CA.

### Changed (dependencies)
- OkHttp and mockwebserver 4.12.0 → 4.12.1: blocks eight compromised eMudhra intermediate certificates. Version change only (Okio 3.6.0, no API or behaviour change). OkHttp 5.5.1 has the same fix, but its Android artifact needs compileSdk 37; that upgrade (with AGP) is a separate task.

### Fixed (Change Reviewer, def6281)
- A download reads the store's image references strictly before it starts: if the store is unavailable (e.g. a pending image revocation), the download fails before fetching or writing any image. Only removing orphans stays best-effort.

### Fixed (Change Reviewer, 8b3aee9)
- Corruption is told from SQLite codes by the whole number's primary code (`code and 0xff` is 11 CORRUPT or 26 NOTADB), or by the exception type: `database is locked (code 261 SQLITE_BUSY_RECOVERY)` no longer matched "code 26" and reset valid data.
- After a successful commit, the cache and `downloads` are updated under NonCancellable, so a cancellation at that moment can't leave the old sync time.
- While a discarded copy's image revocation is pending, the store isn't released (`openAfterRevocation`: `LocalStoreUnavailable` with `ImageCleanupPending`, message in Portuguese); each read retries it, so no download saves images that the retry would delete.

### Fixed (pre-PR reviews of e354d5e)
- A floor plan saved in two site copies is listed once, from the most recent copy (same rule as `siteOf`), and its tiles are read by `(siteId, planId)`: `FieldRepository.tiles(siteId, floorPlanId)`. Size, background and tiles of the plan on screen always come from one copy.
- The local database is reset only when corruption is confirmed (NOTADB/CORRUPT, or `quick_check` not ok). A passing failure (e.g. storage full while opening) keeps every file, throws `LocalStoreUnavailable` and shows a message; the next read retries.
- Resetting the offline copy, or a destructive migration, revokes the plan image key and deletes the images, behind a persistent marker that the next start finishes (`PlanImageRevocation`), as sign-out does.
- A screen load goes back to Loading when its keys change, and "Load more" only pages the current search (`PagedList.search`): a late page of an earlier search can't land on the new one.
- A cancellation or failure after the commit brings the offline cache and `downloads` in line with the published copy before it propagates.

### Fixed (Change Reviewer, main..77c97c4)
- A database file the valid key can't read (truncated, overwritten) no longer crashes every start: `RoomLocalStore` opens and checks it (`PRAGMA quick_check`) inside the recovery and resets it with the one-time notice; repositories start with an empty state instead of an uncaught exception.
- A device that moved to another site no longer rolls back that site's download: Room keys are `(site_id, id)` (schema version 2, recreated, app not released), each site's copy is self-contained, and reads, `siteOf` and the search use the most recently synced copy without duplicates.
- A cancellation or failure after the commit never deletes referenced images (same fix as the security item: explicit commit boundary).
- Find reloads device roles, and Maps reloads tiles and the unplaced count, when the connection or the downloads change.
- `SiteDownloadWorker` ends FAILED when the download failed (`runDownload` returns the outcome; no automatic retry, 401 included).
- "Load more" advances by the rows each page returned (`PagedList`), so a repeated page can't make it ask for the same offset forever; it starts over when the search changes.

### Fixed (security review of stage 6)
- Plan images are AES-256-GCM files under a non-exportable Android Keystore key (`PlanImageKey`), with a fresh nonce per file and the site id and file name as AAD; they are decrypted into memory to draw and the key is deleted on sign-out.
- Header size check (at most 8192 px per side and 40 MP) before saving and again before decoding, saved copies included.
- Downloads tell a failure before the commit (new images deleted) from one after it or unknown (only unreferenced files deleted). Image files are reconciled with the database at start-up and before each download, under the download lock; downloads now run one at a time.
- Image reads stop at the smaller of the image limit and the budget left, and every byte read is debited, also for refused images. The operation deadline caps each call's timeout, so it holds while a body is still arriving.
- A scanned code is kept out of the saved instance state; only typed text is restored.

### Added (field finish)
- Asset-tag scanning on the Find screen: CameraX 1.4.2 and ML Kit Barcode Scanning 17.3.0 (bundled model, offline). The camera permission is asked on tap; a refusal shows a message and manual search keeps working. `LabelCode` (`:core`) turns the code into the search and refuses links, empty and over-long codes. Frames are never saved.
- Real floor-plan backgrounds: downloaded with the site, with the token, only over HTTPS from the same NetBox host, PNG/JPEG/WebP up to 10 MB with a matching file signature; saved in the store's images folder (excluded from backups, deleted with the site and on sign-out); decoded with subsampling and drawn scaled to the grid. A refused image leaves the grid.
- `PlanImageType`, `PlanImageFiles` and `DirectoryPlanImages` in `:core`.
- Plan images count against the download's operation budget (requests, bytes, time): several large images can't add up without limit. Going over fails the download and keeps the previous copy and its images.
- README §5: status of each RFC acceptance criterion.

### Changed (field finish)
- Every visible text, message and accessibility label (`a11y_*`) is in `strings.xml`; no text is hard-coded in the screens.
- `NetBoxClient` settings errors are `InvalidSettings` with a typed reason.
- `FakeFieldRepository` uses `StoredWorkList`; the duplicated work-list logic is gone.
- `scripts/compile-check-arm.sh` writes a stand-in `R` class from `res/` for the ARM type check.

### Fixed (security review of stage 5)
- One budget per operation (a screen read or a whole site download) for response bytes, objects, requests and time, carried across every page and batch (IPs, tiles). Pages are checked before mapping, the last one included; going over fails with `FieldError.Server` and keeps the previous copy.
- Geometry limits (`Geometry` in `:core`: racks up to 100 U, grids up to 1000 cells, tiles up to 200 px) on NetBox answers, in `SiteSnapshot.validate` and on screen: plan sizes use checked multiplication and the rack elevation is built in linear time, skipping impossible devices from an older saved copy.
- Cable traces: at most 128 segments and 16 KiB of text; pass-through port names are joined once instead of re-concatenated per hop.

### Added (NetBox inventory)
- `NetBoxFieldRepository` (`:netbox`): the signed-in session reads NetBox 4.5 and netbox-map 0.12 directly. Paged search (`limit`, `offset`, `count`; `q`, `role_id`, `site_id`) with IP matches from a second `ipam/ip-addresses` call merged by device id without duplicates; device detail with interfaces, front and rear ports; racks and elevation from device positions; device roles; floor plans and tiles.
- Cable traces: interfaces use `trace/`; front and rear ports use `paths/`, because NetBox 4.5 has no `trace/` for pass-through ports.
- Site download reads every page (devices, device types, racks, IPs, plans, tiles), validates the copy and only then replaces the saved one; a failure or timeout midway keeps the previous copy and its sync time.
- Offline reads come from the store on demand. `LocalStore` gained light reads (`sites`, `deviceRoles`, `floorPlans`, `siteOf`), covered by `LocalStoreContractTest` and implemented in `InMemoryLocalStore` and `RoomLocalStore`.
- `FieldRepository.mapPluginAvailable`: when netbox-map is missing (404), Maps explains it instead of failing.
- `StoredWorkList` (`:core`): the persisted work list shared by repositories.
- Tests against a fictitious NetBox 4.5 over local HTTPS (`FakeNetBox45`): multi-page download, duplicate IP, 401/403, 404, 5xx, timeout mid-download, cancellation, missing plugin, offline reads without network.

### Changed (NetBox inventory)
- The NetBox client allows larger list pages (8 MB cap) and uses connect/read/call timeouts of 10/20/60 s.
- The "inventory sync is not available" notice is gone from signed-in sessions.

### Fixed (defensive sign-in review)
- Bind saved tokens to the canonical NetBox URL and require a new token when the destination changes.
- Verify token authentication through NetBox 4.5's authentication-check endpoint before testing or saving a connection.
- Lock orphaned inventory until confirmed cleanup. Resume interrupted sign-out and account cleanup before reopening any session.
- Bind WorkManager jobs to a non-secret session identifier and reject legacy jobs and jobs from ended sessions.

### Added (sign-in and connectivity)
- HTTPS-only NetBox status client with v1 and v2 token authentication, certificate validation and typed errors.
- Sign in and Settings with connection testing, masked tokens, capture protection and Keystore-encrypted credentials. Confirmed sign-out cancels downloads and removes local data.
- Real NetBox reachability from network changes and foreground polling. Sample inventory and offline simulation are limited to debug.
- Recovery from a lost or corrupt database key, with a one-time notice after recreating the empty offline store.

### Added (offline storage)
- `LocalStore` contract in `:core` (`data/local`): work list with snapshots, one `SiteSnapshot` per downloaded site (devices, search IPs, asset tags, racks, positions, floor plans, tiles, local background image paths, sync time), atomic `replaceSite`, `removeSite`, offline `searchDevices` and `clearAll` for sign-out. `InMemoryLocalStore` and `SnapshotIndex` (shared read and search rules).
- `FakeFieldRepository` keeps the work list and the downloaded sites in a `LocalStore` (constructor argument; in-memory by default). Offline, every read and the search answer from the stored `SiteSnapshot`s, no longer from the sample data. Downloads fetch in steps and write the store only with a complete copy. `SiteDownloadRunner` and `DownloadScheduler` let a background job run the download.
- `RoomLocalStore` (`:app`, package `store`): Room 2.6.1 on SQLCipher 4.13.0 through the androidx.sqlite factory, KSP for Room. Site replacement and work-list saves run in one transaction each. The 32-byte passphrase is random, encrypted with an Android Keystore AES-GCM key and kept in `noBackupFilesDir`. `clearAll()` deletes the database, the passphrase, the Keystore key and the plan images. Instrumented tests in `app/src/androidTest` (shared contract plus encryption, restart, rollback and sign-out).
- Site downloads run through WorkManager 2.10.5: `SiteDownloadWorker` (one unique job per site, `KEEP`) calls the repository's `runDownload`. `startDownload` and `downloadEvents` are unchanged. `FieldCompanionApp` owns the repository, built with `RoomLocalStore` and the WorkManager scheduler; the sample data stays as the "online" source.
- Manifest: `dataExtractionRules` (Android 12+) and `fullBackupContent` (Android 11 and below) exclude the database, files, preferences and external files from cloud backup and device transfer; `allowBackup` stays `false`.
- README §4.2 documents the store, the encryption and the download flow.
- `LocalStoreContractTest` in `:core` test fixtures: the behaviour every store must pass (`InMemoryLocalStore` in `:core:test`, `RoomLocalStore` in `app/src/androidTest`).

### Changed
- Cable trace is addressed by port: `Interface` now has `id` and `kind` (`PortKind`: interface, front port, rear port), and `trace(deviceId, interfaceName)` became `trace(portId, kind)`. Navigation route is `trace/{kind}/{id}`; the device's port list is keyed by kind + id.
- Search is paged: `searchDevices(query, filters, limit, offset)` returns `Page<DeviceListItem>(items, total, hasMore)`, with `DeviceFilters`. A blank search with no filter returns an empty page; the Find screen shows a prompt instead of loading every device, and a **Load more** button for further pages. The KDoc documents that, in NetBox, the IP match is a second call (`ipam/ip-addresses`) merged without duplicates.
- Device role instead of a free-text type: new `DeviceRole(id, slug, name)`, `deviceTypes()` became `deviceRoles()`, `Device.type` became `Device.role`, and the search filter passes `roleId` (NetBox `role_id`). `unplacedCount` takes the role slug. The role badge code (`typeCode()`) is keyed by slug.

### Added
- Typed errors: `sealed class FieldError { Offline, Unauthorized, NotFound, Server }` in `:core`, with `FieldError.from()` and `fieldResult {}`. Repository reads throw these; screens show a distinct text for each, and `DownloadEvent.Failed` carries one.

### Fixed
- Device location shows "Face not documented" instead of assuming "front" when NetBox has no rack face.
- `MapsScreen` no longer divides by zero for a floor plan with width, height or tile size 0; it shows a message instead (`FloorPlan.hasSize`, `fitScale`).
- `rememberLoad` no longer swallows `CancellationException` (it was turned into an error state when keys changed or the screen closed); cancellation is rethrown.
- Work list (FR-13): an entry no longer disappears when the repository can't find its device (e.g. offline after the site download was removed). `WorkItem` now keeps a `snapshot` (name, site, rack, position/U) taken when it is added; `addToWorkList` takes the `DeviceListItem`. The list falls back to the copy and shows "Location unavailable offline" with the last known rack and unit. `workListItems` may now leave out devices it cannot resolve.
- Offline download was cancelled when leaving the Racks screen (it ran in the card's `rememberCoroutineScope`). `downloadSite` (suspend) became `startDownload(siteId)`, which returns at once and runs in the repository's own application scope (WorkManager in production). Results arrive on `downloadEvents: SharedFlow<DownloadEvent>` (`Completed`/`Failed`), shown by `FieldApp` in the snackbar on any screen. A failed refresh still keeps the previous copy and its sync time.
- `MapsScreen`: compile error with Kotlin 2.1 (`density` read inside `withTransform`).

### Added
- Gradle wrapper 8.11.1 (`./gradlew`).
- `:core` module (pure Kotlin): `FieldRepository` contract, models and the sample repository, with unit tests for the RFC §11 scenarios. Runs on any JVM.
- CI workflow `.github/workflows/android.yml` (unit tests, debug build, lint).

## 0.1.0-ui
- UI handoff with sample data (Find, Device, Cable trace, Racks, Maps, My work list).
