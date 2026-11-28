package com.patronhubdevs.securemessages.messaging

/**
 * Versioned binary codec for [VaultState]. Decoding is strictly bounds-checked; any damage raises [MalformedException].
 *
 * Migrations: version 1 (identity, contacts, messages, seen ids, auto-delete days) is read and upgraded in memory:
 * every v1 contact was added deliberately, so it becomes an APPROVED contact; its `verified` flag is preserved; messages
 * keep their direction and become RECEIVED / HANDED_OFF; day-based auto-delete becomes milliseconds. The next save writes v2.
 */
object VaultCodec {
    private val MAGIC = "PHDV".toByteArray()
    const val VERSION = 2
    const val MAX_CONTACTS = Limits.MAX_CONTACTS
    const val MAX_MESSAGES = Limits.MAX_MESSAGES
    const val MAX_SEEN = Limits.MAX_SEEN

    // ---- encode ---------------------------------------------------------------------------------------------------

    fun encode(state: VaultState): ByteArray {
        val w = ByteWriter().raw(MAGIC).u8(VERSION)
        identity(w, state.identity)
        w.u16(state.retiredIdentities.size)
        for (r in state.retiredIdentities) { identity(w, r.identity); w.u64(r.retiredAtMillis) }

        w.u64(state.autoDeleteMillis).u64(state.vaultRetentionMillis)
        w.u8((if (state.deleteUnread) 1 else 0) or (if (state.sendReceipts) 2 else 0))
        val a = state.clockAnchor
        if (a == null) w.u8(0) else w.u8(1).u64(a.wallMillis).u64(a.monotonicMillis).str8(a.bootId)
        w.str8(state.clockHold ?: "")
        val c = state.counters
        w.u32(c.replays.toLong()).u32(c.tampered.toLong()).u32(c.blocked.toLong()).u32(c.wrongRecipient.toLong()).u32(c.unknownSender.toLong())
        w.u64(state.replayFloorMillis)

        w.u32(state.contacts.size.toLong())
        for (k in state.contacts) {
            w.lp8(k.id.hexToBytes()).str8(k.card.name).raw(k.card.ekPub).raw(k.card.skPub).u64(k.addedAtMillis)
            w.u8((if (k.verified) 1 else 0) or (if (k.trust == Trust.APPROVED) 2 else 0) or (if (k.vaulted) 4 else 0) or (if (k.nameClash) 8 else 0))
            w.u64(k.verifiedAtMillis ?: 0).u64(k.keyChangedAtMillis ?: 0)
            val ret = k.retentionMillis
            if (ret == null) w.u8(0) else w.u8(1).u64(ret)
            w.u8(k.retiredKeys.size)
            for (r in k.retiredKeys) w.str8(r.card.name).raw(r.card.ekPub).raw(r.card.skPub).u64(r.retiredAtMillis)
        }

        w.u32(state.messages.size.toLong())
        for (m in state.messages) {
            val att = m.attachment
            val flags = (if (m.outgoing) 1 else 0) or (if (m.wire != null) 2 else 0) or (if (m.read) 4 else 0) or
                (if (m.receiptPending) 8 else 0) or (if (m.hidden) 16 else 0) or (if (att != null) 32 else 0) or
                (if (m.lastError != null) 64 else 0) or (if (m.lastTransport != null) 128 else 0)
            w.raw(m.id.hexToBytes()).lp8(m.contactId.hexToBytes()).u8(flags).u8(m.delivery.ordinal)
                .u64(m.timestampMillis).u64(m.sentAtMillis).u8(m.attempts.coerceIn(0, 255)).u64(m.lastAttemptMillis)
                .lp32(m.body.toByteArray(Charsets.UTF_8))
            if (m.wire != null) w.lp32(m.wire.toByteArray(Charsets.US_ASCII))
            if (m.lastError != null) w.str8(m.lastError.take(120))
            if (m.lastTransport != null) w.str8(m.lastTransport.take(40))
            if (att != null) {
                w.raw(att.id.hexToBytes()).raw(att.keyHex.hexToBytes()).raw(att.sha256Hex.hexToBytes()).u64(att.size)
                    .str8(att.name).str8(att.mime).u8(if (att.available) 1 else 0)
            }
        }

        w.u32(state.seen.size.toLong())
        for (s in state.seen) w.raw(s.id.hexToBytes()).u64(s.receivedAtMillis)

        w.u16(state.blocked.size)
        for (b in state.blocked) {
            w.raw(b.keyIdHex.hexToBytes())
            if (b.fingerprintHex == null) w.u8(0) else w.u8(1).raw(b.fingerprintHex.hexToBytes())
            w.str8(b.name ?: "").u64(b.blockedAtMillis).u8(b.reason.ordinal).u32(b.rejectedCount.toLong()).u64(b.lastRejectedAtMillis)
        }

        w.u16(state.unknownRequests.size)
        for (u in state.unknownRequests) w.raw(u.keyIdHex.hexToBytes()).lp32(u.wire.toByteArray(Charsets.US_ASCII)).u64(u.receivedAtMillis)

        w.u8(state.cleanupLog.size)
        for (e in state.cleanupLog) {
            w.u64(e.atMillis).u8(e.outcome.ordinal).u32(e.deletedMessages.toLong()).u32(e.deletedAttachments.toLong()).str8(e.clockCheck)
        }
        return w.toByteArray()
    }

