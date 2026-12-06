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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.dialmesh.storage.AnimationIntensity
import com.dialmesh.storage.ThemeMode

/**
 * DialMesh 3.0 Ultimate AMOLED Monochrome palette.
 *
 * Strictly zero chromatic accents and zero colored gradients:
 * - Pure AMOLED Black: #000000
 * - Secondary Black:   #080808
 * - Cards:             #101010
 * - Surfaces:          #171717
 * - Borders:           #252525
 * - White:             #FFFFFF
 * - Light Gray:        #BDBDBD
 * - Secondary Gray:    #858585
 */
object AmoledPalette {
    val PureBlack = Color(0xFF000000)
    val SecondaryBlack = Color(0xFF080808)
    val CardBlack = Color(0xFF101010)
    val SecondarySurface = Color(0xFF171717)
    val ElevatedSurface = Color(0xFF1E1E1E)
    val SubtleBorder = Color(0xFF252525)
    val StrongBorder = Color(0xFF3D3D3D)

    val TextPrimary = Color(0xFFFFFFFF)
    val TextLight = Color(0xFFBDBDBD)
    val TextSecondary = Color(0xFF858585)
    val TextMuted = Color(0xFF666666)

    val DisabledSurface = Color(0xFF141414)
    val DisabledContent = Color(0xFF4D4D4D)

    val IconPrimary = Color(0xFFFFFFFF)
    val IconSecondary = Color(0xFFBDBDBD)
    val HighContrastInverse = Color(0xFF000000)
}

val LocalHapticsEnabled = staticCompositionLocalOf { true }
val LocalReduceMotion = staticCompositionLocalOf { false }
val LocalAnimationIntensity = staticCompositionLocalOf { AnimationIntensity.NORMAL }

private val DialMeshAmoledColorScheme = darkColorScheme(
    primary = AmoledPalette.TextPrimary,
    onPrimary = AmoledPalette.PureBlack,
    primaryContainer = AmoledPalette.ElevatedSurface,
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
    error = AmoledPalette.TextPrimary,
    onError = AmoledPalette.PureBlack,
    errorContainer = AmoledPalette.ElevatedSurface,
    onErrorContainer = AmoledPalette.TextPrimary,
)

private val DialMeshAmoledTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Light,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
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
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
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
        letterSpacing = 0.3.sp,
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
