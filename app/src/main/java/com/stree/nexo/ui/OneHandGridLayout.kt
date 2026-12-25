package com.stree.nexo.ui

internal data class OneHandGridCell<T>(
    val item: T,
    val colFromThumb: Int,
    val rowFromBottom: Int,
    val baseSlot: Int?,
    val isExtra: Boolean
)

internal data class OneHandGridPlan<T>(
    val cells: List<OneHandGridCell<T>>,
    val baseCols: Int,
    val baseRows: Int,
    val extraCols: Int,
    val extraRows: Int
)

/**
 * Builds a 2D reachable grid anchored at the thumb corner (col 0, row 0).
 * Base slots match the normal visible panel; extra frequent apps populate
 * concentric rings along the top, far side, and upper-far corner with no duplicates.
 */
internal fun <T> buildOneHandGridPlan(
    baseCols: Int,
    baseRows: Int,
    pinnedBySlot: Map<Int, T>,
    initialSuggestions: List<T>,
    extraFrequent: List<T>,
    idOf: (T) -> String,
    maxExtraCols: Int = (baseCols.coerceIn(3, 6) - 1).coerceIn(2, 3),
    maxExtraRows: Int = (baseRows.coerceAtLeast(1) - 1).coerceIn(2, 5)
): OneHandGridPlan<T> {
    val cols = baseCols.coerceIn(3, 6)
    val rows = baseRows.coerceAtLeast(1)
    val safeMaxExtraCols = maxExtraCols.coerceAtLeast(0)
    val safeMaxExtraRows = maxExtraRows.coerceAtLeast(0)

    val usedIds = mutableSetOf<String>()
    val initialQueue = ArrayDeque(initialSuggestions)
    val cells = mutableListOf<OneHandGridCell<T>>()

    val baseCount = cols * rows
    for (slot in 0 until baseCount) {
        val pinnedItem = pinnedBySlot[slot]?.takeIf { idOf(it) !in usedIds }
        val item = pinnedItem ?: run {
            var candidate: T? = null
            while (initialQueue.isNotEmpty() && candidate == null) {
                val next = initialQueue.removeFirst()
                if (idOf(next) !in usedIds) {
                    candidate = next
                }
            }
            candidate
        } ?: continue
        usedIds += idOf(item)
        cells += OneHandGridCell(
            item = item,
            colFromThumb = slot % cols,
            rowFromBottom = slot / cols,
            baseSlot = slot,
            isExtra = false
        )
    }

    val extraQueue = ArrayDeque(
        extraFrequent.asSequence()
            .filter { idOf(it) !in usedIds }
            .distinctBy(idOf)
            .toList()
    )

    val maxRing = maxOf(safeMaxExtraCols, safeMaxExtraRows)
    for (d in 1..maxRing) {
        if (extraQueue.isEmpty()) break
        val topCoords = if (d <= safeMaxExtraRows) {
            (0 until cols).map { c -> c to (rows + d - 1) }
        } else {
            emptyList()
        }
        val sideCoords = if (d <= safeMaxExtraCols) {
            (0 until rows).map { r -> (cols + d - 1) to r }
        } else {
            emptyList()
        }

        val ringCoords = mutableListOf<Pair<Int, Int>>()
        val stripMax = maxOf(topCoords.size, sideCoords.size)
        for (i in 0 until stripMax) {
            topCoords.getOrNull(i)?.let(ringCoords::add)
            sideCoords.getOrNull(i)?.let(ringCoords::add)
        }

        val cornerCoords = mutableListOf<Pair<Int, Int>>()
        for (c in cols until (cols + safeMaxExtraCols)) {
            for (r in rows until (rows + safeMaxExtraRows)) {
                if (maxOf(c - cols + 1, r - rows + 1) == d) {
                    cornerCoords += c to r
                }
            }
        }
        cornerCoords.sortBy { (c, r) -> (c - cols) + (r - rows) }
        ringCoords += cornerCoords

        for ((c, r) in ringCoords) {
            if (extraQueue.isEmpty()) break
            val item = extraQueue.removeFirst()
            usedIds += idOf(item)
            cells += OneHandGridCell(
                item = item,
                colFromThumb = c,
                rowFromBottom = r,
                baseSlot = null,
                isExtra = true
            )
        }
    }

    val populatedExtraCols = (cells.maxOfOrNull { it.colFromThumb }?.minus(cols - 1) ?: 0).coerceAtLeast(0)
    val populatedExtraRows = (cells.maxOfOrNull { it.rowFromBottom }?.minus(rows - 1) ?: 0).coerceAtLeast(0)

    return OneHandGridPlan(
        cells = cells,
        baseCols = cols,
        baseRows = rows,
        extraCols = populatedExtraCols,
        extraRows = populatedExtraRows
    )
}
