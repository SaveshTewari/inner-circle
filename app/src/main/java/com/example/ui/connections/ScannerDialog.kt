package com.example.ui.connections

import android.graphics.Bitmap
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors

internal fun QrCodec.bitmap(token: String): Bitmap {
    val matrix = matrix(token)
    val pixels = IntArray(matrix.width * matrix.height) {
        if (matrix[it % matrix.width, it / matrix.width]) android.graphics.Color.BLACK
        else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.RGB_565)
}

private fun QrCodec.scan(image: ImageProxy): String? {
    val plane = image.planes[0]
    val buffer = plane.buffer.duplicate()
    val start = buffer.position()
    val pixels = ByteArray(image.width * image.height)
    for (row in 0 until image.height) {
        buffer.position(start + row * plane.rowStride)
        if (plane.pixelStride == 1) buffer.get(pixels, row * image.width, image.width)
        else for (x in 0 until image.width) pixels[row * image.width + x] =
            buffer.get(buffer.position() + x * plane.pixelStride)
    }
    return decode(pixels, image.width, image.height)
}

@Composable
internal fun ScannerDialog(onClose: () -> Unit, onError: () -> Unit, progress: String? = null, onCode: (String) -> Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    Dialog(onDismissRequest = onClose) {
        Surface {
            Column {
                AndroidView({ view }, Modifier.fillMaxWidth().aspectRatio(0.8f))
                progress?.let { Text(it) }
                TextButton(onClose) { Text("Close scanner") }
            }
        }
    }
    DisposableEffect(lifecycle, view) {
        val main = ContextCompat.getMainExecutor(context)
        val executor = Executors.newSingleThreadExecutor()
        val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        var provider: ProcessCameraProvider? = null
        var active = true
        analysis.setAnalyzer(executor) { image ->
            try {
                val result = QrCodec.scan(image)
                if (result != null) main.execute {
                    if (active) {
                        if (onCode(result)) active = false
                    }
                }
            } catch (_: Exception) {
                main.execute { if (active) onError() }
            } finally {
                image.close()
            }
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (active) try {
                provider = future.get().also {
                    it.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }
            } catch (_: Exception) {
                onError()
            }
        }, main)
        onDispose {
            active = false
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            executor.shutdown()
        }
    }
}
