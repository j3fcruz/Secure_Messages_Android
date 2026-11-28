package com.patronhubdevs.securemessages.core.filter

import com.patronhubdevs.securemessages.core.address.SenderAddress
import com.patronhubdevs.securemessages.core.address.UnresolvableReason
import com.patronhubdevs.securemessages.core.validation.TextError

enum class ListType {
    WHITELIST,
    BLACKLIST,
    ;

    fun opposite(): ListType = if (this == WHITELIST) BLACKLIST else WHITELIST
}

/** What to do when an address being added already exists, active, in the opposite list. */
enum class ConflictResolution {
    /** Refuse and report the conflict so the UI can ask the user. */
    REJECT,

    /** Remove it from the opposite list and add it here (the user's latest explicit action wins). */
    MOVE,
}

/**
 * One whitelist or blacklist record. [address] is always resolvable; an
 * unresolvable identifier can never be stored, so it can never match.
 *
 * [expiresAtMillis] is only used by temporary blocks; null means permanent.
 */
data class SenderEntry(
    val id: Long,
    val address: SenderAddress,
    val label: String,
    val note: String,
    val createdAtMillis: Long,
    val expiresAtMillis: Long? = null,
) {
    init {
        require(address.key != null) { "SenderEntry requires a resolvable address" }
        require(expiresAtMillis == null || expiresAtMillis > createdAtMillis) { "expiry must be after creation" }
    }

    val key: String = checkNotNull(address.key)

    fun isActiveAt(nowMillis: Long): Boolean = expiresAtMillis == null || nowMillis < expiresAtMillis
}

sealed interface ListError {
    data class InvalidAddress(val reason: UnresolvableReason) : ListError
    data class InvalidLabel(val error: TextError) : ListError
    data class InvalidNote(val error: TextError) : ListError
    data class ConflictsWithOtherList(val existingIn: ListType) : ListError
    data object Duplicate : ListError
    data object NotFound : ListError
    data object InvalidExpiry : ListError
    data object LimitReached : ListError
}

enum class RestoreError {
    DUPLICATE_ADDRESS,
    DUPLICATE_ID,
    TOO_MANY_ENTRIES,
    EXPIRY_ON_WHITELIST,

    /** Id outside 1..[SenderListManager.MAX_ENTRY_ID]. */
    INVALID_ID,

    /** Address is not in the canonical form the normalizer produces, so it could never match. */
    INVALID_ADDRESS,

    /** Label or note is not already in canonical, validated form (control/bidi characters, untrimmed, too long). */
    INVALID_TEXT,

    /** Negative creation timestamp. */
    INVALID_TIMESTAMP,
}

/** Immutable view of both lists, safe to hand to the filter engine or the UI. */
data class ListSnapshot(
    val whitelist: Map<String, SenderEntry>,
    val blacklist: Map<String, SenderEntry>,
) {
    companion object {
        val EMPTY = ListSnapshot(emptyMap(), emptyMap())
    }
}

data class ContactImport(val displayName: String?, val numbers: List<String>)

data class ImportReport(
    val added: List<SenderEntry>,
    val duplicates: Int,
    val invalid: Int,
    /** Numbers skipped because they are currently blacklisted. Importing never silently unblocks. */
    val conflicts: Int,
    val limitReached: Int,
)
