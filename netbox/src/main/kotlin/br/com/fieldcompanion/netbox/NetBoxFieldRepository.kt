package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.local.PlanImageType
import br.com.fieldcompanion.data.model.SiteImportError
import br.com.fieldcompanion.data.model.SiteImportOrigin
import br.com.fieldcompanion.data.model.SiteImportResult
import br.com.fieldcompanion.data.model.PhoneKey
import br.com.fieldcompanion.data.model.SitePackageFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import br.com.fieldcompanion.data.DownloadJobState
import br.com.fieldcompanion.data.fieldResult
import br.com.fieldcompanion.data.DownloadScheduler
import br.com.fieldcompanion.data.local.CableTermination
import br.com.fieldcompanion.data.local.InconsistentSiteCopy
import br.com.fieldcompanion.data.local.OfflineTrace
import br.com.fieldcompanion.data.local.TraceText
import br.com.fieldcompanion.data.local.PortMapping
import br.com.fieldcompanion.data.local.SiteIpAddress
import br.com.fieldcompanion.data.local.SiteLocation
import br.com.fieldcompanion.data.local.StoredCable
import br.com.fieldcompanion.data.local.StoredPort
import kotlinx.coroutines.delay
import br.com.fieldcompanion.data.DownloadEstimates
import br.com.fieldcompanion.data.model.DownloadSpace
import br.com.fieldcompanion.data.model.CatalogSite
import br.com.fieldcompanion.data.model.DownloadEstimate
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadStage
import br.com.fieldcompanion.data.model.DownloadedSite
import br.com.fieldcompanion.data.model.SiteCounts
import br.com.fieldcompanion.data.model.SiteRegion
import kotlinx.coroutines.Job
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.SiteDownloadRunner
import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.local.PlanImageFiles
import br.com.fieldcompanion.data.local.PlanImageLimits
import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.local.SiteStaging
import br.com.fieldcompanion.data.local.SnapshotIndex
import br.com.fieldcompanion.data.local.StoredObject
import br.com.fieldcompanion.data.local.StoredWorkList
import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceDetail
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DeviceIp
import br.com.fieldcompanion.data.model.PhotoAttachment
import br.com.fieldcompanion.data.model.PhotoAttachmentText
import br.com.fieldcompanion.data.model.PhotoInventory
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.data.model.PhotoUploadRef
import br.com.fieldcompanion.data.model.PhotoUpload
import br.com.fieldcompanion.data.model.PingOutcome
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.FloorPlanTile
import br.com.fieldcompanion.data.model.Geometry
import br.com.fieldcompanion.data.model.Interface
import br.com.fieldcompanion.data.model.Page
import br.com.fieldcompanion.data.model.PlanBackground
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.Rack
import br.com.fieldcompanion.data.model.RackDetail
import br.com.fieldcompanion.data.model.RackFace
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteDownload
import br.com.fieldcompanion.data.model.TileStatus
import br.com.fieldcompanion.data.model.TileTarget
import br.com.fieldcompanion.data.model.TileType
import br.com.fieldcompanion.data.model.TraceStep
import br.com.fieldcompanion.data.model.WorkItem
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * [FieldRepository] on the NetBox 4.5 REST API and the netbox-map 0.12 plugin, read-only (FR-9).
 * Endpoints follow README §4.1. Online, every read goes to NetBox through [client] (HTTPS, no
 * redirects, token never logged). Offline ([connection] false), reads come from [store] only, one
 * site copy at a time: nothing loads every downloaded snapshot into memory.
 *
 * Failures are [FieldError]s: 401/403 → Unauthorized, 404 → NotFound, I/O or timeout → Offline,
 * any other status or an unreadable answer → Server(code). Cancellation is never turned into an
 * error.
 */
