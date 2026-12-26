package com.opdapk.core.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.ceil

/** A way of drawing. [words] is what a prompt says to ask for it. */
enum class ArtStyle(val label: String, val words: String) {
    PHOTO("Photo", "realistic photograph, natural light, fine detail"),
    FILM("Film still", "cinematic film still, moody light, shallow depth of field"),
    WATERCOLOUR("Watercolour", "loose watercolour painting on textured paper"),
    RENDER("3D render", "soft 3D render, rounded shapes, studio light"),
    POSTER("Poster", "flat screen-printed poster, few bold colours"),
    LINE("Line drawing", "minimal ink line drawing on plain paper"),
    PIXEL("Pixel art", "16-bit pixel art, limited palette"),
    PAPER("Paper cut", "layered paper-cut illustration with soft shadows"),
}

/**
 * The same sun over the same hills, drawn in [style], so that styles can be compared at a glance
 * instead of by name. It is decoration beside a label that already names the style, so it has no
 * description of its own.
 */
@Composable
fun ArtStyleScene(style: ArtStyle, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.clipToBounds()) {
        when (style) {
            ArtStyle.PHOTO -> photo()
            ArtStyle.FILM -> film()
            ArtStyle.WATERCOLOUR -> watercolour()
            ArtStyle.RENDER -> render()
            ArtStyle.POSTER -> poster()
            ArtStyle.LINE -> line()
            ArtStyle.PIXEL -> pixel()
            ArtStyle.PAPER -> paper()
        }
    }
}

private val DrawScope.sun: Offset get() = Offset(size.width * 0.66f, size.height * 0.4f)
private val DrawScope.sunRadius: Float get() = size.minDimension * 0.17f

