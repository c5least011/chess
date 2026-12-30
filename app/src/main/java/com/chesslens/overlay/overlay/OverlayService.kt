package com.chesslens.overlay.overlay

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
import android.os.IBinder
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
import com.chesslens.overlay.chess.SimpleChessState
import com.chesslens.overlay.engine.CommentaryGenerator
import com.chesslens.overlay.engine.EngineConfig
import com.chesslens.overlay.engine.EngineManager
import com.chesslens.overlay.model.AnalysisResult
import com.chesslens.overlay.model.DetectedBoard
import com.chesslens.overlay.root.RootScreenCapture
import com.chesslens.overlay.vision.BoardDetector
import com.chesslens.overlay.vision.MoveDiffTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

class OverlayService : Service() {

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
    private lateinit var engine: EngineManager

    private val chessState = SimpleChessState()
    private val moveDiffTracker = MoveDiffTracker()
    private var lastAnalyzedFen: String = ""

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observeJob: Job? = null

    private var isObserving = true
    private var toggleAnalyzeBadge = true
    private var toggleSuggestion = true
    private var toggleThreat = true
    private var toggleCommentary = true
    private var showBoardBorder = false
    private var forceSideBottom: Boolean? = null

    private var isExpanded = false
    private var activeTab = 0
    private var config = EngineConfig()

    private var lastBoard: DetectedBoard? = null
    private var lastAnalysis: AnalysisResult? = null

    private val strengthSteps = listOf(5, 10, 15, 20)
    private val timeStepsMs = listOf(500L, 1000L, 2500L, 5000L)
    private var strengthIdx = 3
    private var timeIdx = 1

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    override fun onCreate() {
        super.onCreate()
        startForeground(1, createNotification())
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        engine = EngineManager(this)
        engine.startLocalStockfishIfPresent()

        setupHighlightLayer()
        setupFloatingPanel()
        startObserveLoop()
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

    private fun getPanelExcludeRect(): RectF? {
        if (!::panelRoot.isInitialized || panelRoot.width == 0 || panelRoot.height == 0) return null
        val loc = IntArray(2)
        panelRoot.getLocationOnScreen(loc)
        val pad = dp(6).toFloat()
        return RectF(
            loc[0] - pad,
            loc[1] - pad,
            loc[0] + panelRoot.width + pad,
            loc[1] + panelRoot.height + pad
        )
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
            text = "HLV: Sẵn sàng phân tích..."
            textSize = 11f
            setTextColor(Color.WHITE)
            maxWidth = dp(220)
            maxLines = 3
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
            text = "Đang quan sát từ đầu trận"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        sideInfoView = TextView(this).apply {
            text = "Phe: Tự động"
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
                refreshOverlayFlags()
            },
            toggleChip("Bình luận", toggleCommentary, Color.rgb(86, 98, 246)) { _, on ->
                toggleCommentary = on
                coachChatBox.visibility = if (on) View.VISIBLE else View.GONE
            }
        ))

        root.addView(makeActionRow(
            toggleChip("Gợi ý", toggleSuggestion, Color.rgb(46, 160, 67)) { _, on ->
                toggleSuggestion = on
                refreshOverlayFlags()
            },
            toggleChip("Đe doạ", toggleThreat, Color.rgb(218, 54, 51)) { _, on ->
                toggleThreat = on
                refreshOverlayFlags()
            }
        ))

        root.addView(makeActionRow(
            toggleChip("Quan sát", isObserving, Color.rgb(0, 168, 107)) { _, on ->
                isObserving = on
                if (on) startObserveLoop() else stopObserveLoop()
            },
            chipBtn("Xoá highlight", Color.rgb(92, 60, 60)) {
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
                lastAnalyzedFen = ""
            },
            chipBtn("Time: ${config.maxThinkMs}ms", Color.rgb(52, 58, 72)) { b ->
                timeIdx = (timeIdx + 1) % timeStepsMs.size
                config = config.copy(maxThinkMs = timeStepsMs[timeIdx])
                b.text = "Time: ${config.maxThinkMs}ms"
            }
        ))

        root.addView(makeActionRow(
            toggleChip("Tâm lí", config.humanPsychMode, Color.rgb(180, 130, 30)) { _, on ->
                config = config.copy(humanPsychMode = on)
                refreshOverlayFlags()
            },
            toggleChip("Khung bàn", showBoardBorder, Color.rgb(0, 140, 120)) { _, on ->
                showBoardBorder = on
                refreshOverlayFlags()
            }
        ))

