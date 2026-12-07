package com.stree.nexo.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.stree.nexo.data.PanelStyle
import com.stree.nexo.data.Prefs
import com.stree.nexo.ui.theme.visualSpec

internal data class PanelSize(val width: Dp, val height: Dp)

/**
 * Calcula las dimensiones unificadas de todos los paneles a partir del tamaño
 * configurado para el panel principal en Ajustes.
 */
internal fun computePanelSize(
    context: Context,
    maxWidth: Dp,
    maxHeight: Dp,
    maxAllowedHeight: Dp = (maxHeight - 48.dp).coerceAtLeast(180.dp)
): PanelSize {
    val widthFraction = Prefs.panelWidth(context)
    val heightFraction = Prefs.panelHeight(context)
    val maxAllowedWidth = minOf(maxWidth - 8.dp, 520.dp).coerceAtLeast(196.dp)
    val width = (maxWidth * widthFraction).coerceIn(196.dp, maxAllowedWidth)
    val safeMaxHeight = maxAllowedHeight.coerceAtLeast(180.dp)
    val height = (maxHeight * heightFraction).coerceIn(180.dp, safeMaxHeight)
    return PanelSize(width = width, height = height)
}

/**
 * Marco del panel lateral: cada tema aplica su propio acabado multicapa (base
 * translúcida, velo de luz direccional y borde biselado o luminoso).
 */
@Composable
internal fun PanelSurface(
    modifier: Modifier = Modifier,
    styleOverride: PanelStyle? = null,
    lightOverride: Boolean? = null,
    wrapHeight: Boolean = false,
    minAlpha: Float = 0f,
    content: @Composable ColumnScope.() -> Unit
) {
    val context = LocalContext.current
    val revision = Prefs.themeRevision
    val style = remember(revision, styleOverride) { styleOverride ?: Prefs.panelStyle(context) }
    val light = remember(revision, lightOverride) { lightOverride ?: Prefs.panelLightBackground(context) }
    val spec = remember(revision, style, light) { style.visualSpec(context, light = light) }
    val userOpacity = remember(revision) { Prefs.panelOpacity(context) }
    val baseAlpha = if (style == PanelStyle.LIQUID_GLASS) {
        (spec.panelAlpha * (userOpacity / 0.88f)).coerceIn(0.08f, 0.92f)
    } else {
        userOpacity.coerceIn(0.15f, 1.0f)
    }
    val effectiveAlpha = baseAlpha.coerceAtLeast(minAlpha.coerceIn(0f, 1f))
    val shape = remember { RoundedCornerShape(28.dp) }
    val isTranslucent = effectiveAlpha < 0.92f || (light && userOpacity < 0.98f)
    val elevation = if (isTranslucent) {
        0.dp
    } else {
        when (style) {
            PanelStyle.LIQUID_GLASS -> 12.dp
            PanelStyle.GLASS, PanelStyle.NEON -> 26.dp
            else -> 22.dp
        }
    }
    val sheenAlpha = (effectiveAlpha * 0.45f).coerceIn(0.05f, 0.45f)
    val specularScale = (effectiveAlpha / 0.88f).coerceIn(0.18f, 1.0f)

    Surface(
        modifier = modifier.border(spec.borderWidthDp.dp, spec.borderBrush, shape),
        shape = shape,
        color = spec.surface.copy(alpha = effectiveAlpha),
        contentColor = spec.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = elevation
    ) {
        val specularModifier = remember(style, specularScale) {
            if (style == PanelStyle.LIQUID_GLASS) {
                Modifier.drawWithCache {
                    val minSide = size.minDimension.coerceAtLeast(1f)
                    val topLeftGlow = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.30f * specularScale),
                            Color(0xFF9BE7FF).copy(alpha = 0.10f * specularScale),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.14f, size.height * 0.06f),
                        radius = minSide * 0.85f
                    )
                    val topSheen = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.28f * specularScale),
                            Color.Transparent
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(0f, (size.height * 0.22f).coerceAtLeast(1f))
                    )
                    val bottomRightGlow = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFD9B8FF).copy(alpha = 0.14f * specularScale),
                            Color.White.copy(alpha = 0.12f * specularScale),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.88f, size.height * 0.94f),
                        radius = minSide * 0.55f
                    )
                    onDrawWithContent {
                        drawContent()
                        // Reflejo especular superior izquierdo + destello sutil inferior derecho
                        drawRect(brush = topLeftGlow)
                        drawRect(brush = topSheen)
                        drawRect(brush = bottomRightGlow)
                    }
                }
            } else {
                Modifier
            }
        }

        Column(
            (if (wrapHeight) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
                .background(brush = spec.sheenBrush, alpha = sheenAlpha)
                .then(specularModifier),
            content = content
        )
    }
}

@Composable
internal fun PanelSection(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier, content = content)
}
