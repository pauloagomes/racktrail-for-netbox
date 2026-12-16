package br.com.fieldcompanion.ui.screens

import android.content.Context
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.model.SiteImportError
import br.com.fieldcompanion.data.model.SiteImportResult
import br.com.fieldcompanion.data.scan.SiteImportQrCode
import br.com.fieldcompanion.ui.formatDateTime
import br.com.fieldcompanion.ui.scan.LabelScanner
import br.com.fieldcompanion.ui.scan.rememberCameraRequest
import br.com.fieldcompanion.ui.theme.Field

/**
 * Imports a site package exported by the RackTrail NetBox plugin (issue #16): the technician picks
 * the file and scans its import code, in either order, then imports. The phone needs no network.
 */
@Composable
internal fun SiteImportDialog(model: SiteImportViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var scanning by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    // Any document: a package has no MIME type of its own, and providers label it differently.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.picked(resolver, uri)
    }
    val scan = rememberCameraRequest(onGranted = { cameraDenied = false; scanning = true }, onDenied = { cameraDenied = true })
    val close = {
        model.reset()
        onClose()
    }

    if (scanning) {
        LabelScanner(
            onCode = { raw ->
                scanning = false
                model.scanned(raw)
            },
            onClose = { scanning = false },
            hint = stringResource(R.string.site_import_scan_hint),
        )
        return
    }

    when (val state = model.state) {
        is SiteImportState.Choosing -> AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.site_import_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = spacedBy(12.dp)) {
                    Text(stringResource(R.string.site_import_intro))
                    Column(verticalArrangement = spacedBy(6.dp)) {
                        ImportNote(state.file?.let { fileLabel(context, it) } ?: stringResource(R.string.site_import_no_file))
                        OfflineSiteAction(
                            if (state.file == null) R.string.site_import_choose_file else R.string.site_import_change_file,
                            onClick = { picker.launch(arrayOf("*/*")) },
                        )
                    }
                    Column(verticalArrangement = spacedBy(6.dp)) {
                        val codeNote = when {
                            state.hasCode -> stringResource(R.string.site_import_code_read)
                            state.codeError != null -> stringResource(state.codeError.message())
                            else -> stringResource(R.string.site_import_no_code)
                        }
                        Text(
                            codeNote,
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = Field.type.small,
                            color = if (state.codeError != null && !state.hasCode) Field.colors.hot else Field.colors.muted,
                        )
                        OfflineSiteAction(
                            if (state.hasCode) R.string.site_import_scan_again else R.string.site_import_scan,
                            onClick = scan,
                        )
                        if (cameraDenied) ImportNote(stringResource(R.string.site_import_camera_denied))
                    }
                }
            },
            dismissButton = { OfflineSiteAction(R.string.cancel, close) },
            confirmButton = {
                // FieldButton has no disabled look, so Import only turns primary once it can run.
                val ready = state.file != null && state.hasCode
                OfflineSiteAction(
                    R.string.site_import_import, onClick = { model.import(resolver) },
                    enabled = ready, primary = ready,
                )
            },
        )

        // A running import can't be dismissed by a tap outside; Cancel stops it and keeps the previous copy.
        is SiteImportState.Importing -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.site_import_title)) },
            text = {
                Column(verticalArrangement = spacedBy(12.dp)) {
                    Text(
                        stringResource(R.string.site_import_importing, state.file.name ?: stringResource(R.string.site_import_unnamed)),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = { OfflineSiteAction(R.string.cancel, model::cancelImport) },
        )

        is SiteImportState.Finished -> ImportResult(state, context, close, model)
    }
}

