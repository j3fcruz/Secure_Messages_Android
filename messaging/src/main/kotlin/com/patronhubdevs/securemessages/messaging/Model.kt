package com.patronhubdevs.securemessages.messaging

/** Hard limits shared by the engine and the codec (all bounded so a damaged or hostile vault/backup cannot exhaust memory). */
object Limits {
    const val MAX_CONTACTS = 5_000
    const val MAX_MESSAGES = 100_000
    const val MAX_SEEN = 50_000
    const val MAX_UNKNOWN_REQUESTS = 30
    const val MAX_BLOCKED = 2_000
    const val MAX_CLEANUP_LOG = 30
    const val MAX_RETIRED_KEYS = 8
    const val DAY_MILLIS = 86_400_000L
    /** A contact's pre-rotation key is still accepted for incoming messages for this long (messages already in transit). */
    const val RETIRED_KEY_GRACE_MILLIS = 30 * DAY_MILLIS
    /** My own pre-rotation private key is kept (to open messages already in transit) for this long, then destroyed. */
    const val RETIRED_IDENTITY_GRACE_MILLIS = 90 * DAY_MILLIS
    /** Tolerance when comparing a sender-claimed timestamp with the replay floor (senders' clocks are untrusted). */
    const val REPLAY_SKEW_MILLIS = DAY_MILLIS
    const val MAX_ATTACHMENT_BYTES = 8 * 1024 * 1024
}

/** PENDING = a message request (known key, not yet allowed). APPROVED = on the whitelist. Neither implies "verified". */
enum class Trust { PENDING, APPROVED }

/** What the user may truthfully be told about a contact's cryptographic identity. */
enum class Assurance {
    /** The user compared fingerprints out-of-band and confirmed them. */
    VERIFIED,
    /** Messages are encrypted to the key we hold, but nobody has confirmed that key belongs to the person. */
    UNVERIFIED,
    /** The contact rotated to a new key (signed by the old one); the new key has not been verified yet. */
    KEY_CHANGED,
}

/** A key the contact used before a signed rotation. Accepted for incoming messages only during the grace window. */
class RetiredKey(val card: ContactCard, val retiredAtMillis: Long)

/**
 * A peer. [id] is a stable local identifier (it equals the first fingerprint for contacts created by this app and never
 * changes, so conversations survive a key rotation). Names and numbers are labels only: identity is the key.
 *
 * @property retentionMillis per-conversation auto-delete: null = inherit global, 0 = keep forever, else duration in ms.
 */
data class Contact(
    val card: ContactCard,
    val addedAtMillis: Long,
    val verified: Boolean,
    val trust: Trust = Trust.APPROVED,
    val id: String = card.fingerprint.hex,
    val verifiedAtMillis: Long? = null,
    val keyChangedAtMillis: Long? = null,
    val retiredKeys: List<RetiredKey> = emptyList(),
    val vaulted: Boolean = false,
    val retentionMillis: Long? = null,
    val nameClash: Boolean = false,
) {
    val name: String get() = card.name
    val fingerprint: Fingerprint get() = card.fingerprint
    val assurance: Assurance
        get() = when {
            verified -> Assurance.VERIFIED
            keyChangedAtMillis != null -> Assurance.KEY_CHANGED
            else -> Assurance.UNVERIFIED
        }
}

enum class Delivery {
    /** Encrypted and signed, waiting for the user to hand it to a transport. */
    QUEUED,
    /** Handed to a transport (share sheet, clipboard, file, QR). This does NOT prove the recipient received it. */
    HANDED_OFF,
    /** The recipient's signed receipt (carried inside one of their messages) names this message. */
    DELIVERED,
    /** A transport reported failure. Retry is always possible. */
    FAILED,
    /** Incoming message. */
    RECEIVED,
}

/** Reference to an attachment. The attachment bytes live in a separate encrypted blob; this key opens only that blob. */
data class AttachmentRef(
    val id: String,
    val keyHex: String,
    val sha256Hex: String,
    val size: Long,
    val name: String,
    val mime: String,
    /** Incoming only: false until the encrypted blob has been imported and verified. */
    val available: Boolean = true,
)

/**
 * A message in a thread. [wire] keeps the ciphertext token of outgoing messages so they can be re-shared or retried.
 * [timestampMillis] is the LOCAL time (send time, or receive time: sender clocks are untrusted). [sentAtMillis] is what the
 * sender claimed (shown only as information).
 */
