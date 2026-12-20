/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import com.metrolist.shared.settings.Settings

/**
 * Fork liquid glass overlay: a single soft vertical gradient on the shape edge,
 * brightest at the top where light would catch. No-op unless the appearance
 * toggle is on.
 *
 * Deliberately draw-based (alpha, gradients only): it works on every supported
 * API level, including Android 12 (API 31-32), where refraction needs API 33+
 * and backdrop blur is unavailable to Compose. Text and icon colors are
 * untouched, so contrast stays as upstream.
 */
@Composable
fun Modifier.liquidGlassOverlay(shape: Shape): Modifier {
    if (!Settings.shared.liquidGlassEnabled) {
        return this
    }
    val scheme = MaterialTheme.colorScheme
    val darkSurface = scheme.surface.luminance() < 0.5f
    val rimTop = if (darkSurface) Color.White.copy(alpha = 0.3f) else Color.Black.copy(alpha = 0.12f)
    val rimMid = if (darkSurface) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.06f)
    val rimBottom = if (darkSurface) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.03f)

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    return drawWithContent {
        val outline = shape.createOutline(Size(size.width, size.height), layoutDirection, density)
        val path =
            Path().apply {
                when (outline) {
                    is Outline.Rectangle -> addRect(outline.rect)
                    is Outline.Rounded -> addRoundRect(outline.roundRect)
                    is Outline.Generic -> addPath(outline.path)
                }
            }

        val gradient =
            Brush.verticalGradient(
                colors = listOf(rimTop, rimMid, rimBottom),
                startY = 0f,
                endY = size.height,
            )

        drawPath(path, gradient)
        drawContent()
    }
}
