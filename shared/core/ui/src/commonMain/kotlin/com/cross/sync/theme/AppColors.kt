package com.cross.sync.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

data class AppColors(
    val primary: Color = Color.Unspecified,
    val onPrimary: Color = Color.Unspecified,
    val surface: Color = Color.Unspecified,
    val onSurface: Color = Color.Unspecified,
    val surfaceVariant: Color = Color.Unspecified,
    val onSurfaceVariant: Color = Color.Unspecified,
    val background: Color = Color.Unspecified,
    val outline: Color = Color.Unspecified,
    val redContainer: Color = Color.Unspecified,
    val onRedContainer: Color = Color.Unspecified
)

val lightColors by lazy {
    AppColors(
        primary = Color(0xFF292929),
        onPrimary = Color(0xFFFFFFFF),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF202020),
        surfaceVariant = Color(0xFFEAEAEA),
        onSurfaceVariant = Color(0xFF505050),
        background = Color(0xFFF5F5F5),
        outline = Color(0xFF767676),
        redContainer = Color(0xFFFFDCDC),
        onRedContainer = Color(0xFF875454)
    )
}

/**
 * Neutral graphite surfaces with light active controls.
 */
val darkColors by lazy {
    AppColors(
        primary = Color(0xFFDFDFDF),
        onPrimary = Color(0xFF242424),
        surface = Color(0xFF222222),
        onSurface = Color(0xFFF0F0F0),
        surfaceVariant = Color(0xFF303030),
        onSurfaceVariant = Color(0xFFC5C5C5),
        background = Color(0xFF181818),
        outline = Color(0xFF858585),
        redContainer = Color(0xFF5D2B32),
        onRedContainer = Color(0xFFFFDADD)
    )
}

val LocalAppColors = staticCompositionLocalOf { AppColors() }
