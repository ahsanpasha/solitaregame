package com.solitare.game.game

/**
 * Immutable Klondike board snapshot. Every legal move produces a new instance.
 */
data class BoardState(
    val tableau: List<List<Card>>,
    val foundations: List<List<Card>>,
    val stock: List<Card>,
    val waste: List<Card>
) {
    init {
        require(tableau.size == 7) { "Klondike requires 7 tableau columns" }
        require(foundations.size == 4) { "Klondike requires 4 foundations" }
    }

    fun isWon(): Boolean = foundations.sumOf { it.size } == 52

    fun foundationCount(): Int = foundations.sumOf { it.size }

    fun faceDownCount(): Int =
        tableau.sumOf { col -> col.count { !it.faceUp } } + stock.count { !it.faceUp }

    /** Stable fingerprint for cycle / deadlock detection. */
    fun fingerprint(): String = buildString(256) {
        tableau.forEachIndexed { i, col ->
            append('T').append(i).append(':')
            col.forEach { append(it.id).append(if (it.faceUp) 'U' else 'D').append(',') }
            append('|')
        }
        foundations.forEachIndexed { i, f ->
            append('F').append(i).append(':')
            f.lastOrNull()?.let { append(it.id) }
            append('|')
        }
        append("S:").append(stock.size).append("|W:")
        waste.lastOrNull()?.let { append(it.id) } ?: append('-')
        // Full waste order matters for draw cycles
        append("|WW:")
        waste.forEach { append(it.id).append(',') }
    }

    /**
     * Fingerprint of only CV-visible cards (face-up tops, foundation tops, waste, stock size).
     * Used for vision verify — hidden placeholder identities are ignored.
     */
    fun visibleFingerprint(): String = buildString(128) {
        tableau.forEachIndexed { i, col ->
            append('T').append(i).append(':')
            col.lastOrNull()?.takeIf { it.faceUp }?.let { c ->
                append(c.rank.value).append(c.suit.ordinal)
            } ?: append('-')
            append('|')
        }
        foundations.forEachIndexed { i, f ->
            append('F').append(i).append(':')
            f.lastOrNull()?.let { c ->
                append(c.rank.value).append(c.suit.ordinal)
            } ?: append('-')
            append('|')
        }
        append("S:").append(stock.size).append("|W:")
        waste.lastOrNull()?.takeIf { it.faceUp }?.let { c ->
            append(c.rank.value).append(c.suit.ordinal)
        } ?: append('-')
    }

    companion object {
        fun empty(): BoardState = BoardState(
            tableau = List(7) { emptyList() },
            foundations = List(4) { emptyList() },
            stock = emptyList(),
            waste = emptyList()
        )
    }
}
