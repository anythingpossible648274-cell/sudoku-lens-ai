package com.sudokulens.ai.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import com.sudokulens.ai.model.OverlaySolution
import kotlin.math.min

/**
 * Click-through full-screen transparent overlay that renders solved Sudoku numbers
 * directly inside the empty cells of whatever Sudoku app is visible underneath.
 */
class SolutionOverlayView(context: Context) : View(context) {

    var solution: OverlaySolution? = null
        set(value) {
            field = value
            invalidate()
        }

    var accentColor: Int = Color.parseColor("#22D3EE")
        set(value) {
            field = value
            updatePaints()
            invalidate()
        }

    var showBadges: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var fontScale: Float = 1.0f
        set(value) {
            field = value
            invalidate()
        }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val boxLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(185, 10, 15, 28)
    }

    private val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val hintGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(90, 251, 191, 36)
    }

    private val hintBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = Color.parseColor("#FBBF24")
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = Color.argb(210, 0, 0, 0)
    }

    private val tempRect = RectF()

    init {
        updatePaints()
    }

    private fun updatePaints() {
        borderPaint.color = Color.argb(
            180,
            Color.red(accentColor),
            Color.green(accentColor),
            Color.blue(accentColor)
        )
        boxLinePaint.color = Color.argb(
            85,
            Color.red(accentColor),
            Color.green(accentColor),
            Color.blue(accentColor)
        )
        badgeStrokePaint.color = Color.argb(
            135,
            Color.red(accentColor),
            Color.green(accentColor),
            Color.blue(accentColor)
        )
        textPaint.color = accentColor
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sol = solution ?: return
        val b = sol.bounds
        val gridW = b.width()
        val gridH = b.height()
        if (gridW < 60f || gridH < 60f) return

        val cellW = gridW / 9f
        val cellH = gridH / 9f
        val baseCell = min(cellW, cellH)

        // Draw crisp subtle outer frame + 3x3 guide lines so alignment is visually obvious
        canvas.drawRoundRect(b, 8f, 8f, borderPaint)
        for (i in 1..2) {
            val vx = b.left + cellW * i * 3
            val hy = b.top + cellH * i * 3
            canvas.drawLine(vx, b.top, vx, b.bottom, boxLinePaint)
            canvas.drawLine(b.left, hy, b.right, hy, boxLinePaint)
        }

        val textSize = baseCell * 0.56f * fontScale
        textPaint.textSize = textSize
        shadowPaint.textSize = textSize
        val fm = textPaint.fontMetrics
        val baselineOffset = -(fm.ascent + fm.descent) / 2f

        val padX = cellW * 0.10f
        val padY = cellH * 0.10f
        val badgeRadius = baseCell * 0.18f

        for (r in 0 until 9) {
            for (c in 0 until 9) {
                // Never draw over original given clues
                if (sol.original[r][c] != 0) continue

                val isLastHint = sol.lastHintCell == (r to c)
                val shouldDraw = if (sol.hintOnlyMode) {
                    (r to c) in sol.revealedHints
                } else {
                    true
                }
                if (!shouldDraw) continue

                val digit = sol.solved[r][c]
                if (digit !in 1..9) continue

                val left = b.left + c * cellW
                val top = b.top + r * cellH
                val right = left + cellW
                val bottom = top + cellH
                val cx = (left + right) / 2f
                val cy = (top + bottom) / 2f

                tempRect.set(left + padX, top + padY, right - padX, bottom - padY)

                if (isLastHint) {
                    canvas.drawRoundRect(tempRect, badgeRadius, badgeRadius, hintGlowPaint)
                    canvas.drawRoundRect(tempRect, badgeRadius, badgeRadius, hintBorderPaint)
                } else if (showBadges) {
                    canvas.drawRoundRect(tempRect, badgeRadius, badgeRadius, badgePaint)
                    canvas.drawRoundRect(tempRect, badgeRadius, badgeRadius, badgeStrokePaint)
                }

                val digitStr = digit.toString()
                if (!showBadges) {
                    // Draw subtle dark shadow outline for legibility on white themes
                    canvas.drawText(digitStr, cx + 2f, cy + baselineOffset + 2f, shadowPaint)
                }
                textPaint.color = if (isLastHint) Color.parseColor("#FDE68A") else accentColor
                canvas.drawText(digitStr, cx, cy + baselineOffset, textPaint)
            }
        }
    }
}
