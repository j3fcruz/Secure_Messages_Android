package com.patronhubdevs.securemessages.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.patronhubdevs.securemessages.AppGraph
import com.patronhubdevs.securemessages.messaging.Assurance
import com.patronhubdevs.securemessages.messaging.Contact
import com.patronhubdevs.securemessages.messaging.Delivery
import com.patronhubdevs.securemessages.messaging.NameRules
import com.patronhubdevs.securemessages.messaging.StoredMessage
import com.patronhubdevs.securemessages.messaging.Transport
import com.patronhubdevs.securemessages.messaging.TransportDisclosure
import com.patronhubdevs.securemessages.messaging.TransportKind
import com.patronhubdevs.securemessages.messaging.Trust
import com.patronhubdevs.securemessages.transport.shareBlob

// ---- 1. Onboarding ----------------------------------------------------------------------------------------------------
@Composable
fun OnboardingScreen(vm: MessengerViewModel) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(com.patronhubdevs.securemessages.R.drawable.ic_logo_mail_lock), null, Modifier.size(96.dp))
        Text("Secure Messages", style = MaterialTheme.typography.headlineMedium)
        Text("Offline, end-to-end encrypted messages you carry yourself.", style = MaterialTheme.typography.titleMedium)
        InfoCard("How it works", "Messages are encrypted on this phone and become a block of text. You send that text with any app you like (SMS, chat, e-mail, QR code). The recipient pastes it here and only their phone can open it.")
        InfoCard("Be honest about trust", "A message is only as private as the identity you verified. Compare fingerprints in person (or by QR) with each contact. Unverified contacts are marked clearly.")
        InfoCard("Limits", "There is no server, no account and no recovery: lose your identity without a backup and it is gone. The app that carries your text can see who you talk to and when.")
        Button(onClick = { vm.navigate(Route.CreateIdentity) }, Modifier.fillMaxWidth()) { Text("Get started") }
        TextButton(onClick = { vm.navigate(Route.Backup) }, Modifier.fillMaxWidth()) { Text("Restore from a backup instead") }
    }
}

// ---- 2. Create identity -----------------------------------------------------------------------------------------------
@Composable
fun CreateIdentityScreen(vm: MessengerViewModel) {
    var name by remember { mutableStateOf("") }
    ScreenScaffold("Create identity", onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            Text("Choose the name your contacts will see. It is not proof of who you are: the fingerprint is.")
            OutlinedTextField(
                name, { name = it }, label = { Text("Display name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                isError = name.isNotEmpty() && !NameRules.isValid(name.trim()),
                supportingText = { Text("Up to ${NameRules.MAX_LENGTH} characters") },
            )
            InfoCard("What gets created", "Two P-256 key pairs (one for encryption, one for signatures) generated on this phone. Your vault is sealed with a non-exportable key in the Android Keystore.")
            Button(onClick = { vm.createIdentity(name) }, enabled = NameRules.isValid(name.trim()), modifier = Modifier.fillMaxWidth()) { Text("Create identity") }
        }
    }
}

// ---- 3. Home / conversations ------------------------------------------------------------------------------------------
class Conversation(val contact: Contact, val last: StoredMessage?, val unread: Int)

fun conversations(vm: MessengerViewModel, vaulted: Boolean, query: String): List<Conversation> {
    val q = query.trim().lowercase()
    return vm.vault.contacts.filter { it.vaulted == vaulted && it.trust == Trust.APPROVED }.mapNotNull { c ->
        val thread = vm.vault.thread(c.id)
        val matches = q.isEmpty() || c.name.lowercase().contains(q) || thread.any { it.body.lowercase().contains(q) }
        if (!matches) null else Conversation(c, thread.lastOrNull(), vm.vault.unread(c.id))
    }.sortedByDescending { it.last?.timestampMillis ?: it.contact.addedAtMillis }
}

fun previewOf(m: StoredMessage?): String = when {
    m == null -> "No messages yet"
    else -> (if (m.outgoing) "You: " else "") + (if (m.attachment != null) "[file] " else "") + m.body.replace('\n', ' ')
}

@Composable
fun ConversationRow(c: Conversation, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(c.contact.name)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.contact.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp)); AssuranceBadge(c.contact.assurance)
            }
            Text(previewOf(c.last), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            c.last?.let { Text(formatShort(it.timestampMillis), style = MaterialTheme.typography.labelSmall) }
            if (c.unread > 0) Badge { Text("${c.unread}") }
        }
    }
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, hint: String) {
    OutlinedTextField(
        value, onChange, singleLine = true, placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = { if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Clear, "Clear") } },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(28.dp),
    )
}

