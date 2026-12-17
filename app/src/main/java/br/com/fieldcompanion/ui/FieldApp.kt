package br.com.fieldcompanion.ui

import android.annotation.SuppressLint
import br.com.fieldcompanion.R
import androidx.annotation.StringRes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import br.com.fieldcompanion.data.local.PlanImageFiles
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.MapRef
import br.com.fieldcompanion.data.model.PortKind
import br.com.fieldcompanion.store.RoomLocalStore
import br.com.fieldcompanion.ui.components.ActivityOverlayLayout
import br.com.fieldcompanion.ui.components.FieldTopBar
import br.com.fieldcompanion.ui.screens.OfflineSitesScreen
import br.com.fieldcompanion.ui.screens.DevicePingViewModel
import br.com.fieldcompanion.ui.screens.DeviceScreen
import br.com.fieldcompanion.ui.screens.FindScreen
import br.com.fieldcompanion.ui.screens.MapsScreen
import br.com.fieldcompanion.ui.screens.RackScreen
import br.com.fieldcompanion.ui.screens.RacksScreen
import br.com.fieldcompanion.ui.screens.TraceScreen
import br.com.fieldcompanion.ui.screens.WorkListScreen
import br.com.fieldcompanion.ui.theme.Field
import kotlinx.coroutines.launch

/** Navigation routes. Tabs are roots; the rest are pushed on top of the current tab. */
object Routes {
    const val FIND = "find"
    const val RACKS = "racks"
    const val MAPS = "maps"
    /** A plan opened from a device or rack, centered on its tile. Pushed, so it keeps a back button. */
    const val PLAN = "plan?plan={plan}&tile={tile}"
    const val WORK = "work"
    const val OFFLINE_SITES = "offline-sites"
    const val DEVICE = "device/{id}"
    const val TRACE = "trace/{kind}/{id}"
    const val RACK = "rack/{id}?hl={hl}"

    fun plan(ref: MapRef) = "plan?plan=${ref.floorPlanId}&tile=${ref.tileId}"
    fun device(id: Long) = "device/$id"
    fun trace(kind: PortKind, portId: Long) = "trace/${kind.name}/$portId"
    fun rack(id: Long, highlight: Long? = null) = if (highlight == null) "rack/$id" else "rack/$id?hl=$highlight"
}

private enum class Tab(val route: String, val navRoute: String, @StringRes val label: Int, val icon: ImageVector) {
    Find(Routes.FIND, Routes.FIND, R.string.tab_find, Icons.Filled.Search),
    Racks(Routes.RACKS, Routes.RACKS, R.string.racks_title, Icons.Filled.Dns),
    Maps(Routes.MAPS, Routes.MAPS, R.string.maps_title, Icons.Filled.Map),
    Work(Routes.WORK, Routes.WORK, R.string.work_title, Icons.Filled.Checklist),
}

/** Label for the back button: the screen you'd return to. */
@StringRes
private fun backLabelFor(route: String?): Int = when {
    route == null -> R.string.a11y_back
    route.startsWith("find") -> R.string.tab_find
    route.startsWith("racks") -> R.string.racks_title
    route.startsWith("maps") || route.startsWith("plan") -> R.string.maps_title
    route.startsWith("work") -> R.string.work_title
    route.startsWith("device") -> R.string.back_device
    route.startsWith("trace") -> R.string.trace_title
    route.startsWith("rack") -> R.string.back_rack
    else -> R.string.a11y_back
}

