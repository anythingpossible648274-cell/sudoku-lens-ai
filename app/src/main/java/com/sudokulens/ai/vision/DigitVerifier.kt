package com.sudokulens.ai.vision

import kotlin.math.abs

/**
 * Pure-Kotlin topological & geometric verifier for printed Sudoku digits (1..9).
 *
 * Specifically eliminates the most common ML Kit single-digit confusions:
 *  - 6 vs 9 (enclosed loop vertical position + top/bottom ink mass)
 *  - 5 vs 7 (bottom bar/belly width + upper-left stem + mid-left ink + center of mass)
 *  - 8 vs 6/9/3/5 (two enclosed loops vs one vs zero)
 *  - 1 vs 7 (top bar width + aspect ratio)
 *
 * Kept Android-framework-free so it is 100% unit-testable on the JVM.
 */
object DigitVerifier {

    data class Hole(
        val areaRatio: Float,
        val cx: Float, // 0..1 normalized
        val cy: Float  // 0..1 normalized
    )

    data class GlyphFeatures(
        val width: Int,
        val height: Int,
        val aspectRatio: Float,     // w / h
        val inkDensity: Float,      // foreground fraction of bbox
        val topHalfDensity: Float,
        val botHalfDensity: Float,
        val topRowWidth: Float,     // fraction of columns active in top 18%
        val botRowWidth: Float,     // fraction of columns active in bottom 18%
        val midBandDensity: Float,  // y in [0.40..0.60)
        val upperLeftInk: Float,    // y in [0.18..0.46), x in [0.00..0.38)
        val midLeftInk: Float,      // y in [0.40..0.60), x in [0.00..0.38)
        val lowerLeftInk: Float,    // y in [0.58..0.84), x in [0.00..0.38)
        val lowerRightInk: Float,   // y in [0.55..0.85), x in [0.60..1.00)
        val upperRightInk: Float,   // y in [0.15..0.45), x in [0.60..1.00)
        val comY: Float,            // center of mass Y in 0..1
        val holes: List<Hole>
    ) {
        val holeCount: Int get() = holes.size
        val hasTopHole: Boolean get() = holes.any { it.cy < 0.47f }
        val hasBottomHole: Boolean get() = holes.any { it.cy > 0.53f }
        val primaryHoleY: Float? get() = holes.maxByOrNull { it.areaRatio }?.cy
    }

