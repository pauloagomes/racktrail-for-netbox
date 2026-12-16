package br.com.fieldcompanion.data.local

import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.DownloadedSite
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.Page
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteDownload
import br.com.fieldcompanion.data.model.WorkItem
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** [LocalStore] kept in memory. For tests and previews; nothing survives the process. */
class InMemoryLocalStore : LocalStore {

    private val mutex = Mutex()
    private var work: List<WorkItem> = emptyList()
    private var sites: Map<Long, SiteSnapshot> = emptyMap()
    private var connections: Map<Long, SiteConnectionRows> = emptyMap()

    override suspend fun workList(): List<WorkItem> = mutex.withLock { work }

    override suspend fun saveWorkList(items: List<WorkItem>) = mutex.withLock { work = items.toList() }

    override suspend fun downloads(): List<SiteDownload> = mutex.withLock { sites.values.map { it.download }.sortedBy { it.siteId } }

    override suspend fun site(siteId: Long): SiteSnapshot? = mutex.withLock { sites[siteId] }

    override suspend fun sites(): List<Site> = mutex.withLock { sites.values.map { it.site }.sortedBy { it.id } }

    override suspend fun deviceRoles(): List<DeviceRole> = mutex.withLock {
        sites.values.flatMap { s -> s.devices.map { it.role } }.distinctBy { it.id }
            .sortedWith(compareBy({ it.name }, { it.id }))
    }

    /** One plan per id: where two copies have it, the most recently synced (like [siteOf]). */
    override suspend fun floorPlans(): List<FloorPlan> = mutex.withLock { SnapshotIndex(sites.values).floorPlans() }

    override suspend fun backgroundFiles(): Set<String> = mutex.withLock { sites.values.flatMap { it.backgroundFiles.values }.toSet() }

    override suspend fun siteOf(kind: StoredObject, id: Long): Long? = mutex.withLock {
        // A device that moved site can be in two copies: the most recently synced one answers.
        sites.values.sortedWith(compareByDescending<SiteSnapshot> { it.syncedAtMillis }.thenByDescending { it.site.id }).firstOrNull { s ->
            when (kind) {
                StoredObject.DEVICE -> s.devices.any { it.id == id }
                StoredObject.RACK -> s.racks.any { it.id == id }
                StoredObject.FLOOR_PLAN -> s.floorPlans.any { it.id == id }
            }
        }?.site?.id
    }

    override suspend fun replaceSite(snapshot: SiteSnapshot) {
        snapshot.validate() // before touching the old copy
        val clean = snapshot.normalized()
        mutex.withLock {
            sites = sites + (clean.site.id to clean)
            connections = connections - clean.site.id // a copy without connections
        }
    }

    override suspend fun removeSite(siteId: Long) = mutex.withLock {
        sites = sites - siteId
        connections = connections - siteId
    }

    /** Memory has no disk limit: downloads into it are never refused for space. */
    override suspend fun freeBytes(): Long = Long.MAX_VALUE

    override suspend fun stageSite(siteId: Long): SiteStaging = object : SiteStaging {
        private val rows = SiteConnectionRows()
        private var closed = false

        private fun open() = check(!closed) { "Staging of site $siteId is closed" }

        override suspend fun addPorts(rows: List<StoredPort>) { open(); this.rows.ports += rows }

        override suspend fun addCables(cables: List<StoredCable>, terminations: List<CableTermination>) {
            open(); rows.cables += cables; rows.terminations += terminations
        }

        override suspend fun addPortMappings(rows: List<PortMapping>) { open(); this.rows.mappings += rows }

        override suspend fun addIpAddresses(rows: List<SiteIpAddress>) { open(); this.rows.addresses += rows }

        override suspend fun commit(snapshot: SiteSnapshot) {
            open()
            require(snapshot.site.id == siteId) { "Snapshot of another site" }
            // Search IPs come from the staged IPs too (the download doesn't keep them in memory).
            val withIps = snapshot.copy(
                searchIps = (snapshot.searchIps.keys + rows.addresses.map { it.deviceId }).associateWith { id ->
                    snapshot.searchIps[id].orEmpty() + rows.addresses.filter { it.deviceId == id }.map { it.address.substringBefore('/') }
                },
            )
            withIps.validate()
            rows.validate(withIps)
            val clean = withIps.normalized()
            closed = true
            mutex.withLock {
                sites = sites + (siteId to clean)
                connections = connections + (siteId to rows)
            }
        }

        override suspend fun abort() { closed = true }
    }

    private suspend fun <T> conn(siteId: Long, read: SiteConnectionRows.() -> T): T? = mutex.withLock { connections[siteId]?.read() }

    override suspend fun devicePorts(siteId: Long, deviceId: Long): List<StoredPort> =
        conn(siteId) { ports.filter { it.deviceId == deviceId }.sortedWith(PORT_ORDER) }.orEmpty()

