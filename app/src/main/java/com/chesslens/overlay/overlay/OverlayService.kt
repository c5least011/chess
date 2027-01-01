package com.chesslens.overlay.overlay

import android.graphics.Bitmap
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ViewFlipper
import androidx.core.app.NotificationCompat
import com.chesslens.overlay.chess.GameTracker
import com.chesslens.overlay.chess.OpeningBook
import com.chesslens.overlay.engine.CommentaryGenerator
import com.chesslens.overlay.engine.EngineConfig
import com.chesslens.overlay.engine.MoveContext
import com.chesslens.overlay.engine.StockfishEngine
import com.chesslens.overlay.model.AnalysisResult
import com.chesslens.overlay.model.ArrowKind
import com.chesslens.overlay.model.MoveArrow
import com.chesslens.overlay.model.MoveQuality
import com.chesslens.overlay.vision.BoardRecognizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.abs

class OverlayService : Service() {

    private data class MoveSnapshot(
        val fen: String,
        val flipped: Boolean,
        val destScreen: Pair<Int, Int>?,
        val movedWasMine: Boolean,
        val isBookMove: Boolean,
        val isCleanMove: Boolean,
        val moveCtx: MoveContext
    )

    private lateinit var wm: WindowManager
    private lateinit var highlightView: HighlightCanvasView
    private lateinit var panelRoot: LinearLayout
    private lateinit var cardContainer: LinearLayout
    private lateinit var coachChatBox: LinearLayout
    private lateinit var coachChatText: TextView
    private lateinit var coachIcon: ImageView
    private lateinit var tabFlipper: ViewFlipper
    private lateinit var tabGeneralBtn: TextView
    private lateinit var tabSettingBtn: TextView
    private lateinit var qualityIcon: ImageView
    private lateinit var statusTitle: TextView
    private lateinit var sideInfoView: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: BoardRecognizer? = null
    private var engine: StockfishEngine? = null
    private val tracker = GameTracker()

    private val latestAnalyzeReqId = AtomicLong(0L)
    private val moveSnapshots = ConcurrentHashMap<Long, MoveSnapshot>()

    @Volatile private var running = true
    @Volatile private var isObserving = true
    @Volatile private var toggleAnalyzeBadge = true
    @Volatile private var toggleSuggestion = true
    @Volatile private var toggleThreat = true
    @Volatile private var toggleCommentary = true
    @Volatile private var showBoardBorder = false
    @Volatile private var forceFlipped: Boolean? = null // null = auto

    @Volatile private var config = EngineConfig()
    @Volatile private var lastRect: RectF? = null
    @Volatile private var lastSig: Long = 0L
    @Volatile private var lastFenAnalyzed: String = ""
    @Volatile private var lastFlipped: Boolean = false
    @Volatile private var lastAnalysis: AnalysisResult? = null
    @Volatile private var prevBoardGrid: Array<CharArray>? = null
    @Volatile private var mySquareBadge: SquareBadge? = null
    @Volatile private var oppSquareBadge: SquareBadge? = null
    @Volatile private var myLastComment: String = ""
    @Volatile private var lastBestMoveForUs: String = ""
    @Volatile private var pendingStablePlacement: String? = null
    @Volatile private var pendingStableCount: Int = 0
    @Volatile private var geminiApiKey: String = ""
    @Volatile private var useAiCommentary: Boolean = false

    private var isExpanded = false
    private var activeTab = 0
    private val strengthSteps = listOf(5, 10, 15, 20)
    private val timeStepsMs = listOf(800, 1500, 3000, 5000)
    private var strengthIdx = 3
    private var timeIdx = 1

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    override fun onCreate() {
        super.onCreate()
        startForeground(1, createNotification())
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val prefs = getSharedPreferences("chesslens_prefs", MODE_PRIVATE)
        geminiApiKey = prefs.getString("gemini_api_key", "")?.trim().orEmpty()
        strengthIdx = prefs.getInt("strength_idx", 3).coerceIn(0, strengthSteps.lastIndex)
        timeIdx = prefs.getInt("time_idx", 1).coerceIn(0, timeStepsMs.lastIndex)
        config = EngineConfig(
            strengthLevel = strengthSteps[strengthIdx],
            maxThinkMs = timeStepsMs[timeIdx],
            humanPsychMode = prefs.getBoolean("human_psych_mode", true)
        )
        showBoardBorder = prefs.getBoolean("show_board_border", false)
        forceFlipped = when (prefs.getInt("force_flipped", -1)) {
            0 -> false
            1 -> true
            else -> null
        }
        toggleAnalyzeBadge = prefs.getBoolean("toggle_analyze", true)
        toggleSuggestion = prefs.getBoolean("toggle_suggestion", true)
        toggleThreat = prefs.getBoolean("toggle_threat", true)
        toggleCommentary = prefs.getBoolean("toggle_commentary", true)
        isObserving = prefs.getBoolean("is_observing", true)
        useAiCommentary = prefs.getBoolean("use_ai_commentary", geminiApiKey.isNotBlank()) && geminiApiKey.isNotBlank()

        setupHighlightLayer()
        setupFloatingPanel()

        thread(isDaemon = true) {
            runCatching {
                recognizer = BoardRecognizer(this)
                engine = StockfishEngine(this) { res ->
                    mainHandler.post { renderAnalysis(res) }
                }
                mainHandler.post {
                    statusTitle.text = "Sẵn sàng (ONNX + Stockfish)"
                    coachChatText.text = "Mở bàn cờ để phân tích."
                }
                startWorkerLoop()
            }.onFailure { err ->
                mainHandler.post {
                    statusTitle.text = "Lỗi khởi tạo: ${err.javaClass.simpleName}"
                    coachChatText.text = err.message ?: "Kiểm tra model/libstockfish"
                }
            }
        }
    }

