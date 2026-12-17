package br.com.fieldcompanion.ui.screens

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.PagedList
import br.com.fieldcompanion.data.scan.LabelCode
import br.com.fieldcompanion.ui.scan.LabelScanner
import br.com.fieldcompanion.ui.scan.rememberCameraRequest
import androidx.compose.ui.res.stringResource
import br.com.fieldcompanion.data.fieldResult
import br.com.fieldcompanion.data.model.DeviceFilters
import br.com.fieldcompanion.data.model.DeviceListItem
import br.com.fieldcompanion.ui.Load
import br.com.fieldcompanion.ui.LoadingRow
import br.com.fieldcompanion.ui.LocalMessenger
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.components.EmptyState
import br.com.fieldcompanion.ui.components.FieldButton
import br.com.fieldcompanion.ui.components.Eyebrow
import br.com.fieldcompanion.ui.components.FilterPill
import br.com.fieldcompanion.ui.components.IconSquareButton
import br.com.fieldcompanion.ui.components.ListRow
import br.com.fieldcompanion.ui.components.ScreenTitle
import br.com.fieldcompanion.ui.components.SearchField
import br.com.fieldcompanion.ui.components.TypeBadge
import br.com.fieldcompanion.ui.components.fieldCard
import br.com.fieldcompanion.ui.formatSync
import br.com.fieldcompanion.ui.isStale
import br.com.fieldcompanion.ui.locationText
import br.com.fieldcompanion.ui.rememberLoad
import br.com.fieldcompanion.ui.theme.Field
import br.com.fieldcompanion.ui.userMessage
import br.com.fieldcompanion.ui.typeCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Results per request. The real repository maps it to NetBox `limit`. */
private const val PAGE_SIZE = 25

