package com.patronhubdevs.securemessages.core.retention

import com.patronhubdevs.securemessages.core.lifecycle.MessageBox
import com.patronhubdevs.securemessages.core.lifecycle.MessageRecord

enum class RetentionSource { CONVERSATION, SENDER, FILTERED_DEFAULT, GLOBAL }

data class ResolvedRetention(val period: RetentionPeriod, val source: RetentionSource)

/**
 * Retention configuration.
 *
 * Resolution order for one message, most specific first:
 * 1. per-conversation override
 * 2. per-sender override (keyed by canonical address key)
 * 3. [filteredMessages] default, only for messages in FILTERED or BLOCKED boxes
 * 4. [global]
 *
 * An override of [RetentionPeriod.Never] at a specific level keeps those
 * messages even when the global policy would delete them.
 */
data class RetentionPolicy(
    val global: RetentionPeriod = RetentionPeriod.Never,
    val filteredMessages: RetentionPeriod? = null,
    val perConversation: Map<Long, RetentionPeriod> = emptyMap(),
    val perSender: Map<String, RetentionPeriod> = emptyMap(),
    /** Unread incoming messages are kept past expiry unless this is true. */
    val deleteUnread: Boolean = false,
) {
    fun resolve(message: MessageRecord): ResolvedRetention {
        perConversation[message.conversationId]?.let {
            return ResolvedRetention(it, RetentionSource.CONVERSATION)
        }
        message.senderKey?.let { key ->
            perSender[key]?.let { return ResolvedRetention(it, RetentionSource.SENDER) }
        }
        if (message.box == MessageBox.FILTERED || message.box == MessageBox.BLOCKED) {
            filteredMessages?.let { return ResolvedRetention(it, RetentionSource.FILTERED_DEFAULT) }
        }
        return ResolvedRetention(global, RetentionSource.GLOBAL)
    }
}
