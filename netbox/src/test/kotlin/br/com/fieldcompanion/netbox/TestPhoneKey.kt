package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.model.PhoneIds
import br.com.fieldcompanion.data.model.PhoneKey
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher

/**
 * A phone key for JVM tests: the same RSA-OAEP the Android Keystore key does, with the private key
 * in memory. Test-only.
 */
internal class TestPhoneKey(private val pair: KeyPair) : PhoneKey {
    override val publicKey: ByteArray = pair.public.encoded
    override val phoneId: String = PhoneIds.idOf(publicKey)

    override fun unwrap(wrapped: ByteArray): ByteArray =
        Cipher.getInstance(SitePackageFormat.OAEP_TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, pair.private, SitePackageFormat.OAEP)
            doFinal(wrapped)
        }

    companion object {
        /** Two phones, made once per test run (RSA 3072 takes a moment). */
        val first: TestPhoneKey by lazy { generate() }
        val second: TestPhoneKey by lazy { generate() }

        fun generate() = TestPhoneKey(KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair())

        /** A PKCS#8 PEM private key (text around it is ignored), like the cross-language vectors' test-only phone key. */
        fun fromPem(pem: String): TestPhoneKey {
            val der = Base64.getMimeDecoder().decode(
                pem.substringAfter("-----BEGIN PRIVATE KEY-----").substringBefore("-----END PRIVATE KEY-----"),
            )
            val factory = KeyFactory.getInstance("RSA")
            val private = factory.generatePrivate(PKCS8EncodedKeySpec(der)) as RSAPrivateCrtKey
            val public = factory.generatePublic(RSAPublicKeySpec(private.modulus, private.publicExponent))
            return TestPhoneKey(KeyPair(public, private))
        }
    }
}
