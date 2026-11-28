package com.patronhubdevs.securemessages.core.validation

/**
 * Detects characters that must never appear in user-visible identifiers or labels:
 * control characters, invisible formatting characters (bidi overrides, zero-width
 * characters, BOM), line/paragraph separators, private-use, unassigned and lone
 * surrogate code points.
 *
 * Bidi overrides (for example U+202E) can make a label render differently from
 * its stored value, so they are rejected outright. U+200D (zero-width joiner) is
 * allowed because emoji sequences depend on it.
 */
internal object TextSafety {

    fun isUnsafe(codePoint: Int): Boolean {
        if (Character.isISOControl(codePoint)) return true
        if (codePoint == ZERO_WIDTH_JOINER) return false
        return when (Character.getType(codePoint)) {
            Character.FORMAT.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            Character.PRIVATE_USE.toInt(),
            Character.SURROGATE.toInt(),
            Character.UNASSIGNED.toInt(),
            -> true
            else -> false
        }
    }

    fun containsUnsafe(text: CharSequence, allowNewline: Boolean = false): Boolean {
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            val newlineAllowed = allowNewline && codePoint == '\n'.code
            if (!newlineAllowed && isUnsafe(codePoint)) return true
            index += Character.charCount(codePoint)
        }
        return false
    }

    private const val ZERO_WIDTH_JOINER = 0x200D
}