@Composable
fun HomeScreen(vm: MessengerViewModel) {
    val list = conversations(vm, vaulted = false, query = vm.query)
    val paste = rememberPaste(vm)
    ScreenScaffold(
        "Chats", onBack = null,
        actions = { TextButton(onClick = paste) { Text("Paste") } },
        floating = { ExtendedFloatingActionButton(onClick = { vm.navigate(Route.NewConversation) }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("New") }) },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            if (vm.vault.contacts.isNotEmpty()) SearchField(vm.query, { vm.query = it }, "Search chats and messages")
            if (list.isEmpty()) {
                EmptyState(
                    Icons.Default.Email,
                    if (vm.query.isNotEmpty()) "No matches" else "No conversations yet",
                    if (vm.query.isNotEmpty()) "Nothing matches “${vm.query}”." else "Add a contact by scanning their QR code or pasting their contact card. Then verify their fingerprint.",
                ) { if (vm.query.isEmpty()) Button(onClick = { vm.navigate(Route.NewConversation) }) { Text("Add a contact") } }
            } else LazyColumn {
                items(list, key = { it.contact.id }) { c -> ConversationRow(c) { vm.navigate(Route.Chat(c.contact.id)) }; HorizontalDivider() }
            }
        }
    }
}

/** Reads the clipboard only when the user taps Paste, then lets the engine decide what the text is. */
@Composable
fun rememberPaste(vm: MessengerViewModel): () -> Unit {
    val ctx = LocalContext.current
    return {
        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
        if (text.isNullOrBlank()) vm.say("Clipboard is empty.") else vm.ingest(text)
    }
}

