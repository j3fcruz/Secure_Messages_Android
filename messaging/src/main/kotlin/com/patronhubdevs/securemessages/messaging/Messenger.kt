package com.patronhubdevs.securemessages.messaging

import java.text.Normalizer

sealed interface AddContactResult {
    /** [sameNameAs] is set when another contact already uses a look-alike display name: warn about impersonation. [released] = held messages opened by this card. */
    data class Added(val contact: Contact, val sameNameAs: Contact?, val released: Int = 0) : AddContactResult
    data class AlreadyKnown(val contact: Contact) : AddContactResult
    data object OwnCard : AddContactResult
    data class Invalid(val error: CardError) : AddContactResult
    data object NoIdentity : AddContactResult
    /** The identity is on the blacklist: its card is refused until the user unblocks it. */
    data class Blocked(val entry: BlockEntry) : AddContactResult
}

sealed interface ComposeResult {
    data class Ok(val message: StoredMessage) : ComposeResult
    data object EmptyBody : ComposeResult
    data object TooLong : ComposeResult
    data object UnknownContact : ComposeResult
    data object NoIdentity : ComposeResult
}

sealed interface ReceiveResult {
    /** [isRequest]: the sender is a known key that has not been approved yet (shown under Message requests). */
    data class Received(val message: StoredMessage, val contact: Contact, val isRequest: Boolean = false) : ReceiveResult
    data class Duplicate(val contact: Contact) : ReceiveResult
    data class Failed(val error: OpenError) : ReceiveResult
    /** Rejected before decryption: the sender key id is blacklisted. Nothing but a counter is kept. */
    data class Blocked(val keyIdHex: String) : ReceiveResult
    /** Addressed to me, but the sender's card is unknown: the encrypted token is held (unopened) until that card is imported. */
    data class NeedsCard(val keyIdHex: String) : ReceiveResult
    /** A message that only carried delivery receipts. */
    data class ReceiptsOnly(val contact: Contact, val delivered: Int) : ReceiveResult
    /** Claimed to be sent before the replay window: it cannot be proven to be a first delivery. */
    data class Stale(val contact: Contact) : ReceiveResult
    data object NoIdentity : ReceiveResult
}

/** Result of [Messenger.ingest]: anything that arrives from outside (share sheet, clipboard, file, QR). */
sealed interface IngestResult {
    data class Card(val result: AddContactResult) : IngestResult
    data class Message(val result: ReceiveResult) : IngestResult
    data class Rotation(val result: RotationResult) : IngestResult
    data object Unrecognized : IngestResult
}

/**
 * Application logic over an immutable [VaultState]. Every operation returns the new state plus a typed result; nothing here
 * touches disk, the network or Android, so the whole flow is unit-testable on the JVM.
 *
 * Incoming precedence (see [receive]): 1. explicit blacklist, 2. wrong recipient, 3. unknown sender (held, unopened),
 * 4. signature/decryption, 5. replay, 6. whitelist (APPROVED) vs message request (PENDING). Verification is separate and
 * is only ever set by an explicit user action.
 */
class Messenger(internal val clock: () -> Long = System::currentTimeMillis) {

    // ---- identity ---------------------------------------------------------------------------------------------------

    fun createIdentity(state: VaultState, displayName: String): VaultState {
        check(state.identity == null) { "identity already exists" }
        return state.copy(identity = Identity.generate(displayName, clock()))
    }

    fun myCard(state: VaultState): String? = state.identity?.let { ContactCards.encode(it) }

    /**
     * Replaces my identity with a fresh key pair. The old private keys are kept only for [Limits.RETIRED_IDENTITY_GRACE_MILLIS]
     * so messages already in transit can still be opened, then destroyed. Returns the signed rotation notice to send to contacts.
     */
    fun rotateIdentity(state: VaultState, newName: String? = null): Pair<VaultState, String> {
        val old = state.identity ?: error("no identity")
        val fresh = Identity.generate(newName ?: old.displayName, clock())
        val retired = (state.retiredIdentities + RetiredIdentity(old, clock())).takeLast(Limits.MAX_RETIRED_KEYS)
        val next = state.copy(identity = fresh, retiredIdentities = retired)
        return next to RotationNotice.create(old, fresh, clock())
    }

