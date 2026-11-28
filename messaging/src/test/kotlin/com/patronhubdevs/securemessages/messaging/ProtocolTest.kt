package com.patronhubdevs.securemessages.messaging

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Attachments, QR chunking, v1 migration, restart persistence, and known-answer / cross-implementation vectors. */
class ProtocolTest {
    private val w = World()
    private val m = w.m

    // ---- attachments -------------------------------------------------------------------------------------------------
    @Test
    fun `attachments round trip with independent keys`() {
        val data = ByteArray(5000) { (it * 7).toByte() }
        val a = AttachmentCrypto.seal(data, "report.pdf", "application/pdf")
        val b = AttachmentCrypto.seal(data, "report.pdf", "application/pdf")
        assertNotEquals(a.ref.keyHex, b.ref.keyHex); assertNotEquals(a.ref.id, b.ref.id)
        assertContentEquals(data, (AttachmentCrypto.open(a.blob, a.ref) as AttachmentOpen.Ok).bytes)
        assertEquals(AttachmentError.DECRYPT_FAILED, (AttachmentCrypto.open(a.blob, a.ref.copy(keyHex = b.ref.keyHex)) as AttachmentOpen.Err).error)
        assertEquals(AttachmentError.WRONG_ATTACHMENT, (AttachmentCrypto.open(b.blob, a.ref) as AttachmentOpen.Err).error)
        assertEquals(a.ref.id, AttachmentCrypto.peekId(a.blob))
        assertFalse(String(a.blob, Charsets.ISO_8859_1).contains("report"))
    }

    @Test
    fun `modified, truncated or mislabelled attachments are rejected`() {
        val s = AttachmentCrypto.seal(ByteArray(300) { 1 }, "x.bin", "text/plain")
        for (i in listOf(0, 8, 24, 36, s.blob.size / 2, s.blob.size - 1)) {
            val bad = s.blob.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertTrue(AttachmentCrypto.open(bad, s.ref) is AttachmentOpen.Err, "flip $i")
        }
        assertTrue(AttachmentCrypto.open(s.blob.copyOf(20), s.ref) is AttachmentOpen.Err)
        assertTrue(AttachmentCrypto.open(s.blob, s.ref.copy(sha256Hex = "00".repeat(32))) is AttachmentOpen.Err)
        assertEquals("application/octet-stream", AttachmentCrypto.seal(ByteArray(3) { 1 }, "n", "bad mime!").ref.mime)
        kotlin.test.assertFailsWith<IllegalArgumentException> { AttachmentCrypto.seal(ByteArray(0), "n", "a/b") }
        kotlin.test.assertFailsWith<IllegalArgumentException> { AttachmentCrypto.seal(ByteArray(Limits.MAX_ATTACHMENT_BYTES.toInt() + 1), "n", "a/b") }
    }

    @Test
    fun `attachment descriptor travels inside the signed message and a stranger cannot read the file`() {
        val q = w.connect(w.user("Alice"), w.user("Bob"))
        val sealed = AttachmentCrypto.seal("secret file".toByteArray(), "../../etc/passwd", "text/plain")
        val (a1, msg) = w.send(q.a, q.bInA, "see attached", sealed.ref)
        val (b1, res) = m.receive(q.b, msg.wire!!)
        val got = assertIs<ReceiveResult.Received>(res).message
        assertEquals("see attached", got.body)
        val ref = got.attachment!!
        assertFalse(ref.available); assertFalse(ref.name.contains("/"))
        assertEquals("secret file", String((AttachmentCrypto.open(sealed.blob, ref) as AttachmentOpen.Ok).bytes))
        assertEquals(1, m.markAttachmentAvailable(b1, ref.id).messages.count { it.attachment?.available == true })
        assertFalse(msg.wire!!.contains(sealed.ref.keyHex))
    }

