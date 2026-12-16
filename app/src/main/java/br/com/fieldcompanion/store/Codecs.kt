package br.com.fieldcompanion.store

import br.com.fieldcompanion.data.local.CableTermination
import br.com.fieldcompanion.data.local.PortMapping
import br.com.fieldcompanion.data.local.SiteIpAddress
import br.com.fieldcompanion.data.local.SiteLocation
import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.local.StoredCable
import br.com.fieldcompanion.data.local.StoredPort
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.FloorPlanTile
import br.com.fieldcompanion.data.model.PlanBackground
import br.com.fieldcompanion.data.model.Rack
import br.com.fieldcompanion.data.model.RackFace
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteImportOrigin
import br.com.fieldcompanion.data.model.TileStatus
import br.com.fieldcompanion.data.model.TileTarget
import br.com.fieldcompanion.data.model.TileType
import br.com.fieldcompanion.data.model.WorkItem
import br.com.fieldcompanion.data.model.WorkItemSnapshot

/** Model ↔ row mapping for [RoomLocalStore]. No JSON library: the few nested values are encoded here. */
internal object Codecs {

    /* ---------- work list ---------- */

    fun toRow(item: WorkItem, order: Int) = WorkItemEntity(
        deviceId = item.deviceId, sortOrder = order, checked = item.checked,
        deviceName = item.snapshot.deviceName, siteId = item.snapshot.siteId, siteName = item.snapshot.siteName,
        rackName = item.snapshot.rackName, rackPosition = item.snapshot.position, uHeight = item.snapshot.uHeight,
    )

    fun fromRow(row: WorkItemEntity) = WorkItem(
        row.deviceId, row.checked,
        WorkItemSnapshot(row.deviceName, row.siteId, row.siteName, row.rackName, row.rackPosition, row.uHeight),
    )

    /* ---------- sites ---------- */

    fun toRows(s: SiteSnapshot): SiteRows {
        val siteId = s.site.id
        return SiteRows(
            site = SiteEntity(
                siteId, s.site.name, s.site.area, s.syncedAtMillis,
                importedAtMillis = s.importOrigin?.importedAtMillis, exportedBy = s.importOrigin?.exportedBy,
                packageExpiresAtMillis = s.importOrigin?.expiresAtMillis,
            ),
            devices = s.devices.map { d ->
                DeviceEntity(
                    d.id, siteId, d.name, d.role.id, d.role.slug, d.role.name, d.rackId, d.position, d.uHeight,
                    d.face?.name, d.primaryIp, d.assetTag, d.locationId,
                )
            },
            ips = s.searchIps.flatMap { (deviceId, ips) -> ips.distinct().map { DeviceIpEntity(deviceId, it, siteId) } },
            racks = s.racks.map { RackEntity(it.id, siteId, it.name, it.uHeight, it.locationId) },
            locations = s.locations.map { LocationEntity(it.id, siteId, it.name, it.parentId) },
            floorPlans = s.floorPlans.map { p ->
                val (kind, value) = when (val b = p.background) {
                    is PlanBackground.Image -> "image" to b.source
                    is PlanBackground.Sketch -> "sketch" to encodeRooms(b.rooms)
                    null -> null to null
                }
                FloorPlanEntity(p.id, siteId, p.locationName, p.name, p.gridWidth, p.gridHeight, p.tileSize, kind, value, s.backgroundFiles[p.id])
            },
            tiles = s.tiles.map { t ->
                val (kind, id, port) = when (val tg = t.target) {
                    is TileTarget.RackTarget -> Triple("rack", tg.rackId, null)
                    is TileTarget.DeviceTarget -> Triple("device", tg.deviceId, null)
                    is TileTarget.FrontPortTarget -> Triple("front_port", tg.deviceId, tg.portName)
                    null -> Triple(null, null, null)
                }
                TileEntity(
                    t.id, siteId, t.floorPlanId, t.type.name, t.x, t.y, t.width, t.height, t.label, t.status.name,
                    t.orientation, kind, id, port, t.assignedDisplay, t.linkedFloorPlanId, t.utilization,
                )
            },
        )
    }

    fun fromRows(r: SiteRows): SiteSnapshot = SiteSnapshot(
        site = Site(r.site.id, r.site.name, r.site.area),
        syncedAtMillis = r.site.syncedAtMillis,
        devices = r.devices.map(::device),
        searchIps = r.ips.groupBy({ it.deviceId }, { it.ip }),
        racks = r.racks.map { Rack(it.id, it.name, it.siteId, it.uHeight, it.locationId) },
        floorPlans = r.floorPlans.map(::floorPlan),
        tiles = r.tiles.map(::tile),
        backgroundFiles = r.floorPlans.mapNotNull { p -> p.backgroundFile?.let { p.id to it } }.toMap(),
        locations = r.locations.map { SiteLocation(it.id, it.name, it.parentId) },
        importOrigin = r.site.importOrigin(),
    ).normalized()

    /** The three columns are written together; a row missing one of them is not an imported copy. */
    fun SiteEntity.importOrigin(): SiteImportOrigin? {
        val at = importedAtMillis ?: return null
        return SiteImportOrigin(at, exportedBy ?: return null, packageExpiresAtMillis ?: return null)
    }

