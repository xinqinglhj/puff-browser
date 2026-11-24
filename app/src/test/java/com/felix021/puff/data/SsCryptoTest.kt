package com.felix021.puff.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SsCryptoTest {

    private val password = "test-password".toByteArray()

    @Test
    fun keyLengthsMatchMethods() {
        assertEquals(16, SsCipher.masterKeyOf("aes-128-gcm", password)!!.size)
        assertEquals(32, SsCipher.masterKeyOf("aes-256-gcm", password)!!.size)
        assertEquals(32, SsCipher.masterKeyOf("chacha20-ietf-poly1305", password)!!.size)
        assertNull(SsCipher.masterKeyOf("rc4-md5", password))
    }

    @Test
    fun hkdfProducesFullLengthKey() {
        val ikm = ByteArray(32) { it.toByte() }
        val salt = ByteArray(32) { (it * 3).toByte() }
        val key = SsCipher.hkdfSha1(ikm, salt, 32)
        assertEquals(32, key.size)
        // 第一块 20B 与延展块不能相同（单块补零会退化成前缀重复）
        assertFalse(key.copyOfRange(0, 20).contentEquals(key.copyOfRange(12, 32)))
    }

    @Test
    fun aeadRoundTripAes256() = roundTrip("aes-256-gcm")

    @Test
    fun aeadRoundTripAes128() = roundTrip("aes-128-gcm")

    @Test
    fun aeadRoundTripChaCha() = roundTrip("chacha20-ietf-poly1305")

    private fun roundTrip(method: String) {
        val master = SsCipher.masterKeyOf(method, password)!!
        val sender = SsCipher(method, master)
        val receiver = SsCipher(method, master)
        receiver.setSalt(sender.newSalt())

        val blocks = listOf(
            ByteArray(0),
            "hello shadowsocks".toByteArray(),
            ByteArray(SsCipher.MAX_CHUNK) { (it % 251).toByte() },
            ByteArray(1) { 7 },
        )
        for (plain in blocks) {
            val sealed = sender.seal(plain)
            // [18B 加密长度块][载荷 + 16B tag]
            assertEquals(18 + plain.size + 16, sealed.size)
            val lenBlock = sealed.copyOfRange(0, 18)
            assertEquals(plain.size, receiver.openLength(lenBlock))
            assertArrayEquals(plain, receiver.openPayload(sealed.copyOfRange(18, sealed.size)))
        }
    }

    @Test
    fun rejectsOversizedChunk() {
        val master = SsCipher.masterKeyOf("aes-256-gcm", password)!!
        val c = SsCipher("aes-256-gcm", master)
        c.newSalt()
        val ex = runCatching { c.seal(ByteArray(SsCipher.MAX_CHUNK + 1)) }
        assertNotNull(ex.exceptionOrNull())
    }

    @Test
    fun rejectsUnsupportedMethod() {
        val ex = runCatching { SsCipher("aes-192-gcm", ByteArray(24)) }
        assertNotNull(ex.exceptionOrNull())
    }
}
