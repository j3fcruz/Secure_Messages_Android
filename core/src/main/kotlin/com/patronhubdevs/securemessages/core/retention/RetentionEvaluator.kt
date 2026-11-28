package com.patronhubdevs.securemessages.core.retention

import com.patronhubdevs.securemessages.core.lifecycle.DeletionRules
import com.patronhubdevs.securemessages.core.lifecycle.MessageRecord

enum class RetainReason {
    NOT_YET_EXPIRED,
    POLICY_NEVER,
    PROTECTED_STATE,
    UNREAD_PROTECTED,
    INVALID_TIMESTAMP,
}

sealed interface RetentionVerdict {
    data class Expired(val expiredAtMillis: Long, val source: RetentionSource) : RetentionVerdict
    data class Retained(val reason: RetainReason, val expiresAtMillis: Long? = null) : RetentionVerdict
}

enum class ClockCheck {
    OK,
    IMPLAUSIBLE,
    WENT_BACKWARDS,

    /** Wall clock advanced more than monotonic time allows (same boot): the clock was moved forward. */
    JUMPED_FORWARD,

    /** Cannot be verified: wall gap across a reboot exceeds the allowed gap, or the anchor is invalid. */
    UNVERIFIABLE_GAP,
}

/**
 * Cheap plausibility checks run before automatic deletion.
 *
 * Known limitation: a *forward* jump of the device clock is indistinguishable
 * from the device having been off for a long time, so it cannot be detected
 * here and will expire messages early. Only a backward or unset clock is caught.
 */
object ClockSanity {
    /** 2020-01-01T00:00:00Z. A clock earlier than this is unset or reset, not real time. */
    const val MIN_PLAUSIBLE_EPOCH_MILLIS = 1_577_836_800_000L
    const val DEFAULT_BACKWARD_TOLERANCE_MILLIS = 5L * 60L * 1000L

    fun check(
        nowMillis: Long,
        lastSuccessfulRunMillis: Long?,
        toleranceMillis: Long = DEFAULT_BACKWARD_TOLERANCE_MILLIS,
    ): ClockCheck = when {
        nowMillis < MIN_PLAUSIBLE_EPOCH_MILLIS -> ClockCheck.IMPLAUSIBLE
        lastSuccessfulRunMillis != null && nowMillis + toleranceMillis < lastSuccessfulRunMillis -> ClockCheck.WENT_BACKWARDS
        else -> ClockCheck.OK
    }
}

data class CleanupPlan(
    val evaluatedAtMillis: Long,
    val clockCheck: ClockCheck,
    val deleteMessageIds: List<Long>,
    /** Attachments of the deleted messages; each attachment belongs to exactly one message. */
    val deleteAttachmentIds: List<Long>,
    val retainedCounts: Map<RetainReason, Int>,
    /** Number of messages a mass-deletion hold kept back; when > 0 the delete lists are empty. */
    val heldForConfirmation: Int = 0,
    /** A non-OK clock verdict the user explicitly confirmed before this plan was built. */
    val acknowledgedClockIssue: ClockCheck = ClockCheck.OK,
) {
    val isSkipped: Boolean get() = clockCheck != ClockCheck.OK
    val isHeld: Boolean get() = heldForConfirmation > 0
}

enum class CleanupTrigger { SCHEDULED, MANUAL }
enum class CleanupStatus { SUCCESS, PARTIAL_FAILURE, SKIPPED_CLOCK, FAILED }

/** One row of cleanup history ("cleanup history and execution status"). Contains counts only, never content. */
data class CleanupRunRecord(
    val startedAtMillis: Long,
    val finishedAtMillis: Long,
    val trigger: CleanupTrigger,
    val status: CleanupStatus,
    val deletedMessages: Int,
    val deletedAttachments: Int,
    val errorCode: String? = null,
) {
    init {
        require(finishedAtMillis >= startedAtMillis) { "run cannot finish before it starts" }
        require(deletedMessages >= 0 && deletedAttachments >= 0) { "counts must be non-negative" }
    }
}

/**
 * Deterministic expiry rules. A message expires at `timestamp + period` and is
 * expired when `now >= expiresAt` (the boundary instant counts as expired).
 *
 * Uses only epoch milliseconds: no timezone, calendar or locale input exists
 * anywhere in this class, which is what makes timezone and DST changes harmless.
 * Messages dated in the future simply expire later, which errs toward keeping data.
 */
