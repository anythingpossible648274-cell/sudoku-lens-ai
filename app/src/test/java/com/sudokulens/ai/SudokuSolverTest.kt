package com.sudokulens.ai

import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.solver.SudokuSolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SudokuSolverTest {

    @Test
    fun solvesClassicPuzzle() {
        val puzzle = arrayOf(
            intArrayOf(5, 3, 0, 0, 7, 0, 0, 0, 0),
            intArrayOf(6, 0, 0, 1, 9, 5, 0, 0, 0),
            intArrayOf(0, 9, 8, 0, 0, 0, 0, 6, 0),
            intArrayOf(8, 0, 0, 0, 6, 0, 0, 0, 3),
            intArrayOf(4, 0, 0, 8, 0, 3, 0, 0, 1),
            intArrayOf(7, 0, 0, 0, 2, 0, 0, 0, 6),
            intArrayOf(0, 6, 0, 0, 0, 0, 2, 8, 0),
            intArrayOf(0, 0, 0, 4, 1, 9, 0, 0, 5),
            intArrayOf(0, 0, 0, 0, 8, 0, 0, 7, 9)
        )
        val res = SudokuSolver.solve(puzzle)
        assertTrue(res.success)
        assertNotNull(res.solved)
        assertTrue(SudokuSolver.isValidComplete(res.solved!!))
        assertEquals(4, res.solved!![0][2])
        assertEquals(3, res.solved!![8][0])
    }

    @Test
    fun solvesExtremeAiEscargot() {
        val escargot = arrayOf(
            intArrayOf(1, 0, 0, 0, 0, 7, 0, 9, 0),
            intArrayOf(0, 3, 0, 0, 2, 0, 0, 0, 8),
            intArrayOf(0, 0, 9, 6, 0, 0, 5, 0, 0),
            intArrayOf(0, 0, 5, 3, 0, 0, 9, 0, 0),
            intArrayOf(0, 1, 0, 0, 8, 0, 0, 0, 2),
            intArrayOf(6, 0, 0, 0, 0, 4, 0, 0, 0),
            intArrayOf(3, 0, 0, 0, 0, 0, 0, 1, 0),
            intArrayOf(0, 4, 0, 0, 0, 0, 0, 0, 7),
            intArrayOf(0, 0, 7, 0, 0, 0, 3, 0, 0)
        )
        val res = SudokuSolver.solve(escargot)
        assertTrue("AI Escargot should solve", res.success)
        assertTrue(SudokuSolver.isValidComplete(res.solved!!))
    }

    @Test
    fun solvesUserScreenshot2x3Puzzle() {
        // Exact 6x6 (2 rows x 3 cols per box) board from user screenshot
        val layout = SudokuLayout(2, 3)
        val puzzle = arrayOf(
            intArrayOf(0, 1, 0, 3, 0, 5),
            intArrayOf(3, 0, 0, 0, 2, 1),
            intArrayOf(6, 3, 2, 1, 5, 0),
            intArrayOf(5, 4, 1, 2, 0, 0),
            intArrayOf(0, 5, 3, 6, 4, 2),
            intArrayOf(4, 0, 0, 0, 1, 3)
        )
        val res = SudokuSolver.solve(puzzle, layout)
        assertTrue("2x3 puzzle should solve", res.success)
        assertEquals(layout, res.layout)
        assertTrue(SudokuSolver.isValidComplete(res.solved!!, layout))

        // Confirm it conflicts if wrongly treated as 3x2
        val wrongConflicts = SudokuSolver.findConflicts(puzzle, SudokuLayout(3, 2))
        assertFalse("3x2 orientation should conflict on this 2x3 board", wrongConflicts.isEmpty())
    }

    @Test
    fun resolveBestLayoutAutoCorrects2x3Vs3x2() {
        val puzzle2x3 = arrayOf(
            intArrayOf(0, 1, 0, 3, 0, 5),
            intArrayOf(3, 0, 0, 0, 2, 1),
            intArrayOf(6, 3, 2, 1, 5, 0),
            intArrayOf(5, 4, 1, 2, 0, 0),
            intArrayOf(0, 5, 3, 6, 4, 2),
            intArrayOf(4, 0, 0, 0, 1, 3)
        )
        // Intentionally pass wrong orientation (3x2) as preferred
        val (resolved, outcome) = SudokuSolver.resolveBestLayout(puzzle2x3, SudokuLayout(3, 2))
        assertTrue(outcome.success)
        assertEquals(SudokuLayout(2, 3), resolved)
        assertTrue(SudokuSolver.isValidComplete(outcome.solved!!, resolved))
    }

    @Test
    fun solves3x2VerticalBoxPuzzle() {
        val layout = SudokuLayout(3, 2)
        // Base valid 6x6 (3x2 box) solution: val = (r * 2 + r / 3 + c) % 6 + 1
        val full = Array(6) { r -> IntArray(6) { c -> ((r * 2 + r / 3 + c) % 6) + 1 } }
        assertTrue(SudokuSolver.isValidComplete(full, layout))
        // Blank out half the cells
        val puzzle = Array(6) { r -> IntArray(6) { c -> if ((r + c) % 2 == 0) full[r][c] else 0 } }
        val res = SudokuSolver.solve(puzzle, layout)
        assertTrue("3x2 puzzle should solve", res.success)
        assertTrue(SudokuSolver.isValidComplete(res.solved!!, layout))
    }

    @Test
    fun solves2x2MiniPuzzle() {
        val layout = SudokuLayout(2, 2)
        val puzzle = arrayOf(
            intArrayOf(1, 0, 0, 4),
            intArrayOf(0, 4, 1, 0),
            intArrayOf(0, 1, 4, 0),
            intArrayOf(4, 0, 0, 1)
        )
        val res = SudokuSolver.solve(puzzle, layout)
        assertTrue(res.success)
        assertTrue(SudokuSolver.isValidComplete(res.solved!!, layout))
    }

    @Test
    fun solves2x4And4x2Puzzles() {
        for (layout in listOf(SudokuLayout(2, 4), SudokuLayout(4, 2))) {
            val n = layout.size
            val full = Array(n) { r ->
                IntArray(n) { c -> ((r * layout.boxCols + r / layout.boxRows + c) % n) + 1 }
            }
            assertTrue("Generated ${layout.label} full grid should be valid", SudokuSolver.isValidComplete(full, layout))
            val puzzle = Array(n) { r -> IntArray(n) { c -> if ((r + c) % 2 == 0) full[r][c] else 0 } }
            val res = SudokuSolver.solve(puzzle, layout)
            assertTrue("${layout.label} should solve", res.success)
            assertTrue(SudokuSolver.isValidComplete(res.solved!!, layout))
        }
    }

    @Test
    fun solves4x3And3x4TwelveByTwelvePuzzles() {
        for (layout in listOf(SudokuLayout(4, 3), SudokuLayout(3, 4))) {
            val n = layout.size
            val full = Array(n) { r ->
                IntArray(n) { c -> ((r * layout.boxCols + r / layout.boxRows + c) % n) + 1 }
            }
            assertTrue("Generated ${layout.label} full grid should be valid", SudokuSolver.isValidComplete(full, layout))
            // Keep ~45% clues
            val puzzle = Array(n) { r -> IntArray(n) { c -> if ((r * 3 + c) % 5 < 2) 0 else full[r][c] } }
            val res = SudokuSolver.solve(puzzle, layout)
            assertTrue("${layout.label} should solve", res.success)
            assertTrue(SudokuSolver.isValidComplete(res.solved!!, layout))
        }
    }

    @Test
    fun solves4x4SixteenBySixteenPuzzle() {
        val layout = SudokuLayout(4, 4)
        val n = layout.size
        val full = Array(n) { r ->
            IntArray(n) { c -> ((r * layout.boxCols + r / layout.boxRows + c) % n) + 1 }
        }
        assertTrue(SudokuSolver.isValidComplete(full, layout))
        val puzzle = Array(n) { r -> IntArray(n) { c -> if ((r + c) % 3 == 0) 0 else full[r][c] } }
        val res = SudokuSolver.solve(puzzle, layout)
        assertTrue("16x16 (4x4) should solve", res.success)
        assertTrue(SudokuSolver.isValidComplete(res.solved!!, layout))
    }

    @Test
    fun detectsDuplicateConflicts() {
        val bad = arrayOf(
            intArrayOf(5, 5, 0, 0, 7, 0, 0, 0, 0),
            intArrayOf(6, 0, 0, 1, 9, 5, 0, 0, 0),
            intArrayOf(0, 9, 8, 0, 0, 0, 0, 6, 0),
            intArrayOf(8, 0, 0, 0, 6, 0, 0, 0, 3),
            intArrayOf(4, 0, 0, 8, 0, 3, 0, 0, 1),
            intArrayOf(7, 0, 0, 0, 2, 0, 0, 0, 6),
            intArrayOf(0, 6, 0, 0, 0, 0, 2, 8, 0),
            intArrayOf(0, 0, 0, 4, 1, 9, 0, 0, 5),
            intArrayOf(0, 0, 0, 0, 8, 0, 0, 7, 9)
        )
        val res = SudokuSolver.solve(bad)
        assertFalse(res.success)
        assertTrue((0 to 0) in res.conflicts)
        assertTrue((0 to 1) in res.conflicts)
    }

    @Test
    fun rejectsTooFewClues() {
        val empty = Array(9) { IntArray(9) }
        empty[0][0] = 5
        val res = SudokuSolver.solve(empty)
        assertFalse(res.success)
        assertNotNull(res.errorMessage)
    }

    @Test
    fun picksNextHintCell() {
        val puzzle = Array(9) { IntArray(9) }
        puzzle[0][0] = 1
        puzzle[0][1] = 2
        val hint = SudokuSolver.pickNextHintCell(puzzle, emptySet())
        assertNotNull(hint)

        val mini = Array(6) { IntArray(6) }
        mini[0][0] = 1
        val miniHint = SudokuSolver.pickNextHintCell(mini, emptySet(), SudokuLayout(2, 3))
        assertNotNull(miniHint)
        assertTrue(miniHint!!.first in 0..5 && miniHint.second in 0..5)
    }

    @Test
    fun parsesNumericAndHexSymbols() {
        assertEquals(6, SudokuLayout.parseSymbol("6", 6))
        assertEquals(0, SudokuLayout.parseSymbol("7", 6))
        assertEquals(10, SudokuLayout.parseSymbol("10", 12))
        assertEquals(12, SudokuLayout.parseSymbol("12", 12))
        assertEquals(10, SudokuLayout.parseSymbol("A", 12))
        assertEquals(12, SudokuLayout.parseSymbol("c", 12))
        assertEquals(16, SudokuLayout.parseSymbol("G", 16))
        assertEquals(0, SudokuLayout.parseSymbol("G", 12))
    }
}
