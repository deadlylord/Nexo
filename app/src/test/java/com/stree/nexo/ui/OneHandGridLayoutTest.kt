package com.stree.nexo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OneHandGridLayoutTest {

    @Test
    fun baseSlotsPreservePinnedAndFillWithoutDuplicates() {
        val pinned = mapOf(
            0 to "p0",
            3 to "p3",
            6 to "p6"
        )
        val suggestions = listOf("p0", "s1", "s2", "s3", "p3", "s4", "s5", "s6", "s7")
        val plan = buildOneHandGridPlan(
            baseCols = 3,
            baseRows = 3,
            pinnedBySlot = pinned,
            initialSuggestions = suggestions,
            extraFrequent = listOf("s1", "p6", "e1", "e2"),
            idOf = { it }
        )

        val baseCells = plan.cells.filter { !it.isExtra }
        assertEquals(9, baseCells.size)
        assertEquals("p0", baseCells.first { it.baseSlot == 0 }.item)
        assertEquals("p3", baseCells.first { it.baseSlot == 3 }.item)
        assertEquals("p6", baseCells.first { it.baseSlot == 6 }.item)
        assertEquals(baseCells.size, baseCells.map { it.item }.toSet().size)
        assertEquals(plan.cells.size, plan.cells.map { it.item }.toSet().size)
    }

    @Test
    fun extraFrequentPopulatesTopSideAndCornerWithoutDuplicates() {
        val extras = (1..40).map { "f$it" }
        val plan = buildOneHandGridPlan(
            baseCols = 4,
            baseRows = 4,
            pinnedBySlot = mapOf(0 to "p0"),
            initialSuggestions = (1..15).map { "b$it" },
            extraFrequent = listOf("p0", "b2") + extras,
            idOf = { it },
            maxExtraCols = 2,
            maxExtraRows = 2
        )

        val extraCells = plan.cells.filter { it.isExtra }
        assertTrue(extraCells.any { it.rowFromBottom >= 4 && it.colFromThumb < 4 })
        assertTrue(extraCells.any { it.colFromThumb >= 4 && it.rowFromBottom < 4 })
        assertTrue(extraCells.any { it.colFromThumb >= 4 && it.rowFromBottom >= 4 })
        assertEquals(2, plan.extraCols)
        assertEquals(2, plan.extraRows)
        assertEquals(plan.cells.size, plan.cells.map { it.item }.toSet().size)
        assertTrue(extraCells.none { it.item == "p0" || it.item == "b2" })
    }

    @Test
    fun concentricRingsInterleaveTopAndSideAndPrioritizeRingOne() {
        val extras = (1..30).map { "f$it" }
        val plan = buildOneHandGridPlan(
            baseCols = 3,
            baseRows = 3,
            pinnedBySlot = emptyMap(),
            initialSuggestions = (1..9).map { "b$it" },
            extraFrequent = extras,
            idOf = { it },
            maxExtraCols = 2,
            maxExtraRows = 2
        )

        val extraCells = plan.cells.filter { it.isExtra }
        // First two extras should interleave top (0, 3) and side (3, 0).
        assertEquals("f1", extraCells.first { it.colFromThumb == 0 && it.rowFromBottom == 3 }.item)
        assertEquals("f2", extraCells.first { it.colFromThumb == 3 && it.rowFromBottom == 0 }.item)
        // Ring 1 items must all rank strictly ahead of ring 2 items.
        val ring1MaxIndex = extraCells
            .filter { maxOf((it.colFromThumb - 2).coerceAtLeast(0), (it.rowFromBottom - 2).coerceAtLeast(0)) == 1 }
            .maxOf { extras.indexOf(it.item) }
        val ring2MinIndex = extraCells
            .filter { maxOf((it.colFromThumb - 2).coerceAtLeast(0), (it.rowFromBottom - 2).coerceAtLeast(0)) == 2 }
            .minOf { extras.indexOf(it.item) }
        assertTrue(ring1MaxIndex < ring2MinIndex)
    }

    @Test
    fun emptyExtraListReturnsZeroExtraDimensions() {
        val plan = buildOneHandGridPlan(
            baseCols = 4,
            baseRows = 3,
            pinnedBySlot = mapOf(1 to "p1"),
            initialSuggestions = listOf("a1", "a2"),
            extraFrequent = emptyList(),
            idOf = { it }
        )

        assertEquals(0, plan.extraCols)
        assertEquals(0, plan.extraRows)
        assertEquals(3, plan.cells.size)
        assertTrue(plan.cells.none { it.isExtra })
    }
}