    // ---- QR ----------------------------------------------------------------------------------------------------------
    @Test
    fun `small payloads are one QR and large ones chunk and reassemble in any order`() {
        assertEquals(1, QrChunks.split("PHDCARD1:abc").size)
        val big = "PHDMSG1:" + "x".repeat(3000)
        val parts = QrChunks.split(big)
        assertTrue(parts.size > 1 && parts.all { QrChunks.isPart(it) })
        val asm = QrChunks.Assembler()
        var last: QrChunks.Progress = QrChunks.Progress.Invalid
        for (p in parts.shuffled(java.util.Random(7))) last = asm.add(p)
        assertEquals(big, assertIs<QrChunks.Progress.Complete>(last).text)
    }

    @Test
    fun `chunk assembler rejects garbage, mixed sets and corrupted reassembly`() {
        val one = QrChunks.split("A".repeat(2000)); val two = QrChunks.split("B".repeat(2000))
        val asm = QrChunks.Assembler()
        assertEquals(QrChunks.Progress.Invalid, asm.add("hello"))
        assertTrue(asm.add(one[0]) is QrChunks.Progress.Partial)
        assertEquals(QrChunks.Progress.Mismatch, asm.add(two[1]))
        asm.reset()
        val tampered = one.toMutableList().also { it[1] = it[1].dropLast(1) + "Z" }
        var r: QrChunks.Progress = QrChunks.Progress.Invalid
        for (p in tampered) r = asm.add(p)
        assertEquals(QrChunks.Progress.Mismatch, r)
        assertEquals(QrChunks.Progress.Invalid, asm.add("PHDQ1:abcd:9:3:xx"))
        kotlin.test.assertFailsWith<IllegalArgumentException> { QrChunks.split("x".repeat(40_000)) }
    }

    // ---- migration ---------------------------------------------------------------------------------------------------
    @Test
    fun `vault v1 file written by the previous release migrates without data loss`() {
        val v1 = Base64.getDecoder().decode("UEhEVgEBBUFsaWNlAEMwQQIBADATBgcqhkjOPQIBBggqhkjOPQMBBwQnMCUCAQEEIC3p1mkj/ypuWJirkhTcomSHLzJTDYN7VhB2HxnVDUutBMa82eTkqC+3te8YNg1VkFtkZjt/8R8rMqj9pUmOJw7YJHx3Ck8xZx3nSm3gvtA19775N6wTBgOjMEKu+N4iHywAQzBBAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBCcwJQIBAQQg2Q8X4R7ajoOA9U/rRQQJRG40TrpaoqG7dkuTj9O4FuYE8JSpHx/ujoAiZTbSIIaqmb+sTaCD2lBGgeyTrR9ZZK+vTvJvqOvYdiZkoP5t/LtpSI/I4Dj6dpGEkeCcAe5GwQAeAAAAAQNCb2IEUSG1GRMAeL438glhpS/Zoll01xqxZrI5PmISigF4xLseJtvZn//GEMK8ZEcFnidV/7Q6q+t6QXFnLdZSrY9ymwRjT7QxYWmhmFjR3wSkGgKM2n3ZR18h4O9OV0TBEOF+EgVhX9/+b6KxlM+7CJ5Tm1n6FlMas9oGXz3S1DeCsfEiAAABi8/laAABAAAAAiFRylshoZ/et2yJHVQrJ3EgDYaQSuOP2H06P0D2Y/0ElsbYe680CSjyofgBjfckZYcDAAABi8/laAAAAAANaGVsbG8gZnJvbSB2MQAAAa5QSERNU0cxOlVFaE5BWU5YNG5RRE5JaXhEWWFRU3VPUDJIMEUxN1BTQzJXTVNYcTJfeWYwTVdwdjMxbk4wMzBOdVpNOTVtZjU2NndmTDJvOGt4WFc3UXRqS2QxREM3d0dtU2pUcmhkMXRMQWg4X05QNVQ1SGFWVGV3eWlDWHZBWTJXQ3FaZDItLXdBQUFKQV9KY1ZDdzB0OXhIVGFXa0ZYZ1luN3lya09oNzhValZtcGVhRlZqbTVaNElpYUtMelNaNElBZXhGRnZicF9HSHZVZ2lnR2VKelowNEN5RWR1U1VONXdEejNESW1hMEdQNF9uWC1DYzBjY2k2VDhQN3kzVjVCZFgzMGVxbktITVNBWUxwZXZvbFEtVE5FQXNHZlAzSTB4S2dEek4yTWZBUTViVmpybno5ZEFGMXdjbG5rUXV4Mk9UUWlRbmU3WEJoOUdNRVFDSUJzNTBZem5fQ1lMYzZ0MHJveGNoUHFPUEEyNEx4cWZiNG81Tm5GU1pNUlZBaUF2V2VCUE9ZeEVYYXpUdDNic0w3UEJlM1RQTG1KTl9BZjhBVUc5UkdEeFJRbFjW3sy2Aja6EVck60kkcSANhpBK44/YfTo/QPZj/QSWxth7rzQJKPKh+AGN9yRlhwAAAAGLz+Vr6AAAAA5yZXBseSBmcm9tIGJvYgAAAAFsWNbezLYCNroRVyTrSSRx")
        val s = VaultCodec.decode(v1)
        assertEquals("Alice", s.identity!!.displayName)
        assertEquals(1, s.contacts.size); assertEquals("0d86904ae38fd87d3a3f40f663fd0496c6d87baf340928f2a1f8018df7246587", s.contacts[0].id)
        assertTrue(s.contacts[0].verified); assertEquals(Trust.APPROVED, s.contacts[0].trust)
        assertEquals(listOf("hello from v1", "reply from bob"), s.messages.sortedBy { it.timestampMillis }.map { it.body })
        assertEquals(1, s.seen.size)
        val again = VaultCodec.decode(VaultCodec.encode(s))
        assertEquals(s.contacts.map { it.id }, again.contacts.map { it.id })
        assertEquals(s.identity!!.fingerprint, again.identity!!.fingerprint)
        // a migrated identity still produces a card the old contact recognises
        assertEquals(s.identity!!.fingerprint.hex, (ContactCards.decode(m.myCard(s)!!) as Decoded.Ok).value.fingerprint.hex)
    }

