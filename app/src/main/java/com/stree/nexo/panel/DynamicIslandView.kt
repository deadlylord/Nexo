package com.stree.nexo.panel

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import androidx.compose.ui.graphics.toArgb
import com.stree.nexo.data.PanelStyle
import com.stree.nexo.data.Prefs
import com.stree.nexo.ui.theme.ThemeVisualSpec
import com.stree.nexo.ui.theme.visualSpec
import kotlin.math.abs
import kotlin.math.sin

enum class IslandMode {
    HIDDEN,
    IDLE_PILL,
    COMPACT_MEDIA,
    EXPANDED_MEDIA,
    NOTIFICATION,
    EXPANDED_NOTIFICATION,
    EXPANDED_HUB,
    RINGER_MODE,
    CHARGING,
    BLUETOOTH,
    CALL,
    STOPWATCH,
    SILENT_TIMER,
    CLIPBOARD,
    SCREENSHOT
}

enum class IslandSatellite {
    NONE,
    MEDIA,
    STOPWATCH,
    SILENT_TIMER,
    CALL,
    NOTIFICATION
}

enum class IslandCalibrationMode {
    OFF,
    IDLE,
    COMPACT,
    EXPANDED
}

enum class IslandHubAction {
    SPOTLIGHT,
    FLASHLIGHT,
    SILENT,
    DO_NOT_DISTURB,
    SCREENSHOT,
    CLIPBOARD,
    STOPWATCH_TOGGLE,
    STOPWATCH_RESET
}

data class IslandPlaylistCard(
    val id: String,
    val title: String,
    val art: Bitmap? = null,
    val url: String? = null,
    val queueId: Long? = null,
    val shortcutPackage: String? = null,
    val shortcutId: String? = null,
    val artistQuery: String? = null,
    val packageName: String? = null
)

data class IslandDisplayState(
    val mode: IslandMode = IslandMode.HIDDEN,
    val title: String = "",
    val subtitle: String = "",
    val preview: String = "",
    val badge: String = "",
    val icon: Bitmap? = null,
    val accentColor: Int? = null,
    val secondaryAccentColor: Int? = null,
    val playing: Boolean = false,
    val shuffleActive: Boolean = false,
    val progressFraction: Float = 0f,
    val progressLeftText: String = "",
    val progressRightText: String = "",
    val mediaDurationMs: Long = 0L,
    val lyricsAvailable: Boolean = false,
    val lyricsOpen: Boolean = false,
    val lyricsPrimary: String = "",
    val lyricsSecondary: String = "",
    val lyricsPaging: Boolean = false,
    val lyricLineStartMs: Long = 0L,
    val lyricLineEndMs: Long = 0L,
    val lyricBasePositionMs: Long = 0L,
    val lyricPositionUpdatedAtMs: Long = 0L,
    val lyricPlaybackSpeed: Float = 1f,
    val lyricLineKey: String = "",
    val playlists: List<IslandPlaylistCard> = emptyList(),
    val showPlaylistStrip: Boolean = false,
    val batteryPercent: Int = 0,
    val ringerMode: Int = AudioManager.RINGER_MODE_NORMAL,
    val doNotDisturbOn: Boolean = false,
    val notificationActionLabels: List<String> = emptyList(),
    val satellite: IslandSatellite = IslandSatellite.NONE,
    val satelliteIcon: Bitmap? = null,
    val flashlightOn: Boolean = false,
    val silentOn: Boolean = false,
    val stopwatchRunning: Boolean = false,
    val stopwatchLabel: String = "00:00",
    val hideIdleVisual: Boolean = false,
    val calibrationGuide: Boolean = false
)

interface IslandInteractionListener {
    fun onTapMain(mode: IslandMode)
    fun onDoubleTap(mode: IslandMode)
    fun onLongPress(mode: IslandMode)
    fun onSwipeDown(mode: IslandMode)
    fun onSwipeUpDismiss()
    fun onSwipeHorizontalDismiss()
    fun onTapSatellite(satellite: IslandSatellite)
    fun onMediaPrev()
    fun onMediaPlayPause()
    fun onMediaNext()
    fun onMediaSeekTo(fraction: Float)
    fun onMediaShuffle()
    fun onMediaArtistRadio()
    fun onMediaOpenApp()
    fun onMediaLyrics()
    fun onMediaLyricsPage(delta: Int)
    fun onMediaOpenFloating()
    fun onMediaSwipeSkip(next: Boolean)
    fun onPlaylistCardTap(card: IslandPlaylistCard)
    fun onPlaylistAddTap()
    fun onNotificationOpenFloating()
    fun onNotificationQuickAction(index: Int)
    fun onHubAction(action: IslandHubAction)
    fun onOutsideTouch()
}

/**
 * Isla Dinámica OLED negra pura (#000000) fundida con la cámara perforada.
 * Respeta la zona segura del lente de la cámara en todos los modos (compactos
 * divididos izquierda/derecha y expandidos debajo de la cámara) para que el
 * hueco jamás tape el texto.
 */
class DynamicIslandView(context: Context) : View(context) {

    var listener: IslandInteractionListener? = null

    private var state: IslandDisplayState = IslandDisplayState()
    val mode: IslandMode get() = state.mode

    private var morphProgress = 1f
    private var pulsePhase = 0f
    private var eqPhase = 0f

    private var morphAnimator: ValueAnimator? = null
    private var loopAnimator: ValueAnimator? = null
    private var lyricTransitionAnimator: ValueAnimator? = null
    private var launchPulseAnimator: ValueAnimator? = null
    private var launchPulseScaleX = 1f
    private var launchPulseScaleY = 1f
    private var screenInteractive = true
    private var windowVisible = true

    // Preferencias cacheadas para no tocar SharedPreferences dentro de onDraw() a 60fps
    private var cachedThemeRevision: Int = Prefs.themeRevision
    private var cachedPanelStyle: PanelStyle = Prefs.panelStyle(context)
    private var cachedUseTheme: Boolean = Prefs.dynamicIslandUseTheme(context)
    private var cachedCameraGapDp: Int = Prefs.dynamicIslandCameraGap(context)
    private var cachedIdleHeightDp: Int = Prefs.dynamicIslandIdleHeight(context)
    private var cachedNotificationPill: Boolean = Prefs.islandNotificationPill(context)

    // Cache de ThemeVisualSpec y arreglos de color (invalidado solo cuando cambia estilo/revisión/tema custom)
    private var cachedVisualSpec: ThemeVisualSpec? = null
    private var cachedSpecStyle: PanelStyle? = null
    private var cachedCustomBgColor: Int = Prefs.cachedCustomBgColor
    private var cachedCustomAccentColor: Int = Prefs.cachedCustomAccentColor
    private var cachedCustomLight: Boolean = Prefs.cachedCustomLight
    private var cachedSpecPrimaryArgb: Int = 0
    private var cachedSpecSecondaryArgb: Int = 0
    private var cachedSpecSurfaceArgb: Int = 0
    private var cachedSheenColors: IntArray = IntArray(0)
    private var cachedBorderColors: IntArray = IntArray(0)
    private var cachedSpecGeneration: Int = 0

    // Estado de transición animada de letras
    private var prevLyricsPrimary: String = ""
    private var lastLyricLineKey: String = ""
    private var lyricTransitionProgress = 1f

    // Estado de desplazamiento horizontal de la tira de playlists
    private val playlistStripRect = RectF()
    private val playlistAddRect = RectF()
    private val playlistCardRectPool = Array(16) { RectF() }
    private var playlistVisibleCount = 0
    private val playlistVisibleCards = ArrayList<IslandPlaylistCard>(16)
    private var playlistScrollX = 0f
    private var playlistMaxScrollX = 0f
    private var isDraggingPlaylist = false
    private var playlistDidDrag = false
    private var playlistDragStartX = 0f
    private var playlistDragStartScrollX = 0f

    private val touchHandler = Handler(Looper.getMainLooper())
    private var downX = 0f
    private var downY = 0f
    private var gestureHandled = false
    private var movedEnough = false
    private var swipedUp = false
    private var swipedDown = false
    private var swipedLeft = false
    private var swipedRight = false
    private var swipedDismiss = false
    private var swipeTranslateX = 0f
    private var isSeeking = false
    private var seekPreviewFraction = 0f
    private var pendingSingleTap: Runnable? = null
    private var isSecondTap = false
    val isUserSeeking: Boolean get() = isSeeking

    private val longPressRunnable = Runnable {
        if (!gestureHandled && !movedEnough && !swipedUp && !swipedDown && !swipedLeft && !swipedRight && !swipedDismiss && !isSeeking && !isSecondTap && !isDraggingPlaylist) {
            gestureHandled = true
            cancelPendingSingleTap()
            animate().scaleX(1f).scaleY(1f).setDuration(90).start()
            listener?.onLongPress(state.mode)
        }
    }

    private fun cancelPendingSingleTap() {
        pendingSingleTap?.let { touchHandler.removeCallbacks(it) }
        pendingSingleTap = null
    }

