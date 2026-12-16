package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.CatalogSite
import br.com.fieldcompanion.data.model.DeviceDetail
import br.com.fieldcompanion.data.model.DownloadEstimate
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadedSite
import br.com.fieldcompanion.data.model.SiteRegion
import br.com.fieldcompanion.data.model.SiteImportError
import br.com.fieldcompanion.data.model.SiteImportResult
import br.com.fieldcompanion.data.model.SitePackageFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DeviceIp
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.FloorPlanTile
import br.com.fieldcompanion.data.model.Page
import br.com.fieldcompanion.data.model.PhotoAttachment
import br.com.fieldcompanion.data.model.PhotoAttachmentText
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.data.model.PhotoUploadRef
import br.com.fieldcompanion.data.model.PhotoUpload
import br.com.fieldcompanion.data.model.PingOutcome
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.Rack
import br.com.fieldcompanion.data.model.RackDetail
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteDownload
import br.com.fieldcompanion.data.model.TraceStep
import br.com.fieldcompanion.data.model.WorkItem
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Everything the UI needs. The UI build ships with [br.com.fieldcompanion.data.fake.FakeFieldRepository];
 * the production implementation combines:
 *  - the NetBox REST API for dcim objects and cable traces (reads only),
 *  - the netbox-ping plugin's `ping-now` action and device and rack photo attachments (FR-9),
 *  - the netbox-map plugin API (`/api/plugins/map/`) for floor plans and tiles,
 *  - an encrypted local store for offline site downloads and the work list.
 *
 * Rules every implementation must keep (from RFC-NetBox-Field-Companion):
 *  - The repository reads inventory. It can also record an on-demand [ping] or [uploadPhoto]
 *    for a device or rack.
 *  - The authentication flow separately creates and revokes its own sign-in token. The NetBox
 *    client enforces the allowed writes for both flows.
 *  - While offline, read methods return data from downloaded sites only.
 *  - A site refresh replaces the saved copy only after it completes; on failure the old copy and
 *    its [SiteDownload.syncedAtMillis] stay.
 *  - Suspending reads that fail throw a [FieldError] (Offline, Unauthorized, NotFound, Server).
 *    "Nothing found" is not an error: it is null or an empty list.
 */
interface FieldRepository {

    /** True while NetBox is reachable. */
    val isOnline: StateFlow<Boolean>

    /** Sites saved on the phone, keyed by site id. */
    val downloads: StateFlow<Map<Long, SiteDownload>>

    /** Site ids with a download or refresh in progress. */
    val downloadsInProgress: StateFlow<Set<Long>>

    /** Active jobs in the persistent scheduler, or null while its queue is being restored. */
    val scheduledDownloads: StateFlow<Map<Long, DownloadJobState>?> get() = noScheduledDownloads

    /** Adds these sites to [scheduledDownloads] when an older app version scheduled their job. */
    fun watchScheduledDownloads(siteIds: Collection<Long>) {}

    /**
     * One event per finished [startDownload], success or failure. Hot and not replayed: collect it
     * for the app's lifetime (the app shell shows it in the snackbar).
     */
    val downloadEvents: SharedFlow<DownloadEvent>

    /**
     * False once NetBox answered that the netbox-map plugin is not installed (its API returns 404).
     * [floorPlans] is then empty and the Maps screen explains why instead of failing. Starts true.
     */
    val mapPluginAvailable: StateFlow<Boolean>

    /**
     * False once NetBox answered that netbox-ping, or its `ping-now` route, is not installed. The
     * device screen then hides the Ping buttons and explains why. Starts true.
     */
    val pingAvailable: StateFlow<Boolean>

    /**
     * "Try to reconnect" on the offline notices: one check of NetBox per tap. Null where there is
     * nothing to reach (e.g. sample data in a debug build).
     */
    val connectionRetry: ConnectionRetry? get() = null

    /** Personal work list, stored on the phone only. Order is insertion order. */
    val workList: StateFlow<List<WorkItem>>

    /* ---------- reads ---------- */

    /** Sites the user can browse right now (all when online, downloaded ones when offline). */
    suspend fun availableSites(): List<Site>

    /** Device roles for the filter, sorted by name. NetBox: `GET /api/dcim/device-roles/`. */
    suspend fun deviceRoles(): List<DeviceRole>

    /**
     * Search by device name, primary IP or asset tag, one page at a time ([limit] items from
     * [offset]). Results are ordered by device name.
     *
     * A blank [query] with [DeviceFilters.isEmpty] returns an empty page: the whole inventory is
     * never loaded at once. The Find screen asks the user to type or pick a filter instead.
     *
     * NetBox: names and asset tags come from `GET /api/dcim/devices/?q=&limit=&offset=` (plus
     * `site_id` and `role_id`). An IP is a **second call**,
     * `GET /api/ipam/ip-addresses/?q=`, whose `assigned_object.device` ids are then fetched and
     * merged into the same list **without duplicates** (a device found by name and by IP appears
     * once). Offline, the same search runs on the downloaded sites in the local store.
     */
    suspend fun searchDevices(query: String, filters: DeviceFilters, limit: Int, offset: Int): Page<DeviceListItem>

