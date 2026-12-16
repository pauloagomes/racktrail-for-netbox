package br.com.fieldcompanion.store

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/*
 * Tables of the encrypted local store. Everything a site needs offline carries its site_id, so a
 * site is replaced or removed with one DELETE per table inside a single transaction.
 * No foreign keys: a site is always written whole, and the work list must outlive its site (FR-13).
 * Keys are (site_id, id): each site's copy is self-contained, so a device (or rack, plan, tile) that
 * moved to another site in NetBox can be in two saved copies; reads use the most recently synced.
 */

@Entity(tableName = "work_items", primaryKeys = ["device_id"])
data class WorkItemEntity(
    @ColumnInfo(name = "device_id") val deviceId: Long,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    val checked: Boolean,
    @ColumnInfo(name = "device_name") val deviceName: String,
    @ColumnInfo(name = "site_id") val siteId: Long,
    @ColumnInfo(name = "site_name") val siteName: String,
    @ColumnInfo(name = "rack_name") val rackName: String?,
    @ColumnInfo(name = "rack_position") val rackPosition: Int?,
    @ColumnInfo(name = "u_height") val uHeight: Int,
)

@Entity(tableName = "sites", primaryKeys = ["id"])
data class SiteEntity(
    val id: Long,
    val name: String,
    val area: String,
    @ColumnInfo(name = "synced_at") val syncedAtMillis: Long,
    /** 1 when the copy has its connections (full download, schema 3); 0 for older copies. */
    @ColumnInfo(name = "full_copy", defaultValue = "0") val fullCopy: Boolean = false,
    /** Schema 4 (issue #16): when a site package was imported as this copy; null for a download. */
    @ColumnInfo(name = "imported_at") val importedAtMillis: Long? = null,
    /** The NetBox user who exported the imported package; null for a download. */
    @ColumnInfo(name = "exported_by") val exportedBy: String? = null,
    /** When the imported package expires; packages-only mode deletes the copy then. Null for a download. */
    @ColumnInfo(name = "package_expires_at") val packageExpiresAtMillis: Long? = null,
)

@Entity(
    tableName = "devices",
    primaryKeys = ["site_id", "id"],
    indices = [Index("id"), Index("site_id"), Index("name"), Index("asset_tag"), Index("primary_ip")],
)
data class DeviceEntity(
    val id: Long,
    @ColumnInfo(name = "site_id") val siteId: Long,
    val name: String,
    @ColumnInfo(name = "role_id") val roleId: Long,
    @ColumnInfo(name = "role_slug") val roleSlug: String,
    @ColumnInfo(name = "role_name") val roleName: String,
    @ColumnInfo(name = "rack_id") val rackId: Long?,
    val position: Int?,
    @ColumnInfo(name = "u_height") val uHeight: Int,
    /** RackFace name, or null when NetBox has no face. */
    val face: String?,
    @ColumnInfo(name = "primary_ip") val primaryIp: String?,
    @ColumnInfo(name = "asset_tag") val assetTag: String?,
    @ColumnInfo(name = "location_id") val locationId: Long? = null,
)

/** Extra IPs per device (NetBox ipam), searched offline. */
@Entity(tableName = "device_ips", primaryKeys = ["site_id", "device_id", "ip"], indices = [Index("site_id"), Index("ip")])
data class DeviceIpEntity(
    @ColumnInfo(name = "device_id") val deviceId: Long,
    val ip: String,
    @ColumnInfo(name = "site_id") val siteId: Long,
)

@Entity(tableName = "racks", primaryKeys = ["site_id", "id"], indices = [Index("id"), Index("site_id")])
data class RackEntity(
    val id: Long,
    @ColumnInfo(name = "site_id") val siteId: Long,
    val name: String,
    @ColumnInfo(name = "u_height") val uHeight: Int,
    @ColumnInfo(name = "location_id") val locationId: Long? = null,
)

@Entity(tableName = "floor_plans", primaryKeys = ["site_id", "id"], indices = [Index("id"), Index("site_id")])
data class FloorPlanEntity(
    val id: Long,
    @ColumnInfo(name = "site_id") val siteId: Long,
    @ColumnInfo(name = "location_name") val locationName: String?,
    val name: String,
    @ColumnInfo(name = "grid_width") val gridWidth: Int,
    @ColumnInfo(name = "grid_height") val gridHeight: Int,
    @ColumnInfo(name = "tile_size") val tileSize: Int,
    /** "image", "sketch" or null. */
    @ColumnInfo(name = "background_kind") val backgroundKind: String?,
    /** Image source, or the sketch rooms encoded by [Codecs.encodeRooms]. */
    @ColumnInfo(name = "background_value") val backgroundValue: String?,
    /** Downloaded background image in private storage (SiteSnapshot.backgroundFiles). */
    @ColumnInfo(name = "background_file") val backgroundFile: String?,
)

