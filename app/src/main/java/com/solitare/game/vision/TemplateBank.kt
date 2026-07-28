package com.solitare.game.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import com.solitare.game.game.Rank
import com.solitare.game.game.Suit
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream

/**
 * 52 face templates + BACK for OpenCV matching.
 *
 * Load order: assets/card_templates/ then filesDir/card_templates/.
 * Matching fuses full-card + top-left corner scores and a red/black suit filter
 * for higher ID accuracy on Solitaire Cash style faces.
 */
class TemplateBank(private val context: Context) {

    enum class TemplateSource { ASSET, FILE, SYNTHETIC }

    data class Template(
        val key: String,
        val rank: Rank?,
        val suit: Suit?,
        val isBack: Boolean,
        val matGray: Mat,
        val matCorner: Mat,
        /** True when suit is red (hearts/diamonds); null for back. */
        val isRed: Boolean?,
        val source: TemplateSource
    )

    /** Result of matching a card patch against all loaded templates. */
    data class PatchMatch(
        val card: RecognizedCard,
        val faceScore: Float,
        val backScore: Float,
        val bestTemplateKey: String?,
        /** Gap between best and second-best face template — higher = more confident ID. */
        val margin: Float
    )

    private val templates = mutableListOf<Template>()
    private var grayScratch: Mat? = null
    private var cornerScratch: Mat? = null

    val faceCount: Int get() = templates.count { !it.isBack }
    val hasBack: Boolean get() = templates.any { it.isBack }
    val isReady: Boolean get() = faceCount >= 52 && hasBack
    val size: Int get() = templates.size

    /** True when at least one template came from APK assets (bundled crops). */
    val usingRealAssets: Boolean
        get() = templates.any { it.source == TemplateSource.ASSET }

    val loadSummary: String
        get() {
            val assets = templates.count { it.source == TemplateSource.ASSET }
            val files = templates.count { it.source == TemplateSource.FILE }
            return "assets=$assets files=$files faces=$faceCount back=$hasBack"
        }

    fun all(): List<Template> = templates.toList()

    fun reload(): Int {
        release()
        OpenCvInitializer.ensureLoaded()
        loadFromAssets()
        loadFromFiles(overwrite = false)
        logMissingTemplates()
        if (!isReady) {
            Log.w(TAG, "Incomplete templates ($loadSummary) — generating synthetics for bootstrap")
            SyntheticTemplateFactory(context).generateAll()
            loadFromFiles(overwrite = true)
            logMissingTemplates()
        } else if (usingRealAssets) {
            Log.i(TAG, "Asset templates loaded: $loadSummary")
        }
        Log.i(TAG, "Templates ready: $loadSummary realAssets=$usingRealAssets")
        return size
    }

    fun release() {
        templates.forEach {
            it.matGray.release()
            it.matCorner.release()
        }
        templates.clear()
        grayScratch?.release()
        grayScratch = null
        cornerScratch?.release()
        cornerScratch = null
    }

    /**
     * Match a card bitmap patch with fused full-card + corner scoring.
     * Confidence combines best score with margin over second-best face match.
     */
    fun matchPatch(bitmap: Bitmap): PatchMatch {
        if (bitmap.width < 8 || bitmap.height < 8) {
            return PatchMatch(RecognizedCard.unknown(), 0f, 0f, null, 0f)
        }
        if (isMostlyFelt(bitmap)) {
            return PatchMatch(RecognizedCard.unknown(), 0f, 0f, null, 0f)
        }
        if (templates.isEmpty()) {
            return if (isPurpleBack(bitmap)) {
                PatchMatch(RecognizedCard.faceDown(0.7f), 0f, 0.7f, "HEURISTIC", 0f)
            } else {
                PatchMatch(RecognizedCard.unknown(), 0f, 0f, null, 0f)
            }
        }

        val src = Mat()
        val gray = acquireGrayScratch()
        val corner = acquireCornerScratch()
        try {
            Utils.bitmapToMat(bitmap, src)
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.resize(gray, gray, Size(TEMPLATE_W, TEMPLATE_H))
            extractCornerGray(gray, corner)
            val sampleIsRed = sampleIsRedInk(bitmap)
            return matchGray(gray, corner, sampleIsRed)
        } finally {
            src.release()
        }
    }

