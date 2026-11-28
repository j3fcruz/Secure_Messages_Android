package com.patronhubdevs.securemessages.ui

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.patronhubdevs.securemessages.AppGraph
import com.patronhubdevs.securemessages.messaging.AddContactResult
import com.patronhubdevs.securemessages.messaging.AttachmentCrypto
import com.patronhubdevs.securemessages.messaging.AttachmentError
import com.patronhubdevs.securemessages.messaging.AttachmentOpen
import com.patronhubdevs.securemessages.messaging.Backup
import com.patronhubdevs.securemessages.messaging.BackupResult
import com.patronhubdevs.securemessages.messaging.CardError
import com.patronhubdevs.securemessages.messaging.CleanupOutcome
import com.patronhubdevs.securemessages.messaging.ComposeResult
import com.patronhubdevs.securemessages.messaging.IngestResult
import com.patronhubdevs.securemessages.messaging.Limits
import com.patronhubdevs.securemessages.messaging.NameRules
import com.patronhubdevs.securemessages.messaging.OpenError
import com.patronhubdevs.securemessages.messaging.Payload
import com.patronhubdevs.securemessages.messaging.ReceiveResult
import com.patronhubdevs.securemessages.messaging.RotationResult
import com.patronhubdevs.securemessages.messaging.StoredMessage
import com.patronhubdevs.securemessages.messaging.Transport
import com.patronhubdevs.securemessages.messaging.TransportDispatcher
import com.patronhubdevs.securemessages.messaging.TransportKind
import com.patronhubdevs.securemessages.messaging.TransportOutcome
import com.patronhubdevs.securemessages.messaging.VaultState
import com.patronhubdevs.securemessages.storage.LoadResult
import com.patronhubdevs.securemessages.transport.QrTransport
import java.util.concurrent.Executors

enum class Phase { LOCKED, UNREADABLE, READY }

/**
 * Single source of truth for UI state. All vault changes go through [AppGraph.repository] (atomic read-modify-write) on one
 * background thread; the decrypted vault is held in memory only while unlocked. Drafts are never persisted.
 */
class MessengerViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = AppGraph.get(app)
    private val messenger = graph.messenger
    private val repo = graph.repository
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val keyguard = app.getSystemService(KeyguardManager::class.java)

    var phase by mutableStateOf(Phase.LOCKED); private set
    var unreadableReason by mutableStateOf(""); private set
    var vault by mutableStateOf(VaultState()); private set
    var notice by mutableStateOf<String?>(null); private set
    var busy by mutableStateOf(false); private set
    val stack = mutableStateListOf<Route>(Route.Home)
    val drafts = mutableStateMapOf<String, String>()
    var query by mutableStateOf("")
    var vaultOpen by mutableStateOf(false)

    var themeMode by mutableStateOf(prefs.getString(KEY_THEME, "system") ?: "system"); private set
    var lockEnabled by mutableStateOf(prefs.getBoolean(KEY_LOCK, true)); private set
    var lockTimeoutSeconds by mutableStateOf(prefs.getInt(KEY_TIMEOUT, 30)); private set
    var defaultTransport by mutableStateOf(runCatching { TransportKind.valueOf(prefs.getString(KEY_TRANSPORT, null) ?: "") }.getOrDefault(TransportKind.SHARE_SHEET)); private set

    /** A pending QR hand-off: shown by the QR screen, resolved when the user closes it. */
    private var qrCallback: ((TransportOutcome) -> Unit)? = null
    private var pendingIncoming: String? = null
    private var backgroundedAt = 0L
    private val listener: (VaultState) -> Unit = { s -> main.post { if (phase == Phase.READY) vault = s } }

    val deviceSecure: Boolean get() = keyguard?.isDeviceSecure == true
    val lockRequired: Boolean get() = lockEnabled && deviceSecure
    val current: Route get() = stack.last()

    init {
        repo.addListener(listener)
        graph.clearExports()
        if (!lockRequired) load()
    }

    override fun onCleared() { repo.removeListener(listener); super.onCleared() }

    // ---- navigation -------------------------------------------------------------------------------------------------
    fun navigate(r: Route) { if (stack.lastOrNull() != r) stack.add(r) }
    fun switchTab(r: Route) { stack.clear(); stack.add(r) }
    /** @return false when already at a tab root (let the system handle back). */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        val top = stack.removeAt(stack.size - 1)
        if (top is Route.ShowQr) { qrCallback?.invoke(TransportOutcome.HandedOff); qrCallback = null }
        return true
    }
    fun clearNotice() { notice = null }
    fun say(text: String) { notice = text }

    // ---- lock / lifecycle -------------------------------------------------------------------------------------------
    fun unlocked() = load()
    fun onBackgrounded() {
        backgroundedAt = SystemClock.elapsedRealtime(); vaultOpen = false
        // A vault chat must not stay on screen after the app was left.
        val r = current
        if (phase == Phase.READY && r is Route.Chat && vault.contact(r.contactId)?.vaulted == true) switchTab(Route.Vault)
    }
    fun onForegrounded() {
        if (phase == Phase.READY && lockRequired && backgroundedAt != 0L &&
            SystemClock.elapsedRealtime() - backgroundedAt >= lockTimeoutSeconds * 1000L) lock()
        else if (phase == Phase.READY) exec.execute { runCatching { graph.runCleanup(confirmed = false) } }
    }
    fun lock() {
        repo.drop(); vault = VaultState(); drafts.clear(); query = ""; vaultOpen = false
        stack.clear(); stack.add(Route.Home); phase = Phase.LOCKED
    }

    private fun load() {
        exec.execute {
            val r = repo.load()
            main.post {
                when (r) {
                    is LoadResult.Loaded -> {
                        vault = r.state; phase = Phase.READY
                        stack.clear(); stack.add(if (r.state.identity == null) Route.Onboarding else Route.Home)
                        pendingIncoming?.let { pendingIncoming = null; ingest(it) }
                    }
                    LoadResult.Empty -> { vault = VaultState(); phase = Phase.READY; stack.clear(); stack.add(Route.Onboarding) }
                    is LoadResult.Unreadable -> { unreadableReason = r.reason; phase = Phase.UNREADABLE }
                }
            }
            if (r is LoadResult.Loaded) runCatching { graph.runCleanup(confirmed = false) }
        }
    }

    // ---- generic mutation -------------------------------------------------------------------------------------------
    private fun <R> mutate(work: (VaultState) -> Pair<VaultState, R>, done: (R) -> Unit = {}) {
        exec.execute {
            try {
                val r = repo.update(work)
                main.post { done(r) }
            } catch (e: Exception) {
                main.post { notice = "Could not save changes (${e.javaClass.simpleName}). Nothing was changed." }
            }
        }
    }
    private fun change(work: (VaultState) -> VaultState) = mutate({ s -> work(s) to Unit })

    // ---- identity ---------------------------------------------------------------------------------------------------
    fun createIdentity(name: String) {
        val n = name.trim()
        if (!NameRules.isValid(n)) { notice = "Name must be 1–${NameRules.MAX_LENGTH} characters, no control characters."; return }
        mutate({ s -> if (s.identity != null) s to false else messenger.createIdentity(s, n) to true }) { created ->
            if (created) switchTab(Route.Home) else notice = "An identity already exists."
        }
    }

    fun rotateIdentity(newName: String?, done: (String) -> Unit) =
        mutate({ s -> messenger.rotateIdentity(s, newName?.trim()?.takeIf { it.isNotEmpty() }) }) { notice = "Key rotated. Send the rotation notice to your contacts."; done(it) }

    fun eraseAll() {
        busy = true
        exec.execute {
            try { repo.erase(); graph.attachments.deleteAll() } catch (e: Exception) { /* key already gone is fine */ }
            main.post { busy = false; vault = VaultState(); drafts.clear(); stack.clear(); stack.add(Route.Onboarding); notice = "All local data erased." }
        }
    }

    // ---- receiving --------------------------------------------------------------------------------------------------
    /** Text from paste, share sheet, file import or QR scan. */
    fun ingest(text: String) {
        if (phase != Phase.READY) { pendingIncoming = text; return }
        mutate({ s -> messenger.ingest(s, text) }) { r ->
            notice = describe(r)
            val received = (r as? IngestResult.Message)?.result as? ReceiveResult.Received
            if (received != null && !received.isRequest && !received.contact.vaulted) navigate(Route.Chat(received.contact.id))
        }
    }
    fun receiveSharedText(text: String) = ingest(text)

    fun addContact(text: String) = mutate({ s -> messenger.addContact(s, text, approve = true) }) { r -> notice = describe(IngestResult.Card(r)); if (r is AddContactResult.Added) { stack.removeAll { it is Route.NewConversation }; navigate(Route.ContactDetail(r.contact.id)) } }

    private fun describe(r: IngestResult): String = when (r) {
        is IngestResult.Card -> when (val c = r.result) {
            is AddContactResult.Added -> "Added ${c.contact.name}. NOT verified yet: compare fingerprints before trusting this person." +
                (if (c.sameNameAs != null) " Warning: another contact has the same name." else "") + (if (c.released > 0) " ${c.released} held message(s) released." else "")
            is AddContactResult.AlreadyKnown -> "${c.contact.name} is already in your contacts."
            AddContactResult.OwnCard -> "That is your own card."
            is AddContactResult.Invalid -> "Not a valid contact card (${cardError(c.error)})."
            AddContactResult.NoIdentity -> "Create your identity first."
            is AddContactResult.Blocked -> "That identity is blacklisted. Unblock it first."
        }
        is IngestResult.Message -> when (val m = r.result) {
            is ReceiveResult.Received -> if (m.isRequest) "Message request from ${m.contact.name}: review it under Requests." else "Message from ${m.contact.name}."
            is ReceiveResult.Duplicate -> "Already received (duplicate ignored)."
            is ReceiveResult.Failed -> "Rejected: ${openError(m.error)}."
            is ReceiveResult.Blocked -> "Blocked sender: message discarded without decryption."
            is ReceiveResult.NeedsCard -> "Message from an unknown sender kept encrypted. Import their contact card to read it."
            is ReceiveResult.ReceiptsOnly -> "Delivery receipt from ${m.contact.name}."
            is ReceiveResult.Stale -> "Too old to accept (replay protection)."
            ReceiveResult.NoIdentity -> "Create your identity first."
        }
        is IngestResult.Rotation -> when (r.result) {
            is RotationResult.Applied -> "Contact key updated. Verify the new fingerprint in person again."
            RotationResult.UnknownContact -> "Rotation notice from someone who is not a contact."
            RotationResult.Invalid -> "Rotation notice rejected (invalid signature or replay)."
        }
        IngestResult.Unrecognized -> "Nothing recognisable in that text (expected a PHDCARD1, PHDMSG1 or PHDROT1 token)."
    }

    private fun cardError(e: CardError) = e.name.lowercase().replace('_', ' ')
    private fun openError(e: OpenError) = when (e) {
        OpenError.NOT_FOR_ME -> "not addressed to your identity"
        OpenError.FORMAT -> "damaged or not a message"
        OpenError.TOO_LARGE -> "too large"
        OpenError.VERSION -> "unsupported version"
        else -> "authentication failed (modified, forged or from an unknown key)"
    }

    // ---- sending ----------------------------------------------------------------------------------------------------
    fun send(contactId: String, text: String, transport: Transport?) {
        mutate({ s -> messenger.compose(s, contactId, text) }) { r ->
            when (r) {
                is ComposeResult.Ok -> { drafts.remove(contactId); transport?.let { dispatch(r.message, it) } }
                ComposeResult.EmptyBody -> notice = "Write something first."
                ComposeResult.TooLong -> notice = "Message too long."
                ComposeResult.UnknownContact -> notice = "Unknown contact."
                ComposeResult.NoIdentity -> notice = "Create your identity first."
            }
        }
    }

    fun dispatch(message: StoredMessage, transport: Transport) {
        exec.execute {
            TransportDispatcher(messenger) { f -> repo.update { s -> f(s) to Unit } }.dispatch(message, transport)
        }
    }

    fun retry(messageId: String, transport: Transport) =
        mutate({ s -> messenger.retry(s, messageId).let { n -> n to n.messages.firstOrNull { it.id == messageId } } }) { m -> if (m != null) dispatch(m, transport) }

    fun sendReceipts(contactId: String, transport: Transport) =
        mutate({ s -> messenger.composeReceipts(s, contactId) }) { r -> if (r is ComposeResult.Ok) dispatch(r.message, transport) else notice = "No receipts to send." }

    fun shareIdentity(transport: Transport) {
        val card = messenger.myCard(vault) ?: return
        transport.send(Payload.PublicIdentity(card)) { o -> if (o is TransportOutcome.Failed) notice = o.reason }
    }

    fun rotationNotice(): String? = messenger.rotationNotice(vault)

    /** QR transport: shown on screen. The outcome is reported when the user leaves the QR screen. */
    fun qrTransport() = QrTransport { payload, cb ->
        main.post { qrCallback = cb; navigate(Route.ShowQr("Scan with the other phone", payload.text)) }
    }

    // ---- attachments ------------------------------------------------------------------------------------------------
    private fun readUri(uri: Uri, max: Int): ByteArray? =
        getApplication<Application>().contentResolver.openInputStream(uri)?.use { readLimited(it, max) }

    /** Bounded read (InputStream.readNBytes needs API 33; minSdk is 26). Null when the stream exceeds [max] bytes. */
    private fun readLimited(input: java.io.InputStream, max: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun displayName(uri: Uri): String = try {
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "file"
    } catch (e: Exception) { "file" }

    fun attach(contactId: String, uri: Uri, caption: String, transport: Transport?) {
        busy = true
        exec.execute {
            try {
                val bytes = readUri(uri, Limits.MAX_ATTACHMENT_BYTES.toInt())
                if (bytes == null || bytes.isEmpty()) { main.post { busy = false; notice = "File is empty or larger than ${Limits.MAX_ATTACHMENT_BYTES / (1024 * 1024)} MiB." }; return@execute }
                val mime = getApplication<Application>().contentResolver.getType(uri) ?: "application/octet-stream"
                val sealed = AttachmentCrypto.seal(bytes, displayName(uri), mime)
                if (!graph.attachments.write(sealed.ref.id, sealed.blob)) { main.post { busy = false; notice = "Could not store the attachment." }; return@execute }
                val text = caption.ifBlank { "[file] ${sealed.ref.name}" }
                val r = repo.update { s -> messenger.compose(s, contactId, text, sealed.ref) }
                main.post {
                    busy = false
                    if (r is ComposeResult.Ok) { drafts.remove(contactId); transport?.let { dispatch(r.message, it) }; notice = "Attachment encrypted. Send the encrypted file too (message menu)." }
                    else { notice = "Could not send."; exec.execute { graph.attachments.delete(sealed.ref.id) } }
                }
            } catch (e: Exception) { main.post { busy = false; notice = "Attachment failed (${e.javaClass.simpleName})." } }
        }
    }

    fun attachmentBlob(id: String): ByteArray? = graph.attachments.read(id)

    /** Receiving side: the user picked the encrypted .phdatt file that goes with a message. */
    fun importAttachment(uri: Uri) {
        exec.execute {
            try {
                val blob = readUri(uri, Limits.MAX_ATTACHMENT_BYTES.toInt() + 64)
                val id = blob?.let { AttachmentCrypto.peekId(it) }
                val msg = id?.let { messenger.findAttachmentMessage(repo.load().let { r -> (r as? LoadResult.Loaded)?.state ?: VaultState() }, it) }
                val ref = msg?.attachment
                if (blob == null || ref == null) { main.post { notice = "That file does not belong to any message you received." }; return@execute }
                when (val o = AttachmentCrypto.open(blob, ref)) {
                    is AttachmentOpen.Ok -> { graph.attachments.write(ref.id, blob); repo.update { s -> messenger.markAttachmentAvailable(s, ref.id) to Unit }; main.post { notice = "Attachment verified and stored." } }
                    is AttachmentOpen.Err -> main.post { notice = "Attachment rejected: " + attachmentError(o.error) }
                }
            } catch (e: Exception) { main.post { notice = "Import failed (${e.javaClass.simpleName})." } }
        }
    }

    private fun attachmentError(e: AttachmentError) = when (e) {
        AttachmentError.HASH_MISMATCH, AttachmentError.DECRYPT_FAILED -> "modified or wrong file"
        AttachmentError.WRONG_ATTACHMENT -> "belongs to a different message"
        AttachmentError.TOO_LARGE -> "too large"
        AttachmentError.FORMAT -> "not an attachment file"
    }

    /** Writes a DECRYPTED copy to a location the user chose (explicit action; the copy is outside this app's protection). */
    fun saveAttachment(messageId: String, dest: Uri) {
        exec.execute {
            try {
                val s = (repo.load() as? LoadResult.Loaded)?.state ?: return@execute
                val ref = s.messages.firstOrNull { it.id == messageId }?.attachment ?: return@execute
                val blob = graph.attachments.read(ref.id) ?: run { main.post { notice = "Attachment file is missing." }; return@execute }
                val o = AttachmentCrypto.open(blob, ref)
                if (o is AttachmentOpen.Ok) {
                    getApplication<Application>().contentResolver.openOutputStream(dest, "wt")?.use { it.write(o.bytes) }
                    main.post { notice = "Decrypted copy saved. It is no longer protected by this app." }
                } else main.post { notice = "Attachment failed verification." }
            } catch (e: Exception) { main.post { notice = "Save failed (${e.javaClass.simpleName})." } }
        }
    }

    // ---- housekeeping / filters / settings --------------------------------------------------------------------------
    fun markRead(contactId: String) { if (vault.thread(contactId).any { !it.read }) change { messenger.markRead(it, contactId) } }
    fun deleteMessage(id: String) = mutateOrphans { messenger.deleteMessage(it, id) }
    fun clearConversation(contactId: String) = mutateOrphans { messenger.clearConversation(it, contactId) }
    fun deleteContact(contactId: String) { mutateOrphans { messenger.deleteContact(it, contactId) }; stack.removeAll { it is Route.Chat || it is Route.ContactDetail || it is Route.Verify }; if (stack.isEmpty()) stack.add(Route.Contacts) }
    private fun mutateOrphans(work: (VaultState) -> VaultState) =
        mutate({ s -> val n = work(s); n to messenger.orphanedAttachments(s, n) }) { ids -> if (ids.isNotEmpty()) exec.execute { ids.forEach(graph.attachments::delete) } }

    fun approve(id: String) = change { messenger.approve(it, id) }
    fun revoke(id: String) = change { messenger.revoke(it, id) }
    fun setVerified(id: String, v: Boolean) = change { messenger.setVerified(it, id, v) }
    fun verifyWithCode(id: String, scanned: String) = mutate({ s -> messenger.verifyWithCode(s, id, scanned) }) { ok ->
        notice = if (ok) "Verified: fingerprints match." else "MISMATCH: that code does not match this contact. Do not trust this identity."
    }
    fun block(id: String) = change { messenger.block(it, id) }
    fun unblock(keyIdHex: String) = change { messenger.unblock(it, keyIdHex) }
    fun blockKeyId(keyIdHex: String) = change { messenger.blockKeyId(it, keyIdHex) }
    fun declineRequest(id: String, block: Boolean) = change { messenger.declineRequest(it, id, block) }
    fun dismissUnknown(keyIdHex: String, block: Boolean) = change { messenger.dismissUnknown(it, keyIdHex, block) }
    fun setVaulted(id: String, v: Boolean) = change { messenger.setVaulted(it, id, v) }
    fun setAutoDelete(millis: Long) = change { messenger.setAutoDeleteMillis(it, millis) }
    fun setVaultRetention(millis: Long) = change { messenger.setVaultRetentionMillis(it, millis) }
    fun setContactRetention(id: String, millis: Long?) = change { messenger.setContactRetention(it, id, millis) }
    fun setDeleteUnread(v: Boolean) = change { messenger.setDeleteUnread(it, v) }
    fun setSendReceipts(v: Boolean) = change { messenger.setSendReceipts(it, v) }

    fun cleanupNow(confirmed: Boolean) {
        exec.execute {
            val r = try { graph.runCleanup(confirmed) } catch (e: Exception) { null }
            main.post {
                notice = when {
                    r == null -> "Cleanup could not run."
                    r.outcome == CleanupOutcome.DELETED -> "Deleted ${r.deletedMessages} message(s)."
                    r.outcome == CleanupOutcome.NOTHING_TO_DELETE -> "Nothing to delete."
                    r.outcome == CleanupOutcome.HELD_FOR_CONFIRMATION -> "${r.held} messages are due for deletion. Confirm to proceed."
                    else -> "Paused: the device clock looks wrong (${r.clockCheck}). Nothing was deleted. Fix the clock, or confirm deletion if the clock is right."
                }
            }
        }
    }

    // ---- app settings -----------------------------------------------------------------------------------------------
    fun setTheme(mode: String) { themeMode = mode; prefs.edit().putString(KEY_THEME, mode).apply() }
    fun enableLock(v: Boolean) { lockEnabled = v; prefs.edit().putBoolean(KEY_LOCK, v).apply() }
    fun setLockTimeout(seconds: Int) { lockTimeoutSeconds = seconds; prefs.edit().putInt(KEY_TIMEOUT, seconds).apply() }
    fun chooseTransport(k: TransportKind) { defaultTransport = k; prefs.edit().putString(KEY_TRANSPORT, k.name).apply() }

    // ---- backup / recovery ------------------------------------------------------------------------------------------
    fun createBackup(dest: Uri, password: CharArray, includeMessages: Boolean) {
        busy = true
        exec.execute {
            val msg = try {
                val state = (repo.load() as? LoadResult.Loaded)?.state ?: return@execute
                when (val r = Backup.create(state, password, includeMessages, System.currentTimeMillis())) {
                    is BackupResult.Ok -> {
                        getApplication<Application>().contentResolver.openOutputStream(dest, "wt")?.use { it.write(r.value) } ?: error("no stream")
                        "Backup written. Test it with “Verify backup”. Keep the password: it cannot be recovered."
                    }
                    is BackupResult.Err -> "Backup refused: ${r.error.name.lowercase().replace('_', ' ')}."
                }
            } catch (e: Exception) { "Backup failed (${e.javaClass.simpleName})." } finally { password.fill('\u0000') }
            main.post { busy = false; notice = msg }
        }
    }

    fun verifyBackup(src: Uri, password: CharArray) {
        busy = true
        exec.execute {
            val msg = try {
                val bytes = readUri(src, 64 * 1024 * 1024) ?: error("too large")
                when (val r = Backup.verify(bytes, password)) {
                    is BackupResult.Ok -> "Backup OK: identity “${r.value.identityName}”, ${r.value.contacts} contacts, ${r.value.messages} messages, ${r.value.blocked} blocked."
                    is BackupResult.Err -> "Backup NOT valid: wrong password or damaged file."
                }
            } catch (e: Exception) { "Could not read the file (${e.javaClass.simpleName})." } finally { password.fill('\u0000') }
            main.post { busy = false; notice = msg }
        }
    }

    fun restoreBackup(src: Uri, password: CharArray) {
        busy = true
        exec.execute {
            val msg = try {
                val bytes = readUri(src, 64 * 1024 * 1024) ?: error("too large")
                when (val r = Backup.restore(bytes, password)) {
                    is BackupResult.Ok -> { repo.replace(r.value); graph.attachments.sweep(r.value.messages.mapNotNull { it.attachment?.id }.toSet()); "Backup restored." }
                    is BackupResult.Err -> "Restore refused: wrong password or damaged file. Nothing was changed."
                }
            } catch (e: Exception) { "Restore failed (${e.javaClass.simpleName}). Nothing was changed." } finally { password.fill('\u0000') }
            main.post { busy = false; notice = msg; switchTab(Route.Home) }
        }
    }

    private companion object {
        const val KEY_THEME = "theme"; const val KEY_LOCK = "lock"; const val KEY_TIMEOUT = "timeout"; const val KEY_TRANSPORT = "transport"
    }
}