/** RFC 6.1 — Find a device by name, IP address or asset tag, filtered by type and site. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FindScreen(
    onOpenDevice: (Long) -> Unit,
    onOpenOfflineSites: () -> Unit,
    /** A site to filter by, asked from Offline sites or an import ("See devices"). */
    siteRequest: Long? = null,
    onSiteRequestHandled: () -> Unit = {},
) {
    val repo = LocalRepository.current
    val messenger = LocalMessenger.current
    val online by repo.isOnline.collectAsState()
    val downloads by repo.downloads.collectAsState()

    // Typed text may be restored with the screen. A scanned code is kept only in memory, so it is
    // never written to the saved instance state; typing replaces it.
    var typed by rememberSaveable { mutableStateOf("") }
    var scanned by remember { mutableStateOf<String?>(null) }
    val query = scanned ?: typed
    var roleName by rememberSaveable { mutableStateOf<String?>(null) }
    var siteName by rememberSaveable { mutableStateOf<String?>(null) }

    val sites by rememberLoad(online, downloads) { repo.availableSites() }
    // Reloaded when the connection or the downloads change (offline roles come from saved copies).
    val roles by rememberLoad(online, downloads) { repo.deviceRoles() }
    val roleList = (roles as? Load.Ready)?.value.orEmpty()
    val roleId = roleList.firstOrNull { it.name == roleName }?.id
    val siteList = (sites as? Load.Ready)?.value.orEmpty()
    val siteId = siteList.firstOrNull { it.name == siteName }?.id

    val filters = DeviceFilters(roleId = roleId, siteId = siteId)

    // "See devices": list the whole site, with nothing typed and no role, once its name is known.
    LaunchedEffect(siteRequest, sites) {
        val requested = siteRequest ?: return@LaunchedEffect
        when (val loaded = sites) {
            is Load.Ready -> {
                loaded.value.firstOrNull { it.id == requested }?.let { site ->
                    siteName = site.name
                    roleName = null
                    typed = ""
                    scanned = null
                }
                onSiteRequestHandled()
            }
            is Load.Failed -> onSiteRequestHandled()
            else -> Unit
        }
    }
    // Blank search and no filter: don't load the whole inventory, ask the user what to look for.
    val idle = query.isBlank() && filters.isEmpty
    val results by rememberLoad(query, filters, online, downloads) {
        if (idle) null else {
            delay(150) // debounce typing
            repo.searchDevices(query, filters, PAGE_SIZE, 0)
        }
    }
    // Rows added with "Load more" for the current search; started over when the search changes.
    var paged by remember(query, filters, online, downloads) { mutableStateOf<PagedList<DeviceListItem, Long>?>(null) }
    var loadingMore by remember(query, filters, online, downloads) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Camera scan (RFC §4.5): the permission is asked on tap; a refusal keeps manual search.
    var scanning by rememberSaveable { mutableStateOf(false) }
    val deniedText = stringResource(R.string.scan_permission_denied)
    val linkText = stringResource(R.string.scan_link)
    val tooLongText = stringResource(R.string.scan_too_long)
    val emptyText = stringResource(R.string.scan_empty)
    val startScan = rememberCameraRequest(onGranted = { scanning = true }, onDenied = { messenger.show(deniedText, null) })
    if (scanning) {
        LabelScanner(
            onCode = { raw ->
                scanning = false
                when (val code = LabelCode.interpret(raw)) {
                    is LabelCode.Search -> scanned = code.query
                    LabelCode.Link -> messenger.show(linkText, null)
                    LabelCode.TooLong -> messenger.show(tooLongText, null)
                    LabelCode.Empty -> messenger.show(emptyText, null)
                }
            },
            onClose = { scanning = false },
        )
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { ScreenTitle(stringResource(R.string.find_title)) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SearchField(query, { scanned = null; typed = it }, stringResource(R.string.find_placeholder), Modifier.weight(1f))
                IconSquareButton(
                    icon = Icons.Filled.QrCodeScanner,
                    label = stringResource(R.string.a11y_scan),
                    onClick = startScan,
                    size = 58.dp,
                    background = Field.colors.accent,
                    tint = Field.colors.accentInk,
                    border = Field.colors.accent,
                )
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterPill(stringResource(R.string.filter_all_roles), roleName, roleList.map { it.name }, { roleName = it }, stringResource(R.string.a11y_filter_role))
                FilterPill(stringResource(R.string.filter_all_sites), siteName, siteList.map { it.name }, { siteName = it }, stringResource(R.string.a11y_filter_site))
            }
        }
        item { OfflineSiteAction(R.string.offline_sites_title, onClick = onOpenOfflineSites) }
        if (!online) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Eyebrow(stringResource(R.string.find_available_offline))
                    if (siteList.isEmpty()) Text(stringResource(R.string.find_none_yet), style = Field.type.sub, color = Field.colors.muted)
                    else if (siteName == null) Text(stringResource(R.string.find_tap_site), style = Field.type.sub, color = Field.colors.muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        siteList.forEach { s ->
                            val synced = downloads[s.id]?.syncedAtMillis ?: return@forEach
                            val chosen = siteName == s.name
                            val description = stringResource(R.string.a11y_find_site_devices, s.name)
                            // A tap lists the site's devices (the same as the site filter); a second tap clears it.
                            Column(
                                Modifier
                                    .fieldCard(borderColor = if (chosen) Field.colors.accent else Field.colors.line)
                                    .clickable(role = Role.Button) { siteName = if (chosen) null else s.name }
                                    .semantics { contentDescription = description; selected = chosen }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(s.name, style = Field.type.bodyStrong.copy(fontSize = Field.type.sub.fontSize), color = if (chosen) Field.colors.accent else Field.colors.fg)
                                Text(
                                    stringResource(R.string.synced_at, formatSync(synced)),
                                    style = Field.type.caption.copy(fontSize = Field.type.eyebrow.fontSize),
                                    color = if (isStale(synced)) Field.colors.accentSoft else Field.colors.muted,
                                )
                            }
                        }
                    }
                }
            }
        }
        when (val r = results) {
            Load.Loading -> item { LoadingRow() }
            is Load.Failed -> item { EmptyState(r.message) }
            is Load.Ready -> {
                val first = r.value
                // Only pages of the current search: this result is for it (the load restarts on change).
                val search = listOf(query, filters, online, downloads)
                val shown = paged?.takeIf { it.search == search } ?: first?.let { PagedList.of(it, search) { item -> item.device.id } }
                val list = shown?.items.orEmpty()
                when {
                    !online && downloads.isEmpty() -> item { EmptyState(stringResource(R.string.find_offline_no_sites)) }
                    first == null -> item { EmptyState(stringResource(R.string.find_prompt)) }
                    list.isEmpty() && online -> item { EmptyState(stringResource(R.string.find_no_results)) }
                    list.isEmpty() -> item { EmptyState(stringResource(R.string.find_no_results_offline)) }
                    else -> {
                        val total = shown!!.total
                        item {
                            val where = siteName ?: stringResource(if (online) R.string.find_where_all_sites else R.string.find_where_downloaded)
                            Text(
                                if (list.size < total) pluralStringResource(R.plurals.find_results_partial, total, list.size, total, where)
                                else pluralStringResource(R.plurals.find_results, total, total, where),
                                style = Field.type.sub, color = Field.colors.muted,
                            )
                        }
                        items(list, key = { it.device.id }) { DeviceRow(it, online) { onOpenDevice(it.device.id) } }
                        if (shown.hasMore) {
                            item {
                                val res = LocalContext.current.resources
                                FieldButton(stringResource(if (loadingMore) R.string.loading else R.string.load_more), {
                                    if (!loadingMore) scope.launch {
                                        loadingMore = true
                                        try {
                                            // Offset by rows received so far, not by the rows kept after removing repeats.
                                            fieldResult { repo.searchDevices(query, filters, PAGE_SIZE, shown.nextOffset) }
                                                .onSuccess { next -> paged = shown.plus(next, search) }
                                                .onFailure { messenger.show(FieldError.from(it).userMessage(res), null) }
                                        } finally {
                                            loadingMore = false
                                        }
                                    }
                                }, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DeviceRow(item: DeviceListItem, online: Boolean, onClick: () -> Unit) {
    val c = Field.colors
    val d = item.device
    val loc = item.locationText(online)
    ListRow(onClick = onClick, leading = { TypeBadge(d.typeCode()) }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(d.name, style = Field.type.name, color = c.fg)
            Text(listOfNotNull(d.primaryIp, d.role.name, item.siteName).joinToString(" · "), style = Field.type.mono, color = c.muted)
            Text(loc.text, style = Field.type.small.copy(fontWeight = FontWeight.Medium), color = if (loc.missing) c.accent else c.soft)
        }
    }
}