// ---- 4. Chat ----------------------------------------------------------------------------------------------------------
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(vm: MessengerViewModel, contactId: String) {
    val contact = vm.vault.contact(contactId)
    if (contact == null) { LaunchedEffect(Unit) { vm.back() }; return }
    val transports = rememberTransports(vm)
    val ctx = LocalContext.current
    val graph = remember { AppGraph.get(ctx) }
    val thread = vm.vault.thread(contactId).filter { !it.hidden }
    val draft = vm.drafts[contactId] ?: ""
    val listState = rememberLazyListState()
    var menu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var actionFor by remember { mutableStateOf<StoredMessage?>(null) }
    var search by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    val shown = if (search.isBlank()) thread else thread.filter { it.body.contains(search, ignoreCase = true) }

    LaunchedEffect(thread.size) { if (shown.isNotEmpty()) listState.scrollToItem(shown.size - 1); vm.markRead(contactId) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.attach(contactId, uri, draft, transports[vm.defaultTransport])
    }
    val importAtt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importAttachment(uri) }
    var saveFor by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val id = saveFor; saveFor = null
        if (uri != null && id != null) vm.saveAttachment(id, uri)
    }

    ScreenScaffold(
        contact.name, onBack = { vm.back() },
        actions = {
            IconButton(onClick = { searching = !searching; if (!searching) search = "" }) { Icon(Icons.Default.Search, "Search") }
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("Contact & verification") }, onClick = { menu = false; vm.navigate(Route.ContactDetail(contactId)) })
                DropdownMenuItem(text = { Text("Send delivery receipts") }, onClick = { menu = false; transports[vm.defaultTransport]?.let { vm.sendReceipts(contactId, it) } })
                DropdownMenuItem(text = { Text("Clear conversation") }, onClick = { menu = false; confirmClear = true })
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            if (searching) SearchField(search, { search = it }, "Search in this chat")
            if (contact.assurance != Assurance.VERIFIED) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().clickable { vm.navigate(Route.Verify(contactId)) }) {
                    Text(
                        if (contact.assurance == Assurance.KEY_CHANGED) "This contact's key changed. Verify the new fingerprint before trusting messages."
                        else "Not verified: this chat is encrypted, but you cannot be sure who holds the key. Tap to verify.",
                        Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Box(Modifier.weight(1f)) {
                if (shown.isEmpty()) EmptyState(Icons.Default.Email, "No messages", if (search.isBlank()) "Write a message below. It is encrypted, then handed to the app you choose." else "No match.")
                else LazyColumn(state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(shown, key = { it.id }) { m -> Bubble(m, onLongPress = { actionFor = m }, onAction = { actionFor = m }) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                IconButton(onClick = { pick.launch(arrayOf("*/*")) }) { Icon(Icons.Default.Add, "Attach file") }
                OutlinedTextField(
                    draft, { vm.drafts[contactId] = it }, modifier = Modifier.weight(1f), placeholder = { Text("Message") },
                    maxLines = 5, shape = RoundedCornerShape(24.dp),
                )
                IconButton(onClick = { vm.send(contactId, draft, transports[vm.defaultTransport]) }, enabled = draft.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Encrypt and send") }
            }
            Text(
                "Handed to: ${transports[vm.defaultTransport]?.label}. ${TransportDisclosure.SHORT}",
                Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline,
            )
        }
    }

    actionFor?.let { m ->
        MessageActions(
            m, transports,
            onDismiss = { actionFor = null },
            onSendVia = { t -> if (m.delivery == Delivery.FAILED) vm.retry(m.id, t) else vm.dispatch(m, t) },
            onDelete = { vm.deleteMessage(m.id) },
            onShareAttachment = { m.attachment?.let { a -> vm.attachmentBlob(a.id)?.let { b -> shareBlob(ctx, graph.exportDir, "attachment-${a.id.take(8)}.phdatt", b) } ?: vm.say("Encrypted file not available.") } },
            onImportAttachment = { importAtt.launch(arrayOf("*/*")) },
            onSaveAttachment = { saveFor = m.id; save.launch(m.attachment?.name ?: "file") },
        )
    }
    if (confirmClear) ConfirmDialog("Clear conversation?", "Deletes all messages and attachments of this chat from this phone. Copies the other person or other apps hold are not affected.", "Clear", { vm.clearConversation(contactId) }, { confirmClear = false }, destructive = true)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: StoredMessage, onLongPress: () -> Unit, onAction: () -> Unit) {
    val mine = m.outgoing
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Surface(
            color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = if (mine) 16.dp else 4.dp, bottomEnd = if (mine) 4.dp else 16.dp),
            modifier = Modifier.widthIn(max = 300.dp).combinedClickable(onClick = onAction, onLongClick = onLongPress),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(m.body)
                m.attachment?.let { Text("[file] ${it.name} (${it.size / 1024 + 1} KiB)" + if (!mine && !it.available) " — encrypted file not imported" else "", style = MaterialTheme.typography.labelMedium) }
                Text(
                    formatShort(m.timestampMillis) + if (mine) "  " + deliveryLabel(m) else "",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (m.delivery == Delivery.FAILED) Text(m.lastError ?: "failed", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

private fun deliveryLabel(m: StoredMessage) = when (m.delivery) {
    Delivery.QUEUED -> "● Queued (not sent yet)"
    Delivery.HANDED_OFF -> "✓ Handed off (not proof of delivery)"
    Delivery.DELIVERED -> "✓✓ Delivered (signed receipt)"
    Delivery.FAILED -> "! Failed"
    Delivery.RECEIVED -> ""
}

@Composable
private fun MessageActions(
    m: StoredMessage, transports: Map<TransportKind, Transport>, onDismiss: () -> Unit, onSendVia: (Transport) -> Unit,
    onDelete: () -> Unit, onShareAttachment: () -> Unit, onImportAttachment: () -> Unit, onSaveAttachment: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Message") },
        text = {
            Column {
                if (m.outgoing && m.wire != null) {
                    Text("Send the encrypted text via:", style = MaterialTheme.typography.labelLarge)
                    transports.values.forEach { t ->
                        TextButton(onClick = { onSendVia(t); onDismiss() }) { Text(t.label) }
                        Text(t.exposure, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                    Text("Attempts: ${m.attempts}" + (m.lastTransport?.let { " · last: $it" } ?: ""), style = MaterialTheme.typography.labelSmall)
                }
                m.attachment?.let { a ->
                    if (m.outgoing) TextButton(onClick = { onShareAttachment(); onDismiss() }) { Text("Send encrypted file") }
                    else if (!a.available) TextButton(onClick = { onImportAttachment(); onDismiss() }) { Text("Import encrypted file…") }
                    else TextButton(onClick = { onSaveAttachment(); onDismiss() }) { Text("Save decrypted copy…") }
                }
                TextButton(onClick = { onDelete(); onDismiss() }) { Text("Delete from this phone", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

// ---- 5. New conversation ----------------------------------------------------------------------------------------------
@Composable
fun NewConversationScreen(vm: MessengerViewModel) {
    var text by remember { mutableStateOf("") }
    val paste = rememberPaste(vm)
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            vm.addContact(LocalFileReader.readText(vm, uri))
        }.onFailure { vm.say("Could not read that file.") }
    }
    ScreenScaffold("New conversation", onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            Text("Add the person you want to talk to. You need their contact card (public, safe to share).")
            Button(onClick = { vm.navigate(Route.Scan(ScanPurpose.ANY)) }, Modifier.fillMaxWidth()) { Text("Scan their QR code") }
            OutlinedButton(onClick = { vm.navigate(Route.QrExchange) }, Modifier.fillMaxWidth()) { Text("Show my QR code") }
            OutlinedButton(onClick = paste, Modifier.fillMaxWidth()) { Text("Paste from clipboard") }
            OutlinedButton(onClick = { file.launch(arrayOf("text/*", "*/*")) }, Modifier.fillMaxWidth()) { Text("Import card file") }
            HorizontalDivider()
            OutlinedTextField(text, { text = it }, label = { Text("…or paste a PHDCARD1 card here") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
            Button(onClick = { vm.addContact(text) }, enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Add contact") }
            InfoCard("Safe by default", "Adding a card does NOT make someone trusted. Verify their fingerprint in person or by QR before relying on the chat.")
        }
    }
}

internal object LocalFileReader {
    /** Reads at most 16 KiB of text (a card or message token is far smaller); larger files are cut, then rejected by the parser. */
    fun readText(vm: MessengerViewModel, uri: android.net.Uri): String {
        val app = vm.getApplication<android.app.Application>()
        return app.contentResolver.openInputStream(uri)?.use { s ->
            val buf = ByteArray(16_384)
            var n = 0
            while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
            String(buf, 0, n, Charsets.UTF_8)
        } ?: error("no stream")
    }
}
