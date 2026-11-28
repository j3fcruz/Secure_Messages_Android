package com.patronhubdevs.securemessages.core.retention

import com.patronhubdevs.securemessages.core.lifecycle.MessageBox
import com.patronhubdevs.securemessages.core.lifecycle.MessageRecord
import com.patronhubdevs.securemessages.core.lifecycle.MessageStatus
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RetentionEvaluatorTest {

    private val day = RetentionPeriod.MILLIS_PER_DAY
    private val hour = RetentionPeriod.MILLIS_PER_HOUR
    private val t0 = 1_800_000_000_000L // well after the plausibility floor

    private fun msg(
        id: Long = 1L,
        conversation: Long = 1L,
        sender: String? = "tel:+639171234567",
        timestamp: Long = t0,
        box: MessageBox = MessageBox.INBOX,
        status: MessageStatus = MessageStatus.RECEIVED,
        read: Boolean = true,
        attachments: List<Long> = emptyList(),
    ) = MessageRecord(id, conversation, sender, timestamp, box, status, read, attachments)

    private fun policy(global: RetentionPeriod) = RetentionPolicy(global = global)

    // ---- expiry boundary ----

    @Test
    fun `message expires exactly at timestamp plus period`() {
        val p = policy(RetentionPeriod.days(7))
        val expiresAt = t0 + 7 * day
        assertEquals(
            RetentionVerdict.Retained(RetainReason.NOT_YET_EXPIRED, expiresAt),
            RetentionEvaluator.evaluate(msg(), p, expiresAt - 1),
        )
        assertEquals(
            RetentionVerdict.Expired(expiresAt, RetentionSource.GLOBAL),
            RetentionEvaluator.evaluate(msg(), p, expiresAt),
        )
        assertEquals(
            RetentionVerdict.Expired(expiresAt, RetentionSource.GLOBAL),
            RetentionEvaluator.evaluate(msg(), p, expiresAt + 10 * day),
        )
    }

    @Test
    fun `never policy keeps everything`() {
        assertEquals(
            RetentionVerdict.Retained(RetainReason.POLICY_NEVER),
            RetentionEvaluator.evaluate(msg(timestamp = 0L), policy(RetentionPeriod.Never), t0 + 1000 * day),
        )
    }

    @Test
    fun `message dated in the future expires later not earlier`() {
        val future = t0 + 10 * day
        val verdict = RetentionEvaluator.evaluate(msg(timestamp = future), policy(RetentionPeriod.days(7)), t0)
        assertEquals(RetentionVerdict.Retained(RetainReason.NOT_YET_EXPIRED, future + 7 * day), verdict)
    }

    @Test
    fun `invalid timestamps are retained not deleted`() {
        val p = policy(RetentionPeriod.hours(24))
        assertEquals(RetentionVerdict.Retained(RetainReason.INVALID_TIMESTAMP), RetentionEvaluator.evaluate(msg(timestamp = -1L), p, t0))
        assertEquals(
            RetentionVerdict.Retained(RetainReason.INVALID_TIMESTAMP),
            RetentionEvaluator.evaluate(msg(timestamp = Long.MAX_VALUE - 10), p, t0),
        )
    }

    @Test
    fun `timestamp zero is a valid very old message`() {
        assertTrue(RetentionEvaluator.evaluate(msg(timestamp = 0L), policy(RetentionPeriod.days(1)), t0) is RetentionVerdict.Expired)
    }

    // ---- precedence ----

    @Test
    fun `resolution order is conversation then sender then filtered default then global`() {
        val p = RetentionPolicy(
            global = RetentionPeriod.days(30),
            filteredMessages = RetentionPeriod.days(7),
            perConversation = mapOf(5L to RetentionPeriod.Never),
            perSender = mapOf("tel:+639170000001" to RetentionPeriod.days(60)),
        )
        fun source(m: MessageRecord) = p.resolve(m)

        assertEquals(ResolvedRetention(RetentionPeriod.days(30), RetentionSource.GLOBAL), source(msg()))
        assertEquals(ResolvedRetention(RetentionPeriod.days(7), RetentionSource.FILTERED_DEFAULT), source(msg(box = MessageBox.FILTERED)))
        assertEquals(ResolvedRetention(RetentionPeriod.days(7), RetentionSource.FILTERED_DEFAULT), source(msg(box = MessageBox.BLOCKED)))
        assertEquals(ResolvedRetention(RetentionPeriod.days(30), RetentionSource.GLOBAL), source(msg(box = MessageBox.VAULT)))
        assertEquals(
            ResolvedRetention(RetentionPeriod.days(60), RetentionSource.SENDER),
            source(msg(sender = "tel:+639170000001", box = MessageBox.FILTERED)),
        )
        assertEquals(
            ResolvedRetention(RetentionPeriod.Never, RetentionSource.CONVERSATION),
            source(msg(conversation = 5L, sender = "tel:+639170000001")),
        )
    }

    @Test
    fun `conversation override of never protects messages the global policy would delete`() {
        val p = RetentionPolicy(global = RetentionPeriod.days(1), perConversation = mapOf(9L to RetentionPeriod.Never))
        assertEquals(
            RetentionVerdict.Retained(RetainReason.POLICY_NEVER),
            RetentionEvaluator.evaluate(msg(conversation = 9L), p, t0 + 100 * day),
        )
        assertTrue(RetentionEvaluator.evaluate(msg(conversation = 8L), p, t0 + 100 * day) is RetentionVerdict.Expired)
    }

    @Test
    fun `messages without a sender key fall back to the next level`() {
        val p = RetentionPolicy(global = RetentionPeriod.days(3), perSender = mapOf("tel:+639170000001" to RetentionPeriod.Never))
        assertEquals(RetentionSource.GLOBAL, p.resolve(msg(sender = null)).source)
    }

    // ---- protection rules ----

    @Test
    fun `drafts and in flight messages are never auto deleted`() {
        val p = policy(RetentionPeriod.hours(1))
        listOf(MessageStatus.DRAFT, MessageStatus.QUEUED, MessageStatus.SENDING).forEach {
            assertEquals(
                RetentionVerdict.Retained(RetainReason.PROTECTED_STATE),
                RetentionEvaluator.evaluate(msg(status = it, timestamp = 1L), p, t0),
                "status $it",
            )
        }
        listOf(MessageStatus.SENT, MessageStatus.FAILED, MessageStatus.RECEIVED).forEach {
            assertTrue(RetentionEvaluator.evaluate(msg(status = it, timestamp = 1L), p, t0) is RetentionVerdict.Expired, "status $it")
        }
    }

    @Test
    fun `unread incoming messages are kept unless the policy opts in`() {
        val unread = msg(read = false)
        val expiredAt = t0 + 7 * day
        assertEquals(
            RetentionVerdict.Retained(RetainReason.UNREAD_PROTECTED, expiredAt),
            RetentionEvaluator.evaluate(unread, policy(RetentionPeriod.days(7)), expiredAt),
        )
        assertTrue(
            RetentionEvaluator.evaluate(unread, RetentionPolicy(global = RetentionPeriod.days(7), deleteUnread = true), expiredAt)
                is RetentionVerdict.Expired,
        )
    }

    @Test
    fun `read flag is irrelevant for outgoing messages`() {
        val sentUnread = msg(status = MessageStatus.SENT, read = false)
        assertTrue(RetentionEvaluator.evaluate(sentUnread, policy(RetentionPeriod.days(7)), t0 + 7 * day) is RetentionVerdict.Expired)
    }

    // ---- timezone and DST ----

    @Test
    fun `expiry uses absolute time across a DST spring forward`() {
        val zone = ZoneId.of("America/Los_Angeles")
        val sent = ZonedDateTime.of(2026, 3, 8, 1, 30, 0, 0, zone) // 30 minutes before the clocks jump
        val ts = sent.toInstant().toEpochMilli()
        val p = policy(RetentionPeriod.hours(24))
        val message = msg(timestamp = ts)

        assertEquals(RetentionVerdict.Expired(ts + day, RetentionSource.GLOBAL), RetentionEvaluator.evaluate(message, p, ts + day))

        // Calendar arithmetic ("same wall-clock time tomorrow") is only 23 real hours later; it must NOT trigger deletion.
        val calendarNextDay = sent.plusDays(1).toInstant().toEpochMilli()
        assertEquals(ts + day - hour, calendarNextDay)
        assertNotEquals(ts + day, calendarNextDay)
        assertTrue(RetentionEvaluator.evaluate(message, p, calendarNextDay) is RetentionVerdict.Retained)
    }

    @Test
    fun `verdicts do not depend on the default timezone`() {
        val original = TimeZone.getDefault()
        try {
            val p = RetentionPolicy(global = RetentionPeriod.days(7), perConversation = mapOf(2L to RetentionPeriod.days(1)))
            val messages = listOf(msg(id = 1), msg(id = 2, conversation = 2L), msg(id = 3, box = MessageBox.FILTERED))
            val now = t0 + 3 * day
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val baseline = messages.map { RetentionEvaluator.evaluate(it, p, now) }
            listOf("Asia/Manila", "Pacific/Kiritimati", "America/Los_Angeles", "Pacific/Pago_Pago").forEach { id ->
                TimeZone.setDefault(TimeZone.getTimeZone(id))
                assertEquals(baseline, messages.map { RetentionEvaluator.evaluate(it, p, now) }, "zone $id")
            }
        } finally {
            TimeZone.setDefault(original)
        }
    }

    // ---- cleanup plan ----

    @Test
    fun `plan collects expired messages and their distinct attachments`() {
        val p = policy(RetentionPeriod.days(7))
        val now = t0 + 8 * day
        val messages = listOf(
            msg(id = 1, attachments = listOf(10, 11)),
            msg(id = 2, timestamp = t0 + 7 * day),
            msg(id = 3, status = MessageStatus.DRAFT),
            msg(id = 4, read = false),
            msg(id = 5, attachments = listOf(11, 12)),
        )
        val plan = RetentionEvaluator.plan(messages, p, now, lastSuccessfulRunMillis = now - day)
        assertFalse(plan.isSkipped)
        assertEquals(listOf(1L, 5L), plan.deleteMessageIds)
        assertEquals(listOf(10L, 11L, 12L), plan.deleteAttachmentIds)
        assertEquals(
            mapOf(RetainReason.NOT_YET_EXPIRED to 1, RetainReason.PROTECTED_STATE to 1, RetainReason.UNREAD_PROTECTED to 1),
            plan.retainedCounts,
        )
    }

    @Test
    fun `plan with nothing to do is empty not skipped`() {
        val plan = RetentionEvaluator.plan(emptyList(), policy(RetentionPeriod.days(1)), t0, null)
        assertFalse(plan.isSkipped)
        assertTrue(plan.deleteMessageIds.isEmpty() && plan.deleteAttachmentIds.isEmpty())
    }

    @Test
    fun `plan is skipped when the clock is implausible`() {
        // Would be expired under any real clock: timestamp 0, 1 hour retention, "now" = 83 minutes after the epoch.
        val plan = RetentionEvaluator.plan(listOf(msg(timestamp = 0L)), policy(RetentionPeriod.hours(1)), 5_000_000L, null)
        assertTrue(plan.isSkipped)
        assertEquals(ClockCheck.IMPLAUSIBLE, plan.clockCheck)
        assertTrue(plan.deleteMessageIds.isEmpty())
    }

    @Test
    fun `plan is skipped when the clock went backwards beyond tolerance`() {
        val messages = listOf(msg(timestamp = 0L))
        val p = policy(RetentionPeriod.days(1))
        val skipped = RetentionEvaluator.plan(messages, p, t0, lastSuccessfulRunMillis = t0 + 10 * 60_000L)
        assertEquals(ClockCheck.WENT_BACKWARDS, skipped.clockCheck)
        assertTrue(skipped.deleteMessageIds.isEmpty())

        val withinTolerance = RetentionEvaluator.plan(messages, p, t0, lastSuccessfulRunMillis = t0 + 4 * 60_000L)
        assertEquals(ClockCheck.OK, withinTolerance.clockCheck)
        assertEquals(listOf(1L), withinTolerance.deleteMessageIds)
    }

    @Test
    fun `clock sanity boundaries`() {
        assertEquals(ClockCheck.IMPLAUSIBLE, ClockSanity.check(ClockSanity.MIN_PLAUSIBLE_EPOCH_MILLIS - 1, null))
        assertEquals(ClockCheck.OK, ClockSanity.check(ClockSanity.MIN_PLAUSIBLE_EPOCH_MILLIS, null))
        assertEquals(ClockCheck.OK, ClockSanity.check(t0, t0))
        assertEquals(ClockCheck.OK, ClockSanity.check(t0, t0 + ClockSanity.DEFAULT_BACKWARD_TOLERANCE_MILLIS))
        assertEquals(ClockCheck.WENT_BACKWARDS, ClockSanity.check(t0, t0 + ClockSanity.DEFAULT_BACKWARD_TOLERANCE_MILLIS + 1))
    }

    // ---- history record ----

    @Test
    fun `cleanup run record invariants`() {
        val ok = CleanupRunRecord(10L, 20L, CleanupTrigger.SCHEDULED, CleanupStatus.SUCCESS, 3, 4)
        assertEquals(3, ok.deletedMessages)
        assertFailsWith<IllegalArgumentException> { CleanupRunRecord(20L, 10L, CleanupTrigger.MANUAL, CleanupStatus.FAILED, 0, 0, "E") }
        assertFailsWith<IllegalArgumentException> { CleanupRunRecord(10L, 20L, CleanupTrigger.MANUAL, CleanupStatus.SUCCESS, -1, 0) }
    }
}
