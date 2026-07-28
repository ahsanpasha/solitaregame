package com.solitare.game.game

import kotlin.random.Random

/**
 * Pure Klondike rules engine — deal, validate, apply.
 * No Android dependencies.
 */
class SolitaireEngine(
    private val random: Random = Random.Default
) {

    fun newGame(): BoardState {
        val deck = buildList {
            for (suit in Suit.entries) {
                for (rank in Rank.entries) {
                    add(Card(suit, rank, faceUp = false))
                }
            }
        }.shuffled(random).toMutableList()

        val tableaus = MutableList(7) { mutableListOf<Card>() }
        var index = 0
        for (col in 0 until 7) {
            for (row in 0..col) {
                tableaus[col].add(deck[index++].copy(faceUp = row == col))
            }
        }
        return BoardState(
            tableau = tableaus.map { it.toList() },
            foundations = List(4) { emptyList() },
            stock = deck.drop(index).map { it.copy(faceUp = false) },
            waste = emptyList()
        )
    }

    fun apply(state: BoardState, move: Move): BoardState? = when (move) {
        is Move.DrawStock -> drawStock(state)
        is Move.TableauToTableau -> tableauToTableau(state, move)
        is Move.WasteToTableau -> wasteToTableau(state, move)
        is Move.TableauToFoundation -> tableauToFoundation(state, move)
        is Move.WasteToFoundation -> wasteToFoundation(state, move)
        is Move.FoundationToTableau -> foundationToTableau(state, move)
    }

    fun isLegal(state: BoardState, move: Move): Boolean = apply(state, move) != null

    fun canPlaceOnTableau(card: Card, targetTop: Card?): Boolean {
        if (targetTop == null) return card.rank == Rank.KING
        return targetTop.faceUp &&
            targetTop.isRed != card.isRed &&
            targetTop.rank.value == card.rank.value + 1
    }

    fun canPlaceOnFoundation(card: Card, foundation: List<Card>): Boolean {
        if (foundation.isEmpty()) return card.rank == Rank.ACE
        val top = foundation.last()
        return top.suit == card.suit && top.rank.value + 1 == card.rank.value
    }

    /** Index of the foundation that can accept [card], or -1. */
    fun foundationIndexFor(state: BoardState, card: Card): Int =
        state.foundations.indexOfFirst { canPlaceOnFoundation(card, it) }

    /**
     * True if [cards] form a legal face-up descending alternating run.
     */
    fun isValidFaceUpRun(cards: List<Card>): Boolean {
        if (cards.isEmpty() || cards.any { !it.faceUp }) return false
        for (i in 0 until cards.lastIndex) {
            val a = cards[i]
            val b = cards[i + 1]
            if (a.isRed == b.isRed) return false
            if (a.rank.value != b.rank.value + 1) return false
        }
        return true
    }

    private fun drawStock(state: BoardState): BoardState? = when {
        state.stock.isNotEmpty() -> {
            val card = state.stock.last().copy(faceUp = true)
            state.copy(stock = state.stock.dropLast(1), waste = state.waste + card)
        }
        state.waste.isNotEmpty() -> state.copy(
            stock = state.waste.asReversed().map { it.copy(faceUp = false) },
            waste = emptyList()
        )
        else -> null
    }

    private fun tableauToTableau(state: BoardState, move: Move.TableauToTableau): BoardState? {
        if (move.fromColumn == move.toColumn) return null
        if (move.fromColumn !in state.tableau.indices || move.toColumn !in state.tableau.indices) {
            return null
        }
        val from = state.tableau[move.fromColumn]
        if (move.fromCardIndex !in from.indices) return null
        if (move.count != from.size - move.fromCardIndex) return null
        val moving = from.subList(move.fromCardIndex, from.size)
        if (!isValidFaceUpRun(moving)) return null

        val target = state.tableau[move.toColumn]
        if (!canPlaceOnTableau(moving.first(), target.lastOrNull())) return null

        val newFrom = from.take(move.fromCardIndex).toMutableList()
        flipTopIfNeeded(newFrom)
        val newTableau = state.tableau.toMutableList()
        newTableau[move.fromColumn] = newFrom
        newTableau[move.toColumn] = target + moving
        return state.copy(tableau = newTableau)
    }

    private fun wasteToTableau(state: BoardState, move: Move.WasteToTableau): BoardState? {
        if (move.toColumn !in state.tableau.indices) return null
        if (state.waste.isEmpty()) return null
        val card = state.waste.last()
        val target = state.tableau[move.toColumn]
        if (!canPlaceOnTableau(card, target.lastOrNull())) return null
        val newTableau = state.tableau.toMutableList()
        newTableau[move.toColumn] = target + card
        return state.copy(waste = state.waste.dropLast(1), tableau = newTableau)
    }

    private fun tableauToFoundation(state: BoardState, move: Move.TableauToFoundation): BoardState? {
        if (move.fromColumn !in state.tableau.indices) return null
        if (move.toFoundation !in state.foundations.indices) return null
        val from = state.tableau[move.fromColumn]
        if (from.isEmpty()) return null
        val card = from.last()
        if (!card.faceUp) return null
        val foundation = state.foundations[move.toFoundation]
        if (!canPlaceOnFoundation(card, foundation)) return null

        val newFrom = from.dropLast(1).toMutableList()
        flipTopIfNeeded(newFrom)
        val newTableau = state.tableau.toMutableList()
        newTableau[move.fromColumn] = newFrom
        val newFoundations = state.foundations.toMutableList()
        newFoundations[move.toFoundation] = foundation + card
        return state.copy(tableau = newTableau, foundations = newFoundations)
    }

    private fun wasteToFoundation(state: BoardState, move: Move.WasteToFoundation): BoardState? {
        if (move.toFoundation !in state.foundations.indices) return null
        if (state.waste.isEmpty()) return null
        val card = state.waste.last()
        val foundation = state.foundations[move.toFoundation]
        if (!canPlaceOnFoundation(card, foundation)) return null
        val newFoundations = state.foundations.toMutableList()
        newFoundations[move.toFoundation] = foundation + card
        return state.copy(waste = state.waste.dropLast(1), foundations = newFoundations)
    }

    private fun foundationToTableau(state: BoardState, move: Move.FoundationToTableau): BoardState? {
        if (move.fromFoundation !in state.foundations.indices) return null
        if (move.toColumn !in state.tableau.indices) return null
        val foundation = state.foundations[move.fromFoundation]
        if (foundation.isEmpty()) return null
        val card = foundation.last()
        val target = state.tableau[move.toColumn]
        if (!canPlaceOnTableau(card, target.lastOrNull())) return null
        val newFoundations = state.foundations.toMutableList()
        newFoundations[move.fromFoundation] = foundation.dropLast(1)
        val newTableau = state.tableau.toMutableList()
        newTableau[move.toColumn] = target + card
        return state.copy(foundations = newFoundations, tableau = newTableau)
    }

    private fun flipTopIfNeeded(pile: MutableList<Card>) {
        if (pile.isNotEmpty() && !pile.last().faceUp) {
            pile[pile.lastIndex] = pile.last().flip(up = true)
        }
    }
}
