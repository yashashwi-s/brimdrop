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

@Immutable
data class BrimdropSemanticColors(
    val accentDisplay: Color,
    val hairline: Color,
    val danger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color,
)

private val DarkSemantics = BrimdropSemanticColors(
    accentDisplay = Color(0xFFFF4D1A),
    hairline = Color(0x1AECEDEF),
    danger = Color(0xFFF25555),
    dangerContainer = Color(0xFF3A1414),
    onDangerContainer = Color(0xFFFFDAD6),
)

private val LightSemantics = BrimdropSemanticColors(
    accentDisplay = Color(0xFFFF4D1A),
    hairline = Color(0x1416181C),
    danger = Color(0xFFC62828),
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
    background = Color(0xFFFAFAF9),
    onBackground = Color(0xFF16181C),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF16181C),
    surfaceVariant = Color(0xFFF2F2F0),
    onSurfaceVariant = Color(0xFF5E636B),
    outline = Color(0x2E16181C),
    outlineVariant = Color(0x1416181C),
    error = Color(0xFFC62828),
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
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFECEDEF),
    surface = Color(0xFF16181C),
    onSurface = Color(0xFFECEDEF),
    surfaceVariant = Color(0xFF1D2026),
    onSurfaceVariant = Color(0xFF9AA0A8),
    outline = Color(0x33ECEDEF),
    outlineVariant = Color(0x1AECEDEF),
    error = Color(0xFFF25555),
    onError = Color(0xFF240606),
    errorContainer = Color(0xFF3A1414),
    onErrorContainer = Color(0xFFFFDAD6),
)

/** Default Material 3 Roboto typography scale with zero custom negative tracking. */
private val BrimdropTypography = Typography()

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
