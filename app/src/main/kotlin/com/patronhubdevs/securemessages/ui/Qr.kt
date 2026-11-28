package com.patronhubdevs.securemessages.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.patronhubdevs.securemessages.messaging.QrChunks
import com.patronhubdevs.securemessages.messaging.VerificationCode
import java.util.concurrent.Executors

/** Renders [text] as a QR bitmap. Black on white regardless of theme so every scanner can read it. */
fun qrBitmap(text: String, size: Int = 720): Bitmap {
    val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8")
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    val px = IntArray(size * size) { i -> if (m[i % size, i / size]) AColor.BLACK else AColor.WHITE }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
fun QrImage(text: String, modifier: Modifier = Modifier) {
    val bmp = remember(text) { runCatching { qrBitmap(text) }.getOrNull() }
    if (bmp == null) Text("This payload is too large for a QR code. Use Share or Copy instead.")
    else Image(bmp.asImageBitmap(), "QR code", modifier.aspectRatio(1f), filterQuality = FilterQuality.None)
}

/** Shows a payload as one QR, or as a rotating series when it is too big for one code (QrChunks). */
@Composable
fun ShowQrScreen(vm: MessengerViewModel, title: String, text: String) {
    val parts = remember(text) { runCatching { QrChunks.split(text) }.getOrNull() }
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(parts) {
        val p = parts ?: return@LaunchedEffect
        while (p.size > 1) { kotlinx.coroutines.delay(1500); index = (index + 1) % p.size }
    }
    ScreenScaffold(title, onBack = { vm.back() }) { pad ->
        ScrollColumn(pad) {
            if (parts == null) Text("Too large for QR transfer. Use Share, Copy or file export.")
            else {
                QrImage(parts[index.coerceIn(0, parts.size - 1)], Modifier.fillMaxWidth())
                if (parts.size > 1) Text("Part ${index + 1} of ${parts.size}. Keep scanning until the other phone has all ${parts.size} parts (any order).")
                Text("Everything in this code is already encrypted or public. Anyone who can see your screen can scan it.")
            }
            Button(onClick = { vm.back() }, Modifier.fillMaxWidth()) { Text("Done") }
        }
    }
}

/** Camera scanner. CAMERA permission is requested only here, only after the user opens it. Frames never leave memory. */
@Composable
fun ScanScreen(vm: MessengerViewModel, purpose: ScanPurpose) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var asked by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; asked = true }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    val assembler = remember { QrChunks.Assembler() }
    val verifyTarget = (vm.stack.getOrNull(vm.stack.size - 2) as? Route.Verify)?.contactId
    var handled by remember { mutableStateOf(false) }

    fun onText(text: String) {
        if (handled) return
        if (QrChunks.isPart(text)) {
            when (val r = assembler.add(text)) {
                is QrChunks.Progress.Partial -> progress = "Scanned ${r.received} of ${r.total} parts"
                is QrChunks.Progress.Complete -> { handled = true; vm.back(); vm.ingest(r.text) }
                QrChunks.Progress.Mismatch -> progress = "Parts do not belong together. Start again."
                QrChunks.Progress.Invalid -> Unit
            }
            return
        }
        handled = true
        if (purpose == ScanPurpose.VERIFY && VerificationCode.parse(text) != null && verifyTarget != null) { vm.back(); vm.verifyWithCode(verifyTarget, text) }
        else { vm.back(); vm.ingest(text) }
    }

    ScreenScaffold(if (purpose == ScanPurpose.VERIFY) "Scan verification code" else "Scan QR code", onBack = { vm.back() }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (!granted) {
                Column(Modifier.padding(24.dp)) {
                    Text(if (asked) "Camera permission was denied. You can still paste or import the text instead." else "The camera is only used to read QR codes here.")
                    Button(onClick = { ask.launch(Manifest.permission.CAMERA) }, Modifier.padding(top = 12.dp)) { Text("Allow camera") }
                }
            } else {
                CameraPreview(Modifier.weight(1f).fillMaxWidth(), ::onText)
                Text(progress ?: "Point the camera at the QR code.", Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun CameraPreview(modifier: Modifier, onText: (String) -> Unit) {
    val ctx = LocalContext.current
    val owner = ctx as? ComponentActivity
    val executor = remember { Executors.newSingleThreadExecutor() }
    val latest = androidx.compose.runtime.rememberUpdatedState(onText)
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }
    if (owner == null) { Text("Camera unavailable."); return }
    AndroidView(
        modifier = modifier,
        factory = { c ->
            val view = PreviewView(c)
            val future = ProcessCameraProvider.getInstance(c)
            future.addListener({
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)) }
                val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor) { image ->
                    try {
                        val plane = image.planes[0]
                        val buf = plane.buffer
                        val data = ByteArray(buf.remaining()).also { buf.get(it) }
                        val src = PlanarYUVLuminanceSource(data, plane.rowStride, image.height, 0, 0, image.width, image.height, false)
                        val result = reader.decodeWithState(BinaryBitmap(HybridBinarizer(src)))
                        main.post { latest.value(result.text) }
                    } catch (e: NotFoundException) {
                        // no code in this frame
                    } catch (e: Exception) {
                        // unreadable frame: ignore
                    } finally {
                        reader.reset()
                        image.close()
                    }
                }
                try {
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (e: Exception) { /* camera busy or missing */ }
            }, ContextCompat.getMainExecutor(c))
            view
        },
    )
}
