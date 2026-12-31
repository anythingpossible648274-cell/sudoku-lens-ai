package com.sudokulens.ai

import com.sudokulens.ai.automation.SudokuAutoFillService
import com.sudokulens.ai.vision.KeypadDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeypadDetectorTest {

    @Test
    fun selectsLargeKeypadButtonsAndIgnoresSmallCountBadges() {
        val candidates = listOf(
            // Main 2x3 keypad buttons (height ~60px)
            KeypadDetector.TokenCandidate(1, 330f, 1750f, 60f),
            KeypadDetector.TokenCandidate(2, 540f, 1750f, 60f),
            KeypadDetector.TokenCandidate(3, 750f, 1750f, 60f),
            KeypadDetector.TokenCandidate(4, 330f, 1950f, 60f),
            KeypadDetector.TokenCandidate(5, 540f, 1950f, 60f),
            KeypadDetector.TokenCandidate(6, 750f, 1950f, 60f),
            // Tiny remaining-count badges underneath buttons (height ~22px)
            KeypadDetector.TokenCandidate(1, 540f, 1810f, 22f),
            KeypadDetector.TokenCandidate(2, 750f, 1810f, 22f),
            // Out-of-range noise
            KeypadDetector.TokenCandidate(9, 100f, 1750f, 60f)
        )

        val picked = KeypadDetector.selectBestButtonCandidates(candidates, maxDigit = 6)
        assertEquals(6, picked.size)
        assertFalse(9 in picked)
        assertEquals(330f, picked[1]!!.first, 0.01f)
        assertEquals(1750f, picked[1]!!.second, 0.01f)
        assertEquals(540f, picked[2]!!.first, 0.01f)
        assertEquals(1750f, picked[2]!!.second, 0.01f)
    }

    @Test
    fun picksTallestCandidateWhenDuplicateExists() {
        val candidates = listOf(
            KeypadDetector.TokenCandidate(5, 100f, 1500f, 24f), // small badge
            KeypadDetector.TokenCandidate(5, 500f, 1850f, 70f), // real button
            KeypadDetector.TokenCandidate(9, 900f, 1850f, 68f)
        )
        val picked = KeypadDetector.selectBestButtonCandidates(candidates, maxDigit = 9)
        assertTrue(5 in picked)
        assertEquals(500f, picked[5]!!.first, 0.01f)
        assertEquals(1850f, picked[5]!!.second, 0.01f)
    }

    @Test
    fun parsesAccessibilityKeypadLabels() {
        assertEquals(1, SudokuAutoFillService.parseKeypadLabel("1", 9))
        assertEquals(6, SudokuAutoFillService.parseKeypadLabel("6", 6))
        assertEquals(5, SudokuAutoFillService.parseKeypadLabel("5\n2", 9)) // digit + remaining count
        assertEquals(12, SudokuAutoFillService.parseKeypadLabel("12", 12))
        assertEquals(10, SudokuAutoFillService.parseKeypadLabel("A", 12))
        assertEquals(0, SudokuAutoFillService.parseKeypadLabel("CLEAR", 9))
        assertEquals(0, SudokuAutoFillService.parseKeypadLabel("Undo", 9))
        assertEquals(0, SudokuAutoFillService.parseKeypadLabel("8", 6))
    }
}
