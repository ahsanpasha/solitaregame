package com.solitare.game.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.core.content.ContextCompat
import com.solitare.game.R
import com.solitare.game.game.BoardState
import com.solitare.game.game.Card
import com.solitare.game.game.Move
import com.solitare.game.game.SolitaireEngine
import kotlin.math.min
import kotlin.random.Random

/**
 * Board styled after the provided Solitaire Cash–like reference:
 * foundations left, stock right, large centered ranks, purple backs.
 */
class GameBoardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    fun interface MoveListener {
        fun onMoveRequested(move: Move)
    }

    var moveListener: MoveListener? = null
    var inputEnabled: Boolean = true

    private val engine = SolitaireEngine()
    private var board: BoardState = BoardState.empty()
    private var selection: Selection? = null

    private var cardW = 0f
    private var cardH = 0f
    private var gapX = 0f
    private var gapY = 0f
    private var faceOffset = 0f
    private var topY = 0f
    private var tabY = 0f
    private var radius = 12f

    private var animCard: Card? = null
    private var animX = 0f
    private var animY = 0f
    private var animScaleX = 1f
    private var hideSource: HideSource? = null
    private var animator: ValueAnimator? = null

    private val density = resources.displayMetrics.density

    private val feltPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slotStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }
    private val slotFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
        color = Color.argb(35, 0, 0, 0)
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(50, 0, 0, 0)
    }
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
    }
    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
    }
    private val emptyAPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.argb(70, 20, 80, 50)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        feltPaint.color = ContextCompat.getColor(context, R.color.felt_green)
        slotStroke.color = ContextCompat.getColor(context, R.color.slot_outline)
        slotFill.color = ContextCompat.getColor(context, R.color.slot_fill)
        facePaint.color = ContextCompat.getColor(context, R.color.card_face)
        backPaint.color = ContextCompat.getColor(context, R.color.card_back)
        selectedPaint.color = ContextCompat.getColor(context, R.color.gold)
        redPaint.color = ContextCompat.getColor(context, R.color.card_red)
        blackPaint.color = ContextCompat.getColor(context, R.color.card_black)
        redPaint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        blackPaint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
    }

    fun setBoard(state: BoardState, clearSelection: Boolean = true) {
        board = state
        if (clearSelection) selection = null
        invalidate()
    }

    fun animateMove(
        move: Move,
        resulting: BoardState,
        durationMs: Long = 400L,
        onEnd: (() -> Unit)? = null
    ) {
        animator?.cancel()
        val ep = resolveEndpoints(move)
        if (ep == null) {
            setBoard(resulting)
            onEnd?.invoke()
            return
        }
        val (start, end, card, hide) = ep
        val jx = (Random.nextFloat() - 0.5f) * cardW * 0.18f
        val curve = 0.2f + Random.nextFloat() * 0.22f
        val midX = (start.centerX() + end.centerX()) / 2f +
            (end.centerY() - start.centerY()) * curve * if (Random.nextBoolean()) 1f else -1f
        val midY = (start.centerY() + end.centerY()) / 2f - cardH * 0.4f

        hideSource = hide
        animCard = card
        animScaleX = 1f
        val isFlip = move is Move.DrawStock && board.stock.isNotEmpty()

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                val u = 1f - t
                animX = u * u * start.centerX() + 2 * u * t * midX + t * t * (end.centerX() + jx)
                animY = u * u * start.centerY() + 2 * u * t * midY + t * t * end.centerY()
                animScaleX = if (isFlip) {
                    kotlin.math.abs(kotlin.math.cos(Math.PI * t)).toFloat().coerceAtLeast(0.08f)
                } else 1f
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    animCard = null
                    hideSource = null
                    setBoard(resulting)
                    onEnd?.invoke()
                }

                override fun onAnimationCancel(animation: Animator) {
                    animCard = null
                    hideSource = null
                    // Always land on the resulting board so auto-play verify stays consistent
                    setBoard(resulting)
                    onEnd?.invoke()
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        gapX = w * 0.016f
        gapY = h * 0.012f
        cardW = (w - gapX * 8) / 7f
        cardH = cardW * 1.45f
        faceOffset = min(cardH * 0.22f, (h * 0.48f) / 14f)
        topY = gapY
        tabY = topY + cardH + gapY * 1.8f
        radius = cardW * 0.1f
        emptyAPaint.textSize = cardW * 0.55f
        backTextPaint.textSize = cardW * 0.18f
        feltPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            ContextCompat.getColor(context, R.color.felt_green_light),
            ContextCompat.getColor(context, R.color.felt_green_dark),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), feltPaint)
        drawFoundations(canvas)
        drawWaste(canvas)
        drawStock(canvas)
        drawTableau(canvas)
        animCard?.let { card ->
            val hw = cardW * animScaleX / 2f
            val r = RectF(animX - hw, animY - cardH / 2f, animX + hw, animY + cardH / 2f)
            if (card.faceUp && animScaleX > 0.35f) drawFace(canvas, r, card, selected = true, elev = true)
            else drawBack(canvas, r, elev = true)
        }
    }

    /** Top row: foundations in cols 0–3, waste col 5, stock col 6 (reference layout). */
    private fun drawFoundations(canvas: Canvas) {
        for (i in 0 until 4) {
            val rect = colRect(i, topY)
            val pile = board.foundations[i]
            when {
                hideSource is HideSource.Foundation &&
                    (hideSource as HideSource.Foundation).index == i -> drawEmpty(canvas, rect, "A")
                pile.isEmpty() -> drawEmpty(canvas, rect, "A")
                else -> drawFace(canvas, rect, pile.last(), selected = false)
            }
        }
    }

    private fun drawWaste(canvas: Canvas) {
        val rect = colRect(5, topY)
        if (board.waste.isEmpty() || hideSource is HideSource.Waste) {
            drawEmpty(canvas, rect, "")
        } else {
            // Single top waste card (draw-1). Avoids overlapping the stock pile.
            val selected = selection is Selection.Waste
            drawFace(canvas, rect, board.waste.last(), selected)
        }
    }

    private fun drawStock(canvas: Canvas) {
        val rect = colRect(6, topY)
        if (board.stock.isEmpty()) {
            drawEmpty(canvas, rect, "↻")
        } else if (hideSource !is HideSource.Stock) {
            drawBack(canvas, rect)
        } else {
            drawEmpty(canvas, rect, "")
        }
    }

    private fun drawTableau(canvas: Canvas) {
        for (col in 0 until 7) {
            val pile = board.tableau[col]
            val x = gapX + col * (cardW + gapX)
            if (pile.isEmpty()) {
                drawEmpty(canvas, RectF(x, tabY, x + cardW, tabY + cardH), "")
            } else {
                pile.forEachIndexed { index, card ->
                    if (hideSource is HideSource.Tableau) {
                        val h = hideSource as HideSource.Tableau
                        if (h.column == col && index >= h.fromIndex) return@forEachIndexed
                    }
                    val y = tabY + index * faceOffset
                    val rect = RectF(x, y, x + cardW, y + cardH)
                    val selected = selection is Selection.Tableau &&
                        (selection as Selection.Tableau).let { it.column == col && index >= it.cardIndex }
                    if (card.faceUp) drawFace(canvas, rect, card, selected)
                    else drawBack(canvas, rect)
                }
            }
        }
    }

    private fun drawEmpty(canvas: Canvas, rect: RectF, label: String) {
        canvas.drawRoundRect(rect, radius, radius, slotFill)
        canvas.drawRoundRect(rect, radius, radius, slotStroke)
        if (label.isNotEmpty()) {
            canvas.drawText(label, rect.centerX(), rect.centerY() + emptyAPaint.textSize * 0.35f, emptyAPaint)
        }
    }

    private fun drawBack(canvas: Canvas, rect: RectF, elev: Boolean = false) {
        drawShadow(canvas, rect, elev)
        canvas.drawRoundRect(rect, radius, radius, backPaint)
        canvas.drawRoundRect(rect, radius, radius, edgePaint)
        // Inner panel
        val inset = rect.width() * 0.1f
        val inner = RectF(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            color = Color.argb(120, 200, 180, 255)
        }
        canvas.drawRoundRect(inner, radius * 0.7f, radius * 0.7f, border)
        canvas.save()
        canvas.rotate(-28f, rect.centerX(), rect.centerY())
        canvas.drawText("Solitaire", rect.centerX(), rect.centerY() + backTextPaint.textSize / 3f, backTextPaint)
        canvas.restore()
    }

    private fun drawFace(
        canvas: Canvas,
        rect: RectF,
        card: Card,
        selected: Boolean,
        elev: Boolean = false
    ) {
        drawShadow(canvas, rect, elev || selected)
        canvas.drawRoundRect(rect, radius, radius, facePaint)
        canvas.drawRoundRect(rect, radius, radius, edgePaint)
        if (selected) canvas.drawRoundRect(rect, radius, radius, selectedPaint)

        val paint = if (card.isRed) redPaint else blackPaint
        val corner = Paint(paint).apply { textSize = rect.width() * 0.22f }
        val pad = rect.width() * 0.08f
        // Top-left rank + suit (reference style)
        canvas.drawText(card.rank.label, rect.left + pad, rect.top + corner.textSize + pad * 0.3f, corner)
        canvas.drawText(
            card.suit.symbol,
            rect.left + pad,
            rect.top + corner.textSize * 2f + pad * 0.15f,
            corner
        )
        // Top-right suit
        val right = Paint(paint).apply {
            textSize = rect.width() * 0.2f
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText(card.suit.symbol, rect.right - pad, rect.top + right.textSize + pad * 0.35f, right)

        // Large centered rank (signature look from reference)
        val big = Paint(paint).apply {
            textSize = rect.width() * 0.62f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        }
        canvas.drawText(
            card.rank.label,
            rect.centerX(),
            rect.centerY() + big.textSize * 0.35f,
            big
        )
    }

    private fun drawShadow(canvas: Canvas, rect: RectF, elev: Boolean) {
        val lift = if (elev) 5f * density else 2f * density
        canvas.drawRoundRect(
            RectF(rect.left + lift * 0.3f, rect.top + lift, rect.right + lift * 0.3f, rect.bottom + lift),
            radius, radius, shadowPaint
        )
    }

    private fun colRect(col: Int, y: Float): RectF {
        val x = gapX + col * (cardW + gapX)
        return RectF(x, y, x + cardW, y + cardH)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!inputEnabled || event.action != MotionEvent.ACTION_UP) return true
        handleTap(event.x, event.y)
        return true
    }

    private fun handleTap(x: Float, y: Float) {
        when {
            colRect(6, topY).contains(x, y) -> {
                selection = null
                moveListener?.onMoveRequested(Move.DrawStock)
            }
            hitWaste(x, y) -> onWasteTapped()
            hitFoundation(x, y) != null -> onFoundationTapped(hitFoundation(x, y)!!)
            else -> {
                val hit = hitTableau(x, y)
                if (hit != null) onTableauTapped(hit.first, hit.second)
                else {
                    selection = null
                    invalidate()
                }
            }
        }
    }

    private fun hitWaste(x: Float, y: Float): Boolean = colRect(5, topY).contains(x, y)

    private fun hitFoundation(x: Float, y: Float): Int? {
        for (i in 0 until 4) if (colRect(i, topY).contains(x, y)) return i
        return null
    }

    private fun hitTableau(x: Float, y: Float): Pair<Int, Int>? {
        for (col in 0 until 7) {
            val pile = board.tableau[col]
            val left = gapX + col * (cardW + gapX)
            val right = left + cardW
            if (x < left || x > right) continue
            if (pile.isEmpty()) {
                if (RectF(left, tabY, right, tabY + cardH).contains(x, y)) return col to -1
            } else {
                for (index in pile.indices.reversed()) {
                    val top = tabY + index * faceOffset
                    val bottom = if (index == pile.lastIndex) top + cardH else top + faceOffset
                    if (y in top..bottom) return col to index
                }
            }
        }
        return null
    }

    private fun onWasteTapped() {
        if (board.waste.isEmpty()) return
        selection = if (selection is Selection.Waste) null else Selection.Waste
        invalidate()
    }

    private fun onFoundationTapped(index: Int) {
        when (val sel = selection) {
            is Selection.Waste -> {
                val move = Move.WasteToFoundation(index)
                if (engine.isLegal(board, move)) {
                    moveListener?.onMoveRequested(move)
                    selection = null
                }
            }
            is Selection.Tableau -> {
                val move = Move.TableauToFoundation(sel.column, index)
                if (engine.isLegal(board, move)) {
                    moveListener?.onMoveRequested(move)
                    selection = null
                }
            }
            else -> if (board.foundations[index].isNotEmpty()) {
                selection = Selection.Foundation(index)
            }
        }
        invalidate()
    }

    private fun onTableauTapped(column: Int, cardIndex: Int) {
        val pile = board.tableau[column]
        if (cardIndex < 0 || pile.isEmpty()) {
            when (val sel = selection) {
                is Selection.Waste -> moveListener?.onMoveRequested(Move.WasteToTableau(column))
                is Selection.Tableau -> {
                    val count = board.tableau[sel.column].size - sel.cardIndex
                    moveListener?.onMoveRequested(
                        Move.TableauToTableau(sel.column, sel.cardIndex, column, count)
                    )
                }
                is Selection.Foundation ->
                    moveListener?.onMoveRequested(Move.FoundationToTableau(sel.index, column))
                else -> Unit
            }
            selection = null
            invalidate()
            return
        }
        if (!pile[cardIndex].faceUp) return
        when (val sel = selection) {
            null -> selection = Selection.Tableau(column, cardIndex)
            is Selection.Tableau -> {
                if (sel.column == column && sel.cardIndex == cardIndex) selection = null
                else {
                    val count = board.tableau[sel.column].size - sel.cardIndex
                    val move = Move.TableauToTableau(sel.column, sel.cardIndex, column, count)
                    if (engine.isLegal(board, move)) {
                        moveListener?.onMoveRequested(move)
                        selection = null
                    } else selection = Selection.Tableau(column, cardIndex)
                }
            }
            is Selection.Waste -> {
                val move = Move.WasteToTableau(column)
                if (engine.isLegal(board, move)) {
                    moveListener?.onMoveRequested(move)
                    selection = null
                } else selection = Selection.Tableau(column, cardIndex)
            }
            is Selection.Foundation -> {
                val move = Move.FoundationToTableau(sel.index, column)
                if (engine.isLegal(board, move)) {
                    moveListener?.onMoveRequested(move)
                    selection = null
                } else selection = Selection.Tableau(column, cardIndex)
            }
        }
        invalidate()
    }

    private data class AnimEndpoints(val from: RectF, val to: RectF, val card: Card, val hide: HideSource)

    private fun resolveEndpoints(move: Move): AnimEndpoints? {
        return when (move) {
            is Move.DrawStock -> {
                if (board.stock.isNotEmpty()) {
                    AnimEndpoints(
                        colRect(6, topY),
                        colRect(5, topY),
                        board.stock.last().copy(faceUp = true),
                        HideSource.Stock
                    )
                } else if (board.waste.isNotEmpty()) {
                    AnimEndpoints(
                        colRect(5, topY),
                        colRect(6, topY),
                        board.waste.last().copy(faceUp = false),
                        HideSource.Waste
                    )
                } else {
                    null
                }
            }

            is Move.WasteToTableau -> {
                val card = board.waste.lastOrNull() ?: return null
                AnimEndpoints(
                    colRect(5, topY),
                    tabRect(move.toColumn, board.tableau[move.toColumn].size),
                    card,
                    HideSource.Waste
                )
            }

            is Move.WasteToFoundation -> {
                val card = board.waste.lastOrNull() ?: return null
                AnimEndpoints(
                    colRect(5, topY),
                    colRect(move.toFoundation, topY),
                    card,
                    HideSource.Waste
                )
            }

            is Move.TableauToFoundation -> {
                val pile = board.tableau[move.fromColumn]
                val card = pile.lastOrNull() ?: return null
                AnimEndpoints(
                    tabRect(move.fromColumn, pile.lastIndex),
                    colRect(move.toFoundation, topY),
                    card,
                    HideSource.Tableau(move.fromColumn, pile.lastIndex)
                )
            }

            is Move.TableauToTableau -> {
                val pile = board.tableau[move.fromColumn]
                if (move.fromCardIndex !in pile.indices) return null

                AnimEndpoints(
                    tabRect(move.fromColumn, move.fromCardIndex),
                    tabRect(move.toColumn, board.tableau[move.toColumn].size),
                    pile[move.fromCardIndex],
                    HideSource.Tableau(move.fromColumn, move.fromCardIndex)
                )
            }

            is Move.FoundationToTableau -> {
                val card = board.foundations[move.fromFoundation].lastOrNull() ?: return null
                AnimEndpoints(
                    colRect(move.fromFoundation, topY),
                    tabRect(move.toColumn, board.tableau[move.toColumn].size),
                    card,
                    HideSource.Foundation(move.fromFoundation)
                )
            }
        }
    }
    private fun tabRect(column: Int, index: Int): RectF {
        val x = gapX + column * (cardW + gapX)
        val y = tabY + index.coerceAtLeast(0) * faceOffset
        return RectF(x, y, x + cardW, y + cardH)
    }

    private sealed class Selection {
        data object Waste : Selection()
        data class Tableau(val column: Int, val cardIndex: Int) : Selection()
        data class Foundation(val index: Int) : Selection()
    }

    private sealed class HideSource {
        data object Stock : HideSource()
        data object Waste : HideSource()
        data class Foundation(val index: Int) : HideSource()
        data class Tableau(val column: Int, val fromIndex: Int) : HideSource()
    }
}
