/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.metrolist.shared.settings.Settings

/**
 * Fork liquid glass overlay: a soft top sheen behind the content and a
 * gradient rim stroke along the shape edge, strongest at the top where
 * light would catch. No-op unless the appearance toggle is on.
 *
 * Deliberately draw-based (alpha, gradients, strokes only): it works on
 * every supported API level, including Android 12 (API 31-32), where
 * refraction needs API 33+ and backdrop blur is unavailable to Compose.
 * Text and icon colors are untouched, so contrast stays as upstream.
 */
@Composable
fun Modifier.liquidGlassOverlay(shape: Shape): Modifier {
    if (!Settings.shared.liquidGlassEnabled) {
        return this
    }
    val scheme = MaterialTheme.colorScheme
    val darkSurface = scheme.surface.luminance() < 0.5f
    val rimTop = if (darkSurface) Color.White.copy(alpha = 0.5f) else Color.Black.copy(alpha = 0.16f)
    val rimMid = if (darkSurface) Color.White.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.08f)
    val rimBottom = if (darkSurface) Color.White.copy(alpha = 0.1f) else Color.Black.copy(alpha = 0.04f)
    val sheenTop = if (darkSurface) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.25f)

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    return drawWithCache(shape, rimTop, rimMid, rimBottom, sheenTop) {
        val strokePx = with(density) { 1.dp.toPx() }
        val insetSize = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f))
        val outline = shape.createOutline(insetSize, layoutDirection, density)
        val path =
            Path().apply {
                when (outline) {
                    is Outline.Rectangle -> addRect(outline.rect)
                    is Outline.Rounded -> addRoundRect(outline.roundRect)
                    is Outline.Generic -> addPath(outline.path)
                }
                translate(Offset(strokePx / 2f, strokePx / 2f))
            }
        val sheenBrush =
            Brush.verticalGradient(
                colors = listOf(sheenTop, Color.Transparent),
                startY = 0f,
                endY = size.height * 0.55f,
            )
        val rimBrush =
            Brush.verticalGradient(
                colors = listOf(rimTop, rimMid, rimBottom),
                startY = 0f,
                endY = size.height,
            )

        onDrawWithContent {
            drawPath(path, sheenBrush)
            drawContent()
            drawPath(path, rimBrush, style = Stroke(width = strokePx))
        }
    }
}
