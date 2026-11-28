package com.patronhubdevs.securemessages.core.filter

import com.patronhubdevs.securemessages.core.address.AddressNormalizer
import com.patronhubdevs.securemessages.core.address.SenderAddress

/**
 * Classification modes.
 *
 * The "Blacklisted Senders" entry in the product spec is a *view* over blocked
 * history (a screen), not a classification mode, because blacklist matching is
 * always active in every mode. See docs/PROJECT_STATE.md (ASSUMPTIONS).
 */
enum class FilteringMode {
    /** Whitelist and blacklist apply; everyone else reaches the inbox. */
    NORMAL_INBOX,

    /** Only whitelisted senders reach the inbox; everyone else is filtered. */
    TRUSTED_ONLY,

    /** Whitelisted senders and address-book contacts reach the inbox; unknown senders are filtered. */
    UNKNOWN_TO_FILTERED,

    /** Whitelist and blacklist apply; everyone else follows [CustomFilterRules]. */
    CUSTOM,
}

enum class Disposition { INBOX, FILTERED }

data class CustomFilterRules(
    val knownContacts: Disposition = Disposition.INBOX,
    val unknownPhoneNumbers: Disposition = Disposition.INBOX,
    val shortCodes: Disposition = Disposition.INBOX,
    val alphanumericSenders: Disposition = Disposition.INBOX,
    val unresolvable: Disposition = Disposition.INBOX,
)

data class FilterConfig(
    val mode: FilteringMode = FilteringMode.NORMAL_INBOX,
    val custom: CustomFilterRules = CustomFilterRules(),
)

/**
 * Where an incoming message is routed locally. BLOCKED and FILTERED describe
 * app-side routing only: the carrier has already delivered the message, and
 * the product must never claim otherwise.
 */
enum class Route { INBOX, FILTERED, BLOCKED }

enum class FilterReason {
    WHITELISTED,
    BLACKLISTED,
    KNOWN_CONTACT,
    NOT_TRUSTED,
    UNKNOWN_SENDER,
    CUSTOM_RULE,
    NO_RULE_MATCHED,
}

data class FilterDecision(
    val route: Route,
    val reason: FilterReason,
    val address: SenderAddress,
    /** True when an active blacklist entry existed but the whitelist took precedence. */
    val whitelistOverrodeBlacklist: Boolean = false,
)

/**
 * Pure classification of one incoming sender.
 *
 * Precedence (highest first):
 * 1. Explicit whitelist entry -> INBOX (overrides the blacklist).
 * 2. Active explicit blacklist entry -> BLOCKED (overrides mode rules).
 * 3. Mode rules for everyone else (known contact / unknown / address type).
 *
 * Unresolvable senders have no key, so steps 1-2 can never match them: an
 * invalid or ambiguous identifier is never blocked by a blacklist.
 */
class FilterEngine(private val normalizer: AddressNormalizer) {

    fun classify(
        rawSender: String?,
        isKnownContact: Boolean,
        lists: ListSnapshot,
        config: FilterConfig,
        nowMillis: Long,
    ): FilterDecision {
        val address = normalizer.normalize(rawSender)
        val key = address.key
        if (key != null) {
            val trusted = lists.whitelist[key]
            val blocked = lists.blacklist[key]?.takeIf { it.isActiveAt(nowMillis) }
            if (trusted != null) {
                return FilterDecision(Route.INBOX, FilterReason.WHITELISTED, address, whitelistOverrodeBlacklist = blocked != null)
            }
            if (blocked != null) {
                return FilterDecision(Route.BLOCKED, FilterReason.BLACKLISTED, address)
            }
        }
        return applyMode(address, isKnownContact, config)
    }

    private fun applyMode(address: SenderAddress, isKnownContact: Boolean, config: FilterConfig): FilterDecision =
        when (config.mode) {
            FilteringMode.NORMAL_INBOX ->
                FilterDecision(Route.INBOX, FilterReason.NO_RULE_MATCHED, address)

            FilteringMode.TRUSTED_ONLY ->
                FilterDecision(Route.FILTERED, FilterReason.NOT_TRUSTED, address)

            FilteringMode.UNKNOWN_TO_FILTERED ->
                if (isKnownContact) {
                    FilterDecision(Route.INBOX, FilterReason.KNOWN_CONTACT, address)
                } else {
                    FilterDecision(Route.FILTERED, FilterReason.UNKNOWN_SENDER, address)
                }

            FilteringMode.CUSTOM -> {
                val disposition = customDisposition(address, isKnownContact, config.custom)
                val route = if (disposition == Disposition.INBOX) Route.INBOX else Route.FILTERED
                FilterDecision(route, FilterReason.CUSTOM_RULE, address)
            }
        }

    private fun customDisposition(address: SenderAddress, isKnownContact: Boolean, rules: CustomFilterRules): Disposition =
        if (isKnownContact) {
            rules.knownContacts
        } else {
            when (address) {
                is SenderAddress.Phone -> rules.unknownPhoneNumbers
                is SenderAddress.ShortCode -> rules.shortCodes
                is SenderAddress.Alphanumeric -> rules.alphanumericSenders
                is SenderAddress.Unresolvable -> rules.unresolvable
            }
        }
}