    /**
     * Extracts structural & topological features from a tightly cropped binary glyph
     * where `glyph[y][x] == true` represents foreground digit ink.
     */
    fun extractFeatures(glyph: Array<BooleanArray>): GlyphFeatures? {
        val h = glyph.size
        if (h < 10) return null
        val w = glyph[0].size
        if (w < 4) return null

        var totalInk = 0
        var topHalfInk = 0
        var botHalfInk = 0
        var topHalfTotal = 0
        var botHalfTotal = 0
        var midBandInk = 0
        var midBandTotal = 0
        var upperLeftInk = 0
        var upperLeftTotal = 0
        var midLeftInk = 0
        var midLeftTotal = 0
        var lowerLeftInk = 0
        var lowerLeftTotal = 0
        var lowerRightInk = 0
        var lowerRightTotal = 0
        var upperRightInk = 0
        var upperRightTotal = 0
        var ySum = 0L

        val topBandEnd = (h * 0.18f).toInt().coerceAtLeast(1)
        val botBandStart = (h * 0.82f).toInt().coerceAtMost(h - 1)
        val topActiveCols = BooleanArray(w)
        val botActiveCols = BooleanArray(w)

        val midY = h / 2
        for (y in 0 until h) {
            val yn = (y + 0.5f) / h.toFloat()
            val row = glyph[y]
            for (x in 0 until w) {
                val xn = (x + 0.5f) / w.toFloat()
                val ink = row[x]
                if (ink) {
                    totalInk++
                    ySum += y
                    if (y < topBandEnd) topActiveCols[x] = true
                    if (y >= botBandStart) botActiveCols[x] = true
                }
                if (y < midY) {
                    topHalfTotal++
                    if (ink) topHalfInk++
                } else {
                    botHalfTotal++
                    if (ink) botHalfInk++
                }
                if (yn in 0.40f..0.60f) {
                    midBandTotal++
                    if (ink) midBandInk++
                    if (xn < 0.38f) {
                        midLeftTotal++
                        if (ink) midLeftInk++
                    }
                }
                if (yn in 0.18f..0.46f && xn < 0.38f) {
                    upperLeftTotal++
                    if (ink) upperLeftInk++
                }
                if (yn in 0.58f..0.84f && xn < 0.38f) {
                    lowerLeftTotal++
                    if (ink) lowerLeftInk++
                }
                if (yn in 0.55f..0.85f && xn >= 0.60f) {
                    lowerRightTotal++
                    if (ink) lowerRightInk++
                }
                if (yn in 0.15f..0.45f && xn >= 0.60f) {
                    upperRightTotal++
                    if (ink) upperRightInk++
                }
            }
        }

        if (totalInk < 8) return null

        val topRowWidth = topActiveCols.count { it }.toFloat() / w.toFloat()
        val botRowWidth = botActiveCols.count { it }.toFloat() / w.toFloat()
        val holes = findEnclosedHoles(glyph, w, h)

        return GlyphFeatures(
            width = w,
            height = h,
            aspectRatio = w.toFloat() / h.toFloat(),
            inkDensity = totalInk.toFloat() / (w * h).toFloat(),
            topHalfDensity = topHalfInk.toFloat() / topHalfTotal.coerceAtLeast(1),
            botHalfDensity = botHalfInk.toFloat() / botHalfTotal.coerceAtLeast(1),
            topRowWidth = topRowWidth,
            botRowWidth = botRowWidth,
            midBandDensity = midBandInk.toFloat() / midBandTotal.coerceAtLeast(1),
            upperLeftInk = upperLeftInk.toFloat() / upperLeftTotal.coerceAtLeast(1),
            midLeftInk = midLeftInk.toFloat() / midLeftTotal.coerceAtLeast(1),
            lowerLeftInk = lowerLeftInk.toFloat() / lowerLeftTotal.coerceAtLeast(1),
            lowerRightInk = lowerRightInk.toFloat() / lowerRightTotal.coerceAtLeast(1),
            upperRightInk = upperRightInk.toFloat() / upperRightTotal.coerceAtLeast(1),
            comY = (ySum.toFloat() / totalInk.toFloat()) / h.toFloat(),
            holes = holes
        )
    }

    /**
     * Verifies and corrects an OCR-predicted digit using its exact geometric features.
     * Returns the verified digit (1..9).
     */
    fun verifyDigit(ocrDigit: Int, f: GlyphFeatures?): Int {
        if (f == null || ocrDigit !in 1..9) return ocrDigit

        // 1) Strong 2-hole check -> definitely 8 (fixes 3/5/6/9 read as each other instead of 8)
        val majorHoles = f.holes.filter { it.areaRatio >= 0.022f }
        if (majorHoles.size >= 2 && f.hasTopHole && f.hasBottomHole) {
            if (ocrDigit in setOf(3, 5, 6, 9, 2)) {
                return 8
            }
        }

        // 2) Rock-solid 6 vs 9 disambiguation
        if (ocrDigit == 6 || ocrDigit == 9) {
            val holeY = f.primaryHoleY
            val isClearlyNine = (majorHoles.size == 1 && holeY != null && holeY < 0.45f) ||
                (f.hasTopHole && !f.hasBottomHole) ||
                (f.comY < 0.45f && f.topHalfDensity > f.botHalfDensity * 1.18f)

            val isClearlySix = (majorHoles.size == 1 && holeY != null && holeY > 0.55f) ||
                (f.hasBottomHole && !f.hasTopHole) ||
                (f.comY > 0.55f && f.botHalfDensity > f.topHalfDensity * 1.18f)

            if (ocrDigit == 6 && isClearlyNine && !isClearlySix) return 9
            if (ocrDigit == 9 && isClearlySix && !isClearlyNine) return 6
        }

        // 3) Strong 5 vs 7 disambiguation
        if (ocrDigit == 5) {
            val looksLikeSeven = f.botRowWidth < 0.46f &&
                f.comY < 0.45f &&
                f.upperLeftInk < 0.16f &&
                f.midLeftInk < 0.14f &&
                f.topRowWidth >= 0.58f
            if (looksLikeSeven) return 7

            // Closed-loop 5 is actually a 6 or 9!
            val strongHole = f.holes.firstOrNull { it.areaRatio >= 0.040f }
            if (strongHole != null) {
                if (strongHole.cy > 0.55f && f.botHalfDensity > f.topHalfDensity * 1.05f) return 6
                if (strongHole.cy < 0.45f && f.topHalfDensity > f.botHalfDensity * 1.05f) return 9
            }
        }

        if (ocrDigit == 7) {
            val looksLikeFive = f.upperLeftInk >= 0.22f &&
                f.botRowWidth >= 0.56f &&
                f.midBandDensity >= 0.12f &&
                f.comY >= 0.40f
            if (looksLikeFive) return 5

            // Narrow vertical 7 that's actually 1
            if (f.aspectRatio < 0.42f && f.topRowWidth < 0.52f) return 1
        }

        // 4) 1 vs 7 check (wide flat top bar + narrow bottom stem = 7)
        if (ocrDigit == 1) {
            if (f.aspectRatio >= 0.54f && f.topRowWidth >= 0.68f && f.botRowWidth <= 0.48f) {
                return 7
            }
        }

        // 5) 6/9 claimed as 8 when there is clearly only 1 loop and open opposite side
        if (ocrDigit == 8 && majorHoles.size == 1) {
            val hy = majorHoles[0].cy
            if (hy > 0.56f && f.upperRightInk < 0.12f) return 6
            if (hy < 0.44f && f.lowerLeftInk < 0.12f) return 9
        }

        return ocrDigit
    }

