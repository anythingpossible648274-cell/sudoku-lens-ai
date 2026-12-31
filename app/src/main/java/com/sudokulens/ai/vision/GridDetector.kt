package com.sudokulens.ai.vision

import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin computer-vision Sudoku grid locator.
 *
 * Uses directional Sobel-like edge projections + periodic 10-line comb scoring
 * so it detects both LIGHT and DARK themed Sudoku boards reliably in ~15ms
 * without requiring OpenCV native libraries.
 */
object GridDetector {

    fun detectGridBounds(bitmap: Bitmap): RectF? {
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

        // Convert to grayscale luminance 0..255
        val lum = IntArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            lum[i] = (r * 77 + g * 150 + b * 29) shr 8
        }

        // Compute horizontal/vertical gradient strength per pixel
        val vEdge = FloatArray(w * h) // strong along vertical lines (dx)
        val hEdge = FloatArray(w * h) // strong along horizontal lines (dy)

        for (y in 1 until h - 1) {
            val rowOff = y * w
            for (x in 1 until w - 1) {
                val dx = abs(lum[rowOff + x + 1] - lum[rowOff + x - 1])
                val dy = abs(lum[rowOff + w + x] - lum[rowOff - w + x])
                // Prefer pure vertical/horizontal edges over diagonal digit strokes
                if (dx >= 14 && dx > dy * 1.25f) {
                    vEdge[rowOff + x] = dx.toFloat()
                }
                if (dy >= 14 && dy > dx * 1.25f) {
                    hEdge[rowOff + x] = dy.toFloat()
                }
            }
        }

        // Step 1: Find candidate horizontal span (left..right) via vertical line projection
        val colProj = FloatArray(w)
        val yStart = (h * 0.08f).roundToInt()
        val yEnd = (h * 0.88f).roundToInt()
        for (y in yStart until yEnd) {
            val off = y * w
            for (x in 2 until w - 2) {
                colProj[x] += vEdge[off + x]
            }
        }
        val smoothCol = smooth1D(colProj, 1)
        val colThreshold = percentile(smoothCol, 0.72f).coerceAtLeast(150f)

        // Find left/right outer boundaries that form the widest strong column cluster
        var xLeft = -1
        var xRight = -1
        var bestHScore = -1f
        val minBoardW = (w * 0.62f).roundToInt()
        val maxBoardW = (w * 0.99f).roundToInt()

        for (x in 2 until w - minBoardW) {
            if (smoothCol[x] < colThreshold * 0.8f) continue
            for (r in (w - 3) downTo (x + minBoardW)) {
                if (r - x > maxBoardW) continue
                if (smoothCol[r] < colThreshold * 0.8f) continue
                val comb = combScore(smoothCol, x, r)
                if (comb > bestHScore) {
                    bestHScore = comb
                    xLeft = x
                    xRight = r
                }
            }
        }

        // Fallback span if comb search didn't lock strongly
        if (xLeft == -1 || xRight - xLeft < minBoardW) {
            val peaks = findPeaks(smoothCol, colThreshold * 0.65f, minDist = w / 16)
            if (peaks.size >= 4) {
                xLeft = peaks.first()
                xRight = peaks.last()
            } else {
                xLeft = (w * 0.04f).roundToInt()
                xRight = (w * 0.96f).roundToInt()
            }
        }

        val boardW = xRight - xLeft

        // Step 2: Project horizontal edge energy strictly inside [xLeft..xRight]
        val rowProj = FloatArray(h)
        for (y in 2 until h - 2) {
            val off = y * w
            var sum = 0f
            for (x in xLeft..xRight) {
                sum += hEdge[off + x]
            }
            rowProj[y] = sum
        }
        val smoothRow = smooth1D(rowProj, 1)

        // Slide a near-square window (height = 0.94..1.06 * boardW) across Y and score its 10 horizontal lines!
        var bestYTop = -1
        var bestYBottom = -1
        var bestYScore = -1f

