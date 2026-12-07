package com.stree.nexo.search

import com.stree.nexo.data.CustomShortcutStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramLinksTest {

    @Test
    fun parseUsername_handlesAtHandlePlainAndLinks() {
        assertEquals("BotFather", TelegramLinks.parseUsername("@BotFather"))
        assertEquals("mi_bot_ia", TelegramLinks.parseUsername("mi_bot_ia"))
        assertEquals("mi_bot", TelegramLinks.parseUsername("https://t.me/mi_bot"))
        assertEquals("mi_bot", TelegramLinks.parseUsername("http://t.me/mi_bot?start=hola123"))
        assertEquals("mi_bot", TelegramLinks.parseUsername("t.me/mi_bot/"))
        assertEquals("CanalNoticias", TelegramLinks.parseUsername("https://telegram.me/CanalNoticias"))
        assertEquals("BotFather", TelegramLinks.parseUsername("tg://resolve?domain=BotFather"))
    }

    @Test
    fun parseUsername_rejectsInvalidOrReservedInputs() {
        assertNull(TelegramLinks.parseUsername(""))
        assertNull(TelegramLinks.parseUsername("abc"))
        assertNull(TelegramLinks.parseUsername("con espacio"))
        assertNull(TelegramLinks.parseUsername("https://example.com/mi_bot"))
        assertNull(TelegramLinks.parseUsername("https://t.me/joinchat/abcdef"))
        assertNull(TelegramLinks.parseUsername("https://t.me/addstickers/pack"))
    }

    @Test
    fun parseStartParam_extractsOptionalBotStartPayload() {
        assertEquals("ref_42", TelegramLinks.parseStartParam("https://t.me/mi_bot?start=ref_42"))
        assertEquals("menu", TelegramLinks.parseStartParam("tg://resolve?domain=mi_bot&start=menu"))
        assertNull(TelegramLinks.parseStartParam("https://t.me/mi_bot"))
        assertNull(TelegramLinks.parseStartParam("@mi_bot"))
    }

    @Test
    fun isBotUsername_detectsOfficialBotSuffix() {
        assertTrue(TelegramLinks.isBotUsername("BotFather"))
        assertTrue(TelegramLinks.isBotUsername("@mi_asistente_bot"))
        assertFalse(TelegramLinks.isBotUsername("bot"))
        assertFalse(TelegramLinks.isBotUsername("@juanperez"))
    }

    @Test
    fun parseTextParam_extractsAndDecodesOptionalDraftMessage() {
        assertEquals("Hola mundo", TelegramLinks.parseTextParam("https://t.me/mi_bot?text=Hola%20mundo"))
        assertEquals("/resumen hoy", TelegramLinks.parseTextParam("tg://resolve?domain=mi_bot&text=%2Fresumen+hoy"))
        assertNull(TelegramLinks.parseTextParam("https://t.me/mi_bot"))
        assertNull(TelegramLinks.parseTextParam("@mi_bot"))
    }

    @Test
    fun customShortcutStore_acceptsTelegramInternalAndExternalSchemes() {
        assertEquals(
            "nexo-telegram://open?username=mi_bot&text=Hola",
            CustomShortcutStore.normalizeTargetUrl("nexo-telegram://open?username=mi_bot&text=Hola")
        )
        assertEquals(
            "tg://resolve?domain=mi_bot",
            CustomShortcutStore.normalizeTargetUrl("tg://resolve?domain=mi_bot")
        )
    }
}
