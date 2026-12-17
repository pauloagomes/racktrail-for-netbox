package br.com.fieldcompanion.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.ui.theme.FieldTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On a device: tapping the open tab leaves a pushed screen (bug: Offline sites stayed after an
 * import and Find did nothing), and "See devices" lists a saved site on Find. Sample inventory only.
 */
@RunWith(AndroidJUnit4::class)
class FieldTabsInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val site = mutableStateOf<Long?>(null)

    @After fun stop() = scope.cancel()

    private fun label(id: Int, vararg args: Any) = compose.activity.getString(id, *args)
    private val res get() = compose.activity.resources
    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { exists(matcher) }
    private fun waitGone(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { !exists(matcher) }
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

    /** The sample, offline: HQ and Downtown Branch are saved on the phone. */
    private fun showTabs() {
        val repository = FakeFieldRepository(appScope = scope, connection = MutableStateFlow(false))
        compose.setContent {
            FieldTheme {
                CompositionLocalProvider(LocalRepository provides repository) {
                    val nav = rememberNavController()
                    Column(Modifier.fillMaxSize()) { FieldTabs(nav, site.value) { site.value = it } }
                }
            }
        }
        waitFor(findTitle)
    }

    private fun openOfflineSites() {
        compose.onNode(hasContentDescription(label(R.string.offline_sites_title)) and hasClickAction()).performClick()
        waitFor(importAction)
    }

    @Test fun tappingTheOpenTabLeavesOfflineSites() {
        showTabs()
        openOfflineSites()
        tab(R.string.tab_find).performClick()
        waitGone(importAction)
        waitFor(findTitle)
    }

    @Test fun anotherTabKeepsItsScreenAndASecondTapGoesToTheTop() {
        showTabs()
        openOfflineSites()
        tab(R.string.racks_title).performClick()
        waitGone(importAction)
        tab(R.string.tab_find).performClick()
        waitFor(importAction)
        tab(R.string.tab_find).performClick()
        waitGone(importAction)
        waitFor(findTitle)
    }

    @Test fun seeDevicesListsTheSavedSiteOnFind() {
        showTabs()
        openOfflineSites()
        val seeDevices = hasContentDescription(label(R.string.a11y_offline_sites_show_devices, "HQ"))
        scrollTo(seeDevices)
        compose.onNode(seeDevices).performClick()
        waitFor(hqResults)
        waitGone(importAction)
        compose.waitUntil(5_000) { site.value == null }
        assertNull(site.value)
    }
}
