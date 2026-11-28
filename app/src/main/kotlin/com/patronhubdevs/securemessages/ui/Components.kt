package com.patronhubdevs.securemessages.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.patronhubdevs.securemessages.AppGraph
import com.patronhubdevs.securemessages.messaging.Assurance
import com.patronhubdevs.securemessages.messaging.Transport
import com.patronhubdevs.securemessages.messaging.TransportKind
import com.patronhubdevs.securemessages.transport.ClipboardTransport
import com.patronhubdevs.securemessages.transport.FileExportTransport
import com.patronhubdevs.securemessages.transport.ShareSheetTransport
import java.text.DateFormat
import java.util.Date

private const val HOUR = 3_600_000L
private const val DAY = 24 * HOUR

fun formatShort(ms: Long): String {
    val d = Date(ms)
    return if (android.text.format.DateUtils.isToday(ms)) DateFormat.getTimeInstance(DateFormat.SHORT).format(d)
    else DateFormat.getDateInstance(DateFormat.SHORT).format(d)
}

fun formatFull(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

val RETENTION_PRESETS: List<Pair<String, Long>> = listOf(
    "Off (keep forever)" to 0L, "24 hours" to DAY, "3 days" to 3 * DAY, "7 days" to 7 * DAY, "14 days" to 14 * DAY, "30 days" to 30 * DAY,
)

fun describeRetention(ms: Long?): String = when {
    ms == null -> "Use global setting"
    ms <= 0L -> "Off"
    ms % DAY == 0L -> if (ms == DAY) "24 hours" else "${ms / DAY} days"
    ms % HOUR == 0L -> "${ms / HOUR} hours"
    else -> "${ms / 60_000} minutes"
}

/** Builds the offline transports for the current Activity. */
@Composable
fun rememberTransports(vm: MessengerViewModel): Map<TransportKind, Transport> {
    val ctx: Context = LocalContext.current
    return remember(ctx) {
        mapOf(
            TransportKind.SHARE_SHEET to ShareSheetTransport(ctx),
            TransportKind.CLIPBOARD to ClipboardTransport(ctx),
            TransportKind.FILE_EXPORT to FileExportTransport(ctx, AppGraph.get(ctx).exportDir),
            TransportKind.QR to vm.qrTransport(),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenScaffold(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable () -> Unit = {},
    floating: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { actions() },
            )
        },
        floatingActionButton = floating,
        content = content,
    )
}

@Composable
fun ScrollColumn(padding: PaddingValues, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(icon, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        action()
    }
}

@Composable
fun Avatar(name: String, size: Int = 44) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) { Text(name.firstOrNull()?.uppercase() ?: "?", color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.titleMedium) }
}

@Composable
fun SectionHeader(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
fun InfoCard(title: String, body: String, warning: Boolean = false) {
    Card(colors = CardDefaults.cardColors(containerColor = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (warning) { Icon(Icons.Default.Warning, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun AssuranceBadge(a: Assurance) {
    val (label, color) = when (a) {
        Assurance.VERIFIED -> "Verified" to Color(0xFF2E7D32)
        Assurance.UNVERIFIED -> "Unverified" to MaterialTheme.colorScheme.outline
        Assurance.KEY_CHANGED -> "Key changed" to MaterialTheme.colorScheme.error
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (a == Assurance.VERIFIED) Icons.Default.CheckCircle else Icons.Default.Warning, null, Modifier.size(14.dp), tint = color)
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
fun Mono(text: String) = Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)

@Composable
fun ConfirmDialog(title: String, text: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) {
                Text(confirmLabel, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Retention chooser: presets, a custom value in hours, and optionally "use global setting" (per-conversation). */
@Composable
fun RetentionDialog(title: String, current: Long?, allowInherit: Boolean, onPick: (Long?) -> Unit, onDismiss: () -> Unit) {
    var custom by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val options = (if (allowInherit) listOf("Use global setting" to null) else emptyList()) + RETENTION_PRESETS.map { it.first to it.second as Long? }
                options.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(value); onDismiss() }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = current == value, onClick = { onPick(value); onDismiss() })
                        Text(label)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                OutlinedTextField(
                    custom, { custom = it.filter(Char::isDigit).take(5) }, label = { Text("Custom (hours, 1–87600)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = custom.toLongOrNull()?.let { it in 1..87_600 } == true,
                onClick = { onPick(custom.toLong() * HOUR); onDismiss() },
            ) { Text("Set custom") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
