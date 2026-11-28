package com.patronhubdevs.securemessages.core.filter

import com.patronhubdevs.securemessages.core.address.AddressKeys
import com.patronhubdevs.securemessages.core.address.AddressNormalizer
import com.patronhubdevs.securemessages.core.address.SenderAddress
import com.patronhubdevs.securemessages.core.common.CoreResult
import com.patronhubdevs.securemessages.core.common.MillisClock
import com.patronhubdevs.securemessages.core.validation.TextError
import com.patronhubdevs.securemessages.core.validation.TextValidator

/**
 * In-memory authority for whitelist and blacklist rules. Persistence belongs to
 * a later phase: callers load state through [restore] and read it through
 * [snapshot]. All mutation is serialised by one lock and is atomic per call.
 *
 * Invariants enforced here:
 * - addresses are normalised, so formatting variants of one number cannot duplicate;
 * - an address appears at most once per list;
 * - labels and notes are validated and canonicalised;
 * - expired temporary blocks are purged before every mutation and never counted.
 *
 * An address may exist in both lists only after [restore] of externally supplied
 * data; the [FilterEngine] resolves that by precedence (whitelist wins).
 */
class SenderListManager(
    private val normalizer: AddressNormalizer,
    private val clock: MillisClock,
    private val maxEntriesPerList: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntriesPerList > 0) { "maxEntriesPerList must be positive" }
    }

    private val lock = Any()
    private val whitelist = LinkedHashMap<String, SenderEntry>()
    private val blacklist = LinkedHashMap<String, SenderEntry>()
    private var nextId = 1L

    fun addToWhitelist(
        rawAddress: String?,
        label: String? = null,
        note: String? = null,
        onConflict: ConflictResolution = ConflictResolution.REJECT,
    ): CoreResult<SenderEntry, ListError> = synchronized(lock) {
        addLocked(ListType.WHITELIST, rawAddress, label, note, null, onConflict)
    }

    fun addToBlacklist(
        rawAddress: String?,
        label: String? = null,
        note: String? = null,
        expiresAtMillis: Long? = null,
        onConflict: ConflictResolution = ConflictResolution.REJECT,
    ): CoreResult<SenderEntry, ListError> = synchronized(lock) {
        addLocked(ListType.BLACKLIST, rawAddress, label, note, expiresAtMillis, onConflict)
    }

    fun edit(type: ListType, id: Long, label: String?, note: String?): CoreResult<SenderEntry, ListError> =
        synchronized(lock) { editLocked(type, id, label, note) }

    /** Changes the expiry of a blacklist entry. Pass null to make the block permanent. */
    fun setBlockExpiry(id: Long, expiresAtMillis: Long?): CoreResult<SenderEntry, ListError> =
        synchronized(lock) { setBlockExpiryLocked(id, expiresAtMillis) }

    fun remove(type: ListType, id: Long): CoreResult<SenderEntry, ListError> =
        synchronized(lock) {
            purgeExpiredLocked(clock.nowMillis())
            val map = mapFor(type)
            val existing = map.values.firstOrNull { it.id == id }
            if (existing == null) {
                CoreResult.Err(ListError.NotFound)
            } else {
                map.remove(existing.key)
                CoreResult.Ok(existing)
            }
        }

    /** Adds every number of every contact to the whitelist, skipping (and counting) anything unsafe to add. */
    fun importTrusted(contacts: List<ContactImport>): ImportReport = synchronized(lock) {
        val added = ArrayList<SenderEntry>()
        var duplicates = 0
        var invalid = 0
        var conflicts = 0
        var limitReached = 0
        for (contact in contacts) {
            for (number in contact.numbers) {
                var result = addLocked(ListType.WHITELIST, number, contact.displayName, null, null, ConflictResolution.REJECT)
                // A contact name that fails validation must not cost us the contact's number.
                if (result is CoreResult.Err && result.error is ListError.InvalidLabel) {
                    result = addLocked(ListType.WHITELIST, number, null, null, null, ConflictResolution.REJECT)
                }
                when (result) {
                    is CoreResult.Ok -> added.add(result.value)
                    is CoreResult.Err -> when (result.error) {
                        ListError.Duplicate -> duplicates++
                        is ListError.ConflictsWithOtherList -> conflicts++
                        ListError.LimitReached -> limitReached++
                        else -> invalid++
                    }
                }
            }
        }
        ImportReport(added.toList(), duplicates, invalid, conflicts, limitReached)
    }

    /** Removes expired temporary blocks and returns them. */
    fun purgeExpired(): List<SenderEntry> = synchronized(lock) { purgeExpiredLocked(clock.nowMillis()) }

    fun snapshot(): ListSnapshot = synchronized(lock) {
        ListSnapshot(LinkedHashMap(whitelist), LinkedHashMap(blacklist))
    }

    fun entries(type: ListType): List<SenderEntry> = synchronized(lock) { mapFor(type).values.toList() }

    /** Replaces all state with externally loaded entries after validating them. All-or-nothing. */
    fun restore(
        whitelistEntries: List<SenderEntry>,
        blacklistEntries: List<SenderEntry>,
    ): CoreResult<Unit, RestoreError> = synchronized(lock) {
        if (whitelistEntries.size > maxEntriesPerList || blacklistEntries.size > maxEntriesPerList) {
            return@synchronized CoreResult.Err(RestoreError.TOO_MANY_ENTRIES)
        }
        if (whitelistEntries.any { it.expiresAtMillis != null }) {
            return@synchronized CoreResult.Err(RestoreError.EXPIRY_ON_WHITELIST)
        }
        // External state is untrusted: every entry must already be in canonical form (see AddressKeys).
        for (entry in whitelistEntries) {
            val problem = entryProblem(entry)
            if (problem != null) return@synchronized CoreResult.Err(problem)
        }
        for (entry in blacklistEntries) {
            val problem = entryProblem(entry)
            if (problem != null) return@synchronized CoreResult.Err(problem)
        }
        if (whitelistEntries.map { it.key }.toSet().size != whitelistEntries.size ||
            blacklistEntries.map { it.key }.toSet().size != blacklistEntries.size
        ) {
            return@synchronized CoreResult.Err(RestoreError.DUPLICATE_ADDRESS)
        }
        val allIds = (whitelistEntries + blacklistEntries).map { it.id }
        if (allIds.toSet().size != allIds.size) {
            return@synchronized CoreResult.Err(RestoreError.DUPLICATE_ID)
        }
        whitelist.clear()
        blacklist.clear()
        whitelistEntries.forEach { whitelist[it.key] = it }
        blacklistEntries.forEach { blacklist[it.key] = it }
        nextId = (allIds.maxOrNull() ?: 0L) + 1L
        CoreResult.Ok(Unit)
    }

    // ---- internals (all callers hold [lock]) ----

    private fun entryProblem(entry: SenderEntry): RestoreError? = when {
        entry.id < 1L || entry.id > MAX_ENTRY_ID -> RestoreError.INVALID_ID
        !AddressKeys.isCanonical(entry.address) -> RestoreError.INVALID_ADDRESS
        entry.createdAtMillis < 0L -> RestoreError.INVALID_TIMESTAMP
        !isCanonicalText(TextValidator.label(entry.label), entry.label) ||
            !isCanonicalText(TextValidator.note(entry.note), entry.note) -> RestoreError.INVALID_TEXT
        else -> null
    }

    private fun isCanonicalText(result: CoreResult<String, TextError>, original: String): Boolean =
        result is CoreResult.Ok && result.value == original

    private fun mapFor(type: ListType): LinkedHashMap<String, SenderEntry> =
        if (type == ListType.WHITELIST) whitelist else blacklist

    private fun purgeExpiredLocked(now: Long): List<SenderEntry> {
        val expired = blacklist.values.filter { !it.isActiveAt(now) }
        expired.forEach { blacklist.remove(it.key) }
        return expired
    }

    private fun addLocked(
        type: ListType,
        rawAddress: String?,
        label: String?,
        note: String?,
        expiresAtMillis: Long?,
        onConflict: ConflictResolution,
    ): CoreResult<SenderEntry, ListError> {
        val now = clock.nowMillis()
        purgeExpiredLocked(now)

        val address = normalizer.normalize(rawAddress)
        if (address is SenderAddress.Unresolvable) {
            return CoreResult.Err(ListError.InvalidAddress(address.reason))
        }
        val key = checkNotNull(address.key) { "resolvable address without key" }

        val cleanLabel = when (val r = TextValidator.label(label)) {
            is CoreResult.Ok -> r.value
            is CoreResult.Err -> return CoreResult.Err(ListError.InvalidLabel(r.error))
        }
        val cleanNote = when (val r = TextValidator.note(note)) {
            is CoreResult.Ok -> r.value
            is CoreResult.Err -> return CoreResult.Err(ListError.InvalidNote(r.error))
        }
        if (expiresAtMillis != null && (type == ListType.WHITELIST || expiresAtMillis <= now)) {
            return CoreResult.Err(ListError.InvalidExpiry)
        }

        val own = mapFor(type)
        val other = mapFor(type.opposite())
        if (own.containsKey(key)) return CoreResult.Err(ListError.Duplicate)
        val conflicting = other[key]
        if (conflicting != null && onConflict == ConflictResolution.REJECT) {
            return CoreResult.Err(ListError.ConflictsWithOtherList(type.opposite()))
        }
        if (own.size >= maxEntriesPerList || nextId > MAX_ENTRY_ID) return CoreResult.Err(ListError.LimitReached)

        if (conflicting != null) other.remove(key)
        val entry = SenderEntry(nextId++, address, cleanLabel, cleanNote, now, expiresAtMillis)
        own[key] = entry
        return CoreResult.Ok(entry)
    }

    private fun editLocked(type: ListType, id: Long, label: String?, note: String?): CoreResult<SenderEntry, ListError> {
        purgeExpiredLocked(clock.nowMillis())
        val map = mapFor(type)
        val existing = map.values.firstOrNull { it.id == id } ?: return CoreResult.Err(ListError.NotFound)
        val cleanLabel = when (val r = TextValidator.label(label)) {
            is CoreResult.Ok -> r.value
            is CoreResult.Err -> return CoreResult.Err(ListError.InvalidLabel(r.error))
        }
        val cleanNote = when (val r = TextValidator.note(note)) {
            is CoreResult.Ok -> r.value
            is CoreResult.Err -> return CoreResult.Err(ListError.InvalidNote(r.error))
        }
        val updated = existing.copy(label = cleanLabel, note = cleanNote)
        map[existing.key] = updated
        return CoreResult.Ok(updated)
    }

    private fun setBlockExpiryLocked(id: Long, expiresAtMillis: Long?): CoreResult<SenderEntry, ListError> {
        val now = clock.nowMillis()
        purgeExpiredLocked(now)
        val existing = blacklist.values.firstOrNull { it.id == id } ?: return CoreResult.Err(ListError.NotFound)
        // Also compare against createdAt: if the device clock moved backwards, "after now" is not enough
        // to satisfy the SenderEntry invariant (expiry strictly after creation).
        if (expiresAtMillis != null && (expiresAtMillis <= now || expiresAtMillis <= existing.createdAtMillis)) {
            return CoreResult.Err(ListError.InvalidExpiry)
        }
        val updated = existing.copy(expiresAtMillis = expiresAtMillis)
        blacklist[existing.key] = updated
        return CoreResult.Ok(updated)
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 10_000

        /** Upper bound for entry ids; keeps `nextId` far away from Long overflow. */
        const val MAX_ENTRY_ID = Long.MAX_VALUE / 2
    }
}
