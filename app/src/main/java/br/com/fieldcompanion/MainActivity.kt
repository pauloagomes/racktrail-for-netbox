package br.com.fieldcompanion

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import br.com.fieldcompanion.currentAppLanguage
import br.com.fieldcompanion.setAppLanguage
import br.com.fieldcompanion.ui.FieldApp
import br.com.fieldcompanion.ui.components.ActivityOverlayLayout
import br.com.fieldcompanion.ui.screens.LockScreen
import br.com.fieldcompanion.ui.screens.PhoneRegistrationScreen
import br.com.fieldcompanion.ui.screens.SignInDraftViewModel
import br.com.fieldcompanion.ui.screens.SignInScreen
import br.com.fieldcompanion.ui.screens.SiteImportDialog
import br.com.fieldcompanion.ui.screens.SiteImportViewModel
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import kotlinx.coroutines.launch
import br.com.fieldcompanion.ui.theme.FieldTheme
import br.com.fieldcompanion.work.DownloadNotifications

class MainActivity : AppCompatActivity() {
    private val signInDraft by viewModels<SignInDraftViewModel>()
    private val session get() = (application as FieldCompanionApp).session

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DownloadNotifications(this).refreshExistingChannel()
        setSecure(true)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            FieldTheme {
                val ready by session.ready.collectAsState()
                val active by session.active.collectAsState()
                val busy by session.busy.collectAsState()
                val cleanup by session.cleanupRequired.collectAsState()
                val message by session.message.collectAsState()
                var settingsOpen by rememberSaveable { mutableStateOf(false) }
                var offlineSitesFromSettings by rememberSaveable { mutableStateOf(false) }
                var registering by rememberSaveable { mutableStateOf(false) }
                var accountlessImport by rememberSaveable { mutableStateOf(false) }
                // "See devices" after an import or on a saved copy: Find lists that site's devices next.
                var siteDevices by rememberSaveable { mutableStateOf<Long?>(null) }
                val locked by session.locked.collectAsState()
                var noScreenLock by rememberSaveable { mutableStateOf(false) }
                val current = active
                val packagesOnly = current?.packagesOnly == true
                // A packages-only session has no account: the sign-in form starts empty.
                val accountCredentials = current?.credentials?.takeIf { !packagesOnly }
                val showLock = packagesOnly && locked && !cleanup
                val showSettings = (settingsOpen && !offlineSitesFromSettings) || cleanup || current == null
                LaunchedEffect(current, ready) {
                    if (ready) signInDraft.forAccount(accountCredentials, current?.generation)
                    if (current == null) {
                        settingsOpen = false
                        offlineSitesFromSettings = false
                        siteDevices = null
                    }
                }
                if (showSettings || showLock || packagesOnly) SideEffect { setSecure(true) }
                LaunchedEffect(showLock) {
                    if (showLock) promptUnlock { noScreenLock = it }
                }

                // The outer layout hosts overlays that outlive a session change (the accountless import).
                ActivityOverlayLayout(Modifier.fillMaxSize()) {
                    when {
                        !ready -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        showLock -> LockScreen(
                            noScreenLock = noScreenLock,
                            busy = busy,
                            onUnlock = { promptUnlock { noScreenLock = it } },
                            onLeave = session::signOut,
                        )
                        showSettings -> ActivityOverlayLayout(Modifier.fillMaxSize()) {
                            SignInScreen(
                                draft = signInDraft,
                                sessionGeneration = current?.generation,
                                credentials = accountCredentials,
                                signedIn = current != null,
                                busy = busy,
                                cleanupRequired = cleanup,
                                error = message?.let { stringResource(it) },
                                pendingRevocations = session.pendingRevocations,
                                passwordSignIn = session.passwordSignIn,
                                onSave = session::save,
                                onSampleData = if (BuildConfig.DEBUG && current == null && !cleanup) ({
                                    signInDraft.discard()
                                    session.useSampleData()
                                }) else null,
                                onSignOut = {
                                    signInDraft.discard()
                                    session.signOut()
                                },
                                onBack = {
                                    signInDraft.discard()
                                    settingsOpen = false
                                },
                                selectedLanguage = currentAppLanguage(this@MainActivity),
                                onSelectLanguage = { setAppLanguage(this@MainActivity, it) },
                                onOpenOfflineSites = {
                                    signInDraft.discard()
                                    offlineSitesFromSettings = true
                                },
                                packagesOnlyInstance = current?.packagesOnlyInstance,
                                onRegisterPhone = { registering = true },
                                onImportPackage = if (current == null && !cleanup) ({ accountlessImport = true }) else null,
                            )
                            if (registering) PhoneRegistrationScreen(onClose = { registering = false })
                        }
                        current != null -> key(current.generation.value, current.credentials?.certificateSha256) {
                            if (!packagesOnly) SideEffect { setSecure(false) }
                            FieldApp(
                                repository = current.repository,
                                localStore = current.store,
                                planImages = current.planImages,
                                onOpenSettings = {
                                    setSecure(true)
                                    offlineSitesFromSettings = false
                                    settingsOpen = true
                                },
                                onToggleOffline = current.toggleOffline,
                                usingSampleData = current.credentials == null,
                                offlineSitesBack = if (offlineSitesFromSettings) ({ offlineSitesFromSettings = false }) else null,
                                siteDevices = siteDevices,
                                onSiteDevices = { site ->
                                    siteDevices = site
                                    // From Settings' Offline sites too: leave Settings for Find.
                                    if (site != null) {
                                        offlineSitesFromSettings = false
                                        settingsOpen = false
                                    }
                                },
                            )
                        }
                    }
                    if (accountlessImport) {
                        // Its own model, bound to the session holder: the result stays on screen while the
                        // first package opens packages-only mode and the app switches to the imported site.
                        val accountless: SiteImportViewModel = viewModel(key = "accountless-site-import")
                        SideEffect { accountless.bind(session) { file, replace -> session.importWithoutAccount(file, replace) } }
                        SiteImportDialog(
                            accountless,
                            onClose = { accountlessImport = false },
                            intro = stringResource(R.string.site_import_intro_packages_only),
                            onShowDevices = { site -> siteDevices = site },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        session.cameToForeground()
        session.foreground.value = true
    }

    override fun onStop() {
        session.foreground.value = false
        // A configuration change is not leaving the app.
        if (!isChangingConfigurations) session.wentToBackground()
        super.onStop()
    }

    /**
     * Asks for the phone's screen lock or biometrics; [onNoScreenLock] true when the phone has
     * neither (the lock screen then only offers to leave packages-only mode).
     */
    private fun promptUnlock(onNoScreenLock: (Boolean) -> Unit) {
        val authenticators = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            onNoScreenLock(true)
            return
        }
        onNoScreenLock(false)
        // The prompt is a fragment: show it once the activity is resumed (not while it is starting).
        lifecycleScope.launch {
            lifecycle.withResumed {
                val prompt = BiometricPrompt(this@MainActivity, ContextCompat.getMainExecutor(this@MainActivity), object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = session.unlock()
                })
                prompt.authenticate(
                    BiometricPrompt.PromptInfo.Builder()
                        .setTitle(getString(R.string.lock_title))
                        .setSubtitle(getString(R.string.lock_text))
                        .setAllowedAuthenticators(authenticators)
                        .build(),
                )
            }
        }
    }

    private fun setSecure(enabled: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        if (enabled) window.addFlags(flag) else window.clearFlags(flag)
    }

}
