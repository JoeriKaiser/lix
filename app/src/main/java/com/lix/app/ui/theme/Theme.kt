package com.lix.app.ui.theme

import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

val LocalReducedMotion = compositionLocalOf { false }

object LixColors {
    val Background = Color(0xFF0E1116)
    val Surface = Color(0xFF161B22)
    val SurfaceElevated = Color(0xFF1F2631)
    val Border = Color(0xFF2B3442)
    val TextPrimary = Color(0xFFF3F6FA)
    val TextSecondary = Color(0xFF9AA5B4)
    val Jade = Color(0xFF34D399)
    val JadeContainer = Color(0xFF12382B)
    val Amber = Color(0xFFF59E0B)
    val AmberContainer = Color(0xFF3B2809)
    val Vermilion = Color(0xFFEF4444)
    val VermilionContainer = Color(0xFF3F1518)
    val UserBubble = Color(0xFF1B3A32)
    val TutorBubble = Color(0xFF1C232E)
}

private val LixColorScheme = darkColorScheme(
    primary = LixColors.Jade,
    onPrimary = Color(0xFF062118),
    primaryContainer = LixColors.JadeContainer,
    onPrimaryContainer = LixColors.Jade,
    secondary = LixColors.Amber,
    onSecondary = Color(0xFF241600),
    secondaryContainer = LixColors.AmberContainer,
    onSecondaryContainer = LixColors.Amber,
    error = LixColors.Vermilion,
    onError = Color.White,
    errorContainer = LixColors.VermilionContainer,
    onErrorContainer = Color(0xFFFECACA),
    background = LixColors.Background,
    onBackground = LixColors.TextPrimary,
    surface = LixColors.Surface,
    onSurface = LixColors.TextPrimary,
    surfaceVariant = LixColors.SurfaceElevated,
    onSurfaceVariant = LixColors.TextSecondary,
    surfaceContainerLowest = LixColors.Background,
    surfaceContainerLow = LixColors.Surface,
    surfaceContainer = LixColors.Surface,
    surfaceContainerHigh = LixColors.SurfaceElevated,
    surfaceContainerHighest = LixColors.SurfaceElevated,
    outline = LixColors.Border,
    outlineVariant = LixColors.Border,
)

private val LixTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.02).em,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.015).em,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.01).em,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 21.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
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
        lineHeight = 15.sp,
        letterSpacing = 0.04.em,
    ),
)

@Composable
fun LixTheme(
    reducedMotionOverride: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val isReducedMotion = reducedMotionOverride ?: remember(context) {
        try {
            val animatorScale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f,
            )
            val transitionScale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.TRANSITION_ANIMATION_SCALE,
                1.0f,
            )
            animatorScale == 0f || transitionScale == 0f
        } catch (_: Exception) {
            false
        }
    }

    CompositionLocalProvider(LocalReducedMotion provides isReducedMotion) {
        MaterialTheme(
            colorScheme = LixColorScheme,
            typography = LixTypography,
            content = content,
        )
    }
}