class NetBoxFieldRepository(
    private val client: NetBoxClient,
    private val store: LocalStore,
    /** Where downloads and store writes run; the session scope in the app, the test scope in tests. */
    private val appScope: CoroutineScope,
    /** WorkManager in the app (jobs carry only the site id and the session generation). Null: [appScope]. */
    private val scheduler: DownloadScheduler? = null,
    /** NetBox reachability (ConnectivityMonitor in the app). */
    private val connection: StateFlow<Boolean>,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Objects per page (NetBox `limit`). Kept well below NetBox's MAX_PAGE_SIZE (1000). */
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
    /** Budget of one screen read (bytes, objects, requests, time), whatever the number of pages. */
    private val readLimits: FetchLimits = FetchLimits.READ,
    /** Budget of one whole site download. */
    private val downloadLimits: FetchLimits = FetchLimits.DOWNLOAD,
    /** Objects per page while downloading a site: NetBox's default MAX_PAGE_SIZE. */
    private val downloadPageSize: Int = MAX_PAGE_SIZE,
    /** Pause between the pages of one list while downloading, to spare the NetBox database. */
    private val downloadPagePauseMillis: Long = DEFAULT_PAGE_PAUSE_MILLIS,
    /** Where plan backgrounds are saved (the store's images folder in the app). Null: not downloaded. */
    private val planImages: PlanImageFiles? = null,
    private val maxImageBytes: Long = DEFAULT_MAX_IMAGE_BYTES,
    override val photoTechnician: StateFlow<String?> = MutableStateFlow(null),
    /** Tap-to-reconnect, driving [connection] (ConnectivityMonitor.checkNow in the app). */
    override val connectionRetry: br.com.fieldcompanion.data.ConnectionRetry? = null,
    /** Size limits of an imported site package. */
    private val packageLimits: SitePackageLimits = SitePackageLimits(),
    /** This phone's key for site packages; null until the phone made one (registration screen). */
    private val phoneKey: () -> PhoneKey? = { null },
    /** Where a site package file is read and decrypted. */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Package expiry; the app passes a [br.com.fieldcompanion.data.local.LatestTimeClock]. */
    private val expiryClock: () -> Long = clock,
) : FieldRepository, SiteDownloadRunner {

    override val packagesOnly: Boolean get() = client.packagesOnly

    init {
        require(pageSize in 1..MAX_PAGE_SIZE) { "pageSize must be 1..$MAX_PAGE_SIZE" }
        require(downloadPageSize in 1..MAX_PAGE_SIZE) { "downloadPageSize must be 1..$MAX_PAGE_SIZE" }
        require(downloadPagePauseMillis >= 0)
    }

    override val isOnline: StateFlow<Boolean> = connection

    private val _downloads = MutableStateFlow<Map<Long, SiteDownload>>(emptyMap())
    override val downloads: StateFlow<Map<Long, SiteDownload>> = _downloads.asStateFlow()

    private val _inProgress = MutableStateFlow<Set<Long>>(emptySet())
    override val downloadsInProgress: StateFlow<Set<Long>> = _inProgress.asStateFlow()
    override val scheduledDownloads: StateFlow<Map<Long, DownloadJobState>?>
        get() = scheduler?.activeJobs ?: super<FieldRepository>.scheduledDownloads

    override fun watchScheduledDownloads(siteIds: Collection<Long>) {
        scheduler?.watch(siteIds)
    }

    private val _downloadEvents = MutableSharedFlow<DownloadEvent>(extraBufferCapacity = 16)
    override val downloadEvents: SharedFlow<DownloadEvent> = _downloadEvents.asSharedFlow()

    private val _mapPlugin = MutableStateFlow(true)
    override val mapPluginAvailable: StateFlow<Boolean> = _mapPlugin.asStateFlow()

    private val _ping = MutableStateFlow(true)
    override val pingAvailable: StateFlow<Boolean> = _ping.asStateFlow()

    /**
     * One on-demand ping through netbox-ping `ping-now` (see [NetBoxClient.isAllowed]).
     * It has its own 60 s timeout. The result is only shown on screen.
     */
    override suspend fun ping(ipAddressId: Long): PingOutcome {
        if (!online) return PingOutcome.Failed(FieldError.Offline)
        if (ipAddressId <= 0) return PingOutcome.Failed(FieldError.NotFound)
        // At most MAX_PINGS_IN_FLIGHT per session: a slow ping holds an HTTP slot for up to 60 s,
        // and the screens' reads share the same client.
        if (!pingSlots.tryAcquire()) return PingOutcome.Busy
        return try {
            client.pingNow(ipAddressId).also { if (it == PingOutcome.NotSupported) _ping.value = false }
        } finally {
            pingSlots.release()
        }
    }

    override val photosAvailable = true

    override suspend fun photos(target: PhotoTarget): List<PhotoAttachment> {
        if (!online) throw FieldError.Offline
        if (target.id <= 0) throw FieldError.NotFound
        val type = target.type.netBoxType
        return metered(readLimits) {
            all(
                NetBoxClient.PHOTOS_PATH,
                listOf("object_type" to type, "object_id" to target.id.toString()),
                ImageAttachmentDto.serializer(),
            )
                .filter { it.id > 0 && it.objectType == type && it.objectId == target.id }
                .distinctBy { it.id }
                .also { list -> photoHighWater.merge(target, list.maxOfOrNull { it.id } ?: 0L, ::maxOf) }
                .map { dto ->
                    // NetBox 4.5 has no thumbnail field, only the original's size (used to skip oversize images).
                    PhotoAttachment(
                        dto.id, dto.name, dto.image,
                        dto.imageWidth?.takeIf { it > 0 }, dto.imageHeight?.takeIf { it > 0 },
                    )
                }
        }
    }

    override suspend fun photoImage(photo: PhotoAttachment): ByteArray {
        if (!online) throw FieldError.Offline
        return metered(readLimits) {
            val image = client.getAttachmentImage(photo.imageUrl, MAX_PHOTO_DOWNLOAD_BYTES)
            if (image !is NetBoxClient.ImageFetch.Image || !PlanImageLimits.accepts(image.type, image.bytes)) {
                throw FieldError.Server()
            }
            image.bytes
        }
    }

    private val uploadLock = Mutex()

    /** Highest attachment id listed per object: an attachment above it appeared after that listing. */
    private val photoHighWater = java.util.concurrent.ConcurrentHashMap<PhotoTarget, Long>()

    override suspend fun uploadPhoto(
        target: PhotoTarget,
        jpeg: ByteArray,
        text: PhotoAttachmentText,
        reference: PhotoUploadRef,
        confirmBeforeSending: Boolean,
    ): PhotoUpload {
        // Runs in the session scope: leaving the screen only stops waiting, the POST goes on to its
        // answer (no half-sent photo to resend). Sign-out cancels the session scope and the POST.
        val upload = appScope.async {
            if (!online) {
                return@async if (confirmBeforeSending) PhotoUpload.CONFIRMATION_UNAVAILABLE else PhotoUpload.RETRYABLE
            }
            if (!uploadLock.tryLock()) return@async PhotoUpload.BUSY
            try {
                if (confirmBeforeSending) {
                    when (findPhotoReference(target, reference)) {
                        true -> return@async PhotoUpload.SENT
                        null -> return@async PhotoUpload.CONFIRMATION_UNAVAILABLE
                        false -> Unit
                    }
                }
                val known = photoHighWater[target] ?: 0L
                when (val result = client.uploadPhoto(target, jpeg, reference.attach(text))) {
                    PhotoUpload.MAYBE_SENT -> if (findPhotoReference(target, reference, known) == true) {
                        PhotoUpload.SENT
                    } else PhotoUpload.MAYBE_SENT
                    else -> result
                }
            } finally {
                uploadLock.unlock()
            }
        }
        return upload.await()
    }

    /** A missing list is inconclusive. Before a resend, any listed ID with that reference counts. */
    private suspend fun findPhotoReference(
        target: PhotoTarget,
        reference: PhotoUploadRef,
        newerThan: Long = 0,
    ): Boolean? = try {
        photos(target).any { photo -> photo.id > newerThan && reference.matches(photo.name) }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private val pingSlots = kotlinx.coroutines.sync.Semaphore(MAX_PINGS_IN_FLIGHT)

    private val work = StoredWorkList(store, appScope)
    override val workList: StateFlow<List<WorkItem>> = work.items

    private val loaded = CompletableDeferred<Unit>()

    /** One download at a time, and image reconciliation never while one is writing files. */
    private val downloadLock = Mutex()

    /** Device type id → height in U. Types rarely change; kept for the session only. */
    private val typeHeights = ConcurrentHashMap<Long, Double>()

    /** The last offline site copies read, so moving between screens doesn't reread them. */
    private val offlineCache = LinkedHashMap<Long, SnapshotIndex>()
    private val offlineLock = Mutex()

    /** IP-only matches of the last search, so "Load more" pages over the same merged list. */
    @Volatile private var ipCache: IpMatches? = null

    init {
        appScope.launch {
            try {
                _downloads.value = store.downloads().associateBy { it.siteId }
                work.load()
                downloadLock.withLock { reconcileImages() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The store recovers an unreadable file itself; anything else leaves an empty state
                // (no saved sites shown) instead of an uncaught exception on every start.
            } finally {
                loaded.complete(Unit)
            }
        }
    }

    /** Suspends until the saved work list and download list have been read from the store. */
    suspend fun awaitReady() {
        loaded.await()
        work.awaitLoaded()
    }

    private val online: Boolean get() = connection.value

    /* ---------- reads ---------- */

    override suspend fun availableSites(): List<Site> {
        if (!online) return store.sites()
        return metered(readLimits) {
            return@metered all("dcim/sites/", emptyList(), SiteDto.serializer()).map(::site).sortedBy { it.id }
        }
    }

    override suspend fun deviceRoles(): List<DeviceRole> {
        if (!online) return store.deviceRoles()
        return metered(readLimits) {
            return@metered all("dcim/device-roles/", emptyList(), RoleDto.serializer())
                .map { DeviceRole(it.id, it.slug, it.name) }
                .sortedWith(compareBy({ it.name }, { it.id }))
        }
    }

    /**
     * Names and asset tags: `dcim/devices/?q=` (server-side, ordered by name, paged with
     * `limit`/`offset`; `count` is the total). IPs: `ipam/ip-addresses/?q=` (prefix match on the
     * address), whose interface devices are fetched by id. A device found both ways is listed once,
     * among the name matches; IP-only matches follow them, ordered by name, and count in [Page.total].
     */
    override suspend fun searchDevices(query: String, filters: DeviceFilters, limit: Int, offset: Int): Page<DeviceListItem> {
        require(limit > 0 && offset >= 0) { "limit must be > 0 and offset >= 0" }
        val q = query.trim()
        if (q.isEmpty() && filters.isEmpty) return Page(emptyList(), 0, hasMore = false)
        if (!online) return store.searchDevices(q, filters, limit, offset)
        return metered(readLimits) {
            val params = filterParams(filters) + listOfNotNull(if (q.isEmpty()) null else "q" to q) + ORDER_BY_NAME + NO_CONFIG_CONTEXT
            val first = page("dcim/devices/", params, limit, offset)
            val byName = listItems(first.results.map { decodeOrServer(DeviceDto.serializer(), it) })
            val ipOnly = if (q.isEmpty()) emptyList() else ipOnlyMatches(q, filters)
            val fromIp = if (byName.size >= limit) emptyList() else ipOnly.drop((offset - first.count).coerceAtLeast(0)).take(limit - byName.size)
            val items = byName + fromIp
            val total = first.count + ipOnly.size
            return@metered Page(items, total, hasMore = offset + items.size < total)
        }
    }

    private data class IpMatches(val query: String, val filters: DeviceFilters, val atMillis: Long, val items: List<DeviceListItem>)

    private suspend fun ipOnlyMatches(q: String, filters: DeviceFilters): List<DeviceListItem> {
        ipCache?.let { if (it.query == q && it.filters == filters && clock() - it.atMillis < IP_CACHE_MILLIS) return it.items }
        val deviceIds = all("ipam/ip-addresses/", listOf("q" to q), IpAddressDto.serializer(), maxItems = IP_MATCH_LIMIT)
            .filter { it.assignedObjectType == "dcim.interface" }
            .mapNotNull { it.assignedObject?.device?.id }
            .distinct()
        val items = if (deviceIds.isEmpty()) emptyList() else {
            val filtered = filterParams(filters)
            val candidates = devicesById(deviceIds, filtered)
            val alsoByName = devicesById(deviceIds, filtered + ("q" to q)).map { it.id }.toSet()
            listItems(candidates.filter { it.id !in alsoByName })
                .sortedWith(compareBy({ it.device.name.lowercase() }, { it.device.id }))
        }
        ipCache = IpMatches(q, filters, clock(), items)
        return items
    }

    override suspend fun deviceDetail(deviceId: Long): DeviceDetail? {
        if (!online) return offlineDeviceDetail(deviceId)
        val (detail, primaryIpId) = metered(readLimits) {
            val dto = getObject("dcim/devices/$deviceId/", DeviceDto.serializer())
            val device = devices(listOf(dto)).single()
            val siteDto = getObject("dcim/sites/${device.siteId}/", SiteDto.serializer())
            val site = site(siteDto)
            val racks = dto.rack?.let { listOf(Rack(it.id, it.label, device.siteId, 0)) }.orEmpty()
            val (plans, tiles) = plansAndTiles(device.siteId)
            val index = SnapshotIndex(listOf(SiteSnapshot(site, 0L, listOf(device), racks = racks, floorPlans = plans, tiles = tiles)))
            val detail = index.deviceDetail(deviceId, interfaces = ports(deviceId))?.copy(
                photoInventory = PhotoInventory(
                    name = dto.name, site = site.name, facility = siteDto.facility,
                    location = dto.location?.name, rack = dto.rack?.name, position = dto.position,
                    assetTag = dto.assetTag, serial = dto.serial, tenant = dto.tenant?.name,
                ),
            )
            return@metered detail to dto.primaryIp?.id
        }
        // Published at once: the IPs for ping are a separate read (deviceIps), so a slow IPAM
        // never holds back location, map and ports.
        if (primaryIpId != null) primaryIps[deviceId] = primaryIpId else primaryIps.remove(deviceId)
        return detail
    }

    /** Primary IP id per device, learnt from its detail, to mark it in [deviceIps]. */
    private val primaryIps = ConcurrentHashMap<Long, Long>()

    override suspend fun deviceIps(deviceId: Long): List<DeviceIp> {
        if (!online) throw FieldError.Offline
        // Its own read budget: a refused, slow or oversized IP list fails only the Ping section.
        return metered(readLimits) {
            // Primary by NetBox's own id only: the same address can exist in two VRFs.
            val primaryId = primaryIps[deviceId] ?: getObject("dcim/devices/$deviceId/", DeviceDto.serializer()).primaryIp?.id
            deviceIps(deviceId, primaryId)
        }
    }

    /** The device's IPs (assigned to its interfaces) with their ids, primary first. */
    private suspend fun deviceIps(deviceId: Long, primaryIpId: Long?): List<DeviceIp> =
        all("ipam/ip-addresses/", listOf("device_id" to deviceId.toString()), IpAddressDto.serializer())
            .filter { it.id > 0 } // never offer a ping for an id NetBox can't have
            .filter { it.assignedObjectType == "dcim.interface" && it.assignedObject?.device?.id == deviceId }
            .distinctBy { it.id }
            .map { ip ->
                DeviceIp(
                    ip.id, pingHostOf(ip.address), isPrimary = ip.id == primaryIpId,
                    vrf = ip.vrf?.let { DeviceIp.Vrf(it.id, it.label) },
                )
            }
            .sortedWith(compareByDescending<DeviceIp> { it.isPrimary }.thenBy { it.address })

    private fun pingHostOf(address: String): String {
        val host = hostOf(address)
        if (':' !in host) return host
        // OkHttp normalizes the IPv6 literal without DNS. Preserve the IPv6 family for mapped IPv4.
        val normalized = "https://[$host]/".toHttpUrlOrNull()?.host ?: return host
        return if (':' in normalized) normalized else "::ffff:$normalized"
    }

    /** Interfaces, then front ports, then rear ports, each in NetBox order. */
    private suspend fun ports(deviceId: Long): List<Interface> {
        val byDevice = listOf("device_id" to deviceId.toString())
        return PortKind.entries.flatMap { kind ->
            all("dcim/${kind.apiPath}/", byDevice, PortDto.serializer()).map { port(it, kind) }
        }
    }

    private fun port(p: PortDto, kind: PortKind): Interface {
        val far = p.connectedEndpoints?.firstOrNull()
        val peer = p.linkPeers.firstOrNull()
        val end = far ?: peer
        val cableLabel = p.cable?.let { "cable ${it.label}" }
        val passesThrough = far != null && peer != null && p.linkPeersType != null && p.linkPeersType != "dcim.interface"
        val via = listOfNotNull(if (passesThrough) "via ${portLabel(peer!!)}" else null, cableLabel)
        return Interface(
            id = p.id,
            kind = kind,
            name = p.name,
            peerLabel = if (p.cable == null && end == null) null else end?.let(::portLabel) ?: "Cable ${p.cable?.label}",
            viaLabel = via.joinToString(" · ").ifEmpty { null },
        )
    }

    private fun portLabel(p: PortRefDto) = listOfNotNull(p.device?.label, p.label).joinToString(" · ")

    override suspend fun workListItems(deviceIds: List<Long>): List<DeviceListItem> {
        if (deviceIds.isEmpty()) return emptyList()
        if (!online) {
            val bySite = deviceIds.distinct().groupBy { store.siteOf(StoredObject.DEVICE, it) }
            val found = bySite.filterKeys { it != null }.flatMap { (siteId, ids) -> offlineIndex(siteId!!)?.listItems(ids).orEmpty() }
                .associateBy { it.device.id }
            return deviceIds.mapNotNull { found[it] }
        }
        return metered(readLimits) {
            val found = listItems(devicesById(deviceIds.distinct(), emptyList())).associateBy { it.device.id }
            return@metered deviceIds.mapNotNull { found[it] }
        }
    }

    /**
     * Interfaces: `dcim/interfaces/{id}/trace/`, a list of `[near ends, cable, far ends]` segments.
     * Front and rear ports have no `trace/` in NetBox 4.5 (PassThroughPortMixin): they use
     * `dcim/{front-ports|rear-ports}/{id}/paths/`, every cable path through the port; the first
     * complete one is shown from its origin.
     */
    override suspend fun trace(portId: Long, kind: PortKind): List<TraceStep> {
        if (!online) return offlineTrace(portId, kind)
        return metered(readLimits) {
            val hops: List<Hop> = when (kind) {
                PortKind.INTERFACE -> {
                    val segments = client.getJson("dcim/interfaces/$portId/trace/") as? JsonArray ?: throw FieldError.Server()
                if (segments.size > MAX_TRACE_SEGMENTS) throw FieldError.Server()
                    segments.flatMap { segment ->
                        val parts = segment as? JsonArray ?: throw FieldError.Server()
                        if (parts.size != 3) throw FieldError.Server()
                        listOfNotNull(
                            Hop.Ends(ends(parts[0])),
                            (parts[1] as? JsonObject)?.let { Hop.Wire(decodeOrServer(CableDto.serializer(), it)) },
                            Hop.Ends(ends(parts[2])),
                        )
                    }
                }
                PortKind.FRONT_PORT, PortKind.REAR_PORT -> {
                    val paths = decodeOrServer(listSerializer(CablePathDto.serializer()), client.getJson("dcim/${kind.apiPath}/$portId/paths/"))
                    val path = paths.firstOrNull { it.isComplete && it.isActive } ?: paths.firstOrNull() ?: return@metered emptyList()
                if (path.path.size > MAX_TRACE_SEGMENTS * 3) throw FieldError.Server()
                    // Hops are terminations or cables; a pass-through adds its rear (or front) port as an extra hop.
                    path.path.mapNotNull { nodes ->
                        val first = nodes.firstOrNull() ?: return@mapNotNull null
                        if (isCable(first)) Hop.Wire(decodeOrServer(CableDto.serializer(), first))
                        else Hop.Ends(nodes.map { decodeOrServer(PortRefDto.serializer(), it) })
                    }
                }
            }
            return@metered traceSteps(hops)
        }
    }

    private sealed interface Hop {
        data class Ends(val ports: List<PortRefDto>) : Hop
        data class Wire(val cable: CableDto) : Hop
    }

    /** A brief cable has no `device`; its `url` is under `/api/dcim/cables/`. */
    private fun isCable(node: JsonObject): Boolean {
        val url = (node["url"] as? JsonPrimitive)?.contentOrNull
        return if (url != null) "/dcim/cables/" in url else "device" !in node && "name" !in node
    }

    private fun ends(element: JsonElement): List<PortRefDto> =
        if (element is JsonNull) emptyList() else decodeOrServer(listSerializer(PortRefDto.serializer()), element)

    private suspend fun traceSteps(hops: List<Hop>): List<TraceStep> {
        // Port names of one device in a row are collected and joined once at the end (no
        // re-concatenation per hop), and the total text is capped.
        class Node(val deviceId: Long, val ports: MutableList<String>)
        val pending = mutableListOf<Any>()
        var chars = 0
        for (hop in hops) when (hop) {
            is Hop.Wire -> pending += TraceText.cable(
                hop.cable.id, hop.cable.label, hop.cable.type, hop.cable.length, choiceValue(hop.cable.lengthUnit),
                hop.cable.description, hop.cable.color,
            ).also { chars += it.label.length + it.description.length }
            is Hop.Ends -> {
                // Circuit terminations and other objects without a device are left out. Several far
                // ends after a cable are branches: the first is followed, and the cable says so.
                val devicePorts = hop.ports.filter { it.device != null }
                val end = devicePorts.firstOrNull() ?: continue
                val cable = pending.lastOrNull()
                if (devicePorts.size > 1 && cable is TraceStep.Cable) pending[pending.lastIndex] = cable.copy(branchesAfter = true)
                chars += end.label.length
                val last = pending.lastOrNull()
                // Two port hops in a row on one device: a pass-through, e.g. a patch panel's front → rear.
                if (last is Node && last.deviceId == end.device!!.id) last.ports += end.label
                else pending += Node(end.device!!.id, mutableListOf(end.label))
            }
        }
        if (chars > MAX_TRACE_TEXT_CHARS) throw FieldError.Server()
        val nodes = pending.filterIsInstance<Node>()
        if (nodes.isEmpty()) return emptyList()
        val found = listItems(devicesById(nodes.map { it.deviceId }.distinct(), emptyList())).associateBy { it.device.id }
        var first = true
        return pending.mapNotNull { step ->
            when (step) {
                is Node -> found[step.deviceId]?.let { item ->
                    TraceStep.Endpoint(item.device, item.rackName, step.ports.joinToString(" → "), isStart = first).also { first = false }
                }
                else -> step as TraceStep
            }
        }
    }

    override suspend fun racks(siteId: Long): List<Rack> {
        if (!online) return offlineIndex(siteId)?.racks(siteId).orEmpty()
        return metered(readLimits) {
            return@metered all("dcim/racks/", listOf("site_id" to siteId.toString()), RackDto.serializer()).map(::rack).sortedBy { it.name }
        }
    }

    /** `dcim/racks/{id}/` and the devices in it (`dcim/devices/?rack_id=`); positions give the elevation. */
    override suspend fun rackDetail(rackId: Long): RackDetail? {
        if (!online) return offlineIndexOf(StoredObject.RACK, rackId)?.rackDetail(rackId)
        return metered(readLimits) {
            val dto = getObject("dcim/racks/$rackId/", RackDto.serializer())
            val rack = rack(dto)
            val siteDto = getObject("dcim/sites/${rack.siteId}/", SiteDto.serializer())
            val site = site(siteDto)
            val devices = devices(all("dcim/devices/", listOf("rack_id" to rackId.toString()) + NO_CONFIG_CONTEXT, DeviceDto.serializer()))
                .filter { it.rackId == rackId }
            val (plans, tiles) = plansAndTiles(rack.siteId)
            return@metered SnapshotIndex(listOf(SiteSnapshot(site, 0L, devices, racks = listOf(rack), floorPlans = plans, tiles = tiles)))
                .rackDetail(rackId)?.copy(
                    photoInventory = PhotoInventory(
                        name = dto.name, site = site.name, facility = siteDto.facility, location = dto.location?.name,
                        assetTag = dto.assetTag, serial = dto.serial, tenant = dto.tenant?.name,
                    ),
                )
        }
    }

    override suspend fun floorPlans(): List<FloorPlan> {
        if (!online) return store.floorPlans()
        return metered(readLimits) {
            val plans = plugin { all("plugins/map/floorplans/", emptyList(), FloorPlanDto.serializer()).map(::floorPlan).sortedBy { it.id } }
            // Backgrounds are drawn from the downloaded file; until a site is downloaded the plan shows its grid.
            val saved = store.floorPlans().associateBy { it.id }
            return@metered plans.map { it.copy(background = saved[it.id]?.background as? PlanBackground.Image) }
        }
    }

    override suspend fun tiles(siteId: Long, floorPlanId: Long): List<FloorPlanTile> {
        // Offline: the copy of the site the plan on screen came from, never another site's tiles.
        if (!online) return offlineIndex(siteId)?.tiles(siteId, floorPlanId).orEmpty()
        return metered(readLimits) {
            return@metered plugin { tilesOf(listOf(floorPlanId)) }
        }
    }

    override suspend fun unplacedCount(siteId: Long, roleSlug: String): Int {
        if (!online) return offlineIndex(siteId)?.unplacedCount(siteId, roleSlug) ?: 0
        return metered(readLimits) {
            val params = listOf("site_id" to siteId.toString(), "role" to roleSlug) + NO_CONFIG_CONTEXT
            val devices = devices(all("dcim/devices/", params, DeviceDto.serializer()))
            val placed = plansAndTiles(siteId).second.mapNotNull { (it.target as? TileTarget.DeviceTarget)?.deviceId }.toSet()
            return@metered devices.count { it.rackId == null && it.id !in placed }
        }
    }

    /* ---------- offline downloads ---------- */

    private val _progress = MutableStateFlow<Map<Long, DownloadProgress>>(emptyMap())
    override val downloadProgress: StateFlow<Map<Long, DownloadProgress>> = _progress.asStateFlow()

    /** In-process downloads (no scheduler), so [cancelDownload] can stop them. */
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val cancelRequested: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    override fun startDownload(siteId: Long) {
        var started = false
        _inProgress.update { busy -> started = siteId !in busy; busy + siteId }
        if (!started) return
        cancelRequested -= siteId
        val s = scheduler
        if (s != null) s.schedule(siteId) else jobs[siteId] = appScope.launch { runDownload(siteId) }
    }

    override fun cancelDownload(siteId: Long) {
        if (!hasActiveDownload(siteId)) return
        appScope.launch {
            fieldResult { stopDownload(siteId) }.onFailure {
                _downloadEvents.emit(DownloadEvent.Failed(siteId, FieldError.from(it)))
            }
        }
    }

    private fun hasActiveDownload(siteId: Long): Boolean =
        siteId in _inProgress.value || scheduledDownloads.value?.containsKey(siteId) == true

    private suspend fun stopDownload(siteId: Long) {
        val wasActive = hasActiveDownload(siteId)
        if (wasActive) cancelRequested += siteId
        val result = fieldResult {
            scheduler?.cancel(siteId)
            jobs[siteId]?.cancelAndJoin()
        }
        if (result.isFailure) cancelRequested -= siteId
        result.getOrThrow()
        // A queued job has no running coroutine to emit the cancellation.
        if (siteId !in running && cancelRequested.remove(siteId)) {
            finishRun(siteId)
            _downloadEvents.emit(DownloadEvent.Cancelled(siteId))
        }
    }

    /** Sites whose [runDownload] is executing now (in this process). */
    private val running: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    override suspend fun runDownload(siteId: Long, onStarted: suspend () -> Unit): DownloadEvent {
        _inProgress.update { it + siteId } // also when a background job runs in a new process
        running += siteId
        val event = try {
            loaded.await()
            downloadLock.withLock {
                onStarted()
                // Strict here: if the store can't be read (e.g. a pending image revocation), the
                // download stops before writing any image the store's recovery would delete.
                reconcileImages(strict = true)
                metered(downloadLimits) { download(siteId) }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                finishRun(siteId)
                if (cancelRequested.remove(siteId)) _downloadEvents.emit(DownloadEvent.Cancelled(siteId))
            }
            throw e
        } catch (e: OutOfSpace) {
            DownloadEvent.NotEnoughSpace(siteId, e.needed, e.free ?: 0, freeSpaceKnown = e.free != null)
        } catch (e: Throwable) {
            DownloadEvent.Failed(siteId, FieldError.from(e))
        }
        finishRun(siteId)
        _downloadEvents.emit(event)
        return event
    }

    private fun finishRun(siteId: Long) {
        running -= siteId
        _inProgress.update { it - siteId }
        _progress.update { it - siteId }
        jobs.remove(siteId)
    }

    private fun progress(siteId: Long, stage: DownloadStage, done: Long = 0, total: Long? = null) {
        _progress.update { it + (siteId to DownloadProgress(siteId, stage, done, total)) }
    }

    /**
     * Full site copy (issue #4): site, locations, racks, devices, interfaces, front and rear ports,
     * cables with both ends, every IP of each device, floor plans, tiles and backgrounds. Large
     * lists are read in pages of [downloadPageSize] with `?fields=` and written page by page into a
     * staging area ([LocalStore.stageSite]); nothing is assembled whole in memory except the light
     * snapshot (devices, racks, plans). One atomic swap at the end: any failure on the way (offline,
     * timeout, 401/403, throttling that does not clear, budget, cancellation) aborts the staging and
     * the previous copy and its sync time stay.
     */
    private suspend fun download(siteId: Long): DownloadEvent {
        if (!online) return DownloadEvent.Failed(siteId, FieldError.Offline)
        progress(siteId, DownloadStage.SITE, 0, 1)
        val site = site(getObject("dcim/sites/$siteId/", SiteDto.serializer()))
        // The counts give each stage's total and the space check (twice the estimate: the staged
        // copy sits next to the previous one until the swap).
        val counts = countsOf(siteId)
        // The same rule as the estimate on screen (DownloadSpace): unknown free space never passes.
        val estimated = DownloadEstimates.estimate(siteId, counts, downloadPageSize, maxBackgroundBytes = backgroundBound).estimatedBytes
        val needed = DownloadSpace.requiredFreeBytes(estimated)
        val free = runCatching { store.freeBytes() }.getOrNull()
        if (!DownloadSpace.fits(estimated, free)) {
            return DownloadEvent.NotEnoughSpace(siteId, needed, free ?: 0, freeSpaceKnown = free != null)
        }
        progress(siteId, DownloadStage.SITE, 1, 1)

        val bySite = listOf("site_id" to siteId.toString())
        val staging = store.stageSite(siteId)
        val written = mutableListOf<String>()
        val snapshot = try {
            progress(siteId, DownloadStage.LOCATIONS, 0, counts.locations.toLong())
            val siteLocations = siteLocations(siteId, all("dcim/locations/", bySite + fields(LOCATION_FIELDS), LocationDto.serializer(), pageSize = downloadPageSize))
            val locationIds = siteLocations.map { it.id }.toSet()

            progress(siteId, DownloadStage.RACKS, 0, counts.racks.toLong())
            val racks = siteRacks(siteId, all("dcim/racks/", bySite + fields(RACK_FIELDS), RackDto.serializer(), pageSize = downloadPageSize), locationIds)

            progress(siteId, DownloadStage.DEVICES, 0, counts.devices.toLong())
            val deviceDtos = all("dcim/devices/", bySite + fields(DEVICE_FIELDS), DeviceDto.serializer(), pageSize = downloadPageSize)
                .filter { it.site.id == siteId }
            loadTypeHeights(deviceDtos)
            val devices = siteDevices(siteId, deviceDtos, locationIds, typeHeights::get)
            val deviceIds = devices.map { it.id }.toSet()

            // Ports and their mappings, page by page; the commit checks that every mapping joins
            // two ports of the copy (a front and a rear port are always on the same device).
            for ((stage, kind) in listOf(
                DownloadStage.INTERFACES to PortKind.INTERFACE,
                DownloadStage.FRONT_PORTS to PortKind.FRONT_PORT,
                DownloadStage.REAR_PORTS to PortKind.REAR_PORT,
            )) {
                val total = when (kind) {
                    PortKind.INTERFACE -> counts.interfaces
                    PortKind.FRONT_PORT -> counts.frontPorts
                    PortKind.REAR_PORT -> counts.rearPorts
                }.toLong()
                progress(siteId, stage, 0, total)
                var index = 0
                forEachPage("dcim/${kind.apiPath}/", bySite + fields(portFields(kind)), PortDto.serializer(), siteId, stage, total) { page ->
                    // Nested objects count too: a page of ports with huge peer lists can't slip past the budget.
                    countNested(page.sumOf { it.linkPeers.size + (it.connectedEndpoints?.size ?: 0) + it.rearPorts.size })
                    index = stagePorts(staging, kind, page, deviceIds, index)
                }
            }

            progress(siteId, DownloadStage.CABLES, 0, counts.cables.toLong())
            forEachPage("dcim/cables/", bySite + fields(CABLE_FIELDS), FullCableDto.serializer(), siteId, DownloadStage.CABLES, counts.cables.toLong()) { page ->
                countNested(page.sumOf { it.aTerminations.size + it.bTerminations.size })
                stageCables(staging, page)
            }

            // IPs go straight to staging; the commit derives the search IPs from them.
            progress(siteId, DownloadStage.IP_ADDRESSES, 0, counts.ipAddresses.toLong())
            var ipDone = 0L
            for (chunk in deviceIds.sorted().chunked(IDS_PER_REQUEST)) {
                forEachPage("ipam/ip-addresses/", chunk.map { "device_id" to it.toString() } + fields(IP_FIELDS), IpAddressDto.serializer(), siteId, null, null) { page ->
                    staging.addIpAddresses(siteIpRows(page, deviceIds))
                    ipDone += page.size
                    progress(siteId, DownloadStage.IP_ADDRESSES, ipDone, maxOf(ipDone, counts.ipAddresses.toLong()))
                }
            }

            progress(siteId, DownloadStage.FLOOR_PLANS, 0, counts.floorPlans.toLong())
            val (remotePlans, tiles) = plansAndTiles(siteId)
            progress(siteId, DownloadStage.BACKGROUNDS, 0, remotePlans.size.toLong())
            val plans = remotePlans.mapIndexed { i, plan ->
                plan.copy(background = background(siteId, plan, written)).also {
                    progress(siteId, DownloadStage.BACKGROUNDS, i + 1L, remotePlans.size.toLong())
                }
            }
            val files = plans.mapNotNull { p -> (p.background as? PlanBackground.Image)?.let { p.id to it.source } }.toMap()
            // An inconsistent answer (e.g. the inventory changed mid-download) is a server error.
            validated(SiteSnapshot(site, clock(), devices, emptyMap(), racks, plans, tiles, files, siteLocations))
        } catch (e: Throwable) {
            // Before the commit: nothing refers to the staged rows or the new images, so they go.
            withContext(NonCancellable) {
                runCatching { staging.abort() }
                planImages?.delete(written)
            }
            throw e
        }
        progress(siteId, DownloadStage.SAVING)
        val saved = publish(siteId, staging, snapshot, written)
        return DownloadEvent.Completed(siteId, saved.syncedAtMillis)
    }

    /* ---------- one site copy: shared by downloads and package imports ---------- */

    private fun siteLocations(siteId: Long, dtos: List<LocationDto>): List<SiteLocation> {
        val locations = dtos.filter { it.site == null || it.site.id == siteId }.distinctBy { it.id }
        val ids = locations.map { it.id }.toSet()
        return locations.map { SiteLocation(it.id, clip(it.name), it.parent?.id?.takeIf { p -> p in ids }) }
    }

    private fun siteRacks(siteId: Long, dtos: List<RackDto>, locationIds: Set<Long>): List<Rack> =
        dtos.filter { it.site.id == siteId }.map { rack(it).copy(locationId = it.location?.id?.takeIf { l -> l in locationIds }) }

    private fun siteDevices(siteId: Long, dtos: List<DeviceDto>, locationIds: Set<Long>, heightOf: (Long) -> Double?): List<Device> {
        val mine = dtos.filter { it.site.id == siteId }
        val byId = mine.associateBy { it.id }
        return mapDevices(mine, heightOf).map { d -> d.copy(locationId = byId[d.id]?.location?.id?.takeIf { it in locationIds }) }
    }

    /** Stages one page of ports of [kind] (and a front port's rear mappings); returns the next index. */
    private suspend fun stagePorts(staging: SiteStaging, kind: PortKind, page: List<PortDto>, deviceIds: Set<Long>, firstIndex: Int): Int {
        var index = firstIndex
        val mine = page.filter { it.device?.id in deviceIds }
        staging.addPorts(mine.map { dto ->
            val port = port(dto, kind)
            StoredPort(
                dto.id, kind, dto.device!!.id, clip(dto.name), index++,
                cableId = dto.cable?.id, cableEnd = dto.cableEnd?.takeIf { it == "A" || it == "B" },
                peerLabel = port.peerLabel?.let(::clip), viaLabel = port.viaLabel?.let(::clip),
            )
        })
        if (kind == PortKind.FRONT_PORT) {
            staging.addPortMappings(mine.flatMap { dto ->
                dto.rearPorts.map { PortMapping(dto.id, it.position, it.rearPort, it.rearPortPosition) }
            }.distinct())
        }
        return index
    }

    private suspend fun stageCables(staging: SiteStaging, page: List<FullCableDto>) {
        val cables = page.distinctBy { it.id }
        staging.addCables(
            cables.map {
                StoredCable(
                    it.id, it.label?.let(::clip), it.type?.let(::clip), it.color?.take(6), it.length,
                    choiceValue(it.lengthUnit)?.let(::clip), it.description?.let(::clip),
                )
            },
            cables.flatMap { c ->
                c.aTerminations.map { termination(c.id, "A", it) } + c.bTerminations.map { termination(c.id, "B", it) }
            },
        )
    }

    private fun siteIpRows(page: List<IpAddressDto>, deviceIds: Set<Long>): List<SiteIpAddress> = page.filter { ip ->
        ip.id > 0 && ip.assignedObjectType == "dcim.interface" && ip.assignedObject?.device?.id in deviceIds
    }.map { ip ->
        SiteIpAddress(
            ip.id, ip.assignedObject!!.device!!.id, ip.assignedObject.id, clip(ip.address, MAX_ADDRESS_CHARS),
            ip.vrf?.id, ip.vrf?.label?.let(::clip), ip.dnsName?.takeIf { it.isNotBlank() }?.let(::clip),
        )
    }

    /** [snapshot], or [FieldError.Server] when it doesn't hold together. */
    private fun validated(snapshot: SiteSnapshot): SiteSnapshot = snapshot.also {
        try {
            it.validate()
        } catch (_: IllegalArgumentException) {
            throw FieldError.Server()
        }
    }

    /**
     * The atomic swap of a staged copy, then memory follows the store. A failure leaves the
     * previous copy; new image files ([written]) that no saved copy refers to are deleted.
     */
    private suspend fun publish(siteId: Long, staging: SiteStaging, snapshot: SiteSnapshot, written: List<String>): SiteDownload {
        try {
            try {
                staging.commit(snapshot)
            } catch (_: InconsistentSiteCopy) {
                throw FieldError.Server() // e.g. a port of a device that left the site mid-download
            }
        } catch (e: Throwable) {
            // The store may or may not have committed (e.g. cancelled or failed while cleaning up
            // after the commit). Never delete blindly: only new files no saved copy refers to.
            withContext(NonCancellable) {
                runCatching { staging.abort() }
                dropUnreferenced(written)
                // If the copy was published, memory must follow it before the error goes up:
                // otherwise the UI keeps the old sync time and an index pointing at removed images.
                runCatching { syncPublished(siteId) }
            }
            throw e
        }
        // Published: memory follows it even if the caller is cancelled right now.
        return withContext(NonCancellable) { syncPublished(siteId) } ?: throw FieldError.Server()
    }

    /** Nested objects of a page (peers, terminations, mappings) against the download's item budget. */
    private suspend fun countNested(n: Int) {
        if (n > 0) currentCoroutineContext()[FetchBudget]?.addItems(n)
    }

    /** Between the batches of a download: stops before the phone goes below the reserve. */
    private suspend fun ensureReserve() {
        val free = runCatching { store.freeBytes() }.getOrNull()
        if (free == null || free < DownloadSpace.RESERVE_BYTES) throw OutOfSpace(DownloadSpace.RESERVE_BYTES, free)
    }

    /**
     * Before writing [bytes] more (a plan background): stops if that would take the phone below
     * the reserve. The previous copy stays, as with [ensureReserve].
     */
    private suspend fun ensureRoomFor(bytes: Long) {
        val free = runCatching { store.freeBytes() }.getOrNull()
        val needed = DownloadSpace.RESERVE_BYTES + bytes
        if (free == null || free < needed) throw OutOfSpace(needed, free)
    }

    /** Backgrounds are only downloaded with a place to keep them; each is at most [maxImageBytes]. */
    private val backgroundBound: Long get() = if (planImages != null) maxImageBytes else 0

    /** Ends a download with [DownloadEvent.NotEnoughSpace] (after the staging is dropped). */
    private class OutOfSpace(val needed: Long, val free: Long?) : RuntimeException("Not enough free space")

    private fun termination(cableId: Long, end: String, t: TerminationDto) = CableTermination(
        cableId = cableId,
        end = end,
        kind = when (t.objectType) {
            "dcim.interface" -> PortKind.INTERFACE
            "dcim.frontport" -> PortKind.FRONT_PORT
            "dcim.rearport" -> PortKind.REAR_PORT
            else -> null
        },
        objectId = t.objectId,
        deviceId = t.obj?.device?.id,
        deviceName = t.obj?.device?.label?.let(::clip),
        portName = t.obj?.label?.let(::clip),
    )

    /**
     * Every page of a list, handed to [onPage] one at a time (nothing kept here), by `limit`/
     * `offset` on our own base URL. A server with a smaller MAX_PAGE_SIZE answers shorter pages;
     * the offset follows what it returned. Pages are spaced by [downloadPagePauseMillis].
     */
    private suspend fun <T> forEachPage(
        path: String,
        params: List<Pair<String, String>>,
        serializer: kotlinx.serialization.KSerializer<T>,
        siteId: Long,
        stage: DownloadStage?,
        total: Long?,
        onPage: suspend (List<T>) -> Unit,
    ) {
        var offset = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (offset > 0 && downloadPagePauseMillis > 0) delay(downloadPagePauseMillis)
            val page = page(path, params, downloadPageSize, offset)
            onPage(page.results.map { decodeOrServer(serializer, it) })
            ensureReserve()
            offset += page.results.size
            if (stage != null) progress(siteId, stage, offset.toLong(), maxOf(total ?: 0, page.count.toLong()))
            if (page.results.isEmpty() || offset >= page.count) break
        }
    }

    override suspend fun removeDownload(siteId: Long) {
        loaded.await()
        // Cancel the unique job even if its queue update is still in flight. The download lock
        // also waits for an already running worker to leave its final write before removing it.
        stopDownload(siteId)
        downloadLock.withLock {
            store.removeSite(siteId)
            offlineLock.withLock { offlineCache.remove(siteId) }
            _downloads.update { it - siteId }
        }
    }

    override suspend fun removeAllDownloads() {
        loaded.await()
        for (siteId in store.downloads().map { it.siteId }) removeDownload(siteId)
    }

    override fun refreshAll() {
        val sites = _downloads.value.keys.sorted()
        if (scheduler != null) scheduler.scheduleAll(sites) else sites.forEach(::startDownload)
    }

    override suspend fun downloadedSites(): List<DownloadedSite> {
        loaded.await()
        return store.downloadedSites()
    }

    /* ---------- offline sites: catalog and estimate ---------- */

    override suspend fun sitesCatalog(query: String, regionId: Long?, limit: Int, offset: Int): Page<CatalogSite> {
        require(limit in 1..MAX_PAGE_SIZE && offset >= 0)
        if (!online) throw FieldError.Offline
        val params = buildList {
            query.trim().takeIf { it.isNotEmpty() }?.let { add("q" to it) }
            regionId?.let { add("region_id" to it.toString()) } // NetBox includes the sub-regions
            addAll(ORDER_BY_NAME)
            add("fields" to CATALOG_FIELDS)
        }
        return metered(readLimits) {
            val page = page("dcim/sites/", params, limit, offset)
            val saved = _downloads.value
            val items = page.results.map { decodeOrServer(CatalogSiteDto.serializer(), it) }.distinctBy { it.id }.map { dto ->
                CatalogSite(
                    site = Site(dto.id, dto.name, listOf(dto.description, dto.physicalAddress, dto.facility).firstOrNull { !it.isNullOrBlank() }.orEmpty()),
                    region = dto.region?.let { SiteRegion(it.id, it.label) },
                    groupName = dto.group?.label,
                    download = saved[dto.id],
                )
            }
            Page(items, page.count, offset + page.results.size < page.count && page.results.isNotEmpty())
        }
    }

    override suspend fun siteRegions(): List<SiteRegion> {
        if (!online) throw FieldError.Offline
        return metered(readLimits) {
            all("dcim/regions/", ORDER_BY_NAME + ("fields" to "id,name,parent"), RegionDto.serializer())
                .map { SiteRegion(it.id, it.name, it.parent?.id) }
        }
    }

    override suspend fun downloadEstimate(siteId: Long): DownloadEstimate {
        if (!online) throw FieldError.Offline
        if (siteId <= 0) throw FieldError.NotFound
        return metered(readLimits) {
            getObject("dcim/sites/$siteId/", SiteDto.serializer()) // 404 for a site the user can't see
            DownloadEstimates.estimate(
                siteId, countsOf(siteId), pageSize, runCatching { store.freeBytes() }.getOrNull(),
                maxBackgroundBytes = backgroundBound,
            )
        }
    }

    /**
     * NetBox's `count` of each list a full download reads, one `?limit=1` request each. IPs have no
     * site filter in NetBox (only `device_id`), so their count is estimated as one per device.
     */
    private suspend fun countsOf(siteId: Long): SiteCounts {
        val bySite = listOf("site_id" to siteId.toString(), "fields" to "id")
        suspend fun count(path: String, params: List<Pair<String, String>> = bySite) = page(path, params, 1, 0).count
        val devices = count("dcim/devices/", bySite + NO_CONFIG_CONTEXT)
        val plans = plugin { listOf(count("plugins/map/floorplans/")) }.firstOrNull() ?: 0
        return SiteCounts(
            devices = devices,
            racks = count("dcim/racks/"),
            interfaces = count("dcim/interfaces/"),
            frontPorts = count("dcim/front-ports/"),
            rearPorts = count("dcim/rear-ports/"),
            cables = count("dcim/cables/"),
            ipAddresses = devices,
            locations = count("dcim/locations/"),
            floorPlans = plans,
            // Tiles are filtered by plan, not by site: one request per plan would be too many for an estimate.
            tiles = 0,
        )
    }

    /**
     * Downloads a plan's background into [planImages] and returns it as a local file, or null when
     * there is none or it is refused (another host, wrong type, too large, missing): the map then
     * draws its grid. Losing the connection or the token still fails the whole download.
     */
    private suspend fun background(siteId: Long, plan: FloorPlan, written: MutableList<String>): PlanBackground.Image? {
        val files = planImages ?: return null
        val url = (plan.background as? PlanBackground.Image)?.source ?: return null
        val fetched = try {
            client.getImage(url, maxImageBytes)
        } catch (_: FieldError.NotFound) {
            return null
        } catch (_: FieldError.Server) {
            return null
        }
        val image = fetched as? NetBoxClient.ImageFetch.Image ?: return null
        // A small file can declare a huge bitmap: the header's size is checked before saving.
        if (!PlanImageLimits.accepts(image.type, image.bytes)) return null
        // Every write keeps the reserve, backgrounds too, counted at their encrypted size on disk.
        ensureRoomFor(files.storedSize(image.bytes.size.toLong()))
        return PlanBackground.Image(files.save(siteId, plan.id, image.type, image.bytes).also { written += it })
    }

    /** Makes the cache and [downloads] match what the store holds for [siteId] now. */
    private suspend fun syncPublished(siteId: Long): SiteDownload? {
        offlineLock.withLock { offlineCache.remove(siteId) }
        val saved = store.downloads().firstOrNull { it.siteId == siteId }
        _downloads.update { if (saved == null) it - siteId else it + (siteId to saved) }
        return saved
    }

    private suspend fun dropUnreferenced(paths: Collection<String>) {
        val files = planImages ?: return
        runCatching {
            val referenced = store.backgroundFiles()
            files.delete(paths.filter { it !in referenced })
        }
    }

    /**
     * Deletes image files no saved copy refers to: left by a process killed mid-download (`.part`,
     * or saved but never committed) or by a cleanup that didn't finish. Runs at start-up and before
     * each download, under [downloadLock], so it never races a download that is writing files.
     */
    private suspend fun reconcileImages(strict: Boolean = false) {
        val files = planImages ?: return
        val referenced = if (strict) store.backgroundFiles() else runCatching { store.backgroundFiles() }.getOrNull() ?: return
        runCatching { files.reconcile(referenced) } // removing orphans stays best-effort
    }

    /* ---------- site packages (issue #16) ---------- */

    /**
     * Imports a site package exported by the RackTrail NetBox plugin (docs/site-package-format.md).
     * Every check runs before anything is written: the format, that the package lists this phone,
     * the key (unwrapped by [phoneKey], then authenticated encryption), the NetBox instance of this
     * session, the expiry and the data itself. Records go through the same mapping and staging as a download and end in
     * the same atomic swap, so a refused or broken package leaves the previous copy untouched. No
     * network is needed. The copy's sync time is the export time.
     */
    override suspend fun importSitePackage(
        file: SitePackageFile,
        replaceNewerCopy: Boolean,
    ): SiteImportResult {
        loaded.await()
        return try {
            withContext(ioDispatcher) {
                val key = phoneKey() ?: throw SitePackageException(SiteImportError.PHONE_NOT_SET_UP)
                // A first pass measures the file (the space check needs it), stopping past the limit.
                val size = try {
                    file.open().use { SitePackageFormat.size(it, packageLimits.maxFileBytes) }
                } catch (e: SitePackageException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    throw SitePackageException(SiteImportError.READ_FAILED)
                }
                val input = try {
                    file.open()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    throw SitePackageException(SiteImportError.READ_FAILED)
                }
                // The outer use closes the file even when the reader refuses the header.
                input.use {
                    SitePackageReader(it, key, packageLimits).use { reader ->
                        importPackage(reader, size, replaceNewerCopy)
                    }
                }
            }
        } catch (e: SitePackageException) {
            SiteImportResult.Refused(e.error)
        } catch (e: OutOfSpace) {
            SiteImportResult.NotEnoughSpace(e.needed, e.free ?: 0, freeSpaceKnown = e.free != null)
        } catch (_: FieldError.Server) {
            SiteImportResult.Refused(SiteImportError.INVALID_DATA) // the mapping refused a value (Geometry, links)
        } catch (_: IllegalArgumentException) {
            SiteImportResult.Refused(SiteImportError.INVALID_DATA)
        }
    }

    private suspend fun importPackage(reader: SitePackageReader, fileBytes: Long, replaceNewerCopy: Boolean): SiteImportResult {
        val header = reader.header
        val siteId = header.siteId
        val instance = runCatching { NetBoxClient.normalizeUrl(header.instanceUrl) }.getOrNull()
        if (instance != client.serverUrl) throw SitePackageException(SiteImportError.OTHER_INSTANCE)
        if (expiryClock() >= header.expiresAtMillis) throw SitePackageException(SiteImportError.EXPIRED)

        return downloadLock.withLock {
            val copy = _downloads.value[siteId]
            if (copy != null && copy.syncedAtMillis > header.exportedAtMillis && !replaceNewerCopy) {
                return@withLock SiteImportResult.OlderThanCopy(siteId, header.siteName, header.exportedAtMillis, copy.syncedAtMillis)
            }
            // The body is compressed: its rows and images take a few times the file's size. The same
            // rule as a download (twice that, plus the reserve), checked again as rows are written.
            val estimated = runCatching { Math.multiplyExact(fileBytes, PACKAGE_EXPANSION) }.getOrDefault(Long.MAX_VALUE)
            val free = runCatching { store.freeBytes() }.getOrNull()
            if (!DownloadSpace.fits(estimated, free)) throw OutOfSpace(DownloadSpace.requiredFreeBytes(estimated), free)
            reconcileImages(strict = true)

            val staging = store.stageSite(siteId)
            val written = mutableListOf<String>()
            val snapshot = try {
                readPackage(reader, siteId, staging, written)
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    runCatching { staging.abort() }
                    planImages?.delete(written)
                }
                throw e
            }
            publish(siteId, staging, snapshot, written)
            SiteImportResult.Imported(siteId, header.siteName, header.exportedAtMillis, header.exportedBy)
        }
    }

    /** Streams the records into [staging]; returns the light snapshot once the package is complete. */
    private suspend fun readPackage(reader: SitePackageReader, siteId: Long, staging: SiteStaging, written: MutableList<String>): SiteSnapshot {
        var siteDto: SiteDto? = null
        val locationDtos = mutableListOf<LocationDto>()
        val rackDtos = mutableListOf<RackDto>()
        val heights = HashMap<Long, Double>()
        val deviceDtos = mutableListOf<DeviceDto>()
        val planDtos = mutableListOf<FloorPlanDto>()
        val tileDtos = mutableListOf<TileDto>()
        val backgrounds = HashMap<Long, String>()

        // Light objects (site to devices) are kept in memory, as in a download; they are mapped when
        // the first port arrives, since ports, cables and IPs are filtered by the copy's devices.
        var light: Triple<List<SiteLocation>, List<Rack>, List<Device>>? = null
        fun light() = light ?: run {
            val locations = siteLocations(siteId, locationDtos)
            val locationIds = locations.map { it.id }.toSet()
            Triple(locations, siteRacks(siteId, rackDtos, locationIds), siteDevices(siteId, deviceDtos, locationIds, heights::get))
                .also { light = it }
        }
        val deviceIds by lazy { light().third.map { it.id }.toSet() }

        val portIndex = IntArray(PortKind.entries.size)
        var batchType: String? = null
        val batch = mutableListOf<JsonObject>()
        var sinceCheck = 0

        suspend fun flush() {
            val type = batchType ?: return
            val rows = batch.toList()
            batch.clear()
            when (type) {
                "interface", "front_port", "rear_port" -> {
                    val kind = when (type) {
                        "interface" -> PortKind.INTERFACE
                        "front_port" -> PortKind.FRONT_PORT
                        else -> PortKind.REAR_PORT
                    }
                    val page = rows.map { decodeOrServer(PortDto.serializer(), it) }
                    portIndex[kind.ordinal] = stagePorts(staging, kind, page, deviceIds, portIndex[kind.ordinal])
                }
                "cable" -> stageCables(staging, rows.map { decodeOrServer(FullCableDto.serializer(), it) })
                "ip_address" -> staging.addIpAddresses(siteIpRows(rows.map { decodeOrServer(IpAddressDto.serializer(), it) }, deviceIds))
            }
            ensureReserve()
        }

        while (true) {
            currentCoroutineContext().ensureActive()
            val record = reader.next()
            if (record is SitePackageRecord.Object && record.type != batchType) {
                flush()
                batchType = record.type
            } else if (record !is SitePackageRecord.Object) {
                flush()
                batchType = null
            }
            when (record) {
                null -> break
                is SitePackageRecord.Background -> {
                    if (record.floorPlanId !in planDtos.map { it.id } || record.floorPlanId in backgrounds) {
                        throw SitePackageException(SiteImportError.INVALID_DATA)
                    }
                    val files = planImages ?: continue
                    // As a download: a background that is not an accepted image is left out (the map draws its grid).
                    val type = PlanImageType.fromMimeType(record.contentType)?.takeIf { it.matches(record.bytes) } ?: continue
                    if (record.bytes.size > maxImageBytes || !PlanImageLimits.accepts(type, record.bytes)) continue
                    ensureRoomFor(files.storedSize(record.bytes.size.toLong()))
                    backgrounds[record.floorPlanId] = files.save(siteId, record.floorPlanId, type, record.bytes).also { written += it }
                }
                is SitePackageRecord.Object -> {
                    val obj = record.obj
                    when (record.type) {
                        "site" -> {
                            if (siteDto != null) throw SitePackageException(SiteImportError.INVALID_DATA)
                            siteDto = decodeOrServer(SiteDto.serializer(), obj)
                        }
                        "location" -> locationDtos += decodeOrServer(LocationDto.serializer(), obj)
                        "rack" -> rackDtos += decodeOrServer(RackDto.serializer(), obj)
                        "device_type" -> decodeOrServer(DeviceTypeDto.serializer(), obj).let { heights[it.id] = it.uHeight }
                        "device" -> deviceDtos += decodeOrServer(DeviceDto.serializer(), obj)
                        "floorplan" -> planDtos += decodeOrServer(FloorPlanDto.serializer(), obj)
                        "floorplan_tile" -> tileDtos += decodeOrServer(TileDto.serializer(), obj)
                        else -> {
                            batch += obj
                            if (batch.size >= downloadPageSize) flush()
                        }
                    }
                    if (++sinceCheck >= downloadPageSize) {
                        sinceCheck = 0
                        ensureReserve()
                    }
                }
            }
        }

        val site = siteDto?.takeIf { it.id == siteId } ?: throw SitePackageException(SiteImportError.INVALID_DATA)
        val (locations, racks, devices) = light()
        val plans = planDtos.filter { it.site.id == siteId }.distinctBy { it.id }.map { dto ->
            floorPlan(dto).copy(background = backgrounds[dto.id]?.let { PlanBackground.Image(it) })
        }
        val planIds = plans.map { it.id }.toSet()
        val tiles = tileDtos.distinctBy { it.id }.map(::tile).filter { it.floorPlanId in planIds }
        val files = backgrounds.filterKeys { it in planIds }
        return validated(
            SiteSnapshot(
                site(site), reader.header.exportedAtMillis, devices, emptyMap(), racks, plans, tiles, files, locations,
                importOrigin = SiteImportOrigin(clock(), reader.header.exportedBy, reader.header.expiresAtMillis),
            ),
        )
    }

    /* ---------- work list (local only) ---------- */

    override fun addToWorkList(item: DeviceListItem) = work.add(item)

    override fun setChecked(deviceId: Long, checked: Boolean) = work.setChecked(deviceId, checked)

    override fun removeFromWorkList(deviceId: Long): Pair<Int, WorkItem>? = work.remove(deviceId)

    override fun restoreWorkItem(index: Int, item: WorkItem) = work.restore(index, item)

    /* ---------- offline: one saved site at a time ---------- */

    /**
     * Offline detail from the device's site copy. Ports come from the copy's connections; a copy
     * saved before full downloads has none, and the screen then asks for NetBox (interfaces null).
     */
    private suspend fun offlineDeviceDetail(deviceId: Long): DeviceDetail? {
        val siteId = store.siteOf(StoredObject.DEVICE, deviceId) ?: return null
        val index = offlineIndex(siteId) ?: return null
        val ports = if (store.hasConnections(siteId)) store.devicePorts(siteId, deviceId).map { it.toInterface() } else null
        return index.deviceDetail(deviceId, interfaces = ports)
    }

    /** Offline trace through the saved copy that has the port (the most recently synced one). */
    private suspend fun offlineTrace(portId: Long, kind: PortKind): List<TraceStep> {
        val sites = store.downloads().sortedWith(compareByDescending<SiteDownload> { it.syncedAtMillis }.thenByDescending { it.siteId })
        for (d in sites) {
            if (!store.hasConnections(d.siteId) || store.port(d.siteId, kind, portId) == null) continue
            val index = offlineIndex(d.siteId) ?: continue
            return OfflineTrace(store, d.siteId) { id -> index.listItems(listOf(id)).firstOrNull()?.let { it.device to it.rackName } }
                .trace(kind, portId)
        }
        throw FieldError.Offline // no saved copy has this port: the path needs NetBox
    }

    private suspend fun offlineIndexOf(kind: StoredObject, id: Long): SnapshotIndex? =
        store.siteOf(kind, id)?.let { offlineIndex(it) }

    private suspend fun offlineIndex(siteId: Long): SnapshotIndex? = offlineLock.withLock {
        offlineCache[siteId]?.let { return@withLock it }
        val snapshot = store.site(siteId) ?: return@withLock null
        SnapshotIndex(listOf(snapshot)).also { index ->
            offlineCache[siteId] = index
            while (offlineCache.size > OFFLINE_CACHE_SITES) offlineCache.remove(offlineCache.keys.first())
        }
    }

    /* ---------- HTTP helpers ---------- */

    private suspend fun <T> getObject(path: String, serializer: kotlinx.serialization.KSerializer<T>): T =
        decodeOrServer(serializer, client.getJson(path))

    /** Runs one operation under its own [FetchBudget]; a nested call keeps the outer budget. */
    private suspend fun <T> metered(limits: FetchLimits, block: suspend () -> T): T {
        if (currentCoroutineContext()[FetchBudget] != null) return block()
        return try {
            withContext(FetchBudget(limits, clock)) { block() }
        } catch (_: BudgetExceeded) {
            throw FieldError.Server()
        }
    }

    /** One page. More results than asked for, or a negative count, is an unreadable answer. */
    private suspend fun page(path: String, params: List<Pair<String, String>>, limit: Int, offset: Int): PageDto {
        val page = decodeOrServer(PageDto.serializer(), client.getJson(path, params + listOf("limit" to "$limit", "offset" to "$offset")))
        if (page.count < 0 || page.results.size > limit) throw FieldError.Server()
        currentCoroutineContext()[FetchBudget]?.addItems(page.results.size) // before anything is decoded or kept
        return page
    }

    /** Every page of a list endpoint, by `limit`/`offset` on our own base URL (never the `next` link). */
    private suspend fun <T> all(
        path: String,
        params: List<Pair<String, String>>,
        serializer: kotlinx.serialization.KSerializer<T>,
        maxItems: Int = MAX_LIST_ITEMS,
        pageSize: Int = this.pageSize,
    ): List<T> {
        val out = mutableListOf<T>()
        var offset = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = page(path, params, pageSize, offset)
            val room = maxItems - out.size
            if (page.results.size > room) {
                // Checked before mapping, the last page included. A capped search keeps what fits;
                // a full list (download) is refused rather than saved half-read.
                if (maxItems == MAX_LIST_ITEMS) throw FieldError.Server()
                page.results.take(room).mapTo(out) { decodeOrServer(serializer, it) }
                break
            }
            page.results.mapTo(out) { decodeOrServer(serializer, it) }
            offset += page.results.size
            if (page.results.isEmpty() || offset >= page.count) break
        }
        return out
    }

    private suspend fun devicesById(ids: List<Long>, params: List<Pair<String, String>>): List<DeviceDto> =
        ids.chunked(IDS_PER_REQUEST).flatMap { chunk ->
            all("dcim/devices/", chunk.map { "id" to it.toString() } + params + NO_CONFIG_CONTEXT, DeviceDto.serializer())
        }.distinctBy { it.id }

    /** netbox-map is optional: a 404 on its list endpoints means it is not installed. */
    private suspend fun <T> plugin(block: suspend () -> List<T>): List<T> = try {
        block().also { _mapPlugin.value = true }
    } catch (_: FieldError.NotFound) {
        _mapPlugin.value = false
        emptyList()
    }

    private suspend fun plansAndTiles(siteId: Long): Pair<List<FloorPlan>, List<FloorPlanTile>> {
        val plans = plugin {
            all("plugins/map/floorplans/", listOf("site_id" to siteId.toString()), FloorPlanDto.serializer())
                .filter { it.site.id == siteId }.map(::floorPlan)
        }
        if (plans.isEmpty()) return plans to emptyList()
        val planIds = plans.map { it.id }.toSet()
        return plans to plugin { tilesOf(planIds.toList()) }.filter { it.floorPlanId in planIds }
    }

    private suspend fun tilesOf(planIds: List<Long>): List<FloorPlanTile> = planIds.chunked(IDS_PER_REQUEST).flatMap { chunk ->
        all("plugins/map/floorplan-tiles/", chunk.map { "floorplan_id" to it.toString() }, TileDto.serializer())
    }.distinctBy { it.id }.map(::tile)

    /* ---------- mapping ---------- */

    private fun filterParams(f: DeviceFilters) = listOfNotNull(
        f.roleId?.let { "role_id" to it.toString() },
        f.siteId?.let { "site_id" to it.toString() },
    )

    private fun site(s: SiteDto) = Site(
        id = s.id,
        name = s.name,
        area = listOf(s.description, s.physicalAddress, s.facility).firstOrNull { !it.isNullOrBlank() }.orEmpty(),
    )

    /** Heights and sizes outside [Geometry] are refused here, so they never reach a screen or the store. */
    private fun rack(r: RackDto): Rack {
        val units = ceil(r.uHeight).toInt() // saturates for huge values
        if (!Geometry.rackUnitsOk(units)) throw FieldError.Server()
        return Rack(r.id, r.name, r.site.id, units)
    }

    /** Maps devices, reading the heights of device types not seen yet (`dcim/device-types/?id=`). */
    private suspend fun devices(dtos: List<DeviceDto>): List<Device> {
        loadTypeHeights(dtos)
        return mapDevices(dtos, typeHeights::get)
    }

    private suspend fun loadTypeHeights(dtos: List<DeviceDto>) {
        val missing = dtos.mapNotNull { it.deviceType?.id }.distinct().filter { !typeHeights.containsKey(it) }
        missing.chunked(IDS_PER_REQUEST).forEach { chunk ->
            all("dcim/device-types/", chunk.map { "id" to it.toString() }, DeviceTypeDto.serializer())
                .forEach { typeHeights[it.id] = it.uHeight }
        }
    }

    /** Devices from their API objects; [heightOf] gives a device type's height in U (unknown: 1). */
    private fun mapDevices(dtos: List<DeviceDto>, heightOf: (Long) -> Double?): List<Device> =
        dtos.distinctBy { it.id }.map { d ->
            val position = d.position?.let { floor(it).toInt() }
            val height = ceil(d.deviceType?.id?.let(heightOf) ?: 1.0).toInt()
            if (!Geometry.deviceOk(position, height.coerceAtLeast(if (position != null) 1 else 0))) throw FieldError.Server()
            Device(
                id = d.id,
                name = d.label,
                role = d.role?.let { DeviceRole(it.id, it.slug.orEmpty(), it.label) } ?: UNKNOWN_ROLE,
                siteId = d.site.id,
                rackId = d.rack?.id,
                position = position,
                // 0U devices (PDUs, cable managers) still need a row when mounted at a position.
                uHeight = if (position != null) height.coerceAtLeast(1) else height,
                face = when (choiceValue(d.face)) {
                    "front" -> RackFace.FRONT
                    "rear" -> RackFace.REAR
                    else -> null // not documented in NetBox: the screen says so
                },
                primaryIp = d.primaryIp?.address?.let(::hostOf),
                assetTag = d.assetTag?.takeIf { it.isNotBlank() },
            )
        }

    /** Online list rows. The own-tile plan name needs the plugin's tiles, so it is left out here. */
    private suspend fun listItems(dtos: List<DeviceDto>): List<DeviceListItem> {
        val byId = dtos.associateBy { it.id }
        return devices(dtos).map { d ->
            val dto = byId.getValue(d.id)
            DeviceListItem(d, siteName = dto.site.label, rackName = dto.rack?.label, floorPlanName = null)
        }
    }

    private fun floorPlan(p: FloorPlanDto): FloorPlan {
        // 0 is kept (the screen says "no size"); beyond netbox-map's own limits is refused.
        if (p.gridWidth !in 0..Geometry.MAX_GRID_CELLS || p.gridHeight !in 0..Geometry.MAX_GRID_CELLS || p.tileSize !in 0..Geometry.MAX_TILE_PX) {
            throw FieldError.Server()
        }
        return floorPlanOf(p)
    }

    private fun floorPlanOf(p: FloorPlanDto) = FloorPlan(
        id = p.id,
        siteId = p.site.id,
        locationName = p.location?.label,
        name = p.name,
        gridWidth = p.gridWidth,
        gridHeight = p.gridHeight,
        tileSize = p.tileSize,
        background = p.backgroundImage?.takeIf { it.isNotBlank() }?.let(::imageUrl)?.let { PlanBackground.Image(it) },
    )

    /** Background URLs are only kept on the NetBox host itself, over HTTPS. */
    private fun imageUrl(source: String): String? {
        val base = client.serverUrl.toHttpUrl()
        val url = base.resolve(source) ?: return null
        return if (url.isHttps && url.host == base.host && url.port == base.port) url.toString() else null
    }

    private fun tile(t: TileDto): FloorPlanTile {
        val assigned = t.assignedObject
        val target = when (t.assignedObjectType) {
            "dcim.rack" -> t.assignedObjectId?.let { TileTarget.RackTarget(it) }
            "dcim.device" -> t.assignedObjectId?.let { TileTarget.DeviceTarget(it) }
            "dcim.frontport" -> assigned?.device?.id?.let { TileTarget.FrontPortTarget(it, assigned.label) }
            else -> null
        }
        val tile = FloorPlanTile(
            id = t.id,
            floorPlanId = t.floorplan.id,
            type = TileType.fromSlug(t.tileType.orEmpty()),
            x = t.x,
            y = t.y,
            width = t.width,
            height = t.height,
            label = t.label.orEmpty(),
            status = when (choiceValue(t.status)) {
                "planned" -> TileStatus.PLANNED
                "decommissioned", "decommissioning", "retired" -> TileStatus.DECOMMISSIONED
                else -> TileStatus.ACTIVE
            },
            orientation = t.orientation,
            target = target,
            assignedDisplay = when {
                assigned == null -> null
                t.assignedObjectType == "dcim.frontport" -> portLabel(assigned)
                else -> assigned.display ?: assigned.name
            },
            linkedFloorPlanId = t.linkedFloorPlan?.id,
            utilization = t.utilization,
        )
        if (!Geometry.tileOk(tile)) throw FieldError.Server()
        return tile
    }

    companion object {
        private const val MAX_PHOTO_DOWNLOAD_BYTES = 10 * 1024 * 1024L
        const val DEFAULT_PAGE_SIZE = 100
        /** On-demand pings running at once in one session. */
        const val MAX_PINGS_IN_FLIGHT = 2
        /** Trace segments accepted (a real path has a handful; NetBox itself caps loops). */
        private const val MAX_TRACE_SEGMENTS = 128
        /** Total text of one trace (port names and cable labels). */
        private const val MAX_TRACE_TEXT_CHARS = 16_384
        /** Largest plan background accepted (a blueprint scan is usually 1–5 MB). */
        const val DEFAULT_MAX_IMAGE_BYTES = 10L * 1024 * 1024
        /** NetBox's default MAX_PAGE_SIZE; a server set lower answers shorter pages, which is fine. */
        const val MAX_PAGE_SIZE = 1000
        /** Ids per `?id=` request, so URLs stay short. */
        private const val IDS_PER_REQUEST = 50
        /** A list longer than this is refused rather than saved half-read. */
        private const val MAX_LIST_ITEMS = 100_000
        /** IP matches considered per search (a short prefix like "10." matches a lot). */
        private const val IP_MATCH_LIMIT = 500
        private const val IP_CACHE_MILLIS = 60_000L
        private const val OFFLINE_CACHE_SITES = 2
        private val ORDER_BY_NAME = listOf("ordering" to "name")
        const val DEFAULT_PAGE_PAUSE_MILLIS = 150L

        /*
         * NetBox 4.x `?fields=` (netbox/api/viewsets: requested_fields): each list sends only what
         * the copy keeps. Unknown names are ignored by NetBox, so an older field set never fails.
         */
        internal const val LOCATION_FIELDS = "id,name,site,parent"
        internal const val RACK_FIELDS = "id,name,site,u_height,location"
        internal const val DEVICE_FIELDS = "id,name,display,role,device_type,site,rack,position,face,primary_ip,asset_tag,location"
        internal const val PORT_FIELDS = "id,name,device,cable,cable_end,link_peers,link_peers_type"
        internal const val CABLE_FIELDS = "id,label,type,color,length,length_unit,description,a_terminations,b_terminations"
        internal const val IP_FIELDS = "id,address,vrf,dns_name,assigned_object_type,assigned_object_id,assigned_object"

        internal fun portFields(kind: PortKind) = when (kind) {
            PortKind.INTERFACE -> "$PORT_FIELDS,connected_endpoints"
            PortKind.FRONT_PORT -> "$PORT_FIELDS,rear_ports"
            PortKind.REAR_PORT -> PORT_FIELDS
        }

        private fun fields(names: String) = listOf("fields" to names)

        /** Longest free text kept per field (names, labels, descriptions, DNS names): longer is cut. */
        const val MAX_TEXT_CHARS = 1024
        private const val MAX_ADDRESS_CHARS = 64
        /** Space a package's rows and images take on the phone, per byte of the (compressed) file. */
        private const val PACKAGE_EXPANSION = 4L

        internal fun clip(text: String, max: Int = MAX_TEXT_CHARS) = if (text.length <= max) text else text.take(max)

        /** NetBox 4.x `?fields=`: only what the catalog shows. */
        private const val CATALOG_FIELDS = "id,name,description,facility,physical_address,region,group"
        /** Device lists embed the rendered config context unless excluded; the app never needs it. */
        private val NO_CONFIG_CONTEXT = listOf("exclude" to "config_context")
        private val UNKNOWN_ROLE = DeviceRole(0, "", "No role")

        /** `192.0.2.1/24` → `192.0.2.1`. */
        internal fun hostOf(address: String) = address.substringBefore('/')

    }
}
