package com.patronhubdevs.securemessages.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.patronhubdevs.securemessages.messaging.Assurance
import com.patronhubdevs.securemessages.messaging.Limits
import com.patronhubdevs.securemessages.messaging.TransportDisclosure
import com.patronhubdevs.securemessages.messaging.TransportKind

@Composable
private fun SettingRow(title: String, subtitle: String? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleSmall); Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Switch(checked, onChange)
    }
}

// ---- 17. App settings (also the hub for the other management screens) ---------------------------------------------------
@Composable
fun SettingsScreen(vm: MessengerViewModel) {
    ScreenScaffold("Settings", onBack = null) { pad ->
        ScrollColumn(pad) {
            SectionHeader("Security")
            SettingRow("Security dashboard", "Verification status, rejected messages, key lifecycle") { vm.navigate(Route.Security) }
            SettingRow("Identity & keys", "Fingerprint, share your card, rotate keys") { vm.navigate(Route.Identity) }
            SettingRow("Backup & recovery", "Encrypted, password-protected backup file") { vm.navigate(Route.Backup) }
            SettingRow("Auto-delete", "Currently: ${describeRetention(vm.vault.autoDeleteMillis)}") { vm.navigate(Route.AutoDelete) }
            SettingRow("Allowed contacts", null) { vm.navigate(Route.Whitelist) }
            SettingRow("Blocked identities", "${vm.vault.blocked.size} blocked") { vm.navigate(Route.Blacklist) }
            HorizontalDivider()
            SectionHeader("App lock")
            SwitchRow("Require screen lock", if (vm.deviceSecure) "Ask for your PIN, pattern or biometric when the app starts and after it was in the background." else "Your device has no screen lock, so this has no effect. Set a PIN or password in Android settings.", vm.lockEnabled, vm::enableLock)
            if (vm.lockEnabled && vm.deviceSecure) {
                Text("Lock after leaving the app for:", style = MaterialTheme.typography.labelLarge)
                listOf(0 to "Immediately", 30 to "30 seconds", 60 to "1 minute", 300 to "5 minutes").forEach { (s, label) ->
                    Row(Modifier.fillMaxWidth().clickable { vm.setLockTimeout(s) }, verticalAlignment = Alignment.CenterVertically) { RadioButton(vm.lockTimeoutSeconds == s, { vm.setLockTimeout(s) }); Text(label) }
                }
            }
            HorizontalDivider()
            SectionHeader("Messaging")
            SwitchRow("Send delivery receipts", "Signed receipts travel inside your next reply and tell the sender their message arrived.", vm.vault.sendReceipts, vm::setSendReceipts)
            Text("Default way to send:", style = MaterialTheme.typography.labelLarge)
            listOf(TransportKind.SHARE_SHEET to "Share sheet", TransportKind.CLIPBOARD to "Copy to clipboard", TransportKind.FILE_EXPORT to "Export file", TransportKind.QR to "Show QR (short messages)").forEach { (k, label) ->
                Row(Modifier.fillMaxWidth().clickable { vm.chooseTransport(k) }, verticalAlignment = Alignment.CenterVertically) { RadioButton(vm.defaultTransport == k, { vm.chooseTransport(k) }); Text(label) }
            }
            HorizontalDivider()
            SectionHeader("Appearance")
            listOf("system" to "Follow system", "light" to "Light", "dark" to "Dark").forEach { (m, label) ->
                Row(Modifier.fillMaxWidth().clickable { vm.setTheme(m) }, verticalAlignment = Alignment.CenterVertically) { RadioButton(vm.themeMode == m, { vm.setTheme(m) }); Text(label) }
            }
            HorizontalDivider()
            SectionHeader("About")
            InfoCard("Offline by design", "This app has no network permission. ${TransportDisclosure.SHORT} ${TransportDisclosure.METADATA}")
            InfoCard("Not forward-secret", "Every message uses a fresh key, but all of them are protected by your long-term identity keys. If your phone and its keys are compromised, old messages you still hold, or ciphertext an attacker saved, can be read. Delete what you do not need.")
            AboutCard()
        }
    }
}

