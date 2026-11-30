package com.stree.nexo.data

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock

data class PreviousAppTarget(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val launchIntent: Intent
)

object LastAppNavigator {
    private const val USAGE_FALLBACK_WINDOW_MS = 12L * 60L * 60L * 1000L
    private const val MANUAL_SWITCH_GRACE_MS = 600L

    private val lock = Any()
    private var currentForegroundPkg: String? = null
    private var previousForegroundPkg: String? = null
    private var lastManualSwitchFrom: String? = null
    private var lastManualSwitchTo: String? = null
    private var lastManualSwitchElapsedMs: Long = 0L

    /** Registra la app en primer plano reportada en vivo por Accesibilidad. */
    fun recordForegroundPackage(context: Context, packageName: String) {
        if (packageName.isBlank() ||
            packageName == context.packageName ||
            packageName == "com.android.systemui"
        ) return

        val nowElapsed = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (packageName == currentForegroundPkg) {
                if (packageName == lastManualSwitchTo) {
                    lastManualSwitchFrom = null
                    lastManualSwitchTo = null
                }
                return
            }
            // Evita que un evento tardío de la app saliente rompa el ping-pong tras un cambio manual.
            if (packageName == lastManualSwitchFrom &&
                currentForegroundPkg == lastManualSwitchTo &&
                nowElapsed - lastManualSwitchElapsedMs < MANUAL_SWITCH_GRACE_MS
            ) {
                return
            }
        }

        val home = resolveHomePackage(context)
        if (packageName == home) return
        if (context.packageManager.getLaunchIntentForPackage(packageName) == null) return

        synchronized(lock) {
            if (packageName != currentForegroundPkg) {
                previousForegroundPkg = currentForegroundPkg
                currentForegroundPkg = packageName
                lastManualSwitchFrom = null
                lastManualSwitchTo = null
            }
        }
    }

    /** Actualiza el historial al instante al saltar desde Nexo para garantizar ping-pong A <-> B. */
    fun recordManualSwitch(fromPkg: String?, toPkg: String) {
        if (toPkg.isBlank()) return
        synchronized(lock) {
            val from = fromPkg?.takeIf { it.isNotBlank() && it != toPkg }
                ?: currentForegroundPkg?.takeIf { it != toPkg }
            if (from != null) {
                previousForegroundPkg = from
            }
            currentForegroundPkg = toPkg
            lastManualSwitchFrom = from
            lastManualSwitchTo = toPkg
            lastManualSwitchElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    /** Busca la app anterior junto con su icono y nombre para mostrar vista previa. */
    fun previousAppInfo(context: Context): PreviousAppTarget? {
        val (liveCur, livePrev) = synchronized(lock) { currentForegroundPkg to previousForegroundPkg }
        if (livePrev != null &&
            livePrev != liveCur &&
            livePrev != context.packageName &&
            livePrev != "com.android.systemui"
        ) {
            buildTarget(context, livePrev)?.let { return it }
        }

        if (!UsageStore(context).hasUsageAccess()) return null
        val now = System.currentTimeMillis()
        val events = context.getSystemService(UsageStatsManager::class.java)
            ?.queryEvents(now - USAGE_FALLBACK_WINDOW_MS, now) ?: return null
        val event = UsageEvents.Event()
        val latest = mutableMapOf<String, Long>()
        var current: String? = null
        val resumed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) UsageEvents.Event.ACTIVITY_RESUMED else 1
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType != resumed || event.packageName == context.packageName) continue
            val pkg = event.packageName ?: continue
            if (pkg == "com.android.systemui") continue
            latest[pkg] = event.timeStamp
            current = pkg
        }
        val home = resolveHomePackage(context)
        val effectiveCurrent = liveCur ?: current
        val target = latest.entries.sortedByDescending { it.value }.firstNotNullOfOrNull { (pkg, _) ->
            if (pkg == effectiveCurrent || pkg == home || pkg == context.packageName || pkg == "com.android.systemui") {
                null
            } else {
                buildTarget(context, pkg)
            }
        }
        if (target != null) {
            val validCurrent = effectiveCurrent?.takeIf {
                it != home &&
                    it != context.packageName &&
                    it != "com.android.systemui" &&
                    context.packageManager.getLaunchIntentForPackage(it) != null
            }
            synchronized(lock) {
                if (currentForegroundPkg == null && validCurrent != null) {
                    currentForegroundPkg = validCurrent
                }
                if (previousForegroundPkg == null && target.packageName != currentForegroundPkg) {
                    previousForegroundPkg = target.packageName
                }
            }
        }
        return target
    }

    /** Busca el paquete anterior al actual; no simula Atrás ni usa Accesibilidad. */
    fun previousApp(context: Context): Intent? = previousAppInfo(context)?.launchIntent

    /** Identifica la app de usuario más reciente en primer plano (para minimizarla a burbuja). */
    fun currentForegroundAppInfo(context: Context): PreviousAppTarget? {
        val liveCur = synchronized(lock) { currentForegroundPkg }
        if (liveCur != null && liveCur != context.packageName && liveCur != "com.android.systemui") {
            buildTarget(context, liveCur)?.let { return it }
        }
        if (!UsageStore(context).hasUsageAccess()) return null
        val now = System.currentTimeMillis()
        val events = context.getSystemService(UsageStatsManager::class.java)
            ?.queryEvents(now - 30L * 60L * 1000L, now) ?: return null
        val event = UsageEvents.Event()
        val resumed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) UsageEvents.Event.ACTIVITY_RESUMED else 1
        val home = resolveHomePackage(context)
        var latestPkg: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType != resumed) continue
            val pkg = event.packageName ?: continue
            if (pkg == context.packageName || pkg == home || pkg == "com.android.systemui") continue
            latestPkg = pkg
        }
        val pkg = latestPkg ?: return null
        return buildTarget(context, pkg)
    }

    private fun resolveHomePackage(context: Context): String? =
        context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            0
        )?.activityInfo?.packageName

    private fun buildTarget(context: Context, pkg: String): PreviousAppTarget? {
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage(pkg)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            ?: return null
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
        val label = info?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() } ?: pkg
        val icon = info?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
        return PreviousAppTarget(pkg, label, icon, intent)
    }
}
