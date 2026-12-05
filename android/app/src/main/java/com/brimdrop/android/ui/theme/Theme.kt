package com.brimdrop.android.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class BrimdropSemanticColors(
    val emerald: Color,
    val emeraldContainer: Color,
    val onEmeraldContainer: Color,
    val amber: Color,
    val amberContainer: Color,
    val onAmberContainer: Color,
    val cyan: Color,
    val cobalt: Color,
    val crimson: Color,
    val crimsonContainer: Color,
    val onCrimsonContainer: Color,
    val hairline: Color,
)

private val DarkSemantics = BrimdropSemanticColors(
    emerald = Color(0xFF10B981),
    emeraldContainer = Color(0xFF064E3B),
    onEmeraldContainer = Color(0xFFD1FAE5),
    amber = Color(0xFFF59E0B),
    amberContainer = Color(0xFF451A03),
    onAmberContainer = Color(0xFFFEF3C7),
    cyan = Color(0xFF06B6D4),
    cobalt = Color(0xFF3B82F6),
    crimson = Color(0xFFEF4444),
    crimsonContainer = Color(0xFF450A0A),
    onCrimsonContainer = Color(0xFFFEE2E2),
    hairline = Color(0x17F8FAFC),
)

private val LightSemantics = BrimdropSemanticColors(
    emerald = Color(0xFF059669),
    emeraldContainer = Color(0xFFD1FAE5),
    onEmeraldContainer = Color(0xFF064E3B),
    amber = Color(0xFFD97706),
    amberContainer = Color(0xFFFEF3C7),
    onAmberContainer = Color(0xFF78350F),
    cyan = Color(0xFF0891B2),
    cobalt = Color(0xFF2563EB),
    crimson = Color(0xFFDC2626),
    crimsonContainer = Color(0xFFFEE2E2),
    onCrimsonContainer = Color(0xFF7F1D1D),
    hairline = Color(0x170F172A),
)

val LocalBrimdropColors = staticCompositionLocalOf { DarkSemantics }

object BrimdropMotion {
    fun <T> spatialSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioLowBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    val sizeSpring = spring<IntSize>(
        dampingRatio = Spring.DampingRatioLowBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )
}

private val BrimdropDarkScheme = darkColorScheme(
    primary = Color(0xFF3B82F6),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF172554),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF06B6D4),
    onSecondary = Color(0xFF083344),
    secondaryContainer = Color(0xFF0E3A4A),
    onSecondaryContainer = Color(0xFFCFFAFE),
    tertiary = Color(0xFFF59E0B),
    onTertiary = Color(0xFF451A03),
    tertiaryContainer = Color(0xFF451A03),
    onTertiaryContainer = Color(0xFFFEF3C7),
    background = Color(0xFF0B0F17),
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF121926),
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFF182235),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0x28F8FAFC),
    outlineVariant = Color(0x17F8FAFC),
    error = Color(0xFFEF4444),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF450A0A),
    onErrorContainer = Color(0xFFFEE2E2),
)

private val BrimdropLightScheme = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF0891B2),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCFFAFE),
    onSecondaryContainer = Color(0xFF164E63),
    tertiary = Color(0xFFD97706),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF78350F),
    background = Color(0xFFF7F9FC),
    onBackground = Color(0xFF0B1220),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0B1220),
    surfaceVariant = Color(0xFFEDF2F7),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0x260F172A),
    outlineVariant = Color(0x170F172A),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

private val BrimdropTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.4).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.3.sp,
    ),
)

fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

@Composable
fun brimdropCardBorder(): BorderStroke = BorderStroke(1.dp, LocalBrimdropColors.current.hairline)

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
