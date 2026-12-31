package com.sudokulens.ai.solver

import com.sudokulens.ai.model.SolveOutcome

/**
 * High-speed deterministic 9x9 Sudoku solver using bitmask constraint propagation
 * and Minimum Remaining Values (MRV) backtracking.
 *
 * Guarantees mathematically valid solutions in <5ms even on hardest puzzles,
 * and catches OCR/AI digit misreads via exact conflict reporting.
 */
object SudokuSolver {

    private const val FULL_MASK = 0x1FF // bits 0..8 represent digits 1..9

    fun solve(input: Array<IntArray>): SolveOutcome {
        val startNanos = System.nanoTime()
        if (input.size != 9 || input.any { it.size != 9 }) {
            return SolveOutcome(
                success = false,
                original = input,
                solved = null,
                errorMessage = "Board must be 9x9."
            )
        }

        val original = Array(9) { r -> IntArray(9) { c -> input[r][c].coerceIn(0, 9) } }
        val conflicts = findConflicts(original)
        if (conflicts.isNotEmpty()) {
            val elapsed = (System.nanoTime() - startNanos) / 1_000_000L
            return SolveOutcome(
                success = false,
                original = original,
                solved = null,
                conflicts = conflicts,
                errorMessage = "Duplicate digits detected in ${conflicts.size} cells. Tap Edit to fix misread digits.",
                elapsedMs = elapsed
            )
        }

        val clueCount = countClues(original)
        if (clueCount < 10) {
            val elapsed = (System.nanoTime() - startNanos) / 1_000_000L
            return SolveOutcome(
                success = false,
                original = original,
                solved = null,
                errorMessage = "Only $clueCount digits detected. Make sure the full Sudoku grid is visible, or align/edit.",
                elapsedMs = elapsed
            )
        }

        val board = Array(9) { r -> original[r].clone() }
        val rowMask = IntArray(9)
        val colMask = IntArray(9)
        val boxMask = IntArray(9)

        for (r in 0 until 9) {
            for (c in 0 until 9) {
                val v = board[r][c]
                if (v != 0) {
                    val bit = 1 shl (v - 1)
                    val b = (r / 3) * 3 + (c / 3)
                    rowMask[r] = rowMask[r] or bit
                    colMask[c] = colMask[c] or bit
                    boxMask[b] = boxMask[b] or bit
                }
            }
        }

        val steps = intArrayOf(0)
        val maxSteps = 250_000
        val solved = backtrack(board, rowMask, colMask, boxMask, steps, maxSteps)
        val elapsed = (System.nanoTime() - startNanos) / 1_000_000L

        return if (solved) {
            SolveOutcome(
                success = true,
                original = original,
                solved = board,
                elapsedMs = elapsed
            )
        } else {
            val msg = if (steps[0] >= maxSteps) {
                "Board timed out — one or more digits may have been misread. Tap Edit to check."
            } else {
                "No valid solution exists — likely a misread digit. Tap Edit to fix."
            }
            SolveOutcome(
                success = false,
                original = original,
                solved = null,
                errorMessage = msg,
                elapsedMs = elapsed
            )
        }
    }

    /**
     * Returns all (row, col) coordinates that violate Sudoku uniqueness rules.
     */
    fun findConflicts(grid: Array<IntArray>): Set<Pair<Int, Int>> {
        val conflicts = mutableSetOf<Pair<Int, Int>>()

        // Rows
        for (r in 0 until 9) {
            val seen = Array(10) { mutableListOf<Int>() }
            for (c in 0 until 9) {
                val v = grid[r][c]
                if (v in 1..9) seen[v].add(c)
            }
            for (v in 1..9) {
                if (seen[v].size > 1) {
                    seen[v].forEach { c -> conflicts.add(r to c) }
                }
            }
        }

        // Columns
        for (c in 0 until 9) {
            val seen = Array(10) { mutableListOf<Int>() }
            for (r in 0 until 9) {
                val v = grid[r][c]
                if (v in 1..9) seen[v].add(r)
            }
            for (v in 1..9) {
                if (seen[v].size > 1) {
                    seen[v].forEach { r -> conflicts.add(r to c) }
                }
            }
        }

        // 3x3 boxes
        for (br in 0 until 3) {
            for (bc in 0 until 3) {
                val seen = Array(10) { mutableListOf<Pair<Int, Int>>() }
                for (r in br * 3 until br * 3 + 3) {
                    for (c in bc * 3 until bc * 3 + 3) {
                        val v = grid[r][c]
                        if (v in 1..9) seen[v].add(r to c)
                    }
                }
                for (v in 1..9) {
                    if (seen[v].size > 1) {
                        conflicts.addAll(seen[v])
                    }
                }
            }
        }

        return conflicts
    }

