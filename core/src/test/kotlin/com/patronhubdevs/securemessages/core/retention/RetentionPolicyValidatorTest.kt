package com.patronhubdevs.securemessages.core.retention

import com.patronhubdevs.securemessages.core.unwrap
import com.patronhubdevs.securemessages.core.unwrapErr
import kotlin.test.Test
import kotlin.test.assertEquals

class RetentionPolicyValidatorTest {

    @Test
    fun `a well formed policy is accepted`() {
        val policy = RetentionPolicy(
            global = RetentionPeriod.days(30),
            perConversation = mapOf(0L to RetentionPeriod.Never, 42L to RetentionPeriod.days(7)),
            perSender = mapOf("tel:+639171234567" to RetentionPeriod.days(3), "alpha:globe" to RetentionPeriod.Never),
        )
        assertEquals(policy, RetentionPolicyValidator.validate(policy).unwrap())
        assertEquals(RetentionPolicy(), RetentionPolicyValidator.validate(RetentionPolicy()).unwrap())
    }

    @Test
    fun `negative conversation ids are rejected`() {
        val policy = RetentionPolicy(perConversation = mapOf(-1L to RetentionPeriod.Never))
        assertEquals(PolicyError.INVALID_CONVERSATION_ID, RetentionPolicyValidator.validate(policy).unwrapErr())
    }

    @Test
    fun `sender keys must be canonical`() {
        listOf("tel:09171234567", "alpha:GLOBE", "garbage", "").forEach {
            val policy = RetentionPolicy(perSender = mapOf(it to RetentionPeriod.Never))
            assertEquals(PolicyError.INVALID_SENDER_KEY, RetentionPolicyValidator.validate(policy).unwrapErr(), "key '$it'")
        }
    }

    @Test
    fun `oversized override maps are rejected`() {
        val never: RetentionPeriod = RetentionPeriod.Never
        val tooMany = (0L..RetentionPolicyValidator.MAX_OVERRIDES.toLong()).associateWith { never }
        assertEquals(
            PolicyError.TOO_MANY_OVERRIDES,
            RetentionPolicyValidator.validate(RetentionPolicy(perConversation = tooMany)).unwrapErr(),
        )
    }
}
