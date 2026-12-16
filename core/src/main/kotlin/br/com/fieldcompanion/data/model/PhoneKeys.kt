package br.com.fieldcompanion.data.model

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

/*
 * Registered phones (issue #16, RFC §8.2): each phone has its own RSA key pair, made in the Android
 * Keystore. NetBox encrypts a site package's key for the phones chosen at export, so the package
 * opens only on them. The public key travels as a registration code; the private key never leaves
 * the phone.
 */

/** This phone's key for site packages. The private key stays where it was made (the Keystore). */
interface PhoneKey {
    /** [PhoneIds.idOf] the public key: how packages name this phone. */
    val phoneId: String

    /** The public key, DER `SubjectPublicKeyInfo`. */
    val publicKey: ByteArray

    /**
     * Decrypts a package key wrapped for this phone (RSA-OAEP, SHA-256, MGF1 with SHA-1, empty
     * label). Throws when it does not unwrap.
     */
    fun unwrap(wrapped: ByteArray): ByteArray
}

object PhoneIds {
    private val ID = Regex("[0-9a-f]{64}")

    /** SHA-256 of a public key in DER `SubjectPublicKeyInfo` form, 64 lowercase hex digits. */
    fun idOf(publicKey: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(publicKey).joinToString("") { "%02x".format(it) }

    fun isId(text: String) = ID.matches(text)

    /** What people compare: the first 16 hex digits, uppercase, in four groups (`AB12 CD34 EF56 7890`). */
    fun fingerprint(phoneId: String): String {
        require(isId(phoneId)) { "Not a phone id" }
        return phoneId.take(16).uppercase().chunked(4).joinToString(" ")
    }
}

/**
 * The code an administrator adds in NetBox to register a phone:
 * `racktrail-phone:v1?k=<public key DER, base64url without padding>&m=<phone model, percent-encoded>`.
 * Public: it lets NetBox encrypt for this phone, not read anything.
 */
object PhoneRegistrationCode {
    private const val PREFIX = "racktrail-phone:v1?"
    const val MAX_MODEL_CHARS = 64

    fun encode(publicKey: ByteArray, model: String?): String {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(publicKey)
        val name = model?.trim()?.take(MAX_MODEL_CHARS)?.takeIf { it.isNotEmpty() }
        return PREFIX + "k=" + key + (name?.let { "&m=" + URLEncoder.encode(it, StandardCharsets.UTF_8).replace("+", "%20") } ?: "")
    }

    /** The public key and model of a code, or null when it is not a version 1 phone code. */
    fun parse(text: String): Pair<ByteArray, String?>? {
        val trimmed = text.trim()
        if (!trimmed.startsWith(PREFIX) || trimmed.length > 4096) return null
        val values = linkedMapOf<String, String>()
        for (part in trimmed.removePrefix(PREFIX).split('&')) {
            val separator = part.indexOf('=')
            if (separator <= 0) return null
            val name = part.substring(0, separator)
            if (name !in setOf("k", "m") || values.put(name, part.substring(separator + 1)) != null) return null
        }
        val key = values["k"]?.takeIf { Regex("[A-Za-z0-9_-]+").matches(it) } ?: return null
        val bytes = try {
            Base64.getUrlDecoder().decode(key)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val model = try {
            values["m"]?.let { URLDecoder.decode(it, StandardCharsets.UTF_8) }
        } catch (_: IllegalArgumentException) {
            return null
        }
        return bytes to model
    }
}
