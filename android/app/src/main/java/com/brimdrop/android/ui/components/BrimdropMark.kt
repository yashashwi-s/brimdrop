package com.brimdrop.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Brimdrop Option B Device Bridge studio mark matching `assets/brimdrop-mark.svg`:
 * matte graphite tile, crisp white phone pill + Mac display frame, and International Orange span bar.
 */
@Composable
fun BrimdropMark(
    size: Dp = 32.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sx = w / 64f
        val sy = h / 64f
        fun x(v: Float) = v * sx
        fun y(v: Float) = v * sy

        // Matte graphite tile + subtle hairline rim
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF22252B), Color(0xFF15171C), Color(0xFF0F1115)),
            ),
            size = Size(w, h),
            cornerRadius = CornerRadius(x(14.5f), y(14.5f)),
        )
        drawRoundRect(
            color = Color(0x1EFFFFFF),
            topLeft = Offset(x(0.75f), y(0.75f)),
            size = Size(x(62.5f), y(62.5f)),
            cornerRadius = CornerRadius(x(13.75f), y(13.75f)),
            style = Stroke(width = x(1.5f)),
        )

        val deviceBrush = Brush.verticalGradient(
            colors = listOf(Color(0xFFFAFBFC), Color(0xFFE6E9EE)),
            startY = y(17f),
            endY = y(47f),
        )

        // Left Android phone pill
        drawRoundRect(
            brush = deviceBrush,
            topLeft = Offset(x(12.5f), y(17f)),
            size = Size(x(10.5f), y(30f)),
            cornerRadius = CornerRadius(x(3.4f), y(3.4f)),
        )

        // Right Mac display frame
        drawRoundRect(
            color = Color(0x21F4F5F7),
            topLeft = Offset(x(31.5f), y(17f)),
            size = Size(x(20f), y(30f)),
            cornerRadius = CornerRadius(x(4.5f), y(4.5f)),
        )
        drawRoundRect(
            brush = deviceBrush,
            topLeft = Offset(x(31.5f), y(17f)),
            size = Size(x(20f), y(30f)),
            cornerRadius = CornerRadius(x(4.5f), y(4.5f)),
            style = Stroke(width = x(2.4f)),
        )

        // Center International Orange span bar
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFFFF5D2B), Color(0xFFFF4D1A), Color(0xFFE53E0E)),
                startY = y(28f),
                endY = y(36f),
            ),
            topLeft = Offset(x(18f), y(28f)),
            size = Size(x(26f), y(8f)),
            cornerRadius = CornerRadius(x(4f), y(4f)),
        )
    }
}
