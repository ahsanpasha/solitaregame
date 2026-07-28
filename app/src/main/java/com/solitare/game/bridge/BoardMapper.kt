package com.solitare.game.bridge

import com.solitare.game.game.BoardState
import com.solitare.game.game.Card
import com.solitare.game.game.Rank
import com.solitare.game.game.Suit
import com.solitare.game.vision.RecognizedCard

/**
 * Maps [RecognizedBoard] → [BoardState].
 *
 * Rules:
 * - Face-up + known rank/suit → exact card (highest-confidence top wins on duplicates)
 * - Duplicate face-up identity → face-down placeholder (never invent a different playable card)
 * - Face-down / unknown → identity from [prior] when available, else placeholder
 * - Foundation top expands to Ace..top
 * - CV stock empty → empty stock (never keep a phantom prior deck)
 */
class BoardMapper {

    fun mapToBoardState(
        recognized: RecognizedBoard,
        prior: BoardState? = null
    ): BoardState {
        val used = linkedSetOf<String>()

        fun claim(card: Card): Card {
            used.add(card.id)
            return card
        }

        fun nextPlaceholder(faceUp: Boolean): Card {
            val next = fullDeck.firstOrNull { it.id !in used }
                ?: fullDeck.first().copy(faceUp = faceUp)
            // Face-up placeholders invent illegal solver moves — always hide them.
            return claim(next.copy(faceUp = false))
        }

        fun claimNew(rank: Rank, suit: Suit, faceUp: Boolean): Card {
            val probe = Card(suit, rank, faceUp = faceUp)
            if (probe.id in used) {
                // Duplicate CV read — never put a different face-up identity here.
                return nextPlaceholder(faceUp = false)
            }
            return claim(probe.copy(faceUp = faceUp))
        }

        /** Stable hidden identity for a tableau slot — same slot → same placeholder across CV frames. */
        fun stableTableauPlaceholder(col: Int, index: Int): Card {
            val base = (col * 13 + index) % fullDeck.size
            for (offset in fullDeck.indices) {
                val c = fullDeck[(base + offset) % fullDeck.size]
                if (c.id !in used) return claim(c.copy(faceUp = false))
            }
            return nextPlaceholder(faceUp = false)
        }

        fun fromPrior(card: Card?, faceUp: Boolean): Card? {
            if (card == null || card.id in used) return null
            // Never resurrect a prior face-up if we cannot verify it this frame.
            return claim(card.copy(faceUp = faceUp && card.faceUp))
        }

        val foundations = recognized.foundations.mapIndexed { fi, slot ->
            when {
                slot == null || !slot.isKnownFaceUp -> {
                    if (slot == null && prior != null) {
                        prior.foundations[fi].map { claim(it.copy(faceUp = true)) }
                    } else {
                        emptyList()
                    }
                }
                else -> {
                    val topRank = slot.rank!!
                    val suit = slot.suit!!
                    if (slot.confidence < MIN_PLAYABLE_CONF) {
                        if (prior != null && prior.foundations[fi].isNotEmpty()) {
                            prior.foundations[fi].map { claim(it.copy(faceUp = true)) }
                        } else {
                            emptyList()
                        }
                    } else {
                        (1..topRank.value).map { value ->
                            val rank = Rank.entries.first { it.value == value }
                            claimNew(rank, suit, faceUp = true)
                        }
                    }
                }
            }
        }

        val waste = buildList {
            val visible = recognized.effectiveWasteCards
            when {
                visible.isNotEmpty() -> {
                    visible.forEachIndexed { index, slot ->
                        if (slot.isKnownFaceUp && slot.confidence >= MIN_PLAYABLE_CONF) {
                            add(claimNew(slot.rank!!, slot.suit!!, faceUp = true))
                        } else if (prior != null && index < prior.waste.size) {
                            val priorCard = prior.waste[index]
                            add(fromPrior(priorCard, faceUp = false) ?: nextPlaceholder(faceUp = false))
                        } else {
                            add(nextPlaceholder(faceUp = false))
                        }
                    }
                }
                else -> { /* empty — trust CV */ }
            }
        }

        // Highest-confidence playable top wins a unique identity; losers stay face-down.
        data class TopClaim(val col: Int, val slot: RecognizedCard)
        val topClaims = recognized.tableau.mapIndexedNotNull { col, visionCol ->
            val top = visionCol.lastOrNull() ?: return@mapIndexedNotNull null
            if (top.isKnownFaceUp && top.confidence >= MIN_PLAYABLE_CONF &&
                top.rank != null && top.suit != null
            ) {
                TopClaim(col, top)
            } else null
        }.sortedByDescending { it.slot.confidence }

        val assignedTops = HashMap<Int, Card>()
        for (claim in topClaims) {
            val card = claimNew(claim.slot.rank!!, claim.slot.suit!!, faceUp = true)
            if (card.faceUp) {
                assignedTops[claim.col] = card
            }
        }

        val tableau = recognized.tableau.mapIndexed { col, visionCol ->
            val priorCol = prior?.tableau?.getOrNull(col).orEmpty()
            if (visionCol.isEmpty()) {
                emptyList()
            } else {
                visionCol.mapIndexed { index, slot ->
                    val isTop = index == visionCol.lastIndex
                    when {
                        isTop && assignedTops.containsKey(col) -> assignedTops.getValue(col)
                        isTop -> {
                            // Unknown / duplicate / low-conf top — not playable.
                            if (index < priorCol.size && !priorCol[index].faceUp) {
                                fromPrior(priorCol[index], faceUp = false)
                                    ?: stableTableauPlaceholder(col, index)
                            } else {
                                stableTableauPlaceholder(col, index)
                            }
                        }
                        index < priorCol.size -> {
                            fromPrior(priorCol[index], faceUp = false)
                                ?: stableTableauPlaceholder(col, index)
                        }
                        else -> stableTableauPlaceholder(col, index)
                    }
                }
            }
        }

        val remaining = fullDeck.filter { it.id !in used }
        val stock = when {
            !recognized.stockIsPresent -> emptyList()
            prior != null && prior.stock.isNotEmpty() -> {
                val fromPriorStock = prior.stock.mapNotNull { c ->
                    if (c.id in used) null else claim(c.copy(faceUp = false))
                }
                val still = fullDeck.filter { it.id !in used }.map { claim(it.copy(faceUp = false)) }
                fromPriorStock + still
            }
            recognized.stockEstimateCount != null && recognized.stockEstimateCount > 0 -> {
                val est = if (remaining.isEmpty()) 0 else
                    recognized.stockEstimateCount.coerceIn(1, remaining.size)
                remaining.take(est).map { claim(it.copy(faceUp = false)) } +
                    remaining.drop(est).map { claim(it.copy(faceUp = false)) }
            }
            else -> remaining.map { claim(it.copy(faceUp = false)) }
        }

        return BoardState(
            tableau = tableau,
            foundations = foundations,
            stock = stock,
            waste = waste
        )
    }

    companion object {
        /** Minimum CV confidence before a face-up identity is trusted by the solver. */
        const val MIN_PLAYABLE_CONF = 0.28f

        private val fullDeck: List<Card> = Suit.entries.flatMap { suit ->
            Rank.entries.map { rank -> Card(suit, rank, faceUp = false) }
        }
    }
}
