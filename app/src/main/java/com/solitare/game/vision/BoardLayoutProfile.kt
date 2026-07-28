package com.solitare.game.vision

/**
 * Layout profile for fixed-ratio board regions.
 * [solitaireCash] targets portrait Solitaire Cash (score/timer HUD + side padding).
 */
data class BoardLayoutProfile(
    val gapXFraction: Float = 0.016f,
    val gapYFraction: Float = 0.012f,
    val cardAspect: Float = 1.45f,
    val faceOffsetFractionOfCardH: Float = 0.22f,
    val topInsetFraction: Float = 0f,
    val bottomInsetFraction: Float = 0f,
    /** Horizontal padding so 7 columns don't stretch edge-to-edge. */
    val sideInsetFraction: Float = 0f,
    /**
     * Vertical gap between foundation/stock row bottom and tableau top,
     * as a fraction of card height. Cash has a visible row gap (~half card).
     */
    val tableauGapFractionOfCardH: Float = 0.55f,
    val foundationColumns: IntArray = intArrayOf(0, 1, 2, 3),
    val wasteColumn: Int = 5,
    val stockColumn: Int = 6
) {
    companion object {
        fun demo() = BoardLayoutProfile()

        /**
         * Primary Solitaire Cash portrait layout.
         * Measured on 1080×2400 Cash: cards ~148px wide, nearly edge-to-edge,
         * foundation row ~Y=591 (24.6%), tableau tops ~Y=955.
         */
        fun solitaireCash() = BoardLayoutProfile(
            gapXFraction = 0.0051f,
            gapYFraction = 0.004f,
            topInsetFraction = 0.246f,
            bottomInsetFraction = 0.055f,
            sideInsetFraction = 0.001f,
            faceOffsetFractionOfCardH = 0.20f,
            cardAspect = 1.35f,
            tableauGapFractionOfCardH = 0.84f
        )

        /** Alternate insets for taller phones / larger HUD / ads. */
        fun solitaireCashTallHud() = BoardLayoutProfile(
            gapXFraction = 0.0051f,
            gapYFraction = 0.004f,
            topInsetFraction = 0.268f,
            bottomInsetFraction = 0.07f,
            sideInsetFraction = 0.001f,
            faceOffsetFractionOfCardH = 0.20f,
            cardAspect = 1.35f,
            tableauGapFractionOfCardH = 0.95f
        )

        /** Compact / smaller top chrome. */
        fun solitaireCashCompact() = BoardLayoutProfile(
            gapXFraction = 0.0051f,
            gapYFraction = 0.004f,
            topInsetFraction = 0.220f,
            bottomInsetFraction = 0.05f,
            sideInsetFraction = 0.001f,
            faceOffsetFractionOfCardH = 0.20f,
            cardAspect = 1.35f,
            tableauGapFractionOfCardH = 0.70f
        )

        /** Large foundation→tableau gap (common on windowed / scaled captures). */
        fun solitaireCashWideGap() = BoardLayoutProfile(
            gapXFraction = 0.0051f,
            gapYFraction = 0.004f,
            topInsetFraction = 0.246f,
            bottomInsetFraction = 0.055f,
            sideInsetFraction = 0.001f,
            faceOffsetFractionOfCardH = 0.20f,
            cardAspect = 1.35f,
            tableauGapFractionOfCardH = 1.20f
        )

        /**
         * Very tall foundation→tableau gap — rare skins / letterboxed captures.
         */
        fun solitaireCashDeepGap() = BoardLayoutProfile(
            gapXFraction = 0.0051f,
            gapYFraction = 0.004f,
            topInsetFraction = 0.246f,
            bottomInsetFraction = 0.055f,
            sideInsetFraction = 0.001f,
            faceOffsetFractionOfCardH = 0.20f,
            cardAspect = 1.35f,
            tableauGapFractionOfCardH = 1.80f
        )

        fun cashCandidates(): List<BoardLayoutProfile> = listOf(
            solitaireCash(),
            solitaireCashWideGap(),
            solitaireCashCompact(),
            solitaireCashTallHud(),
            solitaireCashDeepGap()
        )
    }
}
