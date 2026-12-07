package com.stree.nexo.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import com.stree.nexo.data.PanelStyle
import com.stree.nexo.data.Prefs

/**
 * Especificación visual multicapa de cada tema (paleta, brillos de superficie y
 * bisel especular/degradado) compartida entre la app principal, la vista previa
 * y el panel lateral.
 */
data class ThemeVisualSpec(
    val style: PanelStyle,
    val primary: Color,
    val onPrimary: Color,
    val secondary: Color,
    val tertiary: Color,
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val outlineVariant: Color,
    val panelAlpha: Float,
    val borderWidthDp: Float,
    val borderColors: List<Color>,
    val sheenColors: List<Color>,
    val swatchColors: List<Color>,
    val actionIconColors: List<Color> = listOf(primary, secondary, tertiary)
) {
    val borderBrush: Brush by lazy(LazyThreadSafetyMode.NONE) {
        Brush.linearGradient(borderColors)
    }

    val sheenBrush: Brush by lazy(LazyThreadSafetyMode.NONE) {
        Brush.linearGradient(sheenColors)
    }

    val actionIconBrush: Brush by lazy(LazyThreadSafetyMode.NONE) {
        Brush.linearGradient(actionIconColors)
    }
}

fun PanelStyle.visualSpec(context: Context, light: Boolean = false): ThemeVisualSpec {
    if (this == PanelStyle.CUSTOM) {
        return buildCustomVisualSpec(
            bgColorInt = Prefs.customThemeBgColor(context),
            accentColorInt = Prefs.customThemeAccentColor(context),
            isLight = Prefs.customThemeLight(context)
        )
    }
    return visualSpec(light = light)
}

private fun buildCustomVisualSpec(
    bgColorInt: Int,
    accentColorInt: Int,
    isLight: Boolean
): ThemeVisualSpec {
    val surface = Color(bgColorInt)
    val primary = Color(accentColorInt)
    val background = if (isLight) lerp(surface, Color.Black, 0.04f) else lerp(surface, Color.Black, 0.30f)
    val surfaceVariant = if (isLight) lerp(surface, Color.Black, 0.09f) else lerp(surface, Color.White, 0.11f)
    val onSurface = if (isLight) Color(0xFF141720) else Color(0xFFF4F7FC)
    val onSurfaceVariant = if (isLight) Color(0xFF4B5263) else Color(0xFFBCC7D8)
    val onPrimary = if (primary.luminance() > 0.45f) Color(0xFF0E131A) else Color.White
    val secondary = if (isLight) lerp(primary, Color(0xFF0F172A), 0.18f) else lerp(primary, Color.White, 0.22f)
    val tertiary = if (isLight) lerp(primary, Color.White, 0.24f) else lerp(primary, Color(0xFF94A3B8), 0.35f)
    val outlineVariant = if (isLight) primary.copy(alpha = 0.32f) else lerp(surfaceVariant, primary, 0.35f)
    return ThemeVisualSpec(
        style = PanelStyle.CUSTOM,
        primary = primary,
        onPrimary = onPrimary,
        secondary = secondary,
        tertiary = tertiary,
        background = background,
        surface = surface,
        surfaceVariant = surfaceVariant,
        onSurface = onSurface,
        onSurfaceVariant = onSurfaceVariant,
        outlineVariant = outlineVariant,
        panelAlpha = if (isLight) 0.94f else 0.90f,
        borderWidthDp = 1.2f,
        borderColors = if (isLight) {
            listOf(Color.White.copy(alpha = 0.85f), primary.copy(alpha = 0.42f), secondary.copy(alpha = 0.26f))
        } else {
            listOf(primary.copy(alpha = 0.52f), Color.White.copy(alpha = 0.10f), secondary.copy(alpha = 0.30f))
        },
        sheenColors = if (isLight) {
            listOf(Color.White.copy(alpha = 0.55f), primary.copy(alpha = 0.06f), secondary.copy(alpha = 0.06f))
        } else {
            listOf(primary.copy(alpha = 0.14f), Color.Transparent, secondary.copy(alpha = 0.07f))
        },
        swatchColors = listOf(surface, primary, secondary),
        actionIconColors = listOf(primary, secondary, tertiary)
    )
}

