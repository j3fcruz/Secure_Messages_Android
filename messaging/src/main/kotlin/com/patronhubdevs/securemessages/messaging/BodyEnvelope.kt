package com.patronhubdevs.securemessages.messaging

import java.util.Base64

/** Removes characters that can make text render differently from what is stored (bidi overrides, controls, invisible format chars). */
object DisplayText {
    fun sanitize(input: String, maxChars: Int = 16_384): String {
        val sb = StringBuilder(minOf(input.length, maxChars))
        var i = 0
        val s = input.replace("\r\n", "\n")
        while (i < s.length && sb.length < maxChars) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            val keep = when {
                cp == '\n'.code || cp == '\t'.code -> true
                Character.isISOControl(cp) -> false
                cp == 0x200D -> true // zero-width joiner: needed by emoji sequences
                else -> when (Character.getType(cp)) {
                    Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt(),
                    Character.PRIVATE_USE.toInt(), Character.SURROGATE.toInt(), Character.UNASSIGNED.toInt() -> false
                    else -> true
                }
            }
            if (keep) sb.appendCodePoint(cp)
        }
        return sb.toString()
    }

    /** File names: no path separators, no control characters, bounded. Never trusted as a path. */
    fun fileName(raw: String): String {
        val cleaned = sanitize(raw, 200).replace('/', '_').replace('\\', '_').replace(':', '_').replace('\n', ' ').trim().trim('.')
        return cleaned.take(100).ifEmpty { "attachment" }
    }
}

/** What a message body carries once the optional envelope is parsed. */
class MessageContent(val text: String, val acks: List<String>, val attachment: AttachmentRef?)

/**
 * Optional structure INSIDE the encrypted message body. Plain text messages are sent as-is, so they are byte-for-byte
 * compatible with the original PHDMSG1 usage; only messages that carry receipts or an attachment use the envelope:
 *
 *   "PHDB1" RS acks(comma separated message ids) RS attachment(id US key US sha256 US size US mime US base64url(name)) RS text
 *
 * An old client would show the raw envelope text; this app is the only client, so that is accepted.
 * Everything parsed from the envelope is untrusted and strictly validated.
 */
object BodyEnvelope {
    const val MAGIC = "PHDB1\u001E"
    private const val RS = '\u001E'
    private const val US = '\u001F'
    private const val MAX_ACKS = 64
    private val MIME = Regex("[a-z0-9][a-z0-9.+-]{0,40}/[a-z0-9][a-z0-9.+-]{0,60}")
    private val HEX32 = Regex("[0-9a-f]{32}")
    private val HEX64 = Regex("[0-9a-f]{64}")

    fun encode(text: String, acks: List<String> = emptyList(), attachment: AttachmentRef? = null): String {
        if (acks.isEmpty() && attachment == null && !text.startsWith(MAGIC)) return text
        val a = acks.take(MAX_ACKS).joinToString(",")
        val att = attachment?.let {
            listOf(it.id, it.keyHex, it.sha256Hex, it.size.toString(), it.mime, Base64.getUrlEncoder().withoutPadding().encodeToString(it.name.toByteArray(Charsets.UTF_8)))
                .joinToString(US.toString())
        } ?: ""
        return MAGIC + a + RS + att + RS + text
    }

    fun decode(body: String): MessageContent {
        if (!body.startsWith(MAGIC)) return MessageContent(DisplayText.sanitize(body), emptyList(), null)
        val parts = body.substring(MAGIC.length).split(RS, limit = 3)
        if (parts.size != 3) return MessageContent(DisplayText.sanitize(body), emptyList(), null)
        val acks = if (parts[0].isEmpty()) emptyList() else parts[0].split(',').take(MAX_ACKS).filter { HEX32.matches(it) }
        return MessageContent(DisplayText.sanitize(parts[2]), acks, parseAttachment(parts[1]))
    }

    private fun parseAttachment(field: String): AttachmentRef? {
        if (field.isEmpty()) return null
        val f = field.split(US)
        if (f.size != 6) return null
        val (id, key, sha, sizeText, mime, nameB64) = f
        if (!HEX32.matches(id) || !HEX64.matches(key) || !HEX64.matches(sha) || !MIME.matches(mime)) return null
        val size = sizeText.toLongOrNull()?.takeIf { it in 1..Limits.MAX_ATTACHMENT_BYTES } ?: return null
        val name = try {
            String(Base64.getUrlDecoder().decode(nameB64), Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return AttachmentRef(id, key, sha, size, DisplayText.fileName(name), mime, available = false)
    }

    private operator fun <T> List<T>.component6(): T = this[5]
}
