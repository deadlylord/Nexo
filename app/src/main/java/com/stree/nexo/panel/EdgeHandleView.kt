package com.stree.nexo.panel

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.compose.ui.graphics.toArgb
import com.stree.nexo.data.ActivatorStyle
import com.stree.nexo.data.PanelSide
import com.stree.nexo.data.Prefs
import com.stree.nexo.ui.theme.visualSpec
import kotlin.math.PI
import kotlin.math.sin

enum class EdgeLiveMode {
    IDLE,
    CLIPBOARD,
    SCREENSHOT,
    NOTIFICATION,
    BACK_PULL,
    LAST_APP_PREVIEW
}

/**
 * Barra lateral viva: en reposo dibuja la cápsula delgada sincronizada con el
 * tema; al detectar copia, captura, notificación o al jalar para volver a la
 * última app, se expande suavemente con onda luminosa e icono.
 */
class EdgeHandleView(context: Context) : View(context) {

    var side: PanelSide = PanelSide.END
        set(value) {
            field = value
            invalidate()
        }

    var liveMode: EdgeLiveMode = EdgeLiveMode.IDLE
        private set

    private var iconBitmap: Bitmap? = null
    private var customAccentColor: Int? = null
    private var expandProgress = 0f
    private var wavePhase = 0f
    private var holdProgress = 0f
    private var pullRecentsSelected = false
    private var recentsHighlightProgress = 0f
    private var musicPlaying = false
    private var musicAccentColor: Int? = null
    private var musicColorPhase = 0f

    private var expandAnimator: ValueAnimator? = null
    private var waveAnimator: ValueAnimator? = null
    private var holdAnimator: ValueAnimator? = null
    private var recentsAnimator: ValueAnimator? = null
    private var musicAnimator: ValueAnimator? = null
    private val musicHsv = FloatArray(3)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val pillBounds = RectF()
    private val iconRect = RectF()
    private val waveRect = RectF()
    private val ringRect = RectF()
    private val tempRect = RectF()
    private val clipPath = Path()
    private val glyphPath = Path()

    fun showLiveAlert(
        mode: EdgeLiveMode,
        bitmap: Bitmap? = null,
        accentColor: Int? = null
    ) {
        liveMode = mode
        iconBitmap = bitmap
        customAccentColor = accentColor
        holdProgress = 0f
        pullRecentsSelected = false
        recentsHighlightProgress = 0f
        holdAnimator?.cancel()
        recentsAnimator?.cancel()
        animateExpand(to = 1f)
        startWave()
    }

    fun showBackPull(progress: Float) {
        holdAnimator?.cancel()
        waveAnimator?.cancel()
        expandAnimator?.cancel()
        recentsAnimator?.cancel()
        liveMode = EdgeLiveMode.BACK_PULL
        iconBitmap = null
        customAccentColor = null
        holdProgress = 0f
        wavePhase = 0f
        pullRecentsSelected = false
        recentsHighlightProgress = 0f
        expandProgress = progress.coerceIn(0f, 1f)
        invalidate()
    }

    fun showLastAppPreview(appIcon: Bitmap?, holdDurationMs: Long, recentsSelected: Boolean = false) {
        liveMode = EdgeLiveMode.LAST_APP_PREVIEW
        iconBitmap = appIcon
        customAccentColor = null
        pullRecentsSelected = recentsSelected
        recentsHighlightProgress = if (recentsSelected) 1f else 0f
        recentsAnimator?.cancel()
        waveAnimator?.cancel()
        wavePhase = 0f
        animateExpand(to = 1f, durationMs = 150L)
        if (recentsSelected) {
            holdAnimator?.cancel()
            holdProgress = 0f
            invalidate()
        } else {
            restartLastAppHoldProgress(holdDurationMs)
        }
    }

