package com.stree.nexo.media

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsTest {

    @Test
    fun cleansCommonTrackAndArtistSuffixes() {
        assertEquals("Bohemian Rhapsody", cleanTrackTitle("Bohemian Rhapsody - Remastered 2011"))
        assertEquals("Blinding Lights", cleanTrackTitle("Blinding Lights (Official Music Video)"))
        assertEquals("Daft Punk", cleanArtistName("Daft Punk, Pharrell Williams"))
        assertEquals("Bad Bunny", cleanArtistName("Bad Bunny feat. Bomba Estéreo"))
    }

    @Test
    fun parsesTimestampsMultipleMarksAndOffset() {
        val lrc = """
            [offset:500]
            [00:10.50][00:20.00]Chorus line
            [00:01.200]Intro line
        """.trimIndent()

        val timed = parseLrcTimedLyrics(lrc)
        assertEquals(3, timed.size)
        assertEquals(TimedLyric(700L, "Intro line"), timed[0])
        assertEquals(TimedLyric(10_000L, "Chorus line"), timed[1])
        assertEquals(TimedLyric(19_500L, "Chorus line"), timed[2])
    }

    @Test
    fun negativeAdjustedTimeClampsToZero() {
        val lrc = """
            [offset:5000]
            [00:01.00]Early line
        """.trimIndent()

        val timed = parseLrcTimedLyrics(lrc)
        assertEquals(listOf(TimedLyric(0L, "Early line")), timed)
    }
}