    /** The rotation notice for my latest rotation (re-sendable while the retired key still exists). */
    fun rotationNotice(state: VaultState): String? {
        val cur = state.identity ?: return null
        val last = state.retiredIdentities.lastOrNull() ?: return null
        return RotationNotice.create(last.identity, cur, clock())
    }

    // ---- contacts ---------------------------------------------------------------------------------------------------

    /**
     * Adds the contact card found in [text]. [approve] = true when the user deliberately added it (typed/pasted/scanned in person);
     * false when it arrived unsolicited (share sheet): it then waits under Message requests.
     */
    fun addContact(state: VaultState, text: String, approve: Boolean = true): Pair<VaultState, AddContactResult> {
        val me = state.identity ?: return state to AddContactResult.NoIdentity
        val card = when (val d = ContactCards.decode(text)) {
            is Decoded.Ok -> d.value
            is Decoded.Err -> return state to AddContactResult.Invalid(d.error)
        }
        if (card.fingerprint == me.fingerprint) return state to AddContactResult.OwnCard
        blockFor(state, card.fingerprint.keyId.toHex())?.let { return state to AddContactResult.Blocked(it) }
        findByKey(state, card.fingerprint)?.let { existing ->
            // A card for a key we already hold may upgrade a request to an approved contact only if the user asked for that.
            if (approve && existing.trust == Trust.PENDING) return approve(state, existing.id) to AddContactResult.AlreadyKnown(existing.copy(trust = Trust.APPROVED))
            return state to AddContactResult.AlreadyKnown(existing)
        }
        if (state.contacts.size >= Limits.MAX_CONTACTS) return state to AddContactResult.Invalid(CardError.FORMAT)
        val clash = state.contacts.firstOrNull { sameLabel(it.name, card.name) }
        val contact = Contact(card, clock(), verified = false, trust = if (approve) Trust.APPROVED else Trust.PENDING, nameClash = clash != null)
        var next = state.copy(contacts = state.contacts + contact)
        // Release messages that arrived before this card did.
        var released = 0
        for (u in state.unknownRequests.filter { it.keyIdHex == card.fingerprint.keyId.toHex() }) {
            next = next.copy(unknownRequests = next.unknownRequests - u)
            val (n2, r) = receive(next, u.wire)
            next = n2
            if (r is ReceiveResult.Received) released++
        }
        return next to AddContactResult.Added(next.contact(contact.id) ?: contact, clash, released)
    }

    private fun sameLabel(a: String, b: String): Boolean {
        fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().filter { it.isLetterOrDigit() }
        return norm(a) == norm(b)
    }

    /** The contact whose CURRENT key is [fp]. */
    private fun findByKey(state: VaultState, fp: Fingerprint): Contact? = state.contacts.firstOrNull { it.card.fingerprint == fp }

    fun approve(state: VaultState, contactId: String): VaultState = updateContact(state, contactId) { it.copy(trust = Trust.APPROVED) }

    /** Removes a contact from the whitelist: its messages go back to Message requests. Does not block. */
    fun revoke(state: VaultState, contactId: String): VaultState = updateContact(state, contactId) { it.copy(trust = Trust.PENDING) }

    /**
     * The ONLY way a contact becomes VERIFIED besides [verifyWithCode]: an explicit user confirmation that the fingerprints
     * match out-of-band. Display names and phone numbers are never evidence.
     */
    fun setVerified(state: VaultState, contactId: String, verified: Boolean): VaultState =
        updateContact(state, contactId) { it.copy(verified = verified, verifiedAtMillis = if (verified) clock() else null) }

