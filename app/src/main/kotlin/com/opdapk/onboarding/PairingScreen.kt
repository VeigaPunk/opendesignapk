package com.opdapk.onboarding

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.QrCode
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.connection.GatewayRepository
import com.opdapk.core.designsystem.components.opdTopBarColors
import com.opdapk.core.designsystem.components.opdTopBarExpandedHeight
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.int
import com.opdapk.core.network.GatewayException
import com.opdapk.nav.PairingLink
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal const val PAIRING_LINK_INCOMPLETE =
    "That link is missing the gateway address or the code — type them below."

private const val NO_CAMERA_NOTICE =
    "This device has no camera. Type the gateway address and the code below."

private const val CAMERA_FAILED_NOTICE =
    "The camera could not be opened. Type the gateway address and the code below."

private const val NOT_A_PAIRING_CODE = "That is not a pairing code from the gateway."

/**
 * What to tell the user about a pairing link that arrived with the screen, or null when it carries
 * both fields. A link missing either half must land on the form with this line, never an empty form.
 */
internal fun pairingLinkProblem(url: String?, code: String?): String? =
    if (url.isNullOrBlank() || code.isNullOrBlank()) PAIRING_LINK_INCOMPLETE else null

/** The gateway prints eight digits, and a shorter code can only be refused. */
internal const val PAIRING_CODE_LENGTH = 8

/** What the code field says under itself: where the code comes from, then how much is missing. */
internal fun pairingCodeHint(code: String): String {
    val missing = PAIRING_CODE_LENGTH - code.length
    return when {
        code.isEmpty() -> "Run opdgw pair on the host to get one. It works once, for 10 minutes."
        missing > 0 -> if (missing == 1) "1 more digit" else "$missing more digits"
        else -> "All $PAIRING_CODE_LENGTH digits entered."
    }
}

/**
 * Pairing: scan the terminal QR or type the address and the eight-digit code. The QR carries the
 * gateway's certificate fingerprint, which is what makes a self-signed gateway trustworthy.
 *
 * The exchange runs in a [PairingViewModel], so rotating the phone mid-pairing keeps the button
 * honest and the answer still arrives, and a camera that cannot open falls back to the form.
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
    arrivedFromLink: Boolean = false,
) {
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val pairing: PairingViewModel = viewModel {
        PairingViewModel(graph.gateway, deviceName())
    }

    val hasCamera = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }
    // A deep link always carries at least one field; a plain "pair again" arrives with none. A link
    // with no fields at all is still a link, and the screen says so instead of opening the camera.
    val arrivedWithLinkData = arrivedFromLink ||
        initialUrl != null || initialCode != null || initialFingerprint != null
    val incompleteLink = arrivedWithLinkData && pairingLinkProblem(initialUrl, initialCode) != null

    var url by rememberSaveable { mutableStateOf(initialUrl.orEmpty()) }
    var code by rememberSaveable { mutableStateOf(initialCode.orEmpty()) }
    var fingerprint by rememberSaveable { mutableStateOf(initialFingerprint) }
    var scanning by rememberSaveable {
        mutableStateOf(startWithScanner && hasCamera && !incompleteLink)
    }
    var notice by rememberSaveable {
        mutableStateOf(
            when {
                incompleteLink -> PAIRING_LINK_INCOMPLETE
                startWithScanner && !hasCamera -> NO_CAMERA_NOTICE
                else -> null
            },
        )
    }

    fun applyLink(link: PairingLink?) {
        if (link == null) {
            notice = NOT_A_PAIRING_CODE
            return
        }
        link.url?.takeIf { it.isNotBlank() }?.let { url = it }
        link.code?.takeIf { it.isNotBlank() }?.let { code = it }
        link.fingerprint?.let { fingerprint = it }
        scanning = false
        notice = pairingLinkProblem(url, code)
        pairing.detailsChanged()
    }

    val canPair = !pairing.pairing && url.isNotBlank() && code.length == PAIRING_CODE_LENGTH
    val keyboard = LocalSoftwareKeyboardController.current
    val scroll = rememberScrollState()

    fun submit() {
        if (!canPair) return
        // The keyboard would cover the answer, which appears under the fields.
        keyboard?.hide()
        pairing.pair(url, code, fingerprint)
    }

    LaunchedEffect(pairing.paired) {
        if (pairing.paired) {
            pairing.consumePaired()
            onPaired()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                expandedHeight = opdTopBarExpandedHeight(),
                colors = opdTopBarColors(scrolled = scroll.canScrollBackward),
                title = {
                    Text(
                        text = "Pair a gateway",
                        maxLines = 2,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = dropUnlessResumed { onBack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
            // The preview never owns more than half the viewport and never drops below a usable
            // height, so landscape still leaves room for the form below it.
            val previewMaxHeight = (maxHeight * 0.5f).coerceAtLeast(240.dp)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(horizontal = OpdSpacing.xl, vertical = OpdSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                if (scanning) {
                    ScannerPanel(
                        onLink = ::applyLink,
                        onUnavailable = { message ->
                            scanning = false
                            notice = message
                        },
                        onTypeInstead = { scanning = false },
                        previewMaxHeight = previewMaxHeight,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "Point the camera at the QR code in the gateway terminal, or type the details below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (hasCamera) {
                    OutlinedButton(
                        onClick = {
                            notice = null
                            scanning = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCode,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(end = OpdSpacing.sm)
                                .size(20.dp),
                        )
                        Text("Use the camera")
                    }
                }

                notice?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                OutlinedTextField(
                    value = url,
                    onValueChange = { value ->
                        // The terminal prints the whole link under the QR; pasting it here fills in
                        // the address, the code and the certificate pin together.
                        val link = PairingLink.parse(value)
                        if (link != null) {
                            applyLink(link)
                        } else {
                            url = value
                            notice = null
                            pairing.detailsChanged()
                        }
                    },
                    label = { Text("Gateway address") },
                    placeholder = { Text("https://studio.local:8790") },
                    singleLine = true,
                    supportingText = {
                        Text("Or paste the whole opdapk:// link. Plain http:// is only for a gateway reached over USB.")
                    },
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { value ->
                        code = value.filter(Char::isDigit).take(PAIRING_CODE_LENGTH)
                        notice = null
                        pairing.detailsChanged()
                    },
                    label = { Text("Pairing code") },
                    placeholder = { Text("$PAIRING_CODE_LENGTH digits") },
                    singleLine = true,
                    supportingText = { Text(pairingCodeHint(code)) },
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                fingerprint
                    ?.takeUnless { it.isBlank() || it.equals("none", ignoreCase = true) }
                    ?.let {
                        Text(
                            text = "The certificate from the QR is pinned to this gateway.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                pairing.error?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
                Button(
                    enabled = canPair,
                    onClick = ::submit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .semantics {
                            if (pairing.pairing) stateDescription = "Pairing in progress"
                        },
                ) {
                    if (pairing.pairing) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = OpdSpacing.sm)
                                .size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                    Text(if (pairing.pairing) "Pairing…" else "Pair")
                }
            }
        }
    }
}

/**
 * Pairing state that outlives the screen: a rotation during the exchange keeps the button in its
 * "Pairing…" state, and the result still lands when the reply arrives. All of it dies with the
 * screen; a fresh visit starts idle instead of inheriting a spinner that can never finish.
 *
 * An exchange belongs to the details it was started with: editing them, or leaving the screen,
 * cancels it, so a late reply can never pair a gateway the person has already moved away from.
 */
