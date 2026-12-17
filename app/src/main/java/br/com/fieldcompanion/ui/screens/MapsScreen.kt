package br.com.fieldcompanion.ui.screens

import br.com.fieldcompanion.R
import androidx.annotation.StringRes
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.fieldcompanion.data.model.FloorPlan
import br.com.fieldcompanion.data.model.FloorPlanTile
import br.com.fieldcompanion.data.model.PlanBackground
import br.com.fieldcompanion.data.model.TileStatus
import br.com.fieldcompanion.data.model.TileTarget
import br.com.fieldcompanion.data.model.TileType
import br.com.fieldcompanion.ui.Load
import br.com.fieldcompanion.ui.LoadingRow
import br.com.fieldcompanion.ui.LocalMessenger
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.PlanImage
import br.com.fieldcompanion.ui.components.ButtonRow
import br.com.fieldcompanion.ui.components.FullScreenDialog
import br.com.fieldcompanion.ui.components.ButtonStyle
import br.com.fieldcompanion.ui.components.EmptyState
import br.com.fieldcompanion.ui.components.Eyebrow
import br.com.fieldcompanion.ui.components.FieldButton
import br.com.fieldcompanion.ui.components.FilterPill
import br.com.fieldcompanion.ui.components.IconSquareButton
import br.com.fieldcompanion.ui.components.NoteRow
import br.com.fieldcompanion.ui.components.RadiusLg
import br.com.fieldcompanion.ui.components.ScreenTitle
import br.com.fieldcompanion.ui.components.StatusChip
import br.com.fieldcompanion.ui.components.fieldCard
import br.com.fieldcompanion.ui.rememberLoad
import br.com.fieldcompanion.ui.rememberPlanBackground
import br.com.fieldcompanion.ui.theme.Field
import br.com.fieldcompanion.ui.theme.FieldColors
import br.com.fieldcompanion.ui.theme.FieldFonts
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Floor plans from the netbox-map plugin. Opened from the Maps tab (pick a plan) or from a device
 * or rack ("View on map"), which passes [initialPlanId] and [initialTileId] to select and center it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MapsScreen(
    initialPlanId: Long?,
    initialTileId: Long?,
    onOpenDevice: (Long) -> Unit,
    onOpenRack: (Long) -> Unit,
) {
    val repo = LocalRepository.current
    val online by repo.isOnline.collectAsState()
    val downloads by repo.downloads.collectAsState()
    val mapPlugin by repo.mapPluginAvailable.collectAsState()
    val plans by rememberLoad(online, downloads) { repo.floorPlans() }
    val sites by rememberLoad(online, downloads) { repo.availableSites() }

    var planId by rememberSaveable { mutableStateOf(initialPlanId) }
    var selectedTile by rememberSaveable { mutableStateOf(initialTileId) }
    var fullScreen by rememberSaveable { mutableStateOf(false) }
    val viewport = remember { PlanViewport(if (initialTileId != null) 2f else 1f) }
    var centerRequest by remember { mutableStateOf(initialTileId != null) }

    val planList = (plans as? Load.Ready)?.value.orEmpty()
    val siteNames = (sites as? Load.Ready)?.value.orEmpty().associate { it.id to it.name }
    fun planLabel(p: FloorPlan) = "${siteNames[p.siteId] ?: ""} · ${p.name}"

    if (plans is Load.Loading) { LoadingRow(); return }
    if (planList.isEmpty()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ScreenTitle(stringResource(R.string.maps_title))
            when {
                plans is Load.Failed -> EmptyState((plans as Load.Failed).message)
                !mapPlugin -> EmptyState(stringResource(R.string.maps_plugin_missing))
                online -> EmptyState(stringResource(R.string.maps_none))
                else -> EmptyState(stringResource(R.string.maps_offline_no_sites))
            }
        }
        return
    }
    val plan = planList.firstOrNull { it.id == planId } ?: planList.first()
    // Same copy as the plan's size and background: (site, plan) from the list.
    val tiles by rememberLoad(plan.siteId, plan.id, online, downloads) { repo.tiles(plan.siteId, plan.id) }
    val tileList = (tiles as? Load.Ready)?.value.orEmpty()
    val selected = tileList.firstOrNull { it.id == selectedTile }
    val unplaced by rememberLoad(plan.siteId, online, downloads) { repo.unplacedCount(plan.siteId, "access-point") }

    fun switchPlan(id: Long) { planId = id; selectedTile = null; viewport.reset(1f) }
    fun select(t: FloorPlanTile?) { selectedTile = if (t?.id == selectedTile) null else t?.id }

    val plannerProps = PlanProps(
        plan = plan, tiles = tileList, selectedId = selectedTile, viewport = viewport,
        centerRequest = centerRequest, onCentered = { centerRequest = false },
        onTileTap = ::select,
    )

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { ScreenTitle(stringResource(R.string.maps_title), stringResource(if (online) R.string.maps_subtitle else R.string.maps_subtitle_offline)) }
        item {
            FilterPill(planLabel(plan), null, planList.filter { it.id != plan.id }.map(::planLabel), { label ->
                planList.firstOrNull { planLabel(it) == label }?.let { switchPlan(it.id) }
            }, stringResource(R.string.a11y_choose_plan))
        }
        item { Legend() }
        item {
            Box(Modifier.fillMaxWidth().height(460.dp).clip(RadiusLg).border(1.dp, Field.colors.line, RadiusLg)) {
                if (!fullScreen) FloorPlanCanvas(plannerProps)
                MapControls(
                    Modifier.align(Alignment.TopEnd).padding(10.dp),
                    viewport, selected != null,
                    onCenter = { centerRequest = true },
                    fullScreenAction = { fullScreen = true; if (selected != null) centerRequest = true },
                    fullScreen = false,
                )
            }
        }
        item {
            SelectionCard(selected, planList, onOpenDevice, onOpenRack, onGoToPlan = ::switchPlan)
        }
        if (unplaced.let { it is Load.Ready && it.value > 0 }) {
            val n = (unplaced as Load.Ready).value
            item {
                NoteRow(
                    pluralStringResource(R.plurals.maps_unplaced_aps, n, n, siteNames[plan.siteId].orEmpty()),
                    Icons.Filled.WarningAmber, Field.colors.accent,
                )
            }
        }
        // Accessible alternative to the canvas: every selectable tile as a list row.
        item { Eyebrow(stringResource(R.string.maps_on_this_plan)) }
        items(tileList.filter { !it.type.isStructural }, key = { it.id }) { t ->
            PlanItemRow(t, t.id == selectedTile) { select(t); centerRequest = true }
        }
    }

    if (fullScreen) {
        FullScreenPlan(
            props = plannerProps,
            title = planLabel(plan),
            plans = planList.filter { it.id != plan.id }.map(::planLabel),
            onPickPlan = { label -> planList.firstOrNull { planLabel(it) == label }?.let { switchPlan(it.id) } },
            selected = selected,
            onCenter = { centerRequest = true },
            onClose = { fullScreen = false },
            card = {
                SelectionCard(selected, planList, onOpenDevice = { fullScreen = false; onOpenDevice(it) },
                    onOpenRack = { fullScreen = false; onOpenRack(it) }, onGoToPlan = ::switchPlan, floating = true)
            },
        )
    }
}

