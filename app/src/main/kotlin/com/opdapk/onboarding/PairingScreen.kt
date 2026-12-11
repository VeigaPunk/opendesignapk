package com.opdapk.onboarding

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.nav.PairingLink
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pairing: scan the terminal QR or type the address and the eight-digit code. The QR carries the
 * gateway's certificate fingerprint, which is what makes a self-signed gateway trustworthy.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingScreen(
    initialUrl: String?,
    initialCode: String?,
    initialFingerprint: String?,
    startWithScanner: Boolean,
    onPaired: () -> Unit,
    onBack: () -> Unit,
) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    var url by rememberSaveable { mutableStateOf(initialUrl.orEmpty()) }
    var code by rememberSaveable { mutableStateOf(initialCode.orEmpty()) }
    var fingerprint by rememberSaveable { mutableStateOf(initialFingerprint) }
    var scanning by rememberSaveable { mutableStateOf(startWithScanner) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun applyLink(link: PairingLink?) {
        if (link == null) {
            error = "That is not a pairing code from the gateway."
            return
        }
        link.url?.let { url = it }
        link.code?.let { code = it }
        link.fingerprint?.let { fingerprint = it }
        scanning = false
        error = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pair a gateway") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.xl, vertical = OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            if (scanning) {
                ScannerPanel(
                    onLink = ::applyLink,
                    onCancel = { scanning = false },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp)
                        .clip(RoundedCornerShape(20.dp)),
                )
                Text(
                    text = "Point the camera at the QR code in the gateway terminal.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Button(
                    onClick = { scanning = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text("Use the camera") }
            }

            OutlinedTextField(
                value = url,
                onValueChange = { url = it; error = null },
                label = { Text("Gateway address") },
                placeholder = { Text("https://studio.local:8790") },
                singleLine = true,
                supportingText = { Text("Plain http:// is only for a gateway reached over USB.") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = code,
                onValueChange = { value -> code = value.filter(Char::isDigit).take(8); error = null },
                label = { Text("Pairing code") },
                placeholder = { Text("8 digits") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            if (!fingerprint.isNullOrBlank()) {
                Text(
                    text = "The certificate from the QR is pinned to this gateway.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            error?.let {
                Text(text = it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            Button(
                enabled = !working && url.isNotBlank() && code.length >= 6,
                onClick = {
                    working = true
                    error = null
                    scope.launch {
                        val deviceName = listOfNotNull(Build.MANUFACTURER, Build.MODEL)
                            .joinToString(" ")
                            .replaceFirstChar(Char::uppercase)
                            .take(48)
                        val result = graph.gateway.pair(
                            baseUrl = url.trim(),
                            code = code.trim(),
                            deviceName = deviceName.ifBlank { "Android device" },
                            pinSha256 = fingerprint?.takeIf { it.isNotBlank() },
                        )
                        working = false
                        result.fold(
                            onSuccess = { onPaired() },
                            onFailure = { throwable -> error = throwable.message ?: "The gateway refused the pairing." },
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                if (working) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = OpdSpacing.sm).size(18.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text(if (working) "Pairing…" else "Pair")
            }
        }
    }
}

/**
 * Camera preview with one QR decoder. One frame is analysed at a time, so a slow device drops
 * frames instead of queueing them, and a decoded link is delivered once, on the main thread.
 */
@Composable
private fun ScannerPanel(onLink: (PairingLink?) -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val handled = remember { AtomicBoolean(false) }

    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            launcher.launch(Manifest.permission.CAMERA)
        }
    }

    if (!granted) {
        Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(
                modifier = Modifier.fillMaxSize().padding(OpdSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "The camera is only used to read the pairing code. You can type the details instead.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                TextButton(onClick = onCancel) { Text("Type the details instead") }
            }
        }
        return
    }

    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose { executor.shutdown() }
    }

    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            val mainExecutor = ContextCompat.getMainExecutor(viewContext)
            PreviewView(viewContext).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                val future = ProcessCameraProvider.getInstance(viewContext)
                future.addListener({
                    val provider = future.get()
                    val preview = Preview.Builder().build().also { it.surfaceProvider = surfaceProvider }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { imageAnalysis ->
                            imageAnalysis.setAnalyzer(executor) { image ->
                                try {
                                    val text = decodeQr(image)
                                    if (text != null && handled.compareAndSet(false, true)) {
                                        mainExecutor.execute { onLink(PairingLink.parse(text)) }
                                    }
                                } finally {
                                    image.close()
                                }
                            }
                        }
                    runCatching {
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis,
                        )
                    }.onFailure { mainExecutor.execute(onCancel) }
                }, mainExecutor)
            }
        },
    )
}

private val qrHints = mapOf(
    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    DecodeHintType.TRY_HARDER to true,
)

/** Decodes the luma plane of one YUV frame as a QR code; respects row stride padding. */
private fun decodeQr(image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val width = image.width
    val height = image.height
    if (width <= 0 || height <= 0) return null
    val buffer = plane.buffer
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val luma = ByteArray(width * height)
    if (pixelStride == 1 && rowStride == width) {
        buffer.get(luma, 0, minOf(buffer.remaining(), luma.size))
    } else {
        val row = ByteArray(rowStride)
        var offset = 0
        for (y in 0 until height) {
            val remaining = buffer.remaining()
            if (remaining <= 0) break
            val toRead = minOf(rowStride, remaining)
            buffer.get(row, 0, toRead)
            for (x in 0 until width) {
                val index = x * pixelStride
                if (index < toRead) luma[offset + x] = row[index]
            }
            offset += width
        }
    }
    val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
    val reader = MultiFormatReader().apply { setHints(qrHints) }
    return runCatching {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    }.getOrNull()
}
