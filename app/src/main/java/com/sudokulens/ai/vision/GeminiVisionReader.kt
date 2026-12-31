package com.sudokulens.ai.vision

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import com.sudokulens.ai.data.AppSettings
import com.sudokulens.ai.model.DetectedBoard
import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.util.ScreenUtils
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Cloud AI Vision reader supporting ALL standard rectangular-box Sudoku variants
 * (2×2 4×4, 2×3 / 3×2 6×6, 2×4 / 4×2 8×8, 3×3 9×9, 2×5 / 5×2 10×10, 3×4 / 4×3 12×12, 4×4 16×16):
 * 1) Google Gemini Vision REST API with automatic retired-model migration & self-healing fallback
 * 2) Any custom OpenAI-compatible Vision API endpoint (user's own live server/proxy)
 */
object GeminiVisionReader {

    private val FALLBACK_MODELS = listOf(
        AppSettings.DEFAULT_GEMINI_MODEL, // gemini-3.5-flash-lite
        "gemini-3-flash-preview",
        "gemini-3.0-flash",
        "gemini-2.5-flash-lite",
        "gemini-2.0-flash"
    )

    private val DEFAULT_PROMPT = """
        You are reading a screenshot of a mobile Sudoku game app.
        The Sudoku board can be ANY standard rectangular-box variant:
        - 4x4 grid: boxRows=2, boxCols=2
        - 6x6 grid: boxRows=2, boxCols=3 (2 rows tall x 3 cols wide boxes) OR boxRows=3, boxCols=2 (3 rows tall x 2 cols wide boxes)
        - 8x8 grid: boxRows=2, boxCols=4 OR boxRows=4, boxCols=2
        - 9x9 grid: boxRows=3, boxCols=3
        - 10x10 grid: boxRows=2, boxCols=5 OR boxRows=5, boxCols=2
        - 12x12 grid: boxRows=3, boxCols=4 OR boxRows=4, boxCols=3
        - 16x16 grid: boxRows=4, boxCols=4

        Return ONLY valid JSON with NO markdown formatting:
        {
          "found": true,
          "size": 6,
          "boxRows": 2,
          "boxCols": 3,
          "bounds": {"left": 0, "top": 0, "right": 1000, "bottom": 1000},
          "grid": [
            [0,1,0,3,0,5],
            ...
          ]
        }
        Rules:
        - Count the EXACT number of rows and columns in the grid to set "size" (DO NOT assume 9x9!).
        - Look at the thicker/brighter box divider lines to set "boxRows" (height of one sub-box in rows) and "boxCols" (width of one sub-box in columns). Note: boxRows * boxCols MUST equal size.
        - "bounds" is the tight outer bounding box of the Sudoku grid itself (excluding buttons, header, timer, ads, or number pad), normalized from 0 to 1000 relative to the image width and height.
        - "grid" must have EXACTLY "size" rows and "size" columns.
        - Use integer 1..size for visible main given/filled digits (including digits inside colored/highlighted cells). If letters are used for 10+, map A=10, B=11, C=12, D=13, E=14, F=15, G=16.
        - Carefully distinguish 6 (loop at BOTTOM) vs 9 (loop at TOP), and 5 (rounded belly + bottom bar) vs 7 (straight top bar, diagonal stem, open bottom).
        - Verify each row, column, and boxRows x boxCols box has no accidental duplicate digit reads.
        - Use 0 for empty cells AND ignore tiny pencil-mark / candidate note numbers completely.
        - If no Sudoku grid is visible, return {"found": false}.
    """.trimIndent()

    private val CROPPED_PROMPT = """
        This image is a cropped Sudoku grid of ANY standard size (4x4, 6x6, 8x8, 9x9, 10x10, 12x12, or 16x16).
        Return ONLY valid JSON with NO markdown:
        {
          "found": true,
          "size": 6,
          "boxRows": 2,
          "boxCols": 3,
          "grid": [ [size rows of size ints] ]
        }
        Rules:
        - Count the EXACT number of rows and columns to set "size" (DO NOT assume 9x9!).
        - Look at the thicker/brighter sub-box borders to determine "boxRows" (rows tall per box) and "boxCols" (cols wide per box), where boxRows * boxCols == size.
        - Use integer 1..size for the main printed/filled digit in each cell (including highlighted cells). For letters, map A=10..G=16.
        - Carefully distinguish 6 (loop at BOTTOM) vs 9 (loop at TOP), and 5 (rounded belly + bottom bar) vs 7 (straight top bar, diagonal stem).
        - Verify no row, column, or boxRows x boxCols box contains duplicate digits.
        - Use 0 for blank cells AND ignore small corner pencil-mark notes.
        - Read row by row carefully from top-left (row 0, col 0) to bottom-right (row size-1, col size-1).
    """.trimIndent()

    fun readWithGemini(
        fullScreenshot: Bitmap,
        settings: AppSettings,
        overrideBounds: RectF? = null,
        forcedLayout: SudokuLayout? = null
    ): Result<DetectedBoard> {
        val apiKey = settings.geminiApiKey
        if (apiKey.isEmpty()) {
            return Result.failure(IllegalStateException("Gemini API key is not set."))
        }

        val (imgToSend, baseBounds, isCropped) = prepareImage(fullScreenshot, overrideBounds)
        val base64 = ScreenUtils.encodeBitmapToJpegBase64(imgToSend, maxDim = 1280, quality = 88)
        if (imgToSend !== fullScreenshot) imgToSend.recycle()

        val promptText = buildPrompt(isCropped, settings, forcedLayout)
        val candidates = buildCandidateModels(settings.geminiModel, apiKey)
        var lastError = "Gemini API request failed."

        for (model in candidates) {
            val attempt = callGeminiGenerateContent(
                apiKey = apiKey,
                model = model,
                promptText = promptText,
                base64Jpeg = base64,
                useJsonConfig = true
            )
            val resolved = if (attempt.isFailure && attempt.exceptionOrNull()?.message.isConfigRejection()) {
                callGeminiGenerateContent(
                    apiKey = apiKey,
                    model = model,
                    promptText = promptText,
                    base64Jpeg = base64,
                    useJsonConfig = false
                )
            } else {
                attempt
            }

            if (resolved.isSuccess) {
                val text = resolved.getOrThrow()
                val parsed = parseBoardJson(
                    rawText = text,
                    fullScreenshot = fullScreenshot,
                    overrideBounds = if (isCropped) baseBounds else null,
                    forcedLayout = forcedLayout,
                    sourceLabel = "Gemini AI ($model)"
                )
                if (parsed.isSuccess) {
                    if (model != settings.geminiModel) {
                        settings.geminiModel = model
                    }
                    return parsed
                }
                lastError = parsed.exceptionOrNull()?.message ?: lastError
                continue
            }

            val err = resolved.exceptionOrNull()?.message ?: "Unknown Gemini error"
            lastError = err
            if (err.isAuthError()) {
                return Result.failure(RuntimeException(err))
            }
            if (!err.isModelUnavailableError()) {
                return Result.failure(RuntimeException(err))
            }
        }

        return Result.failure(RuntimeException(lastError))
    }

    fun readWithCustomServer(
        fullScreenshot: Bitmap,
        settings: AppSettings,
        overrideBounds: RectF? = null,
        forcedLayout: SudokuLayout? = null
    ): Result<DetectedBoard> {
        val endpoint = settings.customEndpointUrl
        if (endpoint.isEmpty()) {
            return Result.failure(IllegalStateException("Custom Server URL is not set."))
        }
        val (imgToSend, baseBounds, isCropped) = prepareImage(fullScreenshot, overrideBounds)
        val base64 = ScreenUtils.encodeBitmapToJpegBase64(imgToSend, maxDim = 1280, quality = 88)
        if (imgToSend !== fullScreenshot) imgToSend.recycle()

        val promptText = buildPrompt(isCropped, settings, forcedLayout)

        val payload = JSONObject().apply {
            put("model", settings.customModelName)
            put("temperature", 0.0)
            put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "content",
                            JSONArray()
                                .put(JSONObject().put("type", "text").put("text", promptText))
                                .put(
                                    JSONObject()
                                        .put("type", "image_url")
                                        .put(
                                            "image_url",
                                            JSONObject().put("url", "data:image/jpeg;base64,$base64")
                                        )
                                )
                        )
                )
            )
        }

        return try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 25000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                if (settings.customApiKey.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer ${settings.customApiKey}")
                }
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()

            if (code !in 200..299) {
                val errMsg = extractApiError(body) ?: "Custom Server HTTP $code"
                return Result.failure(RuntimeException(errMsg))
            }

            val json = JSONObject(body)
            val text = if (json.has("choices")) {
                json.getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
            } else {
                body
            }

            parseBoardJson(
                rawText = text,
                fullScreenshot = fullScreenshot,
                overrideBounds = if (isCropped) baseBounds else null,
                forcedLayout = forcedLayout,
                sourceLabel = "Custom Server AI"
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Uses Gemini Vision AI to locate the exact center coordinates of every digit button
     * (1..[maxDigit]) inside [bottomCrop] (the cropped screen area strictly below the Sudoku board).
     */
    fun locateKeypadButtons(
        bottomCrop: Bitmap,
        cropTop: Int,
        maxDigit: Int,
        settings: AppSettings
    ): Result<Map<Int, PointF>> {
        val apiKey = settings.geminiApiKey
        if (apiKey.isEmpty()) {
            return Result.failure(IllegalStateException("Gemini API key is not set."))
        }
        val base64 = ScreenUtils.encodeBitmapToJpegBase64(bottomCrop, maxDim = 960, quality = 85)
        val prompt = """
            This image is the bottom control area below a Sudoku board containing number input buttons 1..$maxDigit.
            Return ONLY valid JSON with NO markdown formatting:
            {
              "buttons": {
                "1": {"x": 330, "y": 500},
                "2": {"x": 500, "y": 500}
              }
            }
            Rules:
            - Locate every visible clickable digit button for 1 through $maxDigit (do NOT include Undo/Clear/Erase/Pencil/ads or tiny remaining-count badges).
            - Return the exact center of each button normalized from 0 to 1000 relative to THIS image's width (x) and height (y).
            - For 12x12/16x16 grids using letters, map A=10, B=11, C=12, D=13, E=14, F=15, G=16 as the JSON key.
        """.trimIndent()

        val candidates = buildCandidateModels(settings.geminiModel, apiKey)
        var lastError = "Could not locate keypad buttons."

        for (model in candidates) {
            val attempt = callGeminiGenerateContent(
                apiKey = apiKey,
                model = model,
                promptText = prompt,
                base64Jpeg = base64,
                useJsonConfig = true
            )
            val resolved = if (attempt.isFailure && attempt.exceptionOrNull()?.message.isConfigRejection()) {
                callGeminiGenerateContent(apiKey, model, prompt, base64, useJsonConfig = false)
            } else {
                attempt
            }
            if (resolved.isSuccess) {
                val parsed = parseKeypadJson(resolved.getOrThrow(), bottomCrop.width, bottomCrop.height, cropTop, maxDigit)
                if (parsed.isSuccess) return parsed
                lastError = parsed.exceptionOrNull()?.message ?: lastError
                continue
            }
            val err = resolved.exceptionOrNull()?.message ?: "Gemini keypad error"
            lastError = err
            if (err.isAuthError() || !err.isModelUnavailableError()) {
                return Result.failure(RuntimeException(err))
            }
        }
        return Result.failure(RuntimeException(lastError))
    }

    private fun parseKeypadJson(
        rawText: String,
        cropW: Int,
        cropH: Int,
        cropTop: Int,
        maxDigit: Int
    ): Result<Map<Int, PointF>> {
        return try {
            val cleaned = rawText
                .replace("```json", "", ignoreCase = true)
                .replace("```", "")
                .trim()
            val startIdx = cleaned.indexOf('{')
            val endIdx = cleaned.lastIndexOf('}')
            if (startIdx == -1 || endIdx <= startIdx) {
                return Result.failure(IllegalStateException("AI did not return valid keypad JSON."))
            }
            val root = JSONObject(cleaned.substring(startIdx, endIdx + 1))
            val buttonsObj = root.optJSONObject("buttons")
                ?: return Result.failure(IllegalStateException("Missing 'buttons' object in AI keypad response."))
            val result = mutableMapOf<Int, PointF>()
            val keys = buttonsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val digit = SudokuLayout.parseSymbol(k, maxDigit)
                if (digit !in 1..maxDigit) continue
                val pt = buttonsObj.optJSONObject(k) ?: continue
                val nx = pt.optDouble("x", -1.0)
                val ny = pt.optDouble("y", -1.0)
                if (nx in 0.0..1000.0 && ny in 0.0..1000.0) {
                    val sx = (nx / 1000.0 * cropW).toFloat()
                    val sy = cropTop + (ny / 1000.0 * cropH).toFloat()
                    result[digit] = PointF(sx, sy)
                }
            }
            if (result.isEmpty()) {
                Result.failure(IllegalStateException("No keypad buttons found by AI."))
            } else {
                Result.success(result)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildPrompt(
        isCropped: Boolean,
        settings: AppSettings,
        forcedLayout: SudokuLayout?
    ): String {
        val base = when {
            isCropped -> CROPPED_PROMPT
            settings.customPromptOverride.isNotEmpty() -> settings.customPromptOverride
            else -> DEFAULT_PROMPT
        }
        return if (forcedLayout != null) {
            "$base\n\nHINT: This board is specifically a ${forcedLayout.size}x${forcedLayout.size} Sudoku with ${forcedLayout.boxRows}x${forcedLayout.boxCols} boxes (boxRows=${forcedLayout.boxRows}, boxCols=${forcedLayout.boxCols})."
        } else {
            base
        }
    }

    /**
     * Tests the Gemini API key AND automatically switches to a working Flash model
     * if the configured model was retired or renamed by Google.
     */
    fun testGeminiConnection(settings: AppSettings): Result<String> {
        val apiKey = settings.geminiApiKey.trim()
        if (apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter a Gemini API key first."))
        }
        val candidates = buildCandidateModels(settings.geminiModel, apiKey)
        var lastError = "Connection failed."
        val initialModel = settings.geminiModel

        for (model in candidates) {
            val res = callGeminiGenerateContent(
                apiKey = apiKey,
                model = model,
                promptText = "Reply with OK",
                base64Jpeg = null,
                useJsonConfig = false
            )
            if (res.isSuccess) {
                settings.geminiModel = model
                return if (model != initialModel) {
                    Result.success("Connected! Auto-switched from '$initialModel' to '$model'.")
                } else {
                    Result.success("Connected! Model '$model' is ready.")
                }
            }
            val err = res.exceptionOrNull()?.message ?: "HTTP error"
            lastError = err
            if (err.isAuthError()) {
                return Result.failure(RuntimeException(err))
            }
            if (!err.isModelUnavailableError()) {
                return Result.failure(RuntimeException(err))
            }
        }
        return Result.failure(RuntimeException(lastError))
    }

    private fun callGeminiGenerateContent(
        apiKey: String,
        model: String,
        promptText: String,
        base64Jpeg: String?,
        useJsonConfig: Boolean
    ): Result<String> {
        val cleanModel = model.trim().removePrefix("models/")
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=$apiKey"

        val parts = JSONArray().put(JSONObject().put("text", promptText))
        if (base64Jpeg != null) {
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", base64Jpeg)
                )
            )
        }

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            if (useJsonConfig) {
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.0)
                        .put("responseMimeType", "application/json")
                )
            }
        }

        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000
                readTimeout = 25000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()

            if (code !in 200..299) {
                val errMsg = extractApiError(body) ?: "Gemini API HTTP $code"
                return Result.failure(RuntimeException(errMsg))
            }

            val root = JSONObject(body)
            val text = root.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .optString("text", "")
            Result.success(text)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildCandidateModels(requested: String, apiKey: String): List<String> {
        val list = linkedSetOf<String>()
        val normReq = requested.trim().removePrefix("models/")
        if (normReq.isNotEmpty()) list.add(normReq)
        FALLBACK_MODELS.forEach { list.add(it) }
        discoverFlashModels(apiKey).forEach { list.add(it) }
        return list.toList()
    }

    private fun discoverFlashModels(apiKey: String): List<String> {
        return try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return emptyList()
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val models = JSONObject(body).optJSONArray("models") ?: return emptyList()
            val found = mutableListOf<String>()
            for (i in 0 until models.length()) {
                val m = models.getJSONObject(i)
                val name = m.optString("name", "").removePrefix("models/")
                val methods = m.optJSONArray("supportedGenerationMethods") ?: continue
                var supportsGenerate = false
                for (j in 0 until methods.length()) {
                    if (methods.optString(j) == "generateContent") {
                        supportsGenerate = true
                        break
                    }
                }
                if (supportsGenerate && name.contains("gemini") && name.contains("flash")
                    && !name.contains("tts") && !name.contains("audio") && !name.contains("image")
                    && !name.contains("thinking")
                ) {
                    found.add(name)
                }
            }
            found.sortedWith(
                compareByDescending<String> { it.contains("3.5") }
                    .thenByDescending { it.contains("3.0") || it.contains("gemini-3") }
                    .thenByDescending { it.contains("flash-lite") }
                    .thenByDescending { it }
            )
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun String?.isModelUnavailableError(): Boolean {
        val m = this?.lowercase().orEmpty()
        return m.contains("no longer available") ||
            m.contains("not found") ||
            m.contains("deprecated") ||
            m.contains("not supported for generatecontent") ||
            m.contains("invalid model") ||
            m.contains("http 404")
    }

    private fun String?.isConfigRejection(): Boolean {
        val m = this?.lowercase().orEmpty()
        return m.contains("responsemimetype") ||
            m.contains("response_mime_type") ||
            m.contains("temperature") ||
            m.contains("invalid argument")
    }

    private fun String?.isAuthError(): Boolean {
        val m = this?.lowercase().orEmpty()
        return m.contains("api key not valid") ||
            m.contains("api_key_invalid") ||
            m.contains("permission denied") ||
            m.contains("http 401") ||
            m.contains("http 403")
    }

    private fun prepareImage(
        fullScreenshot: Bitmap,
        overrideBounds: RectF?
    ): Triple<Bitmap, RectF?, Boolean> {
        if (overrideBounds == null) {
            return Triple(fullScreenshot, null, false)
        }
        val l = overrideBounds.left.roundToInt().coerceIn(0, fullScreenshot.width - 10)
        val t = overrideBounds.top.roundToInt().coerceIn(0, fullScreenshot.height - 10)
        val r = overrideBounds.right.roundToInt().coerceIn(l + 10, fullScreenshot.width)
        val b = overrideBounds.bottom.roundToInt().coerceIn(t + 10, fullScreenshot.height)
        val cropped = Bitmap.createBitmap(fullScreenshot, l, t, r - l, b - t)
        val clamped = RectF(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
        return Triple(cropped, clamped, true)
    }

    private fun parseBoardJson(
        rawText: String,
        fullScreenshot: Bitmap,
        overrideBounds: RectF?,
        forcedLayout: SudokuLayout?,
        sourceLabel: String
    ): Result<DetectedBoard> {
        val cleaned = rawText
            .replace("```json", "", ignoreCase = true)
            .replace("```", "")
            .trim()
        val startIdx = cleaned.indexOf('{')
        val endIdx = cleaned.lastIndexOf('}')
        if (startIdx == -1 || endIdx <= startIdx) {
            return Result.failure(IllegalStateException("AI did not return valid JSON."))
        }
        val json = JSONObject(cleaned.substring(startIdx, endIdx + 1))
        if (json.has("found") && !json.optBoolean("found", true)) {
            return Result.failure(IllegalStateException("AI could not find a Sudoku board on screen."))
        }

        val gridJson = json.getJSONArray("grid")
        val n = gridJson.length()
        if (n !in SudokuLayout.SUPPORTED_SIZES) {
            return Result.failure(
                IllegalStateException("Unsupported Sudoku size ${n}×${n} returned by AI.")
            )
        }
        val grid = Array(n) { IntArray(n) }
        for (r in 0 until n) {
            val row = gridJson.getJSONArray(r)
            if (row.length() != n) {
                return Result.failure(IllegalStateException("Row $r had ${row.length()} columns, expected $n."))
            }
            for (c in 0 until n) {
                val rawVal = row.opt(c)
                grid[r][c] = when (rawVal) {
                    is Number -> rawVal.toInt().coerceIn(0, n)
                    is String -> SudokuLayout.parseSymbol(rawVal, n)
                    else -> 0
                }
            }
        }

        val cvDetected = if (overrideBounds == null) GridDetector.detectGrid(fullScreenshot) else null
        val cvBounds = overrideBounds ?: cvDetected?.bounds
        val aiBounds = json.optJSONObject("bounds")?.let { b ->
            val l = (b.optDouble("left", 0.0) / 1000.0 * fullScreenshot.width).toFloat()
            val t = (b.optDouble("top", 0.0) / 1000.0 * fullScreenshot.height).toFloat()
            val r = (b.optDouble("right", 0.0) / 1000.0 * fullScreenshot.width).toFloat()
            val bt = (b.optDouble("bottom", 0.0) / 1000.0 * fullScreenshot.height).toFloat()
            if (r - l > 120f && bt - t > 120f) RectF(l, t, r, bt) else null
        }

        val finalBounds = when {
            overrideBounds != null -> overrideBounds
            cvBounds != null && aiBounds != null -> {
                val dx = abs(cvBounds.centerX() - aiBounds.centerX())
                val dy = abs(cvBounds.centerY() - aiBounds.centerY())
                val dw = abs(cvBounds.width() - aiBounds.width())
                val sizeMatches = cvDetected == null || cvDetected.layout.size == n
                if (sizeMatches && dx < aiBounds.width() * 0.08f && dy < aiBounds.height() * 0.08f && dw < aiBounds.width() * 0.14f) {
                    cvBounds
                } else {
                    aiBounds
                }
            }
            aiBounds != null -> aiBounds
            cvBounds != null -> cvBounds
            else -> return Result.failure(IllegalStateException("Could not determine grid position on screen."))
        }

        val aiBoxRows = json.optInt("boxRows", 0)
        val aiBoxCols = json.optInt("boxCols", 0)
        val layout = when {
            forcedLayout != null && forcedLayout.size == n -> forcedLayout
            SudokuLayout.isValid(aiBoxRows, aiBoxCols) && aiBoxRows * aiBoxCols == n ->
                SudokuLayout(aiBoxRows, aiBoxCols)
            cvDetected != null && cvDetected.layout.size == n -> cvDetected.layout
            else -> GridDetector.detectLayoutInBounds(fullScreenshot, finalBounds).takeIf { it.size == n }
                ?: SudokuLayout.defaultForSize(n)
        }

        return Result.success(
            DetectedBoard(
                grid = grid,
                bounds = finalBounds,
                source = sourceLabel,
                layout = layout
            )
        )
    }

    private fun extractApiError(body: String): String? {
        return try {
            val json = JSONObject(body)
            json.optJSONObject("error")?.optString("message")
                ?: json.optString("message").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}
