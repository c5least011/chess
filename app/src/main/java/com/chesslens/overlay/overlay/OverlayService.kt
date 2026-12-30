package com.chesslens.overlay.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.chesslens.overlay.engine.EngineConfig
import com.chesslens.overlay.engine.EngineManager
import com.chesslens.overlay.root.RootScreenCapture
import com.chesslens.overlay.vision.BoardDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var highlightView: HighlightCanvasView
    private lateinit var panelRoot: LinearLayout
    private lateinit var commentView: TextView
    private lateinit var engine: EngineManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var analyzeJob: Job? = null
    private var isRealtime = false
    private var isExpanded = false
    private var config = EngineConfig()

    private val strengthSteps = listOf(5, 10, 15, 20)
    private val timeStepsMs = listOf(500L, 1000L, 2500L, 5000L)
    private var strengthIdx = 3
    private var timeIdx = 1

    override fun onCreate() {
        super.onCreate()
        startForeground(1, createNotification())
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        engine = EngineManager(this)
        engine.startLocalStockfishIfPresent()

        setupHighlightLayer()
        setupFloatingRoundPanel()
    }

    private fun setupHighlightLayer() {
        highlightView = HighlightCanvasView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(highlightView, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingRoundPanel() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 220
        }

        val bubble = TextView(this).apply {
            text = "CL"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(225, 25, 25, 30))
                setStroke(3, Color.rgb(0, 230, 118))
            }
            val size = 130
            layoutParams = LinearLayout.LayoutParams(size, size)
        }

        commentView = TextView(this).apply {
            text = "Sẵn sàng"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(16, 8, 16, 8)
            maxWidth = 420
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(12, 12, 12, 12)
            background = GradientDrawable().apply {
                cornerRadius = 28f
                setColor(Color.argb(220, 20, 20, 25))
            }
        }

        val btnAnalyze = miniBtn("Analyze") {
            analyzeOnce()
        }
        val btnToggle = miniBtn("RT: TẮT") { b ->
            isRealtime = !isRealtime
            b.text = if (isRealtime) "RT: BẬT" else "RT: TẮT"
            if (isRealtime) startLoop() else stopLoop()
        }
        val btnClear = miniBtn("Xoá highlight") {
            highlightView.clearHighlights()
            commentView.text = "Đã xoá highlight"
        }
        val btnStrength = miniBtn("Sức mạnh: ${config.strengthLevel}") { b ->
            strengthIdx = (strengthIdx + 1) % strengthSteps.size
            config = config.copy(strengthLevel = strengthSteps[strengthIdx])
            b.text = "Sức mạnh: ${config.strengthLevel}"
        }
        val btnTime = miniBtn("Time: ${config.maxThinkMs}ms") { b ->
            timeIdx = (timeIdx + 1) % timeStepsMs.size
            config = config.copy(maxThinkMs = timeStepsMs[timeIdx])
            b.text = "Time: ${config.maxThinkMs}ms"
        }
        val btnPsych = miniBtn("Tâm lí: BẬT") { b ->
            config = config.copy(humanPsychMode = !config.humanPsychMode)
            b.text = if (config.humanPsychMode) "Tâm lí: BẬT" else "Tâm lí: TẮT"
        }

        controls.addView(commentView)
        controls.addView(btnAnalyze)
        controls.addView(btnToggle)
        controls.addView(btnClear)
        controls.addView(btnStrength)
        controls.addView(btnTime)
        controls.addView(btnPsych)

        panelRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bubble)
            addView(controls)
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
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    wm.updateViewLayout(panelRoot, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        isExpanded = !isExpanded
                        controls.visibility = if (isExpanded) View.VISIBLE else View.GONE
                    }
                    true
                }
                else -> false
            }
        }

        wm.addView(panelRoot, params)
    }

    private fun miniBtn(label: String, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(180, 45, 50, 60))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 6, 0, 0)
            layoutParams = lp
            setOnClickListener { onClick(this) }
        }
    }

    private fun analyzeOnce() {
        commentView.text = "Đang phân tích..."
        scope.launch(Dispatchers.Default) {
            val frame = RootScreenCapture.captureFrame()
            if (frame == null) {
                launch(Dispatchers.Main) { commentView.text = "Chụp màn hình thất bại (kiểm tra Root)" }
                return@launch
            }
            val board = BoardDetector.detect(frame)
            frame.recycle()
            if (board == null) {
                launch(Dispatchers.Main) { commentView.text = "Không thấy bàn cờ" }
                return@launch
            }
            val res = engine.analyze(board.fen, config, board.whiteAtBottom)
            launch(Dispatchers.Main) {
                highlightView.update(board.bounds, board.type.cols, board.type.rows, res.arrows)
                commentView.text = "[${board.type.label}] ${res.commentary}"
            }
        }
    }

    private fun startLoop() {
        analyzeJob?.cancel()
        analyzeJob = scope.launch(Dispatchers.Default) {
            while (isActive && isRealtime) {
                val frame = RootScreenCapture.captureFrame()
                if (frame != null) {
                    val board = BoardDetector.detect(frame)
                    frame.recycle()
                    if (board != null) {
                        val res = engine.analyze(board.fen, config, board.whiteAtBottom)
                        launch(Dispatchers.Main) {
                            highlightView.update(board.bounds, board.type.cols, board.type.rows, res.arrows)
                            commentView.text = "[${board.type.label}] ${res.commentary}"
                        }
                    }
                }
                delay(400L)
            }
        }
    }

    private fun stopLoop() {
        analyzeJob?.cancel()
        analyzeJob = null
    }

    private fun createNotification(): Notification {
        val chId = "chesslens_overlay"
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(chId, "ChessLens Overlay", NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, chId)
            .setContentTitle("ChessLens đang chạy")
            .setContentText("Phân tích bàn cờ thời gian thực")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
    }

    override fun onDestroy() {
        stopLoop()
        scope.cancel()
        engine.release()
        if (::highlightView.isInitialized) wm.removeView(highlightView)
        if (::panelRoot.isInitialized) wm.removeView(panelRoot)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
