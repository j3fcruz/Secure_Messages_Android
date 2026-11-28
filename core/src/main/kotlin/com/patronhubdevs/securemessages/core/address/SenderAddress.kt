package com.patronhubdevs.securemessages.core.address

import java.util.Locale

/**
 * A classified, canonical sender identity. Matching between messages and
 * whitelist/blacklist entries is done on [key] only, never on raw strings.
 */
sealed interface SenderAddress {

    /** Stable canonical key for storage and equality; null when [Unresolvable]. */
    val key: String?

    /** A phone number in E.164 form, e.g. `+639171234567`. */
    data class Phone(val e164: String) : SenderAddress {
        override val key: String get() = "tel:$e164"
    }

    /** A carrier short code (3 to 6 digits). Region-specific, so never merged with phone numbers. */
    data class ShortCode(val digits: String) : SenderAddress {
        override val key: String get() = "short:$digits"
    }

    /** An alphanumeric sender ID such as a brand name. Compared case-insensitively. */
    data class Alphanumeric(val id: String) : SenderAddress {
        override val key: String get() = "alpha:" + id.lowercase(Locale.ROOT)
    }

    /**
     * Input that could not be classified safely. It has no key, so it can never
     * match a blacklist or whitelist entry.
     */
    data class Unresolvable(val reason: UnresolvableReason) : SenderAddress {
        override val key: String? get() = null
    }
}

enum class UnresolvableReason {
    EMPTY,
    TOO_LONG,
    ILLEGAL_CHARACTERS,
    INVALID_LENGTH,
    MALFORMED_INTERNATIONAL,

    /** The input is a valid number under two different interpretations. */
    AMBIGUOUS,
}
