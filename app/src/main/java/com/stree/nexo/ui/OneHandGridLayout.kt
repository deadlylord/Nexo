package com.stree.nexo.ui

internal data class OneHandVerticalPlan<T>(
    val baseCells: List<T>,
    val extraFrequentCells: List<T>
)

/**
 * Builds the vertical one-hand grid plan: base slots keep pinned items in place
 * while filling open positions with initial suggestions, and extra frequent apps
 * populate aligned rows above the visible grid without duplicating any item.
 */
internal fun <T> buildOneHandVerticalPlan(
    cols: Int,
    baseSlots: Int,
    pinnedBySlot: Map<Int, T>,
    initialSuggestions: List<T>,
    extraFrequent: List<T>,
    idOf: (T) -> String,
    maxExtraRows: Int = 6
): OneHandVerticalPlan<T> {
    val safeCols = cols.coerceIn(3, 6)
    val maxPinnedEnd = (pinnedBySlot.keys.maxOrNull() ?: -1) + 1
    val rawEnd = maxOf(maxPinnedEnd, baseSlots)
    val end = if (rawEnd > 0 && rawEnd % safeCols != 0) {
        ((rawEnd + safeCols - 1) / safeCols) * safeCols
    } else rawEnd

    val usedIds = mutableSetOf<String>()
    val suggestionsQueue = ArrayDeque(initialSuggestions)
    val baseCells = mutableListOf<T>()

    for (position in 0 until end) {
        val pinnedItem = pinnedBySlot[position]?.takeIf { idOf(it) !in usedIds }
        val item = pinnedItem ?: run {
            var candidate: T? = null
            while (suggestionsQueue.isNotEmpty() && candidate == null) {
                val next = suggestionsQueue.removeFirst()
                if (idOf(next) !in usedIds) {
                    candidate = next
                }
            }
            candidate
        } ?: continue
        usedIds += idOf(item)
        baseCells += item
    }

    val maxExtras = maxExtraRows.coerceAtLeast(0) * safeCols
    val extraCandidates = extraFrequent.asSequence()
        .filter { idOf(it) !in usedIds }
        .distinctBy(idOf)
        .take(maxExtras)
        .toList()

    val extraFrequentCells = if (extraCandidates.size >= safeCols) {
        extraCandidates.take((extraCandidates.size / safeCols) * safeCols)
    } else {
        extraCandidates
    }

    return OneHandVerticalPlan(
        baseCells = baseCells,
        extraFrequentCells = extraFrequentCells
    )
}
