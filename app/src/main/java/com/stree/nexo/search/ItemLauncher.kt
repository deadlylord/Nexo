package com.stree.nexo.search

import android.Manifest
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.core.content.ContextCompat
import com.stree.nexo.data.ItemType
import com.stree.nexo.data.SearchItem
import com.stree.nexo.SplitScreenActivity

object ItemLauncher {

    fun launch(context: Context, item: SearchItem): Boolean = runCatching {
        if (item.intent?.action == "com.stree.nexo.OPEN_PAIR") {
            val uri = item.intent.data ?: return false
            val first = uri.getQueryParameter("first") ?: return false
            val second = uri.getQueryParameter("second") ?: return false
            return SplitScreenActivity.launch(
                context = context,
                firstPackage = first,
                firstClass = uri.getQueryParameter("firstClass"),
                secondPackage = second,
                secondClass = uri.getQueryParameter("secondClass"),
                delay = uri.getQueryParameter("delay")?.toLongOrNull() ?: 1_000L
            )
        }
        if (item.intent?.action == "com.stree.nexo.OPEN_APP") {
            val packageName = item.intent.data?.getQueryParameter("package") ?: return false
            return launchApp(context, packageName)
        }
        when (item.type) {
            ItemType.SHORTCUT -> launchShortcut(context, item)
            ItemType.APP -> launchApp(context, item.packageName)
            else -> launchIntent(context, item.intent)
        }
    }.getOrDefault(false)

    /** Apps, atajos propios y web se pueden intentar abrir en ventana flotante. */
    fun canOpenFloating(item: SearchItem): Boolean = when (item.type) {
        ItemType.APP -> true
        ItemType.CUSTOM -> item.intent != null && !item.id.startsWith("store:") &&
            item.intent.action != "com.stree.nexo.OPEN_PAIR" &&
            item.intent.component?.className != "com.stree.nexo.FolderActivity"
        else -> false
    }

    /**
     * Intenta abrir el elemento en una ventana flotante (freeform).
     * Si el fabricante no lo soporta, el sistema lo abrirá normalmente.
     */
    fun launchFloating(context: Context, item: SearchItem): Boolean = runCatching {
        if (!canOpenFloating(item)) return false
        val intent = intentFor(context, item) ?: return false
        val pkg = item.packageName ?: intent.`package` ?: intent.component?.packageName
        val bounds = defaultFloatingBounds(context)
        val launched = launchIntentFloating(context, intent, bounds)
        if (launched && !pkg.isNullOrBlank()) {
            com.stree.nexo.floating.FloatingWindowRegistry.registerLaunched(context, pkg, bounds)
        }
        launched
    }.getOrDefault(false)

    /** Abre una aplicación por paquete en ventana flotante (freeform). */
    fun launchPackageFloating(context: Context, packageName: String?): Boolean =
        launchPackageFloatingInBounds(context, packageName, bounds = null, registerInDock = true)

    /** Abre o reposiciona una aplicación en ventana flotante dentro de [bounds] específicos. */
    fun launchPackageFloatingInBounds(
        context: Context,
        packageName: String?,
        bounds: Rect? = null,
        registerInDock: Boolean = true
    ): Boolean {
        if (packageName.isNullOrBlank()) return false
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        val resolved = bounds ?: defaultFloatingBounds(context)
        val launched = launchIntentFloating(context, intent, resolved)
        if (launched && registerInDock) {
            com.stree.nexo.floating.FloatingWindowRegistry.registerLaunched(context, packageName, resolved)
        }
        return launched
    }

    /** Abre la aplicación en pantalla completa normal (maximizar desde ventana flotante). */
    fun launchPackageFullscreen(context: Context, packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return launchIntentFullscreen(context, intent)
    }

    /** Construye opciones para forzar modo pantalla completa (saca tareas de freeform). */
    internal fun buildFullscreenOptionsBundle(): Bundle {
        val options = ActivityOptions.makeBasic()
        runCatching {
            val method = ActivityOptions::class.java.getMethod(
                "setLaunchWindowingMode",
                Int::class.javaPrimitiveType
            )
            method.invoke(options, WINDOWING_MODE_FULLSCREEN)
        }
        return options.toBundle().apply {
            putInt(EXTRA_LAUNCH_WINDOWING_MODE, WINDOWING_MODE_FULLSCREEN)
        }
    }

    /** Abre un Intent en pantalla completa normal (evita que quede en modo freeform). */
    fun launchIntentFullscreen(context: Context, rawIntent: Intent): Boolean {
        val intent = Intent(rawIntent).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        )
        val bundle = buildFullscreenOptionsBundle()
        return runCatching {
            context.startActivity(intent, bundle)
            true
        }.getOrElse {
            runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Abre una notificación (su PendingIntent o la app origen) directamente en
     * ventana flotante, con respaldo automático a modo normal si el sistema lo bloquea.
     */
    fun launchNotificationFloating(
        context: Context,
        packageName: String,
        contentIntent: PendingIntent?
    ): Boolean {
        val defaultBounds = defaultFloatingBounds(context)
        if (contentIntent != null) {
            val sentFloating = runCatching {
                val options = buildFloatingOptions(
                    context = context,
                    customBounds = defaultBounds,
                    allowBackgroundPendingIntent = true
                )
                contentIntent.send(context, 0, null, null, null, null, options)
                true
            }.getOrDefault(false)
            if (sentFloating) {
                com.stree.nexo.floating.FloatingWindowRegistry.registerLaunched(context, packageName, defaultBounds)
                return true
            }
        }

        if (launchPackageFloatingInBounds(context, packageName, defaultBounds, registerInDock = true)) return true

        if (contentIntent != null) {
            val sentNormal = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val opts = ActivityOptions.makeBasic()
                        .also(::applyPendingIntentBalMode)
                        .toBundle()
                    contentIntent.send(context, 0, null, null, null, null, opts)
                } else {
                    contentIntent.send()
                }
                true
            }.getOrDefault(false)
            if (sentNormal) return true
        }

