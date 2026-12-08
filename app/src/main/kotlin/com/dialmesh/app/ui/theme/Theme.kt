package com.dialmesh.app.ui.theme

import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dialmesh.app.R
import com.dialmesh.storage.AnimationIntensity
import com.dialmesh.storage.ThemeMode

/**
 * DialMesh Liquid Glass Palette (iOS 27 / One UI 9 aesthetic).
 *
 * Deep OLED obsidian base with translucent frosted-glass surfaces,
 * specular top-edge highlights, and luminous sapphire-blue accents.
 */
object AmoledPalette {
    val PureBlack = Color(0xFF03050A)
    val SecondaryBlack = Color(0xCC121826)
    val CardBlack = Color(0xFF121722)
    val SecondarySurface = Color(0xFF1C2434)
    val ElevatedSurface = Color(0xFF253046)
    val SubtleBorder = Color(0xFF283347)
    val StrongBorder = Color(0xFF3E4E6B)

    val Accent = Color(0xFF2F9BFF)
    val AccentDeep = Color(0xFF0066FF)
    val AccentSubtle = Color(0xFF153054)

    // Liquid Glass specular & frosted tokens
    val GlassSurfaceTop = Color(0xFF1C2434)
    val GlassSurfaceBottom = Color(0xFF101520)
    val GlassBorderTop = Color(0x4DFFFFFF)
    val GlassBorderBottom = Color(0x14FFFFFF)
    val GlassPillTop = Color(0x4D3898FF)
    val GlassPillBottom = Color(0x240A84FF)
    val GlassPillBorder = Color(0x667CC4FF)
    val AmbientGlow = Color(0x241B4B8A)

    val TextPrimary = Color(0xFFF7F9FC)
    val TextLight = Color(0xFFD0D9E8)
    val TextSecondary = Color(0xFF8C98AE)
    val TextMuted = Color(0xFF5D687D)

    val DisabledSurface = Color(0xFF131822)
    val DisabledContent = Color(0xFF4B5568)

    val IconPrimary = Color(0xFFF7F9FC)
    val IconSecondary = Color(0xFF9EAAC0)
    val HighContrastInverse = Color(0xFFFFFFFF)
}

val LocalHapticsEnabled = staticCompositionLocalOf { true }
val LocalReduceMotion = staticCompositionLocalOf { false }
val LocalAnimationIntensity = staticCompositionLocalOf { AnimationIntensity.NORMAL }

private val DialMeshAmoledColorScheme = darkColorScheme(
    primary = AmoledPalette.Accent,
    onPrimary = AmoledPalette.PureBlack,
    primaryContainer = AmoledPalette.AccentSubtle,
    onPrimaryContainer = AmoledPalette.TextPrimary,
    secondary = AmoledPalette.TextLight,
    onSecondary = AmoledPalette.PureBlack,
    secondaryContainer = AmoledPalette.SecondarySurface,
    onSecondaryContainer = AmoledPalette.TextPrimary,
    tertiary = AmoledPalette.TextSecondary,
    onTertiary = AmoledPalette.PureBlack,
    tertiaryContainer = AmoledPalette.SecondarySurface,
    onTertiaryContainer = AmoledPalette.TextPrimary,
    background = AmoledPalette.PureBlack,
    onBackground = AmoledPalette.TextPrimary,
    surface = AmoledPalette.CardBlack,
    onSurface = AmoledPalette.TextPrimary,
    surfaceVariant = AmoledPalette.SecondarySurface,
    onSurfaceVariant = AmoledPalette.TextLight,
    surfaceContainerLowest = AmoledPalette.PureBlack,
    surfaceContainerLow = AmoledPalette.SecondaryBlack,
    surfaceContainer = AmoledPalette.CardBlack,
    surfaceContainerHigh = AmoledPalette.SecondarySurface,
    surfaceContainerHighest = AmoledPalette.ElevatedSurface,
    outline = AmoledPalette.SubtleBorder,
    outlineVariant = AmoledPalette.SecondarySurface,
    error = Color(0xFFF87171),
    onError = AmoledPalette.PureBlack,
    errorContainer = Color(0xFF3B1B22),
    onErrorContainer = Color(0xFFFECACA),
)

@OptIn(ExperimentalTextApi::class)
private val GoogleCleanFontFamily = FontFamily(
    Font(
        resId = R.font.google_sans_like,
        weight = FontWeight.Light,
        variationSettings = FontVariation.Settings(FontVariation.weight(300)),
    ),
    Font(
        resId = R.font.google_sans_like,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(400)),
    ),
    Font(
        resId = R.font.google_sans_like,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500)),
    ),
    Font(
        resId = R.font.google_sans_like,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600)),
    ),
    Font(
        resId = R.font.google_sans_like,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700)),
    ),
)

private val DialMeshAmoledTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.Light,
        fontSize = 40.sp,
        lineHeight = 46.sp,
        letterSpacing = (-1.0).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.9).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.4).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.25).sp,
    ),
    titleSmall = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.1).sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.05).sp,
    ),
    bodySmall = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
    ),
    labelMedium = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = GoogleCleanFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
)

@Composable
fun DialMeshTheme(
    @Suppress("UNUSED_PARAMETER") themeMode: ThemeMode = ThemeMode.DARK,
    hapticsEnabled: Boolean = true,
    reduceAnimationsOverride: Boolean = false,
    animationIntensity: AnimationIntensity = AnimationIntensity.NORMAL,
    reduceMotionOverride: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val systemReduceMotion = remember(context) {
        runCatching {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f,
            )
            scale == 0f
        }.getOrDefault(false)
    }
    val effectiveReduce = reduceMotionOverride
        ?: (systemReduceMotion || reduceAnimationsOverride || animationIntensity == AnimationIntensity.OFF)

    CompositionLocalProvider(
        LocalHapticsEnabled provides hapticsEnabled,
        LocalReduceMotion provides effectiveReduce,
        LocalAnimationIntensity provides if (effectiveReduce) AnimationIntensity.OFF else animationIntensity,
    ) {
        MaterialTheme(
            colorScheme = DialMeshAmoledColorScheme,
            typography = DialMeshAmoledTypography,
            content = content,
        )
    }
}
