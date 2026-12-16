package br.com.fieldcompanion.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.model.PhoneIds
import br.com.fieldcompanion.data.model.PhoneKey
import br.com.fieldcompanion.data.model.PhoneRegistrationCode
import br.com.fieldcompanion.store.AndroidPhoneKey
import br.com.fieldcompanion.ui.components.ActivityOverlaySurface
import br.com.fieldcompanion.ui.theme.Field
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the registration screen shows. */
internal sealed interface PhoneRegistrationState {
    data object Making : PhoneRegistrationState

    /** No PIN, pattern or password: the key is not made, so packages can't open on this phone. */
    data object NoScreenLock : PhoneRegistrationState

    data object Failed : PhoneRegistrationState

    /** [code] is the registration code ([PhoneRegistrationCode]); the QR code shows the same text. */
    data class Ready(val code: String, val fingerprint: String, val model: String?) : PhoneRegistrationState {
        companion object {
            fun of(key: PhoneKey, model: String?) =
                Ready(PhoneRegistrationCode.encode(key.publicKey, model), PhoneIds.fingerprint(key.phoneId), model)
        }
    }
}

/** This phone's model as the administrator will see it in NetBox, e.g. "Samsung SM-G991B". */
internal fun phoneModel(): String? {
    val maker = Build.MANUFACTURER.orEmpty().trim().replaceFirstChar { it.uppercase() }
    val model = Build.MODEL.orEmpty().trim()
    return when {
        model.isEmpty() -> maker.ifEmpty { null }
        maker.isEmpty() || model.startsWith(maker, ignoreCase = true) -> model
        else -> "$maker $model"
    }
}

/**
 * Registration screen (RFC §8.2): makes this phone's key on first use and shows its public part as
 * a registration code, in a QR code and as text to share, with the fingerprint the administrator
 * types in NetBox. Needs no network; the code is not secret.
 */
@Composable
internal fun PhoneRegistrationScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val phoneKey = remember(context) { AndroidPhoneKey(context.applicationContext) }
    var state by remember { mutableStateOf<PhoneRegistrationState>(PhoneRegistrationState.Making) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        state = PhoneRegistrationState.Making
        state = try {
            // RSA 3072 generation can take seconds on a phone's secure hardware.
            val key = withContext(Dispatchers.Default) { phoneKey.getOrCreate() }
            PhoneRegistrationState.Ready.of(key, phoneModel())
        } catch (e: CancellationException) {
            throw e
        } catch (_: AndroidPhoneKey.NoScreenLock) {
            PhoneRegistrationState.NoScreenLock
        } catch (_: Exception) {
            PhoneRegistrationState.Failed
        }
    }
    PhoneRegistrationContent(state, onClose, onRetry = { attempt++ })
}

@Composable
internal fun PhoneRegistrationContent(state: PhoneRegistrationState, onClose: () -> Unit, onRetry: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by remember(state) { mutableStateOf(false) }
    val title = stringResource(R.string.phone_register_title)
    ActivityOverlaySurface(title, MaterialTheme.colorScheme.surface, onClose) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.phone_register_intro))
            when (state) {
                PhoneRegistrationState.Making -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.phone_register_making), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                PhoneRegistrationState.NoScreenLock -> {
                    Text(stringResource(R.string.phone_register_no_lock), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Field.colors.hot)
                    OfflineSiteAction(R.string.phone_register_open_security, onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                        } catch (_: ActivityNotFoundException) {
                            context.startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                    })
                    OfflineSiteAction(R.string.phone_register_check_again, onClick = onRetry, primary = true)
                }
                PhoneRegistrationState.Failed -> {
                    Text(stringResource(R.string.phone_register_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Field.colors.hot)
                    OfflineSiteAction(R.string.site_import_try_again, onClick = onRetry, primary = true)
                }
                is PhoneRegistrationState.Ready -> {
                    val description = stringResource(R.string.phone_register_qr)
                    QrCode(state.code, Modifier.fillMaxWidth().widthIn(max = 360.dp).semantics { contentDescription = description })
                    Text(stringResource(R.string.phone_register_fingerprint), style = MaterialTheme.typography.titleSmall)
                    Text(state.fingerprint, style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace)
                    Text(stringResource(R.string.phone_register_fingerprint_note), style = Field.type.small, color = Field.colors.muted)
                    state.model?.let { Text(stringResource(R.string.phone_register_model, it), style = Field.type.small, color = Field.colors.muted) }
                    val subject = stringResource(R.string.phone_register_share_subject)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OfflineSiteAction(R.string.phone_register_share, primary = true, onClick = {
                            val send = Intent(Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(Intent.EXTRA_SUBJECT, subject)
                                .putExtra(Intent.EXTRA_TEXT, state.code)
                            runCatching { context.startActivity(Intent.createChooser(send, subject)) }
                        })
                        OfflineSiteAction(R.string.phone_register_copy, onClick = {
                            clipboard.setText(AnnotatedString(state.code))
                            copied = true
                        })
                    }
                    if (copied) Text(stringResource(R.string.phone_register_copied), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
            TextButton(onClick = onClose) { Text(stringResource(R.string.a11y_back)) }
        }
    }
}

/** Black modules on white with a quiet zone, whatever the theme, so any camera reads it. */
@Composable
private fun QrCode(text: String, modifier: Modifier) {
    val matrix = remember(text) { qrMatrix(text) }
    Box(modifier.aspectRatio(1f).background(Color.White).padding(12.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val module = size.minDimension / matrix.width
            for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
                if (matrix[x, y]) drawRect(Color.Black, Offset(x * module, y * module), Size(module + 0.5f, module + 0.5f))
            }
        }
    }
}

/** The QR code of [text] (error correction M), without the margin the composable draws itself. */
internal fun qrMatrix(text: String): BitMatrix = QRCodeWriter().encode(
    text, BarcodeFormat.QR_CODE, 0, 0,
    mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0, EncodeHintType.CHARACTER_SET to "UTF-8"),
)
