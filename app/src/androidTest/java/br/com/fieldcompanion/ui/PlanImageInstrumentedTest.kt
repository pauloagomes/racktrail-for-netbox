package br.com.fieldcompanion.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android's BitmapRegionDecoder behind plan backgrounds: a large image keeps its full-resolution
 * detail (the preview alone loses a 2-pixel line), and a small one needs no region decoder.
 */
@RunWith(AndroidJUnit4::class)
class PlanImageInstrumentedTest {

    /** A dark [w] x [h] image with one 2-pixel-wide orange line at x = [lineX]. */
    private fun png(w: Int, h: Int, lineX: Int = 1001, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): ByteArray {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.rgb(20, 30, 40))
            drawRect(lineX.toFloat(), 0f, lineX + 2f, h.toFloat(), Paint().apply { color = Color.rgb(255, 160, 0) })
        }
        return ByteArrayOutputStream().use { out ->
            check(bitmap.compress(format, 100, out))
            bitmap.recycle()
            out.toByteArray()
        }
    }

    @Test fun aLargeImageDecodesItsDetail() {
        val image = decodePlanImage(png(3200, 4160))
        assertNotNull(image)
        assertEquals(3200, image!!.width)
        assertEquals(4160, image.height)
        assertTrue(image.hasDetail)
        assertTrue(image.preview.width <= 2048 && image.preview.height <= 2048)

        val part = image.detail(Rect(990, 100, 1020, 140), sample = 1)
        assertNotNull(part)
        val bitmap = part!!.asAndroidBitmap()
        assertEquals(30, bitmap.width)
        assertEquals(40, bitmap.height)
        // The line, full width and colour, at x 1001-1002 of the image (11-12 of the part).
        assertEquals(Color.rgb(255, 160, 0), bitmap.getPixel(11, 20))
        assertEquals(Color.rgb(255, 160, 0), bitmap.getPixel(12, 20))
        assertEquals(Color.rgb(20, 30, 40), bitmap.getPixel(5, 20))
        image.close()
        assertNull(image.detail(Rect(990, 100, 1020, 140), sample = 1))
    }

    @Test fun aJpegAndASubsampledPartDecodeToo() {
        val image = decodePlanImage(png(4000, 3000, format = Bitmap.CompressFormat.JPEG))
        assertNotNull(image)
        assertTrue(image!!.hasDetail)
        val part = image.detail(Rect(0, 0, 2000, 1000), sample = 2)
        assertEquals(1000, part!!.asAndroidBitmap().width)
        image.close()
    }

    @Test fun aSmallImageNeedsNoRegionDecoder() {
        val image = decodePlanImage(png(1600, 1200, lineX = 10))
        assertNotNull(image)
        assertFalse(image!!.hasDetail)
        assertEquals(1600, image.preview.width)
    }

    @Test fun anOverlyLargeRegionIsRefused() {
        val image = decodePlanImage(png(3200, 4160))!!
        // 3200 x 4160 at sample 1 is over the 6 million pixels a decode may hold.
        assertNull(image.detail(Rect(0, 0, 3200, 4160), sample = 1))
        image.close()
    }
}