@Composable
fun FieldApp(
    repository: FieldRepository,
    localStore: RoomLocalStore,
    planImages: PlanImageFiles?,
    onOpenSettings: () -> Unit,
    onToggleOffline: (() -> Unit)?,
    usingSampleData: Boolean,
    offlineSitesBack: (() -> Unit)? = null,
    /** A site whose devices Find should list next ("See devices"); null once Find has shown it. */
    siteDevices: Long? = null,
    /** Asks Find for a site's devices (from Offline sites or an import), or null once it is shown. */
    onSiteDevices: (Long?) -> Unit = {},
) {
    BackHandler(enabled = offlineSitesBack != null) { offlineSitesBack?.invoke() }
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val res = LocalContext.current.resources
    val undoLabel = stringResource(R.string.undo)
    val messenger = remember(undoLabel) {
        Messenger { message, undo ->
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val result = snackbar.showSnackbar(message, actionLabel = if (undo != null) undoLabel else null, duration = SnackbarDuration.Short)
                if (result == SnackbarResult.ActionPerformed) undo?.invoke()
            }
        }
    }

    LaunchedEffect(localStore) {
        // A passing failure (e.g. storage full) kept the offline copy; say so instead of an empty app.
        localStore.unavailable.collect { if (it) messenger.show(res.getString(R.string.offline_unavailable), null) }
    }

    LaunchedEffect(localStore) {
        localStore.offlineResetPending.collect { pending ->
            if (pending) {
                snackbar.showSnackbar(res.getString(R.string.offline_reset))
                localStore.acknowledgeOfflineReset()
            }
        }
    }

    // Downloads run in the repository's own scope; their results arrive here, on any screen.
    LaunchedEffect(repository) {
        repository.downloadEvents.collect { event ->
            messenger.show(
                when (event) {
                    is DownloadEvent.Completed -> res.getString(R.string.download_done)
                    is DownloadEvent.Failed -> res.getString(when (event.error) {
                        FieldError.Offline -> R.string.download_failed_offline
                        FieldError.Unauthorized -> R.string.download_failed_unauthorized
                        FieldError.NotFound -> R.string.download_failed_not_found
                        is FieldError.Server -> R.string.download_failed_server
                    })
                    is DownloadEvent.Cancelled -> res.getString(R.string.download_cancelled)
                    is DownloadEvent.NotEnoughSpace ->
                        res.getString(if (event.freeSpaceKnown) R.string.download_no_space else R.string.offline_sites_space_unknown)
                },
                null,
            )
        }
    }

    CompositionLocalProvider(LocalRepository provides repository, LocalMessenger provides messenger, LocalPlanImages provides planImages) {
        val online by repository.isOnline.collectAsState()
        val entry by nav.currentBackStackEntryAsState()
        val previous = nav.previousBackStackEntry

        ActivityOverlayLayout(Modifier.fillMaxSize().background(Field.colors.bg)) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                FieldTopBar(
                    backLabel = when {
                        offlineSitesBack != null -> stringResource(R.string.settings_title)
                        previous != null && entry?.isTabRoot() == false -> stringResource(backLabelFor(previous.destination.route))
                        else -> null
                    },
                    onBack = {
                        if (offlineSitesBack != null) offlineSitesBack() else nav.popBackStack()
                    },
                    online = online,
                    onToggleOnline = onToggleOffline,
                    onOpenSettings = {
                        nav.currentBackStackEntry?.takeIf { it.destination.route == Routes.DEVICE }?.let {
                            ViewModelProvider(it)[DevicePingViewModel::class.java].cancelPings()
                        }
                        onOpenSettings()
                    },
                    usingSampleData = usingSampleData,
                )
                // The keyboard is counted once, by the bottom bar (safeDrawing includes the IME):
                // padding this box for it too squeezed the screen into a strip above an empty block.
                if (offlineSitesBack != null) {
                    Box(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
                        OfflineSitesScreen(repository, onShowDevices = onSiteDevices)
                    }
                } else {
                    FieldTabs(nav, siteDevices, onSiteDevices)
                }
            }
            SnackbarHost(
                snackbar,
                Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp, start = 16.dp, end = 16.dp),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = Field.colors.fg,
                    contentColor = Field.colors.bg,
                    actionColor = Field.colors.accentInk,
                )
            }
        }
    }
}

private fun NavBackStackEntry.isTabRoot(): Boolean = Tab.entries.any { it.route == destination.route }

/**
 * The screens and the bottom bar. A request for a site's devices ([siteDevices]) goes back to the
 * Find root, from any tab or pushed screen, and Find filters by that site.
 */
@Composable
internal fun ColumnScope.FieldTabs(nav: NavHostController, siteDevices: Long?, onSiteDevices: (Long?) -> Unit) {
    val entry by nav.currentBackStackEntryAsState()
    Box(Modifier.weight(1f)) { FieldNavHost(nav, siteDevices, onSiteDevices) }
    BottomBar(nav, entry)
    LaunchedEffect(nav, siteDevices) {
        // Find is the start destination, always at the bottom of the stack: pop everything above it.
        if (siteDevices != null && nav.currentDestination?.route != Routes.FIND) nav.popBackStack(Routes.FIND, inclusive = false)
    }
}

/**
 * Opens a tab. Tapping the tab that is already open goes back to its first screen: restoring its
 * saved stack there would keep a pushed screen (Offline sites, a device, a rack) on top, and the
 * tap would seem to do nothing. Another tab keeps where it was, as before.
 */