// ---- 12. Private vault ------------------------------------------------------------------------------------------------
@Composable
fun VaultScreen(vm: MessengerViewModel, requestCredential: (String, () -> Unit) -> Unit) {
    var retention by remember { mutableStateOf(false) }
    ScreenScaffold("Private vault", onBack = null, actions = {
        if (vm.vaultOpen) TextButton(onClick = { retention = true }) { Text("Retention") }
    }) { pad ->
        if (!vm.vaultOpen) {
            Column(Modifier.padding(pad)) {
                EmptyState(Icons.Default.Lock, "Vault is closed", if (vm.lockRequired) "Chats in the vault are hidden from the chat list and need your screen lock to open." else "Your device has no screen lock, so the vault only hides chats from the list. Set a device PIN for real protection.") {
                    Button(onClick = { if (vm.lockRequired) requestCredential("Open private vault") { vm.vaultOpen = true } else vm.vaultOpen = true }) { Text("Open vault") }
                }
            }
        } else {
            val list = conversations(vm, vaulted = true, query = "")
            Column(Modifier.padding(pad)) {
                Text("Vault chats are hidden from Chats and can use their own auto-delete (${describeRetention(vm.vault.vaultRetentionMillis)}).", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                if (list.isEmpty()) EmptyState(Icons.Default.Lock, "Nothing in the vault", "Open a contact and choose “Move chat into private vault”.")
                else LazyColumn {
                    items(list, key = { it.contact.id }) { c -> ConversationRow(c) { vm.navigate(Route.Chat(c.contact.id)) }; HorizontalDivider() }
                }
            }
        }
    }
    if (retention) RetentionDialog("Vault auto-delete", vm.vault.vaultRetentionMillis, false, { it?.let(vm::setVaultRetention) }, { retention = false })
}

// ---- 13. Auto-delete --------------------------------------------------------------------------------------------------
@Composable
fun AutoDeleteScreen(vm: MessengerViewModel) {
    var global by remember { mutableStateOf(false) }
    var forContact by remember { mutableStateOf<String?>(null) }
    var confirmHeld by remember { mutableStateOf(false) }
    val v = vm.vault
    ScreenScaffold("Auto-delete", onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            if (v.clockHold != null) {
                InfoCard(
                    if (v.clockHold == com.patronhubdevs.securemessages.messaging.HOLD_MASS_DELETION) "Deletion waiting for your confirmation" else "Deletion paused: clock looks wrong",
                    if (v.clockHold == com.patronhubdevs.securemessages.messaging.HOLD_MASS_DELETION) "A large share of your messages is due for deletion. Confirm only if that is what you expect."
                    else "The device clock moved unexpectedly (${v.clockHold}). Nothing was deleted, so a changed clock cannot wipe your messages. If the clock is correct now, confirm.",
                    warning = true,
                )
                Button(onClick = { confirmHeld = true }, Modifier.fillMaxWidth()) { Text("Review and confirm deletion") }
            }
            SettingRow("All conversations", describeRetention(v.autoDeleteMillis)) { global = true }
            SwitchRow("Also delete unread messages", "Off (default): unread incoming messages are kept until you read them.", v.deleteUnread, vm::setDeleteUnread)
            SettingRow("Private vault", describeRetention(v.vaultRetentionMillis)) { vm.navigate(Route.Vault) }
            SectionHeader("Per conversation")
            if (v.contacts.isEmpty()) Text("No conversations yet.", style = MaterialTheme.typography.bodySmall)
            v.contacts.sortedBy { it.name.lowercase() }.forEach { c -> SettingRow(c.name, describeRetention(c.retentionMillis) + if (c.vaulted) " (vault rule applies)" else "") { forContact = c.id } }
            SectionHeader("Cleanup")
            OutlinedButton(onClick = { vm.cleanupNow(false) }, Modifier.fillMaxWidth()) { Text("Run cleanup now") }
            Text("Runs automatically about every 6 hours (Android decides the exact time) and whenever you open the app. Messages that are queued, or unread (unless enabled above), are never deleted automatically. Attachments are removed together with their message.", style = MaterialTheme.typography.bodySmall)
            if (v.cleanupLog.isNotEmpty()) {
                SectionHeader("History (counts only)")
                v.cleanupLog.takeLast(8).reversed().forEach { Text("${formatFull(it.atMillis)} — ${it.outcome.name.lowercase().replace('_', ' ')}, ${it.deletedMessages} message(s)", style = MaterialTheme.typography.bodySmall) }
            }
            InfoCard("What deletion cannot do", "Deleting removes messages and attachments from THIS phone. It cannot remove copies you exported, shared, backed up or screenshotted, copies stored by the app you used to carry the message, or the other person's copy.")
        }
    }
    if (global) RetentionDialog("Auto-delete all conversations", v.autoDeleteMillis, false, { it?.let(vm::setAutoDelete) }, { global = false })
    forContact?.let { id -> RetentionDialog("Auto-delete for ${v.contact(id)?.name ?: ""}", v.contact(id)?.retentionMillis, true, { vm.setContactRetention(id, it) }, { forContact = null }) }
    if (confirmHeld) ConfirmDialog("Delete now?", "Messages older than your settings will be permanently deleted from this phone.", "Delete", { vm.cleanupNow(true) }, { confirmHeld = false }, true)
}