fun PanelStyle.visualSpec(light: Boolean = false): ThemeVisualSpec {
    if (this == PanelStyle.CUSTOM) {
        return buildCustomVisualSpec(
            bgColorInt = Prefs.cachedCustomBgColor,
            accentColorInt = Prefs.cachedCustomAccentColor,
            isLight = Prefs.cachedCustomLight
        )
    }

    // Cristal es siempre vidrio oscuro esmerilado con texto blanco nítido,
    // incluso con Modo claro activo, para que las etiquetas nunca pierdan contraste.
    if (this == PanelStyle.GLASS) {
        val baseSurface = if (light) Color(0xFF141E28) else Color(0xFF0A1118)
        val baseBg = if (light) Color(0xFF0D151D) else Color(0xFF060C12)
        return ThemeVisualSpec(
            style = this,
            primary = Color(0xFFB5E5FF),
            onPrimary = Color(0xFF0D2533),
            secondary = Color(0xFF93C5FD),
            tertiary = Color(0xFFE0F2FE),
            background = baseBg,
            surface = baseSurface,
            surfaceVariant = Color(0xFF20303F),
            onSurface = Color.White,
            onSurfaceVariant = Color(0xFFE2EEF8),
            outlineVariant = Color(0xFF8AA3B8),
            panelAlpha = 0.88f,
            borderWidthDp = 1.15f,
            borderColors = listOf(
                Color.White.copy(alpha = 0.44f),
                Color.White.copy(alpha = 0.12f),
                Color.White.copy(alpha = 0.04f),
                Color(0xFFB5E5FF).copy(alpha = 0.28f)
            ),
            sheenColors = listOf(
                Color.White.copy(alpha = 0.11f),
                Color.White.copy(alpha = 0.02f),
                Color.Black.copy(alpha = 0.24f)
            ),
            swatchColors = listOf(baseSurface, Color(0xFFB5E5FF), Color(0xFF64748B)),
            actionIconColors = listOf(Color.White, Color(0xFFB5E5FF), Color(0xFF93C5FD))
        )
    }

    if (light) {
        when (this) {
            PanelStyle.PAPER -> return ThemeVisualSpec(
                style = this,
                primary = Color(0xFF9A3412),
                onPrimary = Color(0xFFFFFBF2),
                secondary = Color(0xFF1E3A5F),
                tertiary = Color(0xFFB45309),
                background = Color(0xFFF6F1E7),
                surface = Color(0xFFFFFBF2),
                surfaceVariant = Color(0xFFECE3D2),
                onSurface = Color(0xFF1F1A14),
                onSurfaceVariant = Color(0xFF5A5144),
                outlineVariant = Color(0xFFC9B99F),
                panelAlpha = 0.96f,
                borderWidthDp = 1.15f,
                borderColors = listOf(Color(0xFFFFFDF8), Color(0xFFC9B99F), Color(0xFF9A3412).copy(alpha = 0.30f)),
                sheenColors = listOf(Color(0xFFFFFDF8).copy(alpha = 0.70f), Color(0xFFECE3D2).copy(alpha = 0.22f)),
                swatchColors = listOf(Color(0xFFFFFBF2), Color(0xFF9A3412), Color(0xFF1E3A5F)),
                actionIconColors = listOf(Color(0xFF9A3412), Color(0xFF1E3A5F))
            )
            PanelStyle.FOREST -> return ThemeVisualSpec(
                style = this,
                primary = Color(0xFF1E6B45),
                onPrimary = Color.White,
                secondary = Color(0xFF4D7C5D),
                tertiary = Color(0xFF84A98C),
                background = Color(0xFFEDF3EC),
                surface = Color(0xFFF6FAF5),
                surfaceVariant = Color(0xFFDCE8DB),
                onSurface = Color(0xFF132218),
                onSurfaceVariant = Color(0xFF3D5645),
                outlineVariant = Color(0xFF9BB8A3),
                panelAlpha = 0.95f,
                borderWidthDp = 1.15f,
                borderColors = listOf(Color.White.copy(alpha = 0.85f), Color(0xFF1E6B45).copy(alpha = 0.34f), Color(0xFF84A98C).copy(alpha = 0.30f)),
                sheenColors = listOf(Color.White.copy(alpha = 0.60f), Color(0xFF1E6B45).copy(alpha = 0.06f)),
                swatchColors = listOf(Color(0xFFF6FAF5), Color(0xFF1E6B45), Color(0xFF84A98C)),
                actionIconColors = listOf(Color(0xFF1E6B45), Color(0xFF4D7C5D))
            )
            PanelStyle.CYBER -> return ThemeVisualSpec(
                style = this,
                primary = Color(0xFF4D7C0F),
                onPrimary = Color.White,
                secondary = Color(0xFF0284C7),
                tertiary = Color(0xFF65A30D),
                background = Color(0xFFEAEEF2),
                surface = Color(0xFFF5F8FA),
                surfaceVariant = Color(0xFFDCE3EA),
                onSurface = Color(0xFF0F172A),
                onSurfaceVariant = Color(0xFF475569),
                outlineVariant = Color(0xFF94A3B8),
                panelAlpha = 0.95f,
                borderWidthDp = 1.25f,
                borderColors = listOf(Color(0xFF4D7C0F).copy(alpha = 0.55f), Color(0xFF0284C7).copy(alpha = 0.35f), Color.White.copy(alpha = 0.80f)),
                sheenColors = listOf(Color(0xFF65A30D).copy(alpha = 0.08f), Color.Transparent, Color(0xFF0284C7).copy(alpha = 0.06f)),
                swatchColors = listOf(Color(0xFFF5F8FA), Color(0xFF4D7C0F), Color(0xFF0284C7)),
                actionIconColors = listOf(Color(0xFF4D7C0F), Color(0xFF0284C7))
            )
            PanelStyle.TERRACOTTA -> return ThemeVisualSpec(
                style = this,
                primary = Color(0xFFC2410C),
                onPrimary = Color.White,
                secondary = Color(0xFF9A3412),
                tertiary = Color(0xFFD97706),
                background = Color(0xFFF7EEE8),
                surface = Color(0xFFFFF7F2),
                surfaceVariant = Color(0xFFEDDCD1),
                onSurface = Color(0xFF261611),
                onSurfaceVariant = Color(0xFF66483E),
                outlineVariant = Color(0xFFD6B29E),
                panelAlpha = 0.96f,
                borderWidthDp = 1.15f,
                borderColors = listOf(Color(0xFFFFFAF6), Color(0xFFC2410C).copy(alpha = 0.36f), Color(0xFFD97706).copy(alpha = 0.28f)),
                sheenColors = listOf(Color(0xFFFFFAF6).copy(alpha = 0.65f), Color(0xFFC2410C).copy(alpha = 0.06f)),
                swatchColors = listOf(Color(0xFFFFF7F2), Color(0xFFC2410C), Color(0xFFD97706)),
                actionIconColors = listOf(Color(0xFFC2410C), Color(0xFFD97706))
            )
            else -> Unit
        }
        val (primary, secondary, tertiary) = when (this) {
            PanelStyle.NEXO -> Triple(Color(0xFF4F46E5), Color(0xFF7C3AED), Color(0xFF06B6D4))
            PanelStyle.GLASS -> Triple(Color(0xFF1D5B79), Color(0xFF38BDF8), Color(0xFF64748B))
            PanelStyle.LIQUID_GLASS -> Triple(Color(0xFF0284C7), Color(0xFF38BDF8), Color(0xFFA855F7))
            PanelStyle.MINT -> Triple(Color(0xFF047857), Color(0xFF10B981), Color(0xFF0D9488))
            PanelStyle.OCEAN -> Triple(Color(0xFF0369A1), Color(0xFF0284C7), Color(0xFF38BDF8))
            PanelStyle.AMBER -> Triple(Color(0xFFB45309), Color(0xFFD97706), Color(0xFFF59E0B))
            PanelStyle.NEON -> Triple(Color(0xFF9333EA), Color(0xFF06B6D4), Color(0xFFEC4899))
            PanelStyle.SUNSET -> Triple(Color(0xFFBE123C), Color(0xFFE11D48), Color(0xFFF97316))
            PanelStyle.ROSE -> Triple(Color(0xFF9D174D), Color(0xFFDB2777), Color(0xFFA855F7))
            PanelStyle.MONO -> Triple(Color(0xFF18181B), Color(0xFF52525B), Color(0xFF71717A))
            PanelStyle.PAPER -> Triple(Color(0xFF9A3412), Color(0xFF1E3A5F), Color(0xFFB45309))
            PanelStyle.FOREST -> Triple(Color(0xFF1E6B45), Color(0xFF4D7C5D), Color(0xFF84A98C))
            PanelStyle.CYBER -> Triple(Color(0xFF4D7C0F), Color(0xFF0284C7), Color(0xFF65A30D))
            PanelStyle.TERRACOTTA -> Triple(Color(0xFFC2410C), Color(0xFF9A3412), Color(0xFFD97706))
            PanelStyle.CUSTOM -> Triple(Color(0xFF0284C7), Color(0xFF38BDF8), Color(0xFF64748B))
        }
        if (this == PanelStyle.LIQUID_GLASS) {
            return ThemeVisualSpec(
                style = this,
                primary = primary,
                onPrimary = Color.White,
                secondary = secondary,
                tertiary = tertiary,
                background = Color(0xFFEFF8FF),
                surface = Color(0xFFF4FAFF),
                surfaceVariant = Color(0x52FFFFFF),
                onSurface = Color(0xFF0D172A),
                onSurfaceVariant = Color(0xFF283A52),
                outlineVariant = Color(0x99FFFFFF),
                panelAlpha = 0.28f,
                borderWidthDp = 1.45f,
                borderColors = listOf(
                    Color(0xF5FFFFFF),
                    Color(0xB89BE7FF),
                    Color(0xA6D9B8FF),
                    Color(0xE0FFFFFF)
                ),
                sheenColors = listOf(
                    Color(0x66FFFFFF),
                    Color(0x24A8E8FF),
                    Color(0x14D9B8FF),
                    Color(0x38FFFFFF)
                ),
                swatchColors = listOf(Color(0xFFF4FAFF), Color(0xFF9BE7FF), Color(0xFFD9B8FF)),
                actionIconColors = listOf(primary, secondary, tertiary)
            )
        }
        return ThemeVisualSpec(
            style = this,
            primary = primary,
            onPrimary = Color.White,
            secondary = secondary,
            tertiary = tertiary,
            background = Color(0xFFF4F5FA),
            surface = Color(0xFFFCFCFF),
            surfaceVariant = Color(0xFFE6E8F2),
            onSurface = Color(0xFF141622),
            onSurfaceVariant = Color(0xFF4B5063),
            outlineVariant = primary.copy(alpha = 0.28f),
            panelAlpha = 0.95f,
            borderWidthDp = 1.2f,
            borderColors = listOf(
                Color.White.copy(alpha = 0.85f),
                primary.copy(alpha = 0.35f),
                secondary.copy(alpha = 0.25f)
            ),
            sheenColors = listOf(
                Color.White.copy(alpha = 0.65f),
                primary.copy(alpha = 0.06f),
                secondary.copy(alpha = 0.08f)
            ),
            swatchColors = listOf(Color(0xFFFCFCFF), primary, secondary),
            actionIconColors = listOf(primary, secondary)
        )
    }

    return when (this) {
        PanelStyle.NEXO -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFF9B95FF),
            onPrimary = Color(0xFF151136),
            secondary = Color(0xFF5EEAD4),
            tertiary = Color(0xFFF472B6),
            background = Color(0xFF090A14),
            surface = Color(0xFF121426),
            surfaceVariant = Color(0xFF222642),
            onSurface = Color(0xFFF3F4FF),
            onSurfaceVariant = Color(0xFFBDC2E2),
            outlineVariant = Color(0xFF5C6299),
            panelAlpha = 0.90f,
            borderWidthDp = 1.2f,
            borderColors = listOf(
                Color(0xFF9B95FF).copy(alpha = 0.55f),
                Color(0xFF5EEAD4).copy(alpha = 0.22f),
                Color.White.copy(alpha = 0.08f),
                Color(0xFFF472B6).copy(alpha = 0.32f)
            ),
            sheenColors = listOf(
                Color(0xFF9B95FF).copy(alpha = 0.16f),
                Color.Transparent,
                Color(0xFF5EEAD4).copy(alpha = 0.07f)
            ),
            swatchColors = listOf(Color(0xFF121426), Color(0xFF9B95FF), Color(0xFF5EEAD4))
        )

        PanelStyle.GLASS -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFFB5E5FF),
            onPrimary = Color(0xFF0D2533),
            secondary = Color(0xFF93C5FD),
            tertiary = Color(0xFFE0F2FE),
            background = Color(0xFF060C12),
            surface = Color(0xFF0A1118),
            surfaceVariant = Color(0xFF1E2D3B),
            onSurface = Color.White,
            onSurfaceVariant = Color(0xFFD6E4F0),
            outlineVariant = Color(0xFF8AA3B8),
            panelAlpha = 0.86f,
            borderWidthDp = 1.15f,
            borderColors = listOf(
                Color.White.copy(alpha = 0.42f),
                Color.White.copy(alpha = 0.10f),
                Color.White.copy(alpha = 0.03f),
                Color(0xFFB5E5FF).copy(alpha = 0.24f)
            ),
            sheenColors = listOf(
                Color.White.copy(alpha = 0.10f),
                Color.White.copy(alpha = 0.02f),
                Color.Black.copy(alpha = 0.22f)
            ),
            swatchColors = listOf(Color(0xFF0A1118), Color(0xFFB5E5FF), Color(0xFF64748B))
        )

        PanelStyle.LIQUID_GLASS -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFF7DD3FC),
            onPrimary = Color(0xFF062030),
            secondary = Color(0xFF93C5FD),
            tertiary = Color(0xFFE9D5FF),
            background = Color(0xFF0E1722),
            surface = Color(0xFF162436),
            surfaceVariant = Color(0xFF1F3249),
            onSurface = Color(0xFFF3F8FF),
            onSurfaceVariant = Color(0xFFBBD3EA),
            outlineVariant = Color(0x99A5D8FF),
            panelAlpha = 0.34f,
            borderWidthDp = 1.45f,
            borderColors = listOf(
                Color(0xD9FFFFFF),
                Color(0x9E7DD3FC),
                Color(0x88D9B8FF),
                Color(0xCCFFFFFF)
            ),
            sheenColors = listOf(
                Color(0x38FFFFFF),
                Color(0x1CA8E8FF),
                Color(0x10D9B8FF),
                Color(0x22FFFFFF)
            ),
            swatchColors = listOf(Color(0xFF162436), Color(0xFF7DD3FC), Color(0xFFD9B8FF)),
            actionIconColors = listOf(Color(0xFFF3F8FF), Color(0xFF7DD3FC), Color(0xFFD9B8FF))
        )

        PanelStyle.MINT -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFF6EE7B7),
            onPrimary = Color(0xFF04261C),
            secondary = Color(0xFF2DD4BF),
            tertiary = Color(0xFF38BDF8),
            background = Color(0xFF07110E),
            surface = Color(0xFF0E1D18),
            surfaceVariant = Color(0xFF1D352D),
            onSurface = Color(0xFFECFDF5),
            onSurfaceVariant = Color(0xFFB2D8C9),
            outlineVariant = Color(0xFF3F7A66),
            panelAlpha = 0.90f,
            borderWidthDp = 1.15f,
            borderColors = listOf(
                Color(0xFF6EE7B7).copy(alpha = 0.50f),
                Color(0xFF2DD4BF).copy(alpha = 0.16f),
                Color(0xFF38BDF8).copy(alpha = 0.28f)
            ),
            sheenColors = listOf(
                Color(0xFF6EE7B7).copy(alpha = 0.15f),
                Color.Transparent,
                Color(0xFF0D9488).copy(alpha = 0.10f)
            ),
            swatchColors = listOf(Color(0xFF0E1D18), Color(0xFF6EE7B7), Color(0xFF2DD4BF))
        )

        PanelStyle.OCEAN -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFF7DD3FC),
            onPrimary = Color(0xFF062436),
            secondary = Color(0xFF38BDF8),
            tertiary = Color(0xFF818CF8),
            background = Color(0xFF060D16),
            surface = Color(0xFF0C1826),
            surfaceVariant = Color(0xFF1A2E44),
            onSurface = Color(0xFFF0F9FF),
            onSurfaceVariant = Color(0xFFB5CDE0),
            outlineVariant = Color(0xFF3B6994),
            panelAlpha = 0.90f,
            borderWidthDp = 1.15f,
            borderColors = listOf(
                Color(0xFF7DD3FC).copy(alpha = 0.48f),
                Color(0xFF0284C7).copy(alpha = 0.14f),
                Color(0xFF818CF8).copy(alpha = 0.28f)
            ),
            sheenColors = listOf(
                Color(0xFF38BDF8).copy(alpha = 0.15f),
                Color.Transparent,
                Color(0xFF1E3A8A).copy(alpha = 0.14f)
            ),
            swatchColors = listOf(Color(0xFF0C1826), Color(0xFF7DD3FC), Color(0xFF38BDF8))
        )

        PanelStyle.AMBER -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFFFCD34D),
            onPrimary = Color(0xFF331E00),
            secondary = Color(0xFFF59E0B),
            tertiary = Color(0xFFFB923C),
            background = Color(0xFF100C07),
            surface = Color(0xFF1B140C),
            surfaceVariant = Color(0xFF332617),
            onSurface = Color(0xFFFFFBEB),
            onSurfaceVariant = Color(0xFFDCC7A6),
            outlineVariant = Color(0xFF856235),
            panelAlpha = 0.91f,
            borderWidthDp = 1.15f,
            borderColors = listOf(
                Color(0xFFFCD34D).copy(alpha = 0.50f),
                Color(0xFFD97706).copy(alpha = 0.16f),
                Color(0xFFFB923C).copy(alpha = 0.28f)
            ),
            sheenColors = listOf(
                Color(0xFFF59E0B).copy(alpha = 0.14f),
                Color.Transparent,
                Color(0xFF78350F).copy(alpha = 0.12f)
            ),
            swatchColors = listOf(Color(0xFF1B140C), Color(0xFFFCD34D), Color(0xFFFB923C))
        )

        PanelStyle.NEON -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFF22D3EE),
            onPrimary = Color(0xFF04242C),
            secondary = Color(0xFFE879F9),
            tertiary = Color(0xFFA855F7),
            background = Color(0xFF080512),
            surface = Color(0xFF110B22),
            surfaceVariant = Color(0xFF251A42),
            onSurface = Color(0xFFF8F5FF),
            onSurfaceVariant = Color(0xFFCBC0E8),
            outlineVariant = Color(0xFF7E42B3),
            panelAlpha = 0.89f,
            borderWidthDp = 1.4f,
            borderColors = listOf(
                Color(0xFF22D3EE).copy(alpha = 0.72f),
                Color(0xFFA855F7).copy(alpha = 0.35f),
                Color(0xFFE879F9).copy(alpha = 0.65f)
            ),
            sheenColors = listOf(
                Color(0xFF22D3EE).copy(alpha = 0.16f),
                Color(0xFFA855F7).copy(alpha = 0.05f),
                Color(0xFFE879F9).copy(alpha = 0.14f)
            ),
            swatchColors = listOf(Color(0xFF110B22), Color(0xFF22D3EE), Color(0xFFE879F9)),
            actionIconColors = listOf(Color(0xFF22D3EE), Color(0xFFA855F7), Color(0xFFE879F9))
        )

        PanelStyle.SUNSET -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFFFB7185),
            onPrimary = Color(0xFF330611),
            secondary = Color(0xFFFBBF24),
            tertiary = Color(0xFFC084FC),
            background = Color(0xFF12080E),
            surface = Color(0xFF200F19),
            surfaceVariant = Color(0xFF391D2E),
            onSurface = Color(0xFFFFF1F3),
            onSurfaceVariant = Color(0xFFE5BFD0),
            outlineVariant = Color(0xFF8C4666),
            panelAlpha = 0.90f,
            borderWidthDp = 1.2f,
            borderColors = listOf(
                Color(0xFFFB7185).copy(alpha = 0.55f),
                Color(0xFFC084FC).copy(alpha = 0.24f),
                Color(0xFFFBBF24).copy(alpha = 0.38f)
            ),
            sheenColors = listOf(
                Color(0xFFFB7185).copy(alpha = 0.16f),
                Color.Transparent,
                Color(0xFFF59E0B).copy(alpha = 0.09f)
            ),
            swatchColors = listOf(Color(0xFF200F19), Color(0xFFFB7185), Color(0xFFFBBF24))
        )

        PanelStyle.ROSE -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFFF4A8C8),
            onPrimary = Color(0xFF2E0D1E),
            secondary = Color(0xFFD8B4FE),
            tertiary = Color(0xFFFBCFE8),
            background = Color(0xFF0E0910),
            surface = Color(0xFF19111C),
            surfaceVariant = Color(0xFF2F2135),
            onSurface = Color(0xFFFCF5F8),
            onSurfaceVariant = Color(0xFFD9C5D2),
            outlineVariant = Color(0xFF7A5972),
            panelAlpha = 0.90f,
            borderWidthDp = 1.15f,
            borderColors = listOf(
                Color(0xFFF4A8C8).copy(alpha = 0.48f),
                Color.White.copy(alpha = 0.08f),
                Color(0xFFD8B4FE).copy(alpha = 0.32f)
            ),
            sheenColors = listOf(
                Color(0xFFF4A8C8).copy(alpha = 0.13f),
                Color.Transparent,
                Color(0xFFD8B4FE).copy(alpha = 0.08f)
            ),
            swatchColors = listOf(Color(0xFF19111C), Color(0xFFF4A8C8), Color(0xFFD8B4FE)),
            actionIconColors = listOf(Color(0xFFFBCFE8), Color(0xFFF4A8C8), Color(0xFFD8B4FE))
        )

        PanelStyle.MONO -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFFF4F4F5),
            onPrimary = Color(0xFF111113),
            secondary = Color(0xFFA1A1AA),
            tertiary = Color(0xFFD4D4D8),
            background = Color(0xFF000000),
            surface = Color(0xFF09090B),
            surfaceVariant = Color(0xFF1F1F23),
            onSurface = Color.White,
            onSurfaceVariant = Color(0xFFB4B4BE),
            outlineVariant = Color(0xFF52525B),
            panelAlpha = 0.96f,
            borderWidthDp = 1.0f,
            borderColors = listOf(
                Color.White.copy(alpha = 0.34f),
                Color.White.copy(alpha = 0.07f),
                Color.White.copy(alpha = 0.20f)
            ),
            sheenColors = listOf(
                Color.White.copy(alpha = 0.06f),
                Color.Transparent,
                Color.White.copy(alpha = 0.02f)
            ),
            swatchColors = listOf(Color(0xFF050505), Color(0xFFF4F4F5), Color(0xFF71717A)),
            actionIconColors = listOf(Color.White, Color(0xFFE4E4E7), Color(0xFFA1A1AA))
        )

        PanelStyle.PAPER -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFFE6B87A),
            onPrimary = Color(0xFF281906),
            secondary = Color(0xFFC2956E),
            tertiary = Color(0xFFD97706),
            background = Color(0xFF14110D),
            surface = Color(0xFF1F1A14),
            surfaceVariant = Color(0xFF30281F),
            onSurface = Color(0xFFF7F0E4),
            onSurfaceVariant = Color(0xFFD1C3AE),
            outlineVariant = Color(0xFF7A6A56),
            panelAlpha = 0.92f,
            borderWidthDp = 1.15f,
            borderColors = listOf(
                Color(0xFFE6B87A).copy(alpha = 0.48f),
                Color(0xFFC2956E).copy(alpha = 0.18f),
                Color.White.copy(alpha = 0.08f)
            ),
            sheenColors = listOf(
                Color(0xFFE6B87A).copy(alpha = 0.12f),
                Color.Transparent,
                Color(0xFF7A6A56).copy(alpha = 0.08f)
            ),
            swatchColors = listOf(Color(0xFF1F1A14), Color(0xFFE6B87A), Color(0xFFC2956E)),
            actionIconColors = listOf(Color(0xFFF7F0E4), Color(0xFFE6B87A), Color(0xFFC2956E))
        )

        PanelStyle.FOREST -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFF74C69D),
            onPrimary = Color(0xFF072416),
            secondary = Color(0xFF52B788),
            tertiary = Color(0xFFB7E4C7),
            background = Color(0xFF0A140E),
            surface = Color(0xFF122118),
            surfaceVariant = Color(0xFF1E3527),
            onSurface = Color(0xFFEAF5EC),
            onSurfaceVariant = Color(0xFFB1CEB8),
            outlineVariant = Color(0xFF406E53),
            panelAlpha = 0.91f,
            borderWidthDp = 1.15f,
            borderColors = listOf(
                Color(0xFF74C69D).copy(alpha = 0.50f),
                Color(0xFF52B788).copy(alpha = 0.18f),
                Color(0xFFB7E4C7).copy(alpha = 0.28f)
            ),
            sheenColors = listOf(
                Color(0xFF74C69D).copy(alpha = 0.13f),
                Color.Transparent,
                Color(0xFF1B4332).copy(alpha = 0.16f)
            ),
            swatchColors = listOf(Color(0xFF122118), Color(0xFF74C69D), Color(0xFF52B788)),
            actionIconColors = listOf(Color(0xFF74C69D), Color(0xFF52B788), Color(0xFFB7E4C7))
        )

        PanelStyle.CYBER -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFFA3E635),
            onPrimary = Color(0xFF132004),
            secondary = Color(0xFF38BDF8),
            tertiary = Color(0xFFBEF264),
            background = Color(0xFF0B0F17),
            surface = Color(0xFF121926),
            surfaceVariant = Color(0xFF1E293B),
            onSurface = Color(0xFFF8FAFC),
            onSurfaceVariant = Color(0xFFB6C4D6),
            outlineVariant = Color(0xFF4B6B28),
            panelAlpha = 0.91f,
            borderWidthDp = 1.35f,
            borderColors = listOf(
                Color(0xFFA3E635).copy(alpha = 0.68f),
                Color(0xFF38BDF8).copy(alpha = 0.34f),
                Color(0xFFBEF264).copy(alpha = 0.50f)
            ),
            sheenColors = listOf(
                Color(0xFFA3E635).copy(alpha = 0.14f),
                Color.Transparent,
                Color(0xFF38BDF8).copy(alpha = 0.10f)
            ),
            swatchColors = listOf(Color(0xFF121926), Color(0xFFA3E635), Color(0xFF38BDF8)),
            actionIconColors = listOf(Color(0xFFA3E635), Color(0xFF38BDF8), Color(0xFFBEF264))
        )

        PanelStyle.TERRACOTTA -> ThemeVisualSpec(
            style = this,
            primary = Color(0xFFEA7B52),
            onPrimary = Color(0xFF2E1005),
            secondary = Color(0xFFF59E0B),
            tertiary = Color(0xFFFDBA74),
            background = Color(0xFF160E0B),
            surface = Color(0xFF231611),
            surfaceVariant = Color(0xFF38231B),
            onSurface = Color(0xFFFDF3EC),
            onSurfaceVariant = Color(0xFFD9B9A8),
            outlineVariant = Color(0xFF8C523D),
            panelAlpha = 0.92f,
            borderWidthDp = 1.15f,
            borderColors = listOf(
                Color(0xFFEA7B52).copy(alpha = 0.52f),
                Color(0xFFF59E0B).copy(alpha = 0.20f),
                Color(0xFFFDBA74).copy(alpha = 0.32f)
            ),
            sheenColors = listOf(
                Color(0xFFEA7B52).copy(alpha = 0.14f),
                Color.Transparent,
                Color(0xFF7C2D12).copy(alpha = 0.16f)
            ),
            swatchColors = listOf(Color(0xFF231611), Color(0xFFEA7B52), Color(0xFFF59E0B)),
            actionIconColors = listOf(Color(0xFFEA7B52), Color(0xFFF59E0B), Color(0xFFFDBA74))
        )

        PanelStyle.CUSTOM -> buildCustomVisualSpec(
            bgColorInt = Prefs.cachedCustomBgColor,
            accentColorInt = Prefs.cachedCustomAccentColor,
            isLight = Prefs.cachedCustomLight
        )
    }
}

