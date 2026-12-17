package br.com.fieldcompanion.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.DownloadJobState
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.PagedList
import br.com.fieldcompanion.data.fieldResult
import br.com.fieldcompanion.data.model.CatalogSite
import br.com.fieldcompanion.data.model.DownloadEstimate
import br.com.fieldcompanion.data.model.DownloadProgress
import br.com.fieldcompanion.data.model.DownloadStage
import br.com.fieldcompanion.data.model.DownloadedSite
import br.com.fieldcompanion.data.model.Page
import br.com.fieldcompanion.data.model.SiteRegion
import br.com.fieldcompanion.store.OfflineDownloadPreferences
import br.com.fieldcompanion.ui.Load
import br.com.fieldcompanion.ui.LoadingRow
import br.com.fieldcompanion.ui.components.ButtonStyle
import br.com.fieldcompanion.ui.components.EmptyState
import br.com.fieldcompanion.ui.components.FieldButton
import br.com.fieldcompanion.ui.components.OfflineNote
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import br.com.fieldcompanion.ui.components.ScreenTitle
import br.com.fieldcompanion.ui.components.SearchField
import br.com.fieldcompanion.ui.components.fieldCard
import br.com.fieldcompanion.ui.formatSync
import br.com.fieldcompanion.ui.rememberLoad
import br.com.fieldcompanion.ui.theme.Field
import br.com.fieldcompanion.ui.userMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PAGE_SIZE = 25

private sealed interface SiteAction {
    data class Estimate(val row: SiteRow) : SiteAction
    data class Delete(val row: SiteRow) : SiteAction
    data object UpdateAll : SiteAction
    data object DeleteAll : SiteAction
    data object Notifications : SiteAction
}

