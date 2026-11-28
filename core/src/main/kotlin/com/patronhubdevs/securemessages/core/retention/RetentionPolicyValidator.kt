package com.patronhubdevs.securemessages.core.retention

import com.patronhubdevs.securemessages.core.address.AddressKeys
import com.patronhubdevs.securemessages.core.common.CoreResult

enum class PolicyError { TOO_MANY_OVERRIDES, INVALID_CONVERSATION_ID, INVALID_SENDER_KEY }

/**
 * Validates a [RetentionPolicy] that was loaded from outside the process (database, imported backup).
 * Period values are already bounded by [RetentionPeriod]; this checks sizes and keys so a damaged or
 * malicious store cannot exhaust memory or smuggle keys that can never match.
 */
object RetentionPolicyValidator {
    const val MAX_OVERRIDES = 100_000

    fun validate(policy: RetentionPolicy): CoreResult<RetentionPolicy, PolicyError> = when {
        policy.perConversation.size > MAX_OVERRIDES || policy.perSender.size > MAX_OVERRIDES ->
            CoreResult.Err(PolicyError.TOO_MANY_OVERRIDES)

        policy.perConversation.keys.any { it < 0L } -> CoreResult.Err(PolicyError.INVALID_CONVERSATION_ID)
        policy.perSender.keys.any { !AddressKeys.isCanonicalKey(it) } -> CoreResult.Err(PolicyError.INVALID_SENDER_KEY)
        else -> CoreResult.Ok(policy)
    }
}
