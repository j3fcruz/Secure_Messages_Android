package com.patronhubdevs.securemessages.core.lifecycle

import com.patronhubdevs.securemessages.core.common.CoreResult

/** User-initiated destructive operations. */
sealed interface DeletionRequest {
    data class Conversations(val conversationIds: Set<Long>) : DeletionRequest
    data object AllMessages : DeletionRequest

    /** Deletes FILTERED and BLOCKED messages at least [minAgeMillis] old. */
    data class FilteredOlderThan(val minAgeMillis: Long) : DeletionRequest
}

enum class ConfirmationSeverity { STANDARD, IRREVERSIBLE_ALL }

enum class RejectReason {
    EMPTY_SELECTION,
    TOO_MANY_CONVERSATIONS,
    INVALID_AGE,

    /** The confirmation was issued for a different request than the one being executed. */
    TICKET_MISMATCH,

    /** The confirmation is too old, or the clock moved backwards since it was issued. */
    TICKET_EXPIRED,
}

/**
 * Proof that the user confirmed THIS exact request recently. Binding the confirmation to the request
 * closes the gap where a dialog confirms deletion A and the code then executes deletion B.
 * It is an integrity aid for the UI flow, not a security credential.
 */
data class DeletionTicket(val fingerprint: String, val issuedAtMillis: Long)

sealed interface DeletionAuthorization {
    data object Allowed : DeletionAuthorization
    data class ConfirmationRequired(val severity: ConfirmationSeverity, val notice: String) : DeletionAuthorization
    data class Rejected(val reason: RejectReason) : DeletionAuthorization
}

object StorageNotices {
    /** Must be shown with every destructive-operation confirmation. */
    const val FLASH_DELETION: String =
        "Deleting removes messages from this app and from the Android message store, but on flash " +
            "storage deleted data is not guaranteed to be forensically unrecoverable."
}

/** Decides whether a manual destructive request may proceed. Pure: no storage access. */
object ManualDeletionGuard {
    const val MAX_CONVERSATIONS_PER_REQUEST = 10_000

    /** A confirmation ticket is valid for two minutes. */
    const val TICKET_TTL_MILLIS = 120_000L

    /** Simple confirmation. Prefer [issueTicket] + the ticket overload of [authorize], which binds the confirmation. */
    fun authorize(request: DeletionRequest, confirmed: Boolean): DeletionAuthorization {
        val reason = rejection(request)
        if (reason != null) return DeletionAuthorization.Rejected(reason)
        return if (confirmed) {
            DeletionAuthorization.Allowed
        } else {
            DeletionAuthorization.ConfirmationRequired(severityOf(request), StorageNotices.FLASH_DELETION)
        }
    }

    /** Called when the user confirms in the dialog. Invalid requests cannot be confirmed. */
    fun issueTicket(request: DeletionRequest, nowMillis: Long): CoreResult<DeletionTicket, RejectReason> {
        val reason = rejection(request)
        return if (reason != null) {
            CoreResult.Err(reason)
        } else {
            CoreResult.Ok(DeletionTicket(fingerprint(request), nowMillis))
        }
    }

    /** Allowed only when [ticket] was issued for exactly this [request] no more than [TICKET_TTL_MILLIS] ago. */
    fun authorize(request: DeletionRequest, ticket: DeletionTicket?, nowMillis: Long): DeletionAuthorization {
        val reason = rejection(request)
        if (reason != null) return DeletionAuthorization.Rejected(reason)
        if (ticket == null) {
            return DeletionAuthorization.ConfirmationRequired(severityOf(request), StorageNotices.FLASH_DELETION)
        }
        if (ticket.fingerprint != fingerprint(request)) {
            return DeletionAuthorization.Rejected(RejectReason.TICKET_MISMATCH)
        }
        val age = nowMillis - ticket.issuedAtMillis
        if (age < 0L || age > TICKET_TTL_MILLIS) return DeletionAuthorization.Rejected(RejectReason.TICKET_EXPIRED)
        return DeletionAuthorization.Allowed
    }

    internal fun fingerprint(request: DeletionRequest): String = when (request) {
        is DeletionRequest.Conversations -> "conversations:" + request.conversationIds.sorted().joinToString(",")
        DeletionRequest.AllMessages -> "all"
        is DeletionRequest.FilteredOlderThan -> "filtered-older-than:" + request.minAgeMillis
    }

    private fun rejection(request: DeletionRequest): RejectReason? = when (request) {
        is DeletionRequest.Conversations -> when {
            request.conversationIds.isEmpty() -> RejectReason.EMPTY_SELECTION
            request.conversationIds.size > MAX_CONVERSATIONS_PER_REQUEST -> RejectReason.TOO_MANY_CONVERSATIONS
            else -> null
        }
        is DeletionRequest.FilteredOlderThan -> if (request.minAgeMillis <= 0L) RejectReason.INVALID_AGE else null
        DeletionRequest.AllMessages -> null
    }

    private fun severityOf(request: DeletionRequest): ConfirmationSeverity =
        if (request is DeletionRequest.AllMessages) ConfirmationSeverity.IRREVERSIBLE_ALL else ConfirmationSeverity.STANDARD
}

data class ManualDeletionSelection(
    val messageIds: List<Long>,
    val attachmentIds: List<Long>,
    val skippedInFlight: Int,
    /**
     * True when the selection removes private-vault messages. The caller MUST require fresh vault
     * authentication before executing; core cannot authenticate.
     */
    val includesVaultMessages: Boolean = false,
)

/** Selects which messages a confirmed [DeletionRequest] removes. Attachments are always removed with their message. */
object ManualDeletionPlanner {

    fun select(request: DeletionRequest, messages: Collection<MessageRecord>, nowMillis: Long): ManualDeletionSelection {
        val matching = messages.filter { matches(request, it, nowMillis) }
        val deletable = matching.filter { DeletionRules.isManuallyDeletable(it) }
        return ManualDeletionSelection(
            messageIds = deletable.map { it.id },
            attachmentIds = deletable.flatMap { it.attachmentIds }.distinct(),
            skippedInFlight = matching.size - deletable.size,
            includesVaultMessages = deletable.any { it.box == MessageBox.VAULT },
        )
    }

    private fun matches(request: DeletionRequest, message: MessageRecord, nowMillis: Long): Boolean =
        when (request) {
            is DeletionRequest.Conversations -> message.conversationId in request.conversationIds
            DeletionRequest.AllMessages -> true
            is DeletionRequest.FilteredOlderThan -> {
                val cutoff = nowMillis - request.minAgeMillis
                (message.box == MessageBox.FILTERED || message.box == MessageBox.BLOCKED) &&
                    message.timestampMillis in 0L..cutoff
            }
        }
}
