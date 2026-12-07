package com.stree.nexo.search

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.stree.nexo.data.ItemType
import com.stree.nexo.data.SearchItem
import java.util.Locale

/**
 * Construye enlaces e intents directos a Telegram para bots, @usuarios, canales y contactos.
 */
object TelegramLinks {

    private val telegramPackages = listOf(
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thunderdog.challegram",
        "org.telegram.plus",
        "org.telegram.messenger.beta",
        "tw.nekomimi.nekogram",
        "nekox.messenger"
    )

    private val usernamePattern = Regex("^[A-Za-z][A-Za-z0-9_]{3,31}$")
    private val telegramHostPattern = Regex(
        "^(?:https?://)?(?:www\\.)?(?:t\\.me|telegram\\.me|telegram\\.dog)/(.+)$",
        RegexOption.IGNORE_CASE
    )
    private val reservedPaths = setOf(
        "joinchat", "addstickers", "addemoji", "addtheme", "addlist",
        "boost", "c", "s", "share", "proxy", "socks", "iv", "login"
    )

    /** Devuelve el paquete del cliente de Telegram instalado o null si no hay ninguno. */
    fun installedPackage(context: Context): String? =
        telegramPackages.firstOrNull { pkg ->
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        }

    fun isInstalled(context: Context): Boolean = installedPackage(context) != null

    /**
     * Extrae un nombre de usuario limpio (sin @) desde:
     * `@mi_bot`, `mi_bot`, `https://t.me/mi_bot?start=abc`, `telegram.me/mi_bot` o `tg://resolve?domain=mi_bot`.
     */
    fun parseUsername(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null

        if (trimmed.startsWith("tg://", ignoreCase = true)) {
            val domain = extractQueryParam(trimmed, "domain")?.trim()?.removePrefix("@") ?: return null
            return domain.takeIf { usernamePattern.matches(it) }
        }

        val hostMatch = telegramHostPattern.matchEntire(trimmed)
        if (hostMatch != null) {
            val remainder = hostMatch.groupValues[1]
            val pathPart = remainder.substringBefore('?').substringBefore('#').trim('/')
            val firstSegment = pathPart.substringBefore('/').removePrefix("@")
            if (firstSegment.lowercase(Locale.US) in reservedPaths) return null
            return firstSegment.takeIf { usernamePattern.matches(it) }
        }

        if ("://" in trimmed || "/" in trimmed) return null
        val candidate = trimmed.removePrefix("@").substringBefore('?').trim()
        return candidate.takeIf { usernamePattern.matches(it) }
    }