    fun restartLastAppHoldProgress(holdDurationMs: Long) {
        holdAnimator?.cancel()
        holdProgress = 0f
        holdAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = holdDurationMs.coerceAtLeast(120L)
            interpolator = LinearInterpolator()
            addUpdateListener {
                holdProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun setPullRecentsSelected(selected: Boolean) {
        if (pullRecentsSelected == selected) return
        pullRecentsSelected = selected
        if (selected) {
            holdAnimator?.cancel()
        }
        recentsAnimator?.cancel()
        recentsAnimator = ValueAnimator.ofFloat(recentsHighlightProgress, if (selected) 1f else 0f).apply {
            duration = 140L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                recentsHighlightProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
    }

    fun updatePreviewIcon(appIcon: Bitmap?) {
        if (liveMode == EdgeLiveMode.LAST_APP_PREVIEW && appIcon != null) {
            iconBitmap = appIcon
            invalidate()
        }
    }

    fun collapseToIdle(onFinished: (() -> Unit)? = null) {
        holdAnimator?.cancel()
        waveAnimator?.cancel()
        recentsAnimator?.cancel()
        if (liveMode == EdgeLiveMode.IDLE && expandProgress <= 0.01f) {
            onFinished?.invoke()
            return
        }
        animateExpand(to = 0f, durationMs = 210L) {
            liveMode = EdgeLiveMode.IDLE
            iconBitmap = null
            customAccentColor = null
            holdProgress = 0f
            wavePhase = 0f
            pullRecentsSelected = false
            recentsHighlightProgress = 0f
            invalidate()
            onFinished?.invoke()
        }
    }

    fun setMusicPlaying(playing: Boolean, albumAccent: Int? = null) {
        if (playing) {
            val accentChanged = musicAccentColor != albumAccent
            musicAccentColor = albumAccent
            if (!musicPlaying || musicAnimator?.isRunning != true) {
                musicPlaying = true
                musicAnimator?.cancel()
                musicAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 2200L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        musicColorPhase = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else if (accentChanged) {
                invalidate()
            }
        } else {
            val hadMusic = musicPlaying || musicAnimator != null || musicColorPhase != 0f || musicAccentColor != null
            musicPlaying = false
            musicAccentColor = null
            musicAnimator?.cancel()
            musicAnimator = null
            musicColorPhase = 0f
            if (hadMusic) invalidate()
        }
    }

    fun isShowingLiveAlert(): Boolean =
        liveMode == EdgeLiveMode.CLIPBOARD ||
            liveMode == EdgeLiveMode.SCREENSHOT ||
            liveMode == EdgeLiveMode.NOTIFICATION

    private fun animateExpand(to: Float, durationMs: Long = 230L, onEnd: (() -> Unit)? = null) {
        expandAnimator?.cancel()
        expandAnimator = ValueAnimator.ofFloat(expandProgress, to).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener {
                expandProgress = it.animatedValue as Float
                invalidate()
            }
            if (onEnd != null) {
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: Animator) {
                        if (!cancelled) onEnd()
                    }
                })
            }
            start()
        }
    }

