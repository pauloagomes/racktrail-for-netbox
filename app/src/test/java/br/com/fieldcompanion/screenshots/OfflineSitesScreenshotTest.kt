package br.com.fieldcompanion.screenshots

import android.app.Application
import android.text.format.Formatter
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.DownloadJobState
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.model.CatalogSite
import br.com.fieldcompanion.data.model.DownloadEstimate
import br.com.fieldcompanion.data.model.DownloadSpace
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadStage
import br.com.fieldcompanion.data.model.DownloadedSite
import br.com.fieldcompanion.data.model.Page
import br.com.fieldcompanion.data.model.Site
import br.com.fieldcompanion.data.model.SiteCounts
import br.com.fieldcompanion.data.model.SiteDownload
import br.com.fieldcompanion.data.model.SiteImportOrigin
import br.com.fieldcompanion.data.model.SiteRegion
import br.com.fieldcompanion.store.OfflineDownloadPreferences
import br.com.fieldcompanion.ui.screens.OfflineSitesScreen
import br.com.fieldcompanion.work.offlineDownloadConstraints
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class OfflineSitesScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun label(id: Int, vararg args: Any) = app.getString(id, *args)

    @Before fun setUp() = fixEnvironment()

    @Test fun emptyOfflineList() = ScreenVariant.entries.forEach { variant ->
        val repository = OfflineSitesFixture(online = false)
        showScreen(variant, { OfflineSitesScreen(repository) }) {
            waitForText(label(R.string.offline_sites_empty))
            captureScreen("offline-sites-empty", variant)
        }
    }

    @Test fun savedCopiesWithDetails() = ScreenVariant.entries.forEach { variant ->
        val repository = OfflineSitesFixture(savedCopies = SAVED)
        showScreen(variant, { OfflineSitesScreen(repository) }) {
            waitForText(label(R.string.offline_sites_counts, 24, 4))
            waitForText(label(R.string.synced_at, "6 Feb 10:30"))
            captureScreen("offline-sites-saved", variant)
        }
    }

    @Test fun savedCopiesInBrazilianPortuguese() {
        val repository = OfflineSitesFixture(savedCopies = SAVED)
        showScreen(ScreenVariant.PHONE, { OfflineSitesScreen(repository) }, localeQualifier = "pt-rBR") {
            waitForText(label(R.string.offline_sites_counts, 24, 4))
            compose.onNodeWithText("Sites offline").assertExists()
            assertTrue(compose.onAllNodes(hasText("Offline sites")).fetchSemanticsNodes().isEmpty())
            captureScreen("pt-br-offline-sites", ScreenVariant.PHONE)
        }
    }

    @Test fun progressAndCancel() = ScreenVariant.entries.forEach { variant ->
        val progress = DownloadProgress(WAREHOUSE.id, DownloadStage.INTERFACES, done = 28, total = 56)
        val repository = OfflineSitesFixture(catalog = listOf(CatalogSite(WAREHOUSE, WEST)), running = mapOf(WAREHOUSE.id to progress))
        showScreen(variant, { OfflineSitesScreen(repository) }) {
            val cancel = label(R.string.a11y_offline_sites_cancel, WAREHOUSE.name)
            waitForText(label(R.string.offline_sites_progress, label(R.string.offline_sites_stage_interfaces), progress.percent))
            captureScreen("offline-sites-progress", variant)
            compose.onNodeWithContentDescription(cancel).performClick()
            compose.waitForIdle()
            assertEquals(WAREHOUSE.id, repository.cancelled)
        }
    }

    @Test fun jobsWaitingForWifiAfterARestart() = ScreenVariant.entries.forEach { variant ->
        // Only WorkManager knows these jobs: the in-memory queue is empty after a process restart.
        val repository = OfflineSitesFixture(
            savedCopies = SAVED,
            scheduled = mapOf(HQ.id to DownloadJobState.WAITING_FOR_WIFI, WAREHOUSE.id to DownloadJobState.WAITING_FOR_WIFI),
        )
        showScreen(variant, { OfflineSitesScreen(repository) }) {
            waitForText(label(R.string.offline_sites_waiting_wifi))
            captureScreen("offline-sites-waiting-wifi", variant)
            compose.onNodeWithContentDescription(label(R.string.a11y_offline_sites_delete, HQ.name)).performClick()
            waitForText(label(R.string.offline_sites_delete_active_note))
            compose.onNode(hasText(label(R.string.offline_sites_cancel_and_delete)) and hasAnyAncestor(isDialog())).performClick()
            compose.waitForIdle()
            assertEquals(HQ.id, repository.removed)
        }
    }

    @Test fun importAsksForThePackageFile() = ScreenVariant.entries.forEach { variant ->
        val repository = OfflineSitesFixture(online = false)
        showScreen(variant, { OfflineSitesScreen(repository) }) {
            val importAction = label(R.string.offline_sites_import)
            waitForText(importAction)
            compose.onNodeWithContentDescription(importAction).performClick()
            waitForText(label(R.string.site_import_intro))
            compose.onNode(hasText(label(R.string.site_import_import)) and hasAnyAncestor(isDialog())).assertIsNotEnabled()
            captureScreen("offline-sites-import", variant)
            compose.onNode(hasText(label(R.string.cancel)) and hasAnyAncestor(isDialog())).performClick()
            compose.waitForIdle()
            compose.onNode(hasText(label(R.string.site_import_intro))).assertDoesNotExist()
        }
    }

    /** Packages-only mode (RFC §8.2): no catalog or download, and each imported copy shows its expiry. */
    @Test fun packagesOnlyShowsTheExpiryAndNoDownloads() = ScreenVariant.entries.forEach { variant ->
        val repository = OfflineSitesFixture(online = false, savedCopies = SAVED.drop(1), packagesOnly = true)
        showScreen(variant, { OfflineSitesScreen(repository) }) {
            waitForText(label(R.string.offline_sites_expires, "13 Feb 10:30"))
            compose.onNodeWithText(label(R.string.packages_only_update_note)).assertExists()
            compose.onNodeWithText(label(R.string.offline_sites_update_all)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.offline_sites_update)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.offline_sites_catalog_offline)).assertDoesNotExist()
            captureScreen("offline-sites-packages-only", variant)
        }
    }

    @Test fun deleteAllRequiresConfirmationAndKeepsTheWorkListNotice() = ScreenVariant.entries.forEach { variant ->
        val repository = OfflineSitesFixture(savedCopies = SAVED)
        showScreen(variant, { OfflineSitesScreen(repository) }) {
            val deleteAll = label(R.string.offline_sites_delete_all)
            waitForText(deleteAll)
            compose.onNodeWithContentDescription(deleteAll).performClick()
            waitForText(label(R.string.offline_sites_delete_all_note))
            assertEquals(0, repository.deleteAllCalls)
            captureScreen("offline-sites-delete-confirmation", variant)
            compose.onNode(hasText(deleteAll) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            compose.waitForIdle()
            assertEquals(1, repository.deleteAllCalls)
        }
    }

    @Test fun estimateBlocksDownloadWhenTheCopyWouldNotFit() {
        val estimate = DownloadEstimate(WAREHOUSE.id, SiteCounts(24, 4), 8, 5_000_000, 25_000, freeBytes = 1_000_000)
        val required = DownloadSpace.requiredFreeBytes(estimate.estimatedBytes)
        assertBlocked(estimate, label(
            R.string.offline_sites_space_missing,
            Formatter.formatShortFileSize(app, required - 1_000_000), Formatter.formatShortFileSize(app, required),
        ))
    }

    @Test fun estimateBlocksDownloadWhenTheFreeSpaceIsUnknown() {
        // The download refuses unknown free space (DownloadSpace), so the dialog does too.
        assertBlocked(DownloadEstimate(WAREHOUSE.id, SiteCounts(24, 4), 8, 5_000_000, 25_000, freeBytes = null),
            label(R.string.offline_sites_space_unknown))
    }

    private fun assertBlocked(estimate: DownloadEstimate, notice: String) {
        val repository = OfflineSitesFixture(catalog = listOf(CatalogSite(WAREHOUSE, WEST)), estimate = estimate)
        showScreen(ScreenVariant.PHONE, { OfflineSitesScreen(repository) }) {
            waitForText(WAREHOUSE.name)
            compose.onNodeWithContentDescription(label(R.string.a11y_offline_sites_download, WAREHOUSE.name)).performClick()
            waitForText(notice)
            compose.onNode(hasText(label(R.string.download)) and hasAnyAncestor(isDialog())).assertIsNotEnabled()
            compose.onNodeWithText(label(R.string.offline_sites_queued)).assertDoesNotExist()
            assertEquals(0, repository.startCalls)
        }
    }

    @Test fun persistedWifiPreferenceSelectsTheWorkManagerNetworkConstraint() {
        val preferences = OfflineDownloadPreferences(app)
        preferences.wifiOnly = false
        try {
            assertEquals(NetworkType.NOT_REQUIRED, offlineDownloadConstraints(preferences.wifiOnly).requiredNetworkType)
            preferences.wifiOnly = true
            val restored = OfflineDownloadPreferences(app)
            assertEquals(NetworkType.UNMETERED, offlineDownloadConstraints(restored.wifiOnly).requiredNetworkType)
        } finally {
            preferences.wifiOnly = false
        }
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }
}

