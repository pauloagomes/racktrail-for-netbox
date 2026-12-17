package br.com.fieldcompanion.screenshots

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.fake.FakeFieldRepository
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.PlanImageFiles
import br.com.fieldcompanion.data.local.PlanImageType
import br.com.fieldcompanion.data.model.PlanBackground
import br.com.fieldcompanion.ui.LocalPlanImages
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.PlanRegionDecoder
import br.com.fieldcompanion.ui.openPlanRegionDecoder
import br.com.fieldcompanion.ui.screens.MapsScreen
import br.com.fieldcompanion.ui.screens.PlanDetailCurrent
import br.com.fieldcompanion.ui.screens.PlanImageLoaded
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A floor plan whose background image is much larger than the screen (as a site package or a
 * download brings it): zoomed in, the map shows the image's own detail, not an enlarged preview.
 * The image is drawn here: generic room names, nothing real.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PlanImageDetailTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private val androidDecoder = openPlanRegionDecoder

    @Before fun setUp() {
        fixEnvironment()
        // Robolectric has no real BitmapRegionDecoder (the emulator tests check Android's): decode
        // the image at the sample size and cut the region out, which draws the same pixels.
        openPlanRegionDecoder = ::croppingDecoder
    }

    @After fun tearDown() {
        openPlanRegionDecoder = androidDecoder
    }

    private fun croppingDecoder(bytes: ByteArray): PlanRegionDecoder = object : PlanRegionDecoder {
        override var isClosed = false
        override fun decode(region: android.graphics.Rect, sample: Int): Bitmap? {
            val whole = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val x = region.left / sample
            val y = region.top / sample
            val w = minOf(region.width() / sample, whole.width - x)
            val h = minOf(region.height() / sample, whole.height - y)
            return Bitmap.createBitmap(whole, x, y, w, h).also { if (it !== whole) whole.recycle() }
        }
        override fun close() { isClosed = true }
    }

    /** Offline, the sample's HQ saved with an image background on its first plan. */
    private fun repository(): FakeFieldRepository {
        val sample = InMemoryLocalStore()
        val store = InMemoryLocalStore()
        runBlocking {
            FakeFieldRepository(store = sample, connection = MutableStateFlow(false)).awaitReady()
            val hq = checkNotNull(sample.site(HQ))
            val first = hq.floorPlans.minBy { it.id }
            store.stageSite(HQ).commit(
                hq.copy(
                    syncedAtMillis = SYNCED_AT,
                    floorPlans = listOf(first.copy(background = PlanBackground.Image(PATH))),
                    tiles = hq.tiles.filter { it.floorPlanId == first.id },
                    backgroundFiles = mapOf(first.id to PATH),
                ),
            )
        }
        return FakeFieldRepository(store = store, seedSampleData = false, connection = MutableStateFlow(false))
    }

    private class Files(private val bytes: ByteArray) : PlanImageFiles {
        override suspend fun save(siteId: Long, floorPlanId: Long, type: PlanImageType, bytes: ByteArray) = error("read only")
        override suspend fun read(siteId: Long, path: String): ByteArray? = bytes.takeIf { siteId == HQ && path == PATH }
        override suspend fun delete(paths: Collection<String>) = Unit
        override suspend fun reconcile(referenced: Set<String>) = Unit
    }

    private fun showMap(check: () -> Unit) {
        val repository = repository()
        val files = Files(blueprintPng())
        showScreen(ScreenVariant.PHONE, {
            CompositionLocalProvider(LocalRepository provides repository, LocalPlanImages provides files) {
                MapsScreen(initialPlanId = null, initialTileId = null, onOpenDevice = {}, onOpenRack = {})
            }
        }) { check() }
    }

    private val zoomIn get() = hasContentDescription(app.getString(R.string.a11y_zoom_in))
    private val canvas get() = hasContentDescription(app.getString(R.string.a11y_plan_canvas, PLAN_NAME), substring = true)
    private val detailShown get() = SemanticsMatcher.expectValue(PlanDetailCurrent, true)
    private val imageLoaded get() = SemanticsMatcher.expectValue(PlanImageLoaded, true)

    /** The map with its background decoded, before any zoom (the zoom limit depends on the image). */
    private fun waitForImage() = compose.waitUntil(30_000) { exists(canvas and imageLoaded) }

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun zoomIn(times: Int) = repeat(times) { compose.onNode(zoomIn).performClick() }

    @Test fun zoomedInTheMapShowsTheImageDetail() = showMap {
        waitForImage()
        // Four taps: the old limit was 4x.
        zoomIn(4)
        compose.waitUntil(20_000) { exists(canvas and detailShown) }
        captureScreen("plan-image-detail", ScreenVariant.PHONE)
    }

    @Test fun aLargeImageZoomsFurtherThanBefore() = showMap {
        waitForImage()
        zoomIn(4)
        // Past 4x the button stays on while the image has more detail to show.
        compose.waitUntil(20_000) { exists(zoomIn and isEnabled()) }
        while (exists(zoomIn and isEnabled())) zoomIn(1)
        compose.waitUntil(20_000) { exists(canvas and detailShown) }
        captureScreen("plan-image-detail-max", ScreenVariant.PHONE)
    }

    companion object {
        const val HQ = 1L
        const val PATH = "plan-hq-1.png"
        const val PLAN_NAME = "1st floor"

        /** 2026-02-06 10:30 in São Paulo. */
        val SYNCED_AT = java.time.ZonedDateTime.of(2026, 2, 6, 10, 30, 0, 0, java.time.ZoneId.of("America/Sao_Paulo")).toInstant().toEpochMilli()

        /**
         * A 3200 x 4160 blueprint: walls, doors and small room labels that only read at full size
         * (the whole-image preview is decoded at a quarter of that).
         */
        fun blueprintPng(): ByteArray {
            val w = 3200
            val h = 4160
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(0xFF1B2430.toInt())
            val fine = Paint().apply { color = 0xFF2E3C4E.toInt(); strokeWidth = 2f }
            for (x in 0..w step 40) canvas.drawLine(x.toFloat(), 0f, x.toFloat(), h.toFloat(), fine)
            for (y in 0..h step 40) canvas.drawLine(0f, y.toFloat(), w.toFloat(), y.toFloat(), fine)
            val wall = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFDCE6F2.toInt(); strokeWidth = 10f; style = Paint.Style.STROKE }
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFDCE6F2.toInt(); textSize = 30f; typeface = Typeface.MONOSPACE }
            val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9FB3C8.toInt(); textSize = 20f; typeface = Typeface.MONOSPACE }
            val cols = 4
            val rows = 6
            val rw = w / cols
            val rh = h / rows
            for (r in 0 until rows) for (c in 0 until cols) {
                val l = c * rw + 20f
                val t = r * rh + 20f
                canvas.drawRect(l, t, l + rw - 40f, t + rh - 40f, wall)
                val room = 100 * (r + 1) + c + 1
                canvas.drawText("ROOM $room", l + 30f, t + 60f, text)
                canvas.drawText("Outlets D$room-01 to D$room-12", l + 30f, t + 100f, small)
                canvas.drawText("Ceiling AP mount, cable tray B", l + 30f, t + 130f, small)
                for (o in 0 until 12) {
                    val ox = l + 40f + o * 52f
                    canvas.drawRect(ox, t + rh - 110f, ox + 36f, t + rh - 80f, wall)
                    canvas.drawText("%02d".format(o + 1), ox + 4f, t + rh - 56f, small)
                }
            }
            return ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                bitmap.recycle()
                out.toByteArray()
            }
        }
    }
}
