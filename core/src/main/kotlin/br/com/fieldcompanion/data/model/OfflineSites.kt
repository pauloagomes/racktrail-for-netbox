package br.com.fieldcompanion.data.model

/*
 * Offline sites (issue #4): choosing any NetBox site, estimating and downloading its full copy,
 * following the progress and managing the saved copies. See FieldRepository "offline sites".
 */

/** A NetBox region (`dcim/regions/`), for the catalog filter. [parentId] is null at the top. */
data class SiteRegion(val id: Long, val name: String, val parentId: Long? = null)

/**
 * One NetBox site in the catalog, with its region and site group when NetBox has them, and its
 * saved copy on the phone ([download] null: not downloaded).
 */
data class CatalogSite(
    val site: Site,
    val region: SiteRegion? = null,
    val groupName: String? = null,
    val download: SiteDownload? = null,
) {
    val isDownloaded: Boolean get() = download != null
}

/** Objects in one site's copy (or in NetBox, for an estimate). */
data class SiteCounts(
    val devices: Int = 0,
    val racks: Int = 0,
    val interfaces: Int = 0,
    val frontPorts: Int = 0,
    val rearPorts: Int = 0,
    val cables: Int = 0,
    val ipAddresses: Int = 0,
    val locations: Int = 0,
    val floorPlans: Int = 0,
    val tiles: Int = 0,
) {
    init {
        require(listOf(devices, racks, interfaces, frontPorts, rearPorts, cables, ipAddresses, locations, floorPlans, tiles).all { it >= 0 })
    }

    /** All ports (interfaces, front and rear ports). */
    val ports: Int get() = interfaces + frontPorts + rearPorts

    val total: Long
        get() = devices.toLong() + racks + interfaces + frontPorts + rearPorts + cables + ipAddresses + locations + floorPlans + tiles
}

/**
 * The one free-space rule for a site download, used by the estimate (the screen) and by the
 * download itself: twice the estimate (the new copy is written next to the previous one until the
 * swap) plus [RESERVE_BYTES] left for the phone. Unknown free space never passes (fails closed),
 * and the reserve is checked again between the batches of a running download.
 */
object DownloadSpace {
    /** Space always left free on the phone: a download stops before going below it. */
    const val RESERVE_BYTES = 200L * 1024 * 1024

    fun requiredFreeBytes(estimatedBytes: Long): Long {
        require(estimatedBytes >= 0)
        return runCatching { Math.addExact(Math.multiplyExact(estimatedBytes, 2L), RESERVE_BYTES) }.getOrDefault(Long.MAX_VALUE)
    }

    fun fits(estimatedBytes: Long, freeBytes: Long?): Boolean = freeBytes != null && freeBytes >= requiredFreeBytes(estimatedBytes)
}

/**
 * What downloading a site would take, before starting. [counts] come from NetBox's `count` with
 * `?limit=1` per list; bytes and time are estimates (plan backgrounds not included, since their
 * size is only known when downloaded). [freeBytes] is the space left on the phone, null if unknown.
 */
data class DownloadEstimate(
    val siteId: Long,
    val counts: SiteCounts,
    /** HTTP requests the download needs, at the page size in use. */
    val requests: Int,
    val estimatedBytes: Long,
    val estimatedMillis: Long,
    val freeBytes: Long? = null,
) {
    /** Free space the download needs ([DownloadSpace.requiredFreeBytes]). */
    val requiredFreeBytes: Long get() = DownloadSpace.requiredFreeBytes(estimatedBytes)

    /** Whether the download may start: false too when the free space is unknown ([DownloadSpace]). */
    val fitsInFreeSpace: Boolean get() = DownloadSpace.fits(estimatedBytes, freeBytes)
}

/** Download steps, in the order they run. */
enum class DownloadStage {
    SITE, LOCATIONS, RACKS, DEVICES, INTERFACES, FRONT_PORTS, REAR_PORTS, CABLES, IP_ADDRESSES, FLOOR_PLANS, BACKGROUNDS, SAVING,
}

/**
 * Where one running download is. [done] and [total] count the current [stage]'s objects (total is
 * null while not known yet). [percent] is the whole download, 0..100, with every stage weighted the
 * same.
 */
data class DownloadProgress(
    val siteId: Long,
    val stage: DownloadStage,
    val done: Long = 0,
    val total: Long? = null,
) {
    init {
        require(done >= 0 && (total == null || total >= 0))
    }

    val stageFraction: Double get() = total?.takeIf { it > 0 }?.let { (done.toDouble() / it).coerceIn(0.0, 1.0) } ?: 0.0

    val percent: Int
        get() = (((stage.ordinal + stageFraction) / DownloadStage.entries.size) * 100).toInt().coerceIn(0, 100)
}

/** A site saved on the phone, for the management screen. */
data class DownloadedSite(
    val site: Site,
    val syncedAtMillis: Long,
    /** Space the copy takes in the database and its plan images; null when the store can't tell. */
    val sizeBytes: Long?,
    val counts: SiteCounts,
    /**
     * False for a copy saved before full downloads (no ports, cables or trace offline): the screen
     * can suggest a refresh.
     */
    val fullCopy: Boolean = true,
    /** Set when the copy was imported from a site package: the screen labels it as such. */
    val importOrigin: SiteImportOrigin? = null,
) {
    val siteId: Long get() = site.id
}
