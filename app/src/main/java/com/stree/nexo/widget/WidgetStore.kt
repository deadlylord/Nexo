package com.stree.nexo.widget

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.UUID

data class WidgetBinding(
    val id: Int,
    val width: Int = 280,
    val height: Int = 220,
    val edgeToEdge: Boolean = false
)

data class WidgetTab(
    val id: String,
    val name: String,
    val icon: String = ""
)

object WidgetStore {
    private fun prefs(context: Context) = context.getSharedPreferences("nexo_widgets", Context.MODE_PRIVATE)
    private fun metaPrefs(context: Context) = context.getSharedPreferences("nexo_widget_meta", Context.MODE_PRIVATE)
    private var sharedHost: AppWidgetHost? = null
    private var listeners = 0

    private val cacheLock = Any()

    @Volatile
    private var bindingsCache: Map<String, WidgetBinding>? = null

    @Volatile
    private var panelItemsCache: List<String>? = null

    @Volatile
    private var spotlightTabsCache: List<WidgetTab>? = null

    @Volatile
    private var tabItemsCache: Map<String, List<String>>? = null

    private const val KEY_SPOTLIGHT_TABS = "spotlight_tabs"
    private const val KEY_SELECTED_TAB = "spotlight_selected_tab"
    private const val KEY_TAB_ITEMS_PREFIX = "spotlight_tab_items_"
    private const val KEY_PANEL_ORDER = "panel_widget_order"
    const val DEFAULT_TAB_ID = "default"

    @Synchronized
    fun host(context: Context): AppWidgetHost =
        sharedHost ?: NexoAppWidgetHost(context.applicationContext, 0x4E45584F)
            .also { sharedHost = it }

    @Synchronized
    fun startListening(context: Context) {
        if (listeners == 0) runCatching { host(context).startListening() }
        listeners++
    }

    @Synchronized
    fun stopListening(context: Context) {
        if (listeners <= 0) return
        listeners--
        if (listeners == 0) runCatching { host(context).stopListening() }
    }

    private const val PANEL_PREFIX = "panel-widget:"
    private const val SPOTLIGHT_PREFIX = "spotlight-widget:"

    fun isEmbeddedPanelWidget(item: String): Boolean =
        item.startsWith(PANEL_PREFIX) || item.startsWith(SPOTLIGHT_PREFIX)

    fun allMap(context: Context): Map<String, WidgetBinding> {
        bindingsCache?.let { return it }
        return synchronized(cacheLock) {
            bindingsCache?.let { return it }
            val loaded = LinkedHashMap<String, WidgetBinding>()
            for ((key, rawValue) in prefs(context).all) {
                val raw = rawValue as? String ?: continue
                parseBinding(raw)?.let { loaded[key] = it }
            }
            Collections.unmodifiableMap(loaded).also { bindingsCache = it }
        }
    }

    fun panelItems(context: Context): List<String> {
        panelItemsCache?.let { return it }
        return synchronized(cacheLock) {
            panelItemsCache?.let { return it }
            val existing = allMap(context).keys.filter { it.startsWith(PANEL_PREFIX) }.sorted()
            val existingSet = existing.toSet()
            val storedOrder = readStringList(metaPrefs(context).getString(KEY_PANEL_ORDER, null))
                .filter { it in existingSet }
                .distinct()
            val remaining = existing.filterNot { it in storedOrder }
            Collections.unmodifiableList(storedOrder + remaining).also { panelItemsCache = it }
        }
    }

    fun movePanelWidget(context: Context, itemId: String, delta: Int) {
        synchronized(cacheLock) {
            val list = panelItems(context).toMutableList()
            val index = list.indexOf(itemId)
            val target = index + delta
            if (index < 0 || target !in list.indices) return
            val item = list.removeAt(index)
            list.add(target, item)
            metaPrefs(context).edit().putString(KEY_PANEL_ORDER, writeStringList(list)).apply()
            panelItemsCache = Collections.unmodifiableList(list)
        }
    }

    fun spotlightItems(context: Context): List<String> = allMap(context).keys
        .filter { it.startsWith(SPOTLIGHT_PREFIX) }.sorted()

    fun spotlightTabs(context: Context): List<WidgetTab> {
        spotlightTabsCache?.let { return it }
        return synchronized(cacheLock) {
            spotlightTabsCache?.let { return it }
            val raw = metaPrefs(context).getString(KEY_SPOTLIGHT_TABS, null)
            val parsed = runCatching {
                val arr = JSONArray(raw ?: return@runCatching emptyList())
                (0 until arr.length()).mapNotNull { i ->
                    val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                    WidgetTab(id = id, name = name, icon = obj.optString("icon", "").trim())
                }
            }.getOrDefault(emptyList())

            if (parsed.isNotEmpty()) {
                return Collections.unmodifiableList(parsed).also { spotlightTabsCache = it }
            }

            val defaultTabs = listOf(WidgetTab(id = DEFAULT_TAB_ID, name = "General", icon = ""))
            saveSpotlightTabsLocked(context, defaultTabs)
            spotlightTabsCache ?: Collections.unmodifiableList(defaultTabs)
        }
    }

