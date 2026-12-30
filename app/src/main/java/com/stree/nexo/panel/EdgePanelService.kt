package com.stree.nexo.panel

import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.stree.nexo.ActivatorControlsActivity
import com.stree.nexo.MainActivity
import com.stree.nexo.QuickClipActivity
import com.stree.nexo.R
import com.stree.nexo.SearchActivity
import com.stree.nexo.FloatingWindowMenuActivity
import com.stree.nexo.SpotlightSearchActivity
import com.stree.nexo.data.CallPulse
import com.stree.nexo.data.ClipboardHistoryStore
import com.stree.nexo.data.EdgeGesture
import com.stree.nexo.data.EdgeGestureAction
import com.stree.nexo.data.Haptics
import com.stree.nexo.data.LastAppNavigator
import com.stree.nexo.data.NotificationPulse
import com.stree.nexo.data.PanelSide
import com.stree.nexo.data.PinnedPlaylist
import com.stree.nexo.data.Prefs
import com.stree.nexo.data.PreviousAppTarget
import com.stree.nexo.data.RecentArtistMix
import com.stree.nexo.data.UsageStore
import com.stree.nexo.floating.FloatingAppBubbleController
import com.stree.nexo.floating.FloatingWindowRegistry
import com.stree.nexo.media.IslandShortcutItem
import com.stree.nexo.media.LyricsTrack
import com.stree.nexo.media.MediaControlService
import com.stree.nexo.media.PlaylistMetadata
import com.stree.nexo.media.SongLyrics
import com.stree.nexo.media.fetchLyrics
import com.stree.nexo.media.NowPlaying
import androidx.compose.ui.graphics.toArgb
import com.stree.nexo.search.ItemLauncher
import com.stree.nexo.ui.theme.visualSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.math.abs

class EdgePanelService : Service() {
    private val floatingWidget by lazy { com.stree.nexo.widget.FloatingWidgetController(this) }
    private val floatingBubble by lazy {
        FloatingAppBubbleController(this) { startSplit -> openFloatingWindowMenu(startSplit) }
    }

    private lateinit var windowManager: WindowManager
    private var handleView: EdgeHandleView? = null
    private lateinit var layoutParams: WindowManager.LayoutParams
    private var idleWidthPx = 0
    private var idleHeightPx = 0