data class StoredMessage(
    val id: String,
    val contactId: String,
    val outgoing: Boolean,
    val timestampMillis: Long,
    val body: String,
    val wire: String?,
    val delivery: Delivery = if (outgoing) Delivery.QUEUED else Delivery.RECEIVED,
    val read: Boolean = outgoing,
    val sentAtMillis: Long = timestampMillis,
    val attempts: Int = 0,
    val lastAttemptMillis: Long = 0,
    val lastTransport: String? = null,
    val lastError: String? = null,
    val attachment: AttachmentRef? = null,
    /** Incoming: a receipt for this message has not been sent back yet (it rides on the next message to the sender). */
    val receiptPending: Boolean = false,
    /** Outgoing hidden message that only carries receipts. Never shown in the thread. */
    val hidden: Boolean = false,
)

class SeenId(val id: String, val receivedAtMillis: Long)

enum class BlockReason { USER, DUPLICATE_OR_SUSPICIOUS, REQUEST_DECLINED }

/** Blocked sender. Matched by the 8-byte key id every envelope carries, so blocked messages are rejected BEFORE any decryption. */
data class BlockEntry(
    val keyIdHex: String,
    val fingerprintHex: String?,
    val name: String?,
    val blockedAtMillis: Long,
    val reason: BlockReason,
    val rejectedCount: Int = 0,
    val lastRejectedAtMillis: Long = 0,
)

/** A message from a sender whose card we do not have: kept encrypted (never opened) until the user imports that sender's card. */
data class UnknownRequest(val keyIdHex: String, val wire: String, val receivedAtMillis: Long)

/** Monotonic security counters. They count events only, never content. */
data class Counters(
    val replays: Int = 0,
    val tampered: Int = 0,
    val blocked: Int = 0,
    val wrongRecipient: Int = 0,
    val unknownSender: Int = 0,
)

/** One reading of both clocks, persisted so the next cleanup can detect that the device clock was moved. */
data class ClockAnchor(val wallMillis: Long, val monotonicMillis: Long, val bootId: String)

enum class CleanupOutcome { DELETED, NOTHING_TO_DELETE, SKIPPED_CLOCK, HELD_FOR_CONFIRMATION }

/** Cleanup history row: counts only, never content. [clockCheck] is the name of a core ClockCheck. */
data class CleanupEntry(val atMillis: Long, val outcome: CleanupOutcome, val deletedMessages: Int, val deletedAttachments: Int, val clockCheck: String)

class RetiredIdentity(val identity: Identity, val retiredAtMillis: Long)

/** Everything the app persists (always inside one AEAD-encrypted blob; see app/storage). */
data class VaultState(
    val identity: Identity? = null,
    val contacts: List<Contact> = emptyList(),
    val messages: List<StoredMessage> = emptyList(),
    val seen: List<SeenId> = emptyList(),
    /** Anything claimed to be sent before this instant (minus a skew) cannot be a first delivery: its id may have been evicted. */
    val replayFloorMillis: Long = 0,
    val retiredIdentities: List<RetiredIdentity> = emptyList(),
    val blocked: List<BlockEntry> = emptyList(),
    val unknownRequests: List<UnknownRequest> = emptyList(),
    /** 0 = keep forever. */
    val autoDeleteMillis: Long = 0,
    /** Retention for conversations in the private vault. 0 = keep forever. */
    val vaultRetentionMillis: Long = 0,
    val deleteUnread: Boolean = false,
    val sendReceipts: Boolean = true,
    val clockAnchor: ClockAnchor? = null,
    /** Name of the core ClockCheck that paused deletion until the user confirms; null = not paused. */
    val clockHold: String? = null,
    val cleanupLog: List<CleanupEntry> = emptyList(),
    val counters: Counters = Counters(),
) {
    val seenIds: List<String> get() = seen.map { it.id }
    val autoDeleteDays: Int get() = (autoDeleteMillis / Limits.DAY_MILLIS).toInt()

    fun contact(id: String): Contact? = contacts.firstOrNull { it.id == id }
    fun thread(contactId: String): List<StoredMessage> =
        messages.filter { it.contactId == contactId && !it.hidden }.sortedBy { it.timestampMillis }
    fun unread(contactId: String): Int = messages.count { it.contactId == contactId && !it.outgoing && !it.read }
}