    fun selectedSpotlightTabId(context: Context): String {
        val tabs = spotlightTabs(context)
        val saved = metaPrefs(context).getString(KEY_SELECTED_TAB, null)
        return tabs.firstOrNull { it.id == saved }?.id ?: tabs.first().id
    }

    fun setSelectedSpotlightTabId(context: Context, tabId: String) {
        metaPrefs(context).edit().putString(KEY_SELECTED_TAB, tabId).apply()
    }

    fun spotlightItemsForTab(context: Context, tabId: String): List<String> {
        tabItemsCache?.let { return it[tabId].orEmpty() }
        return synchronized(cacheLock) {
            tabItemsCache?.let { return it[tabId].orEmpty() }
            val tabs = spotlightTabs(context)
            val allExisting = spotlightItems(context)
            val existingSet = allExisting.toSet()

            // Construimos la asignación real de todos los tabs para migrar huérfanos a la primera pestaña
            val assigned = mutableSetOf<String>()
            val perTab = linkedMapOf<String, MutableList<String>>()
            for (tab in tabs) {
                val ids = readStringList(metaPrefs(context).getString(tabItemsKey(tab.id), null))
                    .filter { it in existingSet && assigned.add(it) }
                    .toMutableList()
                perTab[tab.id] = ids
            }

            val unassigned = allExisting.filterNot { it in assigned }
            val firstTabId = tabs.first().id
            if (unassigned.isNotEmpty()) {
                val firstKey = tabItemsKey(firstTabId)
                val existingRaw = metaPrefs(context).getString(firstKey, null)
                val firstList = perTab.getOrPut(firstTabId) { mutableListOf() }
                firstList.addAll(unassigned)
                val updatedRaw = writeStringList(firstList)
                if (updatedRaw != existingRaw) {
                    metaPrefs(context).edit()
                        .putString(firstKey, updatedRaw)
                        .apply()
                }
            }

            val frozen = LinkedHashMap<String, List<String>>(perTab.size)
            for ((id, list) in perTab) {
                frozen[id] = Collections.unmodifiableList(list.toList())
            }
            val cachedMap = Collections.unmodifiableMap(frozen)
            tabItemsCache = cachedMap
            cachedMap[tabId].orEmpty()
        }
    }

    fun addSpotlightTab(context: Context, name: String, icon: String = ""): WidgetTab {
        val cleanName = name.trim().ifEmpty { "Pestaña" }
        val tab = WidgetTab(
            id = "tab_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}",
            name = cleanName,
            icon = icon.trim()
        )
        synchronized(cacheLock) {
            val updated = spotlightTabs(context) + tab
            saveSpotlightTabsLocked(context, updated)
        }
        return tab
    }

    fun updateSpotlightTab(context: Context, tabId: String, name: String, icon: String = "") {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        synchronized(cacheLock) {
            val updated = spotlightTabs(context).map {
                if (it.id == tabId) it.copy(name = cleanName, icon = icon.trim()) else it
            }
            saveSpotlightTabsLocked(context, updated)
        }
    }

    fun moveSpotlightTab(context: Context, tabId: String, delta: Int) {
        synchronized(cacheLock) {
            val tabs = spotlightTabs(context).toMutableList()
            val index = tabs.indexOfFirst { it.id == tabId }
            val target = index + delta
            if (index < 0 || target !in tabs.indices) return
            val moved = tabs.removeAt(index)
            tabs.add(target, moved)
            saveSpotlightTabsLocked(context, tabs)
        }
    }

    fun deleteSpotlightTab(context: Context, tabId: String): Boolean {
        synchronized(cacheLock) {
            val tabs = spotlightTabs(context)
            if (tabs.size <= 1) return false
            val remaining = tabs.filterNot { it.id == tabId }
            if (remaining.size == tabs.size) return false

            val orphanWidgets = spotlightItemsForTab(context, tabId)
            val fallbackTabId = remaining.first().id
            val fallbackItems = spotlightItemsForTab(context, fallbackTabId).toMutableList()
            for (id in orphanWidgets) {
                if (id !in fallbackItems) fallbackItems.add(id)
            }

            saveSpotlightTabsLocked(context, remaining)
            metaPrefs(context).edit()
                .putString(tabItemsKey(fallbackTabId), writeStringList(fallbackItems))
                .remove(tabItemsKey(tabId))
                .apply()
            tabItemsCache = null

            if (selectedSpotlightTabId(context) == tabId) {
                setSelectedSpotlightTabId(context, fallbackTabId)
            }
            return true
        }
    }

