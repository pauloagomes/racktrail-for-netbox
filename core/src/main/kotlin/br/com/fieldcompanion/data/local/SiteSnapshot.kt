package br.com.fieldcompanion.data.local

import br.com.fieldcompanion.data.model.Device
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.FloorPlanTile
import br.com.fieldcompanion.data.model.Geometry
import br.com.fieldcompanion.data.model.Rack
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteDownload
import br.com.fieldcompanion.data.model.SiteImportOrigin
import br.com.fieldcompanion.data.model.SiteCounts

/**
 * Everything saved on the phone for one site (RFC §8.1): devices with their rack positions and
 * asset tags, the IPs used by offline search, racks, floor plans, tiles and the local path of each
 * plan's background image, and the site's locations. Ports, cables and every IP of a full download
 * live next to it in the store ([SiteConnections]), written in batches ([SiteStaging]).
 *
 * A snapshot is written as a whole by [LocalStore.replaceSite]: the previous copy stays until the
 * new one is complete.
 */
data class SiteSnapshot(
    val site: Site,
    /** When this copy finished downloading. */
    val syncedAtMillis: Long,
    val devices: List<Device>,
    /**
     * Extra IPs per device id, besides [Device.primaryIp] (NetBox `ipam/ip-addresses` assigned to
     * the device's interfaces). Offline search matches these too.
     */
    val searchIps: Map<Long, List<String>> = emptyMap(),
    val racks: List<Rack>,
    val floorPlans: List<FloorPlan>,
    val tiles: List<FloorPlanTile>,
    /** Floor plan id → path of the downloaded background image in the app's private storage. */
    val backgroundFiles: Map<Long, String> = emptyMap(),
    /** The site's NetBox locations, with their parents (full download only). */
    val locations: List<SiteLocation> = emptyList(),
    /** Set when the copy was imported from a site package (issue #16), null for a download. */
    val importOrigin: SiteImportOrigin? = null,
) {
    val download: SiteDownload get() = SiteDownload(site.id, syncedAtMillis)

    /** Objects in this copy, for the management screen. */
    val counts: SiteCounts
        get() = SiteCounts(
            devices = devices.size,
            racks = racks.size,
            ipAddresses = devices.count { it.primaryIp != null } + searchIps.values.sumOf { it.size },
            floorPlans = floorPlans.size,
            tiles = tiles.size,
            locations = locations.size,
        )

    /**
     * Rejects a snapshot that can't be stored consistently. Stores call it before writing, so an
     * invalid download never replaces a good copy.
     */
    fun validate() {
        fun <T> unique(what: String, ids: List<T>) =
            require(ids.size == ids.toSet().size) { "Duplicate $what ids in site ${site.id}" }
        unique("device", devices.map { it.id })
        unique("rack", racks.map { it.id })
        unique("floor plan", floorPlans.map { it.id })
        unique("tile", tiles.map { it.id })
        unique("location", locations.map { it.id })
        val locationIds = locations.map { it.id }.toSet()
        require(locations.all { it.parentId == null || it.parentId in locationIds }) { "Location parent missing from snapshot ${site.id}" }
        require(devices.all { it.locationId == null || it.locationId in locationIds }) { "Device in a location missing from snapshot ${site.id}" }
        require(racks.all { it.locationId == null || it.locationId in locationIds }) { "Rack in a location missing from snapshot ${site.id}" }
        require(devices.all { it.siteId == site.id }) { "Device of another site in snapshot ${site.id}" }
        require(racks.all { it.siteId == site.id }) { "Rack of another site in snapshot ${site.id}" }
        require(floorPlans.all { it.siteId == site.id }) { "Floor plan of another site in snapshot ${site.id}" }
        val rackIds = racks.map { it.id }.toSet()
        require(devices.all { it.rackId == null || it.rackId in rackIds }) { "Device in a rack missing from snapshot ${site.id}" }
        val planIds = floorPlans.map { it.id }.toSet()
        require(tiles.all { it.floorPlanId in planIds }) { "Tile on a floor plan missing from snapshot ${site.id}" }
        val deviceIds = devices.map { it.id }.toSet()
        require(searchIps.keys.all { it in deviceIds }) { "Search IP for a device missing from snapshot ${site.id}" }
        require(backgroundFiles.keys.all { it in planIds }) { "Background for a floor plan missing from snapshot ${site.id}" }
        // Sizes the screens can draw (Geometry). A plan with a 0 size is kept and shown as "no size".
        require(racks.all { Geometry.rackUnitsOk(it.uHeight) }) { "Rack height out of range in snapshot ${site.id}" }
        require(devices.all { Geometry.deviceOk(it.position, it.uHeight) }) { "Device position or height out of range in snapshot ${site.id}" }
        require(floorPlans.all { p -> p.gridWidth in 0..Geometry.MAX_GRID_CELLS && p.gridHeight in 0..Geometry.MAX_GRID_CELLS && p.tileSize in 0..Geometry.MAX_TILE_PX }) {
            "Floor plan size out of range in snapshot ${site.id}"
        }
        require(tiles.all(Geometry::tileOk)) { "Tile position or size out of range in snapshot ${site.id}" }
    }

    /** Canonical order (lists by id, IPs sorted and without duplicates) so stores compare equal. */
    fun normalized(): SiteSnapshot = copy(
        devices = devices.sortedBy { it.id },
        searchIps = searchIps.filterValues { it.isNotEmpty() }.mapValues { (_, ips) -> ips.distinct().sorted() }.toSortedMap(),
        racks = racks.sortedBy { it.id },
        floorPlans = floorPlans.sortedBy { it.id },
        tiles = tiles.sortedBy { it.id },
        backgroundFiles = backgroundFiles.toSortedMap(),
        locations = locations.sortedBy { it.id },
    )
}
