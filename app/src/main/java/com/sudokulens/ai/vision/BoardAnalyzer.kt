package com.sudokulens.ai.vision

import android.graphics.Bitmap
import android.graphics.RectF
import com.sudokulens.ai.data.AppSettings
import com.sudokulens.ai.model.DetectedBoard
import com.sudokulens.ai.model.ReaderMode
import com.sudokulens.ai.model.SolveOutcome
import com.sudokulens.ai.solver.SudokuSolver

/**
 * Orchestrates board detection & solving across AI Vision (Gemini / Custom Server)
 * and Offline ML Kit OCR, always verifying mathematically with SudokuSolver.
 */
object BoardAnalyzer {

    data class AnalysisResult(
        val board: DetectedBoard?,
        val solveOutcome: SolveOutcome?,
        val note: String
    )

    fun analyzeAndSolve(
        screenshot: Bitmap,
        settings: AppSettings,
        manualBounds: RectF?
    ): AnalysisResult {
        return when (settings.readerMode) {
            ReaderMode.GEMINI_AI -> runSingle(
                reader = { GeminiVisionReader.readWithGemini(screenshot, settings, manualBounds) },
                fallbackNote = "Gemini AI failed"
            )
            ReaderMode.CUSTOM_SERVER -> runSingle(
                reader = { GeminiVisionReader.readWithCustomServer(screenshot, settings, manualBounds) },
                fallbackNote = "Custom Server failed"
            )
            ReaderMode.ON_DEVICE -> runSingle(
                reader = { MlKitBoardReader.readBoard(screenshot, manualBounds) },
                fallbackNote = "Offline OCR failed"
            )
            ReaderMode.AUTO -> runAuto(screenshot, settings, manualBounds)
        }
    }

    private fun runAuto(
        screenshot: Bitmap,
        settings: AppSettings,
        manualBounds: RectF?
    ): AnalysisResult {
        var bestBoard: DetectedBoard? = null
        var bestOutcome: SolveOutcome? = null
        var lastError = ""

        // 1) Try Custom Server first if configured
        if (settings.customEndpointUrl.isNotEmpty()) {
            val res = GeminiVisionReader.readWithCustomServer(screenshot, settings, manualBounds)
            if (res.isSuccess) {
                val b = res.getOrThrow()
                val outcome = SudokuSolver.solve(b.grid)
                if (outcome.success) {
                    return AnalysisResult(b, outcome, "Solved via Custom Server AI (${outcome.elapsedMs}ms)")
                }
                bestBoard = b
                bestOutcome = outcome
            } else {
                lastError = res.exceptionOrNull()?.message.orEmpty()
            }
        }

        // 2) Try Gemini Vision AI if key is configured
        if (settings.geminiApiKey.isNotEmpty()) {
            val res = GeminiVisionReader.readWithGemini(screenshot, settings, manualBounds)
            if (res.isSuccess) {
                val b = res.getOrThrow()
                val outcome = SudokuSolver.solve(b.grid)
                if (outcome.success) {
                    return AnalysisResult(b, outcome, "Solved via Gemini AI (${outcome.elapsedMs}ms)")
                }
                if (bestBoard == null || b.clueCount > bestBoard.clueCount) {
                    bestBoard = b
                    bestOutcome = outcome
                }
            } else {
                lastError = res.exceptionOrNull()?.message.orEmpty()
            }
        }

        // 3) Fallback to Offline On-Device ML Kit OCR
        val mlRes = MlKitBoardReader.readBoard(screenshot, manualBounds)
        if (mlRes.isSuccess) {
            val b = mlRes.getOrThrow()
            val outcome = SudokuSolver.solve(b.grid)
            if (outcome.success) {
                val prefix = if (bestBoard != null || lastError.isNotEmpty()) {
                    "Solved via Offline ML Kit fallback"
                } else {
                    "Solved via Offline ML Kit"
                }
                return AnalysisResult(b, outcome, "$prefix (${outcome.elapsedMs}ms)")
            }
            if (bestBoard == null) {
                bestBoard = b
                bestOutcome = outcome
            }
        } else if (lastError.isEmpty()) {
            lastError = mlRes.exceptionOrNull()?.message.orEmpty()
        }

        return if (bestBoard != null && bestOutcome != null) {
            AnalysisResult(
                bestBoard,
                bestOutcome,
                bestOutcome.errorMessage ?: "Board read, please tap Edit to fix a misread digit."
            )
        } else {
            AnalysisResult(
                null,
                null,
                lastError.ifEmpty { "Could not read Sudoku board. Try Align or add a Gemini AI key." }
            )
        }
    }

    private fun runSingle(
        reader: () -> Result<DetectedBoard>,
        fallbackNote: String
    ): AnalysisResult {
        val res = reader()
        if (res.isFailure) {
            return AnalysisResult(null, null, res.exceptionOrNull()?.message ?: fallbackNote)
        }
        val board = res.getOrThrow()
        val outcome = SudokuSolver.solve(board.grid)
        val note = if (outcome.success) {
            "Solved via ${board.source} (${outcome.elapsedMs}ms)"
        } else {
            outcome.errorMessage ?: "Could not solve — tap Edit to check digits."
        }
        return AnalysisResult(board, outcome, note)
    }
}
