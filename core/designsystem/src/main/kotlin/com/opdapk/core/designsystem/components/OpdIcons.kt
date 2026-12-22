package com.opdapk.core.designsystem.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** The few icons Material does not have, drawn on its 24 dp grid with the outlined set's 2 dp line. */
object OpdIcons {

    /** A pulse line: work going on now. A briefcase reads as "work files" instead. */
    val Activity: ImageVector by lazy {
        ImageVector.Builder(
            name = "Activity",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 12f)
                lineTo(7f, 12f)
                lineTo(10f, 4f)
                lineTo(14f, 20f)
                lineTo(17f, 12f)
                lineTo(21f, 12f)
            }
        }.build()
    }
}
