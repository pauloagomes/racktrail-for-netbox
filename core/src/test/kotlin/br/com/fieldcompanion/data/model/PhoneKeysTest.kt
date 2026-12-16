package br.com.fieldcompanion.data.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneKeysTest {
    private val key = ByteArray(422) { it.toByte() }

    @Test fun `the id is the SHA-256 of the public key and the fingerprint its first 16 digits`() {
        val id = PhoneIds.idOf("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", id)
        assertEquals("BA78 16BF 8F01 CFEA", PhoneIds.fingerprint(id))
    }

    @Test fun `a registration code carries the key and the model`() {
        val code = PhoneRegistrationCode.encode(key, "Galaxy A54 5G & Co")
        assertEquals(true, code.startsWith("racktrail-phone:v1?k="))
        assertEquals(true, code.endsWith("&m=Galaxy%20A54%205G%20%26%20Co"))
        val (parsed, model) = PhoneRegistrationCode.parse("  $code\n")!!
        assertArrayEquals(key, parsed)
        assertEquals("Galaxy A54 5G & Co", model)
    }

    @Test fun `the model is optional and other codes are refused`() {
        val (parsed, model) = PhoneRegistrationCode.parse(PhoneRegistrationCode.encode(key, " "))!!
        assertArrayEquals(key, parsed)
        assertNull(model)
        listOf(
            "",
            "racktrail-import:v1?k=AAAA",
            "racktrail-phone:v2?k=AAAA",
            "racktrail-phone:v1?m=x",
            "racktrail-phone:v1?k=AA+A",
            "racktrail-phone:v1?k=AAAA&k=AAAA",
            "racktrail-phone:v1?k=AAAA&x=1",
        ).forEach { assertNull(it, PhoneRegistrationCode.parse(it)) }
    }
}
