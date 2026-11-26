package com.rogerstwowayradio.doorcontrol.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// ---- Brand colours: change these to match Rogers Two Way Radio's exact branding ----
val BrandRed = Color(0xFFC8102E)
val BrandNavy = Color(0xFF0F2742)

// ---- Status colours ----
val Amber = Color(0xFFFFB300)
val OkGreen = Color(0xFF2EBD6B)
val Muted = Color(0xFF5D6B7A)

private val Bg = Color(0xFF0B0F14)
private val Surface = Color(0xFF151B23)
private val SurfaceHigh = Color(0xFF1E2630)

private val Scheme = darkColorScheme(
    primary = BrandRed,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF5A0A16),
    onPrimaryContainer = Color(0xFFFFDADB),
    secondary = Amber,
    onSecondary = Color.Black,
    tertiary = BrandNavy,
    background = Bg,
    onBackground = Color(0xFFE8EDF3),
    surface = Surface,
    onSurface = Color(0xFFE8EDF3),
    surfaceVariant = SurfaceHigh,
    onSurfaceVariant = Color(0xFF9AA7B6),
    surfaceContainerLowest = Bg,
    surfaceContainerLow = Surface,
    surfaceContainer = Surface,
    surfaceContainerHigh = SurfaceHigh,
    surfaceContainerHighest = SurfaceHigh,
    outline = Color(0xFF3A4654),
    outlineVariant = Color(0xFF2A3440),
    error = Color(0xFFFF5A5F),
)

private val AppTypography = Typography().let { t ->
    t.copy(
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp),
    )
}

@Composable
fun DoorControlTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = AppTypography, content = content)
}