/** The hills in front of each other, 0 the farthest; [close] continues them to the bottom edge. */
private fun DrawScope.hill(index: Int, close: Boolean = true): Path {
    val w = size.width
    val h = size.height
    return Path().apply {
        when (index) {
            0 -> {
                moveTo(0f, h * 0.62f)
                cubicTo(w * 0.2f, h * 0.36f, w * 0.38f, h * 0.44f, w * 0.55f, h * 0.6f)
                cubicTo(w * 0.7f, h * 0.7f, w * 0.85f, h * 0.52f, w, h * 0.56f)
            }

            1 -> {
                moveTo(0f, h * 0.74f)
                cubicTo(w * 0.25f, h * 0.74f, w * 0.45f, h * 0.56f, w * 0.68f, h * 0.68f)
                cubicTo(w * 0.8f, h * 0.74f, w * 0.9f, h * 0.7f, w, h * 0.66f)
            }

            else -> {
                moveTo(0f, h * 0.8f)
                cubicTo(w * 0.2f, h * 0.7f, w * 0.4f, h * 0.88f, w * 0.62f, h * 0.86f)
                cubicTo(w * 0.8f, h * 0.84f, w * 0.9f, h * 0.8f, w, h * 0.84f)
            }
        }
        if (close) {
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
    }
}

private fun DrawScope.photo() {
    drawRect(Brush.verticalGradient(0f to Color(0xFF5B84B1), 0.45f to Color(0xFFF2B98A), 0.7f to Color(0xFFFFE1B8)))
    drawCircle(
        Brush.radialGradient(listOf(Color(0xCCFFF4D6), Color.Transparent), sun, sunRadius * 3.2f),
        sunRadius * 3.2f,
        sun,
    )
    drawCircle(Color(0xFFFFFBEB), sunRadius * 0.62f, sun)
    val bottom = size.height
    drawPath(hill(0), Brush.verticalGradient(listOf(Color(0xFF9C8FA0), Color(0xFFCFA795)), bottom * 0.4f, bottom))
    drawPath(hill(1), Brush.verticalGradient(listOf(Color(0xFF5F6B5C), Color(0xFF8B8465)), bottom * 0.56f, bottom))
    drawPath(hill(2), Brush.verticalGradient(listOf(Color(0xFF2E3C2C), Color(0xFF141D16)), bottom * 0.72f, bottom))
}

private fun DrawScope.film() {
    drawRect(Brush.verticalGradient(0f to Color(0xFF06222B), 0.5f to Color(0xFF1F5A62), 0.72f to Color(0xFFE98B46)))
    drawCircle(
        Brush.radialGradient(listOf(Color(0xFFFFC27A), Color(0x66F0873C), Color.Transparent), sun, sunRadius * 2.6f),
        sunRadius * 2.6f,
        sun,
    )
    drawPath(hill(0), Color(0xFF14444C))
    drawPath(hill(1), Color(0xFF0B2A31))
    drawPath(hill(2), Color(0xFF051419))
    val bar = Size(size.width, size.height * 0.13f)
    drawRect(Color.Black, size = bar)
    drawRect(Color.Black, topLeft = Offset(0f, size.height - bar.height), size = bar)
}

private fun DrawScope.watercolour() {
    drawRect(Color(0xFFFBF7EE))
    val wash = size.minDimension
    drawCircle(Brush.radialGradient(listOf(Color(0x99A9CFE4), Color.Transparent), Offset(wash * 0.35f, wash * 0.2f), wash * 0.75f), wash * 0.75f, Offset(wash * 0.35f, wash * 0.2f))
    // Pigment gathers at the edge of a drop, so the rim is darker than the middle.
    drawCircle(Color(0x73F2A65A), sunRadius * 1.15f, sun)
    drawCircle(Color(0x59E5785A), sunRadius * 1.15f, sun, style = Stroke(sunRadius * 0.14f))
    drawCircle(Color(0x33F2A65A), sunRadius * 1.6f, sun + Offset(sunRadius * 0.3f, -sunRadius * 0.15f))
    listOf(Color(0x668FB3C9), Color(0x7A7FAE8E), Color(0x8C4F8370)).forEachIndexed { i, colour ->
        drawPath(hill(i), colour)
        translate(top = size.height * 0.035f) { drawPath(hill(i), colour.copy(alpha = 0.22f)) }
        drawPath(hill(i, close = false), colour, style = Stroke(wash * 0.012f))
    }
}

private fun DrawScope.render() {
    drawRect(Brush.verticalGradient(listOf(Color(0xFFCBC3FF), Color(0xFFF3D9FF))))
    fun ball(centre: Offset, radius: Float, light: Color, base: Color, shade: Color) = drawCircle(
        Brush.radialGradient(
            0f to light,
            0.45f to base,
            1f to shade,
            center = centre + Offset(-radius * 0.35f, -radius * 0.45f),
            radius = radius * 1.6f,
        ),
        radius,
        centre,
    )
    ball(sun, sunRadius * 1.25f, Color(0xFFFFF1D2), Color(0xFFFFB25E), Color(0xFFE0703F))
    val w = size.width
    val h = size.height
    ball(Offset(w * 0.2f, h * 1.02f), w * 0.36f, Color(0xFFC9FFE9), Color(0xFF6BD6B4), Color(0xFF2B8C78))
    ball(Offset(w * 0.86f, h * 1.1f), w * 0.36f, Color(0xFFBFE3FF), Color(0xFF6BA6F2), Color(0xFF3B5FC0))
    ball(Offset(w * 0.55f, h * 1.16f), w * 0.3f, Color(0xFFFFDCEB), Color(0xFFFF8FB8), Color(0xFFC74F86))
}

private fun DrawScope.poster() {
    drawRect(Color(0xFFF4E3C1))
    val radius = size.minDimension * 0.3f
    val centre = Offset(size.width * 0.6f, size.height * 0.42f)
    drawCircle(Color(0xFFE4472B), radius, centre)
    // The gaps in the sun are the paper showing through.
    repeat(4) { i ->
        val y = centre.y + radius * (0.05f + i * 0.22f)
        drawRect(Color(0xFFF4E3C1), Offset(0f, y), Size(size.width, radius * (0.05f + i * 0.02f)))
    }
    drawPath(hill(1), Color(0xFF1E6F6B))
    drawPath(hill(2), Color(0xFF12303B))
}

private fun DrawScope.line() {
    drawRect(Color(0xFFFAFAF7))
    val ink = Color(0xFF1B1B1F)
    val pen = Stroke(width = size.minDimension * 0.022f, cap = StrokeCap.Round)
    drawCircle(ink, sunRadius, sun, style = pen)
    drawPath(hill(0), Color(0xFFFAFAF7))
    drawPath(hill(0, close = false), ink, style = pen)
    drawPath(hill(1), Color(0xFFFAFAF7))
    drawPath(hill(1, close = false), ink, style = pen)
    drawPath(hill(2), Color(0xFFFAFAF7))
    drawPath(hill(2, close = false), ink, style = pen)
}

private fun DrawScope.pixel() {
    val rows = 14
    val cell = size.height / rows
    val columns = ceil(size.width / cell).toInt()
    val sky = listOf(Color(0xFF2B1B5A), Color(0xFF5A2A82), Color(0xFFA83B86), Color(0xFFF0626B), Color(0xFFFF9D5C))
    val hills = listOf(0.52f to Color(0xFF6B3A8C), 0.7f to Color(0xFF35246B), 0.84f to Color(0xFF17123F))
    // Steps of one cell: up a little, down a little, never the same hill twice.
    val steps = intArrayOf(0, 1, 1, 2, 2, 1, 1, 0, 0, -1, -1, 0, 1, 1, 0, -1, -1, 0, 0, 1)
    for (row in 0 until rows) for (column in 0 until columns) {
        val centre = Offset((column + 0.5f) * cell, (row + 0.5f) * cell)
        var colour = sky[(row * sky.size / (rows * 0.75f)).toInt().coerceAtMost(sky.lastIndex)]
        if ((centre - sun).getDistance() < cell * 2.4f) colour = Color(0xFFFFE08A)
        hills.forEachIndexed { i, (level, shade) ->
            if (row >= (rows * level).toInt() - steps[(column + i * 7) % steps.size]) colour = shade
        }
        // A hair of overlap, or the background shows through between the cells.
        drawRect(colour, Offset(column * cell, row * cell), Size(cell + 0.6f, cell + 0.6f))
    }
}

private fun DrawScope.paper() {
    drawRect(Color(0xFFFFD9C7))
    val depth = size.height * 0.03f
    drawCircle(Color(0x22000000), sunRadius * 1.2f, sun + Offset(0f, depth))
    drawCircle(Color(0xFFFFF6E9), sunRadius * 1.2f, sun)
    listOf(Color(0xFFF7A88B), Color(0xFFDE6E63), Color(0xFF8E3B55)).forEachIndexed { i, colour ->
        translate(top = -depth) { drawPath(hill(i), Color(0x1F000000)) }
        translate(top = -depth / 2) { drawPath(hill(i), Color(0x1F000000)) }
        drawPath(hill(i), colour)
    }
}
