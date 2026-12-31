package com.sudokulens.ai.model

import android.graphics.RectF

/**
 * Result of reading a Sudoku board from a screenshot (before solving).
 */
data class DetectedBoard(
    val grid: Array<IntArray>,
    val bounds: RectF,
    val source: String,
    val clueCount: Int = countClues(grid)
) {
    fun copyGrid(): Array<IntArray> = Array(9) { r -> grid[r].clone() }

    companion object {
        fun countClues(grid: Array<IntArray>): Int {
            var count = 0
            for (r in 0 until 9) {
                for (c in 0 until 9) {
                    if (grid[r][c] in 1..9) count++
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
    val revealedHints: Set<Pair<Int, Int>> = emptySet(),
    val hintOnlyMode: Boolean = false,
    val lastHintCell: Pair<Int, Int>? = null
) {
    fun missingCellsCount(): Int {
        var count = 0
        for (r in 0 until 9) {
            for (c in 0 until 9) {
                if (original[r][c] == 0 && solved[r][c] in 1..9) count++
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
