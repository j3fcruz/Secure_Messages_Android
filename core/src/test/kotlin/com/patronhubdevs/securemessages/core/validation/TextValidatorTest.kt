package com.patronhubdevs.securemessages.core.validation

import com.patronhubdevs.securemessages.core.common.CoreResult
import com.patronhubdevs.securemessages.core.unwrap
import com.patronhubdevs.securemessages.core.unwrapErr
import kotlin.test.Test
import kotlin.test.assertEquals

class TextValidatorTest {

    @Test
    fun `label is trimmed and whitespace collapsed`() {
        assertEquals("a b", TextValidator.label("  a   b  ").unwrap())
    }

    @Test
    fun `null optional fields become empty`() {
        assertEquals("", TextValidator.label(null).unwrap())
        assertEquals("", TextValidator.note(null).unwrap())
    }

    @Test
    fun `label length boundary`() {
        assertEquals(64, TextValidator.label("a".repeat(64)).unwrap().length)
        assertEquals(TextError.TOO_LONG, TextValidator.label("a".repeat(65)).unwrapErr())
        assertEquals(TextError.TOO_LONG, TextValidator.label("a".repeat(10_000)).unwrapErr())
    }

    @Test
    fun `note length boundary`() {
        assertEquals(500, TextValidator.note("a".repeat(500)).unwrap().length)
        assertEquals(TextError.TOO_LONG, TextValidator.note("a".repeat(501)).unwrapErr())
    }

    @Test
    fun `labels are normalized to NFC`() {
        assertEquals("Jos\u00E9", TextValidator.label("Jose\u0301").unwrap())
    }

    @Test
    fun `emoji are allowed in labels`() {
        val result = TextValidator.label("Mom \uD83D\uDE00")
        assertEquals("Mom \uD83D\uDE00", result.unwrap())
    }

    @Test
    fun `bidi override and zero width space are rejected`() {
        assertEquals(TextError.UNSAFE_CHARACTERS, TextValidator.label("\u202Eevil").unwrapErr())
        assertEquals(TextError.UNSAFE_CHARACTERS, TextValidator.label("a\u200Bb").unwrapErr())
        assertEquals(TextError.UNSAFE_CHARACTERS, TextValidator.note("a\u202Ab").unwrapErr())
    }

    @Test
    fun `control characters are rejected and labels may not contain newlines`() {
        assertEquals(TextError.UNSAFE_CHARACTERS, TextValidator.label("a\nb").unwrapErr())
        assertEquals(TextError.UNSAFE_CHARACTERS, TextValidator.label("a\tb").unwrapErr())
        assertEquals(TextError.UNSAFE_CHARACTERS, TextValidator.note("a\u0007b").unwrapErr())
    }

    @Test
    fun `lone surrogates are rejected`() {
        assertEquals(TextError.UNSAFE_CHARACTERS, TextValidator.label("a\uD800b").unwrapErr())
    }

    @Test
    fun `notes keep newlines and normalize CRLF`() {
        assertEquals("line1\nline2", TextValidator.note("line1\r\nline2").unwrap())
    }

    @Test
    fun `whitespace only input becomes empty`() {
        assertEquals(CoreResult.Ok(""), TextValidator.label("    "))
    }
}