        root.addView(makeActionRow(
            chipBtn("Phe: Auto", Color.rgb(52, 58, 72)) { b ->
                forceSideBottom = when (forceSideBottom) {
                    null -> true
                    true -> false
                    false -> null
                }
                b.text = when (forceSideBottom) {
                    null -> "Phe: Auto"
                    true -> "Phe: Trắng"
                    false -> "Phe: Đen"
                }
                lastAnalyzedFen = ""
            },
            chipBtn("Reset ván", Color.rgb(75, 58, 58)) {
                chessState.reset()
                moveDiffTracker.reset()
                engine.resetEvalHistory()
                lastAnalysis = null
                lastAnalyzedFen = ""
                highlightView.clearHighlights()
                coachChatText.text = "HLV: Đã reset về khai cuộc."
                statusTitle.text = "Đã reset lịch sử ván"
            }
        ))

        return root
    }

    private fun refreshOverlayFlags() {
        val board = lastBoard
        val res = lastAnalysis
        if (board == null || res == null) {
            highlightView.setVisibilityFlags(toggleAnalyzeBadge, toggleSuggestion, toggleThreat)
            return
        }
        highlightView.updateLayerState(
            bounds = board.bounds,
            cols = board.type.cols,
            rows = board.type.rows,
            best = res.bestArrow,
            psych = if (config.humanPsychMode) res.psychArrow else null,
            threat = res.threatArrow,
            badgeSq = chessState.lastToScreenSquare ?: res.badgeSquare,
            quality = res.quality,
            showBadge = toggleAnalyzeBadge,
            showSuggestion = toggleSuggestion,
            showThreat = toggleThreat,
            drawBoardBorder = showBoardBorder
        )
    }

    private fun startObserveLoop() {
        observeJob?.cancel()
        observeJob = scope.launch(Dispatchers.Default) {
            while (isActive && isObserving) {
                val frame = RootScreenCapture.captureFrame()
                if (frame == null) {
                    launch(Dispatchers.Main) {
                        statusTitle.text = "Chưa chụp được Root"
                        coachChatText.text = "HLV: Kiểm tra quyền Root cho app."
                    }
                    delay(1200L)
                    continue
                }

                val exclude = getPanelExcludeRect()
                val board = BoardDetector.detect(frame, forceSideBottom = forceSideBottom, excludeRect = exclude)

                if (!moveDiffTracker.isAnchored()) {
                    moveDiffTracker.anchor(frame, board.bounds)
                    chessState.reset()
                    lastAnalyzedFen = ""
                } else {
                    val changed = moveDiffTracker.detectChange(frame, board.bounds, exclude)
                    if (changed != null) {
                        chessState.applyScreenDiff(changed, board.whiteAtBottom)
                    }
                }
                frame.recycle()

                val liveFen = chessState.toFen()
                lastBoard = board

                if (liveFen != lastAnalyzedFen) {
                    val res = engine.analyze(liveFen, config, board.whiteAtBottom)
                    lastAnalysis = res
                    lastAnalyzedFen = liveFen

                    launch(Dispatchers.Main) {
                        val sideLabel = if (board.whiteAtBottom) "Trắng" else "Đen"
                        val lastMv = if (chessState.lastMoveUci.isNotBlank()) " • Đi: ${chessState.lastMoveUci}" else ""
                        val srcLabel = if (res.source.isNotBlank()) " • ${res.source}" else ""
                        sideInfoView.text = "Phe: $sideLabel$lastMv$srcLabel"
                        updateQualityIcon(res.quality.drawableName)

                        if (res.bestMoveUci.isNotBlank()) {
                            statusTitle.text = "${res.quality.label} (${"%.2f".format(res.evalCp / 100.0)})"
                            coachChatText.text = "HLV: ${CommentaryGenerator.buildFromAnalysis(res)}"
                        } else {
                            statusTitle.text = "Không lấy được gợi ý"
                            coachChatText.text = "HLV: ${res.errorMsg.ifBlank { "Lỗi kết nối engine" }}"
                        }

                        highlightView.updateLayerState(
                            bounds = board.bounds,
                            cols = board.type.cols,
                            rows = board.type.rows,
                            best = res.bestArrow,
                            psych = if (config.humanPsychMode) res.psychArrow else null,
                            threat = res.threatArrow,
                            badgeSq = chessState.lastToScreenSquare ?: res.badgeSquare,
                            quality = res.quality,
                            showBadge = toggleAnalyzeBadge,
                            showSuggestion = toggleSuggestion,
                            showThreat = toggleThreat,
                            drawBoardBorder = showBoardBorder
                        )
                    }
                }

                delay(380L)
            }
        }
    }

    private fun stopObserveLoop() {
        observeJob?.cancel()
        observeJob = null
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
            .setContentTitle("ChessLens HLV đang chạy")
            .setContentText("Quan sát và phân tích bàn cờ thời gian thực")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
    }

    override fun onDestroy() {
        stopObserveLoop()
        scope.cancel()
        engine.release()
        if (::highlightView.isInitialized) wm.removeView(highlightView)
        if (::panelRoot.isInitialized) wm.removeView(panelRoot)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
