package opd.phone

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

import opd.jvm.resource

/** A font of the app by its number in the app's `R.font`. Compose has a function of this name for it that only works on Android. */
fun Font(resId: Int, weight: FontWeight = FontWeight.Normal, style: FontStyle = FontStyle.Normal, variationSettings: FontVariation.Settings = FontVariation.Settings(weight, style)): Font {
    val name = fontNames[resId]
    val bytes = checkNotNull(resource("font/$name.ttf")) { "no font $name" }.use { it.readBytes() }
    return androidx.compose.ui.text.platform.Font("$name-${weight.weight}-$style", bytes, weight, style, variationSettings)
}
