package com.patronhubdevs.securemessages.core.address

import java.util.Locale

/**
 * Canonical-form checks for addresses and address keys that come from OUTSIDE the normalizer:
 * restored database rows, imported backups, persisted retention policies.
 *
 * Why this matters: a stored entry whose key is not exactly what [DefaultAddressNormalizer] would
 * produce can never match an incoming message. A blacklist entry like that fails silently and the
 * user believes a sender is blocked when it is not. External state is therefore accepted only in
 * canonical form.
 */
object AddressKeys {
    private val E164 = Regex("\\+[1-9][0-9]{7,14}")
    private val SHORT_CODE = Regex("[0-9]{3,6}")
    private val ALPHANUMERIC = Regex("[A-Za-z0-9 ._&-]{1,11}")

    fun isCanonical(address: SenderAddress): Boolean = when (address) {
        is SenderAddress.Phone -> E164.matches(address.e164)
        is SenderAddress.ShortCode -> SHORT_CODE.matches(address.digits)
        is SenderAddress.Alphanumeric -> isCanonicalAlphanumeric(address.id)
        is SenderAddress.Unresolvable -> false
    }

    fun isCanonicalKey(key: String): Boolean = when {
        key.startsWith("tel:") -> E164.matches(key.substring(4))
        key.startsWith("short:") -> SHORT_CODE.matches(key.substring(6))
        key.startsWith("alpha:") -> {
            val id = key.substring(6)
            isCanonicalAlphanumeric(id) && id == id.lowercase(Locale.ROOT)
        }
        else -> false
    }

    private fun isCanonicalAlphanumeric(id: String): Boolean =
        ALPHANUMERIC.matches(id) &&
            id == id.trim() &&
            !id.contains("  ") &&
            id.any { it in 'A'..'Z' || it in 'a'..'z' }
}
