package com.sudokulens.ai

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
    }
}