    private fun startWave() {
        waveAnimator?.cancel()
        waveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1350L
            repeatCount = ValueAnimator.INFINITE
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                wavePhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        expandAnimator?.cancel()
        waveAnimator?.cancel()
        holdAnimator?.cancel()
        recentsAnimator?.cancel()
        musicAnimator?.cancel()
        musicAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (Prefs.showActivationArea(context) && expandProgress < 0.05f) {
            canvas.drawColor(Color.argb(65, 80, 160, 255))
        }

        val spec = Prefs.panelStyle(context).visualSpec(context, light = Prefs.panelLightBackground(context))
        val syncTheme = Prefs.activatorSyncTheme(context)
        val primaryArgb = if (syncTheme) spec.primary.toArgb() else Prefs.activatorColor(context)
        val secondaryArgb = if (syncTheme) spec.secondary.toArgb() else shiftColorBrighter(primaryArgb)
        val surfaceArgb = spec.surface.toArgb()

        val activeAccent = customAccentColor ?: when (liveMode) {
            EdgeLiveMode.CLIPBOARD -> spec.primary.toArgb()
            EdgeLiveMode.SCREENSHOT -> spec.secondary.toArgb()
            EdgeLiveMode.NOTIFICATION -> primaryArgb
            EdgeLiveMode.BACK_PULL -> primaryArgb
            EdgeLiveMode.LAST_APP_PREVIEW -> spec.primary.toArgb()
            EdgeLiveMode.IDLE -> primaryArgb
        }

        val style = Prefs.activatorStyle(context)
        val compact = style == ActivatorStyle.CIRCLE || style == ActivatorStyle.ICON
        val idleW = if (compact) dp(24f).coerceAtMost(width.toFloat())
            else dp(Prefs.indicatorWidth(context).toFloat()).coerceAtMost(width.toFloat())
        val idleH = if (compact) idleW.coerceAtMost(height.toFloat())
            else dp(Prefs.indicatorHeight(context).toFloat()).coerceAtMost(height.toFloat())

        val expandedW = dp(
            when (liveMode) {
                EdgeLiveMode.LAST_APP_PREVIEW -> 52f
                EdgeLiveMode.BACK_PULL -> 42f
                else -> 46f
            }
        ).coerceAtMost(width - dp(6f))
        val expandedH = dp(
            when (liveMode) {
                EdgeLiveMode.LAST_APP_PREVIEW -> 108f
                EdgeLiveMode.BACK_PULL -> 50f
                else -> 54f
            }
        ).coerceAtMost(height - dp(6f))

        val curW = lerp(idleW, expandedW, expandProgress)
        val curH = lerp(idleH, expandedH, expandProgress)
        val edgeGap = dp(4f) * expandProgress
        val left = if (side == PanelSide.START) edgeGap else width - curW - edgeGap
        val top = (height - curH) / 2f

        pillBounds.set(left, top, left + curW, top + curH)

        // Onda luminosa expansiva durante avisos vivos
        if (expandProgress > 0.15f &&
            liveMode != EdgeLiveMode.LAST_APP_PREVIEW &&
            liveMode != EdgeLiveMode.BACK_PULL
        ) {
            val waveSpread = dp(10f) * wavePhase
            val waveAlpha = ((1f - wavePhase) * 0.42f * expandProgress * 255).toInt().coerceIn(0, 255)
            glowPaint.color = withAlpha(activeAccent, waveAlpha)
            glowPaint.style = Paint.Style.STROKE
            glowPaint.strokeWidth = dp(2.2f)
            waveRect.set(
                pillBounds.left - waveSpread,
                pillBounds.top - waveSpread,
                pillBounds.right + waveSpread,
                pillBounds.bottom + waveSpread
            )
            val wr = (curW / 2f) + waveSpread
            canvas.drawRoundRect(waveRect, wr, wr, glowPaint)
        }

        // Fondo de la cápsula con degradado translúcido del tema
        val cornerRadius = if (expandProgress > 0.5f) minOf(curW, curH) / 2f else curW / 2f
        if (expandProgress > 0.08f) {
            val topColor = blendColors(surfaceArgb, activeAccent, 0.34f * expandProgress)
            val botColor = blendColors(surfaceArgb, secondaryArgb, 0.22f * expandProgress)
            fillPaint.shader = LinearGradient(
                pillBounds.left, pillBounds.top, pillBounds.right, pillBounds.bottom,
                intArrayOf(withAlpha(topColor, 236), withAlpha(botColor, 224)),
                null,
                Shader.TileMode.CLAMP
            )
        } else if (musicPlaying) {
            val c0 = musicAccentColor ?: primaryArgb
            val c1 = primaryArgb
            val c2 = secondaryArgb
            val c3 = complementaryBrightColor(c0)
            val pulse = 0.5f + 0.5f * sin(musicColorPhase * 2.0 * PI).toFloat()

            // Resplandor externo sutil que respira con la reproducción
            val glowSpread = dp(1.6f + 1.5f * pulse)
            val glowAlpha = ((0.16f + 0.22f * pulse) * 255f).toInt().coerceIn(0, 255)
            glowPaint.shader = null
            glowPaint.style = Paint.Style.STROKE
            glowPaint.strokeWidth = dp(1.9f)
            glowPaint.color = withAlpha(blendColors(c0, c3, pulse), glowAlpha)
            waveRect.set(
                pillBounds.left - glowSpread,
                pillBounds.top - glowSpread,
                pillBounds.right + glowSpread,
                pillBounds.bottom + glowSpread
            )
            val gr = cornerRadius + glowSpread
            canvas.drawRoundRect(waveRect, gr, gr, glowPaint)

            val baseAlpha = (Prefs.activatorOpacity(context) * 245f).toInt().coerceIn(110, 255)
            val span = curH.coerceAtLeast(1f)
            val offset = musicColorPhase * span
            fillPaint.shader = LinearGradient(
                pillBounds.left, pillBounds.top + offset,
                pillBounds.left, pillBounds.top + span + offset,
                intArrayOf(
                    withAlpha(c0, baseAlpha),
                    withAlpha(c1, baseAlpha),
                    withAlpha(c3, baseAlpha),
                    withAlpha(c2, baseAlpha),
                    withAlpha(c0, baseAlpha)
                ),
                null,
                Shader.TileMode.REPEAT
            )
        } else {
            val baseAlpha = (Prefs.activatorOpacity(context) * 235f).toInt().coerceIn(60, 255)
            fillPaint.shader = LinearGradient(
                pillBounds.left, pillBounds.top, pillBounds.left, pillBounds.bottom,
                intArrayOf(withAlpha(primaryArgb, baseAlpha), withAlpha(secondaryArgb, baseAlpha)),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(pillBounds, cornerRadius, cornerRadius, fillPaint)

        // Borde especular luminoso
        rimPaint.strokeWidth = dp(if (expandProgress > 0.2f) 1.4f else 0.9f)
        rimPaint.shader = LinearGradient(
            pillBounds.left, pillBounds.top, pillBounds.right, pillBounds.bottom,
            intArrayOf(
                withAlpha(Color.WHITE, if (expandProgress > 0.2f) 175 else 110),
                withAlpha(activeAccent, if (expandProgress > 0.2f) 210 else 90)
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(pillBounds, cornerRadius, cornerRadius, rimPaint)

        val cx = pillBounds.centerX()
        val cy = pillBounds.centerY()

        // Detalle de reposo (puntos o flecha) que se desvanece al expandir
        if (expandProgress < 0.7f) {
            val idleAlpha = ((1f - expandProgress / 0.7f) * 235f).toInt().coerceIn(0, 255)
            dotPaint.color = withAlpha(Color.WHITE, idleAlpha)
            if (style == ActivatorStyle.PILL) {
                val gap = dp(9f).coerceAtMost(idleH / 7f)
                val dotR = (idleW * 0.12f).coerceAtLeast(dp(1.1f))
                for (index in -1..1) {
                    canvas.drawCircle(cx, cy + index * gap, dotR, dotPaint)
                }
            } else if (style == ActivatorStyle.ICON) {
                iconPaint.color = withAlpha(Color.WHITE, idleAlpha)
                iconPaint.strokeWidth = dp(1.7f)
                val dir = if (side == PanelSide.START) 1f else -1f
                val path = Path().apply {
                    moveTo(cx - dir * idleW * .12f, cy - idleH * .22f)
                    lineTo(cx + dir * idleW * .14f, cy)
                    lineTo(cx - dir * idleW * .12f, cy + idleH * .22f)
                }
                canvas.drawPath(path, iconPaint)
            }
        }

        // Contenido expandido (icono de evento, gesto Atrás o vista previa de última app)
        if (liveMode == EdgeLiveMode.BACK_PULL && expandProgress > 0.18f) {
            val contentAlpha = (((expandProgress - 0.18f) / 0.62f).coerceIn(0f, 1f) * 255f).toInt()
            drawBackChevronGlyph(canvas, cx, cy, dp(9.5f), contentAlpha)
        } else if (expandProgress > 0.35f) {
            val contentAlpha = (((expandProgress - 0.35f) / 0.65f).coerceIn(0f, 1f) * 255f).toInt()
            when (liveMode) {
                EdgeLiveMode.CLIPBOARD -> drawClipboardGlyph(canvas, cx, cy, dp(11f), contentAlpha)
                EdgeLiveMode.SCREENSHOT -> drawScreenshotGlyph(canvas, cx, cy, dp(11f), contentAlpha)
                EdgeLiveMode.NOTIFICATION -> {
                    val bmp = iconBitmap
                    if (bmp != null) {
                        drawCircularBitmap(canvas, bmp, cx, cy, dp(13.5f), contentAlpha)
                    } else {
                        drawBellGlyph(canvas, cx, cy, dp(10.5f), contentAlpha)
                    }
                }
                EdgeLiveMode.LAST_APP_PREVIEW -> {
                    val sel = recentsHighlightProgress.coerceIn(0f, 1f)
                    val topCy = pillBounds.top + dp(28f)
                    val botCy = pillBounds.bottom - dp(28f)

                    // Objetivo superior: última app + anillo de progreso
                    val topScale = lerp(1.04f, 0.84f, sel)
                    val topAlpha = (contentAlpha * lerp(1f, 0.44f, sel)).toInt().coerceIn(0, 255)
                    val topHaloAlpha = (contentAlpha * 0.24f * (1f - sel)).toInt().coerceIn(0, 255)
                    if (topHaloAlpha > 0) {
                        haloPaint.style = Paint.Style.FILL
                        haloPaint.color = withAlpha(activeAccent, topHaloAlpha)
                        canvas.drawCircle(cx, topCy, dp(18f) * topScale, haloPaint)
                    }
                    val bmp = iconBitmap
                    if (bmp != null) {
                        drawCircularBitmap(canvas, bmp, cx, topCy, dp(13.2f) * topScale, topAlpha)
                    } else {
                        drawSwapGlyph(canvas, cx, topCy, dp(9.2f) * topScale, topAlpha)
                    }
                    val ringRadius = dp(18.2f) * topScale
                    ringRect.set(
                        cx - ringRadius,
                        topCy - ringRadius,
                        cx + ringRadius,
                        topCy + ringRadius
                    )
                    val ringAlpha = (contentAlpha * (1f - sel * 0.78f)).toInt().coerceIn(0, 255)
                    if (ringAlpha > 0 && holdProgress > 0.01f) {
                        progressPaint.strokeWidth = dp(2.4f)
                        progressPaint.color = withAlpha(activeAccent, ringAlpha)
                        canvas.drawArc(ringRect, -90f, 360f * holdProgress, false, progressPaint)
                    }

                    // Separador sutil entre ambos objetivos
                    val divW = dp(10f)
                    iconPaint.color = withAlpha(Color.WHITE, (contentAlpha * 0.24f).toInt())
                    iconPaint.strokeWidth = dp(1.2f)
                    canvas.drawLine(cx - divW, cy, cx + divW, cy, iconPaint)

                    // Objetivo inferior: Multitarea / Recientes (tarjetas superpuestas)
                    val botScale = lerp(0.88f, 1.12f, sel)
                    val botAlpha = (contentAlpha * lerp(0.62f, 1f, sel)).toInt().coerceIn(0, 255)
                    val botRadius = dp(17.5f) * botScale
                    haloPaint.style = Paint.Style.FILL
                    haloPaint.color = if (sel > 0.05f) {
                        withAlpha(activeAccent, (contentAlpha * lerp(0.10f, 0.36f, sel)).toInt())
                    } else {
                        withAlpha(Color.WHITE, (contentAlpha * 0.12f).toInt())
                    }
                    canvas.drawCircle(cx, botCy, botRadius, haloPaint)

                    if (sel > 0.05f) {
                        haloPaint.style = Paint.Style.STROKE
                        haloPaint.strokeWidth = dp(2.0f)
                        haloPaint.color = withAlpha(activeAccent, (contentAlpha * 0.92f * sel).toInt())
                        canvas.drawCircle(cx, botCy, botRadius, haloPaint)
                    }

                    drawMultitaskGlyph(
                        canvas = canvas,
                        cx = cx,
                        cy = botCy,
                        r = dp(8.8f) * botScale,
                        alpha = botAlpha,
                        accentColor = activeAccent,
                        selectedFraction = sel
                    )
                }
                EdgeLiveMode.BACK_PULL, EdgeLiveMode.IDLE -> Unit
            }
        }
    }

    private fun drawCircularBitmap(canvas: Canvas, bmp: Bitmap, cx: Float, cy: Float, radius: Float, alpha: Int) {
        bitmapPaint.alpha = alpha
        iconRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        clipPath.reset()
        clipPath.addCircle(cx, cy, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawBitmap(bmp, null, iconRect, bitmapPaint)
        canvas.restore()
    }

    private fun drawClipboardGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, alpha: Int) {
        iconPaint.color = withAlpha(Color.WHITE, alpha)
        iconPaint.strokeWidth = dp(1.9f)
        val body = RectF(cx - r * 0.72f, cy - r * 0.75f, cx + r * 0.72f, cy + r * 0.92f)
        canvas.drawRoundRect(body, dp(3f), dp(3f), iconPaint)
        val clip = RectF(cx - r * 0.34f, cy - r * 1.02f, cx + r * 0.34f, cy - r * 0.56f)
        canvas.drawRoundRect(clip, dp(2f), dp(2f), iconPaint)
        canvas.drawLine(cx - r * 0.36f, cy + r * 0.02f, cx + r * 0.36f, cy + r * 0.02f, iconPaint)
        canvas.drawLine(cx - r * 0.36f, cy + r * 0.42f, cx + r * 0.22f, cy + r * 0.42f, iconPaint)
    }

    private fun drawScreenshotGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, alpha: Int) {
        iconPaint.color = withAlpha(Color.WHITE, alpha)
        iconPaint.strokeWidth = dp(2f)
        val b = r * 0.85f
        val arm = r * 0.42f
        val path = Path().apply {
            moveTo(cx - b, cy - b + arm); lineTo(cx - b, cy - b); lineTo(cx - b + arm, cy - b)
            moveTo(cx + b - arm, cy - b); lineTo(cx + b, cy - b); lineTo(cx + b, cy - b + arm)
            moveTo(cx + b, cy + b - arm); lineTo(cx + b, cy + b); lineTo(cx + b - arm, cy + b)
            moveTo(cx - b + arm, cy + b); lineTo(cx - b, cy + b); lineTo(cx - b, cy + b - arm)
        }
        canvas.drawPath(path, iconPaint)
        canvas.drawCircle(cx, cy, r * 0.26f, iconPaint)
    }

    private fun drawBellGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, alpha: Int) {
        iconPaint.color = withAlpha(Color.WHITE, alpha)
        iconPaint.strokeWidth = dp(1.9f)
        val path = Path().apply {
            moveTo(cx - r * 0.65f, cy + r * 0.45f)
            lineTo(cx - r * 0.52f, cy - r * 0.25f)
            quadTo(cx, cy - r * 1.05f, cx + r * 0.52f, cy - r * 0.25f)
            lineTo(cx + r * 0.65f, cy + r * 0.45f)
            close()
        }
        canvas.drawPath(path, iconPaint)
        canvas.drawCircle(cx, cy + r * 0.78f, dp(1.6f), dotPaint.apply { color = withAlpha(Color.WHITE, alpha) })
    }

    private fun drawSwapGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, alpha: Int) {
        iconPaint.color = withAlpha(Color.WHITE, alpha)
        iconPaint.strokeWidth = dp(2f)
        canvas.drawLine(cx - r * 0.6f, cy - r * 0.25f, cx + r * 0.6f, cy - r * 0.25f, iconPaint)
        canvas.drawLine(cx + r * 0.2f, cy - r * 0.6f, cx + r * 0.6f, cy - r * 0.25f, iconPaint)
        canvas.drawLine(cx - r * 0.6f, cy + r * 0.35f, cx + r * 0.6f, cy + r * 0.35f, iconPaint)
        canvas.drawLine(cx - r * 0.2f, cy + r * 0.7f, cx - r * 0.6f, cy + r * 0.35f, iconPaint)
    }

    private fun drawBackChevronGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, alpha: Int) {
        iconPaint.color = withAlpha(Color.WHITE, alpha)
        iconPaint.strokeWidth = dp(2.3f)
        // Apunta hacia el interior de la pantalla siguiendo la dirección del arrastre
        val dir = if (side == PanelSide.START) 1f else -1f
        glyphPath.reset()
        glyphPath.moveTo(cx - dir * r * 0.28f, cy - r * 0.56f)
        glyphPath.lineTo(cx + dir * r * 0.30f, cy)
        glyphPath.lineTo(cx - dir * r * 0.28f, cy + r * 0.56f)
        canvas.drawPath(glyphPath, iconPaint)
    }