    /**
     * Match a peek strip (buried tableau card) using corner ROI only.
     * Full-card match is unreliable on short strips.
     */
    fun matchPeekStrip(bitmap: Bitmap): PatchMatch {
        if (bitmap.width < 8 || bitmap.height < 6) {
            return PatchMatch(RecognizedCard.unknown(), 0f, 0f, null, 0f)
        }
        if (isMostlyFelt(bitmap)) {
            return PatchMatch(RecognizedCard.unknown(), 0f, 0f, null, 0f)
        }
        if (isPurpleBack(bitmap)) {
            return PatchMatch(RecognizedCard.faceDown(0.75f), 0f, 0.75f, "BACK", 0f)
        }
        if (templates.isEmpty()) {
            return PatchMatch(RecognizedCard.unknown(), 0f, 0f, null, 0f)
        }

        val src = Mat()
        val gray = acquireGrayScratch()
        val corner = acquireCornerScratch()
        try {
            Utils.bitmapToMat(bitmap, src)
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
            // Peek strips are already corner-heavy — stretch to corner size directly.
            Imgproc.resize(gray, corner, Size(CORNER_W, CORNER_H))
            // Build a synthetic full card from the strip for back comparison.
            Imgproc.resize(gray, gray, Size(TEMPLATE_W, TEMPLATE_H))
            val sampleIsRed = sampleIsRedInk(bitmap)
            return matchGray(gray, corner, sampleIsRed, cornerWeight = 0.85f)
        } finally {
            src.release()
        }
    }

    /** Match pre-resized grayscale mats. */
    fun matchGray(
        gray: Mat,
        corner: Mat? = null,
        sampleIsRed: Boolean? = null,
        cornerWeight: Float = 0.45f
    ): PatchMatch {
        var bestFace: Template? = null
        var bestFaceScore = -1.0
        var secondFaceScore = -1.0
        var bestBack = -1.0
        val fullWeight = 1f - cornerWeight

        for (t in templates) {
            if (t.matGray.cols() > gray.cols() || t.matGray.rows() > gray.rows()) continue
            val fullResult = Mat()
            Imgproc.matchTemplate(gray, t.matGray, fullResult, Imgproc.TM_CCOEFF_NORMED)
            val fullScore = Core.minMaxLoc(fullResult).maxVal
            fullResult.release()

            val score = if (!t.isBack && corner != null &&
                corner.cols() >= t.matCorner.cols() && corner.rows() >= t.matCorner.rows()
            ) {
                val cornerResult = Mat()
                Imgproc.matchTemplate(corner, t.matCorner, cornerResult, Imgproc.TM_CCOEFF_NORMED)
                val cornerScore = Core.minMaxLoc(cornerResult).maxVal
                cornerResult.release()
                fullScore * fullWeight + cornerScore * cornerWeight
            } else {
                fullScore
            }

            // Soft color gate: penalize face templates whose suit color disagrees with sample.
            val colorAdjusted = if (
                !t.isBack && sampleIsRed != null && t.isRed != null && sampleIsRed != t.isRed
            ) {
                score * 0.72
            } else {
                score
            }

            if (t.isBack) {
                if (fullScore > bestBack) bestBack = fullScore
            } else if (colorAdjusted > bestFaceScore) {
                secondFaceScore = bestFaceScore
                bestFaceScore = colorAdjusted
                bestFace = t
            } else if (colorAdjusted > secondFaceScore) {
                secondFaceScore = colorAdjusted
            }
        }

        val back = bestBack.toFloat()
        val face = bestFaceScore.toFloat()
        val margin = if (secondFaceScore >= 0) {
            (bestFaceScore - secondFaceScore).toFloat()
        } else {
            face
        }

        // Back wins when clearly stronger than face match
        if (back >= BACK_ACCEPT && back >= face - 0.05f) {
            val conf = combinedConfidence(back, margin)
            return PatchMatch(
                RecognizedCard.faceDown(conf),
                face, back, "BACK", margin
            )
        }

        if (bestFace != null && bestFace.rank != null && bestFace.suit != null) {
            val rawFace = face.coerceIn(0f, 1f)
            val conf = combinedConfidence(rawFace, margin)
            val threshold = if (usingRealAssets) FACE_HIGH_CONF else FACE_ACCEPT
            if (rawFace >= threshold || (rawFace >= FACE_ACCEPT && margin >= MIN_MARGIN)) {
                return PatchMatch(
                    RecognizedCard.faceUp(bestFace.rank, bestFace.suit, conf),
                    rawFace, back, bestFace.key, margin
                )
            }
            // Near-miss with strong margin — still accept for playability
            if (rawFace >= FACE_NEAR && margin >= MIN_MARGIN * 1.5f) {
                return PatchMatch(
                    RecognizedCard.faceUp(bestFace.rank, bestFace.suit, conf * 0.92f),
                    rawFace, back, bestFace.key, margin
                )
            }
        }

        // Unknown face-up → treat as face-down for solver safety
        val lowConf = combinedConfidence(face.coerceAtMost(0.45f), margin)
        return PatchMatch(
            RecognizedCard.faceDown(lowConf),
            face, back, bestFace?.key, margin
        )
    }