    // Isla Dinámica superior (OLED negra)
    private var islandView: DynamicIslandView? = null
    private var islandParams: WindowManager.LayoutParams? = null
    private var islandWindowManager: WindowManager? = null
    private var islandUsingAccessibilityOverlay = false
    private var islandTemporaryAlert = false
    private var islandMediaExpanded = false
    private var islandHubExpanded = false
    private var islandNotificationExpanded = false
    private var mediaHiddenWhilePaused = false
    private var currentPlayback: NowPlaying? = null
    private var currentPlaybackIcon: Bitmap? = null
    private var currentPlaybackPkg: String? = null
    private var currentPlayerShortcuts: List<IslandShortcutItem> = emptyList()
    private var currentCall: CallPulse? = null
    private var playbackJob: Job? = null
    private var lyricsJob: Job? = null
    private var playlistArtJob: Job? = null
    private var recentMixJob: Job? = null
    private var lastRecordedMixKey: String? = null
    private var lyricsTrack: LyricsTrack? = null
    private var lyricsTrackKey: String? = null
    private var songLyrics: SongLyrics? = null
    private var lyricsStatus = ""
    private var lyricsPage = 0
    private var lyricsUserHiddenForKey: String? = null
    private val lyricsCache = object : LinkedHashMap<String, SongLyrics>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SongLyrics>?): Boolean = size > 6
    }

    // Cronómetro integrado en la Isla Dinámica
    private var stopwatchRunning = false
    private var stopwatchStartElapsed = 0L
    private var stopwatchAccumulatedMs = 0L

    // Receptores del sistema (batería, modo de sonido, audio Bluetooth y desbloqueo)
    private var systemReceiverRegistered = false
    private var audioCallbackRegistered = false
    private var audioCallbackPrimed = false
    private var lastKnownRingerMode = -1
    private var lastPluggedState = -1
    private var lastChargingAlertMs = 0L
    private var wasMediaActivelyPlaying = false
    private var lastMediaPausedKey: String? = null
    private var activeNotifKey: String? = null
    private var latestIslandNotification: NotificationPulse? = null
    private var isScreenInteractive = true
    private var screenWasOff = false
    private var lastUnlockOpenMs = 0L

    @Volatile
    private var cachedPinnedPlaylists: List<PinnedPlaylist>? = null
    @Volatile
    private var cachedRecentArtistMixes: List<RecentArtistMix>? = null

    private fun invalidatePlaylistCache() {
        cachedPinnedPlaylists = null
        cachedRecentArtistMixes = null
    }

    private val autoOpenUnlockRunnable = Runnable {
        if (isPausedForPrivacy) return@Runnable
        if (!Prefs.autoOpenOnUnlock(this)) return@Runnable
        if (!Settings.canDrawOverlays(this)) return@Runnable
        if (panelUiVisible || hostUiVisible) return@Runnable
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) return@Runnable
        val audioMode = getSystemService(AudioManager::class.java)?.mode
        if (audioMode == AudioManager.MODE_IN_CALL || audioMode == AudioManager.MODE_RINGTONE) return@Runnable

        val now = SystemClock.elapsedRealtime()
        if (now - lastUnlockOpenMs < 1_500L) return@Runnable
        lastUnlockOpenMs = now

        if (Prefs.autoOpenOnUnlockSpotlight(this)) {
            openSpotlight()
        } else {
            openPanel()
        }
    }

    private fun scheduleAutoOpenOnUnlock() {
        if (!Prefs.autoOpenOnUnlock(this)) return
        gestureHandler.removeCallbacks(autoOpenUnlockRunnable)
        // Breve pausa para que termine la animación de desbloqueo sin cancelar el panel ni el teclado.
        gestureHandler.postDelayed(autoOpenUnlockRunnable, 280L)
    }

    private fun showChargingIslandAlert(batteryPct: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastChargingAlertMs < 2_500L) return
        lastChargingAlertMs = now
        showIslandAlert(
            IslandDisplayState(
                mode = IslandMode.CHARGING,
                title = "Cargando",
                batteryPercent = batteryPct
            ),
            durationMs = 3_600L
        )
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    screenWasOff = true
                    gestureHandler.removeCallbacks(autoOpenUnlockRunnable)
                    gestureHandler.removeCallbacks(islandLiveTickRunnable)
                    islandView?.setScreenInteractive(false)
                    handleView?.setScreenInteractive(false)
                    floatingBubble.setScreenInteractive(false)
                    if (Prefs.dynamicIslandHideOnLock(this@EdgePanelService)) collapseIslandExpansion()
                }
                Intent.ACTION_USER_PRESENT -> {
                    isScreenInteractive = true
                    screenWasOff = false
                    islandView?.setScreenInteractive(true)
                    handleView?.setScreenInteractive(true)
                    floatingBubble.setScreenInteractive(true)
                    if (Prefs.dynamicIslandHideOnLock(this@EdgePanelService)) refreshIslandIdleState()
                    scheduleAutoOpenOnUnlock()
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenInteractive = true
                    islandView?.setScreenInteractive(true)
                    handleView?.setScreenInteractive(true)
                    floatingBubble.setScreenInteractive(true)
                    // En equipos sin bloqueo de pantalla Android no envía ACTION_USER_PRESENT.
                    val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
                    if (screenWasOff && !locked) {
                        screenWasOff = false
                        scheduleAutoOpenOnUnlock()
                    }
                    refreshIslandIdleState()
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    lastPluggedState = 1
                    val sticky = runCatching {
                        registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    }.getOrNull()
                    val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
                    val pct = if (level >= 0) (level * 100) / scale else readBatteryPercent()
                    showChargingIslandAlert(pct)
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    lastPluggedState = 0
                }
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    if (islandHubExpanded) refreshIslandIdleState()
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION,
                "android.media.INTERNAL_RINGER_MODE_CHANGED_ACTION" -> {
                    val mode = intent.getIntExtra(
                        AudioManager.EXTRA_RINGER_MODE,
                        getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
                    )
                    if (lastKnownRingerMode == -1) {
                        lastKnownRingerMode = mode
                        return
                    }
                    if (mode == lastKnownRingerMode) return
                    lastKnownRingerMode = mode
                    if (islandHubExpanded) {
                        refreshIslandIdleState()
                    } else {
                        showIslandAlert(
                            IslandDisplayState(
                                mode = IslandMode.RINGER_MODE,
                                ringerMode = mode
                            ),
                            durationMs = 2_800L
                        )
                    }
                }
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (!audioCallbackPrimed) {
                audioCallbackPrimed = true
                return
            }
            val bt = addedDevices?.firstOrNull { dev ->
                dev.isSink && (
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
                        dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
                    )
            } ?: return
            val name = bt.productName?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: "Audífonos Bluetooth"
            showIslandAlert(
                IslandDisplayState(
                    mode = IslandMode.BLUETOOTH,
                    title = name
                ),
                durationMs = 3_800L
            )
        }
    }

    private var downRawX = 0f
    private var downRawY = 0f
    private var rejectedGesture = false
    private var doubleTapHandled = false
    private val gestureHandler = Handler(Looper.getMainLooper())
    private val gestureScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pullInwardActive = false
    private var downDuringLiveAlert = false
    private var pullDownRecentsTriggered = false
    private var pullRecentsHighlighted = false
    private var pullStartY = 0f
    private var pullBackTickPlayed = false
    private var dualSelectorPending = false
    private var pullArmed = false
    private var pullTriggered = false
    private var lastBackAccessibilityHintMs = 0L

    private var cachedPreviousTarget: PreviousAppTarget? = null
    private var cachedPreviousIcon: Bitmap? = null
    private var prefetchPreviousJob: Job? = null

    private var lastCopyAlertMs = 0L
    private var lastShotAlertMs = 0L
    private var lastSeenScreenshotUri: Uri? = null
    private var screenshotObserverRegistered = false
    private var clipboardListenerRegistered = false
    private var torchCallbackRegistered = false
    private var torchCameraId: String? = null
    private var torchEnabled = false

    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        val now = System.currentTimeMillis()
        if (now - lastCopyAlertMs < 900L) return@OnPrimaryClipChangedListener
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = runCatching { cm?.primaryClip }.getOrNull()
        if (ClipboardHistoryStore.isSensitiveClip(clip)) return@OnPrimaryClipChangedListener
        if (ClipboardHistoryStore.readSystemClipboard(applicationContext) != null) {
            triggerCopyAlert()
        }
    }

    private val screenshotCheckRunnable = Runnable {
        if (!ClipboardHistoryStore.hasScreenshotPermission(this)) return@Runnable
        gestureScope.launch {
            val latest = withContext(Dispatchers.IO) {
                ClipboardHistoryStore.queryLatestScreenshot(this@EdgePanelService)
            } ?: return@launch
            val isNew = latest.uri != lastSeenScreenshotUri
            val isRecent = (System.currentTimeMillis() - latest.timestamp) in -5_000L..20_000L
            if (isNew) {
                lastSeenScreenshotUri = latest.uri
                if (isRecent) {
                    triggerScreenshotAlert(alreadyQueried = true)
                }
            }
        }
    }

    private val screenshotObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            super.onChange(selfChange, uri)
            gestureHandler.removeCallbacks(screenshotCheckRunnable)
            gestureHandler.postDelayed(screenshotCheckRunnable, 1_100L)
        }
    }

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId || torchCameraId == null) {
                torchCameraId = cameraId
                torchEnabled = enabled
                if (islandHubExpanded) refreshIslandIdleState()
            }
        }
    }

    private val collapseAlertRunnable = Runnable {
        collapseLiveAlert()
    }

    private val islandAlertTimeoutRunnable = Runnable {
        islandTemporaryAlert = false
        islandNotificationExpanded = false
        activeNotifKey = null
        refreshIslandIdleState()
    }

    private val islandExpandTimeoutRunnable = Runnable {
        islandTemporaryAlert = false
        islandMediaExpanded = false
        islandHubExpanded = false
        islandNotificationExpanded = false
        activeNotifKey = null
        refreshIslandIdleState()
    }

    private val mediaPauseHideRunnable = Runnable {
        if (currentPlayback?.playing != true && !(islandMediaExpanded && isLyricsCurrentlyOpen())) {
            wasMediaActivelyPlaying = false
            mediaHiddenWhilePaused = true
            islandMediaExpanded = false
            refreshIslandIdleState()
        }
    }

    private var cachedArtKey: Int = 0
    private var cachedArtPalette: Pair<Int, Int>? = null

    private val islandLiveTickRunnable = object : Runnable {
        override fun run() {
            if (!isScreenInteractive) return
            val view = islandView ?: return
            val mode = view.mode
            val mediaPlaying = currentPlayback?.playing == true
            val needsFastTick = (mode == IslandMode.EXPANDED_MEDIA && mediaPlaying) ||
                mode == IslandMode.CALL ||
                mode == IslandMode.STOPWATCH ||
                (mode == IslandMode.EXPANDED_HUB && stopwatchRunning)
            val needsSlowTick = mode == IslandMode.SILENT_TIMER
            if (needsFastTick) {
                if (!view.isUserSeeking) {
                    refreshIslandIdleState()
                }
                val interval = when {
                    mode == IslandMode.EXPANDED_MEDIA && isLyricsCurrentlyOpen() -> 200L
                    mode == IslandMode.EXPANDED_MEDIA -> 500L
                    else -> 1_000L
                }
                gestureHandler.postDelayed(this, interval)
            } else if (needsSlowTick) {
                refreshIslandIdleState()
                gestureHandler.postDelayed(this, 30_000L)
            }
        }
    }

    private val armDualSelectorAction = Runnable {
        if (pullInwardActive && dualSelectorPending && !pullTriggered && !pullArmed) {
            dualSelectorPending = false
            pullArmed = true
            pullRecentsHighlighted = false
            gestureHandler.removeCallbacks(collapseAlertRunnable)
            setOverlayExpanded(true)
            handleView?.showLastAppPreview(
                appIcon = cachedPreviousIcon,
                holdDurationMs = HOLD_DELAY_MS,
                recentsSelected = false
            )
            if (cachedPreviousIcon == null) {
                prefetchPreviousApp(updatePreview = true)
            }
            Haptics.perform(this)
            gestureHandler.removeCallbacks(holdAction)
            gestureHandler.postDelayed(holdAction, HOLD_DELAY_MS)
        }
    }

    private val holdAction = Runnable {
        if (pullArmed && !pullTriggered && !pullRecentsHighlighted) {
            pullTriggered = true
            Haptics.perform(this, strong = true)
            collapseLiveAlert()
            executeGesture(EdgeGesture.PULL_HOLD)
        }
    }

    private val touchSlop: Int by lazy {
        ViewConfiguration.get(this).scaledTouchSlop
    }

    private val tapDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent) = true

            override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
                if (!rejectedGesture && !pullTriggered && !doubleTapHandled) {
                    if (notificationPreviewView != null) {
                        Haptics.perform(this@EdgePanelService)
                        dismissNotificationPreviewAndCollapse()
                        return true
                    }
                    val view = handleView
                    if (view != null && view.isShowingLiveAlert()) {
                        handleLiveAlertTap(view.liveMode)
                    } else {
                        executeGesture(EdgeGesture.SINGLE_TAP)
                    }
                }
                return true
            }

            override fun onDoubleTap(event: MotionEvent): Boolean {
                doubleTapHandled = true
                dualSelectorPending = false
                gestureHandler.removeCallbacks(armDualSelectorAction)
                gestureHandler.removeCallbacks(holdAction)
                if (notificationPreviewView != null) {
                    Haptics.perform(this@EdgePanelService)
                    dismissNotificationPreviewAndCollapse()
                    return true
                }
                val view = handleView
                if (view != null && view.isShowingLiveAlert() && view.liveMode == EdgeLiveMode.NOTIFICATION &&
                    Prefs.edgeNotificationDoubleTapPreview(this@EdgePanelService)
                ) {
                    Haptics.perform(this@EdgePanelService)
                    showNotificationPreviewFromEdge()
                    return true
                }
                collapseLiveAlert()
                executeGesture(EdgeGesture.DOUBLE_TAP)
                return true
            }
        }).apply { setIsLongpressEnabled(false) }
    }

    private val restoreSoundRunnable = Runnable {
        SoundControl.restoreIfExpired(applicationContext)
        refreshIslandIdleState()
    }

    private fun rescheduleSilentTimer() {
        gestureHandler.removeCallbacks(restoreSoundRunnable)
        val until = Prefs.silentUntilMillis(this)
        if (until <= 0L) {
            refreshIslandIdleState()
            return
        }
        val remaining = until - System.currentTimeMillis()
        if (remaining <= 0L) {
            SoundControl.restoreIfExpired(applicationContext)
            refreshIslandIdleState()
        } else {
            gestureHandler.postDelayed(restoreSoundRunnable, remaining)
            refreshIslandIdleState()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForegroundNotification()
        isScreenInteractive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        currentCall = ClipboardHistoryStore.activeCall
        lastKnownRingerMode = getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        if (!isPausedForPrivacy && Prefs.isPanelEnabled(this)) {
            addHandle()
            setupDynamicIsland()
        }
        rescheduleSilentTimer()
        registerClipboardObserver()
        registerScreenshotObserver()
        registerTorchCallback()
        registerSystemIslandObservers()
        observeMediaPlayback()

        setHandleVisible(!isPausedForPrivacy && !hostUiVisible && !panelUiVisible)
        floatingBubble.setScreenInteractive(isScreenInteractive)
        floatingBubble.setSuppressed(isPausedForPrivacy || hostUiVisible || panelUiVisible)
        if (!isPausedForPrivacy) {
            floatingBubble.sync()
        }
        gestureScope.launch(Dispatchers.IO) {
            runCatching { com.stree.nexo.data.SearchRepository(applicationContext).prewarmIfNeeded() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isPausedForPrivacy) {
            refreshIslandIdleState()
            floatingBubble.sync()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TOGGLE_PAUSE) {
            val targetPaused = if (intent.hasExtra(EXTRA_PAUSED)) {
                intent.getBooleanExtra(EXTRA_PAUSED, !isPausedForPrivacy)
            } else {
                !isPausedForPrivacy
            }
            applyPrivacyPauseState(targetPaused)
            return START_STICKY
        }
        if (intent?.action == ACTION_OPEN_ACCESSIBILITY) {
            startOverlayActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return START_STICKY
        }
        if (intent?.action == ACTION_REFRESH) {
            invalidatePlaylistCache()
            if (!isPausedForPrivacy && Prefs.isPanelEnabled(this)) {
                addHandle()
                setupDynamicIsland()
                floatingBubble.sync()
            } else if (isPausedForPrivacy) {
                removeHandle()
                removeDynamicIsland()
                floatingBubble.setSuppressed(true)
            }
            registerScreenshotObserver()
            updateForegroundNotification()
        }
        if (intent?.action == ACTION_SYNC_BUBBLE) {
            floatingBubble.setSuppressed(isPausedForPrivacy || hostUiVisible || panelUiVisible)
            if (!isPausedForPrivacy) {
                floatingBubble.sync()
            }
        }
        if (intent?.action == ACTION_WIDGET && !isPausedForPrivacy) intent.getStringExtra("item_id")?.let { id ->
            runCatching { floatingWidget.show(id) }
                .onFailure { Toast.makeText(this, "No se pudo abrir el widget", Toast.LENGTH_SHORT).show() }
        }
        rescheduleSilentTimer()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        playbackJob?.cancel()
        unregisterObservers()
        gestureHandler.removeCallbacksAndMessages(null)
        gestureScope.cancel()
        floatingWidget.close()
        floatingBubble.hide()
        hideNotificationPreviewPopup()
        removeDynamicIsland()
        removeHandle()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun registerSystemIslandObservers() {
        if (!systemReceiverRegistered) {
            runCatching {
                lastKnownRingerMode = getSystemService(AudioManager::class.java)?.ringerMode
                    ?: AudioManager.RINGER_MODE_NORMAL
                val stickyBattery = runCatching {
                    registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                }.getOrNull()
                lastPluggedState = stickyBattery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0

                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_POWER_CONNECTED)
                    addAction(Intent.ACTION_POWER_DISCONNECTED)
                    addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                    addAction("android.media.INTERNAL_RINGER_MODE_CHANGED_ACTION")
                    addAction(Intent.ACTION_USER_PRESENT)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(systemReceiver, filter, RECEIVER_NOT_EXPORTED)
                } else {
                    registerReceiver(systemReceiver, filter)
                }
                systemReceiverRegistered = true
            }
        }
        if (!audioCallbackRegistered) {
            runCatching {
                audioCallbackPrimed = false
                getSystemService(AudioManager::class.java)
                    ?.registerAudioDeviceCallback(audioDeviceCallback, gestureHandler)
                audioCallbackRegistered = true
            }
        }
    }

    private fun readBatteryPercent(): Int {
        val bm = getSystemService(BatteryManager::class.java)
        val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        if (cap in 0..100) return cap
        val sticky = runCatching { registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return if (level >= 0 && scale > 0) (level * 100) / scale else 0
    }

    private fun isDeviceLocked(): Boolean =
        runCatching { getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true }
            .getOrDefault(false)

    private fun isLandscapeHidden(): Boolean =
        Prefs.dynamicIslandHideLandscape(this) &&
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun observeMediaPlayback() {
        playbackJob?.cancel()
        playbackJob = gestureScope.launch {
            MediaControlService.playback.collectLatest { playing ->
                currentPlayback = playing
                val pkg = playing?.packageName?.takeIf { it.isNotBlank() }
                if (pkg != currentPlaybackPkg) {
                    currentPlaybackPkg = pkg
                    if (pkg != null) {
                        val (iconBmp, shortcuts) = withContext(Dispatchers.IO) {
                            val ico = runCatching {
                                packageManager.getApplicationIcon(pkg).toBitmap(72, 72)
                            }.getOrNull()
                            val sc = MediaControlService.loadPlayerShortcuts(applicationContext, pkg)
                            ico to sc
                        }
                        currentPlaybackIcon = iconBmp
                        currentPlayerShortcuts = shortcuts
                    } else {
                        currentPlaybackIcon = null
                        currentPlayerShortcuts = emptyList()
                    }
                }

                // Pre-carga automática de letras en segundo plano sin perderlas al colapsar la isla
                val track = playing?.lyricsTrack()
                if (track != null && Prefs.dynamicIslandLyricsEnabled(this@EdgePanelService)) {
                    prefetchLyricsIfNeeded(track)
                } else if (playing == null) {
                    lyricsJob?.cancel()
                    lyricsJob = null
                    lyricsTrack = null
                    lyricsTrackKey = null
                    songLyrics = null
                    lyricsStatus = ""
                    lyricsPage = 0
                }

                // Auto-aprender mixes recientes con carátula real del artista
                if (playing != null && playing.albumArt != null && playing.artist.isNotBlank()) {
                    recordRecentArtistMixAsync(playing)
                }

                when {
                    playing == null -> {
                        gestureHandler.removeCallbacks(mediaPauseHideRunnable)
                        wasMediaActivelyPlaying = false
                        mediaHiddenWhilePaused = false
                        islandMediaExpanded = false
                        lastMediaPausedKey = null
                    }
                    playing.playing -> {
                        gestureHandler.removeCallbacks(mediaPauseHideRunnable)
                        wasMediaActivelyPlaying = true
                        mediaHiddenWhilePaused = false
                        lastMediaPausedKey = null
                    }
                    else -> {
                        // Si la sesión ya estaba pausada (no venía sonando), ocultarla de inmediato
                        if (!wasMediaActivelyPlaying) {
                            gestureHandler.removeCallbacks(mediaPauseHideRunnable)
                            mediaHiddenWhilePaused = true
                            islandMediaExpanded = false
                        } else {
                            val pauseKey = "${playing.packageName}|${playing.title}"
                            if (pauseKey != lastMediaPausedKey) {
                                lastMediaPausedKey = pauseKey
                                gestureHandler.removeCallbacks(mediaPauseHideRunnable)
                                val keepPaused = Prefs.dynamicIslandMediaKeepPaused(this@EdgePanelService)
                                val hideDelay = when {
                                    keepPaused -> 15_000L
                                    islandMediaExpanded -> 2_800L
                                    else -> 1_600L
                                }
                                gestureHandler.postDelayed(mediaPauseHideRunnable, hideDelay)
                            }
                        }
                    }
                }

                val albumAccent = if (playing?.playing == true) {
                    extractAlbumPalette(playing.albumArt)?.first
                } else {
                    null
                }
                handleView?.setMusicPlaying(playing?.playing == true, albumAccent)

                if (!islandTemporaryAlert && !islandHubExpanded && !islandNotificationExpanded) {
                    refreshIslandIdleState()
                }
            }
        }
    }

    private fun setupDynamicIsland() {
        removeDynamicIsland()
        if (isPausedForPrivacy) return
        val accWm = SplitScreenService.overlayWindowManager()
        val canAttachOverlay = accWm != null || Settings.canDrawOverlays(this)
        if (!canAttachOverlay || !Prefs.dynamicIslandEnabled(this)) return

        val params = WindowManager.LayoutParams(
            dp(Prefs.dynamicIslandIdleWidth(this)),
            dp(Prefs.dynamicIslandIdleHeight(this)),
            if (accWm != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = dp(Prefs.dynamicIslandHorizontalOffset(this@EdgePanelService))
            y = dp(Prefs.dynamicIslandTopOffset(this@EdgePanelService))
            // Imprescindible para flotar y recibir toques sobre la barra de estado y cámara en TODAS las apps
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val view = DynamicIslandView(this).apply {
            visibility = View.GONE
            setScreenInteractive(isScreenInteractive)
            listener = object : IslandInteractionListener {
                override fun onTapMain(mode: IslandMode) = handleIslandMainTap(mode)
                override fun onDoubleTap(mode: IslandMode) = handleIslandDoubleTap()
                override fun onLongPress(mode: IslandMode) = handleIslandLongPress(mode)
                override fun onSwipeDown(mode: IslandMode) = handleIslandSwipeDown(mode)
                override fun onSwipeUpDismiss() = handleIslandSwipeUp()
                override fun onSwipeHorizontalDismiss() = handleIslandHorizontalDismiss()
                override fun onTapSatellite(satellite: IslandSatellite) = handleSatelliteTap(satellite)
                override fun onMediaPrev() {
                    Haptics.perform(this@EdgePanelService)
                    currentPlayback?.controller?.transportControls?.skipToPrevious()
                    scheduleExpandAutoCollapse(8_000L)
                }
                override fun onMediaPlayPause() {
                    Haptics.perform(this@EdgePanelService)
                    val now = currentPlayback ?: return
                    if (now.playing) {
                        now.controller.transportControls.pause()
                        gestureHandler.removeCallbacks(mediaPauseHideRunnable)
                        val delay = if (Prefs.dynamicIslandMediaKeepPaused(this@EdgePanelService)) 15_000L else 2_400L
                        gestureHandler.postDelayed(mediaPauseHideRunnable, delay)
                        scheduleExpandAutoCollapse(8_000L)
                    } else {
                        mediaHiddenWhilePaused = false
                        now.controller.transportControls.play()
                        scheduleExpandAutoCollapse(8_000L)
                    }
                }
                override fun onMediaNext() {
                    Haptics.perform(this@EdgePanelService)
                    currentPlayback?.controller?.transportControls?.skipToNext()
                    scheduleExpandAutoCollapse(8_000L)
                }
                override fun onMediaSeekTo(fraction: Float) {
                    val now = currentPlayback ?: return
                    if (now.durationMs <= 0L) return
                    Haptics.perform(this@EdgePanelService)
                    val targetMs = (now.durationMs * fraction.coerceIn(0f, 1f)).toLong()
                    runCatching { now.controller.transportControls.seekTo(targetMs) }
                    scheduleExpandAutoCollapse(8_000L)
                }
                override fun onMediaShuffle() {
                    Haptics.perform(this@EdgePanelService)
                    if (MediaControlService.toggleShuffle()) {
                        scheduleExpandAutoCollapse(8_000L)
                    } else {
                        val now = currentPlayback
                        collapseIslandExpansion()
                        MediaControlService.playArtistRadio(
                            this@EdgePanelService,
                            now?.artist,
                            now?.title,
                            now?.packageName
                        )
                    }
                }
                override fun onMediaArtistRadio() {
                    Haptics.perform(this@EdgePanelService)
                    val now = currentPlayback
                    collapseIslandExpansion()
                    MediaControlService.playArtistRadio(
                        this@EdgePanelService,
                        now?.artist,
                        now?.title,
                        now?.packageName
                    )
                }
                override fun onMediaLyrics() = toggleLyrics()
                override fun onMediaLyricsPage(delta: Int) {
                    val size = songLyrics?.plain?.size ?: return
                    lyricsPage = (lyricsPage + delta).coerceIn(0, (size - 1) / 2)
                    refreshIslandIdleState()
                }
                override fun onMediaOpenApp() {
                    Haptics.perform(this@EdgePanelService)
                    collapseIslandExpansion()
                    MediaControlService.openPlayingApp(this@EdgePanelService)
                }
                override fun onMediaOpenFloating() {
                    Haptics.perform(this@EdgePanelService)
                    collapseIslandExpansion()
                    val pkg = currentPlayback?.packageName
                    if (!pkg.isNullOrBlank()) {
                        if (!ItemLauncher.launchPackageFloating(this@EdgePanelService, pkg)) {
                            MediaControlService.openPlayingApp(this@EdgePanelService)
                        }
                    } else {
                        MediaControlService.openPlayingApp(this@EdgePanelService)
                    }
                }
                override fun onMediaSwipeSkip(next: Boolean) {
                    Haptics.perform(this@EdgePanelService)
                    val controls = currentPlayback?.controller?.transportControls ?: return
                    if (next) controls.skipToNext() else controls.skipToPrevious()
                }
                override fun onPlaylistCardTap(card: IslandPlaylistCard) {
                    Haptics.perform(this@EdgePanelService)
                    val qId = card.queueId
                    when {
                        qId != null -> {
                            MediaControlService.skipToQueueItem(qId)
                            scheduleExpandAutoCollapse(8_000L)
                        }
                        !card.shortcutPackage.isNullOrBlank() && !card.shortcutId.isNullOrBlank() -> {
                            collapseIslandExpansion()
                            if (!MediaControlService.launchPlayerShortcut(
                                    this@EdgePanelService,
                                    card.shortcutPackage,
                                    card.shortcutId
                                )
                            ) {
                                MediaControlService.openPlayingApp(this@EdgePanelService)
                            }
                        }
                        !card.url.isNullOrBlank() -> {
                            collapseIslandExpansion()
                            PlaylistMetadata.openPlaylist(this@EdgePanelService, card.url)
                        }
                        !card.artistQuery.isNullOrBlank() -> {
                            collapseIslandExpansion()
                            MediaControlService.playArtistRadio(
                                this@EdgePanelService,
                                card.artistQuery,
                                null,
                                card.packageName ?: currentPlayback?.packageName
                            )
                        }
                    }
                }
                override fun onPlaylistAddTap() {
                    Haptics.perform(this@EdgePanelService)
                    collapseIslandExpansion()
                    startOverlayActivity(
                        Intent(this@EdgePanelService, MainActivity::class.java).apply {
                            putExtra("open_settings", true)
                            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                    )
                }
                override fun onNotificationOpenFloating() {
                    val pulse = recentIslandNotification() ?: return
                    if (isDeviceLocked()) return
                    collapseIslandAllTemp()
                    openLatestNotification(pulse)
                }
                override fun onNotificationQuickAction(index: Int) {
                    Haptics.perform(this@EdgePanelService)
                    if (isDeviceLocked()) return
                    val action = recentIslandNotification()?.actions?.getOrNull(index)
                    collapseIslandAllTemp()
                    if (action != null) {
                        runCatching { sendNotificationActionPendingIntent(action.intent) }
                            .onFailure { Toast.makeText(this@EdgePanelService, "No se pudo ejecutar ${action.title}", Toast.LENGTH_SHORT).show() }
                    }
                }
                override fun onHubAction(action: IslandHubAction) = handleHubAction(action)
                override fun onOutsideTouch() {
                    if (islandMediaExpanded || islandHubExpanded || islandNotificationExpanded) {
                        collapseIslandExpansion()
                    }
                }
            }
        }

        islandView = view
        islandParams = params

        // Preferir TYPE_ACCESSIBILITY_OVERLAY (queda por encima de la barra de estado en TODAS las apps)
        var attached = false
        if (accWm != null) {
            attached = runCatching {
                accWm.addView(view, params)
                islandWindowManager = accWm
                islandUsingAccessibilityOverlay = true
                true
            }.getOrDefault(false)
        }
        if (!attached && Settings.canDrawOverlays(this)) {
            params.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            attached = runCatching {
                windowManager.addView(view, params)
                islandWindowManager = windowManager
                islandUsingAccessibilityOverlay = false
                true
            }.getOrDefault(false)
        }
        if (attached) {
            refreshIslandIdleState()
        } else {
            islandView = null
            islandParams = null
            islandWindowManager = null
            islandUsingAccessibilityOverlay = false
        }
    }

    private fun removeDynamicIsland() {
        clearLyrics()
        gestureHandler.removeCallbacks(islandAlertTimeoutRunnable)
        gestureHandler.removeCallbacks(islandExpandTimeoutRunnable)
        gestureHandler.removeCallbacks(islandLiveTickRunnable)
        gestureHandler.removeCallbacks(mediaPauseHideRunnable)
        islandTemporaryAlert = false
        islandMediaExpanded = false
        islandHubExpanded = false
        islandNotificationExpanded = false
        val view = islandView
        val hostWm = islandWindowManager ?: windowManager
        islandView = null
        islandParams = null
        islandWindowManager = null
        islandUsingAccessibilityOverlay = false
        if (view != null) {
            runCatching { hostWm.removeView(view) }
        }
    }

    private fun collapseIslandExpansion() {
        gestureHandler.removeCallbacks(islandAlertTimeoutRunnable)
        gestureHandler.removeCallbacks(islandExpandTimeoutRunnable)
        islandTemporaryAlert = false
        islandMediaExpanded = false
        islandHubExpanded = false
        islandNotificationExpanded = false
        activeNotifKey = null
        refreshIslandIdleState()
    }

    private fun collapseIslandAllTemp() {
        gestureHandler.removeCallbacks(islandAlertTimeoutRunnable)
        gestureHandler.removeCallbacks(islandExpandTimeoutRunnable)
        islandTemporaryAlert = false
        islandMediaExpanded = false
        islandHubExpanded = false
        islandNotificationExpanded = false
        activeNotifKey = null
        refreshIslandIdleState()
    }

    private fun handleIslandDoubleTap() {
        Haptics.perform(this, strong = true)
        collapseIslandAllTemp()
        val wasVisible = islandView?.visibility == View.VISIBLE
        if (wasVisible) {
            islandView?.visibility = View.INVISIBLE
        }
        gestureHandler.postDelayed({
            val ok = SplitScreenService.performTakeScreenshot()
            if (wasVisible) {
                islandView?.visibility = View.VISIBLE
            }
            if (!ok) {
                promptAccessibilityNeeded()
            }
        }, 140L)
    }

    private fun handleIslandMainTap(mode: IslandMode) {
        Haptics.perform(this)
        when (mode) {
            IslandMode.IDLE_PILL -> openIslandHub()
            IslandMode.COMPACT_MEDIA -> {
                islandHubExpanded = false
                islandNotificationExpanded = false
                islandMediaExpanded = true
                refreshIslandIdleState()
                scheduleExpandAutoCollapse(6_500L)
            }
            IslandMode.EXPANDED_MEDIA, IslandMode.EXPANDED_HUB -> collapseIslandExpansion()
            IslandMode.NOTIFICATION, IslandMode.EXPANDED_NOTIFICATION -> {
                val pulse = recentIslandNotification() ?: return
                if (isDeviceLocked()) return
                collapseIslandAllTemp()
                openLatestNotification(pulse)
            }
            IslandMode.CLIPBOARD -> {
                collapseIslandAllTemp()
                openQuickClip("clipboard")
            }
            IslandMode.SCREENSHOT -> {
                collapseIslandAllTemp()
                openQuickClip("screenshot")
            }
            IslandMode.CALL -> {
                if (isDeviceLocked()) return
                val call = currentCall ?: return
                ItemLauncher.launchNotificationFloating(this, call.packageName, call.contentIntent)
            }
            IslandMode.STOPWATCH -> openIslandHub()
            IslandMode.SILENT_TIMER, IslandMode.RINGER_MODE -> openControls("actions")
            IslandMode.CHARGING, IslandMode.BLUETOOTH -> collapseIslandAllTemp()
            IslandMode.HIDDEN -> Unit
        }
    }

    private fun handleIslandLongPress(mode: IslandMode) {
        Haptics.perform(this, strong = true)
        if (mode == IslandMode.NOTIFICATION) {
            expandLatestNotification()
        } else {
            openIslandHub()
        }
    }

    private fun handleIslandSwipeDown(mode: IslandMode) {
        Haptics.perform(this)
        when (mode) {
            IslandMode.NOTIFICATION -> expandLatestNotification()
            IslandMode.COMPACT_MEDIA -> {
                islandMediaExpanded = true
                refreshIslandIdleState()
                scheduleExpandAutoCollapse(6_500L)
            }
            else -> openIslandHub()
        }
    }

    private fun handleIslandSwipeUp() {
        Haptics.perform(this)
        if (islandMediaExpanded || islandHubExpanded || islandNotificationExpanded || islandTemporaryAlert) {
            collapseIslandAllTemp()
        } else if (islandView?.mode == IslandMode.COMPACT_MEDIA) {
            mediaHiddenWhilePaused = true
            refreshIslandIdleState()
        } else if (islandView?.mode == IslandMode.STOPWATCH) {
            if (Prefs.dynamicIslandIdlePill(this)) {
                renderIsland(
                    IslandDisplayState(
                        mode = IslandMode.IDLE_PILL,
                        hideIdleVisual = Prefs.dynamicIslandHideBehindCamera(this)
                    )
                )
            } else {
                renderIsland(IslandDisplayState(mode = IslandMode.HIDDEN))
            }
        }
    }

    private fun handleIslandHorizontalDismiss() {
        Haptics.perform(this)
        val currentMode = islandView?.mode
        if (currentMode == IslandMode.NOTIFICATION || currentMode == IslandMode.EXPANDED_NOTIFICATION) {
            latestIslandNotification = null
        }
        collapseIslandAllTemp()
    }

    private fun handleSatelliteTap(satellite: IslandSatellite) {
        Haptics.perform(this)
        when (satellite) {
            IslandSatellite.MEDIA -> {
                islandHubExpanded = false
                islandNotificationExpanded = false
                islandMediaExpanded = true
                refreshIslandIdleState()
                scheduleExpandAutoCollapse(6_500L)
            }
            IslandSatellite.STOPWATCH -> openIslandHub()
            IslandSatellite.SILENT_TIMER -> openControls("actions")
            IslandSatellite.CALL -> {
                currentCall?.let { call ->
                    ItemLauncher.launchNotificationFloating(this, call.packageName, call.contentIntent)
                }
            }
            IslandSatellite.NOTIFICATION -> expandLatestNotification()
            IslandSatellite.NONE -> Unit
        }
    }

    private fun openIslandHub() {
        islandTemporaryAlert = false
        islandMediaExpanded = false
        islandNotificationExpanded = false
        islandHubExpanded = true
        gestureHandler.removeCallbacks(islandAlertTimeoutRunnable)
        refreshIslandIdleState()
        scheduleExpandAutoCollapse(7_000L)
    }

    private fun expandLatestNotification() {
        val pulse = recentIslandNotification() ?: run {
            openIslandHub()
            return
        }
        islandTemporaryAlert = true
        islandMediaExpanded = false
        islandHubExpanded = false
        islandNotificationExpanded = true
        gestureHandler.removeCallbacks(islandAlertTimeoutRunnable)
        val locked = isDeviceLocked()
        val preview = when {
            locked -> "Contenido oculto (pantalla bloqueada)"
            pulse.textPreview.isNotBlank() -> pulse.textPreview
            else -> "Toca Flotante para abrir en ventana emergente"
        }
        val expandedTitle = when {
            locked -> pulse.appName
            pulse.title.isNotBlank() -> pulse.title
            else -> pulse.appName
        }
        val expandedSub = when {
            locked -> "Notificación recibida"
            pulse.title.isNotBlank() && !pulse.title.equals(pulse.appName, ignoreCase = true) -> pulse.appName
            else -> ""
        }
        renderIsland(
            IslandDisplayState(
                mode = IslandMode.EXPANDED_NOTIFICATION,
                title = expandedTitle,
                subtitle = expandedSub,
                preview = preview,
                icon = pulse.appIcon,
                accentColor = pulse.accentColor,
                notificationActionLabels = if (locked) emptyList() else pulse.actions.map { it.title }
            )
        )
        gestureHandler.removeCallbacks(islandExpandTimeoutRunnable)
        gestureHandler.postDelayed(islandExpandTimeoutRunnable, 8_500L)
    }

    private fun handleHubAction(action: IslandHubAction) {
        Haptics.perform(this)
        when (action) {
            IslandHubAction.SPOTLIGHT -> {
                collapseIslandExpansion()
                openSpotlight()
            }
            IslandHubAction.FLASHLIGHT -> {
                toggleFlashlight()
                refreshIslandIdleState()
                scheduleExpandAutoCollapse(6_500L)
            }
            IslandHubAction.SILENT -> {
                cycleRingerModeFromHub()
                gestureHandler.postDelayed({ if (islandHubExpanded) refreshIslandIdleState() }, 180L)
                scheduleExpandAutoCollapse(6_500L)
            }
            IslandHubAction.DO_NOT_DISTURB -> {
                val manager = getSystemService(NotificationManager::class.java) ?: return
                if (!manager.isNotificationPolicyAccessGranted) {
                    collapseIslandExpansion()
                    startOverlayActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    return
                }
                val target = if (manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
                    NotificationManager.INTERRUPTION_FILTER_PRIORITY
                } else {
                    NotificationManager.INTERRUPTION_FILTER_ALL
                }
                runCatching { manager.setInterruptionFilter(target) }
                    .onSuccess {
                        if (Build.VERSION.SDK_INT >= 35 && target == NotificationManager.INTERRUPTION_FILTER_ALL) {
                            gestureHandler.postDelayed({
                                if (islandHubExpanded &&
                                    manager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                                ) {
                                    Toast.makeText(this, "Revisa los modos activos de No molestar en Android", Toast.LENGTH_SHORT).show()
                                }
                            }, 450L)
                        }
                    }
                    .onFailure {
                        Toast.makeText(this, "No se pudo cambiar No molestar", Toast.LENGTH_SHORT).show()
                    }
                refreshIslandIdleState()
                scheduleExpandAutoCollapse(6_500L)
            }
            IslandHubAction.SCREENSHOT -> {
                collapseIslandExpansion()
                gestureHandler.postDelayed({
                    if (!SplitScreenService.performTakeScreenshot()) promptAccessibilityNeeded()
                }, 220L)
            }
            IslandHubAction.CLIPBOARD -> {
                collapseIslandExpansion()
                openQuickClip("clipboard")
            }
            IslandHubAction.STOPWATCH_TOGGLE -> {
                if (stopwatchRunning) {
                    stopwatchAccumulatedMs = currentStopwatchMs()
                    stopwatchRunning = false
                } else {
                    stopwatchStartElapsed = SystemClock.elapsedRealtime()
                    stopwatchRunning = true
                }
                refreshIslandIdleState()
                scheduleExpandAutoCollapse(6_500L)
            }
            IslandHubAction.STOPWATCH_RESET -> {
                stopwatchRunning = false
                stopwatchAccumulatedMs = 0L
                refreshIslandIdleState()
                scheduleExpandAutoCollapse(6_500L)
            }
        }
    }

    /** Cicla Normal -> Vibrar -> Silencio -> Normal desde el Hub de la isla. */
    private fun cycleRingerModeFromHub() {
        val audio = getSystemService(AudioManager::class.java) ?: return
        when (audio.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> {
                SoundControl.enableVibrate(this)
                lastKnownRingerMode = AudioManager.RINGER_MODE_VIBRATE
            }
            AudioManager.RINGER_MODE_VIBRATE -> {
                gestureScope.launch {
                    SoundControl.cancelTimedSilence(this@EdgePanelService)
                    when (SoundControl.silenceWithoutRestrictingNotifications(this@EdgePanelService)) {
                        SilenceResult.SILENCED -> lastKnownRingerMode = AudioManager.RINGER_MODE_SILENT
                        SilenceResult.PERMISSION_REQUIRED -> {
                            Toast.makeText(this@EdgePanelService, "Autoriza a Nexo para activar silencio", Toast.LENGTH_SHORT).show()
                            startOverlayActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                        }
                        SilenceResult.FAILED ->
                            Toast.makeText(this@EdgePanelService, "No se pudo activar silencio", Toast.LENGTH_SHORT).show()
                    }
                    if (islandHubExpanded) refreshIslandIdleState()
                }
            }
            else -> {
                SoundControl.restoreNormalSound(this)
                lastKnownRingerMode = AudioManager.RINGER_MODE_NORMAL
            }
        }
    }

    private fun currentStopwatchMs(): Long =
        if (stopwatchRunning) stopwatchAccumulatedMs + (SystemClock.elapsedRealtime() - stopwatchStartElapsed)
        else stopwatchAccumulatedMs

    private fun isStopwatchActive(): Boolean = stopwatchRunning || stopwatchAccumulatedMs > 0L

    private fun formatMmSs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    private fun scheduleExpandAutoCollapse(delayMs: Long) {
        if (islandMediaExpanded && isLyricsCurrentlyOpen()) return
        gestureHandler.removeCallbacks(islandExpandTimeoutRunnable)
        gestureHandler.postDelayed(islandExpandTimeoutRunnable, delayMs)
    }

    private fun canShowIsland(): Boolean {
        if (isPausedForPrivacy) return false
        if (!Prefs.dynamicIslandEnabled(this)) return false
        if (isLandscapeHidden()) return false
        if (Prefs.dynamicIslandHideOnLock(this) && (screenWasOff || isDeviceLocked())) return false
        if (calibrationMode != IslandCalibrationMode.OFF) return true
        return !hostUiVisible && !panelUiVisible
    }

    private fun shouldSuppressIslandAlerts(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            calibrationMode != IslandCalibrationMode.OFF ||
            !Prefs.dynamicIslandCompactFullscreen(this)
        ) return false
        val insets = islandView?.rootWindowInsets ?: return false
        return !insets.isVisible(android.view.WindowInsets.Type.statusBars())
    }

    private fun computeCurrentPlaybackPositionMs(playing: NowPlaying): Long {
        return if (playing.playing) {
            val delta = (SystemClock.elapsedRealtime() - playing.positionUpdateTimeMs).coerceAtLeast(0L)
            (playing.positionMs + (delta * playing.playbackSpeed).toLong()).coerceAtLeast(0L)
        } else {
            playing.positionMs
        }
    }

    /** Extrae un par de colores vibrantes (primario y secundario) desde la carátula del álbum para OLED. */
    private fun extractAlbumPalette(bmp: Bitmap?): Pair<Int, Int>? {
        if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        val key = System.identityHashCode(bmp)
        if (key == cachedArtKey) return cachedArtPalette
        val palette = runCatching {
            val stepX = (bmp.width / 10).coerceAtLeast(1)
            val stepY = (bmp.height / 10).coerceAtLeast(1)
            val hsv = FloatArray(3)
            var bestScore = -1f
            var bestH = 0f
            var bestS = 0f
            var bestV = 0f
            var x = stepX / 2
            while (x < bmp.width) {
                var y = stepY / 2
                while (y < bmp.height) {
                    val pixel = bmp.getPixel(x, y)
                    if (android.graphics.Color.alpha(pixel) >= 180) {
                        android.graphics.Color.colorToHSV(pixel, hsv)
                        val sat = hsv[1]
                        val bri = hsv[2]
                        if (bri in 0.22f..0.98f && sat >= 0.20f) {
                            val score = sat * 1.4f + bri * 0.6f
                            if (score > bestScore) {
                                bestScore = score
                                bestH = hsv[0]
                                bestS = sat
                                bestV = bri
                            }
                        }
                    }
                    y += stepY
                }
                x += stepX
            }
            if (bestScore < 0f) return@runCatching null
            val primary = android.graphics.Color.HSVToColor(
                floatArrayOf(bestH, bestS.coerceIn(0.50f, 0.90f), bestV.coerceIn(0.76f, 0.98f))
            )
            val secondary = android.graphics.Color.HSVToColor(
                floatArrayOf((bestH + 34f) % 360f, (bestS * 0.92f).coerceIn(0.45f, 0.88f), (bestV * 1.04f).coerceIn(0.78f, 0.98f))
            )
            primary to secondary
        }.getOrNull()
        cachedArtKey = key
        cachedArtPalette = palette
        return palette
    }

    private fun renderIsland(displayState: IslandDisplayState) {
        val view = islandView ?: return
        val params = islandParams ?: return
        if (displayState.mode == IslandMode.HIDDEN || !canShowIsland()) {
            view.hideImmediate()
            view.visibility = View.GONE
            gestureHandler.removeCallbacks(islandLiveTickRunnable)
            return
        }

        val finalState = if (calibrationMode != IslandCalibrationMode.OFF) {
            displayState.copy(calibrationGuide = true)
        } else {
            displayState
        }
        val targetW = dp(
            view.desiredWidthDp(
                targetMode = finalState.mode,
                sat = finalState.satellite,
                hideIdleVisual = finalState.hideIdleVisual,
                calibrationGuide = finalState.calibrationGuide,
                aboveStatusBar = islandUsingAccessibilityOverlay
            )
        )
        val targetH = dp(
            view.desiredHeightDp(
                targetMode = finalState.mode,
                hideIdleVisual = finalState.hideIdleVisual,
                calibrationGuide = finalState.calibrationGuide,
                aboveStatusBar = islandUsingAccessibilityOverlay,
                lyricsAvailable = finalState.lyricsAvailable,
                lyricsOpen = finalState.lyricsOpen,
                showPlaylistStrip = finalState.showPlaylistStrip,
                hasPlaylists = finalState.playlists.isNotEmpty()
            )
        )
        val targetX = dp(Prefs.dynamicIslandHorizontalOffset(this))
        val targetY = dp(Prefs.dynamicIslandTopOffset(this))
        val isExpanded = finalState.mode == IslandMode.EXPANDED_MEDIA ||
            finalState.mode == IslandMode.EXPANDED_HUB ||
            finalState.mode == IslandMode.EXPANDED_NOTIFICATION
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val targetFlags = if (isExpanded) {
            baseFlags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            baseFlags
        }
        if (params.width != targetW || params.height != targetH || params.x != targetX || params.y != targetY || params.flags != targetFlags) {
            params.width = targetW
            params.height = targetH
            params.x = targetX
            params.y = targetY
            params.flags = targetFlags
            runCatching { (islandWindowManager ?: windowManager).updateViewLayout(view, params) }
        }
        if (view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
        }
        view.render(finalState)

        gestureHandler.removeCallbacks(islandLiveTickRunnable)
        if (isScreenInteractive) {
            when (finalState.mode) {
                IslandMode.EXPANDED_MEDIA -> {
                    val interval = if (finalState.lyricsOpen && finalState.playing) 200L else 500L
                    gestureHandler.postDelayed(islandLiveTickRunnable, interval)
                }
                IslandMode.CALL, IslandMode.STOPWATCH ->
                    gestureHandler.postDelayed(islandLiveTickRunnable, 1_000L)
                IslandMode.EXPANDED_HUB ->
                    if (stopwatchRunning) gestureHandler.postDelayed(islandLiveTickRunnable, 1_000L)
                IslandMode.SILENT_TIMER ->
                    gestureHandler.postDelayed(islandLiveTickRunnable, 30_000L)
                else -> Unit
            }
        }
    }

    private fun showIslandAlert(displayState: IslandDisplayState, durationMs: Long = ISLAND_ALERT_DURATION_MS) {
        if (!canShowIsland() || shouldSuppressIslandAlerts()) return
        if (islandView == null) return
        islandTemporaryAlert = true
        islandMediaExpanded = false
        islandHubExpanded = false
        islandNotificationExpanded = false
        gestureHandler.removeCallbacks(islandAlertTimeoutRunnable)
        gestureHandler.removeCallbacks(islandExpandTimeoutRunnable)
        renderIsland(displayState)
        gestureHandler.postDelayed(islandAlertTimeoutRunnable, durationMs)
    }

    private fun hasActiveSilentTimer(): Boolean {
        val until = Prefs.silentUntilMillis(this)
        return until > 0L && until > System.currentTimeMillis()
    }

    private fun recentIslandNotification(): NotificationPulse? =
        latestIslandNotification?.takeIf {
            Prefs.acceptsIslandNotification(this, it) &&
                (System.currentTimeMillis() - it.timestamp) in 0L..35_000L
        }

    private fun NowPlaying.lyricsTrack(): LyricsTrack? {
        val song = title.trim()
        val performer = artist.trim()
        if (song.isEmpty() || performer.isEmpty()) return null
        return LyricsTrack(song, performer, durationMs)
    }

    private fun LyricsTrack.cacheKey(): String =
        "${title.lowercase()}|${artist.lowercase()}|${durationMs / 1_000L}"

    private fun isLyricsCurrentlyOpen(): Boolean {
        if (!islandMediaExpanded || calibrationMode != IslandCalibrationMode.OFF) return false
        val track = currentPlayback?.lyricsTrack() ?: return false
        val key = track.cacheKey()
        if (!Prefs.dynamicIslandLyricsEnabled(this)) {
            return lyricsTrackKey == key && lyricsUserHiddenForKey != key
        }
        return lyricsUserHiddenForKey != key
    }

    private fun clearLyrics() {
        lyricsJob?.cancel()
        lyricsJob = null
        lyricsTrack = null
        lyricsTrackKey = null
        songLyrics = null
        lyricsStatus = ""
        lyricsPage = 0
        lyricsUserHiddenForKey = null
    }

    private fun prefetchLyricsIfNeeded(track: LyricsTrack) {
        val key = track.cacheKey()
        if (lyricsTrackKey == key && (songLyrics != null || lyricsJob?.isActive == true)) return
        lyricsJob?.cancel()
        lyricsTrack = track
        lyricsTrackKey = key
        lyricsPage = 0
        val cached = lyricsCache[key]
        if (cached != null) {
            songLyrics = cached
            lyricsStatus = ""
            if (islandMediaExpanded) refreshIslandIdleState()
            return
        }
        songLyrics = null
        lyricsStatus = "Buscando en LRCLIB…"
        lyricsJob = gestureScope.launch {
            val fetched = try {
                val res = fetchLyrics(track)
                if (res != null) {
                    lyricsCache[key] = res
                    if (lyricsTrackKey == key) {
                        songLyrics = res
                        lyricsStatus = ""
                    }
                } else if (lyricsTrackKey == key) {
                    songLyrics = null
                    lyricsStatus = "Letra no disponible"
                }
                true
            } catch (_: IOException) {
                if (lyricsTrackKey == key) lyricsStatus = "No se pudo conectar con LRCLIB"
                false
            } catch (_: JSONException) {
                if (lyricsTrackKey == key) lyricsStatus = "No se pudo leer la letra"
                false
            }
            if (fetched || lyricsTrackKey == key) {
                if (islandMediaExpanded) refreshIslandIdleState()
            }
        }
    }

    private fun toggleLyrics() {
        if (!islandMediaExpanded || calibrationMode != IslandCalibrationMode.OFF) return
        val track = currentPlayback?.lyricsTrack() ?: return
        val key = track.cacheKey()
        Haptics.perform(this)
        if (isLyricsCurrentlyOpen()) {
            lyricsUserHiddenForKey = key
            scheduleExpandAutoCollapse(8_000L)
            if (currentPlayback?.playing != true) {
                gestureHandler.postDelayed(mediaPauseHideRunnable, 2_400L)
            }
            refreshIslandIdleState()
            return
        }
        lyricsUserHiddenForKey = null
        gestureHandler.removeCallbacks(islandExpandTimeoutRunnable)
        prefetchLyricsIfNeeded(track)
        refreshIslandIdleState()
    }

    private fun recordRecentArtistMixAsync(playing: NowPlaying) {
        val artist = playing.artist.trim()
        val art = playing.albumArt ?: return
        if (artist.isEmpty() || art.isRecycled) return
        val mixId = artist.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_').take(32)
            .ifBlank { artist.hashCode().toString() }
        val key = "$mixId|${playing.title}"
        if (key == lastRecordedMixKey) return
        lastRecordedMixKey = key
        val title = playing.title.ifBlank { artist }
        val pkg = playing.packageName
        recentMixJob?.cancel()
        recentMixJob = gestureScope.launch(Dispatchers.IO) {
            val artPath = runCatching {
                if (art.isRecycled) return@runCatching null
                val scaled = if (art.width > 128 || art.height > 128) {
                    Bitmap.createScaledBitmap(art, 120, 120, true)
                } else {
                    art
                }
                try {
                    val dir = File(filesDir, "recent_mix_art").apply { mkdirs() }
                    val file = File(dir, "$mixId.jpg")
                    FileOutputStream(file).use { out ->
                        scaled.compress(Bitmap.CompressFormat.JPEG, 86, out)
                    }
                    file.absolutePath
                } finally {
                    if (scaled !== art && !scaled.isRecycled) scaled.recycle()
                }
            }.getOrNull()
            Prefs.recordRecentArtistMix(
                applicationContext,
                RecentArtistMix(
                    id = mixId,
                    artist = artist,
                    title = title,
                    packageName = pkg,
                    artPath = artPath
                )
            )
            cachedRecentArtistMixes = null
            if (!artPath.isNullOrBlank()) {
                PlaylistMetadata.loadPlaylistArt(artPath)
            }
        }
    }

    private fun buildMediaDisplayState(expanded: Boolean, satellite: IslandSatellite, satIcon: Bitmap?): IslandDisplayState {
        val playing = currentPlayback!!
        val art = playing.albumArt ?: currentPlaybackIcon
        val palette = extractAlbumPalette(art)
        val duration = playing.durationMs
        val currentPos = computeCurrentPlaybackPositionMs(playing)
        val clampedPos = if (duration > 0L) currentPos.coerceAtMost(duration) else currentPos
        val fraction = if (duration > 0L) (clampedPos.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
        val track = if (expanded && calibrationMode == IslandCalibrationMode.OFF) playing.lyricsTrack() else null
        val trackKey = track?.cacheKey()
        val lyricsOpen = track != null && trackKey != null && lyricsUserHiddenForKey != trackKey &&
            (Prefs.dynamicIslandLyricsEnabled(this) || lyricsTrackKey == trackKey)
        if (lyricsOpen && track != null && lyricsTrackKey != trackKey) {
            prefetchLyricsIfNeeded(track)
        }
        val activeLyrics = if (lyricsOpen && trackKey != null) {
            lyricsCache[trackKey] ?: songLyrics.takeIf { lyricsTrackKey == trackKey }
        } else null
        val timed = activeLyrics?.timed?.takeIf { lines -> lines.any { it.text.isNotBlank() } }
        val plain = activeLyrics?.plain?.takeIf { timed == null }
        val lookup = timed?.binarySearchBy(clampedPos) { it.positionMs } ?: -1
        val activeLine = if (lookup >= 0) lookup else -lookup - 2

        val activeTimedStartMs = if (timed != null && activeLine in timed.indices) {
            timed[activeLine].positionMs
        } else 0L
        val activeTimedEndMs = if (timed != null && activeLine in timed.indices) {
            val nextStart = timed.getOrNull(activeLine + 1)?.positionMs
            when {
                nextStart != null && nextStart > activeTimedStartMs -> nextStart
                duration > activeTimedStartMs -> minOf(duration, activeTimedStartMs + 5_000L)
                else -> activeTimedStartMs + 4_000L
            }
        } else 0L
        val lyricLineKey = when {
            timed != null && activeLine in timed.indices -> "t_$activeLine"
            plain != null -> "p_$lyricsPage"
            lyricsOpen -> "s_$lyricsStatus"
            else -> ""
        }

        val showPlaylists = expanded && calibrationMode == IslandCalibrationMode.OFF && Prefs.dynamicIslandShowPlaylists(this)
        val playlistCards: List<IslandPlaylistCard> = if (showPlaylists) {
            val pinned = cachedPinnedPlaylists ?: Prefs.pinnedPlaylists(this).also { cachedPinnedPlaylists = it }
            val recentMixes = cachedRecentArtistMixes ?: Prefs.recentArtistMixes(this).also { cachedRecentArtistMixes = it }
            when {
                pinned.isNotEmpty() -> {
                    val missingArtPaths = pinned.mapNotNull { item ->
                        item.artPath?.takeIf { PlaylistMetadata.getCachedPlaylistArt(it) == null }
                    }
                    if (missingArtPaths.isNotEmpty() && playlistArtJob?.isActive != true) {
                        playlistArtJob = gestureScope.launch {
                            PlaylistMetadata.preloadPlaylistArt(missingArtPaths)
                            if (islandMediaExpanded) refreshIslandIdleState()
                        }
                    }
                    pinned.map { item ->
                        IslandPlaylistCard(
                            id = item.id,
                            title = item.title,
                            art = PlaylistMetadata.getCachedPlaylistArt(item.artPath),
                            url = item.url,
                            queueId = null
                        )
                    }
                }
                currentPlayerShortcuts.isNotEmpty() -> {
                    currentPlayerShortcuts.map { sc ->
                        IslandPlaylistCard(
                            id = sc.id,
                            title = sc.label,
                            art = sc.icon,
                            shortcutPackage = sc.packageName,
                            shortcutId = sc.shortcutId
                        )
                    }
                }
                playing.queue.isNotEmpty() -> {
                    playing.queue.map { q ->
                        IslandPlaylistCard(
                            id = "q_${q.queueId}",
                            title = q.title,
                            art = q.art,
                            url = null,
                            queueId = q.queueId
                        )
                    }
                }
                recentMixes.isNotEmpty() -> {
                    val missingArtPaths = recentMixes.mapNotNull { mix ->
                        mix.artPath?.takeIf { PlaylistMetadata.getCachedPlaylistArt(it) == null }
                    }
                    if (missingArtPaths.isNotEmpty() && playlistArtJob?.isActive != true) {
                        playlistArtJob = gestureScope.launch {
                            PlaylistMetadata.preloadPlaylistArt(missingArtPaths)
                            if (islandMediaExpanded) refreshIslandIdleState()
                        }
                    }
                    recentMixes.map { mix ->
                        IslandPlaylistCard(
                            id = "mix_${mix.id}",
                            title = mix.artist,
                            art = PlaylistMetadata.getCachedPlaylistArt(mix.artPath),
                            artistQuery = mix.artist,
                            packageName = mix.packageName.ifBlank { playing.packageName }
                        )
                    }
                }
                else -> emptyList()
            }
        } else {
            emptyList()
        }

        return IslandDisplayState(
            mode = if (expanded) IslandMode.EXPANDED_MEDIA else IslandMode.COMPACT_MEDIA,
            title = playing.title,
            subtitle = playing.artist,
            icon = art,
            accentColor = palette?.first,
            secondaryAccentColor = palette?.second,
            playing = playing.playing,
            shuffleActive = playing.isShuffleActive,
            progressFraction = fraction,
            progressLeftText = if (duration > 0L) formatMmSs(clampedPos) else "",
            progressRightText = if (duration > 0L) formatMmSs(duration) else "",
            mediaDurationMs = duration,
            lyricsAvailable = track != null,
            lyricsOpen = lyricsOpen,
            lyricsPrimary = when {
                timed != null -> timed.getOrNull(activeLine)?.text.orEmpty()
                plain != null -> plain.getOrNull(lyricsPage * 2).orEmpty()
                lyricsOpen -> lyricsStatus
                else -> ""
            },
            lyricsSecondary = when {
                timed != null -> timed.getOrNull(activeLine + 1)?.text.orEmpty()
                plain != null -> plain.getOrNull(lyricsPage * 2 + 1).orEmpty()
                else -> ""
            },
            lyricsPaging = (plain?.size ?: 0) > 2,
            lyricLineStartMs = activeTimedStartMs,
            lyricLineEndMs = activeTimedEndMs,
            lyricBasePositionMs = playing.positionMs,
            lyricPositionUpdatedAtMs = playing.positionUpdateTimeMs,
            lyricPlaybackSpeed = playing.playbackSpeed,
            lyricLineKey = lyricLineKey,
            playlists = playlistCards,
            showPlaylistStrip = showPlaylists,
            satellite = if (expanded) IslandSatellite.NONE else satellite,
            satelliteIcon = if (expanded) null else satIcon
        )
    }

    private fun refreshIslandIdleState() {
        if (islandView == null) return
        if (!canShowIsland()) {
            renderIsland(IslandDisplayState(mode = IslandMode.HIDDEN))
            return
        }
        if (islandTemporaryAlert || islandNotificationExpanded) return

        // Modo calibración en vivo desde Ajustes: Reposo (cámara), Compacta o Expandida
        when (calibrationMode) {
            IslandCalibrationMode.IDLE -> {
                renderIsland(
                    IslandDisplayState(
                        mode = IslandMode.IDLE_PILL,
                        hideIdleVisual = Prefs.dynamicIslandHideBehindCamera(this),
                        calibrationGuide = true
                    )
                )
                return
            }
            IslandCalibrationMode.COMPACT -> {
                renderIsland(
                    IslandDisplayState(
                        mode = IslandMode.RINGER_MODE,
                        ringerMode = getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL,
                        calibrationGuide = true
                    )
                )
                return
            }
            IslandCalibrationMode.EXPANDED -> {
                val previewState = if (currentPlayback != null) {
                    buildMediaDisplayState(expanded = true, satellite = IslandSatellite.NONE, satIcon = null)
                        .copy(calibrationGuide = true)
                } else {
                    IslandDisplayState(
                        mode = IslandMode.EXPANDED_MEDIA,
                        title = "Vista previa de tamaño",
                        subtitle = "Arrastra la barra o ajusta el ancho/alto",
                        playing = true,
                        progressFraction = 0.42f,
                        progressLeftText = "1:28",
                        progressRightText = "3:30",
                        mediaDurationMs = 210_000L,
                        calibrationGuide = true
                    )
                }
                renderIsland(previewState)
                return
            }
            IslandCalibrationMode.OFF -> Unit
        }

        // 1. Hub rápido expandido
        if (islandHubExpanded) {
            val ringer = getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
            renderIsland(
                IslandDisplayState(
                    mode = IslandMode.EXPANDED_HUB,
                    flashlightOn = torchEnabled,
                    silentOn = ringer == AudioManager.RINGER_MODE_SILENT,
                    ringerMode = ringer,
                    doNotDisturbOn = when (getSystemService(NotificationManager::class.java)?.currentInterruptionFilter) {
                        NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                        NotificationManager.INTERRUPTION_FILTER_ALARMS,
                        NotificationManager.INTERRUPTION_FILTER_NONE -> true
                        else -> false
                    },
                    stopwatchRunning = stopwatchRunning,
                    stopwatchLabel = formatMmSs(currentStopwatchMs())
                )
            )
            return
        }

        val playing = currentPlayback?.takeIf {
            Prefs.dynamicIslandMedia(this) && (it.playing || (wasMediaActivelyPlaying && !mediaHiddenWhilePaused))
        }
        val call = currentCall
        val swActive = isStopwatchActive()
        val silentTimer = hasActiveSilentTimer()
        val recentNotif = recentIslandNotification()

        // 2. Música expandida
        if (islandMediaExpanded && playing != null) {
            renderIsland(buildMediaDisplayState(expanded = true, satellite = IslandSatellite.NONE, satIcon = null))
            return
        }

        // 3. Llamada en curso
        if (call != null) {
            val (sat, satIcon) = when {
                playing != null -> IslandSatellite.MEDIA to (playing.albumArt ?: currentPlaybackIcon)
                swActive -> IslandSatellite.STOPWATCH to null
                silentTimer -> IslandSatellite.SILENT_TIMER to null
                else -> IslandSatellite.NONE to null
            }
            val elapsed = (System.currentTimeMillis() - call.startedAtMs).coerceAtLeast(0L)
            renderIsland(
                IslandDisplayState(
                    mode = IslandMode.CALL,
                    title = call.callerName,
                    badge = formatMmSs(elapsed),
                    icon = call.appIcon,
                    satellite = sat,
                    satelliteIcon = satIcon
                )
            )
            return
        }

        // 4. Música compacta (se oculta sola al pausarse)
        if (playing != null) {
            val (sat, satIcon) = when {
                swActive -> IslandSatellite.STOPWATCH to null
                silentTimer -> IslandSatellite.SILENT_TIMER to null
                recentNotif != null -> IslandSatellite.NOTIFICATION to recentNotif.appIcon
                else -> IslandSatellite.NONE to null
            }
            renderIsland(buildMediaDisplayState(expanded = false, satellite = sat, satIcon = satIcon))
            return
        }

        // 5. Cronómetro activo
        if (swActive) {
            val (sat, satIcon) = when {
                silentTimer -> IslandSatellite.SILENT_TIMER to null
                recentNotif != null -> IslandSatellite.NOTIFICATION to recentNotif.appIcon
                else -> IslandSatellite.NONE to null
            }
            renderIsland(
                IslandDisplayState(
                    mode = IslandMode.STOPWATCH,
                    title = if (stopwatchRunning) "Cronómetro" else "En pausa",
                    stopwatchRunning = stopwatchRunning,
                    stopwatchLabel = formatMmSs(currentStopwatchMs()),
                    satellite = sat,
                    satelliteIcon = satIcon
                )
            )
            return
        }

        // 6. Temporizador de silencio activo
        if (silentTimer) {
            val remainingMs = (Prefs.silentUntilMillis(this) - System.currentTimeMillis()).coerceAtLeast(0L)
            val mins = ((remainingMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
            val label = if (mins >= 60) {
                val h = mins / 60
                val m = mins % 60
                if (m == 0) "${h}h" else "${h}h ${m}m"
            } else {
                "${mins}m"
            }
            val (sat, satIcon) = if (recentNotif != null) {
                IslandSatellite.NOTIFICATION to recentNotif.appIcon
            } else {
                IslandSatellite.NONE to null
            }
            renderIsland(
                IslandDisplayState(
                    mode = IslandMode.SILENT_TIMER,
                    title = label,
                    satellite = sat,
                    satelliteIcon = satIcon
                )
            )
            return
        }

        // 7. Cápsula mínima o zona táctil invisible sobre la cámara en reposo
        if (Prefs.dynamicIslandIdlePill(this)) {
            renderIsland(
                IslandDisplayState(
                    mode = IslandMode.IDLE_PILL,
                    hideIdleVisual = Prefs.dynamicIslandHideBehindCamera(this)
                )
            )
            return
        }

        renderIsland(IslandDisplayState(mode = IslandMode.HIDDEN))
    }

    private fun registerClipboardObserver() {
        if (clipboardListenerRegistered) return
        runCatching {
            getSystemService(ClipboardManager::class.java)?.addPrimaryClipChangedListener(clipboardListener)
            clipboardListenerRegistered = true
        }
    }

    private fun registerScreenshotObserver() {
        if (!screenshotObserverRegistered) {
            runCatching {
                contentResolver.registerContentObserver(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    true,
                    screenshotObserver
                )
                screenshotObserverRegistered = true
            }
        }
        if (lastSeenScreenshotUri == null && ClipboardHistoryStore.hasScreenshotPermission(this)) {
            gestureScope.launch {
                val latest = withContext(Dispatchers.IO) {
                    ClipboardHistoryStore.queryLatestScreenshot(this@EdgePanelService)
                }
                if (latest != null) lastSeenScreenshotUri = latest.uri
            }
        }
    }

    private fun registerTorchCallback() {
        if (torchCallbackRegistered) return
        runCatching {
            val cm = getSystemService(CameraManager::class.java) ?: return
            torchCameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facingBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && facingBack
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            cm.registerTorchCallback(torchCallback, gestureHandler)
            torchCallbackRegistered = true
        }
    }

    private fun unregisterObservers() {
        if (clipboardListenerRegistered) {
            runCatching {
                getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(clipboardListener)
            }
            clipboardListenerRegistered = false
        }
        if (screenshotObserverRegistered) {
            runCatching { contentResolver.unregisterContentObserver(screenshotObserver) }
            screenshotObserverRegistered = false
        }
        if (torchCallbackRegistered) {
            runCatching { getSystemService(CameraManager::class.java)?.unregisterTorchCallback(torchCallback) }
            torchCallbackRegistered = false
        }
        if (systemReceiverRegistered) {
            runCatching { unregisterReceiver(systemReceiver) }
            systemReceiverRegistered = false
        }
        if (audioCallbackRegistered) {
            runCatching { getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(audioDeviceCallback) }
            audioCallbackRegistered = false
        }
    }

    private fun addHandle() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        removeHandle()
        if (isPausedForPrivacy) return

        val side = Prefs.panelSide(this)
        idleWidthPx = dp(Prefs.activationWidth(this))
        idleHeightPx = dp(Prefs.activationHeight(this)).coerceAtMost(
            (screenHeight() - dp(56)).coerceAtLeast(dp(48))
        )

        layoutParams = WindowManager.LayoutParams(
            idleWidthPx,
            idleHeightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = (if (side == PanelSide.START) Gravity.START else Gravity.END) or
                Gravity.CENTER_VERTICAL
            x = dp(Prefs.activationInset(this@EdgePanelService))
            y = 0
        }

        layoutParams.y = (Prefs.panelYFraction(this@EdgePanelService) * maxOffset()).toInt()

        val view = EdgeHandleView(this).apply {
            this.side = side
            visibility = if (hostUiVisible || panelUiVisible) View.GONE else View.VISIBLE
            alpha = Prefs.activatorOpacity(this@EdgePanelService)
            isHapticFeedbackEnabled = true
            setOnTouchListener { _, event -> handleTouch(event) }
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                updateHandleGestureExclusion(v)
            }
        }

        updateHandleGestureExclusion(view)

        val activePlaying = currentPlayback?.takeIf { it.playing }
        view.setScreenInteractive(isScreenInteractive)
        view.setMusicPlaying(
            playing = activePlaying != null,
            albumAccent = activePlaying?.let { extractAlbumPalette(it.albumArt)?.first }
        )

        handleView = view

        runCatching {
            windowManager.addView(view, layoutParams)
        }.onFailure {
            handleView = null
            stopSelf()
        }
    }

    /**
     * Excluye el gesto nativo "Atrás" estrictamente sobre el tirador cuando Nexo puede
     * ejecutar su propio Atrás (Accesibilidad activa) o el gesto no es Atrás.
     */
    private fun updateHandleGestureExclusion(targetView: View? = handleView) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val view = targetView ?: return
        val shouldExclude = SplitScreenService.isRunning() ||
            Prefs.edgeGestureAction(this, EdgeGesture.SWIPE_IN) != EdgeGestureAction.SYSTEM_BACK
        runCatching {
            view.systemGestureExclusionRects = if (shouldExclude && view.width > 0 && view.height > 0) {
                val maxH = dp(196)
                if (view.height <= maxH) {
                    listOf(Rect(0, 0, view.width, view.height))
                } else {
                    val top = (view.height - maxH) / 2
                    listOf(Rect(0, top, view.width, top + maxH))
                }
            } else {
                emptyList()
            }
        }
    }

    private fun removeHandle() {
        gestureHandler.removeCallbacks(armDualSelectorAction)
        gestureHandler.removeCallbacks(holdAction)
        gestureHandler.removeCallbacks(collapseAlertRunnable)
        pullInwardActive = false
        pullDownRecentsTriggered = false
        pullRecentsHighlighted = false
        pullBackTickPlayed = false
        dualSelectorPending = false
        pullArmed = false
        pullTriggered = false
        val view = handleView ?: return
        runCatching { windowManager.removeView(view) }
        handleView = null
    }

    private fun setOverlayExpanded(expanded: Boolean) {
        val view = handleView ?: return
        val targetW = if (expanded) maxOf(idleWidthPx, dp(64)) else idleWidthPx
        val targetH = if (expanded) maxOf(idleHeightPx, dp(122)) else idleHeightPx
        if (layoutParams.width != targetW || layoutParams.height != targetH) {
            layoutParams.width = targetW
            layoutParams.height = targetH
            runCatching { windowManager.updateViewLayout(view, layoutParams) }
        }
    }

    private fun triggerCopyAlert() {
        if (isPausedForPrivacy || hostUiVisible || panelUiVisible) return
        val now = System.currentTimeMillis()
        if (now - lastCopyAlertMs < 1_800L) return
        lastCopyAlertMs = now
        ClipboardHistoryStore.readSystemClipboard(applicationContext)
        if (Prefs.edgePulseOnCopy(this)) {
            showLiveAlert(EdgeLiveMode.CLIPBOARD, bitmap = null, accentColor = null)
        }
        if (Prefs.dynamicIslandEnabled(this)) {
            showIslandAlert(
                IslandDisplayState(
                    mode = IslandMode.CLIPBOARD,
                    title = "Texto copiado",
                    badge = "Abrir"
                )
            )
        }
    }

    private fun triggerScreenshotAlert(alreadyQueried: Boolean = false) {
        if (isPausedForPrivacy || hostUiVisible || panelUiVisible) return
        val now = System.currentTimeMillis()
        if (now - lastShotAlertMs < 2_500L) return
        lastShotAlertMs = now
        if (!alreadyQueried && ClipboardHistoryStore.hasScreenshotPermission(this)) {
            gestureScope.launch {
                val latest = withContext(Dispatchers.IO) {
                    ClipboardHistoryStore.queryLatestScreenshot(this@EdgePanelService)
                }
                if (latest != null) lastSeenScreenshotUri = latest.uri
            }
        }
        if (Prefs.edgePulseOnScreenshot(this)) {
            showLiveAlert(EdgeLiveMode.SCREENSHOT, bitmap = null, accentColor = null)
        }
        if (Prefs.dynamicIslandEnabled(this)) {
            showIslandAlert(
                IslandDisplayState(
                    mode = IslandMode.SCREENSHOT,
                    title = "Captura lista",
                    badge = "Ver"
                )
            )
        }
    }

    private fun triggerNotificationAlert(pulse: NotificationPulse) {
        if (isPausedForPrivacy || hostUiVisible || panelUiVisible) return
        if (Prefs.edgePulseOnNotification(this)) {
            showLiveAlert(
                mode = EdgeLiveMode.NOTIFICATION,
                bitmap = pulse.appIcon,
                accentColor = pulse.accentColor
            )
        }
        if (Prefs.dynamicIslandEnabled(this) && Prefs.acceptsIslandNotification(this, pulse)) {
            latestIslandNotification = pulse
            val locked = isDeviceLocked()
            activeNotifKey = pulse.key
            val compactTitle = when {
                locked -> pulse.appName
                pulse.title.isBlank() -> pulse.appName
                pulse.title.equals(pulse.appName, ignoreCase = true) -> pulse.appName
                else -> "${pulse.title} · ${pulse.appName}"
            }
            val compactBody = when {
                locked -> "Nueva notificación"
                pulse.textPreview.isNotBlank() -> pulse.textPreview.replace('\n', ' ')
                pulse.title.isNotBlank() -> pulse.title
                else -> "Toca: flotante · Sostén: leer"
            }
            showIslandAlert(
                IslandDisplayState(
                    mode = IslandMode.NOTIFICATION,
                    title = compactTitle,
                    subtitle = compactBody,
                    preview = if (locked) "" else pulse.textPreview,
                    icon = pulse.appIcon,
                    accentColor = pulse.accentColor
                ),
                durationMs = Prefs.islandNotificationDurationMs(this).toLong()
            )
        }
    }

    private fun showLiveAlert(mode: EdgeLiveMode, bitmap: Bitmap?, accentColor: Int?) {
        val view = handleView ?: return
        if (view.visibility != View.VISIBLE) return
        if (pullArmed || pullInwardActive) return
        gestureHandler.removeCallbacks(collapseAlertRunnable)
        setOverlayExpanded(true)
        view.alpha = 1f
        view.showLiveAlert(mode, bitmap, accentColor)
        gestureHandler.postDelayed(collapseAlertRunnable, LIVE_ALERT_DURATION_MS)
    }

    private fun collapseLiveAlert() {
        gestureHandler.removeCallbacks(collapseAlertRunnable)
        val view = handleView ?: return
        view.collapseToIdle {
            setOverlayExpanded(false)
            resetHandleVisual()
        }
    }

    private fun handleLiveAlertTap(mode: EdgeLiveMode) {
        collapseLiveAlert()
        when (mode) {
            EdgeLiveMode.CLIPBOARD -> openQuickClip("clipboard")
            EdgeLiveMode.SCREENSHOT -> openQuickClip("screenshot")
            EdgeLiveMode.NOTIFICATION -> openLatestNotification()
            else -> executeGesture(EdgeGesture.SINGLE_TAP)
        }
    }

    /** Abre la última notificación recibida directamente en ventana flotante (freeform). */
    private fun openLatestNotification(pulse: NotificationPulse? = ClipboardHistoryStore.latestNotification) {
        Haptics.perform(this)
        hideNotificationPreviewPopup()
        if (pulse == null) {
            openPanel()
            return
        }
        ItemLauncher.launchNotificationFloating(
            context = this,
            packageName = pulse.packageName,
            contentIntent = pulse.contentIntent
        )
    }

    private var notificationPreviewView: View? = null

    /**
     * Despliega la vista previa de la notificación saliendo directamente desde el
     * icono del borde, manteniendo el icono visible para poder cerrarla desde ahí.
     */
    private fun showNotificationPreviewFromEdge() {
        val pulse = ClipboardHistoryStore.latestNotification ?: return
        // Mantiene el icono del borde visible mientras la vista previa está abierta
        gestureHandler.removeCallbacks(collapseAlertRunnable)
        showNotificationPreviewPopup(pulse)
    }

    private fun dismissNotificationPreviewAndCollapse() {
        hideNotificationPreviewPopup()
        collapseLiveAlert()
    }

    private fun showNotificationPreviewPopup(pulse: NotificationPulse) {
        hideNotificationPreviewPopup()
        if (!Settings.canDrawOverlays(this)) return

        val dm = resources.displayMetrics
        val side = Prefs.panelSide(this)
        val isLeft = side == PanelSide.START
        val handleW = handleView?.width?.takeIf { it > 0 } ?: dp(60)
        val anchorOffsetX = handleW + dp(6)
        val cardWidth = (dm.widthPixels - anchorOffsetX - dp(16)).coerceIn(dp(220), dp(336))

        // Altura Y exactamente alineada con el icono de notificación del borde
        val loc = IntArray(2)
        val anchorY = if (handleView != null && handleView!!.isAttachedToWindow) {
            handleView!!.getLocationOnScreen(loc)
            loc[1]
        } else {
            (dm.heightPixels * 0.36f).toInt()
        }
        val statusRes = resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusPx = if (statusRes > 0) resources.getDimensionPixelSize(statusRes) else dp(32)
        val clampedY = (anchorY - dp(14)).coerceIn(statusPx + dp(8), (dm.heightPixels - dp(210)).coerceAtLeast(statusPx + dp(8)))

        val locked = isDeviceLocked()
        val spec = Prefs.panelStyle(this).visualSpec(light = false)
        val accent = pulse.accentColor ?: spec.primary.toArgb()

        val card = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            elevation = dp(10).toFloat()
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(android.graphics.Color.argb(244, 16, 18, 28))
                setStroke(dp(1), accent)
            }
            setOnClickListener {
                collapseLiveAlert()
                openLatestNotification()
            }
        }

        // Permite cerrar deslizando la tarjeta hacia el borde del que salió
        var swipeStartX = 0f
        var swiping = false
        card.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeStartX = event.rawX
                    swiping = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - swipeStartX
                    val towardEdge = if (isLeft) -dx else dx
                    if (towardEdge > touchSlop) {
                        swiping = true
                        v.translationX = dx
                        v.alpha = (1f - (towardEdge / dp(140).toFloat())).coerceIn(0.25f, 1f)
                        true
                    } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (swiping) {
                        val dx = event.rawX - swipeStartX
                        val towardEdge = if (isLeft) -dx else dx
                        if (towardEdge > dp(56)) {
                            Haptics.perform(this@EdgePanelService)
                            dismissNotificationPreviewAndCollapse()
                        } else {
                            v.animate().translationX(0f).alpha(1f).setDuration(140L).start()
                        }
                        true
                    } else false
                }
                else -> false
            }
        }

        val headerRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        if (pulse.appIcon != null) {
            val icon = android.widget.ImageView(this).apply {
                setImageBitmap(pulse.appIcon)
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, v.width, v.height, dp(8).toFloat())
                    }
                }
            }
            headerRow.addView(icon, android.widget.LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginEnd = dp(8)
            })
        }

        val appTitle = android.widget.TextView(this).apply {
            text = pulse.appName
            textSize = 12f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setTextColor(accent)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        headerRow.addView(appTitle, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val closeBtn = android.widget.TextView(this).apply {
            text = "✕"
            textSize = 13f
            setTextColor(android.graphics.Color.argb(200, 255, 255, 255))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener {
                Haptics.perform(this@EdgePanelService)
                dismissNotificationPreviewAndCollapse()
            }
        }
        headerRow.addView(closeBtn)
        card.addView(headerRow)

        val titleText = if (locked) "Nueva notificación" else pulse.title
        if (titleText.isNotBlank()) {
            card.addView(
                android.widget.TextView(this).apply {
                    text = titleText
                    textSize = 14f
                    setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    setTextColor(android.graphics.Color.WHITE)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                },
                android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            )
        }

        val bodyText = when {
            locked -> "Contenido oculto mientras el teléfono está bloqueado"
            pulse.textPreview.isNotBlank() -> pulse.textPreview
            else -> "Toca para abrir en ventana flotante"
        }
        card.addView(
            android.widget.TextView(this).apply {
                text = bodyText
                textSize = 13f
                setTextColor(android.graphics.Color.argb(220, 232, 236, 245))
                maxLines = 6
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        )

        val actionsRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        fun makeActionChip(label: String, highlight: Boolean, onClick: () -> Unit): android.widget.TextView =
            android.widget.TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                setTextColor(if (highlight) accent else android.graphics.Color.WHITE)
                setPadding(dp(11), dp(6), dp(11), dp(6))
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(
                        if (highlight) android.graphics.Color.argb(46, android.graphics.Color.red(accent), android.graphics.Color.green(accent), android.graphics.Color.blue(accent))
                        else android.graphics.Color.argb(32, 255, 255, 255)
                    )
                }
                setOnClickListener {
                    Haptics.perform(this@EdgePanelService)
                    onClick()
                }
            }

        if (!locked) {
            pulse.actions.take(2).forEach { action ->
                actionsRow.addView(
                    makeActionChip(action.title, highlight = false) {
                        dismissNotificationPreviewAndCollapse()
                        runCatching { sendNotificationActionPendingIntent(action.intent) }
                    },
                    android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) }
                )
            }
        }

        actionsRow.addView(
            makeActionChip("Abrir flotante", highlight = true) {
                collapseLiveAlert()
                openLatestNotification()
            }
        )

        card.addView(
            actionsRow,
            android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        )

        val params = WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = (if (isLeft) Gravity.START else Gravity.END) or Gravity.TOP
            x = anchorOffsetX
            y = clampedY
        }

        runCatching {
            val startOffset = (if (isLeft) -dp(26) else dp(26)).toFloat()
            card.alpha = 0f
            card.translationX = startOffset
            card.scaleX = 0.92f
            card.scaleY = 0.92f
            windowManager.addView(card, params)
            notificationPreviewView = card
            card.animate()
                .alpha(1f)
                .translationX(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(190L)
                .start()
        }
    }

    private fun hideNotificationPreviewPopup() {
        notificationPreviewView?.let { runCatching { windowManager.removeView(it) } }
        notificationPreviewView = null
    }

    private fun prefetchPreviousApp(updatePreview: Boolean = false) {
        prefetchPreviousJob?.cancel()
        prefetchPreviousJob = gestureScope.launch {
            val target = withContext(Dispatchers.IO) {
                runCatching { LastAppNavigator.previousAppInfo(this@EdgePanelService) }.getOrNull()
            }
            val bmp = withContext(Dispatchers.IO) {
                runCatching { target?.icon?.toBitmap(84, 84) }.getOrNull()
            }
            cachedPreviousTarget = target
            cachedPreviousIcon = bmp
            if (updatePreview && pullArmed && !pullTriggered) {
                handleView?.updatePreviewIcon(bmp)
            }
        }
    }

    private fun openPanelFromLiveAlert() {
        Haptics.perform(this)
        hideNotificationPreviewPopup()
        collapseLiveAlert()
        val primaryAction = Prefs.edgeGestureAction(this, EdgeGesture.SINGLE_TAP).takeIf {
            it == EdgeGestureAction.OPEN_PANEL || it == EdgeGestureAction.OPEN_SPOTLIGHT
        } ?: EdgeGestureAction.OPEN_PANEL
        executeAction(primaryAction, EdgeGesture.SWIPE_IN)
    }

    private fun handleTouch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downRawX = event.rawX
            downRawY = event.rawY
            rejectedGesture = false
            doubleTapHandled = false
            pullInwardActive = false
            downDuringLiveAlert = handleView?.isShowingLiveAlert() == true || notificationPreviewView != null
            pullDownRecentsTriggered = false
            pullRecentsHighlighted = false
            pullStartY = event.rawY
            pullBackTickPlayed = false
            dualSelectorPending = false
            pullArmed = false
            pullTriggered = false
            gestureHandler.removeCallbacks(armDualSelectorAction)
            gestureHandler.removeCallbacks(holdAction)
            handleView?.alpha = 1f
            if (!downDuringLiveAlert && Prefs.edgeGestureAction(this, EdgeGesture.PULL_HOLD) == EdgeGestureAction.LAST_APP) {
                prefetchPreviousApp()
            }
        }
        tapDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true

            MotionEvent.ACTION_MOVE -> {
                if (doubleTapHandled || pullTriggered) return true
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (abs(dx) > touchSlop || abs(dy) > touchSlop) rejectedGesture = true
                val inward = if (Prefs.panelSide(this) == PanelSide.START) dx else -dx
                if (downDuringLiveAlert) {
                    if (inward >= dp(20) && abs(dx) > abs(dy) * 1.05f) {
                        pullTriggered = true
                        rejectedGesture = true
                        downDuringLiveAlert = false
                        dualSelectorPending = false
                        pullArmed = false
                        gestureHandler.removeCallbacks(armDualSelectorAction)
                        gestureHandler.removeCallbacks(holdAction)
                        gestureHandler.removeCallbacks(collapseAlertRunnable)
                        openPanelFromLiveAlert()
                    }
                    return true
                }
                val holdGestureAction = Prefs.edgeGestureAction(this, EdgeGesture.PULL_HOLD)

                if (!pullInwardActive && inward >= dp(18) && abs(dx) > abs(dy) * 1.05f) {
                    pullInwardActive = true
                    pullStartY = event.rawY
                    pullBackTickPlayed = false
                    dualSelectorPending = false
                    pullRecentsHighlighted = false
                    gestureHandler.removeCallbacks(collapseAlertRunnable)
                    setOverlayExpanded(true)
                    handleView?.showBackPull((inward / dp(52)).coerceIn(0.25f, 1f))
                }

                if (pullInwardActive) {
                    val pullDy = event.rawY - pullStartY
                    when {
                        // Regresar el dedo al borde cancela Atrás y cualquier espera armada
                        inward < dp(12) -> {
                            pullInwardActive = false
                            dualSelectorPending = false
                            pullArmed = false
                            pullRecentsHighlighted = false
                            pullBackTickPlayed = false
                            gestureHandler.removeCallbacks(armDualSelectorAction)
                            gestureHandler.removeCallbacks(holdAction)
                            handleView?.setPullRecentsSelected(false)
                            handleView?.scaleX = 1f
                            collapseLiveAlert()
                        }

                        // Selector dual (arriba = última app, abajo = Multitarea)
                        // Solo se despliega tras sostener un instante para no secuestrar un Atrás rápido.
                        holdGestureAction == EdgeGestureAction.LAST_APP -> {
                            if (!pullBackTickPlayed && inward >= dp(22)) {
                                pullBackTickPlayed = true
                                Haptics.perform(this)
                            }
                            if (!pullArmed) {
                                handleView?.showBackPull((inward / dp(52)).coerceIn(0.25f, 1f))
                                if (inward >= dp(32)) {
                                    if (!dualSelectorPending) {
                                        dualSelectorPending = true
                                        gestureHandler.removeCallbacks(armDualSelectorAction)
                                        gestureHandler.postDelayed(armDualSelectorAction, DUAL_SELECTOR_DELAY_MS)
                                    }
                                } else if (dualSelectorPending) {
                                    dualSelectorPending = false
                                    gestureHandler.removeCallbacks(armDualSelectorAction)
                                }
                            } else {
                                if (!pullRecentsHighlighted && pullDy >= dp(44)) {
                                    pullRecentsHighlighted = true
                                    gestureHandler.removeCallbacks(holdAction)
                                    handleView?.setPullRecentsSelected(true)
                                    Haptics.perform(this)
                                } else if (pullRecentsHighlighted && pullDy < dp(28)) {
                                    pullRecentsHighlighted = false
                                    handleView?.setPullRecentsSelected(false)
                                    handleView?.restartLastAppHoldProgress(HOLD_DELAY_MS)
                                    Haptics.perform(this)
                                    gestureHandler.removeCallbacks(holdAction)
                                    gestureHandler.postDelayed(holdAction, HOLD_DELAY_MS)
                                }
                            }
                        }

                        // Deslizar hacia abajo durante el jalón (cuando PULL_HOLD no es LAST_APP) abre Multitarea al instante
                        pullDy >= dp(52) -> {
                            gestureHandler.removeCallbacks(armDualSelectorAction)
                            gestureHandler.removeCallbacks(holdAction)
                            pullTriggered = true
                            pullDownRecentsTriggered = true
                            dualSelectorPending = false
                            pullArmed = false
                            pullInwardActive = false
                            handleView?.scaleX = 1f
                            Haptics.perform(this, strong = true)
                            collapseLiveAlert()
                            if (!SplitScreenService.performRecents()) {
                                promptAccessibilityNeeded()
                            }
                        }

                        else -> {
                            if (!pullBackTickPlayed && inward >= dp(22)) {
                                pullBackTickPlayed = true
                                Haptics.perform(this)
                            }

                            if (inward >= dp(32) && holdGestureAction != EdgeGestureAction.NONE) {
                                if (!pullArmed) {
                                    pullArmed = true
                                    setOverlayExpanded(true)
                                    handleView?.showBackPull((inward / dp(52)).coerceIn(0.25f, 1f))
                                    handleView?.scaleX = 1.10f
                                    gestureHandler.removeCallbacks(holdAction)
                                    gestureHandler.postDelayed(holdAction, HOLD_DELAY_MS)
                                }
                            } else {
                                if (pullArmed && inward < dp(18)) {
                                    pullArmed = false
                                    gestureHandler.removeCallbacks(holdAction)
                                    handleView?.scaleX = 1f
                                }
                                if (!pullArmed) {
                                    setOverlayExpanded(true)
                                    handleView?.showBackPull((inward / dp(52)).coerceIn(0.25f, 1f))
                                }
                            }
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gestureHandler.removeCallbacks(armDualSelectorAction)
                gestureHandler.removeCallbacks(holdAction)
                val wasPullVisual = handleView?.liveMode == EdgeLiveMode.LAST_APP_PREVIEW ||
                    handleView?.liveMode == EdgeLiveMode.BACK_PULL
                val wasPullInward = pullInwardActive
                val wasLiveAlert = downDuringLiveAlert
                val wasRecentsSelected = pullRecentsHighlighted
                dualSelectorPending = false
                pullArmed = false
                pullInwardActive = false
                downDuringLiveAlert = false
                pullRecentsHighlighted = false
                pullBackTickPlayed = false
                handleView?.setPullRecentsSelected(false)
                handleView?.scaleX = 1f
                if (event.actionMasked == MotionEvent.ACTION_UP &&
                    wasRecentsSelected && !pullTriggered
                ) {
                    pullTriggered = true
                    pullDownRecentsTriggered = true
                    Haptics.perform(this, strong = true)
                    collapseLiveAlert()
                    if (!SplitScreenService.performRecents()) {
                        promptAccessibilityNeeded()
                    }
                    return true
                }
                if (wasPullVisual && !pullTriggered) {
                    collapseLiveAlert()
                }
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                val moved = rejectedGesture || abs(dx) > touchSlop || abs(dy) > touchSlop
                if (event.actionMasked == MotionEvent.ACTION_UP &&
                    !doubleTapHandled && moved && !pullTriggered
                ) {
                    val inward = if (Prefs.panelSide(this) == PanelSide.START) dx else -dx
                    if (wasPullInward) {
                        collapseLiveAlert()
                        executeGesture(EdgeGesture.SWIPE_IN)
                    } else if (inward >= dp(20) && abs(dx) > abs(dy) * 1.05f) {
                        if (wasLiveAlert) {
                            openPanelFromLiveAlert()
                        } else {
                            collapseLiveAlert()
                            executeGesture(EdgeGesture.SWIPE_IN)
                        }
                    } else if (abs(dy) >= dp(32) && abs(dy) > abs(dx) * 1.5f) {
                        collapseLiveAlert()
                        executeGesture(if (dy < 0) EdgeGesture.SWIPE_UP else EdgeGesture.SWIPE_DOWN)
                    }
                }
                if (handleView?.isShowingLiveAlert() != true && !wasPullVisual) {
                    resetHandleVisual()
                }
                return true
            }
        }
        return false
    }

    private fun executeGesture(gesture: EdgeGesture) {
        val action = Prefs.edgeGestureAction(this, gesture)
        executeAction(action, gesture)
    }

    private fun executeAction(action: EdgeGestureAction, gesture: EdgeGesture) {
        when (action) {
            EdgeGestureAction.OPEN_PANEL -> openPanel()
            EdgeGestureAction.OPEN_SPOTLIGHT -> openSpotlight()
            EdgeGestureAction.OPEN_CONTROLS -> openControls("actions")
            EdgeGestureAction.OPEN_BRIGHTNESS -> openControls("brightness")
            EdgeGestureAction.OPEN_VOLUME -> openControls("volume")
            EdgeGestureAction.TOGGLE_SILENT -> toggleSilent()
            EdgeGestureAction.OPEN_NOTIFICATIONS -> {
                Haptics.perform(this)
                if (!SplitScreenService.openNotificationShade(this)) promptAccessibilityNeeded()
            }
            EdgeGestureAction.OPEN_CLIPBOARD -> openQuickClip("clipboard")
            EdgeGestureAction.LAST_APP -> openLastApp()
            EdgeGestureAction.SYSTEM_BACK -> {
                val ok = SplitScreenService.performBack()
                if (ok) {
                    Haptics.perform(this)
                } else if (gesture != EdgeGesture.SWIPE_IN) {
                    promptAccessibilityNeeded()
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastBackAccessibilityHintMs > 6_000L) {
                        lastBackAccessibilityHintMs = now
                        Toast.makeText(
                            this,
                            "Activa Nexo · Parejas de apps en Accesibilidad para usar el gesto Atrás.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            EdgeGestureAction.SYSTEM_HOME -> {
                Haptics.perform(this)
                if (!SplitScreenService.performHome()) {
                    startOverlayActivity(
                        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    )
                }
            }
            EdgeGestureAction.SYSTEM_RECENTS -> {
                Haptics.perform(this)
                if (!SplitScreenService.performRecents()) promptAccessibilityNeeded()
            }
            EdgeGestureAction.TAKE_SCREENSHOT -> {
                Haptics.perform(this)
                if (!SplitScreenService.performTakeScreenshot()) promptAccessibilityNeeded()
            }
            EdgeGestureAction.TOGGLE_FLASHLIGHT -> toggleFlashlight()
            EdgeGestureAction.VOICE_ASSISTANT -> openVoiceAssistant()
            EdgeGestureAction.MINIMIZE_TO_BUBBLE -> minimizeCurrentAppToBubble()
            EdgeGestureAction.SWITCH_SIDE -> toggleHandleSide()
            EdgeGestureAction.LAUNCH_APP -> launchConfiguredApp(gesture)
            EdgeGestureAction.NONE -> Unit
        }
    }

    private fun toggleHandleSide() {
        val nextSide = if (Prefs.panelSide(this) == PanelSide.END) PanelSide.START else PanelSide.END
        Prefs.setPanelSide(this, nextSide)
        Haptics.perform(this, strong = true)
        Toast.makeText(
            this,
            if (nextSide == PanelSide.START) "Tirador cambiado a la izquierda" else "Tirador cambiado a la derecha",
            Toast.LENGTH_SHORT
        ).show()
        // Defer overlay rebuild so the current touch MotionEvent finishes dispatching cleanly.
        gestureHandler.post {
            hideNotificationPreviewPopup()
            collapseLiveAlert()
            addHandle()
        }
    }

    private fun minimizeCurrentAppToBubble() {
        if (!Prefs.floatingBubbleEnabled(this)) {
            Toast.makeText(
                this,
                "La burbuja flotante de Nexo está desactivada en Ajustes",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        Haptics.perform(this, strong = true)
        if (!UsageStore(this).hasUsageAccess()) {
            val existing = FloatingWindowRegistry.entries.value.firstOrNull()
            if (existing != null) {
                FloatingWindowRegistry.markAllMinimized(this)
                sendToHomeBackground()
            } else {
                openControls("lastapp")
                Toast.makeText(
                    this,
                    "Autoriza el acceso al uso para detectar y minimizar la app actual a burbuja",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        gestureScope.launch {
            val active = withContext(Dispatchers.IO) {
                runCatching { LastAppNavigator.currentForegroundAppInfo(this@EdgePanelService) }.getOrNull()
            }
            if (active != null) {
                FloatingWindowRegistry.registerMinimized(this@EdgePanelService, active.packageName)
                sendToHomeBackground()
            } else {
                val existing = FloatingWindowRegistry.entries.value.firstOrNull()
                if (existing != null) {
                    FloatingWindowRegistry.markAllMinimized(this@EdgePanelService)
                    sendToHomeBackground()
                } else {
                    Toast.makeText(
                        this@EdgePanelService,
                        "No se detectó una app activa para minimizar",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun sendToHomeBackground() {
        if (!SplitScreenService.performHome()) {
            startOverlayActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            )
        }
    }

    private fun openFloatingWindowMenu(startSplit: Boolean = false) {
        Haptics.perform(this)
        startOverlayActivity(
            Intent(this, FloatingWindowMenuActivity::class.java).apply {
                if (startSplit) putExtra(FloatingWindowMenuActivity.EXTRA_START_SPLIT, true)
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
        )
    }

    private fun openLastApp() {
        val cached = cachedPreviousTarget
        if (cached != null) {
            cachedPreviousTarget = null
            cachedPreviousIcon = null
            LastAppNavigator.recordManualSwitch(null, cached.packageName)
            runCatching { startOverlayActivity(cached.launchIntent) }.onFailure {
                Toast.makeText(this, "Android no permitió abrir la aplicación anterior", Toast.LENGTH_SHORT).show()
            }
            return
        }
        gestureScope.launch {
            val target = withContext(Dispatchers.IO) {
                runCatching { LastAppNavigator.previousAppInfo(this@EdgePanelService) }.getOrNull()
            }
            if (target != null) {
                LastAppNavigator.recordManualSwitch(null, target.packageName)
                runCatching { startOverlayActivity(target.launchIntent) }.onFailure {
                    Toast.makeText(this@EdgePanelService, "Android no permitió abrir la aplicación anterior", Toast.LENGTH_SHORT).show()
                }
            } else if (!UsageStore(this@EdgePanelService).hasUsageAccess() && !SplitScreenService.isRunning()) {
                openControls("lastapp")
            } else {
                Toast.makeText(this@EdgePanelService, "No hay una aplicación anterior disponible en el historial", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleSilent() {
        Haptics.perform(this)
        val audio = getSystemService(AudioManager::class.java) ?: return
        if (audio.ringerMode == AudioManager.RINGER_MODE_SILENT) {
            if (SoundControl.restoreNormalSound(this)) {
                Toast.makeText(this, "Sonido normal", Toast.LENGTH_SHORT).show()
            }
        } else {
            gestureScope.launch {
                SoundControl.cancelTimedSilence(this@EdgePanelService)
                when (SoundControl.silenceWithoutRestrictingNotifications(this@EdgePanelService)) {
                    SilenceResult.SILENCED ->
                        Toast.makeText(this@EdgePanelService, "Teléfono en silencio", Toast.LENGTH_SHORT).show()
                    SilenceResult.PERMISSION_REQUIRED -> {
                        Toast.makeText(this@EdgePanelService, "Autoriza a Nexo para activar silencio", Toast.LENGTH_SHORT).show()
                        startOverlayActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    }
                    SilenceResult.FAILED ->
                        Toast.makeText(this@EdgePanelService, "No se pudo activar el modo silencio", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun toggleFlashlight() {
        Haptics.perform(this)
        val cm = getSystemService(CameraManager::class.java)
        val id = torchCameraId ?: cm?.cameraIdList?.firstOrNull { camId ->
            runCatching {
                cm.getCameraCharacteristics(camId).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }.getOrDefault(false)
        }
        if (cm == null || id == null) {
            Toast.makeText(this, "No se encontró linterna disponible", Toast.LENGTH_SHORT).show()
            return
        }
        val next = !torchEnabled
        runCatching {
            cm.setTorchMode(id, next)
            torchEnabled = next
        }.onFailure {
            Toast.makeText(this, "No se pudo cambiar la linterna", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openVoiceAssistant() {
        Haptics.perform(this)
        val voice = Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/voice"))
            .setPackage("com.openai.chatgpt")
        val opened = runCatching { startOverlayActivity(voice); true }.getOrDefault(false)
        if (!opened) {
            val app = packageManager.getLaunchIntentForPackage("com.openai.chatgpt")
            if (app == null || runCatching { startOverlayActivity(app) }.isFailure) {
                val fallback = Intent(Intent.ACTION_VOICE_COMMAND)
                runCatching { startOverlayActivity(fallback) }.onFailure {
                    Toast.makeText(this, "No se encontró un asistente de voz instalado", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun launchConfiguredApp(gesture: EdgeGesture) {
        Haptics.perform(this)
        val pkg = Prefs.edgeGestureApp(this, gesture)
        if (pkg.isNullOrBlank()) {
            Toast.makeText(this, "Elige una app para este gesto en Ajustes de Nexo", Toast.LENGTH_SHORT).show()
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch == null || runCatching { startOverlayActivity(launch) }.isFailure) {
            Toast.makeText(this, "No se pudo abrir la aplicación asignada", Toast.LENGTH_SHORT).show()
        }
    }

    private fun promptAccessibilityNeeded() {
        Toast.makeText(this, "Activa Nexo en Accesibilidad para usar esta acción", Toast.LENGTH_SHORT).show()
    }

    private fun resetHandleVisual() {
        handleView?.let {
            it.alpha = Prefs.activatorOpacity(this)
            it.translationX = 0f
            it.scaleX = 1f
        }
    }

    private fun sendNotificationActionPendingIntent(pendingIntent: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val opts = ActivityOptions.makeBasic().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                    setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                    )
                } else {
                    @Suppress("DEPRECATION")
                    setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                }
            }.toBundle()
            pendingIntent.send(null, 0, null, null, null, null, opts)
        } else {
            pendingIntent.send()
        }
    }

    /** Lanza actividades desde el overlay de forma directa sin opciones de PendingIntent innecesarias. */
    private fun startOverlayActivity(rawIntent: Intent) {
        val intent = Intent(rawIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
    }

    private fun openPanel() {
        Haptics.perform(this)
        startOverlayActivity(
            Intent(this, SearchActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
        )
    }

    private fun openSpotlight() {
        Haptics.perform(this)
        islandView?.triggerLaunchPulse()
        startOverlayActivity(
            Intent(this, SpotlightSearchActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
        )
    }

    private fun openControls(mode: String) {
        Haptics.perform(this)
        startOverlayActivity(
            Intent(this, ActivatorControlsActivity::class.java)
                .putExtra("control", mode)
                .addFlags(
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
        )
    }

    private fun openQuickClip(mode: String) {
        Haptics.perform(this)
        startOverlayActivity(
            Intent(this, QuickClipActivity::class.java)
                .putExtra("mode", mode)
                .addFlags(
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
        )
    }

    private fun setHandleVisible(visible: Boolean) {
        val effectiveVisible = visible && !isPausedForPrivacy
        if (!effectiveVisible) {
            gestureHandler.removeCallbacks(collapseAlertRunnable)
            gestureHandler.removeCallbacks(islandAlertTimeoutRunnable)
            gestureHandler.removeCallbacks(islandExpandTimeoutRunnable)
            islandTemporaryAlert = false
            islandMediaExpanded = false
            islandHubExpanded = false
            islandNotificationExpanded = false
            handleView?.collapseToIdle { setOverlayExpanded(false) }
            if (!isPausedForPrivacy && calibrationMode != IslandCalibrationMode.OFF) {
                refreshIslandIdleState()
            } else {
                renderIsland(IslandDisplayState(mode = IslandMode.HIDDEN))
            }
        } else {
            refreshIslandIdleState()
        }
        handleView?.visibility = if (effectiveVisible) View.VISIBLE else View.GONE
    }

    private fun applyPrivacyPauseState(paused: Boolean) {
        isPausedForPrivacy = paused
        if (paused) {
            gestureHandler.removeCallbacks(autoOpenUnlockRunnable)
            gestureHandler.removeCallbacks(collapseAlertRunnable)
            gestureHandler.removeCallbacks(islandAlertTimeoutRunnable)
            gestureHandler.removeCallbacks(islandExpandTimeoutRunnable)
            gestureHandler.removeCallbacks(islandLiveTickRunnable)
            gestureHandler.removeCallbacks(mediaPauseHideRunnable)
            gestureHandler.removeCallbacks(holdAction)
            hideNotificationPreviewPopup()
            floatingWidget.close()
            floatingBubble.setSuppressed(true)
            removeDynamicIsland()
            removeHandle()
        } else {
            if (Prefs.isPanelEnabled(this)) {
                addHandle()
                setupDynamicIsland()
            }
            setHandleVisible(!hostUiVisible && !panelUiVisible)
            floatingBubble.setSuppressed(hostUiVisible || panelUiVisible)
            floatingBubble.sync()
        }
        updateForegroundNotification()
    }

    private fun maxOffset(): Int {
        val halfScreen = screenHeight() / 2f
        val halfHandle = idleHeightPx / 2f
        val margin = dp(28)
        return (halfScreen - halfHandle - margin).toInt().coerceAtLeast(0)
    }

    private fun screenHeight(): Int = resources.displayMetrics.heightPixels

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, EdgePanelService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)

        if (isPausedForPrivacy) {
            builder
                .setContentTitle("Nexo en pausa (Modo bancos)")
                .setContentText("Overlays ocultos. Toca Reanudar al salir de tu banco.")
                .addAction(0, "Reanudar", togglePauseIntent)
            if (SplitScreenService.isRunning()) {
                val accIntent = PendingIntent.getActivity(
                    this,
                    2,
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(0, "Accesibilidad", accIntent)
            }
        } else {
            builder
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(getString(R.string.notification_text))
                .addAction(0, "Pausar", togglePauseIntent)
        }

        return builder.build()
    }

    private fun updateForegroundNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, buildForegroundNotification())
        }
    }

    private fun startForegroundNotification() {
        val notification = buildForegroundNotification()

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }

        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    companion object {
        private const val CHANNEL_ID = "nexo_edge_panel"
        private const val NOTIFICATION_ID = 42
        const val ACTION_STOP = "com.stree.nexo.action.STOP_PANEL"
        const val ACTION_TOGGLE_PAUSE = "com.stree.nexo.action.TOGGLE_PAUSE"
        const val ACTION_OPEN_ACCESSIBILITY = "com.stree.nexo.action.OPEN_ACCESSIBILITY"
        private const val EXTRA_PAUSED = "paused"
        private const val ACTION_REFRESH = "com.stree.nexo.action.REFRESH_PANEL"
        private const val ACTION_SYNC_BUBBLE = "com.stree.nexo.action.SYNC_FLOATING_BUBBLE"
        private const val ACTION_WIDGET = "com.stree.nexo.action.SHOW_WIDGET"

        /** Pausa antes de pasar de Atrás rápido al selector dual (Última app / Multitarea). */
        private const val DUAL_SELECTOR_DELAY_MS = 210L

        /** Tiempo con el dedo quieto para ejecutar el gesto Jalar y sostener. */
        private const val HOLD_DELAY_MS = 380L

        /** Tiempo que permanece iluminada la barra viva tras un evento. */
        private const val LIVE_ALERT_DURATION_MS = 4_000L

        /** Tiempo que permanece activa una alerta en la Isla Dinámica. */
        private const val ISLAND_ALERT_DURATION_MS = 4_400L

        fun showWidget(context: Context, itemId: String) {
            if (Settings.canDrawOverlays(context)) {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, EdgePanelService::class.java)
                        .setAction(ACTION_WIDGET)
                        .putExtra("item_id", itemId)
                )
            }
        }

        fun notifyCopyDetected(context: Context) {
            instance?.let { service ->
                service.gestureHandler.post { service.triggerCopyAlert() }
            }
        }

        fun notifyScreenshotDetected(context: Context) {
            instance?.let { service ->
                service.gestureHandler.post { service.triggerScreenshotAlert() }
            }
        }

        fun notifyNotificationPulse(context: Context, pulse: NotificationPulse) {
            instance?.let { service ->
                service.gestureHandler.post { service.triggerNotificationAlert(pulse) }
            }
        }

        fun notifyNotificationRemoved(context: Context, key: String) {
            instance?.let { service ->
                service.gestureHandler.post {
                    val matchesRecent = service.latestIslandNotification?.key == key
                    if (matchesRecent) service.latestIslandNotification = null
                    if (service.activeNotifKey == key) {
                        service.collapseIslandAllTemp()
                    } else if (matchesRecent) {
                        service.refreshIslandIdleState()
                    }
                }
            }
        }

        fun notifyCallUpdate(context: Context, call: CallPulse?) {
            instance?.let { service ->
                service.gestureHandler.post {
                    service.currentCall = call
                    service.refreshIslandIdleState()
                }
            }
        }

        @Volatile
        private var instance: EdgePanelService? = null

        @Volatile
        var isPausedForPrivacy: Boolean = false

        @Volatile
        private var hostUiVisible = false

        @Volatile
        private var panelUiVisible = false

        @Volatile
        private var calibrationMode: IslandCalibrationMode = IslandCalibrationMode.OFF

        fun isPaused(): Boolean = isPausedForPrivacy

        fun togglePause(context: Context) {
            setPaused(context, !isPausedForPrivacy)
        }

        fun setPaused(context: Context, paused: Boolean) {
            isPausedForPrivacy = paused
            val running = instance
            if (running != null) {
                running.gestureHandler.post { running.applyPrivacyPauseState(paused) }
                return
            }
            if (Settings.canDrawOverlays(context)) {
                runCatching {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, EdgePanelService::class.java)
                            .setAction(ACTION_TOGGLE_PAUSE)
                            .putExtra(EXTRA_PAUSED, paused)
                    )
                }
            }
        }

        fun onAccessibilityStateChanged(context: Context) {
            instance?.let { service ->
                service.gestureHandler.post {
                    service.updateHandleGestureExclusion()
                    service.updateForegroundNotification()
                }
            }
        }

        fun setIslandCalibrationPreview(active: Boolean) {
            setIslandCalibrationMode(if (active) IslandCalibrationMode.IDLE else IslandCalibrationMode.OFF)
        }

        fun setIslandCalibrationMode(mode: IslandCalibrationMode) {
            calibrationMode = mode
            instance?.let { service ->
                service.gestureHandler.post {
                    service.islandTemporaryAlert = false
                    service.islandMediaExpanded = false
                    service.islandHubExpanded = false
                    service.islandNotificationExpanded = false
                    service.refreshIslandIdleState()
                }
            }
        }

        fun refreshIslandLive() {
            instance?.let { service ->
                service.gestureHandler.post {
                    service.invalidatePlaylistCache()
                    service.refreshIslandIdleState()
                }
            }
        }

        fun reattachDynamicIsland(context: Context) {
            instance?.let { service ->
                service.gestureHandler.post {
                    service.setupDynamicIsland()
                }
            }
        }

        fun triggerIslandTestAlert(context: Context) {
            val service = instance ?: return
            service.gestureHandler.post {
                val prev = calibrationMode
                calibrationMode = IslandCalibrationMode.COMPACT
                service.showIslandAlert(
                    IslandDisplayState(
                        mode = IslandMode.NOTIFICATION,
                        title = "Nexo · Prueba",
                        subtitle = "Texto seguro debajo de la cámara",
                        calibrationGuide = true
                    ),
                    durationMs = 4_000L
                )
                service.gestureHandler.postDelayed({
                    calibrationMode = prev
                    service.refreshIslandIdleState()
                }, 4_100L)
            }
        }

        fun setPanelOpen(open: Boolean) {
            panelUiVisible = open
            instance?.let { service ->
                service.gestureHandler.post {
                    service.setHandleVisible(!isPausedForPrivacy && !hostUiVisible && !panelUiVisible)
                    service.floatingBubble.setSuppressed(isPausedForPrivacy || hostUiVisible || panelUiVisible)
                }
            }
        }

        /** Hides the edge handle and dynamic island while Nexo's own UI is in front. */
        fun setHandleVisible(visible: Boolean) {
            hostUiVisible = !visible
            instance?.let { service ->
                service.gestureHandler.post {
                    service.setHandleVisible(!isPausedForPrivacy && !hostUiVisible && !panelUiVisible)
                    service.floatingBubble.setSuppressed(isPausedForPrivacy || hostUiVisible || panelUiVisible)
                }
            }
        }

        fun syncFloatingBubble(context: Context) {
            val running = instance
            if (running != null) {
                running.gestureHandler.post {
                    if (!Prefs.floatingBubbleEnabled(running)) {
                        running.floatingBubble.hide()
                        return@post
                    }
                    running.floatingBubble.setSuppressed(isPausedForPrivacy || hostUiVisible || panelUiVisible)
                    if (!isPausedForPrivacy) {
                        running.floatingBubble.sync()
                    }
                }
                return
            }
            if (isPausedForPrivacy) return
            if (Prefs.floatingBubbleEnabled(context) &&
                Settings.canDrawOverlays(context) &&
                FloatingWindowRegistry.entries.value.isNotEmpty()
            ) {
                runCatching {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, EdgePanelService::class.java).setAction(ACTION_SYNC_BUBBLE)
                    )
                }
            }
        }

        fun minimizeToBackground(context: Context) {
            val running = instance
            if (running != null) {
                running.gestureHandler.post { running.sendToHomeBackground() }
                return
            }
            if (!SplitScreenService.performHome()) {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_HOME)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, EdgePanelService::class.java)
            )
        }

        fun refresh(context: Context) {
            if (Prefs.isPanelEnabled(context) && Settings.canDrawOverlays(context)) {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, EdgePanelService::class.java).setAction(ACTION_REFRESH)
                )
            }
        }

        fun syncSilentTimer(context: Context) {
            instance?.let { service ->
                service.gestureHandler.post { service.rescheduleSilentTimer() }
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, EdgePanelService::class.java))
        }
    }
}
