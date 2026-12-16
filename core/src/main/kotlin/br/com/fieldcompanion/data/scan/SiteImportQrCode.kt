package br.com.fieldcompanion.data.scan

import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * The import code of a site package (issue #16, docs/site-package-format.md): the package's
 * 256-bit key and the SHA-256 of the package file, shown by NetBox as a QR code next to the
 * download. `racktrail-import:v1?k=<key, base64url without padding>&fp=<64 lowercase hex digits>`.
 *
 * The key opens the package: never log, persist or share this value.
 */
sealed interface SiteImportQrCode {

    class Valid internal constructor(key: ByteArray, val fingerprint: String) : SiteImportQrCode {
        private val key = key.copyOf()

        /** A copy of the package key (32 bytes). */
        fun key(): ByteArray = key.copyOf()

        override fun toString() = "SiteImportQrCode.Valid(fingerprint=$fingerprint, key=[REDACTED])"
    }

    enum class Error { EMPTY, TOO_LARGE, INVALID_FORMAT, UNSUPPORTED_VERSION }

    data class Invalid(val reason: Error) : SiteImportQrCode

    companion object {
        const val KEY_BYTES = 32
        const val MAX_PAYLOAD_LENGTH = 256
        private const val SCHEME = "racktrail-import:"
        private const val PREFIX = "racktrail-import:v1?"
        private val KEY = Regex("[A-Za-z0-9_-]{43}")
        private val FINGERPRINT = Regex("[0-9a-f]{64}")

        fun parse(raw: String?): SiteImportQrCode {
            if (raw.isNullOrBlank()) return Invalid(Error.EMPTY)
            val text = raw.trim()
            if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_PAYLOAD_LENGTH) return Invalid(Error.TOO_LARGE)
            if (!text.startsWith(SCHEME)) return Invalid(Error.INVALID_FORMAT)
            if (!text.startsWith(PREFIX)) return Invalid(Error.UNSUPPORTED_VERSION)
            val values = linkedMapOf<String, String>()
            for (part in text.removePrefix(PREFIX).split('&')) {
                val separator = part.indexOf('=')
                if (separator <= 0) return Invalid(Error.INVALID_FORMAT)
                val name = part.substring(0, separator)
                if (name !in setOf("k", "fp") || values.put(name, part.substring(separator + 1)) != null) {
                    return Invalid(Error.INVALID_FORMAT)
                }
            }
            val encodedKey = values["k"]?.takeIf { KEY.matches(it) } ?: return Invalid(Error.INVALID_FORMAT)
            val fingerprint = values["fp"]?.takeIf { FINGERPRINT.matches(it) } ?: return Invalid(Error.INVALID_FORMAT)
            val key = try {
                Base64.getUrlDecoder().decode(encodedKey)
            } catch (_: IllegalArgumentException) {
                return Invalid(Error.INVALID_FORMAT)
            }
            if (key.size != KEY_BYTES) return Invalid(Error.INVALID_FORMAT)
            return Valid(key, fingerprint)
        }

        /** The text of an import code (used by tests and by exporters written in Kotlin). */
        fun encode(key: ByteArray, fingerprint: String): String {
            require(key.size == KEY_BYTES && FINGERPRINT.matches(fingerprint))
            return PREFIX + "k=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key) + "&fp=" + fingerprint
        }
    }
}
