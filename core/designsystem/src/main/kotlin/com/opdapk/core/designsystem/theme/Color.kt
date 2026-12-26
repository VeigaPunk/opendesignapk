package com.opdapk.core.designsystem.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Light palette: clean, slightly cool neutrals with white cards, a deep sea-green primary and a
 * burnt-orange accent. The chrome stays quiet on purpose: colour on screen comes from the work
 * itself (pages, pictures, design systems) and from [KindHues].
 *
 * Every text/container pair clears WCAG AA (4.5:1) at body size on every surface step. The tightest
 * pair is `error` on `surfaceContainerHighest`, at 5.00:1; `onSurface` on `surface` is 16.78:1.
 */
val OpdLightColors = lightColorScheme(
    primary = Color(0xFF0B5A4C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC4F0E4),
    onPrimaryContainer = Color(0xFF00201A),
    inversePrimary = Color(0xFF86E0CB),

    secondary = Color(0xFF4D5B5F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDFE6E6),
    onSecondaryContainer = Color(0xFF1A2326),

    tertiary = Color(0xFF98430F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDCC8),
    onTertiaryContainer = Color(0xFF381300),

    background = Color(0xFFF7F8F7),
    onBackground = Color(0xFF14181A),
    surface = Color(0xFFF7F8F7),
    onSurface = Color(0xFF14181A),
    surfaceVariant = Color(0xFFDEE4E3),
    onSurfaceVariant = Color(0xFF4E585B),
    surfaceTint = Color(0xFF0B5A4C),

    inverseSurface = Color(0xFF262B2E),
    inverseOnSurface = Color(0xFFEEF1F0),

    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),

    outline = Color(0xFF6F797C),
    outlineVariant = Color(0xFFD3D9D9),
    scrim = Color(0xFF000000),

    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD7DBDA),
    surfaceContainer = Color(0xFFEFF1F0),
    surfaceContainerHigh = Color(0xFFE7EAE9),
    surfaceContainerHighest = Color(0xFFDEE2E1),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),

    primaryFixed = Color(0xFFC4F0E4),
    primaryFixedDim = Color(0xFF86E0CB),
    onPrimaryFixed = Color(0xFF00201A),
    onPrimaryFixedVariant = Color(0xFF0B5A4C),
    secondaryFixed = Color(0xFFD8E2E8),
    secondaryFixedDim = Color(0xFFBCC8D1),
    onSecondaryFixed = Color(0xFF16242C),
    onSecondaryFixedVariant = Color(0xFF37444E),
    tertiaryFixed = Color(0xFFFFDCC8),
    tertiaryFixedDim = Color(0xFFFFB48A),
    onTertiaryFixed = Color(0xFF381300),
    onTertiaryFixedVariant = Color(0xFF73310A),
)

/**
 * Dark palette: neutral graphite in evenly spaced steps, so a card, a field and a sheet can be told
 * apart, with a mint primary and a peach accent. The same contrast floor applies; the tightest pair
 * is `onSurfaceVariant` on `surfaceContainerHighest`, at 5.99:1.
 */
val OpdDarkColors = darkColorScheme(
    primary = Color(0xFF86E0CB),
    onPrimary = Color(0xFF00201A),
    primaryContainer = Color(0xFF123F37),
    onPrimaryContainer = Color(0xFFBDF5E6),
    inversePrimary = Color(0xFF0B5A4C),

    secondary = Color(0xFFB9C3C7),
    onSecondary = Color(0xFF232B2F),
    secondaryContainer = Color(0xFF2C3338),
    onSecondaryContainer = Color(0xFFE3E9EB),

    tertiary = Color(0xFFFFB48A),
    onTertiary = Color(0xFF4A1E05),
    tertiaryContainer = Color(0xFF5B2E14),
    onTertiaryContainer = Color(0xFFFFDCC8),

    background = Color(0xFF101214),
    onBackground = Color(0xFFEEF1F0),
    surface = Color(0xFF101214),
    onSurface = Color(0xFFEEF1F0),
    surfaceVariant = Color(0xFF30363B),
    onSurfaceVariant = Color(0xFFAEB7B9),
    surfaceTint = Color(0xFF86E0CB),

    inverseSurface = Color(0xFFEEF1F0),
    inverseOnSurface = Color(0xFF262B2E),

    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),

    outline = Color(0xFF7E888B),
    outlineVariant = Color(0xFF333A3E),
    scrim = Color(0xFF000000),

    surfaceBright = Color(0xFF363D42),
    surfaceDim = Color(0xFF0C0E0F),
    surfaceContainer = Color(0xFF1C2023),
    surfaceContainerHigh = Color(0xFF252A2E),
    surfaceContainerHighest = Color(0xFF30363B),
    surfaceContainerLow = Color(0xFF171A1D),
    surfaceContainerLowest = Color(0xFF0A0C0D),

    primaryFixed = Color(0xFFC4F0E4),
    primaryFixedDim = Color(0xFF86E0CB),
    onPrimaryFixed = Color(0xFF00201A),
    onPrimaryFixedVariant = Color(0xFF0B5A4C),
    secondaryFixed = Color(0xFFD8E2E8),
    secondaryFixedDim = Color(0xFFBCC8D1),
    onSecondaryFixed = Color(0xFF16242C),
    onSecondaryFixedVariant = Color(0xFF37444E),
    tertiaryFixed = Color(0xFFFFDCC8),
    tertiaryFixedDim = Color(0xFFFFB48A),
    onTertiaryFixed = Color(0xFF381300),
    onTertiaryFixedVariant = Color(0xFF73310A),
)
