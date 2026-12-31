package com.opdapk.core.connect.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AddToDrive
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.opdapk.core.connect.Account
import com.opdapk.core.connect.AppClient
import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.Field
import com.opdapk.core.connect.Phone
import com.opdapk.core.connect.Registration
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.SignInDesk
import com.opdapk.core.connect.SignInStage
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.theme.OpdSpacing
import kotlinx.coroutines.launch

/** A plain picture for each service; none of them is a logo. */
val Service.icon: ImageVector
    get() = when (this) {
        Service.GITHUB -> Icons.Outlined.Code
        Service.DRIVE -> Icons.Outlined.AddToDrive
        Service.YOUTUBE -> Icons.Outlined.SmartDisplay
        Service.TIKTOK -> Icons.Outlined.MusicNote
        Service.INSTAGRAM -> Icons.Outlined.CameraAlt
        Service.FACEBOOK -> Icons.Outlined.Flag
        Service.X -> Icons.Outlined.Tag
        Service.LINKEDIN -> Icons.Outlined.WorkOutline
        Service.VIMEO -> Icons.Outlined.PlayCircle
        Service.BLUESKY -> Icons.Outlined.CloudQueue
        Service.MASTODON -> Icons.Outlined.Forum
        Service.TELEGRAM -> Icons.AutoMirrored.Outlined.Send
        Service.DAILYMOTION -> Icons.Outlined.Videocam
        Service.PEERTUBE -> Icons.Outlined.Hub
    }

@Composable
internal fun Quiet(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)

@Composable
internal fun Problem(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite })

/** The services, each with whose account is connected. */
@Composable
fun ConnectionList(connections: Connections, services: List<Service>, onOpen: (Service) -> Unit, modifier: Modifier = Modifier) {
    val connected by connections.state.collectAsState()
    LaunchedEffect(Unit) { connections.load() }
    Column(modifier) {
        services.forEach { service ->
            val account = connected?.account(service)
            ServiceRow(service, account?.let { "Connected as ${it.label}" } ?: "Not connected", account != null) { onOpen(service) }
        }
    }
}

@Composable
internal fun ServiceRow(service: Service, about: String, connected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        Icon(service.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(service.label, style = MaterialTheme.typography.bodyLarge)
            Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (connected) Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    }
}

/** One service: how to sign in, how far a sign-in is, or whose account is connected. Belongs into something that scrolls. */
@Composable
fun ServicePage(service: Service, connections: Connections, desk: SignInDesk, phone: Phone, modifier: Modifier = Modifier) {
    val connected by connections.state.collectAsState()
    val signIn by desk.state.collectAsState()
    LaunchedEffect(Unit) { connections.load() }
    // What is typed here can be a password, so it is never put into saved state, which Android writes to disk.
    val typed = remember(service) { mutableStateMapOf<String, String>() }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg)) {
        val all = connected
        val account = all?.account(service)
        val stage = signIn?.takeIf { it.service == service }?.stage
        when {
            all == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            account != null -> Connected(service, account, connections, all.services, phone)
            stage is SignInStage.Code -> TypeCode(stage, phone, desk::leave)
            stage is SignInStage.InBrowser -> Waiting("Finish signing in in the browser", "The app waits here and goes on by itself.", "Open the page again", { phone.open(stage.page) }, desk::leave)
            stage == SignInStage.Working -> Waiting("Connecting to ${service.label}", null, null, {}, desk::leave)
            else -> SignInForm(service, connections, typed, (stage as? SignInStage.Failed)?.message, phone) { fields -> desk.start(service, fields, phone) }
        }
    }
}

