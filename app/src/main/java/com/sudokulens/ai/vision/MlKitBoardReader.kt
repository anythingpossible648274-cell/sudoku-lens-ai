package com.sudokulens.ai.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.sudokulens.ai.model.DetectedBoard
import java.util.concurrent.TimeUnit
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Offline on-device Sudoku board reader using GridDetector + Google ML Kit Text Recognition.
 * Works completely without internet or an API key.
 */
object MlKitBoardReader {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    fun readBoard(fullScreenshot: Bitmap, overrideBounds: RectF? = null): Result<DetectedBoard> {
        return try {
            val bounds = overrideBounds ?: GridDetector.detectGridBounds(fullScreenshot)
                ?: return Result.failure(
                    IllegalStateException("Could not auto-detect the Sudoku grid. Try tapping Align to frame the board, or add a Gemini AI key.")
                )

            val l = bounds.left.roundToInt().coerceIn(0, fullScreenshot.width - 10)
            val t = bounds.top.roundToInt().coerceIn(0, fullScreenshot.height - 10)
            val r = bounds.right.roundToInt().coerceIn(l + 10, fullScreenshot.width)
            val b = bounds.bottom.roundToInt().coerceIn(t + 10, fullScreenshot.height)

            val crop = Bitmap.createBitmap(fullScreenshot, l, t, r - l, b - t)
            // Prepare a crisp high-contrast version normalized to light background / dark digits
            val prepared = normalizeForOcr(crop)
            val image = InputImage.fromBitmap(prepared, 0)

            val result = Tasks.await(recognizer.process(image), 10, TimeUnit.SECONDS)

            val grid = Array(9) { IntArray(9) }
            val cellW = prepared.width / 9f
            val cellH = prepared.height / 9f

            // Map every recognized symbol/element center to its Sudoku (row, col)
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    for (element in line.elements) {
                        val raw = element.text.trim()
                        if (raw.isEmpty()) continue
                        val box = element.boundingBox ?: continue

                        // If ML Kit returned a single character/digit, place it directly
                        if (raw.length == 1) {
                            val digit = mapCharToDigit(raw[0])
                            if (digit in 1..9) {
                                placeDigit(grid, digit, box.exactCenterX(), box.exactCenterY(), cellW, cellH)
                            }
                        } else {
                            // Prefer symbol-level bounding boxes when available
                            val symbols = element.symbols
                            if (symbols.isNotEmpty()) {
                                for (sym in symbols) {
                                    val ch = sym.text.firstOrNull() ?: continue
                                    val digit = mapCharToDigit(ch)
                                    val sb = sym.boundingBox ?: continue
                                    if (digit in 1..9) {
                                        placeDigit(grid, digit, sb.exactCenterX(), sb.exactCenterY(), cellW, cellH)
                                    }
                                }
                            } else {
                                // Distribute characters evenly across element width
                                val charW = box.width().toFloat() / raw.length.toFloat()
                                raw.forEachIndexed { idx, ch ->
                                    val digit = mapCharToDigit(ch)
                                    if (digit in 1..9) {
                                        val cx = box.left + (idx + 0.5f) * charW
                                        placeDigit(grid, digit, cx, box.exactCenterY(), cellW, cellH)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Secondary pass: inspect any still-empty cells that contain significant ink
            // (handles thin isolated digits like '1' or '7' that full-page OCR sometimes skips)
            fillMissedCells(prepared, grid, cellW, cellH)

            crop.recycle()
            if (prepared !== crop) prepared.recycle()

            val board = DetectedBoard(
                grid = grid,
                bounds = RectF(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat()),
                source = "Offline ML Kit"
            )
            Result.success(board)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun placeDigit(
        grid: Array<IntArray>,
        digit: Int,
        cx: Float,
        cy: Float,
        cellW: Float,
        cellH: Float
    ) {
        val col = floor(cx / cellW).toInt()
        val row = floor(cy / cellH).toInt()
        if (row in 0..8 && col in 0..8 && grid[row][col] == 0) {
            grid[row][col] = digit
        }
    }

    private fun fillMissedCells(
        prepared: Bitmap,
        grid: Array<IntArray>,
        cellW: Float,
        cellH: Float
    ) {
        var checked = 0
        for (r in 0 until 9) {
            for (c in 0 until 9) {
                if (grid[r][c] != 0 || checked >= 20) continue
                val padX = cellW * 0.16f
                val padY = cellH * 0.16f
                val cl = (c * cellW + padX).roundToInt().coerceIn(0, prepared.width - 8)
                val ct = (r * cellH + padY).roundToInt().coerceIn(0, prepared.height - 8)
                val cr = ((c + 1) * cellW - padX).roundToInt().coerceIn(cl + 8, prepared.width)
                val cb = ((r + 1) * cellH - padY).roundToInt().coerceIn(ct + 8, prepared.height)

                val cw = cr - cl
                val ch = cb - ct
                val cellPixels = IntArray(cw * ch)
                prepared.getPixels(cellPixels, 0, cw, cl, ct, cw, ch)

                var darkCount = 0
                for (p in cellPixels) {
                    val lum = ((p shr 16) and 0xFF)
                    if (lum < 140) darkCount++
                }
                val inkRatio = darkCount.toFloat() / cellPixels.size.toFloat()
                if (inkRatio in 0.035f..0.48f) {
                    checked++
                    // Upscale cell with white border so ML Kit loves it
                    val cellBmp = Bitmap.createBitmap(prepared, cl, ct, cw, ch)
                    val padded = Bitmap.createBitmap(cw + 40, ch + 40, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(padded)
                    canvas.drawColor(Color.WHITE)
                    canvas.drawBitmap(cellBmp, 20f, 20f, null)
                    cellBmp.recycle()

                    val scaled = Bitmap.createScaledBitmap(padded, 140, 140, true)
                    padded.recycle()

                    try {
                        val res = Tasks.await(
                            recognizer.process(InputImage.fromBitmap(scaled, 0)),
                            2,
                            TimeUnit.SECONDS
                        )
                        val txt = res.text.trim()
                        val digit = txt.firstOrNull { mapCharToDigit(it) in 1..9 }
                            ?.let { mapCharToDigit(it) } ?: 0
                        if (digit in 1..9) {
                            grid[r][c] = digit
                        }
                    } catch (_: Exception) {
                        // Ignore single-cell timeout
                    } finally {
                        scaled.recycle()
                    }
                }
            }
        }
    }

    /**
     * Converts crop to grayscale and auto-inverts dark-mode Sudoku boards so digits are
     * dark on a bright background (where ML Kit achieves highest accuracy).
     */
    private fun normalizeForOcr(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        // Measure average luminance using coarse sampling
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
        val avgLum = if (samples > 0) lumSum / samples else 180L
        val invert = avgLum < 115L

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cm = ColorMatrix().apply { setSaturation(0f) }
        if (invert) {
            val inv = ColorMatrix(
                floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(inv)
        }
        val contrast = 1.25f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val boost = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        cm.postConcat(boost)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun mapCharToDigit(ch: Char): Int = when (ch) {
        in '1'..'9' -> ch - '0'
        'l', 'I', '|', '!', 'i' -> 1
        'Z', 'z' -> 2
        'S', 's' -> 5
        'G' -> 6
        'B' -> 8
        'g', 'q' -> 9
        else -> 0
    }
}
