package com.sudokulens.ai.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.util.ScreenUtils

/**
 * Built-in multi-variant Sudoku board (9×9 3×3 and 6×6 2×3) so users can test
 * automatic box detection, GridDetector, ML Kit OCR, and Gemini Vision AI immediately!
 */
class PracticeActivity : AppCompatActivity() {

    private data class PracticePuzzle(
        val name: String,
        val layout: SudokuLayout,
        val grid: Array<IntArray>
    )

    private var puzzleIndex = 0
    private var darkMode = false
    private lateinit var rootLayout: LinearLayout
    private lateinit var boardContainer: FrameLayout
    private lateinit var titleTv: TextView
    private lateinit var subtitleTv: TextView

    private val puzzles = listOf(
        // Classic 9x9 (3x3 box)
        PracticePuzzle(
            name = "Classic 3×3 (9×9)",
            layout = SudokuLayout(3, 3),
            grid = arrayOf(
                intArrayOf(5, 3, 0, 0, 7, 0, 0, 0, 0),
                intArrayOf(6, 0, 0, 1, 9, 5, 0, 0, 0),
                intArrayOf(0, 9, 8, 0, 0, 0, 0, 6, 0),
                intArrayOf(8, 0, 0, 0, 6, 0, 0, 0, 3),
                intArrayOf(4, 0, 0, 8, 0, 3, 0, 0, 1),
                intArrayOf(7, 0, 0, 0, 2, 0, 0, 0, 6),
                intArrayOf(0, 6, 0, 0, 0, 0, 2, 8, 0),
                intArrayOf(0, 0, 0, 4, 1, 9, 0, 0, 5),
                intArrayOf(0, 0, 0, 0, 8, 0, 0, 7, 9)
            )
        ),
        // Mini 6x6 (2x3 box)
        PracticePuzzle(
            name = "Mini 2×3 (6×6)",
            layout = SudokuLayout(2, 3),
            grid = arrayOf(
                intArrayOf(0, 1, 0, 3, 0, 5),
                intArrayOf(3, 0, 0, 0, 2, 1),
                intArrayOf(6, 3, 2, 1, 5, 0),
                intArrayOf(5, 4, 1, 2, 0, 0),
                intArrayOf(0, 5, 3, 6, 4, 2),
                intArrayOf(4, 0, 0, 0, 1, 3)
            )
        ),
        // Hard 9x9 (3x3 box)
        PracticePuzzle(
            name = "Hard 3×3 (9×9)",
            layout = SudokuLayout(3, 3),
            grid = arrayOf(
                intArrayOf(0, 0, 0, 2, 6, 0, 7, 0, 1),
                intArrayOf(6, 8, 0, 0, 7, 0, 0, 9, 0),
                intArrayOf(1, 9, 0, 0, 0, 4, 5, 0, 0),
                intArrayOf(8, 2, 0, 1, 0, 0, 0, 4, 0),
                intArrayOf(0, 0, 4, 6, 0, 2, 9, 0, 0),
                intArrayOf(0, 5, 0, 0, 0, 3, 0, 2, 8),
                intArrayOf(0, 0, 9, 3, 0, 0, 0, 7, 4),
                intArrayOf(0, 4, 0, 0, 5, 0, 0, 3, 6),
                intArrayOf(7, 0, 3, 0, 1, 8, 0, 0, 0)
            )
        )
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val p = ScreenUtils.dpToPx(this@PracticeActivity, 16f)
            setPadding(p, ScreenUtils.dpToPx(this@PracticeActivity, 36f), p, p)
        }

        titleTv = TextView(this).apply {
            text = "Practice Sudoku Board"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F1F5FF"))
        }
        rootLayout.addView(titleTv)

        subtitleTv = TextView(this).apply {
            text = "Tap the floating bubble → Solve to see answers appear right here!"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#94A3C8"))
            setPadding(0, ScreenUtils.dpToPx(this@PracticeActivity, 6f), 0, ScreenUtils.dpToPx(this@PracticeActivity, 20f))
        }
        rootLayout.addView(subtitleTv)

        boardContainer = FrameLayout(this)
        rootLayout.addView(boardContainer)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, ScreenUtils.dpToPx(this@PracticeActivity, 24f), 0, 0)
        }
        val btnNext = Button(this).apply {
            text = "Next Puzzle"
            isAllCaps = false
            setOnClickListener {
                puzzleIndex = (puzzleIndex + 1) % puzzles.size
                renderBoard()
            }
        }
        val btnTheme = Button(this).apply {
            text = "Toggle Light/Dark"
            isAllCaps = false
            setOnClickListener {
                darkMode = !darkMode
                renderBoard()
            }
        }
        btnRow.addView(btnNext, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = ScreenUtils.dpToPx(this@PracticeActivity, 10f)
        })
        btnRow.addView(btnTheme)
        rootLayout.addView(btnRow)

        val btnBack = Button(this).apply {
            text = "Back to Dashboard"
            isAllCaps = false
            setOnClickListener { finish() }
        }
        rootLayout.addView(btnBack, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = ScreenUtils.dpToPx(this@PracticeActivity, 8f)
        })

        setContentView(rootLayout)
        renderBoard()
    }

    private fun renderBoard() {
        val puzzle = puzzles[puzzleIndex]
        val layout = puzzle.layout
        val n = layout.size

        rootLayout.setBackgroundColor(if (darkMode) Color.parseColor("#0B0F1A") else Color.parseColor("#E2E8F0"))
        titleTv.text = "Practice: ${puzzle.name}"
        titleTv.setTextColor(if (darkMode) Color.parseColor("#F1F5FF") else Color.parseColor("#0F172A"))
        subtitleTv.setTextColor(if (darkMode) Color.parseColor("#94A3C8") else Color.parseColor("#334155"))

        val cellBg = if (darkMode) Color.parseColor("#111827") else Color.WHITE
        val textCol = if (darkMode) Color.parseColor("#F8FAFC") else Color.parseColor("#0F172A")

        val screenW = ScreenUtils.getRealScreenSize(this).width
        val boardSize = (screenW - ScreenUtils.dpToPx(this, 36f)).coerceAtLeast(280)
        val totalMargins = (n * 3) + (layout.boxesPerRow - 1) * 5 + 12
        val cellSize = (boardSize - totalMargins) / n

        val boardLayout = GridLayout(this).apply {
            rowCount = n
            columnCount = n
            setPadding(8, 8, 8, 8)
            setBackgroundColor(if (darkMode) Color.parseColor("#34D399") else Color.parseColor("#1E293B"))
        }

        for (r in 0 until n) {
            for (c in 0 until n) {
                val v = puzzle.grid[r][c]
                val tv = TextView(this).apply {
                    gravity = Gravity.CENTER
                    textSize = if (n <= 6) 24f else 20f
                    typeface = Typeface.DEFAULT_BOLD
                    setBackgroundColor(cellBg)
                    setTextColor(textCol)
                    text = if (v in 1..n) v.toString() else ""
                }
                val lp = GridLayout.LayoutParams(
                    GridLayout.spec(r),
                    GridLayout.spec(c)
                ).apply {
                    width = cellSize
                    height = cellSize
                    val topM = if (r % layout.boxRows == 0 && r > 0) 7 else 2
                    val leftM = if (c % layout.boxCols == 0 && c > 0) 7 else 2
                    setMargins(leftM, topM, 1, 1)
                }
                boardLayout.addView(tv, lp)
            }
        }

        boardContainer.removeAllViews()
        boardContainer.addView(
            boardLayout,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
    }
}
