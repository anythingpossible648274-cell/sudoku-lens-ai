package com.sudokulens.ai.vision

import android.graphics.Bitmap
import android.graphics.RectF
import com.sudokulens.ai.data.AppSettings
import com.sudokulens.ai.model.DetectedBoard
import com.sudokulens.ai.util.ScreenUtils
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

/**
 * Cloud AI Vision reader supporting:
 * 1) Google Gemini Vision REST API (free tier available via Google AI Studio)
 * 2) Any custom OpenAI-compatible Vision API endpoint (user's own live server/proxy)
 */
object GeminiVisionReader {

    private val DEFAULT_PROMPT = """
        You are reading a screenshot of a mobile Sudoku game app.
        Return ONLY valid JSON with NO markdown formatting:
        {
          "found": true,
          "bounds": {"left": 0, "top": 0, "right": 1000, "bottom": 1000},
          "grid": [
            [0,0,0,0,0,0,0,0,0],
            [0,0,0,0,0,0,0,0,0],
            [0,0,0,0,0,0,0,0,0],
            [0,0,0,0,0,0,0,0,0],
            [0,0,0,0,0,0,0,0,0],
            [0,0,0,0,0,0,0,0,0],
            [0,0,0,0,0,0,0,0,0],
            [0,0,0,0,0,0,0,0,0],
            [0,0,0,0,0,0,0,0,0]
          ]
        }
        Rules:
        - "bounds" is the tight outer bounding box of the 9x9 Sudoku grid itself (excluding buttons, header, timer, or number pad), normalized from 0 to 1000 relative to the image width and height.
        - "grid" must have exactly 9 rows and 9 columns.
        - Use integer 1..9 for visible main given/filled digits.
        - Use 0 for empty cells AND ignore tiny pencil-mark / candidate note numbers completely.
        - If no 9x9 Sudoku grid is visible, return {"found": false}.
    """.trimIndent()

    private val CROPPED_PROMPT = """
        This image is a cropped 9x9 Sudoku grid.
        Return ONLY valid JSON with NO markdown:
        {
          "found": true,
          "grid": [ [9 rows of 9 ints] ]
        }
        Rules:
        - Use integer 1..9 for the main printed/filled digit in each cell.
        - Use 0 for blank cells AND ignore small corner pencil-mark notes.
        - Read row by row carefully from top-left (row 0, col 0) to bottom-right (row 8, col 8).
    """.trimIndent()

    fun readWithGemini(
        fullScreenshot: Bitmap,
        settings: AppSettings,
        overrideBounds: RectF? = null
    ): Result<DetectedBoard> {
        val apiKey = settings.geminiApiKey
        if (apiKey.isEmpty()) {
            return Result.failure(IllegalStateException("Gemini API key is not set."))
        }
        val model = settings.geminiModel
        val (imgToSend, baseBounds, isCropped) = prepareImage(fullScreenshot, overrideBounds)
        val base64 = ScreenUtils.encodeBitmapToJpegBase64(imgToSend, maxDim = 1280, quality = 85)
        if (imgToSend !== fullScreenshot) imgToSend.recycle()

        val promptText = when {
            isCropped -> CROPPED_PROMPT
            settings.customPromptOverride.isNotEmpty() -> settings.customPromptOverride
            else -> DEFAULT_PROMPT
        }

        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray()
                            .put(JSONObject().put("text", promptText))
                            .put(
                                JSONObject().put(
                                    "inlineData",
                                    JSONObject()
                                        .put("mimeType", "image/jpeg")
                                        .put("data", base64)
                                )
                            )
                    )
                )
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.0)
                    .put("responseMimeType", "application/json")
            )
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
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
                .getString("text")

            parseBoardJson(
                rawText = text,
                fullScreenshot = fullScreenshot,
                overrideBounds = if (isCropped) baseBounds else null,
                sourceLabel = "Gemini AI ($model)"
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun readWithCustomServer(
        fullScreenshot: Bitmap,
        settings: AppSettings,
        overrideBounds: RectF? = null
    ): Result<DetectedBoard> {
        val endpoint = settings.customEndpointUrl
        if (endpoint.isEmpty()) {
            return Result.failure(IllegalStateException("Custom Server URL is not set."))
        }
        val (imgToSend, baseBounds, isCropped) = prepareImage(fullScreenshot, overrideBounds)
        val base64 = ScreenUtils.encodeBitmapToJpegBase64(imgToSend, maxDim = 1280, quality = 85)
        if (imgToSend !== fullScreenshot) imgToSend.recycle()

        val promptText = when {
            isCropped -> CROPPED_PROMPT
            settings.customPromptOverride.isNotEmpty() -> settings.customPromptOverride
            else -> DEFAULT_PROMPT
        }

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

            // Support BOTH OpenAI-style response and direct {found, bounds, grid} JSON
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
                sourceLabel = "Custom Server AI"
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun testGeminiConnection(apiKey: String, model: String): Result<String> {
        if (apiKey.isBlank()) return Result.failure(IllegalArgumentException("Enter a Gemini API key first."))
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent?key=${apiKey.trim()}"
        val payload = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", "Reply with OK"))
                )
            )
        )
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 12000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code in 200..299) {
                Result.success("Connected! Model '$model' is ready.")
            } else {
                Result.failure(RuntimeException(extractApiError(body) ?: "HTTP $code"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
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
        if (gridJson.length() != 9) {
            return Result.failure(IllegalStateException("Expected 9 rows from AI, got ${gridJson.length()}."))
        }
        val grid = Array(9) { IntArray(9) }
        for (r in 0 until 9) {
            val row = gridJson.getJSONArray(r)
            if (row.length() != 9) {
                return Result.failure(IllegalStateException("Row $r did not have 9 columns."))
            }
            for (c in 0 until 9) {
                grid[r][c] = row.optInt(c, 0).coerceIn(0, 9)
            }
        }

        // Prefer precise CV grid alignment when close to AI bounds, otherwise use AI bounds!
        val cvBounds = overrideBounds ?: GridDetector.detectGridBounds(fullScreenshot)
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
                // If CV box closely agrees with AI box center & size, CV lines are pixel-exact!
                val dx = kotlin.math.abs(cvBounds.centerX() - aiBounds.centerX())
                val dy = kotlin.math.abs(cvBounds.centerY() - aiBounds.centerY())
                val dw = kotlin.math.abs(cvBounds.width() - aiBounds.width())
                if (dx < aiBounds.width() * 0.08f && dy < aiBounds.height() * 0.08f && dw < aiBounds.width() * 0.14f) {
                    cvBounds
                } else {
                    aiBounds
                }
            }
            aiBounds != null -> aiBounds
            cvBounds != null -> cvBounds
            else -> return Result.failure(IllegalStateException("Could not determine grid position on screen."))
        }

        return Result.success(
            DetectedBoard(
                grid = grid,
                bounds = finalBounds,
                source = sourceLabel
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
