package com.sudokulens.ai.solver

import com.sudokulens.ai.model.SolveOutcome
import com.sudokulens.ai.model.SudokuLayout

/**
 * High-speed deterministic multi-size Sudoku solver supporting all standard rectangular
 * box layouts (2×2, 2×3, 3×2, 3×3, 2×4, 4×2, 2×5, 5×2, 3×4, 4×3, 4×4).
 *
 * Uses bitmask constraint propagation (naked singles + hidden singles) combined with
 * Minimum Remaining Values (MRV) backtracking and exact conflict reporting.
 */
object SudokuSolver {

    /**
     * Solves [input] using [layout] (auto-defaulting from grid size if omitted).
     */
    fun solve(
        input: Array<IntArray>,
        layout: SudokuLayout = SudokuLayout.defaultForSize(input.size)
    ): SolveOutcome {
        val startNanos = System.nanoTime()
        val n = layout.size
        if (input.size != n || input.any { it.size != n }) {
            return SolveOutcome(
                success = false,
                original = input,
                solved = null,
                layout = layout,
                errorMessage = "Board must be ${n}×${n} for ${layout.shortLabel} boxes."
            )
        }

        val original = Array(n) { r -> IntArray(n) { c -> input[r][c].coerceIn(0, n) } }
        val conflicts = findConflicts(original, layout)
        if (conflicts.isNotEmpty()) {
            val elapsed = (System.nanoTime() - startNanos) / 1_000_000L
            return SolveOutcome(
                success = false,
                original = original,
                solved = null,
                layout = layout,
                conflicts = conflicts,
                errorMessage = "Duplicate digits detected in ${conflicts.size} cells (${layout.shortLabel}). Tap Edit to fix.",
                elapsedMs = elapsed
            )
        }

        val clueCount = countClues(original, n)
        if (clueCount < layout.minClues) {
            val elapsed = (System.nanoTime() - startNanos) / 1_000_000L
            return SolveOutcome(
                success = false,
                original = original,
                solved = null,
                layout = layout,
                errorMessage = "Only $clueCount digits detected for ${layout.label}. Make sure the full grid is visible, or align/edit.",
                elapsedMs = elapsed
            )
        }

        val board = Array(n) { r -> original[r].clone() }
        val rowMask = IntArray(n)
        val colMask = IntArray(n)
        val boxMask = IntArray(n)
        val fullMask = (1 shl n) - 1

        for (r in 0 until n) {
            for (c in 0 until n) {
                val v = board[r][c]
                if (v != 0) {
                    val bit = 1 shl (v - 1)
                    val b = layout.boxIndex(r, c)
                    rowMask[r] = rowMask[r] or bit
                    colMask[c] = colMask[c] or bit
                    boxMask[b] = boxMask[b] or bit
                }
            }
        }

        val steps = intArrayOf(0)
        val maxSteps = when {
            n <= 9 -> 250_000
            n <= 12 -> 400_000
            else -> 600_000
        }
        val state = SolverState(
            layout = layout,
            n = n,
            fullMask = fullMask,
            board = board,
            rowMask = rowMask,
            colMask = colMask,
            boxMask = boxMask,
            trailR = IntArray(n * n * 2),
            trailC = IntArray(n * n * 2),
            trailB = IntArray(n * n * 2),
            trailBit = IntArray(n * n * 2),
            steps = steps,
            maxSteps = maxSteps
        )

        val solved = state.search()
        val elapsed = (System.nanoTime() - startNanos) / 1_000_000L

        return if (solved) {
            SolveOutcome(
                success = true,
                original = original,
                solved = board,
                layout = layout,
                elapsedMs = elapsed
            )
        } else {
            val msg = if (steps[0] >= maxSteps) {
                "Board timed out (${layout.label}) — one or more digits may have been misread. Tap Edit to check."
            } else {
                "No valid ${layout.shortLabel} solution exists — likely a misread digit or wrong box type. Tap Edit to fix."
            }
            SolveOutcome(
                success = false,
                original = original,
                solved = null,
                layout = layout,
                errorMessage = msg,
                elapsedMs = elapsed
            )
        }
    }