private data class SiteRow(
    val id: Long,
    val name: String,
    val region: String? = null,
    val group: String? = null,
    val syncedAt: Long? = null,
    val saved: DownloadedSite? = null,
) {
    val downloaded get() = syncedAt != null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OfflineSitesScreen(
    repository: FieldRepository,
    /** Lists a saved site's devices in Find ("See devices"); null hides the action. */
    onShowDevices: ((Long) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val online by repository.isOnline.collectAsState()
    val downloads by repository.downloads.collectAsState()
    val queued by repository.downloadsInProgress.collectAsState()
    val progress by repository.downloadProgress.collectAsState()
    // Jobs WorkManager kept across a process restart; null while that queue is still being read.
    val scheduled by repository.scheduledDownloads.collectAsState()
    val active = queued + progress.keys + scheduled.orEmpty().keys
    val queueKnown = scheduled != null
    var query by rememberSaveable { mutableStateOf("") }
    var regionId by rememberSaveable { mutableStateOf<Long?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var action by remember { mutableStateOf<SiteAction?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<FieldError?>(null) }
    val context = LocalContext.current
    val preferences = remember(context) { OfflineDownloadPreferences(context) }
    // The answer does not matter: a denied permission only hides the progress notification.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    // Site packages (issue #16): the import runs in an Activity-scoped model, so it survives a rotation.
    val siteImport: SiteImportViewModel = viewModel()
    SideEffect { siteImport.bind(repository) }
    var importOpen by rememberSaveable { mutableStateOf(false) }
    // Packages-only mode (RFC §8.2): no catalog, no download; a new package is the only update.
    val packagesOnly = repository.packagesOnly

    val search = query.trim()
    val saved by rememberLoad(repository, downloads, reload) { repository.downloadedSites() }
    val regions by rememberLoad(repository, online, reload) { if (online) repository.siteRegions() else emptyList() }
    val first by rememberLoad(repository, online, search, regionId, reload) {
        if (online) {
            if (search.isNotEmpty()) delay(150)
            repository.sitesCatalog(search, regionId, PAGE_SIZE, 0)
        } else Page(emptyList<CatalogSite>(), total = 0, hasMore = false)
    }
    var more by remember(repository, first, search, regionId, online) { mutableStateOf<PagedList<CatalogSite, Long>?>(null) }
    var loadingMore by remember(repository, first, search, regionId, online) { mutableStateOf(false) }
    var pageError by remember(repository, first, search, regionId, online) { mutableStateOf<FieldError?>(null) }
    val current = more ?: (first as? Load.Ready)?.value?.let { PagedList.of(it) { row -> row.site.id } }

    val savedRows = (saved as? Load.Ready)?.value.orEmpty()
    val savedById = savedRows.associateBy { it.siteId }
    val catalogRows = current?.items.orEmpty().map {
        SiteRow(
            id = it.site.id,
            name = it.site.name,
            region = it.region?.name,
            group = it.groupName,
            syncedAt = downloads[it.site.id]?.syncedAtMillis ?: savedById[it.site.id]?.syncedAtMillis,
            saved = savedById[it.site.id],
        )
    }
    val rows = if (online && first is Load.Ready) {
        catalogRows
    } else {
        savedRows.filter { search.isEmpty() || it.site.name.contains(search, ignoreCase = true) }
            .map { SiteRow(it.siteId, it.site.name, syncedAt = it.syncedAtMillis, saved = it) }
    }
    val visibleRows = if (search.isEmpty() && (regionId == null || !online)) {
        rows + (active - rows.mapTo(hashSetOf()) { it.id }).sorted().map { id ->
            val copy = savedById[id]
            SiteRow(id, copy?.site?.name ?: stringResource(R.string.offline_sites_job_site, id), syncedAt = copy?.syncedAtMillis, saved = copy)
        }
    } else rows

    val knownIds = visibleRows.map { it.id }
    LaunchedEffect(repository, knownIds) { repository.watchScheduledDownloads(knownIds) }

    fun delete(block: suspend () -> Unit) {
        deleting = true
        deleteError = null
        scope.launch {
            try {
                fieldResult { block() }.onFailure { deleteError = FieldError.from(it) }
            } finally {
                deleting = false
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { ScreenTitle(stringResource(R.string.offline_sites_title)) }
        item {
            SearchField(query, { query = it }, stringResource(R.string.offline_sites_search), Modifier.fillMaxWidth(), mono = false)
        }
        val regionOptions = (regions as? Load.Ready)?.value.orEmpty()
        if (online && regionOptions.isNotEmpty()) {
            item { RegionFilter(regionOptions, regionId, onPick = { regionId = it }) }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!packagesOnly && (downloads.isNotEmpty() || savedRows.isNotEmpty())) {
                    OfflineSiteAction(R.string.offline_sites_update_all, onClick = { action = SiteAction.UpdateAll },
                        enabled = online && active.isEmpty() && !deleting)
                }
                if (downloads.isNotEmpty() || savedRows.isNotEmpty()) {
                    OfflineSiteAction(R.string.offline_sites_delete_all, onClick = { action = SiteAction.DeleteAll },
                        enabled = queueKnown && active.isEmpty() && !deleting)
                }
                // No network needed: a package is the way in when NetBox can't be reached.
                OfflineSiteAction(R.string.offline_sites_import, onClick = { importOpen = true }, enabled = !deleting)
            }
        }
        // The catalog needs NetBox: the same retry as the banner, one check per tap.
        if (packagesOnly) item { SiteNote(stringResource(R.string.packages_only_update_note)) }
        else if (!online) item { OfflineNote(stringResource(R.string.offline_sites_catalog_offline), Icons.Filled.CloudOff, repository.connectionRetry) }
        if ((online && (first is Load.Failed || regions is Load.Failed)) || saved is Load.Failed) {
            val failure = sequenceOf(first, regions, saved).filterIsInstance<Load.Failed>().first()
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SiteNote(failure.message)
                    OfflineSiteAction(R.string.offline_sites_retry, onClick = { reload++ })
                }
            }
        }
        deleteError?.let { error -> item { SiteNote(error.userMessage()) } }
        if (deleting) item { SiteNote(stringResource(R.string.offline_sites_deleting)) }
        if (visibleRows.isEmpty()) {
            if (first == Load.Loading || saved == Load.Loading) item { LoadingRow() }
            else if (first is Load.Ready && saved is Load.Ready) item {
                EmptyState(stringResource(if (online || search.isNotEmpty()) R.string.offline_sites_no_results else R.string.offline_sites_empty))
            }
        }
        items(visibleRows, key = { it.id }) { row ->
            OfflineSiteCard(
                row = row,
                online = online,
                packagesOnly = packagesOnly,
                progress = progress[row.id],
                active = row.id in active,
                job = scheduled?.get(row.id),
                enabled = !deleting,
                deleteEnabled = queueKnown && !deleting,
                onEstimate = { action = SiteAction.Estimate(row) },
                onDelete = { action = SiteAction.Delete(row) },
                onCancel = { repository.cancelDownload(row.id) },
                onShowDevices = onShowDevices?.let { show -> { show(row.id) } },
            )
        }
        if (current?.hasMore == true) item {
            if (loadingMore) LoadingRow() else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    pageError?.let { SiteNote(it.userMessage()) }
                    OfflineSiteAction(R.string.load_more, onClick = {
                        loadingMore = true
                        pageError = null
                        scope.launch {
                            try {
                                fieldResult { repository.sitesCatalog(search, regionId, PAGE_SIZE, current.nextOffset) }
                                    .onSuccess { more = current.plus(it) }
                                    .onFailure { pageError = FieldError.from(it) }
                            } finally {
                                loadingMore = false
                            }
                        }
                    })
                }
            }
        }
    }

    fun isActive(siteId: Long) = siteId in repository.downloadsInProgress.value || siteId in repository.downloadProgress.value ||
        repository.scheduledDownloads.value?.containsKey(siteId) != false
    fun hasActiveDownloads() = repository.downloadsInProgress.value.isNotEmpty() || repository.downloadProgress.value.isNotEmpty() ||
        repository.scheduledDownloads.value?.isNotEmpty() != false
    if (importOpen) SiteImportDialog(siteImport, onClose = { importOpen = false; reload++ }, onShowDevices = onShowDevices)
    val dismiss = { action = null }
    when (val pending = action) {
        is SiteAction.Estimate -> EstimateDialog(repository, pending.row, online, dismiss) {
            if (repository.isOnline.value && !isActive(pending.row.id)) {
                repository.startDownload(pending.row.id)
                if (shouldOfferNotifications(context, preferences)) {
                    preferences.notificationsAsked = true
                    action = SiteAction.Notifications
                    return@EstimateDialog
                }
            }
            dismiss()
        }
        SiteAction.Notifications -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.offline_sites_notifications_title)) },
            text = { Text(stringResource(R.string.offline_sites_notifications_note)) },
            dismissButton = { OfflineSiteAction(R.string.offline_sites_notifications_later, dismiss) },
            confirmButton = {
                OfflineSiteAction(R.string.offline_sites_notifications_allow, onClick = {
                    dismiss()
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }, primary = true)
            },
        )
        is SiteAction.Delete -> {
            // removeDownload cancels the site's job first, so the copy is not recreated afterwards.
            val withJob = pending.row.id in active
            ConfirmOfflineAction(
                stringResource(R.string.offline_sites_delete_title, pending.row.name),
                if (withJob) R.string.offline_sites_delete_active_note else R.string.offline_sites_delete_note,
                if (withJob) R.string.offline_sites_cancel_and_delete else R.string.offline_sites_delete,
                dismiss, enabled = queueKnown,
            ) {
                dismiss()
                if (repository.scheduledDownloads.value != null) delete { repository.removeDownload(pending.row.id) }
            }
        }
        SiteAction.UpdateAll -> ConfirmOfflineAction(
            stringResource(R.string.offline_sites_update_all), R.string.offline_sites_update_all_note,
            R.string.offline_sites_update_all, dismiss, enabled = online && active.isEmpty(),
        ) {
            dismiss()
            if (repository.isOnline.value && !hasActiveDownloads()) repository.refreshAll()
        }
        SiteAction.DeleteAll -> ConfirmOfflineAction(
            stringResource(R.string.offline_sites_delete_all), R.string.offline_sites_delete_all_note,
            R.string.offline_sites_delete_all, dismiss, enabled = active.isEmpty(),
        ) {
            dismiss()
            if (!hasActiveDownloads()) delete { repository.removeAllDownloads() }
        }
        null -> Unit
    }
}

