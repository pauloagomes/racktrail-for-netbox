package br.com.fieldcompanion.screenshots

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.AppLanguageChoice
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.PingTracker
import br.com.fieldcompanion.data.local.InMemoryPendingTokenRevocations
import br.com.fieldcompanion.data.local.NetBoxCredentials
import br.com.fieldcompanion.data.local.SignInAttempts
import br.com.fieldcompanion.data.local.SignInCooldown
import br.com.fieldcompanion.netbox.NetBoxClient
import br.com.fieldcompanion.ui.LocalRepository
import br.com.fieldcompanion.ui.components.ActivityOverlayLayout
import br.com.fieldcompanion.ui.photos.PhotoStampSettings
import br.com.fieldcompanion.ui.scan.LabelScanner
import br.com.fieldcompanion.ui.screens.DeviceScreen
import br.com.fieldcompanion.ui.screens.SignInScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screens of the app with sample data only (generic names, private and TEST-NET addresses), drawn
 * on the JVM. `recordRoborazziDebug` writes the references in src/test/screenshots, and
 * `verifyRoborazziDebug` fails when a screen changes. Plain unit-test runs only render them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val res get() = ApplicationProvider.getApplicationContext<Application>().resources

    @Before fun setUp() = fixEnvironment()

    @After fun tearDown() = scope.cancel()

    /* ---------- Sign in (user name and password) ---------- */

    private fun attempts(refusalStartsWait: Boolean) = SignInAttempts<NetBoxClient.VerifiedConnection>(
        scope, SignInCooldown(baseMillis = 30_000), { 0L }, isRefusal = { refusalStartsWait },
    )

    @Composable
    private fun SignIn(
        attempts: SignInAttempts<NetBoxClient.VerifiedConnection>,
        credentials: NetBoxCredentials? = null,
        signedIn: Boolean = false,
        selectedLanguage: AppLanguageChoice = AppLanguageChoice.SYSTEM_DEFAULT,
        qrScannerContent: (@Composable ((String) -> Unit, () -> Unit) -> Unit)? = null,
        cameraRequest: (@Composable (onGranted: () -> Unit, onDenied: () -> Unit) -> () -> Unit)? = null,
        onRegisterPhone: (() -> Unit)? = null,
        onImportPackage: (() -> Unit)? = null,
    ) = SignInScreen(
        credentials = credentials,
        signedIn = signedIn,
        busy = false,
        cleanupRequired = false,
        error = null,
        pendingRevocations = InMemoryPendingTokenRevocations(),
        passwordSignIn = attempts,
        onSave = {},
        onSampleData = null,
        onSignOut = {},
        onBack = {},
        selectedLanguage = selectedLanguage,
        onSelectLanguage = {},
        appVersion = "1.0.0" to 1,
        qrScannerContent = qrScannerContent ?: { onCode, onClose -> LabelScanner(onCode, onClose) },
        cameraRequest = cameraRequest ?: { onGranted, onDenied ->
            br.com.fieldcompanion.ui.scan.rememberCameraRequest(onGranted, onDenied)
        },
        onRegisterPhone = onRegisterPhone,
        onImportPackage = onImportPackage,
    )

    @Test fun signIn() = ScreenVariant.entries.forEach { variant ->
        val attempts = attempts(refusalStartsWait = false)
        showScreen(variant, { SignIn(attempts) }) {
            val scan = res.getString(R.string.sign_in_qr_scan)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(scan)).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(compose.onAllNodes(hasText(res.getString(R.string.sign_in_qr_help_link))).fetchSemanticsNodes().isNotEmpty())
            captureScreen("sign-in", variant)
        }
    }

    /** Site packages (issue #16): without network to NetBox, register the phone and import packages. */
    @Test fun signInOffersPackagesWithoutNetwork() = ScreenVariant.entries.forEach { variant ->
        val attempts = attempts(refusalStartsWait = false)
        var registered = 0
        var imported = 0
        showScreen(variant, { SignIn(attempts, onRegisterPhone = { registered++ }, onImportPackage = { imported++ }) }) {
            val title = res.getString(R.string.sign_in_no_network_title)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(res.getString(R.string.phone_register_title)).performScrollTo()
            captureScreen("sign-in-no-network", variant)
            compose.onNodeWithText(res.getString(R.string.phone_register_title)).performClick()
            compose.onNodeWithText(res.getString(R.string.offline_sites_import)).performClick()
            assertEquals(1, registered)
            assertEquals(1, imported)
        }
    }

    @Test fun initialSignInScanTapMountsTheScannerOverlay() {
        val attempts = attempts(refusalStartsWait = false)
        showScreen(ScreenVariant.PHONE, {
            ActivityOverlayLayout {
                SignIn(
                    attempts,
                    qrScannerContent = { onCode, onClose ->
                        LabelScanner(onCode, onClose) { Text("Scanner preview mounted") }
                    },
                    cameraRequest = { onGranted, _ -> { onGranted() } },
                )
            }
        }) {
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_scan)).performClick()
            compose.onNodeWithText("Scanner preview mounted").assertExists()
            compose.onNodeWithText(res.getString(R.string.scan_hint)).assertExists()
            compose.onNodeWithContentDescription(res.getString(R.string.a11y_close_scanner)).assertExists()
        }
    }

    @Test fun tokenModeQrShortcutsRemainUsableAfterInvalidToken() {
        val attempts = attempts(refusalStartsWait = false)
        var payload = "nfc-login:v1?url=https%3A%2F%2Fnetbox.example.com&token=nbt_invalid"
        val scanner: @Composable ((String) -> Unit, () -> Unit) -> Unit = { onCode, _ ->
            Column {
                Text("Scanner preview mounted")
                Button(onClick = { onCode(payload) }) { Text("Use QR fixture") }
            }
        }
        showScreen(ScreenVariant.PHONE, {
            ActivityOverlayLayout {
                SignIn(
                    attempts,
                    qrScannerContent = scanner,
                    cameraRequest = { onGranted, _ -> { onGranted() } },
                )
            }
        }) {
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_scan)).performClick()
            compose.onNodeWithText("Use QR fixture").performClick()
            compose.onNodeWithText(res.getString(R.string.settings_save)).performClick()
            compose.onNodeWithText(res.getString(R.string.settings_invalid_token)).assertExists()
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_scan)).assertExists()
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_help_link)).assertExists()

            payload = "nfc-login:v1?url=https%3A%2F%2Freplacement.example.com&token=new.key"
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_scan)).performClick()
            compose.onNodeWithText("Scanner preview mounted").assertExists()
            compose.onNodeWithText("Use QR fixture").performClick()
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_host, "replacement.example.com")).assertExists()
            compose.onNodeWithText(res.getString(R.string.settings_token)).assertExists()
        }
    }

    @Test fun passwordModeQrShortcutsRemainUsableAfterSignInFailure() {
        val attempts = attempts(refusalStartsWait = false)
        val payload = "nfc-login:v1?url=https%3A%2F%2Freplacement.example.com&user=field-tech&password=sample-pass"
        val scanner: @Composable ((String) -> Unit, () -> Unit) -> Unit = { onCode, _ ->
            Column {
                Text("Scanner preview mounted")
                Button(onClick = { onCode(payload) }) { Text("Use QR fixture") }
            }
        }
        showScreen(ScreenVariant.PHONE, {
            ActivityOverlayLayout {
                SignIn(
                    attempts,
                    qrScannerContent = scanner,
                    cameraRequest = { onGranted, _ -> { onGranted() } },
                )
            }
        }) {
            attempts.start { throw FieldError.Unauthorized }
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(res.getString(R.string.sign_in_error_credentials))).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_scan)).assertExists()
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_help_link)).assertExists()
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_scan)).performClick()
            compose.onNodeWithText("Scanner preview mounted").assertExists()
            compose.onNodeWithText("Use QR fixture").performClick()
            compose.onNodeWithText(res.getString(R.string.sign_in_qr_host, "replacement.example.com")).assertExists()
            compose.onNodeWithText(res.getString(R.string.sign_in_user)).assertExists()
        }
    }

    @Test fun qrHelpRecommendsTokenBeforePasswordInBothLanguages() {
        listOf("en", "pt-rBR").forEach { language ->
            val attempts = attempts(refusalStartsWait = false)
            showScreen(ScreenVariant.PHONE, {
                ActivityOverlayLayout { SignIn(attempts) }
            }, localeQualifier = language) {
                compose.onNodeWithText(res.getString(R.string.sign_in_qr_help_link)).performClick()
                val body = res.getString(R.string.sign_in_qr_help_body)
                val token = compose.onNodeWithText(res.getString(R.string.sign_in_qr_help_token_format)).fetchSemanticsNode()
                val password = compose.onNodeWithText(res.getString(R.string.sign_in_qr_help_password_format)).fetchSemanticsNode()
                assertTrue("QR guidance must recommend an expiring API token in $language", body.contains(if (language == "en") "Prefer an API token with an expiration" else "Prefira um token de API com validade"))
                assertTrue("The token format must appear before the password alternative in $language", token.boundsInRoot.top < password.boundsInRoot.top)
            }
        }
    }

    @Test fun signInRejected() = ScreenVariant.entries.forEach { variant ->
        val attempts = attempts(refusalStartsWait = false)
        showScreen(variant, { SignIn(attempts, credentials = SAVED_ACCOUNT) }) {
            attempts.start { throw FieldError.Unauthorized }
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(res.getString(R.string.sign_in_error_credentials))).fetchSemanticsNodes().isNotEmpty() }
            captureScreen("sign-in-rejected", variant)
        }
    }

    @Test fun signInWaitAfterRefusal() = ScreenVariant.entries.forEach { variant ->
        val attempts = attempts(refusalStartsWait = true)
        showScreen(variant, { SignIn(attempts, credentials = SAVED_ACCOUNT) }) {
            attempts.start { throw FieldError.Unauthorized }
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(res.getString(R.string.sign_in_retry_wait))).fetchSemanticsNodes().isNotEmpty() }
            captureScreen("sign-in-wait", variant)
        }
    }

    /* ---------- Account (settings when signed in): app version ---------- */

    @Test fun account() = ScreenVariant.entries.forEach { variant ->
        val attempts = attempts(refusalStartsWait = false)
        showScreen(variant, { SignIn(attempts, credentials = SAVED_ACCOUNT, signedIn = true) }) {
            compose.waitForIdle()
            compose.onNodeWithText(res.getString(R.string.app_full_name)).assertExists()
            compose.onNodeWithText(res.getString(R.string.brand_notice)).assertExists()
            for (option in listOf("Language", "System default", "English", "Português (Brasil)")) {
                assertTrue("Account language option missing: $option", compose.onAllNodes(hasText(option)).fetchSemanticsNodes().isNotEmpty())
            }
            assertTrue(compose.onAllNodes(hasText(res.getString(R.string.sign_in_qr_scan))).fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodes(hasText(res.getString(R.string.sign_in_qr_help_link))).fetchSemanticsNodes().isEmpty())
            captureScreen("account", variant)
        }
    }

    /* ---------- Device with ping, photos ---------- */

    @Composable
    private fun Device(repository: ScreenshotRepository, pings: PingTracker) =
        CompositionLocalProvider(LocalRepository provides repository) {
            DeviceScreen(SW_CORE_01, pings, onOpenRack = { _, _ -> }, onOpenMap = {}, onTrace = {})
        }

    private fun pingTracker() = PingTracker(scope, ScreenshotRepository::pingOutcome) { ScreenshotRepository.CHECKED_AT }

    @Test fun devicePing() = ScreenVariant.entries.forEach { variant ->
        val repository = ScreenshotRepository()
        val pings = pingTracker()
        showScreen(variant, { Device(repository, pings) }) {
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("192.0.2.12", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            pings.ping(ScreenshotRepository.PRIMARY_IP_ID)
            pings.ping(ScreenshotRepository.MGMT_IP_ID)
            val answered = res.getString(R.string.ping_answered_ms, "1.4")
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(answered)).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(res.getString(R.string.ping_title)))
            compose.waitForIdle()
            captureScreen("device-ping", variant)
        }
    }

    @Test fun photos() = ScreenVariant.entries.forEach { variant ->
        val repository = ScreenshotRepository()
        showScreen(variant, { Device(repository, pingTracker()) }) {
            compose.waitUntil(10_000) { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
            val last = ScreenshotRepository.PHOTOS.last().name
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(last))
            compose.waitForIdle()
            assertTrue("thumbnails still loading", thumbnailsShown())
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(res.getString(R.string.photo_add))) // the section header, from below
            compose.waitForIdle()
            captureScreen("photos", variant)
        }
    }

    /** Thumbnails replace their loading spinner once decoded. */
    private fun thumbnailsShown() = compose.onAllNodes(
        androidx.compose.ui.test.hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate),
    ).fetchSemanticsNodes().isEmpty()

    /* ---------- Photo preview and Photos preferences ---------- */

    @Test fun photoPreview() = ScreenVariant.entries.forEach { variant ->
        showScreen(variant, { StampedPreview() }) {
            waitForPreviewImage()
            captureScreen("photo-preview", variant)
        }
    }

    @Test fun photoSettings() = ScreenVariant.entries.forEach { variant ->
        showScreen(variant, { PhotoStampSettings(onClose = {}) }) {
            compose.waitForIdle()
            captureScreen("photo-settings", variant)
        }
    }

    internal fun waitForPreviewImage() {
        // Decoding runs on the composition's thread in tests (LocalPhotoDecodeContext): idle means decoded.
        val send = res.getString(R.string.photo_send)
        compose.waitForIdle()
        compose.onNode(hasText(send) and androidx.compose.ui.test.isEnabled()).assertExists()
    }

    companion object {
        /** SW-CORE-01 in the sample inventory (FakeData.SWC1, internal to :core). */
        const val SW_CORE_01 = 101L

        /** A saved account on a reserved example domain, with a token this app created. */
        val SAVED_ACCOUNT = NetBoxCredentials("https://netbox.example.com/", "nbt_sample.screenshot", ownedTokenId = 7)
    }
}
