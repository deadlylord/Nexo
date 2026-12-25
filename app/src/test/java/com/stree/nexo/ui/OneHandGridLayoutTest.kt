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
            5 to "p5"
        )
        val suggestions = listOf("p0", "s1", "s2", "s3", "p3", "s4", "s5", "s6")
        val plan = buildOneHandVerticalPlan(
            cols = 3,
            baseSlots = 6,
            pinnedBySlot = pinned,
            initialSuggestions = suggestions,
            extraFrequent = listOf("s1", "p5", "e1", "e2"),
            idOf = { it }
        )

        assertEquals(6, plan.baseCells.size)
        assertEquals("p0", plan.baseCells[0])
        assertEquals("p3", plan.baseCells[3])
        assertEquals("p5", plan.baseCells[5])
        assertEquals(plan.baseCells.size, plan.baseCells.toSet().size)
        assertTrue(plan.extraFrequentCells.none { it in plan.baseCells })
    }

    @Test
    fun extraFrequentExcludesBasePreservesOrderAlignsRowsAndCapsMaxExtraRows() {
        val extras = (1..25).map { "f$it" }
        val plan = buildOneHandVerticalPlan(
            cols = 4,
            baseSlots = 8,
            pinnedBySlot = mapOf(0 to "p0"),
            initialSuggestions = (1..7).map { "b$it" },
            extraFrequent = listOf("p0", "b2", "f1", "f1") + extras,
            idOf = { it },
            maxExtraRows = 3
        )

        assertEquals(12, plan.extraFrequentCells.size)
        assertEquals((1..12).map { "f$it" }, plan.extraFrequentCells)
        assertTrue(plan.extraFrequentCells.none { it in plan.baseCells })
        assertEquals(plan.extraFrequentCells.size, plan.extraFrequentCells.toSet().size)
    }

    @Test
    fun fewerThanColsExtrasAreRetained() {
        val plan = buildOneHandVerticalPlan(
            cols = 4,
            baseSlots = 4,
            pinnedBySlot = mapOf(0 to "p0"),
            initialSuggestions = listOf("b1", "b2", "b3"),
            extraFrequent = listOf("e1", "e2"),
            idOf = { it }
        )

        assertEquals(listOf("e1", "e2"), plan.extraFrequentCells)
    }

    @Test
    fun emptyExtraListReturnsEmptyExtras() {
        val plan = buildOneHandVerticalPlan(
            cols = 4,
            baseSlots = 4,
            pinnedBySlot = mapOf(1 to "p1"),
            initialSuggestions = listOf("b1", "b2", "b3"),
            extraFrequent = emptyList(),
            idOf = { it }
        )

        assertTrue(plan.extraFrequentCells.isEmpty())
        assertEquals(4, plan.baseCells.size)
    }
}
