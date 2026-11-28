package com.patronhubdevs.securemessages.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patronhubdevs.securemessages.messaging.Trust

private val TAB_ROOTS = setOf<Route>(Route.Home, Route.Contacts, Route.Requests, Route.Vault, Route.Settings)

@Composable
fun SecureMessagesApp(vm: MessengerViewModel, requestCredential: (String, () -> Unit) -> Unit) {
    when (vm.phase) {
        Phase.LOCKED -> LockedScreen { requestCredential("Unlock Secure Messages") { vm.unlocked() } }
        Phase.UNREADABLE -> UnreadableScreen(vm)
        Phase.READY -> ReadyApp(vm, requestCredential)
    }
}

@Composable
private fun LockedScreen(unlock: () -> Unit) {
    LaunchedEffect(Unit) { unlock() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.Lock, null)
        Text("Secure Messages is locked", Modifier.padding(top = 12.dp, bottom = 16.dp))
        Button(onClick = unlock) { Text("Unlock") }
    }
}

@Composable
private fun UnreadableScreen(vm: MessengerViewModel) {
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Default.Warning, null)
        Text("Your vault cannot be opened")
        Text("Reason: ${vm.unreadableReason}. The file was NOT deleted or changed. This usually means the device's secure key was reset (for example after a factory reset or restore to a new phone). Your encrypted backup is the way back.")
        Button(onClick = { vm.unlocked() }) { Text("Try again") }
        OutlinedButton(onClick = { confirm = true }) { Text("Erase and start over (then restore a backup)") }
    }
    if (confirm) ConfirmDialog("Erase everything?", "The unreadable vault is permanently deleted. Restore from a backup afterwards (Settings → Backup).", "Erase", vm::eraseAll, { confirm = false }, destructive = true)
}

@Composable
private fun ReadyApp(vm: MessengerViewModel, requestCredential: (String, () -> Unit) -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val notice = vm.notice
    LaunchedEffect(notice) { if (notice != null) { snackbar.showSnackbar(notice); vm.clearNotice() } }
    BackHandler(enabled = vm.stack.size > 1) { vm.back() }
    val route = vm.current
    val requests = vm.vault.contacts.count { it.trust == Trust.PENDING } + vm.vault.unknownRequests.size

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (route in TAB_ROOTS) NavigationBar {
                @Composable
                fun item(r: Route, label: String, icon: @Composable () -> Unit) =
                    NavigationBarItem(selected = route == r, onClick = { vm.switchTab(r) }, icon = icon, label = { Text(label) })
                item(Route.Home, "Chats") { Icon(Icons.Default.Email, null) }
                item(Route.Contacts, "Contacts") { Icon(Icons.Default.Person, null) }
                item(Route.Requests, "Requests") {
                    BadgedBox(badge = { if (requests > 0) Badge { Text("$requests") } }) { Icon(Icons.Default.Notifications, null) }
                }
                item(Route.Vault, "Vault") { Icon(Icons.Default.Lock, null) }
                item(Route.Settings, "Settings") { Icon(Icons.Default.Settings, null) }
            }
        },
    ) { inner ->
        androidx.compose.foundation.layout.Box(Modifier.padding(inner).fillMaxSize()) {
            // Each screen has its own Scaffold/TopAppBar; the outer padding only reserves the bottom bar and snackbar.
            when (route) {
                Route.Onboarding -> OnboardingScreen(vm)
                Route.CreateIdentity -> CreateIdentityScreen(vm)
                Route.Home -> HomeScreen(vm)
                is Route.Chat -> ChatScreen(vm, route.contactId)
                Route.NewConversation -> NewConversationScreen(vm)
                Route.Contacts -> ContactsScreen(vm)
                is Route.ContactDetail -> ContactDetailScreen(vm, route.contactId)
                is Route.Verify -> VerifyScreen(vm, route.contactId)
                Route.QrExchange -> QrExchangeScreen(vm)
                Route.Whitelist -> WhitelistScreen(vm)
                Route.Blacklist -> BlacklistScreen(vm)
                Route.Requests -> RequestsScreen(vm)
                Route.Vault -> VaultScreen(vm, requestCredential)
                Route.AutoDelete -> AutoDeleteScreen(vm)
                Route.Security -> SecurityScreen(vm)
                Route.Identity -> IdentityScreen(vm)
                Route.Backup -> BackupScreen(vm)
                Route.Settings -> SettingsScreen(vm)
                is Route.Scan -> ScanScreen(vm, route.purpose)
                is Route.ShowQr -> ShowQrScreen(vm, route.title, route.text)
            }
            if (vm.busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}
