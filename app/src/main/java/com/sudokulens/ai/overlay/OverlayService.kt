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
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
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
import com.sudokulens.ai.automation.SudokuAutoFillService
import com.sudokulens.ai.data.AppSettings
import com.sudokulens.ai.model.OverlaySolution
import com.sudokulens.ai.model.SudokuLayout
import com.sudokulens.ai.solver.SudokuSolver
import com.sudokulens.ai.ui.MainActivity
import com.sudokulens.ai.util.ScreenUtils
import com.sudokulens.ai.vision.BoardAnalyzer
import com.sudokulens.ai.vision.KeypadDetector
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Foreground Service powering:
 * - Persistent draggable floating button & expandable control bar
 * - Android 8..16 compliant MediaProjection screen capture (drain-before-hide + retry loop)
 * - Multi-variant AI Vision / Offline ML Kit board analysis (2×2 through 4×4)
 * - Click-through AR solution overlay, manual aligner, interactive grid editor
 * - Optional Accessibility-based Auto-Fill (blank cell → matching bottom digit button)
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
    private var btnAutoFill: TextView? = null
    private var btnLoop: TextView? = null
    private var btnHint: TextView? = null
    private var btnClear: TextView? = null

    private var solutionView: SolutionOverlayView? = null
    private var adjustView: GridAdjustView? = null
    private var editView: EditGridOverlayView? = null

    // Latest detected board state for Edit/Align/Hint/Auto-Fill
    private var lastGrid: Array<IntArray> = Array(9) { IntArray(9) }
    private var lastLayout: SudokuLayout = SudokuLayout.STANDARD
    private var forcedLayout: SudokuLayout? = null
    private var lastBounds: RectF? = null
    private var activeSolution: OverlaySolution? = null

    @Volatile
    private var lastCleanScreenshot: Bitmap? = null
    private var cachedKeypad: Map<Int, PointF> = emptyMap()
    private var cachedKeypadKey: String = ""

    private var isSolving = false
    private var isLocatingKeypad = false
    private var isExpanded = false

    // Continuous Solve -> Auto-Fill -> wait 1s loop state
    @Volatile
    private var isLooping = false
    private var loopRound = 0
    private var pendingLoopRunnable: Runnable? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                stopLoop("Screen capture stopped — tap Solve to reconnect")
                releaseProjection()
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

        // maxImages = 3 avoids ImageReader starvation / IllegalStateException under rapid captures
        val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 3)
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
        btnAutoFill = view.findViewById(R.id.btnAutoFill)
        btnLoop = view.findViewById(R.id.btnLoop)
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

        btnSolve?.setOnClickListener {
            if (isLooping) stopLoop()
            triggerSolve(hintOnly = false, fromLoop = false)
        }
        btnAutoFill?.setOnClickListener {
            if (isLooping) {
                stopLoop("Loop stopped")
            } else {
                triggerAutoFillOrStop(fromLoop = false)
            }
        }
        btnLoop?.setOnClickListener { toggleLoop() }
        btnHint?.setOnClickListener {
            if (isLooping) stopLoop()
            triggerHint()
        }
        btnEdit.setOnClickListener {
            if (isLooping) stopLoop()
            showEditOverlay()
        }
        btnAlign.setOnClickListener {
            if (isLooping) stopLoop()
            showAdjustOverlay()
        }
        btnClear?.setOnClickListener {
            stopLoop()
            cancelAutoFillIfRunning()
            clearSolutionOverlay()
            setStatus("Overlay cleared")
        }
        btnClose.setOnClickListener {
            stopLoop()
            stopSelf()
        }

        updateLoopButtonState()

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
            val estWidth = ScreenUtils.dpToPx(this, 348f)
            params.x = params.x.coerceIn(
                ScreenUtils.dpToPx(this, 6f),
                (screen.width - estWidth).coerceAtLeast(6)
            )
            windowManager.updateViewLayout(root, params)
        }
    }

    private fun toggleLoop() {
        if (isLooping) {
            stopLoop("Loop stopped")
            return
        }

        if (mediaProjection == null) {
            setStatus("Requesting screen capture access…")
            startActivity(CapturePermissionActivity.createIntent(this, autoSolve = false))
            return
        }

        if (SudokuAutoFillService.instance == null) {
            if (!SudokuAutoFillService.isEnabled(this)) {
                Toast.makeText(
                    this,
                    "Enable 'Sudoku Lens AI Auto-Fill' in Accessibility Settings for Loop mode",
                    Toast.LENGTH_LONG
                ).show()
                setStatus("Enable Auto-Fill in Accessibility settings")
                try {
                    startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                } catch (_: Exception) {
                }
            } else {
                setStatus("Auto-Fill service restarting — toggle it off/on in Accessibility")
            }
            return
        }

        isLooping = true
        loopRound = 0
        setExpanded(true)
        updateLoopButtonState()
        runNextLoopCycle()
    }

    private fun stopLoop(statusMessage: String? = null) {
        isLooping = false
        pendingLoopRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingLoopRunnable = null
        cancelAutoFillIfRunning()
        updateLoopButtonState()
        if (statusMessage != null) setStatus(statusMessage)
    }

    private fun runNextLoopCycle() {
        if (!isLooping) return
        if (isSolving || isLocatingKeypad) {
            scheduleNextLoopCycle(LOOP_DELAY_MS, "Loop: waiting for current task…")
            return
        }
        loopRound++
        // Clear previous overlay so stale digits from the last puzzle never clutter the next round
        clearSolutionOverlay()
        triggerSolve(hintOnly = false, fromLoop = true)
    }

    private fun scheduleNextLoopCycle(delayMs: Long, statusMessage: String) {
        if (!isLooping) return
        pendingLoopRunnable?.let { mainHandler.removeCallbacks(it) }
        setStatus(statusMessage)
        val r = Runnable {
            pendingLoopRunnable = null
            runNextLoopCycle()
        }
        pendingLoopRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun updateLoopButtonState() {
        val btn = btnLoop ?: return
        if (isLooping) {
            btn.text = "■ Stop"
            btn.setTextColor(Color.parseColor("#FB7185"))
        } else {
            btn.text = "↻ Loop"
            btn.setTextColor(Color.parseColor("#A78BFA"))
        }
    }

    private fun triggerSolve(hintOnly: Boolean, fromLoop: Boolean = false) {
        if (isSolving) return
        cancelAutoFillIfRunning()
        if (mediaProjection == null) {
            if (fromLoop) stopLoop("Screen capture stopped")
            setStatus("Requesting screen capture access…")
            startActivity(CapturePermissionActivity.createIntent(this, autoSolve = !fromLoop))
            return
        }

        isSolving = true
        setExpanded(true)
        btnSolve?.text = "..."
        setStatus(if (fromLoop) "Loop #$loopRound: Scanning…" else "Scanning screen…")

        // Ensure virtual display exists on main thread, then drain STALE pre-hide frames
        // BEFORE hiding the floating overlay so we never discard the fresh post-hide frame!
        createOrResizeVirtualDisplay()
        drainStaleFrames()

        val prevSolutionVisibility = solutionView?.visibility ?: View.GONE
        solutionView?.visibility = View.INVISIBLE
        bubbleRoot?.visibility = View.INVISIBLE

        val manualBounds = settings.manualBounds
        val activeForced = forcedLayout
        val lockLabel = activeForced?.shortLabel ?: "Auto"

        // Wait on worker thread (never block UI thread!) for SurfaceFlinger to push the clean frame
        worker.execute {
            val bitmap = captureFreshFrameAfterHide()

            mainHandler.post {
                bubbleRoot?.visibility = View.VISIBLE
                if (bitmap == null) {
                    solutionView?.visibility = prevSolutionVisibility
                    isSolving = false
                    btnSolve?.text = "Solve"
                    if (isLooping) {
                        scheduleNextLoopCycle(LOOP_DELAY_MS, "Loop #$loopRound: capture failed, retry in 1s…")
                    } else {
                        setStatus("Capture failed — please tap Solve again")
                    }
                } else {
                    val prefix = if (isLooping) "Loop #$loopRound: " else ""
                    setStatus("${prefix}Reading Sudoku ($lockLabel • ${settings.readerMode.label.substringBefore(" ")})…")
                }
            }

            if (bitmap == null) return@execute

            val analysis = BoardAnalyzer.analyzeAndSolve(bitmap, settings, manualBounds, activeForced)
            replaceLastCleanScreenshot(bitmap)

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
                    // Invalidate cached keypad if board location/layout changed
                    val newKey = keypadCacheKey(sol.bounds, sol.layout)
                    if (newKey != cachedKeypadKey) {
                        cachedKeypad = emptyMap()
                        cachedKeypadKey = newKey
                    }
                    showSolutionOverlay(sol)
                    val missing = sol.missingCellsCount()
                    if (isLooping) {
                        if (missing == 0) {
                            scheduleNextLoopCycle(
                                LOOP_DELAY_MS,
                                "Loop #$loopRound: board full, checking in 1s…"
                            )
                        } else {
                            setStatus("Loop #$loopRound: solved $missing cells → Auto-Filling…")
                            triggerAutoFillOrStop(fromLoop = true)
                        }
                    } else {
                        setStatus("✓ ${analysis.note} • $missing cells (tap Auto-Fill)")
                    }
                } else {
                    activeSolution = null
                    solutionView?.visibility = View.GONE
                    updateAutoFillButtonState(isFilling = false, visible = false)
                    if (isLooping) {
                        scheduleNextLoopCycle(
                            LOOP_DELAY_MS,
                            "Loop #$loopRound: waiting for board… retry in 1s"
                        )
                    } else {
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
        }
    }

    private fun drainStaleFrames() {
        val reader = imageReader ?: return
        try {
            var drained = 0
            while (drained < 4) {
                val img = reader.acquireLatestImage() ?: break
                img.close()
                drained++
            }
        } catch (_: Exception) {
            // Safe to ignore
        }
    }

    /**
     * Runs on the background worker thread after the overlay views have been hidden.
     * Polls for up to ~900ms until SurfaceFlinger delivers the clean frame (typically ~140-200ms).
     * Never discards the newly arrived frame, solving the static-screen "Capture failed" bug.
     */
    private fun captureFreshFrameAfterHide(): Bitmap? {
        return try {
            // Let WindowManager commit View.INVISIBLE before first acquire
            Thread.sleep(150L)

            val reader = imageReader ?: return null
            var image = reader.acquireLatestImage()
            var attempts = 0
            while (image == null && attempts < 18) {
                Thread.sleep(45L)
                image = reader.acquireLatestImage()
                attempts++
            }
            if (image == null) return null

            image.use { img ->
                val plane = img.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                if (pixelStride <= 0 || captureWidth <= 0 || captureHeight <= 0) return null
                val rowPadding = (rowStride - pixelStride * captureWidth).coerceAtLeast(0)
                val paddedWidth = captureWidth + rowPadding / pixelStride

                val padded = Bitmap.createBitmap(
                    paddedWidth,
                    captureHeight,
                    Bitmap.Config.ARGB_8888
                )
                buffer.rewind()
                padded.copyPixelsFromBuffer(buffer)

                val cropped = if (paddedWidth != captureWidth) {
                    Bitmap.createBitmap(padded, 0, 0, captureWidth, captureHeight).also {
                        padded.recycle()
                    }
                } else {
                    padded
                }
                cropped
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun replaceLastCleanScreenshot(bmp: Bitmap) {
        val old = lastCleanScreenshot
        lastCleanScreenshot = bmp
        if (old != null && old !== bmp && !old.isRecycled) {
            old.recycle()
        }
    }

    private fun triggerAutoFillOrStop(fromLoop: Boolean = false) {
        val service = SudokuAutoFillService.instance
        if (!fromLoop && service != null && service.isFilling) {
            service.cancelAutoFill()
            updateAutoFillButtonState(isFilling = false, visible = activeSolution != null)
            setStatus("Auto-Fill stopped")
            return
        }

        if (isLocatingKeypad || isSolving) return
        val sol = activeSolution
        if (sol == null) {
            if (isLooping) {
                scheduleNextLoopCycle(LOOP_DELAY_MS, "Loop #$loopRound: waiting for board…")
            } else {
                setStatus("Tap Solve first, then Auto-Fill")
            }
            return
        }

        if (service == null) {
            if (isLooping) stopLoop("Auto-Fill service disconnected")
            if (!SudokuAutoFillService.isEnabled(this)) {
                Toast.makeText(
                    this,
                    "Enable 'Sudoku Lens AI Auto-Fill' in Accessibility Settings first",
                    Toast.LENGTH_LONG
                ).show()
                setStatus("Enable Auto-Fill in Accessibility settings")
                try {
                    startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                } catch (_: Exception) {
                }
            } else {
                setStatus("Auto-Fill service restarting — toggle it off/on in Accessibility")
            }
            return
        }

        val n = sol.layout.size
        val missingCells = mutableListOf<Triple<Int, Int, Int>>() // r, c, digit
        for (r in 0 until n) {
            if (r >= sol.original.size || r >= sol.solved.size) continue
            for (c in 0 until n) {
                if (c >= sol.original[r].size || c >= sol.solved[r].size) continue
                if (sol.original[r][c] == 0 && sol.solved[r][c] in 1..n) {
                    missingCells.add(Triple(r, c, sol.solved[r][c]))
                }
            }
        }
        if (missingCells.isEmpty()) {
            if (isLooping) {
                scheduleNextLoopCycle(LOOP_DELAY_MS, "Loop #$loopRound: board complete, next in 1s…")
            } else {
                setStatus("Board already complete!")
            }
            return
        }

        val neededDigits = missingCells.map { it.third }.toSet()
        val key = keypadCacheKey(sol.bounds, sol.layout)
        val cachedValid = key == cachedKeypadKey && neededDigits.all { it in cachedKeypad }

        if (cachedValid) {
            runAutoFillWithButtons(service, sol, missingCells, cachedKeypad)
            return
        }

        isLocatingKeypad = true
        setStatus(if (isLooping) "Loop #$loopRound: finding keypad…" else "Finding bottom number buttons…")
        updateAutoFillButtonState(isFilling = false, visible = true, label = "...")

        val screen = ScreenUtils.getRealScreenSize(this)
        val screenshotRef = lastCleanScreenshot?.takeIf { !it.isRecycled }
        val screenshotCopy = screenshotRef?.let {
            try { it.copy(Bitmap.Config.ARGB_8888, false) } catch (_: Exception) { null }
        }

        worker.execute {
            val result = KeypadDetector.detectKeypad(
                screenshot = screenshotCopy,
                boardBounds = sol.bounds,
                neededDigits = neededDigits,
                maxDigit = n,
                settings = settings,
                screenW = screen.width,
                screenH = screen.height,
                ignorePackage = packageName
            )
            screenshotCopy?.recycle()

            mainHandler.post {
                isLocatingKeypad = false
                if (activeSolution == null) {
                    updateAutoFillButtonState(isFilling = false, visible = false)
                    if (isLooping) {
                        scheduleNextLoopCycle(LOOP_DELAY_MS, "Loop #$loopRound: waiting for board…")
                    }
                    return@post
                }
                if (result.buttons.isNotEmpty()) {
                    cachedKeypad = result.buttons
                    cachedKeypadKey = key
                }
                val missingButtons = neededDigits.filter { it !in result.buttons }.sorted()
                if (missingButtons.isEmpty()) {
                    setStatus(
                        if (isLooping) "Loop #$loopRound: Auto-Filling (${result.source})…"
                        else "Found keypad (${result.source}) • Starting Auto-Fill…"
                    )
                    runAutoFillWithButtons(service, sol, missingCells, result.buttons)
                } else if (result.buttons.isNotEmpty()) {
                    val playable = missingCells.filter { it.third in result.buttons }
                    if (!isLooping) {
                        Toast.makeText(
                            this@OverlayService,
                            "Couldn't find button(s): ${missingButtons.joinToString(", ")}. Filling remaining cells.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    runAutoFillWithButtons(service, sol, playable, result.buttons)
                } else {
                    updateAutoFillButtonState(isFilling = false, visible = true)
                    if (isLooping) {
                        scheduleNextLoopCycle(
                            LOOP_DELAY_MS,
                            "Loop #$loopRound: keypad not found, retry in 1s…"
                        )
                    } else {
                        val tip = if (settings.geminiApiKey.isEmpty()) {
                            "Add a Gemini API key for custom keypad detection."
                        } else {
                            "Make sure digits 1..$n are visible below the board."
                        }
                        setStatus("⚠ Keypad buttons not found. $tip")
                    }
                }
            }
        }
    }

    private fun runAutoFillWithButtons(
        service: SudokuAutoFillService,
        sol: OverlaySolution,
        cellsToFill: List<Triple<Int, Int, Int>>,
        buttons: Map<Int, PointF>
    ) {
        val n = sol.layout.size
        val cw = sol.bounds.width() / n.toFloat()
        val ch = sol.bounds.height() / n.toFloat()

        val steps = cellsToFill.mapNotNull { (r, c, digit) ->
            val btnPt = buttons[digit] ?: return@mapNotNull null
            val cellPt = PointF(sol.bounds.left + (c + 0.5f) * cw, sol.bounds.top + (r + 0.5f) * ch)
            cellPt to btnPt
        }

        // Move floating bar cleanly above the board so it never intercepts a cell or keypad tap
        ensureBubbleAboveBoard(sol.bounds.top)
        updateAutoFillButtonState(isFilling = true, visible = true)

        service.startAutoFill(
            steps = steps,
            cellDelayMs = settings.autoFillDelayMs.toLong(),
            onProgress = { done, total ->
                val prefix = if (isLooping) "Loop #$loopRound: " else "Auto-filling "
                setStatus("$prefix$done/$total… (tap Stop anytime)")
            },
            onFinished = { completed, filled, message ->
                updateAutoFillButtonState(isFilling = false, visible = activeSolution != null)
                if (isLooping) {
                    if (completed) {
                        scheduleNextLoopCycle(
                            LOOP_DELAY_MS,
                            "✓ Loop #$loopRound done ($filled)! Next solve in 1s…"
                        )
                    } else {
                        scheduleNextLoopCycle(
                            LOOP_DELAY_MS,
                            "Loop #$loopRound interrupted ($filled), retry in 1s…"
                        )
                    }
                } else {
                    setStatus(if (completed) "✓ $message" else "⚠ $message")
                }
            }
        )
    }

    private fun ensureBubbleAboveBoard(boardTop: Float) {
        val params = bubbleParams ?: return
        val root = bubbleRoot ?: return
        val barH = root.height.takeIf { it > 0 } ?: ScreenUtils.dpToPx(this, 78f)
        val safeBottom = params.y + barH
        if (safeBottom > boardTop - 8f) {
            val targetY = (boardTop - barH - ScreenUtils.dpToPx(this, 8f))
                .toInt()
                .coerceAtLeast(ScreenUtils.dpToPx(this, 36f))
            params.y = targetY
            try {
                windowManager.updateViewLayout(root, params)
            } catch (_: Exception) {
            }
        }
    }

    private fun cancelAutoFillIfRunning() {
        SudokuAutoFillService.instance?.let { svc ->
            if (svc.isFilling) svc.cancelAutoFill()
        }
        updateAutoFillButtonState(isFilling = false, visible = activeSolution != null)
    }

    private fun updateAutoFillButtonState(
        isFilling: Boolean,
        visible: Boolean,
        label: String? = null
    ) {
        val btn = btnAutoFill ?: return
        btn.visibility = if (visible) View.VISIBLE else View.GONE
        if (isFilling) {
            btn.text = label ?: "Stop"
            btn.setTextColor(Color.parseColor("#FB7185"))
        } else {
            btn.text = label ?: "Auto-Fill"
            btn.setTextColor(Color.parseColor("#34D399"))
        }
    }

    private fun keypadCacheKey(bounds: RectF, layout: SudokuLayout): String =
        "${bounds.left.toInt()}_${bounds.top.toInt()}_${bounds.right.toInt()}_${bounds.bottom.toInt()}_${layout.boxRows}x${layout.boxCols}"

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
        updateAutoFillButtonState(isFilling = false, visible = true)
    }

    private fun clearSolutionOverlay() {
        activeSolution = null
        solutionView?.solution = null
        solutionView?.visibility = View.GONE
        updateAutoFillButtonState(isFilling = false, visible = false)
    }

    private fun showAdjustOverlay() {
        if (adjustView != null) return
        cancelAutoFillIfRunning()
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
                cachedKeypad = emptyMap()
                cachedKeypadKey = ""
                removeAdjustOverlay()
                bubbleRoot?.visibility = View.VISIBLE
                val label = chosenLayout?.shortLabel ?: "Auto"
                setStatus("Grid locked ($label)! Solving…")
                triggerSolve(hintOnly = false)
            },
            onResetAuto = {
                settings.manualBounds = null
                forcedLayout = null
                cachedKeypad = emptyMap()
                cachedKeypadKey = ""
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
        cancelAutoFillIfRunning()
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
                    setStatus("✓ Solved ${chosenLayout.shortLabel} in ${outcome.elapsedMs}ms! (tap Auto-Fill)")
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
        stopLoop()
        cancelAutoFillIfRunning()
        removeAdjustOverlay()
        removeEditOverlay()
        solutionView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        solutionView = null
        bubbleRoot?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        bubbleRoot = null
        lastCleanScreenshot?.let { if (!it.isRecycled) it.recycle() }
        lastCleanScreenshot = null
        releaseProjection()
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "sudoku_lens_overlay"
        private const val NOTIF_ID = 4201
        private const val LOOP_DELAY_MS = 1000L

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
