package com.sudokulens.ai.vision

import android.graphics.Bitmap
import android.graphics.RectF
import com.sudokulens.ai.data.AppSettings
import com.sudokulens.ai.model.DetectedBoard
import com.sudokulens.ai.model.ReaderMode
import com.sudokulens.ai.model.SolveOutcome
import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.solver.SudokuSolver

/**
 * Orchestrates multi-variant board detection & solving across AI Vision (Gemini / Custom Server)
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
        manualBounds: RectF?,
        forcedLayout: SudokuLayout? = null
    ): AnalysisResult {
        return when (settings.readerMode) {
            ReaderMode.GEMINI_AI -> runSingle(
                reader = { GeminiVisionReader.readWithGemini(screenshot, settings, manualBounds, forcedLayout) },
                forcedLayout = forcedLayout,
                fallbackNote = "Gemini AI failed"
            )
            ReaderMode.CUSTOM_SERVER -> runSingle(
                reader = { GeminiVisionReader.readWithCustomServer(screenshot, settings, manualBounds, forcedLayout) },
                forcedLayout = forcedLayout,
                fallbackNote = "Custom Server failed"
            )
            ReaderMode.ON_DEVICE -> runSingle(
                reader = { MlKitBoardReader.readBoard(screenshot, manualBounds, forcedLayout) },
                forcedLayout = forcedLayout,
                fallbackNote = "Offline OCR failed"
            )
            ReaderMode.AUTO -> runAuto(screenshot, settings, manualBounds, forcedLayout)
        }
    }

    private fun runAuto(
        screenshot: Bitmap,
        settings: AppSettings,
        manualBounds: RectF?,
        forcedLayout: SudokuLayout?
    ): AnalysisResult {
        var bestBoard: DetectedBoard? = null
        var bestOutcome: SolveOutcome? = null
        var lastError = ""
        val allowOrientFallback = forcedLayout == null

        // 1) Try Custom Server first if configured
        if (settings.customEndpointUrl.isNotEmpty()) {
            val res = GeminiVisionReader.readWithCustomServer(screenshot, settings, manualBounds, forcedLayout)
            if (res.isSuccess) {
                val b = res.getOrThrow()
                val (resolvedLayout, outcome) = SudokuSolver.resolveBestLayout(b.grid, b.layout, allowOrientFallback)
                val resolvedBoard = if (resolvedLayout != b.layout) b.copy(layout = resolvedLayout) else b
                if (outcome.success) {
                    return AnalysisResult(
                        resolvedBoard,
                        outcome,
                        "Solved ${resolvedLayout.shortLabel} via Custom Server AI (${outcome.elapsedMs}ms)"
                    )
                }
                bestBoard = resolvedBoard
                bestOutcome = outcome
            } else {
                lastError = res.exceptionOrNull()?.message.orEmpty()
            }
        }

        // 2) Try Gemini Vision AI if key is configured
        if (settings.geminiApiKey.isNotEmpty()) {
            val res = GeminiVisionReader.readWithGemini(screenshot, settings, manualBounds, forcedLayout)
            if (res.isSuccess) {
                val b = res.getOrThrow()
                val (resolvedLayout, outcome) = SudokuSolver.resolveBestLayout(b.grid, b.layout, allowOrientFallback)
                val resolvedBoard = if (resolvedLayout != b.layout) b.copy(layout = resolvedLayout) else b
                if (outcome.success) {
                    return AnalysisResult(
                        resolvedBoard,
                        outcome,
                        "Solved ${resolvedLayout.shortLabel} via ${resolvedBoard.source} (${outcome.elapsedMs}ms)"
                    )
                }
                if (bestBoard == null || resolvedBoard.clueCount > bestBoard.clueCount) {
                    bestBoard = resolvedBoard
                    bestOutcome = outcome
                }
            } else {
                lastError = res.exceptionOrNull()?.message.orEmpty()
            }
        }

        // 3) Fallback to Offline On-Device ML Kit OCR
        val mlRes = MlKitBoardReader.readBoard(screenshot, manualBounds, forcedLayout)
        if (mlRes.isSuccess) {
            val b = mlRes.getOrThrow()
            val (resolvedLayout, outcome) = SudokuSolver.resolveBestLayout(b.grid, b.layout, allowOrientFallback)
            val resolvedBoard = if (resolvedLayout != b.layout) b.copy(layout = resolvedLayout) else b
            if (outcome.success) {
                val label = if (bestBoard != null || lastError.isNotEmpty()) {
                    "${resolvedBoard.source} fallback"
                } else {
                    resolvedBoard.source
                }
                return AnalysisResult(
                    resolvedBoard,
                    outcome,
                    "Solved ${resolvedLayout.shortLabel} via $label (${outcome.elapsedMs}ms)"
                )
            }
            if (bestBoard == null) {
                bestBoard = resolvedBoard
                bestOutcome = outcome
            }
        } else if (lastError.isEmpty()) {
            lastError = mlRes.exceptionOrNull()?.message.orEmpty()
        }

        return if (bestBoard != null && bestOutcome != null) {
            AnalysisResult(
                bestBoard,
                bestOutcome,
                bestOutcome.errorMessage ?: "Board read (${bestBoard.layout.label}), tap Edit to fix a misread digit."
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
        forcedLayout: SudokuLayout?,
        fallbackNote: String
    ): AnalysisResult {
        val res = reader()
        if (res.isFailure) {
            return AnalysisResult(null, null, res.exceptionOrNull()?.message ?: fallbackNote)
        }
        val board = res.getOrThrow()
        val (resolvedLayout, outcome) = SudokuSolver.resolveBestLayout(
            board.grid,
            board.layout,
            allowOrientationFallback = forcedLayout == null
        )
        val resolvedBoard = if (resolvedLayout != board.layout) board.copy(layout = resolvedLayout) else board
        val note = if (outcome.success) {
            "Solved ${resolvedLayout.shortLabel} via ${resolvedBoard.source} (${outcome.elapsedMs}ms)"
        } else {
            outcome.errorMessage ?: "Could not solve ${resolvedLayout.label} — tap Edit to check digits."
        }
        return AnalysisResult(resolvedBoard, outcome, note)
    }
}
