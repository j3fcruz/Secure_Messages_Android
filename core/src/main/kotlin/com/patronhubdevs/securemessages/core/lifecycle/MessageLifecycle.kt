package com.patronhubdevs.securemessages.core.lifecycle

/** Where a message currently lives inside the app. */
enum class MessageBox { INBOX, FILTERED, BLOCKED, VAULT }

enum class MessageStatus {
    RECEIVED,
    SENT,
    DRAFT,

    /** Outgoing, waiting to be handed to the radio. */
    QUEUED,

    /** Outgoing, handed to the telephony stack and not yet resolved. */
    SENDING,
    FAILED,
}

/**
 * The minimal, storage-agnostic view of a message that lifecycle, retention and
 * deletion rules need. It deliberately carries no message body or address text.
 *
 * @property senderKey canonical address key of the counterpart, or null if unresolvable.
 * @property timestampMillis epoch milliseconds the rules age the message from.
 */
data class MessageRecord(
    val id: Long,
    val conversationId: Long,
    val senderKey: String?,
    val timestampMillis: Long,
    val box: MessageBox,
    val status: MessageStatus,
    val isRead: Boolean,
    val attachmentIds: List<Long> = emptyList(),
) {
    val isIncoming: Boolean get() = status == MessageStatus.RECEIVED
    val isInFlight: Boolean get() = status == MessageStatus.QUEUED || status == MessageStatus.SENDING
    val isUnreadIncoming: Boolean get() = isIncoming && !isRead
}

/** Hard safety rules shared by automatic and manual deletion. */
object DeletionRules {

    /**
     * Automatic cleanup never touches drafts (user work in progress) or in-flight
     * outgoing messages (deleting them would race the telephony stack).
     */
    fun isAutoDeletableState(message: MessageRecord): Boolean =
        message.status != MessageStatus.DRAFT && !message.isInFlight

    /** Manual deletion may remove drafts, but still never an in-flight outgoing message. */
    fun isManuallyDeletable(message: MessageRecord): Boolean = !message.isInFlight
}