    /** Marks the contact verified if the scanned/pasted code equals its fingerprint. */
    fun verifyWithCode(state: VaultState, contactId: String, scanned: String): Pair<VaultState, Boolean> {
        val c = state.contact(contactId) ?: return state to false
        return if (VerificationCode.matches(c.fingerprint, scanned)) setVerified(state, contactId, true) to true else state to false
    }

    private fun updateContact(state: VaultState, id: String, f: (Contact) -> Contact): VaultState {
        if (state.contact(id) == null) return state
        return state.copy(contacts = state.contacts.map { if (it.id == id) f(it) else it })
    }

    // ---- blacklist --------------------------------------------------------------------------------------------------

    private fun blockFor(state: VaultState, keyIdHex: String): BlockEntry? = state.blocked.firstOrNull { it.keyIdHex == keyIdHex }

    /** Blocks every key a contact has ever used, removes the contact and (optionally) its messages. */
    fun block(state: VaultState, contactId: String, reason: BlockReason = BlockReason.USER, deleteMessages: Boolean = true): VaultState {
        val c = state.contact(contactId) ?: return state
        val keys = listOf(c.card) + c.retiredKeys.map { it.card }
        var next = state
        for (card in keys) next = addBlock(next, card.fingerprint.keyId.toHex(), card.fingerprint.hex, c.name, reason)
        return next.copy(
            contacts = next.contacts.filterNot { it.id == contactId },
            messages = if (deleteMessages) next.messages.filterNot { it.contactId == contactId } else next.messages,
        )
    }

    /** Blocks a sender we hold no card for (a held request, or a spoofing attempt). */
    fun blockKeyId(state: VaultState, keyIdHex: String, name: String? = null, reason: BlockReason = BlockReason.USER): VaultState {
        if (keyIdHex.length != 16) return state
        return addBlock(state, keyIdHex, null, name, reason).copy(unknownRequests = state.unknownRequests.filterNot { it.keyIdHex == keyIdHex })
    }

    private fun addBlock(state: VaultState, keyIdHex: String, fpHex: String?, name: String?, reason: BlockReason): VaultState {
        if (blockFor(state, keyIdHex) != null || state.blocked.size >= Limits.MAX_BLOCKED) return state
        return state.copy(blocked = state.blocked + BlockEntry(keyIdHex, fpHex, name?.take(NameRules.MAX_LENGTH), clock(), reason))
    }

    fun unblock(state: VaultState, keyIdHex: String): VaultState = state.copy(blocked = state.blocked.filterNot { it.keyIdHex == keyIdHex })

    /** Declines a message request: the contact and its messages are removed, optionally blocking the identity. */
    fun declineRequest(state: VaultState, contactId: String, block: Boolean): VaultState =
        if (block) block(state, contactId, BlockReason.REQUEST_DECLINED, deleteMessages = true) else deleteContact(state, contactId)

    fun dismissUnknown(state: VaultState, keyIdHex: String, block: Boolean): VaultState =
        if (block) blockKeyId(state, keyIdHex, null, BlockReason.REQUEST_DECLINED)
        else state.copy(unknownRequests = state.unknownRequests.filterNot { it.keyIdHex == keyIdHex })

    // ---- sending ----------------------------------------------------------------------------------------------------

    /** Encrypts + signs a message to [contactId]. Receipts for messages I received ride along (when enabled). The new message is QUEUED. */
    fun compose(state: VaultState, contactId: String, body: String, attachment: AttachmentRef? = null): Pair<VaultState, ComposeResult> =
        seal(state, contactId, body.trim(), attachment, hidden = false)

    /** A hidden message that only carries receipts (used when there is nothing else to send). Null result = no receipts pending. */
    fun composeReceipts(state: VaultState, contactId: String): Pair<VaultState, ComposeResult> {
        if (receiptsPending(state, contactId).isEmpty()) return state to ComposeResult.EmptyBody
        return seal(state, contactId, "", null, hidden = true)
    }