        return launchApp(context, packageName)
    }

    private fun launchIntentFloating(
        context: Context,
        rawIntent: Intent,
        customBounds: Rect? = null
    ): Boolean = runCatching {
        val intent = resolveSafeLaunchIntent(context, rawIntent)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Sin MULTIPLE_TASK el sistema reutiliza la tarea existente (en pantalla
        // completa) y se ignora el tamaño de ventana.
        intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        context.startActivity(
            intent,
            buildFloatingOptions(
                context = context,
                customBounds = customBounds
            )
        )
        true
    }.getOrDefault(false)

    private fun defaultFloatingBounds(context: Context): Rect {
        val metrics = context.resources.displayMetrics
        val width = (metrics.widthPixels * 0.84f).toInt()
        val height = (metrics.heightPixels * 0.62f).toInt()
        val left = (metrics.widthPixels - width) / 2
        val top = (metrics.heightPixels * 0.18f).toInt()
        return Rect(left, top, left + width, top + height)
    }

    private fun buildFloatingOptions(
        context: Context,
        customBounds: Rect? = null,
        allowBackgroundPendingIntent: Boolean = false
    ): Bundle {
        val bounds = customBounds ?: defaultFloatingBounds(context)

        val options = ActivityOptions.makeBasic()
        options.setLaunchBounds(bounds)

        // setLaunchWindowingMode() es @TestApi: no está en el SDK público, pero
        // existe en el framework. Se intenta por reflexión.
        runCatching {
            val method = ActivityOptions::class.java.getMethod(
                "setLaunchWindowingMode",
                Int::class.javaPrimitiveType
            )
            method.invoke(options, WINDOWING_MODE_FREEFORM)
        }

        if (allowBackgroundPendingIntent) {
            runCatching { applyPendingIntentBalMode(options) }
        }

        val bundle = options.toBundle()
        // Respaldo: clave interna que usa el propio ActivityOptions.
        bundle.putInt(EXTRA_LAUNCH_WINDOWING_MODE, WINDOWING_MODE_FREEFORM)
        return bundle
    }

    private fun applyPendingIntentBalMode(options: ActivityOptions) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            )
        }
    }

    private fun intentFor(context: Context, item: SearchItem): Intent? = when (item.type) {
        ItemType.APP -> item.packageName
            ?.let { context.packageManager.getLaunchIntentForPackage(it) }

        else -> item.intent?.let { Intent(it) }
    }

    private fun launchShortcut(context: Context, item: SearchItem): Boolean {
        val packageName = item.packageName
        val shortcutId = item.shortcutId

        if (packageName != null && shortcutId != null) {
            val launcherApps = context.getSystemService(LauncherApps::class.java)
            if (launcherApps != null) {
                launcherApps.startShortcut(
                    packageName,
                    shortcutId,
                    null,
                    null,
                    Process.myUserHandle()
                )
                return true
            }
        }

        return launchApp(context, packageName)
    }

    private fun launchApp(context: Context, packageName: String?): Boolean {
        if (packageName == null) return false
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    }

    private fun launchIntent(context: Context, intent: Intent?): Boolean {
        if (intent == null) return false
        val base = resolveSafeLaunchIntent(context, intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(base)
            true
        }.getOrElse {
            if (base.action == Intent.ACTION_CALL) {
                val dialFallback = toDialIntent(base, extractValidTelUri(base))
                return runCatching {
                    context.startActivity(dialFallback)
                    true
                }.getOrDefault(false)
            }
            // Si la app elegida (p. ej. WhatsApp o Telegram) no acepta el enlace directo,
            // se reintenta sin paquete y, para tg://, con el enlace web oficial t.me.
            if (base.`package` != null) {
                base.`package` = null
                val reopened = runCatching {
                    context.startActivity(base)
                    true
                }.getOrDefault(false)
                if (reopened) return true
            }
            val telegramWeb = TelegramLinks.fallbackWebUri(base) ?: return false
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, telegramWeb).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }.getOrDefault(false)
        }
    }

    private fun resolveSafeLaunchIntent(context: Context, rawIntent: Intent): Intent {
        if (rawIntent.action != Intent.ACTION_CALL) return Intent(rawIntent)
        val validTelUri = extractValidTelUri(rawIntent)
        if (validTelUri == null || !hasCallPhonePermission(context)) {
            return toDialIntent(rawIntent, validTelUri)
        }
        return Intent(rawIntent)
    }

    private fun hasCallPhonePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

    private fun extractValidTelUri(intent: Intent): Uri? {
        val uri = intent.data ?: return null
        if (!uri.scheme.equals("tel", ignoreCase = true)) return null
        val number = uri.schemeSpecificPart?.trim() ?: return null
        if (number.isEmpty() || number.none { it.isDigit() || it == '*' || it == '#' }) return null
        return if (uri.schemeSpecificPart == number) uri else Uri.fromParts("tel", number, null)
    }

    private fun toDialIntent(source: Intent, telUri: Uri?): Intent =
        Intent(Intent.ACTION_DIAL, telUri).apply {
            addFlags(source.flags or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private const val EXTRA_LAUNCH_WINDOWING_MODE = "android.activity.windowingMode"

    /** WindowConfiguration.WINDOWING_MODE_FULLSCREEN / FREEFORM (ocultos en el SDK público). */
    private const val WINDOWING_MODE_FULLSCREEN = 1
    private const val WINDOWING_MODE_FREEFORM = 5
}
