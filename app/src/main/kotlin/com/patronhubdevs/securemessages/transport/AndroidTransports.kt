package com.patronhubdevs.securemessages.transport

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.patronhubdevs.securemessages.messaging.Payload
import com.patronhubdevs.securemessages.messaging.Transport
import com.patronhubdevs.securemessages.messaging.TransportKind
import com.patronhubdevs.securemessages.messaging.TransportOutcome
import java.io.File

/**
 * Offline transports. None of them has network access; they hand ciphertext to another app or to the user.
 * What happens after hand-off is outside this app's security boundary (see TransportDisclosure).
 */
private fun Context.launch(intent: Intent) {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK.takeIf { this !is android.app.Activity } ?: 0))
}

class ShareSheetTransport(private val context: Context) : Transport {
    override val kind = TransportKind.SHARE_SHEET
    override val label = "Share…"
    override val exposure = "The app you pick (and its provider) sees the encrypted text, who it goes to, and when."
    override fun send(payload: Payload, onResult: (TransportOutcome) -> Unit) {
        try {
            val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, payload.text) }
            context.launch(Intent.createChooser(send, "Send encrypted text"))
            onResult(TransportOutcome.HandedOff)
        } catch (e: Exception) {
            onResult(TransportOutcome.Failed("no app can share text"))
        }
    }
}

class ClipboardTransport(private val context: Context) : Transport {
    override val kind = TransportKind.CLIPBOARD
    override val label = "Copy"
    override val exposure = "Other apps with clipboard access (and clipboard managers or keyboards that sync) may see the encrypted text."
    override fun send(payload: Payload, onResult: (TransportOutcome) -> Unit) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        if (cm == null) { onResult(TransportOutcome.Failed("clipboard unavailable")); return }
        cm.setPrimaryClip(ClipData.newPlainText("Encrypted message", payload.text))
        onResult(TransportOutcome.HandedOff)
    }
}

/** Writes the ciphertext token to a file in cache/exports and shares it through FileProvider (no storage permission). */
class FileExportTransport(private val context: Context, private val dir: File) : Transport {
    override val kind = TransportKind.FILE_EXPORT
    override val label = "Export file"
    override val exposure = "The file holds only encrypted text. Whoever stores or forwards it sees file name, size and timing."
    override fun send(payload: Payload, onResult: (TransportOutcome) -> Unit) {
        try {
            dir.mkdirs()
            val name = when (payload) { is Payload.MessageToken -> "message-${payload.messageId.take(8)}.phdmsg.txt"; else -> "identity.phdcard.txt" }
            val file = File(dir, name).apply { writeText(payload.text) }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".exports", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.launch(Intent.createChooser(send, "Send encrypted file"))
            onResult(TransportOutcome.HandedOff)
        } catch (e: Exception) {
            onResult(TransportOutcome.Failed("could not write export file"))
        }
    }
}

/** Shows the payload as QR code(s) on screen; the UI reports the outcome when the user closes the QR screen. */
class QrTransport(private val show: (Payload, (TransportOutcome) -> Unit) -> Unit) : Transport {
    override val kind = TransportKind.QR
    override val label = "Show QR"
    override val exposure = "Anyone who can see your screen while the code is shown can scan the encrypted text."
    override fun send(payload: Payload, onResult: (TransportOutcome) -> Unit) = show(payload, onResult)
}

/** Shares an arbitrary ciphertext blob (encrypted attachment) as a file. */
fun shareBlob(context: Context, dir: File, fileName: String, blob: ByteArray) {
    dir.mkdirs()
    val file = File(dir, fileName).apply { writeBytes(blob) }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".exports", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/octet-stream"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.launch(Intent.createChooser(send, "Send encrypted attachment"))
}
