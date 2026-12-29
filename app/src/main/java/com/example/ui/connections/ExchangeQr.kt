package com.example.ui.connections

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.security.SecurityOperationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
private fun ShowFrames(frames: List<String>, close: () -> Unit) {
    Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (frames.size == 1) "Scan with the other phone" else
                    "Hold the other phone steady until it scans every part.")
                val images by produceState(initialValue = emptyList<android.graphics.Bitmap>(), frames) {
                    value = withContext(Dispatchers.Default) { frames.map { QrCodec.bitmap(it) } }
                }
                var index by remember(frames) { mutableIntStateOf(0) }
                LaunchedEffect(images) {
                    while (images.size > 1) {
                        delay(900)
                        index = (index + 1) % images.size
                    }
                }
                images.getOrNull(index)?.let {
                    Image(it.asImageBitmap(), "Public QR", Modifier.fillMaxWidth().aspectRatio(1f))
                    if (images.size > 1) Text("Part ${index + 1} of ${images.size}")
                } ?: CircularProgressIndicator()
                TextButton(close) { Text("Done") }
            }
        }
    }
}

@Composable
internal fun ExchangeQr(vm: ConnectionsViewModel, peer: String, scan: Boolean, account: Boolean = false) {
    val context = LocalContext.current
    val kind = if (account) "delivery" else "key"
    var frames by remember { mutableStateOf<List<String>?>(null) }
    var reader by remember { mutableStateOf<KeyQr.Reader?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingOffer by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) reader = KeyQr.Reader() else error = "Allow camera access to scan this QR."
    }
    LifecycleResumeEffect(peer) {
        onPauseOrDispose { reader = null; frames = null; pendingOffer = null }
    }
    OutlinedButton({
        error = null
        if (account) vm.accountAction { frames = listOf(offer(peer)) }
        else vm.perform {
            when (val result = encryption(peer).generatePreKeyBundle()) {
                is SecurityOperationResult.Success -> frames = KeyQr.frames(result.value)
                is SecurityOperationResult.FailedClosed -> error = "Key QR unavailable."
            }
        }
    }, enabled = !vm.busy) { Text("Show my $kind QR") }
    if (scan) OutlinedButton({
        error = null
        progress = null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED) reader = KeyQr.Reader()
        else permission.launch(Manifest.permission.CAMERA)
    }, enabled = !vm.busy) { Text("Scan their $kind QR") }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    frames?.let { ShowFrames(it) { frames = null } }
    reader?.let { parts ->
        ScannerDialog({ reader = null }, {
            reader = null
            error = "Camera unavailable. Close other camera apps and retry."
        }, progress) { frame ->
            try {
                if (account) {
                    require(frame.startsWith("ICF1.") && frame.length <= 240)
                    pendingOffer = frame
                } else {
                    val bundle = parts.add(frame)
                    if (bundle == null) {
                        progress = "Scanned ${parts.count} of ${parts.total} · Hold steady"
                        return@ScannerDialog false
                    }
                    vm.perform {
                        if (encryption(peer).establishSession(peer, bundle) !is SecurityOperationResult.Success)
                            error = "Could not verify these keys. Check the contact and scan again."
                    }
                }
            } catch (_: IllegalArgumentException) {
                error = "Scan one contact’s $kind QR from the beginning."
            }
            reader = null
            true
        }
    }
    pendingOffer?.let { token ->
        AlertDialog(onDismissRequest = { pendingOffer = null }, title = { Text("Connect for delivery?") },
            text = { Text("This allows queued encrypted messages to be sent after both phones sync.") },
            confirmButton = { TextButton({
                pendingOffer = null
                vm.accountAction { accept(peer, token) }
            }, enabled = !vm.busy) { Text("Verify and connect") } },
            dismissButton = { TextButton({ pendingOffer = null }) { Text("Cancel") } })
    }
}