/* ---------- viewport (zoom & pan) ---------- */

/** Wait after the view stops moving before decoding its part of the background at full resolution. */
private const val DETAIL_DELAY_MS = 150L

class PlanViewport(initialZoom: Float) {
    var zoom by mutableFloatStateOf(initialZoom)
    var offset by mutableStateOf(Offset.Zero)

    /** Largest zoom for the plan on screen: higher when its background image has more detail to show. */
    var maxZoom by mutableFloatStateOf(DEFAULT_MAX)
    fun reset(z: Float) { zoom = z; offset = Offset.Zero }
    companion object {
        const val MIN = 1f
        const val DEFAULT_MAX = 4f

        /** Upper bound of [maxZoom], whatever the image. */
        const val LIMIT = 12f

        /**
         * Zoom at which [image] fills about two screen pixels per image pixel, at [base] screen
         * pixels per plan pixel; [DEFAULT_MAX] at least, [LIMIT] at most.
         */
        fun maxZoomFor(plan: FloorPlan, image: PlanImage?, base: Float): Float {
            if (image == null || !image.hasDetail || !plan.hasSize || base <= 0f) return DEFAULT_MAX
            val density = maxOf(image.width.toFloat() / plan.widthPx, image.height.toFloat() / plan.heightPx)
            return (2f * density / base).coerceIn(DEFAULT_MAX, LIMIT)
        }
    }
}

/** Semantics for tests: true while the canvas shows the background's detail decoded for the current view. */
internal val PlanDetailCurrent = SemanticsPropertyKey<Boolean>("PlanDetailCurrent")

