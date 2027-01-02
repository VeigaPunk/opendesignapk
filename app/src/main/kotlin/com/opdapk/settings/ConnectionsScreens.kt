package com.opdapk.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.ui.ConnectionList
import com.opdapk.core.connect.ui.ServicePage
import com.opdapk.core.connect.ui.rememberPhone
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.voice.ui.VoicePage
import com.opdapk.core.designsystem.components.opdTopBarColors
import com.opdapk.core.designsystem.components.opdTopBarExpandedHeight

/** Where files can be saved and published, and who is signed in there. */
@Composable
fun ConnectionsScreen(onBack: () -> Unit, onOpen: (Service) -> Unit) {
    val connections = LocalAppGraph.current.connections
    Page("Connections", onBack, margin = false) {
        Heading("Files")
        ConnectionList(connections, listOf(Service.GITHUB, Service.DRIVE), onOpen)
        Heading("Publishing")
        ConnectionList(connections, Service.platforms, onOpen)
        Text(
            "Each sign-in is stored encrypted on this phone and is only sent to the service it belongs to. To publish, open a picture or a video in the Library.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = OpdSpacing.lg),
        )
    }
}

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = OpdSpacing.lg).semantics { heading() })

@Composable
fun ConnectionScreen(service: Service, onBack: () -> Unit) {
    val graph = LocalAppGraph.current
    Page(service.label, onBack) { ServicePage(service, graph.connections, graph.signIn, rememberPhone()) }
}

/** The languages that the microphone in the prompts understands. */
@Composable
fun VoiceScreen(onBack: () -> Unit) = Page("Voice typing", onBack, margin = false) { VoicePage() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Page(title: String, onBack: () -> Unit, margin: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 2) },
                expandedHeight = opdTopBarExpandedHeight(),
                colors = opdTopBarColors(scrolled = scroll.canScrollBackward),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") } },
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(scroll), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = if (margin) OpdSpacing.lg else 0.dp, vertical = OpdSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md), content = content,
            )
        }
    }
}