    fun receiptsPending(state: VaultState, contactId: String): List<String> =
        if (!state.sendReceipts) emptyList()
        else state.messages.filter { it.contactId == contactId && !it.outgoing && it.receiptPending }.map { it.id }.take(64)

    private fun seal(state: VaultState, contactId: String, text: String, attachment: AttachmentRef?, hidden: Boolean): Pair<VaultState, ComposeResult> {
        val me = state.identity ?: return state to ComposeResult.NoIdentity
        val contact = state.contact(contactId) ?: return state to ComposeResult.UnknownContact
        val acks = receiptsPending(state, contactId)
        if (text.isEmpty() && attachment == null && acks.isEmpty()) return state to ComposeResult.EmptyBody
        val payload = BodyEnvelope.encode(text, acks, attachment)
        if (payload.toByteArray(Charsets.UTF_8).size > MessageCrypto.MAX_BODY_BYTES) return state to ComposeResult.TooLong
        val id = MessageCrypto.newMessageId()
        val now = clock()
        val wire = MessageCrypto.seal(me, contact.card, payload, id, now)
        val message = StoredMessage(
            id.toHex(), contactId, outgoing = true, timestampMillis = now, body = text, wire = wire, delivery = Delivery.QUEUED,
            read = true, attachment = attachment?.copy(available = true), hidden = hidden,
        )
        val acked = acks.toSet()
        val messages = state.messages.map { if (it.id in acked) it.copy(receiptPending = false) else it } + message
        return state.copy(messages = messages) to ComposeResult.Ok(message)
    }

    // ---- transport state --------------------------------------------------------------------------------------------

    /** Outgoing messages that still need to be handed to a transport (never handed off, or failed). */
    fun outbox(state: VaultState): List<StoredMessage> =
        state.messages.filter { it.outgoing && (it.delivery == Delivery.QUEUED || it.delivery == Delivery.FAILED) }.sortedBy { it.timestampMillis }

    fun beginAttempt(state: VaultState, messageId: String, transportId: String): VaultState = updateMessage(state, messageId) {
        if (it.delivery == Delivery.DELIVERED) it
        else it.copy(attempts = it.attempts + 1, lastAttemptMillis = clock(), lastTransport = transportId, delivery = Delivery.QUEUED, lastError = null)
    }

    fun markHandedOff(state: VaultState, messageId: String, transportId: String): VaultState = updateMessage(state, messageId) {
        if (it.delivery == Delivery.DELIVERED) it else it.copy(delivery = Delivery.HANDED_OFF, lastTransport = transportId, lastError = null)
    }

    fun markFailed(state: VaultState, messageId: String, transportId: String, reason: String): VaultState = updateMessage(state, messageId) {
        if (it.delivery == Delivery.DELIVERED) it else it.copy(delivery = Delivery.FAILED, lastTransport = transportId, lastError = reason.take(120))
    }

    /** Puts a failed message back into the queue. The stored ciphertext is reused: nothing is re-encrypted. */
    fun retry(state: VaultState, messageId: String): VaultState = updateMessage(state, messageId) {
        if (it.outgoing && it.delivery == Delivery.FAILED) it.copy(delivery = Delivery.QUEUED, lastError = null) else it
    }

    private fun updateMessage(state: VaultState, id: String, f: (StoredMessage) -> StoredMessage): VaultState {
        if (state.messages.none { it.id == id }) return state
        return state.copy(messages = state.messages.map { if (it.id == id) f(it) else it })
    }

    // ---- receiving --------------------------------------------------------------------------------------------------

