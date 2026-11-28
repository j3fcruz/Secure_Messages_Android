package com.patronhubdevs.securemessages.core.address

/**
 * Minimal numbering-plan rules for one region. This is intentionally small and
 * conservative; it is NOT a replacement for a full numbering-plan library.
 * Anything it cannot classify with confidence becomes Unresolvable, which fails
 * safe (it never blocks).
 */
data class RegionRules(
    val isoCode: String,
    val callingCode: String,
    /** National trunk prefix (the leading "0" in 0917...), or null if the region has none. */
    val trunkPrefix: String?,
    /** Valid lengths of the national significant number (without trunk prefix or calling code). */
    val nationalNumberLengths: IntRange,
) {
    init {
        require(isoCode.length == 2) { "isoCode must be 2 letters" }
        require(callingCode.length in 1..3 && callingCode.all { it in '0'..'9' } && callingCode[0] != '0') {
            "invalid calling code"
        }
        require(trunkPrefix == null || (trunkPrefix.isNotEmpty() && trunkPrefix.all { it in '0'..'9' })) {
            "invalid trunk prefix"
        }
        // A minimum of 7 guarantees national numbers can never collide with 3-6 digit short codes.
        require(nationalNumberLengths.first >= MIN_NATIONAL_LENGTH && nationalNumberLengths.last <= MAX_NATIONAL_LENGTH) {
            "national number lengths out of supported bounds"
        }
    }

    companion object {
        const val MIN_NATIONAL_LENGTH = 7
        const val MAX_NATIONAL_LENGTH = 12

        val PH = RegionRules("PH", "63", "0", 8..10)
        val US = RegionRules("US", "1", "1", 10..10)
        val CA = RegionRules("CA", "1", "1", 10..10)
        val GB = RegionRules("GB", "44", "0", 9..10)
        val AU = RegionRules("AU", "61", "0", 9..9)
        val SG = RegionRules("SG", "65", null, 8..8)
        val IN = RegionRules("IN", "91", "0", 10..10)

        val supported: List<RegionRules> = listOf(PH, US, CA, GB, AU, SG, IN)

        fun byIsoCode(isoCode: String?): RegionRules? =
            supported.firstOrNull { it.isoCode.equals(isoCode, ignoreCase = true) }
    }
}
