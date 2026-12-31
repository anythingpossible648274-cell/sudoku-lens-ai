package com.sudokulens.ai.vision

import android.graphics.Bitmap
import android.graphics.RectF
import com.sudokulens.ai.model.SudokuLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin multi-variant computer-vision Sudoku grid & box-layout detector.
 *
 * Automatically locates the outer grid rectangle AND detects BOTH:
 * 1) Grid size N in {4, 6, 8, 9, 10, 12, 16} via edge-coverage comb scoring
 *    (immune to digit strokes, dark/light themes, and colored neon borders).
 * 2) Sub-box orientation (e.g. 2×3 vs 3×2 on 6×6, 4×3 vs 3×4 on 12×12, 2×4 vs 4×2 on 8×8)
 *    via integrated thickness × strength contrast of major vs minor grid lines.
 */
object GridDetector {

    data class DetectedGrid(
        val bounds: RectF,
        val layout: SudokuLayout,
        val confidence: Float
    )

    data class AxisScoringResult(
        val size: Int,
        val score: Float
    )

    /** Compatibility helper returning only the detected bounding rectangle. */
    fun detectGridBounds(bitmap: Bitmap): RectF? = detectGrid(bitmap)?.bounds

    /**
     * Detects the Sudoku grid bounding box AND its exact rectangular box layout.
     */
    fun detectGrid(bitmap: Bitmap): DetectedGrid? {
        val origW = bitmap.width
        val origH = bitmap.height
        if (origW < 200 || origH < 200) return null

        val targetW = 360
        val scale = targetW.toFloat() / origW.toFloat()
        val w = targetW
        val h = (origH * scale).roundToInt().coerceAtLeast(100)

        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        small.recycle()

        val (vEdge, hEdge) = computeDirectionalEdges(pixels, w, h)

        // Step 1: Find candidate horizontal span [xLeft..xRight] using vertical line coverage
        val ySearchStart = (h * 0.08f).roundToInt()
        val ySearchEnd = (h * 0.88f).roundToInt()
        val ySearchH = (ySearchEnd - ySearchStart).coerceAtLeast(1)

        val colCov = FloatArray(w)
        for (y in ySearchStart until ySearchEnd) {
            val off = y * w
            for (x in 2 until w - 2) {
                if (vEdge[off + x] > 0f) colCov[x] += 1f
            }
        }
        for (x in colCov.indices) colCov[x] /= ySearchH.toFloat()

        val minBoardW = (w * 0.58f).roundToInt()
        val maxBoardW = (w * 0.99f).roundToInt()

        // Find strong vertical border peaks (left and right outer frame candidates)
        val colThresh = (percentile(colCov, 0.85f) * 0.55f).coerceIn(0.16f, 0.50f)
        val xPeaks = findPeaks(colCov, colThresh, minDist = 8)
        val leftCandidates = xPeaks.filter { it < w * 0.42f }.ifEmpty {
            listOf((w * 0.04f).roundToInt())
        }.take(6)
        val rightCandidates = xPeaks.filter { it > w * 0.58f }.reversed().ifEmpty {
            listOf((w * 0.96f).roundToInt())
        }.take(6)

        // Try top candidate horizontal spans and find the matching vertical span + grid size N
        var bestRect: IntArray? = null // [xL, yT, xR, yB]
        var bestSize = 9
        var bestScore = -1f

        val checkedSpans = mutableListOf<Pair<Int, Int>>()
        for (xl in leftCandidates) {
            for (xr in rightCandidates) {
                val bw = xr - xl
                if (bw in minBoardW..maxBoardW) {
                    checkedSpans.add(xl to xr)
                }
            }
        }
        if (checkedSpans.isEmpty()) {
            checkedSpans.add((w * 0.04f).roundToInt() to (w * 0.96f).roundToInt())
        }

        // Evaluate the top spans by peak outer border strength first (fast & deterministic)
        val topSpans = checkedSpans
            .sortedByDescending { (xl, xr) -> colCov[xl] + colCov[xr] }
            .take(8)

        for ((xl, xr) in topSpans) {
            val bw = xr - xl
            val rowCov = FloatArray(h)
            val spanW = (xr - xl + 1).coerceAtLeast(1).toFloat()
            for (y in 2 until h - 2) {
                val off = y * w
                var cnt = 0f
                for (x in xl..xr) {
                    if (hEdge[off + x] > 0f) cnt += 1f
                }
                rowCov[y] = cnt / spanW
            }

            // Find strong horizontal outer borders
            val rowThresh = (percentile(rowCov, 0.85f) * 0.55f).coerceIn(0.28f, 0.60f)
            val yPeaks = findPeaks(rowCov, rowThresh, minDist = 8)
                .filter { it in (h * 0.04f).roundToInt()..(h * 0.96f).roundToInt() }

            // Build candidate vertical spans from peak pairs with reasonable aspect ratio
            val yPairs = mutableListOf<Pair<Int, Int>>()
            for (i in yPeaks.indices) {
                for (j in i + 1 until yPeaks.size) {
                    val yt = yPeaks[i]
                    val yb = yPeaks[j]
                    val bh = yb - yt
                    val aspect = bw.toFloat() / bh.toFloat()
                    if (bh >= w * 0.48f && aspect in 0.72f..1.38f) {
                        yPairs.add(yt to yb)
                    }
                }
            }

            // Fallback sliding square window if peak pairs missed
            if (yPairs.isEmpty()) {
                val stepY = 4
                var y = (h * 0.05f).roundToInt()
                val maxY = h - bw - 4
                while (y <= maxY) {
                    yPairs.add(y to (y + bw))
                    y += stepY
                }
            }

            // Narrow down using rowCov coverage strictly inside [xl..xr] AND colCov strictly inside [yt..yb]
            // Prioritize peak pairs with strongest outer borders
            val topYPairs = yPairs
                .sortedByDescending { (yt, yb) ->
                    rowCov[yt] + rowCov[yb] - abs((yb - yt) - bw).toFloat() / bw.toFloat() * 0.4f
                }
                .take(18)

            for ((yt, yb) in topYPairs) {
                val localVCov = computeAxisCoverage(vEdge, w, h, yt, yb, isVertical = true)
                val (n, score) = findBestGridSize(rowCov, localVCov, xl, xr, yt, yb)
                if (score > bestScore) {
                    bestScore = score
                    bestSize = n
                    bestRect = intArrayOf(xl, yt, xr, yb)
                }
            }
        }

        val rect = bestRect ?: return null
        if (bestScore < 1.8f) return null

        var xl = rect[0]
        var yt = rect[1]
        var xr = rect[2]
        var yb = rect[3]

        // Step 2: Refine outer border snaps strictly inside the winning box
        val refVCov = computeAxisCoverage(vEdge, w, h, yt, yb, isVertical = true)
        val refHCov = computeAxisCoverage(hEdge, w, h, xl, xr, isVertical = false)
        val snapX = ((xr - xl) * 0.025f).roundToInt().coerceIn(3, 8)
        val snapY = ((yb - yt) * 0.025f).roundToInt().coerceIn(3, 8)
        xl = snapPeak(refVCov, xl, snapX)
        xr = snapPeak(refVCov, xr, snapX)
        yt = snapPeak(refHCov, yt, snapY)
        yb = snapPeak(refHCov, yb, snapY)

        // Final sanity checks
        val finalW = (xr - xl).toFloat()
        val finalH = (yb - yt).toFloat()
        if (finalW < w * 0.50f || finalH < w * 0.45f) return null
        val aspect = finalW / finalH
        if (aspect < 0.72f || aspect > 1.38f) return null

        // Step 3: Detect exact box orientation (e.g. 2×3 vs 3×2, 4×3 vs 3×4, 2×4 vs 4×2)
        val refVEng = computeAxisEnergy(vEdge, w, h, yt, yb, isVertical = true)
        val refHEng = computeAxisEnergy(hEdge, w, h, xl, xr, isVertical = false)
        val layout = detectBoxLayout(refHEng, refVEng, refHCov, refVCov, xl, xr, yt, yb, bestSize)

        val invScale = 1f / scale
        val bounds = RectF(
            (xl * invScale).coerceIn(0f, origW.toFloat()),
            (yt * invScale).coerceIn(0f, origH.toFloat()),
            (xr * invScale).coerceIn(0f, origW.toFloat()),
            (yb * invScale).coerceIn(0f, origH.toFloat())
        )
        return DetectedGrid(bounds = bounds, layout = layout, confidence = bestScore)
    }

