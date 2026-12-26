package com.opdapk.core.designsystem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.opdapk.core.model.AssetKind

/** A container colour and the colour of what is drawn on it. */
@Immutable
data class KindHue(val container: Color, val content: Color)

/**
 * One hue for each kind of media, the same wherever that kind appears. The hue only repeats what an
 * icon or a word already says. Every pair is at least 6.9:1.
 */
@Immutable
data class KindHues(val image: KindHue, val video: KindHue, val audio: KindHue)

val LightKindHues = KindHues(
    image = KindHue(Color(0xFFFFE3D3), Color(0xFF7A3410)),
    video = KindHue(Color(0xFFDFE3FF), Color(0xFF333F9C)),
    audio = KindHue(Color(0xFFE9EFB4), Color(0xFF4C5200)),
)

val DarkKindHues = KindHues(
    image = KindHue(Color(0xFF3D2417), Color(0xFFFFB48A)),
    video = KindHue(Color(0xFF262B4F), Color(0xFFB6C0FF)),
    audio = KindHue(Color(0xFF343811), Color(0xFFDCE775)),
)

val LocalKindHues = staticCompositionLocalOf { DarkKindHues }

/** The hue of [kind]; documents and unknown files stay neutral. */
@Composable
fun kindHue(kind: AssetKind?): KindHue {
    val hues = LocalKindHues.current
    val scheme = MaterialTheme.colorScheme
    return when (kind) {
        AssetKind.IMAGE -> hues.image
        AssetKind.VIDEO -> hues.video
        AssetKind.AUDIO -> hues.audio
        else -> KindHue(scheme.surfaceContainerHigh, scheme.onSurfaceVariant)
    }
}
