package com.stree.nexo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchStartupOptimizationTest {

    @Test
    fun appIconKeySeparatesPackPackageAndActivity() {
        val systemKey = buildAppIconKey(null, "com.whatsapp", "com.whatsapp.Main")
        val emptyPackKey = buildAppIconKey("", "com.whatsapp", "com.whatsapp.Main")
        val customPackKey = buildAppIconKey("com.iconpack.test", "com.whatsapp", "com.whatsapp.Main")
        val otherActivityKey = buildAppIconKey(null, "com.whatsapp", "com.whatsapp.Alt")

        assertEquals(systemKey, emptyPackKey)
        assertNotEquals(systemKey, customPackKey)
        assertNotEquals(systemKey, otherActivityKey)
    }

    @Test
    fun pairIconKeySeparatesPackAndOrder() {
        val defaultPair = buildPairIconKey(null, "com.a", "com.b")
        val reversedPair = buildPairIconKey(null, "com.b", "com.a")
        val customPair = buildPairIconKey("com.pack", "com.a", "com.b")

        assertNotEquals(defaultPair, reversedPair)
        assertNotEquals(defaultPair, customPair)
    }

    @Test
    fun cacheFreshnessRequiresFullBuildWithinWindow() {
        val now = 100_000L
        assertFalse(SearchRepository.isFreshTimestamp(0L, now, isFull = true))
        assertFalse(SearchRepository.isFreshTimestamp(now - 5_000L, now, isFull = false))
        assertTrue(SearchRepository.isFreshTimestamp(now - 59_999L, now, isFull = true))
        assertFalse(SearchRepository.isFreshTimestamp(now - 60_000L, now, isFull = true))
        assertFalse(SearchRepository.isFreshTimestamp(now + 1_000L, now, isFull = true))
    }

    @Test
    fun rankUsageIdsOrdersByPrimaryThenTieBreakerAndFiltersNonPositive() {
        val counts = mapOf(
            "a" to 5L,
            "b" to 0L,
            "c" to 5L,
            "d" to 8L,
            "e" to -1L
        )
        val recency = mapOf(
            "a" to 100L,
            "b" to 999L,
            "c" to 250L,
            "d" to 50L,
            "e" to 500L
        )

        val top2 = rankUsageIds(
            ids = counts.keys,
            limit = 2,
            primaryScore = { counts[it] ?: 0L },
            tieBreaker = { recency[it] ?: 0L }
        )
        val all = rankUsageIds(
            ids = counts.keys,
            limit = 10,
            primaryScore = { counts[it] ?: 0L },
            tieBreaker = { recency[it] ?: 0L }
        )

        assertEquals(listOf("d", "c"), top2)
        assertEquals(listOf("d", "c", "a"), all)
        assertEquals(emptyList<String>(), rankUsageIds(counts.keys, 0, { counts[it] ?: 0L }))
    }
}
