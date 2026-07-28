package com.solitare.game.solver

import com.solitare.game.game.BoardState
import com.solitare.game.game.Card
import com.solitare.game.game.Move
import com.solitare.game.game.Rank
import com.solitare.game.game.SolitaireEngine
import com.solitare.game.game.Suit

/**
 * Scored Klondike solver with loop detection, Foundation→Tableau, and limited BFS search.
 *
 * Priority (via scoring):
 *  1. Reveal hidden (face-down) cards
 *  2. Move to foundation (safe builds)
 *  3. Free tableau columns / park Kings
 *  4. Useful tableau / waste builds
 *  5. Foundation→Tableau (when it unlocks progress)
 *  6. Draw stock (last resort)
 */
class KlondikeSolver(
    private val engine: SolitaireEngine = SolitaireEngine()
) {
    private val visitedStates = mutableSetOf<String>()
    private val recentFingerprints = ArrayDeque<String>(MAX_HISTORY)
    private val recentMoves = ArrayDeque<String>(MAX_MOVE_HISTORY)
    private var drawsSinceProgress = 0
    private var stuckCounter = 0

    fun reset() {
        visitedStates.clear()
        recentFingerprints.clear()
        recentMoves.clear()
        drawsSinceProgress = 0
        stuckCounter = 0
    }

    /**
     * Best next move, or null if won / loop / deadlocked.
     */
    fun getNextMove(boardState: BoardState): Move? {
        if (boardState.isWon()) return null

        val fp = boardState.fingerprint()
        // Remapped CV boards can collide with a visited fingerprint — still allow DrawStock.
        val alreadyVisited = fp in visitedStates

        if (recentFingerprints.contains(fp) &&
            drawsSinceProgress > boardState.stock.size + boardState.waste.size + 2
        ) {
            stuckCounter++
            if (stuckCounter >= 2) return null
        }

        val candidates = scoreCandidates(boardState)
        android.util.Log.i("KlondikeSolver", "=== Candidate Moves (Count: ${candidates.size}) ===")
        candidates.forEachIndexed { index, sc ->
            android.util.Log.i("KlondikeSolver", "#${index + 1}: ${sc.move} -> score: ${sc.score}")
        }
        // #region agent log
        android.util.Log.i(
            "KlondikeSolver",
            "visited=$alreadyVisited drawsSinceProgress=$drawsSinceProgress " +
                "best=${candidates.firstOrNull()?.move}"
        )
        // #endregion

        if (candidates.isEmpty()) {
            val bfsMove = searchBestMove(boardState, BFS_MAX_DEPTH)
            android.util.Log.i("KlondikeSolver", "Greedy empty, BFS suggested: $bfsMove")
            return bfsMove
        }

        val bestProgress = candidates.firstOrNull {
            it.move !is Move.DrawStock && it.score >= 0
        } ?: candidates.firstOrNull {
            // After remap collisions, real TT can land slightly negative — still prefer
            // over endless DrawStock when the move is a card build/reveal.
            it.move !is Move.DrawStock && it.score > -80
        }
        // Remapped CV boards often collide with visited fingerprints. Still take
        // real progress (foundation / tableau) — only use visited to curb draw loops.
        if (bestProgress != null) {
            if (alreadyVisited) {
                android.util.Log.i(
                    "KlondikeSolver",
                    "visited collision — still taking progress ${bestProgress.move} score=${bestProgress.score}"
                )
            }
            commitChoice(boardState, bestProgress)
            drawsSinceProgress = 0
            stuckCounter = 0
            return bestProgress.move
        }

        // No non-negative progress move — prefer DrawStock before BFS so we don't
        // loop the same penalized TableauToTableau (score -310) after VERIFY NO_CHANGE.
        val draw = candidates.firstOrNull { it.move is Move.DrawStock }
        if (draw != null) {
            val stockCycle = boardState.stock.size + boardState.waste.size
            if (stockCycle == 0) return null
            if (drawsSinceProgress < stockCycle + 1) {
                drawsSinceProgress++
                commitChoice(boardState, draw)
                return draw.move
            }
            stuckCounter++
            if (stuckCounter >= 3) return null
        }

        val bfsMove = searchBestMove(boardState, BFS_MAX_DEPTH)
        if (bfsMove != null && bfsMove !is Move.DrawStock) {
            val bfsGreedyScore = candidates.find { movesEqual(it.move, bfsMove) }?.score
            // Skip BFS picks that greedy already scored as harmful.
            if (bfsGreedyScore == null || bfsGreedyScore >= 0) {
                stuckCounter = 0
                return bfsMove
            }
            android.util.Log.i(
                "KlondikeSolver",
                "Skip BFS ${bfsMove} (greedyScore=$bfsGreedyScore)"
            )
        }

        if (draw != null) {
            commitChoice(boardState, draw)
            return draw.move
        }

        val fallback = candidates.firstOrNull()
        if (fallback != null && !alreadyVisited) {
            commitChoice(boardState, fallback)
            return fallback.move
        }
        return bfsMove
    }

    private fun movesEqual(a: Move, b: Move): Boolean = a == b

    /** Mark a board as visited after a successful applied move (external verify). */
    fun markVisited(state: BoardState) {
        visitedStates.add(state.fingerprint())
    }

    /**
     * Limited-depth BFS to find a move that increases foundation count or reveals cards.
     */
    fun searchBestMove(start: BoardState, maxDepth: Int = BFS_MAX_DEPTH): Move? {
        data class Node(
            val state: BoardState,
            val depth: Int,
            val firstMove: Move?,
            val score: Int
        )

        val queue = ArrayDeque<Node>()
        val seen = mutableSetOf(start.fingerprint())
        queue.add(Node(start, 0, null, 0))

        var best: Node? = null

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.depth >= maxDepth) continue

            for (move in gatherCandidates(node.state)) {
                val next = engine.apply(node.state, move) ?: continue
                val fp = next.fingerprint()
                if (fp in visitedStates || fp in seen) continue
                seen.add(fp)

                val progress = progressScore(node.state, next)
                val totalScore = progress + node.score - (node.depth * 5)
                val firstMove = node.firstMove ?: move

                if (progress > 0 && (best == null || totalScore > best.score)) {
                    best = Node(next, node.depth + 1, firstMove, totalScore)
                }

                if (node.depth + 1 < maxDepth) {
                    queue.add(Node(next, node.depth + 1, firstMove, totalScore))
                }
            }
        }

        return best?.firstMove
    }

    private fun scoreCandidates(boardState: BoardState): List<ScoredMove> =
        gatherCandidates(boardState)
            .mapNotNull { move ->
                val next = engine.apply(boardState, move) ?: return@mapNotNull null
                if (next.fingerprint() in visitedStates) return@mapNotNull null
                val key = moveKey(move)
                var s = score(boardState, move, next)
                if (recentMoves.contains(key)) s -= 120
                if (recentMoves.lastOrNull() == key) s -= 80
                ScoredMove(move, next, s, key)
            }
            .filter { it.score > Int.MIN_VALUE / 4 }
            .sortedByDescending { it.score }

    private fun progressScore(before: BoardState, after: BoardState): Int {
        val foundationDelta = after.foundationCount() - before.foundationCount()
        val revealDelta = before.faceDownCount() - after.faceDownCount()
        val emptyDelta = after.tableau.count { it.isEmpty() } - before.tableau.count { it.isEmpty() }
        return foundationDelta * 100 + revealDelta * 90 + emptyDelta * 35
    }

    private fun commitChoice(before: BoardState, choice: ScoredMove) {
        visitedStates.add(before.fingerprint())
        rememberFingerprint(choice.next)
        rememberMove(choice.key)
    }

    private fun rememberFingerprint(next: BoardState) {
        val fp = next.fingerprint()
        recentFingerprints.addLast(fp)
        while (recentFingerprints.size > MAX_HISTORY) recentFingerprints.removeFirst()
    }

    private fun rememberMove(key: String) {
        recentMoves.addLast(key)
        while (recentMoves.size > MAX_MOVE_HISTORY) recentMoves.removeFirst()
    }

    private fun moveKey(move: Move): String = when (move) {
        is Move.DrawStock -> "DRAW"
        is Move.WasteToTableau -> "WT:${move.toColumn}"
        is Move.WasteToFoundation -> "WF:${move.toFoundation}"
        is Move.TableauToFoundation -> "TF:${move.fromColumn}->${move.toFoundation}"
        is Move.TableauToTableau ->
            "TT:${move.fromColumn}:${move.fromCardIndex}->${move.toColumn}:${move.count}"
        is Move.FoundationToTableau -> "FT:${move.fromFoundation}->${move.toColumn}"
    }

    private data class ScoredMove(
        val move: Move,
        val next: BoardState,
        val score: Int,
        val key: String
    )

    private fun gatherCandidates(state: BoardState): List<Move> = buildList {
        if (state.waste.isNotEmpty()) {
            val card = state.waste.last()
            if (card.faceUp) {
                val f = engine.foundationIndexFor(state, card)
                if (f >= 0) add(Move.WasteToFoundation(f))
            }
        }
        for (col in state.tableau.indices) {
            val pile = state.tableau[col]
            if (pile.isEmpty() || !pile.last().faceUp) continue
            val f = engine.foundationIndexFor(state, pile.last())
            if (f >= 0) add(Move.TableauToFoundation(col, f))
        }

        for (fromCol in state.tableau.indices) {
            val from = state.tableau[fromCol]
            val firstFaceUp = from.indexOfFirst { it.faceUp }
            if (firstFaceUp < 0) continue
            for (cardIndex in firstFaceUp until from.size) {
                val moving = from.subList(cardIndex, from.size)
                if (!engine.isValidFaceUpRun(moving)) continue
                if (!moving.first().faceUp) continue
                for (toCol in state.tableau.indices) {
                    if (toCol == fromCol) continue
                    if (engine.canPlaceOnTableau(moving.first(), state.tableau[toCol].lastOrNull())) {
                        add(
                            Move.TableauToTableau(
                                fromCol, cardIndex, toCol, moving.size
                            )
                        )
                    }
                }
            }
        }

        if (state.waste.isNotEmpty()) {
            val card = state.waste.last()
            if (card.faceUp) {
                for (col in state.tableau.indices) {
                    if (engine.canPlaceOnTableau(card, state.tableau[col].lastOrNull())) {
                        add(Move.WasteToTableau(col))
                    }
                }
            }
        }

        // Foundation → Tableau (only when foundation has 2+ cards)
        for (fi in state.foundations.indices) {
            val foundation = state.foundations[fi]
            if (foundation.size <= 1) continue
            val card = foundation.last()
            for (col in state.tableau.indices) {
                if (engine.canPlaceOnTableau(card, state.tableau[col].lastOrNull())) {
                    add(Move.FoundationToTableau(fi, col))
                }
            }
        }

        if (state.stock.isNotEmpty() || state.waste.isNotEmpty()) {
            add(Move.DrawStock)
        }
    }.distinct()

    private fun score(before: BoardState, move: Move, after: BoardState): Int {
        var s = 0

        val foundationDelta = after.foundationCount() - before.foundationCount()
        val revealDelta = before.faceDownCount() - after.faceDownCount()
        val emptyBefore = before.tableau.count { it.isEmpty() }
        val emptyAfter = after.tableau.count { it.isEmpty() }
        val emptyDelta = emptyAfter - emptyBefore

        s += revealDelta * 110
        s += foundationDelta * 95
        s += emptyDelta * 40

        when (move) {
            is Move.TableauToFoundation, is Move.WasteToFoundation -> {
                val card = when (move) {
                    is Move.TableauToFoundation -> before.tableau[move.fromColumn].last()
                    is Move.WasteToFoundation -> before.waste.last()
                    else -> return s
                }
                s += foundationSafetyBonus(before, card)
                if (revealDelta > 0) s += 25
            }
            is Move.TableauToTableau -> {
                if (revealDelta == 0 && foundationDelta == 0) {
                    s -= 45
                    if (move.count == 1) s -= 20
                }
                val moving = before.tableau[move.fromColumn][move.fromCardIndex]
                if (moving.rank == Rank.KING && before.tableau[move.toColumn].isEmpty()) {
                    s += if (revealDelta > 0) 40 else 8
                }
                if (moving.rank == Rank.KING &&
                    before.tableau[move.fromColumn].size == move.count &&
                    revealDelta == 0
                ) {
                    s -= 25
                }
            }
            is Move.WasteToTableau -> {
                s += 12
                if (before.waste.last().rank == Rank.KING && before.tableau[move.toColumn].isEmpty()) {
                    s += 22
                }
            }
            is Move.DrawStock -> {
                s -= 8
                if (before.stock.isEmpty() && before.waste.isNotEmpty()) s -= 12
            }
            is Move.FoundationToTableau -> {
                // Allow when it reveals a hidden card or creates empty column for King
                s -= 60
                if (revealDelta > 0) s += 80
                if (emptyDelta > 0) s += 50
                val moving = before.foundations[move.fromFoundation].last()
                if (moving.rank == Rank.KING) s -= 40
            }
        }

        if (recentFingerprints.contains(after.fingerprint())) {
            // Remapped CV boards often collide with recent fingerprints after draws.
            // A -220 penalty was killing real tableau builds (e.g. 8♣→9♥ scored -230
            // so the bot only DrawStock'd). Keep a light nudge for draws only.
            s -= when (move) {
                is Move.DrawStock -> 180
                else -> 25
            }
        }
        return s
    }

    private fun foundationSafetyBonus(state: BoardState, card: Card): Int {
        if (card.rank.value <= 2) return 30
        val needed = card.rank.value - 1
        if (needed < 1) return 20
        val opposite = Suit.entries.filter { it.isRed != card.isRed }
        val blockersReady = opposite.all { suit ->
            state.foundations.any { f ->
                f.lastOrNull()?.let { it.suit == suit && it.rank.value >= needed } == true
            } || needed <= 1
        }
        return if (blockersReady) 15 else -5
    }

    companion object {
        private const val MAX_HISTORY = 48
        private const val MAX_MOVE_HISTORY = 12
        const val BFS_MAX_DEPTH = 4
    }
}
