package com.patronhubdevs.securemessages.core.retention

import com.patronhubdevs.securemessages.core.lifecycle.MessageBox
import com.patronhubdevs.securemessages.core.lifecycle.MessageRecord
import com.patronhubdevs.securemessages.core.lifecycle.MessageStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GuardedPlanTest {
    private val t0 = 1_800_000_000_000L
    private val day = RetentionPeriod.MILLIS_PER_DAY
    private val policy = RetentionPolicy(global = RetentionPeriod.days(1))
    private val now = ClockObservation(t0 + 2 * day, 1_000L + day, "b1")
    private val anchor = ClockObservation(t0 + day, 1_000L, "b1")

    private fun msg(id: Long, ts: Long) =
        MessageRecord(id, 1L, "tel:+639171234567", ts, MessageBox.INBOX, MessageStatus.RECEIVED, isRead = true)

    private fun expired(count: Int) = (1L..count.toLong()).map { msg(it, t0) }
    private fun fresh(count: Int, startId: Long = 10_000L) = (0 until count).map { msg(startId + it, now.wallMillis) }

    @Test
    fun `a consistent clock deletes expired messages`() {
        val plan = RetentionEvaluator.planGuarded(expired(3) + fresh(2), policy, now, anchor)
        assertFalse(plan.isSkipped)
        assertFalse(plan.isHeld)
        assertEquals(listOf(1L, 2L, 3L), plan.deleteMessageIds)
        assertEquals(ClockCheck.OK, plan.acknowledgedClockIssue)
    }

    @Test
    fun `the first run without an anchor proceeds`() {
        assertEquals(listOf(1L), RetentionEvaluator.planGuarded(expired(1), policy, now, null).deleteMessageIds)
    }

    @Test
    fun `a forward clock jump pauses deletion until the user confirms`() {
        val jumped = ClockObservation(t0 + 2 * day, 1_000L + 60_000L, "b1")
        val paused = RetentionEvaluator.planGuarded(expired(3), policy, jumped, anchor)
        assertTrue(paused.isSkipped)
        assertEquals(ClockCheck.JUMPED_FORWARD, paused.clockCheck)
        assertTrue(paused.deleteMessageIds.isEmpty() && paused.deleteAttachmentIds.isEmpty())

        val confirmed = RetentionEvaluator.planGuarded(expired(3), policy, jumped, anchor, confirmed = true)
        assertFalse(confirmed.isSkipped)
        assertEquals(listOf(1L, 2L, 3L), confirmed.deleteMessageIds)
        assertEquals(ClockCheck.JUMPED_FORWARD, confirmed.acknowledgedClockIssue)
    }

    @Test
    fun `other clock problems also pause deletion`() {
        val backwards = ClockObservation(t0 + 2 * day - 400_000L, 1_000L + day, "b1")
        assertEquals(ClockCheck.WENT_BACKWARDS, RetentionEvaluator.planGuarded(expired(1), policy, backwards, anchor).clockCheck)
        val longGap = ClockObservation(t0 + 100 * day, 5L, "b2")
        assertEquals(ClockCheck.UNVERIFIABLE_GAP, RetentionEvaluator.planGuarded(expired(1), policy, longGap, anchor).clockCheck)
    }

    @Test
    fun `an implausible clock never deletes even when confirmed`() {
        val unset = ClockObservation(5_000_000L, 5L, "b1")
        val plan = RetentionEvaluator.planGuarded(expired(3), policy, unset, anchor, confirmed = true)
        assertTrue(plan.isSkipped)
        assertEquals(ClockCheck.IMPLAUSIBLE, plan.clockCheck)
        assertTrue(plan.deleteMessageIds.isEmpty())
    }

    @Test
    fun `mass deletion is held for confirmation`() {
        val all = expired(150)
        val held = RetentionEvaluator.planGuarded(all, policy, now, anchor)
        assertTrue(held.isHeld)
        assertFalse(held.isSkipped)
        assertEquals(150, held.heldForConfirmation)
        assertTrue(held.deleteMessageIds.isEmpty() && held.deleteAttachmentIds.isEmpty())

        val confirmed = RetentionEvaluator.planGuarded(all, policy, now, anchor, confirmed = true)
        assertFalse(confirmed.isHeld)
        assertEquals(150, confirmed.deleteMessageIds.size)
    }

    @Test
    fun `mass deletion thresholds`() {
        // below the absolute minimum
        assertEquals(99, RetentionEvaluator.planGuarded(expired(99), policy, now, anchor).deleteMessageIds.size)
        // exactly the minimum and all messages: held
        assertTrue(RetentionEvaluator.planGuarded(expired(100), policy, now, anchor).isHeld)
        // exactly half: held
        assertTrue(RetentionEvaluator.planGuarded(expired(100) + fresh(100), policy, now, anchor).isHeld)
        // just under half: proceeds
        assertEquals(100, RetentionEvaluator.planGuarded(expired(100) + fresh(101), policy, now, anchor).deleteMessageIds.size)
    }

    @Test
    fun `held attachments are not released either`() {
        val withAttachments = (1L..120L).map {
            MessageRecord(it, 1L, null, t0, MessageBox.INBOX, MessageStatus.RECEIVED, isRead = true, attachmentIds = listOf(it + 1000))
        }
        val held = RetentionEvaluator.planGuarded(withAttachments, policy, now, anchor)
        assertTrue(held.isHeld && held.deleteAttachmentIds.isEmpty())
    }

    @Test
    fun `the existing unguarded plan keeps its behaviour`() {
        val plan = RetentionEvaluator.plan(expired(150), policy, now.wallMillis, lastSuccessfulRunMillis = null)
        assertEquals(150, plan.deleteMessageIds.size)
        assertFalse(plan.isHeld)
    }
}
