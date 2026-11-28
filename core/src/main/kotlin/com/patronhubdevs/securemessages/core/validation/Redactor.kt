package com.patronhubdevs.securemessages.core.validation

import com.patronhubdevs.securemessages.core.address.SenderAddress

/**
 * Produces log-safe representations of sensitive identifiers. Anything that
 * reaches a log, crash report or analytics-like sink must go through here.
 * (The app has no analytics; this exists so debug logging cannot leak numbers.)
 */
object Redactor {

    private const val KEEP_PREFIX = 3
    private const val KEEP_SUFFIX = 2
    private const val MASK = '*'

    fun mask(value: String): String {
        if (value.length <= KEEP_PREFIX + KEEP_SUFFIX + 2) return MASK.toString().repeat(3)
        val hidden = value.length - KEEP_PREFIX - KEEP_SUFFIX
        return value.take(KEEP_PREFIX) + MASK.toString().repeat(hidden) + value.takeLast(KEEP_SUFFIX)
    }

    fun address(address: SenderAddress): String = when (address) {
        is SenderAddress.Phone -> mask(address.e164)
        is SenderAddress.ShortCode -> "short:" + address.digits
        is SenderAddress.Alphanumeric -> "alpha:" + address.id.take(1) + "***"
        is SenderAddress.Unresolvable -> "unresolvable:" + address.reason.name
    }
}