    /**
     * Tries [preferred] first, and if it has conflicts or fails to solve, automatically checks
     * alternate box orientations of the same grid size (e.g. 2×3 ↔ 3×2, 4×3 ↔ 3×4, 2×4 ↔ 4×2).
     */
    fun resolveBestLayout(
        input: Array<IntArray>,
        preferred: SudokuLayout? = null,
        allowOrientationFallback: Boolean = true
    ): Pair<SudokuLayout, SolveOutcome> {
        val n = input.size
        val primary = if (preferred != null && preferred.size == n) {
            preferred
        } else {
            SudokuLayout.defaultForSize(n)
        }
        val primaryOutcome = solve(input, primary)
        if (primaryOutcome.success || !allowOrientationFallback) {
            return primary to primaryOutcome
        }

        val alternates = SudokuLayout.forSize(n).filter { it != primary }
        for (alt in alternates) {
            val altOutcome = solve(input, alt)
            if (altOutcome.success) {
                return alt to altOutcome
            }
        }

        return primary to primaryOutcome
    }

    /**
     * Returns all (row, col) coordinates that violate row, column, or box uniqueness rules
     * under [layout].
     */
    fun findConflicts(
        grid: Array<IntArray>,
        layout: SudokuLayout = SudokuLayout.defaultForSize(grid.size)
    ): Set<Pair<Int, Int>> {
        val n = layout.size
        if (grid.size != n || grid.any { it.size != n }) return emptySet()

        val conflicts = mutableSetOf<Pair<Int, Int>>()

        // Rows
        for (r in 0 until n) {
            val seen = Array(n + 1) { mutableListOf<Int>() }
            for (c in 0 until n) {
                val v = grid[r][c]
                if (v in 1..n) seen[v].add(c)
            }
            for (v in 1..n) {
                if (seen[v].size > 1) {
                    seen[v].forEach { c -> conflicts.add(r to c) }
                }
            }
        }

        // Columns
        for (c in 0 until n) {
            val seen = Array(n + 1) { mutableListOf<Int>() }
            for (r in 0 until n) {
                val v = grid[r][c]
                if (v in 1..n) seen[v].add(r)
            }
            for (v in 1..n) {
                if (seen[v].size > 1) {
                    seen[v].forEach { r -> conflicts.add(r to c) }
                }
            }
        }

        // Rectangular sub-boxes (boxRows tall × boxCols wide)
        val brCount = layout.boxesPerCol
        val bcCount = layout.boxesPerRow
        for (br in 0 until brCount) {
            val rStart = br * layout.boxRows
            for (bc in 0 until bcCount) {
                val cStart = bc * layout.boxCols
                val seen = Array(n + 1) { mutableListOf<Pair<Int, Int>>() }
                for (r in rStart until rStart + layout.boxRows) {
                    for (c in cStart until cStart + layout.boxCols) {
                        val v = grid[r][c]
                        if (v in 1..n) seen[v].add(r to c)
                    }
                }
                for (v in 1..n) {
                    if (seen[v].size > 1) {
                        conflicts.addAll(seen[v])
                    }
                }
            }
        }

        return conflicts
    }

    /**
     * Picks the best next empty cell for a human-friendly hint (prefers cells with most filled peers).
     */
    fun pickNextHintCell(
        original: Array<IntArray>,
        revealed: Set<Pair<Int, Int>>,
        layout: SudokuLayout = SudokuLayout.defaultForSize(original.size)
    ): Pair<Int, Int>? {
        val n = layout.size
        val current = Array(n) { r ->
            IntArray(n) { c ->
                when {
                    r < original.size && c < original[r].size && original[r][c] in 1..n -> original[r][c]
                    (r to c) in revealed -> 1
                    else -> 0
                }
            }
        }
        val emptyCells = mutableListOf<Pair<Int, Int>>()
        for (r in 0 until n) {
            for (c in 0 until n) {
                if (current[r][c] == 0) emptyCells.add(r to c)
            }
        }
        if (emptyCells.isEmpty()) return null

        return emptyCells.maxByOrNull { (r, c) ->
            var filled = 0
            for (i in 0 until n) {
                if (current[r][i] != 0) filled++
                if (current[i][c] != 0) filled++
            }
            val br = (r / layout.boxRows) * layout.boxRows
            val bc = (c / layout.boxCols) * layout.boxCols
            for (dr in 0 until layout.boxRows) {
                for (dc in 0 until layout.boxCols) {
                    if (current[br + dr][bc + dc] != 0) filled++
                }
            }
            filled
        }
    }

