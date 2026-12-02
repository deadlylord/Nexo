package com.stree.nexo.media

import android.app.KeyguardManager
import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Process
import android.provider.MediaStore
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

data class QueueTrack(
    val queueId: Long,
    val title: String,
    val art: android.graphics.Bitmap? = null
)

data class IslandShortcutItem(
    val id: String,
    val label: String,
    val packageName: String,
    val shortcutId: String,
    val icon: android.graphics.Bitmap? = null
)

data class NowPlaying(
    val title: String,
    val artist: String,
    val playing: Boolean,
    val actions: Long,
    val controller: MediaController,
    val packageName: String = controller.packageName.orEmpty(),
    val albumArt: android.graphics.Bitmap? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val positionUpdateTimeMs: Long = 0L,
    val playbackSpeed: Float = 1f,
    val queue: List<QueueTrack> = emptyList(),
    val isShuffleActive: Boolean = false
)

enum class OpenMusicResult {
    OPENED,
    PERMISSION_REQUIRED,
    NO_ACTIVE_APP
}

/** Uses media-session metadata and ephemeral live notification headers for Dynamic Island. */
class MediaControlService : NotificationListenerService() {
    companion object {
        private val mutablePlayback = MutableStateFlow<NowPlaying?>(null)
        val playback = mutablePlayback.asStateFlow()

        fun isAuthorized(context: Context): Boolean =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

        private fun selectController(list: List<MediaController>): MediaController? =
            list.firstOrNull { runCatching { it.playbackState?.state }.getOrNull() == PlaybackState.STATE_PLAYING }
                ?: list.firstOrNull { runCatching { it.playbackState?.state }.getOrNull() == PlaybackState.STATE_BUFFERING }
                ?: list.firstOrNull { runCatching { it.playbackState?.state }.getOrNull() == PlaybackState.STATE_PAUSED }

        fun activeController(context: Context): MediaController? {
            playback.value?.controller?.let { return it }
            if (!isAuthorized(context)) return null
            val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
            val component = ComponentName(context, MediaControlService::class.java)
            val active = runCatching { manager.getActiveSessions(component).toList() }.getOrDefault(emptyList())
            return selectController(active)
        }

        /** Abre la aplicación de música que tiene la sesión activa en reproducción. */
        fun openPlayingApp(context: Context): OpenMusicResult {
            val controller = activeController(context)
            if (controller != null) {
                val pkg = controller.packageName?.takeIf { it.isNotBlank() }
                val launchIntent = pkg?.let { context.packageManager.getLaunchIntentForPackage(it) }
                if (launchIntent != null) {
                    val launched = runCatching {
                        context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    }.getOrDefault(false)
                    if (launched) return OpenMusicResult.OPENED
                }
                val sessionOpened = runCatching {
                    val pending = controller.sessionActivity ?: return@runCatching false
                    pending.send()
                    true
                }.getOrDefault(false)
                if (sessionOpened) return OpenMusicResult.OPENED
            }

            if (!isAuthorized(context)) {
                return OpenMusicResult.PERMISSION_REQUIRED
            }

            val fallbackOpened = runCatching {
                val musicIntent = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(musicIntent)
                true
            }.getOrDefault(false)

            return if (fallbackOpened) OpenMusicResult.OPENED else OpenMusicResult.NO_ACTIVE_APP
        }

        fun skipToQueueItem(queueId: Long): Boolean {
            val controller = playback.value?.controller ?: return false
            return runCatching {
                controller.transportControls.skipToQueueItem(queueId)
                true
            }.getOrDefault(false)
        }

        fun toggleShuffle(): Boolean {
            val controller = playback.value?.controller ?: return false
            val actions = controller.playbackState?.customActions ?: return false
            val shuffleAction = actions.firstOrNull { action ->
                val id = action.action.orEmpty()
                val name = action.name?.toString().orEmpty()
                id.contains("SHUFFLE", ignoreCase = true) ||
                    name.contains("shuffle", ignoreCase = true) ||
                    name.contains("aleatorio", ignoreCase = true) ||
                    id.contains("MIX", ignoreCase = true)
            } ?: return false
            return runCatching {
                controller.transportControls.sendCustomAction(shuffleAction, null)
                true
            }.getOrDefault(false)
        }

        fun playArtistRadio(
            context: Context,
            artist: String?,
            title: String?,
            packageName: String?
        ): Boolean {
            val cleanArtist = artist?.trim()?.takeIf { it.isNotEmpty() }
            val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            val query = cleanArtist ?: cleanTitle ?: run {
                return openPlayingApp(context) == OpenMusicResult.OPENED
            }

            fun buildSearchIntent(targetPkg: String?): Intent =
                Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                    putExtra(
                        MediaStore.EXTRA_MEDIA_FOCUS,
                        MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE
                    )
                    if (cleanArtist != null) {
                        putExtra(MediaStore.EXTRA_MEDIA_ARTIST, cleanArtist)
                    }
                    putExtra(SearchManager.QUERY, query)
                    if (!targetPkg.isNullOrBlank()) setPackage(targetPkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

            val pkg = packageName?.takeIf { it.isNotBlank() }
            if (pkg != null) {
                val targeted = runCatching {
                    context.startActivity(buildSearchIntent(pkg))
                    true
                }.getOrDefault(false)
                if (targeted) return true
            }

            val generic = runCatching {
                context.startActivity(buildSearchIntent(null))
                true
            }.getOrDefault(false)
            if (generic) return true

            return openPlayingApp(context) == OpenMusicResult.OPENED
        }

        fun loadPlayerShortcuts(context: Context, packageName: String): List<IslandShortcutItem> {
            if (packageName.isBlank()) return emptyList()
            val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return emptyList()
            if (!launcherApps.hasShortcutHostPermission()) return emptyList()
            val user = Process.myUserHandle()
            val density = context.resources.displayMetrics.densityDpi
            val query = LauncherApps.ShortcutQuery().apply {
                setPackage(packageName)
                setQueryFlags(
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                )
            }
            val shortcuts = runCatching { launcherApps.getShortcuts(query, user) }
                .getOrNull().orEmpty()
            return shortcuts.mapNotNull { sc ->
                val label = (sc.shortLabel ?: sc.longLabel)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                val iconBmp = runCatching {
                    launcherApps.getShortcutIconDrawable(sc, density)
                        ?.toBitmap(120, 120, android.graphics.Bitmap.Config.ARGB_8888)
                }.getOrNull()
                IslandShortcutItem(
                    id = "sc_${packageName}_${sc.id}",
                    label = label,
                    packageName = packageName,
                    shortcutId = sc.id,
                    icon = iconBmp
                )
            }.take(8)
        }

        fun launchPlayerShortcut(context: Context, packageName: String, shortcutId: String): Boolean {
            if (packageName.isBlank() || shortcutId.isBlank()) return false
            val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return false
            if (!launcherApps.hasShortcutHostPermission()) return false
            return runCatching {
                launcherApps.startShortcut(packageName, shortcutId, null, null, Process.myUserHandle())
                true
            }.getOrDefault(false)
        }
    }

    private val manager by lazy { getSystemService(MediaSessionManager::class.java) }
    private val component by lazy { ComponentName(this, MediaControlService::class.java) }
    private val publishScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val publishMutex = Mutex()
    private val publishStateLock = Any()
    @Volatile
    private var controllers = emptyList<MediaController>()
    private var publishJob: Job? = null
    private var publishGeneration = 0L
    private var queueForceVersion = 1L
    private var queueCheckVersion = 0L
    private var cachedQueueForceVersion = 0L
    private var cachedQueueCheckVersion = 0L
    private var cachedQueueToken: android.media.session.MediaSession.Token? = null
    private var cachedQueueSignature: String? = null
    private var cachedQueue: List<QueueTrack> = emptyList()
    private var lastNotifSignature: String = ""
    private var lastNotifTimestampMs: Long = 0L
    private var lastArtCacheKey: String? = null
    private var lastScaledArt: android.graphics.Bitmap? = null
    private val queueArtCache = android.util.LruCache<String, android.graphics.Bitmap>(16)
    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            synchronized(publishStateLock) { queueCheckVersion++ }
            publish()
        }
        override fun onQueueChanged(queue: MutableList<android.media.session.MediaSession.QueueItem>?) {
            synchronized(publishStateLock) { queueForceVersion++ }
            publish()
        }
        override fun onSessionDestroyed() = reload()
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { reload() }

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching { manager.removeOnActiveSessionsChangedListener(sessions) }
        runCatching { manager.addOnActiveSessionsChangedListener(sessions, component) }
        reload()
    }

    private fun reload() {
        controllers.forEach { runCatching { it.unregisterCallback(callback) } }
        val next = runCatching { manager.getActiveSessions(component).toList() }.getOrDefault(emptyList())
        next.forEach { runCatching { it.registerCallback(callback) } }
        synchronized(publishStateLock) {
            controllers = next
            queueForceVersion++
        }
        publish()
    }

    private fun publish() {
        val snapshot = controllers
        synchronized(publishStateLock) {
            val gen = ++publishGeneration
            publishJob?.cancel()
            publishJob = publishScope.launch {
                publishSnapshot(snapshot, gen)
            }
        }
    }

    private suspend fun publishSnapshot(snapshot: List<MediaController>, gen: Long) {
        publishMutex.withLock {
            coroutineContext.ensureActive()
            if (synchronized(publishStateLock) { publishGeneration != gen }) return@withLock

            val selected = selectController(snapshot)
            if (selected == null) {
                synchronized(publishStateLock) {
                    if (publishGeneration == gen) {
                        lastArtCacheKey = null
                        lastScaledArt = null
                        cachedQueueToken = null
                        cachedQueueSignature = null
                        cachedQueue = emptyList()
                        mutablePlayback.value = null
                    }
                }
                return@withLock
            }

            val metadata = runCatching { selected.metadata }.getOrNull()
            val pb = runCatching { selected.playbackState }.getOrNull()
            coroutineContext.ensureActive()

            val pkg = selected.packageName.orEmpty()
            val trackTitle = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: "Reproducción multimedia"
            val trackArtist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
            val rawArt = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

            var cachedArtKey: String? = null
            var cachedArtBmp: android.graphics.Bitmap? = null
            synchronized(publishStateLock) {
                if (publishGeneration != gen) return@withLock
                cachedArtKey = lastArtCacheKey
                cachedArtBmp = lastScaledArt
            }

            var nextArtKey: String? = null
            var nextArtBmp: android.graphics.Bitmap? = null
            val scaledArt = if (rawArt != null && !rawArt.isRecycled) {
                val artKey = "$pkg|$trackTitle|$trackArtist|${rawArt.generationId}|${System.identityHashCode(rawArt)}"
                val cached = cachedArtBmp
                if (artKey == cachedArtKey && cached != null && !cached.isRecycled) {
                    nextArtKey = artKey
                    nextArtBmp = cached
                    cached
                } else {
                    runCatching {
                        if (rawArt.width > 128 || rawArt.height > 128) {
                            android.graphics.Bitmap.createScaledBitmap(rawArt, 120, 120, true)
                        } else rawArt
                    }.getOrNull().also { bmp ->
                        nextArtKey = if (bmp != null) artKey else null
                        nextArtBmp = bmp
                    }
                }
            } else {
                null
            }

            coroutineContext.ensureActive()

            val token = runCatching { selected.sessionToken }.getOrNull()
            var snapForceVer = 0L
            var snapCheckVer = 0L
            var prevQueue: List<QueueTrack> = emptyList()
            var prevQueueSig: String? = null
            var forceRebuild = false
            var canReuseWithoutIpc = false
            synchronized(publishStateLock) {
                if (publishGeneration != gen) return@withLock
                snapForceVer = queueForceVersion
                snapCheckVer = queueCheckVersion
                prevQueue = cachedQueue
                prevQueueSig = cachedQueueSignature
                val sameToken = token != null && token == cachedQueueToken
                val hasRecycled = cachedQueue.any { it.art?.isRecycled == true }
                forceRebuild = !sameToken || hasRecycled || snapForceVer != cachedQueueForceVersion
                canReuseWithoutIpc = !forceRebuild && snapCheckVer == cachedQueueCheckVersion
            }

            var nextQueueSignature = prevQueueSig
            val queueItems = if (canReuseWithoutIpc) {
                prevQueue
            } else {
                val rawQueue = runCatching { selected.queue.orEmpty().take(8) }.getOrDefault(emptyList())
                coroutineContext.ensureActive()
                val newSig = buildQueueSignature(rawQueue)
                if (!forceRebuild && newSig == prevQueueSig) {
                    nextQueueSignature = prevQueueSig
                    prevQueue
                } else {
                    nextQueueSignature = newSig
                    buildQueueTracks(rawQueue)
                }
            }

            coroutineContext.ensureActive()

            val shuffleActive = detectShuffleActive(pb)
            val nowPlaying = NowPlaying(
                title = trackTitle,
                artist = trackArtist,
                playing = pb?.state == PlaybackState.STATE_PLAYING,
                actions = pb?.actions ?: 0L,
                controller = selected,
                packageName = pkg,
                albumArt = scaledArt,
                durationMs = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L,
                positionMs = pb?.position?.coerceAtLeast(0L) ?: 0L,
                positionUpdateTimeMs = pb?.lastPositionUpdateTime ?: android.os.SystemClock.elapsedRealtime(),
                playbackSpeed = pb?.playbackSpeed ?: 1f,
                queue = queueItems,
                isShuffleActive = shuffleActive
            )

            synchronized(publishStateLock) {
                if (publishGeneration != gen) return@withLock
                lastArtCacheKey = nextArtKey
                lastScaledArt = nextArtBmp
                cachedQueueForceVersion = snapForceVer
                cachedQueueCheckVersion = snapCheckVer
                cachedQueueToken = token
                cachedQueueSignature = nextQueueSignature
                cachedQueue = queueItems
                mutablePlayback.value = nowPlaying
            }
        }
    }

    private fun buildQueueSignature(rawQueue: List<android.media.session.MediaSession.QueueItem?>): String {
        if (rawQueue.isEmpty()) return ""
        return buildString {
            for (item in rawQueue) {
                val desc = item?.description ?: continue
                val title = desc.title?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                append(item.queueId).append('|')
                append(title).append('|')
                append(desc.iconUri?.toString().orEmpty()).append('|')
                val bmp = desc.iconBitmap?.takeIf { !it.isRecycled }
                if (bmp != null) append(bmp.width).append('x').append(bmp.height)
                append(';')
            }
        }
    }

    private suspend fun buildQueueTracks(
        rawQueue: List<android.media.session.MediaSession.QueueItem?>
    ): List<QueueTrack> = rawQueue.mapNotNull { item ->
        coroutineContext.ensureActive()
        val desc = item?.description ?: return@mapNotNull null
        val title = desc.title?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val iconBmp = desc.iconBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
            val qKey = "${item.queueId}|$title|${bmp.generationId}|${System.identityHashCode(bmp)}"
            queueArtCache.get(qKey)?.takeIf { !it.isRecycled } ?: runCatching {
                if (bmp.width > 128 || bmp.height > 128) {
                    android.graphics.Bitmap.createScaledBitmap(bmp, 120, 120, true)
                } else bmp
            }.getOrNull()?.also { scaled ->
                queueArtCache.put(qKey, scaled)
            }
        }
        QueueTrack(queueId = item.queueId, title = title, art = iconBmp)
    }

    private fun detectShuffleActive(pb: PlaybackState?): Boolean {
        if (pb == null) return false
        val extras = pb.extras
        if (extras != null) {
            runCatching {
                for (key in extras.keySet()) {
                    if (key.contains("shuffle", ignoreCase = true)) {
                        @Suppress("DEPRECATION")
                        val v = extras.get(key)
                        when (v) {
                            is Boolean -> if (v) return true
                            is Int -> if (v > 0) return true
                            is Long -> if (v > 0L) return true
                        }
                    }
                }
            }
        }
        val actions = pb.customActions ?: return false
        return actions.any { action ->
            val id = action.action.orEmpty().lowercase()
            val name = action.name?.toString().orEmpty().lowercase()
            val isShuffle = "shuffle" in id || "shuffle" in name || "aleatorio" in name
            if (!isShuffle) false
            else {
                ("on" in id && "off" !in id) ||
                    ("enabled" in id && "disabled" !in id) ||
                    "disable_shuffle" in id ||
                    "turn_off_shuffle" in id ||
                    "shuffle_active" in id
            }
        }
    }

    private fun release() {
        runCatching { manager.removeOnActiveSessionsChangedListener(sessions) }
        val prev = synchronized(publishStateLock) {
            publishGeneration++
            publishJob?.cancel()
            publishJob = null
            val old = controllers
            controllers = emptyList()
            lastArtCacheKey = null
            lastScaledArt = null
            cachedQueueToken = null
            cachedQueueSignature = null
            cachedQueue = emptyList()
            queueForceVersion++
            queueArtCache.evictAll()
            mutablePlayback.value = null
            old
        }
        prev.forEach { runCatching { it.unregisterCallback(callback) } }
    }

    override fun onNotificationPosted(
        sbn: android.service.notification.StatusBarNotification?,
        rankingMap: RankingMap?
    ) {
        if (sbn == null) return
        val ranking = Ranking()
        val silent = rankingMap?.getRanking(sbn.key, ranking) == true &&
            ranking.importance in android.app.NotificationManager.IMPORTANCE_NONE..android.app.NotificationManager.IMPORTANCE_LOW
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val notif = sbn.notification ?: return
        val flags = notif.flags
        val extras = notif.extras
        val (resolvedTitle, resolvedText) = extractNotificationContent(extras)
        val titleLower = resolvedTitle.lowercase()
        val channel = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            notif.channelId.orEmpty().lowercase()
        } else ""

        // Detectar llamadas entrantes o en curso (teléfono, WhatsApp, etc.)
        if (notif.category == android.app.Notification.CATEGORY_CALL) {
            val callPulse = com.stree.nexo.data.ClipboardHistoryStore.recordCall(
                context = applicationContext,
                key = sbn.key.orEmpty(),
                packageName = pkg,
                callerName = resolvedTitle.ifBlank { "Llamada en curso" },
                statusText = resolvedText.ifBlank { "En llamada" },
                contentIntent = notif.contentIntent,
                startedAtMs = if (notif.`when` > 0L) notif.`when` else System.currentTimeMillis()
            )
            com.stree.nexo.panel.EdgePanelService.notifyCallUpdate(applicationContext, callPulse)
            return
        }

        // Detectar capturas de pantalla del sistema (Samsung, AOSP, MIUI, etc.)
        if ("screenshot" in pkg.lowercase() || "screenshot" in channel || "captura" in titleLower || "screenshot" in titleLower) {
            com.stree.nexo.panel.EdgePanelService.notifyScreenshotDetected(applicationContext)
            return
        }

        // Ignorar servicios en curso, resúmenes de grupo, controles multimedia o avisos persistentes
        val isOngoing = (flags and android.app.Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and android.app.Notification.FLAG_FOREGROUND_SERVICE) != 0 ||
            (flags and android.app.Notification.FLAG_NO_CLEAR) != 0 ||
            (flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0
        val ignoredCategory = notif.category == android.app.Notification.CATEGORY_TRANSPORT ||
            notif.category == android.app.Notification.CATEGORY_SERVICE ||
            notif.category == android.app.Notification.CATEGORY_PROGRESS ||
            notif.category == android.app.Notification.CATEGORY_STATUS ||
            notif.category == android.app.Notification.CATEGORY_SYSTEM
        if (isOngoing || ignoredCategory || pkg == "android" || pkg == "com.android.systemui") return

        // Evitar re-disparar la misma notificación repetida sin cambios de texto
        val locked = isDeviceLocked()
        val notifKey = sbn.key.orEmpty()
        val signature = if (locked) {
            "$notifKey|${resolvedTitle.hashCode()}|${resolvedText.hashCode()}"
        } else {
            "$notifKey|$resolvedTitle|$resolvedText"
        }
        val nowMs = System.currentTimeMillis()
        if (signature == lastNotifSignature && (nowMs - lastNotifTimestampMs) < 15_000L) return
        lastNotifSignature = signature
        lastNotifTimestampMs = nowMs

        val accent = notif.color.takeIf { it != 0 }
        val pulse = if (locked) {
            com.stree.nexo.data.ClipboardHistoryStore.clearLatestNotification()
            com.stree.nexo.data.ClipboardHistoryStore.buildRedactedNotificationPulse(
                context = applicationContext,
                key = notifKey,
                packageName = pkg,
                accentColor = accent,
                silent = silent
            )
        } else {
            // Acciones directas ejecutables (ej. Marcar como leído, Archivar, Silenciar)
            val quickActions = notif.actions
                ?.mapNotNull { action ->
                    val actionIntent = action.actionIntent ?: return@mapNotNull null
                    val label = action.title?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    if (!action.remoteInputs.isNullOrEmpty()) return@mapNotNull null
                    com.stree.nexo.data.NotificationQuickAction(
                        title = label.take(18),
                        intent = actionIntent
                    )
                }
                ?.take(2)
                .orEmpty()
            com.stree.nexo.data.ClipboardHistoryStore.recordNotification(
                context = applicationContext,
                key = notifKey,
                packageName = pkg,
                title = resolvedTitle,
                textPreview = resolvedText,
                accentColor = accent,
                contentIntent = notif.contentIntent,
                actions = quickActions,
                silent = silent
            ).also { recorded ->
                com.stree.nexo.data.ClipboardHistoryStore.rememberIslandNotification(applicationContext, recorded)
            }
        }
        com.stree.nexo.panel.EdgePanelService.notifyNotificationPulse(applicationContext, pulse)
    }

    private fun isDeviceLocked(): Boolean = runCatching {
        val km = getSystemService(KeyguardManager::class.java) ?: return false
        km.isDeviceLocked || km.isKeyguardLocked
    }.getOrDefault(false)

    /**
     * Extrae remitente/título y cuerpo completo priorizando MessagingStyle (WhatsApp,
     * Telegram, Mensajes, Instagram), seguido de BigText, TextLines, Text y SubText.
     */
    private fun extractNotificationContent(extras: android.os.Bundle?): Pair<String, String> {
        if (extras == null) return "" to ""
        val baseTitle = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)
            ?.toString()?.trim().orEmpty()
        val conversationTitle = extras.getCharSequence(android.app.Notification.EXTRA_CONVERSATION_TITLE)
            ?.toString()?.trim().orEmpty()

        val parsedMessages = runCatching {
            @Suppress("DEPRECATION")
            val rawArray = extras.getParcelableArray(android.app.Notification.EXTRA_MESSAGES)
            rawArray?.mapNotNull { item ->
                val bundle = item as? android.os.Bundle ?: return@mapNotNull null
                val text = bundle.getCharSequence("text")?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                val senderFromPerson = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    runCatching {
                        val person = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                            bundle.getParcelable("sender_person", android.app.Person::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            bundle.getParcelable("sender_person")
                        }
                        person?.name?.toString()?.trim()
                    }.getOrNull()
                } else null
                val sender = senderFromPerson?.takeIf { it.isNotEmpty() }
                    ?: bundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
                sender to text
            }.orEmpty()
        }.getOrDefault(emptyList())

        if (parsedMessages.isNotEmpty()) {
            val recent = parsedMessages.takeLast(2)
            val lastSender = recent.lastOrNull { it.first.isNotBlank() }?.first.orEmpty()
            val header = conversationTitle.ifBlank { baseTitle.ifBlank { lastSender } }.take(64)
            val isGroup = conversationTitle.isNotBlank() &&
                !conversationTitle.equals(lastSender, ignoreCase = true)
            val body = recent.joinToString("\n") { (sender, text) ->
                if (isGroup && sender.isNotBlank()) "$sender: $text" else text
            }.take(280)
            return header to body
        }

        val bigText = extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)
            ?.toString()?.trim().orEmpty()
        val normalText = extras.getCharSequence(android.app.Notification.EXTRA_TEXT)
            ?.toString()?.trim().orEmpty()
        val textLines = extras.getCharSequenceArray(android.app.Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.takeLast(2)
            ?.joinToString("\n")
            .orEmpty()
        val subText = extras.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT)
            ?.toString()?.trim().orEmpty()

        val resolvedText = when {
            bigText.isNotBlank() && bigText.length >= normalText.length -> bigText
            textLines.isNotBlank() -> textLines
            normalText.isNotBlank() -> normalText
            bigText.isNotBlank() -> bigText
            else -> subText
        }.take(280)

        val resolvedTitle = conversationTitle.ifBlank { baseTitle }.take(64)
        return resolvedTitle to resolvedText
    }

    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        val key = sbn?.key ?: return
        if (com.stree.nexo.data.ClipboardHistoryStore.activeCall?.key == key) {
            com.stree.nexo.data.ClipboardHistoryStore.clearCall(key)
            com.stree.nexo.panel.EdgePanelService.notifyCallUpdate(applicationContext, null)
        }
        com.stree.nexo.panel.EdgePanelService.notifyNotificationRemoved(applicationContext, key)
    }

    override fun onListenerDisconnected() {
        release()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        release()
        publishScope.cancel()
        super.onDestroy()
    }
}