    /** Combined confidence: raw template score weighted by separation from runner-up. */
    fun combinedConfidence(rawScore: Float, margin: Float): Float {
        val marginFactor = (margin / 0.15f).coerceIn(0f, 1f)
        return (rawScore * (0.65f + 0.35f * marginFactor)).coerceIn(0f, 1f)
    }

    fun missingTemplateKeys(): List<String> {
        val present = templates.filter { !it.isBack }.map { it.key.uppercase() }.toSet()
        val missing = expectedFaceKeys().filter { it != "BACK" && it !in present }
        if (!hasBack) return missing + "BACK"
        return missing
    }

    data class TemplateValidation(
        val valid: Boolean,
        val missingKeys: List<String>,
        val faceCount: Int,
        val hasBack: Boolean,
        val productionReady: Boolean,
        val message: String
    )

    /**
     * Verify all required templates (AH–KS + BACK) are loaded.
     * Returns false if any are missing — bot should pause until fixed.
     */
    fun validateTemplates(): Boolean = validateTemplatesDetailed().valid

    fun validateTemplatesDetailed(): TemplateValidation {
        val missing = missingTemplateKeys()
        val valid = missing.isEmpty() && faceCount >= 52 && hasBack
        val production = valid && usingRealAssets
        val msg = when {
            missing.isNotEmpty() ->
                "Missing ${missing.size} templates: ${missing.take(6).joinToString()}${if (missing.size > 6) "…" else ""}"
            !hasBack -> "Missing BACK template"
            faceCount < 52 -> "Only $faceCount/52 face templates loaded"
            !usingRealAssets ->
                "Synthetic templates only — add real crops to assets/card_templates/"
            else -> "All 52 face + BACK templates OK (assets)"
        }
        if (!valid) Log.w(TAG, "validateTemplates FAILED: $msg")
        else Log.i(TAG, "validateTemplates OK: $msg")
        return TemplateValidation(valid, missing, faceCount, hasBack, production, msg)
    }

    private fun expectedFaceKeys(): List<String> =
        Suit.entries.flatMap { suit ->
            Rank.entries.map { rank -> TemplateBank.fileKey(rank, suit) }
        } + listOf("BACK")

    private fun logMissingTemplates() {
        val missing = missingTemplateKeys()
        if (missing.isEmpty()) {
            Log.i(TAG, "All 52 face + BACK templates present ($loadSummary)")
            return
        }
        val preview = missing.take(8).joinToString(", ")
        val suffix = if (missing.size > 8) " … +${missing.size - 8} more" else ""
        Log.w(
            TAG,
            "Missing ${missing.size} templates: $preview$suffix — " +
                "add crops to assets/card_templates/ for production accuracy"
        )
    }

