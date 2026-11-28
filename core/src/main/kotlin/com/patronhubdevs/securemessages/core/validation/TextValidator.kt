package com.patronhubdevs.securemessages.core.validation

import com.patronhubdevs.securemessages.core.common.CoreResult
import java.text.Normalizer

enum class TextError { TOO_LONG, UNSAFE_CHARACTERS }

object InputLimits {
    const val LABEL_MAX_LENGTH = 64
    const val NOTE_MAX_LENGTH = 500
    const val RAW_ADDRESS_MAX_LENGTH = 64
}

/**
 * Validates and canonicalises free-text fields (labels, notes). Output is
 * NFC-normalised and trimmed. A null input is treated as an empty optional field.
 */
object TextValidator {

    private val WHITESPACE_RUN = Regex("\\s+")

    fun label(raw: String?): CoreResult<String, TextError> =
        clean(raw, InputLimits.LABEL_MAX_LENGTH, allowNewlines = false)

    fun note(raw: String?): CoreResult<String, TextError> =
        clean(raw, InputLimits.NOTE_MAX_LENGTH, allowNewlines = true)

    private fun clean(raw: String?, maxLength: Int, allowNewlines: Boolean): CoreResult<String, TextError> {
        val input = raw ?: return CoreResult.Ok("")
        // Cheap guard so that normalisation never runs on attacker-sized input.
        if (input.length > maxLength * 4) return CoreResult.Err(TextError.TOO_LONG)

        var text = Normalizer.normalize(input, Normalizer.Form.NFC)
        if (allowNewlines) text = text.replace("\r\n", "\n")
        text = text.trim()

        if (TextSafety.containsUnsafe(text, allowNewline = allowNewlines)) {
            return CoreResult.Err(TextError.UNSAFE_CHARACTERS)
        }
        if (!allowNewlines) text = text.replace(WHITESPACE_RUN, " ")
        if (text.length > maxLength) return CoreResult.Err(TextError.TOO_LONG)
        return CoreResult.Ok(text)
    }
}
