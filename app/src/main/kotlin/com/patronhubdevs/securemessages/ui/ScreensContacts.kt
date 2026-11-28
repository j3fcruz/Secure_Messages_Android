package com.patronhubdevs.securemessages.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patronhubdevs.securemessages.messaging.Assurance
import com.patronhubdevs.securemessages.messaging.TransportDisclosure
import com.patronhubdevs.securemessages.messaging.TransportKind
import com.patronhubdevs.securemessages.messaging.Trust
import com.patronhubdevs.securemessages.messaging.VerificationCode

// ---- 6. Contacts ------------------------------------------------------------------------------------------------------
@Composable
fun ContactsScreen(vm: MessengerViewModel) {
    val q = vm.query.trim().lowercase()
    val list = vm.vault.contacts.filter { q.isEmpty() || it.name.lowercase().contains(q) }.sortedBy { it.name.lowercase() }
    ScreenScaffold(
        "Contacts", onBack = null,
        actions = {
            TextButton(onClick = { vm.navigate(Route.Whitelist) }) { Text("Allowed") }
            TextButton(onClick = { vm.navigate(Route.Blacklist) }) { Text("Blocked") }
        },
        floating = { ExtendedFloatingActionButton(onClick = { vm.navigate(Route.NewConversation) }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add") }) },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            if (vm.vault.contacts.isNotEmpty()) SearchField(vm.query, { vm.query = it }, "Search contacts")
            if (list.isEmpty()) EmptyState(Icons.Default.Person, "No contacts", "Contacts appear here after you import their card.") {
                Button(onClick = { vm.navigate(Route.NewConversation) }) { Text("Add a contact") }
            } else LazyColumn {
                items(list, key = { it.id }) { c ->
                    Row(Modifier.fillMaxWidth().clickable { vm.navigate(Route.ContactDetail(c.id)) }.padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(c.name); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name, style = MaterialTheme.typography.titleMedium)
                            Text(c.fingerprint.display.take(14) + "…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            AssuranceBadge(c.assurance)
                            if (c.trust == Trust.PENDING) Text("Request", style = MaterialTheme.typography.labelSmall)
                            if (c.nameClash) Text("Same name as another contact", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
fun ContactDetailScreen(vm: MessengerViewModel, id: String) {
    val c = vm.vault.contact(id)
    if (c == null) { androidx.compose.runtime.LaunchedEffect(Unit) { vm.back() }; return }
    var retention by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    ScreenScaffold(c.name, onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            Row(verticalAlignment = Alignment.CenterVertically) { Avatar(c.name, 56); Spacer(Modifier.width(12.dp)); Column { Text(c.name, style = MaterialTheme.typography.titleLarge); AssuranceBadge(c.assurance) } }
            if (c.assurance == Assurance.KEY_CHANGED) InfoCard("Key changed", "This contact's keys changed (they rotated their identity, or someone is impersonating them). Verify the new fingerprint in person before trusting new messages.", warning = true)
            if (c.nameClash) InfoCard("Duplicate name", "Another contact has the same display name. Names prove nothing: compare fingerprints.", warning = true)
            SectionHeader("Fingerprint"); Mono(c.fingerprint.display)
            Text("Added ${formatFull(c.addedAtMillis)}" + (c.verifiedAtMillis?.let { " · verified ${formatFull(it)}" } ?: ""), style = MaterialTheme.typography.bodySmall)
            Button(onClick = { vm.navigate(Route.Verify(id)) }, Modifier.fillMaxWidth()) { Text(if (c.verified) "Re-verify fingerprint" else "Verify fingerprint") }
            if (c.trust == Trust.APPROVED) Button(onClick = { vm.navigate(Route.Chat(id)) }, Modifier.fillMaxWidth()) { Text("Open chat") }
            SectionHeader("Trust list")
            if (c.trust == Trust.APPROVED) OutlinedButton(onClick = { vm.revoke(id) }, Modifier.fillMaxWidth()) { Text("Remove from allowed list (messages become requests)") }
            else OutlinedButton(onClick = { vm.approve(id) }, Modifier.fillMaxWidth()) { Text("Allow this contact") }
            OutlinedButton(onClick = { confirmBlock = true }, Modifier.fillMaxWidth()) { Text("Block (blacklist)") }
            SectionHeader("Privacy")
            OutlinedButton(onClick = { vm.setVaulted(id, !c.vaulted) }, Modifier.fillMaxWidth()) { Text(if (c.vaulted) "Move out of private vault" else "Move chat into private vault") }
            OutlinedButton(onClick = { retention = true }, Modifier.fillMaxWidth()) { Text("Auto-delete: ${describeRetention(c.retentionMillis)}") }
            OutlinedButton(onClick = { confirmDelete = true }, Modifier.fillMaxWidth()) { Text("Delete contact and chat", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (retention) RetentionDialog("Auto-delete for ${c.name}", c.retentionMillis, true, { vm.setContactRetention(id, it) }, { retention = false })
    if (confirmDelete) ConfirmDialog("Delete contact?", "Removes ${c.name} and all messages. Their future messages will become requests again.", "Delete", { vm.deleteContact(id) }, { confirmDelete = false }, true)
    if (confirmBlock) ConfirmDialog("Block ${c.name}?", "Their messages are rejected before decryption and their chat is deleted. You can unblock them later under Blocked.", "Block", { vm.block(id) }, { confirmBlock = false }, true)
}

// ---- 7. Contact verification ------------------------------------------------------------------------------------------
@Composable
fun VerifyScreen(vm: MessengerViewModel, id: String) {
    val c = vm.vault.contact(id)
    if (c == null) { androidx.compose.runtime.LaunchedEffect(Unit) { vm.back() }; return }
    var code by remember { mutableStateOf("") }
    ScreenScaffold("Verify ${c.name}", onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            Text("Do this in person or over a channel you already trust (a call to a number you know). Never over the same chat you are checking.")
            SectionHeader("Their fingerprint (as stored here)"); Mono(c.fingerprint.display)
            Text("Ask ${c.name} to open Identity on their phone and read out THEIR fingerprint. Every group of characters must match.", style = MaterialTheme.typography.bodySmall)
            SectionHeader("Faster: compare by code")
            Button(onClick = { vm.navigate(Route.Scan(ScanPurpose.VERIFY)) }, Modifier.fillMaxWidth()) { Text("Scan ${c.name}'s verification QR") }
            OutlinedTextField(code, { code = it }, label = { Text("or paste their PHDVER1 code") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedButton(onClick = { vm.verifyWithCode(id, code) }, enabled = code.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Check code") }
            SectionHeader("Manual confirmation")
            if (c.verified) {
                InfoCard("Verified", "You confirmed this fingerprint" + (c.verifiedAtMillis?.let { " on ${formatFull(it)}" } ?: "") + ".")
                OutlinedButton(onClick = { vm.setVerified(id, false) }, Modifier.fillMaxWidth()) { Text("Remove verified status") }
            } else Button(onClick = { vm.setVerified(id, true) }, Modifier.fillMaxWidth()) { Text("The fingerprints match: mark verified") }
            InfoCard("Why this matters", "Without verification an attacker who swaps the card in transit could read your messages. A fingerprint is the only proof of identity; names and phone numbers are not.")
        }
    }
}

// ---- 8. QR identity exchange ------------------------------------------------------------------------------------------
@Composable
fun QrExchangeScreen(vm: MessengerViewModel) {
    val card = remember(vm.vault.identity) { vm.vault.identity?.let { com.patronhubdevs.securemessages.messaging.ContactCards.encode(it) } }
    val transports = rememberTransports(vm)
    ScreenScaffold("My QR code", onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            if (card == null) { Text("Create your identity first."); return@ScrollColumn }
            Text("Let the other person scan this, then scan theirs. The card is public: it contains your name and public keys, nothing secret.")
            QrImage(card, Modifier.fillMaxWidth())
            Mono(vm.vault.identity!!.fingerprint.display)
            Button(onClick = { vm.navigate(Route.Scan(ScanPurpose.ANY)) }, Modifier.fillMaxWidth()) { Text("Scan their code") }
            OutlinedButton(onClick = { transports[TransportKind.SHARE_SHEET]?.let(vm::shareIdentity) }, Modifier.fillMaxWidth()) { Text("Share card as text…") }
            OutlinedButton(onClick = { transports[TransportKind.CLIPBOARD]?.let(vm::shareIdentity); vm.say("Card copied.") }, Modifier.fillMaxWidth()) { Text("Copy card") }
            OutlinedButton(onClick = { transports[TransportKind.FILE_EXPORT]?.let(vm::shareIdentity) }, Modifier.fillMaxWidth()) { Text("Export card file…") }
            InfoCard("After exchanging", "Scanning only adds the card. Verify the fingerprint with each contact before you trust them. " + TransportDisclosure.METADATA)
        }
    }
}

// ---- 9. Whitelist -----------------------------------------------------------------------------------------------------
@Composable
fun WhitelistScreen(vm: MessengerViewModel) {
    val allowed = vm.vault.contacts.filter { it.trust == Trust.APPROVED }.sortedBy { it.name.lowercase() }
    ScreenScaffold("Allowed contacts", onBack = { vm.back() }) { pad ->
        Column(Modifier.padding(pad)) {
            Text("Messages from these contacts go straight to your chats. Everyone else needs your approval, and blocked identities are always rejected first.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
            if (allowed.isEmpty()) EmptyState(Icons.Default.Person, "Nobody allowed yet", "Add a contact to allow messages from them.")
            else LazyColumn {
                items(allowed, key = { it.id }) { c ->
                    Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(c.name, 40); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f).clickable { vm.navigate(Route.ContactDetail(c.id)) }) { Text(c.name); AssuranceBadge(c.assurance) }
                        TextButton(onClick = { vm.revoke(c.id) }) { Text("Remove") }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

// ---- 10. Blacklist ----------------------------------------------------------------------------------------------------
@Composable
fun BlacklistScreen(vm: MessengerViewModel) {
    var keyId by remember { mutableStateOf("") }
    val valid = Regex("[0-9a-fA-F]{16}").matches(keyId.trim())
    ScreenScaffold("Blocked identities", onBack = { vm.back() }) { pad ->
        Column(Modifier.padding(pad)) {
            Text("Blocked identities are matched by key id and rejected BEFORE decryption. Nothing from them is stored except a counter. Block always wins over allow.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(keyId, { keyId = it.filter { ch -> ch.isLetterOrDigit() }.take(16) }, label = { Text("Block by key id (16 hex)") }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.blockKeyId(keyId.trim().lowercase()); keyId = "" }, enabled = valid) { Text("Block") }
            }
            if (vm.vault.blocked.isEmpty()) EmptyState(Icons.Default.Close, "Nobody blocked", "Block a contact from their details, or from a message request.")
            else LazyColumn {
                items(vm.vault.blocked, key = { it.keyIdHex }) { b ->
                    Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(b.name ?: "Unknown sender", style = MaterialTheme.typography.titleSmall)
                            Mono(b.keyIdHex)
                            Text("Blocked ${formatFull(b.blockedAtMillis)} · ${b.rejectedCount} message(s) rejected", style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = { vm.unblock(b.keyIdHex) }) { Text("Unblock") }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

// ---- 11. Message requests ---------------------------------------------------------------------------------------------
@Composable
fun RequestsScreen(vm: MessengerViewModel) {
    val pending = vm.vault.contacts.filter { it.trust == Trust.PENDING }
    val unknown = vm.vault.unknownRequests
    ScreenScaffold("Message requests", onBack = null) { pad ->
        if (pending.isEmpty() && unknown.isEmpty()) {
            Column(Modifier.padding(pad)) { EmptyState(Icons.Default.CheckCircle, "No requests", "Messages from people you have not allowed wait here. Nothing is opened for blocked senders.") }
        } else LazyColumn(Modifier.padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(pending, key = { "p" + it.id }) { c ->
                val waiting = vm.vault.thread(c.id).count { !it.outgoing }
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoCard(c.name, "Not in your allowed list. ${if (waiting > 0) "$waiting message(s) waiting. " else ""}Fingerprint: ${c.fingerprint.display}")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.approve(c.id) }) { Text("Allow") }
                    OutlinedButton(onClick = { vm.navigate(Route.ContactDetail(c.id)) }) { Text("Details") }
                    OutlinedButton(onClick = { vm.declineRequest(c.id, false) }) { Text("Decline") }
                    OutlinedButton(onClick = { vm.declineRequest(c.id, true) }) { Text("Block") }
                }
              }
            }
            items(unknown, key = { "u" + it.keyIdHex }) { u ->
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoCard("Unknown sender", "Encrypted message from key id ${u.keyIdHex}, received ${formatFull(u.receivedAtMillis)}. It stays sealed: import this person's contact card to read it.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.navigate(Route.NewConversation) }) { Text("Import card") }
                    OutlinedButton(onClick = { vm.dismissUnknown(u.keyIdHex, false) }) { Text("Dismiss") }
                    OutlinedButton(onClick = { vm.dismissUnknown(u.keyIdHex, true) }) { Text("Block") }
                }
              }
            }
        }
    }
}
