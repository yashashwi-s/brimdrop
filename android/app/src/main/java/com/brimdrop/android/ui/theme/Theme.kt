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

@Immutable
data class BrimdropSemanticColors(
    val accentDisplay: Color,
    val accentSoft: Color,
    val success: Color,
    val successSoft: Color,
    val warning: Color,
    val warningSoft: Color,
    val surfaceCard: Color,
    val surfaceCardElevated: Color,
    val iconWell: Color,
    val cardBorder: Color,
    val hairline: Color,
    val danger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color,
)

private val DarkSemantics = BrimdropSemanticColors(
    accentDisplay = Color(0xFFFF4D1A),
    accentSoft = Color(0x24FF4D1A),
    success = Color(0xFF10B981),
    successSoft = Color(0x2210B981),
    warning = Color(0xFFF59E0B),
    warningSoft = Color(0x24F59E0B),
    surfaceCard = Color(0xFF161920),
    surfaceCardElevated = Color(0xFF1D212B),
    iconWell = Color(0xFF232834),
    cardBorder = Color(0x18FFFFFF),
    hairline = Color(0x14ECEDEF),
    danger = Color(0xFFF25555),
    dangerContainer = Color(0xFF3A1414),
    onDangerContainer = Color(0xFFFFDAD6),
)

private val LightSemantics = BrimdropSemanticColors(
    accentDisplay = Color(0xFFFF4D1A),
    accentSoft = Color(0x16D63A0A),
    success = Color(0xFF059669),
    successSoft = Color(0x16059669),
    warning = Color(0xFFD97706),
    warningSoft = Color(0x18D97706),
    surfaceCard = Color(0xFFFFFFFF),
    surfaceCardElevated = Color(0xFFFFFFFF),
    iconWell = Color(0xFFF1F2F4),
    cardBorder = Color(0x120F172A),
    hairline = Color(0x1016181C),
    danger = Color(0xFFDC2626),
    dangerContainer = Color(0xFFFFEBEE),
    onDangerContainer = Color(0xFF7F1D1D),
)

val LocalBrimdropColors = staticCompositionLocalOf { LightSemantics }

private val BrimdropLightScheme = lightColorScheme(
    primary = Color(0xFFD63A0A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFEAE3),
    onPrimaryContainer = Color(0xFF4A1000),
    secondary = Color(0xFF3A3F47),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEAEAE7),
    onSecondaryContainer = Color(0xFF16181C),
    tertiary = Color(0xFF5E636B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF2F2F0),
    onTertiaryContainer = Color(0xFF16181C),
    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF11141A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF11141A),
    surfaceVariant = Color(0xFFF1F2F5),
    onSurfaceVariant = Color(0xFF5B6270),
    outline = Color(0x2E16181C),
    outlineVariant = Color(0x1416181C),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFEBEE),
    onErrorContainer = Color(0xFF7F1D1D),
)

private val BrimdropDarkScheme = darkColorScheme(
    primary = Color(0xFFFF6A3D),
    onPrimary = Color(0xFF1A0A04),
    primaryContainer = Color(0xFF3A1A0E),
    onPrimaryContainer = Color(0xFFFFD7C9),
    secondary = Color(0xFFB8BEC7),
    onSecondary = Color(0xFF16181C),
    secondaryContainer = Color(0xFF242830),
    onSecondaryContainer = Color(0xFFECEDEF),
    tertiary = Color(0xFF9AA0A8),
    onTertiary = Color(0xFF16181C),
    tertiaryContainer = Color(0xFF1D2026),
    onTertiaryContainer = Color(0xFFECEDEF),
    background = Color(0xFF0E1015),
    onBackground = Color(0xFFF1F3F6),
    surface = Color(0xFF161920),
    onSurface = Color(0xFFF1F3F6),
    surfaceVariant = Color(0xFF1D212B),
    onSurfaceVariant = Color(0xFF959CA8),
    outline = Color(0x33ECEDEF),
    outlineVariant = Color(0x1AECEDEF),
    error = Color(0xFFF25555),
    onError = Color(0xFF240606),
    errorContainer = Color(0xFF3A1414),
    onErrorContainer = Color(0xFFFFDAD6),
)

/**
 * Precision Industrial / Material 3 Expressive typography scale with tight optical tracking on
 * display & section titles and tracked micro-caps for section headers.
 */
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
        letterSpacing = 0.3.sp,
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
