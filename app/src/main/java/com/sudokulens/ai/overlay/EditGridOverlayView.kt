package com.sudokulens.ai.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.sudokulens.ai.solver.SudokuSolver
import com.sudokulens.ai.util.ScreenUtils

/**
 * Compact floating 9x9 grid editor allowing instant correction of any misread digit
 * and immediate re-solving in <5ms directly over the Sudoku app.
 */
@SuppressLint("ViewConstructor")
class EditGridOverlayView(
    context: Context,
    initialGrid: Array<IntArray>,
    private val onSolveRequested: (Array<IntArray>) -> Unit,
    private val onDismiss: () -> Unit
) : LinearLayout(context) {

    private val grid: Array<IntArray> = Array(9) { r -> initialGrid[r].clone() }
    private val cells = Array(9) { arrayOfNulls<TextView>(9) }
    private var selectedRow = 0
    private var selectedCol = 0
    private val statusText: TextView

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.argb(215, 7, 10, 18))
        val outerPad = ScreenUtils.dpToPx(context, 16f)
        setPadding(outerPad, outerPad, outerPad, outerPad)

        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#131A2E"))
                cornerRadius = ScreenUtils.dpToPx(context, 18f).toFloat()
                setStroke(ScreenUtils.dpToPx(context, 1.5f), Color.parseColor("#334155"))
            }
            val cp = ScreenUtils.dpToPx(context, 14f)
            setPadding(cp, cp, cp, cp)
        }

        val title = TextView(context).apply {
            text = "Verify / Edit Sudoku Digits"
            setTextColor(Color.parseColor("#F1F5FF"))
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        card.addView(title)

        statusText = TextView(context).apply {
            text = "Tap a cell to fix any misread digit, then tap Solve"
            setTextColor(Color.parseColor("#94A3C8"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, ScreenUtils.dpToPx(context, 4f), 0, ScreenUtils.dpToPx(context, 10f))
        }
        card.addView(statusText)

        // 9x9 Grid
        val boardLayout = GridLayout(context).apply {
            rowCount = 9
            columnCount = 9
            setBackgroundColor(Color.parseColor("#22D3EE"))
            val bp = ScreenUtils.dpToPx(context, 2f)
            setPadding(bp, bp, bp, bp)
        }

        val screenW = ScreenUtils.getRealScreenSize(context).width
        val boardSize = (screenW - ScreenUtils.dpToPx(context, 68f)).coerceAtLeast(240)
        val cellSize = boardSize / 9

        for (r in 0 until 9) {
            for (c in 0 until 9) {
                val tv = TextView(context).apply {
                    gravity = Gravity.CENTER
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setOnClickListener {
                        selectedRow = r
                        selectedCol = c
                        refreshGrid()
                    }
                }
                val lp = GridLayout.LayoutParams(
                    GridLayout.spec(r),
                    GridLayout.spec(c)
                ).apply {
                    width = cellSize
                    height = cellSize
                    val topM = if (r % 3 == 0 && r > 0) 4 else 1
                    val leftM = if (c % 3 == 0 && c > 0) 4 else 1
                    setMargins(leftM, topM, 1, 1)
                }
                cells[r][c] = tv
                boardLayout.addView(tv, lp)
            }
        }
        val boardLp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        card.addView(boardLayout, boardLp)

        // Keypad row 1..5 and 6..9 + Clear
        val keypad1 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            val topM = ScreenUtils.dpToPx(context, 12f)
            setPadding(0, topM, 0, ScreenUtils.dpToPx(context, 4f))
        }
        for (d in 1..5) {
            keypad1.addView(makeDigitBtn(d.toString()) { setSelectedDigit(d) }, digitBtnLp())
        }
        card.addView(keypad1)

        val keypad2 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(0, 0, 0, ScreenUtils.dpToPx(context, 12f))
        }
        for (d in 6..9) {
            keypad2.addView(makeDigitBtn(d.toString()) { setSelectedDigit(d) }, digitBtnLp())
        }
        keypad2.addView(makeDigitBtn("⌫", "#7F1D1D") { setSelectedDigit(0) }, digitBtnLp())
        card.addView(keypad2)

        // Action row
        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
        }
        val btnCancel = Button(context).apply {
            text = "Cancel"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#334155"))
            setOnClickListener { onDismiss() }
        }
        val btnSolve = Button(context).apply {
            text = "Solve Now"
            isAllCaps = false
            setTextColor(Color.parseColor("#0B0F1A"))
            setBackgroundColor(Color.parseColor("#22D3EE"))
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener {
                val copy = Array(9) { r -> grid[r].clone() }
                onSolveRequested(copy)
            }
        }
        actions.addView(
            btnCancel,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = ScreenUtils.dpToPx(context, 8f)
            }
        )
        actions.addView(btnSolve, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.4f))
        card.addView(actions)

        addView(card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        refreshGrid()
    }

    private fun digitBtnLp(): LayoutParams =
        LayoutParams(0, ScreenUtils.dpToPx(context, 42f), 1f).apply {
            val m = ScreenUtils.dpToPx(context, 2f)
            setMargins(m, 0, m, 0)
        }

    private fun makeDigitBtn(label: String, bgHex: String = "#1E293B", onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 0)
            setBackgroundColor(Color.parseColor(bgHex))
            setOnClickListener { onClick() }
        }
    }

    private fun setSelectedDigit(digit: Int) {
        grid[selectedRow][selectedCol] = digit
        refreshGrid()
    }

    private fun refreshGrid() {
        val conflicts = SudokuSolver.findConflicts(grid)
        if (conflicts.isNotEmpty()) {
            statusText.text = "⚠ ${conflicts.size} conflicting cells highlighted in red"
            statusText.setTextColor(Color.parseColor("#FB7185"))
        } else {
            val clues = grid.sumOf { row -> row.count { it in 1..9 } }
            statusText.text = "$clues digits entered • Tap a cell to edit"
            statusText.setTextColor(Color.parseColor("#94A3C8"))
        }

        for (r in 0 until 9) {
            for (c in 0 until 9) {
                val tv = cells[r][c] ?: continue
                val v = grid[r][c]
                tv.text = if (v in 1..9) v.toString() else ""

                val isSelected = r == selectedRow && c == selectedCol
                val isConflict = (r to c) in conflicts
                val bg = when {
                    isSelected -> Color.parseColor("#0891B2")
                    isConflict -> Color.parseColor("#881337")
                    else -> Color.parseColor("#0F172A")
                }
                tv.setBackgroundColor(bg)
                tv.setTextColor(
                    when {
                        isSelected -> Color.WHITE
                        isConflict -> Color.parseColor("#FECDD3")
                        v in 1..9 -> Color.parseColor("#F1F5FF")
                        else -> Color.TRANSPARENT
                    }
                )
            }
        }
    }
}