internal fun NavHostController.openTab(route: String, activeRoot: String?) {
    if (activeRoot == route) {
        popBackStack(route, inclusive = false)
        return
    }
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
private fun FieldNavHost(nav: NavHostController, siteDevices: Long?, onSiteDevices: (Long?) -> Unit) {
    val openDevice: (Long) -> Unit = { nav.navigate(Routes.device(it)) }
    val openRack: (Long) -> Unit = { nav.navigate(Routes.rack(it)) }
    val openMap: (MapRef) -> Unit = { nav.navigate(Routes.plan(it)) }
    val openOfflineSites: () -> Unit = { nav.navigate(Routes.OFFLINE_SITES) { launchSingleTop = true } }

    NavHost(nav, startDestination = Routes.FIND) {
        composable(Routes.FIND) {
            FindScreen(
                onOpenDevice = openDevice,
                onOpenOfflineSites = openOfflineSites,
                siteRequest = siteDevices,
                onSiteRequestHandled = { onSiteDevices(null) },
            )
        }
        composable(Routes.RACKS) { RacksScreen(onOpenRack = openRack, onOpenOfflineSites = openOfflineSites) }
        composable(Routes.OFFLINE_SITES) { OfflineSitesScreen(LocalRepository.current, onShowDevices = onSiteDevices) }
        composable(Routes.WORK) { WorkListScreen(onOpenDevice = openDevice) }
        composable(Routes.MAPS) { MapsScreen(null, null, onOpenDevice = openDevice, onOpenRack = openRack) }
        composable(
            Routes.PLAN,
            arguments = listOf(
                navArgument("plan") { type = NavType.LongType; defaultValue = -1L },
                navArgument("tile") { type = NavType.LongType; defaultValue = -1L },
            ),
        ) { e ->
            val plan = e.arguments?.getLong("plan")?.takeIf { it >= 0 }
            val tile = e.arguments?.getLong("tile")?.takeIf { it >= 0 }
            MapsScreen(plan, tile, onOpenDevice = openDevice, onOpenRack = openRack)
        }
        composable(Routes.DEVICE, arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
            val repository = LocalRepository.current
            val pings: DevicePingViewModel = viewModel(viewModelStoreOwner = e)
            val tracker = remember(pings, repository) { pings.trackerFor(repository) }
            // Keep the entry's ViewModel on rotation, but cancel as soon as navigation leaves it.
            DisposableEffect(nav, e, pings) {
                val listener = NavController.OnDestinationChangedListener { controller, _, _ ->
                    if (controller.currentBackStackEntry != e) pings.cancelPings()
                }
                nav.addOnDestinationChangedListener(listener)
                onDispose { nav.removeOnDestinationChangedListener(listener) }
            }
            DeviceScreen(
                deviceId = e.arguments!!.getLong("id"),
                pings = tracker,
                onOpenRack = { rack, hl -> nav.navigate(Routes.rack(rack, hl)) },
                onOpenMap = openMap,
                onTrace = { port -> nav.navigate(Routes.trace(port.kind, port.id)) },
            )
        }
        composable(
            Routes.TRACE,
            arguments = listOf(navArgument("kind") { type = NavType.StringType }, navArgument("id") { type = NavType.LongType }),
        ) { e ->
            val kind = PortKind.entries.firstOrNull { it.name == e.arguments?.getString("kind") } ?: PortKind.INTERFACE
            TraceScreen(e.arguments!!.getLong("id"), kind, onOpenDevice = openDevice)
        }
        composable(
            Routes.RACK,
            arguments = listOf(
                navArgument("id") { type = NavType.LongType },
                navArgument("hl") { type = NavType.LongType; defaultValue = -1L },
            ),
        ) { e ->
            RackScreen(
                rackId = e.arguments!!.getLong("id"),
                highlightDeviceId = e.arguments!!.getLong("hl").takeIf { it >= 0 },
                onOpenDevice = openDevice,
                onOpenMap = openMap,
                onOpenOfflineSites = openOfflineSites,
            )
        }
    }
}

// currentBackStack is @RestrictTo(LIBRARY_GROUP) but is the only way to see the whole stack;
// the pinned navigation version is what the tab highlighting is tested against.
@SuppressLint("RestrictedApi")
@Composable
private fun BottomBar(nav: NavHostController, entry: NavBackStackEntry?) {
    val c = Field.colors
    val repo = LocalRepository.current
    val work by repo.workList.collectAsState()
    val pending = work.count { !it.checked }
    // The tab that owns the current screen is the first destination in the back stack.
    val activeRoot = nav.currentBackStack.collectAsState().value
        .lastOrNull { e -> Tab.entries.any { it.route == e.destination.route } }?.destination?.route ?: entry?.destination?.route

    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    Row(
        Modifier
            .fillMaxWidth()
            .background(c.sunk)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
    ) {
        Tab.entries.forEach { tab ->
            val selected = activeRoot == tab.route
            val color = if (selected) c.accent else c.muted
            Column(
                Modifier
                    .weight(1f)
                    .heightIn(min = 72.dp)
                    .clickable(role = Role.Tab) { nav.openTab(tab.navRoute, activeRoot) }
                    .semantics { this.selected = selected },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                Box {
                    Icon(tab.icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
                    if (tab == Tab.Work && pending > 0) {
                        Box(
                            Modifier.align(Alignment.TopEnd).offset(x = 12.dp, y = (-6).dp).clip(CircleShape).background(c.accent).padding(horizontal = 6.dp, vertical = 1.dp),
                        ) { Text("$pending", style = Field.type.caption.copy(fontWeight = FontWeight.ExtraBold), color = c.accentInk) }
                    }
                }
                Text(stringResource(tab.label), style = Field.type.caption.copy(fontWeight = FontWeight.SemiBold), color = color, maxLines = 1)
            }
        }
    }
}
