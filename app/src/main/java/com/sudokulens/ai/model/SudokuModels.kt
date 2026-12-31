package com.sudokulens.ai.model

import android.graphics.RectF

/**
 * Defines a rectangular-box Sudoku geometry.
 *
 * A grid has [size] = [boxRows] * [boxCols] rows and columns, using digits 1..[size].
 * Each sub-box is [boxRows] rows tall by [boxCols] columns wide.
 *
 * Examples:
 * - 2×2: 4×4 mini Sudoku (2 tall × 2 wide boxes)
 * - 2×3: 6×6 Sudoku (2 tall × 3 wide boxes; thick H lines at 2,4 and V line at 3)
 * - 3×2: 6×6 Sudoku (3 tall × 2 wide boxes; thick H line at 3 and V lines at 2,4)
 * - 3×3: 9×9 classic Sudoku
 * - 4×3: 12×12 Sudoku (4 tall × 3 wide boxes)
 * - 3×4: 12×12 Sudoku (3 tall × 4 wide boxes)
 * - 4×4: 16×16 Sudoku
 */
data class SudokuLayout(
    val boxRows: Int,
    val boxCols: Int
) {
    init {
        require(boxRows >= 2 && boxCols >= 2) { "Box dimensions must be >= 2 (got ${boxRows}x${boxCols})" }
        require(boxRows * boxCols <= MAX_SIZE) { "Grid size must be <= $MAX_SIZE (got ${boxRows * boxCols})" }
    }

    val size: Int get() = boxRows * boxCols
    val boxesPerRow: Int get() = size / boxCols // == boxRows
    val boxesPerCol: Int get() = size / boxRows // == boxCols

    val label: String get() = "${boxRows}×${boxCols} (${size}×${size})"
    val shortLabel: String get() = "${boxRows}×${boxCols}"

    val minClues: Int
        get() = when (size) {
            4 -> 4
            6 -> 6
            8 -> 8
            9 -> 10
            10 -> 12
            12 -> 14
            16 -> 20
            else -> size
        }

    fun boxIndex(row: Int, col: Int): Int =
        (row / boxRows) * boxesPerRow + (col / boxCols)

    companion object {
        const val MAX_SIZE = 16
        val STANDARD = SudokuLayout(3, 3)

        val SUPPORTED_SIZES: List<Int> = listOf(4, 6, 8, 9, 10, 12, 16)

        val ALL_SUPPORTED: List<SudokuLayout> = listOf(
            SudokuLayout(2, 2), // 4x4
            SudokuLayout(2, 3), // 6x6 (horizontal boxes)
            SudokuLayout(3, 2), // 6x6 (vertical boxes)
            SudokuLayout(2, 4), // 8x8 (horizontal boxes)
            SudokuLayout(4, 2), // 8x8 (vertical boxes)
            SudokuLayout(3, 3), // 9x9 classic
            SudokuLayout(2, 5), // 10x10
            SudokuLayout(5, 2), // 10x10
            SudokuLayout(3, 4), // 12x12 (horizontal boxes)
            SudokuLayout(4, 3), // 12x12 (vertical boxes)
            SudokuLayout(4, 4)  // 16x16
        )

        /** Layouts shown as quick-pick chips in Align / Edit overlays. */
        val QUICK_PICKS: List<SudokuLayout> = listOf(
            SudokuLayout(2, 2),
            SudokuLayout(2, 3),
            SudokuLayout(3, 2),
            SudokuLayout(3, 3),
            SudokuLayout(2, 4),
            SudokuLayout(4, 2),
            SudokuLayout(3, 4),
            SudokuLayout(4, 3),
            SudokuLayout(4, 4)
        )

        fun forSize(size: Int): List<SudokuLayout> =
            ALL_SUPPORTED.filter { it.size == size }

        fun defaultForSize(size: Int): SudokuLayout = when (size) {
            4 -> SudokuLayout(2, 2)
            6 -> SudokuLayout(2, 3)
            8 -> SudokuLayout(2, 4)
            9 -> STANDARD
            10 -> SudokuLayout(2, 5)
            12 -> SudokuLayout(4, 3)
            16 -> SudokuLayout(4, 4)
            else -> STANDARD
        }

        fun isValid(boxRows: Int, boxCols: Int): Boolean {
            val size = boxRows * boxCols
            return boxRows >= 2 && boxCols >= 2 && size in SUPPORTED_SIZES
        }

        fun parseSymbol(raw: String, maxDigit: Int): Int {
            val s = raw.trim()
            if (s.isEmpty() || s == "." || s == "0" || s == "_") return 0
            val num = s.toIntOrNull()
            if (num != null) return if (num in 1..maxDigit) num else 0
            if (s.length == 1) {
                val ch = s[0]
                if (maxDigit > 9) {
                    val letterVal = when (ch.uppercaseChar()) {
                        in 'A'..'G' -> 10 + (ch.uppercaseChar() - 'A')
                        else -> 0
                    }
                    if (letterVal in 1..maxDigit) return letterVal
                }
            }
            return 0
        }

        fun formatSymbol(value: Int): String = if (value > 0) value.toString() else ""
    }
}

/**
 * Result of reading a Sudoku board from a screenshot (before solving).
 */
data class DetectedBoard(
    val grid: Array<IntArray>,
    val bounds: RectF,
    val source: String,
    val layout: SudokuLayout = SudokuLayout.defaultForSize(grid.size),
    val clueCount: Int = countClues(grid, layout.size)
) {
    fun copyGrid(): Array<IntArray> = Array(grid.size) { r -> grid[r].clone() }

    companion object {
        fun countClues(grid: Array<IntArray>, maxDigit: Int = grid.size): Int {
            var count = 0
            for (r in grid.indices) {
                for (c in grid[r].indices) {
                    if (grid[r][c] in 1..maxDigit) count++
                }
            }
            return count
        }
    }
}

/**
 * Result of running the deterministic Sudoku solver on a detected board.
 */
data class SolveOutcome(
    val success: Boolean,
    val original: Array<IntArray>,
    val solved: Array<IntArray>?,
    val layout: SudokuLayout = SudokuLayout.defaultForSize(original.size),
    val conflicts: Set<Pair<Int, Int>> = emptySet(),
    val errorMessage: String? = null,
    val elapsedMs: Long = 0L
)

/**
 * Active overlay solution state rendered directly on screen.
 */
data class OverlaySolution(
    val original: Array<IntArray>,
    val solved: Array<IntArray>,
    val bounds: RectF,
    val source: String,
    val layout: SudokuLayout = SudokuLayout.defaultForSize(original.size),
    val revealedHints: Set<Pair<Int, Int>> = emptySet(),
    val hintOnlyMode: Boolean = false,
    val lastHintCell: Pair<Int, Int>? = null
) {
    fun missingCellsCount(): Int {
        val n = layout.size
        var count = 0
        for (r in 0 until minOf(n, original.size, solved.size)) {
            for (c in 0 until minOf(n, original[r].size, solved[r].size)) {
                if (original[r][c] == 0 && solved[r][c] in 1..n) count++
            }
        }
        return count
    }
}

enum class ReaderMode(val id: String, val label: String) {
    AUTO("auto", "Auto (AI + Offline fallback)"),
    GEMINI_AI("gemini", "AI Vision Only (Internet)"),
    CUSTOM_SERVER("custom", "Custom Vision Server"),
    ON_DEVICE("offline", "On-Device OCR (Offline)");

    companion object {
        fun fromId(id: String?): ReaderMode =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}