    private fun drawMultitaskGlyph(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        alpha: Int,
        accentColor: Int,
        selectedFraction: Float
    ) {
        val cardW = r * 1.15f
        val cardH = r * 1.32f
        val corner = dp(2.2f)
        val strokeColor = if (selectedFraction > 0.5f) {
            withAlpha(Color.WHITE, alpha)
        } else {
            withAlpha(Color.WHITE, (alpha * 0.90f).toInt())
        }

        // Tarjeta trasera (arriba-izquierda)
        iconPaint.color = withAlpha(if (selectedFraction > 0.4f) accentColor else Color.WHITE, (alpha * 0.78f).toInt())
        iconPaint.strokeWidth = dp(1.75f)
        tempRect.set(
            cx - cardW * 0.78f,
            cy - cardH * 0.68f,
            cx + cardW * 0.36f,
            cy + cardH * 0.42f
        )
        canvas.drawRoundRect(tempRect, corner, corner, iconPaint)

        // Tarjeta delantera (abajo-derecha) con relleno sutil para sensación de tarjetas superpuestas
        tempRect.set(
            cx - cardW * 0.34f,
            cy - cardH * 0.34f,
            cx + cardW * 0.80f,
            cy + cardH * 0.76f
        )
        haloPaint.style = Paint.Style.FILL
        haloPaint.color = withAlpha(
            if (selectedFraction > 0.4f) accentColor else Color.BLACK,
            (alpha * if (selectedFraction > 0.4f) 0.42f else 0.55f).toInt()
        )
        canvas.drawRoundRect(tempRect, corner, corner, haloPaint)

        iconPaint.color = strokeColor
        iconPaint.strokeWidth = dp(1.9f)
        canvas.drawRoundRect(tempRect, corner, corner, iconPaint)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun blendColors(base: Int, overlay: Int, ratio: Float): Int {
        val inv = 1f - ratio
        return Color.rgb(
            (Color.red(base) * inv + Color.red(overlay) * ratio).toInt().coerceIn(0, 255),
            (Color.green(base) * inv + Color.green(overlay) * ratio).toInt().coerceIn(0, 255),
            (Color.blue(base) * inv + Color.blue(overlay) * ratio).toInt().coerceIn(0, 255)
        )
    }

    private fun shiftColorBrighter(color: Int): Int = blendColors(color, Color.WHITE, 0.28f)

    private fun complementaryBrightColor(color: Int): Int {
        Color.colorToHSV(color, musicHsv)
        musicHsv[0] = (musicHsv[0] + 150f) % 360f
        musicHsv[1] = musicHsv[1].coerceIn(0.68f, 0.96f)
        musicHsv[2] = musicHsv[2].coerceIn(0.86f, 1f)
        return Color.HSVToColor(musicHsv)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