/** Semantics for tests: true once the plan's background image is decoded. */
internal val PlanImageLoaded = SemanticsPropertyKey<Boolean>("PlanImageLoaded")

/**
 * One part of the background at full resolution, decoded for [request], shown for the view at
 * [zoom] and [offset]. [planRect] is where it goes, in plan pixels.
 */
private class PlanDetail(val request: DetailRequest, val bitmap: ImageBitmap, val zoom: Float, val offset: Offset) {
    val planRect get() = request.planRect
}

private data class DetailRequest(val left: Int, val top: Int, val right: Int, val bottom: Int, val sample: Int, val kx: Float, val ky: Float) {
    val region get() = android.graphics.Rect(left, top, right, bottom)
    val planRect get() = Rect(left / kx, top / ky, right / kx, bottom / ky)
}

/**
 * The part of [image] that the view shows at [scale] screen pixels per plan pixel and [offset], and
 * the sample size that keeps it sharp; null when the whole-image preview is already sharp enough.
 */
private fun detailRequest(plan: FloorPlan, image: PlanImage, scale: Float, offset: Offset, viewW: Float, viewH: Float): DetailRequest? {
    if (!image.hasDetail || !plan.hasSize || scale <= 0f) return null
    // Screen pixels per preview pixel: up to a little over 1, the preview is sharp.
    if (scale * plan.widthPx / image.preview.width <= 1.2f) return null
    val kx = image.width.toFloat() / plan.widthPx
    val ky = image.height.toFloat() / plan.heightPx
    val left = (-offset.x / scale).coerceIn(0f, plan.widthPx.toFloat())
    val top = (-offset.y / scale).coerceIn(0f, plan.heightPx.toFloat())
    val right = ((viewW - offset.x) / scale).coerceIn(0f, plan.widthPx.toFloat())
    val bottom = ((viewH - offset.y) / scale).coerceIn(0f, plan.heightPx.toFloat())
    val sample = PlanImage.sampleFor(maxOf(kx, ky) / scale)
    // No better than the preview at this sample size.
    if (sample >= image.width / image.preview.width) return null
    val r = DetailRequest(
        floor(left * kx).toInt().coerceIn(0, image.width), floor(top * ky).toInt().coerceIn(0, image.height),
        ceil(right * kx).toInt().coerceIn(0, image.width), ceil(bottom * ky).toInt().coerceIn(0, image.height),
        sample, kx, ky,
    )
    return r.takeIf { it.right > it.left && it.bottom > it.top }
}

private class PlanProps(
    val plan: FloorPlan,
    val tiles: List<FloorPlanTile>,
    val selectedId: Long?,
    val viewport: PlanViewport,
    val centerRequest: Boolean,
    val onCentered: () -> Unit,
    val onTileTap: (FloorPlanTile?) -> Unit,
)

private fun FloorPlanTile.rect(ts: Float) = Rect(x * ts, y * ts, (x + width) * ts, (y + height) * ts)

/** Hit area in plan pixels: small markers get a generous target so they're easy to tap with gloves. */
private fun FloorPlanTile.hitRect(ts: Float): Rect {
    val r = rect(ts)
    val min = ts * 2.2f
    return if (r.width >= min && r.height >= min) r.inflate(ts * 0.25f)
    else Rect(center = r.center, radius = maxOf(min, r.maxDimension) / 2f)
}

