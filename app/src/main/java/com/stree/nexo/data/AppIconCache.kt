package com.stree.nexo.data

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

internal fun buildAppIconKey(packPkg: String?, packageName: String, activityName: String?): String =
    "${packPkg.orEmpty()}|$packageName|${activityName.orEmpty()}"

internal fun buildPairIconKey(packPkg: String?, first: String, second: String): String =
    "pair|${packPkg.orEmpty()}|$first|$second"

object AppIconCache {
    private val appIconCache = LruCache<String, ImageBitmap>(220)
    private val miniIconCache = LruCache<String, ImageBitmap>(120)
    private val pairIconCache = LruCache<String, ImageBitmap>(48)
    private val drawableIconCache = LruCache<String, ImageBitmap>(120)

    var version by mutableIntStateOf(0)
        private set

    fun getCachedAppIcon(context: Context, packageName: String, activityName: String? = null): ImageBitmap? {
        val key = buildAppIconKey(Prefs.iconPackPackage(context), packageName, activityName)
        return appIconCache.get(key)
    }

    fun loadAppIcon(
        context: Context,
        packageName: String,
        activityName: String? = null,
        sizePx: Int = 96
    ): ImageBitmap? {
        val packPkg = Prefs.iconPackPackage(context)
        val key = buildAppIconKey(packPkg, packageName, activityName)
        appIconCache.get(key)?.let { return it }

        val drawable = resolveAppDrawable(context, packageName, activityName) ?: return null
        val bitmap = runCatching { drawable.toBitmap(sizePx, sizePx).asImageBitmap() }.getOrNull() ?: return null
        appIconCache.put(key, bitmap)
        return bitmap
    }

    fun getCachedFolderPreviews(context: Context, packages: List<String>): List<ImageBitmap>? {
        val clean = packages.filter { it.isNotBlank() }.take(4)
        if (clean.isEmpty()) return emptyList()
        val packPkg = Prefs.iconPackPackage(context)
        val result = ArrayList<ImageBitmap>(clean.size)
        for (pkg in clean) {
            val cached = miniIconCache.get(buildAppIconKey(packPkg, pkg, null)) ?: return null
            result += cached
        }
        return result
    }

    fun loadFolderPreviews(
        context: Context,
        packages: List<String>,
        sizePx: Int = 48
    ): List<ImageBitmap> {
        val clean = packages.filter { it.isNotBlank() }.take(4)
        if (clean.isEmpty()) return emptyList()
        val packPkg = Prefs.iconPackPackage(context)
        val result = ArrayList<ImageBitmap>(clean.size)
        for (pkg in clean) {
            val key = buildAppIconKey(packPkg, pkg, null)
            val cached = miniIconCache.get(key)
            if (cached != null) {
                result += cached
                continue
            }
            val drawable = resolveAppDrawable(context, pkg, null) ?: continue
            val bitmap = runCatching { drawable.toBitmap(sizePx, sizePx).asImageBitmap() }.getOrNull() ?: continue
            miniIconCache.put(key, bitmap)
            result += bitmap
        }
        return result
    }

    fun getCachedPairIcon(context: Context, first: String, second: String): ImageBitmap? {
        val key = buildPairIconKey(Prefs.iconPackPackage(context), first, second)
        return pairIconCache.get(key)
    }

    fun loadPairIcon(
        context: Context,
        first: String,
        second: String,
        sizePx: Int = 96
    ): ImageBitmap? {
        val packPkg = Prefs.iconPackPackage(context)
        val key = buildPairIconKey(packPkg, first, second)
        pairIconCache.get(key)?.let { return it }

        val firstDrawable = resolveAppDrawable(context, first, null) ?: return null
        val secondDrawable = resolveAppDrawable(context, second, null) ?: return null
        val bitmap = runCatching {
            AppPairDrawable(firstDrawable, secondDrawable).toBitmap(sizePx, sizePx).asImageBitmap()
        }.getOrNull() ?: return null
        pairIconCache.put(key, bitmap)
        return bitmap
    }

    fun getCachedDrawable(key: String): ImageBitmap? = drawableIconCache.get(key)

    fun loadDrawable(key: String, drawable: Drawable, sizePx: Int = 96): ImageBitmap? {
        drawableIconCache.get(key)?.let { return it }
        val bitmap = runCatching { drawable.toBitmap(sizePx, sizePx).asImageBitmap() }.getOrNull() ?: return null
        drawableIconCache.put(key, bitmap)
        return bitmap
    }

    fun clear() {
        appIconCache.evictAll()
        miniIconCache.evictAll()
        pairIconCache.evictAll()
        drawableIconCache.evictAll()
        runCatching {
            val mainLooper = Looper.getMainLooper()
            if (mainLooper == null || Looper.myLooper() == mainLooper) {
                version++
            } else {
                Handler(mainLooper).post { version++ }
            }
        }.onFailure {
            version++
        }
    }

    private fun resolveAppDrawable(
        context: Context,
        packageName: String,
        activityName: String?
    ): Drawable? {
        val pm = context.packageManager
        val defaultIcon = if (!activityName.isNullOrBlank()) {
            runCatching { pm.getActivityIcon(ComponentName(packageName, activityName)) }.getOrNull()
                ?: runCatching { pm.getApplicationIcon(packageName) }.getOrNull()
        } else {
            runCatching { pm.getApplicationIcon(packageName) }.getOrNull()
        } ?: return null

        return IconPackManager.resolveIcon(
            context = context,
            packageName = packageName,
            activityName = activityName,
            fallback = defaultIcon
        )
    }
}