internal class PairingViewModel(
    private val gateway: GatewayRepository,
    private val deviceName: String,
) : ViewModel() {

    var pairing by mutableStateOf(false)
        private set

    var paired by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    private var exchange: Job? = null

    fun pair(url: String, code: String, pinSha256: String?) {
        if (pairing || paired) return
        val pin = pinSha256?.trim()?.takeIf { it.isNotEmpty() }
        pairing = true
        error = null
        exchange = viewModelScope.launch {
            val result = gateway.pair(
                baseUrl = url.trim(),
                code = code.trim(),
                deviceName = deviceName,
                pinSha256 = pin,
            )
            pairing = false
            result.fold(
                onSuccess = { paired = true },
                onFailure = { throwable -> error = pairingFailureMessage(throwable) },
            )
        }
    }

    /** The address, the code or the pin changed: any answer still on its way is for other details. */
    fun detailsChanged() {
        exchange?.cancel()
        exchange = null
        pairing = false
        error = null
    }

    /** Acknowledges the navigation [paired] asked for. */
    fun consumePaired() {
        paired = false
    }
}

/**
 * What a failed exchange tells the person: the failure's own message (the repository and the client
 * already word plain-http refusals and certificate failures for this screen), except that a rate
 * limit names its wait.
 */
private fun pairingFailureMessage(throwable: Throwable): String {
    val failure = throwable as? GatewayException
    return when (failure?.code) {
        ErrorCodes.RATE_LIMITED -> rateLimitedMessage(failure.detail?.int("retryAfterSec"))
        else -> throwable.message?.takeIf { it.isNotBlank() } ?: "The gateway refused the pairing."
    }
}

private fun rateLimitedMessage(retryAfterSec: Int?): String {
    val wait = when {
        retryAfterSec == null || retryAfterSec <= 0 -> return "Too many pairing attempts. Wait a minute, then try again."
        retryAfterSec == 1 -> "1 second"
        retryAfterSec < 120 -> "$retryAfterSec seconds"
        else -> "${(retryAfterSec + 59) / 60} minutes"
    }
    return "Too many pairing attempts. Try again in $wait."
}

/**
 * Camera preview with one QR decoder. One frame is analysed at a time, so a slow device drops
 * frames instead of queueing them, and a decoded link is delivered once, on the main thread. A QR
 * code that is not a pairing link is reported once and scanning goes on.
 *
 * A missing permission, a missing camera or a camera that cannot be bound all end on the manual
 * form with a plain explanation; the preview is never left as an empty box.
 */