@Composable
private fun FloorPlanCanvas(props: PlanProps, modifier: Modifier = Modifier) {
    val c = Field.colors
    val measurer = rememberTextMeasurer()
    val vp = props.viewport
    val plan = props.plan
    val background by rememberPlanBackground(plan)
    var detail by remember(background) { mutableStateOf<PlanDetail?>(null) }
    // For tests: flips once per change, so panning doesn't recompose the canvas every frame.
    val detailCurrentState = remember(background) {
        derivedStateOf { detail.let { it != null && it.zoom == vp.zoom && it.offset == vp.offset } }
    }
    val detailCurrent = detailCurrentState.value
    val imageLoaded = background != null
    val canvasLabel = stringResource(R.string.a11y_plan_canvas, plan.name)
    val typeLabels = TileType.entries.associateWith { stringResource(it.labelRes()) }
    // A plan saved with width or tile size 0 would divide by zero below.
    if (!plan.hasSize) {
        Box(modifier.fillMaxSize().background(c.sunk).padding(16.dp), contentAlignment = Alignment.Center) {
            EmptyState(stringResource(R.string.maps_no_size))
        }
        return
    }
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1600), RepeatMode.Restart), label = "pulse",
    )

    BoxWithConstraints(modifier.fillMaxSize().background(c.sunk).clipToBounds()) {
        val density = LocalDensity.current
        val viewW = with(density) { maxWidth.toPx() }
        val viewH = with(density) { maxHeight.toPx() }
        // At zoom 1 the plan fits the viewport width.
        val base = plan.fitScale(viewW) ?: 1f

        LaunchedEffect(plan, background, base) {
            vp.maxZoom = PlanViewport.maxZoomFor(plan, background, base)
            if (vp.zoom > vp.maxZoom) vp.zoom = vp.maxZoom
        }

        // Zoomed in past the preview's own resolution: decode the visible part of the full image,
        // once the view has stopped moving. The preview stays underneath while it decodes.
        LaunchedEffect(plan, background, base, viewW, viewH) {
            val image = background ?: return@LaunchedEffect
            if (!image.hasDetail) return@LaunchedEffect
            snapshotFlow { vp.zoom to vp.offset }.collectLatest { (z, o) ->
                delay(DETAIL_DELAY_MS)
                val request = detailRequest(plan, image, base * z, o, viewW, viewH)
                if (request == null) { detail = null; return@collectLatest }
                val current = detail
                if (current != null && current.request == request) {
                    detail = PlanDetail(request, current.bitmap, z, o)
                    return@collectLatest
                }
                val bitmap = withContext(Dispatchers.Default) { image.detail(request.region, request.sample) }
                detail = bitmap?.let { PlanDetail(request, it, z, o) }
            }
        }

        fun clamp(o: Offset, z: Float): Offset {
            val w = plan.widthPx * base * z
            val h = plan.heightPx * base * z
            val minX = minOf(0f, viewW - w); val minY = minOf(0f, viewH - h)
            return Offset(o.x.coerceIn(minX, 0f), o.y.coerceIn(minY, 0f))
        }

        LaunchedEffect(props.centerRequest, props.selectedId, plan.id) {
            if (props.centerRequest) {
                props.tiles.firstOrNull { it.id == props.selectedId }?.let { t ->
                    val ctr = t.rect(plan.tileSize.toFloat()).center * (base * vp.zoom)
                    vp.offset = clamp(Offset(viewW / 2 - ctr.x, viewH / 2 - ctr.y), vp.zoom)
                }
                props.onCentered()
            }
        }

        Canvas(
            Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = canvasLabel
                    this[PlanImageLoaded] = imageLoaded
                    this[PlanDetailCurrent] = detailCurrent
                }
                .pointerInput(plan.id, base) {
                    detectTransformGestures { centroid, pan, gestureZoom, _ ->
                        val newZoom = (vp.zoom * gestureZoom).coerceIn(PlanViewport.MIN, vp.maxZoom)
                        val k = newZoom / vp.zoom
                        // Keep the point under the fingers still while zooming.
                        val o = (vp.offset - centroid) * k + centroid + pan
                        vp.zoom = newZoom
                        vp.offset = clamp(o, newZoom)
                    }
                }
                .pointerInput(plan.id, base, props.tiles) {
                    detectTapGestures { tap ->
                        val s = base * vp.zoom
                        val p = (tap - vp.offset) / s
                        val ts = plan.tileSize.toFloat()
                        val hit = props.tiles.filter { !it.type.isStructural }
                            .sortedBy { it.width * it.height } // smallest first: markers win over racks
                            .firstOrNull { it.hitRect(ts).contains(p) }
                        props.onTileTap(hit)
                    }
                },
        ) {
            val s = base * vp.zoom
            withTransform({ translate(vp.offset.x, vp.offset.y); scale(s, s, pivot = Offset.Zero) }) {
                drawPlan(plan, background, detail, typeLabels, props.tiles, props.selectedId, c, measurer, pulse)
            }
        }
    }
}

