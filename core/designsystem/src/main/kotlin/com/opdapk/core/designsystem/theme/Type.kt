package com.opdapk.core.designsystem.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.opdapk.core.designsystem.R

/**
 * The studio's signature family: JetBrains Mono Nerd Font Mono NL (no ligatures), bundled with
 * Regular, Medium, SemiBold and Bold upright and italic cuts.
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

/**
 * Editorial scale on [OpdFontFamily].
 *
 * Display and headline styles tighten tracking and open the leading so long titles read like a
 * magazine masthead; body styles loosen tracking for comfortable paragraphs; labels stay compact
 * with wide tracking so they read as metadata. Line height never drops below the font size, which
 * keeps the scale legible at font scale 2.0.
 */
val OpdTypography = Typography(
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