    /** Routes anything that arrives from outside: contact card, rotation notice or encrypted message. [approveCards] see [addContact]. */
    fun ingest(state: VaultState, text: String, approveCards: Boolean = false): Pair<VaultState, IngestResult> {
        val t = text.take(MessageCrypto.MAX_WIRE_CHARS * 2)
        return when {
            t.contains(ContactCards.PREFIX) -> addContact(state, t, approveCards).let { (s, r) -> s to IngestResult.Card(r) }
            t.contains(RotationNotice.PREFIX) -> applyRotation(state, t).let { (s, r) -> s to IngestResult.Rotation(r) }
            t.contains(MessageCrypto.PREFIX) -> receive(state, t).let { (s, r) -> s to IngestResult.Message(r) }
            else -> state to IngestResult.Unrecognized
        }
    }

    fun receive(state: VaultState, text: String): Pair<VaultState, ReceiveResult> {
        val me = state.identity ?: return state to ReceiveResult.NoIdentity
        val header = when (val p = MessageCrypto.peek(text)) {
            is MessageCrypto.Peek.Err -> return state to ReceiveResult.Failed(p.error)
            is MessageCrypto.Peek.Ok -> p.header
        }
        val now = clock()
        val keyIdHex = header.senderKeyId.toHex()

        // 1. Explicit blacklist wins over everything, before any decryption work.
        blockFor(state, keyIdHex)?.let { b ->
            val updated = b.copy(rejectedCount = b.rejectedCount + 1, lastRejectedAtMillis = now)
            return state.copy(blocked = state.blocked.map { if (it === b) updated else it }, counters = state.counters.bump { copy(blocked = blocked + 1) }) to ReceiveResult.Blocked(keyIdHex)
        }

        // 2. Which of my identities (current or still-retained) is this addressed to?
        val mine = (listOf(me) + state.retiredIdentities.filter { now - it.retiredAtMillis <= Limits.RETIRED_IDENTITY_GRACE_MILLIS }.map { it.identity })
            .filter { it.fingerprint.keyId.constantTimeEquals(header.recipientKeyId) }
        if (mine.isEmpty()) return state.copy(counters = state.counters.bump { copy(wrongRecipient = wrongRecipient + 1) }) to ReceiveResult.Failed(OpenError.NOT_FOR_ME)

        // 3. Unknown sender: keep the token encrypted and unopened until the user imports that sender's card.
        val candidates = senderCandidates(state, header.senderKeyId, now)
        if (candidates.isEmpty()) {
            val counters = state.counters.bump { copy(unknownSender = unknownSender + 1) }
            if (state.unknownRequests.any { it.wire == text.trim() || text.contains(it.wire) }) return state.copy(counters = counters) to ReceiveResult.NeedsCard(keyIdHex)
            val wire = MessageCrypto.extract(text) ?: return state to ReceiveResult.Failed(OpenError.FORMAT)
            val held = (state.unknownRequests + UnknownRequest(keyIdHex, wire, now)).takeLast(Limits.MAX_UNKNOWN_REQUESTS)
            return state.copy(unknownRequests = held, counters = counters) to ReceiveResult.NeedsCard(keyIdHex)
        }

        // 4. Verify the sender signature and decrypt.
        var opened: OpenResult = OpenResult.Err(OpenError.NOT_FOR_ME)
        for (id in mine) {
            opened = MessageCrypto.open(text, id) { candidates.map { it.second } }
            if (opened !is OpenResult.Err || opened.error != OpenError.NOT_FOR_ME) break
        }
        val msg = when (val o = opened) {
            is OpenResult.Err -> {
                val forged = o.error == OpenError.BAD_SIGNATURE || o.error == OpenError.DECRYPT_FAILED
                val counters = if (forged) state.counters.bump { copy(tampered = tampered + 1) } else state.counters
                return state.copy(counters = counters) to ReceiveResult.Failed(o.error)
            }
            is OpenResult.Ok -> o.message
        }
        val contact = candidates.first { it.second.fingerprint == msg.sender.fingerprint }.first

        // 5. Replay protection (persistent): duplicate ids and anything older than the replay window.
        if (state.seen.any { it.id == msg.msgId }) return state.copy(counters = state.counters.bump { copy(replays = replays + 1) }) to ReceiveResult.Duplicate(contact)
        if (state.replayFloorMillis > 0 && msg.timestampMillis < state.replayFloorMillis - Limits.REPLAY_SKEW_MILLIS) {
            return state.copy(counters = state.counters.bump { copy(replays = replays + 1) }) to ReceiveResult.Stale(contact)
        }
        var seen = state.seen + SeenId(msg.msgId, now)
        var floor = state.replayFloorMillis
        if (seen.size > Limits.MAX_SEEN) {
            val drop = seen.size - Limits.MAX_SEEN
            floor = maxOf(floor, seen.take(drop).maxOf { it.receivedAtMillis })
            seen = seen.drop(drop)
        }
        var next = state.copy(seen = seen, replayFloorMillis = floor)

        // 6. Receipts for my messages, then the content itself.
        val content = BodyEnvelope.decode(msg.body)
        var delivered = 0
        if (content.acks.isNotEmpty()) {
            val acked = content.acks.toSet()
            next = next.copy(messages = next.messages.map {
                if (it.outgoing && it.contactId == contact.id && it.id in acked && it.delivery != Delivery.DELIVERED) { delivered++; it.copy(delivery = Delivery.DELIVERED) } else it
            })
        }
        if (content.text.isEmpty() && content.attachment == null) return next to ReceiveResult.ReceiptsOnly(contact, delivered)
        // Local receive time is used for ordering and retention: sender clocks are untrusted. The claimed time is kept for display only.
        val stored = StoredMessage(
            msg.msgId, contact.id, outgoing = false, timestampMillis = now, body = content.text, wire = null, delivery = Delivery.RECEIVED,
            read = false, sentAtMillis = msg.timestampMillis, attachment = content.attachment, receiptPending = state.sendReceipts,
        )
        next = next.copy(messages = next.messages + stored)
        return next to ReceiveResult.Received(stored, contact, isRequest = contact.trust == Trust.PENDING)
    }

