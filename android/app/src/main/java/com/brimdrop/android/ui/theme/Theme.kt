package com.brimdrop.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Restrained editorial monochrome obsidian / alabaster palette (Linear / Nothing / Apple aesthetic).
 * Functional indicators (`statusOnline`, `statusWaiting`, `danger`) are strictly muted and used
 * only for tiny dots or destructive text — never glowing pills, neon fills, or tinted icon wells.
 */
@Immutable
data class BrimdropSemanticColors(
    val surfaceCard: Color,
    val surfaceCardElevated: Color,
    val iconWell: Color,
    val cardBorder: Color,
    val cardBorderStrong: Color,
    val hairline: Color,
    val statusOnline: Color,
    val statusWaiting: Color,
    val danger: Color,
)

private val DarkSemantics = BrimdropSemanticColors(
    surfaceCard = Color(0xFF131316),
    surfaceCardElevated = Color(0xFF1C1C20),
    iconWell = Color(0xFF1C1C20),
    cardBorder = Color(0x14FFFFFF),
    cardBorderStrong = Color(0x38F5F5F7),
    hairline = Color(0x12FFFFFF),
    statusOnline = Color(0xFF30D158),
    statusWaiting = Color(0xFFD49B38),
    danger = Color(0xFFE05252),
)

private val LightSemantics = BrimdropSemanticColors(
    surfaceCard = Color(0xFFFFFFFF),
    surfaceCardElevated = Color(0xFFEFEFF2),
    iconWell = Color(0xFFEFEFF2),
    cardBorder = Color(0x12000000),
    cardBorderStrong = Color(0x38111113),
    hairline = Color(0x0F000000),
    statusOnline = Color(0xFF248A3D),
    statusWaiting = Color(0xFFA8741E),
    danger = Color(0xFFC93636),
)

val LocalBrimdropColors = staticCompositionLocalOf { LightSemantics }

private val BrimdropLightScheme = lightColorScheme(
    primary = Color(0xFF111113),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE7E7EC),
    onPrimaryContainer = Color(0xFF111113),
    secondary = Color(0xFF52525B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEFEFF2),
    onSecondaryContainer = Color(0xFF111113),
    tertiary = Color(0xFF6E6E73),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFEFEFF2),
    onTertiaryContainer = Color(0xFF111113),
    background = Color(0xFFF7F7F8),
    onBackground = Color(0xFF111113),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111113),
    surfaceVariant = Color(0xFFEFEFF2),
    onSurfaceVariant = Color(0xFF6E6E73),
    outline = Color(0x24000000),
    outlineVariant = Color(0x12000000),
    error = Color(0xFFC93636),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF7EAEA),
    onErrorContainer = Color(0xFF7A1D1D),
)

private val BrimdropDarkScheme = darkColorScheme(
    primary = Color(0xFFF5F5F7),
    onPrimary = Color(0xFF0A0A0B),
    primaryContainer = Color(0xFF242429),
    onPrimaryContainer = Color(0xFFF5F5F7),
    secondary = Color(0xFFA1A1AA),
    onSecondary = Color(0xFF0A0A0B),
    secondaryContainer = Color(0xFF1C1C20),
    onSecondaryContainer = Color(0xFFF5F5F7),
    tertiary = Color(0xFF8E8E93),
    onTertiary = Color(0xFF0A0A0B),
    tertiaryContainer = Color(0xFF1C1C20),
    onTertiaryContainer = Color(0xFFF5F5F7),
    background = Color(0xFF0A0A0B),
    onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF131316),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF1C1C20),
    onSurfaceVariant = Color(0xFF8E8E93),
    outline = Color(0x28FFFFFF),
    outlineVariant = Color(0x14FFFFFF),
    error = Color(0xFFE05252),
    onError = Color(0xFF1A0707),
    errorContainer = Color(0xFF241717),
    onErrorContainer = Color(0xFFF0C4C4),
)

private val BrimdropTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
        lineHeight = 32.sp,
    ),
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.35).sp,
        lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.15).sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.25.sp,
        lineHeight = 14.sp,
    ),
)

fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

@Composable
fun BrimdropTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val semantics = if (darkTheme) DarkSemantics else LightSemantics
    CompositionLocalProvider(LocalBrimdropColors provides semantics) {
        MaterialTheme(
            colorScheme = if (darkTheme) BrimdropDarkScheme else BrimdropLightScheme,
            typography = BrimdropTypography,
            content = content,
        )
    }
}