    // Hit-boxes interactivos
    private val pillRect = RectF()
    private val satelliteRect = RectF()
    private val shuffleRect = RectF()
    private val prevRect = RectF()
    private val playRect = RectF()
    private val nextRect = RectF()
    private val radioRect = RectF()
    private val mediaHeaderRect = RectF()
    private val mediaFloatRect = RectF()
    private val lyricsToggleRect = RectF()
    private val lyricsPreviousRect = RectF()
    private val lyricsNextRect = RectF()
    private var lyricsLayoutText: String? = null
    private var lyricsLayoutWidth: Int = -1
    private var lyricsLayoutSize: Float = Float.NaN
    private var lyricsLayout: StaticLayout? = null
    private var prevLyricsLayoutText: String? = null
    private var prevLyricsLayoutWidth: Int = -1
    private var prevLyricsLayoutSize: Float = Float.NaN
    private var prevLyricsLayout: StaticLayout? = null
    private val seekBarRect = RectF()
    private val seekBarHitRect = RectF()
    private val notifFloatBtnRect = RectF()
    private val notifDismissBtnRect = RectF()
    private val notifActionRects = Array(2) { RectF() }
    private var notifPreviewLayoutText: String? = null
    private var notifPreviewLayoutWidth: Int = -1
    private var notifPreviewLayoutSize: Float = Float.NaN
    private var notifPreviewLayout: StaticLayout? = null
    private val hubTileRects = Array(6) { RectF() }
    private var backgroundAlpha = 255
    private var textScale = 1f
    private val hubStopwatchToggleRect = RectF()
    private val hubStopwatchResetRect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 56, 189, 248)
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 224, 228, 238)
        typeface = Typeface.DEFAULT
    }
    private val notifPreviewPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(232, 238, 242, 248)
        typeface = Typeface.DEFAULT
    }
    private val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val lyricPrimaryPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val lyricOutgoingPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val playlistBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(44, 255, 255, 255)
        style = Paint.Style.STROKE
    }
    private val playlistTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val waveLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val borderInsetRect = RectF()
    private val tempRect = RectF()

    private val clipPath = Path()
    private val glyphPath = Path()
    private val wavePath = Path()
    private val iconRect = RectF()

    // Cache de gradientes y arreglos reutilizables para evitar asignaciones por frame en onDraw()
    private val shaderMatrix = Matrix()
    private val capsuleSheenShaders = arrayOfNulls<LinearGradient>(2)
    private val capsuleSheenSpecGen = IntArray(2) { -1 }
    private val capsuleSheenHeight = FloatArray(2) { Float.NaN }
    private val capsuleSheenLeft = FloatArray(2) { Float.NaN }
    private val capsuleSheenTop = FloatArray(2) { Float.NaN }

    private val capsuleBorderShaders = arrayOfNulls<LinearGradient>(2)
    private val capsuleBorderSpecGen = IntArray(2) { -1 }
    private val capsuleBorderWidth = FloatArray(2) { Float.NaN }
    private val capsuleBorderHeight = FloatArray(2) { Float.NaN }
    private val capsuleBorderLeft = FloatArray(2) { Float.NaN }
    private val capsuleBorderTop = FloatArray(2) { Float.NaN }

    private val seekBarGradColors = IntArray(2)
    private var seekBarShader: LinearGradient? = null
    private var seekBarPrimaryColor: Int = 0
    private var seekBarSecondaryColor: Int = 0
    private var seekBarLastLeft: Float = Float.NaN
    private var seekBarLastY: Float = Float.NaN
    private var seekBarLastW: Float = Float.NaN

    private val playlistBgShaders = arrayOfNulls<LinearGradient>(PLAYLIST_GRADIENTS.size)
    private var playlistBgShaderW: Float = Float.NaN
    private var playlistBgShaderH: Float = Float.NaN

    private var playlistScrimShader: LinearGradient? = null
    private var playlistScrimTop: Float = Float.NaN
    private var playlistScrimBottom: Float = Float.NaN

    private val karaokeColors = IntArray(4)
    private val karaokeStops = FloatArray(4)
    private val karaokeShaders = arrayOfNulls<LinearGradient>(2)
    private val karaokeCacheLeft = FloatArray(2) { Float.NaN }
    private val karaokeCacheWidth = FloatArray(2) { Float.NaN }
    private val karaokeCacheP0 = FloatArray(2) { Float.NaN }
    private val karaokeCacheP1 = FloatArray(2) { Float.NaN }
    private val karaokeCacheSung = IntArray(2)
    private val karaokeCacheUnsung = IntArray(2)

    init {
        refreshPrefs()
        ensureThemeVisualSpec()
    }

    private fun cameraTopSafeDp(useCached: Boolean = false): Int {
        val gap = if (useCached) cachedCameraGapDp else Prefs.dynamicIslandCameraGap(context)
        if (gap <= 0) return 8
        val idleH = if (useCached) cachedIdleHeightDp else Prefs.dynamicIslandIdleHeight(context)
        return (idleH + 4).coerceIn(22, 46)
    }

    private fun hasSatellite(targetMode: IslandMode = state.mode, sat: IslandSatellite = state.satellite): Boolean =
        sat != IslandSatellite.NONE && (
            targetMode == IslandMode.COMPACT_MEDIA ||
                targetMode == IslandMode.CALL ||
                targetMode == IslandMode.STOPWATCH ||
                targetMode == IslandMode.SILENT_TIMER
            )

    private fun statusBarHeightDp(): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId <= 0) return 32
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        return (context.resources.getDimensionPixelSize(resId) / density).toInt().coerceIn(24, 54)
    }

    fun desiredWidthDp(
        targetMode: IslandMode = state.mode,
        sat: IslandSatellite = state.satellite,
        hideIdleVisual: Boolean = state.hideIdleVisual,
        calibrationGuide: Boolean = state.calibrationGuide,
        aboveStatusBar: Boolean = true
    ): Int {
        val camGap = Prefs.dynamicIslandCameraGap(context)
        val idleW = Prefs.dynamicIslandIdleWidth(context)
        val expW = Prefs.dynamicIslandExpandedWidth(context)
        val base = when (targetMode) {
            IslandMode.HIDDEN -> 1
            IslandMode.IDLE_PILL -> if (hideIdleVisual && !calibrationGuide) {
                idleW.coerceAtLeast(if (aboveStatusBar) 40 else 54)
            } else {
                idleW
            }
            IslandMode.COMPACT_MEDIA -> (camGap + 124).coerceIn(148, 252)
            IslandMode.RINGER_MODE -> (camGap + 168).coerceIn(184, 276)
            IslandMode.CHARGING -> (camGap + 148).coerceIn(170, 260)
            IslandMode.STOPWATCH -> (camGap + 150).coerceIn(170, 260)
            IslandMode.SILENT_TIMER -> (camGap + 156).coerceIn(174, 266)
            IslandMode.CALL -> (camGap + 158).coerceIn(176, 268)
            IslandMode.BLUETOOTH -> (expW * 0.78f).toInt().coerceIn(220, 310)
            IslandMode.CLIPBOARD -> (expW * 0.74f).toInt().coerceIn(210, 300)
            IslandMode.SCREENSHOT -> (expW * 0.76f).toInt().coerceIn(216, 304)
            IslandMode.NOTIFICATION -> if (Prefs.islandNotificationPill(context) && !calibrationGuide) {
                (expW * 0.80f).toInt().coerceIn(220, 310)
            } else {
                (expW * 0.92f).toInt().coerceIn(256, 360)
            }
            IslandMode.EXPANDED_MEDIA -> expW
            IslandMode.EXPANDED_NOTIFICATION -> expW
            IslandMode.EXPANDED_HUB -> expW
        }
        return if (hasSatellite(targetMode, sat)) base + 44 else base
    }

    fun desiredHeightDp(
        targetMode: IslandMode = state.mode,
        hideIdleVisual: Boolean = state.hideIdleVisual,
        calibrationGuide: Boolean = state.calibrationGuide,
        aboveStatusBar: Boolean = true,
        lyricsAvailable: Boolean = state.lyricsAvailable,
        lyricsOpen: Boolean = state.lyricsOpen,
        showPlaylistStrip: Boolean = state.showPlaylistStrip,
        hasPlaylists: Boolean = state.playlists.isNotEmpty()
    ): Int {
        val idleH = Prefs.dynamicIslandIdleHeight(context)
        val topSafe = cameraTopSafeDp()
        val compactH = Prefs.dynamicIslandCompactHeight(context).coerceAtLeast(idleH)
        val expH = Prefs.dynamicIslandExpandedHeight(context)
        return when (targetMode) {
            IslandMode.HIDDEN -> 1
            IslandMode.IDLE_PILL -> if (hideIdleVisual && !calibrationGuide) {
                if (aboveStatusBar) {
                    idleH.coerceAtLeast(34)
                } else {
                    val reachBelowBar = statusBarHeightDp() - Prefs.dynamicIslandTopOffset(context) + 12
                    maxOf(idleH, reachBelowBar).coerceIn(36, 56)
                }
            } else {
                idleH
            }
            IslandMode.COMPACT_MEDIA,
            IslandMode.RINGER_MODE,
            IslandMode.CHARGING,
            IslandMode.STOPWATCH,
            IslandMode.SILENT_TIMER,
            IslandMode.CALL -> compactH
            IslandMode.BLUETOOTH,
            IslandMode.CLIPBOARD,
            IslandMode.SCREENSHOT -> topSafe + 40
            IslandMode.NOTIFICATION -> topSafe + if (Prefs.islandNotificationPill(context) && !calibrationGuide) 48 else 54
            IslandMode.EXPANDED_NOTIFICATION -> topSafe + maxOf(expH + 20, 162)
            IslandMode.EXPANDED_HUB -> topSafe + (expH - 12).coerceAtLeast(116)
            IslandMode.EXPANDED_MEDIA -> topSafe + expH + mediaFooterHeightDp(
                lyricsAvailable = lyricsAvailable,
                lyricsOpen = lyricsOpen,
                showPlaylistStrip = showPlaylistStrip,
                hasPlaylists = hasPlaylists
            )
        }
    }

    private fun mediaFooterHeightDp(
        lyricsAvailable: Boolean,
        lyricsOpen: Boolean,
        showPlaylistStrip: Boolean,
        hasPlaylists: Boolean
    ): Int {
        if (lyricsAvailable && lyricsOpen) return 112
        val lyricsChipH = if (lyricsAvailable) 32 else 0
        val playlistH = when {
            !showPlaylistStrip -> 0
            hasPlaylists -> 70
            else -> 36
        }
        return lyricsChipH + playlistH
    }

    fun refreshPrefs() {
        backgroundAlpha = Prefs.dynamicIslandOpacity(context) * 255 / 100
        textScale = Prefs.dynamicIslandTextScale(context) / 100f
        cachedThemeRevision = Prefs.themeRevision
        cachedPanelStyle = Prefs.panelStyle(context)
        cachedUseTheme = Prefs.dynamicIslandUseTheme(context)
        cachedCameraGapDp = Prefs.dynamicIslandCameraGap(context)
        cachedIdleHeightDp = Prefs.dynamicIslandIdleHeight(context)
        cachedNotificationPill = Prefs.islandNotificationPill(context)
        if (cachedPanelStyle == PanelStyle.CUSTOM) {
            val bg = Prefs.customThemeBgColor(context)
            val accent = Prefs.customThemeAccentColor(context)
            val light = Prefs.customThemeLight(context)
            if (bg != cachedCustomBgColor || accent != cachedCustomAccentColor || light != cachedCustomLight) {
                cachedCustomBgColor = bg
                cachedCustomAccentColor = accent
                cachedCustomLight = light
                cachedVisualSpec = null
            }
        }
    }

    private fun ensureThemeVisualSpec(): ThemeVisualSpec {
        val rev = Prefs.themeRevision
        if (cachedThemeRevision != rev) {
            cachedThemeRevision = rev
            cachedPanelStyle = Prefs.panelStyle(context)
            cachedUseTheme = Prefs.dynamicIslandUseTheme(context)
            if (cachedPanelStyle == PanelStyle.CUSTOM) {
                cachedCustomBgColor = Prefs.customThemeBgColor(context)
                cachedCustomAccentColor = Prefs.customThemeAccentColor(context)
                cachedCustomLight = Prefs.customThemeLight(context)
            }
            cachedVisualSpec = null
        }
        val style = cachedPanelStyle
        val customChanged = style == PanelStyle.CUSTOM && (
            cachedCustomBgColor != Prefs.cachedCustomBgColor ||
                cachedCustomAccentColor != Prefs.cachedCustomAccentColor ||
                cachedCustomLight != Prefs.cachedCustomLight
            )
        val existing = cachedVisualSpec
        if (existing != null && cachedSpecStyle == style && !customChanged) {
            return existing
        }
        val spec = style.visualSpec(context, light = false)
        cachedVisualSpec = spec
        cachedSpecStyle = style
        if (style == PanelStyle.CUSTOM) {
            cachedCustomBgColor = Prefs.cachedCustomBgColor
            cachedCustomAccentColor = Prefs.cachedCustomAccentColor
            cachedCustomLight = Prefs.cachedCustomLight
        }
        cachedSpecPrimaryArgb = spec.primary.toArgb()
        cachedSpecSecondaryArgb = spec.secondary.toArgb()
        cachedSpecSurfaceArgb = spec.surface.toArgb()
        cachedSheenColors = IntArray(spec.sheenColors.size) { i -> spec.sheenColors[i].toArgb() }
        cachedBorderColors = IntArray(spec.borderColors.size) { i -> spec.borderColors[i].toArgb() }
        cachedSpecGeneration++
        return spec
    }

    fun setScreenInteractive(interactive: Boolean) {
        if (screenInteractive == interactive) return
        screenInteractive = interactive
        if (!interactive) {
            stopLoopAnimation()
        } else {
            syncLoopAnimation()
            invalidate()
        }
    }

    fun render(newState: IslandDisplayState) {
        refreshPrefs()
        val prevState = state
        val modeChanged = prevState.mode != newState.mode || prevState.satellite != newState.satellite
        if (modeChanged) {
            isSeeking = false
            isDraggingPlaylist = false
            playlistDidDrag = false
            playlistScrollX = 0f
            movedEnough = false
            swipedDismiss = false
            swipeTranslateX = 0f
            alpha = 1f
        }
        if (prevState.lyricsAvailable != newState.lyricsAvailable) {
            importantForAccessibility = if (newState.lyricsAvailable) {
                IMPORTANT_FOR_ACCESSIBILITY_YES
            } else {
                IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
        }

        // Detectar cambio de línea o página de letra para animar salida/entrada suavemente
        if (newState.mode == IslandMode.EXPANDED_MEDIA && newState.lyricsOpen) {
            val newKey = newState.lyricLineKey.ifEmpty { newState.lyricsPrimary }
            if (prevState.lyricsOpen && lastLyricLineKey.isNotEmpty() && newKey != lastLyricLineKey && prevState.lyricsPrimary.isNotBlank()) {
                prevLyricsPrimary = prevState.lyricsPrimary
                lyricTransitionAnimator?.cancel()
                lyricTransitionProgress = 0f
                lyricTransitionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 300L
                    interpolator = DecelerateInterpolator(1.6f)
                    addUpdateListener {
                        lyricTransitionProgress = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
            lastLyricLineKey = newKey
        } else {
            lyricTransitionAnimator?.cancel()
            prevLyricsPrimary = ""
            lastLyricLineKey = ""
            lyricTransitionProgress = 1f
        }

        state = newState

        if (modeChanged) {
            morphAnimator?.cancel()
            morphAnimator = ValueAnimator.ofFloat(0.78f, 1f).apply {
                duration = when (newState.mode) {
                    IslandMode.EXPANDED_MEDIA,
                    IslandMode.EXPANDED_NOTIFICATION,
                    IslandMode.EXPANDED_HUB -> 260L
                    else -> 210L
                }
                interpolator = OvershootInterpolator(0.7f)
                addUpdateListener {
                    morphProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            morphProgress = 1f
        }

        syncLoopAnimation()
        invalidate()
    }

    private fun needsLoopAnimation(s: IslandDisplayState = state): Boolean =
        s.mode == IslandMode.CHARGING ||
            s.mode == IslandMode.CALL ||
            ((s.mode == IslandMode.COMPACT_MEDIA || s.mode == IslandMode.EXPANDED_MEDIA) && s.playing)

    private fun syncLoopAnimation() {
        if (screenInteractive && windowVisible && needsLoopAnimation()) {
            startLoopAnimation()
        } else {
            stopLoopAnimation()
        }
    }

    /** Pulso elástico breve sobre la isla al lanzar Spotlight desde ella. */
    fun triggerLaunchPulse() {
        if (state.mode == IslandMode.HIDDEN) return
        launchPulseAnimator?.cancel()
        launchPulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = DecelerateInterpolator(1.3f)
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                val bump = sin(p * Math.PI).toFloat()
                launchPulseScaleX = 1f + 0.10f * bump
                launchPulseScaleY = 1f + 0.16f * bump
                invalidate()
            }
            start()
        }
    }

    fun hideImmediate() {
        state = IslandDisplayState(mode = IslandMode.HIDDEN)
        isSeeking = false
        isDraggingPlaylist = false
        playlistDidDrag = false
        movedEnough = false
        swipedDismiss = false
        swipeTranslateX = 0f
        alpha = 1f
        touchHandler.removeCallbacks(longPressRunnable)
        stopLoopAnimation()
        morphAnimator?.cancel()
        lyricTransitionAnimator?.cancel()
        launchPulseAnimator?.cancel()
        launchPulseScaleX = 1f
        launchPulseScaleY = 1f
        invalidate()
    }

    private fun startLoopAnimation() {
        if (loopAnimator?.isRunning == true) return
        loopAnimator?.cancel()
        loopAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1350L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val v = it.animatedValue as Float
                pulsePhase = v
                eqPhase = v * (Math.PI * 2.0).toFloat()
                invalidate()
            }
            start()
        }
    }

    private fun stopLoopAnimation() {
        loopAnimator?.cancel()
        loopAnimator = null
        pulsePhase = 0f
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == View.VISIBLE
        syncLoopAnimation()
    }

    override fun onDetachedFromWindow() {
        touchHandler.removeCallbacksAndMessages(null)
        morphAnimator?.cancel()
        lyricTransitionAnimator?.cancel()
        launchPulseAnimator?.cancel()
        stopLoopAnimation()
        super.onDetachedFromWindow()
    }

    private fun computeSeekFraction(x: Float): Float {
        val span = seekBarRect.width()
        if (span <= 1f) return state.progressFraction.coerceIn(0f, 1f)
        return ((x - seekBarRect.left) / span).coerceIn(0f, 1f)
    }

    private fun supportsDoubleTap(mode: IslandMode): Boolean =
        mode != IslandMode.EXPANDED_MEDIA &&
            mode != IslandMode.EXPANDED_HUB &&
            mode != IslandMode.EXPANDED_NOTIFICATION &&
            mode != IslandMode.HIDDEN

    private fun supportsHorizontalDismiss(mode: IslandMode = state.mode): Boolean =
        mode == IslandMode.NOTIFICATION ||
            mode == IslandMode.EXPANDED_NOTIFICATION ||
            mode == IslandMode.CLIPBOARD ||
            mode == IslandMode.SCREENSHOT ||
            mode == IslandMode.BLUETOOTH

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (state.mode == IslandMode.HIDDEN) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                gestureHandled = false
                movedEnough = false
                swipedUp = false
                swipedDown = false
                swipedLeft = false
                swipedRight = false
                swipedDismiss = false
                swipeTranslateX = 0f
                alpha = 1f
                isSeeking = state.mode == IslandMode.EXPANDED_MEDIA &&
                    state.mediaDurationMs > 0L &&
                    seekBarHitRect.contains(event.x, event.y)
                if (isSeeking) {
                    cancelPendingSingleTap()
                    isSecondTap = false
                    seekPreviewFraction = computeSeekFraction(event.x)
                    touchHandler.removeCallbacks(longPressRunnable)
                    invalidate()
                    return true
                }
                isDraggingPlaylist = state.mode == IslandMode.EXPANDED_MEDIA &&
                    state.showPlaylistStrip &&
                    !state.lyricsOpen &&
                    state.playlists.isNotEmpty() &&
                    playlistStripRect.contains(event.x, event.y)
                playlistDidDrag = false
                if (isDraggingPlaylist) {
                    playlistDragStartX = event.x
                    playlistDragStartScrollX = playlistScrollX
                    cancelPendingSingleTap()
                    isSecondTap = false
                    touchHandler.removeCallbacks(longPressRunnable)
                    return true
                }
                if (pendingSingleTap != null && supportsDoubleTap(state.mode)) {
                    cancelPendingSingleTap()
                    isSecondTap = true
                    touchHandler.removeCallbacks(longPressRunnable)
                } else {
                    isSecondTap = false
                    touchHandler.removeCallbacks(longPressRunnable)
                    touchHandler.postDelayed(longPressRunnable, 380L)
                }
                if (!(state.mode == IslandMode.IDLE_PILL && state.hideIdleVisual && !state.calibrationGuide)) {
                    animate().scaleX(0.975f).scaleY(0.975f).setDuration(75).start()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isSeeking) {
                    seekPreviewFraction = computeSeekFraction(event.x)
                    invalidate()
                    return true
                }
                if (isDraggingPlaylist) {
                    val dxStrip = event.x - playlistDragStartX
                    if (abs(dxStrip) > dp(6f) && playlistMaxScrollX > 0f) {
                        playlistDidDrag = true
                        playlistScrollX = (playlistDragStartScrollX - dxStrip).coerceIn(0f, playlistMaxScrollX)
                        invalidate()
                    }
                    return true
                }
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) > dp(12f) || abs(dy) > dp(12f)) {
                    touchHandler.removeCallbacks(longPressRunnable)
                    cancelPendingSingleTap()
                    isSecondTap = false
                }
                if (abs(dx) > dp(14f) || abs(dy) > dp(14f)) {
                    movedEnough = true
                }
                if (supportsHorizontalDismiss(state.mode)) {
                    if (abs(dx) > dp(8f) && abs(dx) > abs(dy)) {
                        swipeTranslateX = dx.coerceIn(-dp(96f), dp(96f))
                        alpha = (1f - (abs(swipeTranslateX) / dp(130f)).coerceIn(0f, 0.55f))
                        invalidate()
                    }
                    if (abs(dx) > dp(24f) && abs(dx) > abs(dy) * 1.15f) {
                        swipedDismiss = true
                        touchHandler.removeCallbacks(longPressRunnable)
                        cancelPendingSingleTap()
                        isSecondTap = false
                    }
                }
                if (dy < -dp(18f) && abs(dy) > abs(dx)) swipedUp = true
                if (dy > dp(18f) && abs(dy) > abs(dx)) swipedDown = true
                if (state.mode == IslandMode.COMPACT_MEDIA && abs(dx) > dp(24f) && abs(dx) > abs(dy) * 1.25f) {
                    if (dx < 0f) swipedLeft = true else swipedRight = true
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                touchHandler.removeCallbacks(longPressRunnable)
                animate().scaleX(1f).scaleY(1f).setDuration(105).start()
                val finalDx = event.x - downX
                val finalDy = event.y - downY
                val hadHorizontalOffset = swipeTranslateX != 0f
                swipeTranslateX = 0f
                alpha = 1f
                if (hadHorizontalOffset) invalidate()
                if (isSeeking) {
                    val target = computeSeekFraction(event.x)
                    isSeeking = false
                    seekPreviewFraction = target
                    state = state.copy(progressFraction = target)
                    invalidate()
                    listener?.onMediaSeekTo(target)
                    return true
                }
                if (isDraggingPlaylist) {
                    val dragged = playlistDidDrag
                    isDraggingPlaylist = false
                    playlistDidDrag = false
                    if (dragged) return true
                    handleTap(event.x, event.y)
                    return true
                }
                if (gestureHandled) {
                    isSecondTap = false
                    return true
                }
                if (supportsHorizontalDismiss(state.mode) &&
                    (swipedDismiss || (abs(finalDx) > dp(34f) && abs(finalDx) > abs(finalDy) * 1.1f))
                ) {
                    isSecondTap = false
                    swipedDismiss = false
                    listener?.onSwipeHorizontalDismiss()
                    return true
                }
                if (swipedUp) {
                    isSecondTap = false
                    listener?.onSwipeUpDismiss()
                    return true
                }
                if (swipedDown) {
                    isSecondTap = false
                    listener?.onSwipeDown(state.mode)
                    return true
                }
                if (swipedLeft || swipedRight) {
                    isSecondTap = false
                    listener?.onMediaSwipeSkip(next = swipedLeft)
                    return true
                }
                if (movedEnough || abs(finalDx) > dp(14f) || abs(finalDy) > dp(14f)) {
                    isSecondTap = false
                    return true
                }
                if (isSecondTap) {
                    isSecondTap = false
                    listener?.onDoubleTap(state.mode)
                    return true
                }
                val tapX = event.x
                val tapY = event.y
                if (supportsDoubleTap(state.mode) && !(hasSatellite() && satelliteRect.contains(tapX, tapY))) {
                    val action = Runnable {
                        pendingSingleTap = null
                        handleTap(tapX, tapY)
                    }
                    pendingSingleTap = action
                    touchHandler.postDelayed(action, 240L)
                } else {
                    handleTap(tapX, tapY)
                }
                return true
            }
            MotionEvent.ACTION_OUTSIDE -> {
                cancelPendingSingleTap()
                isSecondTap = false
                isDraggingPlaylist = false
                playlistDidDrag = false
                movedEnough = false
                swipedDismiss = false
                swipeTranslateX = 0f
                alpha = 1f
                listener?.onOutsideTouch()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                touchHandler.removeCallbacks(longPressRunnable)
                cancelPendingSingleTap()
                isSecondTap = false
                isSeeking = false
                isDraggingPlaylist = false
                playlistDidDrag = false
                movedEnough = false
                swipedDismiss = false
                swipeTranslateX = 0f
                alpha = 1f
                animate().scaleX(1f).scaleY(1f).setDuration(105).start()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (!state.lyricsAvailable) return
        info.contentDescription = listOf(state.title, state.subtitle, state.lyricsPrimary, state.lyricsSecondary)
            .filter(String::isNotBlank).joinToString("\n")
        val toggle = if (state.lyricsOpen) {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
        } else {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND
        }
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            toggle.id, if (state.lyricsOpen) "Ocultar letra" else "Buscar letra en LRCLIB"
        ))
        if (state.lyricsPaging) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id, "Versos anteriores"
            ))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id, "Versos siguientes"
            ))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val target = listener
        if (target != null && state.lyricsAvailable) {
            when {
                action == AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND.id && !state.lyricsOpen ->
                    target.onMediaLyrics()
                action == AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE.id && state.lyricsOpen ->
                    target.onMediaLyrics()
                action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id && state.lyricsPaging ->
                    target.onMediaLyricsPage(-1)
                action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id && state.lyricsPaging ->
                    target.onMediaLyricsPage(1)
                else -> return super.performAccessibilityAction(action, arguments)
            }
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    private fun handleTap(x: Float, y: Float) {
        if (hasSatellite() && satelliteRect.contains(x, y)) {
            listener?.onTapSatellite(state.satellite)
            return
        }
        when (state.mode) {
            IslandMode.EXPANDED_MEDIA -> {
                if (state.showPlaylistStrip && !state.lyricsOpen) {
                    if (!playlistAddRect.isEmpty && playlistAddRect.contains(x, y)) {
                        listener?.onPlaylistAddTap()
                        return
                    }
                    if (playlistStripRect.contains(x, y)) {
                        for (i in 0 until playlistVisibleCount) {
                            if (playlistCardRectPool[i].contains(x, y)) {
                                listener?.onPlaylistCardTap(playlistVisibleCards[i])
                                return
                            }
                        }
                    }
                }
                when {
                    state.lyricsAvailable && lyricsToggleRect.contains(x, y) -> listener?.onMediaLyrics()
                    state.lyricsPaging && lyricsPreviousRect.contains(x, y) -> listener?.onMediaLyricsPage(-1)
                    state.lyricsPaging && lyricsNextRect.contains(x, y) -> listener?.onMediaLyricsPage(1)
                    mediaFloatRect.contains(x, y) -> listener?.onMediaOpenFloating()
                    shuffleRect.contains(x, y) -> listener?.onMediaShuffle()
                    prevRect.contains(x, y) -> listener?.onMediaPrev()
                    playRect.contains(x, y) -> listener?.onMediaPlayPause()
                    nextRect.contains(x, y) -> listener?.onMediaNext()
                    radioRect.contains(x, y) -> listener?.onMediaArtistRadio()
                    mediaHeaderRect.contains(x, y) -> listener?.onMediaOpenApp()
                    else -> listener?.onTapMain(state.mode)
                }
            }
            IslandMode.EXPANDED_NOTIFICATION -> when {
                notifDismissBtnRect.contains(x, y) -> listener?.onSwipeHorizontalDismiss()
                notifFloatBtnRect.contains(x, y) -> listener?.onNotificationOpenFloating()
                state.notificationActionLabels.isNotEmpty() && notifActionRects[0].contains(x, y) ->
                    listener?.onNotificationQuickAction(0)
                state.notificationActionLabels.size > 1 && notifActionRects[1].contains(x, y) ->
                    listener?.onNotificationQuickAction(1)
                else -> listener?.onNotificationOpenFloating()
            }
            IslandMode.EXPANDED_HUB -> {
                for (i in HUB_ACTIONS.indices) {
                    if (hubTileRects[i].contains(x, y)) {
                        listener?.onHubAction(HUB_ACTIONS[i])
                        return
                    }
                }
                when {
                    hubStopwatchToggleRect.contains(x, y) -> listener?.onHubAction(IslandHubAction.STOPWATCH_TOGGLE)
                    hubStopwatchResetRect.contains(x, y) -> listener?.onHubAction(IslandHubAction.STOPWATCH_RESET)
                    else -> listener?.onTapMain(state.mode)
                }
            }
            else -> listener?.onTapMain(state.mode)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (state.mode == IslandMode.HIDDEN || width <= 2 || height <= 2) return

        // En reposo oculto detrás de la cámara: imperceptible (alpha 1/255) para que InputDispatcher
        // siga entregando toques sobre la cámara en TODAS las apps sin mostrar ninguna barra negra extra.
        if (state.mode == IslandMode.IDLE_PILL && state.hideIdleVisual && !state.calibrationGuide) {
            pillRect.set(0f, 0f, width.toFloat(), height.toFloat())
            satelliteRect.setEmpty()
            bgPaint.color = Color.argb(1, 0, 0, 0)
            canvas.drawRoundRect(pillRect, pillRect.height() / 2f, pillRect.height() / 2f, bgPaint)
            return
        }

        val spec = ensureThemeVisualSpec()
        val panelStyle = cachedPanelStyle
        val useTheme = cachedUseTheme && state.mode != IslandMode.IDLE_PILL
        val primaryArgb = cachedSpecPrimaryArgb
        val secondaryArgb = cachedSpecSecondaryArgb
        val accentArgb = state.accentColor ?: primaryArgb
        val secondaryAccentArgb = state.secondaryAccentColor ?: secondaryArgb

        val showSat = hasSatellite()
        val satDiameter = dp(36f).coerceAtMost(height.toFloat())
        val satGap = dp(8f)

        val scale = morphProgress.coerceIn(0.72f, 1.03f)
        val fullMainW = if (showSat) (width - satDiameter - satGap).coerceAtLeast(dp(64f)) else width.toFloat()
        val drawW = (fullMainW * scale * launchPulseScaleX).coerceAtMost(fullMainW)
        val drawH = (height * (0.86f + 0.14f * scale) * launchPulseScaleY).coerceAtMost(height.toFloat())

        val totalRowW = if (showSat) drawW + satGap + satDiameter else drawW
        val dragOffsetX = if (supportsHorizontalDismiss(state.mode)) swipeTranslateX * 0.34f else 0f
        val startX = (width - totalRowW) / 2f + dragOffsetX
        val top = 0f

        pillRect.set(startX, top, startX + drawW, top + drawH)
        val cornerRadius = when (state.mode) {
            IslandMode.EXPANDED_MEDIA,
            IslandMode.EXPANDED_NOTIFICATION,
            IslandMode.EXPANDED_HUB -> dp(30f)
            IslandMode.NOTIFICATION,
            IslandMode.BLUETOOTH,
            IslandMode.CLIPBOARD,
            IslandMode.SCREENSHOT -> dp(24f)
            else -> drawH / 2f
        }

        // Cápsula principal: Negro OLED puro (#000000) en IDLE_PILL o cuando el tema está desactivado;
        // con tema activo usa la paleta, brillo líquido y borde especular del PanelStyle elegido.
        if (useTheme) {
            drawThemedCapsule(canvas, pillRect, cornerRadius, isOval = false, spec = spec, style = panelStyle)
        } else {
            bgPaint.color = if (state.calibrationGuide && state.mode == IslandMode.IDLE_PILL && state.hideIdleVisual) {
                Color.argb(170, 0, 0, 0)
            } else {
                Color.argb(backgroundAlpha, 0, 0, 0)
            }
            canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, bgPaint)
        }

        // Burbuja satélite independiente (modo burbuja dividida estilo iPhone)
        if (showSat) {
            val satLeft = pillRect.right + satGap
            val satTop = pillRect.centerY() - satDiameter / 2f
            satelliteRect.set(satLeft, satTop, satLeft + satDiameter, satTop + satDiameter)
            if (useTheme) {
                drawThemedCapsule(canvas, satelliteRect, satDiameter / 2f, isOval = true, spec = spec, style = panelStyle)
            } else {
                bgPaint.color = Color.argb(backgroundAlpha, 0, 0, 0)
                canvas.drawOval(satelliteRect, bgPaint)
            }
            drawSatelliteContent(canvas, accentArgb, secondaryAccentArgb)
        } else {
            satelliteRect.setEmpty()
        }

        val camHalfPx = dp(cachedCameraGapDp.toFloat()) / 2f
        val topSafePx = dp(cameraTopSafeDp(useCached = true).toFloat())

        when (state.mode) {
            IslandMode.IDLE_PILL -> Unit
            IslandMode.COMPACT_MEDIA -> drawCompactMedia(canvas, accentArgb, secondaryAccentArgb, camHalfPx)
            IslandMode.RINGER_MODE -> drawRingerMode(canvas, primaryArgb, camHalfPx)
            IslandMode.CHARGING -> drawCharging(canvas, camHalfPx)
            IslandMode.CALL -> drawCall(canvas, camHalfPx)
            IslandMode.STOPWATCH -> drawStopwatch(canvas, camHalfPx)
            IslandMode.SILENT_TIMER -> drawSilentTimer(canvas, primaryArgb, camHalfPx)
            IslandMode.BLUETOOTH -> drawBluetooth(canvas, topSafePx)
            IslandMode.CLIPBOARD -> drawActionAlert(canvas, primaryArgb, topSafePx, isScreenshot = false)
            IslandMode.SCREENSHOT -> drawActionAlert(canvas, secondaryArgb, topSafePx, isScreenshot = true)
            IslandMode.NOTIFICATION -> drawCompactNotification(canvas, accentArgb, topSafePx)
            IslandMode.EXPANDED_MEDIA -> drawExpandedMedia(canvas, accentArgb, secondaryAccentArgb, topSafePx)
            IslandMode.EXPANDED_NOTIFICATION -> drawExpandedNotification(canvas, primaryArgb, accentArgb, topSafePx)
            IslandMode.EXPANDED_HUB -> drawExpandedHub(canvas, primaryArgb, secondaryArgb, topSafePx)
            IslandMode.HIDDEN -> Unit
        }

        // Aro guía azul translúcido durante calibración en Ajustes para alinear exactamente sobre la cámara física
        if (state.calibrationGuide) {
            guidePaint.strokeWidth = dp(1.4f)
            val camR = (camHalfPx * 0.68f).coerceIn(dp(6f), dp(18f))
            val camCy = dp(cachedIdleHeightDp.toFloat()) / 2f
            canvas.drawCircle(pillRect.centerX(), camCy, camR, guidePaint)
            canvas.drawLine(pillRect.centerX() - dp(4f), camCy, pillRect.centerX() + dp(4f), camCy, guidePaint)
            canvas.drawLine(pillRect.centerX(), camCy - dp(4f), pillRect.centerX(), camCy + dp(4f), guidePaint)
            canvas.drawRoundRect(
                pillRect.left + dp(1f),
                pillRect.top + dp(1f),
                pillRect.right - dp(1f),
                pillRect.bottom - dp(1f),
                cornerRadius,
                cornerRadius,
                guidePaint
            )
        }
    }

    private fun drawSatelliteContent(canvas: Canvas, primaryArgb: Int, secondaryArgb: Int) {
        val cx = satelliteRect.centerX()
        val cy = satelliteRect.centerY()
        when (state.satellite) {
            IslandSatellite.MEDIA -> {
                val bmp = state.satelliteIcon
                if (bmp != null) {
                    drawCircularBitmap(canvas, bmp, cx, cy, dp(12f))
                } else {
                    drawEqualizer(canvas, cx - dp(6.5f), cy, primaryArgb, secondaryArgb, playing = true)
                }
            }
            IslandSatellite.STOPWATCH -> drawClockGlyph(canvas, cx, cy, dp(7.5f), COLOR_AMBER)
            IslandSatellite.SILENT_TIMER -> drawBellOffGlyph(canvas, cx, cy, dp(7.2f), primaryArgb)
            IslandSatellite.CALL -> drawPhoneGlyph(canvas, cx, cy, dp(7.5f), COLOR_GREEN)
            IslandSatellite.NOTIFICATION -> {
                val bmp = state.satelliteIcon
                if (bmp != null) drawCircularBitmap(canvas, bmp, cx, cy, dp(12f))
                else drawFloatingWindowGlyph(canvas, cx, cy, dp(7f), primaryArgb)
            }
            IslandSatellite.NONE -> Unit
        }
    }

    // ---- Modos compactos de 1 fila con zona central libre para la cámara ----

    private fun drawCompactMedia(canvas: Canvas, primaryArgb: Int, secondaryArgb: Int, camHalfPx: Float) {
        val cy = pillRect.centerY()
        val leftZoneEnd = pillRect.centerX() - camHalfPx
        val rightZoneStart = pillRect.centerX() + camHalfPx

        // Ala izquierda: carátula circular o nota musical
        val iconR = dp(11.5f)
        val iconCx = ((pillRect.left + dp(6f) + leftZoneEnd) / 2f).coerceAtLeast(pillRect.left + dp(16f))
        val bmp = state.icon
        if (bmp != null) {
            drawCircularBitmap(canvas, bmp, iconCx, cy, iconR)
        } else {
            chipPaint.color = withAlpha(primaryArgb, 50)
            canvas.drawCircle(iconCx, cy, iconR, chipPaint)
            drawMusicNoteGlyph(canvas, iconCx, cy, dp(6f), primaryArgb)
        }

        // Ala derecha: ecualizador animado (jamás cruza el lente de la cámara)
        val eqWidth = dp(13.5f)
        val eqX = ((rightZoneStart + pillRect.right - dp(6f)) / 2f - eqWidth / 2f)
            .coerceAtMost(pillRect.right - dp(12f) - eqWidth)
        drawEqualizer(canvas, eqX, cy, primaryArgb, secondaryArgb, playing = state.playing)
    }

    private fun drawRingerMode(canvas: Canvas, primaryArgb: Int, camHalfPx: Float) {
        val cy = pillRect.centerY()
        val leftZoneEnd = pillRect.centerX() - camHalfPx
        val rightZoneStart = pillRect.centerX() + camHalfPx

        val label: String
        val tint: Int
        when (state.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> {
                label = "Silencio"
                tint = COLOR_CORAL
            }
            AudioManager.RINGER_MODE_VIBRATE -> {
                label = "Vibrar"
                tint = COLOR_AMBER
            }
            else -> {
                label = "Sonido"
                tint = COLOR_GREEN
            }
        }

        val iconCx = ((pillRect.left + dp(8f) + leftZoneEnd) / 2f).coerceAtLeast(pillRect.left + dp(17f))
        chipPaint.color = withAlpha(tint, 44)
        canvas.drawCircle(iconCx, cy, dp(11f), chipPaint)
        when (state.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> drawBellOffGlyph(canvas, iconCx, cy, dp(6.4f), tint)
            AudioManager.RINGER_MODE_VIBRATE -> drawVibrateGlyph(canvas, iconCx, cy, dp(6.6f), tint)
            else -> drawSoundOnGlyph(canvas, iconCx, cy, dp(6.6f), tint)
        }

        val rightCenter = (rightZoneStart + pillRect.right - dp(8f)) / 2f
        val maxW = (pillRect.right - dp(10f) - rightZoneStart).coerceAtLeast(dp(36f))
        badgePaint.textSize = dp(11.8f)
        badgePaint.color = tint
        val text = TextUtils.ellipsize(label, badgePaint, maxW, TextUtils.TruncateAt.END).toString()
        val base = cy - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText(text, rightCenter, base, badgePaint)
    }

    private fun drawCharging(canvas: Canvas, camHalfPx: Float) {
        val cy = pillRect.centerY()
        val leftZoneEnd = pillRect.centerX() - camHalfPx
        val rightZoneStart = pillRect.centerX() + camHalfPx

        val boltCx = ((pillRect.left + dp(8f) + leftZoneEnd) / 2f).coerceAtLeast(pillRect.left + dp(17f))
        val pulseAlpha = (165 + 90 * sin(pulsePhase * Math.PI * 2.0)).toInt().coerceIn(95, 255)
        drawBoltGlyph(canvas, boltCx, cy, dp(8f), withAlpha(COLOR_GREEN, pulseAlpha))

        val pctText = "${state.batteryPercent.coerceIn(0, 100)}%"
        val rightCenter = (rightZoneStart + pillRect.right - dp(8f)) / 2f
        badgePaint.textSize = dp(12.2f)
        badgePaint.color = COLOR_GREEN
        val base = cy - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText(pctText, rightCenter, base, badgePaint)
    }

    private fun drawCall(canvas: Canvas, camHalfPx: Float) {
        val cy = pillRect.centerY()
        val leftZoneEnd = pillRect.centerX() - camHalfPx
        val rightZoneStart = pillRect.centerX() + camHalfPx

        val iconCx = ((pillRect.left + dp(8f) + leftZoneEnd) / 2f).coerceAtLeast(pillRect.left + dp(17f))
        val pulseAlpha = (170 + 85 * sin(pulsePhase * Math.PI * 2.0)).toInt().coerceIn(100, 255)
        chipPaint.color = withAlpha(COLOR_GREEN, 48)
        canvas.drawCircle(iconCx, cy, dp(11f), chipPaint)
        drawPhoneGlyph(canvas, iconCx, cy, dp(6.5f), withAlpha(COLOR_GREEN, pulseAlpha))

        val timeText = state.badge.ifBlank { "00:00" }
        val rightCenter = (rightZoneStart + pillRect.right - dp(8f)) / 2f
        badgePaint.textSize = dp(11.8f)
        badgePaint.color = COLOR_GREEN
        val base = cy - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText(timeText, rightCenter, base, badgePaint)
    }

    private fun drawStopwatch(canvas: Canvas, camHalfPx: Float) {
        val cy = pillRect.centerY()
        val leftZoneEnd = pillRect.centerX() - camHalfPx
        val rightZoneStart = pillRect.centerX() + camHalfPx

        val iconCx = ((pillRect.left + dp(8f) + leftZoneEnd) / 2f).coerceAtLeast(pillRect.left + dp(17f))
        drawClockGlyph(canvas, iconCx, cy, dp(7f), COLOR_AMBER)

        val rightCenter = (rightZoneStart + pillRect.right - dp(8f)) / 2f
        badgePaint.textSize = dp(12f)
        badgePaint.color = COLOR_AMBER
        val base = cy - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText(state.stopwatchLabel, rightCenter, base, badgePaint)
    }

    private fun drawSilentTimer(canvas: Canvas, accentArgb: Int, camHalfPx: Float) {
        val cy = pillRect.centerY()
        val leftZoneEnd = pillRect.centerX() - camHalfPx
        val rightZoneStart = pillRect.centerX() + camHalfPx

        val iconCx = ((pillRect.left + dp(8f) + leftZoneEnd) / 2f).coerceAtLeast(pillRect.left + dp(17f))
        drawBellOffGlyph(canvas, iconCx, cy, dp(6.8f), accentArgb)

        val rightCenter = (rightZoneStart + pillRect.right - dp(8f)) / 2f
        val maxW = (pillRect.right - dp(10f) - rightZoneStart).coerceAtLeast(dp(36f))
        badgePaint.textSize = dp(11.5f)
        badgePaint.color = Color.WHITE
        val text = TextUtils.ellipsize(state.title, badgePaint, maxW, TextUtils.TruncateAt.END).toString()
        val base = cy - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText(text, rightCenter, base, badgePaint)
    }

    // ---- Modos con texto debajo de la zona de cámara (0 solapamiento con el lente) ----

    private fun drawBluetooth(canvas: Canvas, topSafePx: Float) {
        val cy = topSafePx + (pillRect.bottom - topSafePx) / 2f
        val iconCx = pillRect.left + dp(20f)
        drawBluetoothGlyph(canvas, iconCx, cy, dp(7.5f), COLOR_BLUE)

        val badgeW = dp(62f)
        val textLeft = iconCx + dp(14f)
        val maxW = (pillRect.right - badgeW - dp(12f) - textLeft).coerceAtLeast(dp(40f))
        titlePaint.textSize = dp(12f) * textScale
        titlePaint.color = Color.WHITE
        val name = TextUtils.ellipsize(
            state.title.ifBlank { "Bluetooth" },
            titlePaint,
            maxW,
            TextUtils.TruncateAt.END
        ).toString()
        val base = cy - (titlePaint.descent() + titlePaint.ascent()) / 2f
        canvas.drawText(name, textLeft, base, titlePaint)

        subtitlePaint.textSize = dp(10.5f)
        subtitlePaint.color = COLOR_BLUE
        val tag = "Conectado"
        val tw = subtitlePaint.measureText(tag)
        canvas.drawText(tag, pillRect.right - dp(14f) - tw, base, subtitlePaint)
    }

    private fun drawActionAlert(canvas: Canvas, accentArgb: Int, topSafePx: Float, isScreenshot: Boolean) {
        val cy = topSafePx + (pillRect.bottom - topSafePx) / 2f
        val iconCx = pillRect.left + dp(20f)
        if (isScreenshot) {
            drawScreenshotGlyph(canvas, iconCx, cy, dp(7f), accentArgb)
        } else {
            drawClipboardGlyph(canvas, iconCx, cy, dp(7f), accentArgb)
        }

        val chipW = dp(46f)
        val chipH = dp(22f)
        tempRect.set(
            pillRect.right - dp(12f) - chipW,
            cy - chipH / 2f,
            pillRect.right - dp(12f),
            cy + chipH / 2f
        )
        chipPaint.color = withAlpha(accentArgb, 78)
        canvas.drawRoundRect(tempRect, chipH / 2f, chipH / 2f, chipPaint)
        badgePaint.textSize = dp(10.5f)
        badgePaint.color = Color.WHITE
        val chipBaseline = cy - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText(state.badge.ifBlank { "Abrir" }, tempRect.centerX(), chipBaseline, badgePaint)

        val textLeft = iconCx + dp(16f)
        val textMaxW = (tempRect.left - dp(8f) - textLeft).coerceAtLeast(dp(30f))
        titlePaint.textSize = dp(12f) * textScale
        titlePaint.color = Color.WHITE
        val label = TextUtils.ellipsize(state.title, titlePaint, textMaxW, TextUtils.TruncateAt.END).toString()
        val baseline = cy - (titlePaint.descent() + titlePaint.ascent()) / 2f
        canvas.drawText(label, textLeft, baseline, titlePaint)
    }

    private fun drawCompactNotification(canvas: Canvas, accentArgb: Int, topSafePx: Float) {
        val compact = cachedNotificationPill && !state.calibrationGuide
        val cy = topSafePx + (pillRect.bottom - topSafePx) / 2f
        val iconR = dp(if (compact) 13f else 15.5f)
        val iconCx = pillRect.left + dp(13f) + iconR
        val bmp = state.icon
        if (bmp != null) {
            drawCircularBitmap(canvas, bmp, iconCx, cy, iconR)
        } else {
            chipPaint.color = withAlpha(accentArgb, 60)
            canvas.drawCircle(iconCx, cy, iconR, chipPaint)
        }

        val pipR = dp(if (compact) 11.5f else 13f)
        val pipCx = pillRect.right - dp(13f) - pipR
        chipPaint.color = Color.argb(28, 255, 255, 255)
        canvas.drawCircle(pipCx, cy, pipR, chipPaint)
        drawFloatingWindowGlyph(canvas, pipCx, cy, dp(if (compact) 5.8f else 6.5f), accentArgb)

        val textLeft = iconCx + iconR + dp(9f)
        val textMaxW = (pipCx - pipR - dp(8f) - textLeft).coerceAtLeast(dp(40f))

        titlePaint.textSize = dp(if (compact) 11.8f else 12.6f) * textScale
        titlePaint.color = Color.WHITE
        val topLine = TextUtils.ellipsize(
            state.title.ifBlank { "Notificación" },
            titlePaint,
            textMaxW,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(topLine, textLeft, cy - dp(if (compact) 2.5f else 3f), titlePaint)

        subtitlePaint.textSize = dp(if (compact) 10.6f else 11.3f) * textScale
        subtitlePaint.color = Color.argb(205, 224, 230, 242)
        val bodySource = state.subtitle.ifBlank { state.preview }
            .replace('\n', ' ')
            .ifBlank { "Toca: flotante · Sostén: leer" }
        val bottomLine = TextUtils.ellipsize(
            bodySource,
            subtitlePaint,
            textMaxW,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(bottomLine, textLeft, cy + dp(if (compact) 11f else 12f), subtitlePaint)
    }

    private fun drawExpandedMedia(canvas: Canvas, primaryArgb: Int, secondaryArgb: Int, topSafePx: Float) {
        val padH = dp(16f)
        val footerDp = mediaFooterHeightDp(
            lyricsAvailable = state.lyricsAvailable,
            lyricsOpen = state.lyricsOpen,
            showPlaylistStrip = state.showPlaylistStrip,
            hasPlaylists = state.playlists.isNotEmpty()
        )
        val playerBottom = pillRect.bottom - dp(footerDp.toFloat())
        val availH = (playerBottom - topSafePx).coerceAtLeast(dp(106f))
        val artSize = dp(46f).coerceAtMost(availH * 0.42f)
        val artLeft = pillRect.left + padH
        val artTop = topSafePx + dp(6f)
        val artCy = artTop + artSize / 2f

        // Halo sutil teñido con el color dominante de la carátula
        chipPaint.color = withAlpha(primaryArgb, 42)
        canvas.drawRoundRect(
            artLeft - dp(3f),
            artTop - dp(3f),
            artLeft + artSize + dp(3f),
            artTop + artSize + dp(3f),
            dp(14f),
            dp(14f),
            chipPaint
        )

        val bmp = state.icon
        if (bmp != null) {
            iconRect.set(artLeft, artTop, artLeft + artSize, artTop + artSize)
            drawRoundedBitmap(canvas, bmp, iconRect, dp(12f))
        } else {
            chipPaint.color = withAlpha(primaryArgb, 54)
            canvas.drawRoundRect(artLeft, artTop, artLeft + artSize, artTop + artSize, dp(12f), dp(12f), chipPaint)
            drawMusicNoteGlyph(canvas, artLeft + artSize / 2f, artCy, dp(11f), primaryArgb)
        }

        // Botón compacto "Flotante" en la esquina derecha + ecualizador dinámico
        val floatBtnH = dp(26f)
        val floatBtnW = dp(30f)
        val floatRight = pillRect.right - padH
        val floatLeft = floatRight - floatBtnW
        mediaFloatRect.set(floatLeft, artCy - floatBtnH / 2f, floatRight, artCy + floatBtnH / 2f)
        chipPaint.color = withAlpha(primaryArgb, 56)
        canvas.drawRoundRect(mediaFloatRect, floatBtnH / 2f, floatBtnH / 2f, chipPaint)
        drawFloatingWindowGlyph(canvas, mediaFloatRect.centerX(), mediaFloatRect.centerY(), dp(6.2f), Color.WHITE)

        val eqStart = floatLeft - dp(21f)
        drawEqualizer(canvas, eqStart, artCy, primaryArgb, secondaryArgb, playing = state.playing)

        mediaHeaderRect.set(pillRect.left, pillRect.top, floatLeft - dp(4f), artTop + artSize + dp(4f))

        val textLeft = artLeft + artSize + dp(11f)
        val textMaxW = (eqStart - dp(8f) - textLeft).coerceAtLeast(dp(40f))

        titlePaint.textSize = dp(13.6f) * textScale
        titlePaint.color = Color.WHITE
        val title = TextUtils.ellipsize(
            state.title.ifBlank { "Reproducción multimedia" },
            titlePaint,
            textMaxW,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(title, textLeft, artCy - dp(3f), titlePaint)

        subtitlePaint.textSize = dp(11.3f) * textScale
        subtitlePaint.color = Color.argb(185, 214, 222, 236)
        val artist = TextUtils.ellipsize(
            state.subtitle.ifBlank { "Toca aquí para abrir la app" },
            subtitlePaint,
            textMaxW,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(artist, textLeft, artCy + dp(12.5f), subtitlePaint)

        // Barra de progreso TÁCTIL (arrastrar o tocar para adelantar/retroceder)
        val controlsH = dp(34f)
        val controlsCy = playerBottom - dp(12f) - controlsH / 2f
        val barY = ((artTop + artSize) + (controlsCy - controlsH / 2f)) / 2f

        val activeFraction = (if (isSeeking) seekPreviewFraction else state.progressFraction).coerceIn(0f, 1f)
        subtitlePaint.textSize = dp(10.2f)
        subtitlePaint.color = if (isSeeking) Color.WHITE else Color.argb(165, 212, 220, 234)
        val leftTime = if (isSeeking && state.mediaDurationMs > 0L) {
            formatMmSsLocal((state.mediaDurationMs * activeFraction).toLong())
        } else {
            state.progressLeftText.ifBlank { "0:00" }
        }
        val rightTime = state.progressRightText
        val timeW = dp(33f)
        val barLeft = if (rightTime.isNotBlank()) pillRect.left + padH + timeW else pillRect.left + padH
        val barRight = if (rightTime.isNotBlank()) pillRect.right - padH - timeW else pillRect.right - padH
        if (rightTime.isNotBlank()) {
            val tb = barY - (subtitlePaint.descent() + subtitlePaint.ascent()) / 2f
            canvas.drawText(leftTime, pillRect.left + padH, tb, subtitlePaint)
            subtitlePaint.color = Color.argb(155, 210, 218, 232)
            val rw = subtitlePaint.measureText(rightTime)
            canvas.drawText(rightTime, pillRect.right - padH - rw, tb, subtitlePaint)
        }

        val barH = if (isSeeking) dp(6f) else dp(4f)
        seekBarRect.set(barLeft, barY - barH / 2f, barRight, barY + barH / 2f)
        seekBarHitRect.set(barLeft - dp(10f), barY - dp(14f), barRight + dp(10f), barY + dp(14f))

        chipPaint.color = Color.argb(48, 255, 255, 255)
        canvas.drawRoundRect(seekBarRect, barH / 2f, barH / 2f, chipPaint)

        val progSpan = (barRight - barLeft).coerceAtLeast(1f)
        val progW = (progSpan * activeFraction).coerceAtLeast(dp(4f))
        chipPaint.shader = obtainSeekBarShader(barLeft, barY, progW, primaryArgb, secondaryArgb)
        canvas.drawRoundRect(barLeft, barY - barH / 2f, barLeft + progW, barY + barH / 2f, barH / 2f, barH / 2f, chipPaint)
        chipPaint.shader = null

        // Punto deslizador (thumb) visible y ampliado al arrastrar
        if (state.mediaDurationMs > 0L) {
            val thumbX = (barLeft + progSpan * activeFraction).coerceIn(barLeft, barRight)
            val thumbR = if (isSeeking) dp(6.4f) else dp(4.2f)
            if (isSeeking) {
                chipPaint.color = withAlpha(primaryArgb, 95)
                canvas.drawCircle(thumbX, barY, thumbR + dp(3.5f), chipPaint)
            }
            chipPaint.color = Color.WHITE
            canvas.drawCircle(thumbX, barY, thumbR, chipPaint)
        }

        // Fila de 5 controles: Aleatorio | Anterior | Play/Pausa | Siguiente | Radio del artista
        val availBtnW = (pillRect.width() - padH * 2f).coerceAtLeast(dp(180f))
        val gap = dp(7f)
        val playW = (availBtnW * 0.25f).coerceIn(dp(50f), dp(72f))
        val sideW = ((availBtnW - playW - gap * 4f) / 4f).coerceAtLeast(dp(32f))
        val totalW = sideW * 4f + playW + gap * 4f
        val startX = pillRect.centerX() - totalW / 2f

        shuffleRect.set(startX, controlsCy - controlsH / 2f, startX + sideW, controlsCy + controlsH / 2f)
        prevRect.set(shuffleRect.right + gap, controlsCy - controlsH / 2f, shuffleRect.right + gap + sideW, controlsCy + controlsH / 2f)
        playRect.set(prevRect.right + gap, controlsCy - controlsH / 2f, prevRect.right + gap + playW, controlsCy + controlsH / 2f)
        nextRect.set(playRect.right + gap, controlsCy - controlsH / 2f, playRect.right + gap + sideW, controlsCy + controlsH / 2f)
        radioRect.set(nextRect.right + gap, controlsCy - controlsH / 2f, nextRect.right + gap + sideW, controlsCy + controlsH / 2f)

        val sideBg = Color.argb(26, 255, 255, 255)
        chipPaint.color = if (state.shuffleActive) withAlpha(primaryArgb, 78) else sideBg
        canvas.drawRoundRect(shuffleRect, controlsH / 2f, controlsH / 2f, chipPaint)
        drawShuffleGlyph(
            canvas = canvas,
            cx = shuffleRect.centerX(),
            cy = shuffleRect.centerY(),
            r = dp(6.6f),
            color = if (state.shuffleActive) primaryArgb else Color.argb(232, 238, 242, 250)
        )

        chipPaint.color = sideBg
        canvas.drawRoundRect(prevRect, controlsH / 2f, controlsH / 2f, chipPaint)
        drawSkipGlyph(canvas, prevRect.centerX(), prevRect.centerY(), dp(7.2f), next = false)

        // Botón central Play/Pausa con brillo del color de la carátula
        chipPaint.color = withAlpha(primaryArgb, 75)
        canvas.drawRoundRect(
            playRect.left - dp(1.5f),
            playRect.top - dp(1.5f),
            playRect.right + dp(1.5f),
            playRect.bottom + dp(1.5f),
            (controlsH + dp(3f)) / 2f,
            (controlsH + dp(3f)) / 2f,
            chipPaint
        )
        chipPaint.color = Color.WHITE
        canvas.drawRoundRect(playRect, controlsH / 2f, controlsH / 2f, chipPaint)
        if (state.playing) {
            drawPauseGlyph(canvas, playRect.centerX(), playRect.centerY(), dp(7.6f), Color.BLACK)
        } else {
            drawPlayGlyph(canvas, playRect.centerX(), playRect.centerY(), dp(7.6f), Color.BLACK)
        }

        chipPaint.color = sideBg
        canvas.drawRoundRect(nextRect, controlsH / 2f, controlsH / 2f, chipPaint)
        drawSkipGlyph(canvas, nextRect.centerX(), nextRect.centerY(), dp(7.2f), next = true)

        chipPaint.color = sideBg
        canvas.drawRoundRect(radioRect, controlsH / 2f, controlsH / 2f, chipPaint)
        drawRadioGlyph(
            canvas = canvas,
            cx = radioRect.centerX(),
            cy = radioRect.centerY(),
            r = dp(6.8f),
            color = Color.argb(232, 238, 242, 250)
        )

        // Reset hit rects del footer antes de dibujarlo
        lyricsToggleRect.setEmpty()
        lyricsPreviousRect.setEmpty()
        lyricsNextRect.setEmpty()
        playlistStripRect.setEmpty()
        playlistAddRect.setEmpty()
        playlistVisibleCount = 0
        playlistVisibleCards.clear()

        if (state.lyricsAvailable) {
            drawMediaLyrics(canvas, playerBottom, primaryArgb)
        }
        if (state.showPlaylistStrip && !state.lyricsOpen) {
            val stripTop = playerBottom + if (state.lyricsAvailable) dp(32f) else 0f
            drawPlaylistStrip(canvas, stripTop, padH, primaryArgb)
        }
    }

    private fun drawPlaylistStrip(canvas: Canvas, top: Float, padH: Float, accent: Int) {
        val left = pillRect.left + padH
        val right = pillRect.right - padH
        val availW = (right - left).coerceAtLeast(dp(80f))

        if (state.playlists.isEmpty()) {
            val pillW = dp(112f).coerceAtMost(availW)
            val pillH = dp(26f)
            val cx = pillRect.centerX()
            val cy = top + dp(14f)
            playlistAddRect.set(cx - pillW / 2f, cy - pillH / 2f, cx + pillW / 2f, cy + pillH / 2f)
            playlistStripRect.set(playlistAddRect)
            playlistMaxScrollX = 0f
            playlistScrollX = 0f

            chipPaint.color = Color.argb(28, 255, 255, 255)
            canvas.drawRoundRect(playlistAddRect, pillH / 2f, pillH / 2f, chipPaint)
            playlistBorderPaint.strokeWidth = dp(0.8f)
            canvas.drawRoundRect(playlistAddRect, pillH / 2f, pillH / 2f, playlistBorderPaint)

            badgePaint.textSize = dp(11f)
            badgePaint.color = Color.argb(235, 242, 245, 252)
            val base = cy - (badgePaint.ascent() + badgePaint.descent()) / 2f
            canvas.drawText("+ Playlists", cx, base, badgePaint)
            return
        }

        val cardSize = dp(56f)
        val gap = dp(7f)
        val radius = dp(10f)
        val cardsTop = top + dp(2f)
        val cardsBottom = cardsTop + cardSize
        playlistStripRect.set(left, cardsTop - dp(2f), right, cardsBottom + dp(4f))

        val cards = state.playlists.take(playlistCardRectPool.size)
        val showAddTile = cards.all { it.queueId == null } || cards.size <= 4
        val addTileW = if (showAddTile) dp(40f) else 0f
        val totalContentW = cards.size * cardSize + (cards.size - 1).coerceAtLeast(0) * gap +
            if (showAddTile) gap + addTileW else 0f
        playlistMaxScrollX = (totalContentW - availW).coerceAtLeast(0f)
        playlistScrollX = playlistScrollX.coerceIn(0f, playlistMaxScrollX)

        // Si caben todas sin scroll, centrarlas limpiamente; si hacen scroll, alinear al borde izquierdo
        val startOffset = if (playlistMaxScrollX <= 0f) (availW - totalContentW) / 2f else -playlistScrollX

        canvas.save()
        canvas.clipRect(left, cardsTop - dp(1f), right, cardsBottom + dp(1f))

        var cursorX = left + startOffset
        for (i in cards.indices) {
            val card = cards[i]
            val cardRect = playlistCardRectPool[i]
            cardRect.set(cursorX, cardsTop, cursorX + cardSize, cardsBottom)
            playlistVisibleCards.add(card)
            playlistVisibleCount++

            if (cardRect.right >= left - dp(4f) && cardRect.left <= right + dp(4f)) {
                drawPlaylistCard(canvas, card, cardRect, radius, accent)
            }
            cursorX += cardSize + gap
        }

        if (showAddTile) {
            playlistAddRect.set(cursorX, cardsTop, cursorX + addTileW, cardsBottom)
            if (playlistAddRect.right >= left && playlistAddRect.left <= right) {
                chipPaint.color = Color.argb(24, 255, 255, 255)
                canvas.drawRoundRect(playlistAddRect, radius, radius, chipPaint)
                playlistBorderPaint.strokeWidth = dp(0.8f)
                canvas.drawRoundRect(playlistAddRect, radius, radius, playlistBorderPaint)
                badgePaint.textSize = dp(18f)
                badgePaint.color = Color.argb(210, 255, 255, 255)
                val base = playlistAddRect.centerY() - (badgePaint.ascent() + badgePaint.descent()) / 2f
                canvas.drawText("+", playlistAddRect.centerX(), base, badgePaint)
            } else {
                playlistAddRect.setEmpty()
            }
        }

        canvas.restore()
    }

    private fun drawPlaylistCard(canvas: Canvas, card: IslandPlaylistCard, rect: RectF, radius: Float, fallbackAccent: Int) {
        val bmp = card.art?.takeIf { !it.isRecycled }
        clipPath.reset()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        if (bmp != null) {
            canvas.drawBitmap(bmp, null, rect, bitmapPaint)
        } else {
            val idx = abs(card.id.hashCode()) % PLAYLIST_GRADIENTS.size
            chipPaint.shader = obtainPlaylistBgShader(idx, rect)
            canvas.drawRect(rect, chipPaint)
            chipPaint.shader = null
            drawMusicNoteGlyph(canvas, rect.centerX(), rect.centerY() - dp(5f), dp(9f), withAlpha(Color.WHITE, 215))
        }

        // Scrim oscuro inferior para legibilidad nítida del título estilo widget de Spotify
        chipPaint.shader = obtainPlaylistScrimShader(rect.top + rect.height() * 0.36f, rect.bottom)
        canvas.drawRect(rect, chipPaint)
        chipPaint.shader = null

        playlistTitlePaint.textSize = dp(9.2f) * textScale.coerceIn(0.9f, 1.08f)
        playlistTitlePaint.color = Color.WHITE
        val pad = dp(4.5f)
        val label = TextUtils.ellipsize(
            card.title,
            playlistTitlePaint,
            (rect.width() - pad * 2f).coerceAtLeast(dp(12f)),
            TextUtils.TruncateAt.END
        ).toString()
        val textY = rect.bottom - dp(5.5f)
        canvas.drawText(label, rect.left + pad, textY, playlistTitlePaint)

        canvas.restore()

        playlistBorderPaint.strokeWidth = dp(0.75f)
        playlistBorderPaint.color = withAlpha(if (bmp != null) Color.WHITE else fallbackAccent, 46)
        canvas.drawRoundRect(rect, radius, radius, playlistBorderPaint)
    }

    private fun drawMediaLyrics(canvas: Canvas, top: Float, accent: Int) {
        val center = pillRect.centerX()
        lyricsToggleRect.set(center - dp(58f), top - dp(2f), center + dp(58f), top + dp(26f))
        chipPaint.color = withAlpha(accent, if (state.lyricsOpen) 72 else 44)
        canvas.drawRoundRect(lyricsToggleRect, dp(13f), dp(13f), chipPaint)
        badgePaint.textSize = dp(11f)
        badgePaint.color = Color.WHITE
        val toggleLabel = if (state.lyricsOpen) "Ocultar letra" else "Letra · LRCLIB"
        val baseline = lyricsToggleRect.centerY() - (badgePaint.ascent() + badgePaint.descent()) / 2f
        canvas.drawText(toggleLabel, center, baseline, badgePaint)
        if (!state.lyricsOpen) return

        val pad = dp(16f)
        val side = if (state.lyricsPaging) dp(30f) else 0f
        val textWidth = (pillRect.width() - (pad + side) * 2f).toInt().coerceAtLeast(1)
        val lineSize = dp(13.2f) * textScale
        val t = lyricTransitionProgress.coerceIn(0f, 1f)

        if (lyricsLayout == null ||
            lyricsLayoutText != state.lyricsPrimary ||
            lyricsLayoutWidth != textWidth ||
            lyricsLayoutSize != lineSize
        ) {
            lyricsLayoutText = state.lyricsPrimary
            lyricsLayoutWidth = textWidth
            lyricsLayoutSize = lineSize
            lyricPrimaryPaint.textSize = lineSize
            lyricPrimaryPaint.shader = null
            lyricPrimaryPaint.color = Color.WHITE
            lyricsLayout = StaticLayout.Builder.obtain(
                state.lyricsPrimary, 0, state.lyricsPrimary.length, lyricPrimaryPaint, textWidth
            )
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .build()
        }

        val clipTop = top + dp(30f)
        val clipBottom = top + dp(108f)
        canvas.save()
        canvas.clipRect(pillRect.left + pad, clipTop, pillRect.right - pad, clipBottom)

        // 1. Línea saliente animada hacia arriba y desvaneciéndose
        if (t < 1f && prevLyricsPrimary.isNotBlank()) {
            if (prevLyricsLayout == null ||
                prevLyricsLayoutText != prevLyricsPrimary ||
                prevLyricsLayoutWidth != textWidth ||
                prevLyricsLayoutSize != lineSize
            ) {
                prevLyricsLayoutText = prevLyricsPrimary
                prevLyricsLayoutWidth = textWidth
                prevLyricsLayoutSize = lineSize
                lyricOutgoingPaint.textSize = lineSize
                prevLyricsLayout = StaticLayout.Builder.obtain(
                    prevLyricsPrimary, 0, prevLyricsPrimary.length, lyricOutgoingPaint, textWidth
                )
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setMaxLines(2)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .setIncludePad(false)
                    .build()
            }
            val outLayout = prevLyricsLayout
            if (outLayout != null) {
                val outAlpha = ((1f - t) * 235f).toInt().coerceIn(0, 255)
                val outOffsetY = -dp(14f) * t
                lyricOutgoingPaint.color = Color.argb(outAlpha, 255, 255, 255)
                canvas.save()
                canvas.translate(center - textWidth / 2f, top + dp(38f) + outOffsetY)
                outLayout.draw(canvas)
                canvas.restore()
            }
        }

        // 2. Línea entrante/activa con escala suave y barrido karaoke en tiempo real
        val layout = lyricsLayout
        if (layout != null && state.lyricsPrimary.isNotBlank()) {
            val inOffsetY = dp(14f) * (1f - t)
            val inScale = 0.94f + 0.06f * t
            val inAlpha = ((0.45f + 0.55f * t) * 255f).toInt().coerceIn(0, 255)
            val baseX = center - textWidth / 2f
            val baseY = top + dp(38f) + inOffsetY

            val hasKaraoke = state.lyricLineEndMs > state.lyricLineStartMs && state.lyricPositionUpdatedAtMs > 0L
            val karaokeProgress = if (hasKaraoke) {
                val livePosMs = if (state.playing) {
                    val elapsed = (SystemClock.elapsedRealtime() - state.lyricPositionUpdatedAtMs).coerceAtLeast(0L)
                    state.lyricBasePositionMs + (elapsed * state.lyricPlaybackSpeed).toLong()
                } else {
                    state.lyricBasePositionMs
                }
                val span = (state.lyricLineEndMs - state.lyricLineStartMs).coerceAtLeast(250L)
                ((livePosMs - state.lyricLineStartMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
            } else {
                -1f
            }

            canvas.save()
            canvas.translate(center, baseY + layout.height / 2f)
            canvas.scale(inScale, inScale)
            canvas.translate(-textWidth / 2f, -layout.height / 2f)

            if (hasKaraoke && layout.lineCount > 0) {
                val sungColor = Color.argb(inAlpha, 255, 255, 255)
                val unsungColor = Color.argb((inAlpha * 0.46f).toInt(), 214, 224, 240)
                val totalChars = state.lyricsPrimary.length.coerceAtLeast(1)
                for (lineIdx in 0 until layout.lineCount) {
                    val start = layout.getLineStart(lineIdx)
                    val end = layout.getLineVisibleEnd(lineIdx)
                    if (end <= start) continue
                    val lineFracStart = start.toFloat() / totalChars
                    val lineFracEnd = end.toFloat() / totalChars
                    val lineSpan = (lineFracEnd - lineFracStart).coerceAtLeast(0.01f)
                    val lineProgress = ((karaokeProgress - lineFracStart) / lineSpan).coerceIn(0f, 1f)
                    val lineLeft = layout.getLineLeft(lineIdx)
                    val lineRight = layout.getLineRight(lineIdx)
                    val lineW = (lineRight - lineLeft).coerceAtLeast(1f)
                    val feather = 0.08f
                    val p0 = (lineProgress - feather * 0.5f).coerceIn(0f, 1f)
                    val p1 = (lineProgress + feather * 0.5f).coerceIn(0f, 1f)
                    lyricPrimaryPaint.shader = obtainKaraokeShader(
                        lineIdx = lineIdx,
                        lineLeft = lineLeft,
                        lineW = lineW,
                        p0 = p0,
                        p1 = p1,
                        sungColor = sungColor,
                        unsungColor = unsungColor
                    )
                    val lineBaseline = layout.getLineBaseline(lineIdx).toFloat()
                    canvas.drawText(layout.text, start, end, lineLeft, lineBaseline, lyricPrimaryPaint)
                }
                lyricPrimaryPaint.shader = null
            } else {
                lyricPrimaryPaint.shader = null
                lyricPrimaryPaint.color = Color.argb(inAlpha, 255, 255, 255)
                layout.draw(canvas)
            }
            canvas.restore()
        }

        // 3. Próxima línea (opacidad atenuada y deslizamiento suave)
        if (state.lyricsSecondary.isNotBlank()) {
            val secOffsetY = dp(8f) * (1f - t)
            val secAlpha = ((0.30f + 0.22f * t) * 255f).toInt().coerceIn(0, 255)
            badgePaint.textSize = dp(11f) * textScale
            badgePaint.color = Color.argb(secAlpha, 214, 222, 236)
            val next = TextUtils.ellipsize(state.lyricsSecondary, badgePaint, textWidth.toFloat(), TextUtils.TruncateAt.END)
            canvas.drawText(next.toString(), center, top + dp(91f) + secOffsetY, badgePaint)
        }

        canvas.restore()

        if (state.lyricsPaging) {
            lyricsPreviousRect.set(pillRect.left + pad, top + dp(37f), pillRect.left + pad + side, top + dp(86f))
            lyricsNextRect.set(pillRect.right - pad - side, top + dp(37f), pillRect.right - pad, top + dp(86f))
            badgePaint.textSize = dp(20f)
            badgePaint.color = Color.argb(200, 220, 228, 240)
            canvas.drawText("‹", lyricsPreviousRect.centerX(), top + dp(66f), badgePaint)
            canvas.drawText("›", lyricsNextRect.centerX(), top + dp(66f), badgePaint)
        }
    }

    private fun formatMmSsLocal(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return String.format(java.util.Locale.US, "%d:%02d", mins, secs)
    }

    private fun drawExpandedNotification(canvas: Canvas, primaryArgb: Int, accentArgb: Int, topSafePx: Float) {
        val padH = dp(16f)
        val iconR = dp(16f)
        val iconCx = pillRect.left + padH + iconR
        val iconCy = topSafePx + dp(5f) + iconR

        val bmp = state.icon
        if (bmp != null) {
            drawCircularBitmap(canvas, bmp, iconCx, iconCy, iconR)
        } else {
            chipPaint.color = withAlpha(accentArgb, 55)
            canvas.drawCircle(iconCx, iconCy, iconR, chipPaint)
        }

        val textLeft = iconCx + iconR + dp(10f)
        val textMaxW = (pillRect.right - padH - textLeft).coerceAtLeast(dp(60f))

        titlePaint.textSize = dp(13.2f) * textScale
        titlePaint.color = Color.WHITE
        val header = TextUtils.ellipsize(
            state.title.ifBlank { "Notificación" },
            titlePaint,
            textMaxW,
            TextUtils.TruncateAt.END
        ).toString()
        val hasSub = state.subtitle.isNotBlank()
        val headerBase = if (hasSub) iconCy - dp(2.5f) else iconCy - (titlePaint.descent() + titlePaint.ascent()) / 2f
        canvas.drawText(header, textLeft, headerBase, titlePaint)

        if (hasSub) {
            subtitlePaint.textSize = dp(11f) * textScale
            subtitlePaint.color = Color.argb(185, 214, 222, 236)
            val sub = TextUtils.ellipsize(
                state.subtitle,
                subtitlePaint,
                textMaxW,
                TextUtils.TruncateAt.END
            ).toString()
            canvas.drawText(sub, textLeft, iconCy + dp(11.5f), subtitlePaint)
        }

        val hintReserve = dp(18f)
        val btnH = dp(30f)
        val btnTop = pillRect.bottom - hintReserve - dp(6f) - btnH

        // Cuerpo completo del mensaje en hasta 4 líneas con StaticLayout cacheado
        val bodyTop = iconCy + iconR + dp(8f)
        val bodyBottom = (btnTop - dp(6f)).coerceAtLeast(bodyTop + dp(18f))
        val bodyWidth = (pillRect.width() - padH * 2f).toInt().coerceAtLeast(1)
        val bodySize = dp(12.5f) * textScale
        val previewText = state.preview.ifBlank { "Toca abajo para abrir en ventana flotante" }
        if (notifPreviewLayout == null ||
            notifPreviewLayoutText != previewText ||
            notifPreviewLayoutWidth != bodyWidth ||
            notifPreviewLayoutSize != bodySize
        ) {
            notifPreviewLayoutText = previewText
            notifPreviewLayoutWidth = bodyWidth
            notifPreviewLayoutSize = bodySize
            notifPreviewPaint.textSize = bodySize
            notifPreviewPaint.color = Color.argb(232, 238, 242, 248)
            notifPreviewLayout = StaticLayout.Builder.obtain(
                previewText, 0, previewText.length, notifPreviewPaint, bodyWidth
            )
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(dp(1.5f), 1f)
                .setMaxLines(4)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .build()
        }
        notifPreviewLayout?.let { layout ->
            canvas.save()
            canvas.clipRect(pillRect.left + padH, bodyTop, pillRect.right - padH, bodyBottom)
            canvas.translate(pillRect.left + padH, bodyTop)
            layout.draw(canvas)
            canvas.restore()
        }

        // Fila de botones explícitos: Flotante | Acciones rápidas (0..2) | ✕
        val gap = dp(7f)
        val dismissW = dp(34f)
        val actionsCount = state.notificationActionLabels.size.coerceAtMost(2)
        val totalMainBtns = 1 + actionsCount
        val availMainW = (pillRect.width() - padH * 2f - dismissW - gap * totalMainBtns).coerceAtLeast(dp(80f))
        val btnW = availMainW / totalMainBtns

        notifFloatBtnRect.set(pillRect.left + padH, btnTop, pillRect.left + padH + btnW, btnTop + btnH)
        chipPaint.color = withAlpha(primaryArgb, 82)
        canvas.drawRoundRect(notifFloatBtnRect, btnH / 2f, btnH / 2f, chipPaint)
        badgePaint.textSize = dp(11.2f)
        badgePaint.color = Color.WHITE
        val floatBaseline = notifFloatBtnRect.centerY() - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText("Flotante", notifFloatBtnRect.centerX(), floatBaseline, badgePaint)

        for (i in 0 until 2) {
            if (i < actionsCount) {
                val left = notifFloatBtnRect.right + gap + i * (btnW + gap)
                notifActionRects[i].set(left, btnTop, left + btnW, btnTop + btnH)
                chipPaint.color = Color.argb(30, 255, 255, 255)
                canvas.drawRoundRect(notifActionRects[i], btnH / 2f, btnH / 2f, chipPaint)
                val label = TextUtils.ellipsize(
                    state.notificationActionLabels[i],
                    badgePaint,
                    btnW - dp(10f),
                    TextUtils.TruncateAt.END
                ).toString()
                canvas.drawText(label, notifActionRects[i].centerX(), floatBaseline, badgePaint)
            } else {
                notifActionRects[i].setEmpty()
            }
        }

        val dismissLeft = pillRect.right - padH - dismissW
        notifDismissBtnRect.set(dismissLeft, btnTop, pillRect.right - padH, btnTop + btnH)
        chipPaint.color = Color.argb(36, 255, 255, 255)
        canvas.drawRoundRect(notifDismissBtnRect, btnH / 2f, btnH / 2f, chipPaint)
        badgePaint.textSize = dp(12f)
        badgePaint.color = Color.argb(230, 255, 255, 255)
        val dismissBase = notifDismissBtnRect.centerY() - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText("✕", notifDismissBtnRect.centerX(), dismissBase, badgePaint)

        // Pie sutil con guía de gestos
        badgePaint.textSize = dp(9.4f)
        badgePaint.color = Color.argb(145, 200, 210, 226)
        val hintText = TextUtils.ellipsize(
            "Toca: flotante · Desliza de lado/arriba: cerrar",
            badgePaint,
            (pillRect.width() - padH * 2f).coerceAtLeast(dp(80f)),
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(hintText, pillRect.centerX(), pillRect.bottom - dp(7f), badgePaint)
    }

    private fun hubTileLabel(index: Int): String = when (index) {
        0 -> "Buscar"
        1 -> "Linterna"
        2 -> when (state.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "Silencio"
            AudioManager.RINGER_MODE_VIBRATE -> "Vibrar"
            else -> "Sonido"
        }
        3 -> "Captura"
        4 -> "Clips"
        else -> "No mol."
    }

    private fun drawExpandedHub(canvas: Canvas, primaryArgb: Int, secondaryArgb: Int, topSafePx: Float) {
        val padH = dp(14f)
        val topRowTop = topSafePx + dp(6f)
        val tileSize = dp(46f).coerceAtMost((pillRect.width() - padH * 2f) / hubTileRects.size)
        val gap = ((pillRect.width() - padH * 2f) - tileSize * hubTileRects.size) / (hubTileRects.size - 1)

        for (i in hubTileRects.indices) {
            val left = pillRect.left + padH + i * (tileSize + gap)
            hubTileRects[i].set(left, topRowTop, left + tileSize, topRowTop + tileSize + dp(14f))

            val isActive = (i == 1 && state.flashlightOn) ||
                (i == 2 && state.ringerMode != AudioManager.RINGER_MODE_NORMAL) ||
                (i == 5 && state.doNotDisturbOn)
            val cx = left + tileSize / 2f
            val cy = topRowTop + tileSize / 2f

            chipPaint.color = when {
                i == 1 && state.flashlightOn -> withAlpha(COLOR_AMBER, 82)
                i == 2 && state.ringerMode == AudioManager.RINGER_MODE_SILENT -> withAlpha(COLOR_CORAL, 78)
                i == 2 && state.ringerMode == AudioManager.RINGER_MODE_VIBRATE -> withAlpha(COLOR_AMBER, 78)
                i == 0 -> withAlpha(primaryArgb, 48)
                i == 5 && state.doNotDisturbOn -> withAlpha(primaryArgb, 82)
                else -> Color.argb(26, 255, 255, 255)
            }
            canvas.drawCircle(cx, cy, dp(20f).coerceAtMost(tileSize * 0.46f), chipPaint)

            val tint = when {
                i == 1 && state.flashlightOn -> COLOR_AMBER
                i == 2 && state.ringerMode == AudioManager.RINGER_MODE_SILENT -> COLOR_CORAL
                i == 2 && state.ringerMode == AudioManager.RINGER_MODE_VIBRATE -> COLOR_AMBER
                i == 2 -> COLOR_GREEN
                i == 0 -> primaryArgb
                i == 4 -> secondaryArgb
                i == 5 && state.doNotDisturbOn -> primaryArgb
                else -> Color.WHITE
            }
            when (i) {
                0 -> drawSearchGlyph(canvas, cx, cy, dp(8.2f), tint)
                1 -> drawFlashlightGlyph(canvas, cx, cy, dp(8.2f), tint)
                2 -> when (state.ringerMode) {
                    AudioManager.RINGER_MODE_SILENT -> drawBellOffGlyph(canvas, cx, cy, dp(8.2f), tint)
                    AudioManager.RINGER_MODE_VIBRATE -> drawVibrateGlyph(canvas, cx, cy, dp(8.2f), tint)
                    else -> drawSoundOnGlyph(canvas, cx, cy, dp(8.2f), tint)
                }
                3 -> drawScreenshotGlyph(canvas, cx, cy, dp(7.8f), tint)
                4 -> drawClipboardGlyph(canvas, cx, cy, dp(7.8f), tint)
                5 -> drawBellOffGlyph(canvas, cx, cy, dp(8.2f), tint)
            }

            badgePaint.textSize = dp(9.6f)
            badgePaint.color = if (isActive) Color.WHITE else Color.argb(185, 215, 222, 236)
            val label = TextUtils.ellipsize(hubTileLabel(i), badgePaint, tileSize + gap - dp(2f), TextUtils.TruncateAt.END)
            canvas.drawText(label.toString(), cx, topRowTop + tileSize + dp(10f), badgePaint)
        }

        // Fila inferior: Cronómetro integrado rápido
        val rowH = dp(33f)
        val rowTop = pillRect.bottom - dp(13f) - rowH
        tempRect.set(pillRect.left + padH, rowTop, pillRect.right - padH, rowTop + rowH)
        chipPaint.color = Color.argb(20, 255, 255, 255)
        canvas.drawRoundRect(tempRect, rowH / 2f, rowH / 2f, chipPaint)

        val clockCx = tempRect.left + dp(18f)
        val rowCy = tempRect.centerY()
        drawClockGlyph(canvas, clockCx, rowCy, dp(7.5f), if (state.stopwatchRunning) COLOR_AMBER else Color.WHITE)

        titlePaint.textSize = dp(12.8f) * textScale
        titlePaint.color = Color.WHITE
        val swText = "Cronómetro  ${state.stopwatchLabel}"
        val swBase = rowCy - (titlePaint.descent() + titlePaint.ascent()) / 2f
        canvas.drawText(swText, clockCx + dp(14f), swBase, titlePaint)

        val btnW = dp(62f)
        val btnH = dp(24f)
        hubStopwatchResetRect.set(tempRect.right - dp(6f) - dp(52f), rowCy - btnH / 2f, tempRect.right - dp(6f), rowCy + btnH / 2f)
        hubStopwatchToggleRect.set(hubStopwatchResetRect.left - dp(6f) - btnW, rowCy - btnH / 2f, hubStopwatchResetRect.left - dp(6f), rowCy + btnH / 2f)

        chipPaint.color = if (state.stopwatchRunning) withAlpha(COLOR_AMBER, 85) else withAlpha(primaryArgb, 82)
        canvas.drawRoundRect(hubStopwatchToggleRect, btnH / 2f, btnH / 2f, chipPaint)
        badgePaint.textSize = dp(10.5f)
        badgePaint.color = Color.WHITE
        val btnBase = rowCy - (badgePaint.descent() + badgePaint.ascent()) / 2f
        canvas.drawText(if (state.stopwatchRunning) "Pausar" else "Iniciar", hubStopwatchToggleRect.centerX(), btnBase, badgePaint)

        chipPaint.color = Color.argb(32, 255, 255, 255)
        canvas.drawRoundRect(hubStopwatchResetRect, btnH / 2f, btnH / 2f, chipPaint)
        canvas.drawText("Cero", hubStopwatchResetRect.centerX(), btnBase, badgePaint)
    }

    // ---- Dibujo de iconos vectoriales ----

    private fun drawEqualizer(
        canvas: Canvas,
        startX: Float,
        cy: Float,
        primaryArgb: Int,
        secondaryArgb: Int,
        playing: Boolean
    ) {
        val barW = dp(2.7f)
        val gap = dp(2.4f)
        val maxH = dp(12.5f)
        val minH = dp(3.8f)
        for (i in 0..2) {
            val factor = if (playing) 0.5f + 0.5f * sin(eqPhase + i * 1.9f) else 0.25f + (i % 2) * 0.22f
            val h = minH + (maxH - minH) * factor
            val x = startX + i * (barW + gap)
            chipPaint.color = if (i == 1) secondaryArgb else primaryArgb
            canvas.drawRoundRect(x, cy - h / 2f, x + barW, cy + h / 2f, barW / 2f, barW / 2f, chipPaint)
        }
    }

    private fun drawCircularBitmap(canvas: Canvas, bmp: Bitmap, cx: Float, cy: Float, radius: Float) {
        iconRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        clipPath.reset()
        clipPath.addCircle(cx, cy, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawBitmap(bmp, null, iconRect, bitmapPaint)
        canvas.restore()
    }

    private fun drawRoundedBitmap(canvas: Canvas, bmp: Bitmap, rect: RectF, radius: Float) {
        clipPath.reset()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawBitmap(bmp, null, rect, bitmapPaint)
        canvas.restore()
    }

    private fun drawFloatingWindowGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.5f)
        canvas.drawRoundRect(cx - r, cy - r * 0.78f, cx + r, cy + r * 0.78f, dp(2f), dp(2f), iconPaint)
        fillGlyphPaint.color = color
        canvas.drawRoundRect(cx - r * 0.05f, cy - r * 0.05f, cx + r * 0.72f, cy + r * 0.52f, dp(1.2f), dp(1.2f), fillGlyphPaint)
    }

    private fun drawClipboardGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.6f)
        canvas.drawRoundRect(cx - r * 0.7f, cy - r * 0.72f, cx + r * 0.7f, cy + r * 0.88f, dp(2f), dp(2f), iconPaint)
        canvas.drawRoundRect(cx - r * 0.34f, cy - r * 0.98f, cx + r * 0.34f, cy - r * 0.54f, dp(1.2f), dp(1.2f), iconPaint)
    }

    private fun drawScreenshotGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.6f)
        val b = r * 0.85f
        val arm = r * 0.44f
        glyphPath.reset()
        glyphPath.moveTo(cx - b, cy - b + arm); glyphPath.lineTo(cx - b, cy - b); glyphPath.lineTo(cx - b + arm, cy - b)
        glyphPath.moveTo(cx + b - arm, cy - b); glyphPath.lineTo(cx + b, cy - b); glyphPath.lineTo(cx + b, cy - b + arm)
        glyphPath.moveTo(cx + b, cy + b - arm); glyphPath.lineTo(cx + b, cy + b); glyphPath.lineTo(cx + b - arm, cy + b)
        glyphPath.moveTo(cx - b + arm, cy + b); glyphPath.lineTo(cx - b, cy + b); glyphPath.lineTo(cx - b, cy + b - arm)
        canvas.drawPath(glyphPath, iconPaint)
    }

    private fun drawSearchGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.8f)
        canvas.drawCircle(cx - r * 0.14f, cy - r * 0.14f, r * 0.56f, iconPaint)
        canvas.drawLine(cx + r * 0.28f, cy + r * 0.28f, cx + r * 0.76f, cy + r * 0.76f, iconPaint)
    }

    private fun drawFlashlightGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.7f)
        glyphPath.reset()
        glyphPath.moveTo(cx - r * 0.52f, cy - r * 0.78f)
        glyphPath.lineTo(cx + r * 0.52f, cy - r * 0.78f)
        glyphPath.lineTo(cx + r * 0.28f, cy - r * 0.18f)
        glyphPath.lineTo(cx + r * 0.28f, cy + r * 0.82f)
        glyphPath.lineTo(cx - r * 0.28f, cy + r * 0.82f)
        glyphPath.lineTo(cx - r * 0.28f, cy - r * 0.18f)
        glyphPath.close()
        canvas.drawPath(glyphPath, iconPaint)
        fillGlyphPaint.color = color
        canvas.drawCircle(cx, cy + r * 0.22f, dp(1.2f), fillGlyphPaint)
    }

    private fun drawBellOffGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.6f)
        glyphPath.reset()
        glyphPath.moveTo(cx - r * 0.65f, cy + r * 0.45f)
        glyphPath.lineTo(cx - r * 0.5f, cy - r * 0.22f)
        glyphPath.quadTo(cx, cy - r * 0.95f, cx + r * 0.5f, cy - r * 0.22f)
        glyphPath.lineTo(cx + r * 0.65f, cy + r * 0.45f)
        glyphPath.close()
        canvas.drawPath(glyphPath, iconPaint)
        canvas.drawLine(cx - r * 0.75f, cy - r * 0.65f, cx + r * 0.75f, cy + r * 0.72f, iconPaint)
    }

    private fun drawVibrateGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.6f)
        canvas.drawRoundRect(cx - r * 0.42f, cy - r * 0.72f, cx + r * 0.42f, cy + r * 0.72f, dp(2f), dp(2f), iconPaint)
        canvas.drawLine(cx - r * 0.78f, cy - r * 0.42f, cx - r * 0.78f, cy + r * 0.42f, iconPaint)
        canvas.drawLine(cx + r * 0.78f, cy - r * 0.42f, cx + r * 0.78f, cy + r * 0.42f, iconPaint)
    }

    private fun drawSoundOnGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.6f)
        glyphPath.reset()
        glyphPath.moveTo(cx - r * 0.65f, cy + r * 0.45f)
        glyphPath.lineTo(cx - r * 0.5f, cy - r * 0.22f)
        glyphPath.quadTo(cx, cy - r * 0.95f, cx + r * 0.5f, cy - r * 0.22f)
        glyphPath.lineTo(cx + r * 0.65f, cy + r * 0.45f)
        glyphPath.close()
        canvas.drawPath(glyphPath, iconPaint)
        fillGlyphPaint.color = color
        canvas.drawCircle(cx, cy + r * 0.72f, dp(1.3f), fillGlyphPaint)
    }

    private fun drawClockGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.6f)
        canvas.drawCircle(cx, cy, r * 0.85f, iconPaint)
        canvas.drawLine(cx, cy, cx, cy - r * 0.48f, iconPaint)
        canvas.drawLine(cx, cy, cx + r * 0.36f, cy + r * 0.18f, iconPaint)
    }

    private fun drawBoltGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        fillGlyphPaint.color = color
        glyphPath.reset()
        glyphPath.moveTo(cx + r * 0.12f, cy - r * 0.92f)
        glyphPath.lineTo(cx - r * 0.62f, cy + r * 0.08f)
        glyphPath.lineTo(cx - r * 0.02f, cy + r * 0.08f)
        glyphPath.lineTo(cx - r * 0.18f, cy + r * 0.92f)
        glyphPath.lineTo(cx + r * 0.62f, cy - r * 0.08f)
        glyphPath.lineTo(cx + r * 0.04f, cy - r * 0.08f)
        glyphPath.close()
        canvas.drawPath(glyphPath, fillGlyphPaint)
    }

    private fun drawBluetoothGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.7f)
        glyphPath.reset()
        glyphPath.moveTo(cx - r * 0.45f, cy - r * 0.42f)
        glyphPath.lineTo(cx + r * 0.45f, cy + r * 0.42f)
        glyphPath.lineTo(cx, cy + r * 0.88f)
        glyphPath.lineTo(cx, cy - r * 0.88f)
        glyphPath.lineTo(cx + r * 0.45f, cy - r * 0.42f)
        glyphPath.lineTo(cx - r * 0.45f, cy + r * 0.42f)
        canvas.drawPath(glyphPath, iconPaint)
    }

    private fun drawPhoneGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.8f)
        glyphPath.reset()
        glyphPath.moveTo(cx - r * 0.55f, cy - r * 0.68f)
        glyphPath.quadTo(cx - r * 0.72f, cy + r * 0.15f, cx + r * 0.58f, cy + r * 0.68f)
        canvas.drawPath(glyphPath, iconPaint)
        fillGlyphPaint.color = color
        canvas.drawCircle(cx - r * 0.52f, cy - r * 0.58f, dp(1.7f), fillGlyphPaint)
        canvas.drawCircle(cx + r * 0.52f, cy + r * 0.58f, dp(1.7f), fillGlyphPaint)
    }

    private fun drawMusicNoteGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.6f)
        canvas.drawLine(cx + r * 0.25f, cy - r * 0.7f, cx + r * 0.25f, cy + r * 0.45f, iconPaint)
        canvas.drawLine(cx + r * 0.25f, cy - r * 0.7f, cx + r * 0.75f, cy - r * 0.45f, iconPaint)
        fillGlyphPaint.color = color
        canvas.drawCircle(cx - r * 0.12f, cy + r * 0.45f, r * 0.36f, fillGlyphPaint)
    }

    private fun drawPlayGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        fillGlyphPaint.color = color
        glyphPath.reset()
        glyphPath.moveTo(cx - r * 0.46f, cy - r * 0.76f)
        glyphPath.lineTo(cx + r * 0.76f, cy)
        glyphPath.lineTo(cx - r * 0.46f, cy + r * 0.76f)
        glyphPath.close()
        canvas.drawPath(glyphPath, fillGlyphPaint)
    }

    private fun drawPauseGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        fillGlyphPaint.color = color
        val w = r * 0.34f
        canvas.drawRoundRect(cx - r * 0.56f, cy - r * 0.72f, cx - r * 0.56f + w, cy + r * 0.72f, dp(1.4f), dp(1.4f), fillGlyphPaint)
        canvas.drawRoundRect(cx + r * 0.22f, cy - r * 0.72f, cx + r * 0.22f + w, cy + r * 0.72f, dp(1.4f), dp(1.4f), fillGlyphPaint)
    }

    private fun drawSkipGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, next: Boolean) {
        fillGlyphPaint.color = Color.WHITE
        val dir = if (next) 1f else -1f
        glyphPath.reset()
        glyphPath.moveTo(cx - dir * r * 0.65f, cy - r * 0.65f)
        glyphPath.lineTo(cx + dir * r * 0.32f, cy)
        glyphPath.lineTo(cx - dir * r * 0.65f, cy + r * 0.65f)
        glyphPath.close()
        canvas.drawPath(glyphPath, fillGlyphPaint)
        val barX = cx + dir * r * 0.42f
        val barW = r * 0.24f
        canvas.drawRoundRect(
            minOf(barX, barX + dir * barW),
            cy - r * 0.65f,
            maxOf(barX, barX + dir * barW),
            cy + r * 0.65f,
            dp(1f),
            dp(1f),
            fillGlyphPaint
        )
    }

    private fun obtainCapsuleSheenShader(
        slot: Int,
        left: Float,
        top: Float,
        sheenBottom: Float,
        colors: IntArray
    ): LinearGradient {
        val gen = cachedSpecGeneration
        val h = (sheenBottom - top).takeIf { it > 0.5f } ?: 1f
        var shader = capsuleSheenShaders[slot]
        if (shader == null ||
            capsuleSheenSpecGen[slot] != gen ||
            capsuleSheenHeight[slot] != h
        ) {
            shader = LinearGradient(0f, 0f, 0f, h, colors, null, Shader.TileMode.CLAMP)
            shaderMatrix.setTranslate(left, top)
            shader.setLocalMatrix(shaderMatrix)
            capsuleSheenShaders[slot] = shader
            capsuleSheenSpecGen[slot] = gen
            capsuleSheenHeight[slot] = h
            capsuleSheenLeft[slot] = left
            capsuleSheenTop[slot] = top
        } else if (capsuleSheenLeft[slot] != left || capsuleSheenTop[slot] != top) {
            shaderMatrix.setTranslate(left, top)
            shader.setLocalMatrix(shaderMatrix)
            capsuleSheenLeft[slot] = left
            capsuleSheenTop[slot] = top
        }
        return shader
    }

    private fun obtainCapsuleBorderShader(
        slot: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        colors: IntArray
    ): LinearGradient {
        val gen = cachedSpecGeneration
        val w = (right - left).takeIf { it > 0.5f } ?: 1f
        val h = (bottom - top).takeIf { it > 0.5f } ?: 1f
        var shader = capsuleBorderShaders[slot]
        if (shader == null ||
            capsuleBorderSpecGen[slot] != gen ||
            capsuleBorderWidth[slot] != w ||
            capsuleBorderHeight[slot] != h
        ) {
            shader = LinearGradient(0f, 0f, w, h, colors, null, Shader.TileMode.CLAMP)
            shaderMatrix.setTranslate(left, top)
            shader.setLocalMatrix(shaderMatrix)
            capsuleBorderShaders[slot] = shader
            capsuleBorderSpecGen[slot] = gen
            capsuleBorderWidth[slot] = w
            capsuleBorderHeight[slot] = h
            capsuleBorderLeft[slot] = left
            capsuleBorderTop[slot] = top
        } else if (capsuleBorderLeft[slot] != left || capsuleBorderTop[slot] != top) {
            shaderMatrix.setTranslate(left, top)
            shader.setLocalMatrix(shaderMatrix)
            capsuleBorderLeft[slot] = left
            capsuleBorderTop[slot] = top
        }
        return shader
    }

    private fun obtainSeekBarShader(
        barLeft: Float,
        barY: Float,
        progW: Float,
        primaryArgb: Int,
        secondaryArgb: Int
    ): LinearGradient {
        var shader = seekBarShader
        if (shader == null || seekBarPrimaryColor != primaryArgb || seekBarSecondaryColor != secondaryArgb) {
            seekBarGradColors[0] = primaryArgb
            seekBarGradColors[1] = secondaryArgb
            shader = LinearGradient(0f, 0f, 1f, 0f, seekBarGradColors, null, Shader.TileMode.CLAMP)
            seekBarShader = shader
            seekBarPrimaryColor = primaryArgb
            seekBarSecondaryColor = secondaryArgb
            seekBarLastLeft = Float.NaN
            seekBarLastY = Float.NaN
            seekBarLastW = Float.NaN
        }
        val spanW = progW.coerceAtLeast(1f)
        if (seekBarLastLeft != barLeft || seekBarLastY != barY || seekBarLastW != spanW) {
            shaderMatrix.setScale(spanW, 1f)
            shaderMatrix.postTranslate(barLeft, barY)
            shader.setLocalMatrix(shaderMatrix)
            seekBarLastLeft = barLeft
            seekBarLastY = barY
            seekBarLastW = spanW
        }
        return shader
    }

    private fun obtainPlaylistBgShader(index: Int, rect: RectF): LinearGradient {
        val w = rect.width().coerceAtLeast(1f)
        val h = rect.height().coerceAtLeast(1f)
        if (playlistBgShaderW != w || playlistBgShaderH != h) {
            playlistBgShaders.fill(null)
            playlistBgShaderW = w
            playlistBgShaderH = h
        }
        var shader = playlistBgShaders[index]
        if (shader == null) {
            val pair = PLAYLIST_GRADIENTS[index]
            shader = LinearGradient(0f, 0f, w, h, pair.first, pair.second, Shader.TileMode.CLAMP)
            playlistBgShaders[index] = shader
        }
        shaderMatrix.setTranslate(rect.left, rect.top)
        shader.setLocalMatrix(shaderMatrix)
        return shader
    }

    private fun obtainPlaylistScrimShader(scrimTop: Float, scrimBottom: Float): LinearGradient {
        val safeBottom = if (scrimBottom > scrimTop) scrimBottom else scrimTop + 1f
        var shader = playlistScrimShader
        if (shader == null || playlistScrimTop != scrimTop || playlistScrimBottom != safeBottom) {
            shader = LinearGradient(
                0f, scrimTop, 0f, safeBottom,
                PLAYLIST_SCRIM_COLORS,
                PLAYLIST_SCRIM_STOPS,
                Shader.TileMode.CLAMP
            )
            playlistScrimShader = shader
            playlistScrimTop = scrimTop
            playlistScrimBottom = safeBottom
        }
        return shader
    }

    private fun obtainKaraokeShader(
        lineIdx: Int,
        lineLeft: Float,
        lineW: Float,
        p0: Float,
        p1: Float,
        sungColor: Int,
        unsungColor: Int
    ): LinearGradient {
        if (lineIdx in karaokeShaders.indices) {
            val existing = karaokeShaders[lineIdx]
            if (existing != null &&
                karaokeCacheLeft[lineIdx] == lineLeft &&
                karaokeCacheWidth[lineIdx] == lineW &&
                karaokeCacheP0[lineIdx] == p0 &&
                karaokeCacheP1[lineIdx] == p1 &&
                karaokeCacheSung[lineIdx] == sungColor &&
                karaokeCacheUnsung[lineIdx] == unsungColor
            ) {
                return existing
            }
        }
        karaokeColors[0] = sungColor
        karaokeColors[1] = sungColor
        karaokeColors[2] = unsungColor
        karaokeColors[3] = unsungColor
        karaokeStops[0] = 0f
        karaokeStops[1] = p0
        karaokeStops[2] = p1
        karaokeStops[3] = 1f
        val shader = LinearGradient(
            lineLeft, 0f, lineLeft + lineW, 0f,
            karaokeColors,
            karaokeStops,
            Shader.TileMode.CLAMP
        )
        if (lineIdx in karaokeShaders.indices) {
            karaokeShaders[lineIdx] = shader
            karaokeCacheLeft[lineIdx] = lineLeft
            karaokeCacheWidth[lineIdx] = lineW
            karaokeCacheP0[lineIdx] = p0
            karaokeCacheP1[lineIdx] = p1
            karaokeCacheSung[lineIdx] = sungColor
            karaokeCacheUnsung[lineIdx] = unsungColor
        }
        return shader
    }

    private fun drawThemedCapsule(
        canvas: Canvas,
        rect: RectF,
        cornerRadius: Float,
        isOval: Boolean,
        spec: ThemeVisualSpec,
        style: PanelStyle
    ) {
        val surfaceArgb = cachedSpecSurfaceArgb
        val fillFactor = if (style == PanelStyle.LIQUID_GLASS) 0.72f else spec.panelAlpha.coerceIn(0.84f, 0.98f)
        val fillAlpha = (backgroundAlpha * fillFactor).toInt().coerceIn(120, 255)
        bgPaint.color = withAlpha(surfaceArgb, fillAlpha)
        if (isOval) {
            canvas.drawOval(rect, bgPaint)
        } else {
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)
        }

        val slot = if (isOval) 1 else 0

        // Brillo líquido superior recortado a la cápsula
        val sheenInts = cachedSheenColors
        if (sheenInts.size >= 2) {
            clipPath.reset()
            if (isOval) {
                clipPath.addOval(rect, Path.Direction.CW)
            } else {
                clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(clipPath)
            val sheenBottom = rect.top + rect.height() * if (style == PanelStyle.LIQUID_GLASS) 0.62f else 0.48f
            sheenPaint.shader = obtainCapsuleSheenShader(slot, rect.left, rect.top, sheenBottom, sheenInts)
            canvas.drawRect(rect.left, rect.top, rect.right, sheenBottom, sheenPaint)
            sheenPaint.shader = null
            canvas.restore()
        }

        // Borde especular degradado del tema
        val borderInts = cachedBorderColors
        if (borderInts.size >= 2) {
            val strokePx = dp(if (style == PanelStyle.LIQUID_GLASS) 1.35f else spec.borderWidthDp.coerceIn(0.9f, 1.5f))
            borderPaint.strokeWidth = strokePx
            borderPaint.shader = obtainCapsuleBorderShader(slot, rect.left, rect.top, rect.right, rect.bottom, borderInts)
            val inset = strokePx * 0.5f
            borderInsetRect.set(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
            if (isOval) {
                canvas.drawOval(borderInsetRect, borderPaint)
            } else {
                canvas.drawRoundRect(
                    borderInsetRect,
                    (cornerRadius - inset).coerceAtLeast(0f),
                    (cornerRadius - inset).coerceAtLeast(0f),
                    borderPaint
                )
            }
            borderPaint.shader = null
        }
    }

    private fun drawShuffleGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.55f)
        val dx = r * 0.85f
        val dy = r * 0.56f
        val arrow = r * 0.34f
        glyphPath.reset()
        // Rama superior izquierda -> inferior derecha
        glyphPath.moveTo(cx - dx, cy - dy)
        glyphPath.lineTo(cx - dx * 0.28f, cy - dy)
        glyphPath.lineTo(cx + dx * 0.28f, cy + dy)
        glyphPath.lineTo(cx + dx, cy + dy)
        // Flecha inferior derecha
        glyphPath.moveTo(cx + dx - arrow, cy + dy - arrow)
        glyphPath.lineTo(cx + dx, cy + dy)
        glyphPath.lineTo(cx + dx - arrow, cy + dy + arrow)
        // Rama inferior izquierda -> superior derecha
        glyphPath.moveTo(cx - dx, cy + dy)
        glyphPath.lineTo(cx - dx * 0.28f, cy + dy)
        glyphPath.lineTo(cx + dx * 0.28f, cy - dy)
        glyphPath.lineTo(cx + dx, cy - dy)
        // Flecha superior derecha
        glyphPath.moveTo(cx + dx - arrow, cy - dy - arrow)
        glyphPath.lineTo(cx + dx, cy - dy)
        glyphPath.lineTo(cx + dx - arrow, cy - dy + arrow)
        canvas.drawPath(glyphPath, iconPaint)
    }

    private fun drawRadioGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        fillGlyphPaint.color = color
        canvas.drawCircle(cx, cy, r * 0.22f, fillGlyphPaint)
        iconPaint.color = color
        iconPaint.strokeWidth = dp(1.5f)
        // Ondas interiores (izquierda y derecha)
        val rInner = r * 0.55f
        tempRect.set(cx - rInner, cy - rInner, cx + rInner, cy + rInner)
        canvas.drawArc(tempRect, -48f, 96f, false, iconPaint)
        canvas.drawArc(tempRect, 132f, 96f, false, iconPaint)
        // Ondas exteriores (izquierda y derecha)
        val rOuter = r * 0.92f
        tempRect.set(cx - rOuter, cy - rOuter, cx + rOuter, cy + rOuter)
        canvas.drawArc(tempRect, -54f, 108f, false, iconPaint)
        canvas.drawArc(tempRect, 126f, 108f, false, iconPaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    companion object {
        private const val COLOR_GREEN = 0xFF34D399.toInt()
        private const val COLOR_BLUE = 0xFF38BDF8.toInt()
        private const val COLOR_AMBER = 0xFFFBBF24.toInt()
        private const val COLOR_CORAL = 0xFFFB7185.toInt()

        private val HUB_ACTIONS = arrayOf(
            IslandHubAction.SPOTLIGHT,
            IslandHubAction.FLASHLIGHT,
            IslandHubAction.SILENT,
            IslandHubAction.SCREENSHOT,
            IslandHubAction.CLIPBOARD,
            IslandHubAction.DO_NOT_DISTURB
        )

        private val PLAYLIST_SCRIM_COLORS = intArrayOf(
            Color.TRANSPARENT,
            Color.argb(145, 0, 0, 0),
            Color.argb(225, 0, 0, 0)
        )
        private val PLAYLIST_SCRIM_STOPS = floatArrayOf(0f, 0.55f, 1f)

        private val PLAYLIST_GRADIENTS = listOf(
            0xFF1DB954.toInt() to 0xFF0E4D2A.toInt(),
            0xFF7C3AED.toInt() to 0xFF312E81.toInt(),
            0xFF0284C7.toInt() to 0xFF1E3A5F.toInt(),
            0xFFE11D48.toInt() to 0xFF581C37.toInt(),
            0xFFD97706.toInt() to 0xFF5B2C06.toInt(),
            0xFF0D9488.toInt() to 0xFF134E4A.toInt()
        )
    }
}