private fun ThemeVisualSpec.toColorScheme(light: Boolean): ColorScheme =
    if (light) {
        lightColorScheme(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primary.copy(alpha = 0.14f),
            onPrimaryContainer = primary,
            secondary = secondary,
            onSecondary = Color.White,
            secondaryContainer = secondary.copy(alpha = 0.16f),
            onSecondaryContainer = secondary,
            tertiary = tertiary,
            background = background,
            surface = surface,
            surfaceVariant = surfaceVariant,
            surfaceContainerLowest = background,
            surfaceContainerLow = background,
            surfaceContainer = surface,
            surfaceContainerHigh = surface,
            surfaceContainerHighest = surfaceVariant,
            onBackground = onSurface,
            onSurface = onSurface,
            onSurfaceVariant = onSurfaceVariant,
            outline = outlineVariant,
            outlineVariant = outlineVariant
        )
    } else {
        darkColorScheme(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primary.copy(alpha = 0.22f),
            onPrimaryContainer = onSurface,
            secondary = secondary,
            onSecondary = onPrimary,
            secondaryContainer = secondary.copy(alpha = 0.20f),
            onSecondaryContainer = onSurface,
            tertiary = tertiary,
            background = background,
            surface = surface,
            surfaceVariant = surfaceVariant,
            surfaceContainerLowest = background,
            surfaceContainerLow = background,
            surfaceContainer = surface,
            surfaceContainerHigh = surface,
            surfaceContainerHighest = surfaceVariant,
            onBackground = onSurface,
            onSurface = onSurface,
            onSurfaceVariant = onSurfaceVariant,
            outline = outlineVariant,
            outlineVariant = outlineVariant
        )
    }

