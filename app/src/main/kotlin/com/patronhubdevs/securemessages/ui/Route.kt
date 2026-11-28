package com.patronhubdevs.securemessages.ui

/** Navigation destinations. The tab roots are Home, Contacts, Requests, Vault and Settings; everything else is pushed on top. */
sealed interface Route {
    data object Onboarding : Route
    data object CreateIdentity : Route
    data object Home : Route
    data class Chat(val contactId: String) : Route
    data object NewConversation : Route
    data object Contacts : Route
    data class ContactDetail(val contactId: String) : Route
    data class Verify(val contactId: String) : Route
    data object QrExchange : Route
    data object Whitelist : Route
    data object Blacklist : Route
    data object Requests : Route
    data object Vault : Route
    data object AutoDelete : Route
    data object Security : Route
    data object Identity : Route
    data object Backup : Route
    data object Settings : Route
    data class Scan(val purpose: ScanPurpose) : Route
    data class ShowQr(val title: String, val text: String) : Route
}

enum class ScanPurpose { ANY, VERIFY }