@Composable
private fun ImportResult(state: SiteImportState.Finished, context: Context, close: () -> Unit, model: SiteImportViewModel) {
    val resolver = context.contentResolver
    when (val result = state.result) {
        is SiteImportResult.Imported -> AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.site_import_done_title, result.siteName)) },
            text = {
                Column(verticalArrangement = spacedBy(12.dp)) {
                    Text(stringResource(R.string.site_import_done, formatDateTime(result.exportedAtMillis), result.exportedBy))
                    when (state.fileDeleted) {
                        true -> Text(stringResource(R.string.site_import_file_deleted), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        false -> Text(stringResource(R.string.site_import_file_not_deleted), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        null -> Text(stringResource(if (state.file.deletable) R.string.site_import_delete_note else R.string.site_import_delete_elsewhere))
                    }
                }
            },
            dismissButton = {
                if (state.file.deletable && state.fileDeleted == null) OfflineSiteAction(R.string.site_import_delete_file, { model.deleteFile(resolver) })
            },
            confirmButton = { OfflineSiteAction(R.string.site_import_close, close, primary = true) },
        )

        is SiteImportResult.OlderThanCopy -> AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.site_import_older_title, result.siteName)) },
            text = { Text(stringResource(R.string.site_import_older, formatDateTime(result.copySyncedAtMillis), formatDateTime(result.exportedAtMillis))) },
            dismissButton = { OfflineSiteAction(R.string.site_import_keep_copy, close) },
            confirmButton = { OfflineSiteAction(R.string.site_import_replace, { model.import(resolver, replaceNewerCopy = true) }, primary = true) },
        )

        is SiteImportResult.NotEnoughSpace -> ImportProblem(
            if (!result.freeSpaceKnown) stringResource(R.string.site_import_space_unknown) else stringResource(
                R.string.site_import_space_missing,
                Formatter.formatShortFileSize(context, (result.neededBytes - result.freeBytes).coerceAtLeast(1)),
                Formatter.formatShortFileSize(context, result.neededBytes),
            ),
            close, model,
        )

        is SiteImportResult.Refused -> ImportProblem(stringResource(result.reason.message()), close, model)
    }
}

@Composable
private fun ImportProblem(message: String, close: () -> Unit, model: SiteImportViewModel) = AlertDialog(
    onDismissRequest = close,
    title = { Text(stringResource(R.string.site_import_failed_title)) },
    text = {
        Column(verticalArrangement = spacedBy(8.dp)) {
            Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Text(stringResource(R.string.site_import_kept), style = Field.type.small, color = Field.colors.muted)
        }
    },
    dismissButton = { OfflineSiteAction(R.string.site_import_close, close) },
    confirmButton = { OfflineSiteAction(R.string.site_import_try_again, model::tryAgain, primary = true) },
)

@Composable
private fun ImportNote(text: String) = Text(text, style = Field.type.small, color = Field.colors.muted)

@Composable
private fun fileLabel(context: Context, file: PickedPackage): String {
    val name = file.name ?: stringResource(R.string.site_import_unnamed)
    val size = file.sizeBytes ?: return stringResource(R.string.site_import_file, name)
    return stringResource(R.string.site_import_file_size, name, Formatter.formatShortFileSize(context, size))
}

@StringRes
private fun SiteImportQrCode.Error.message(): Int = when (this) {
    SiteImportQrCode.Error.UNSUPPORTED_VERSION -> R.string.site_import_code_newer
    SiteImportQrCode.Error.EMPTY, SiteImportQrCode.Error.TOO_LARGE, SiteImportQrCode.Error.INVALID_FORMAT -> R.string.site_import_code_invalid
}

@StringRes
internal fun SiteImportError.message(): Int = when (this) {
    SiteImportError.NOT_SUPPORTED -> R.string.site_import_error_not_supported
    SiteImportError.NOT_A_PACKAGE -> R.string.site_import_error_not_a_package
    SiteImportError.UNSUPPORTED_VERSION -> R.string.site_import_error_version
    SiteImportError.WRONG_FILE -> R.string.site_import_error_wrong_file
    SiteImportError.UNREADABLE -> R.string.site_import_error_unreadable
    SiteImportError.EXPIRED -> R.string.site_import_error_expired
    SiteImportError.OTHER_INSTANCE -> R.string.site_import_error_other_instance
    SiteImportError.TOO_LARGE -> R.string.site_import_error_too_large
    SiteImportError.INVALID_DATA -> R.string.site_import_error_invalid_data
    SiteImportError.READ_FAILED -> R.string.site_import_error_read_failed
}
