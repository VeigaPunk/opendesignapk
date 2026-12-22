package com.opdapk.shell

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.channels.Channel

/**
 * Whether the content the shell hosts is scrolled away from its top.
 *
 * The shell does not own the lists it hosts, and adding up nested-scroll deltas goes stale as soon
 * as another area or sub-tab is shown. Every scrolling container already publishes its position for
 * screen readers, so [ContentScrollHost] looks those up and [isScrolled] reads the live values.
 */
@Stable
internal class ContentScroll {
    /** One entry per scrolling container on screen, in drawing order. */
    var regions: List<ScrollRegion> by mutableStateOf(emptyList())

    val isScrolled: Boolean by derivedStateOf { regions.any { it.range.isAwayFromTop() } }

    /** Signalled whenever a scrolling container enters or leaves the screen. */
    val containersChanged = Channel<Unit>(Channel.CONFLATED)
}

internal class ScrollRegion(val bounds: Rect, val range: ScrollAxisRange)

/** Hosts [content] and keeps [scroll] in step with the scrolling containers inside it. */
@Composable
internal fun ContentScrollHost(
    scroll: ContentScroll,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val root = LocalView.current as? RootForTest
    LaunchedEffect(scroll, root) {
        for (signal in scroll.containersChanged) {
            // The new container is placed in the current frame; it can be read from the next one.
            withFrameNanos { }
            scroll.regions = root?.semanticsOwner?.unmergedRootSemanticsNode
                ?.find { ShellContent in it.config }
                ?.scrollRegions()
                .orEmpty()
        }
    }
    val overscroll = LocalOverscrollFactory.current
    val reporting = remember(overscroll, scroll) {
        overscroll?.let { ReportingOverscrollFactory(it, scroll.containersChanged) }
    }
    CompositionLocalProvider(LocalOverscrollFactory provides reporting) {
        Box(modifier = modifier.semantics { this[ShellContent] = Unit }) { content() }
    }
}

private val ShellContent = SemanticsPropertyKey<Unit>("OpdShellContent")

private fun SemanticsNode.find(match: (SemanticsNode) -> Boolean): SemanticsNode? =
    if (match(this)) this else children.firstNotNullOfOrNull { it.find(match) }

private fun SemanticsNode.scrollRegions(): List<ScrollRegion> {
    val found = mutableListOf<ScrollRegion>()
    fun visit(node: SemanticsNode) {
        val range = node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        // A scroll inside a scroll (a log, a long prompt) is part of its page: the page decides.
        if (range == null) node.children.forEach(::visit) else found += ScrollRegion(node.boundsInRoot, range)
    }
    visit(this)
    return found.uncovered()
}

/** Leaves out what is off screen or under a later region, such as the list below an open detail. */
internal fun List<ScrollRegion>.uncovered(): List<ScrollRegion> = filterIndexed { index, region ->
    !region.bounds.isEmpty && drop(index + 1).none { region.bounds.center in it.bounds }
}

internal fun ScrollAxisRange.isAwayFromTop(): Boolean =
    if (reverseScrolling) value() < maxValue() else value() > 0f

/**
 * The platform's overscroll effect, which also reports when the container it belongs to is attached
 * or detached. Every scrolling container asks for one, which makes this the one place that sees a
 * screen or sub-tab being swapped inside a feature.
 */
private data class ReportingOverscrollFactory(
    private val platform: OverscrollFactory,
    private val changed: Channel<Unit>,
) : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect =
        ReportingOverscrollEffect(platform.createOverscrollEffect(), changed)
}

private class ReportingOverscrollEffect(
    private val platform: OverscrollEffect,
    changed: Channel<Unit>,
) : OverscrollEffect by platform {
    override val node: DelegatableNode = object : DelegatingNode() {
        init {
            delegate(platform.node)
        }

        override fun onAttach() {
            changed.trySend(Unit)
        }

        override fun onDetach() {
            changed.trySend(Unit)
        }
    }
}
