package com.stree.nexo

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast

import com.stree.nexo.floating.FloatingWindowRegistry
import com.stree.nexo.search.ItemLauncher

/**
 * Activity trampolín (singleTask, sin UI) para abrir parejas de apps en pantalla dividida nativa.
 * Al lanzar desde una Activity (mSourceRecord presente), Android aplica
 * FLAG_ACTIVITY_LAUNCH_ADJACENT | FLAG_ACTIVITY_TASK_ON_HOME en la segunda app.
 */
class SplitScreenActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var pendingSecond: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(launchIntent: Intent?) {
        pendingSecond?.let { handler.removeCallbacks(it) }
        pendingSecond = null

        val firstPackage = launchIntent?.getStringExtra(EXTRA_FIRST_PACKAGE).orEmpty()
        val firstClass = launchIntent?.getStringExtra(EXTRA_FIRST_CLASS).orEmpty()
        val secondPackage = launchIntent?.getStringExtra(EXTRA_SECOND_PACKAGE).orEmpty()
        val secondClass = launchIntent?.getStringExtra(EXTRA_SECOND_CLASS).orEmpty()
        val delay = (launchIntent?.getLongExtra(EXTRA_DELAY, DEFAULT_DELAY_MS) ?: DEFAULT_DELAY_MS)
            .coerceIn(300L, 3_000L)
        val trackedFloating = FloatingWindowRegistry.entries.value
        val firstWasFloating = launchIntent?.getBooleanExtra(EXTRA_FORCE_FULLSCREEN_FIRST, false) == true ||
            trackedFloating.any { it.packageName == firstPackage }
        val secondWasFloating = trackedFloating.any { it.packageName == secondPackage }

        val first = resolveApp(firstPackage, firstClass)
        val second = resolveApp(secondPackage, secondClass)
        if (first == null || second == null) {
            Toast.makeText(this, "No se pudo resolver una de las aplicaciones", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        if (firstWasFloating) FloatingWindowRegistry.remove(applicationContext, firstPackage)
        if (secondWasFloating) FloatingWindowRegistry.remove(applicationContext, secondPackage)

        val firstOpened = launchFirstApp(first, forceFullscreen = firstWasFloating)
        if (!firstOpened) {
            Toast.makeText(this, "No se pudo abrir la primera aplicación", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val launchSecond = Runnable {
            pendingSecond = null
            var flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                Intent.FLAG_ACTIVITY_TASK_ON_HOME
            if (firstPackage == secondPackage) {
                flags = flags or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            }
            val secondOpened = runCatching {
                startActivity(Intent(second).addFlags(flags))
                true
            }.getOrDefault(false)
            if (!secondOpened) {
                Toast.makeText(this, "No se pudo abrir la segunda aplicación", Toast.LENGTH_LONG).show()
            }
            finish()
        }
        pendingSecond = launchSecond
        handler.postDelayed(launchSecond, delay)
    }

    private fun launchFirstApp(first: Intent, forceFullscreen: Boolean): Boolean {
        if (!forceFullscreen) {
            return runCatching {
                startActivity(Intent(first).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
        val fullscreenIntent = Intent(first).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        )
        return runCatching {
            startActivity(fullscreenIntent, ItemLauncher.buildFullscreenOptionsBundle())
            true
        }.getOrElse {
            runCatching {
                startActivity(Intent(first).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
    }

    private fun resolveApp(packageName: String, className: String): Intent? {
        if (packageName.isBlank()) return null
        if (className.isNotBlank()) {
            return Intent().setComponent(ComponentName(packageName, className))
        }
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        val component = launch.component
        return if (component != null) {
            Intent().setComponent(component)
        } else {
            launch
        }
    }

    override fun onDestroy() {
        pendingSecond?.let { handler.removeCallbacks(it) }
        pendingSecond = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_FIRST_PACKAGE = "packageNameFirstApp"
        private const val EXTRA_FIRST_CLASS = "classNameFirstApp"
        private const val EXTRA_SECOND_PACKAGE = "packageNameSecondApp"
        private const val EXTRA_SECOND_CLASS = "classNameSecondApp"
        private const val EXTRA_DELAY = "delay"
        private const val EXTRA_FORCE_FULLSCREEN_FIRST = "forceFullscreenFirst"
        private const val DEFAULT_DELAY_MS = 1_000L

        fun launch(
            context: Context,
            firstPackage: String,
            firstClass: String? = null,
            secondPackage: String,
            secondClass: String? = null,
            delay: Long = DEFAULT_DELAY_MS,
            forceFullscreenFirst: Boolean = false
        ): Boolean = runCatching {
            context.startActivity(Intent(context, SplitScreenActivity::class.java).apply {
                putExtra(EXTRA_FIRST_PACKAGE, firstPackage)
                putExtra(EXTRA_FIRST_CLASS, firstClass.orEmpty())
                putExtra(EXTRA_SECOND_PACKAGE, secondPackage)
                putExtra(EXTRA_SECOND_CLASS, secondClass.orEmpty())
                putExtra(EXTRA_DELAY, delay)
                putExtra(EXTRA_FORCE_FULLSCREEN_FIRST, forceFullscreenFirst)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            })
            true
        }.getOrDefault(false)
    }
}