    /**
     * Detects the best SudokuLayout (both grid size N and boxRows × boxCols orientation)
     * strictly inside user-provided [bounds] (e.g. after manual Align).
     */
    fun detectLayoutInBounds(bitmap: Bitmap, bounds: RectF): SudokuLayout {
        val origW = bitmap.width
        val origH = bitmap.height
        val l = bounds.left.roundToInt().coerceIn(0, origW - 20)
        val t = bounds.top.roundToInt().coerceIn(0, origH - 20)
        val r = bounds.right.roundToInt().coerceIn(l + 20, origW)
        val b = bounds.bottom.roundToInt().coerceIn(t + 20, origH)
        val cropW = r - l
        val cropH = b - t

        val targetW = 320
        val scale = targetW.toFloat() / cropW.toFloat()
        val w = targetW
        val h = (cropH * scale).roundToInt().coerceIn(80, 640)

        val crop = Bitmap.createBitmap(bitmap, l, t, cropW, cropH)
        val small = Bitmap.createScaledBitmap(crop, w, h, true)
        if (crop !== bitmap) crop.recycle()
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        small.recycle()

        val (vEdge, hEdge) = computeDirectionalEdges(pixels, w, h)
        val vCov = computeAxisCoverage(vEdge, w, h, 2, h - 3, isVertical = true)
        val hCov = computeAxisCoverage(hEdge, w, h, 2, w - 3, isVertical = false)

        val (bestSize, _) = findBestGridSize(hCov, vCov, 1, w - 2, 1, h - 2)
        val vEng = computeAxisEnergy(vEdge, w, h, 2, h - 3, isVertical = true)
        val hEng = computeAxisEnergy(hEdge, w, h, 2, w - 3, isVertical = false)
        return detectBoxLayout(hEng, vEng, hCov, vCov, 1, w - 2, 1, h - 2, bestSize)
    }

