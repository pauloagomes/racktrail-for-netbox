package br.com.fieldcompanion.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.R
import br.com.fieldcompanion.ui.theme.Field

/**
 * Covers a packages-only session until the phone's screen lock or biometrics unlock it (RFC §8.2):
 * when the app starts and after 5 minutes in the background. [noScreenLock] when the phone has no
 * screen lock any more: the sites can't be shown, only deleted by leaving packages-only mode.
 */
@Composable
internal fun LockScreen(noScreenLock: Boolean, busy: Boolean, onUnlock: () -> Unit, onLeave: () -> Unit) {
    var confirmLeave by remember { mutableStateOf(false) }
    val leave = stringResource(R.string.packages_only_leave)
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = Field.colors.muted)
        Text(stringResource(R.string.lock_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        if (noScreenLock) {
            Text(stringResource(R.string.lock_no_screen_lock), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Field.colors.hot, textAlign = TextAlign.Center)
            // Back from the phone's settings with a screen lock set: check again and unlock.
            OfflineSiteAction(R.string.phone_register_check_again, onClick = onUnlock, enabled = !busy, primary = true)
        } else {
            Text(stringResource(R.string.lock_text), textAlign = TextAlign.Center)
            OfflineSiteAction(R.string.lock_unlock, onClick = onUnlock, enabled = !busy, primary = true)
        }
        TextButton(onClick = { confirmLeave = true }, enabled = !busy) { Text(leave) }
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.settings_confirm_title, leave)) },
            text = { Text(stringResource(R.string.settings_clear_text)) },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = { TextButton(onClick = { confirmLeave = false; onLeave() }) { Text(leave) } },
        )
    }
}
