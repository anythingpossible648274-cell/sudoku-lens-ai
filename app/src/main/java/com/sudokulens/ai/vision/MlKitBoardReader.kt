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
import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.solver.SudokuSolver
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Multi-variant offline on-device Sudoku board reader:
 * 1) GridDetector locates the board AND detects its size (4×4..16×16) and box type (2×3, 3×3, 4×3, etc.).
 * 2) Per-cell local background removal + Otsu binarization handles dark mode, light mode,
 *    and colored/highlighted cells cleanly.
 * 3) Isolated 128×128 centered glyph OCR cross-checked with full-grid OCR (supports 1..16 & A..G).
 * 4) DigitVerifier (topological holes + stroke geometry) fixes 6<->9, 5<->7, 8, and 1<->7.
 * 5) Orientation fallback + conflict-aware auto-repair tries plausible swaps under the detected layout.
 */
object MlKitBoardReader {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private data class CellGlyph(
        val bitmap128: Bitmap,
        val binary: Array<BooleanArray>,
        val features: DigitVerifier.GlyphFeatures?
    )

    fun readBoard(
        fullScreenshot: Bitmap,
        overrideBounds: RectF? = null,
        forcedLayout: SudokuLayout? = null
    ): Result<DetectedBoard> {
        return try {
            val bounds: RectF
            val detectedLayout: SudokuLayout
            if (overrideBounds != null) {
                bounds = overrideBounds
                detectedLayout = forcedLayout ?: GridDetector.detectLayoutInBounds(fullScreenshot, overrideBounds)
            } else {
                val detected = GridDetector.detectGrid(fullScreenshot)
                    ?: return Result.failure(
                        IllegalStateException("Could not auto-detect the Sudoku grid. Try tapping Align to frame the board, or add a Gemini AI key.")
                    )
                bounds = detected.bounds
                detectedLayout = forcedLayout ?: detected.layout
            }

            val n = detectedLayout.size
            val l = bounds.left.roundToInt().coerceIn(0, fullScreenshot.width - 10)
            val t = bounds.top.roundToInt().coerceIn(0, fullScreenshot.height - 10)
            val r = bounds.right.roundToInt().coerceIn(l + 10, fullScreenshot.width)
            val b = bounds.bottom.roundToInt().coerceIn(t + 10, fullScreenshot.height)

            val crop = Bitmap.createBitmap(fullScreenshot, l, t, r - l, b - t)
            val cellW = crop.width / n.toFloat()
            val cellH = crop.height / n.toFloat()

            // Pass 1: Full-grid OCR (normalized light background / dark ink)
            val fullGrid = runFullGridPass(crop, n, cellW, cellH)

            // Pass 2: Extract clean isolated binary glyph for every non-empty cell
            val finalGrid = Array(n) { IntArray(n) }
            val cellFeatures = Array(n) { arrayOfNulls<DigitVerifier.GlyphFeatures>(n) }
            val perCellReads = Array(n) { IntArray(n) }

            for (row in 0 until n) {
                for (col in 0 until n) {
                    val glyph = extractCleanCellGlyph(crop, row, col, cellW, cellH, n)
                    if (glyph == null) {
                        finalGrid[row][col] = 0
                        continue
                    }
                    cellFeatures[row][col] = glyph.features
                    val cellDigit = recognizeIsolatedDigit(glyph.bitmap128, n)
                    glyph.bitmap128.recycle()
                    perCellReads[row][col] = cellDigit

                    val fullDigit = fullGrid[row][col]
                    val candidates = buildList {
                        if (cellDigit in 1..n) add(cellDigit)
                        if (fullDigit in 1..n) add(fullDigit)
                    }

                    finalGrid[row][col] = when {
                        candidates.isEmpty() -> {
                            // If OCR returned an out-of-range single digit (e.g. 8/9 on a 6×6 board),
                            // map it to its closest legal confusion candidate using glyph geometry.
                            val rawFallback = if (cellDigit > n) cellDigit else if (fullDigit > n) fullDigit else 0
                            remapOutOfRangeDigit(rawFallback, n, glyph.features)
                        }
                        candidates.size == 1 -> verifyWithinRange(candidates[0], n, glyph.features)
                        candidates[0] == candidates[1] -> verifyWithinRange(candidates[0], n, glyph.features)
                        else -> pickBestWithinRange(candidates, n, glyph.features)
                    }
                }
            }

            crop.recycle()

            // Pass 3: Try resolving orientation (e.g. 2×3 ↔ 3×2) if conflicts exist, then conflict auto-repair
            var activeLayout = detectedLayout
            val initialCheck = SudokuSolver.resolveBestLayout(
                finalGrid,
                detectedLayout,
                allowOrientationFallback = forcedLayout == null
            )
            var repairFixes = 0
            if (initialCheck.second.success) {
                activeLayout = initialCheck.first
            } else {
                repairFixes = autoRepairConflicts(finalGrid, activeLayout, cellFeatures, perCellReads, fullGrid)
                if (repairFixes == 0 && forcedLayout == null) {
                    for (alt in SudokuLayout.forSize(n)) {
                        if (alt == activeLayout) continue
                        val altGrid = Array(n) { row -> finalGrid[row].clone() }
                        val altFixes = autoRepairConflicts(altGrid, alt, cellFeatures, perCellReads, fullGrid)
                        if (altFixes > 0 && SudokuSolver.solve(altGrid, alt).success) {
                            for (row in 0 until n) finalGrid[row] = altGrid[row]
                            activeLayout = alt
                            repairFixes = altFixes
                            break
                        }
                    }
                }
            }

            val sourceLabel = if (repairFixes > 0) {
                "Offline ML Kit (Auto-fixed $repairFixes)"
            } else {
                "Offline ML Kit"
            }

            val board = DetectedBoard(
                grid = finalGrid,
                bounds = RectF(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat()),
                source = sourceLabel,
                layout = activeLayout
            )
            Result.success(board)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun verifyWithinRange(digit: Int, maxDigit: Int, f: DigitVerifier.GlyphFeatures?): Int {
        if (digit !in 1..9 || maxDigit > 9 && digit !in 1..9) return digit.coerceIn(0, maxDigit)
        val verified = DigitVerifier.verifyDigit(digit, f)
        return if (verified in 1..maxDigit) verified else digit.coerceIn(0, maxDigit)
    }

    private fun pickBestWithinRange(
        candidates: List<Int>,
        maxDigit: Int,
        f: DigitVerifier.GlyphFeatures?
    ): Int {
        val legal = candidates.filter { it in 1..maxDigit }.distinct()
        if (legal.isEmpty()) return 0
        if (legal.any { it > 9 }) return legal[0]
        val picked = DigitVerifier.pickBest(legal, f)
        return if (picked in 1..maxDigit) picked else legal[0]
    }

    private fun remapOutOfRangeDigit(
        rawDigit: Int,
        maxDigit: Int,
        f: DigitVerifier.GlyphFeatures?
    ): Int {
        if (rawDigit <= maxDigit || rawDigit > 9) return 0
        val legalAlt = DigitVerifier.getConfusionCandidates(rawDigit, f).firstOrNull { it in 1..maxDigit }
        return legalAlt ?: 0
    }

    private fun runFullGridPass(crop: Bitmap, n: Int, cellW: Float, cellH: Float): Array<IntArray> {
        val grid = Array(n) { IntArray(n) }
        val prepared = normalizeForOcr(crop)
        try {
            val result = Tasks.await(
                recognizer.process(InputImage.fromBitmap(prepared, 0)),
                8,
                TimeUnit.SECONDS
            )
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    for (element in line.elements) {
                        val raw = element.text.trim()
                        if (raw.isEmpty()) continue
                        val box = element.boundingBox ?: continue

                        // If board supports 10..16, check if element is a single two-digit value inside one cell
                        if (n > 9 && raw.length == 2 && box.width() < cellW * 1.15f) {
                            val multi = parseToken(raw, n)
                            if (multi in 10..n) {
                                placeDigit(grid, n, multi, box.exactCenterX(), box.exactCenterY(), cellW, cellH)
                                continue
                            }
                        }

                        if (raw.length == 1) {
                            val digit = mapCharToDigit(raw[0], n)
                            if (digit in 1..n) {
                                placeDigit(grid, n, digit, box.exactCenterX(), box.exactCenterY(), cellW, cellH)
                            }
                        } else {
                            val symbols = element.symbols
                            if (symbols.isNotEmpty()) {
                                for (sym in symbols) {
                                    val ch = sym.text.firstOrNull() ?: continue
                                    val digit = mapCharToDigit(ch, n)
                                    val sb = sym.boundingBox ?: continue
                                    if (digit in 1..n) {
                                        placeDigit(grid, n, digit, sb.exactCenterX(), sb.exactCenterY(), cellW, cellH)
                                    }
                                }
                            } else {
                                val charW = box.width().toFloat() / raw.length.toFloat()
                                raw.forEachIndexed { idx, ch ->
                                    val digit = mapCharToDigit(ch, n)
                                    if (digit in 1..n) {
                                        val cx = box.left + (idx + 0.5f) * charW
                                        placeDigit(grid, n, digit, cx, box.exactCenterY(), cellW, cellH)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through cleanly — isolated per-cell pass still runs on every ink cell
        } finally {
            prepared.recycle()
        }
        return grid
    }

    private fun recognizeIsolatedDigit(bitmap128: Bitmap, maxDigit: Int): Int {
        return try {
            val res = Tasks.await(
                recognizer.process(InputImage.fromBitmap(bitmap128, 0)),
                2,
                TimeUnit.SECONDS
            )
            val text = res.text.trim().replace(" ", "")
            if (text.isEmpty()) return 0

            // Handle 2-digit numbers (10..16) on 12×12 / 16×16 boards
            if (maxDigit > 9) {
                val multi = parseToken(text, maxDigit)
                if (multi in 1..maxDigit) return multi
            }

            for (ch in text) {
                val d = mapCharToDigit(ch, maxDigit)
                if (d in 1..maxDigit) return d
            }
            // Return raw 1..9 digit even if > maxDigit so caller can attempt legal confusion remap
            for (ch in text) {
                val d = mapCharToDigit(ch, 9)
                if (d in 1..9) return d
            }
            0
        } catch (_: Exception) {
            0
        }
    }

    private fun parseToken(raw: String, maxDigit: Int): Int {
        val cleaned = raw.trim()
            .replace('O', '0').replace('o', '0')
            .replace('I', '1').replace('l', '1').replace('|', '1')
        val direct = cleaned.toIntOrNull()
        if (direct != null && direct in 1..maxDigit) return direct
        return SudokuLayout.parseSymbol(raw, maxDigit)
    }

    /**
     * Isolates a single Sudoku cell's digit cleanly using:
     * - generous inset padding to avoid grid borders
     * - local edge-background luminance estimation (immune to dark mode & colored cell highlights!)
     * - Otsu thresholding on foreground vs background distance
     * - border-touching line cleanup
     * - tight bounding box crop centered inside a 128×128 pure-white canvas
     */
    private fun extractCleanCellGlyph(
        crop: Bitmap,
        row: Int,
        col: Int,
        cellW: Float,
        cellH: Float,
        maxDigit: Int
    ): CellGlyph? {
        val padRatio = if (maxDigit > 9) 0.10f else 0.12f
        val padX = cellW * padRatio
        val padY = cellH * padRatio
        val minDim = if (maxDigit > 9) 6 else 10
        val x0 = (col * cellW + padX).roundToInt().coerceIn(0, crop.width - minDim)
        val y0 = (row * cellH + padY).roundToInt().coerceIn(0, crop.height - minDim)
        val x1 = ((col + 1) * cellW - padX).roundToInt().coerceIn(x0 + minDim, crop.width)
        val y1 = ((row + 1) * cellH - padY).roundToInt().coerceIn(y0 + minDim, crop.height)
        val w = x1 - x0
        val h = y1 - y0

        val pixels = IntArray(w * h)
        crop.getPixels(pixels, 0, w, x0, y0, w, h)

        val lum = IntArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            lum[i] = (r * 77 + g * 150 + b * 29) shr 8
        }

        // Estimate local cell background from the inner border ring pixels (median)
        val borderSamples = ArrayList<Int>(2 * (w + h))
        val ring = 2
        for (x in 0 until w) {
            borderSamples.add(lum[x])
            borderSamples.add(lum[(h - 1) * w + x])
            if (h > 4) {
                borderSamples.add(lum[w + x])
                borderSamples.add(lum[(h - 2) * w + x])
            }
        }
        for (y in ring until h - ring) {
            borderSamples.add(lum[y * w])
            borderSamples.add(lum[y * w + w - 1])
        }
        borderSamples.sort()
        val bgLum = borderSamples[borderSamples.size / 2]

        val dist = IntArray(w * h)
        var maxDist = 0
        for (i in lum.indices) {
            val d = abs(lum[i] - bgLum)
            dist[i] = d
            if (d > maxDist) maxDist = d
        }

        if (maxDist < 42) return null

        val threshold = computeOtsuThreshold(dist).coerceIn(32, 130)
        val rawInk = Array(h) { y ->
            BooleanArray(w) { x -> dist[y * w + x] >= threshold }
        }

        stripEdgeLineArtifacts(rawInk, w, h)
        val keepMask = filterCentralComponents(rawInk, w, h, allowWide = maxDigit > 9)

        var minX = w
        var maxX = -1
        var minY = h
        var maxY = -1
        var inkCount = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (keepMask[y][x]) {
                    inkCount++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        val totalArea = (w * h).toFloat()
        val inkRatio = inkCount / totalArea
        val minInk = if (totalArea < 1600f) 10 else 16
        if (inkCount < minInk || inkRatio < 0.016f || inkRatio > 0.58f) return null
        if (maxX <= minX || maxY <= minY) return null

        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        val minBhRatio = if (maxDigit > 9) 0.24f else 0.28f
        val maxAspect = if (maxDigit > 9) 2.2f else 1.35f
        if (bh < h * minBhRatio || bw < 4) return null
        if (bw.toFloat() / bh.toFloat() > maxAspect) return null

        val binary = Array(bh) { ry ->
            BooleanArray(bw) { rx -> keepMask[minY + ry][minX + rx] }
        }
        val features = if (bw.toFloat() / bh.toFloat() <= 1.25f) {
            DigitVerifier.extractFeatures(binary)
        } else {
            null
        }

        val glyphBmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val outPixels = IntArray(bw * bh)
        for (y in 0 until bh) {
            for (x in 0 until bw) {
                outPixels[y * bw + x] = if (binary[y][x]) Color.BLACK else Color.WHITE
            }
        }
        glyphBmp.setPixels(outPixels, 0, bw, 0, 0, bw, bh)

        val targetSize = 128
        val maxDigitH = 84f
        val maxDigitW = if (maxDigit > 9) 96f else 84f
        val scale = minOf(maxDigitH / bh.toFloat(), maxDigitW / bw.toFloat())
        val drawW = (bw * scale).roundToInt().coerceAtLeast(1)
        val drawH = (bh * scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(glyphBmp, drawW, drawH, true)
        glyphBmp.recycle()

        val canvasBmp = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBmp)
        canvas.drawColor(Color.WHITE)
        val dx = (targetSize - drawW) / 2f
        val dy = (targetSize - drawH) / 2f
        canvas.drawBitmap(scaled, dx, dy, null)
        scaled.recycle()

        return CellGlyph(canvasBmp, binary, features)
    }

    private fun stripEdgeLineArtifacts(ink: Array<BooleanArray>, w: Int, h: Int) {
        val rowDepth = (h * 0.16f).roundToInt().coerceIn(2, 8)
        val colDepth = (w * 0.16f).roundToInt().coerceIn(2, 8)
        for (y in 0 until h) {
            if (y < rowDepth || y >= h - rowDepth) {
                val active = ink[y].count { it }
                if (active > w * 0.50f) {
                    for (x in 0 until w) ink[y][x] = false
                }
            }
        }
        for (x in 0 until w) {
            if (x < colDepth || x >= w - colDepth) {
                var active = 0
                for (y in 0 until h) if (ink[y][x]) active++
                if (active > h * 0.50f) {
                    for (y in 0 until h) ink[y][x] = false
                }
            }
        }
    }

    private fun filterCentralComponents(
        ink: Array<BooleanArray>,
        w: Int,
        h: Int,
        allowWide: Boolean
    ): Array<BooleanArray> {
        val visited = Array(h) { BooleanArray(w) }
        val keep = Array(h) { BooleanArray(w) }
        val qx = IntArray(w * h)
        val qy = IntArray(w * h)

        val cMinX = (w * (if (allowWide) 0.15f else 0.22f)).toInt()
        val cMaxX = (w * (if (allowWide) 0.85f else 0.78f)).toInt()
        val cMinY = (h * 0.22f).toInt()
        val cMaxY = (h * 0.78f).toInt()

        for (sy in 0 until h) {
            for (sx in 0 until w) {
                if (!ink[sy][sx] || visited[sy][sx]) continue
                var head = 0
                var tail = 0
                var minX = sx; var maxX = sx; var minY = sy; var maxY = sy
                var touchesCenter = false
                visited[sy][sx] = true
                qx[tail] = sx; qy[tail] = sy; tail++

                while (head < tail) {
                    val x = qx[head]; val y = qy[head]; head++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    if (x in cMinX..cMaxX && y in cMinY..cMaxY) touchesCenter = true
                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            val nx = x + dx; val ny = y + dy
                            if (nx in 0 until w && ny in 0 until h && ink[ny][nx] && !visited[ny][nx]) {
                                visited[ny][nx] = true
                                qx[tail] = nx; qy[tail] = ny; tail++
                            }
                        }
                    }
                }

                val compW = maxX - minX + 1
                val compH = maxY - minY + 1
                val isThinEdgeBar = (compW > w * 0.75f && compH < h * 0.24f) ||
                    (compH > h * 0.75f && compW < w * 0.24f)
                if (touchesCenter && tail >= 6 && !isThinEdgeBar) {
                    for (i in 0 until tail) {
                        keep[qy[i]][qx[i]] = true
                    }
                }
            }
        }
        return keep
    }

    private fun computeOtsuThreshold(values: IntArray): Int {
        val hist = IntArray(256)
        for (v in values) hist[v.coerceIn(0, 255)]++
        val total = values.size.toDouble()
        var sum = 0.0
        for (i in 0..255) sum += i * hist[i].toDouble()

        var sumB = 0.0
        var wB = 0.0
        var maxVar = -1.0
        var bestT = 60

        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += t * hist[t].toDouble()
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) {
                maxVar = between
                bestT = t
            }
        }
        return bestT
    }

    private fun autoRepairConflicts(
        grid: Array<IntArray>,
        layout: SudokuLayout,
        features: Array<Array<DigitVerifier.GlyphFeatures?>>,
        perCellReads: Array<IntArray>,
        fullReads: Array<IntArray>
    ): Int {
        val n = layout.size
        val initialConflicts = SudokuSolver.findConflicts(grid, layout)
        if (initialConflicts.isEmpty() || initialConflicts.size > 16) return 0

        val conflictList = initialConflicts.toList()
        val candidatesMap = mutableMapOf<Pair<Int, Int>, List<Int>>()
        for (cell in conflictList) {
            val (r, c) = cell
            val cur = grid[r][c]
            val feat = features[r][c]
            val alts = linkedSetOf<Int>()
            val a1 = perCellReads[r][c]
            val a2 = fullReads[r][c]
            if (a1 in 1..n && a1 != cur) alts.add(a1)
            if (a2 in 1..n && a2 != cur) alts.add(a2)
            if (cur in 1..9) {
                DigitVerifier.getConfusionCandidates(cur, feat).forEach {
                    if (it in 1..n && it != cur) alts.add(it)
                }
            }
            if (alts.isNotEmpty()) {
                candidatesMap[cell] = alts.take(3)
            }
        }

        // Try 1-cell swap
        for ((cell, alts) in candidatesMap) {
            val (r, c) = cell
            val orig = grid[r][c]
            for (alt in alts) {
                grid[r][c] = alt
                if (SudokuSolver.findConflicts(grid, layout).isEmpty() && SudokuSolver.solve(grid, layout).success) {
                    return 1
                }
            }
            grid[r][c] = orig
        }

        // Try 2-cell swap
        val keys = candidatesMap.keys.toList()
        if (keys.size <= 10) {
            for (i in 0 until keys.size) {
                val (r1, c1) = keys[i]
                val o1 = grid[r1][c1]
                val alts1 = candidatesMap[keys[i]] ?: continue
                for (a1 in alts1) {
                    grid[r1][c1] = a1
                    for (j in i + 1 until keys.size) {
                        val (r2, c2) = keys[j]
                        val o2 = grid[r2][c2]
                        val alts2 = candidatesMap[keys[j]] ?: continue
                        for (a2 in alts2) {
                            grid[r2][c2] = a2
                            if (SudokuSolver.findConflicts(grid, layout).isEmpty() && SudokuSolver.solve(grid, layout).success) {
                                return 2
                            }
                        }
                        grid[r2][c2] = o2
                    }
                }
                grid[r1][c1] = o1
            }
        }

        return 0
    }

    private fun placeDigit(
        grid: Array<IntArray>,
        n: Int,
        digit: Int,
        cx: Float,
        cy: Float,
        cellW: Float,
        cellH: Float
    ) {
        val col = floor(cx / cellW).toInt()
        val row = floor(cy / cellH).toInt()
        if (row in 0 until n && col in 0 until n && grid[row][col] == 0) {
            grid[row][col] = digit
        }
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
        val contrast = 1.4f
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

    private fun mapCharToDigit(ch: Char, maxDigit: Int): Int {
        val v = when (ch) {
            in '1'..'9' -> ch - '0'
            'l', 'I', '|', '!', 'i' -> 1
            'Z', 'z' -> 2
            'S', 's' -> 5
            'G' -> 6
            'B' -> 8
            'g', 'q' -> 9
            in 'A'..'G' -> if (maxDigit > 9) 10 + (ch - 'A') else 0
            in 'a'..'g' -> if (maxDigit > 9) 10 + (ch - 'a') else 0
            else -> 0
        }
        return if (v in 1..maxDigit) v else 0
    }
}