    fun assignSpotlightWidgetToTab(context: Context, itemId: String, tabId: String) {
        synchronized(cacheLock) {
            val tabs = spotlightTabs(context)
            val targetId = tabs.firstOrNull { it.id == tabId }?.id ?: tabs.first().id
            val editor = metaPrefs(context).edit()
            for (tab in tabs) {
                val list = readStringList(metaPrefs(context).getString(tabItemsKey(tab.id), null))
                    .filterNot { it == itemId }
                    .toMutableList()
                if (tab.id == targetId) {
                    list.add(itemId)
                }
                editor.putString(tabItemsKey(tab.id), writeStringList(list))
            }
            editor.apply()
            tabItemsCache = null
        }
    }

    fun moveSpotlightWidgetInTab(context: Context, tabId: String, itemId: String, delta: Int) {
        synchronized(cacheLock) {
            val list = spotlightItemsForTab(context, tabId).toMutableList()
            val index = list.indexOf(itemId)
            val target = index + delta
            if (index < 0 || target !in list.indices) return
            val item = list.removeAt(index)
            list.add(target, item)
            metaPrefs(context).edit().putString(tabItemsKey(tabId), writeStringList(list)).apply()
            tabItemsCache = null
        }
    }

    private fun saveSpotlightTabsLocked(context: Context, tabs: List<WidgetTab>) {
        val arr = JSONArray()
        for (tab in tabs) {
            arr.put(
                JSONObject()
                    .put("id", tab.id)
                    .put("name", tab.name)
                    .put("icon", tab.icon)
            )
        }
        metaPrefs(context).edit().putString(KEY_SPOTLIGHT_TABS, arr.toString()).apply()
        spotlightTabsCache = Collections.unmodifiableList(tabs.toList())
        tabItemsCache = null
    }

    private fun tabItemsKey(tabId: String) = "$KEY_TAB_ITEMS_PREFIX$tabId"

    private fun readStringList(raw: String?): List<String> = runCatching {
        val arr = JSONArray(raw ?: return@runCatching emptyList())
        (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotEmpty() } }
    }.getOrDefault(emptyList())

    private fun writeStringList(items: List<String>): String =
        JSONArray().apply { items.forEach { put(it) } }.toString()

    private fun parseBinding(raw: String): WidgetBinding? = runCatching {
        val json = JSONObject(raw)
        WidgetBinding(
            id = json.getInt("id"),
            width = json.optInt("width", 280),
            height = json.optInt("height", 220),
            edgeToEdge = json.optBoolean("edgeToEdge", false)
        )
    }.getOrNull()

    fun get(context: Context, item: String): WidgetBinding? = allMap(context)[item]

    fun put(context: Context, item: String, binding: WidgetBinding) {
        val raw = JSONObject()
            .put("id", binding.id)
            .put("width", binding.width)
            .put("height", binding.height)
            .put("edgeToEdge", binding.edgeToEdge)
            .toString()
        synchronized(cacheLock) {
            prefs(context).edit().putString(item, raw).apply()
            bindingsCache?.let { current ->
                val updated = LinkedHashMap(current)
                updated[item] = binding
                bindingsCache = Collections.unmodifiableMap(updated)
            }
            panelItemsCache = null
            tabItemsCache = null
        }
    }

    fun remove(context: Context, item: String) {
        synchronized(cacheLock) {
            allMap(context)[item]?.let { runCatching { host(context).deleteAppWidgetId(it.id) } }
            prefs(context).edit().remove(item).apply()
            bindingsCache?.let { current ->
                if (item in current) {
                    val updated = LinkedHashMap(current)
                    updated.remove(item)
                    bindingsCache = Collections.unmodifiableMap(updated)
                }
            }
            if (item.startsWith(SPOTLIGHT_PREFIX)) {
                val editor = metaPrefs(context).edit()
                for (tab in spotlightTabs(context)) {
                    val list = readStringList(metaPrefs(context).getString(tabItemsKey(tab.id), null))
                        .filterNot { it == item }
                    editor.putString(tabItemsKey(tab.id), writeStringList(list))
                }
                editor.apply()
            } else if (item.startsWith(PANEL_PREFIX)) {
                val list = readStringList(metaPrefs(context).getString(KEY_PANEL_ORDER, null))
                    .filterNot { it == item }
                metaPrefs(context).edit().putString(KEY_PANEL_ORDER, writeStringList(list)).apply()
            }
            panelItemsCache = null
            tabItemsCache = null
        }
    }

    fun buildHostOptions(widthDp: Int, heightDp: Int): Bundle = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, widthDp)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, widthDp)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, heightDp)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, heightDp)
    }

    fun applyWidgetSize(view: AppWidgetHostView, widthDp: Int, heightDp: Int) {
        val options = buildHostOptions(widthDp, heightDp)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.updateAppWidgetSize(options, listOf(SizeF(widthDp.toFloat(), heightDp.toFloat())))
        } else {
            @Suppress("DEPRECATION")
            view.updateAppWidgetSize(options, widthDp, heightDp, widthDp, heightDp)
        }
    }
}