@Composable
fun NexoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    // Se suscribe a cambios en vivo de tema, modo claro, alcance y color dinámico.
    val revision = Prefs.themeRevision
    val panelsOnly = remember(revision) { Prefs.themePanelsOnly(context) }
    val style = rememberStyle(context, revision)
    val lightPref = remember(revision) { Prefs.panelLightBackground(context) }
    val customLight = remember(revision) { Prefs.customThemeLight(context) }
    val dynamic = remember(revision) { Prefs.appDynamicColor(context) }

    val colorScheme = remember(revision, panelsOnly, style, lightPref, customLight, dynamic) {
        when {
            dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (lightPref) dynamicLightColorScheme(context) else dynamicDarkColorScheme(context)
            }
            panelsOnly -> {
                PanelStyle.NEXO.visualSpec(context, light = lightPref).toColorScheme(light = lightPref)
            }
            else -> {
                val effectiveLight = if (style == PanelStyle.CUSTOM) customLight else lightPref
                val useLight = effectiveLight && style != PanelStyle.GLASS
                style.visualSpec(context, light = lightPref).toColorScheme(light = useLight)
            }
        }
    }

    MaterialTheme(colorScheme = colorScheme) {
        CompositionLocalProvider(LocalContentColor provides colorScheme.onSurface, content = content)
    }
}

@Composable
private fun rememberStyle(context: Context, revision: Int): PanelStyle =
    remember(revision) { Prefs.panelStyle(context) }

@Composable
fun PanelTheme(
    style: PanelStyle,
    lightOverride: Boolean? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val revision = Prefs.themeRevision
    val light = remember(revision, lightOverride) { lightOverride ?: Prefs.panelLightBackground(context) }
    val customLight = remember(revision) { Prefs.customThemeLight(context) }
    val scheme = remember(revision, style, light, customLight) {
        val effectiveLight = if (style == PanelStyle.CUSTOM) customLight else light
        val useLight = effectiveLight && style != PanelStyle.GLASS
        style.visualSpec(context, light = light).toColorScheme(light = useLight)
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
    }
}
