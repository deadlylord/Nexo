package com.stree.nexo.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEngineTest {

    @Test
    fun normalizeStripsAccentsAndLowercases() {
        assertEquals("configuracion rapida", SearchEngine.normalize("  Configuración Rápida  "))
        assertEquals("bateria", SearchEngine.normalize("Batería"))
    }

    @Test
    fun exactTitleBeatsPrefixAndContains() {
        val exact = SearchEngine.matchScore("Maps", "", "maps")!!
        val prefix = SearchEngine.matchScore("Maps Go", "", "maps")!!
        val contains = SearchEngine.matchScore("My Maps", "", "maps")!!
        assertTrue(exact > prefix)
        assertTrue(prefix > contains)
    }

    @Test
    fun initialsSkipStopWords() {
        val score = SearchEngine.matchScore("Banco de Colombia", "", "bc")
        assertNotNull(score)
        assertTrue(score!! >= 740)
    }

    @Test
    fun subsequenceMatchesFourOrMoreCharsOnly() {
        assertNotNull(SearchEngine.matchScore("WhatsApp", "", "wapp"))
        assertNull(SearchEngine.matchScore("WhatsApp", "", "wpp"))
    }

    @Test
    fun blankQueryReturnsNull() {
        assertNull(SearchEngine.matchScore("WhatsApp", "chat", "   "))
    }
}