    // ---- persistence / robustness -----------------------------------------------------------------------------------
    @Test
    fun `full state survives encode and decode and keeps working`() {
        val q = w.connect(w.user("Alice"), w.user("Bob"))
        var a = m.setVerified(q.a, q.bInA, true)
        val sent = w.send(a, q.bInA, "persist me"); a = sent.first
        a = m.setAutoDelete(a, 7); a = m.setVaulted(a, q.bInA, true)
        val b2 = m.receive(q.b, sent.second.wire!!).first
        val restartedB = VaultCodec.decode(VaultCodec.encode(b2))
        assertIs<ReceiveResult.Duplicate>(m.receive(restartedB, sent.second.wire!!).second)   // replay protection persisted
        val ra = VaultCodec.decode(VaultCodec.encode(a))
        assertEquals(a.messages.map { it.body }, ra.messages.map { it.body })
        assertTrue(ra.contact(q.bInA)!!.vaulted); assertEquals(7, ra.autoDeleteDays)
        val reply = w.send(b2, q.aInB, "after restart").second
        assertEquals("after restart", assertIs<ReceiveResult.Received>(m.receive(ra, reply.wire!!).second).message.body)
    }

    @Test
    fun `corrupted or truncated vault bytes never crash the decoder`() {
        val q = w.connect(w.user("Alice"), w.user("Bob"))
        val good = VaultCodec.encode(w.send(q.a, q.bInA, "x").first)
        val rnd = java.util.Random(42)
        var rejected = 0
        repeat(400) {
            val bad = good.copyOf().also { b -> repeat(1 + rnd.nextInt(4)) { b[rnd.nextInt(b.size)] = rnd.nextInt().toByte() } }
            try { VaultCodec.decode(bad) } catch (e: MalformedException) { rejected++ }
        }
        for (cut in listOf(0, 1, 5, good.size / 2, good.size - 1)) {
            try { VaultCodec.decode(good.copyOf(cut)); error("accepted truncated") } catch (e: MalformedException) { }
        }
        assertTrue(rejected > 0)
    }

