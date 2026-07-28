package com.solitare.game.game

/**
 * A single legal (or proposed) action on the board.
 * Coordinates are logical pile indices — the UI maps them to pixels.
 */
sealed class Move {
    /** Draw one card from stock to waste, or recycle waste into stock. */
    data object DrawStock : Move()

    /**
     * Move [count] cards starting at [fromCardIndex] from a tableau column
     * onto another tableau column.
     */
    data class TableauToTableau(
        val fromColumn: Int,
        val fromCardIndex: Int,
        val toColumn: Int,
        val count: Int
    ) : Move()

    /** Move the top waste card onto a tableau column. */
    data class WasteToTableau(val toColumn: Int) : Move()

    /** Move the top card of a tableau column onto a foundation. */
    data class TableauToFoundation(
        val fromColumn: Int,
        val toFoundation: Int
    ) : Move()

    /** Move the top waste card onto a foundation. */
    data class WasteToFoundation(val toFoundation: Int) : Move()

    /** Move the top foundation card back onto a tableau (rarely used by solver). */
    data class FoundationToTableau(
        val fromFoundation: Int,
        val toColumn: Int
    ) : Move()

    /** Short human-readable label for overlay / logs. */
    fun formatHint(): String = when (this) {
        is DrawStock -> "Draw stock"
        is WasteToTableau -> "Waste → T${toColumn + 1}"
        is WasteToFoundation -> "Waste → F${toFoundation + 1}"
        is TableauToFoundation -> "T${fromColumn + 1} → F${toFoundation + 1}"
        is TableauToTableau ->
            if (count <= 1) "T${fromColumn + 1} → T${toColumn + 1}"
            else "T${fromColumn + 1}×$count → T${toColumn + 1}"
        is FoundationToTableau -> "F${fromFoundation + 1} → T${toColumn + 1}"
    }
}
