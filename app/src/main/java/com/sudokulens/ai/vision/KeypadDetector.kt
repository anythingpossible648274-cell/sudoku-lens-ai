package com.sudokulens.ai.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.sudokulens.ai.automation.SudokuAutoFillService
import com.sudokulens.ai.data.AppSettings
import com.sudokulens.ai.model.SudokuLayout
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 3-tier bottom keypad button locator for Auto-Fill:
 * 1) Accessibility UI tree (instant, 0ms, works on native Android Sudoku apps)
 * 2) On-device ML Kit OCR on the bottom region below the board (offline, handles dark/canvas games)
 * 3) Gemini Vision AI fallback (if API key is configured and any needed digit is still missing)
 */
object KeypadDetector {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    data class TokenCandidate(
        val digit: Int,
        val centerX: Float,
        val centerY: Float,
        val height: Float
    )

    data class KeypadResult(
        val buttons: Map<Int, PointF>,
        val source: String
    )

    fun detectKeypad(
        screenshot: Bitmap?,
        boardBounds: RectF,
        neededDigits: Set<Int>,
        maxDigit: Int,
        settings: AppSettings,
        screenW: Int,
        screenH: Int,
        ignorePackage: String
    ): KeypadResult {
        val merged = mutableMapOf<Int, PointF>()
        val sources = mutableListOf<String>()

        // Tier 1: Accessibility node tree (fast & pixel-exact on native buttons)
        val treeService = SudokuAutoFillService.instance
        if (treeService != null) {
            val treeButtons = treeService.findKeypadButtonsFromTree(
                boardBottom = boardBounds.bottom,
                maxDigit = maxDigit,
                screenW = screenW,
                screenH = screenH,
                ignorePackage = ignorePackage
            )
            if (treeButtons.isNotEmpty()) {
                merged.putAll(treeButtons)
                sources.add("UI tree")
            }
            if (neededDigits.all { it in merged }) {
                return KeypadResult(merged, "UI tree")
            }
        }

        // Crop strictly below the Sudoku board down to above the bottom gesture bar
        val bottomCropInfo = screenshot?.let { cropBelowBoard(it, boardBounds) }

        // Tier 2: Offline ML Kit OCR on normalized bottom keypad crop
        if (bottomCropInfo != null) {
            val (crop, cropTop) = bottomCropInfo
            val ocrButtons = detectWithMlKit(crop, cropTop, maxDigit)
            var added = 0
            for ((d, pt) in ocrButtons) {
                if (d !in merged) {
                    merged[d] = pt
                    added++
                }
            }
            if (added > 0) sources.add("OCR")

            // Tier 3: Gemini Vision AI fallback if key is set and any needed digit is missing
            val missingAfterOcr = neededDigits.filter { it !in merged }
            if (missingAfterOcr.isNotEmpty() && settings.geminiApiKey.isNotEmpty()) {
                val aiRes = GeminiVisionReader.locateKeypadButtons(crop, cropTop, maxDigit, settings)
                if (aiRes.isSuccess) {
                    var aiAdded = 0
                    for ((d, pt) in aiRes.getOrThrow()) {
                        if (d !in merged || d in missingAfterOcr) {
                            merged[d] = pt
                            aiAdded++
                        }
                    }
                    if (aiAdded > 0) sources.add("Gemini AI")
                }
            }
            crop.recycle()
        }

        return KeypadResult(
            buttons = merged,
            source = sources.joinToString("+").ifEmpty { "none" }
        )
    }

    /**
     * Pure-Kotlin candidate selector: filters out tiny remaining-count badges (like small "1"
     * beneath a big "5" or "9" button) and picks the tallest/clearest button per digit.
     */
    fun selectBestButtonCandidates(
        candidates: List<TokenCandidate>,
        maxDigit: Int
    ): Map<Int, Pair<Float, Float>> {
        val valid = candidates.filter { it.digit in 1..maxDigit && it.height > 0f }
        if (valid.isEmpty()) return emptyMap()

        val sortedHeights = valid.map { it.height }.sorted()
        // Use 75th-percentile height as reference so a single oversized ad numeral doesn't skew filtering
        val refH = sortedHeights[((sortedHeights.size - 1) * 0.75f).roundToInt().coerceIn(0, sortedHeights.lastIndex)]
        val minAllowedH = refH * 0.58f

        val primary = valid.filter { it.height >= minAllowedH }
        val pool = if (primary.isNotEmpty()) primary else valid

        val bestByDigit = mutableMapOf<Int, TokenCandidate>()
        for (c in pool) {
            val prev = bestByDigit[c.digit]
            if (prev == null || c.height > prev.height) {
                bestByDigit[c.digit] = c
            }
        }
        return bestByDigit.mapValues { (_, c) -> c.centerX to c.centerY }
    }

