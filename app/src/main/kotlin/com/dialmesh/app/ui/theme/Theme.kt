package com.dialmesh.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 1995–2002 Industrial 56K Modem / CRT Hardware Console Palette.
 */
object DialMeshColors {
    val ObsidianBg = Color(0xFF0A0E0D)
    val CharcoalPanel = Color(0xFF111917)
    val RecessedWell = Color(0xFF0D1412)
    val ElevatedBay = Color(0xFF172320)
    val BezelBorder = Color(0xFF283D36)
    val BezelHighlight = Color(0xFF39594E)

    val PhosphorGreen = Color(0xFF33FF66)
    val PhosphorGreenContainer = Color(0xFF12361D)
    val CyberCyan = Color(0xFF00E5FF)
    val CyberCyanContainer = Color(0xFF0B2F36)
    val ModemAmber = Color(0xFFFFB000)
    val ModemAmberContainer = Color(0xFF382805)
    val CrimsonAlert = Color(0xFFFF3B30)
    val CrimsonContainer = Color(0xFF3B1210)

    val TerminalWhite = Color(0xFFE8F4EF)
    val MutedPhosphor = Color(0xFF8CA89C)
    val DimLedOff = Color(0xFF22302B)
}

private val DialMeshDarkColorScheme = darkColorScheme(
    primary = DialMeshColors.PhosphorGreen,
    onPrimary = Color(0xFF031C08),
    primaryContainer = DialMeshColors.PhosphorGreenContainer,
    onPrimaryContainer = DialMeshColors.PhosphorGreen,
    secondary = DialMeshColors.CyberCyan,
    onSecondary = Color(0xFF001F24),
    secondaryContainer = DialMeshColors.CyberCyanContainer,
    onSecondaryContainer = DialMeshColors.CyberCyan,
    tertiary = DialMeshColors.ModemAmber,
    onTertiary = Color(0xFF241700),
    tertiaryContainer = DialMeshColors.ModemAmberContainer,
    onTertiaryContainer = DialMeshColors.ModemAmber,
    error = DialMeshColors.CrimsonAlert,
    onError = Color(0xFF290000),
    errorContainer = DialMeshColors.CrimsonContainer,
    onErrorContainer = Color(0xFFFFB4AB),
    background = DialMeshColors.ObsidianBg,
    onBackground = DialMeshColors.TerminalWhite,
    surface = DialMeshColors.CharcoalPanel,
    onSurface = DialMeshColors.TerminalWhite,
    surfaceVariant = DialMeshColors.ElevatedBay,
    onSurfaceVariant = DialMeshColors.MutedPhosphor,
    outline = DialMeshColors.BezelBorder,
    outlineVariant = DialMeshColors.DimLedOff,
)

val DialMeshTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.8.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.6.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.5.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.6.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.7.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.5.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.5.sp,
    ),
)

@Composable
fun DialMeshTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = DialMeshDarkColorScheme,
        typography = DialMeshTypography,
        content = content,
    )
}
