package br.com.fieldcompanion.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import br.com.fieldcompanion.data.local.PlanImageFiles
import br.com.fieldcompanion.data.local.PlanImageLimits
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.PlanBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Encrypted plan image files of the signed-in session (null with sample data). */
val LocalPlanImages = compositionLocalOf<PlanImageFiles?> { null }

/** Longest side, in pixels, the whole plan background is decoded to. A 4096² ARGB bitmap would be 64 MB. */
private const val MAX_DECODE_PX = 2048

/** Most pixels one detail decode may hold (about 24 MB in ARGB), whatever the screen. */
private const val MAX_DETAIL_PIXELS = 6_000_000L

/** Decodes parts of one encoded image at full resolution. */
internal interface PlanRegionDecoder {
    val isClosed: Boolean

    /** The part [region] (image pixels), subsampled by [sample]; null when it can't be decoded. */
    fun decode(region: Rect, sample: Int): Bitmap?
    fun close()
}

/**
 * Opens a [PlanRegionDecoder] for an encoded image, or null. Android's [BitmapRegionDecoder];
 * screenshot tests swap it, because Robolectric has no real one.
 */
@VisibleForTesting
internal var openPlanRegionDecoder: (ByteArray) -> PlanRegionDecoder? = ::androidRegionDecoder

/**
 * A plan background. [preview] is the whole image, subsampled to [MAX_DECODE_PX] on its longest
 * side. [detail] decodes one part of the full-size image, so a zoomed-in plan shows the image's own
 * resolution instead of an enlarged preview. [width] and [height] are the image's full size.
 */
class PlanImage internal constructor(
    val preview: ImageBitmap,
    val width: Int,
    val height: Int,
    private val decoder: PlanRegionDecoder?,
) {
    /** True when [detail] can decode parts of the full image (the preview was subsampled). */
    val hasDetail: Boolean get() = decoder != null

    /**
     * The part [region] of the full image (in image pixels), subsampled by [sample] (a power of 2),
     * or null when it can't be decoded. Thread-safe; call it off the main thread.
     */
    fun detail(region: Rect, sample: Int): ImageBitmap? {
        val d = decoder ?: return null
        if (region.isEmpty) return null
        if (region.width().toLong() / sample * (region.height().toLong() / sample) > MAX_DETAIL_PIXELS) return null
        return try {
            synchronized(this) {
                if (d.isClosed) null
                else d.decode(region, sample)?.asImageBitmap()
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    internal fun close() = synchronized(this) { decoder?.close() }

    companion object {
        /**
         * The sample size for a [detail] shown at [imagePxPerScreenPx] image pixels per screen pixel:
         * the largest power of 2 that keeps at least about two image pixels for every three on screen.
         */
        fun sampleFor(imagePxPerScreenPx: Float): Int {
            var sample = 1
            while (sample * 2 <= imagePxPerScreenPx * 1.5f) sample *= 2
            return sample
        }
    }
}

/**
 * The plan's downloaded background: decrypted into memory (nothing plain touches the disk), its
 * declared size checked against [PlanImageLimits] before decoding, then decoded off the main thread
 * with subsampling. Null while loading, or when there is no usable image: the map draws its grid.
 */
@SuppressLint("ProduceStateDoesNotAssignValue") // false positive with Kotlin 2.1: the lambda does assign value
@Composable
fun rememberPlanBackground(plan: FloorPlan): State<PlanImage?> {
    val files = LocalPlanImages.current
    val path = (plan.background as? PlanBackground.Image)?.source
    val state = produceState<PlanImage?>(null, files, plan.siteId, path) {
        value = null
        value = if (files == null || path == null) null else withContext(Dispatchers.IO) {
            files.read(plan.siteId, path)?.let(::decodePlanImage)
        }
    }
    val image = state.value
    // The region decoder holds the encoded image in native memory: free it with the image.
    DisposableEffect(image) { onDispose { image?.close() } }
    return state
}

internal fun decodePlanImage(bytes: ByteArray): PlanImage? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    // Again on the decoder's own reading, also for a copy saved before the limits existed.
    if (!PlanImageLimits.ok(bounds.outWidth, bounds.outHeight)) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_DECODE_PX) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val preview = try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    } catch (_: OutOfMemoryError) {
        null
    } ?: return null
    // Only worth it when the preview was subsampled: otherwise it already has every pixel.
    val decoder = if (sample > 1) openPlanRegionDecoder(bytes) else null
    return PlanImage(preview, bounds.outWidth, bounds.outHeight, decoder)
}

private fun androidRegionDecoder(bytes: ByteArray): PlanRegionDecoder? {
    val decoder = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
        } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    } ?: return null
    return object : PlanRegionDecoder {
        override val isClosed: Boolean get() = decoder.isRecycled
        override fun decode(region: Rect, sample: Int): Bitmap? =
            decoder.decodeRegion(region, BitmapFactory.Options().apply { inSampleSize = sample })
        override fun close() = decoder.recycle()
    }
}