    private fun setupHighlightLayer() {
        highlightView = HighlightCanvasView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        wm.addView(highlightView, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingPanel() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(42)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val bubble = TextView(this).apply {
            text = "CL"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(235, 22, 24, 30))
                setStroke(dp(2), Color.rgb(0, 230, 118))
            }
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        }

        coachChatBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = if (toggleCommentary) View.VISIBLE else View.GONE
            setPadding(dp(10), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(232, 20, 24, 32))
                setStroke(dp(1), Color.argb(90, 0, 230, 118))
            }
        }
        coachIcon = ImageView(this).apply {
            val resId = resources.getIdentifier("eval_best", "drawable", packageName)
            if (resId != 0) setImageResource(resId)
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8) }
        }
        coachChatText = TextView(this).apply {
            text = "Đang tải ONNX + Stockfish..."
            textSize = 11f
            setTextColor(Color.WHITE)
            maxWidth = dp(235)
            maxLines = 4
        }
        coachChatBox.addView(coachIcon)
        coachChatBox.addView(coachChatText)

        headerRow.addView(bubble)
        headerRow.addView(coachChatBox)

        cardContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(296), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.argb(240, 18, 20, 26))
                setStroke(dp(1), Color.argb(90, 255, 255, 255))
            }
        }

        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(200, 32, 36, 46))
            }
        }
        tabGeneralBtn = makeTabPill("General", true) { switchTab(0) }
        tabSettingBtn = makeTabPill("Setting", false) { switchTab(1) }
        tabBar.addView(tabGeneralBtn, LinearLayout.LayoutParams(0, dp(30), 1f))
        tabBar.addView(tabSettingBtn, LinearLayout.LayoutParams(0, dp(30), 1f))
        cardContainer.addView(tabBar)

        tabFlipper = ViewFlipper(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        tabFlipper.addView(buildGeneralTab())
        tabFlipper.addView(buildSettingTab())

        var swipeStartX = 0f
        tabFlipper.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { swipeStartX = ev.x; false }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.x - swipeStartX
                    if (dx < -dp(40) && activeTab == 0) { switchTab(1); true }
                    else if (dx > dp(40) && activeTab == 1) { switchTab(0); true }
                    else false
                }
                else -> false
            }
        }
        cardContainer.addView(tabFlipper)

        panelRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(headerRow)
            addView(cardContainer)
        }

        var startX = 0; var startY = 0
        var touchX = 0f; var touchY = 0f
        var moved = false

        bubble.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = ev.rawX; touchY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (abs(dx) > dp(4) || abs(dy) > dp(4)) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    wm.updateViewLayout(panelRoot, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        isExpanded = !isExpanded
                        cardContainer.visibility = if (isExpanded) View.VISIBLE else View.GONE
                    }
                    true
                }
                else -> false
            }
        }

        wm.addView(panelRoot, params)
    }

    private fun buildGeneralTab(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(180, 30, 34, 43))
            }
        }
        qualityIcon = ImageView(this).apply {
            val resId = resources.getIdentifier("eval_best", "drawable", packageName)
            if (resId != 0) setImageResource(resId)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) }
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusTitle = TextView(this).apply {
            text = "Đang khởi tạo..."
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        sideInfoView = TextView(this).apply {
            text = "ONNX YOLOv8 + Stockfish ARM64"
            textSize = 10.5f
            setTextColor(Color.rgb(175, 190, 210))
        }
        textCol.addView(statusTitle)
        textCol.addView(sideInfoView)
        statusRow.addView(qualityIcon)
        statusRow.addView(textCol)
        root.addView(statusRow)

        root.addView(makeActionRow(
            toggleChip("Analyze", toggleAnalyzeBadge, Color.rgb(0, 150, 136)) { _, on ->
                toggleAnalyzeBadge = on
                saveSettings()
                refreshOverlayFlags()
            },
            toggleChip("Bình luận", toggleCommentary, Color.rgb(86, 98, 246)) { _, on ->
                toggleCommentary = on
                saveSettings()
                coachChatBox.visibility = if (on) View.VISIBLE else View.GONE
            }
        ))

        root.addView(makeActionRow(
            toggleChip("Gợi ý", toggleSuggestion, Color.rgb(46, 160, 67)) { _, on ->
                toggleSuggestion = on
                saveSettings()
                refreshOverlayFlags()
            },
            toggleChip("Đe doạ", toggleThreat, Color.rgb(218, 54, 51)) { _, on ->
                toggleThreat = on
                saveSettings()
                refreshOverlayFlags()
            }
        ))

        root.addView(makeActionRow(
            toggleChip("Quan sát", isObserving, Color.rgb(0, 168, 107)) { _, on ->
                isObserving = on
                saveSettings()
            },
            chipBtn("Xoá highlight", Color.rgb(92, 60, 60)) {
                mySquareBadge = null
                oppSquareBadge = null
                highlightView.clearHighlights()
                statusTitle.text = "Đã xoá highlight"
            }
        ))

        return root
    }

    private fun buildSettingTab(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        root.addView(makeActionRow(
            chipBtn("Sức mạnh: ${config.strengthLevel}", Color.rgb(52, 58, 72)) { b ->
                strengthIdx = (strengthIdx + 1) % strengthSteps.size
                config = config.copy(strengthLevel = strengthSteps[strengthIdx])
                b.text = "Sức mạnh: ${config.strengthLevel}"
                saveSettings()
                lastFenAnalyzed = ""
            },
            chipBtn("Time: ${config.maxThinkMs}ms", Color.rgb(52, 58, 72)) { b ->
                timeIdx = (timeIdx + 1) % timeStepsMs.size
                config = config.copy(maxThinkMs = timeStepsMs[timeIdx])
                b.text = "Time: ${config.maxThinkMs}ms"
                saveSettings()
            }
        ))

        root.addView(makeActionRow(
            toggleChip("Tâm lí", config.humanPsychMode, Color.rgb(180, 130, 30)) { _, on ->
                config = config.copy(humanPsychMode = on)
                saveSettings()
                refreshOverlayFlags()
            },
            toggleChip("Khung bàn", showBoardBorder, Color.rgb(0, 140, 120)) { _, on ->
                showBoardBorder = on
                saveSettings()
                refreshOverlayFlags()
            }
        ))

        root.addView(makeActionRow(
            chipBtn(when (forceFlipped) { null -> "Phe: Auto"; false -> "Phe: Trắng"; true -> "Phe: Đen" }, Color.rgb(52, 58, 72)) { b ->
                forceFlipped = when (forceFlipped) {
                    null -> false
                    false -> true
                    true -> null
                }
                b.text = when (forceFlipped) {
                    null -> "Phe: Auto"
                    false -> "Phe: Trắng"
                    true -> "Phe: Đen"
                }
                saveSettings()
                resetGameState(clearTracker = true)
            },
            chipBtn("Reset ván", Color.rgb(75, 58, 58)) {
                resetGameState(clearTracker = true)
                coachChatText.text = "Đã reset ván."
                statusTitle.text = "Đã reset lịch sử ván"
            }
        ))

        root.addView(makeActionRow(
            toggleChip("AI cmt", useAiCommentary, Color.rgb(103, 58, 183)) { b, on ->
                geminiApiKey = getSharedPreferences("chesslens_prefs", MODE_PRIVATE)
                    .getString("gemini_api_key", "")?.trim().orEmpty()
                if (on && geminiApiKey.isBlank()) {
                    useAiCommentary = false
                    b.text = "AI cmt: NO KEY"
                    setChipColor(b, Color.rgb(92, 60, 60))
                } else {
                    useAiCommentary = on
                    saveSettings()
                }
            },
            chipBtn("Reload Key", Color.rgb(52, 58, 72)) { b ->
                geminiApiKey = getSharedPreferences("chesslens_prefs", MODE_PRIVATE)
                    .getString("gemini_api_key", "")?.trim().orEmpty()
                b.text = if (geminiApiKey.isNotBlank()) "Key: OK" else "Key: Trống"
            }
        ))

        val sheetView = ImageView(this).apply {
            adjustViewBounds = true
            visibility = android.view.View.GONE
        }
        root.addView(makeActionRow(
            chipBtn("Quét mẫu quân", Color.rgb(52, 58, 72)) { _ ->
                scanRequested = true
                lastSig = 0L
            },
            chipBtn("Xem mẫu quân", Color.rgb(52, 58, 72)) { _ ->
                val sheet = pieceSheet()
                if (sheet == null) coachChatText.text = "Chưa có mẫu quân."
                sheetView.setImageBitmap(sheet)
                sheetView.visibility = if (sheet != null && sheetView.visibility != android.view.View.VISIBLE)
                    android.view.View.VISIBLE else android.view.View.GONE
            }
        ))
        root.addView(sheetView)

        return root
    }

    private val pieceMemory = com.chesslens.overlay.vision.PieceMemory()
    @Volatile private var scanRequested = false
    @Volatile private var lastSquares: List<Bitmap> = emptyList()

    /** 64 o theo thu tu logic (da tinh lat ban). */
    private fun cutSquares(bmp: Bitmap, rect: android.graphics.RectF, flipped: Boolean): List<Bitmap> {
        val w = rect.width() / 8f
        val h = rect.height() / 8f
        return List(64) { i ->
            val k = if (flipped) 63 - i else i
            val x = (rect.left + (k % 8) * w).toInt().coerceIn(0, bmp.width - 2)
            val y = (rect.top + (k / 8) * h).toInt().coerceIn(0, bmp.height - 2)
            val cut = Bitmap.createBitmap(bmp, x, y, w.toInt().coerceIn(1, bmp.width - x), h.toInt().coerceIn(1, bmp.height - y))
            Bitmap.createScaledBitmap(cut, 96, 96, true)
        }
    }

    private fun featureOf(b: Bitmap): FloatArray {
        val px = IntArray(96 * 96)
        b.getPixels(px, 0, 96, 0, 0, 96, 96)
        return pieceMemory.feature(px, 96)
    }

    private fun learnPieces(squares: List<Bitmap>, board: Array<CharArray>) {
        pieceMemory.clear()
        val shown = LinkedHashMap<Char, Bitmap>()
        for (i in 0 until 64) {
            val p = board[i / 8][i % 8]
            if (p == '.') continue
            pieceMemory.learn(p, featureOf(squares[i]))
            shown.getOrPut(p) { squares[i] }
        }
        lastSquares = shown.values.toList()
    }

    private fun pieceSheet(): Bitmap? {
        val list = lastSquares
        if (list.isEmpty()) return null
        val sheet = Bitmap.createBitmap(96 * 6, 96 * ((list.size + 5) / 6), Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(sheet)
        list.forEachIndexed { i, b -> canvas.drawBitmap(b, (i % 6) * 96f, (i / 6) * 96f, null) }
        return sheet
    }

    private fun resetGameState(clearTracker: Boolean) {
        if (clearTracker) tracker.reset()
        pieceMemory.clear()
        lastSquares = emptyList()
        OpeningBook.reset()
        engine?.resetEvalHistory()
        latestAnalyzeReqId.incrementAndGet()
        moveSnapshots.clear()
        mySquareBadge = null
        oppSquareBadge = null
        myLastComment = ""
        lastBestMoveForUs = ""
        lastSig = 0L
        lastFenAnalyzed = ""
        lastAnalysis = null
        prevBoardGrid = null
        pendingStablePlacement = null
        pendingStableCount = 0
        mainHandler.post { highlightView.clearHighlights() }
    }

    private fun startWorkerLoop() {
        while (running) {
            if (!isObserving) {
                Thread.sleep(300)
                continue
            }
            engine?.checkWatchdogAndRestartIfNeeded()
            val rec = recognizer
            if (rec == null) {
                Thread.sleep(300)
                continue
            }
            val bmp = rec.captureScreen()
            if (bmp == null) {
                Thread.sleep(500)
                continue
            }

            // Skip ONNX when board region signature hasn't changed
            val prevRect = lastRect
            if (prevRect != null && !prevRect.isEmpty) {
                val sig = rec.boardSignature(bmp, prevRect)
                if (sig != 0L && sig == lastSig) {
                    bmp.recycle()
                    Thread.sleep(280)
                    continue
                }
            }

            val det = rec.detect(bmp, forceFlipped)
            if (det != null) {
                val squares = cutSquares(bmp, det.boardRect, det.flipped)
                if (scanRequested) {
                    scanRequested = false
                    learnPieces(squares, det.board)
                    mainHandler.post { coachChatText.text = "Đã quét mẫu ${lastSquares.size} loại quân." }
                } else if (pieceMemory.ready) {
                    // mau da luu thang model khi khop ro
                    for (i in 0 until 64) pieceMemory.match(featureOf(squares[i]))?.let { det.board[i / 8][i % 8] = it }
                }
                lastRect = det.boardRect
                lastFlipped = det.flipped
                val detPlacement = tracker.placementOf(det.board)
                val mySide = if (det.flipped) 'b' else 'w'

                // 1 nc hop le chot ngay (bot dap nhanh), nham thi update() tu sua
                val strict1 = if (tracker.hasState()) tracker.tryMatch1Ply(det.board, det.conf) else null
                val track = if (strict1 != null) {
                    pendingStablePlacement = null
                    pendingStableCount = 0
                    lastSig = rec.boardSignature(bmp, det.boardRect)
                    strict1
                } else if (tracker.peekMode(det.board) == "SAME") {
                    pendingStablePlacement = null
                    pendingStableCount = 0
                    lastSig = rec.boardSignature(bmp, det.boardRect)
                    null
                } else {
                    if (pendingStablePlacement == detPlacement) {
                        pendingStableCount++
                    } else {
                        pendingStablePlacement = detPlacement
                        pendingStableCount = 1
                    }
                    if (pendingStableCount < 2) {
                        bmp.recycle()
                        Thread.sleep(240)
                        continue
                    }
                    pendingStablePlacement = null
                    pendingStableCount = 0
                    lastSig = rec.boardSignature(bmp, det.boardRect)
                    tracker.update(det.board, det.conf, mySide)
                }

                if (track != null) {
                    if (track.mode == "NEW_GAME") pieceMemory.clear()
                    // tu quet 1 lan moi van, chi khi the co khop model va luat
                    if (!pieceMemory.ready && track.mode in listOf("START", "NEW_GAME", "1-PLY") &&
                        tracker.placementOf(det.board) == tracker.placementOf(track.state.board)
                    ) learnPieces(squares, det.board)
                    val note = com.chesslens.overlay.chess.ThreatFinder.status(track.state.toFen(), mySide)
                    if (note != null) mainHandler.post { coachChatText.text = note }
                    val curGrid = track.state.board
                    val oldGrid = track.base ?: prevBoardGrid
                    if (track.base != null || track.mode == "UNDO" || track.mode == "CNN") mySquareBadge = null
                    val isNewGame = (track.mode == "START" || track.mode == "NEW_GAME")
                    if (isNewGame) {
                        resetGameState(clearTracker = false)
                        prevBoardGrid = Array(8) { r -> curGrid[r].clone() }
                        mainHandler.post {
                            statusTitle.text = "Ván mới sẵn sàng"
                            coachChatText.text = "Mở bàn cờ để phân tích."
                        }
                    }

                    val isCleanMove = (track.mode == "1-PLY") && oldGrid != null && track.changed
                    var destScreen: Pair<Int, Int>? = null
                    var movedWasMine = false
                    var movedIsWhite: Boolean? = null
                    var moveCtx = MoveContext()
                    var isSac = false
                    var isBook = false

                    if (isCleanMove && oldGrid != null) {
                        val moveInfo = extractMoveContext(oldGrid, curGrid, track.state.turn, track.state.toFen(track.state.turn))
                        if (moveInfo != null) {
                            val (br, bc) = moveInfo.first
                            val sr = if (det.flipped) 7 - br else br
                            val sc = if (det.flipped) 7 - bc else bc
                            destScreen = sc to sr
                            moveCtx = moveInfo.second.copy(prevBestMoveUci = lastBestMoveForUs)
                            val mWhite = moveCtx.movedPiece in 'A'..'Z'
                            movedIsWhite = mWhite
                            movedWasMine = (mWhite == (mySide == 'w'))
                            isSac = isMoveSacrifice(oldGrid, curGrid, moveInfo.first, mWhite, moveCtx.capturedPiece)
                            isBook = OpeningBook.recordAndIsBook(moveCtx.lastMoveUci)
                        }
                    }
                    prevBoardGrid = Array(8) { r -> curGrid[r].clone() }

                    val fen = track.state.toFen(track.state.turn)
                    if (fen != lastFenAnalyzed) {
                        lastFenAnalyzed = fen
                        val reqId = latestAnalyzeReqId.incrementAndGet()
                        moveSnapshots[reqId] = MoveSnapshot(
                            fen = fen,
                            flipped = det.flipped,
                            destScreen = destScreen,
                            movedWasMine = movedWasMine,
                            isBookMove = isBook,
                            isCleanMove = isCleanMove,
                            moveCtx = moveCtx
                        )
                        // Trim old snapshots to prevent unbounded growth
                        if (moveSnapshots.size > 16) {
                            val minKeep = reqId - 8
                            moveSnapshots.keys.removeAll { it < minKeep }
                        }

                        val sideLabel = if (det.flipped) "Đen" else "Trắng"
                        mainHandler.post {
                            sideInfoView.text = "Phe: $sideLabel • Track: ${track.mode} • ${det.pieceCount} quân"
                        }
                        engine?.analyze(
                            requestId = reqId,
                            fen = fen,
                            config = config,
                            flipped = det.flipped,
                            movedWasWhite = movedIsWhite,
                            movedPiece = moveCtx.movedPiece,
                            capturedPiece = moveCtx.capturedPiece,
                            isSacrifice = isSac,
                            isCleanMove = isCleanMove
                        )
                    }
                }
            }
            bmp.recycle()
            Thread.sleep(280)
        }
    }

    private fun renderAnalysis(res: AnalysisResult) {
        val rect = lastRect ?: return
        // Discard stale results from superseded searches
        val snap = moveSnapshots[res.requestId] ?: return
        // ban cu (bot dap nhanh): chi giu binh luan nc cua minh, k ve mui ten
        val stale = res.requestId != latestAnalyzeReqId.get()
        if (stale && !(snap.isCleanMove && snap.movedWasMine)) return

        if (!stale) lastAnalysis = res
        val effectiveQuality = if (snap.isBookMove) MoveQuality.BOOK else res.quality
        val effectiveRes = res.copy(quality = effectiveQuality)

        // Badge, quality icon, coach icon, status title, and commentary strictly update ONLY on OUR clean 1-PLY moves
        if (snap.isCleanMove && snap.destScreen != null && snap.movedWasMine) {
            mySquareBadge = SquareBadge(snap.destScreen, effectiveQuality)
            updateQualityIcon(effectiveQuality.drawableName)
            statusTitle.text = "${effectiveQuality.label} (${"%+.2f".format(-res.evalCp / 100.0)})"
            val localMsg = CommentaryGenerator.buildSmartLocal(effectiveRes, snap.moveCtx)
            myLastComment = localMsg
            coachChatText.text = localMsg
            if (useAiCommentary && geminiApiKey.isNotBlank() && toggleCommentary && !snap.isBookMove) {
                val reqSnap = res.requestId
                val keySnap = geminiApiKey
                thread(isDaemon = true) {
                    val aiMsg = CommentaryGenerator.buildWithOptionalAi(effectiveRes, snap.moveCtx, keySnap)
                    mainHandler.post {
                        if (latestAnalyzeReqId.get() == reqSnap) {
                            myLastComment = aiMsg
                            coachChatText.text = aiMsg
                        }
                    }
                }
            }
        }

        if (stale) {
            refreshOverlayFlags()
            return
        }

        // combo du doan: chi khi toi luot minh va search chay tron
        if (snap.fen.split(" ").getOrNull(1) == (if (snap.flipped) "b" else "w") && res.pvLine.size >= 2) {
            val combo = res.pvLine.joinToString(" → ") { it.take(2) + "-" + it.substring(2, 4) }
            val check = com.chesslens.overlay.chess.ThreatFinder.status(snap.fen, if (snap.flipped) 'b' else 'w')
            coachChatText.text = listOfNotNull(check, myLastComment.ifBlank { null }, "Combo: $combo").joinToString("\n")
        }

        // Remember Stockfish's best move when it is OUR turn so next move's commentary can compare against it
        val mySideChar = if (snap.flipped) 'b' else 'w'
        val fenTurn = snap.fen.split(" ").getOrNull(1)?.firstOrNull()
        if (fenTurn == mySideChar && res.bestMoveUci.length >= 4) {
            lastBestMoveForUs = res.bestMoveUci
        }

        // Optional AI refinement for opponent psychology arrow (picks from verified Stockfish candidates)
        if (config.humanPsychMode && geminiApiKey.isNotBlank() && res.psychCandidates.isNotEmpty()) {
            val reqSnap = res.requestId
            val fenSnap = snap.fen
            val flpSnap = snap.flipped
            val candsSnap = res.psychCandidates
            val keySnap = geminiApiKey
            thread(isDaemon = true) {
                val pred = CommentaryGenerator.predictOpponentPsychAi(
                    fenSnap, res.bestMoveUci, res.threatUci, candsSnap, keySnap
                )
                if (pred != null) {
                    val (mUci, _) = pred
                    val ff = mUci[0] - 'a'; val fr = mUci[1] - '1'
                    val tf = mUci[2] - 'a'; val tr = mUci[3] - '1'
                    val arrow = if (!flpSnap) {
                        MoveArrow(ff, 7 - fr, tf, 7 - tr, ArrowKind.PSYCH_TRAP)
                    } else {
                        MoveArrow(7 - ff, fr, 7 - tf, tr, ArrowKind.PSYCH_TRAP)
                    }
                    mainHandler.post {
                        if (latestAnalyzeReqId.get() == reqSnap) {
                            lastAnalysis = lastAnalysis?.copy(psychArrow = arrow, psychMoveUci = mUci)
                            refreshOverlayFlags()
                        }
                    }
                }
            }
        }

        highlightView.updateLayerState(
            bounds = rect,
            best = res.bestArrow,
            psych = if (config.humanPsychMode) res.psychArrow else null,
            threats = res.threatArrows,
            ourThreats = res.ourThreatArrows,
            mySquareBadge = mySquareBadge,
            oppSquareBadge = oppSquareBadge,
            showBadge = toggleAnalyzeBadge && (mySquareBadge != null || oppSquareBadge != null),
            showSuggestion = toggleSuggestion,
            showThreat = toggleThreat,
            showPsych = config.humanPsychMode,
            drawBoardBorder = showBoardBorder
        )
    }

    private fun refreshOverlayFlags() {
        val rect = lastRect
        val res = lastAnalysis
        if (rect == null || res == null) {
            highlightView.setVisibilityFlags(
                toggleAnalyzeBadge, toggleSuggestion, toggleThreat, config.humanPsychMode
            )
            return
        }
        highlightView.updateLayerState(
            bounds = rect,
            best = res.bestArrow,
            psych = if (config.humanPsychMode) res.psychArrow else null,
            threats = res.threatArrows,
            ourThreats = res.ourThreatArrows,
            mySquareBadge = mySquareBadge,
            oppSquareBadge = oppSquareBadge,
            showBadge = toggleAnalyzeBadge && (mySquareBadge != null || oppSquareBadge != null),
            showSuggestion = toggleSuggestion,
            showThreat = toggleThreat,
            showPsych = config.humanPsychMode,
            drawBoardBorder = showBoardBorder
        )
    }

    private fun extractMoveContext(
        oldGrid: Array<CharArray>,
        newGrid: Array<CharArray>,
        nextTurn: Char,
        fen: String
    ): Pair<Pair<Int, Int>, MoveContext>? {
        val movedSideIsWhite = (nextTurn == 'b')
        val appeared = mutableListOf<Pair<Int, Int>>()
        val disappeared = mutableListOf<Pair<Int, Int>>()
        for (r in 0..7) {
            for (c in 0..7) {
                val o = oldGrid[r][c]
                val n = newGrid[r][c]
                if (o != n) {
                    if (n != '.' && (n in 'A'..'Z') == movedSideIsWhite) appeared.add(r to c)
                    if (o != '.' && (o in 'A'..'Z') == movedSideIsWhite) disappeared.add(r to c)
                }
            }
        }
        val isCastle = appeared.size >= 2 && appeared.any { (r, c) ->
            newGrid[r][c] == if (movedSideIsWhite) 'K' else 'k'
        }
        val dest = appeared.firstOrNull { (r, c) ->
            newGrid[r][c] == if (movedSideIsWhite) 'K' else 'k'
        } ?: appeared.firstOrNull() ?: return null
        val src = disappeared.firstOrNull { (r, c) ->
            oldGrid[r][c] == if (movedSideIsWhite) 'K' else 'k'
        } ?: disappeared.firstOrNull()

        val movedPiece = newGrid[dest.first][dest.second]
        val capturedPiece = oldGrid[dest.first][dest.second]
        val uci = if (src != null) {
            "${'a' + src.second}${'8' - src.first}${'a' + dest.second}${'8' - dest.first}"
        } else ""
        val isPromo = src != null &&
            oldGrid[src.first][src.second].lowercaseChar() == 'p' &&
            (dest.first == 0 || dest.first == 7)
        val isCenter = dest.first in 3..4 && dest.second in 2..5

        return dest to MoveContext(
            lastMoveUci = uci,
            movedPiece = movedPiece,
            capturedPiece = capturedPiece,
            isCastle = isCastle,
            isPromotion = isPromo,
            isCenterMove = isCenter,
            fen = fen
        )
    }

    private fun saveSettings() {
        getSharedPreferences("chesslens_prefs", MODE_PRIVATE).edit()
            .putInt("strength_idx", strengthIdx)
            .putInt("time_idx", timeIdx)
            .putBoolean("human_psych_mode", config.humanPsychMode)
            .putBoolean("show_board_border", showBoardBorder)
            .putInt("force_flipped", when (forceFlipped) { false -> 0; true -> 1; null -> -1 })
            .putBoolean("toggle_analyze", toggleAnalyzeBadge)
            .putBoolean("toggle_suggestion", toggleSuggestion)
            .putBoolean("toggle_threat", toggleThreat)
            .putBoolean("toggle_commentary", toggleCommentary)
            .putBoolean("is_observing", isObserving)
            .putBoolean("use_ai_commentary", useAiCommentary)
            .apply()
    }

    private fun pieceValue(ch: Char): Int = when (ch.lowercaseChar()) {
        'p' -> 1; 'n' -> 3; 'b' -> 3; 'r' -> 5; 'q' -> 9; else -> 0
    }

    private fun isMoveSacrifice(
        oldGrid: Array<CharArray>,
        newGrid: Array<CharArray>,
        dest: Pair<Int, Int>,
        movedIsWhite: Boolean,
        capturedPiece: Char
    ): Boolean {
        val (dr, dc) = dest
        val movedPiece = newGrid[dr][dc]
        val mVal = pieceValue(movedPiece)
        val cVal = pieceValue(capturedPiece)
        if (mVal == 0) return false

        val minOppAttacker = minAttackerValue(newGrid, dr, dc, !movedIsWhite)
        val defended = minAttackerValue(newGrid, dr, dc, movedIsWhite) < 99

        if (minOppAttacker < 99) {
            if (minOppAttacker < mVal && cVal < mVal) return true
            if (!defended && mVal >= 3 && cVal < mVal) return true
        }
        for (r in 0..7) {
            for (c in 0..7) {
                if (r == dr && c == dc) continue
                val p = newGrid[r][c]
                if (p == '.' || (p in 'A'..'Z') != movedIsWhite) continue
                val pv = pieceValue(p)
                if (pv < 3) continue
                val oppAtt = minAttackerValue(newGrid, r, c, !movedIsWhite)
                val wasAtt = minAttackerValue(oldGrid, r, c, !movedIsWhite)
                val def = minAttackerValue(newGrid, r, c, movedIsWhite) < 99
                if (oppAtt < 99 && wasAtt == 99 && (oppAtt < pv || !def) && cVal < pv) {
                    return true
                }
            }
        }
        return false
    }

    private fun minAttackerValue(grid: Array<CharArray>, tr: Int, tc: Int, byWhite: Boolean): Int {
        var minV = 99
        fun check(r: Int, c: Int, expected: Char) {
            if (r in 0..7 && c in 0..7) {
                val p = grid[r][c]
                if (p == if (byWhite) expected.uppercaseChar() else expected.lowercaseChar()) {
                    val v = pieceValue(p).let { if (it == 0) 98 else it }
                    if (v < minV) minV = v
                }
            }
        }
        val pRow = if (byWhite) tr + 1 else tr - 1
        check(pRow, tc - 1, 'p'); check(pRow, tc + 1, 'p')
        for ((dr, dc) in arrayOf(-2 to -1, -2 to 1, -1 to -2, -1 to 2, 1 to -2, 1 to 2, 2 to -1, 2 to 1)) {
            check(tr + dr, tc + dc, 'n')
        }
        for (dr in -1..1) for (dc in -1..1) if (dr != 0 || dc != 0) check(tr + dr, tc + dc, 'k')
        fun scan(dr: Int, dc: Int, p1: Char, p2: Char) {
            var r = tr + dr; var c = tc + dc
            while (r in 0..7 && c in 0..7) {
                val p = grid[r][c]
                if (p != '.') {
                    if ((p in 'A'..'Z') == byWhite && (p.lowercaseChar() == p1 || p.lowercaseChar() == p2)) {
                        val v = pieceValue(p)
                        if (v < minV) minV = v
                    }
                    break
                }
                r += dr; c += dc
            }
        }
        scan(-1, 0, 'r', 'q'); scan(1, 0, 'r', 'q'); scan(0, -1, 'r', 'q'); scan(0, 1, 'r', 'q')
        scan(-1, -1, 'b', 'q'); scan(-1, 1, 'b', 'q'); scan(1, -1, 'b', 'q'); scan(1, 1, 'b', 'q')
        return minV
    }

    private fun switchTab(index: Int) {
        activeTab = index
        tabFlipper.displayedChild = index
        updateTabStyle(tabGeneralBtn, index == 0)
        updateTabStyle(tabSettingBtn, index == 1)
    }

    private fun makeTabPill(label: String, active: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            updateTabStyle(this, active)
            setOnClickListener { onClick() }
        }
    }

    private fun updateTabStyle(tv: TextView, active: Boolean) {
        tv.setTextColor(if (active) Color.WHITE else Color.rgb(155, 162, 178))
        tv.background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(if (active) Color.rgb(0, 150, 136) else Color.TRANSPARENT)
        }
    }

    private fun makeActionRow(left: TextView, right: TextView): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            addView(left, LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(4) })
            addView(right, LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginStart = dp(4) })
        }
    }

    private fun toggleChip(
        name: String,
        initial: Boolean,
        activeColor: Int,
        onToggle: (TextView, Boolean) -> Unit
    ): TextView {
        var state = initial
        return TextView(this).apply {
            text = if (state) "$name: BẬT" else "$name: TẮT"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setChipColor(this, if (state) activeColor else Color.rgb(55, 60, 72))
            setOnClickListener {
                state = !state
                text = if (state) "$name: BẬT" else "$name: TẮT"
                setChipColor(this, if (state) activeColor else Color.rgb(55, 60, 72))
                onToggle(this, state)
            }
        }
    }

    private fun chipBtn(label: String, bgColor: Int, onClick: (TextView) -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setChipColor(this, bgColor)
            setOnClickListener { onClick(this) }
        }
    }

    private fun setChipColor(tv: TextView, color: Int) {
        tv.background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(color)
        }
    }

    private fun updateQualityIcon(drawableName: String) {
        val resId = resources.getIdentifier(drawableName, "drawable", packageName)
        if (resId != 0) {
            qualityIcon.setImageResource(resId)
            coachIcon.setImageResource(resId)
        }
    }

    private fun createNotification(): Notification {
        val chId = "chesslens_overlay"
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(chId, "ChessLens Overlay", NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, chId)
            .setContentTitle("ChessLens đang chạy")
            .setContentText("ONNX YOLOv8 + Stockfish ARM64")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
    }

    override fun onDestroy() {
        running = false
        recognizer?.close()
        engine?.close()
        if (::highlightView.isInitialized) wm.removeView(highlightView)
        if (::panelRoot.isInitialized) wm.removeView(panelRoot)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