    /** Extrae el parámetro opcional `start` si el enlace pegado lo incluye (ej. `t.me/mi_bot?start=xyz`). */
    fun parseStartParam(raw: String): String? {
        val trimmed = raw.trim()
        if ('?' !in trimmed) return null
        return extractQueryParam(trimmed, "start")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 128 && !it.any(Char::isWhitespace) }
    }

    /** Extrae y decodifica el parámetro opcional `text` si el enlace pegado lo incluye (ej. `t.me/mi_bot?text=hola`). */
    fun parseTextParam(raw: String): String? {
        val trimmed = raw.trim()
        if ('?' !in trimmed) return null
        val encoded = extractQueryParam(trimmed, "text") ?: return null
        return runCatching {
            java.net.URLDecoder.decode(encoded, "UTF-8").trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }?.take(1024)
    }

    /** En Telegram los bots oficiales terminan en "bot" (más el bot oficial BotFather). */
    fun isBotUsername(username: String?): Boolean {
        val clean = username?.trim()?.removePrefix("@")?.lowercase(Locale.US) ?: return false
        return clean == "botfather" || (clean.length >= 4 && clean.endsWith("bot"))
    }

    /** URI interna de Nexo para guardar un atajo de bot / @usuario de Telegram con mensaje opcional. */
    fun targetForUsername(
        rawUsername: String,
        startParam: String? = null,
        draftText: String? = null
    ): String? {
        val username = parseUsername(rawUsername) ?: return null
        val resolvedStart = startParam?.trim()?.takeIf { it.isNotEmpty() } ?: parseStartParam(rawUsername)
        val resolvedText = draftText?.trim()?.takeIf { it.isNotEmpty() }?.take(1024) ?: parseTextParam(rawUsername)
        return Uri.Builder()
            .scheme("nexo-telegram")
            .authority("open")
            .appendQueryParameter("username", username)
            .apply {
                if (!resolvedStart.isNullOrBlank()) {
                    appendQueryParameter("start", resolvedStart)
                }
                if (!resolvedText.isNullOrBlank()) {
                    appendQueryParameter("text", resolvedText)
                }
            }
            .build()
            .toString()
    }

    /** Intent directo a la app de Telegram para un bot o @usuario; respaldo a t.me. */
    fun intentForUsername(
        context: Context,
        rawUsername: String,
        startParam: String? = null,
        draftText: String? = null
    ): Intent? {
        val username = parseUsername(rawUsername) ?: return null
        val resolvedStart = startParam?.trim()?.takeIf { it.isNotEmpty() } ?: parseStartParam(rawUsername)
        val resolvedText = draftText?.trim()?.takeIf { it.isNotEmpty() }?.take(1024) ?: parseTextParam(rawUsername)
        val packageName = installedPackage(context)

        return if (packageName != null) {
            val uri = Uri.parse("tg://resolve").buildUpon()
                .appendQueryParameter("domain", username)
                .apply {
                    if (!resolvedStart.isNullOrBlank()) {
                        appendQueryParameter("start", resolvedStart)
                    }
                    if (!resolvedText.isNullOrBlank()) {
                        appendQueryParameter("text", resolvedText)
                    }
                }
                .build()
            Intent(Intent.ACTION_VIEW, uri).setPackage(packageName)
        } else {
            Intent(Intent.ACTION_VIEW, webUriForUsername(username, resolvedStart, resolvedText))
        }
    }

    /** Intent directo a Telegram por número telefónico; respaldo a t.me/+numero. */
    fun intentForPhone(context: Context, rawPhone: String): Intent? {
        val digits = WhatsAppLinks.digits(context, rawPhone) ?: return null
        val packageName = installedPackage(context)

        return if (packageName != null) {
            val uri = Uri.parse("tg://resolve").buildUpon()
                .appendQueryParameter("phone", digits)
                .build()
            Intent(Intent.ACTION_VIEW, uri).setPackage(packageName)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/+$digits"))
        }
    }

    fun directChatItem(context: Context, contact: SearchItem): SearchItem? {
        val intent = intentForPhone(context, contact.phoneNumber.orEmpty()) ?: return null
        return SearchItem(
            id = "telegram:${contact.id}",
            title = "Telegram · ${contact.title}",
            subtitle = contact.phoneNumber.orEmpty(),
            type = ItemType.CUSTOM,
            intent = intent,
            phoneNumber = contact.phoneNumber,
            photoUri = contact.photoUri
        )
    }

    data class EditableTelegramTarget(
        val username: String,
        val startParam: String?,
        val draftText: String?
    )

    /** Extrae usuario, parámetro start y mensaje predeterminado de un Intent de Telegram editable. */
    fun extractEditableTarget(intent: Intent?): EditableTelegramTarget? {
        val data = intent?.data ?: return null
        val username = when {
            data.scheme.equals("tg", ignoreCase = true) ->
                data.getQueryParameter("domain")?.trim()?.takeIf { usernamePattern.matches(it) }
            else -> parseUsername(data.toString())
        } ?: return null
        val start = data.getQueryParameter("start")?.trim()?.takeIf { it.isNotEmpty() }
        val text = data.getQueryParameter("text")?.trim()?.takeIf { it.isNotEmpty() }
        return EditableTelegramTarget(username = username, startParam = start, draftText = text)
    }

    /** Convierte un Intent `tg://resolve?...` a su equivalente web `https://t.me/...` como respaldo. */
    fun fallbackWebUri(intent: Intent): Uri? {
        val data = intent.data ?: return null
        if (!data.scheme.equals("tg", ignoreCase = true)) return null
        val domain = data.getQueryParameter("domain")?.trim()?.takeIf { usernamePattern.matches(it) }
        if (domain != null) {
            val start = data.getQueryParameter("start")?.trim()?.takeIf { it.isNotEmpty() }
            val text = data.getQueryParameter("text")?.trim()?.takeIf { it.isNotEmpty() }
            return webUriForUsername(domain, start, text)
        }
        val phone = data.getQueryParameter("phone")?.filter(Char::isDigit)?.takeIf { it.length >= 7 }
        if (phone != null) {
            return Uri.parse("https://t.me/+$phone")
        }
        return null
    }

    private fun webUriForUsername(username: String, startParam: String?, draftText: String?): Uri =
        Uri.Builder()
            .scheme("https")
            .authority("t.me")
            .appendPath(username)
            .apply {
                if (!startParam.isNullOrBlank()) {
                    appendQueryParameter("start", startParam)
                }
                if (!draftText.isNullOrBlank()) {
                    appendQueryParameter("text", draftText)
                }
            }
            .build()

    private fun extractQueryParam(rawUrl: String, key: String): String? {
        val query = rawUrl.substringAfter('?', "").substringBefore('#')
        if (query.isBlank()) return null
        for (pair in query.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val paramKey = pair.substring(0, idx)
            if (paramKey.equals(key, ignoreCase = true)) {
                return pair.substring(idx + 1)
            }
        }
        return null
    }
}