    fun isValidComplete(
        grid: Array<IntArray>,
        layout: SudokuLayout = SudokuLayout.defaultForSize(grid.size)
    ): Boolean {
        val n = layout.size
        if (grid.size != n || grid.any { it.size != n }) return false
        for (r in 0 until n) {
            for (c in 0 until n) {
                if (grid[r][c] !in 1..n) return false
            }
        }
        return findConflicts(grid, layout).isEmpty()
    }

    private fun countClues(grid: Array<IntArray>, n: Int): Int {
        var c = 0
        for (r in 0 until n) {
            for (col in 0 until n) {
                if (grid[r][col] in 1..n) c++
            }
        }
        return c
    }

    private class SolverState(
        val layout: SudokuLayout,
        val n: Int,
        val fullMask: Int,
        val board: Array<IntArray>,
        val rowMask: IntArray,
        val colMask: IntArray,
        val boxMask: IntArray,
        val trailR: IntArray,
        val trailC: IntArray,
        val trailB: IntArray,
        val trailBit: IntArray,
        val steps: IntArray,
        val maxSteps: Int
    ) {
        private var trailSize = 0

        private fun assign(r: Int, c: Int, digit: Int): Boolean {
            val bit = 1 shl (digit - 1)
            val b = layout.boxIndex(r, c)
            if ((rowMask[r] and bit) != 0 || (colMask[c] and bit) != 0 || (boxMask[b] and bit) != 0) {
                return false
            }
            board[r][c] = digit
            rowMask[r] = rowMask[r] or bit
            colMask[c] = colMask[c] or bit
            boxMask[b] = boxMask[b] or bit
            trailR[trailSize] = r
            trailC[trailSize] = c
            trailB[trailSize] = b
            trailBit[trailSize] = bit
            trailSize++
            return true
        }

        private fun undoTo(mark: Int) {
            while (trailSize > mark) {
                trailSize--
                val r = trailR[trailSize]
                val c = trailC[trailSize]
                val b = trailB[trailSize]
                val invBit = trailBit[trailSize].inv()
                board[r][c] = 0
                rowMask[r] = rowMask[r] and invBit
                colMask[c] = colMask[c] and invBit
                boxMask[b] = boxMask[b] and invBit
            }
        }

        /**
         * Applies naked-single propagation iteratively. On larger grids (n >= 10),
         * also applies hidden-single propagation inside rows, columns, and boxes.
         */
        private fun propagate(): Boolean {
            var changed = true
            while (changed) {
                changed = false
                // Naked singles
                for (r in 0 until n) {
                    val rm = rowMask[r]
                    for (c in 0 until n) {
                        if (board[r][c] == 0) {
                            val b = layout.boxIndex(r, c)
                            val avail = fullMask and (rm or colMask[c] or boxMask[b]).inv()
                            if (avail == 0) return false
                            if ((avail and (avail - 1)) == 0) {
                                val digit = Integer.numberOfTrailingZeros(avail) + 1
                                if (!assign(r, c, digit)) return false
                                changed = true
                            }
                        }
                    }
                }
                if (changed || n <= 9) continue

                // Hidden singles for larger grids (10x10, 12x12, 16x16)
                if (!propagateHiddenSinglesRows()) return false
                if (!propagateHiddenSinglesCols()) return false
                if (!propagateHiddenSinglesBoxes()) return false
                // Re-loop if any hidden single was placed by checking trail growth
                // (tracked via helper boolean returns)
                if (lastHiddenChanged) changed = true
            }
            return true
        }

        private var lastHiddenChanged = false

        private fun propagateHiddenSinglesRows(): Boolean {
            lastHiddenChanged = false
            for (r in 0 until n) {
                val missing = fullMask and rowMask[r].inv()
                if (missing == 0) continue
                var dMask = missing
                while (dMask != 0) {
                    val bit = dMask and -dMask
                    dMask = dMask and bit.inv()
                    var count = 0
                    var lastC = -1
                    for (c in 0 until n) {
                        if (board[r][c] == 0) {
                            val b = layout.boxIndex(r, c)
                            if (((colMask[c] or boxMask[b]) and bit) == 0) {
                                count++
                                lastC = c
                                if (count > 1) break
                            }
                        }
                    }
                    if (count == 0) return false
                    if (count == 1) {
                        val digit = Integer.numberOfTrailingZeros(bit) + 1
                        if (!assign(r, lastC, digit)) return false
                        lastHiddenChanged = true
                    }
                }
            }
            return true
        }

        private fun propagateHiddenSinglesCols(): Boolean {
            for (c in 0 until n) {
                val missing = fullMask and colMask[c].inv()
                if (missing == 0) continue
                var dMask = missing
                while (dMask != 0) {
                    val bit = dMask and -dMask
                    dMask = dMask and bit.inv()
                    var count = 0
                    var lastR = -1
                    for (r in 0 until n) {
                        if (board[r][c] == 0) {
                            val b = layout.boxIndex(r, c)
                            if (((rowMask[r] or boxMask[b]) and bit) == 0) {
                                count++
                                lastR = r
                                if (count > 1) break
                            }
                        }
                    }
                    if (count == 0) return false
                    if (count == 1) {
                        val digit = Integer.numberOfTrailingZeros(bit) + 1
                        if (!assign(lastR, c, digit)) return false
                        lastHiddenChanged = true
                    }
                }
            }
            return true
        }

        private fun propagateHiddenSinglesBoxes(): Boolean {
            val brCount = layout.boxesPerCol
            val bcCount = layout.boxesPerRow
            for (br in 0 until brCount) {
                val rStart = br * layout.boxRows
                for (bc in 0 until bcCount) {
                    val cStart = bc * layout.boxCols
                    val bIdx = br * bcCount + bc
                    val missing = fullMask and boxMask[bIdx].inv()
                    if (missing == 0) continue
                    var dMask = missing
                    while (dMask != 0) {
                        val bit = dMask and -dMask
                        dMask = dMask and bit.inv()
                        var count = 0
                        var lastR = -1
                        var lastC = -1
                        outer@ for (r in rStart until rStart + layout.boxRows) {
                            for (c in cStart until cStart + layout.boxCols) {
                                if (board[r][c] == 0 && ((rowMask[r] or colMask[c]) and bit) == 0) {
                                    count++
                                    lastR = r
                                    lastC = c
                                    if (count > 1) break@outer
                                }
                            }
                        }
                        if (count == 0) return false
                        if (count == 1) {
                            val digit = Integer.numberOfTrailingZeros(bit) + 1
                            if (!assign(lastR, lastC, digit)) return false
                            lastHiddenChanged = true
                        }
                    }
                }
            }
            return true
        }

        fun search(): Boolean {
            if (++steps[0] > maxSteps) return false
            val mark = trailSize

            if (n >= 10) {
                if (!propagate()) {
                    undoTo(mark)
                    return false
                }
            }

            var bestR = -1
            var bestC = -1
            var bestMask = 0
            var bestCount = n + 1

            for (r in 0 until n) {
                val rm = rowMask[r]
                for (c in 0 until n) {
                    if (board[r][c] == 0) {
                        val b = layout.boxIndex(r, c)
                        val avail = fullMask and (rm or colMask[c] or boxMask[b]).inv()
                        val count = Integer.bitCount(avail)
                        if (count == 0) {
                            undoTo(mark)
                            return false
                        }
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

            var mask = bestMask
            while (mask != 0) {
                val lsb = mask and -mask
                val digit = Integer.numberOfTrailingZeros(lsb) + 1
                mask = mask and lsb.inv()

                val branchMark = trailSize
                if (assign(bestR, bestC, digit) && search()) {
                    return true
                }
                undoTo(branchMark)
            }

            undoTo(mark)
            return false
        }
    }
}
