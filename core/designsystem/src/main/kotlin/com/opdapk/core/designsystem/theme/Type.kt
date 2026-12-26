package com.opdapk.core.designsystem.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.opdapk.core.designsystem.R

/**
 * The family for code, file names, model names and prices: JetBrains Mono Nerd Font Mono NL (no
 * ligatures), bundled with Regular, Medium, SemiBold and Bold upright and italic cuts. It is also
 * the whole interface for people who choose the monospaced text style in Settings.
 */
val OpdFontFamily = FontFamily(
    Font(R.font.jetbrains_mono_nl_regular, FontWeight.Normal, FontStyle.Normal),
    Font(R.font.jetbrains_mono_nl_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.jetbrains_mono_nl_medium, FontWeight.Medium, FontStyle.Normal),
    Font(R.font.jetbrains_mono_nl_medium_italic, FontWeight.Medium, FontStyle.Italic),
    Font(R.font.jetbrains_mono_nl_semibold, FontWeight.SemiBold, FontStyle.Normal),
    Font(R.font.jetbrains_mono_nl_semibold_italic, FontWeight.SemiBold, FontStyle.Italic),
    Font(R.font.jetbrains_mono_nl_bold, FontWeight.Bold, FontStyle.Normal),
    Font(R.font.jetbrains_mono_nl_bold_italic, FontWeight.Bold, FontStyle.Italic),
)

/** Headlines and titles: Bricolage Grotesque, one variable file for every weight used here. */
val OpdDisplayFamily = FontFamily(
    variable(R.font.bricolage_grotesque, FontWeight.Medium),
    variable(R.font.bricolage_grotesque, FontWeight.SemiBold),
    variable(R.font.bricolage_grotesque, FontWeight.Bold),
)

/** Everything that is read or tapped: Instrument Sans. */
val OpdTextFamily = FontFamily(
    variable(R.font.instrument_sans, FontWeight.Normal),
    variable(R.font.instrument_sans, FontWeight.Medium),
    variable(R.font.instrument_sans, FontWeight.SemiBold),
    variable(R.font.instrument_sans, FontWeight.Bold),
    variable(R.font.instrument_sans_italic, FontWeight.Normal, FontStyle.Italic),
    variable(R.font.instrument_sans_italic, FontWeight.Medium, FontStyle.Italic),
    variable(R.font.instrument_sans_italic, FontWeight.Bold, FontStyle.Italic),
)

@OptIn(ExperimentalTextApi::class)
private fun variable(resource: Int, weight: FontWeight, style: FontStyle = FontStyle.Normal) =
    Font(resource, weight, style, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

/**
 * The scale. Titles are set tight in the display family and reading text is open in the text
 * family. Line height never drops below the font size, which keeps the scale legible at font scale
 * 2.0.
 */
val OpdTypography = Typography(
    displayLarge = display(52.sp, 56.sp, (-1.4).sp),
    displayMedium = display(44.sp, 48.sp, (-1.1).sp),
    displaySmall = display(36.sp, 40.sp, (-0.9).sp),
    headlineLarge = display(32.sp, 37.sp, (-0.7).sp),
    headlineMedium = display(28.sp, 33.sp, (-0.55).sp),
    headlineSmall = display(24.sp, 29.sp, (-0.4).sp),
    titleLarge = display(21.sp, 27.sp, (-0.3).sp),
    titleMedium = text(16.sp, 22.sp, FontWeight.SemiBold),
    titleSmall = text(14.sp, 20.sp, FontWeight.SemiBold),
    bodyLarge = text(16.sp, 24.sp),
    bodyMedium = text(14.sp, 21.sp),
    bodySmall = text(13.sp, 18.sp),
    labelLarge = text(14.sp, 18.sp, FontWeight.Medium),
    labelMedium = text(12.sp, 16.sp, FontWeight.Medium),
    labelSmall = text(11.sp, 15.sp, FontWeight.Medium),
)

private fun display(size: TextUnit, line: TextUnit, tracking: TextUnit) =
    TextStyle(fontFamily = OpdDisplayFamily, fontSize = size, lineHeight = line, fontWeight = FontWeight.SemiBold, letterSpacing = tracking)

private fun text(size: TextUnit, line: TextUnit, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = OpdTextFamily, fontSize = size, lineHeight = line, fontWeight = weight, letterSpacing = 0.sp)

/** The monospaced text style, for people who prefer the interface to look like their editor. */
val OpdMonoTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 57.sp,
        lineHeight = 62.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.5).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 45.sp,
        lineHeight = 52.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.25).sp,
    ),
    displaySmall = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 36.sp,
        lineHeight = 43.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 32.sp,
        lineHeight = 39.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.25).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 28.sp,
        lineHeight = 35.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.15).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 24.sp,
        lineHeight = 31.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.15.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 16.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.15.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 14.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.2.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.3.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.4.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.5.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = OpdFontFamily,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.5.sp,
    ),
)
