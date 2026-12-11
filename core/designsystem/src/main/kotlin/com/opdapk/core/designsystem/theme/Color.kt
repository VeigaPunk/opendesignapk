package com.opdapk.core.designsystem.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Light palette: warm paper surfaces over deep ink, an ink-teal primary and a deep ember accent.
 *
 * Every text/container pair clears WCAG AA (4.5:1) at body size, including the neutral-on-surface
 * pairs used for secondary copy and the inverse pair. The tightest shipped pair is the ember
 * tertiary on `surfaceContainerHighest`, at 4.67:1; `onSurface` on paper is 14.98:1.
 */
val OpdLightColors = lightColorScheme(
    primary = Color(0xFF12403C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCDE7E0),
    onPrimaryContainer = Color(0xFF04211E),
    inversePrimary = Color(0xFF9FD3C7),

    secondary = Color(0xFF55636E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD8E2E8),
    onSecondaryContainer = Color(0xFF16242C),

    tertiary = Color(0xFF9E461A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDCC6),
    onTertiaryContainer = Color(0xFF3A1405),

    background = Color(0xFFF5F2EA),
    onBackground = Color(0xFF13201E),
    surface = Color(0xFFF5F2EA),
    onSurface = Color(0xFF13201E),
    surfaceVariant = Color(0xFFDCE7E2),
    onSurfaceVariant = Color(0xFF46524E),
    surfaceTint = Color(0xFF12403C),

    inverseSurface = Color(0xFF24302E),
    inverseOnSurface = Color(0xFFEDF1EE),

    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),

    outline = Color(0xFF6F7B77),
    outlineVariant = Color(0xFFC6D0CB),
    scrim = Color(0xFF000000),

    surfaceBright = Color(0xFFFFFCF6),
    surfaceDim = Color(0xFFDAD6CA),
    surfaceContainer = Color(0xFFF0ECE2),
    surfaceContainerHigh = Color(0xFFEAE5D9),
    surfaceContainerHighest = Color(0xFFE3DED1),
    surfaceContainerLow = Color(0xFFFAF7F0),
    surfaceContainerLowest = Color(0xFFFFFFFF),

    primaryFixed = Color(0xFFCDE7E0),
    primaryFixedDim = Color(0xFF9FD3C7),
    onPrimaryFixed = Color(0xFF04211E),
    onPrimaryFixedVariant = Color(0xFF12403C),
    secondaryFixed = Color(0xFFD8E2E8),
    secondaryFixedDim = Color(0xFFBCC8D1),
    onSecondaryFixed = Color(0xFF16242C),
    onSecondaryFixedVariant = Color(0xFF37444E),
    tertiaryFixed = Color(0xFFFFDCC6),
    tertiaryFixedDim = Color(0xFFE9A57A),
    onTertiaryFixed = Color(0xFF3A1405),
    onTertiaryFixedVariant = Color(0xFF6B2C0C),
)

/**
 * Dark palette: near-black ink surfaces, a pale teal primary and a warm ember accent. The same
 * contrast floor applies; the tightest shipped pair here is `onSurfaceVariant` on
 * `surfaceVariant`, at 5.48:1.
 */
val OpdDarkColors = darkColorScheme(
    primary = Color(0xFF9FD3C7),
    onPrimary = Color(0xFF00201C),
    primaryContainer = Color(0xFF0F4A43),
    onPrimaryContainer = Color(0xFFC5F2E6),
    inversePrimary = Color(0xFF12403C),

    secondary = Color(0xFFBCC8D1),
    onSecondary = Color(0xFF25323A),
    secondaryContainer = Color(0xFF3A4952),
    onSecondaryContainer = Color(0xFFD7E3EB),

    tertiary = Color(0xFFE9A57A),
    onTertiary = Color(0xFF431D0A),
    tertiaryContainer = Color(0xFF6B3417),
    onTertiaryContainer = Color(0xFFFFDBC8),

    background = Color(0xFF0D1414),
    onBackground = Color(0xFFE4E9E6),
    surface = Color(0xFF0D1414),
    onSurface = Color(0xFFE4E9E6),
    surfaceVariant = Color(0xFF3C4744),
    onSurfaceVariant = Color(0xFFBAC6C1),
    surfaceTint = Color(0xFF9FD3C7),

    inverseSurface = Color(0xFFE4E9E6),
    inverseOnSurface = Color(0xFF26312F),

    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),

    outline = Color(0xFF86928D),
    outlineVariant = Color(0xFF3C4744),
    scrim = Color(0xFF000000),

    surfaceBright = Color(0xFF2F3B39),
    surfaceDim = Color(0xFF0A1010),
    surfaceContainer = Color(0xFF151F1E),
    surfaceContainerHigh = Color(0xFF202A28),
    surfaceContainerHighest = Color(0xFF2A3533),
    surfaceContainerLow = Color(0xFF111A19),
    surfaceContainerLowest = Color(0xFF070D0D),

    primaryFixed = Color(0xFFCDE7E0),
    primaryFixedDim = Color(0xFF9FD3C7),
    onPrimaryFixed = Color(0xFF04211E),
    onPrimaryFixedVariant = Color(0xFF12403C),
    secondaryFixed = Color(0xFFD8E2E8),
    secondaryFixedDim = Color(0xFFBCC8D1),
    onSecondaryFixed = Color(0xFF16242C),
    onSecondaryFixedVariant = Color(0xFF37444E),
    tertiaryFixed = Color(0xFFFFDCC6),
    tertiaryFixedDim = Color(0xFFE9A57A),
    onTertiaryFixed = Color(0xFF3A1405),
    onTertiaryFixedVariant = Color(0xFF6B2C0C),
)
