package com.patronhubdevs.securemessages.messaging

import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrimitivesTest {
    @Test
    fun `HKDF matches RFC 5869 test case 1`() {
        val okm = Hkdf.derive(
            ikm = ByteArray(22) { 0x0b },
            salt = ByteArray(13) { it.toByte() },
            info = ByteArray(10) { (0xf0 + it).toByte() },
            length = 42,
        )
        assertContentEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"), okm)
    }

    @Test
    fun `public key encoding round trips`() {
        val kp = P256.generate()
        val raw = P256.encodePublic(kp.public)
        assertTrue(raw.size == 65 && raw[0] == 4.toByte())
        assertContentEquals(raw, P256.encodePublic(P256.decodePublic(raw)))
    }

    @Test
    fun `off-curve points are rejected (invalid curve attack)`() {
        val raw = P256.encodePublic(P256.generate().public)
        val bad = raw.clone().also { it[64] = (it[64] + 1).toByte() }
        assertFailsWith<MalformedException> { P256.decodePublic(bad) }
        assertFailsWith<MalformedException> { P256.decodePublic(ByteArray(65)) }
        assertFailsWith<MalformedException> { P256.decodePublic(raw.copyOf(64)) }
        assertFailsWith<MalformedException> { P256.decodePublic(byteArrayOf(2) + raw.copyOfRange(1, 65)) }
        // coordinate >= p
        val big = BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE).toByteArray().takeLast(32).toByteArray()
        assertFailsWith<MalformedException> { P256.decodePublic(byteArrayOf(4) + big + big) }
    }

    @Test
    fun `ECDH is symmetric`() {
        val a = P256.generate(); val b = P256.generate()
        assertContentEquals(P256.ecdh(a.private, P256.decodePublic(P256.encodePublic(b.public))), P256.ecdh(b.private, P256.decodePublic(P256.encodePublic(a.public))))
    }

    @Test
    fun `signatures verify and reject tampering`() {
        val kp = P256.generate()
        val pub = P256.encodePublic(kp.public)
        val sig = P256.sign(kp.private, "data".toByteArray())
        assertTrue(P256.verify(pub, "data".toByteArray(), sig))
        assertFalse(P256.verify(pub, "datA".toByteArray(), sig))
        assertFalse(P256.verify(P256.encodePublic(P256.generate().public), "data".toByteArray(), sig))
        assertFalse(P256.verify(pub, "data".toByteArray(), sig.copyOf(sig.size - 1)))
    }

    @Test
    fun `display name rules reject spoofing characters`() {
        assertTrue(NameRules.isValid("Maria Santos"))
        assertFalse(NameRules.isValid(""))
        assertFalse(NameRules.isValid(" padded "))
        assertFalse(NameRules.isValid("a".repeat(41)))
        assertFalse(NameRules.isValid("evil‮gnp.exe")) // right-to-left override
        assertFalse(NameRules.isValid("line\nbreak"))
    }
}