    suspend fun deviceDetail(deviceId: Long): DeviceDetail?

    /**
     * Current names and locations for work-list entries: from NetBox online, from downloaded sites
     * offline. Devices it cannot find are simply left out (for example when their site download was
     * removed); the screen then falls back to [WorkItem.snapshot] (see [workListRows]).
     */
    suspend fun workListItems(deviceIds: List<Long>): List<DeviceListItem>

    /**
     * Cable path from one port. NetBox: `GET /api/dcim/{kind.apiPath}/{portId}/trace/`
     * (`interfaces`, `front-ports` or `rear-ports`). Offline, it follows the cables of a full site
     * copy (same steps and text); a port in no full copy throws [FieldError.Offline]. Empty when
     * nothing is documented.
     * The port is addressed by id and kind, not by name: names repeat across devices and port types.
     */
    suspend fun trace(portId: Long, kind: PortKind): List<TraceStep>

    suspend fun racks(siteId: Long): List<Rack>

    suspend fun rackDetail(rackId: Long): RackDetail?

    /**
     * netbox-map: `GET /api/plugins/map/floorplans/` (filtered to available sites). Empty, with
     * [mapPluginAvailable] false, when the plugin is not installed.
     */
    suspend fun floorPlans(): List<FloorPlan>

    /**
     * netbox-map: `GET /api/plugins/map/floorplan-tiles/?floorplan_id=`. Offline, from site
     * [siteId]'s saved copy: pass the [FloorPlan.siteId] of the plan on screen, so its size,
     * background and tiles always come from the same copy.
     */
    suspend fun tiles(siteId: Long, floorPlanId: Long): List<FloorPlanTile>

    /**
     * How many devices with role [roleSlug] in a site have no tile on any plan (shown as a
     * data-quality hint). NetBox: `GET /api/dcim/devices/?site_id=&role=<slug>`, minus the devices
     * assigned to a tile.
     */
    suspend fun unplacedCount(siteId: Long, roleSlug: String): Int

    /**
     * The device's IP addresses with their NetBox ids, for the Ping buttons (`ipam/ip-addresses/
     * ?device_id=`). Loaded apart from [deviceDetail] so a slow or refused IPAM never holds back the
     * location, map and ports. Online only (offline it throws [FieldError.Offline]); not in the
     * offline copy. [DeviceIp.isPrimary] is set by the device's primary IP id only, never by
     * address (the same address can exist in two VRFs).
     */
    suspend fun deviceIps(deviceId: Long): List<DeviceIp>

    /**
     * Pings one IP address now, from the NetBox server or its jump host (never from the phone), and
     * returns what the plugin reported: netbox-ping `POST /api/plugins/netbox-ping/ping-results/ping-now/`
     * with `{"ip_address": <id>}`. Online only (offline: [PingOutcome.Failed] with Offline); one
     * attempt per call, no retry. The result is shown, never saved in the offline copy. The token
     * needs write access and the netbox-ping add/change Ping Result permissions; without them the
     * outcome is [PingOutcome.NoPermission] and nothing else is affected.
     */
    suspend fun ping(ipAddressId: Long): PingOutcome

    /** Whether this repository can read and write photos on its NetBox instance. */
    val photosAvailable: Boolean get() = false

    /** Online only. Attachments are never included in the downloaded inventory. */
    suspend fun photos(target: PhotoTarget): List<PhotoAttachment> = emptyList()

    /** Reads the image from the same authenticated NetBox instance. */
    suspend fun photoImage(photo: PhotoAttachment): ByteArray = throw FieldError.NotFound

    /**
     * Uploads one prepared JPEG for an inventory object. An uncertain previous attempt requires
     * checking its reference before sending this JPEG again.
     */
    suspend fun uploadPhoto(
        target: PhotoTarget,
        jpeg: ByteArray,
        text: PhotoAttachmentText = PhotoAttachmentText(),
        reference: PhotoUploadRef = PhotoUploadRef.create(),
        confirmBeforeSending: Boolean = false,
    ): PhotoUpload = PhotoUpload.FAILED

    /** NetBox user already verified in this session, when available. */
    val photoTechnician: StateFlow<String?> get() = noPhotoTechnician

    /* ---------- offline downloads ---------- */

    /**
     * Starts downloading or refreshing a site (devices, racks, positions, floor plans, tiles, plan
     * backgrounds) and returns at once. The work runs in the repository's own application scope
     * (WorkManager in production), so it keeps going when the screen that started it goes away.
     * Progress shows in [downloadsInProgress]; the result arrives on [downloadEvents]. Calling it
     * again for a site already in progress does nothing. Before reading the site, it checks the
     * estimate against the free space ([DownloadEvent.NotEnoughSpace]). The copy is complete: devices,
     * racks, locations, interfaces, front and rear ports, cables with their terminations, every IP
     * of each device, floor plans, tiles and backgrounds, so ports and trace work offline.
     */
    fun startDownload(siteId: Long)

    /** Cancels any download for this site before removing its offline copy. */
    suspend fun removeDownload(siteId: Long)

