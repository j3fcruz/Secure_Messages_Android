package com.patronhubdevs.securemessages.core.lifecycle

import com.patronhubdevs.securemessages.core.unwrap
import com.patronhubdevs.securemessages.core.unwrapErr
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DeletionTicketTest {
    private val now = 1_800_000_000_000L
    private val ttl = ManualDeletionGuard.TICKET_TTL_MILLIS
    private val request = DeletionRequest.Conversations(setOf(3L, 1L, 2L))

    @Test
    fun `a ticket authorizes exactly the request it was issued for`() {
        val ticket = ManualDeletionGuard.issueTicket(request, now).unwrap()
        assertEquals(DeletionAuthorization.Allowed, ManualDeletionGuard.authorize(request, ticket, now + 1_000))
        // same ids in a different order are the same request
        assertEquals(
            DeletionAuthorization.Allowed,
            ManualDeletionGuard.authorize(DeletionRequest.Conversations(setOf(1L, 2L, 3L)), ticket, now + 1_000),
        )
    }

    @Test
    fun `a ticket for one request cannot authorize another`() {
        val ticket = ManualDeletionGuard.issueTicket(request, now).unwrap()
        listOf(
            DeletionRequest.Conversations(setOf(1L, 2L, 3L, 4L)),
            DeletionRequest.Conversations(setOf(1L, 2L)),
            DeletionRequest.AllMessages,
            DeletionRequest.FilteredOlderThan(1_000L),
        ).forEach {
            assertEquals(DeletionAuthorization.Rejected(RejectReason.TICKET_MISMATCH), ManualDeletionGuard.authorize(it, ticket, now), "$it")
        }
    }

    @Test
    fun `fingerprints distinguish request kinds and parameters`() {
        val prints = listOf(
            ManualDeletionGuard.fingerprint(DeletionRequest.AllMessages),
            ManualDeletionGuard.fingerprint(DeletionRequest.FilteredOlderThan(1_000L)),
            ManualDeletionGuard.fingerprint(DeletionRequest.FilteredOlderThan(2_000L)),
            ManualDeletionGuard.fingerprint(DeletionRequest.Conversations(setOf(1L))),
            ManualDeletionGuard.fingerprint(DeletionRequest.Conversations(setOf(1L, 2L))),
        )
        assertEquals(prints.size, prints.toSet().size)
    }

    @Test
    fun `tickets expire after the time to live`() {
        val ticket = ManualDeletionGuard.issueTicket(request, now).unwrap()
        assertEquals(DeletionAuthorization.Allowed, ManualDeletionGuard.authorize(request, ticket, now + ttl))
        assertEquals(DeletionAuthorization.Rejected(RejectReason.TICKET_EXPIRED), ManualDeletionGuard.authorize(request, ticket, now + ttl + 1))
    }

    @Test
    fun `a clock that moved backwards invalidates the ticket`() {
        val ticket = ManualDeletionGuard.issueTicket(request, now).unwrap()
        assertEquals(DeletionAuthorization.Rejected(RejectReason.TICKET_EXPIRED), ManualDeletionGuard.authorize(request, ticket, now - 1))
    }

    @Test
    fun `no ticket means confirmation is required`() {
        assertEquals(
            DeletionAuthorization.ConfirmationRequired(ConfirmationSeverity.STANDARD, StorageNotices.FLASH_DELETION),
            ManualDeletionGuard.authorize(request, null, now),
        )
        assertEquals(
            DeletionAuthorization.ConfirmationRequired(ConfirmationSeverity.IRREVERSIBLE_ALL, StorageNotices.FLASH_DELETION),
            ManualDeletionGuard.authorize(DeletionRequest.AllMessages, null, now),
        )
    }

    @Test
    fun `invalid requests can be neither confirmed nor authorized`() {
        assertEquals(RejectReason.EMPTY_SELECTION, ManualDeletionGuard.issueTicket(DeletionRequest.Conversations(emptySet()), now).unwrapErr())
        assertEquals(RejectReason.INVALID_AGE, ManualDeletionGuard.issueTicket(DeletionRequest.FilteredOlderThan(0L), now).unwrapErr())
        val ticket = ManualDeletionGuard.issueTicket(DeletionRequest.AllMessages, now).unwrap()
        assertEquals(
            DeletionAuthorization.Rejected(RejectReason.EMPTY_SELECTION),
            ManualDeletionGuard.authorize(DeletionRequest.Conversations(emptySet()), ticket, now),
        )
    }

    @Test
    fun `issued tickets are never equal across different requests`() {
        assertNotEquals(
            ManualDeletionGuard.issueTicket(DeletionRequest.AllMessages, now).unwrap(),
            ManualDeletionGuard.issueTicket(DeletionRequest.FilteredOlderThan(5L), now).unwrap(),
        )
    }

    // ---- vault flag ----

    private fun msg(id: Long, box: MessageBox, status: MessageStatus = MessageStatus.RECEIVED) =
        MessageRecord(id, 1L, null, now, box, status, isRead = true)

    @Test
    fun `selections report when they include vault messages`() {
        val withVault = ManualDeletionPlanner.select(DeletionRequest.AllMessages, listOf(msg(1, MessageBox.INBOX), msg(2, MessageBox.VAULT)), now)
        assertTrue(withVault.includesVaultMessages)
        val without = ManualDeletionPlanner.select(DeletionRequest.AllMessages, listOf(msg(1, MessageBox.INBOX), msg(2, MessageBox.FILTERED)), now)
        assertFalse(without.includesVaultMessages)
    }

    @Test
    fun `an in flight vault message that is skipped does not count`() {
        val selection = ManualDeletionPlanner.select(
            DeletionRequest.AllMessages,
            listOf(msg(1, MessageBox.INBOX), msg(2, MessageBox.VAULT, MessageStatus.SENDING)),
            now,
        )
        assertFalse(selection.includesVaultMessages)
        assertEquals(1, selection.skippedInFlight)
    }
}
