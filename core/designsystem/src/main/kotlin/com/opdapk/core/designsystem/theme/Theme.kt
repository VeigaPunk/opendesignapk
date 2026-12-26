package com.opdapk.core.designsystem.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext

/**
 * App theme.
 *
 * Dark brand colours are the default. [dynamicColor] opts into the wallpaper-derived palette only
 * where the platform supports it (API 31+); older devices and opt-outs always get [OpdLightColors]
 * or [OpdDarkColors]. [mono] sets the whole interface in the code font. Typography and shape tokens come from the same module, so a feature cannot
 * drift from the scale by constructing its own [MaterialTheme].
 */
@Composable
fun OpdTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    mono: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> OpdDarkColors
        else -> OpdLightColors
    }
    CompositionLocalProvider(LocalKindHues provides if (darkTheme) DarkKindHues else LightKindHues) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = if (mono) OpdMonoTypography else OpdTypography,
            shapes = OpdShapes,
            content = content,
        )
    }
}