private fun DrawScope.drawPlan(
    plan: FloorPlan,
    background: PlanImage?,
    detail: PlanDetail?,
    typeLabels: Map<TileType, String>,
    tiles: List<FloorPlanTile>,
    selectedId: Long?,
    c: FieldColors,
    tm: TextMeasurer,
    pulse: Float,
) {
    val ts = plan.tileSize.toFloat()
    val dpx = density // DrawTransform lambdas cannot read DrawScope.density implicitly
    // Text sizes are in plan units so labels scale with the plan, like the netbox-map canvas.
    fun label(text: String, center: Offset, color: Color, size: Float = 9.5f, weight: FontWeight = FontWeight.SemiBold, mono: Boolean = true) {
        val style = TextStyle(color = color, fontSize = (size * density).toSp(), fontWeight = weight, fontFamily = if (mono) FieldFonts.data else FieldFonts.ui, textAlign = TextAlign.Center)
        val layout = tm.measure(text, style)
        // Measured at density scale; draw in plan units by shrinking back.
        withTransform({ scale(1f / dpx, 1f / dpx, pivot = center) }) {
            drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f))
        }
    }

    // Background: blueprint image (production) or room sketch (sample data).
    when (val bg = plan.background) {
        is PlanBackground.Sketch -> bg.rooms.forEach { r ->
            val rect = Rect(r.x.toFloat(), r.y.toFloat(), (r.x + r.w).toFloat(), (r.y + r.h).toFloat())
            drawRoundRect(if (r.corridor) c.bg else c.surface, rect.topLeft, rect.size, CornerRadius(6f))
            drawRoundRect(
                c.line2, rect.topLeft, rect.size, CornerRadius(6f),
                style = Stroke(2f, pathEffect = if (r.corridor) PathEffect.dashPathEffect(floatArrayOf(4f, 4f)) else null),
            )
            val t = tm.measure(r.label.uppercase(), TextStyle(color = c.faint, fontSize = (11f * density).toSp(), fontWeight = FontWeight.SemiBold))
            withTransform({ scale(1f / dpx, 1f / dpx, pivot = Offset(rect.left + 10f, rect.top + 8f)) }) {
                drawText(t, topLeft = Offset(rect.left + 10f, rect.top + 8f))
            }
        }
        // netbox-map scales the background image to the whole grid (grid × tile size).
        is PlanBackground.Image, null -> {
            drawRect(c.surface, size = Size(plan.widthPx.toFloat(), plan.heightPx.toFloat()))
            if (background != null) drawImage(
                background.preview,
                dstSize = IntSize(plan.widthPx, plan.heightPx),
                alpha = 0.85f,
                filterQuality = FilterQuality.Medium,
            )
            // The visible part at full resolution, over the preview, drawn the same way.
            if (background != null && detail != null) {
                val r = detail.planRect
                drawRect(c.surface, r.topLeft, r.size)
                withTransform({
                    translate(r.left, r.top)
                    scale(r.width / detail.bitmap.width, r.height / detail.bitmap.height, pivot = Offset.Zero)
                }) {
                    drawImage(
                        detail.bitmap,
                        dstSize = IntSize(detail.bitmap.width, detail.bitmap.height),
                        alpha = 0.85f,
                        filterQuality = FilterQuality.Medium,
                    )
                }
            }
        }
    }

    // Tile grid, as in the netbox-map editor.
    for (gx in 0..plan.gridWidth) drawLine(c.line.copy(alpha = 0.5f), Offset(gx * ts, 0f), Offset(gx * ts, plan.heightPx.toFloat()), 0.6f)
    for (gy in 0..plan.gridHeight) drawLine(c.line.copy(alpha = 0.5f), Offset(0f, gy * ts), Offset(plan.widthPx.toFloat(), gy * ts), 0.6f)

    // Structural tiles under markers.
    val (structural, markers) = tiles.partition { it.type.isStructural }
    structural.forEach { t ->
        val r = t.rect(ts)
        val tint = if (t.type == TileType.DOOR) c.drop else c.link
        drawRoundRect(tint.copy(alpha = 0.16f), r.topLeft, r.size, CornerRadius(2f))
        drawRoundRect(tint, r.topLeft, r.size, CornerRadius(2f), style = Stroke(1.2f))
        if (t.label.isNotBlank()) label(t.label, r.center, c.soft, 9f)
    }

    markers.forEach { t ->
        val r = t.rect(ts)
        val sel = t.id == selectedId
        val planned = t.status == TileStatus.PLANNED
        val dash = PathEffect.dashPathEffect(floatArrayOf(3f, 3f))
        when (t.type) {
            TileType.RACK -> {
                drawRoundRect(if (sel) c.accent else c.surface2, r.topLeft, r.size, CornerRadius(4f))
                drawRoundRect(if (sel) c.accent else c.soft, r.topLeft, r.size, CornerRadius(4f), style = Stroke(2f))
                val u = (t.utilization ?: 0.0).toFloat()
                val heat = when { u >= 90 -> c.hot; u >= 50 -> c.warm; else -> c.ok }
                drawRoundRect(heat, Offset(r.left + 4f, r.bottom - 8f), Size((r.width - 8f) * maxOf(u, 4f) / 100f, 4f), CornerRadius(2f))
                label(t.label.ifBlank { t.assignedDisplay ?: typeLabels.getValue(t.type) }, Offset(r.center.x, r.center.y - 3f), if (sel) c.accentInk else c.fg, 10f)
            }
            TileType.AP -> {
                val ctr = r.center
                if (sel) drawCircle(c.accent.copy(alpha = 0.9f * (1 - pulse)), 13f * (1 + 1.6f * pulse), ctr, style = Stroke(3f))
                if (planned) drawCircle(c.muted, 13f, ctr, style = Stroke(2f, pathEffect = dash))
                else drawCircle(if (sel) c.accent else c.ap, 13f, ctr)
                val g = if (planned) c.muted else c.bg
                drawArc(g, 200f, 140f, false, Offset(ctr.x - 8f, ctr.y - 7f), Size(16f, 16f), style = Stroke(2f, cap = StrokeCap.Round))
                drawArc(g, 200f, 140f, false, Offset(ctr.x - 4.5f, ctr.y - 2f), Size(9f, 9f), style = Stroke(2f, cap = StrokeCap.Round))
                drawCircle(g, 1.8f, Offset(ctr.x, ctr.y + 5f))
                label(t.label.ifBlank { t.assignedDisplay ?: typeLabels.getValue(t.type) }, Offset(ctr.x, ctr.y + 26f), when { sel -> c.accent; planned -> c.muted; else -> c.soft })
            }
            TileType.FLOORPLAN_LINK -> {
                drawRoundRect((if (sel) c.accent else c.floorLink).copy(alpha = if (sel) 1f else 0.18f), r.topLeft, r.size, CornerRadius(6f))
                drawRoundRect(if (sel) c.accent else c.floorLink, r.topLeft, r.size, CornerRadius(6f), style = Stroke(2f))
                val p = Path().apply {
                    val o = r.center - Offset(8f, 8f)
                    moveTo(o.x, o.y + 16f); lineTo(o.x + 5f, o.y + 16f); lineTo(o.x + 5f, o.y + 11f)
                    lineTo(o.x + 10f, o.y + 11f); lineTo(o.x + 10f, o.y + 6f); lineTo(o.x + 16f, o.y + 6f)
                }
                drawPath(p, if (sel) c.accentInk else c.floorLink, style = Stroke(2.2f, cap = StrokeCap.Round))
                label(t.label.ifBlank { t.assignedDisplay ?: typeLabels.getValue(t.type) }, Offset(r.center.x, r.bottom + 10f), if (sel) c.accent else c.soft)
            }
            else -> {
                // Drops, printers, cameras, custom markers: 18 × 18 square.
                val sq = Rect(center = r.center, radius = 9f)
                val fill = if (t.type == TileType.DROP) c.drop else c.surface2
                if (sel) drawRoundRect(c.accent.copy(alpha = 0.9f * (1 - pulse)), sq.inflate(8f * pulse).topLeft, sq.inflate(8f * pulse).size, CornerRadius(4f), style = Stroke(3f))
                if (planned) drawRoundRect(c.muted, sq.topLeft, sq.size, CornerRadius(4f), style = Stroke(2f, pathEffect = dash))
                else {
                    drawRoundRect(if (sel) c.accent else fill, sq.topLeft, sq.size, CornerRadius(4f))
                    if (t.type != TileType.DROP) drawRoundRect(c.soft, sq.topLeft, sq.size, CornerRadius(4f), style = Stroke(1.5f))
                }
                label(t.label.ifBlank { t.assignedDisplay ?: typeLabels.getValue(t.type) }, Offset(r.center.x, r.center.y + 20f), if (sel) c.accent else c.soft)
            }
        }
    }
}

