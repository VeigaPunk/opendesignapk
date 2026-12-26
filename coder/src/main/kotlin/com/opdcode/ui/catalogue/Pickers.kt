package com.opdcode.ui.catalogue

import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.edgeFade
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.engine.assets.Catalogue
import com.opdcode.engine.assets.DesignSystem
import com.opdcode.engine.assets.Template
import com.opdcode.engine.preview.PreviewServer
import com.opdcode.engine.preview.SiteSource
import com.opdcode.run.ProjectWebClient
import com.opdcode.run.secure
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.SearchField
import com.opdcode.ui.common.Specimen
import com.opdcode.ui.common.TemplateCover
import com.opdcode.ui.common.lookOf
import java.io.InputStream

@Composable
fun DesignSystemPicker(selected: String?, onPick: (String?) -> Unit, onBack: () -> Unit) {
    val systems = LocalGraph.current.catalogue.index.systems
    PickerScreen(
        title = "Design system", search = "Search ${systems.size} systems", entries = systems, category = { it.category },
        text = { "${it.name} ${it.category} ${it.description}" }, id = { it.id },
        intro = "Colours, type and spacing for the model to follow. The named ones are aesthetic inspiration, not official or affiliated with any brand.",
        noneTitle = "No design system", noneText = "The model picks a look that fits the request.",
        noneSelected = selected == null, onNone = { onPick(null) }, onBack = onBack,
    ) { system -> SystemCard(system, system.id == selected) { onPick(system.id) } }
}

@Composable
fun TemplatePicker(selected: String?, onPick: (String?) -> Unit, onBack: () -> Unit) {
    var example by rememberSaveable { mutableStateOf<String?>(null) }
    val catalogue = LocalGraph.current.catalogue
    catalogue.template(example)?.let { template ->
        TemplateExample(catalogue, template, onUse = { onPick(template.id) }, onBack = { example = null })
        return
    }
    val templates = catalogue.index.templates
    PickerScreen(
        title = "Template", search = "Search ${templates.size} templates", entries = templates, category = { it.category },
        text = { "${it.name} ${it.category} ${it.description}" }, id = { it.id },
        intro = "Working instructions for one kind of page, from Open Design's open-source collection.",
        noneTitle = "No template", noneText = "For anything that does not fit one of these.",
        noneSelected = selected == null, onNone = { onPick(null) }, onBack = onBack,
    ) { template -> TemplateCard(template, template.id == selected, onExample = { example = template.id }) { onPick(template.id) } }
}

@Composable
private fun <T> PickerScreen(
    title: String, search: String, entries: List<T>, category: (T) -> String, text: (T) -> String, id: (T) -> String, intro: String,
    noneTitle: String, noneText: String, noneSelected: Boolean, onNone: () -> Unit, onBack: () -> Unit, card: @Composable (T) -> Unit,
) {
    BackHandler(onBack = onBack)
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val list = rememberLazyGridState()
    val categories = remember(entries) { entries.map(category).distinct().sorted() }
    val shown = entries.filter { entry ->
        (chosen == null || category(entry) == chosen) && query.lowercase().split(' ').all { it in text(entry).lowercase() }
    }
    Scaffold(topBar = { OpdBar(title, list.canScrollBackward, onBack) }, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.padding(horizontal = OpdSpacing.lg)) {
                SearchField(query, { query = it }, search)
                CategoryRow(categories, chosen) { chosen = it }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(156.dp), state = list, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(OpdSpacing.lg, OpdSpacing.sm, OpdSpacing.lg, OpdSpacing.xxl),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md), horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                val wide: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
                item(key = "intro", span = wide) { Quiet(intro) }
                if (query.isBlank() && chosen == null) {
                    item(key = "none", span = wide) {
                        OpdCard(onClick = onNone, selected = noneSelected) {
                            Column(Modifier.padding(OpdSpacing.lg)) {
                                Text(noneTitle, style = MaterialTheme.typography.titleSmall)
                                Text(noneText, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                items(shown, key = { id(it) }) { card(it) }
                if (shown.isEmpty()) item(span = wide) { Quiet("Nothing matches.", Modifier.padding(vertical = OpdSpacing.lg)) }
            }
        }
    }
}

@Composable
private fun CategoryRow(categories: List<String>, selected: String?, onSelect: (String?) -> Unit) {
    val scroll = rememberScrollState()
    Row(
        modifier = Modifier.edgeFade(scroll, horizontal = true, color = MaterialTheme.colorScheme.surface).horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text("All") })
        categories.forEach { name -> FilterChip(selected = selected == name, onClick = { onSelect(name) }, label = { Text(name) }) }
    }
}

@Composable
private fun SystemCard(system: DesignSystem, selected: Boolean, onPick: () -> Unit) {
    OpdCard(onClick = onPick, selected = selected) {
        Specimen(remember(system.id) { lookOf(system.swatches) }, Modifier.fillMaxWidth().aspectRatio(4f / 3f))
        Column(Modifier.padding(OpdSpacing.md), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            Text(system.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Quiet(system.description, maxLines = 3)
        }
    }
}

/** The system's main colours. They repeat what the name and description say, so a screen reader skips them. */
@Composable
fun Swatches(colors: List<String>, sizeDp: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy((-sizeDp / 4).dp), modifier = Modifier.clearAndSetSemantics {}) {
        colors.take(6).forEach { hex ->
            Box(
                Modifier.size(sizeDp.dp).background(Color(android.graphics.Color.parseColor(hex)), CircleShape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            )
        }
    }
}

@Composable
private fun TemplateCard(template: Template, selected: Boolean, onExample: () -> Unit, onPick: () -> Unit) {
    OpdCard(onClick = onPick, selected = selected) {
        TemplateCover(template.id, Modifier.fillMaxWidth().aspectRatio(4f / 3f))
        Column(Modifier.padding(start = OpdSpacing.md, end = OpdSpacing.md, top = OpdSpacing.md), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            Text(template.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Quiet(template.description, maxLines = 3)
        }
        TextButton(onClick = onExample, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget), contentPadding = PaddingValues(horizontal = OpdSpacing.md)) { Text("See an example") }
    }
}

private class TemplateSource(private val catalogue: Catalogue, private val template: Template) : SiteSource {
    override fun paths() = listOf("example.html") + template.files
    override fun open(path: String): InputStream? = catalogue.templateFile(template.id, path)?.byteInputStream()
}

@Composable
private fun TemplateExample(catalogue: Catalogue, template: Template, onUse: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val server = remember(template.id) { PreviewServer("example-${template.id}", TemplateSource(catalogue, template)) { false } }
    Scaffold(
        topBar = { OpdBar(template.name, scrolled = false, onBack = onBack) },
        bottomBar = {
            Column(
                Modifier.background(MaterialTheme.colorScheme.surface).navigationBarsPadding().padding(OpdSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                Quiet("An example from Open Design. Yours will follow your own request and design system.")
                Button(onClick = onUse, modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget)) { Text("Use this template") }
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        var loading by remember { mutableStateOf(true) }
        var drawn by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().padding(padding)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        secure(this)
                        webViewClient = object : ProjectWebClient(server) {
                            override fun onFailedRequest(description: String) = Unit
                            override fun onPageCommitVisible(view: WebView, url: String) {
                                drawn = true
                            }
                            override fun onPageFinished(view: WebView, url: String) {
                                loading = false
                            }
                        }
                        loadUrl(server.url("example.html"))
                    }
                },
                onRelease = { it.destroy() },
            )
            if (!drawn) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest))
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