    /**
     * Pure-Kotlin grid size detector over 1D horizontal and vertical coverage arrays.
     * Tests all supported sizes {4, 6, 8, 9, 10, 12, 16}.
     */
    fun findBestGridSize(
        hCov: FloatArray,
        vCov: FloatArray,
        xLeft: Int,
        xRight: Int,
        yTop: Int,
        yBottom: Int
    ): AxisScoringResult {
        var bestSize = 9
        var bestScore = -Float.MAX_VALUE
        for (n in SudokuLayout.SUPPORTED_SIZES) {
            val hScore = scoreAxisCoverage(hCov, yTop, yBottom, n)
            val vScore = scoreAxisCoverage(vCov, xLeft, xRight, n)
            // Require both axes to agree reasonably (penalize one-sided aliasing)
            val score = 0.5f * (hScore + vScore) - 0.15f * abs(hScore - vScore)
            if (score > bestScore) {
                bestScore = score
                bestSize = n
            }
        }
        return AxisScoringResult(bestSize, bestScore)
    }

    /**
     * Pure-Kotlin coverage comb scorer for a single axis (1D fraction of edge pixels per row/col).
     *
     * True grid lines span 60%–100% of the board continuously, while digit strokes cover <20%.
     * Measuring interior lines 1..n-1 with a tight ±2px peak radius cleanly separates
     * 4×4, 6×6, 8×8, 9×9, 10×10, 12×12, and 16×16 with 3×+ separation margin.
     */
    fun scoreAxisCoverage(cov: FloatArray, start: Int, end: Int, n: Int): Float {
        if (n < 2 || start < 0 || end >= cov.size || end - start < n * 8) return -10f
        val span = (end - start).toFloat()
        val step = span / n.toFloat()
        val rad = if (step >= 24f) 2 else 1

        val interior = FloatArray(n - 1)
        var intSum = 0f
        for (i in 1 until n) {
            val v = lineMax(cov, start + i * step, rad)
            interior[i - 1] = v
            intSum += v
        }

        val gapMargin = maxOf(2.5f, step * 0.18f)
        var midSum = 0f
        var unexplainedLines = 0
        val intMean = intSum / interior.size.toFloat()
        val unexplainedThresh = maxOf(0.55f, intMean * 0.70f)
        for (i in 0 until n) {
            val lo = (start + i * step + gapMargin).roundToInt().coerceIn(0, cov.lastIndex)
            val hi = (start + (i + 1) * step - gapMargin).roundToInt().coerceIn(lo, cov.lastIndex)
            var s = 0f
            var cnt = 0
            var cellMax = 0f
            for (p in lo..hi) {
                val v = cov[p]
                s += v
                if (v > cellMax) cellMax = v
                cnt++
            }
            midSum += if (cnt > 0) s / cnt else 0f
            // Sub-harmonic divisor (e.g. N=4 on an 8x8 board, N=6 on a 12x12 board) leaves
            // a real continuous grid line running right through the middle of every cell!
            if (cellMax >= unexplainedThresh) unexplainedLines++
        }
        val midMean = midSum / n.toFloat()
        val unexplainedRatio = unexplainedLines.toFloat() / n.toFloat()

        val sorted = interior.copyOf().also { it.sort() }
        val q25 = sorted[(sorted.size * 0.25f).toInt().coerceIn(0, sorted.lastIndex)]
        val med = sorted[sorted.size / 2]

        val hitThresh = maxOf(0.28f, midMean * 1.9f)
        var hits = 0
        for (v in interior) {
            if (v >= hitThresh) hits++
        }
        val hitRatio = hits.toFloat() / interior.size.toFloat()

        return hitRatio * 3.0f + q25 * 2.0f + med * 1.2f + (intMean - midMean * 1.4f) * 1.8f - unexplainedRatio * 4.5f
    }

