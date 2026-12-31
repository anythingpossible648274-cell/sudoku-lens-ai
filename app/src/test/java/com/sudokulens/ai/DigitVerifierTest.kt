package com.sudokulens.ai

import com.sudokulens.ai.vision.DigitVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DigitVerifierTest {

    private fun parseGlyph(rows: List<String>): Array<BooleanArray> {
        return Array(rows.size) { y ->
            BooleanArray(rows[y].length) { x -> rows[y][x] == '#' }
        }
    }

    private val glyphSix = parseGlyph(
        listOf(
            "....######...",
            "..###........",
            ".##..........",
            ".##..........",
            ".##..........",
            ".##.######...",
            ".####....###.",
            ".###......##.",
            ".##.......##.",
            ".##.......##.",
            ".##.......##.",
            ".###......##.",
            "..###...###..",
            "...######...."
        )
    )

    private val glyphNine = parseGlyph(
        listOf(
            "...######....",
            "..###...###..",
            ".###......##.",
            ".##.......##.",
            ".##.......##.",
            ".##.......##.",
            ".###......##.",
            "..###...####.",
            "...######.##.",
            "..........##.",
            "..........##.",
            ".........##..",
            ".......###...",
            "...#####....."
        )
    )

    private val glyphFive = parseGlyph(
        listOf(
            ".##########..",
            ".##..........",
            ".##..........",
            ".##..........",
            ".##..........",
            ".########....",
            "........###..",
            "..........##.",
            "..........##.",
            "..........##.",
            "##........##.",
            ".###....###..",
            "..########...",
            "....####....."
        )
    )

    private val glyphSeven = parseGlyph(
        listOf(
            "############.",
            "###########..",
            ".........##..",
            "........##...",
            ".......##....",
            ".......##....",
            "......##.....",
            "......##.....",
            ".....##......",
            ".....##......",
            "....##.......",
            "....##.......",
            "...##........",
            "...##........"
        )
    )

    private val glyphEight = parseGlyph(
        listOf(
            "...######....",
            "..##....##...",
            ".##......##..",
            ".##......##..",
            "..##....##...",
            "...######....",
            "..##....##...",
            ".##......##..",
            ".##......##..",
            ".##......##..",
            ".##......##..",
            "..##....##...",
            "...######....",
            "....####....."
        )
    )

    @Test
    fun fixesSixMisreadAsNine() {
        val f = DigitVerifier.extractFeatures(glyphSix)
        assertNotNull(f)
        assertTrue("6 should have bottom hole", f!!.hasBottomHole)
        assertEquals(6, DigitVerifier.verifyDigit(9, f))
        assertEquals(6, DigitVerifier.verifyDigit(6, f))
    }

    @Test
    fun fixesNineMisreadAsSix() {
        val f = DigitVerifier.extractFeatures(glyphNine)
        assertNotNull(f)
        assertTrue("9 should have top hole", f!!.hasTopHole)
        assertEquals(9, DigitVerifier.verifyDigit(6, f))
        assertEquals(9, DigitVerifier.verifyDigit(9, f))
    }

    @Test
    fun fixesFiveMisreadAsSeven() {
        val f = DigitVerifier.extractFeatures(glyphFive)
        assertNotNull(f)
        assertEquals(5, DigitVerifier.verifyDigit(7, f))
        assertEquals(5, DigitVerifier.verifyDigit(5, f))
    }

    @Test
    fun fixesSevenMisreadAsFive() {
        val f = DigitVerifier.extractFeatures(glyphSeven)
        assertNotNull(f)
        assertEquals(7, DigitVerifier.verifyDigit(5, f))
        assertEquals(7, DigitVerifier.verifyDigit(7, f))
    }

    @Test
    fun fixesEightMisreadAsSixOrNineOrThree() {
        val f = DigitVerifier.extractFeatures(glyphEight)
        assertNotNull(f)
        assertTrue("8 should have 2 holes", f!!.holeCount >= 2)
        assertEquals(8, DigitVerifier.verifyDigit(6, f))
        assertEquals(8, DigitVerifier.verifyDigit(9, f))
        assertEquals(8, DigitVerifier.verifyDigit(3, f))
    }

    @Test
    fun pickBestResolvesPassDisagreements() {
        assertEquals(6, DigitVerifier.pickBest(listOf(9, 6), DigitVerifier.extractFeatures(glyphSix)))
        assertEquals(9, DigitVerifier.pickBest(listOf(6, 9), DigitVerifier.extractFeatures(glyphNine)))
        assertEquals(5, DigitVerifier.pickBest(listOf(7, 5), DigitVerifier.extractFeatures(glyphFive)))
        assertEquals(7, DigitVerifier.pickBest(listOf(5, 7), DigitVerifier.extractFeatures(glyphSeven)))
    }
}