    /** Current keys of all contacts with this key id, plus keys retired within the grace window. Pair = (owner, card). */
    private fun senderCandidates(state: VaultState, keyId: ByteArray, now: Long): List<Pair<Contact, ContactCard>> {
        val out = ArrayList<Pair<Contact, ContactCard>>()
        for (c in state.contacts) {
            if (c.card.fingerprint.keyId.constantTimeEquals(keyId)) out += c to c.card
            for (r in c.retiredKeys) if (now - r.retiredAtMillis <= Limits.RETIRED_KEY_GRACE_MILLIS && r.card.fingerprint.keyId.constantTimeEquals(keyId)) out += c to r.card
        }
        return out
    }

    private fun Counters.bump(f: Counters.() -> Counters): Counters = f()

    /** Applies a signed rotation notice from a contact. Never marks the new key verified. */
    fun applyRotation(state: VaultState, text: String): Pair<VaultState, RotationResult> {
        val token = RotationNotice.find(text) ?: return state to RotationResult.Invalid
        val p = RotationNotice.parse(token) ?: return state to RotationResult.Invalid
        val contact = state.contacts.firstOrNull { it.card.fingerprint.keyId.constantTimeEquals(p.oldKeyId) } ?: return state to RotationResult.UnknownContact
        if (!RotationNotice.verify(p, contact.card)) return state to RotationResult.Invalid
        if (p.newCard.fingerprint == contact.card.fingerprint || state.contacts.any { it.card.fingerprint == p.newCard.fingerprint }) return state to RotationResult.Invalid
        if (state.identity?.fingerprint == p.newCard.fingerprint) return state to RotationResult.Invalid
        if (blockFor(state, p.newCard.fingerprint.keyId.toHex()) != null) return state to RotationResult.Invalid
        // The local label is kept: a rotation may change keys, never silently rename a contact (impersonation).
        val newCard = ContactCard(contact.card.name, p.newCard.ekPub, p.newCard.skPub)
        val now = clock()
        val updated = contact.copy(
            card = newCard, verified = false, verifiedAtMillis = null, keyChangedAtMillis = now,
            retiredKeys = (contact.retiredKeys + RetiredKey(contact.card, now)).takeLast(Limits.MAX_RETIRED_KEYS),
        )
        return state.copy(contacts = state.contacts.map { if (it.id == contact.id) updated else it }) to RotationResult.Applied(updated)
    }

