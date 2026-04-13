package com.judev.fipperai.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = FipperCyan,
    secondary = FipperMagenta,
    tertiary = FipperCyanBright,
    background = FipperDarkBackground,
    surface = FipperDarkSurface,
    surfaceVariant = FipperDarkSurfaceVariant,
    onPrimary = FipperDarkBackground,
    onSecondary = FipperDarkBackground,
    onTertiary = FipperDarkBackground,
    onBackground = FipperDarkOnSurface,
    onSurface = FipperDarkOnSurface,
    onSurfaceVariant = FipperDarkOnSurfaceVariant,
    outline = FipperDarkOutline,
    error = androidx.compose.ui.graphics.Color(0xFFFF4D4D),
    onError = FipperDarkBackground
)

private val LightColorScheme = lightColorScheme(
    primary = FipperCyan,
    secondary = FipperMagenta,
    tertiary = FipperMagentaBright,
    background = FipperLightBackground,
    surface = FipperLightSurface,
    surfaceVariant = FipperLightSurfaceVariant,
    onPrimary = FipperLightSurface,
    onSecondary = FipperLightSurface,
    onTertiary = FipperLightSurface,
    onBackground = FipperLightOnSurface,
    onSurface = FipperLightOnSurface,
    onSurfaceVariant = FipperLightOnSurfaceVariant,
    outline = FipperLightOutline,
    error = androidx.compose.ui.graphics.Color(0xFFB00020),
    onError = FipperLightSurface
)

@Composable
fun FipperAiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Dynamic color is available on Android 12+
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