    private fun identity(w: ByteWriter, id: Identity?) {
        if (id == null) { w.u8(0); return }
        w.u8(1).str8(id.displayName).lp16(id.ekPriv.encoded).raw(id.ekPub).lp16(id.skPriv.encoded).raw(id.skPub).u64(id.createdAtMillis)
    }

    // ---- decode ---------------------------------------------------------------------------------------------------

    fun decode(bytes: ByteArray): VaultState {
        val r = ByteReader(bytes)
        if (!r.take(4).contentEquals(MAGIC)) throw MalformedException("not a vault")
        return when (r.u8()) {
            1 -> decodeV1(r)
            2 -> decodeV2(r)
            else -> throw MalformedException("unsupported vault version")
        }
    }

    private fun readIdentity(r: ByteReader, withCreated: Boolean): Identity? = when (r.u8()) {
        0 -> null
        1 -> {
            val name = r.str8()
            val ekPriv = P256.decodePrivate(r.lp16())
            val ekPub = r.take(P256.POINT_SIZE)
            val skPriv = P256.decodePrivate(r.lp16())
            val skPub = r.take(P256.POINT_SIZE)
            P256.decodePublic(ekPub); P256.decodePublic(skPub)
            if (!NameRules.isValid(name)) throw MalformedException("bad identity name")
            Identity(name, ekPriv, ekPub, skPriv, skPub, if (withCreated) r.u64() else 0L)
        }
        else -> throw MalformedException("bad identity flag")
    }

    private fun readCard(r: ByteReader): ContactCard {
        val name = r.str8()
        val ek = r.take(P256.POINT_SIZE)
        val sk = r.take(P256.POINT_SIZE)
        P256.decodePublic(ek); P256.decodePublic(sk)
        if (!NameRules.isValid(name)) throw MalformedException("bad contact name")
        return ContactCard(name, ek, sk)
    }

    private fun count(r: ByteReader, max: Int, what: String): Int {
        val n = r.u32()
        if (n > max) throw MalformedException("too many $what")
        return n.toInt()
    }

    private fun decodeV1(r: ByteReader): VaultState {
        val identity = readIdentity(r, withCreated = false)
        val days = r.u16()
        val contacts = List(count(r, Limits.MAX_CONTACTS, "contacts")) { Contact(readCard(r), r.u64(), r.u8() == 1, Trust.APPROVED) }
        val messages = List(count(r, Limits.MAX_MESSAGES, "messages")) {
            val id = r.take(16).toHex()
            val contactId = r.lp8().toHex()
            val flags = r.u8()
            val ts = r.u64()
            val body = String(r.lp32(MessageCrypto.MAX_BODY_BYTES), Charsets.UTF_8)
            val wire = if (flags and 2 != 0) String(r.lp32(MessageCrypto.MAX_WIRE_CHARS), Charsets.US_ASCII) else null
            val out = flags and 1 != 0
            StoredMessage(id, contactId, out, ts, body, wire, delivery = if (out) Delivery.HANDED_OFF else Delivery.RECEIVED, read = true)
        }
        val seen = List(count(r, Limits.MAX_SEEN, "ids")) { SeenId(r.take(16).toHex(), 0L) }
        r.expectEnd()
        return VaultState(identity, contacts, messages, seen, autoDeleteMillis = days * Limits.DAY_MILLIS)
    }