    private fun acquireGrayScratch(): Mat {
        val existing = grayScratch
        if (existing != null && !existing.empty()) return existing
        val mat = Mat()
        grayScratch = mat
        return mat
    }

    private fun acquireCornerScratch(): Mat {
        val existing = cornerScratch
        if (existing != null && !existing.empty()) return existing
        val mat = Mat()
        cornerScratch = mat
        return mat
    }

    private fun extractCornerGray(fullGray: Mat, outCorner: Mat) {
        val cw = (TEMPLATE_W * CORNER_FRAC_W).toInt().coerceAtLeast(12)
        val ch = (TEMPLATE_H * CORNER_FRAC_H).toInt().coerceAtLeast(16)
        val roi = fullGray.submat(0, ch.coerceAtMost(fullGray.rows()), 0, cw.coerceAtMost(fullGray.cols()))
        Imgproc.resize(roi, outCorner, Size(CORNER_W, CORNER_H))
        roi.release()
    }

    private fun loadFromAssets() {
        val names = try {
            context.assets.list(ASSET_DIR)?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        if (names.isEmpty()) {
            Log.w(TAG, "No files in assets/$ASSET_DIR — add Solitaire Cash card crops")
        }
        for (name in names) {
            if (!name.endsWith(".png", true) && !name.endsWith(".jpg", true)) continue
            try {
                context.assets.open("$ASSET_DIR/$name").use { input ->
                    val bmp = BitmapFactory.decodeStream(input) ?: return@use
                    addBitmap(name.substringBeforeLast('.'), bmp, TemplateSource.ASSET)
                    bmp.recycle()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to load asset $name: ${t.message}")
            }
        }
    }

    private fun loadFromFiles(overwrite: Boolean) {
        val dir = File(context.filesDir, FILE_DIR)
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { file ->
            if (!file.name.endsWith(".png", true)) return@forEach
            val key = file.nameWithoutExtension
            if (!overwrite && templates.any { it.key.equals(key, true) }) return@forEach
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return@forEach
            if (overwrite) {
                templates.removeAll {
                    if (it.key.equals(key, true)) {
                        it.matGray.release()
                        it.matCorner.release()
                        true
                    } else false
                }
            }
            val source = if (templates.any { it.source == TemplateSource.ASSET && it.key.equals(key, true) }) {
                TemplateSource.ASSET
            } else {
                TemplateSource.FILE
            }
            addBitmap(key, bmp, source)
            bmp.recycle()
        }
    }

    private fun addBitmap(key: String, bitmap: Bitmap, source: TemplateSource) {
        val normalized = key.trim().uppercase()
        val isBack = normalized in setOf("BACK", "CARD_BACK", "FACEDOWN")
        val (rank, suit) = if (isBack) null to null else parseKey(normalized)
        if (!isBack && (rank == null || suit == null)) {
            Log.w(TAG, "Skipping unparseable template key: $key")
            return
        }
        val mat = Mat()
        Utils.bitmapToMat(bitmap, mat)
        val gray = Mat()
        Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
        mat.release()
        Imgproc.resize(gray, gray, Size(TEMPLATE_W, TEMPLATE_H))
        val corner = Mat()
        extractCornerGray(gray, corner)
        val isRed = suit?.isRed
        templates += Template(normalized, rank, suit, isBack, gray, corner, isRed, source)
    }

    /** Sample corner ink to decide red vs black suit. Null = inconclusive. */
    private fun sampleIsRedInk(bmp: Bitmap): Boolean? {
        val w = (bmp.width * CORNER_FRAC_W).toInt().coerceIn(8, bmp.width)
        val h = (bmp.height * CORNER_FRAC_H).toInt().coerceIn(8, bmp.height)
        var redish = 0
        var blackish = 0
        var n = 0
        val step = maxOf(1, minOf(w, h) / 10)
        var y = (h * 0.05f).toInt()
        while (y < h) {
            var x = (w * 0.05f).toInt()
            while (x < w) {
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val b = c and 0xff
                // Skip near-white cream background
                if (r + g + b > 620) {
                    x += step
                    continue
                }
                n++
                val isRed = r > g + 25 && r > b + 25 && r > 90
                val isDark = r < 90 && g < 90 && b < 110 && maxOf(r, g, b) - minOf(r, g, b) < 45
                if (isRed) redish++
                if (isDark) blackish++
                x += step
            }
            y += step
        }
        if (n < 4) return null
        return when {
            redish > blackish * 1.4f && redish >= 3 -> true
            blackish > redish * 1.4f && blackish >= 3 -> false
            else -> null
        }
    }

    private fun isPurpleBack(bmp: Bitmap): Boolean {
        var p = 0
        var n = 0
        val step = maxOf(1, minOf(bmp.width, bmp.height) / 12)
        var y = bmp.height / 5
        while (y < bmp.height * 4 / 5) {
            var x = bmp.width / 5
            while (x < bmp.width * 4 / 5) {
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val b = c and 0xff
                n++
                if (b > 90 && r > 55 && b >= g) p++
                x += step
            }
            y += step
        }
        return n > 0 && p.toFloat() / n >= 0.45f
    }

    private fun isMostlyFelt(bmp: Bitmap): Boolean {
        var g = 0
        var n = 0
        val step = maxOf(1, minOf(bmp.width, bmp.height) / 10)
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 0xff
                val gr = (c shr 8) and 0xff
                val b = c and 0xff
                n++
                if (gr > r + 12 && gr > b + 8) g++
                x += step
            }
            y += step
        }
        return n > 0 && g.toFloat() / n > 0.70f
    }

