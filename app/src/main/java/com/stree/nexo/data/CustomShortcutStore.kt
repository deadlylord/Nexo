package com.stree.nexo.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class CustomShortcutStore(context: Context) {
    private val prefs = context.getSharedPreferences("nexo_custom", Context.MODE_PRIVATE)

    fun all(): List<CustomShortcut> {
        val raw = prefs.getString("items", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val obj = array.getJSONObject(index)
                    val id = obj.optString("id")
                    val label = obj.optString("label")
                    val target = obj.optString("target")
                    if (id.isNotBlank() && label.isNotBlank() && target.isNotBlank()) {
                        add(CustomShortcut(id, label, target))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun add(label: String, target: String): CustomShortcut {
        val normalized = normalizeTarget(target)
        val shortcut = CustomShortcut(
            id = UUID.randomUUID().toString(),
            label = label.trim(),
            target = normalized
        )
        if (shortcut.label.isNotBlank() && normalized.isNotBlank()) {
            save(all() + shortcut)
        }
        return shortcut
    }

    fun update(id: String, label: String, target: String): Boolean {
        val cleanLabel = label.trim()
        val normalized = normalizeTarget(target)
        if (cleanLabel.isBlank() || normalized.isBlank()) return false
        val current = all()
        if (current.none { it.id == id }) return false
        save(current.map { if (it.id == id) it.copy(label = cleanLabel, target = normalized) else it })
        return true
    }

    fun delete(id: String) {
        save(all().filterNot { it.id == id })
    }

    private fun save(shortcuts: List<CustomShortcut>) {
        val array = JSONArray()
        shortcuts.forEach { shortcut ->
            array.put(
                JSONObject().apply {
                    put("id", shortcut.id)
                    put("label", shortcut.label)
                    put("target", shortcut.target)
                }
            )
        }
        prefs.edit().putString("items", array.toString()).apply()
    }

    private fun normalizeTarget(target: String): String = normalizeTargetUrl(target)

    companion object {
        private val SAFE_EXTERNAL_SCHEMES = setOf("https", "http", "mailto", "tel", "spotify", "geo", "tg")
        private val INTERNAL_SCHEMES = setOf("nexo-pair", "nexo-folder", "nexo-app", "nexo-contact", "nexo-telegram")
        private val EXPLICIT_SCHEME_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")

        internal fun normalizeTargetUrl(target: String): String {
            val trimmed = target.trim()
            if (trimmed.isEmpty()) return ""
            val schemeMatch = EXPLICIT_SCHEME_REGEX.find(trimmed)
            val candidate = if (schemeMatch != null) trimmed else "https://$trimmed"
            val scheme = schemeMatch?.groupValues?.get(1)?.lowercase() ?: "https"
            return if (scheme in SAFE_EXTERNAL_SCHEMES || scheme in INTERNAL_SCHEMES) {
                candidate
            } else {
                ""
            }
        }

        fun isSafeExternalUri(uri: android.net.Uri?): Boolean {
            val scheme = uri?.scheme?.lowercase() ?: return false
            return scheme in SAFE_EXTERNAL_SCHEMES
        }
    }
}