    private fun decodeV2(r: ByteReader): VaultState {
        val identity = readIdentity(r, withCreated = true)
        val retiredIdentities = List(r.u16().also { if (it > Limits.MAX_RETIRED_KEYS) throw MalformedException("too many retired identities") }) {
            val id = readIdentity(r, withCreated = true) ?: throw MalformedException("empty retired identity")
            RetiredIdentity(id, r.u64())
        }
        val autoDelete = r.u64()
        val vaultRetention = r.u64()
        val flags = r.u8()
        val anchor = when (r.u8()) {
            0 -> null
            1 -> ClockAnchor(r.u64(), r.u64(), r.str8())
            else -> throw MalformedException("bad anchor flag")
        }
        val hold = r.str8().ifEmpty { null }
        val counters = Counters(r.u32().toInt(), r.u32().toInt(), r.u32().toInt(), r.u32().toInt(), r.u32().toInt())
        val floor = r.u64()

        val contacts = List(count(r, Limits.MAX_CONTACTS, "contacts")) {
            val id = r.lp8().toHex()
            val card = readCard(r)
            val added = r.u64()
            val f = r.u8()
            val verifiedAt = r.u64()
            val changedAt = r.u64()
            val retention = when (r.u8()) { 0 -> null; 1 -> r.u64(); else -> throw MalformedException("bad retention flag") }
            val retired = List(r.u8().also { if (it > Limits.MAX_RETIRED_KEYS) throw MalformedException("too many retired keys") }) {
                RetiredKey(readCard(r), r.u64())
            }
            Contact(
                card, added, verified = f and 1 != 0, trust = if (f and 2 != 0) Trust.APPROVED else Trust.PENDING, id = id,
                verifiedAtMillis = verifiedAt.takeIf { it != 0L }, keyChangedAtMillis = changedAt.takeIf { it != 0L },
                retiredKeys = retired, vaulted = f and 4 != 0, retentionMillis = retention, nameClash = f and 8 != 0,
            )
        }

        val messages = List(count(r, Limits.MAX_MESSAGES, "messages")) {
            val id = r.take(16).toHex()
            val contactId = r.lp8().toHex()
            val mf = r.u8()
            val delivery = Delivery.entries.getOrNull(r.u8()) ?: throw MalformedException("bad delivery state")
            val ts = r.u64(); val sent = r.u64(); val attempts = r.u8(); val lastAttempt = r.u64()
            val body = String(r.lp32(MessageCrypto.MAX_BODY_BYTES), Charsets.UTF_8)
            val wire = if (mf and 2 != 0) String(r.lp32(MessageCrypto.MAX_WIRE_CHARS), Charsets.US_ASCII) else null
            val err = if (mf and 64 != 0) r.str8() else null
            val transport = if (mf and 128 != 0) r.str8() else null
            val att = if (mf and 32 != 0) {
                AttachmentRef(
                    r.take(16).toHex(), r.take(32).toHex(), r.take(32).toHex(), r.u64().also { s -> if (s > Limits.MAX_ATTACHMENT_BYTES) throw MalformedException("attachment size") },
                    r.str8(), r.str8(), r.u8() == 1,
                )
            } else null
            StoredMessage(
                id, contactId, mf and 1 != 0, ts, body, wire, delivery, read = mf and 4 != 0, sentAtMillis = sent, attempts = attempts,
                lastAttemptMillis = lastAttempt, lastTransport = transport, lastError = err, attachment = att,
                receiptPending = mf and 8 != 0, hidden = mf and 16 != 0,
            )
        }

        val seen = List(count(r, Limits.MAX_SEEN, "ids")) { SeenId(r.take(16).toHex(), r.u64()) }

        val blocked = List(r.u16().also { if (it > Limits.MAX_BLOCKED) throw MalformedException("too many blocked") }) {
            val keyId = r.take(8).toHex()
            val fp = when (r.u8()) { 0 -> null; 1 -> r.take(32).toHex(); else -> throw MalformedException("bad block flag") }
            val name = r.str8().ifEmpty { null }
            val at = r.u64()
            val reason = BlockReason.entries.getOrNull(r.u8()) ?: throw MalformedException("bad block reason")
            BlockEntry(keyId, fp, name, at, reason, r.u32().toInt(), r.u64())
        }

        val unknown = List(r.u16().also { if (it > Limits.MAX_UNKNOWN_REQUESTS) throw MalformedException("too many requests") }) {
            UnknownRequest(r.take(8).toHex(), String(r.lp32(MessageCrypto.MAX_WIRE_CHARS), Charsets.US_ASCII), r.u64())
        }

        val log = List(r.u8().also { if (it > Limits.MAX_CLEANUP_LOG) throw MalformedException("too many log rows") }) {
            CleanupEntry(
                r.u64(), CleanupOutcome.entries.getOrNull(r.u8()) ?: throw MalformedException("bad outcome"),
                r.u32().toInt(), r.u32().toInt(), r.str8(),
            )
        }
        r.expectEnd()
        return VaultState(
            identity, contacts, messages, seen, floor, retiredIdentities, blocked, unknown, autoDelete, vaultRetention,
            deleteUnread = flags and 1 != 0, sendReceipts = flags and 2 != 0, clockAnchor = anchor, clockHold = hold,
            cleanupLog = log, counters = counters,
        )
    }
}
