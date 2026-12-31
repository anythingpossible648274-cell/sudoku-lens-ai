package com.sudokulens.ai.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.sudokulens.ai.model.SudokuLayout

/**
 * Optional AccessibilityService used ONLY when the user explicitly taps the Auto-Fill button:
 * 1) Can inspect the active Sudoku app's bottom keypad buttons (zero-latency Tier 1 detection).
 * 2) Dispatches tap gestures: blank cell -> matching digit button -> next blank cell.
 */
class SudokuAutoFillService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var cancelled = false

    @Volatile
    var isFilling: Boolean = false
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Passive — only acts when the user taps Auto-Fill
    }

    override fun onInterrupt() {
        cancelAutoFill()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        cancelAutoFill()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cancelAutoFill()
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun cancelAutoFill() {
        cancelled = true
        isFilling = false
        handler.removeCallbacksAndMessages(null)
    }

    /**
     * Tier 1 keypad button detection using the active app's Accessibility UI tree.
     * Searches strictly below [boardBottom] and ignores our own overlay package.
     */
    fun findKeypadButtonsFromTree(
        boardBottom: Float,
        maxDigit: Int,
        screenW: Int,
        screenH: Int,
        ignorePackage: String
    ): Map<Int, PointF> {
        val root = rootInActiveWindow ?: return emptyMap()
        val found = mutableMapOf<Int, Pair<PointF, Int>>() // digit -> (center, score/area)
        val tmpRect = Rect()

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24) return
            try {
                if (node.packageName?.toString() == ignorePackage) return
                if (!node.isVisibleToUser) return

                node.getBoundsInScreen(tmpRect)
                if (tmpRect.top >= boardBottom - 10f && tmpRect.bottom <= screenH + 4) {
                    val w = tmpRect.width()
                    val h = tmpRect.height()
                    if (w in 24..(screenW * 0.45f).toInt() && h in 24..(screenH * 0.25f).toInt()) {
                        val label = node.text?.toString()?.trim()
                            ?.ifEmpty { null }
                            ?: node.contentDescription?.toString()?.trim().orEmpty()
                        val digit = parseKeypadLabel(label, maxDigit)
                        if (digit in 1..maxDigit) {
                            val clickableBonus = if (node.isClickable) 1_000_000 else 0
                            val area = w * h
                            // Prefer clickable button containers over tiny sub-labels (e.g. remaining-count badges)
                            val score = clickableBonus + area
                            val prev = found[digit]
                            if (prev == null || score > prev.second) {
                                found[digit] = PointF(tmpRect.exactCenterX(), tmpRect.exactCenterY()) to score
                            }
                        }
                    }
                }

                for (i in 0 until node.childCount) {
                    walk(node.getChild(i), depth + 1)
                }
            } catch (_: Exception) {
                // Ignore transient stale nodes
            }
        }

        try {
            walk(root, 0)
        } catch (_: Exception) {
            // Return whatever was collected
        }
        return found.mapValues { it.value.first }
    }

    /**
     * Runs sequential cell -> digit button tap pairs on screen.
     */
    fun startAutoFill(
        steps: List<Pair<PointF, PointF>>,
        cellDelayMs: Long,
        onProgress: (done: Int, total: Int) -> Unit,
        onFinished: (completed: Boolean, filled: Int, message: String) -> Unit
    ) {
        cancelAutoFill()
        if (steps.isEmpty()) {
            onFinished(true, 0, "Nothing left to fill!")
            return
        }

        cancelled = false
        isFilling = true
        val tapGapMs = (cellDelayMs * 0.55f).toLong().coerceIn(55L, 160L)
        val total = steps.size

        fun runStep(index: Int) {
            if (cancelled) {
                isFilling = false
                onFinished(false, index, "Auto-Fill stopped ($index/$total)")
                return
            }
            if (index >= total) {
                isFilling = false
                onFinished(true, total, "Auto-Filled $total/$total cells!")
                return
            }

            val (cellPt, digitPt) = steps[index]
            onProgress(index + 1, total)

            dispatchTap(cellPt.x, cellPt.y, durationMs = 35L) { ok1 ->
                if (cancelled) {
                    isFilling = false
                    onFinished(false, index, "Auto-Fill stopped ($index/$total)")
                    return@dispatchTap
                }
                if (!ok1) {
                    isFilling = false
                    onFinished(false, index, "Tap blocked at cell ${index + 1}/$total")
                    return@dispatchTap
                }
                handler.postDelayed({
                    if (cancelled) {
                        isFilling = false
                        onFinished(false, index, "Auto-Fill stopped ($index/$total)")
                        return@postDelayed
                    }
                    dispatchTap(digitPt.x, digitPt.y, durationMs = 35L) { ok2 ->
                        if (cancelled) {
                            isFilling = false
                            onFinished(false, index + 1, "Auto-Fill stopped (${index + 1}/$total)")
                            return@dispatchTap
                        }
                        if (!ok2) {
                            isFilling = false
                            onFinished(false, index, "Digit tap blocked at ${index + 1}/$total")
                            return@dispatchTap
                        }
                        handler.postDelayed({ runStep(index + 1) }, cellDelayMs)
                    }
                }, tapGapMs)
            }
        }

        // Small initial grace pause so the user sees Auto-Fill start
        handler.postDelayed({ runStep(0) }, 120L)
    }

    private fun dispatchTap(x: Float, y: Float, durationMs: Long, onDone: (Boolean) -> Unit) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone(false)
                }
            },
            handler
        )
        if (!dispatched) onDone(false)
    }

    companion object {
        @Volatile
        var instance: SudokuAutoFillService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val expected = "${context.packageName}/${SudokuAutoFillService::class.java.name}"
            val shortExpected = "${context.packageName}/.automation.SudokuAutoFillService"
            return enabled.contains(expected) || enabled.contains(shortExpected)
        }

        internal fun parseKeypadLabel(raw: String, maxDigit: Int): Int {
            val s = raw.trim()
            if (s.isEmpty()) return 0
            // Exact match first ("1".."16" or "A".."G")
            val direct = SudokuLayout.parseSymbol(s, maxDigit)
            if (direct in 1..maxDigit) return direct
            // Handle buttons whose text includes remaining count below, e.g. "5\n2" or "5 2"
            val firstToken = s.split('\n', ' ', '\t').firstOrNull().orEmpty()
            if (firstToken.isNotEmpty() && firstToken.length <= 2) {
                return SudokuLayout.parseSymbol(firstToken, maxDigit)
            }
            return 0
        }
    }
}
