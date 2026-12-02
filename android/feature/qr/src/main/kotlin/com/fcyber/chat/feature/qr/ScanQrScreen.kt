package com.fcyber.chat.feature.qr

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors

/**
 * CameraX + ZXing core (PRODUCTION_PLAN.md A9), never Google ML Kit. Decodes live camera frames
 * via [QrCodec.decodeLuminance] on the Y-plane and, as a fallback for a damaged camera or a QR
 * shown on a second screen the camera can't focus on, a plain paste field. [onResult] fires once
 * per distinct decoded/pasted string; the caller (`:app`) validates it with `QrWire.parseQr`.
 */
@Composable
fun ScanQrScreen(lang: String, errorText: String? = null, onResult: (String) -> Unit) {
    fun t(key: QrKey) = QrStrings.t(lang, key)
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnResult by rememberUpdatedState(onResult) // the camera is bound once; always call the latest
    var pasted by remember { mutableStateOf("") }
    var lastEmitted by remember { mutableStateOf<String?>(null) }
    var hasCameraPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCameraPermission = granted
    }

    fun emitOnce(text: String) {
        if (text != lastEmitted) {
            lastEmitted = text
            currentOnResult(text)
        }
    }

    // Owner-reported 2026-11-29 (2-phone test): this screen did not scroll, so the paste field and
    // its "add" button fell off the bottom under the camera and could not be reached, and the camera
    // filled everything. Now it scrolls, the camera is width-bounded, and the paste field submits on
    // the keyboard's Go/Enter too (same scroll fix pattern as MyQrScreen).
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(t(QrKey.SCAN_QR_TITLE))
        Text(t(QrKey.SCAN_HINT))
        if (errorText != null) Text(errorText, color = androidx.compose.ui.graphics.Color.Red)

        if (!hasCameraPermission) {
            Text(t(QrKey.CAMERA_PERMISSION_NEEDED))
            Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                Text(t(QrKey.GRANT_CAMERA_BUTTON))
            }
        } else {
        // Owner-reported 2026-12-02: when the camera opened it covered the "Apunta la cámara..." hint.
        // PreviewView defaults to a SurfaceView, which draws in its own window layer ABOVE the Compose
        // text in a scrolling column. COMPATIBLE = a TextureView that stays inside its box (clipped),
        // like any other view. The camera is also bound ONCE (factory), not on every recomposition.
        AndroidView(
            modifier = Modifier.fillMaxWidth(0.82f).aspectRatio(1f).clipToBounds(),
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
                val executor = Executors.newSingleThreadExecutor()
                val providerFuture = ProcessCameraProvider.getInstance(context)
                providerFuture.addListener(
                    {
                        val provider = providerFuture.get()
                        val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        analysis.setAnalyzer(executor) { image: ImageProxy ->
                            try {
                                val yPlane = image.planes[0]
                                val buffer = yPlane.buffer
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                val decoded = QrCodec.decodeLuminance(image.width, image.height, bytes)
                                if (decoded != null) emitOnce(decoded)
                            } finally {
                                image.close()
                            }
                        }
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    },
                    ContextCompat.getMainExecutor(context),
                )
                previewView
            },
        )

        DisposableEffect(Unit) {
            onDispose {
                runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
            }
        }
        }

        OutlinedTextField(
            value = pasted,
            onValueChange = { pasted = it },
            label = { Text(t(QrKey.PASTE_LABEL)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (pasted.isNotBlank()) emitOnce(pasted.trim()) }),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(enabled = pasted.isNotBlank(), onClick = { emitOnce(pasted.trim()) }) {
            Text(t(QrKey.PASTE_BUTTON))
        }
    }
}
