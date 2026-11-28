package com.patronhubdevs.securemessages.messaging

import java.security.MessageDigest

/**
 * Splits a text token into QR-sized parts and puts them back together, in any order.
 * Small tokens (contact cards, short messages) are shown as ONE plain QR with the unchanged token text, so a normal QR
 * scanner or a paste produces the same result. Larger ones become `PHDQ1:<setId>:<index>:<total>:<slice>` parts.
 */
object QrChunks {
    const val PREFIX = "PHDQ1:"
    const val SINGLE_LIMIT = 700
    const val SLICE_CHARS = 450
    const val MAX_PARTS = 40
    private val PART = Regex("PHDQ1:([0-9a-f]{8}):(\\d{1,2}):(\\d{1,2}):([A-Za-z0-9_:\\-]{1,600})")

    private fun setId(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).copyOf(4).toHex()

    fun split(text: String, sliceChars: Int = SLICE_CHARS): List<String> {
        if (text.length <= SINGLE_LIMIT) return listOf(text)
        val slices = text.chunked(sliceChars)
        require(slices.size <= MAX_PARTS) { "too large for QR transfer" }
        val id = setId(text)
        return slices.mapIndexed { i, s -> "$PREFIX$id:$i:${slices.size}:$s" }
    }

    fun isPart(text: String): Boolean = text.startsWith(PREFIX)

    sealed interface Progress {
        data class Partial(val received: Int, val total: Int) : Progress
        data class Complete(val text: String) : Progress
        data object Invalid : Progress
        data object Mismatch : Progress
    }

    /** Collects parts of ONE transfer. Parts of a different set, or a corrupt reassembly, are rejected. */
    class Assembler {
        private var id: String? = null
        private var total = 0
        private val parts = HashMap<Int, String>()

        fun add(text: String): Progress {
            val m = PART.matchEntire(text.trim()) ?: return Progress.Invalid
            val setId = m.groupValues[1]
            val index = m.groupValues[2].toInt()
            val count = m.groupValues[3].toInt()
            if (count !in 2..MAX_PARTS || index >= count) return Progress.Invalid
            if (id == null) { id = setId; total = count }
            else if (id != setId || total != count) return Progress.Mismatch
            parts[index] = m.groupValues[4]
            if (parts.size < total) return Progress.Partial(parts.size, total)
            val joined = (0 until total).joinToString("") { parts[it]!! }
            if (setId(joined) != id) { reset(); return Progress.Mismatch }
            reset()
            return Progress.Complete(joined)
        }

        fun reset() { id = null; total = 0; parts.clear() }
    }
}