    private fun cropBelowBoard(full: Bitmap, boardBounds: RectF): Pair<Bitmap, Int>? {
        val top = (boardBounds.bottom + 6f).roundToInt().coerceIn(0, full.height - 40)
        val bottom = (full.height * 0.96f).roundToInt().coerceIn(top + 40, full.height)
        val h = bottom - top
        if (h < 40 || full.width < 100) return null
        val crop = Bitmap.createBitmap(full, 0, top, full.width, h)
        return crop to top
    }

    private fun detectWithMlKit(crop: Bitmap, cropTop: Int, maxDigit: Int): Map<Int, PointF> {
        val normalized = normalizeForOcr(crop)
        return try {
            val result = Tasks.await(
                recognizer.process(InputImage.fromBitmap(normalized, 0)),
                6,
                TimeUnit.SECONDS
            )
            val candidates = mutableListOf<TokenCandidate>()
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    for (element in line.elements) {
                        val raw = element.text.trim()
                        val box = element.boundingBox ?: continue
                        if (raw.isEmpty()) continue

                        // Multi-digit keypad value (e.g. "10".."16")
                        if (maxDigit > 9 && raw.length == 2) {
                            val num = SudokuLayout.parseSymbol(raw, maxDigit)
                            if (num in 10..maxDigit) {
                                candidates.add(
                                    TokenCandidate(
                                        num,
                                        box.exactCenterX(),
                                        cropTop + box.exactCenterY(),
                                        box.height().toFloat()
                                    )
                                )
                                continue
                            }
                        }

                        if (raw.length == 1) {
                            val d = mapKeypadChar(raw[0], maxDigit)
                            if (d in 1..maxDigit) {
                                candidates.add(
                                    TokenCandidate(
                                        d,
                                        box.exactCenterX(),
                                        cropTop + box.exactCenterY(),
                                        box.height().toFloat()
                                    )
                                )
                            }
                        } else if (element.symbols.isNotEmpty()) {
                            for (sym in element.symbols) {
                                val ch = sym.text.firstOrNull() ?: continue
                                val sb = sym.boundingBox ?: continue
                                val d = mapKeypadChar(ch, maxDigit)
                                if (d in 1..maxDigit) {
                                    candidates.add(
                                        TokenCandidate(
                                            d,
                                            sb.exactCenterX(),
                                            cropTop + sb.exactCenterY(),
                                            sb.height().toFloat()
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
            selectBestButtonCandidates(candidates, maxDigit)
                .mapValues { (_, xy) -> PointF(xy.first, xy.second) }
        } catch (_: Exception) {
            emptyMap()
        } finally {
            normalized.recycle()
        }
    }

    private fun mapKeypadChar(ch: Char, maxDigit: Int): Int {
        val d = when (ch) {
            in '1'..'9' -> ch - '0'
            'l', 'I', '|' -> 1
            'Z', 'z' -> 2
            'S', 's' -> 5
            'B' -> 8
            in 'A'..'G' -> if (maxDigit > 9) 10 + (ch - 'A') else 0
            in 'a'..'g' -> if (maxDigit > 9) 10 + (ch - 'a') else 0
            else -> 0
        }
        return if (d in 1..maxDigit) d else 0
    }

    private fun normalizeForOcr(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        var lumSum = 0L
        var samples = 0
        val step = (w / 24).coerceAtLeast(1)
        for (y in 0 until h step step) {
            for (x in 0 until w step step) {
                val p = src.getPixel(x, y)
                val lum = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                lumSum += lum
                samples++
            }
        }
        val invert = (if (samples > 0) lumSum / samples else 180L) < 120L

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cm = ColorMatrix().apply { setSaturation(0f) }
        if (invert) {
            cm.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        -1f, 0f, 0f, 0f, 255f,
                        0f, -1f, 0f, 0f, 255f,
                        0f, 0f, -1f, 0f, 255f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        val c = 1.45f
        val t = (-0.5f * c + 0.5f) * 255f
        cm.postConcat(
            ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        canvas.drawBitmap(src, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        })
        return out
    }
}
