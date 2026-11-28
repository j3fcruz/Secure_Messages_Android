package com.patronhubdevs.securemessages.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BackupTest {
    private val w = World()
    private val m = w.m
    private val pw = "correct horse battery".toCharArray()
    private val fast = 2_000

    private fun populated(): Triple<VaultState, VaultState, Quad> {
        val q = w.connect(w.user("Alice"), w.user("Bob"))
        var a = m.setVerified(q.a, q.bInA, true)
        a = w.send(a, q.bInA, "UNIQUE-PLAINTEXT-MARKER").first
        a = m.receive(a, w.send(q.b, q.aInB, "from bob").second.wire!!).first
        a = m.blockKeyId(a, "0102030405060708", "Spammer")
        a = m.setAutoDelete(a, 14)
        return Triple(a, q.b, q)
    }

    private fun create(s: VaultState, withMessages: Boolean = true, password: CharArray = pw) =
        (Backup.create(s, password, withMessages, w.now, fast) as BackupResult.Ok).value

    @Test
    fun `restore reproduces identity, contacts, trust, filters, settings and messages`() {
        val (a, b, q) = populated()
        val file = create(a)
        val r = assertIs<BackupResult.Ok<VaultState>>(Backup.restore(file, pw)).value
        assertEquals(a.identity!!.fingerprint, r.identity!!.fingerprint)
        assertEquals(a.contacts.map { it.id to it.verified }, r.contacts.map { it.id to it.verified })
        assertEquals(a.blocked, r.blocked); assertEquals(14, r.autoDeleteDays)
        assertEquals(a.messages.map { it.body }, r.messages.map { it.body })
        // the restored identity still works: it can read a message sent to it
        val msg = w.send(b, q.aInB, "after restore").second
        assertEquals("after restore", assertIs<ReceiveResult.Received>(m.receive(r, msg.wire!!).second).message.body)
    }

    @Test
    fun `replay protection survives restore so old messages cannot be replayed`() {
        val (a0, b, q) = populated()
        val oldWire = w.send(b, q.aInB, "old").second.wire!!
        val a = m.receive(a0, oldWire).first
        val r = assertIs<BackupResult.Ok<VaultState>>(Backup.restore(create(a, withMessages = false), pw)).value
        assertEquals(a.seen.map { it.id }.toSet(), r.seen.map { it.id }.toSet())
        assertTrue(r.messages.isEmpty())
        assertIs<ReceiveResult.Duplicate>(m.receive(r, oldWire).second)
    }

    @Test
    fun `backup file contains no plaintext, names or key material`() {
        val (a, _, _) = populated()
        val text = String(create(a), Charsets.ISO_8859_1)
        assertFalse(text.contains("UNIQUE-PLAINTEXT-MARKER")); assertFalse(text.contains("Alice")); assertFalse(text.contains("Bob"))
        val priv = a.identity!!.ekPriv.encoded
        assertFalse(String(create(a), Charsets.ISO_8859_1).contains(String(priv.copyOfRange(priv.size - 24, priv.size), Charsets.ISO_8859_1)))
    }

    @Test
    fun `wrong password, weak password and missing identity are refused`() {
        val (a, _, _) = populated()
        val file = create(a)
        assertEquals(BackupError.WRONG_PASSWORD_OR_DAMAGED, (Backup.restore(file, "wrong password here".toCharArray()) as BackupResult.Err).error)
        assertEquals(BackupError.WEAK_PASSWORD, (Backup.create(a, "short".toCharArray(), true, w.now, fast) as BackupResult.Err).error)
        assertEquals(BackupError.NO_IDENTITY, (Backup.create(VaultState(), pw, true, w.now, fast) as BackupResult.Err).error)
    }

    @Test
    fun `any modification anywhere in the file is detected`() {
        val (a, _, _) = populated()
        val file = create(a)
        for (i in listOf(0, 8, 9, 10, 12, 14, 20, 30, 40, 60, file.size / 2, file.size - 17, file.size - 1)) {
            val bad = file.copyOf().also { it[i] = (it[i].toInt() xor 0x01).toByte() }
            assertTrue(Backup.restore(bad, pw) is BackupResult.Err, "flip at $i")
            assertTrue(Backup.verify(bad, pw) is BackupResult.Err, "verify flip at $i")
        }
        for (cut in listOf(0, 10, 40, file.size - 1)) assertTrue(Backup.restore(file.copyOf(cut), pw) is BackupResult.Err)
        assertTrue(Backup.restore(file + byteArrayOf(0), pw) is BackupResult.Err)
    }

    @Test
    fun `verify reports counts without restoring`() {
        val (a, _, _) = populated()
        val info = assertIs<BackupResult.Ok<BackupInfo>>(Backup.verify(create(a), pw)).value
        assertEquals(1, info.contacts); assertEquals(a.messages.size, info.messages); assertEquals(1, info.blocked)
        assertTrue(info.includesMessages); assertEquals("Alice", info.identityName); assertEquals(w.now, info.createdAtMillis)
        assertFalse(assertIs<BackupResult.Ok<BackupInfo>>(Backup.verify(create(a, false), pw)).value.includesMessages)
    }

    @Test
    fun `every backup uses a fresh salt and nonce, and the default work factor is strong`() {
        val (a, _, _) = populated()
        val f1 = create(a); val f2 = create(a)
        assertFalse(f1.copyOfRange(14, 42).contentEquals(f2.copyOfRange(14, 42)))
        assertTrue(Backup.DEFAULT_ITERATIONS >= 600_000)
        val strong = (Backup.create(a, pw, false, w.now) as BackupResult.Ok).value
        assertEquals(Backup.DEFAULT_ITERATIONS, java.nio.ByteBuffer.wrap(strong, 10, 4).int)
        assertTrue(Backup.restore(strong, pw) is BackupResult.Ok)
    }

    @Test
    fun `downgrading the stored iteration count is detected`() {
        val (a, _, _) = populated()
        val file = create(a)
        java.nio.ByteBuffer.wrap(file, 10, 4).putInt(1_000)
        assertTrue(Backup.restore(file, pw) is BackupResult.Err)
    }
}
