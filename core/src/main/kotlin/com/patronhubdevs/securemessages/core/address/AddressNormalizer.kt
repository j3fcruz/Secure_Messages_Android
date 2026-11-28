package com.patronhubdevs.securemessages.core.address

import com.patronhubdevs.securemessages.core.validation.InputLimits
import com.patronhubdevs.securemessages.core.validation.TextSafety

/** Turns raw sender strings into canonical [SenderAddress] values. Never throws. */
interface AddressNormalizer {
    fun normalize(raw: String?): SenderAddress
}

/**
 * Deterministic, dependency-free normalizer.
 *
 * Rules, in order:
 * 1. Blank, oversized or control/format-character input is Unresolvable.
 * 2. Input containing letters is an alphanumeric sender ID (ASCII, max 11 chars) or Unresolvable.
 * 3. Numeric input is a short code (3-6 digits), an international number (`+` or `00` prefix),
 *    or a national number interpreted in [region].
 * 4. If a number is valid under two *different* interpretations it is Unresolvable (AMBIGUOUS)
 *    rather than guessed, so a blacklist can never match the wrong person.
 */
class DefaultAddressNormalizer(private val region: RegionRules) : AddressNormalizer {

    override fun normalize(raw: String?): SenderAddress {
        // Bound the work before trim() copies the string: sender ids are tiny, anything huge is hostile.
        if (raw != null && raw.length > InputLimits.RAW_ADDRESS_MAX_LENGTH * 4) {
            return unresolvable(UnresolvableReason.TOO_LONG)
        }
        val input = raw?.trim().orEmpty()
        if (input.isEmpty()) return unresolvable(UnresolvableReason.EMPTY)
        if (input.length > InputLimits.RAW_ADDRESS_MAX_LENGTH) return unresolvable(UnresolvableReason.TOO_LONG)
        if (TextSafety.containsUnsafe(input)) return unresolvable(UnresolvableReason.ILLEGAL_CHARACTERS)
        return if (input.any { it.isLetter() }) normalizeAlphanumeric(input) else normalizeNumeric(input)
    }

    private fun normalizeAlphanumeric(input: String): SenderAddress {
        val collapsed = input.replace(MULTI_SPACE, " ")
        if (!ALPHANUMERIC.matches(collapsed)) return unresolvable(UnresolvableReason.ILLEGAL_CHARACTERS)
        if (collapsed.length > ALPHANUMERIC_MAX_LENGTH) return unresolvable(UnresolvableReason.INVALID_LENGTH)
        return SenderAddress.Alphanumeric(collapsed)
    }

    private fun normalizeNumeric(input: String): SenderAddress {
        var hasPlus = false
        val digits = StringBuilder()
        for ((index, c) in input.withIndex()) {
            when {
                c in '0'..'9' -> digits.append(c)
                c == '+' && index == 0 -> hasPlus = true
                c == ' ' || c == '-' || c == '.' || c == '(' || c == ')' -> Unit
                else -> return unresolvable(UnresolvableReason.ILLEGAL_CHARACTERS)
            }
        }
        val d = digits.toString()
        if (d.isEmpty()) return unresolvable(UnresolvableReason.INVALID_LENGTH)
        if (hasPlus) return fromInternational(d)
        if (d.startsWith("00")) return fromInternational(d.substring(2))
        return fromNational(d)
    }

    private fun fromInternational(d: String): SenderAddress {
        if (d.isEmpty() || d[0] == '0') return unresolvable(UnresolvableReason.MALFORMED_INTERNATIONAL)
        if (d.length !in E164_MIN_DIGITS..E164_MAX_DIGITS) return unresolvable(UnresolvableReason.INVALID_LENGTH)
        // Calling codes are prefix-free, so a "63..." number is unambiguously Philippine and can be validated.
        if (d.startsWith(region.callingCode) && !isValidNationalNumber(d.substring(region.callingCode.length))) {
            return unresolvable(UnresolvableReason.INVALID_LENGTH)
        }
        return SenderAddress.Phone("+$d")
    }

    private fun fromNational(d: String): SenderAddress {
        if (d.length in SHORT_CODE_LENGTHS) return SenderAddress.ShortCode(d)

        val trunk = region.trunkPrefix
        val nationalNumber = if (trunk != null && d.startsWith(trunk)) d.substring(trunk.length) else d
        val nationalCandidate: String? =
            if (isValidNationalNumber(nationalNumber)) "+" + region.callingCode + nationalNumber else null

        // Carriers often deliver numbers as "639171234567" (calling code, no plus sign).
        val internationalCandidate: String? =
            if (d.startsWith(region.callingCode) &&
                isValidNationalNumber(d.substring(region.callingCode.length))
            ) {
                "+$d"
            } else {
                null
            }

        return when {
            nationalCandidate != null && internationalCandidate != null && nationalCandidate != internationalCandidate ->
                unresolvable(UnresolvableReason.AMBIGUOUS)
            nationalCandidate != null -> SenderAddress.Phone(nationalCandidate)
            internationalCandidate != null -> SenderAddress.Phone(internationalCandidate)
            else -> unresolvable(UnresolvableReason.INVALID_LENGTH)
        }
    }

    private fun isValidNationalNumber(number: String): Boolean =
        number.length in region.nationalNumberLengths && number[0] != '0'

    private fun unresolvable(reason: UnresolvableReason): SenderAddress = SenderAddress.Unresolvable(reason)

    private companion object {
        const val E164_MIN_DIGITS = 8
        const val E164_MAX_DIGITS = 15
        const val ALPHANUMERIC_MAX_LENGTH = 11
        val SHORT_CODE_LENGTHS = 3..6
        val MULTI_SPACE = Regex(" {2,}")
        val ALPHANUMERIC = Regex("[A-Za-z0-9 ._&-]+")
    }
}
