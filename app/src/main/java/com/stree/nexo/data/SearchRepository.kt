package com.stree.nexo.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import com.stree.nexo.R

data class IndexResult(
    val items: List<SearchItem>,
    val shortcutsBlocked: Boolean,
    val contactsPermission: Boolean
)

class SearchRepository(context: Context) {
    companion object {
        @Volatile private var cachedBase: IndexResult? = null
        @Volatile private var cachedBaseBuiltAtMs: Long = 0L
        @Volatile private var cachedBaseIsFull: Boolean = false
        private val buildLock = Any()

        internal const val CACHE_FRESH_MS = 60_000L

        internal fun isFreshTimestamp(
            builtAtMs: Long,
            nowMs: Long,
            isFull: Boolean,
            maxAgeMs: Long = CACHE_FRESH_MS
        ): Boolean = isFull && builtAtMs > 0L && (nowMs - builtAtMs) in 0 until maxAgeMs

        fun isCacheFresh(maxAgeMs: Long = CACHE_FRESH_MS): Boolean =
            cachedBase != null && isFreshTimestamp(
                builtAtMs = cachedBaseBuiltAtMs,
                nowMs = System.currentTimeMillis(),
                isFull = cachedBaseIsFull,
                maxAgeMs = maxAgeMs
            )

        fun invalidateCache() {
            synchronized(buildLock) {
                cachedBase = null
                cachedBaseBuiltAtMs = 0L
                cachedBaseIsFull = false
            }
            AppIconCache.clear()
        }
    }

    private val appContext = context.applicationContext
    private val appIndexer = AppIndexer(appContext)
    private val contactsIndexer = ContactsIndexer(appContext)
    private val customStore = CustomShortcutStore(appContext)

    val usage = UsageStore(appContext)

    fun cachedIndex(): IndexResult? = cachedBase?.let { cached ->
        val canShowContacts = Prefs.contactsEnabled(appContext) && contactsIndexer.hasPermission()
        cached.copy(
            items = cached.items.filterNot { it.type == ItemType.CONTACT && !canShowContacts } + customItems(),
            contactsPermission = contactsIndexer.hasPermission()
        )
    }

    fun buildFastIndex(): IndexResult {
        val apps = appIndexer.loadApps()
        val settings = SettingsActions.items()
        val custom = customItems()
        val fastBase = IndexResult(
            items = apps + settings,
            shortcutsBlocked = false,
            contactsPermission = contactsIndexer.hasPermission()
        )
        synchronized(buildLock) {
            if (cachedBase == null) {
                cachedBase = fastBase
            }
        }
        return fastBase.copy(items = fastBase.items + custom)
    }

    fun buildIndex(
        preloadedApps: List<SearchItem>? = null,
        force: Boolean = false
    ): IndexResult {
        synchronized(buildLock) {
            if (!force && preloadedApps == null && isCacheFresh(maxAgeMs = 5_000L)) {
                cachedIndex()?.let { return it }
            }
            runCatching { usage.importDeviceUsage(force = force) }
            val apps = preloadedApps ?: appIndexer.loadApps()
            val shortcutResult = appIndexer.loadShortcuts(apps)
            val settings = SettingsActions.items()

            val contacts = if (Prefs.contactsEnabled(appContext)) {
                contactsIndexer.load()
            } else {
                emptyList()
            }

            val custom = customItems()

            val base = IndexResult(
                items = apps + shortcutResult.items + settings + contacts,
                shortcutsBlocked = shortcutResult.blocked,
                contactsPermission = contactsIndexer.hasPermission()
            )
            cachedBase = base
            cachedBaseBuiltAtMs = System.currentTimeMillis()
            cachedBaseIsFull = true
            return base.copy(items = base.items + custom)
        }
    }

    fun prewarmIfNeeded() {
        if (isCacheFresh()) return
        if (cachedBase == null) {
            val fast = buildFastIndex()
            buildIndex(preloadedApps = fast.items.filter { it.type == ItemType.APP })
        } else {
            buildIndex()
        }
    }

    fun customShortcuts(): List<CustomShortcut> = customStore.all()

    val pinnedIds: Set<String>
        get() = Prefs.pinnedIds(appContext)

    val pinnedOrder: List<String>
        get() = Prefs.pinnedOrder(appContext)

    val pinnedSlots: Map<String, Int>
        get() = Prefs.pinnedSlots(appContext)

    fun assignSlot(id: String, slot: Int) = Prefs.setPinnedSlot(appContext, id, slot)

    /** Returns true when the item is now pinned, false when it was unpinned. */
    fun togglePinned(id: String): Boolean {
        val current = Prefs.pinnedIds(appContext).toMutableSet()
        val pinned = if (!current.add(id)) {
            current.remove(id)
            false
        } else {
            true
        }
        Prefs.setPinnedIds(appContext, current)
        return pinned
    }

    fun unpin(id: String) {
        val current = Prefs.pinnedIds(appContext).toMutableSet()
        if (current.remove(id)) {
            Prefs.setPinnedIds(appContext, current)
        }
    }

