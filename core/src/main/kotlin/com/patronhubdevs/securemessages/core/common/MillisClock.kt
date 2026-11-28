package com.patronhubdevs.securemessages.core.common

/**
 * Injectable time source in epoch milliseconds (wall clock) or any monotonic
 * millisecond counter, depending on what the caller wires in. Keeping time
 * injectable makes every time-dependent rule deterministic under test.
 */
fun interface MillisClock {
    fun nowMillis(): Long
}

object SystemMillisClock : MillisClock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}
