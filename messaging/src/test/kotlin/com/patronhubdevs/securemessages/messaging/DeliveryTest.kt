package com.patronhubdevs.securemessages.messaging

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DeliveryTest {
    private val w = World()
    private val m = w.m

    private class FakeTransport(override val kind: TransportKind, val behaviour: (Payload, (TransportOutcome) -> Unit) -> Unit) : Transport {
        override val label = kind.name
        override val exposure = "test"
        val sent = ArrayList<Payload>()
        override fun send(payload: Payload, onResult: (TransportOutcome) -> Unit) { sent += payload; behaviour(payload, onResult) }
    }

    /** Holds one vault the way the app's repository does: every change is an atomic update of the latest state. */
    private class Box(var state: VaultState) { fun update(f: (VaultState) -> VaultState) { state = f(state) } }

    @Test
    fun `outgoing message is queued, handed off, and handing off does not claim delivery`() {
        val (a, _, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val (a1, msg) = w.send(a, bInA, "hi")
        assertEquals(Delivery.QUEUED, msg.delivery)
        assertEquals(listOf(msg.id), m.outbox(a1).map { it.id })
        val a2 = m.markHandedOff(m.beginAttempt(a1, msg.id, "SHARE_SHEET"), msg.id, "SHARE_SHEET")
        val sent = a2.messages.single()
        assertEquals(Delivery.HANDED_OFF, sent.delivery); assertEquals(1, sent.attempts); assertEquals("SHARE_SHEET", sent.lastTransport)
        assertTrue(m.outbox(a2).isEmpty())
    }

    @Test
    fun `failure is recorded, retry re-queues the SAME ciphertext`() {
        val (a, _, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val (a1, msg) = w.send(a, bInA, "hi")
        val failed = m.markFailed(m.beginAttempt(a1, msg.id, "FILE_EXPORT"), msg.id, "FILE_EXPORT", "disk full")
        assertEquals(Delivery.FAILED, failed.messages.single().delivery)
        assertEquals("disk full", failed.messages.single().lastError)
        assertEquals(1, m.outbox(failed).size)
        val retried = m.retry(failed, msg.id)
        assertEquals(Delivery.QUEUED, retried.messages.single().delivery)
        assertEquals(msg.wire, retried.messages.single().wire)
        assertEquals(msg.wire, m.retry(a1, msg.id).messages.single().wire) // retry of a non-failed message is a no-op
    }

    @Test
    fun `dispatcher records success, cancellation, failure, exceptions and ignores duplicate callbacks`() {
        val (a, _, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val box = Box(a)
        val d = TransportDispatcher(m, box::update)
        fun fresh(): StoredMessage { val (s, msg) = w.send(box.state, bInA, "t${box.state.messages.size}"); box.state = s; return msg }
        fun cur(id: String) = box.state.messages.first { it.id == id }

        val ok = fresh()
        d.dispatch(ok, FakeTransport(TransportKind.CLIPBOARD) { _, cb -> cb(TransportOutcome.HandedOff); cb(TransportOutcome.Failed("late duplicate")) })
        assertEquals(Delivery.HANDED_OFF, cur(ok.id).delivery); assertEquals(1, cur(ok.id).attempts)

        val cancelled = fresh()
        d.dispatch(cancelled, FakeTransport(TransportKind.FILE_EXPORT) { _, cb -> cb(TransportOutcome.Cancelled) })
        assertEquals(Delivery.QUEUED, cur(cancelled.id).delivery); assertEquals(1, cur(cancelled.id).attempts)

        val failing = fresh()
        d.dispatch(failing, FakeTransport(TransportKind.SHARE_SHEET) { _, cb -> cb(TransportOutcome.Failed("no app")) })
        assertEquals(Delivery.FAILED, cur(failing.id).delivery)

        val throwing = fresh()
        d.dispatch(throwing, FakeTransport(TransportKind.QR) { _, _ -> throw IllegalStateException("boom") })
        assertEquals(Delivery.FAILED, cur(throwing.id).delivery)

        // asynchronous completion (e.g. a file dialog returning later), then retry through a working transport
        var later: ((TransportOutcome) -> Unit)? = null
        val asyncMsg = fresh()
        d.dispatch(asyncMsg, FakeTransport(TransportKind.FILE_EXPORT) { _, cb -> later = cb })
        assertEquals(Delivery.QUEUED, cur(asyncMsg.id).delivery)
        later!!(TransportOutcome.HandedOff)
        assertEquals(Delivery.HANDED_OFF, cur(asyncMsg.id).delivery)

        box.update { m.retry(it, failing.id) }
        val t = FakeTransport(TransportKind.SHARE_SHEET) { _, cb -> cb(TransportOutcome.HandedOff) }
        d.dispatch(cur(failing.id), t)
        assertEquals(Delivery.HANDED_OFF, cur(failing.id).delivery); assertEquals(2, cur(failing.id).attempts)
        assertEquals(failing.wire, (t.sent.single() as Payload.MessageToken).text) // ciphertext only reaches the transport
    }

    @Test
    fun `receipts piggyback on the next message and mark delivery`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val (a1, hello) = w.send(a, bInA, "hello bob")
        val (b1, r1) = m.receive(b, hello.wire!!)
        assertTrue(assertIs<ReceiveResult.Received>(r1).message.receiptPending)
        val (b2, reply) = w.send(b1, aInB, "hi alice")
        assertFalse(b2.messages.first { it.id == hello.id }.receiptPending)
        val (a2, r2) = m.receive(m.markHandedOff(a1, hello.id, "X"), reply.wire!!)
        assertEquals("hi alice", assertIs<ReceiveResult.Received>(r2).message.body) // envelope is invisible to the user
        assertEquals(Delivery.DELIVERED, a2.messages.first { it.id == hello.id }.delivery)
        // a later hand-off report cannot downgrade DELIVERED
        assertEquals(Delivery.DELIVERED, m.markFailed(a2, hello.id, "X", "late").messages.first { it.id == hello.id }.delivery)
    }

    @Test
    fun `receipt-only message is hidden, delivers, and respects the receipts setting`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val (a1, hello) = w.send(a, bInA, "hello")
        val (b1, _) = m.receive(b, hello.wire!!)
        val (b2, rr) = m.composeReceipts(b1, aInB)
        val receipt = assertIs<ComposeResult.Ok>(rr).message
        assertTrue(receipt.hidden); assertTrue(b2.thread(aInB).none { it.hidden })
        val (a2, r) = m.receive(a1, receipt.wire!!)
        assertEquals(1, assertIs<ReceiveResult.ReceiptsOnly>(r).delivered)
        assertEquals(Delivery.DELIVERED, a2.messages.first { it.id == hello.id }.delivery)
        assertTrue(a2.thread(bInA).none { it.id == receipt.id })
        // receipts disabled: nothing pending, nothing piggybacked
        val off = m.setSendReceipts(b, false)
        val (off1, _) = m.receive(off, hello.wire!!)
        assertTrue(m.receiptsPending(off1, aInB).isEmpty())
        assertEquals(ComposeResult.EmptyBody, m.composeReceipts(off1, aInB).second)
    }

    @Test
    fun `duplicates and replays are rejected, also after a restart and after deleting the message`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val (_, msg) = w.send(b, aInB, "once")
        val (a1, r1) = m.receive(a, msg.wire!!)
        assertIs<ReceiveResult.Received>(r1)
        assertIs<ReceiveResult.Duplicate>(m.receive(a1, msg.wire!!).second)
        val deleted = m.deleteMessage(a1, msg.id)
        assertIs<ReceiveResult.Duplicate>(m.receive(deleted, msg.wire!!).second) // deleting must not re-open the door
        val restarted = VaultCodec.decode(VaultCodec.encode(deleted)) // application restart
        val (r, res) = m.receive(restarted, msg.wire!!).let { it.first to it.second }
        assertIs<ReceiveResult.Duplicate>(res)
        assertEquals(1, r.counters.replays)
        assertTrue(bInA.isNotEmpty())
    }

    @Test
    fun `anything older than the replay floor is refused as stale`() {
        val (a, b, _, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val (_, msg) = w.send(b, aInB, "old")
        val floored = a.copy(replayFloorMillis = w.now + 10 * Limits.DAY_MILLIS)
        assertIs<ReceiveResult.Stale>(m.receive(floored, msg.wire!!).second)
        assertIs<ReceiveResult.Received>(m.receive(a.copy(replayFloorMillis = w.now - 5 * Limits.DAY_MILLIS), msg.wire!!).second)
    }

    @Test
    fun `messages are ordered by local time and the sender clock is only informational`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        var s = a
        w.now = 1_700_000_100_000
        val (bFuture, _) = w.send(b, aInB, "claims future")
        w.now = 1_700_000_200_000
        s = m.receive(s, bFuture.messages.last().wire!!).first
        w.now = 1_700_000_300_000
        s = w.send(s, bInA, "mine").first
        assertEquals(listOf("claims future", "mine"), s.thread(bInA).map { it.body })
        assertEquals(1_700_000_200_000, s.thread(bInA).first().timestampMillis)
        assertEquals(1_700_000_100_000, s.thread(bInA).first().sentAtMillis)
    }

    @Test
    fun `every message uses a fresh nonce and ephemeral key`() {
        val (a, _, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        var s = a
        val nonces = HashSet<String>(); val ephs = HashSet<String>()
        repeat(150) {
            val (s2, msg) = w.send(s, bInA, "same text"); s = s2
            val raw = Base64.getUrlDecoder().decode(msg.wire!!.removePrefix("PHDMSG1:"))
            ephs += raw.copyOfRange(20, 85).toHex(); nonces += raw.copyOfRange(85, 97).toHex()
        }
        assertEquals(150, nonces.size); assertEquals(150, ephs.size)
        assertNotEquals(s.messages[0].wire, s.messages[1].wire)
    }

    @Test
    fun `blocked contact cannot be composed to and unknown contact is reported`() {
        val (a, _, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        assertEquals(ComposeResult.UnknownContact, m.compose(m.block(a, bInA), bInA, "x").second)
        assertEquals(ComposeResult.EmptyBody, m.compose(a, bInA, "   ").second)
        assertEquals(ComposeResult.TooLong, m.compose(a, bInA, "x".repeat(MessageCrypto.MAX_BODY_BYTES + 1)).second)
    }

    @Test
    fun `incoming text is sanitised against spoofing characters`() {
        val (a, b, _, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val (_, msg) = w.send(b, aInB, "safe‮evil\u0007 text​x")
        val shown = assertIs<ReceiveResult.Received>(m.receive(a, msg.wire!!).second).message.body
        assertEquals("safeevil textx", shown)
    }
}
