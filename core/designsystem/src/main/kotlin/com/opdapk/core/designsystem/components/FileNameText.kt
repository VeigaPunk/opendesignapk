package com.opdapk.core.designsystem.components

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow

/**
 * A file name that never breaks inside its extension.
 *
 * The name is shown on one line and shortened in the middle when it does not fit
 * (`amr-seedream…T014719Z.png`), so the kind of file stays readable at any width and no font scale
 * can leave `.mp4` stranded on a line of its own. The platform's own middle ellipsis does the
 * shortening, so the name is measured, not counted in characters: a wide row shows more of it than
 * a grid cell, and a screen reader still reads the whole name.
 *
 * @param name the file name as the gateway stored it.
 */
@Composable
fun FileNameText(
    name: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
) {
    Text(
        text = name,
        style = style,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.MiddleEllipsis,
        modifier = modifier,
    )
}