    companion object {
        private const val TAG = "TemplateBank"
        const val ASSET_DIR = "card_templates"
        const val FILE_DIR = "card_templates"
        /** Higher-res grayscale templates improve rank discrimination. */
        const val TEMPLATE_W = 84.0
        const val TEMPLATE_H = 120.0
        const val CORNER_W = 36.0
        const val CORNER_H = 48.0
        const val CORNER_FRAC_W = 0.42f
        const val CORNER_FRAC_H = 0.38f

        /**
         * Face thresholds tuned for Cash screenshots vs bundled Cash-style art
         * (live NCC often lands ~0.35–0.55 — old 0.68 rejected every face).
         */
        const val FACE_HIGH_CONF = 0.36f

        /** Fallback accept for filesDir synthetics / marginal matches. */
        const val FACE_ACCEPT = 0.30f
        /** Near-miss accept when margin is strong. */
        const val FACE_NEAR = 0.25f
        const val BACK_ACCEPT = 0.45f
        const val MIN_MARGIN = 0.03f

        fun fileKey(rank: Rank, suit: Suit): String =
            "${rankFile(rank)}${suitFile(suit)}"

        fun rankFile(rank: Rank): String = when (rank) {
            Rank.ACE -> "A"
            Rank.TEN -> "10"
            Rank.JACK -> "J"
            Rank.QUEEN -> "Q"
            Rank.KING -> "K"
            else -> rank.value.toString()
        }

        fun suitFile(suit: Suit): String = when (suit) {
            Suit.HEARTS -> "H"
            Suit.DIAMONDS -> "D"
            Suit.CLUBS -> "C"
            Suit.SPADES -> "S"
        }

        fun parseKey(key: String): Pair<Rank?, Suit?> {
            val k = key.uppercase().replace("_", "")
            if (k.length < 2) return null to null
            val suit = when (k.last()) {
                'H' -> Suit.HEARTS
                'D' -> Suit.DIAMONDS
                'C' -> Suit.CLUBS
                'S' -> Suit.SPADES
                else -> return null to null
            }
            val rank = when (k.dropLast(1)) {
                "A", "1" -> Rank.ACE
                "2" -> Rank.TWO
                "3" -> Rank.THREE
                "4" -> Rank.FOUR
                "5" -> Rank.FIVE
                "6" -> Rank.SIX
                "7" -> Rank.SEVEN
                "8" -> Rank.EIGHT
                "9" -> Rank.NINE
                "10", "T" -> Rank.TEN
                "J" -> Rank.JACK
                "Q" -> Rank.QUEEN
                "K" -> Rank.KING
                else -> return null to null
            }
            return rank to suit
        }
    }
}

