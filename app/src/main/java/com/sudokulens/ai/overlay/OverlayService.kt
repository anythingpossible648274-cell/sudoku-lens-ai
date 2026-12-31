package com.sudokulens.ai.overlay

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.sudokulens.ai.R
import com.sudokulens.ai.data.AppSettings
import com.sudokulens.ai.model.OverlaySolution
import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.solver.SudokuSolver
import com.sudokulens.ai.ui.MainActivity
import com.sudokulens.ai.util.ScreenUtils
import com.sudokulens.ai.vision.BoardAnalyzer
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Foreground Service powering:
 * - Persistent draggable floating button & expandable control bar
 * - Android 8..16 compliant MediaProjection screen capture
 * - Multi-variant AI Vision / Offline ML Kit board analysis (2×2 through 4×4)
 * - Click-through AR solution overlay, manual aligner, and interactive grid editor
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var settings: AppSettings
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0

    // Overlay views
    private var bubbleRoot: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleCollapsed: View? = null
    private var bubbleExpanded: View? = null
    private var tvStatus: TextView? = null
    private var btnSolve: TextView? = null
    private var btnHint: TextView? = null
    private var btnClear: TextView? = null

    private var solutionView: SolutionOverlayView? = null
    private var adjustView: GridAdjustView? = null
    private var editView: EditGridOverlayView? = null

    // Latest detected board state for Edit/Align/Hint
    private var lastGrid: Array<IntArray> = Array(9) { IntArray(9) }
    private var lastLayout: SudokuLayout = SudokuLayout.STANDARD
    private var forcedLayout: SudokuLayout? = null
    private var lastBounds: RectF? = null
    private var activeSolution: OverlaySolution? = null
    private var isSolving = false
    private var isExpanded = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                releaseProjection()
                setStatus("Screen capture stopped — tap Solve to reconnect")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        settings = AppSettings(this)
        isRunning = true
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_STYLE -> {
                applyOverlayStyle()
                return START_STICKY
            }
            ACTION_START, ACTION_ATTACH_PROJECTION -> {
                startForegroundCompat()

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    setupMediaProjection(resultCode, resultData)
                }

                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "Grant 'Display over other apps' permission first.", Toast.LENGTH_LONG).show()
                    stopSelf()
                    return START_NOT_STICKY
                }

                ensureBubbleAttached()
                applyOverlayStyle()

                if (intent.getBooleanExtra(EXTRA_AUTO_SOLVE, false)) {
                    mainHandler.postDelayed({ triggerSolve(hintOnly = false) }, 300L)
                }
            }
            else -> {
                startForegroundCompat()
                if (Settings.canDrawOverlays(this)) {
                    ensureBubbleAttached()
                }
            }
        }
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, OverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sudoku_lens)
            .setContentTitle("Sudoku Lens AI Active")
            .setContentText("Tap the floating bubble over any Sudoku game to solve")
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        releaseProjection()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data) ?: return
        projection.registerCallback(projectionCallback, mainHandler)
        mediaProjection = projection
        createOrResizeVirtualDisplay()
        setStatus("Ready • Tap Solve over any Sudoku grid")
    }

    private fun createOrResizeVirtualDisplay() {
        val projection = mediaProjection ?: return
        val size = ScreenUtils.getRealScreenSize(this)
        val density = resources.displayMetrics.densityDpi

        if (virtualDisplay != null && captureWidth == size.width && captureHeight == size.height) {
            return
        }

        virtualDisplay?.release()
        imageReader?.close()

        captureWidth = size.width
        captureHeight = size.height

        val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "SudokuLensCapture",
            captureWidth,
            captureHeight,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )
    }

    private fun releaseProjection() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.unregisterCallback(projectionCallback)
        mediaProjection?.stop()
        mediaProjection = null
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun ensureBubbleAttached() {
        if (bubbleRoot != null) return

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_floating_bubble, null)
        bubbleCollapsed = view.findViewById(R.id.bubbleCollapsed)
        bubbleExpanded = view.findViewById(R.id.bubbleExpanded)
        tvStatus = view.findViewById(R.id.tvOverlayStatus)
        btnSolve = view.findViewById(R.id.btnSolve)
        btnHint = view.findViewById(R.id.btnHint)
        btnClear = view.findViewById(R.id.btnClear)

        val btnCollapse: View = view.findViewById(R.id.btnCollapse)
        val btnEdit: View = view.findViewById(R.id.btnEdit)
        val btnAlign: View = view.findViewById(R.id.btnAlign)
        val btnClose: View = view.findViewById(R.id.btnClose)

        val screen = ScreenUtils.getRealScreenSize(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screen.width - ScreenUtils.dpToPx(this@OverlayService, 72f)
            y = ScreenUtils.dpToPx(this@OverlayService, 140f)
        }

        val collapsedTouch = makeDragListener(params, onClick = { setExpanded(true) })
        bubbleCollapsed?.setOnTouchListener(collapsedTouch)

        val collapseTouch = makeDragListener(params, onClick = { setExpanded(false) })
        btnCollapse.setOnTouchListener(collapseTouch)

        btnSolve?.setOnClickListener { triggerSolve(hintOnly = false) }
        btnHint?.setOnClickListener { triggerHint() }
        btnEdit.setOnClickListener { showEditOverlay() }
        btnAlign.setOnClickListener { showAdjustOverlay() }
        btnClear?.setOnClickListener {
            clearSolutionOverlay()
            setStatus("Overlay cleared")
        }
        btnClose.setOnClickListener { stopSelf() }

        windowManager.addView(view, params)
        bubbleRoot = view
        bubbleParams = params
    }

    private fun makeDragListener(
        params: WindowManager.LayoutParams,
        onClick: () -> Unit
    ): View.OnTouchListener {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false
        val slop = ScreenUtils.dpToPx(this, 8f)

        return View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    bubbleRoot?.let { windowManager.updateViewLayout(it, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onClick()
                    true
                }
                else -> false
            }
        }
    }

    private fun setExpanded(expand: Boolean) {
        isExpanded = expand
        bubbleCollapsed?.visibility = if (expand) View.GONE else View.VISIBLE
        bubbleExpanded?.visibility = if (expand) View.VISIBLE else View.GONE

        val params = bubbleParams ?: return
        val root = bubbleRoot ?: return
        if (expand) {
            val screen = ScreenUtils.getRealScreenSize(this)
            val estWidth = ScreenUtils.dpToPx(this, 340f)
            params.x = params.x.coerceIn(ScreenUtils.dpToPx(this, 8f), (screen.width - estWidth).coerceAtLeast(8))
            windowManager.updateViewLayout(root, params)
        }
    }

    private fun triggerSolve(hintOnly: Boolean) {
        if (isSolving) return
        if (mediaProjection == null) {
            setStatus("Requesting screen capture access…")
            startActivity(CapturePermissionActivity.createIntent(this, autoSolve = true))
            return
        }

        isSolving = true
        setExpanded(true)
        btnSolve?.text = "..."
        setStatus("Scanning screen…")

        val prevSolutionVisibility = solutionView?.visibility ?: View.GONE
        solutionView?.visibility = View.INVISIBLE
        bubbleRoot?.visibility = View.INVISIBLE

        mainHandler.postDelayed({
            val bitmap = captureScreenFrame()
            bubbleRoot?.visibility = View.VISIBLE

            if (bitmap == null) {
                solutionView?.visibility = prevSolutionVisibility
                isSolving = false
                btnSolve?.text = "Solve"
                setStatus("Capture failed — please tap Solve again")
                return@postDelayed
            }

            val lockLabel = forcedLayout?.shortLabel ?: "Auto"
            setStatus("Reading Sudoku ($lockLabel • ${settings.readerMode.label.substringBefore(" ")})…")
            val manualBounds = settings.manualBounds
            val activeForced = forcedLayout

            worker.execute {
                val analysis = BoardAnalyzer.analyzeAndSolve(bitmap, settings, manualBounds, activeForced)
                bitmap.recycle()

                mainHandler.post {
                    isSolving = false
                    btnSolve?.text = "Solve"

                    val board = analysis.board
                    val outcome = analysis.solveOutcome

                    if (board != null) {
                        lastGrid = board.copyGrid()
                        lastLayout = board.layout
                        lastBounds = RectF(board.bounds)
                    }

                    if (outcome != null && outcome.success && outcome.solved != null && board != null) {
                        val firstHint = if (hintOnly) {
                            SudokuSolver.pickNextHintCell(outcome.original, emptySet(), outcome.layout)
                        } else null

                        val sol = OverlaySolution(
                            original = outcome.original,
                            solved = outcome.solved,
                            bounds = RectF(board.bounds),
                            source = board.source,
                            layout = outcome.layout,
                            revealedHints = if (firstHint != null) setOf(firstHint) else emptySet(),
                            hintOnlyMode = hintOnly,
                            lastHintCell = firstHint
                        )
                        showSolutionOverlay(sol)
                        val missing = sol.missingCellsCount()
                        setStatus("✓ ${analysis.note} • $missing cells")
                    } else {
                        solutionView?.visibility = View.GONE
                        setStatus("⚠ ${analysis.note}")
                        if (board != null && board.clueCount >= board.layout.minClues) {
                            Toast.makeText(
                                this@OverlayService,
                                "Check misread digit or box type in Edit mode",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }, 260L)
    }

    private fun triggerHint() {
        val current = activeSolution
        if (current == null) {
            triggerSolve(hintOnly = true)
            return
        }
        val nextCell = SudokuSolver.pickNextHintCell(current.original, current.revealedHints, current.layout)
        if (!current.hintOnlyMode) {
            val first = SudokuSolver.pickNextHintCell(current.original, emptySet(), current.layout)
            val updated = current.copy(
                hintOnlyMode = true,
                revealedHints = if (first != null) setOf(first) else emptySet(),
                lastHintCell = first
            )
            showSolutionOverlay(updated)
            setStatus(
                if (first != null) {
                    "Hint: R${first.first + 1} C${first.second + 1} = ${SudokuLayout.formatSymbol(updated.solved[first.first][first.second])}"
                } else {
                    "Board complete!"
                }
            )
        } else if (nextCell != null) {
            val updated = current.copy(
                revealedHints = current.revealedHints + nextCell,
                lastHintCell = nextCell
            )
            showSolutionOverlay(updated)
            val valStr = SudokuLayout.formatSymbol(updated.solved[nextCell.first][nextCell.second])
            setStatus("Hint: R${nextCell.first + 1} C${nextCell.second + 1} = $valStr (${updated.revealedHints.size}/${updated.missingCellsCount()})")
        } else {
            setStatus("All hints revealed!")
        }
    }

    private fun captureScreenFrame(): Bitmap? {
        return try {
            createOrResizeVirtualDisplay()
            val reader = imageReader ?: return null
            reader.acquireLatestImage()?.close()
            Thread.sleep(50)
            var image = reader.acquireLatestImage()
            if (image == null) {
                Thread.sleep(90)
                image = reader.acquireLatestImage()
            }
            if (image == null) return null

            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * captureWidth

            val padded = Bitmap.createBitmap(
                captureWidth + rowPadding / pixelStride,
                captureHeight,
                Bitmap.Config.ARGB_8888
            )
            padded.copyPixelsFromBuffer(buffer)
            image.close()

            val cropped = Bitmap.createBitmap(padded, 0, 0, captureWidth, captureHeight)
            if (cropped !== padded) padded.recycle()
            cropped
        } catch (_: Exception) {
            null
        }
    }

    private fun showSolutionOverlay(sol: OverlaySolution) {
        activeSolution = sol
        if (solutionView == null) {
            val view = SolutionOverlayView(this)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            windowManager.addView(view, params)
            solutionView = view
            bubbleRoot?.let { br ->
                bubbleParams?.let { bp ->
                    windowManager.removeView(br)
                    windowManager.addView(br, bp)
                }
            }
        }
        applyOverlayStyle()
        solutionView?.visibility = View.VISIBLE
        solutionView?.solution = sol
    }

    private fun clearSolutionOverlay() {
        activeSolution = null
        solutionView?.solution = null
        solutionView?.visibility = View.GONE
    }

    private fun showAdjustOverlay() {
        if (adjustView != null) return
        val screen = ScreenUtils.getRealScreenSize(this)
        val initial = settings.manualBounds
            ?: lastBounds
            ?: run {
                val pad = screen.width * 0.05f
                val size = screen.width - pad * 2
                val top = (screen.height - size) * 0.42f
                RectF(pad, top, pad + size, top + size)
            }

        bubbleRoot?.visibility = View.INVISIBLE
        solutionView?.visibility = View.GONE

        val view = GridAdjustView(
            context = this,
            initialBounds = initial,
            initialLayout = lastLayout,
            initialForcedLayout = forcedLayout,
            onConfirm = { rect, chosenLayout ->
                settings.manualBounds = rect
                forcedLayout = chosenLayout
                if (chosenLayout != null) lastLayout = chosenLayout
                lastBounds = RectF(rect)
                removeAdjustOverlay()
                bubbleRoot?.visibility = View.VISIBLE
                val label = chosenLayout?.shortLabel ?: "Auto"
                setStatus("Grid locked ($label)! Solving…")
                triggerSolve(hintOnly = false)
            },
            onResetAuto = {
                settings.manualBounds = null
                forcedLayout = null
                removeAdjustOverlay()
                bubbleRoot?.visibility = View.VISIBLE
                setStatus("Auto-detect reset! Solving…")
                triggerSolve(hintOnly = false)
            },
            onCancel = {
                removeAdjustOverlay()
                bubbleRoot?.visibility = View.VISIBLE
                if (activeSolution != null) solutionView?.visibility = View.VISIBLE
            }
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        windowManager.addView(view, params)
        adjustView = view
    }

    private fun removeAdjustOverlay() {
        adjustView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        adjustView = null
    }

    private fun showEditOverlay() {
        if (editView != null) return
        bubbleRoot?.visibility = View.INVISIBLE

        val view = EditGridOverlayView(
            context = this,
            initialGrid = lastGrid,
            initialLayout = lastLayout,
            onSolveRequested = { edited, chosenLayout ->
                lastGrid = Array(edited.size) { r -> edited[r].clone() }
                lastLayout = chosenLayout
                val outcome = SudokuSolver.solve(edited, chosenLayout)
                if (outcome.success && outcome.solved != null) {
                    removeEditOverlay()
                    bubbleRoot?.visibility = View.VISIBLE
                    val screen = ScreenUtils.getRealScreenSize(this)
                    val bounds = lastBounds ?: settings.manualBounds ?: run {
                        val pad = screen.width * 0.05f
                        val size = screen.width - pad * 2
                        val top = (screen.height - size) * 0.42f
                        RectF(pad, top, pad + size, top + size)
                    }
                    val sol = OverlaySolution(
                        original = outcome.original,
                        solved = outcome.solved,
                        bounds = RectF(bounds),
                        source = "Manual Edit",
                        layout = chosenLayout
                    )
                    showSolutionOverlay(sol)
                    setStatus("✓ Solved ${chosenLayout.shortLabel} in ${outcome.elapsedMs}ms!")
                } else {
                    Toast.makeText(
                        this,
                        outcome.errorMessage ?: "Invalid ${chosenLayout.label} board — check highlighted conflicts.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            },
            onDismiss = {
                removeEditOverlay()
                bubbleRoot?.visibility = View.VISIBLE
            }
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(view, params)
        editView = view
    }

    private fun removeEditOverlay() {
        editView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        editView = null
    }

    private fun applyOverlayStyle() {
        solutionView?.let {
            it.accentColor = settings.getAccentColorInt()
            it.showBadges = settings.showBadges
            it.fontScale = settings.fontScale
        }
    }

    private fun setStatus(msg: String) {
        tvStatus?.text = msg
    }

    override fun onDestroy() {
        isRunning = false
        removeAdjustOverlay()
        removeEditOverlay()
        solutionView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        solutionView = null
        bubbleRoot?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        bubbleRoot = null
        releaseProjection()
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "sudoku_lens_overlay"
        private const val NOTIF_ID = 4201

        const val ACTION_START = "com.sudokulens.ai.ACTION_START"
        const val ACTION_STOP = "com.sudokulens.ai.ACTION_STOP"
        const val ACTION_ATTACH_PROJECTION = "com.sudokulens.ai.ACTION_ATTACH_PROJECTION"
        const val ACTION_REFRESH_STYLE = "com.sudokulens.ai.ACTION_REFRESH_STYLE"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_AUTO_SOLVE = "extra_auto_solve"

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