@Composable
private fun ScannerPanel(
    onLink: (PairingLink?) -> Unit,
    onUnavailable: (String) -> Unit,
    onTypeInstead: () -> Unit,
    previewMaxHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    // After a second refusal Android stops showing the dialog, so asking again does nothing and the
    // only way back is the app's own page in system settings. Closing the dialog without an answer
    // looks the same as that once, so a first refusal without a rationale is asked again.
    var blocked by rememberSaveable { mutableStateOf(false) }
    var hadRationale by rememberSaveable { mutableStateOf(false) }
    var refusals by rememberSaveable { mutableIntStateOf(0) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { result ->
        granted = result
        val rationale = context.canExplainCamera()
        if (!result) refusals++
        blocked = !result && !rationale && (hadRationale || refusals > 1)
    }
    fun askForCamera() {
        hadRationale = context.canExplainCamera()
        permissionLauncher.launch(Manifest.permission.CAMERA)
    }
    LifecycleResumeEffect(Unit) {
        // Coming back from system settings with the camera allowed opens the preview by itself.
        granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        onPauseOrDispose { }
    }

    LaunchedEffect(Unit) {
        if (!granted) askForCamera()
    }

    if (!granted) {
        Surface(
            modifier = modifier,
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(OpdSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                Text(
                    text = if (blocked) {
                        "Android has blocked the camera for this app. Allow it in the app's settings, " +
                            "or type the details instead."
                    } else {
                        "The camera is only used to read the pairing code. You can type the details instead."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(
                    onClick = {
                        if (blocked) {
                            context.openAppSettings()
                        } else {
                            askForCamera()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(if (blocked) "Open app settings" else "Allow camera")
                }
                TextButton(
                    onClick = onTypeInstead,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Type the details instead")
                }
            }
        }
        return
    }

    val executor = remember { Executors.newSingleThreadExecutor() }
    val providerRef = remember { AtomicReference<ProcessCameraProvider?>(null) }
    val disposed = remember { AtomicBoolean(false) }
    val handled = remember { AtomicBoolean(false) }
    val rejected = remember { AtomicReference<String?>(null) }
    val linkState = rememberUpdatedState(onLink)
    val unavailableState = rememberUpdatedState(onUnavailable)

    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            providerRef.getAndSet(null)?.unbindAll()
            executor.shutdown()
        }
    }

    AndroidView(
        modifier = modifier
            .heightIn(min = 240.dp, max = previewMaxHeight)
            .clip(MaterialTheme.shapes.large)
            .semantics { contentDescription = "Camera preview for the pairing code" },
        factory = { viewContext ->
            val mainExecutor = ContextCompat.getMainExecutor(viewContext)
            PreviewView(viewContext).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                val future = runCatching { ProcessCameraProvider.getInstance(viewContext) }.getOrElse {
                    mainExecutor.execute { unavailableState.value(CAMERA_FAILED_NOTICE) }
                    return@apply
                }
                future.addListener({
                    if (disposed.get()) return@addListener
                    val provider = runCatching { future.get() }.getOrNull()
                    if (provider == null) {
                        mainExecutor.execute { unavailableState.value(CAMERA_FAILED_NOTICE) }
                        return@addListener
                    }
                    providerRef.set(provider)
                    val selector = runCatching {
                        when {
                            provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ->
                                CameraSelector.DEFAULT_BACK_CAMERA
                            provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) ->
                                CameraSelector.DEFAULT_FRONT_CAMERA
                            else -> null
                        }
                    }.getOrNull()
                    if (selector == null) {
                        mainExecutor.execute { unavailableState.value(CAMERA_FAILED_NOTICE) }
                        return@addListener
                    }
                    val preview = Preview.Builder().build().also { it.surfaceProvider = surfaceProvider }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { imageAnalysis ->
                            imageAnalysis.setAnalyzer(executor) { image ->
                                try {
                                    val plane = image.planes.firstOrNull()
                                    val text = plane?.let {
                                        decodeQrFrame(
                                            it.buffer,
                                            image.width,
                                            image.height,
                                            it.rowStride,
                                            it.pixelStride,
                                        )
                                    }
                                    val link = text?.let(PairingLink::parse)
                                    if (link != null) {
                                        if (handled.compareAndSet(false, true)) {
                                            mainExecutor.execute { linkState.value(link) }
                                        }
                                    } else if (text != null && rejected.getAndSet(text) != text) {
                                        // Some other QR code in view: say so once and keep looking.
                                        mainExecutor.execute { linkState.value(null) }
                                    }
                                } finally {
                                    image.close()
                                }
                            }
                        }
                    runCatching {
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                    }.onFailure {
                        mainExecutor.execute { unavailableState.value(CAMERA_FAILED_NOTICE) }
                    }
                }, mainExecutor)
            }
        },
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** True between the first refusal and the one after which Android stops asking. */
private fun Context.canExplainCamera(): Boolean =
    findActivity()?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true

private fun Context.openAppSettings() {
    val page = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
    runCatching { startActivity(page) }
}

/** Human-readable device name for the gateway's device list. */
private fun deviceName(): String =
    listOfNotNull(Build.MANUFACTURER, Build.MODEL)
        .joinToString(" ")
        .replaceFirstChar(Char::uppercase)
        .take(48)
        .ifBlank { "Android device" }