/* ---------- controls, legend, selection ---------- */

@Composable
private fun MapControls(
    modifier: Modifier,
    vp: PlanViewport,
    hasSelection: Boolean,
    onCenter: () -> Unit,
    fullScreenAction: () -> Unit,
    fullScreen: Boolean,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        IconSquareButton(
            if (fullScreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
            stringResource(if (fullScreen) R.string.a11y_exit_full_screen else R.string.a11y_full_screen),
            fullScreenAction, size = 44.dp,
        )
        Box(Modifier.height(4.dp))
        IconSquareButton(Icons.Filled.Add, stringResource(R.string.a11y_zoom_in), { zoomBy(vp, 1.5f) }, size = 44.dp, enabled = vp.zoom < vp.maxZoom)
        IconSquareButton(Icons.Filled.Remove, stringResource(R.string.a11y_zoom_out), { zoomBy(vp, 1 / 1.5f) }, size = 44.dp, enabled = vp.zoom > PlanViewport.MIN)
        if (hasSelection) IconSquareButton(Icons.Filled.MyLocation, stringResource(R.string.a11y_center_selection), onCenter, size = 44.dp)
    }
}

/** Button zoom keeps the top-left anchored; the canvas clamps on the next gesture or center request. */
private fun zoomBy(vp: PlanViewport, factor: Float) {
    val z = (vp.zoom * factor).coerceIn(PlanViewport.MIN, vp.maxZoom)
    vp.offset = vp.offset * (z / vp.zoom)
    vp.zoom = z
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend() {
    val c = Field.colors
    @Composable
    fun item(label: String, swatch: @Composable () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        swatch(); Text(label, style = Field.type.caption, color = c.muted)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(stringResource(R.string.tile_rack)) { Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(c.surface2).border(2.dp, c.soft, RoundedCornerShape(3.dp))) }
        item(stringResource(R.string.tile_ap)) { Box(Modifier.size(12.dp).clip(CircleShape).background(c.ap)) }
        item(stringResource(R.string.tile_drop)) { Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(c.drop)) }
        item(stringResource(R.string.legend_floor_link)) { Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).border(2.dp, c.floorLink, RoundedCornerShape(3.dp))) }
        item(stringResource(R.string.planned)) { Box(Modifier.size(12.dp).clip(CircleShape).border(2.dp, c.muted, CircleShape)) }
    }
}