    fun device(e: DeviceEntity) = Device(
        id = e.id, name = e.name, role = DeviceRole(e.roleId, e.roleSlug, e.roleName), siteId = e.siteId,
        rackId = e.rackId, position = e.position, uHeight = e.uHeight,
        face = e.face?.let { f -> RackFace.entries.firstOrNull { it.name == f } },
        primaryIp = e.primaryIp, assetTag = e.assetTag, locationId = e.locationId,
    )

    /* ---------- connections (schema 3) ---------- */

    fun port(siteId: Long, p: StoredPort) =
        PortEntity(siteId, p.kind.name, p.id, p.deviceId, p.name, p.sortIndex, p.cableId, p.cableEnd, p.peerLabel, p.viaLabel)

    fun port(e: PortEntity) = StoredPort(
        e.id, PortKind.valueOf(e.kind), e.deviceId, e.name, e.sortIndex, e.cableId, e.cableEnd, e.peerLabel, e.viaLabel,
    )

    fun cable(siteId: Long, c: StoredCable) = CableEntity(siteId, c.id, c.label, c.type, c.color, c.length, c.lengthUnit, c.description)

    fun cable(e: CableEntity) = StoredCable(e.id, e.label, e.type, e.color, e.length, e.lengthUnit, e.description)

    fun termination(siteId: Long, t: CableTermination) =
        CableTerminationEntity(siteId, t.cableId, t.end, t.kind?.name.orEmpty(), t.objectId, t.deviceId, t.deviceName, t.portName)

    fun termination(e: CableTerminationEntity) = CableTermination(
        e.cableId, e.end, PortKind.entries.firstOrNull { it.name == e.kind }, e.objectId, e.deviceId, e.deviceName, e.portName,
    )

    fun mapping(siteId: Long, m: PortMapping) = PortMappingEntity(siteId, m.frontPortId, m.frontPosition, m.rearPortId, m.rearPosition)

    fun mapping(e: PortMappingEntity) = PortMapping(e.frontPortId, e.frontPosition, e.rearPortId, e.rearPosition)

    fun address(siteId: Long, a: SiteIpAddress) =
        IpAddressEntity(siteId, a.id, a.deviceId, a.interfaceId, a.address, a.vrfId, a.vrfName, a.dnsName)

    fun address(e: IpAddressEntity) = SiteIpAddress(e.id, e.deviceId, e.interfaceId, e.address, e.vrfId, e.vrfName, e.dnsName)

    fun floorPlan(e: FloorPlanEntity) = FloorPlan(
        id = e.id, siteId = e.siteId, locationName = e.locationName, name = e.name,
        gridWidth = e.gridWidth, gridHeight = e.gridHeight, tileSize = e.tileSize,
        background = when (e.backgroundKind) {
            "image" -> PlanBackground.Image(e.backgroundValue.orEmpty())
            "sketch" -> PlanBackground.Sketch(decodeRooms(e.backgroundValue.orEmpty()))
            else -> null
        },
    )

    private fun tile(e: TileEntity) = FloorPlanTile(
        id = e.id, floorPlanId = e.floorPlanId,
        type = TileType.entries.firstOrNull { it.name == e.type } ?: TileType.OTHER,
        x = e.x, y = e.y, width = e.width, height = e.height, label = e.label,
        status = TileStatus.entries.firstOrNull { it.name == e.status } ?: TileStatus.ACTIVE,
        orientation = e.orientation,
        target = when (e.targetKind) {
            "rack" -> e.targetId?.let { TileTarget.RackTarget(it) }
            "device" -> e.targetId?.let { TileTarget.DeviceTarget(it) }
            "front_port" -> e.targetId?.let { TileTarget.FrontPortTarget(it, e.targetPort.orEmpty()) }
            else -> null
        },
        assignedDisplay = e.assignedDisplay, linkedFloorPlanId = e.linkedFloorPlanId, utilization = e.utilization,
    )

    /** List row for search results, with the names resolved from the same database. */
    fun listItem(d: DeviceEntity, siteName: String, rackName: String?, floorPlanName: String?) =
        DeviceListItem(device(d), siteName, rackName, floorPlanName)

    /* ---------- sketch rooms: one room per line, fields separated by tabs ---------- */

    fun encodeRooms(rooms: List<PlanBackground.Room>): String = rooms.joinToString("\n") { r ->
        listOf(escape(r.label), r.x, r.y, r.w, r.h, if (r.corridor) 1 else 0).joinToString("\t")
    }

    fun decodeRooms(text: String): List<PlanBackground.Room> = if (text.isEmpty()) emptyList() else text.split('\n').map { line ->
        val f = line.split('\t')
        PlanBackground.Room(unescape(f[0]), f[1].toInt(), f[2].toInt(), f[3].toInt(), f[4].toInt(), corridor = f[5] == "1")
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

    private fun unescape(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                out.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] }); i += 2
            } else { out.append(c); i++ }
        }
        return out.toString()
    }

    /** Lower-cases and escapes LIKE wildcards so `%` and `_` in a query are matched literally. */
    fun likeQuery(query: String): String =
        query.trim().lowercase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}