        val heightCandidates = listOf(
            (boardW * 0.96f).roundToInt(),
            boardW,
            (boardW * 1.04f).roundToInt()
        ).distinct().filter { it in (w / 2) until (h - 6) }

        val minY = (h * 0.04f).roundToInt()
        for (candH in heightCandidates) {
            val maxY = h - candH - 2
            var y = minY
            while (y <= maxY) {
                val score = combScore(smoothRow, y, y + candH)
                if (score > bestYScore) {
                    bestYScore = score
                    bestYTop = y
                    bestYBottom = y + candH
                }
                y += 2
            }
        }

        if (bestYTop == -1) return null

        // Step 3: Refine left/right using strictly [bestYTop..bestYBottom]
        val refinedColProj = FloatArray(w)
        for (y in bestYTop..bestYBottom) {
            val off = y * w
            for (x in 2 until w - 2) {
                refinedColProj[x] += vEdge[off + x]
            }
        }
        val smoothRefCol = smooth1D(refinedColProj, 1)
        val snapRange = (boardW * 0.04f).roundToInt().coerceAtLeast(6)
        xLeft = snapPeak(smoothRefCol, xLeft, snapRange)
        xRight = snapPeak(smoothRefCol, xRight, snapRange)

        val snapYRange = ((bestYBottom - bestYTop) * 0.03f).roundToInt().coerceAtLeast(4)
        bestYTop = snapPeak(smoothRow, bestYTop, snapYRange)
        bestYBottom = snapPeak(smoothRow, bestYBottom, snapYRange)

        // Final sanity check: aspect ratio must be reasonably close to a square Sudoku board
        val finalW = (xRight - xLeft).toFloat()
        val finalH = (bestYBottom - bestYTop).toFloat()
        if (finalW < w * 0.55f || finalH < w * 0.55f) return null
        val aspect = finalW / finalH
        if (aspect < 0.80f || aspect > 1.25f) return null

        val invScale = 1f / scale
        return RectF(
            (xLeft * invScale).coerceIn(0f, origW.toFloat()),
            (bestYTop * invScale).coerceIn(0f, origH.toFloat()),
            (xRight * invScale).coerceIn(0f, origW.toFloat()),
            (bestYBottom * invScale).coerceIn(0f, origH.toFloat())
        )
    }

    /**
     * Scores how well the interval [start..end] matches 10 evenly spaced grid lines
     * (with extra weight on the 4 major 3x3 box boundaries: 0, 3, 6, 9).
     */
    private fun combScore(proj: FloatArray, start: Int, end: Int): Float {
        if (start < 1 || end >= proj.size - 1 || end <= start + 36) return -1f
        val span = (end - start).toFloat()
        val step = span / 9f
        var lineSum = 0f
        var midSum = 0f

        for (i in 0..9) {
            val center = (start + i * step).roundToInt().coerceIn(1, proj.size - 2)
            val localMax = maxOf(proj[center - 1], proj[center], proj[center + 1])
            val weight = if (i % 3 == 0) 1.55f else 1.0f
            lineSum += localMax * weight
            if (i < 9) {
                val mid = (start + (i + 0.5f) * step).roundToInt().coerceIn(0, proj.size - 1)
                midSum += proj[mid]
            }
        }
        // Favor high peaks on grid lines and low edge energy in cell centers
        return lineSum - midSum * 0.65f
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

    private fun smooth1D(src: FloatArray, radius: Int): FloatArray {
        val out = FloatArray(src.size)
        for (i in src.indices) {
            var sum = 0f
            var cnt = 0
            val lo = (i - radius).coerceAtLeast(0)
            val hi = (i + radius).coerceAtMost(src.lastIndex)
            for (j in lo..hi) {
                sum += src[j]
                cnt++
            }
            out[i] = sum / cnt
        }
        return out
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