    // ---- reading / deleting -----------------------------------------------------------------------------------------

    fun markRead(state: VaultState, contactId: String): VaultState =
        if (state.messages.none { it.contactId == contactId && !it.outgoing && !it.read }) state
        else state.copy(messages = state.messages.map { if (it.contactId == contactId && !it.outgoing && !it.read) it.copy(read = true) else it })

    fun deleteMessage(state: VaultState, messageId: String): VaultState =
        state.copy(messages = state.messages.filterNot { it.id == messageId })

    fun clearConversation(state: VaultState, contactId: String): VaultState =
        state.copy(messages = state.messages.filterNot { it.contactId == contactId })

    fun deleteContact(state: VaultState, contactId: String): VaultState =
        state.copy(contacts = state.contacts.filterNot { it.id == contactId }, messages = state.messages.filterNot { it.contactId == contactId })

    /** Attachment ids referenced in [before] but not in [after]: their encrypted files must be deleted. */
    fun orphanedAttachments(before: VaultState, after: VaultState): List<String> {
        val keep = after.messages.mapNotNull { it.attachment?.id }.toSet()
        return before.messages.mapNotNull { it.attachment?.id }.filter { it !in keep }.distinct()
    }

    /** Stores a received attachment as available once its blob has been imported and verified. */
    fun markAttachmentAvailable(state: VaultState, attachmentId: String): VaultState =
        state.copy(messages = state.messages.map { m -> m.attachment?.takeIf { it.id == attachmentId }?.let { m.copy(attachment = it.copy(available = true)) } ?: m })

    fun findAttachmentMessage(state: VaultState, attachmentId: String): StoredMessage? =
        state.messages.firstOrNull { it.attachment?.id == attachmentId }

    // ---- settings ---------------------------------------------------------------------------------------------------

    fun setAutoDelete(state: VaultState, days: Int): VaultState = setAutoDeleteMillis(state, days.coerceIn(0, 3650) * Limits.DAY_MILLIS)

    fun setAutoDeleteMillis(state: VaultState, millis: Long): VaultState = state.copy(autoDeleteMillis = clampRetention(millis))
    fun setVaultRetentionMillis(state: VaultState, millis: Long): VaultState = state.copy(vaultRetentionMillis = clampRetention(millis))
    fun setContactRetention(state: VaultState, contactId: String, millis: Long?): VaultState =
        updateContact(state, contactId) { it.copy(retentionMillis = millis?.let(::clampRetention)) }
    fun setDeleteUnread(state: VaultState, v: Boolean): VaultState = state.copy(deleteUnread = v)
    fun setSendReceipts(state: VaultState, v: Boolean): VaultState = state.copy(sendReceipts = v)
    fun setVaulted(state: VaultState, contactId: String, vaulted: Boolean): VaultState = updateContact(state, contactId) { it.copy(vaulted = vaulted) }

    /** 0 = never; otherwise within core's allowed range (1 hour .. 3650 days). */
    private fun clampRetention(millis: Long): Long =
        if (millis <= 0L) 0L else millis.coerceIn(com.patronhubdevs.securemessages.core.retention.RetentionPeriod.MIN_MILLIS, com.patronhubdevs.securemessages.core.retention.RetentionPeriod.MAX_MILLIS)
}
