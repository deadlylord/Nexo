package com.stree.nexo.panel

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.stree.nexo.data.LastAppNavigator
import com.stree.nexo.search.ItemLauncher
import kotlin.math.abs

/**
 * Puente opcional para los atajos de dos apps.
 *
 * No lee contenido: solo usa la acción global del sistema para dividir la
 * pantalla y abre la segunda app con LAUNCH_ADJACENT. Es el mismo mecanismo
 * que usan los lanzadores de parejas: abrir A, esperar, dividir y abrir B.
 */
class SplitScreenService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val floatingWindowHandler = Handler(Looper.getMainLooper())
    private val observedWindowIds = mutableMapOf<String, Int>()
    private val observedOpenPkgs = mutableSetOf<String>()
    private val pendingMinimizeChecks = mutableMapOf<String, Runnable>()
    private var inspectRunnableScheduled = false
    private var pendingInspectEventPkg: String? = null
    private val inspectWindowsRunnable = Runnable {
        inspectRunnableScheduled = false
        val pkg = pendingInspectEventPkg
        pendingInspectEventPkg = null
        inspectFloatingWindows(pkg)
    }
    private var lastForegroundPackage: String? = null
    private var lastBackgroundAppPackage: String? = null
    private var lastCaptionAction: FreeformCaptionAction = FreeformCaptionAction.NONE
    private var lastCaptionActionMs: Long = 0L
    private var pendingFirstPackage: String? = null
    private var pendingSecondPackage: String? = null
    private var secondIntent: Intent? = null
    private var secondDelayMs: Long = SECOND_DELAY_MS
    private var waitingFor: String? = null
    private var fallback: Runnable? = null
    private var settleRunnable: Runnable? = null
    private var secondRunnable: Runnable? = null
    private var recentsSplitRunnable: Runnable? = null
    private var restoreBehindRunnable: Runnable? = null
    private var busy = false

    override fun onServiceConnected() {
        instance = this
        EdgePanelService.syncFloatingBubble(applicationContext)
        EdgePanelService.reattachDynamicIsland(applicationContext)
        EdgePanelService.onAccessibilityStateChanged(applicationContext)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            handlePotentialCaptionClick(event)
            return
        }
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val text = event.text.joinToString(" ").lowercase()
            when {
                "copiado" in text || "copied" in text || "portapapeles" in text || "clipboard" in text -> {
                    EdgePanelService.notifyCopyDetected(applicationContext)
                }
                "captura" in text || "screenshot" in text -> {
                    EdgePanelService.notifyScreenshotDetected(applicationContext)
                }
            }
            return
        }
        val eventPkg = event.packageName?.toString()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            !eventPkg.isNullOrBlank() &&
            eventPkg != "com.android.systemui"
        ) {
            lastForegroundPackage = eventPkg
            LastAppNavigator.recordForegroundPackage(applicationContext, eventPkg)
            val isFloatingTracked = com.stree.nexo.floating.FloatingWindowRegistry.entries.value
                .any { !it.minimized && it.packageName == eventPkg }
            if (!isFloatingTracked && eventPkg != packageName && !isHomeLauncherPackage(eventPkg)) {
                lastBackgroundAppPackage = eventPkg
            }
        }
        // Solo se usa el nombre del paquete y la geometría de ventana (bounds), sin leer contenido.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            scheduleFloatingWindowInspection(eventPkg)
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val expected = waitingFor ?: return
        if (eventPkg != expected) return

        waitingFor = null
        fallback?.let { handler.removeCallbacks(it) }
        fallback = null
        // Margen para que la ventana termine de asentarse antes de dividir.
        settleRunnable?.let { handler.removeCallbacks(it) }
        val settle = Runnable {
            settleRunnable = null
            proceedToSplit()
        }
        settleRunnable = settle
        handler.postDelayed(settle, SETTLE_DELAY_MS)
    }

    private fun handlePotentialCaptionClick(event: AccessibilityEvent) {
        val activeEntries = com.stree.nexo.floating.FloatingWindowRegistry.entries.value
            .filter { !it.minimized }
        if (activeEntries.isEmpty()) return

        val pkg = event.packageName?.toString().orEmpty()
        val isCaptionOwner = pkg == "com.android.systemui" ||
            pkg == "android" ||
            pkg.contains("launcher", ignoreCase = true) ||
            activeEntries.any { it.packageName == pkg }
        if (!isCaptionOwner) return

        val source = runCatching { event.source }.getOrNull()
        val resId = runCatching { source?.viewIdResourceName }.getOrNull()
        val text = buildString {
            append(event.text.joinToString(" "))
            val srcText = runCatching { source?.text?.toString() }.getOrNull()
            if (!srcText.isNullOrBlank()) {
                append(' ')
                append(srcText)
            }
        }
        val desc = buildString {
            event.contentDescription?.toString()?.let { append(it) }
            val srcDesc = runCatching { source?.contentDescription?.toString() }.getOrNull()
            if (!srcDesc.isNullOrBlank()) {
                append(' ')
                append(srcDesc)
            }
        }
        val action = classifyFreeformCaptionAction(resId, text, desc)
        if (action != FreeformCaptionAction.NONE) {
            lastCaptionAction = action
            lastCaptionActionMs = System.currentTimeMillis()
        }
    }

    private data class ObservedAppWindow(
        val id: Int,
        val title: String,
        val bounds: android.graphics.Rect,
        val isFocused: Boolean,
        val isFreeform: Boolean
    )

    private fun snapshotAppWindows(): List<ObservedAppWindow> {
        val allWindows = runCatching { windows }.getOrNull() ?: return emptyList()
        val dm = resources.displayMetrics
        val minSizePx = (130 * dm.density.coerceAtLeast(1f)).toInt()
        val rect = android.graphics.Rect()
        val result = ArrayList<ObservedAppWindow>(allWindows.size)
        for (w in allWindows) {
            if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
            w.getBoundsInScreen(rect)
            if (rect.width() < minSizePx || rect.height() < minSizePx) continue
            val isFreeform = rect.width() < (dm.widthPixels * 0.96f) || rect.height() < (dm.heightPixels * 0.90f)
            result.add(
                ObservedAppWindow(
                    id = w.id,
                    title = w.title?.toString().orEmpty(),
                    bounds = android.graphics.Rect(rect),
                    isFocused = w.isFocused,
                    isFreeform = isFreeform
                )
            )
        }
        return result
    }

    private fun scheduleFloatingWindowInspection(eventPkg: String?) {
        val entries = com.stree.nexo.floating.FloatingWindowRegistry.entries.value
        if (entries.isEmpty() || entries.none { !it.minimized }) {
            clearFloatingWindowTracking()
            return
        }
        if (!eventPkg.isNullOrBlank()) {
            pendingInspectEventPkg = eventPkg
        }
        floatingWindowHandler.removeCallbacks(inspectWindowsRunnable)
        inspectRunnableScheduled = true
        floatingWindowHandler.postDelayed(inspectWindowsRunnable, WINDOW_INSPECT_DEBOUNCE_MS)
    }

    private fun clearFloatingWindowTracking() {
        if (inspectRunnableScheduled) {
            floatingWindowHandler.removeCallbacks(inspectWindowsRunnable)
            inspectRunnableScheduled = false
        }
        pendingInspectEventPkg = null
        if (observedWindowIds.isNotEmpty()) observedWindowIds.clear()
        if (observedOpenPkgs.isNotEmpty()) observedOpenPkgs.clear()
        if (pendingMinimizeChecks.isNotEmpty()) {
            pendingMinimizeChecks.values.forEach { floatingWindowHandler.removeCallbacks(it) }
            pendingMinimizeChecks.clear()
        }
    }

    private fun clearFloatingWindowCallbacks() {
        floatingWindowHandler.removeCallbacksAndMessages(null)
        inspectRunnableScheduled = false
        pendingInspectEventPkg = null
        pendingMinimizeChecks.clear()
        observedWindowIds.clear()
        observedOpenPkgs.clear()
    }

    private fun inspectFloatingWindows(eventPkg: String?) {
        if (!com.stree.nexo.data.Prefs.floatingBubbleEnabled(applicationContext)) {
            clearFloatingWindowTracking()
            return
        }
        val entries = com.stree.nexo.floating.FloatingWindowRegistry.entries.value
        if (entries.isEmpty()) {
            clearFloatingWindowTracking()
            return
        }
        val activeEntries = entries.filter { !it.minimized }
        if (activeEntries.isEmpty()) {
            clearFloatingWindowTracking()
            return
        }
        val activePkgs = activeEntries.mapTo(mutableSetOf()) { it.packageName }
        observedWindowIds.keys.retainAll(activePkgs)
        observedOpenPkgs.retainAll(activePkgs)
        pendingMinimizeChecks.entries.removeAll { (pkg, runnable) ->
            if (pkg !in activePkgs) {
                floatingWindowHandler.removeCallbacks(runnable)
                true
            } else {
                false
            }
        }

        val appWindows = snapshotAppWindows()
        val freeform = appWindows.filter { it.isFreeform }
        val fullscreen = appWindows.filter { !it.isFreeform }
        val now = System.currentTimeMillis()
        val usedWindowIds = mutableSetOf<Int>()

        for (entry in activeEntries) {
            val pkg = entry.packageName
            val boundId = observedWindowIds[pkg]
            val canUseSingleFallback = activeEntries.size == 1 &&
                (eventPkg == null || eventPkg == pkg || lastForegroundPackage == pkg)
            val match = freeform.firstOrNull { boundId != null && it.id == boundId && it.id !in usedWindowIds }
                ?: freeform.firstOrNull {
                    it.id !in usedWindowIds &&
                        it.title.isNotBlank() &&
                        it.title.contains(entry.label, ignoreCase = true)
                }
                ?: if (canUseSingleFallback) {
                    freeform.firstOrNull { it.id !in usedWindowIds && it.isFocused }
                        ?: freeform.firstOrNull { it.id !in usedWindowIds }
                } else {
                    null
                }

            if (match != null) {
                usedWindowIds.add(match.id)
                observedWindowIds[pkg] = match.id
                observedOpenPkgs.add(pkg)
                cancelPendingMinimize(pkg)
                com.stree.nexo.floating.FloatingWindowRegistry.updateObservedBounds(
                    applicationContext,
                    pkg,
                    match.bounds
                )
                continue
            }

            // No vemos su ventana flotante en pantalla: ¿fue maximizada a pantalla completa?
            val isMaximizedFullscreen = fullscreen.any {
                (it.title.isNotBlank() && it.title.contains(entry.label, ignoreCase = true)) ||
                    (it.isFocused && lastForegroundPackage == pkg)
            }
            if (isMaximizedFullscreen) {
                cancelPendingMinimize(pkg)
                if (pkg in observedOpenPkgs) {
                    observedOpenPkgs.remove(pkg)
                    observedWindowIds.remove(pkg)
                    com.stree.nexo.floating.FloatingWindowRegistry.remove(applicationContext, pkg)
                }
                continue
            }

            // Ignorar transiciones internas de Nexo o lanzamientos todavía en curso
            if (eventPkg == packageName) continue
            val wasObserved = pkg in observedOpenPkgs
            if (!wasObserved && now - entry.lastActiveMs < 1_800L) continue

            scheduleCloseConfirmation(pkg)
        }
    }

    private fun cancelPendingMinimize(pkg: String) {
        pendingMinimizeChecks.remove(pkg)?.let { floatingWindowHandler.removeCallbacks(it) }
    }

    /**
     * Cuando una ventana flotante desaparece de pantalla:
     * - Si el usuario acaba de tocar el botón Minimizar del menú nativo de la ventana,
     *   la convierte en burbuja de Nexo (`markMinimized`).
     * - Si la cerró con ✕ o la maximizó, la elimina del registro (`remove`).
     */
    private fun scheduleCloseConfirmation(pkg: String) {
        if (pkg in pendingMinimizeChecks) return
        val check = Runnable {
            pendingMinimizeChecks.remove(pkg)
            val entry = com.stree.nexo.floating.FloatingWindowRegistry.entries.value
                .firstOrNull { it.packageName == pkg && !it.minimized } ?: return@Runnable
            val appWindows = snapshotAppWindows()
            val freeform = appWindows.filter { it.isFreeform }
            val boundId = observedWindowIds[pkg]
            val singleActiveMatchesForeground = com.stree.nexo.floating.FloatingWindowRegistry.entries.value
                .count { e -> !e.minimized } == 1 && lastForegroundPackage == pkg
            val stillFreeform = freeform.any {
                (boundId != null && it.id == boundId) ||
                    (it.title.isNotBlank() && it.title.contains(entry.label, ignoreCase = true)) ||
                    singleActiveMatchesForeground
            }
            if (stillFreeform) return@Runnable

            observedOpenPkgs.remove(pkg)
            observedWindowIds.remove(pkg)

            val recentMinimize = lastCaptionAction == FreeformCaptionAction.MINIMIZE &&
                (System.currentTimeMillis() - lastCaptionActionMs) <= CAPTION_ACTION_WINDOW_MS
            lastCaptionAction = FreeformCaptionAction.NONE

            if (recentMinimize && com.stree.nexo.data.Prefs.floatingBubbleEnabled(applicationContext)) {
                com.stree.nexo.floating.FloatingWindowRegistry.markMinimized(applicationContext, pkg)
            } else {
                com.stree.nexo.floating.FloatingWindowRegistry.remove(applicationContext, pkg)
            }
        }
        pendingMinimizeChecks[pkg] = check
        floatingWindowHandler.postDelayed(check, 260L)
    }

    private fun isHomeLauncherPackage(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = runCatching {
            packageManager.resolveActivity(homeIntent, 0)?.activityInfo?.packageName
        }.getOrNull()
        return pkg == resolved ||
            pkg.contains("launcher", ignoreCase = true) ||
            pkg == "com.android.launcher" ||
            pkg == "com.android.launcher3"
    }

    private fun findFullscreenPackageBehind(excludingPackage: String): String? {
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        val dm = resources.displayMetrics
        val rect = Rect()
        val activeFloatingPkgs = com.stree.nexo.floating.FloatingWindowRegistry.entries.value
            .asSequence()
            .filter { !it.minimized }
            .map { it.packageName }
            .toSet()

        var sawNonHomeFullscreen = false
        for (w in allWindows) {
            if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
            w.getBoundsInScreen(rect)
            val isFreeform = rect.width() < (dm.widthPixels * 0.96f) || rect.height() < (dm.heightPixels * 0.90f)
            if (isFreeform) continue
            val rootPkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
            if (!rootPkg.isNullOrBlank()) {
                if (rootPkg == packageName || rootPkg == excludingPackage || rootPkg == "com.android.systemui") continue
                if (isHomeLauncherPackage(rootPkg)) continue
                if (rootPkg in activeFloatingPkgs) continue
                return rootPkg
            }
            val title = w.title?.toString().orEmpty()
            if (title.isNotBlank() && !title.contains("launcher", ignoreCase = true)) {
                sawNonHomeFullscreen = true
            }
        }
        if (sawNonHomeFullscreen) {
            val candidate = lastBackgroundAppPackage
            if (!candidate.isNullOrBlank() &&
                candidate != excludingPackage &&
                candidate != packageName &&
                candidate !in activeFloatingPkgs &&
                !isHomeLauncherPackage(candidate)
            ) {
                return candidate
            }
        }
        return null
    }

    private fun tryClickNativeMinimizeButton(): Boolean {
        val roots = collectAccessibilityRoots()
        for (root in roots) {
            val pkg = runCatching { root.packageName?.toString() }.getOrNull().orEmpty()
            if (pkg != "com.android.systemui" && pkg != "android" && pkg.isNotBlank()) continue
            val target = findNodeRecursive(root) { node ->
                val resId = runCatching { node.viewIdResourceName }.getOrNull()
                val text = runCatching { node.text?.toString() }.getOrNull()
                val desc = runCatching { node.contentDescription?.toString() }.getOrNull()
                classifyFreeformCaptionAction(resId, text, desc) == FreeformCaptionAction.MINIMIZE
            }
            if (target != null && clickOrTapNode(target)) {
                return true
            }
        }
        return false
    }

    private fun minimizeFloatingWindowInternal(targetPackage: String) {
        restoreBehindRunnable?.let { handler.removeCallbacks(it) }
        restoreBehindRunnable = null
        observedOpenPkgs.remove(targetPackage)
        observedWindowIds.remove(targetPackage)
        cancelPendingMinimize(targetPackage)

        // 1. Si el botón nativo de minimizar está accesible, tocarlo preserva intacta la app de atrás.
        if (tryClickNativeMinimizeButton()) {
            return
        }

        // 2. Si hay otra app fullscreen detrás, ocultamos la flotante y devolvemos al frente esa app.
        val behindPkg = findFullscreenPackageBehind(excludingPackage = targetPackage)
        val wentHome = runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }.getOrDefault(false)
        if (!wentHome) {
            runCatching {
                startActivity(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        if (!behindPkg.isNullOrBlank()) {
            val restore = Runnable {
                restoreBehindRunnable = null
                ItemLauncher.launchPackageFullscreen(applicationContext, behindPkg)
            }
            restoreBehindRunnable = restore
            handler.postDelayed(restore, RESTORE_BEHIND_APP_DELAY_MS)
        }
    }

    /**
     * Flujo directo, igual que un lanzador de parejas:
     * 1. Se abre la primera app.
     * 2. Se espera a que tenga el foco (evento de ventana) con un respaldo
     *    por tiempo si el sistema no lo entrega.
     * 3. Se ejecuta GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN.
     * 4. Se abre la segunda con LAUNCH_ADJACENT.
     *
     * Si la acción global no está disponible, se ofrece el modo asistido
     * desde Recientes en lugar de fallar en silencio.
     */
    private fun prepare(
        firstPackage: String,
        secondPackage: String,
        second: Intent,
        delayMs: Long
    ): Boolean {
        if (busy) {
            notifyUser("Espera a que termine de abrirse la pareja actual.")
            return false
        }
        busy = true
        pendingFirstPackage = firstPackage
        pendingSecondPackage = secondPackage
        secondIntent = Intent(second)
        secondDelayMs = delayMs.coerceIn(400L, 1_500L)
        waitingFor = firstPackage

        // Respaldo: si no llega ningún evento (p. ej. la app ya estaba
        // abierta en primer plano), se intenta igualmente tras un margen prudente.
        val waitMs = if (lastForegroundPackage == firstPackage) SETTLE_DELAY_MS + 250L else FALLBACK_DELAY_MS
        val proceed = Runnable {
            waitingFor = null
            fallback = null
            proceedToSplit()
        }
        fallback = proceed
        handler.postDelayed(proceed, waitMs)
        return true
    }

    private fun proceedToSplit() {
        if (secondIntent == null) {
            clearPending()
            return
        }
        fallback?.let { handler.removeCallbacks(it) }
        fallback = null
        settleRunnable?.let { handler.removeCallbacks(it) }
        settleRunnable = null

        val split = runCatching {
            performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        }.getOrDefault(false)

        if (!split) {
            triggerNativeRecentsSplit(launchSecondAfter = true)
            return
        }

        // En Android 13+ varios OEMs (incluido Motorola) devuelven true en
        // GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN sin activar split-screen realmente.
        // Verificamos las ventanas antes de lanzar la 2ª app; si no se dividió,
        // pasamos automáticamente al flujo nativo por Recientes.
        val verifyDelayMs = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            340L
        } else {
            secondDelayMs
        }
        val verifyAndOpenSecond = Runnable {
            secondRunnable = null
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                !isSplitStageActive()
            ) {
                triggerNativeRecentsSplit(launchSecondAfter = true)
                return@Runnable
            }
            launchSecond()
            clearPending()
        }
        secondRunnable = verifyAndOpenSecond
        handler.postDelayed(verifyAndOpenSecond, verifyDelayMs)
    }

    /**
     * Comprueba si el sistema ya entró en pantalla dividida o en el selector de 2ª app:
     * la ventana de la 1ª app se reduce a una fracción de pantalla (< 82% alto/ancho)
     * o aparece el launcher en modo selección de split.
     */
    private fun isSplitStageActive(): Boolean {
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        val dm = resources.displayMetrics
        val minSizePx = (120 * dm.density.coerceAtLeast(1f)).toInt()
        val rect = Rect()
        val firstPkg = pendingFirstPackage

        var sawReducedAppWindow = false
        var sawFullscreenFirstApp = false

        for (w in allWindows) {
            if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
            w.getBoundsInScreen(rect)
            if (rect.width() < minSizePx || rect.height() < minSizePx) continue

            val rootPkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
            val isFullHeight = rect.height() >= (dm.heightPixels * 0.85f)
            val isFullWidth = rect.width() >= (dm.widthPixels * 0.90f)
            val isReduced = rect.height() < (dm.heightPixels * 0.80f) || rect.width() < (dm.widthPixels * 0.82f)

            if (rootPkg == firstPkg && isFullHeight && isFullWidth) {
                sawFullscreenFirstApp = true
            }
            if (isReduced && rootPkg != packageName && rootPkg != "com.android.systemui") {
                sawReducedAppWindow = true
            }
        }
        return sawReducedAppWindow && !sawFullscreenFirstApp
    }

    private fun scheduleRecentsStep(delayMs: Long, action: () -> Unit) {
        recentsSplitRunnable?.let { handler.removeCallbacks(it) }
        val step = Runnable {
            recentsSplitRunnable = null
            action()
        }
        recentsSplitRunnable = step
        handler.postDelayed(step, delayMs)
    }

    private fun triggerNativeRecentsSplit(launchSecondAfter: Boolean) {
        val recentsOpened = runCatching {
            performGlobalAction(GLOBAL_ACTION_RECENTS)
        }.getOrDefault(false)
        if (!recentsOpened) {
            if (launchSecondAfter) clearPending()
            return
        }

        pollRecentsForSplit(attempt = 0, launchSecondAfter = launchSecondAfter)
    }

    private fun pollRecentsForSplit(attempt: Int, launchSecondAfter: Boolean) {
        val delayMs = if (attempt == 0) 380L else 240L
        scheduleRecentsStep(delayMs) {
            val roots = collectAccessibilityRoots()

            // 1. AOSP Launcher3 / Moto App Launcher expone "Pantalla dividida" / "Split top"
            //    directamente como AccessibilityAction en la tarjeta TaskView centrada.
            val customActionMatch = findSplitAccessibilityAction(roots)
            if (customActionMatch != null) {
                val performed = runCatching {
                    customActionMatch.first.performAction(customActionMatch.second.id)
                }.getOrDefault(false)
                if (performed) {
                    finishNativeSplitStep(launchSecondAfter)
                    return@scheduleRecentsStep
                }
            }

            // 2. Botón directo visible en la barra de Recientes ("Pantalla dividida" / "Split").
            val directSplit = findSplitActionNode(roots)
            if (directSplit != null && clickOrTapNode(directSplit)) {
                finishNativeSplitStep(launchSecondAfter)
                return@scheduleRecentsStep
            }

            // 3. Abrir el menú desplegable del ícono superior de la tarjeta centrada.
            val firstAppLabel = (pendingFirstPackage ?: lastForegroundPackage)?.let { resolveAppLabel(it) }
            val iconTarget = findRecentsAppIconNode(roots, firstAppLabel)
            if (iconTarget != null && clickOrTapNode(iconTarget)) {
                pollMenuForSplit(attempt = 0, launchSecondAfter = launchSecondAfter)
                return@scheduleRecentsStep
            }

            if (attempt < 3) {
                pollRecentsForSplit(attempt = attempt + 1, launchSecondAfter = launchSecondAfter)
                return@scheduleRecentsStep
            }

            // Último intento en Moto/AOSP Launcher: toque directo en el ícono centrado superior.
            val dm = resources.displayMetrics
            val tapX = dm.widthPixels * 0.50f
            val tapY = dm.heightPixels * 0.085f
            if (tapScreenPoint(tapX, tapY)) {
                pollMenuForSplit(attempt = 0, launchSecondAfter = launchSecondAfter)
            } else if (launchSecondAfter) {
                clearPending()
                notifyUser("No se pudo abrir la pantalla dividida nativa desde Recientes.")
            }
        }
    }

    private fun pollMenuForSplit(attempt: Int, launchSecondAfter: Boolean) {
        val delayMs = if (attempt == 0) 320L else 220L
        scheduleRecentsStep(delayMs) {
            val popupRoots = collectAccessibilityRoots()

            val customActionMatch = findSplitAccessibilityAction(popupRoots)
            if (customActionMatch != null) {
                val performed = runCatching {
                    customActionMatch.first.performAction(customActionMatch.second.id)
                }.getOrDefault(false)
                if (performed) {
                    finishNativeSplitStep(launchSecondAfter)
                    return@scheduleRecentsStep
                }
            }

            val splitTarget = findSplitActionNode(popupRoots)
            if (splitTarget != null && clickOrTapNode(splitTarget)) {
                finishNativeSplitStep(launchSecondAfter)
                return@scheduleRecentsStep
            }

            if (attempt < 3) {
                pollMenuForSplit(attempt = attempt + 1, launchSecondAfter = launchSecondAfter)
            } else if (launchSecondAfter) {
                clearPending()
                notifyUser("No se encontró el botón de pantalla dividida en Recientes.")
            }
        }
    }

    private fun finishNativeSplitStep(launchSecondAfter: Boolean) {
        if (!launchSecondAfter) return
        waitForSplitStageThenLaunchSecond(attempt = 0)
    }

    private fun waitForSplitStageThenLaunchSecond(attempt: Int) {
        val delayMs = if (attempt == 0) 450L else 180L
        scheduleRecentsStep(delayMs) {
            if (isSplitStageActive() || attempt >= 7) {
                launchSecond()
                clearPending()
            } else {
                waitForSplitStageThenLaunchSecond(attempt + 1)
            }
        }
    }

    private fun collectAccessibilityRoots(): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>()
        runCatching { rootInActiveWindow }
            .getOrNull()
            ?.let { roots.add(it) }
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        for (window in allWindows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            if (roots.none { it == root }) {
                roots.add(root)
            }
        }
        return roots
    }

    private fun matchesSplitLabel(label: CharSequence?): Boolean {
        if (label.isNullOrBlank()) return false
        val text = label.toString()
        return text.contains("divid", ignoreCase = true) ||
            text.contains("split", ignoreCase = true)
    }

    private fun findSplitAccessibilityAction(
        roots: List<AccessibilityNodeInfo>
    ): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo.AccessibilityAction>? {
        val dm = resources.displayMetrics
        val centerX = dm.widthPixels * 0.5f
        val rect = Rect()
        var best: Pair<AccessibilityNodeInfo, AccessibilityNodeInfo.AccessibilityAction>? = null
        var bestDist = Float.MAX_VALUE

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        for (root in roots) {
            stack.addLast(root)
            while (stack.isNotEmpty()) {
                val node = stack.removeLast()
                val actions = runCatching { node.actionList }.getOrNull().orEmpty()
                val splitAction = actions.firstOrNull { matchesSplitLabel(it.label) }
                if (splitAction != null) {
                    runCatching { node.getBoundsInScreen(rect) }
                    val dist = if (rect.width() > 0) abs(rect.exactCenterX() - centerX) else 0f
                    if (dist < bestDist) {
                        best = node to splitAction
                        bestDist = dist
                    }
                }
                val childCount = runCatching { node.childCount }.getOrDefault(0)
                for (i in 0 until childCount) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    stack.addLast(child)
                }
            }
        }
        return best
    }

    private fun findSplitActionNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        for (root in roots) {
            val match = findNodeRecursive(root) { node ->
                matchesSplitLabel(node.text) || matchesSplitLabel(node.contentDescription)
            }
            if (match != null) {
                return findClickableTarget(match) ?: match
            }
        }
        return null
    }

    private fun findRecentsAppIconNode(
        roots: List<AccessibilityNodeInfo>,
        firstAppLabel: String?
    ): AccessibilityNodeInfo? {
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val screenH = dm.heightPixels.toFloat().coerceAtLeast(1f)
        val minX = screenW * 0.28f
        val maxX = screenW * 0.72f
        val minY = screenH * 0.035f
        val maxY = screenH * 0.26f
        val centerScreenX = screenW * 0.5f

        var bestById: AccessibilityNodeInfo? = null
        var bestByIdDist = Float.MAX_VALUE
        var bestByLabel: AccessibilityNodeInfo? = null
        var bestByLabelDist = Float.MAX_VALUE
        var bestByZone: AccessibilityNodeInfo? = null
        var bestByZoneDist = Float.MAX_VALUE

        val rect = Rect()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        for (root in roots) {
            stack.addLast(root)
            while (stack.isNotEmpty()) {
                val node = stack.removeLast()
                runCatching { node.getBoundsInScreen(rect) }
                if (rect.width() > 0 && rect.height() > 0) {
                    val cx = rect.exactCenterX()
                    val cy = rect.exactCenterY()
                    val inZone = cx in minX..maxX && cy in minY..maxY
                    val dist = abs(cx - centerScreenX)
                    val resId = node.viewIdResourceName.orEmpty()
                    val desc = node.contentDescription?.toString().orEmpty()
                    val text = node.text?.toString().orEmpty()
                    val reasonableIconSize = rect.width() < screenW * 0.65f && rect.height() < screenH * 0.20f

                    val matchesId = resId.contains("icon", ignoreCase = true) ||
                        resId.contains("snapshot_header", ignoreCase = true) ||
                        resId.contains("menu_option", ignoreCase = true)
                    if (matchesId && inZone && reasonableIconSize && dist < bestByIdDist) {
                        bestById = findClickableTarget(node) ?: node
                        bestByIdDist = dist
                    }

                    val matchesLabel = !firstAppLabel.isNullOrBlank() &&
                        (desc.contains(firstAppLabel, ignoreCase = true) ||
                            text.contains(firstAppLabel, ignoreCase = true))
                    if (matchesLabel && inZone && reasonableIconSize && dist < bestByLabelDist) {
                        bestByLabel = findClickableTarget(node) ?: node
                        bestByLabelDist = dist
                    }

                    if (inZone && reasonableIconSize && node.isClickable && dist < bestByZoneDist) {
                        bestByZone = node
                        bestByZoneDist = dist
                    }
                }

                val childCount = runCatching { node.childCount }.getOrDefault(0)
                for (i in 0 until childCount) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    stack.addLast(child)
                }
            }
        }

        return bestById ?: bestByLabel ?: bestByZone
    }

    private fun clickOrTapNode(node: AccessibilityNodeInfo): Boolean {
        val target = findClickableTarget(node) ?: node
        val clicked = runCatching {
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }.getOrDefault(false)
        if (clicked) return true

        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }
        if (rect.width() > 0 && rect.height() > 0) {
            return tapScreenPoint(rect.exactCenterX(), rect.exactCenterY())
        }
        return false
    }

    private fun tapScreenPoint(x: Float, y: Float): Boolean {
        if (x <= 0f || y <= 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    private fun findNodeRecursive(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            if (predicate(node)) return node
            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                stack.addLast(child)
            }
        }
        return null
    }

    private fun findClickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) return current
            current = runCatching { current.parent }.getOrNull()
            depth++
        }
        return null
    }

    private fun resolveAppLabel(packageName: String): String? =
        runCatching {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() }
        }.getOrNull()

    private fun launchSecond() {
        val second = secondIntent ?: return
        var flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
        if (pendingFirstPackage != null && pendingFirstPackage == pendingSecondPackage) {
            flags = flags or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        }
        runCatching {
            startActivity(Intent(second).addFlags(flags))
        }.onFailure { notifyUser("No se pudo abrir la segunda app.") }
    }

    private fun clearPending() {
        fallback?.let { handler.removeCallbacks(it) }
        settleRunnable?.let { handler.removeCallbacks(it) }
        secondRunnable?.let { handler.removeCallbacks(it) }
        recentsSplitRunnable?.let { handler.removeCallbacks(it) }
        restoreBehindRunnable?.let { handler.removeCallbacks(it) }
        fallback = null
        settleRunnable = null
        secondRunnable = null
        recentsSplitRunnable = null
        restoreBehindRunnable = null
        pendingFirstPackage = null
        pendingSecondPackage = null
        secondIntent = null
        secondDelayMs = SECOND_DELAY_MS
        waitingFor = null
        busy = false
    }

    private fun notifyUser(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onInterrupt() = clearPending()

    override fun onUnbind(intent: Intent?): Boolean {
        clearFloatingWindowCallbacks()
        clearPending()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearFloatingWindowCallbacks()
        clearPending()
        if (instance === this) instance = null
        EdgePanelService.syncFloatingBubble(applicationContext)
        EdgePanelService.reattachDynamicIsland(applicationContext)
        EdgePanelService.onAccessibilityStateChanged(applicationContext)
        super.onDestroy()
    }

    companion object {
        private const val SETTLE_DELAY_MS = 500L
        private const val FALLBACK_DELAY_MS = 2_500L
        private const val SECOND_DELAY_MS = 750L
        private const val WINDOW_INSPECT_DEBOUNCE_MS = 120L
        private const val CAPTION_ACTION_WINDOW_MS = 2_500L
        private const val RESTORE_BEHIND_APP_DELAY_MS = 150L
        private var instance: SplitScreenService? = null

        fun isRunning(): Boolean = instance != null

        fun overlayWindowManager(): WindowManager? =
            runCatching { instance?.getSystemService(WindowManager::class.java) }.getOrNull()

        fun currentBackgroundAppPackage(): String? = instance?.lastBackgroundAppPackage

        fun performBack(): Boolean =
            runCatching { instance?.performGlobalAction(GLOBAL_ACTION_BACK) == true }.getOrDefault(false)

        fun performHome(): Boolean =
            runCatching { instance?.performGlobalAction(GLOBAL_ACTION_HOME) == true }.getOrDefault(false)

        fun performMinimizeFloatingWindow(targetPackage: String): Boolean {
            val service = instance ?: return false
            service.handler.post { service.minimizeFloatingWindowInternal(targetPackage) }
            return true
        }

        fun performRecents(): Boolean =
            runCatching { instance?.performGlobalAction(GLOBAL_ACTION_RECENTS) == true }.getOrDefault(false)

        fun performTakeScreenshot(): Boolean {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) return false
            return runCatching {
                instance?.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) == true
            }.getOrDefault(false)
        }

        fun performToggleSplitScreen(): Boolean {
            val service = instance ?: return false
            val direct = runCatching {
                service.performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
            }.getOrDefault(false)
            if (!direct) {
                service.triggerNativeRecentsSplit(launchSecondAfter = false)
                return true
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                service.scheduleRecentsStep(340L) {
                    if (!service.isSplitStageActive()) {
                        service.triggerNativeRecentsSplit(launchSecondAfter = false)
                    }
                }
            }
            return true
        }

        fun performOpenNotifications(): Boolean =
            runCatching { instance?.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS) == true }.getOrDefault(false)

        @Suppress("WrongConstant", "PrivateApi")
        fun openNotificationShade(context: Context): Boolean {
            if (performOpenNotifications()) return true
            return runCatching {
                val service = context.getSystemService("statusbar") ?: return@runCatching false
                val statusBarManager = Class.forName("android.app.StatusBarManager")
                val expand = statusBarManager.getMethod("expandNotificationsPanel")
                expand.invoke(service)
                true
            }.getOrDefault(false)
        }

        private fun resolveAppIntent(context: Context, packageName: String, className: String?): Intent? {
            if (packageName.isBlank()) return null
            if (!className.isNullOrBlank()) {
                return Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(ComponentName(packageName, className))
            }
            return context.packageManager.getLaunchIntentForPackage(packageName)
        }

        fun launchSplitPair(
            context: Context,
            firstPackage: String,
            secondPackage: String,
            firstClass: String? = null,
            secondClass: String? = null,
            delayMs: Long = SECOND_DELAY_MS
        ): Boolean = launch(
            context = context,
            firstPackage = firstPackage,
            secondPackage = secondPackage,
            firstClass = firstClass,
            secondClass = secondClass,
            delayMs = delayMs
        )

        fun launch(
            context: Context,
            firstPackage: String,
            secondPackage: String,
            firstClass: String? = null,
            secondClass: String? = null,
            delayMs: Long = SECOND_DELAY_MS
        ): Boolean {
            val first = resolveAppIntent(context, firstPackage, firstClass) ?: return false
            val second = resolveAppIntent(context, secondPackage, secondClass) ?: return false
            val service = instance
            if (service == null) {
                Toast.makeText(
                    context,
                    "Activa Nexo · Parejas de apps en Accesibilidad para usar pantalla dividida nativa.",
                    Toast.LENGTH_LONG
                ).show()
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                return false
            }
            if (!service.prepare(firstPackage, secondPackage, second, delayMs)) return false
            val launched = ItemLauncher.launchIntentFullscreen(context, first)
            if (!launched) {
                service.clearPending()
            }
            return launched
        }
    }
}

internal enum class FreeformCaptionAction {
    NONE,
    MINIMIZE,
    CLOSE
}

internal fun classifyFreeformCaptionAction(
    resourceId: String?,
    text: String?,
    contentDescription: String?
): FreeformCaptionAction {
    val combined = listOfNotNull(resourceId, text, contentDescription)
        .joinToString(" ")
        .lowercase()
    if (combined.isBlank()) return FreeformCaptionAction.NONE

    val isMinimize = "minimiz" in combined ||
        "bubble" in combined ||
        "burbuja" in combined ||
        "collapse_window" in combined ||
        "contraer" in combined ||
        "ocultar ventana" in combined ||
        "hide_window" in combined
    if (isMinimize) return FreeformCaptionAction.MINIMIZE

    val isClose = "close_window" in combined ||
        "freeform_close" in combined ||
        "btn_close" in combined ||
        "cerrar" in combined ||
        combined.trim() == "close" ||
        "close window" in combined ||
        "cerrar ventana" in combined
    if (isClose) return FreeformCaptionAction.CLOSE

    return FreeformCaptionAction.NONE
}