    /**
     * Pure-Kotlin box orientation detector (e.g. 2×3 vs 3×2 on 6×6, 4×3 vs 3×4 on 12×12).
     *
     * Integrates line energy across each interior grid line (±rad) so BOTH thicker lines
     * AND brighter/higher-contrast box boundaries score strongly above thin cell dividers.
     */
    fun detectBoxLayout(
        hEng: FloatArray,
        vEng: FloatArray,
        hCov: FloatArray,
        vCov: FloatArray,
        xLeft: Int,
        xRight: Int,
        yTop: Int,
        yBottom: Int,
        size: Int
    ): SudokuLayout {
        val candidates = SudokuLayout.forSize(size)
        if (candidates.size <= 1) {
            return candidates.firstOrNull() ?: SudokuLayout.defaultForSize(size)
        }

        var bestLayout = SudokuLayout.defaultForSize(size)
        var bestScore = -Float.MAX_VALUE
        for (layout in candidates) {
            // Thick horizontal lines occur every `boxRows` rows; thick vertical lines every `boxCols` cols.
            val hEnergyContrast = axisBoxContrast(hEng, yTop, yBottom, size, layout.boxRows, useSum = true)
            val vEnergyContrast = axisBoxContrast(vEng, xLeft, xRight, size, layout.boxCols, useSum = true)
            val hThickContrast = axisBoxContrast(hCov, yTop, yBottom, size, layout.boxRows, useSum = true)
            val vThickContrast = axisBoxContrast(vCov, xLeft, xRight, size, layout.boxCols, useSum = true)
            val total = (hEnergyContrast + vEnergyContrast) + 0.6f * (hThickContrast + vThickContrast)
            if (total > bestScore) {
                bestScore = total
                bestLayout = layout
            }
        }
        return bestLayout
    }

    private fun axisBoxContrast(
        proj: FloatArray,
        start: Int,
        end: Int,
        n: Int,
        boxStep: Int,
        useSum: Boolean
    ): Float {
        if (n <= 2 || boxStep <= 0 || boxStep >= n) return 0f
        val span = (end - start).toFloat()
        val step = span / n.toFloat()
        val rad = maxOf(1, minOf(4, (step * 0.10f).roundToInt()))

        var majSum = 0f
        var majCnt = 0
        var minSum = 0f
        var minCnt = 0
        var allSum = 0f

        for (i in 1 until n) {
            val e = if (useSum) lineSum(proj, start + i * step, rad) else lineMax(proj, start + i * step, rad)
            allSum += e
            if (i % boxStep == 0) {
                majSum += e
                majCnt++
            } else {
                minSum += e
                minCnt++
            }
        }

        val allMean = (allSum / (n - 1).toFloat()).coerceAtLeast(1e-4f)
        val majMean = if (majCnt > 0) majSum / majCnt else 0f
        val minMean = if (minCnt > 0) minSum / minCnt else 0f
        return (majMean - minMean) / allMean
    }

