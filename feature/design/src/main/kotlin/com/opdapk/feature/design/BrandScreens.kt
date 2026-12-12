package com.opdapk.feature.design

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Set on the list's saved state by a finished extraction so the list reads its new brand. */
private const val BRANDS_RELOAD_KEY = "brands_reload"

/** Every brand the design service knows, with the way to extract another one. */
@Composable
internal fun BrandsScreen(nav: NavHostController) {
    val entry = nav.currentBackStackEntry
    val api = rememberGatewayApi()
    val load = rememberOdLoad { client -> client.odGet(OdPaths.BRANDS) }
    LaunchedEffect(entry) {
        val handle = entry?.savedStateHandle ?: return@LaunchedEffect
        handle.getStateFlow<String?>(BRANDS_RELOAD_KEY, null).collect { pending ->
            if (pending != null) {
                handle.remove<String>(BRANDS_RELOAD_KEY)
                load.reload()
            }
        }
    }

    DesignScaffold(
        title = "Brands",
        onBack = { nav.popBackStack() },
        actions = {
            IconButton(
                onClick = { load.reload() },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh brands")
            }
            IconButton(
                onClick = { nav.navigate(BrandExtractRoute) { launchSingleTop = true } },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Extract a brand")
            }
        },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        OdLoadBox(
            load = load,
            modifier = modifier,
            emptyTitle = "No brands yet",
            emptyMessage = "Brands you extract from a page appear here, ready to use as a design source.",
            isEmpty = { answer -> answer.brands().isEmpty() },
        ) { answer ->
            val brands = answer.brands()
            val bottomBar = rememberBottomBarPadding()
            LazyColumn(
                modifier = modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = OpdSpacing.lg,
                    end = OpdSpacing.lg,
                    top = OpdSpacing.sm,
                    bottom = OpdSpacing.lg + bottomBar,
                ),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                items(brands, key = { it.id }) { brand ->
                    BrandRow(brand = brand, onOpen = {
                        nav.navigate(BrandDetailRoute(brand.id)) { launchSingleTop = true }
                    })
                }
            }
        }
    }
}

@Composable
private fun BrandRow(brand: OdBrand, onOpen: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .clickable(onClick = onOpen),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = brand.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val status = brand.status?.takeIf { it.isNotBlank() }
            if (status != null) {
                Text(
                    text = status.replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            brand.description?.takeIf { it.isNotBlank() }?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** One brand: what it is called, where it came from, and what it is wired to. */
@Composable
internal fun BrandDetailScreen(id: String, nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdCachedLoad("brand:$id", id) { client -> client.odGet(OdPaths.brand(id)) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = rememberOdContext()

    DesignScaffold(
        title = "Brand",
        onBack = { nav.popBackStack() },
        snackbar = snackbar,
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        OdLoadBox(
            load = load,
            modifier = modifier,
            emptyTitle = "That brand is not here",
            emptyMessage = "The design service did not return this brand.",
        ) { answer ->
            val brand = answer.brandRecord()
            if (brand == null) {
                EmptyState(
                    title = "That brand is not here",
                    message = "The design service did not return a brand record.",
                    modifier = modifier,
                )
                return@OdLoadBox
            }
            val sourceUrl = brand.sourceUrl?.takeIf { it.isNotBlank() }
            val bottomBar = rememberBottomBarPadding()
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                    .padding(bottom = bottomBar),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                SectionCard(title = brand.name) {
                    KeyValue(
                        label = "Status",
                        value = brand.status?.takeIf { it.isNotBlank() }
                            ?.replaceFirstChar { it.uppercase() },
                    )
                    KeyValue(label = "Design system", value = brand.designSystemId)
                    KeyValue(label = "Project", value = brand.projectId)
                    brand.description?.takeIf { it.isNotBlank() }?.let { description ->
                        Text(text = description, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (sourceUrl != null) {
                    SectionCard(title = "Source page") {
                        Text(
                            text = sourceUrl,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = {
                                if (!openExternal(context, sourceUrl)) {
                                    scope.launch {
                                        snackbar.showSnackbar("No browser could open that link.")
                                    }
                                }
                            },
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text("Open page")
                        }
                    }
                }
            }
        }
    }
}

/** A guided form that extracts a brand from a link or from HTML the user already has. */
@Composable
internal fun BrandExtractScreen(nav: NavHostController) {
    val api = rememberGatewayApi()
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var html by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    var resultId by rememberSaveable { mutableStateOf<String?>(null) }
    var resultStatus by rememberSaveable { mutableStateOf<String?>(null) }

    fun submit() {
        val client = api ?: return
        val trimmedName = name.trim()
        val trimmedUrl = url.trim()
        val problem = when {
            trimmedName.isEmpty() -> "Give the brand a name."
            trimmedUrl.isEmpty() && html.isBlank() -> "Add a page link or paste the page's HTML."
            trimmedUrl.isNotEmpty() && !isHttpUrl(trimmedUrl) ->
                "Enter a full link starting with http:// or https://."
            else -> null
        }
        if (problem != null) {
            error = problem
            return
        }
        error = null
        submitting = true
        scope.launch {
            try {
                val body = buildJsonObject {
                    put("name", trimmedName)
                    if (trimmedUrl.isNotEmpty()) put("url", trimmedUrl)
                    if (html.isNotBlank()) put("html", html)
                }
                val answer = client.odPost(OdPaths.BRANDS_EXTRACT, body) as? JsonObject
                val brand = answer?.obj("brand")
                resultId = brand?.string("id") ?: answer?.string("id")
                resultStatus = brand?.string("status") ?: answer?.string("status")
                submitted = true
                nav.previousBackStackEntry?.savedStateHandle?.set(BRANDS_RELOAD_KEY, "1")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = describe(e)
            } finally {
                submitting = false
            }
        }
    }

    DesignScaffold(
        title = "Extract a brand",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        val bottomBar = rememberBottomBarPadding()
        Column(
            modifier = modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                .padding(bottom = bottomBar),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            if (submitted) {
                SectionCard(title = "Extraction started") {
                    KeyValue(label = "Brand id", value = resultId)
                    KeyValue(label = "Status", value = resultStatus)
                    Text(
                        text = "The design service is working on this brand in the background. " +
                            "It will appear in Brands when it is ready.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(
                        onClick = { nav.popBackStack() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Back to brands")
                    }
                }
            } else {
                SectionCard(title = "Before you start") {
                    Text(
                        text = "Extracting from a link starts background work on the design service. " +
                            "You can leave this screen while it finishes.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "Pasting HTML extracts from the page source you provide, so no page is fetched.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SectionCard(title = "Brand details") {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Brand name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Page link") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        supportingText = { Text("http:// or https://") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    )
                    OutlinedTextField(
                        value = html,
                        onValueChange = { html = it },
                        label = { Text("Page HTML") },
                        supportingText = { Text("Paste the page's HTML when you cannot share its link.") },
                        minLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "Add a link or the page's HTML, or both.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                error?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = { submit() },
                    enabled = !submitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(if (submitting) "Extracting…" else "Extract brand")
                }
            }
        }
    }
}

/** The brand record, whether the answer is the record itself or wraps it in `brand`. */
private fun JsonElement?.brandRecord(): OdBrand? {
    val outer = this as? JsonObject ?: return null
    return OdBrand(outer.obj("brand") ?: outer)
}

/** True only for an absolute `http` or `https` link with a host. */
internal fun isHttpUrl(value: String): Boolean {
    val uri = runCatching { Uri.parse(value.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase()
    return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
}