@Entity(tableName = "tiles", primaryKeys = ["site_id", "id"], indices = [Index("id"), Index("site_id"), Index("floor_plan_id"), Index(value = ["target_kind", "target_id"])])
data class TileEntity(
    val id: Long,
    @ColumnInfo(name = "site_id") val siteId: Long,
    @ColumnInfo(name = "floor_plan_id") val floorPlanId: Long,
    /** TileType name (enum), so OTHER and future types round-trip. */
    val type: String,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val label: String,
    val status: String,
    val orientation: Int,
    /** "rack", "device", "front_port" or null. */
    @ColumnInfo(name = "target_kind") val targetKind: String?,
    @ColumnInfo(name = "target_id") val targetId: Long?,
    @ColumnInfo(name = "target_port") val targetPort: String?,
    @ColumnInfo(name = "assigned_display") val assignedDisplay: String?,
    @ColumnInfo(name = "linked_floor_plan_id") val linkedFloorPlanId: Long?,
    val utilization: Double?,
)

/*
 * Schema 3 (issue #4): the connections of a full copy. Rows are staged under site_id = -siteId
 * while a download runs (no read asks for a negative site) and moved to the real site_id in the
 * commit transaction.
 */

@Entity(tableName = "locations", primaryKeys = ["site_id", "id"])
data class LocationEntity(
    val id: Long,
    @ColumnInfo(name = "site_id") val siteId: Long,
    val name: String,
    @ColumnInfo(name = "parent_id") val parentId: Long?,
)

@Entity(tableName = "ports", primaryKeys = ["site_id", "kind", "id"], indices = [Index(value = ["site_id", "device_id"])])
data class PortEntity(
    @ColumnInfo(name = "site_id") val siteId: Long,
    /** PortKind name. */
    val kind: String,
    val id: Long,
    @ColumnInfo(name = "device_id") val deviceId: Long,
    val name: String,
    @ColumnInfo(name = "sort_index") val sortIndex: Int,
    @ColumnInfo(name = "cable_id") val cableId: Long?,
    @ColumnInfo(name = "cable_end") val cableEnd: String?,
    @ColumnInfo(name = "peer_label") val peerLabel: String?,
    @ColumnInfo(name = "via_label") val viaLabel: String?,
)

@Entity(tableName = "cables", primaryKeys = ["site_id", "id"])
data class CableEntity(
    @ColumnInfo(name = "site_id") val siteId: Long,
    val id: Long,
    val label: String?,
    val type: String?,
    val color: String?,
    val length: Double?,
    @ColumnInfo(name = "length_unit") val lengthUnit: String?,
    val description: String?,
)

@Entity(tableName = "cable_terminations", primaryKeys = ["site_id", "cable_id", "cable_end", "term_kind", "object_id"])
data class CableTerminationEntity(
    @ColumnInfo(name = "site_id") val siteId: Long,
    @ColumnInfo(name = "cable_id") val cableId: Long,
    @ColumnInfo(name = "cable_end") val end: String,
    /** PortKind name, or "" for a termination that isn't a port. */
    @ColumnInfo(name = "term_kind") val kind: String,
    @ColumnInfo(name = "object_id") val objectId: Long,
    @ColumnInfo(name = "device_id") val deviceId: Long?,
    @ColumnInfo(name = "device_name") val deviceName: String?,
    @ColumnInfo(name = "port_name") val portName: String?,
)

@Entity(
    tableName = "port_mappings",
    primaryKeys = ["site_id", "front_port_id", "front_position", "rear_port_id", "rear_position"],
    indices = [Index(value = ["site_id", "rear_port_id"])],
)
data class PortMappingEntity(
    @ColumnInfo(name = "site_id") val siteId: Long,
    @ColumnInfo(name = "front_port_id") val frontPortId: Long,
    @ColumnInfo(name = "front_position") val frontPosition: Int,
    @ColumnInfo(name = "rear_port_id") val rearPortId: Long,
    @ColumnInfo(name = "rear_position") val rearPosition: Int,
)

@Entity(tableName = "ip_addresses", primaryKeys = ["site_id", "id"], indices = [Index(value = ["site_id", "device_id"])])
data class IpAddressEntity(
    @ColumnInfo(name = "site_id") val siteId: Long,
    val id: Long,
    @ColumnInfo(name = "device_id") val deviceId: Long,
    @ColumnInfo(name = "interface_id") val interfaceId: Long?,
    val address: String,
    @ColumnInfo(name = "vrf_id") val vrfId: Long?,
    @ColumnInfo(name = "vrf_name") val vrfName: String?,
    @ColumnInfo(name = "dns_name") val dnsName: String?,
)
