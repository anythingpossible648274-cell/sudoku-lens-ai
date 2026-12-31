package com.sudokulens.ai

import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.vision.GridDetector
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.roundToInt

class GridDetectorTest {

    /**
     * Builds synthetic 1D coverage and energy profiles for a grid of size [n] spanning [start..end]
     * with thick/bright box boundaries every [boxStep] lines.
     */
    private fun makeAxisProfiles(
        len: Int,
        start: Int,
        end: Int,
        n: Int,
        boxStep: Int
    ): Pair<FloatArray, FloatArray> {
        val cov = FloatArray(len) { 0.06f } // faint digit stroke noise
        val eng = FloatArray(len) { 800f }
        val step = (end - start).toFloat() / n.toFloat()

        for (i in 0..n) {
            val pos = (start + i * step).roundToInt()
            val isMajor = (i % boxStep == 0)
            val halfW = if (isMajor) 2 else 0
            val cVal = if (isMajor) 0.96f else 0.86f
            val eVal = if (isMajor) 28000f else 8500f
            for (d in -halfW..halfW) {
                val p = (pos + d).coerceIn(0, len - 1)
                cov[p] = cVal
                eng[p] = eVal
            }
        }
        return cov to eng
    }

    @Test
    fun detectsAllSupportedSizesAndBoxOrientations() {
        val layouts = listOf(
            SudokuLayout(2, 2), // 4x4
            SudokuLayout(2, 3), // 6x6 horizontal boxes
            SudokuLayout(3, 2), // 6x6 vertical boxes
            SudokuLayout(2, 4), // 8x8 horizontal boxes
            SudokuLayout(4, 2), // 8x8 vertical boxes
            SudokuLayout(3, 3), // 9x9 classic
            SudokuLayout(2, 5), // 10x10
            SudokuLayout(5, 2), // 10x10
            SudokuLayout(3, 4), // 12x12 horizontal boxes
            SudokuLayout(4, 3), // 12x12 vertical boxes
            SudokuLayout(4, 4)  // 16x16
        )

        val len = 360
        val start = 20
        val end = 340

        for (expected in layouts) {
            val n = expected.size
            val (hCov, hEng) = makeAxisProfiles(len, start, end, n, expected.boxRows)
            val (vCov, vEng) = makeAxisProfiles(len, start, end, n, expected.boxCols)

            val sizeRes = GridDetector.findBestGridSize(hCov, vCov, start, end, start, end)
            assertEquals("Expected size $n for ${expected.label}", n, sizeRes.size)

            val detected = GridDetector.detectBoxLayout(
                hEng, vEng, hCov, vCov,
                start, end, start, end,
                sizeRes.size
            )
            assertEquals("Expected layout ${expected.label}", expected, detected)
        }
    }
}
