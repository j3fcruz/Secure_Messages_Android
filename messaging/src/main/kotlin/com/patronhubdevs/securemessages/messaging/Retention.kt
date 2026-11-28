package com.patronhubdevs.securemessages.messaging

import com.patronhubdevs.securemessages.core.lifecycle.MessageBox
import com.patronhubdevs.securemessages.core.lifecycle.MessageRecord
import com.patronhubdevs.securemessages.core.lifecycle.MessageStatus
import com.patronhubdevs.securemessages.core.retention.ClockCheck
import com.patronhubdevs.securemessages.core.retention.ClockGuard
import com.patronhubdevs.securemessages.core.retention.ClockObservation
import com.patronhubdevs.securemessages.core.retention.RetentionEvaluator
import com.patronhubdevs.securemessages.core.retention.RetentionPeriod
import com.patronhubdevs.securemessages.core.retention.RetentionPolicy

/** What one cleanup run did. [deletedAttachmentIds] must have their encrypted files removed by the caller. */
class CleanupReport(
    val outcome: CleanupOutcome,
    val deletedMessages: Int,
    val deletedAttachmentIds: List<String>,
    val clockCheck: ClockCheck,
    /** Messages a mass-deletion hold kept back (needs user confirmation). */
    val held: Int,
)

/** Hold marker stored in [VaultState.clockHold] when the mass-deletion safeguard (not the clock) paused a run. */
const val HOLD_MASS_DELETION = "MASS_DELETION"

private const val VAULT_CONVERSATION = -1L

/**
 * Auto-delete over the vault, built on :core's [RetentionEvaluator.planGuarded] (clock-manipulation guard + mass-deletion hold).
 *
 * Resolution per message (most specific first): vault retention (conversation is in the private vault) → per-conversation
 * override → global. Unread incoming messages and queued (not yet handed-off) outgoing messages are never auto-deleted.
 * A non-OK clock verdict only PAUSES deletion; nothing is deleted until the user confirms ([confirmed] = true).
 */
fun Messenger.runCleanup(state: VaultState, now: ClockObservation, confirmed: Boolean = false): Pair<VaultState, CleanupReport> {
    val contactIndex = state.contacts.withIndex().associate { it.value.id to it.index.toLong() + 1 }
    val vaulted = state.contacts.filter { it.vaulted }.map { it.id }.toSet()
    val attachmentIndex = LinkedHashMap<String, Long>()
    val records = state.messages.withIndex().map { (i, m) ->
        m.attachment?.let { attachmentIndex.getOrPut(it.id) { attachmentIndex.size.toLong() + 1 } }
        val conv = if (m.contactId in vaulted) VAULT_CONVERSATION else contactIndex[m.contactId] ?: 0L
        MessageRecord(
            id = i.toLong() + 1, conversationId = conv, senderKey = null, timestampMillis = m.timestampMillis,
            box = if (m.contactId in vaulted) MessageBox.VAULT else MessageBox.INBOX,
            status = when (m.delivery) {
                Delivery.RECEIVED -> MessageStatus.RECEIVED
                Delivery.QUEUED -> MessageStatus.QUEUED
                Delivery.FAILED -> MessageStatus.FAILED
                Delivery.HANDED_OFF, Delivery.DELIVERED -> MessageStatus.SENT
            },
            isRead = m.read || m.outgoing,
            attachmentIds = listOfNotNull(m.attachment?.let { attachmentIndex[it.id] }),
        )
    }
    fun period(ms: Long): RetentionPeriod = if (ms <= 0L) RetentionPeriod.Never else RetentionPeriod.After(ms)
    val perConversation = HashMap<Long, RetentionPeriod>()
    for (c in state.contacts) c.retentionMillis?.let { perConversation[contactIndex.getValue(c.id)] = period(it) }
    perConversation[VAULT_CONVERSATION] = period(state.vaultRetentionMillis)
    val policy = RetentionPolicy(global = period(state.autoDeleteMillis), perConversation = perConversation, deleteUnread = state.deleteUnread)

    val obs = state.clockAnchor?.let { ClockObservation(it.wallMillis, it.monotonicMillis, it.bootId) }
    val plan = RetentionEvaluator.planGuarded(records, policy, now, obs, confirmed)
    val verdict = plan.clockCheck
    val checkName = verdict.name

    // Housekeeping that never depends on user data age rules: destroy expired retired keys and stale held tokens.
    fun housekeeping(s: VaultState): VaultState {
        val t = clock()
        return s.copy(
            retiredIdentities = s.retiredIdentities.filter { t - it.retiredAtMillis <= Limits.RETIRED_IDENTITY_GRACE_MILLIS },
            contacts = s.contacts.map { c -> c.copy(retiredKeys = c.retiredKeys.filter { t - it.retiredAtMillis <= Limits.RETIRED_KEY_GRACE_MILLIS }) },
            unknownRequests = s.unknownRequests.filter { t - it.receivedAtMillis <= 30 * Limits.DAY_MILLIS },
        )
    }

    val nextAnchor = ClockGuard.nextAnchor(verdict, now, obs, confirmed)?.let { ClockAnchor(it.wallMillis, it.monotonicMillis, it.bootId) }

    fun log(s: VaultState, outcome: CleanupOutcome, delMsgs: Int, delAtts: Int): VaultState =
        s.copy(cleanupLog = (s.cleanupLog + CleanupEntry(clock(), outcome, delMsgs, delAtts, checkName)).takeLast(Limits.MAX_CLEANUP_LOG))

    if (plan.isSkipped && !(confirmed && verdict != ClockCheck.IMPLAUSIBLE)) {
        val s = log(housekeeping(state).copy(clockAnchor = nextAnchor ?: state.clockAnchor, clockHold = checkName), CleanupOutcome.SKIPPED_CLOCK, 0, 0)
        return s to CleanupReport(CleanupOutcome.SKIPPED_CLOCK, 0, emptyList(), verdict, 0)
    }
    if (plan.isHeld) {
        val s = log(housekeeping(state).copy(clockAnchor = nextAnchor ?: state.clockAnchor, clockHold = HOLD_MASS_DELETION), CleanupOutcome.HELD_FOR_CONFIRMATION, 0, 0)
        return s to CleanupReport(CleanupOutcome.HELD_FOR_CONFIRMATION, 0, emptyList(), verdict, plan.heldForConfirmation)
    }
    val doomed = plan.deleteMessageIds.map { (it - 1).toInt() }.toSet()
    val kept = state.messages.filterIndexed { i, _ -> i !in doomed }
    val deletedAttachments = if (doomed.isEmpty()) emptyList() else orphanedAttachments(state, state.copy(messages = kept))
    val outcome = if (doomed.isEmpty()) CleanupOutcome.NOTHING_TO_DELETE else CleanupOutcome.DELETED
    val next = log(housekeeping(state).copy(messages = kept, clockAnchor = nextAnchor ?: state.clockAnchor, clockHold = null), outcome, doomed.size, deletedAttachments.size)
    return next to CleanupReport(outcome, doomed.size, deletedAttachments, verdict, 0)
}
