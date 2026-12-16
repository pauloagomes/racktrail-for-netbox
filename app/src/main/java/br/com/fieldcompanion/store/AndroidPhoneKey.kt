package br.com.fieldcompanion.store

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import br.com.fieldcompanion.data.model.PhoneIds
import br.com.fieldcompanion.data.model.PhoneKey
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * This phone's key for site packages (RFC §8.2, issue #16): an RSA 3072 key pair in the Android
 * Keystore, for decryption with OAEP (SHA-256, MGF1 with SHA-1, empty label: the parameters every
 * Keystore implements). The private key can't be exported; from Android 9 it works only while the
 * phone is unlocked. The key is the phone's identity in NetBox, so it outlives sign-out; uninstalling
 * the app, clearing its data or removing the screen lock can delete it, and the phone then shows a
 * new registration code.
 */
internal class AndroidPhoneKey(private val context: Context, private val alias: String = ALIAS) {

    /** The phone has a PIN, pattern or password: the key is only made on such a phone. */
    fun deviceSecure(): Boolean = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** The existing key, or null when the phone has none yet (or it was deleted with the screen lock). */
    @Synchronized
    fun existing(): PhoneKey? {
        val store = keyStore()
        val certificate = store.getCertificate(alias) ?: return null
        val privateKey = store.getKey(alias, null) as? PrivateKey ?: return null
        return Key(certificate.publicKey.encoded, privateKey)
    }

    /** The existing key, or a new one. Throws [NoScreenLock] on a phone without a screen lock. */
    @Synchronized
    fun getOrCreate(): PhoneKey {
        existing()?.let { return it }
        if (!deviceSecure()) throw NoScreenLock()
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(KEY_BITS)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setUnlockedDeviceRequired(true) }
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE).run {
            initialize(spec)
            generateKeyPair()
        }
        return checkNotNull(existing()) { "The phone key was not saved." }
    }

    private fun keyStore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    class NoScreenLock : IllegalStateException("The phone has no screen lock.")

    private class Key(override val publicKey: ByteArray, private val privateKey: PrivateKey) : PhoneKey {
        override val phoneId: String = PhoneIds.idOf(publicKey)

        override fun unwrap(wrapped: ByteArray): ByteArray = Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, privateKey, OAEP)
            doFinal(wrapped)
        }
    }

    private companion object {
        const val ALIAS = "racktrail_phone_key_v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_BITS = 3072
        const val TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
        val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    }
}