    fun movePinned(id: String, targetId: String) {
        if (id == targetId) return
        pinnedSlots[targetId]?.let { assignSlot(id, it) }
    }

    fun customItems(): List<SearchItem> = customStore.all().map { it.toSearchItem(appContext) }

    fun addCustomShortcut(label: String, target: String): CustomShortcut =
        customStore.add(label, target)

    fun updateCustomShortcut(id: String, label: String, target: String): Boolean =
        customStore.update(id, label, target)

    fun deleteCustomShortcut(id: String) {
        customStore.delete(id)
    }
}

private fun CustomShortcut.toSearchItem(context: Context): SearchItem {
    val uri = runCatching { Uri.parse(target) }.getOrNull()
    val isPair = uri?.scheme == "nexo-pair"
    val isFolder = uri?.scheme == "nexo-folder"
    val isAppShortcut = uri?.scheme == "nexo-app"
    val isTelephone = uri?.scheme == "tel"
    val isContact = uri?.scheme == "nexo-contact" && uri.isHierarchical
    val contactAction = if (isContact) uri?.getQueryParameter("action") else null
    val isWhatsAppContact = contactAction == "whatsapp"
    val isTelegramContact = contactAction == "telegram"
    val isTelegramHandle = uri?.scheme == "nexo-telegram" && uri.isHierarchical
    val telegramUsername = if (isTelegramHandle) {
        uri?.getQueryParameter("username")?.trim()?.takeIf { it.isNotBlank() }
    } else null
    val telegramStart = if (isTelegramHandle) {
        uri?.getQueryParameter("start")?.trim()?.takeIf { it.isNotBlank() }
    } else null
    val telegramText = if (isTelegramHandle) {
        uri?.getQueryParameter("text")?.trim()?.takeIf { it.isNotBlank() }
    } else null
    val number = when {
        isContact -> uri?.getQueryParameter("phone")?.trim()?.takeIf { it.isNotBlank() }
        isTelephone -> uri?.schemeSpecificPart?.trim()?.takeIf { it.isNotBlank() }
        else -> null
    }
    val intent = if (isContact) {
        when {
            number == null -> null
            isWhatsAppContact -> com.stree.nexo.search.WhatsAppLinks.intent(context, number)
            isTelegramContact -> com.stree.nexo.search.TelegramLinks.intentForPhone(context, number)
            else -> Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    } else if (isTelegramHandle) {
        telegramUsername?.let {
            com.stree.nexo.search.TelegramLinks.intentForUsername(context, it, telegramStart, telegramText)
        }
    } else if (isPair) {
        Intent("com.stree.nexo.OPEN_PAIR", uri)
    } else if (isFolder) {
        Intent(context, com.stree.nexo.FolderActivity::class.java).setData(uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    } else if (isAppShortcut) {
        Intent("com.stree.nexo.OPEN_APP", uri)
    } else if (isTelephone) {
        number?.let { Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    } else if (CustomShortcutStore.isSafeExternalUri(uri)) {
        Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    } else {
        null
    }
    val shortcutPackage = if (isAppShortcut) {
        uri?.getQueryParameter("package")?.takeIf { it.isNotBlank() }
    } else null

    val isCallContact = isTelephone || (isContact && !isWhatsAppContact && !isTelegramContact)
    val telegramSubtitle = when {
        isTelegramHandle && telegramUsername != null -> {
            val base = if (com.stree.nexo.search.TelegramLinks.isBotUsername(telegramUsername)) {
                "@$telegramUsername · Bot de Telegram"
            } else {
                "@$telegramUsername · Telegram"
            }
            if (telegramText != null) {
                val preview = telegramText.replace('\n', ' ').take(36)
                "$base · \"$preview\""
            } else base
        }
        isTelegramContact -> "Telegram · ${number.orEmpty()}"
        else -> null
    }

    return SearchItem(
        id = "custom:$id",
        title = label,
        subtitle = when {
            isPair -> "Pareja de apps · Pantalla dividida"
            isFolder -> "Carpeta de aplicaciones"
            isAppShortcut -> "Aplicación"
            telegramSubtitle != null -> telegramSubtitle
            isTelephone -> number.orEmpty()
            isContact -> number.orEmpty()
            else -> target
        },
        type = if (isCallContact) ItemType.CONTACT else ItemType.CUSTOM,
        keywords = buildString {
            append(label)
            append(' ')
            append(target)
            if (isTelegramHandle && telegramUsername != null) {
                append(" telegram @")
                append(telegramUsername)
                if (com.stree.nexo.search.TelegramLinks.isBotUsername(telegramUsername)) {
                    append(" bot")
                }
            } else if (isTelegramContact) {
                append(" telegram ")
                append(number.orEmpty())
            }
        },
        icon = null,
        intent = intent,
        packageName = shortcutPackage,
        phoneNumber = number,
        photoUri = if (isContact) uri?.getQueryParameter("photo")?.takeIf { it.isNotBlank() } else null
    )
}