// ---- 14. Security dashboard -------------------------------------------------------------------------------------------
@Composable
fun SecurityScreen(vm: MessengerViewModel) {
    val v = vm.vault
    val verified = v.contacts.count { it.assurance == Assurance.VERIFIED }
    val changed = v.contacts.count { it.assurance == Assurance.KEY_CHANGED }
    ScreenScaffold("Security dashboard", onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            SectionHeader("Identities")
            Text("$verified of ${v.contacts.size} contacts verified")
            if (changed > 0) InfoCard("$changed contact(s) changed keys", "Verify them again before trusting new messages.", warning = true)
            if (v.contacts.size - verified - changed > 0) InfoCard("${v.contacts.size - verified - changed} unverified", "Messages with unverified contacts are encrypted but you cannot be sure who holds the key. Compare fingerprints.", warning = true)
            SectionHeader("Rejected since install (events only, never content)")
            Text("Replays/duplicates: ${v.counters.replays}\nModified or forged: ${v.counters.tampered}\nBlocked senders: ${v.counters.blocked}\nNot addressed to you: ${v.counters.wrongRecipient}\nUnknown senders held: ${v.counters.unknownSender}")
            SectionHeader("This device")
            Text("Vault encryption: AES-256-GCM with a non-exportable Android Keystore key (hardware-backed where available).")
            Text("Screen lock: " + if (vm.deviceSecure) "set" else "NOT set (app lock and vault cannot protect you)")
            Text("App lock: " + if (vm.lockRequired) "on, after ${vm.lockTimeoutSeconds}s" else "off")
            Text("Screenshots: blocked in this app.")
            Text("Network permission: none.")
            SectionHeader("Keys")
            v.identity?.let { Text("Identity created ${if (it.createdAtMillis > 0) formatFull(it.createdAtMillis) else "(before creation dates were recorded)"}") }
            Text("Retired identities kept for decryption (90 days): ${v.retiredIdentities.size}")
            Text("Replay memory: ${v.seen.size} message ids")
            Text("Auto-delete: " + describeRetention(v.autoDeleteMillis) + if (v.clockHold != null) " — PAUSED (${v.clockHold})" else "")
            SectionHeader("Known limitations")
            InfoCard("What this app does not give you", "• No forward secrecy: a stolen identity key exposes saved ciphertext.\n• Key ids are visible to whoever carries the text.\n• Metadata (who, when, size) is visible to the app you use to send.\n• ${TransportDisclosure.NO_PROOF}\n• Not independently audited.")
        }
    }
}

