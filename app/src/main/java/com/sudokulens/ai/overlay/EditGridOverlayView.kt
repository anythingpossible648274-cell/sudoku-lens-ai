package com.sudokulens.ai.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.solver.SudokuSolver
import com.sudokulens.ai.util.ScreenUtils
import kotlin.math.ceil

/**
 * Dynamic floating Sudoku editor supporting ALL rectangular-box layouts
 * (2×2, 2×3, 3×2, 3×3, 2×4, 4×2, 3×4, 4×3, 4×4).
 *
 * Displays exact box dividers, live conflict highlights for the active box type,
 * quick box-type switching, and a matching 1..N keypad.
 */
@SuppressLint("ViewConstructor")
class EditGridOverlayView(
    context: Context,
    initialGrid: Array<IntArray>,
    initialLayout: SudokuLayout = SudokuLayout.defaultForSize(initialGrid.size),
    private val onSolveRequested: (Array<IntArray>, SudokuLayout) -> Unit,
    private val onDismiss: () -> Unit
) : LinearLayout(context) {

    private var currentLayout: SudokuLayout = initialLayout
    private var grid: Array<IntArray> = resizeGrid(initialGrid, initialLayout.size)
    private var cells: Array<Array<TextView?>> = emptyArray()
    private var selectedRow = 0
    private var selectedCol = 0

    private val statusText: TextView
    private val boardContainer: FrameLayout
    private val keypadContainer: LinearLayout
    private val chipViews = mutableMapOf<SudokuLayout, TextView>()

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.argb(215, 7, 10, 18))
        val outerPad = ScreenUtils.dpToPx(context, 14f)
        setPadding(outerPad, outerPad, outerPad, outerPad)

        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#131A2E"))
                cornerRadius = ScreenUtils.dpToPx(context, 18f).toFloat()
                setStroke(ScreenUtils.dpToPx(context, 1.5f), Color.parseColor("#334155"))
            }
            val cp = ScreenUtils.dpToPx(context, 12f)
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
            setPadding(0, ScreenUtils.dpToPx(context, 3f), 0, ScreenUtils.dpToPx(context, 8f))
        }
        card.addView(statusText)

        // Box type selector strip (lets users switch 2×3 ↔ 3×2, 4×3 ↔ 3×4, etc. live!)
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 0, 0, ScreenUtils.dpToPx(context, 8f))
        }
        val chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (opt in SudokuLayout.QUICK_PICKS) {
            val chip = TextView(context).apply {
                text = opt.shortLabel
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                val px = ScreenUtils.dpToPx(context, 10f)
                val py = ScreenUtils.dpToPx(context, 5f)
                setPadding(px, py, px, py)
                setOnClickListener { switchLayout(opt) }
            }
            val clp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = ScreenUtils.dpToPx(context, 5f)
            }
            chipViews[opt] = chip
            chipRow.addView(chip, clp)
        }
        chipScroll.addView(chipRow)
        card.addView(chipScroll)

        boardContainer = FrameLayout(context)
        val boardLp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        card.addView(boardContainer, boardLp)

        keypadContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, ScreenUtils.dpToPx(context, 10f), 0, ScreenUtils.dpToPx(context, 10f))
        }
        card.addView(keypadContainer)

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
                val n = currentLayout.size
                val copy = Array(n) { r -> grid[r].clone() }
                onSolveRequested(copy, currentLayout)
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

        val maxCardW = (ScreenUtils.getRealScreenSize(context).width - ScreenUtils.dpToPx(context, 28f))
            .coerceAtLeast(280)
        addView(card, LayoutParams(maxCardW, LayoutParams.WRAP_CONTENT))

        rebuildBoardAndKeypad()
    }

    private fun switchLayout(newLayout: SudokuLayout) {
        if (newLayout == currentLayout) return
        val newSize = newLayout.size
        if (newSize != grid.size) {
            grid = resizeGrid(grid, newSize)
            selectedRow = selectedRow.coerceIn(0, newSize - 1)
            selectedCol = selectedCol.coerceIn(0, newSize - 1)
        }
        currentLayout = newLayout
        rebuildBoardAndKeypad()
    }

    private fun resizeGrid(src: Array<IntArray>, targetSize: Int): Array<IntArray> {
        val out = Array(targetSize) { IntArray(targetSize) }
        for (r in 0 until minOf(targetSize, src.size)) {
            for (c in 0 until minOf(targetSize, src[r].size)) {
                val v = src[r][c]
                out[r][c] = if (v in 1..targetSize) v else 0
            }
        }
        return out
    }

    private fun rebuildBoardAndKeypad() {
        refreshChips()
        val n = currentLayout.size

        // Rebuild dynamic N×N GridLayout with exact boxRows × boxCols dividers
        boardContainer.removeAllViews()
        val boardLayout = GridLayout(context).apply {
            rowCount = n
            columnCount = n
            setBackgroundColor(Color.parseColor("#22D3EE"))
            val bp = ScreenUtils.dpToPx(context, 2f)
            setPadding(bp, bp, bp, bp)
        }

        val screenW = ScreenUtils.getRealScreenSize(context).width
        val availableBoardW = (screenW - ScreenUtils.dpToPx(context, 68f)).coerceAtLeast(240)
        val totalMargins = (n * 2) + (currentLayout.boxesPerRow - 1) * 3
        val cellSize = ((availableBoardW - totalMargins) / n).coerceAtLeast(18)
        val cellTextSize = when {
            n <= 4 -> 22f
            n <= 6 -> 19f
            n <= 9 -> 15f
            n <= 12 -> 11.5f
            else -> 9.5f
        }

        cells = Array(n) { arrayOfNulls<TextView>(n) }
        for (r in 0 until n) {
            for (c in 0 until n) {
                val tv = TextView(context).apply {
                    gravity = Gravity.CENTER
                    textSize = cellTextSize
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, 0, 0)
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
                    val topM = if (r % currentLayout.boxRows == 0 && r > 0) 4 else 1
                    val leftM = if (c % currentLayout.boxCols == 0 && c > 0) 4 else 1
                    setMargins(leftM, topM, 1, 1)
                }
                cells[r][c] = tv
                boardLayout.addView(tv, lp)
            }
        }
        boardContainer.addView(
            boardLayout,
            FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )

        // Rebuild dynamic keypad for 1..N + Clear
        keypadContainer.removeAllViews()
        val totalBtns = n + 1 // digits 1..n plus backspace
        val perRow = when {
            n <= 4 -> 5
            n <= 6 -> 4
            n <= 9 -> 5
            else -> 6
        }
        val rows = ceil(totalBtns.toDouble() / perRow).toInt()
        val btnHeight = ScreenUtils.dpToPx(context, if (rows <= 2) 42f else 36f)
        for (rowIdx in 0 until rows) {
            val rowLayout = LinearLayout(context).apply {
                orientation = HORIZONTAL
                if (rowIdx > 0) setPadding(0, ScreenUtils.dpToPx(context, 4f), 0, 0)
            }
            for (colIdx in 0 until perRow) {
                val idx = rowIdx * perRow + colIdx
                if (idx < n) {
                    val d = idx + 1
                    rowLayout.addView(makeDigitBtn(d.toString(), "#1E293B") { setSelectedDigit(d) }, digitBtnLp(btnHeight))
                } else if (idx == n) {
                    rowLayout.addView(makeDigitBtn("⌫", "#7F1D1D") { setSelectedDigit(0) }, digitBtnLp(btnHeight))
                }
            }
            keypadContainer.addView(rowLayout)
        }

        refreshGrid()
    }

    private fun refreshChips() {
        for ((opt, tv) in chipViews) {
            val active = opt == currentLayout
            tv.setTextColor(if (active) Color.parseColor("#0B0F1A") else Color.parseColor("#CBD5E1"))
            tv.background = GradientDrawable().apply {
                cornerRadius = ScreenUtils.dpToPx(context, 12f).toFloat()
                setColor(if (active) Color.parseColor("#22D3EE") else Color.parseColor("#1E293B"))
                setStroke(1, if (active) Color.parseColor("#22D3EE") else Color.parseColor("#334155"))
            }
        }
    }

    private fun digitBtnLp(heightPx: Int): LayoutParams =
        LayoutParams(0, heightPx, 1f).apply {
            val m = ScreenUtils.dpToPx(context, 2f)
            setMargins(m, 0, m, 0)
        }

    private fun makeDigitBtn(label: String, bgHex: String = "#1E293B", onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            textSize = 14f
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
        val n = currentLayout.size
        val conflicts = SudokuSolver.findConflicts(grid, currentLayout)
        if (conflicts.isNotEmpty()) {
            statusText.text = "⚠ ${conflicts.size} conflicts (${currentLayout.label}) highlighted in red"
            statusText.setTextColor(Color.parseColor("#FB7185"))
        } else {
            val clues = grid.sumOf { row -> row.count { it in 1..n } }
            statusText.text = "${currentLayout.label} • $clues digits entered"
            statusText.setTextColor(Color.parseColor("#94A3C8"))
        }

        for (r in 0 until n) {
            for (c in 0 until n) {
                val tv = cells[r][c] ?: continue
                val v = grid[r][c]
                tv.text = if (v in 1..n) SudokuLayout.formatSymbol(v) else ""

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
                        v in 1..n -> Color.parseColor("#F1F5FF")
                        else -> Color.TRANSPARENT
                    }
                )
            }
        }
    }
}
