package com.dialmesh.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dialmesh.storage.ThemeMode

/**
 * DialMesh 2.0 Modern Electric Blue / Cyan / Slate Material 3 & One UI-inspired palette.
 */
object DialMeshPalette {
    val ElectricBlue = Color(0xFF2563EB)
    val ElectricBlueLight = Color(0xFF3B82F6)
    val ElectricBlueGlow = Color(0xFF60A5FA)
    val CyanAccent = Color(0xFF06B6D4)
    val CyanBright = Color(0xFF22D3EE)

    val SuccessGreen = Color(0xFF10B981)
    val WarningAmber = Color(0xFFF59E0B)
    val DangerRed = Color(0xFFEF4444)

    // Dark Surfaces (Slate / Deep Navy — premium OLED & One UI dark)
    val DarkBg = Color(0xFF0A0F1C)
    val DarkSurface = Color(0xFF111827)
    val DarkSurfaceVariant = Color(0xFF1E293B)
    val DarkOutline = Color(0xFF334155)
    val DarkOnSurface = Color(0xFFF8FAFC)
    val DarkOnSurfaceMuted = Color(0xFF94A3B8)

    // Light Surfaces (Crisp White / Cool Slate — One UI light)
    val LightBg = Color(0xFFF1F5F9)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceVariant = Color(0xFFE2E8F0)
    val LightOutline = Color(0xFFCBD5E1)
    val LightOnSurface = Color(0xFF0F172A)
    val LightOnSurfaceMuted = Color(0xFF475569)
}

val LocalHapticsEnabled = staticCompositionLocalOf { true }

private val DialMeshDarkColorScheme = darkColorScheme(
    primary = DialMeshPalette.ElectricBlueLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = DialMeshPalette.CyanBright,
    onSecondary = Color(0xFF082F49),
    secondaryContainer = Color(0xFF164E63),
    onSecondaryContainer = Color(0xFFCFFAFE),
    tertiary = DialMeshPalette.SuccessGreen,
    onTertiary = Color.White,
    background = DialMeshPalette.DarkBg,
    onBackground = DialMeshPalette.DarkOnSurface,
    surface = DialMeshPalette.DarkSurface,
    onSurface = DialMeshPalette.DarkOnSurface,
    surfaceVariant = DialMeshPalette.DarkSurfaceVariant,
    onSurfaceVariant = DialMeshPalette.DarkOnSurfaceMuted,
    outline = DialMeshPalette.DarkOutline,
    outlineVariant = Color(0xFF1E293B),
    error = DialMeshPalette.DangerRed,
    onError = Color.White,
    errorContainer = Color(0xFF450A0A),
    onErrorContainer = Color(0xFFFECACA),
)

private val DialMeshLightColorScheme = lightColorScheme(
    primary = DialMeshPalette.ElectricBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = DialMeshPalette.CyanAccent,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFFAFE),
    onSecondaryContainer = Color(0xFF155E75),
    tertiary = DialMeshPalette.SuccessGreen,
    onTertiary = Color.White,
    background = DialMeshPalette.LightBg,
    onBackground = DialMeshPalette.LightOnSurface,
    surface = DialMeshPalette.LightSurface,
    onSurface = DialMeshPalette.LightOnSurface,
    surfaceVariant = DialMeshPalette.LightSurfaceVariant,
    onSurfaceVariant = DialMeshPalette.LightOnSurfaceMuted,
    outline = DialMeshPalette.LightOutline,
    outlineVariant = Color(0xFFE2E8F0),
    error = DialMeshPalette.DangerRed,
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF991B1B),
)

private val DialMeshModernTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
)

@Composable
fun DialMeshTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    hapticsEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val useDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val colors = if (useDark) DialMeshDarkColorScheme else DialMeshLightColorScheme

    CompositionLocalProvider(LocalHapticsEnabled provides hapticsEnabled) {
        MaterialTheme(
            colorScheme = colors,
            typography = DialMeshModernTypography,
            content = content,
        )
    }
}
