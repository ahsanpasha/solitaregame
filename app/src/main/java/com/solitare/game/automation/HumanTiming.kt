package com.solitare.game.automation

import kotlin.random.Random

/**
 * Human-like timing for taps, drags, and pauses.
 * Hold / drag floors stay high enough for Solitaire Cash pickup even on Turbo.
 */
class HumanTiming(
    private val random: Random = Random.Default,
    var speedMultiplier: Float = 1f
) {

    /** Pause between completed moves (base 300–900 ms). */
    fun betweenMovesMs(): Long = scaled(randomLong(300L, 900L))

    /** Hesitation before committing a move. */
    fun thinkMs(): Long = scaled(randomLong(80L, 320L))

    /** Occasional longer micro-pause before acting. */
    fun maybeMicroPauseMs(): Long {
        return if (random.nextFloat() < 0.16f) scaled(randomLong(160L, 420L)) else 0L
    }

    /**
     * Press-and-hold before picking up a card.
     * Cash needs a firm stationary hold (~500–800ms); shorter holds never lift the card.
     */
    fun pressHoldMs(retryExtra: Int = 0): Long {
        val extra = retryExtra * randomLong(80L, 140L)
        val base = randomLong(700L, 1100L) + extra
        return scaled(base).coerceAtLeast(650L + retryExtra * 60L)
    }

    /**
     * Drag duration scaled by distance — minimum 600–900 ms range at Normal speed.
     */
    fun dragDurationForDistance(
        distancePx: Float,
        cardWidth: Float,
        retryExtra: Int = 0,
        slowdown: Float = 1f
    ): Long {
        val normalized = (distancePx / (cardWidth * 5.5f)).coerceIn(0.20f, 1.8f)
        val base = randomLong(600L, 900L)
        val distanceFactor = 0.85f + normalized * 0.55f
        val retryFactor = 1f + retryExtra * 0.12f
        val raw = (base * distanceFactor * retryFactor * slowdown).toLong()
        return durationWithJitter(scaled(raw)).coerceAtLeast(520L + retryExtra * 60L)
    }

    /** Legacy flat drag duration (kept for in-app demo animations). */
    fun dragDurationMs(): Long = scaled(randomLong(600L, 900L)).coerceAtLeast(520L)

    fun tapDurationMs(): Long = scaled(randomLong(130L, 230L))

    /** Stock draw needs a firmer press than UI chrome taps. */
    fun stockTapDurationMs(): Long = scaled(randomLong(280L, 420L)).coerceAtLeast(260L)

    fun flipDurationMs(): Long = scaled(randomLong(150L, 270L))

    /** Wait after ACTION_UP before screen re-capture (400–600 ms). */
    fun postDragVerifyWaitMs(): Long = scaled(randomLong(400L, 600L)).coerceAtLeast(380L)

    /** Brief pause mid-drag — disabled by default (cancels pickup on many Cash builds). */
    fun midDragPauseMs(): Long = scaled(randomLong(40L, 80L))

    /** Pre-drop pause before lifting finger (~120 ms). */
    fun preDropHesitationMs(): Long = scaled(randomLong(100L, 150L)).coerceAtLeast(90L)

    /** Gap between tap-source and tap-destination fallback. */
    fun tapFallbackGapMs(): Long = scaled(randomLong(180L, 320L))

    /** Small extra variance applied on top of duration (±8%). */
    fun durationWithJitter(baseMs: Long): Long {
        val jitter = 1.0 + (random.nextDouble() - 0.5) * 0.16
        return (baseMs * jitter).toLong().coerceAtLeast(minAnimMs())
    }

    /** Random offset fraction inside a card rect (±fraction of half-width/height). */
    fun tapJitterFraction(scale: Float = 1f): Pair<Float, Float> {
        val jx = (random.nextFloat() - 0.5f) * 0.42f * scale
        val jy = (random.nextFloat() - 0.5f) * 0.36f * scale
        return jx to jy
    }

    /**
     * Tight center jitter for drag pickup/drop (±5 px base, grows slightly on retry).
     */
    fun centerJitterPx(retryScale: Float = 1f): Pair<Float, Float> {
        val max = 5f * retryScale.coerceIn(1f, 2.2f)
        return (random.nextFloat() - 0.5f) * 2f * max to
            (random.nextFloat() - 0.5f) * 2f * max
    }

    /** Legacy wide rect jitter — prefer [centerJitterPx] for Solitaire Cash. */
    fun randomOffsetInRect(width: Int, height: Int, scale: Float = 1f): Pair<Float, Float> {
        val maxX = (width * 0.08f * scale).coerceAtMost(8f * scale)
        val maxY = (height * 0.08f * scale).coerceAtMost(8f * scale)
        return (random.nextFloat() - 0.5f) * 2f * maxX to
            (random.nextFloat() - 0.5f) * 2f * maxY
    }

    /** Mild curve — mostly straight; strong arcs cancel Cash pickup mid-drag. */
    fun curveStrength(): Float = 0.02f + random.nextFloat() * 0.04f

    /** Perpendicular jitter magnitude for bezier control points. */
    fun pathJitterPx(cardWidth: Float): Float = cardWidth * (0.02f + random.nextFloat() * 0.05f)

    /** Mid-drag pause rarely — often cancels Cash card pickup. */
    fun shouldMidDragPause(): Boolean = false

    private fun minAnimMs(): Long = when {
        speedMultiplier >= 2.0f -> 40L
        speedMultiplier >= 1.4f -> 55L
        else -> 70L
    }

    private fun scaled(base: Long): Long {
        val m = speedMultiplier.coerceIn(0.35f, 2.6f)
        return (base / m).toLong().coerceAtLeast(minAnimMs())
    }

    private fun randomLong(min: Long, max: Long): Long {
        if (max <= min) return min
        return min + random.nextLong(max - min + 1)
    }
}

enum class AutoPlaySpeed(
    val label: String,
    val multiplier: Float
) {
    SLOW("Slow", 0.50f),
    NORMAL("Normal", 1.0f),
    FAST("Fast", 1.65f),
    TURBO("Turbo", 2.40f)
}
