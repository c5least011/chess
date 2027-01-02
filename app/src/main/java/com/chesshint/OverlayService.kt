package com.chesshint

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.os.*
import android.view.*
import android.widget.*
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private lateinit var engine: StockfishEngine
    private var rec: BoardRecognizer? = null
    private val tracker = GameTracker()
    private lateinit var arrowView: ArrowOverlayView
    private lateinit var bar: LinearLayout
    private lateinit var statusTxt: TextView

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var side = 'w' // 'w' | 'b'
    @Volatile private var autoRun = false
    @Volatile private var alive = true
    @Volatile private var busy = false
    @Volatile private var lastMode = ""
    private var lastBoardRect = RectF()
    private var lastRawSig = 0L
    private var pendingPlacement = ""
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }
    private val times = listOf(500, 1000, 2500, 5000, 10000, 20000)
    private fun thinkMs() = prefs.getInt("ms", 2500)
    private fun timeLabel(ms: Int) = if (ms < 1000) "0.5s" else if (ms == 2500) "2.5s" else "${ms / 1000}s"
    @Volatile private var generation = 0

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        generation++
        lastBoardRect = RectF()
        lastRawSig = 0L
        arrowView.updateBoardRect(RectF())
        arrowView.setThreats(emptyList())
        arrowView.setMove(null)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startNotif()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        arrowView = ArrowOverlayView(this)
        wm.addView(arrowView, fullParams())

        addControlBar()
        setStatus("Đang tải AI ONNX...")

        thread(isDaemon = true) {
            val loaded = runCatching { BoardRecognizer(this) }.getOrNull()
            rec = loaded
            if (loaded == null) {
                setStatus("Lỗi tải ONNX model")
                return@thread
            }
            engine = StockfishEngine(this) { mv, ev ->
                arrowView.setMove(mv)
                lastRawSig = 0L
                val info = buildString {
                    append(mv)
                    if (ev.isNotEmpty()) append(" ").append(ev)
                    if (lastMode.isNotEmpty()) append(" [").append(lastMode).append("]")
                }
                setStatus(info)
            }
            setStatus("Sẵn sàng (AUTO / GO)")

            while (alive) {
                if (autoRun && !busy) runScan(force = false)
                Thread.sleep(900)
            }
        }
    }

    private fun startNotif() {
        val chId = "ch_hint"
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(chId, "ChessHint", NotificationManager.IMPORTANCE_LOW))
        val notif = Notification.Builder(this, chId)
            .setContentTitle("ChessHint AI Active")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notif)
        }
    }

    private fun fullParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun addControlBar() {
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(225, 22, 22, 22))
            setPadding(8, 6, 8, 6)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun btn(txt: String, bg: Int, onClick: (Button) -> Unit): Button {
            return Button(this).apply {
                text = txt; textSize = 11f; setTextColor(Color.WHITE)
                setBackgroundColor(bg); setPadding(14, 4, 14, 4)
                minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                setOnClickListener { onClick(this) }
            }
        }

        row.addView(btn("W", 0xFF1565C0.toInt()) { b ->
            side = if (side == 'w') 'b' else 'w'
            arrowView.flipped = (side == 'b')
            arrowView.setMove(null)
            tracker.reset()
            arrowView.setThreats(emptyList())
            lastRawSig = 0L
            b.text = side.uppercase()
            setStatus(if (side == 'w') "Cầm Trắng" else "Cầm Đen")
        })
        row.addView(btn("GO", 0xFF2E7D32.toInt()) { thread { runScan(force = true) } })
        row.addView(btn("AUTO", 0xFF555555.toInt()) { b ->
            autoRun = !autoRun
            lastRawSig = 0L
            b.setBackgroundColor(if (autoRun) 0xFF2E7D32.toInt() else 0xFF555555.toInt())
            if (autoRun) setStatus("AUTO bật")
        })
        // bam de doi gioi han thoi gian, nho cho lan sau
        row.addView(btn(timeLabel(thinkMs()), 0xFF00695C.toInt()) { b ->
            val ms = times[(times.indexOf(thinkMs()) + 1) % times.size]
            prefs.edit().putInt("ms", ms).apply()
            b.text = timeLabel(ms)
            lastRawSig = 0L
            setStatus("Nghĩ tối đa ${timeLabel(ms)}")
        })
        row.addView(btn("RST", 0xFF6A1B9A.toInt()) {
            tracker.reset()
            arrowView.setThreats(emptyList())
            arrowView.setMove(null)
            lastBoardRect = RectF()
            lastRawSig = 0L
            setStatus("Đã reset ván")
        })
        row.addView(btn("X", 0xFFC62828.toInt()) { stopSelf() })

        statusTxt = TextView(this).apply {
            textSize = 10f
            setTextColor(Color.rgb(180, 255, 190))
            setPadding(4, 4, 4, 0)
            text = "..."
        }
        bar.addView(row)
        bar.addView(statusTxt)
        statusTxt.setPadding(8, 12, 8, 8)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = 12; y = 90 }
        var sx = 0f
        var sy = 0f
        statusTxt.setOnTouchListener { _, e ->
            if (e.action == android.view.MotionEvent.ACTION_MOVE) {
                lp.x -= (e.rawX - sx).toInt() // gravity END: x tinh tu phai
                lp.y += (e.rawY - sy).toInt()
                wm.updateViewLayout(bar, lp)
            }
            sx = e.rawX
            sy = e.rawY
            true
        }
        wm.addView(bar, lp)
    }

    private fun setStatus(msg: String) = handler.post {
        statusTxt.text = msg
    }

    private fun captureClean(r: BoardRecognizer): Bitmap? {
        val latch = CountDownLatch(1)
        handler.post {
            arrowView.visibility = View.INVISIBLE
            latch.countDown()
        }
        latch.await()
        Thread.sleep(110)
        val bmp = r.captureScreen()
        handler.post { arrowView.visibility = View.VISIBLE }
        return bmp
    }

    private fun runScan(force: Boolean) {
        val r = rec ?: return
        if (!::engine.isInitialized || busy) return
        busy = true
        val gen = generation
        try {
            var rawSig = 0L
            if (!force && !lastBoardRect.isEmpty) {
                val rawBmp = r.captureScreen() ?: return
                rawSig = r.boardSignature(rawBmp, lastBoardRect)
                rawBmp.recycle()
                if (lastRawSig != 0L && rawSig == lastRawSig) return
            }

            val bmp = captureClean(r) ?: run {
                if (force) setStatus("Lỗi chụp màn hình (cấp root)")
                return
            }
            val det = r.detect(bmp, arrowView.flipped)
            bmp.recycle()

            if (gen != generation) return // vua xoay man
            if (det == null) {
                if (force) setStatus("Không thấy bàn cờ")
                return
            }

            lastBoardRect = RectF(det.boardRect)
            arrowView.updateBoardRect(det.boardRect)

            // quan dang truot / xoay: thay doi la 1 nuoc hop le moi tin ngay
            val strict = if (tracker.hasState()) tracker.tryMatch1Ply(det.board, det.conf) else null
            val placement = tracker.placementOf(det.board)
            if (!force && strict == null && tracker.peekMode(det.board) != "SAME" && placement != pendingPlacement) {
                pendingPlacement = placement
                lastRawSig = 0L
                return
            }
            val track = strict ?: tracker.update(det.board, det.conf, side)
            lastMode = track.mode

            if (!force && !track.changed) {
                if (rawSig != 0L) lastRawSig = rawSig
                return
            }

            // phong thu: mui ten do = doi thu dang doa
            arrowView.setThreats(ThreatFinder.find(track.state.toFen(), if (side == 'w') 'b' else 'w').map { it.uci })

            if (!force && track.state.turn != side) {
                // Opponent's turn in AUTO mode: clear arrow and wait for their move
                arrowView.setMove(null)
                lastRawSig = 0L
                setStatus("Chờ đối thủ... [${track.mode}]")
                return
            }

            val fen = if (force) track.state.toFen(turnOverride = side) else track.state.toFen()
            lastRawSig = 0L
            setStatus("Đang tính... [${track.mode}]")
            engine.analyze(fen, thinkMs())
        } finally {
            busy = false
        }
    }

    override fun onDestroy() {
        alive = false
        autoRun = false
        if (::engine.isInitialized) engine.close()
        rec?.close()
        runCatching { wm.removeView(arrowView) }
        runCatching { wm.removeView(bar) }
        super.onDestroy()
    }
}
