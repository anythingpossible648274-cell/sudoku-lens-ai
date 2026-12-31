package com.sudokulens.ai.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.util.ScreenUtils
import kotlin.math.abs

/**
 * Interactive full-screen alignment overlay allowing the user to manually drag & resize
 * the grid bounding box AND optionally pick the box layout (Auto, 2×2, 2×3, 3×2, 3×3, 4×3, etc.).
 */
@SuppressLint("ViewConstructor")
class GridAdjustView(
    context: Context,
    initialBounds: RectF,
    initialLayout: SudokuLayout = SudokuLayout.STANDARD,
    private val initialForcedLayout: SudokuLayout? = null,
    private val onConfirm: (RectF, SudokuLayout?) -> Unit,
    private val onResetAuto: () -> Unit,
    private val onCancel: () -> Unit
) : FrameLayout(context) {

    private val box = RectF(initialBounds)
    private var selectedForcedLayout: SudokuLayout? = initialForcedLayout
    private var previewLayout: SudokuLayout = initialForcedLayout ?: initialLayout
    private val canvasView = AdjustCanvasView(context)
    private val hintTv: TextView
    private val chipViews = mutableMapOf<SudokuLayout?, TextView>()

    init {
        addView(
            canvasView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EB0B1120"))
            val p = ScreenUtils.dpToPx(context, 14f)
            setPadding(p, p, p, p)
        }

        hintTv = TextView(context).apply {
            setTextColor(Color.parseColor("#F1F5FF"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, ScreenUtils.dpToPx(context, 8f))
        }
        panel.addView(hintTv)

        // Horizontal box-type selector: Auto + all common box layouts
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 0, 0, ScreenUtils.dpToPx(context, 10f))
        }
        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val options: List<SudokuLayout?> = listOf(null) + SudokuLayout.QUICK_PICKS
        for (opt in options) {
            val chip = TextView(context).apply {
                text = opt?.shortLabel ?: "Auto"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                val px = ScreenUtils.dpToPx(context, 11f)
                val py = ScreenUtils.dpToPx(context, 6f)
                setPadding(px, py, px, py)
                setOnClickListener {
                    selectedForcedLayout = opt
                    previewLayout = opt ?: initialLayout
                    refreshChips()
                    canvasView.invalidate()
                }
            }
            val clp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = ScreenUtils.dpToPx(context, 6f)
            }
            chipViews[opt] = chip
            chipRow.addView(chip, clp)
        }
        chipScroll.addView(chipRow)
        panel.addView(chipScroll)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val btnAuto = makeBtn("Reset Auto", "#334155") { onResetAuto() }
        val btnCancel = makeBtn("Cancel", "#7F1D1D") { onCancel() }
        val btnApply = makeBtn("Lock & Solve", "#0891B2") {
            onConfirm(RectF(box), selectedForcedLayout)
        }

        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = ScreenUtils.dpToPx(context, 6f)
        }
        val lpLast = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f)
        row.addView(btnAuto, lp)
        row.addView(btnCancel, lp)
        row.addView(btnApply, lpLast)
        panel.addView(row)

        val panelLp = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            val m = ScreenUtils.dpToPx(context, 16f)
            setMargins(m, m, m, ScreenUtils.dpToPx(context, 38f))
        }
        addView(panel, panelLp)
        refreshChips()
    }

    private fun refreshChips() {
        val label = if (selectedForcedLayout == null) {
            "Auto-detect box • Drag corners to match grid (${previewLayout.label})"
        } else {
            "Locked to ${previewLayout.label} • Drag corners to match grid"
        }
        hintTv.text = label
        for ((opt, tv) in chipViews) {
            val active = opt == selectedForcedLayout
            tv.setTextColor(if (active) Color.parseColor("#0B0F1A") else Color.parseColor("#CBD5E1"))
            tv.background = GradientDrawable().apply {
                cornerRadius = ScreenUtils.dpToPx(context, 14f).toFloat()
                setColor(if (active) Color.parseColor("#22D3EE") else Color.parseColor("#1E293B"))
                setStroke(1, if (active) Color.parseColor("#22D3EE") else Color.parseColor("#334155"))
            }
        }
    }

    private fun makeBtn(label: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(bgHex))
            setOnClickListener { onClick() }
        }
    }

    private inner class AdjustCanvasView(context: Context) : View(context) {

        private val dimPaint = Paint().apply {
            color = Color.argb(120, 0, 0, 0)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            color = Color.parseColor("#22D3EE")
        }
        private val subLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = Color.argb(185, 34, 211, 238)
        }
        private val thinLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f
            color = Color.argb(80, 255, 255, 255)
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#22D3EE")
        }
        private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.parseColor("#0B0F1A")
        }

        private val handleRadius = ScreenUtils.dpToPx(context, 15f).toFloat()
        private val touchSlop = ScreenUtils.dpToPx(context, 28f).toFloat()
        private val minSize = ScreenUtils.dpToPx(context, 140f).toFloat()

        private var activeHandle = HANDLE_NONE
        private var lastX = 0f
        private var lastY = 0f

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()

            canvas.drawRect(0f, 0f, w, box.top, dimPaint)
            canvas.drawRect(0f, box.bottom, w, h, dimPaint)
            canvas.drawRect(0f, box.top, box.left, box.bottom, dimPaint)
            canvas.drawRect(box.right, box.top, w, box.bottom, dimPaint)

            // Draw exact preview lines matching selected boxRows × boxCols layout
            val n = previewLayout.size
            val cw = box.width() / n.toFloat()
            val ch = box.height() / n.toFloat()
            for (i in 1 until n) {
                val vx = box.left + i * cw
                val hy = box.top + i * ch
                canvas.drawLine(vx, box.top, vx, box.bottom, if (i % previewLayout.boxCols == 0) subLinePaint else thinLinePaint)
                canvas.drawLine(box.left, hy, box.right, hy, if (i % previewLayout.boxRows == 0) subLinePaint else thinLinePaint)
            }

            canvas.drawRect(box, borderPaint)

            val corners = listOf(
                box.left to box.top,
                box.right to box.top,
                box.left to box.bottom,
                box.right to box.bottom
            )
            for ((cx, cy) in corners) {
                canvas.drawCircle(cx, cy, handleRadius, handlePaint)
                canvas.drawCircle(cx, cy, handleRadius, handleStrokePaint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x
            val y = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeHandle = hitTest(x, y)
                    lastX = x
                    lastY = y
                    return activeHandle != HANDLE_NONE
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = x - lastX
                    val dy = y - lastY
                    lastX = x
                    lastY = y
                    when (activeHandle) {
                        HANDLE_TL -> {
                            box.left = (box.left + dx).coerceIn(0f, box.right - minSize)
                            box.top = (box.top + dy).coerceIn(0f, box.bottom - minSize)
                        }
                        HANDLE_TR -> {
                            box.right = (box.right + dx).coerceIn(box.left + minSize, width.toFloat())
                            box.top = (box.top + dy).coerceIn(0f, box.bottom - minSize)
                        }
                        HANDLE_BL -> {
                            box.left = (box.left + dx).coerceIn(0f, box.right - minSize)
                            box.bottom = (box.bottom + dy).coerceIn(box.top + minSize, height.toFloat())
                        }
                        HANDLE_BR -> {
                            box.right = (box.right + dx).coerceIn(box.left + minSize, width.toFloat())
                            box.bottom = (box.bottom + dy).coerceIn(box.top + minSize, height.toFloat())
                        }
                        HANDLE_MOVE -> {
                            val bw = box.width()
                            val bh = box.height()
                            val nl = (box.left + dx).coerceIn(0f, width - bw)
                            val nt = (box.top + dy).coerceIn(0f, height - bh)
                            box.set(nl, nt, nl + bw, nt + bh)
                        }
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeHandle = HANDLE_NONE
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun hitTest(x: Float, y: Float): Int {
            if (abs(x - box.left) <= touchSlop && abs(y - box.top) <= touchSlop) return HANDLE_TL
            if (abs(x - box.right) <= touchSlop && abs(y - box.top) <= touchSlop) return HANDLE_TR
            if (abs(x - box.left) <= touchSlop && abs(y - box.bottom) <= touchSlop) return HANDLE_BL
            if (abs(x - box.right) <= touchSlop && abs(y - box.bottom) <= touchSlop) return HANDLE_BR
            if (box.contains(x, y)) return HANDLE_MOVE
            return HANDLE_NONE
        }
    }

    companion object {
        private const val HANDLE_NONE = 0
        private const val HANDLE_TL = 1
        private const val HANDLE_TR = 2
        private const val HANDLE_BL = 3
        private const val HANDLE_BR = 4
        private const val HANDLE_MOVE = 5
    }
}
