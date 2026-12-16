package br.com.fieldcompanion.data.scan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Import codes of site packages (issue #16). Test-only keys. */
class SiteImportQrCodeTest {
    private val key = ByteArray(32) { it.toByte() }
    private val fp = "ab".repeat(32)
    private val text = "racktrail-import:v1?k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8&fp=$fp"

    @Test fun encodesAndParsesTheKeyAndFingerprint() {
        assertEquals(text, SiteImportQrCode.encode(key, fp))
        val code = SiteImportQrCode.parse("  $text\n") as SiteImportQrCode.Valid
        assertArrayEquals(key, code.key())
        assertEquals(fp, code.fingerprint)
        // Parameters in either order.
        assertTrue(SiteImportQrCode.parse("racktrail-import:v1?fp=$fp&k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8") is SiteImportQrCode.Valid)
    }

    @Test fun theKeyNeverShowsInTextAndCanNotBeChangedFromOutside() {
        val code = SiteImportQrCode.parse(text) as SiteImportQrCode.Valid
        assertFalse(code.toString().contains("AAECAwQF"))
        code.key()[0] = 99
        assertArrayEquals(key, code.key())
    }

    @Test fun refusesAnythingElse() {
        fun error(raw: String?) = (SiteImportQrCode.parse(raw) as SiteImportQrCode.Invalid).reason
        assertEquals(SiteImportQrCode.Error.EMPTY, error(null))
        assertEquals(SiteImportQrCode.Error.EMPTY, error("  "))
        assertEquals(SiteImportQrCode.Error.TOO_LARGE, error("x".repeat(SiteImportQrCode.MAX_PAYLOAD_LENGTH + 1)))
        assertEquals(SiteImportQrCode.Error.INVALID_FORMAT, error("nfc-login:v1?url=x"))
        assertEquals(SiteImportQrCode.Error.UNSUPPORTED_VERSION, error(text.replace(":v1?", ":v2?")))
        for (bad in listOf(
            text.replace("&fp=", "&fp=A"), // uppercase / long fingerprint
            text.substringBefore("&fp="), // no fingerprint
            "$text&k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8", // duplicate
            "$text&extra=1",
            text.replace("k=AAEC", "k=AAE"), // short key
            text.replace("k=AAEC", "k=AA+C"), // not base64url
        )) {
            assertEquals(bad, SiteImportQrCode.Error.INVALID_FORMAT, error(bad))
        }
    }
}
