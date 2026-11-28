package com.patronhubdevs.securemessages.core.lifecycle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ManualDeletionTest {

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun msg(
        id: Long,
        conversation: Long = 1L,
        timestamp: Long = now,
        box: MessageBox = MessageBox.INBOX,
        status: MessageStatus = MessageStatus.RECEIVED,
        attachments: List<Long> = emptyList(),
    ) = MessageRecord(id, conversation, "tel:+639171234567", timestamp, box, status, isRead = true, attachmentIds = attachments)

    // ---- rules ----

    @Test
    fun `auto delete protects drafts and in flight messages`() {
        assertFalse(DeletionRules.isAutoDeletableState(msg(1, status = MessageStatus.DRAFT)))
        assertFalse(DeletionRules.isAutoDeletableState(msg(1, status = MessageStatus.QUEUED)))
        assertFalse(DeletionRules.isAutoDeletableState(msg(1, status = MessageStatus.SENDING)))
        assertTrue(DeletionRules.isAutoDeletableState(msg(1, status = MessageStatus.FAILED)))
    }

    @Test
    fun `manual delete may remove drafts but never in flight messages`() {
        assertTrue(DeletionRules.isManuallyDeletable(msg(1, status = MessageStatus.DRAFT)))
        assertFalse(DeletionRules.isManuallyDeletable(msg(1, status = MessageStatus.QUEUED)))
        assertFalse(DeletionRules.isManuallyDeletable(msg(1, status = MessageStatus.SENDING)))
    }

    @Test
    fun `message flags`() {
        val unread = MessageRecord(1, 1, null, 0L, MessageBox.INBOX, MessageStatus.RECEIVED, isRead = false)
        assertTrue(unread.isIncoming && unread.isUnreadIncoming && !unread.isInFlight)
        val sending = MessageRecord(1, 1, null, 0L, MessageBox.INBOX, MessageStatus.SENDING, isRead = false)
        assertTrue(sending.isInFlight && !sending.isIncoming && !sending.isUnreadIncoming)
    }

    // ---- guard ----

    @Test
    fun `unconfirmed requests require confirmation and carry the storage notice`() {
        val standard = ManualDeletionGuard.authorize(DeletionRequest.Conversations(setOf(1L)), confirmed = false)
        assertEquals(DeletionAuthorization.ConfirmationRequired(ConfirmationSeverity.STANDARD, StorageNotices.FLASH_DELETION), standard)

        val all = ManualDeletionGuard.authorize(DeletionRequest.AllMessages, confirmed = false)
        assertEquals(DeletionAuthorization.ConfirmationRequired(ConfirmationSeverity.IRREVERSIBLE_ALL, StorageNotices.FLASH_DELETION), all)

        val filtered = ManualDeletionGuard.authorize(DeletionRequest.FilteredOlderThan(day), confirmed = false)
        assertTrue(filtered is DeletionAuthorization.ConfirmationRequired)
    }

    @Test
    fun `confirmed valid requests are allowed`() {
        assertEquals(DeletionAuthorization.Allowed, ManualDeletionGuard.authorize(DeletionRequest.AllMessages, confirmed = true))
        assertEquals(DeletionAuthorization.Allowed, ManualDeletionGuard.authorize(DeletionRequest.Conversations(setOf(1L, 2L)), confirmed = true))
        assertEquals(DeletionAuthorization.Allowed, ManualDeletionGuard.authorize(DeletionRequest.FilteredOlderThan(1L), confirmed = true))
    }

    @Test
    fun `invalid requests are rejected even when confirmed`() {
        assertEquals(
            DeletionAuthorization.Rejected(RejectReason.EMPTY_SELECTION),
            ManualDeletionGuard.authorize(DeletionRequest.Conversations(emptySet()), confirmed = true),
        )
        assertEquals(
            DeletionAuthorization.Rejected(RejectReason.TOO_MANY_CONVERSATIONS),
            ManualDeletionGuard.authorize(
                DeletionRequest.Conversations((1L..ManualDeletionGuard.MAX_CONVERSATIONS_PER_REQUEST + 1L).toSet()),
                confirmed = true,
            ),
        )
        assertEquals(DeletionAuthorization.Rejected(RejectReason.INVALID_AGE), ManualDeletionGuard.authorize(DeletionRequest.FilteredOlderThan(0L), true))
        assertEquals(DeletionAuthorization.Rejected(RejectReason.INVALID_AGE), ManualDeletionGuard.authorize(DeletionRequest.FilteredOlderThan(-1L), true))
    }

    @Test
    fun `the storage notice does not promise forensic erasure`() {
        assertTrue(StorageNotices.FLASH_DELETION.contains("not guaranteed"))
        assertTrue(StorageNotices.FLASH_DELETION.contains("forensically"))
    }

    // ---- planner ----

    @Test
    fun `selecting conversations includes drafts and attachments but skips in flight messages`() {
        val messages = listOf(
            msg(1, conversation = 1, attachments = listOf(100)),
            msg(2, conversation = 1, status = MessageStatus.DRAFT),
            msg(3, conversation = 1, status = MessageStatus.SENDING, attachments = listOf(101)),
            msg(4, conversation = 2, attachments = listOf(102)),
        )
        val selection = ManualDeletionPlanner.select(DeletionRequest.Conversations(setOf(1L)), messages, now)
        assertEquals(listOf(1L, 2L), selection.messageIds)
        assertEquals(listOf(100L), selection.attachmentIds)
        assertEquals(1, selection.skippedInFlight)
    }

    @Test
    fun `selecting all messages skips only in flight ones`() {
        val messages = listOf(
            msg(1),
            msg(2, status = MessageStatus.QUEUED),
            msg(3, box = MessageBox.VAULT, attachments = listOf(7, 7)),
        )
        val selection = ManualDeletionPlanner.select(DeletionRequest.AllMessages, messages, now)
        assertEquals(listOf(1L, 3L), selection.messageIds)
        assertEquals(listOf(7L), selection.attachmentIds)
        assertEquals(1, selection.skippedInFlight)
    }

    @Test
    fun `filtered older than uses an inclusive cutoff and only filtered or blocked boxes`() {
        val cutoff = now - 30 * day
        val messages = listOf(
            msg(1, box = MessageBox.FILTERED, timestamp = cutoff),
            msg(2, box = MessageBox.BLOCKED, timestamp = cutoff - 1),
            msg(3, box = MessageBox.FILTERED, timestamp = cutoff + 1),
            msg(4, box = MessageBox.INBOX, timestamp = cutoff - 10 * day),
            msg(5, box = MessageBox.VAULT, timestamp = cutoff - 10 * day),
            msg(6, box = MessageBox.FILTERED, timestamp = -5L),
        )
        val selection = ManualDeletionPlanner.select(DeletionRequest.FilteredOlderThan(30 * day), messages, now)
        assertEquals(listOf(1L, 2L), selection.messageIds)
    }

    @Test
    fun `empty selection when nothing matches`() {
        val selection = ManualDeletionPlanner.select(DeletionRequest.Conversations(setOf(99L)), listOf(msg(1)), now)
        assertTrue(selection.messageIds.isEmpty() && selection.attachmentIds.isEmpty())
        assertEquals(0, selection.skippedInFlight)
    }
}