// ---- 15. Identity management ------------------------------------------------------------------------------------------
@Composable
fun IdentityScreen(vm: MessengerViewModel) {
    val id = vm.vault.identity
    val transports = rememberTransports(vm)
    var rotate by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var erase by remember { mutableStateOf(false) }
    ScreenScaffold("Identity & keys", onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            if (id == null) { Text("No identity."); return@ScrollColumn }
            Row(verticalAlignment = Alignment.CenterVertically) { Avatar(id.displayName, 56); Text("  " + id.displayName, style = MaterialTheme.typography.titleLarge) }
            SectionHeader("Your fingerprint"); Mono(id.fingerprint.display)
            Text("Read this to your contact (in person or on a call) so they can verify you.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { vm.navigate(Route.QrExchange) }, Modifier.fillMaxWidth()) { Text("Show QR code / share card") }
            OutlinedButton(onClick = { vm.navigate(Route.ShowQr("Your verification code", com.patronhubdevs.securemessages.messaging.VerificationCode.of(id.fingerprint))) }, Modifier.fillMaxWidth()) { Text("Show verification code (for fingerprint check)") }
            SectionHeader("Key rotation")
            Text("Rotate if you think your phone was compromised, or as routine hygiene. Contacts who receive your signed rotation notice switch automatically but must re-verify you. Old messages stay readable for 90 days on your side.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { rotate = true }, Modifier.fillMaxWidth()) { Text("Rotate keys…") }
            vm.rotationNotice()?.let { notice ->
                InfoCard("Rotation notice ready", "Send this to every contact. It is signed with your old and new keys.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { transports[TransportKind.SHARE_SHEET]?.send(com.patronhubdevs.securemessages.messaging.Payload.PublicIdentity(notice)) {} }) { Text("Share") }
                    OutlinedButton(onClick = { transports[TransportKind.CLIPBOARD]?.send(com.patronhubdevs.securemessages.messaging.Payload.PublicIdentity(notice)) { vm.say("Notice copied.") } }) { Text("Copy") }
                }
            }
            if (vm.vault.retiredIdentities.isNotEmpty()) {
                SectionHeader("Retired keys")
                vm.vault.retiredIdentities.forEach { Text("${it.identity.fingerprint.display.take(19)}… retired ${formatFull(it.retiredAtMillis)}", style = MaterialTheme.typography.bodySmall) }
            }
            SectionHeader("Danger zone")
            OutlinedButton(onClick = { erase = true }, Modifier.fillMaxWidth()) { Text("Erase identity and all data", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (rotate) androidx.compose.material3.AlertDialog(
        onDismissRequest = { rotate = false },
        title = { Text("Rotate keys?") },
        text = { Column { Text("A new identity is generated. Your contacts must re-verify you."); OutlinedTextField(newName, { newName = it }, label = { Text("New display name (optional)") }, singleLine = true) } },
        confirmButton = { TextButton(onClick = { vm.rotateIdentity(newName) { }; rotate = false; newName = "" }) { Text("Rotate") } },
        dismissButton = { TextButton(onClick = { rotate = false }) { Text("Cancel") } },
    )
    if (erase) ConfirmDialog("Erase everything?", "Deletes your identity, contacts, messages, attachments and the vault key. Without a backup this cannot be undone.", "Erase", vm::eraseAll, { erase = false }, true)
}

// ---- 16. Backup and recovery ------------------------------------------------------------------------------------------
@Composable
fun BackupScreen(vm: MessengerViewModel) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var withMessages by remember { mutableStateOf(true) }
    var restoreUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val strong = password.length >= 12
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> if (uri != null) vm.createBackup(uri, password.toCharArray(), withMessages) }
    val verify = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.verifyBackup(uri, password.toCharArray()) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { if (vm.vault.identity != null) restoreUri = uri else vm.restoreBackup(uri, password.toCharArray()) }
    }
    ScreenScaffold("Backup & recovery", onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            InfoCard("Read this first", "A backup contains your private keys, contacts and (optionally) messages, encrypted with your password (PBKDF2-SHA256, 600,000 rounds + AES-256-GCM). Anyone with the file AND a guessable password can read it. There is no password recovery. Attachments are not included. Backups are a copy: deleting a message here does not delete it from old backups.")
            OutlinedTextField(password, { password = it }, label = { Text("Backup password (12+ characters)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(confirm, { confirm = it }, label = { Text("Repeat password (only needed to create)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            SwitchRow("Include messages", "Off: only identity, contacts, filters and settings.", withMessages) { withMessages = it }
            SectionHeader("Create")
            Button(
                onClick = { create.launch("securemessages-backup.phdbak") },
                enabled = strong && password == confirm && vm.vault.identity != null, modifier = Modifier.fillMaxWidth(),
            ) { Text("Create encrypted backup…") }
            if (password.isNotEmpty() && !strong) Text("Password too short.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (confirm.isNotEmpty() && password != confirm) Text("Passwords do not match.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            SectionHeader("Check or restore")
            OutlinedButton(onClick = { verify.launch(arrayOf("*/*")) }, enabled = password.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Verify a backup file…") }
            OutlinedButton(onClick = { restore.launch(arrayOf("*/*")) }, enabled = password.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Restore from backup…") }
            Text("Enter the password first, then pick the file. Restore replaces the current identity and data on this phone. Replay protection is restored too, so old messages cannot be replayed.", style = MaterialTheme.typography.bodySmall)
        }
    }
    restoreUri?.let { uri -> ConfirmDialog("Replace current data?", "Restoring overwrites your current identity, contacts and messages on this phone.", "Restore", { vm.restoreBackup(uri, password.toCharArray()) }, { restoreUri = null }, true) }
}

/** Version info is read from the installed package, so it always matches the APK (versionName/versionCode in app/build.gradle.kts). */
@Composable
private fun AboutCard() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val info = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull() }
    val name = info?.versionName ?: "unknown"
    val code = info?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it) } ?: 0L
    InfoCard(
        "About Secure Messages",
        "Version $name (build $code)\nPatronHubDevs\nPackage ${ctx.packageName}\n" +
            "Message protocol PHD-SM1 · vault format v2 · backup PHDBAK1 · attachments PHDATT1\n" +
            "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n" +
            "Not independently audited. No network permission.",
    )
}