private val WEST = SiteRegion(1, "West")
private val NORTH = SiteRegion(2, "North")
private val HQ = Site(100, "Head Office", "")
private val BRANCH = Site(200, "North Branch", "")
private val WAREHOUSE = Site(300, "West Warehouse", "")
private val SYNC = java.time.Instant.parse("2026-02-06T13:30:00Z").toEpochMilli()
private val SAVED = listOf(
    DownloadedSite(HQ, SYNC, 12_500_000, SiteCounts(24, 4)),
    // Imported from a site package (issue #16): labelled with its import and export, not as a sync.
    DownloadedSite(BRANCH, SYNC, 3_700_000, SiteCounts(12, 2), importOrigin = SiteImportOrigin(SYNC + 3_600_000, "field.admin", SYNC + 7L * 24 * 3_600_000)),
)
private val CATALOG = listOf(CatalogSite(HQ, WEST), CatalogSite(BRANCH, NORTH), CatalogSite(WAREHOUSE, WEST))

private class OfflineSitesFixture(
    online: Boolean = true,
    savedCopies: List<DownloadedSite> = emptyList(),
    private val catalog: List<CatalogSite> = CATALOG,
    running: Map<Long, DownloadProgress> = emptyMap(),
    private val estimate: DownloadEstimate? = null,
    scheduled: Map<Long, DownloadJobState> = emptyMap(),
    override val packagesOnly: Boolean = false,
) : FieldRepository by FakeFieldRepository(seedSampleData = false) {
    private var saved = savedCopies
    override val isOnline = MutableStateFlow(online)
    override val downloads = MutableStateFlow(saved.associate { it.siteId to SiteDownload(it.siteId, it.syncedAtMillis) })
    override val downloadsInProgress = MutableStateFlow(running.keys)
    override val downloadProgress = MutableStateFlow(running)
    override val scheduledDownloads = MutableStateFlow<Map<Long, DownloadJobState>?>(scheduled)
    var removed: Long? = null
        private set
    var cancelled: Long? = null
        private set
    var deleteAllCalls = 0
        private set
    var startCalls = 0
        private set

    override suspend fun downloadedSites(): List<DownloadedSite> = saved

    override suspend fun siteRegions(): List<SiteRegion> = listOf(NORTH, WEST)

    override suspend fun sitesCatalog(query: String, regionId: Long?, limit: Int, offset: Int): Page<CatalogSite> {
        val matches = catalog.filter {
            it.site.name.contains(query, ignoreCase = true) && (regionId == null || it.region?.id == regionId)
        }
        val page = matches.drop(offset).take(limit)
        return Page(page, matches.size, offset + page.size < matches.size)
    }

    override suspend fun downloadEstimate(siteId: Long): DownloadEstimate = checkNotNull(estimate)

    override fun startDownload(siteId: Long) {
        startCalls++
    }

    override fun cancelDownload(siteId: Long) {
        cancelled = siteId
        downloadsInProgress.value = downloadsInProgress.value - siteId
        downloadProgress.value = downloadProgress.value - siteId
    }

    override suspend fun removeDownload(siteId: Long) {
        removed = siteId
        scheduledDownloads.value = scheduledDownloads.value.orEmpty() - siteId
        saved = saved.filter { it.siteId != siteId }
        downloads.value = downloads.value - siteId
    }

    override suspend fun removeAllDownloads() {
        deleteAllCalls++
        saved = emptyList()
        downloads.value = emptyMap()
    }
}
