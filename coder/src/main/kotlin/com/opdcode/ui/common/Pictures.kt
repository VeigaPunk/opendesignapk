package com.opdcode.ui.common

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.opdcode.data.Project
import com.opdcode.engine.agent.ProjectKind

/** What a design system looks like in five roles, worked out from its published swatches. */
data class Look(val page: Color, val card: Color, val ink: Color, val quiet: Color, val accent: Color)

/**
 * The catalogue lists a page colour first and an accent last; between them come a card colour, the
 * text colour and a quieter text colour, not all of which every system has.
 */
fun lookOf(swatches: List<String>): Look {
    val colors = swatches.map { Color(android.graphics.Color.parseColor(it)) }
    val page = colors.first()
    fun distance(color: Color) = contrast(page, color)
    val middle = colors.drop(1).dropLast(1)
    val ink = (middle.ifEmpty { colors }).maxBy(::distance).takeIf { distance(it) >= 4.5f } ?: if (page.luminance() > 0.5f) Color.Black else Color.White
    val card = middle.filter { it != ink }.minByOrNull(::distance)?.takeIf { distance(it) < 1.6f } ?: page
    val quiet = middle.firstOrNull { it != ink && it != card && distance(it) > 2f } ?: ink.copy(alpha = 0.6f)
    return Look(page, card, ink, quiet, colors.last())
}

private fun contrast(a: Color, b: Color): Float {
    val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
    return (light + 0.05f) / (dark + 0.05f)
}

/**
 * A small page set in a design system's own colours: a bar, a headline, text, a button and a card. It
 * shows the palette at work, where a row of dots only lists it.
 */
@Composable
fun Specimen(look: Look, modifier: Modifier = Modifier) {
    Canvas(modifier.clipToBounds().background(look.page).clearAndSetSemantics {}) {
        val unit = size.width / 100f
        fun bar(x: Float, y: Float, width: Float, height: Float, color: Color, round: Float = height / 2) =
            drawRoundRect(color, Offset(x * unit, y * unit), Size(width * unit, height * unit), CornerRadius(round * unit))
        bar(8f, 8f, 5f, 5f, look.accent)
        bar(66f, 9f, 11f, 2.6f, look.quiet.copy(alpha = look.quiet.alpha * 0.7f))
        bar(81f, 9f, 11f, 2.6f, look.quiet.copy(alpha = look.quiet.alpha * 0.7f))
        bar(8f, 23f, 58f, 6.4f, look.ink, 1.6f)
        bar(8f, 32.5f, 40f, 6.4f, look.ink, 1.6f)
        bar(8f, 43.5f, 46f, 2.6f, look.quiet)
        bar(8f, 48.5f, 34f, 2.6f, look.quiet)
        bar(8f, 56f, 23f, 8.4f, look.accent, 2.6f)
        val edge = look.ink.copy(alpha = 0.14f)
        for (index in 0..2) {
            val x = 8f + index * 29f
            bar(x - 0.4f, 70.6f, 26.8f, 30.8f, edge, 3.2f)
            bar(x, 71f, 26f, 30f, look.card, 3f)
        }
    }
}

/** The picture of a bundled template, or a quiet block until it is there. */
@Composable
fun TemplateCover(id: String, modifier: Modifier = Modifier) {
    val covers = LocalGraph.current.covers
    val picture by produceState(covers.keptTemplate(id), id) { value = covers.template(id) }
    Picture(picture, modifier) { Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh)) }
}

/** The project's own page once it has been previewed; before that, its design system or its kind. */
@Composable
fun ProjectCover(project: Project, modifier: Modifier = Modifier) {
    val graph = LocalGraph.current
    val picture by produceState(graph.covers.keptProject(project), project.id, project.cover) { value = graph.covers.project(project) }
    val scheme = MaterialTheme.colorScheme
    Picture(picture, modifier) {
        val system = graph.catalogue.system(project.designSystem)
        when {
            project.kind == ProjectKind.CODE -> CodeSketch(Modifier.fillMaxSize())
            else -> Specimen(
                remember(system, scheme) {
                    system?.let { lookOf(it.swatches) } ?: Look(scheme.surfaceContainerHigh, scheme.surfaceContainerHighest, scheme.outline, scheme.outlineVariant, scheme.primary)
                },
                Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun Picture(picture: ImageBitmap?, modifier: Modifier, otherwise: @Composable () -> Unit) {
    Crossfade(picture, modifier.clearAndSetSemantics {}, label = "picture") { shown ->
        if (shown == null) otherwise() else Image(shown, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
    }
}

/** Lines of code without words, for a project that has no page to show. */
@Composable
private fun CodeSketch(modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val lines = listOf(0f to listOf(14f, 22f), 6f to listOf(18f, 10f, 20f), 6f to listOf(30f), 12f to listOf(12f, 26f), 12f to listOf(20f, 8f, 12f), 6f to listOf(16f), 0f to listOf(8f), 0f to listOf(24f, 14f), 6f to listOf(28f, 16f))
    val colors = listOf(scheme.primary, scheme.outline, scheme.tertiary)
    Canvas(modifier.clipToBounds().background(scheme.surfaceContainerHigh)) {
        val unit = size.width / 100f
        lines.forEachIndexed { row, (indent, words) ->
            var x = 10f + indent
            words.forEachIndexed { index, width ->
                drawRoundRect(colors[(row + index) % 3].copy(alpha = 0.75f), Offset(x * unit, (10f + row * 8f) * unit), Size(width * unit, 3f * unit), CornerRadius(1.5f * unit))
                x += width + 4f
            }
        }
    }
}