    /**
     * Breaks ties between candidate OCR readings (e.g. full-grid pass vs isolated cell pass)
     * by scoring each candidate against the digit's extracted glyph shape.
     */
    fun pickBest(candidates: List<Int>, f: GlyphFeatures?): Int {
        val valid = candidates.filter { it in 1..9 }.distinct()
        if (valid.isEmpty()) return 0
        if (valid.size == 1) return verifyDigit(valid[0], f)
        if (f == null) return valid[0]

        val scored = valid.maxByOrNull { scoreDigit(it, f) } ?: valid[0]
        return verifyDigit(scored, f)
    }

    /**
     * Lightweight compatibility score (higher = better fit for glyph shape).
     */
    fun scoreDigit(digit: Int, f: GlyphFeatures): Float {
        var s = 0f
        val hc = f.holes.count { it.areaRatio >= 0.022f }
        when (digit) {
            1 -> {
                s += if (f.aspectRatio < 0.50f) 3.0f else -2.0f
                s += if (hc == 0) 1.0f else -2.0f
                s += if (f.topRowWidth < 0.62f) 0.8f else -1.5f
            }
            2 -> {
                s += if (hc == 0) 1.0f else -1.5f
                s += if (f.botRowWidth > 0.68f) 2.0f else -1.0f
                s += if (f.lowerLeftInk > 0.25f) 1.2f else -0.8f
                s += if (f.upperLeftInk < 0.25f) 0.6f else -0.6f
            }
            3 -> {
                s += if (hc == 0) 1.2f else -1.5f
                s += if (f.midLeftInk < 0.18f) 1.2f else -1.2f
                s += if (f.upperRightInk > 0.25f && f.lowerRightInk > 0.25f) 1.2f else -0.5f
            }
            4 -> {
                s += if (f.midBandDensity > 0.30f) 1.2f else -0.8f
                s += if (f.botRowWidth < 0.45f) 1.5f else -0.8f
                s += if (hc <= 1) 0.8f else -1.5f
            }
            5 -> {
                s += if (hc == 0) 1.2f else -1.8f
                s += if (f.upperLeftInk > 0.20f) 2.2f else -2.0f
                s += if (f.botRowWidth > 0.55f) 2.0f else -2.2f
                s += if (f.midBandDensity > 0.20f) 1.0f else -1.0f
                s += if (f.comY in 0.45f..0.58f) 0.8f else -0.6f
            }
            6 -> {
                s += if (hc == 1 && f.hasBottomHole) 4.0f else if (hc == 1 && f.hasTopHole) -4.0f else 0f
                s += if (f.comY > 0.52f) 2.0f else -2.0f
                s += if (f.botHalfDensity > f.topHalfDensity) 1.5f else -1.5f
                s += if (f.lowerLeftInk > 0.22f) 1.2f else -1.0f
                s += if (f.upperRightInk < 0.22f) 0.8f else -0.5f
            }
            7 -> {
                s += if (hc == 0) 1.2f else -2.2f
                s += if (f.topRowWidth > 0.62f) 2.2f else -1.8f
                s += if (f.botRowWidth < 0.46f) 2.5f else -2.5f
                s += if (f.upperLeftInk < 0.18f) 1.5f else -2.0f
                s += if (f.midLeftInk < 0.16f) 1.0f else -1.5f
                s += if (f.comY < 0.44f) 1.6f else -1.4f
            }
            8 -> {
                s += if (hc >= 2) 4.0f else if (hc == 1) -0.8f else -3.0f
                s += if (abs(f.comY - 0.5f) < 0.08f) 1.0f else -0.8f
            }
            9 -> {
                s += if (hc == 1 && f.hasTopHole) 4.0f else if (hc == 1 && f.hasBottomHole) -4.0f else 0f
                s += if (f.comY < 0.48f) 2.0f else -2.0f
                s += if (f.topHalfDensity > f.botHalfDensity) 1.5f else -1.5f
                s += if (f.upperRightInk > 0.22f) 1.2f else -1.0f
                s += if (f.lowerLeftInk < 0.22f) 0.8f else -0.5f
            }
        }
        return s
    }