    /* ---------- offline sites: catalog, estimate, progress, management (issue #4) ---------- */

    /**
     * Every NetBox site the user can read, one page at a time, ordered by name, with its region,
     * group and saved copy ([CatalogSite.download]). [query] matches the name (NetBox `q`), and
     * [regionId] keeps the sites of that region and its sub-regions. Online only: offline it throws
     * [FieldError.Offline] (the downloaded sites are in [downloadedSites]).
     * NetBox: `GET /api/dcim/sites/?q=&region_id=&ordering=name&limit=&offset=`.
     */
    suspend fun sitesCatalog(query: String, regionId: Long?, limit: Int, offset: Int): Page<CatalogSite> =
        throw FieldError.Offline

    /** Regions for the catalog filter, ordered by name. NetBox: `GET /api/dcim/regions/`. Online only. */
    suspend fun siteRegions(): List<SiteRegion> = emptyList()

    /**
     * Counts what a full download of [siteId] reads (one `?limit=1` request per list, using NetBox's
     * `count`) and estimates bytes and time, plus the phone's free space. Online only.
     */
    suspend fun downloadEstimate(siteId: Long): DownloadEstimate = throw FieldError.Offline

    /**
     * Stops a queued or running download of [siteId]. The previous copy (if any) stays as it was;
     * the outcome is [DownloadEvent.Cancelled] on [downloadEvents]. Does nothing when idle.
     */
    fun cancelDownload(siteId: Long) {}

    /**
     * Progress of each running download, by site id; a site leaves the map when its download ends
     * (the outcome is on [downloadEvents]). See [downloadProgress] for one site.
     */
    val downloadProgress: StateFlow<Map<Long, DownloadProgress>> get() = noProgress

    /** The saved sites with their sync time, size on the phone and object counts, ordered by name. */
    suspend fun downloadedSites(): List<DownloadedSite> = emptyList()

    /** Deletes every saved site copy and its plan images. The work list is not touched. */
    suspend fun removeAllDownloads() {
        downloads.value.keys.forEach { removeDownload(it) }
    }

    /** Refreshes every saved site, one after the other (never two at once, to spare NetBox). */
    fun refreshAll() {
        downloads.value.keys.sorted().forEach(::startDownload)
    }

    /* ---------- site packages (issue #16) ---------- */

    /**
     * Packages-only mode (issue #16, RFC §8.2): no NetBox account, no network, read-only; the only
     * sites are those imported from packages of one NetBox instance.
     */
    val packagesOnly: Boolean get() = false

    /**
     * Imports a site package exported from NetBox for this phone as the site's offline copy, without
     * reaching NetBox. The package must come from this repository's NetBox instance (the signed-in
     * one, or the one a packages-only session was opened for); the copy then belongs to that
     * session like a downloaded one (cleared at sign-out). Checks, in order: the format, that the
     * package lists this phone, the key (authenticated encryption), the instance, the expiry, then
     * the data with the same rules as a download. Writes go through the same staging and atomic
     * swap: any failure keeps the previous copy and its sync time.
     *
     * The copy's sync time is the export time. When the phone already has a newer copy of the site,
     * nothing is written ([SiteImportResult.OlderThanCopy]) unless [replaceNewerCopy].
     */
    suspend fun importSitePackage(
        file: SitePackageFile,
        replaceNewerCopy: Boolean = false,
    ): SiteImportResult = SiteImportResult.Refused(SiteImportError.NOT_SUPPORTED)

    /* ---------- work list (local only) ---------- */

    /** Adds [item] once (no duplicates), keeping a [WorkItem.snapshot] of its name and location. */
    fun addToWorkList(item: DeviceListItem)

    fun setChecked(deviceId: Long, checked: Boolean)

    /** Returns the removed item and its index so the UI can offer Undo. */
    fun removeFromWorkList(deviceId: Long): Pair<Int, WorkItem>?

    fun restoreWorkItem(index: Int, item: WorkItem)
}

private val noPhotoTechnician: StateFlow<String?> = MutableStateFlow(null)
private val noProgress: StateFlow<Map<Long, DownloadProgress>> = MutableStateFlow(emptyMap())

/** Progress of one site's running download, or null when none is running. */
/**
 * Packages-only mode (issue #16): deletes every imported copy whose package expired by [nowMillis].
 * Downloaded copies (no import origin) are never touched. Returns how many copies were deleted.
 */
suspend fun FieldRepository.removeExpiredPackages(nowMillis: Long): Int {
    val expired = downloadedSites().filter { site -> site.importOrigin?.let { nowMillis >= it.expiresAtMillis } == true }
    for (site in expired) removeDownload(site.siteId)
    return expired.size
}

/** When the next imported copy expires, or null when none is imported. */
suspend fun FieldRepository.nextPackageExpiry(): Long? =
    downloadedSites().mapNotNull { it.importOrigin?.expiresAtMillis }.minOrNull()

fun FieldRepository.downloadProgress(siteId: Long): Flow<DownloadProgress?> =
    downloadProgress.map { it[siteId] }.distinctUntilChanged()
