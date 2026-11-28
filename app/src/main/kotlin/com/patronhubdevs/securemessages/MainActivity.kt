package com.patronhubdevs.securemessages

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.patronhubdevs.securemessages.ui.MessengerViewModel
import com.patronhubdevs.securemessages.ui.SecureMessagesApp
import com.patronhubdevs.securemessages.ui.theme.SecureMessagesTheme
import com.patronhubdevs.securemessages.work.CleanupWorker

class MainActivity : ComponentActivity() {
    private val vm: MessengerViewModel by viewModels()
    private var onCredential: (() -> Unit)? = null

    private val credentialLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val cb = onCredential; onCredential = null
        if (result.resultCode == RESULT_OK) cb?.invoke()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No screenshots, screen recording or recents thumbnails of decrypted content.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        CleanupWorker.schedule(applicationContext)
        setContent {
            SecureMessagesTheme(vm.themeMode) {
                SecureMessagesApp(vm, requestCredential = ::requestCredential)
            }
        }
        if (savedInstanceState == null) handleShared(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleShared(intent) }
    override fun onStart() { super.onStart(); vm.onForegrounded() }
    override fun onStop() { vm.onBackgrounded(); super.onStop() }

    private fun handleShared(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let(vm::receiveSharedText)
    }

    /** Device screen-lock check (PIN, pattern, password or biometric). Runs [onSuccess] only if the user passes it. */
    private fun requestCredential(title: String, onSuccess: () -> Unit) {
        val i = getSystemService(KeyguardManager::class.java)?.createConfirmDeviceCredentialIntent(title, "Confirm your screen lock")
        if (i == null) { onSuccess(); return }
        onCredential = onSuccess
        credentialLauncher.launch(i)
    }
}