@Composable
private fun PlanItemRow(t: FloorPlanTile, selected: Boolean, onClick: () -> Unit) {
    val c = Field.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .fieldCard(borderColor = if (selected) c.accent else c.line)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.a11y_show_on_map), onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val dot = when (t.type) { TileType.AP -> c.ap; TileType.DROP -> c.drop; TileType.FLOORPLAN_LINK -> c.floorLink; TileType.RACK -> c.soft; else -> c.muted }
        Box(Modifier.size(12.dp).clip(CircleShape).background(dot))
        Column(Modifier.weight(1f)) {
            Text(t.displayTitle(), style = Field.type.bodyStrong, color = c.fg)
            Text(if (t.status == TileStatus.PLANNED) stringResource(R.string.tile_type_planned, stringResource(t.type.labelRes())) else stringResource(t.type.labelRes()), style = Field.type.caption, color = c.muted)
        }
    }
}

@Composable
private fun SelectionCard(
    t: FloorPlanTile?,
    plans: List<FloorPlan>,
    onOpenDevice: (Long) -> Unit,
    onOpenRack: (Long) -> Unit,
    onGoToPlan: (Long) -> Unit,
    floating: Boolean = false,
) {
    val repo = LocalRepository.current
    val messenger = LocalMessenger.current
    val c = Field.colors
    val work by repo.workList.collectAsState()
    val scope = rememberCoroutineScope()
    val shell = Modifier.fillMaxWidth().then(if (floating) Modifier.shadow(16.dp, RadiusLg) else Modifier)

    if (t == null) {
        Box(shell.clip(RadiusLg).background(if (floating) c.surface else Color.Transparent)) {
            NoteRow(stringResource(R.string.maps_tap_hint), Icons.Filled.Place)
        }
        return
    }
    Column(shell.fieldCard(shape = RadiusLg).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Eyebrow(stringResource(t.type.labelRes()))
                Text(t.displayTitle(), style = Field.type.name.copy(fontSize = 20.sp), color = c.fg)
                val detail = when (val tg = t.target) {
                    is TileTarget.RackTarget -> t.utilization?.let { stringResource(R.string.tile_used, it.toString()) }
                    is TileTarget.DeviceTarget -> null
                    is TileTarget.FrontPortTarget -> stringResource(R.string.tile_front_port, t.assignedDisplay.orEmpty())
                    null -> when {
                        t.type == TileType.FLOORPLAN_LINK -> plans.firstOrNull { it.id == t.linkedFloorPlanId }?.let { stringResource(R.string.tile_leads_to, it.name) }
                        t.status == TileStatus.PLANNED -> stringResource(R.string.tile_not_installed)
                        else -> stringResource(R.string.tile_marker_only)
                    }
                }
                detail?.let { Text(it, style = Field.type.mono, color = c.muted) }
            }
            if (t.status == TileStatus.PLANNED) StatusChip(stringResource(R.string.planned), c.accentBg, c.accentSoft)
        }
        when (val tg = t.target) {
            is TileTarget.RackTarget -> FieldButton(stringResource(R.string.open_rack), { onOpenRack(tg.rackId) }, Modifier.fillMaxWidth(), Icons.Filled.Dns, ButtonStyle.Primary)
            is TileTarget.DeviceTarget -> ButtonRow {
                FieldButton(stringResource(R.string.open_device), { onOpenDevice(tg.deviceId) }, Modifier.weight(1f))
                val added = work.any { it.deviceId == tg.deviceId }
                val title = t.displayTitle()
                val failedText = stringResource(R.string.maps_add_failed, title)
                val addedText = stringResource(R.string.work_added, title)
                FieldButton(
                    stringResource(if (added) R.string.maps_in_work_list else R.string.maps_add_to_list),
                    {
                        if (!added) scope.launch {
                            // The work list keeps a copy of the device's name and location (FR-13).
                            val item = repo.workListItems(listOf(tg.deviceId)).firstOrNull()
                            if (item == null) {
                                messenger.show(failedText, null)
                            } else {
                                repo.addToWorkList(item); messenger.show(addedText, null)
                            }
                        }
                    },
                    Modifier.weight(1f), if (added) Icons.Filled.Check else Icons.Filled.Add,
                    if (added) ButtonStyle.Added else ButtonStyle.Primary,
                )
            }
            is TileTarget.FrontPortTarget -> FieldButton(stringResource(R.string.open_patch_panel), { onOpenDevice(tg.deviceId) }, Modifier.fillMaxWidth(), style = ButtonStyle.Primary)
            null -> t.linkedFloorPlanId?.let { id ->
                val to = plans.firstOrNull { it.id == id }
                if (to != null) FieldButton(stringResource(R.string.maps_go_to, to.name), { onGoToPlan(id) }, Modifier.fillMaxWidth(), Icons.Filled.Map, ButtonStyle.Primary)
            }
        }
    }
}

