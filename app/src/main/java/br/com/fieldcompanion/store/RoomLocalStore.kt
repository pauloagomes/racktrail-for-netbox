package br.com.fieldcompanion.store

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import br.com.fieldcompanion.data.local.LocalStoreUnavailable
import br.com.fieldcompanion.data.local.PlanImageRevocation
import br.com.fieldcompanion.data.local.openAfterRevocation
import br.com.fieldcompanion.data.local.openOrRecover
import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.local.StoredObject
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.data.model.DeviceRole
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.Page
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteDownload
import br.com.fieldcompanion.data.model.WorkItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import br.com.fieldcompanion.data.DownloadEstimates
import br.com.fieldcompanion.data.model.DownloadedSite
import br.com.fieldcompanion.data.model.SiteCounts
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.data.local.CableTermination
import br.com.fieldcompanion.data.local.PortMapping
import br.com.fieldcompanion.data.local.SiteIpAddress
import br.com.fieldcompanion.data.local.SiteStaging
import br.com.fieldcompanion.data.local.StoredCable
import br.com.fieldcompanion.data.local.StoredPort
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

/**
 * [LocalStore] on Room + SQLCipher, in the app's private storage (RFC §8.1, §10).
 *
 * - The whole database file is encrypted with a random 32-byte passphrase ([DatabaseKey]), which
 *   is itself encrypted by an Android Keystore AES-GCM key.
 * - [replaceSite] runs in one SQLite transaction: a failed or interrupted write leaves the previous
 *   copy and its sync time.
 * - Plan background images are files under [imagesDir]; their paths are part of the snapshot.
 * - [clearAll] (sign-out) deletes the database, the passphrase, the Keystore key and the images.
 *
 * The database and these files are excluded from backups and device transfer
 * (res/xml/backup_rules.xml, res/xml/data_extraction_rules.xml).
 */