/** Android 13+ only, once per install, and only while the permission is not granted yet. */
private fun shouldOfferNotifications(context: Context, preferences: OfflineDownloadPreferences): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !preferences.notificationsAsked &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

@Composable
private fun RegionFilter(regions: List<SiteRegion>, selected: Long?, onPick: (Long?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(R.string.a11y_offline_sites_region)
    val all = stringResource(R.string.offline_sites_all_regions)
    val selection = regions.firstOrNull { it.id == selected }?.name ?: all
    Box {
        FieldButton(
            selection, onClick = { expanded = true },
            modifier = Modifier.semantics { contentDescription = description },
        )
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(all) }, onClick = { expanded = false; onPick(null) })
            regions.forEach { region ->
                DropdownMenuItem(text = { Text(region.name) }, onClick = { expanded = false; onPick(region.id) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineSiteCard(
    row: SiteRow,
    online: Boolean,
    packagesOnly: Boolean = false,
    progress: DownloadProgress?,
    active: Boolean,
    job: DownloadJobState?,
    enabled: Boolean,
    deleteEnabled: Boolean,
    onEstimate: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
    onShowDevices: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().fieldCard().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(row.name, style = Field.type.name, color = Field.colors.fg)
        val location = listOfNotNull(row.region, row.group).joinToString(" · ")
        if (location.isNotBlank()) SiteNote(location)
        if (row.syncedAt != null) {
            Text(stringResource(R.string.download_available), style = Field.type.bodyStrong, color = Field.colors.ok)
            val origin = row.saved?.importOrigin
            if (origin == null) SiteNote(stringResource(R.string.synced_at, formatSync(row.syncedAt)))
            else {
                // An imported copy is not a sync: say when it came in, and from whose export.
                SiteNote(stringResource(R.string.offline_sites_imported_at, formatSync(origin.importedAtMillis)))
                SiteNote(stringResource(R.string.offline_sites_exported_by, formatSync(row.syncedAt), origin.exportedBy))
                // Only packages-only mode deletes a copy when its package expires.
                if (packagesOnly) SiteNote(stringResource(R.string.offline_sites_expires, formatSync(origin.expiresAtMillis)))
            }
            row.saved?.let { copy ->
                val size = copy.sizeBytes?.let { Formatter.formatShortFileSize(context, it) }
                SiteNote(if (size == null) stringResource(R.string.offline_sites_size_unknown) else stringResource(R.string.offline_sites_disk_size, size))
                SiteNote(stringResource(R.string.offline_sites_counts, copy.counts.devices, copy.counts.racks))
            }
        } else if (!active) SiteNote(stringResource(R.string.download_not_on_phone))

        if (active) {
            val status = when {
                progress != null -> stringResource(R.string.offline_sites_progress, stringResource(progress.stage.label()), progress.percent)
                job == DownloadJobState.WAITING_FOR_WIFI -> stringResource(R.string.offline_sites_waiting_wifi)
                else -> stringResource(R.string.offline_sites_queued)
            }
            Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Field.type.bodyStrong, color = Field.colors.fg)
            // Nothing moves while the job waits for Wi-Fi: no animated bar.
            if (progress == null) { if (job != DownloadJobState.WAITING_FOR_WIFI) LinearProgressIndicator(Modifier.fillMaxWidth()) }
            else LinearProgressIndicator(progress = { progress.percent / 100f }, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OfflineSiteAction(R.string.cancel, onCancel, description = stringResource(R.string.a11y_offline_sites_cancel, row.name))
                if (row.downloaded) OfflineSiteAction(
                    R.string.offline_sites_delete, onDelete,
                    description = stringResource(R.string.a11y_offline_sites_delete, row.name),
                    enabled = deleteEnabled,
                )
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The way on from a saved copy: its devices in Find, with or without NetBox.
                if (row.downloaded && onShowDevices != null) OfflineSiteAction(
                    R.string.offline_sites_show_devices, onShowDevices,
                    description = stringResource(R.string.a11y_offline_sites_show_devices, row.name),
                    primary = true,
                )
                if (!packagesOnly) OfflineSiteAction(
                    if (row.downloaded) R.string.offline_sites_update else R.string.download,
                    onEstimate,
                    description = stringResource(
                        if (row.downloaded) R.string.a11y_offline_sites_update else R.string.a11y_offline_sites_download, row.name,
                    ),
                    enabled = online && enabled,
                    primary = !row.downloaded,
                )
                if (row.downloaded) OfflineSiteAction(
                    R.string.offline_sites_delete, onDelete,
                    description = stringResource(R.string.a11y_offline_sites_delete, row.name),
                    enabled = deleteEnabled,
                )
            }
        }
    }
}

@Composable
private fun EstimateDialog(repository: FieldRepository, row: SiteRow, online: Boolean, dismiss: () -> Unit, start: () -> Unit) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    val estimate by rememberLoad(repository, row.id, online, attempt) {
        if (!online) throw FieldError.Offline
        repository.downloadEstimate(row.id)
    }
    val ready = (estimate as? Load.Ready)?.value
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(if (row.downloaded) R.string.offline_sites_update_title else R.string.offline_sites_download_title, row.name)) },
        text = {
            when (val value = estimate) {
                Load.Loading -> LoadingRow()
                is Load.Failed -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(value.message)
                    OfflineSiteAction(R.string.offline_sites_retry, onClick = { attempt++ }, enabled = online)
                }
                is Load.Ready -> EstimateSummary(value.value, context)
            }
        },
        dismissButton = { OfflineSiteAction(R.string.cancel, dismiss) },
        confirmButton = {
            OfflineSiteAction(if (row.downloaded) R.string.offline_sites_update else R.string.download, start,
                enabled = online && ready != null && ready.fitsInFreeSpace, primary = true)
        },
    )
}

