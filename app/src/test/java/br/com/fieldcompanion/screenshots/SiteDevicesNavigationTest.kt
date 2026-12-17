package br.com.fieldcompanion.screenshots

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.model.SiteImportResult
import br.com.fieldcompanion.ui.FieldTabs
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.screens.SiteImportDialog
import br.com.fieldcompanion.ui.screens.SiteImportState
import br.com.fieldcompanion.ui.screens.SiteImportViewModel
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * After an import (or with any saved copy), the app leads to the site's devices, and no screen keeps
 * a tab from opening: tapping the open tab goes back to its first screen. Sample inventory only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SiteDevicesNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun label(id: Int, vararg args: Any) = app.getString(id, *args)
    private val res get() = app.resources

    @Before fun setUp() = fixEnvironment()

    /** Offline, with the sample HQ saved on a fixed day (stable screenshots). */
    private fun offlineRepository(): FakeFieldRepository {
        // The sample's HQ copy, saved again with a fixed sync time (the sample's own is "3 hours ago").
        val sample = InMemoryLocalStore()
        val store = InMemoryLocalStore()
        runBlocking {
            FakeFieldRepository(store = sample, connection = MutableStateFlow(false)).awaitReady()
            val hq = checkNotNull(sample.site(HQ))
            store.stageSite(HQ).commit(hq.copy(syncedAtMillis = SYNCED_AT))
        }
        return FakeFieldRepository(store = store, seedSampleData = false, connection = MutableStateFlow(false))
    }

    /** The screens and the bottom bar, as the app shows them; [site] is the pending "See devices". */
    private fun showTabs(
        repository: FakeFieldRepository,
        site: androidx.compose.runtime.MutableState<Long?> = mutableStateOf(null),
        variant: ScreenVariant = ScreenVariant.PHONE,
        localeQualifier: String = "en",
        check: () -> Unit,
    ) = showScreen(variant, {
        CompositionLocalProvider(LocalRepository provides repository) {
            val nav = rememberNavController()
            Column(Modifier.fillMaxSize()) { FieldTabs(nav, site.value) { site.value = it } }
        }
    }, localeQualifier = localeQualifier) { check() }

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(10_000) { exists(matcher) }
    private fun waitGone(matcher: SemanticsMatcher) = compose.waitUntil(10_000) { !exists(matcher) }
    private fun tab(id: Int) = compose.onNode(hasText(label(id)) and hasClickAction())

    private val findTitle get() = hasText(label(R.string.find_title))
    private val importAction get() = hasContentDescription(label(R.string.offline_sites_import))

    /** Find's count line for the HQ filter ("… results in HQ"), whatever the count. */
    private val hqResults get() = hasText(res.getQuantityString(R.plurals.find_results, 2, 2, "HQ").substringAfter(' '), substring = true)

    /** Brings a row of a lazy list on screen (a short screen may not have composed it yet). */
    private fun scrollTo(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { exists(hasScrollToNodeAction()) }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
    }

    private fun openOfflineSites() {
        waitFor(findTitle)
        compose.onNode(hasContentDescription(label(R.string.offline_sites_title)) and hasClickAction()).performClick()
        waitFor(importAction)
    }

    @Test fun tappingTheOpenTabLeavesOfflineSites() = showTabs(offlineRepository()) {
        openOfflineSites()
        tab(R.string.tab_find).performClick()
        waitGone(importAction)
        waitFor(findTitle)
    }

    @Test fun anotherTabKeepsItsScreenAndASecondTapGoesToTheTop() = showTabs(offlineRepository()) {
        openOfflineSites()
        tab(R.string.racks_title).performClick()
        waitGone(importAction)
        // Back on Find: it remembers Offline sites, as before.
        tab(R.string.tab_find).performClick()
        waitFor(importAction)
        // Tapping Find again, now the open tab, goes to its first screen.
        tab(R.string.tab_find).performClick()
        waitGone(importAction)
        waitFor(findTitle)
    }

    @Test fun seeDevicesOnASavedCopyListsTheSite() {
        val site = mutableStateOf<Long?>(null)
        showTabs(offlineRepository(), site) {
            openOfflineSites()
            val seeDevices = hasContentDescription(label(R.string.a11y_offline_sites_show_devices, "HQ"))
            scrollTo(seeDevices)
            captureScreen("offline-sites-see-devices", ScreenVariant.PHONE)
            compose.onNode(seeDevices).performClick()
            waitFor(hqResults)
            waitGone(importAction)
            // Find took the request: nothing stays pending.
            compose.waitUntil(5_000) { site.value == null }
            compose.waitForIdle()
            captureScreen("find-site-devices", ScreenVariant.PHONE)
        }
    }

    @Test fun seeDevicesInBrazilianPortuguese() = showTabs(offlineRepository(), localeQualifier = "pt-rBR") {
        openOfflineSites()
        val seeDevices = hasContentDescription(label(R.string.a11y_offline_sites_show_devices, "HQ"))
        scrollTo(seeDevices)
        assertEquals("Ver dispositivos", label(R.string.offline_sites_show_devices))
        compose.onNode(seeDevices).performClick()
        waitFor(hqResults)
        compose.waitForIdle()
        captureScreen("pt-br-find-site-devices", ScreenVariant.PHONE)
    }

    @Test fun aSavedSiteOnFindListsItsDevices() = showTabs(offlineRepository()) {
        val chip = hasContentDescription(label(R.string.a11y_find_site_devices, "HQ"))
        waitFor(chip)
        waitFor(hasText(label(R.string.find_tap_site)))
        compose.onNode(chip).performClick()
        waitFor(hqResults)
        // A second tap clears the site: back to the prompt.
        compose.onNode(chip).performClick()
        waitGone(hqResults)
        waitFor(hasText(label(R.string.find_tap_site)))
    }

    @Test fun anImportLeadsToTheSiteDevices() = ScreenVariant.entries.forEach { variant ->
        val model = importedModel()
        var shown: Long? = null
        showScreen(variant, { SiteImportDialog(model, onClose = {}, onShowDevices = { shown = it }) }) {
            val button = hasText(label(R.string.offline_sites_show_devices)) and hasAnyAncestor(isDialog())
            waitFor(button)
            captureScreen("site-import-done", variant)
            compose.onNode(button).performClick()
            compose.waitForIdle()
            assertEquals(HQ, shown)
            // The dialog closed and starts over next time.
            assertEquals(SiteImportState.Choosing(), model.state)
        }
    }

    @Test fun withoutAWayOnTheImportOnlyCloses() {
        val model = importedModel()
        showScreen(ScreenVariant.PHONE, { SiteImportDialog(model, onClose = {}) }) {
            waitFor(hasText(label(R.string.site_import_close)) and hasAnyAncestor(isDialog()))
            assertNull(compose.onAllNodes(hasText(label(R.string.offline_sites_show_devices))).fetchSemanticsNodes().firstOrNull())
        }
    }

    /** A model whose import finished with the sample HQ (the importer never reads the file). */
    private fun importedModel(): SiteImportViewModel {
        val resolver = app.contentResolver
        val model = SiteImportViewModel()
        model.bind(Any()) { _, _ -> SiteImportResult.Imported(HQ, "HQ", SYNCED_AT, "field.admin") }
        model.picked(resolver, Uri.parse("content://br.com.fieldcompanion.test/hq.rtsite"))
        idleUntil { (model.state as? SiteImportState.Choosing)?.file != null }
        model.import(resolver)
        idleUntil { model.state is SiteImportState.Finished }
        return model
    }

    private fun idleUntil(done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!done()) {
            check(System.currentTimeMillis() < until) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private companion object {
        /** The sample's head office (site id 1, "HQ"). */
        const val HQ = 1L
        val SYNCED_AT = ZonedDateTime.of(2026, 2, 6, 10, 30, 0, 0, ZoneId.of("America/Sao_Paulo")).toInstant().toEpochMilli()
    }
}