    /**
     * Returns geometrically plausible confusion swaps for a digit, used by
     * conflict-aware Sudoku auto-repair when an OCR board has duplicate digits.
     */
    fun getConfusionCandidates(digit: Int, f: GlyphFeatures?): List<Int> {
        val base = when (digit) {
            6 -> listOf(9, 8, 5)
            9 -> listOf(6, 8)
            5 -> listOf(7, 6, 3, 9)
            7 -> listOf(5, 1)
            8 -> listOf(6, 9, 3, 5)
            3 -> listOf(8, 5, 2)
            1 -> listOf(7)
            2 -> listOf(3, 7)
            else -> emptyList()
        }
        return if (f == null) base else base.sortedByDescending { scoreDigit(it, f) }
    }

    private fun findEnclosedHoles(glyph: Array<BooleanArray>, w: Int, h: Int): List<Hole> {
        val visited = Array(h) { BooleanArray(w) }
        val queueX = IntArray(w * h)
        val queueY = IntArray(w * h)
        var head = 0
        var tail = 0

        fun pushIfEmpty(x: Int, y: Int) {
            if (x in 0 until w && y in 0 until h && !glyph[y][x] && !visited[y][x]) {
                visited[y][x] = true
                queueX[tail] = x
                queueY[tail] = y
                tail++
            }
        }

        // Seed border background pixels
        for (x in 0 until w) {
            pushIfEmpty(x, 0)
            pushIfEmpty(x, h - 1)
        }
        for (y in 0 until h) {
            pushIfEmpty(0, y)
            pushIfEmpty(w - 1, y)
        }

        while (head < tail) {
            val x = queueX[head]
            val y = queueY[head]
            head++
            pushIfEmpty(x - 1, y)
            pushIfEmpty(x + 1, y)
            pushIfEmpty(x, y - 1)
            pushIfEmpty(x, y + 1)
        }

        // Remaining unvisited background pixels form enclosed holes
        val holes = mutableListOf<Hole>()
        val totalPixels = (w * h).toFloat()
        for (sy in 0 until h) {
            for (sx in 0 until w) {
                if (!glyph[sy][sx] && !visited[sy][sx]) {
                    head = 0
                    tail = 0
                    var sumX = 0L
                    var sumY = 0L
                    var count = 0
                    visited[sy][sx] = true
                    queueX[tail] = sx
                    queueY[tail] = sy
                    tail++
                    while (head < tail) {
                        val x = queueX[head]
                        val y = queueY[head]
                        head++
                        sumX += x
                        sumY += y
                        count++
                        pushIfEmpty(x - 1, y)
                        pushIfEmpty(x + 1, y)
                        pushIfEmpty(x, y - 1)
                        pushIfEmpty(x, y + 1)
                    }
                    val areaRatio = count.toFloat() / totalPixels
                    if (count >= 6 && areaRatio >= 0.018f) {
                        holes.add(
                            Hole(
                                areaRatio = areaRatio,
                                cx = (sumX.toFloat() / count.toFloat()) / w.toFloat(),
                                cy = (sumY.toFloat() / count.toFloat()) / h.toFloat()
                            )
                        )
                    }
                }
            }
        }
        return holes.sortedByDescending { it.areaRatio }
    }
}