class RoomLocalStore(
    context: Context,
    private val databaseName: String = DATABASE_NAME,
    keyAlias: String = KEY_ALIAS,
    private val keyFileName: String = KEY_FILE,
    /** Where downloaded plan backgrounds are saved; deleted with their site and on sign-out. */
    val imagesDir: File = File(context.applicationContext.filesDir, IMAGES_DIR),
    /**
     * Revokes the image key and deletes [imagesDir] when the copy is discarded (reset or
     * destructive migration), with a marker that the next start finishes. Null: no encrypted images.
     */
    private val imageRevocation: PlanImageRevocation? = null,
) : LocalStore {

    private val appContext = context.applicationContext
    private val key = DatabaseKey(appContext, keyAlias, keyFileName)
    private val resetNotice = File(appContext.noBackupFilesDir, "$keyFileName.reset")
    private val lock = Mutex()
    private var database: FieldDatabase? = null
    private val resetPending = MutableStateFlow(false)
    val offlineResetPending = resetPending.asStateFlow()
    private val unavailableState = MutableStateFlow(false)
    /** True after the database couldn't be opened for a passing reason (files kept); retried on the next read. */
    val unavailable = unavailableState.asStateFlow()

    suspend fun acknowledgeOfflineReset() = lock.withLock {
        withContext(Dispatchers.IO) { clearResetNotice() }
    }

    private fun clearResetNotice() {
        check(resetNotice.delete() || !resetNotice.exists()) { "Could not clear the offline reset notice." }
        resetPending.value = false
    }

    private suspend fun dao(): StoreDao = lock.withLock {
        (database ?: withContext(Dispatchers.IO) {
            try {
                open().also { unavailableState.value = false }
            } catch (e: LocalStoreUnavailable) {
                unavailableState.value = true
                throw e
            }
        }.also { database = it }).dao()
    }

    /**
     * Released only once an earlier (or this open's own) reset or migration has finished revoking
     * the image key and files; until then every read fails with LocalStoreUnavailable and the next
     * one tries again, so no download can save images that the retry would then delete.
     */
    private fun open(): FieldDatabase {
        loadSqlCipher()
        return openAfterRevocation(imageRevocation, open = ::openDatabase, close = { it.close() })
    }

    private fun openDatabase(): FieldDatabase {
        resetPending.value = resetNotice.exists()
        val passphrase = try {
            key.read() ?: if (appContext.getDatabasePath(databaseName).exists()) resetOfflineCopy() else key.create()
        } catch (_: UnreadableKeystoreFile) {
            resetOfflineCopy()
        }
        // Room opens the file lazily, on the first query. Open it here, inside the recovery. Only a
        // confirmed corruption (NOTADB/CORRUPT, or quick_check not "ok") resets the copy; a passing
        // failure such as a full disk keeps every file and throws LocalStoreUnavailable.
        return openOrRecover(
            open = { build(passphrase).also { it.openHelper.writableDatabase } },
            check = ::readable,
            close = { it.close() },
            reset = { build(resetOfflineCopy()).also { it.openHelper.writableDatabase } },
        )
    }

    /** Opens the file and checks its pages: a truncated copy can open and fail only later. */
    private fun readable(db: FieldDatabase): Boolean =
        db.openHelper.writableDatabase.query("PRAGMA quick_check").use { c -> c.moveToFirst() && c.getString(0) == "ok" }

    private fun build(passphrase: ByteArray): FieldDatabase =
        Room.databaseBuilder(appContext, FieldDatabase::class.java, databaseName)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            // 2 → 3 keeps every saved copy and the work list. Only a schema without a migration
            // (version 1, never released) is recreated.
            .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
            .fallbackToDestructiveMigration()
            .addCallback(object : RoomDatabase.Callback() {
                // The old schema's rows are gone: its images go too, under a new image key.
                override fun onDestructiveMigration(db: SupportSQLiteDatabase) {
                    // Any result but "finished" leaves the marker; open() then keeps the store closed.
                    imageRevocation?.revoke()
                }
            })
            .build()

    private fun resetOfflineCopy(): ByteArray {
        resetNotice.createNewFile()
        // First the image key (old files can't be decrypted any more), then the files; if this
        // stops halfway, the marker makes the next start finish it.
        // false (not finished) leaves the marker: open() keeps the store closed until it finishes.
        val imagesRevoked = imageRevocation?.revoke()
        deleteOfflineFiles(requireImagesGone = imagesRevoked == null)
        key.delete()
        return key.create().also { resetPending.value = true }
    }

    /** Detect a possible orphan without opening Room or creating an encryption key. */
    internal suspend fun hasLocalArtifacts(): Boolean = withContext(Dispatchers.IO) {
        val keyPath = File(appContext.noBackupFilesDir, keyFileName)
        databaseFiles().any { it.exists() } || imagesDir.exists() || resetNotice.exists() ||
            listOf("", ".new", ".bak", ".tmp").any { File(keyPath.parentFile, keyPath.name + it).exists() }
    }

    private fun databaseFiles(): List<File> {
        val path = appContext.getDatabasePath(databaseName)
        return listOf("", "-journal", "-wal", "-shm").map { File(path.parentFile, path.name + it) }
    }

    private fun deleteOfflineFiles(requireImagesGone: Boolean = true) {
        appContext.deleteDatabase(databaseName)
        check(databaseFiles().none { it.exists() }) { "Could not delete the offline database." }
        val imagesGone = imagesDir.deleteRecursively()
        check(imagesGone || !requireImagesGone) { "Could not delete offline images." }
    }

    /* ---------- work list ---------- */

    override suspend fun workList(): List<WorkItem> = dao().workItems().map(Codecs::fromRow)

    override suspend fun saveWorkList(items: List<WorkItem>) =
        dao().replaceWorkList(items.mapIndexed { i, item -> Codecs.toRow(item, i) })

    /* ---------- sites ---------- */

    override suspend fun downloads(): List<SiteDownload> = dao().sites().map { SiteDownload(it.id, it.syncedAtMillis) }

    override suspend fun site(siteId: Long): SiteSnapshot? = dao().loadSite(siteId)?.let(Codecs::fromRows)

    override suspend fun sites(): List<Site> = dao().sites().map { Site(it.id, it.name, it.area) }

    override suspend fun deviceRoles(): List<DeviceRole> =
        dao().deviceRoles().distinctBy { it.id }.map { DeviceRole(it.id, it.slug, it.name) }
            .sortedWith(compareBy({ it.name }, { it.id }))

    override suspend fun floorPlans(): List<FloorPlan> = dao().allFloorPlans().map(Codecs::floorPlan)

    override suspend fun backgroundFiles(): Set<String> = dao().allBackgroundFiles().toSet()

    override suspend fun siteOf(kind: StoredObject, id: Long): Long? {
        val dao = dao()
        return when (kind) {
            StoredObject.DEVICE -> dao.siteOfDevice(id)
            StoredObject.RACK -> dao.siteOfRack(id)
            StoredObject.FLOOR_PLAN -> dao.siteOfFloorPlan(id)
        }
    }

    override suspend fun replaceSite(snapshot: SiteSnapshot) = replaceSite(snapshot, afterDelete = null)

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    internal suspend fun replaceSiteForTest(snapshot: SiteSnapshot, afterDelete: suspend () -> Unit) =
        replaceSite(snapshot, afterDelete)

    private suspend fun replaceSite(snapshot: SiteSnapshot, afterDelete: (suspend () -> Unit)?) {
        snapshot.validate() // reject before the transaction even starts
        val dao = dao()
        val oldFiles = dao.backgroundFilesOf(snapshot.site.id)
        val rows = Codecs.toRows(snapshot)
        if (afterDelete == null) dao.replaceSite(rows) else dao.replaceSiteForTest(rows, afterDelete)
        // Committed. From here nothing may fail or be cancelled into "not saved": the old copy's
        // images that nothing refers to any more are removed best-effort; anything left over is
        // an orphan that the repository's reconciliation deletes later.
        withContext(NonCancellable) {
            runCatching { deleteImages(oldFiles - dao.allBackgroundFiles().toSet()) }
        }
    }

    /**
     * Staged rows go under site_id = -siteId, which no read asks for. Downloads run one at a time,
     * so any staging left (another site's, from a killed process) is dropped here first.
     */
    override suspend fun stageSite(siteId: Long): SiteStaging {
        require(siteId > 0) { "Invalid site id" }
        val dao = dao()
        dao.dropAllStaging()
        val staged = -siteId
        return object : SiteStaging {
            private var closed = false

            private fun open() = check(!closed) { "Staging of site $siteId is closed" }

            override suspend fun addPorts(rows: List<StoredPort>) {
                open()
                if (rows.isNotEmpty()) dao.stagePorts(rows.map { Codecs.port(staged, it) })
            }

            override suspend fun addCables(cables: List<StoredCable>, terminations: List<CableTermination>) {
                open()
                dao.stageCablesWithEnds(cables.map { Codecs.cable(staged, it) }, terminations.map { Codecs.termination(staged, it) })
            }

            override suspend fun addPortMappings(rows: List<PortMapping>) {
                open()
                if (rows.isNotEmpty()) dao.stageMappings(rows.map { Codecs.mapping(staged, it) })
            }

            override suspend fun addIpAddresses(rows: List<SiteIpAddress>) {
                open()
                if (rows.isNotEmpty()) dao.stageAddresses(rows.map { Codecs.address(staged, it) })
            }

            override suspend fun commit(snapshot: SiteSnapshot) {
                open()
                require(snapshot.site.id == siteId) { "Snapshot of another site" }
                snapshot.validate() // before the transaction even starts
                val oldFiles = dao.backgroundFilesOf(siteId)
                val rows = Codecs.toRows(snapshot).let { it.copy(site = it.site.copy(fullCopy = true)) }
                dao.commitStaged(rows, staged) // throws InconsistentSiteCopy and rolls back on misfits
                closed = true
                withContext(NonCancellable) {
                    runCatching { deleteImages(oldFiles - dao.allBackgroundFiles().toSet()) }
                }
            }

            override suspend fun abort() {
                closed = true
                withContext(NonCancellable) { runCatching { dao.deleteConnections(staged) } }
            }
        }
    }

    override suspend fun devicePorts(siteId: Long, deviceId: Long): List<StoredPort> =
        dao().portsOf(siteId, deviceId).map(Codecs::port).sortedWith(compareBy({ it.kind.ordinal }, { it.sortIndex }, { it.id }))

    override suspend fun port(siteId: Long, kind: PortKind, id: Long): StoredPort? = dao().port(siteId, kind.name, id)?.let(Codecs::port)

    override suspend fun cable(siteId: Long, cableId: Long): StoredCable? = dao().cable(siteId, cableId)?.let(Codecs::cable)

    override suspend fun terminations(siteId: Long, cableId: Long): List<CableTermination> =
        dao().terminations(siteId, cableId).map(Codecs::termination)

    override suspend fun mappingsOfFront(siteId: Long, frontPortId: Long): List<PortMapping> =
        dao().mappingsOfFront(siteId, frontPortId).map(Codecs::mapping)

    override suspend fun mappingsOfRear(siteId: Long, rearPortId: Long): List<PortMapping> =
        dao().mappingsOfRear(siteId, rearPortId).map(Codecs::mapping)

    override suspend fun deviceAddresses(siteId: Long, deviceId: Long): List<SiteIpAddress> =
        dao().addressesOf(siteId, deviceId).map(Codecs::address)

    override suspend fun hasConnections(siteId: Long): Boolean = dao().fullCopy(siteId) == true

    override suspend fun removeSite(siteId: Long) {
        val dao = dao()
        val files = dao.backgroundFilesOf(siteId)
        dao.deleteSite(siteId)
        deleteImages(files)
    }

    /**
     * Sites with counts and size. SQLite has no per-row size, so the database part is estimated from
     * the row counts (the same figures as the download estimate); plan images are measured.
     */
    override suspend fun downloadedSites(): List<DownloadedSite> {
        val dao = dao()
        val counts = dao.siteCounts().associateBy { it.siteId }
        val sites = dao.sites()
        val images = dao.allFloorPlans().groupBy { it.siteId }
        return withContext(Dispatchers.IO) {
            sites.map { site ->
                val row = counts[site.id]
                val siteCounts = SiteCounts(
                    devices = row?.devices ?: 0, racks = row?.racks ?: 0,
                    interfaces = row?.interfaces ?: 0, frontPorts = row?.frontPorts ?: 0, rearPorts = row?.rearPorts ?: 0,
                    cables = row?.cables ?: 0,
                    // A full copy has every IP row; an older copy only the search IPs.
                    ipAddresses = row?.addresses?.takeIf { site.fullCopy } ?: row?.ipAddresses ?: 0,
                    locations = row?.locations ?: 0, floorPlans = row?.floorPlans ?: 0, tiles = row?.tiles ?: 0,
                )
                val imageBytes = images[site.id].orEmpty().mapNotNull { it.backgroundFile }.sumOf { path ->
                    File(path).takeIf { it.isFile && it.canonicalPath.startsWith(imagesDir.canonicalPath) }?.length() ?: 0L
                }
                DownloadedSite(
                    Site(site.id, site.name, site.area), site.syncedAtMillis,
                    DownloadEstimates.estimate(site.id, siteCounts, pageSize = 100).estimatedBytes + imageBytes,
                    siteCounts,
                    fullCopy = site.fullCopy,
                    importOrigin = with(Codecs) { site.importOrigin() },
                )
            }.sortedWith(compareBy({ it.site.name }, { it.siteId }))
        }
    }

    override suspend fun freeBytes(): Long? = withContext(Dispatchers.IO) {
        runCatching { appContext.filesDir.usableSpace }.getOrNull()?.takeIf { it > 0 }
    }

    /** Deletes only files inside [imagesDir]; a path elsewhere is never touched. */
    private suspend fun deleteImages(paths: Collection<String>) = withContext(Dispatchers.IO) {
        val root = imagesDir.canonicalFile
        paths.map { File(it).canonicalFile }.filter { it.toPath().startsWith(root.toPath()) }.forEach { it.delete() }
    }

    /* ---------- offline search ---------- */

    override suspend fun searchDevices(query: String, filters: DeviceFilters, limit: Int, offset: Int): Page<DeviceListItem> {
        require(limit > 0 && offset >= 0) { "limit must be > 0 and offset >= 0" }
        val q = Codecs.likeQuery(query)
        if (q.isEmpty() && filters.isEmpty) return Page(emptyList(), 0, hasMore = false)
        val r = dao().searchPage(q, filters.roleId, filters.siteId, limit, offset)
        val sites = r.sites.associateBy { it.id }
        // Rows are keyed by (site, id): names come from the device's own site copy.
        val racks = r.racks.associateBy { it.siteId to it.id }
        val plans = r.floorPlans.associateBy { it.siteId to it.id }
        val ownTile = r.deviceTiles.groupBy { it.siteId to it.targetId }.mapValues { (_, tiles) -> tiles.minBy { it.id } }
        val items = r.devices.map { d ->
            Codecs.listItem(
                d,
                siteName = sites[d.siteId]?.name.orEmpty(),
                rackName = d.rackId?.let { racks[d.siteId to it]?.name },
                floorPlanName = ownTile[d.siteId to d.id]?.let { plans[d.siteId to it.floorPlanId]?.name },
            )
        }
        return Page(items, r.total, hasMore = offset + items.size < r.total)
    }

    /** Releases the connection so a later instance can reopen the same files. */
    internal suspend fun close() = lock.withLock {
        withContext(Dispatchers.IO) {
            database?.close()
            database = null
        }
    }

    /* ---------- sign-out ---------- */

    override suspend fun clearAll() = lock.withLock {
        withContext(Dispatchers.IO) {
            database?.close()
            database = null
            deleteOfflineFiles()
            key.delete()
            clearResetNotice()
        }
        Unit
    }

    companion object {
        const val DATABASE_NAME = "field-companion.db"
        const val KEY_ALIAS = "field_companion_db_key"
        const val KEY_FILE = "field_companion_db.key"
        const val IMAGES_DIR = "plan-backgrounds"

        @Volatile private var sqlCipherLoaded = false

        private fun loadSqlCipher() {
            if (sqlCipherLoaded) return
            synchronized(this) {
                if (!sqlCipherLoaded) {
                    System.loadLibrary("sqlcipher")
                    sqlCipherLoaded = true
                }
            }
        }
    }
}