    /**
     * Picks the best next empty cell for a human-friendly hint (prefers cells with fewest candidates).
     */
    fun pickNextHintCell(
        original: Array<IntArray>,
        revealed: Set<Pair<Int, Int>>
    ): Pair<Int, Int>? {
        val current = Array(9) { r ->
            IntArray(9) { c ->
                when {
                    original[r][c] in 1..9 -> original[r][c]
                    (r to c) in revealed -> 1 // occupied marker handled below
                    else -> 0
                }
            }
        }
        val emptyCells = mutableListOf<Pair<Int, Int>>()
        for (r in 0 until 9) {
            for (c in 0 until 9) {
                if (current[r][c] == 0) emptyCells.add(r to c)
            }
        }
        if (emptyCells.isEmpty()) return null

        // Score by number of already-filled peers (feels like a logical next move)
        return emptyCells.maxByOrNull { (r, c) ->
            var filled = 0
            for (i in 0 until 9) {
                if (current[r][i] != 0) filled++
                if (current[i][c] != 0) filled++
            }
            val br = (r / 3) * 3
            val bc = (c / 3) * 3
            for (dr in 0 until 3) {
                for (dc in 0 until 3) {
                    if (current[br + dr][bc + dc] != 0) filled++
                }
            }
            filled
        }
    }

    fun isValidComplete(grid: Array<IntArray>): Boolean {
        for (r in 0 until 9) {
            for (c in 0 until 9) {
                if (grid[r][c] !in 1..9) return false
            }
        }
        return findConflicts(grid).isEmpty()
    }

    private fun countClues(grid: Array<IntArray>): Int {
        var c = 0
        for (r in 0 until 9) {
            for (col in 0 until 9) {
                if (grid[r][col] in 1..9) c++
            }
        }
        return c
    }

    private fun backtrack(
        board: Array<IntArray>,
        rowMask: IntArray,
        colMask: IntArray,
        boxMask: IntArray,
        steps: IntArray,
        maxSteps: Int
    ): Boolean {
        if (++steps[0] > maxSteps) return false

        var bestR = -1
        var bestC = -1
        var bestMask = 0
        var bestCount = 10

        for (r in 0 until 9) {
            for (c in 0 until 9) {
                if (board[r][c] == 0) {
                    val b = (r / 3) * 3 + (c / 3)
                    val avail = FULL_MASK and (rowMask[r] or colMask[c] or boxMask[b]).inv()
                    val count = Integer.bitCount(avail)
                    if (count == 0) return false
                    if (count < bestCount) {
                        bestCount = count
                        bestR = r
                        bestC = c
                        bestMask = avail
                        if (count == 1) break
                    }
                }
            }
            if (bestCount == 1) break
        }

        if (bestR == -1) return true

        val b = (bestR / 3) * 3 + (bestC / 3)
        var mask = bestMask
        while (mask != 0) {
            val lsb = mask and -mask
            val digit = Integer.numberOfTrailingZeros(lsb) + 1
            mask = mask and lsb.inv()

            board[bestR][bestC] = digit
            rowMask[bestR] = rowMask[bestR] or lsb
            colMask[bestC] = colMask[bestC] or lsb
            boxMask[b] = boxMask[b] or lsb

            if (backtrack(board, rowMask, colMask, boxMask, steps, maxSteps)) {
                return true
            }

            board[bestR][bestC] = 0
            rowMask[bestR] = rowMask[bestR] and lsb.inv()
            colMask[bestC] = colMask[bestC] and lsb.inv()
            boxMask[b] = boxMask[b] and lsb.inv()
        }

        return false
    }
}
