package com.patronhubdevs.securemessages.messaging

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * NIST P-256 primitives from the platform providers (available on every Android API >= 26 and every JDK, unlike X25519/Ed25519
 * which need API 33). Public keys are exchanged as 65-byte uncompressed X9.62 points and are validated to lie on the curve
 * before use (invalid-curve attack mitigation, OWASP / NIST SP 800-56A section 5.6.2.3).
 */
internal object P256 {
    const val POINT_SIZE = 65

    private val params: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
    }
    private val p: BigInteger get() = (params.curve.field as ECFieldFp).p

    fun generate(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun encodePublic(key: PublicKey): ByteArray {
        val w = (key as ECPublicKey).w
        return byteArrayOf(0x04) + fixed32(w.affineX) + fixed32(w.affineY)
    }

    fun decodePublic(raw: ByteArray): ECPublicKey {
        if (raw.size != POINT_SIZE || raw[0] != 0x04.toByte()) throw MalformedException("bad public key encoding")
        val x = BigInteger(1, raw.copyOfRange(1, 33))
        val y = BigInteger(1, raw.copyOfRange(33, 65))
        if (x >= p || y >= p) throw MalformedException("coordinate out of range")
        val lhs = y.multiply(y).mod(p)
        val rhs = x.pow(3).add(params.curve.a.multiply(x)).add(params.curve.b).mod(p)
        if (lhs != rhs) throw MalformedException("point is not on the curve")
        return try {
            KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params)) as ECPublicKey
        } catch (e: java.security.GeneralSecurityException) {
            throw MalformedException("unusable public key")
        }
    }

    fun decodePrivate(pkcs8: ByteArray): PrivateKey = try {
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
    } catch (e: java.security.GeneralSecurityException) {
        throw MalformedException("unusable private key")
    }

    /** Raw ECDH shared secret (32-byte X coordinate). Always pass it through [Hkdf] before use. */
    fun ecdh(priv: PrivateKey, pub: ECPublicKey): ByteArray {
        val secret = KeyAgreement.getInstance("ECDH").apply { init(priv); doPhase(pub, true) }.generateSecret()
        if (secret.all { it == 0.toByte() }) throw MalformedException("degenerate shared secret")
        return secret
    }

    fun sign(priv: PrivateKey, data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").apply { initSign(priv); update(data) }.sign()

    fun verify(pubRaw: ByteArray, data: ByteArray, sig: ByteArray): Boolean = try {
        Signature.getInstance("SHA256withECDSA").apply { initVerify(decodePublic(pubRaw)); update(data) }.verify(sig)
    } catch (e: Exception) {
        false
    }

    private fun fixed32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size == 33 && b[0] == 0.toByte() -> b.copyOfRange(1, 33)
            b.size < 32 -> ByteArray(32 - b.size) + b
            else -> throw IllegalStateException("coordinate too large")
        }
    }
}

/** HKDF-SHA256 (RFC 5869). */
internal object Hkdf {
    fun derive(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(salt.isNotEmpty() && length in 1..255 * 32)
        val prk = hmac(salt, ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var counter = 1
        while (out.size() < length) {
            t = hmac(prk, t + info + byteArrayOf(counter.toByte()))
            out.write(t)
            counter++
        }
        return out.toByteArray().copyOf(length)
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
}