/* ---------- full screen ---------- */

@Composable
private fun FullScreenPlan(
    props: PlanProps,
    title: String,
    plans: List<String>,
    onPickPlan: (String) -> Unit,
    selected: FloorPlanTile?,
    onCenter: () -> Unit,
    onClose: () -> Unit,
    card: @Composable () -> Unit,
) {
    // Keep the map immersive. Swiping from an edge brings the system bars back briefly.
    FullScreenDialog(onDismissRequest = onClose, immersive = true) {
        val c = Field.colors
        Box(Modifier.fillMaxSize().background(c.bg)) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().background(c.sunk).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    IconSquareButton(Icons.Filled.FullscreenExit, stringResource(R.string.a11y_exit_full_screen), onClose, size = 48.dp)
                    FilterPill(title, null, plans, { it?.let(onPickPlan) }, stringResource(R.string.a11y_choose_plan))
                }
                Box(Modifier.weight(1f)) {
                    FloorPlanCanvas(props)
                    MapControls(
                        Modifier.align(Alignment.TopEnd).padding(12.dp),
                        props.viewport, selected != null, onCenter, onClose, fullScreen = true,
                    )
                    Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)) { card() }
                }
            }
        }
    }
}

/** Name of each netbox-map tile type on screen (the core model keeps only the slug). */
@StringRes
private fun TileType.labelRes(): Int = when (this) {
    TileType.RACK -> R.string.tile_rack
    TileType.AP -> R.string.tile_ap
    TileType.DROP -> R.string.tile_drop
    TileType.FLOORPLAN_LINK -> R.string.tile_floorplan_link
    TileType.CAMERA -> R.string.tile_camera
    TileType.PRINTER -> R.string.tile_printer
    TileType.SWITCH -> R.string.tile_switch
    TileType.UPS -> R.string.tile_ups
    TileType.WALL -> R.string.tile_wall
    TileType.DOOR -> R.string.tile_door
    TileType.COOLING -> R.string.tile_cooling
    TileType.POWER -> R.string.tile_power
    TileType.AISLE -> R.string.tile_aisle
    TileType.COLUMN -> R.string.tile_column
    TileType.OTHER -> R.string.tile_other
}

/** Same precedence as netbox-map: a custom label, then the assigned object's name, then the type. */
@Composable
private fun FloorPlanTile.displayTitle(): String = label.ifBlank { assignedDisplay ?: stringResource(type.labelRes()) }
