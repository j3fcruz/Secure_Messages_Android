package com.patronhubdevs.securemessages.messaging

enum class TransportKind { SHARE_SHEET, CLIPBOARD, FILE_EXPORT, QR }

/** What a transport is asked to move. Always ciphertext or a public contact card: a transport never sees plaintext or keys. */
sealed interface Payload {
    val text: String
    /** An encrypted message token. */
    data class MessageToken(val messageId: String, override val text: String) : Payload
    /** The user's public contact card or rotation notice. */
    data class PublicIdentity(override val text: String) : Payload
}

sealed interface TransportOutcome {
    /** The payload left this app (share sheet opened, text copied, file written, QR shown and dismissed). NOT proof of delivery. */
    data object HandedOff : TransportOutcome
    /** The user backed out; nothing was sent. The message stays queued. */
    data object Cancelled : TransportOutcome
    data class Failed(val reason: String) : TransportOutcome
}

/**
 * A way to move an encrypted token to the other person. Implementations live in the app layer (they need an Activity).
 * They know nothing about keys or the cryptographic engine: the boundary is the [Payload].
 *
 * [exposure] is what a third party that carries or stores the payload can learn. It is shown to the user next to the action.
 */
interface Transport {
    val kind: TransportKind
    val label: String
    val exposure: String
    /** Must call [onResult] exactly once, possibly later (e.g. after a file dialog returns). */
    fun send(payload: Payload, onResult: (TransportOutcome) -> Unit)
}

/** The security boundary, stated once and reused by the UI and the documentation. */
object TransportDisclosure {
    const val SHORT = "Messages are encrypted before they leave the app, but the app you use to carry them (SMS, chat, e-mail, cloud drive) is outside this app's security boundary."
    const val METADATA = "That app and its provider can see who you sent the encrypted text to, when, and how large it is. They cannot read the message. They can delete, delay, duplicate or reorder it."
    const val NO_PROOF = "\"Handed off\" means the text left this app. It does not prove the other person received it; only a receipt carried in their reply does."
}

/**
 * Drives a queued message through a [Transport] and records the result. Every state change goes through [update], which the
 * app implements as an atomic read-modify-write on the vault; the engine stays free of storage and Android.
 */
class TransportDispatcher(
    private val messenger: Messenger,
    private val update: ((VaultState) -> VaultState) -> Unit,
) {
    fun dispatch(message: StoredMessage, transport: Transport) {
        val wire = message.wire ?: run {
            update { messenger.markFailed(it, message.id, transport.kind.name, "no ciphertext stored") }
            return
        }
        update { messenger.beginAttempt(it, message.id, transport.kind.name) }
        var done = false
        try {
            transport.send(Payload.MessageToken(message.id, wire)) { outcome ->
                if (done) return@send
                done = true
                when (outcome) {
                    TransportOutcome.HandedOff -> update { messenger.markHandedOff(it, message.id, transport.kind.name) }
                    TransportOutcome.Cancelled -> Unit
                    is TransportOutcome.Failed -> update { messenger.markFailed(it, message.id, transport.kind.name, outcome.reason) }
                }
            }
        } catch (e: Exception) {
            if (!done) {
                done = true
                update { messenger.markFailed(it, message.id, transport.kind.name, e.javaClass.simpleName) }
            }
        }
    }
}