class SyntheticTemplateFactory(private val context: Context) {
    fun generateAll(width: Int = 210, height: Int = 300): File {
        val dir = File(context.filesDir, TemplateBank.FILE_DIR)
        if (!dir.exists()) dir.mkdirs()
        for (suit in Suit.entries) {
            for (rank in Rank.entries) {
                val key = TemplateBank.fileKey(rank, suit)
                val bmp = drawFace(width, height, rank, suit)
                FileOutputStream(File(dir, "$key.png")).use {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                bmp.recycle()
            }
        }
        val back = drawBack(width, height)
        FileOutputStream(File(dir, "BACK.png")).use {
            back.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        back.recycle()
        Log.i("SyntheticTemplateFactory", "Wrote 53 templates → ${dir.absolutePath}")
        return dir
    }

    /** Solitaire Cash–style face: cream card, side-by-side corner index, jumbo center rank. */
    private fun drawFace(w: Int, h: Int, rank: Rank, suit: Suit): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cream = Color.parseColor("#F9F7F2")
        val border = Color.parseColor("#37373A")
        val ink = if (suit.isRed) Color.parseColor("#E51C3D") else Color.parseColor("#1C1C1E")

        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cream }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = w * 0.012f
            color = border
        }
        val rf = RectF(1f, 1f, w - 1f, h - 1f)
        val radius = w * 0.105f
        c.drawRoundRect(rf, radius, radius, bg)
        c.drawRoundRect(rf, radius, radius, edge)

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
        val pad = w * 0.06f
        text.textSize = if (rank == Rank.TEN) w * 0.145f else w * 0.175f
        c.drawText(rank.label, pad, pad + text.textSize * 0.85f, text)
        val rankWidth = text.measureText(rank.label)
        text.textSize = w * 0.13f
        c.drawText(suit.symbol, pad + rankWidth + w * 0.01f, pad + text.textSize * 1.05f, text)

        // Large solid jumbo center rank (dominant Cash visual cue)
        text.textAlign = Paint.Align.CENTER
        text.color = ink
        text.textSize = if (rank == Rank.TEN) w * 0.52f else w * 0.68f
        c.drawText(rank.label, w / 2f, h * 0.62f, text)
        return bmp
    }

    private fun drawBack(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val frame = Color.parseColor("#2D2D30")
        val white = Color.parseColor("#FAFAFC")
        val purple = Color.parseColor("#6328BA")
        val deep = Color.parseColor("#481896")
        val radius = w * 0.105f

        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = frame }
        c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, framePaint)
        val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = white }
        c.drawRoundRect(RectF(w * 0.02f, h * 0.015f, w * 0.98f, h * 0.985f), radius * 0.85f, radius * 0.85f, whitePaint)
        val purplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = purple }
        c.drawRoundRect(RectF(w * 0.05f, h * 0.035f, w * 0.95f, h * 0.965f), radius * 0.7f, radius * 0.7f, purplePaint)

        val diamond = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 160, 90, 230) }
        val step = w / 12f
        var y = h * 0.08f
        while (y < h * 0.92f) {
            var x = w * 0.1f
            while (x < w * 0.9f) {
                val path = android.graphics.Path().apply {
                    moveTo(x, y - step * 0.35f)
                    lineTo(x + step * 0.35f, y)
                    lineTo(x, y + step * 0.35f)
                    lineTo(x - step * 0.35f, y)
                    close()
                }
                c.drawPath(path, diamond)
                x += step
            }
            y += step
        }

        val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = deep }
        val cx = w / 2f
        val cy = h / 2f
        val ds = w * 0.28f
        val badgePath = android.graphics.Path().apply {
            moveTo(cx, cy - ds)
            lineTo(cx + ds, cy)
            lineTo(cx, cy + ds)
            lineTo(cx - ds, cy)
            close()
        }
        c.drawPath(badgePath, badge)
        return bmp
    }
}
