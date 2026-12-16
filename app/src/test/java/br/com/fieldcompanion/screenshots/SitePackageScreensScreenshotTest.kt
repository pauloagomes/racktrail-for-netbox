package br.com.fieldcompanion.screenshots

import android.app.Application
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import br.com.fieldcompanion.R
import br.com.fieldcompanion.data.model.PhoneIds
import br.com.fieldcompanion.data.model.PhoneKey
import br.com.fieldcompanion.data.model.PhoneRegistrationCode
import br.com.fieldcompanion.ui.screens.LockScreen
import br.com.fieldcompanion.ui.screens.PhoneRegistrationContent
import br.com.fieldcompanion.ui.screens.PhoneRegistrationState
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
 * Site packages without network to NetBox (issue #16, RFC §8.2): registering the phone and the lock
 * of packages-only mode. The phone key here is fictitious bytes, never a real key.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SitePackageScreensScreenshotTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun label(id: Int, vararg args: Any) = app.getString(id, *args)

    @Before fun setUp() = fixEnvironment()

    @Test fun registrationShowsTheQrCodeAndFingerprint() = ScreenVariant.entries.forEach { variant ->
        val state = PhoneRegistrationState.Ready.of(FictitiousPhoneKey, "Fictitious Phone X1")
        showScreen(variant, { PhoneRegistrationContent(state, onClose = {}, onRetry = {}) }) {
            waitForText(state.fingerprint)
            compose.onNodeWithText("Fictitious Phone X1", substring = true).assertExists()
            captureScreen("phone-registration", variant)
        }
    }

    @Test fun registrationInBrazilianPortuguese() {
        val state = PhoneRegistrationState.Ready.of(FictitiousPhoneKey, "Fictitious Phone X1")
        showScreen(ScreenVariant.PHONE, { PhoneRegistrationContent(state, onClose = {}, onRetry = {}) }, localeQualifier = "pt-rBR") {
            waitForText(state.fingerprint)
            captureScreen("pt-br-phone-registration", ScreenVariant.PHONE)
        }
    }

    @Test fun registrationExplainsTheMissingScreenLock() = ScreenVariant.entries.forEach { variant ->
        var retries = 0
        showScreen(variant, { PhoneRegistrationContent(PhoneRegistrationState.NoScreenLock, onClose = {}, onRetry = { retries++ }) }) {
            waitForText(label(R.string.phone_register_no_lock))
            captureScreen("phone-registration-no-lock", variant)
            compose.onNodeWithText(label(R.string.phone_register_check_again)).performClick()
            assertEquals(1, retries)
        }
    }

    @Test fun registrationCodeMatchesTheKey() {
        val state = PhoneRegistrationState.Ready.of(FictitiousPhoneKey, "Fictitious Phone X1")
        val (key, model) = PhoneRegistrationCode.parse(state.code)!!
        assertTrue(key.contentEquals(FictitiousPhoneKey.publicKey))
        assertEquals("Fictitious Phone X1", model)
        assertEquals(PhoneIds.fingerprint(FictitiousPhoneKey.phoneId), state.fingerprint)
    }

    @Test fun lockAsksToUnlock() = ScreenVariant.entries.forEach { variant ->
        var unlocks = 0
        showScreen(variant, { LockScreen(noScreenLock = false, busy = false, onUnlock = { unlocks++ }, onLeave = {}) }) {
            waitForText(label(R.string.lock_title))
            captureScreen("lock", variant)
            compose.onNodeWithText(label(R.string.lock_unlock)).performClick()
            assertEquals(1, unlocks)
        }
    }

    @Test fun lockInBrazilianPortuguese() {
        showScreen(ScreenVariant.PHONE, { LockScreen(noScreenLock = false, busy = false, onUnlock = {}, onLeave = {}) }, localeQualifier = "pt-rBR") {
            waitForText(label(R.string.lock_title))
            captureScreen("pt-br-lock", ScreenVariant.PHONE)
        }
    }

    @Test fun leavingFromTheLockNeedsConfirmation() {
        var left = 0
        var checks = 0
        showScreen(ScreenVariant.PHONE, { LockScreen(noScreenLock = true, busy = false, onUnlock = { checks++ }, onLeave = { left++ }) }) {
            waitForText(label(R.string.lock_no_screen_lock))
            captureScreen("lock-no-screen-lock", ScreenVariant.PHONE)
            compose.onNodeWithText(label(R.string.phone_register_check_again)).performClick()
            assertEquals(1, checks)
            compose.onNodeWithText(label(R.string.packages_only_leave)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, left)
            captureScreen("lock-leave-confirmation", ScreenVariant.PHONE)
        }
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }
}

/** Fictitious key bytes: enough for the QR code and fingerprint, never unwraps anything. */
private object FictitiousPhoneKey : PhoneKey {
    override val publicKey = ByteArray(422) { it.toByte() }
    override val phoneId = PhoneIds.idOf(publicKey)
    override fun unwrap(wrapped: ByteArray): ByteArray = error("Fictitious key")
}