@Composable
private fun Connected(service: Service, account: Account, connections: Connections, all: Set<Service>, phone: Phone) {
    val scope = rememberCoroutineScope()
    var asking by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    OpdCard {
        Row(Modifier.padding(OpdSpacing.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.lg)) {
            Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("Connected", style = MaterialTheme.typography.titleMedium)
                Quiet(account.label)
            }
        }
    }
    Quiet(service.help)
    OutlinedButton(onClick = { asking = true }, enabled = !leaving, modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget)) { Text("Sign out") }
    TextButton(onClick = { phone.open(service.address) }) { Text("Manage access at ${host(service.address)}") }
    if (asking) {
        val shared = service.registration == Registration.GOOGLE && all.any { it != service && it.registration == Registration.GOOGLE }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Sign out of ${service.label}?") },
            text = {
                Text(
                    "The sign-in is removed from this phone. Nothing you saved or published there changes." +
                        if (shared) " Google keeps the access open for as long as another Google service is connected in this app." else "",
                )
            },
            confirmButton = {
                Button(onClick = {
                    asking = false
                    leaving = true
                    scope.launch { connections.signOut(service) }
                }, colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) { Text("Sign out") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Waiting(title: String, about: String?, again: String?, onAgain: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (about != null) Quiet(about)
    }
    LinearProgressIndicator(Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
        if (again != null) OutlinedButton(onClick = onAgain, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text(again) }
        TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Cancel") }
    }
}

@Composable
private fun TypeCode(stage: SignInStage.Code, phone: Phone, onCancel: () -> Unit) {
    Text("Enter this code on GitHub", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    OpdCard {
        SelectionContainer(Modifier.align(Alignment.CenterHorizontally).padding(OpdSpacing.xl)) {
            Text(stage.code, style = MaterialTheme.typography.displaySmall, fontFamily = FontFamily.Monospace)
        }
    }
    Quiet("GitHub asks for it to be sure that it is you who connects this phone. The app goes on by itself afterwards.")
    Button(onClick = {
        phone.copy(stage.code)
        phone.open(stage.page)
    }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(20.dp))
        Text("Copy the code and open GitHub", modifier = Modifier.padding(start = OpdSpacing.sm))
    }
    LinearProgressIndicator(Modifier.fillMaxWidth())
    TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Cancel") }
}

private val TOKEN = Field("token", "Token", "A classic token with the scopes repo, read:org and gist, or a fine-grained one", secret = true)
private const val NEW_TOKEN = "https://github.com/settings/tokens/new?scopes=repo,read:org,gist&description=OPD"

@Composable
private fun SignInForm(service: Service, connections: Connections, typed: MutableMap<String, String>, failed: String?, phone: Phone, onSignIn: (Map<String, String>) -> Unit) {
    val scope = rememberCoroutineScope()
    val registration = service.registration
    val known = registration?.let(connections::client)
    val withTool = service == Service.GITHUB && connections.gh != null
    var byHand by rememberSaveable(service.id) { mutableStateOf(false) }
    var missing by remember(service) { mutableStateOf<String?>(null) }
    val registering = registration != null && (known == null || byHand)
    val fields = when {
        service != Service.GITHUB -> service.fields
        withTool && !byHand -> emptyList()
        else -> listOf(TOKEN)
    }

    Quiet(service.help)
    (missing ?: failed)?.let { Problem(it) }
    registration?.takeIf { registering }?.let { RegistrationForm(it, typed, phone) }
    fields.forEach { field -> TypedField(field, typed) }

    val action = when {
        withTool && !byHand -> "Sign in with GitHub"
        service.browser && service != Service.GITHUB -> "Sign in with ${registration?.label ?: service.label}"
        else -> "Connect"
    }
    Button(modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), onClick = {
        val id = typed[CLIENT].orEmpty().trim()
        val secret = typed[SECRET].orEmpty().trim()
        val needed = fields.firstOrNull { !it.optional && typed[it.key].isNullOrBlank() }?.label
            ?: registration?.takeIf { registering }?.let { if (id.isEmpty()) it.clientLabel else if (secret.isEmpty() && it.secretLabel != null && !it.secretOptional) it.secretLabel else null }
        missing = needed?.let { "Enter “$it” first." }
        if (needed == null) {
            val values = fields.associate { it.key to typed[it.key].orEmpty() }
            if (registering) {
                scope.launch {
                    connections.saveClient(registration, AppClient(id, secret))
                    byHand = false
                    onSignIn(values)
                }
            } else {
                onSignIn(values)
            }
        }
    }) { Text(action) }

    when {
        withTool -> TextButton(onClick = { byHand = !byHand }) { Text(if (byHand) "Sign in with a code instead" else "Use a token instead") }
        registration != null && known != null -> TextButton(onClick = { byHand = !byHand }) { Text(if (byHand) "Keep the saved registration" else "Change the app registration") }
    }
    val page = if (service == Service.GITHUB) NEW_TOKEN.takeIf { byHand || !withTool } else service.address.takeIf { fields.any { it.secret } }
    if (page != null) TextButton(onClick = { phone.open(page) }) { Text(if (service == Service.PEERTUBE) "Find a server" else "Get it at ${host(page)}") }
    Quiet("What you enter is encrypted on this phone and goes only to ${registration?.label ?: service.label}.")
}

private const val CLIENT = "registration id"
private const val SECRET = "registration secret"

@Composable
private fun RegistrationForm(registration: Registration, typed: MutableMap<String, String>, phone: Phone) {
    OpdCard {
        Column(Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
            Text("Once: register your own app at ${registration.label}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            registration.steps.forEachIndexed { at, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                    Text("${at + 1}.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.widthIn(min = 20.dp))
                    SelectionContainer(Modifier.weight(1f)) { Text(step, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            OutlinedButton(onClick = { phone.open(registration.address) }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Open ${host(registration.address)}") }
            TypedField(Field(CLIENT, registration.clientLabel), typed)
            registration.secretLabel?.let { TypedField(Field(SECRET, it, secret = true, optional = registration.secretOptional), typed) }
        }
    }
}

@Composable
private fun TypedField(field: Field, typed: MutableMap<String, String>) {
    OutlinedTextField(
        value = typed[field.key].orEmpty(), onValueChange = { typed[field.key] = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(if (field.optional) "${field.label} (optional)" else field.label) },
        supportingText = if (field.hint.isEmpty()) null else ({ Text(field.hint) }),
        visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (field.secret) KeyboardType.Password else KeyboardType.Text, imeAction = ImeAction.Next),
    )
}

private fun host(address: String): String = address.substringAfter("://").substringBefore('/').removePrefix("www.")