    override suspend fun port(siteId: Long, kind: PortKind, id: Long): StoredPort? =
        conn(siteId) { ports.firstOrNull { it.kind == kind && it.id == id } }

    override suspend fun cable(siteId: Long, cableId: Long): StoredCable? = conn(siteId) { cables.firstOrNull { it.id == cableId } }

    override suspend fun terminations(siteId: Long, cableId: Long): List<CableTermination> =
        conn(siteId) { terminations.filter { it.cableId == cableId }.sortedWith(compareBy({ it.end }, { it.objectId })) }.orEmpty()

    override suspend fun mappingsOfFront(siteId: Long, frontPortId: Long): List<PortMapping> =
        conn(siteId) { mappings.filter { it.frontPortId == frontPortId }.sortedBy { it.frontPosition } }.orEmpty()

    override suspend fun mappingsOfRear(siteId: Long, rearPortId: Long): List<PortMapping> =
        conn(siteId) { mappings.filter { it.rearPortId == rearPortId }.sortedBy { it.rearPosition } }.orEmpty()

    override suspend fun deviceAddresses(siteId: Long, deviceId: Long): List<SiteIpAddress> =
        conn(siteId) { addresses.filter { it.deviceId == deviceId }.sortedBy { it.id } }.orEmpty()

    override suspend fun hasConnections(siteId: Long): Boolean = mutex.withLock { siteId in connections }

    /** In memory there is no file: the size is left unknown. */
    override suspend fun downloadedSites(): List<DownloadedSite> = mutex.withLock {
        sites.values.map { snapshot ->
            val c = connections[snapshot.site.id]
            DownloadedSite(
                snapshot.site, snapshot.syncedAtMillis, sizeBytes = null,
                counts = c?.countsOn(snapshot.counts) ?: snapshot.counts, fullCopy = c != null,
                importOrigin = snapshot.importOrigin,
            )
        }
            .sortedWith(compareBy({ it.site.name }, { it.siteId }))
    }

    override suspend fun searchDevices(query: String, filters: DeviceFilters, limit: Int, offset: Int): Page<DeviceListItem> {
        val index = mutex.withLock { SnapshotIndex(sites.values) }
        return index.search(query, filters, limit, offset)
    }

    override suspend fun clearAll() = mutex.withLock {
        work = emptyList()
        sites = emptyMap()
        connections = emptyMap()
    }
}

/** Interfaces, then front ports, then rear ports, each in NetBox order. */
internal val PORT_ORDER = compareBy<StoredPort>({ it.kind.ordinal }, { it.sortIndex }, { it.id })

/** One site's connection rows in memory (tests and previews). */
internal class SiteConnectionRows {
    val ports = mutableListOf<StoredPort>()
    val cables = mutableListOf<StoredCable>()
    val terminations = mutableListOf<CableTermination>()
    val mappings = mutableListOf<PortMapping>()
    val addresses = mutableListOf<SiteIpAddress>()

    fun validate(snapshot: SiteSnapshot) = validateConnections(snapshot, ports, mappings, addresses)

    fun countsOn(base: br.com.fieldcompanion.data.model.SiteCounts) = base.copy(
        interfaces = ports.count { it.kind == PortKind.INTERFACE },
        frontPorts = ports.count { it.kind == PortKind.FRONT_PORT },
        rearPorts = ports.count { it.kind == PortKind.REAR_PORT },
        cables = cables.distinctBy { it.id }.size,
        ipAddresses = addresses.distinctBy { it.id }.size,
    )
}

/**
 * The checks every store runs on commit: ports and IPs belong to devices of the copy, ports are
 * unique per kind, and mappings join a front and a rear port of the copy. Cables and terminations
 * may reach other sites, so they are not checked against the copy.
 */
fun validateConnections(
    snapshot: SiteSnapshot,
    ports: Collection<StoredPort>,
    mappings: Collection<PortMapping>,
    addresses: Collection<SiteIpAddress>,
) {
    val deviceIds = snapshot.devices.map { it.id }.toSet()
    fun fail(what: String): Nothing = throw InconsistentSiteCopy("$what in site ${snapshot.site.id}")
    if (ports.any { it.deviceId !in deviceIds }) fail("Port of a device missing from the copy")
    if (ports.size != ports.map { it.kind to it.id }.toSet().size) fail("Duplicate port ids")
    val fronts = ports.filter { it.kind == PortKind.FRONT_PORT }.map { it.id }.toSet()
    val rears = ports.filter { it.kind == PortKind.REAR_PORT }.map { it.id }.toSet()
    if (mappings.any { it.frontPortId !in fronts || it.rearPortId !in rears }) fail("Port mapping to a port missing from the copy")
    if (addresses.any { it.deviceId !in deviceIds }) fail("IP of a device missing from the copy")
    if (addresses.size != addresses.map { it.id }.toSet().size) fail("Duplicate IP ids")
}