    private fun computeDirectionalEdges(pixels: IntArray, w: Int, h: Int): Pair<FloatArray, FloatArray> {
        val vEdge = FloatArray(w * h)
        val hEdge = FloatArray(w * h)
        for (y in 1 until h - 1) {
            val rowOff = y * w
            for (x in 1 until w - 1) {
                val pL = pixels[rowOff + x - 1]
                val pR = pixels[rowOff + x + 1]
                val pU = pixels[rowOff - w + x]
                val pD = pixels[rowOff + w + x]
                // Max RGB channel gradient detects colored borders (green/cyan/blue) on dark backgrounds too!
                val dx = maxOf(
                    abs(((pR shr 16) and 0xFF) - ((pL shr 16) and 0xFF)),
                    abs(((pR shr 8) and 0xFF) - ((pL shr 8) and 0xFF)),
                    abs((pR and 0xFF) - (pL and 0xFF))
                )
                val dy = maxOf(
                    abs(((pD shr 16) and 0xFF) - ((pU shr 16) and 0xFF)),
                    abs(((pD shr 8) and 0xFF) - ((pU shr 8) and 0xFF)),
                    abs((pD and 0xFF) - (pU and 0xFF))
                )
                if (dx >= 12 && dx > dy * 1.15f) vEdge[rowOff + x] = dx.toFloat()
                if (dy >= 12 && dy > dx * 1.15f) hEdge[rowOff + x] = dy.toFloat()
            }
        }
        return vEdge to hEdge
    }

    private fun computeAxisCoverage(
        edge: FloatArray,
        w: Int,
        h: Int,
        rangeStart: Int,
        rangeEnd: Int,
        isVertical: Boolean
    ): FloatArray {
        val s = rangeStart.coerceIn(0, if (isVertical) h - 1 else w - 1)
        val e = rangeEnd.coerceIn(s, if (isVertical) h - 1 else w - 1)
        val len = (e - s + 1).coerceAtLeast(1).toFloat()
        return if (isVertical) {
            val out = FloatArray(w)
            for (y in s..e) {
                val off = y * w
                for (x in 1 until w - 1) if (edge[off + x] > 0f) out[x] += 1f
            }
            for (x in out.indices) out[x] /= len
            out
        } else {
            val out = FloatArray(h)
            for (y in 1 until h - 1) {
                val off = y * w
                var cnt = 0f
                for (x in s..e) if (edge[off + x] > 0f) cnt += 1f
                out[y] = cnt / len
            }
            out
        }
    }

    private fun computeAxisEnergy(
        edge: FloatArray,
        w: Int,
        h: Int,
        rangeStart: Int,
        rangeEnd: Int,
        isVertical: Boolean
    ): FloatArray {
        val s = rangeStart.coerceIn(0, if (isVertical) h - 1 else w - 1)
        val e = rangeEnd.coerceIn(s, if (isVertical) h - 1 else w - 1)
        return if (isVertical) {
            val out = FloatArray(w)
            for (y in s..e) {
                val off = y * w
                for (x in 1 until w - 1) out[x] += edge[off + x]
            }
            out
        } else {
            val out = FloatArray(h)
            for (y in 1 until h - 1) {
                val off = y * w
                var sum = 0f
                for (x in s..e) sum += edge[off + x]
                out[y] = sum
            }
            out
        }
    }

    private fun lineMax(arr: FloatArray, pos: Float, radius: Int): Float {
        val c = pos.roundToInt()
        var m = 0f
        for (d in -radius..radius) {
            val idx = (c + d).coerceIn(0, arr.lastIndex)
            if (arr[idx] > m) m = arr[idx]
        }
        return m
    }

    private fun lineSum(arr: FloatArray, pos: Float, radius: Int): Float {
        val c = pos.roundToInt()
        var sum = 0f
        for (d in -radius..radius) {
            val idx = (c + d).coerceIn(0, arr.lastIndex)
            sum += arr[idx]
        }
        return sum
    }

    private fun snapPeak(proj: FloatArray, approx: Int, radius: Int): Int {
        val lo = (approx - radius).coerceAtLeast(1)
        val hi = (approx + radius).coerceAtMost(proj.size - 2)
        var bestIdx = approx.coerceIn(lo, hi)
        var bestVal = -1f
        for (i in lo..hi) {
            if (proj[i] > bestVal) {
                bestVal = proj[i]
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun percentile(arr: FloatArray, p: Float): Float {
        if (arr.isEmpty()) return 0f
        val sorted = arr.copyOf()
        sorted.sort()
        val idx = (sorted.lastIndex * p).roundToInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private fun findPeaks(proj: FloatArray, threshold: Float, minDist: Int): List<Int> {
        val peaks = mutableListOf<Int>()
        var i = 1
        while (i < proj.size - 1) {
            if (proj[i] >= threshold && proj[i] >= proj[i - 1] && proj[i] >= proj[i + 1]) {
                if (peaks.isEmpty() || i - peaks.last() >= minDist) {
                    peaks.add(i)
                } else if (proj[i] > proj[peaks.last()]) {
                    peaks[peaks.lastIndex] = i
                }
            }
            i++
        }
        return peaks
    }
}