@Composable
private fun EstimateSummary(estimate: DownloadEstimate, context: Context) {
    val size = Formatter.formatShortFileSize(context, estimate.estimatedBytes)
    val seconds = ((estimate.estimatedMillis + 999) / 1000).coerceAtLeast(1)
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    val locale = LocalConfiguration.current.locales[0]
    val duration = if (hours > 0) String.format(locale, "%d:%02d:%02d", hours, minutes, seconds % 60)
        else String.format(locale, "%02d:%02d", minutes, seconds % 60)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.offline_sites_estimate, size, duration))
        Text(stringResource(R.string.offline_sites_counts, estimate.counts.devices, estimate.counts.racks))
        estimate.freeBytes?.let { Text(stringResource(R.string.offline_sites_free_space, Formatter.formatShortFileSize(context, it))) }
        // Same rule as the download itself (DownloadSpace): unknown free space never passes.
        if (!estimate.fitsInFreeSpace) {
            val free = estimate.freeBytes
            val text = if (free == null) stringResource(R.string.offline_sites_space_unknown) else stringResource(
                R.string.offline_sites_space_missing,
                Formatter.formatShortFileSize(context, (estimate.requiredFreeBytes - free).coerceAtLeast(1)),
                Formatter.formatShortFileSize(context, estimate.requiredFreeBytes),
            )
            Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Field.colors.hot)
        }
    }
}