object RetentionEvaluator {

    fun evaluate(message: MessageRecord, policy: RetentionPolicy, nowMillis: Long): RetentionVerdict {
        if (!DeletionRules.isAutoDeletableState(message)) {
            return RetentionVerdict.Retained(RetainReason.PROTECTED_STATE)
        }
        if (message.timestampMillis < 0L) {
            return RetentionVerdict.Retained(RetainReason.INVALID_TIMESTAMP)
        }
        val resolved = policy.resolve(message)
        val period = resolved.period
        if (period !is RetentionPeriod.After) {
            return RetentionVerdict.Retained(RetainReason.POLICY_NEVER)
        }
        if (message.timestampMillis > Long.MAX_VALUE - period.millis) {
            return RetentionVerdict.Retained(RetainReason.INVALID_TIMESTAMP)
        }
        val expiresAt = message.timestampMillis + period.millis
        if (nowMillis < expiresAt) {
            return RetentionVerdict.Retained(RetainReason.NOT_YET_EXPIRED, expiresAt)
        }
        if (message.isUnreadIncoming && !policy.deleteUnread) {
            return RetentionVerdict.Retained(RetainReason.UNREAD_PROTECTED, expiresAt)
        }
        return RetentionVerdict.Expired(expiresAt, resolved.source)
    }

    fun plan(
        messages: Collection<MessageRecord>,
        policy: RetentionPolicy,
        nowMillis: Long,
        lastSuccessfulRunMillis: Long?,
    ): CleanupPlan {
        val clock = ClockSanity.check(nowMillis, lastSuccessfulRunMillis)
        if (clock != ClockCheck.OK) {
            return CleanupPlan(nowMillis, clock, emptyList(), emptyList(), emptyMap())
        }
        return buildPlan(messages, policy, nowMillis)
    }

    /** Mass-deletion hold: this many deletions AND at least half of all evaluated messages need confirmation. */
    const val MASS_DELETION_MIN_COUNT = 100

    /**
     * Plan with clock-manipulation and mass-deletion safeguards, for scheduled (unattended) cleanup.
     *
     * - [ClockGuard] verdict other than OK pauses deletion until [confirmed] (never for an implausible clock).
     * - Deleting at least [MASS_DELETION_MIN_COUNT] messages that are at least half of all messages is held
     *   for confirmation, because an unnoticed clock error would look exactly like that.
     * Held and skipped plans contain no deletions.
     */
    fun planGuarded(
        messages: Collection<MessageRecord>,
        policy: RetentionPolicy,
        now: ClockObservation,
        anchor: ClockObservation?,
        confirmed: Boolean = false,
    ): CleanupPlan {
        val verdict = ClockGuard.check(now, anchor)
        if (verdict == ClockCheck.IMPLAUSIBLE || (verdict != ClockCheck.OK && !confirmed)) {
            return CleanupPlan(now.wallMillis, verdict, emptyList(), emptyList(), emptyMap())
        }
        val base = buildPlan(messages, policy, now.wallMillis)
        val deleting = base.deleteMessageIds.size
        if (!confirmed && deleting >= MASS_DELETION_MIN_COUNT && deleting * 2 >= messages.size) {
            return base.copy(
                deleteMessageIds = emptyList(),
                deleteAttachmentIds = emptyList(),
                heldForConfirmation = deleting,
            )
        }
        return base.copy(acknowledgedClockIssue = verdict)
    }

    private fun buildPlan(messages: Collection<MessageRecord>, policy: RetentionPolicy, nowMillis: Long): CleanupPlan {
        val expired = ArrayList<MessageRecord>()
        val retained = LinkedHashMap<RetainReason, Int>()
        for (message in messages) {
            when (val verdict = evaluate(message, policy, nowMillis)) {
                is RetentionVerdict.Expired -> expired.add(message)
                is RetentionVerdict.Retained -> retained[verdict.reason] = (retained[verdict.reason] ?: 0) + 1
            }
        }
        return CleanupPlan(
            evaluatedAtMillis = nowMillis,
            clockCheck = ClockCheck.OK,
            deleteMessageIds = expired.map { it.id },
            deleteAttachmentIds = expired.flatMap { it.attachmentIds }.distinct(),
            retainedCounts = retained.toMap(),
        )
    }
}
