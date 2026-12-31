package com.sudokulens.ai.data

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.RectF
import com.sudokulens.ai.model.ReaderMode
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Local settings persisted across updates (same signing key preserves all settings).
 * Also supports optional remote live-config JSON so AI endpoint, model, and prompt
 * can be updated from a server without reinstalling the APK.
 */
class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var readerMode: ReaderMode
        get() = ReaderMode.fromId(prefs.getString(KEY_READER_MODE, ReaderMode.AUTO.id))
        set(value) = prefs.edit().putString(KEY_READER_MODE, value.id).apply()

    var geminiApiKey: String
        get() = prefs.getString(KEY_GEMINI_API_KEY, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_GEMINI_API_KEY, value.trim()).apply()

    var geminiModel: String
        get() {
            val raw = prefs.getString(KEY_GEMINI_MODEL, DEFAULT_GEMINI_MODEL)
                ?.trim()
                ?.removePrefix("models/")
                .orEmpty()
            return if (raw.isEmpty() || raw in RETIRED_GEMINI_MODELS) {
                DEFAULT_GEMINI_MODEL
            } else {
                raw
            }
        }
        set(value) {
            val cleaned = value.trim().removePrefix("models/").ifEmpty { DEFAULT_GEMINI_MODEL }
            prefs.edit().putString(KEY_GEMINI_MODEL, cleaned).apply()
        }

    var customEndpointUrl: String
        get() = prefs.getString(KEY_CUSTOM_URL, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_CUSTOM_URL, value.trim()).apply()

    var customApiKey: String
        get() = prefs.getString(KEY_CUSTOM_API_KEY, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_CUSTOM_API_KEY, value.trim()).apply()

    var customModelName: String
        get() = prefs.getString(KEY_CUSTOM_MODEL, "gpt-4o-mini")?.trim()
            .takeIf { !it.isNullOrEmpty() } ?: "gpt-4o-mini"
        set(value) = prefs.edit().putString(KEY_CUSTOM_MODEL, value.trim()).apply()

    var remoteConfigUrl: String
        get() = prefs.getString(KEY_REMOTE_CONFIG_URL, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_REMOTE_CONFIG_URL, value.trim()).apply()

    var customPromptOverride: String
        get() = prefs.getString(KEY_CUSTOM_PROMPT, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_CUSTOM_PROMPT, value.trim()).apply()

    /** Index: 0 = Cyan, 1 = Emerald, 2 = Amber */
    var accentColorIndex: Int
        get() = prefs.getInt(KEY_ACCENT_COLOR, 0)
        set(value) = prefs.edit().putInt(KEY_ACCENT_COLOR, value.coerceIn(0, 2)).apply()

    var showBadges: Boolean
        get() = prefs.getBoolean(KEY_SHOW_BADGES, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_BADGES, value).apply()

    /** Text size multiplier 0.7..1.25 */
    var fontScale: Float
        get() = prefs.getFloat(KEY_FONT_SCALE, 1.0f).coerceIn(0.7f, 1.25f)
        set(value) = prefs.edit().putFloat(KEY_FONT_SCALE, value.coerceIn(0.7f, 1.25f)).apply()

    /** Auto-fill delay between cells in ms (90 = Fast, 150 = Normal, 260 = Safe) */
    var autoFillDelayMs: Int
        get() = prefs.getInt(KEY_AUTO_FILL_DELAY, 150).coerceIn(60, 500)
        set(value) = prefs.edit().putInt(KEY_AUTO_FILL_DELAY, value.coerceIn(60, 500)).apply()

    /** Optional user-calibrated manual grid box (in screen coordinates) */
    var manualBounds: RectF?
        get() {
            if (!prefs.getBoolean(KEY_HAS_MANUAL_BOUNDS, false)) return null
            val l = prefs.getFloat(KEY_MB_LEFT, 0f)
            val t = prefs.getFloat(KEY_MB_TOP, 0f)
            val r = prefs.getFloat(KEY_MB_RIGHT, 0f)
            val b = prefs.getFloat(KEY_MB_BOTTOM, 0f)
            if (r - l < 100f || b - t < 100f) return null
            return RectF(l, t, r, b)
        }
        set(value) {
            val e = prefs.edit()
            if (value == null) {
                e.putBoolean(KEY_HAS_MANUAL_BOUNDS, false)
            } else {
                e.putBoolean(KEY_HAS_MANUAL_BOUNDS, true)
                    .putFloat(KEY_MB_LEFT, value.left)
                    .putFloat(KEY_MB_TOP, value.top)
                    .putFloat(KEY_MB_RIGHT, value.right)
                    .putFloat(KEY_MB_BOTTOM, value.bottom)
            }
            e.apply()
        }

    fun getAccentColorInt(): Int = when (accentColorIndex) {
        1 -> Color.parseColor("#34D399") // Emerald
        2 -> Color.parseColor("#FBBF24") // Amber
        else -> Color.parseColor("#22D3EE") // Cyan
    }

    /**
     * Fetches a live JSON config from [remoteConfigUrl] if set.
     * Example JSON:
     * {
     *   "gemini_model": "gemini-2.5-flash",
     *   "custom_endpoint_url": "https://your-server.example/v1/chat/completions",
     *   "custom_model": "gemini-2.5-flash",
     *   "prompt": "..."
     * }
     */
    fun refreshRemoteConfig(): Result<String> {
        val urlStr = remoteConfigUrl
        if (urlStr.isEmpty()) {
            return Result.failure(IllegalArgumentException("Remote Config URL is empty"))
        }
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code !in 200..299) {
                return Result.failure(RuntimeException("HTTP $code from config URL"))
            }
            val json = JSONObject(body)
            val updated = mutableListOf<String>()
            if (json.has("gemini_model")) {
                geminiModel = json.optString("gemini_model", DEFAULT_GEMINI_MODEL)
                updated.add("model=$geminiModel")
            }
            if (json.has("custom_endpoint_url")) {
                customEndpointUrl = json.optString("custom_endpoint_url", "")
                updated.add("endpoint")
            }
            if (json.has("custom_model")) {
                customModelName = json.optString("custom_model", customModelName)
                updated.add("customModel")
            }
            if (json.has("prompt")) {
                customPromptOverride = json.optString("prompt", "")
                updated.add("prompt")
            }
            Result.success(
                if (updated.isEmpty()) "Config loaded (no changes)"
                else "Synced: ${updated.joinToString(", ")}"
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        private const val PREFS_NAME = "sudoku_lens_prefs"
        const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite"
        private val RETIRED_GEMINI_MODELS = setOf(
            "gemini-2.5-flash",
            "gemini-1.5-flash",
            "gemini-1.5-flash-latest",
            "gemini-1.5-pro",
            "gemini-pro-vision"
        )

        private const val KEY_READER_MODE = "reader_mode"
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
        private const val KEY_GEMINI_MODEL = "gemini_model"
        private const val KEY_CUSTOM_URL = "custom_url"
        private const val KEY_CUSTOM_API_KEY = "custom_api_key"
        private const val KEY_CUSTOM_MODEL = "custom_model"
        private const val KEY_REMOTE_CONFIG_URL = "remote_config_url"
        private const val KEY_CUSTOM_PROMPT = "custom_prompt"
        private const val KEY_ACCENT_COLOR = "accent_color"
        private const val KEY_SHOW_BADGES = "show_badges"
        private const val KEY_FONT_SCALE = "font_scale"
        private const val KEY_AUTO_FILL_DELAY = "auto_fill_delay_ms"

        private const val KEY_HAS_MANUAL_BOUNDS = "has_manual_bounds"
        private const val KEY_MB_LEFT = "mb_left"
        private const val KEY_MB_TOP = "mb_top"
        private const val KEY_MB_RIGHT = "mb_right"
        private const val KEY_MB_BOTTOM = "mb_bottom"
    }
}
