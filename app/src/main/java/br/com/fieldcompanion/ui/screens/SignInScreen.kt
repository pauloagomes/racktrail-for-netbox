package br.com.fieldcompanion.ui.screens

import br.com.fieldcompanion.AppLanguageChoice
import br.com.fieldcompanion.BuildConfig
import br.com.fieldcompanion.R
import br.com.fieldcompanion.netbox.InvalidSettings
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.SessionGeneration
import br.com.fieldcompanion.data.local.PendingTokenRevocations
import br.com.fieldcompanion.data.local.SignInAttempts
import br.com.fieldcompanion.data.local.RevocationUnconfirmed
import br.com.fieldcompanion.data.scan.SignInQrCode
import br.com.fieldcompanion.netbox.NetBoxClient
import br.com.fieldcompanion.netbox.NetBoxStatus
import br.com.fieldcompanion.netbox.CertificateDetails
import br.com.fieldcompanion.netbox.UntrustedCertificate
import br.com.fieldcompanion.ui.photos.PhotoStampSettings
import br.com.fieldcompanion.ui.scan.LabelScanner
import br.com.fieldcompanion.ui.scan.rememberCameraRequest
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun SignInScreen(
    credentials: NetBoxCredentials?,
    signedIn: Boolean,
    busy: Boolean,
    cleanupRequired: Boolean,
    error: String?,
    pendingRevocations: PendingTokenRevocations,
    passwordSignIn: SignInAttempts<NetBoxClient.VerifiedConnection>,
    onSave: (NetBoxClient.VerifiedConnection) -> Unit,
    onSampleData: (() -> Unit)?,
    onSignOut: () -> Unit,
    onBack: () -> Unit,
    selectedLanguage: AppLanguageChoice = AppLanguageChoice.SYSTEM_DEFAULT,
    onSelectLanguage: ((AppLanguageChoice) -> Unit)? = null,
    /** Shown under the title; screenshot tests pass a fixed value instead of the git-stamped name. */
    appVersion: Pair<String, Int> = BuildConfig.VERSION_NAME to BuildConfig.VERSION_CODE,
    onOpenOfflineSites: (() -> Unit)? = null,
    /** Packages-only mode (RFC §8.2): the NetBox instance its packages come from; no account. */
    packagesOnlyInstance: String? = null,
    /** Opens this phone's registration screen (site packages, issue #16). */
    onRegisterPhone: (() -> Unit)? = null,
    /** Imports a package without signing in, which starts packages-only mode. */
    onImportPackage: (() -> Unit)? = null,
    draft: SignInDraftViewModel = viewModel(),
    sessionGeneration: SessionGeneration? = credentials?.generation,
    qrScannerContent: @Composable ((String) -> Unit, () -> Unit) -> Unit = { onCode, onClose ->
        LabelScanner(onCode = onCode, onClose = onClose)
    },
    cameraRequest: @Composable (onGranted: () -> Unit, onDenied: () -> Unit) -> () -> Unit = { onGranted, onDenied ->
        rememberCameraRequest(onGranted = onGranted, onDenied = onDenied)
    },
) {
    var photoSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var qrScannerOpen by remember { mutableStateOf(false) }
    var qrHelpOpen by remember { mutableStateOf(false) }
    LaunchedEffect(draft, credentials, sessionGeneration) {
        draft.forAccount(credentials, sessionGeneration)
    }
    var url by draft.url
    var token by draft.token
    var tokenMode by draft.tokenMode
    var username by draft.username
    var password by draft.password
    var confirmReplace by remember { mutableStateOf(false) }
    var visible by remember(credentials) { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    // The password sign-in runs in the session: a recreated screen sees it running and its wait.
    val attempt by passwordSignIn.state.collectAsState()
    val signingIn = attempt == SignInAttempts.State.Running
    var waitMillis by remember { mutableStateOf(passwordSignIn.remainingWait()) }
    LaunchedEffect(waitMillis) {
        if (waitMillis > 0) {
            delay(waitMillis)
            waitMillis = passwordSignIn.remainingWait()
        }
    }
    val signingInText = stringResource(R.string.sign_in_signing_in)
    var feedback by remember { mutableStateOf<String?>(if (signingIn) signingInText else null) }
    var feedbackIsError by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var pendingAccountChange by remember { mutableStateOf<NetBoxClient.VerifiedConnection?>(null) }
    var untrusted by remember { mutableStateOf<UntrustedPrompt?>(null) }
    // A certificate accepted in the warning, for one canonical URL, until the URL changes or the screen closes.
    var accepted by remember(credentials) { mutableStateOf<Pair<String, String>?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val res = context.resources
    val clearLabel = stringResource(
        when {
            cleanupRequired -> R.string.settings_clear_local_data
            packagesOnlyInstance != null -> R.string.packages_only_leave
            else -> R.string.settings_sign_out
        },
    )
    val enabled = !testing && !signingIn && !busy && !cleanupRequired
    val destination = canonicalUrlOrNull(url)
    val usesSavedDestination = credentials?.url?.let(::canonicalUrlOrNull)?.let { it == destination } == true
    val requestCamera = cameraRequest(
        { qrScannerOpen = true },
        { feedback = res.getString(R.string.sign_in_qr_camera_denied); feedbackIsError = true },
    )

    fun saveVerified(verified: NetBoxClient.VerifiedConnection) {
        visible = false
        draft.deliverVerifiedSave { onSave(verified) }
    }

    /**
     * Asks NetBox for this device's token with the user name and password, then saves it. The password
     * is sent once, never kept, and not before the certificate is trusted. Signing in again replaces the
     * saved account, so that is confirmed first ([confirmed]); the token is only created afterwards.
     */
    fun signInWithPassword(confirmed: Boolean = false) {
        if (testing || signingIn || busy || passwordSignIn.remainingWait() > 0) return
        val target = canonicalUrlOrNull(url)
        feedback = when {
            target == null -> res.getString(R.string.settings_invalid_url)
            username.isBlank() -> res.getString(R.string.sign_in_user_required)
            password.isEmpty() -> res.getString(R.string.sign_in_password_required)
            else -> null
        }
        feedbackIsError = feedback != null
        if (target == null || feedback != null) return
        if (credentials != null && !confirmed) {
            confirmReplace = true
            return
        }
        val pin = accepted?.takeIf { it.first == target }?.second
            ?: credentials?.takeIf { usesSavedDestination }?.certificateSha256
        val attemptPassword = password
        if (!draft.hasScannedPassword) password = ""
        visible = false
        val attemptUser = username
        val started = passwordSignIn.start {
            NetBoxClient.signIn(target, attemptUser, attemptPassword, Build.MODEL.orEmpty(), pin, pendingRevocations)
        }
        if (started) {
            feedback = res.getString(R.string.sign_in_signing_in)
            feedbackIsError = false
        }
    }

    // Outcome of the session's attempt, also one that ended while no screen was open.
    LaunchedEffect(attempt) {
        val finished = attempt as? SignInAttempts.State.Finished ?: return@LaunchedEffect
        passwordSignIn.consume(finished)
        waitMillis = passwordSignIn.remainingWait()
        finished.outcome.onSuccess { verified ->
            feedback = statusText(res, verified.status)
            feedbackIsError = false
            saveVerified(verified)
        }
        val failure = finished.outcome.exceptionOrNull() ?: return@LaunchedEffect
        feedbackIsError = true
        feedback = when (failure) {
            is UntrustedCertificate -> {
                untrusted = UntrustedPrompt(failure.certificate, save = true, password = true)
                res.getString(R.string.settings_untrusted_feedback)
            }
            is InvalidSettings -> res.getString(R.string.settings_check_input)
            is RevocationUnconfirmed -> if (failure.retained) {
                res.getString(R.string.sign_in_revocation_retry)
            } else {
                res.getString(R.string.sign_in_revocation_manual, NetBoxClient.tokenDescription(Build.MODEL.orEmpty()))
            }
            FieldError.Offline -> res.getString(R.string.settings_error_offline)
            FieldError.Unauthorized -> res.getString(R.string.sign_in_error_credentials)
            FieldError.NotFound -> res.getString(R.string.settings_error_not_found)
            else -> res.getString(R.string.settings_error_server)
        }
        if (failure !is UntrustedCertificate) draft.discardScannedCredential()
    }

    /** [accepting] is the SHA-256 the user just accepted in the warning; it then holds for this URL. */
    fun connect(save: Boolean, accepting: String? = null) {
        if (testing || signingIn || busy) return
        val candidate = try {
            val input = NetBoxClient.credentialsForSettings(url, token, credentials)
            if (accepting != null) accepted = input.url to accepting
            val trusting = accepted?.takeIf { it.first == input.url }?.second
            NetBoxClient(
                if (trusting == null) input else input.withCertificate(trusting),
            )
        } catch (error: InvalidSettings) {
            draft.discardScannedCredential()
            feedbackIsError = true
            feedback = res.getString(
                when (error.reason) {
                    InvalidSettings.Reason.INVALID_URL -> R.string.settings_invalid_url
                    InvalidSettings.Reason.URL_EXTRAS -> R.string.settings_url_extras
                    InvalidSettings.Reason.NOT_BASE_URL -> R.string.settings_not_base_url
                    InvalidSettings.Reason.INVALID_TOKEN -> R.string.settings_invalid_token
                    InvalidSettings.Reason.NEW_TOKEN_REQUIRED -> R.string.settings_new_token_required
                    InvalidSettings.Reason.INVALID_USER -> R.string.sign_in_user_required
                    InvalidSettings.Reason.INVALID_PASSWORD -> R.string.sign_in_password_required
                },
            )
            return
        } catch (_: IllegalArgumentException) {
            draft.discardScannedCredential()
            feedbackIsError = true
            feedback = res.getString(R.string.settings_check_input)
            return
        }
        testing = true
        feedbackIsError = false
        feedback = res.getString(if (save) R.string.settings_checking else R.string.settings_testing)
        scope.launch {
            try {
                val verified = candidate.verifyConnection()
                feedback = statusText(res, verified.status)
                feedbackIsError = false
                if (save) {
                    val input = verified.credentials
                    val replacingAccount = credentials != null &&
                        (input.url != credentials.url || input.token != credentials.token)
                    if (replacingAccount) {
                        pendingAccountChange = verified
                    } else {
                        saveVerified(verified)
                    }
                }
            } catch (failure: UntrustedCertificate) {
                feedbackIsError = true
                feedback = res.getString(R.string.settings_untrusted_feedback)
                untrusted = UntrustedPrompt(failure.certificate, save)
            } catch (failure: FieldError) {
                draft.discardScannedCredential()
                feedbackIsError = true
                feedback = res.getString(
                    when (failure) {
                        FieldError.Offline -> R.string.settings_error_offline
                        FieldError.Unauthorized -> R.string.settings_error_unauthorized
                        FieldError.NotFound -> R.string.settings_error_not_found
                        is FieldError.Server -> R.string.settings_error_server
                    },
                )
            } finally {
                testing = false
            }
        }
    }

    BackHandler(signedIn) {
        if (!busy && !cleanupRequired) onBack()
    }

    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(if (signedIn) R.string.settings_title else R.string.sign_in_title), style = MaterialTheme.typography.headlineMedium)
            Text(
                stringResource(R.string.settings_app_version, appVersion.first, appVersion.second),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(context.getString(R.string.privacy_policy_url))))
                }
            }) { Text(stringResource(R.string.privacy_policy_link)) }
            if (signedIn && !cleanupRequired) {
                Text(stringResource(R.string.app_full_name), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.brand_notice), style = MaterialTheme.typography.bodySmall)
                packagesOnlyInstance?.let { Text(stringResource(R.string.packages_only_note, it)) }
            }
            if (signedIn && !cleanupRequired && onSelectLanguage != null) {
                AccountLanguagePicker(selected = selectedLanguage, onSelect = onSelectLanguage)
            }
            Text(stringResource(if (tokenMode) R.string.settings_token_advice else R.string.sign_in_password_advice))
            OutlinedTextField(
                value = url,
                onValueChange = {
                    if (canonicalUrlOrNull(it) != destination) {
                        token = ""
                        password = "" // never carried over to another address
                        draft.discardScannedCredential()
                        accepted = null
                        visible = false
                    }
                    url = it
                    feedback = null
                    feedbackIsError = false
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.settings_url)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                singleLine = true,
                enabled = enabled,
            )
            draft.scannedHostOrNull()?.let { host ->
                Text(stringResource(R.string.sign_in_qr_host, host), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            if (tokenMode) {
                OutlinedTextField(
                    value = token,
                    onValueChange = {
                        token = it
                        if (it.isEmpty()) draft.markScannedCredentialCleared()
                        feedback = null
                        feedbackIsError = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.settings_token)) },
                    placeholder = if (usesSavedDestination) ({ Text(stringResource(R.string.settings_token_saved)) }) else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    singleLine = true,
                    enabled = enabled,
                    visualTransformation = if (visible && draft.canRevealCredential) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = if (!draft.canRevealCredential) null else {
                        {
                            TextButton(onClick = { visible = !visible }, enabled = enabled && token.isNotEmpty()) {
                                Text(stringResource(if (visible) R.string.settings_hide_token else R.string.settings_show_token))
                            }
                        }
                    },
                )
            } else {
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it; feedback = null; feedbackIsError = false },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.sign_in_user)) },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    singleLine = true,
                    enabled = enabled,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        if (it.isEmpty()) draft.markScannedCredentialCleared()
                        feedback = null
                        feedbackIsError = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.sign_in_password)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    singleLine = true,
                    enabled = enabled,
                    visualTransformation = if (visible && draft.canRevealCredential) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = if (!draft.canRevealCredential) null else {
                        {
                            TextButton(onClick = { visible = !visible }, enabled = enabled && password.isNotEmpty()) {
                                Text(stringResource(if (visible) R.string.sign_in_hide_password else R.string.sign_in_show_password))
                            }
                        }
                    },
                )
            }
            if (usesSavedDestination) {
                credentials?.certificateSha256?.let {
                    Text(stringResource(R.string.settings_untrusted_saved, it.take(16).uppercase().chunked(2).joinToString(":")))
                }
            }
            (error ?: feedback)?.let {
                Text(
                    it,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = signInFeedbackColor(
                        isError = error != null || feedbackIsError,
                        error = androidx.compose.material3.MaterialTheme.colorScheme.error,
                        normal = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
                    ),
                )
            }
            if (tokenMode) {
                if (!draft.hasScannedCredential) {
                    TextButton(onClick = { connect(save = false) }, enabled = enabled) { Text(stringResource(R.string.settings_test)) }
                }
                Button(onClick = { connect(save = true) }, enabled = enabled) { Text(stringResource(R.string.settings_save)) }
            } else {
                if (waitMillis > 0) Text(stringResource(R.string.sign_in_retry_wait))
                Button(onClick = { signInWithPassword() }, enabled = enabled && waitMillis == 0L) {
                    Text(stringResource(R.string.sign_in_submit))
                }
            }
            if (!signedIn) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = requestCamera, enabled = enabled, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.sign_in_qr_scan))
                    }
                    TextButton(onClick = { qrHelpOpen = true }, enabled = enabled, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.sign_in_qr_help_link))
                    }
                }
            }
            TextButton(
                onClick = {
                    password = ""
                    draft.discardScannedCredential()
                    tokenMode = !tokenMode
                    visible = false
                    feedback = null
                    feedbackIsError = false
                },
                enabled = enabled,
            ) { Text(stringResource(if (tokenMode) R.string.sign_in_use_password else R.string.sign_in_use_token)) }
            if (!signedIn && !cleanupRequired && (onRegisterPhone != null || onImportPackage != null)) {
                // No network to NetBox: register the phone once, then import packages exported for it.
                Text(stringResource(R.string.sign_in_no_network_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.sign_in_no_network_text), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    onRegisterPhone?.let {
                        OutlinedButton(onClick = it, enabled = enabled, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.phone_register_title))
                        }
                    }
                    onImportPackage?.let {
                        OutlinedButton(onClick = it, enabled = enabled, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.offline_sites_import))
                        }
                    }
                }
            }
            if (onSampleData != null) {
                TextButton(onClick = onSampleData, enabled = enabled) { Text(stringResource(R.string.settings_sample_data)) }
            }
            if (signedIn || cleanupRequired) {
                TextButton(onClick = { confirmSignOut = true }, enabled = !busy && !testing) { Text(clearLabel) }
            }
            if (signedIn && !cleanupRequired && credentials != null) {
                TextButton(onClick = { photoSettingsOpen = true }, enabled = enabled) {
                    Text(stringResource(R.string.photos_title))
                }
            }
            if (signedIn && !cleanupRequired && onOpenOfflineSites != null) {
                OfflineSiteAction(R.string.offline_sites_title, onClick = onOpenOfflineSites, enabled = enabled)
                if (packagesOnlyInstance == null) OfflineDownloadPreference(enabled = enabled)
            }
            if (signedIn && !cleanupRequired && onRegisterPhone != null) {
                TextButton(onClick = onRegisterPhone, enabled = enabled) { Text(stringResource(R.string.phone_register_title)) }
            }
            if (signedIn && !cleanupRequired) {
                TextButton(onClick = onBack, enabled = !busy) { Text(stringResource(R.string.a11y_back)) }
            }
        }
    }

    if (photoSettingsOpen && signedIn && !cleanupRequired) {
        PhotoStampSettings(onClose = { photoSettingsOpen = false })
    }

    if (qrScannerOpen && !signedIn && !cleanupRequired) {
        qrScannerContent(
            { raw ->
                qrScannerOpen = false
                when (val parsed = SignInQrCode.parse(raw)) {
                    is SignInQrCode.Password, is SignInQrCode.Token -> {
                        draft.applyScanned(parsed)
                        visible = false
                        feedback = res.getString(R.string.sign_in_qr_scanned)
                        feedbackIsError = false
                    }
                    is SignInQrCode.Invalid -> {
                        draft.discardScannedCredential()
                        feedback = res.getString(
                            when (parsed.reason) {
                                SignInQrCode.Error.TOO_LARGE -> R.string.sign_in_qr_too_large
                                SignInQrCode.Error.INVALID_URL -> R.string.sign_in_qr_https_required
                                SignInQrCode.Error.EMPTY, SignInQrCode.Error.INVALID_FORMAT,
                                SignInQrCode.Error.UNSUPPORTED_VERSION, SignInQrCode.Error.INVALID_CREDENTIALS -> R.string.sign_in_qr_invalid
                            },
                        )
                        feedbackIsError = true
                    }
                }
            },
            { qrScannerOpen = false; draft.discardScannedCredential() },
        )
    }

    if (qrHelpOpen && !signedIn && !cleanupRequired) {
        SignInQrHelpScreen(onClose = { qrHelpOpen = false; draft.discardScannedCredential() })
    }

    pendingAccountChange?.let { verified ->
        AlertDialog(
            onDismissRequest = { pendingAccountChange = null; draft.discardScannedCredential() },
            title = { Text(stringResource(R.string.settings_replace_title)) },
            text = { Text(stringResource(R.string.settings_replace_text)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingAccountChange = null
                    saveVerified(verified)
                }) { Text(stringResource(R.string.settings_save)) }
            },
            dismissButton = { TextButton(onClick = { pendingAccountChange = null; draft.discardScannedCredential() }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (confirmReplace) {
        AlertDialog(
            onDismissRequest = { confirmReplace = false; draft.discardScannedCredential() },
            title = { Text(stringResource(R.string.settings_replace_title)) },
            text = { Text(stringResource(R.string.settings_replace_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReplace = false
                    signInWithPassword(confirmed = true)
                }) { Text(stringResource(R.string.sign_in_submit)) }
            },
            dismissButton = { TextButton(onClick = { confirmReplace = false; draft.discardScannedCredential() }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    untrusted?.let { prompt ->
        val details = prompt.certificate
        val current = details.isCurrent()
        // Only a certificate for this URL's own host name or IP can be trusted; never another name.
        val acceptable = current && details.matchesHost
        AlertDialog(
            onDismissRequest = { untrusted = null; draft.discardScannedCredential() },
            title = { Text(stringResource(R.string.settings_untrusted_title)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.settings_untrusted_warning))
                    if (details.selfSigned) Text(stringResource(R.string.settings_untrusted_self_signed))
                    if (!details.matchesHost) Text(stringResource(R.string.settings_untrusted_other_host), color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                    if (!current) Text(stringResource(R.string.settings_untrusted_not_current))
                    Text(stringResource(R.string.settings_untrusted_subject, details.subject))
                    Text(stringResource(R.string.settings_untrusted_issuer, details.issuer))
                    Text(stringResource(R.string.settings_untrusted_valid, formatDate(details.notBefore), formatDate(details.notAfter)))
                    Text(
                        stringResource(R.string.settings_untrusted_fingerprint, details.fingerprint),
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                if (acceptable) {
                    TextButton(onClick = {
                        untrusted = null
                        if (prompt.password) {
                            canonicalUrlOrNull(url)?.let { accepted = it to details.sha256 }
                            if (draft.hasScannedPassword) {
                                signInWithPassword(confirmed = true)
                            } else {
                                password = ""
                                visible = false
                                feedback = res.getString(R.string.sign_in_reenter_password)
                                feedbackIsError = false
                            }
                        } else {
                            connect(prompt.save, accepting = details.sha256)
                        }
                    }) { Text(stringResource(R.string.settings_untrusted_continue)) }
                }
            },
            dismissButton = { TextButton(onClick = { untrusted = null; draft.discardScannedCredential() }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text(stringResource(R.string.settings_confirm_title, clearLabel)) },
            text = { Text(stringResource(if (packagesOnlyInstance != null) R.string.lock_leave_text else R.string.settings_clear_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    onSignOut()
                }) { Text(clearLabel) }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** The certificate shown in the warning, whether the attempt was a Save (true) or a Test, and whether it was a password sign-in. */
private class UntrustedPrompt(val certificate: CertificateDetails, val save: Boolean, val password: Boolean = false)

internal fun signInFeedbackColor(isError: Boolean, error: Color, normal: Color): Color =
    if (isError) error else normal

private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())

private fun formatDate(instant: java.time.Instant): String = dateFormat.format(instant)

private fun canonicalUrlOrNull(url: String): String? =
    try {
        NetBoxClient.normalizeUrl(url)
    } catch (_: IllegalArgumentException) {
        null
    }

private fun statusText(res: Resources, status: NetBoxStatus): String =
    res.getString(if (status.hasMapPlugin) R.string.settings_status_with_map else R.string.settings_status_without_map, status.version)