    // ---- known answers and cross-implementation ---------------------------------------------------------------------
    private fun receiver(): Identity = Identity(
        InteropVectors.RECEIVER_NAME,
        P256.decodePrivate(Base64.getDecoder().decode(InteropVectors.RECEIVER_EK_PKCS8)), hex(InteropVectors.RECEIVER_EK),
        P256.decodePrivate(Base64.getDecoder().decode(InteropVectors.RECEIVER_SK_PKCS8)), hex(InteropVectors.RECEIVER_SK),
    )

    @Test
    fun `a message sealed by an independent Python OpenSSL implementation opens here`() {
        val card = (ContactCards.decode(InteropVectors.CARD) as Decoded.Ok).value
        assertEquals(InteropVectors.SENDER_FP, card.fingerprint.hex)
        val me = receiver()
        val r = MessageCrypto.open(InteropVectors.WIRE, me) { listOf(card) }
        val ok = assertIs<OpenResult.Ok>(r).message
        assertEquals(InteropVectors.BODY, ok.body); assertEquals(InteropVectors.MSG_ID, ok.msgId)
        assertEquals(InteropVectors.TIMESTAMP_TEXT.toLong(), ok.timestampMillis)
        val bad = flipChar(InteropVectors.WIRE, InteropVectors.WIRE.length / 2)
        assertTrue(MessageCrypto.open(bad, me) { listOf(card) } is OpenResult.Err)
    }

    @Test
    fun `primitives match independently generated known answers`() {
        assertContentEquals(hex(InteropVectors.HKDF_OKM), Hkdf.derive(ByteArray(22) { 0x0b }, ByteArray(13) { it.toByte() }, ByteArray(10) { (0xf0 + it).toByte() }, 42))
        val dk = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec("passwd".toCharArray(), "salt".toByteArray(), 1, 512)).encoded
        assertContentEquals(hex(InteropVectors.PBKDF2_DK), dk)
        val ct = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(hex(InteropVectors.GCM_KEY), "AES"), GCMParameterSpec(128, hex(InteropVectors.GCM_NONCE)))
            updateAAD(hex(InteropVectors.GCM_AAD))
        }.doFinal(hex(InteropVectors.GCM_PT))
        assertContentEquals(hex(InteropVectors.GCM_CT_TAG), ct)
        val shared = P256.ecdh(P256.decodePrivate(Base64.getDecoder().decode(InteropVectors.ECDH_X_PRIV_PKCS8)), P256.decodePublic(hex(InteropVectors.ECDH_Y_PUB)))
        assertContentEquals(hex(InteropVectors.ECDH_SHARED), shared)
        assertTrue(P256.verify(hex(InteropVectors.SENDER_SK), InteropVectors.DSA_DATA.toByteArray(), hex(InteropVectors.DSA_SIG_DER)))
        assertFalse(P256.verify(hex(InteropVectors.SENDER_SK), "other".toByteArray(), hex(InteropVectors.DSA_SIG_DER)))
    }

    // ---- end-to-end simulation (ONE JVM, two in-memory vaults; NOT two physical devices) ----------------------------
    @Test
    fun `two identities exchange verified messages through a lossy copy-paste channel`() {
        var a = w.user("Alice"); var b = w.user("Bob")
        val q = w.connect(a, b); a = q.a; b = q.b
        a = m.setVerified(a, q.bInA, true); b = m.setVerified(b, q.aInB, true)
        val delivered = ArrayList<String>()
        repeat(5) { i ->
            val (a2, msg) = w.send(a, q.bInA, "msg $i"); a = a2
            w.now += 1000
            val noisy = "forwarded ▸ ${msg.wire} ◂ thanks"                 // chat apps wrap tokens in text
            val (b2, r) = m.receive(b, noisy); b = b2
            delivered += assertIs<ReceiveResult.Received>(r).message.body
            assertIs<ReceiveResult.Duplicate>(m.receive(b, noisy).second)
        }
        assertEquals(listOf("msg 0", "msg 1", "msg 2", "msg 3", "msg 4"), delivered)
        assertEquals(Assurance.VERIFIED, b.contact(q.aInB)!!.assurance)
        assertNull(m.runCleanup(b, obs(w.now)).first.clockHold)
    }
}