@Composable
private fun ConfirmOfflineAction(
    title: String,
    @StringRes note: Int,
    @StringRes label: Int,
    dismiss: () -> Unit,
    enabled: Boolean = true,
    confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(stringResource(note)) },
        dismissButton = { OfflineSiteAction(R.string.cancel, dismiss) },
        confirmButton = { OfflineSiteAction(label, confirm, enabled = enabled, primary = true) },
    )
}

@Composable
internal fun OfflineSiteAction(
    @StringRes label: Int,
    onClick: () -> Unit,
    description: String? = null,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    val text = stringResource(label)
    FieldButton(text, onClick, Modifier.semantics { contentDescription = description ?: text },
        enabled = enabled, style = if (primary) ButtonStyle.Primary else ButtonStyle.Secondary)
}

@Composable
internal fun OfflineDownloadPreference(enabled: Boolean) {
    val context = LocalContext.current
    val preferences = remember(context) { OfflineDownloadPreferences(context) }
    var wifiOnly by remember(preferences) { mutableStateOf(preferences.wifiOnly) }
    val title = stringResource(R.string.offline_sites_wifi_only)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(wifiOnly, enabled = enabled, role = Role.Switch) {
                preferences.wifiOnly = it
                wifiOnly = it
            }.semantics { contentDescription = title },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            SiteNote(stringResource(R.string.offline_sites_wifi_note))
        }
        Switch(checked = wifiOnly, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun SiteNote(text: String) = Text(text, style = Field.type.small, color = Field.colors.muted)

@StringRes
private fun DownloadStage.label(): Int = when (this) {
    DownloadStage.SITE -> R.string.offline_sites_stage_site
    DownloadStage.LOCATIONS -> R.string.offline_sites_stage_locations
    DownloadStage.RACKS -> R.string.offline_sites_stage_racks
    DownloadStage.DEVICES -> R.string.offline_sites_stage_devices
    DownloadStage.INTERFACES -> R.string.offline_sites_stage_interfaces
    DownloadStage.FRONT_PORTS -> R.string.offline_sites_stage_front_ports
    DownloadStage.REAR_PORTS -> R.string.offline_sites_stage_rear_ports
    DownloadStage.CABLES -> R.string.offline_sites_stage_cables
    DownloadStage.IP_ADDRESSES -> R.string.offline_sites_stage_ips
    DownloadStage.FLOOR_PLANS -> R.string.offline_sites_stage_plans
    DownloadStage.BACKGROUNDS -> R.string.offline_sites_stage_backgrounds
    DownloadStage.SAVING -> R.string.offline_sites_stage_saving
}
