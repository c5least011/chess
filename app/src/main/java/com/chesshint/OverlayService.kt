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

    private lateinit var commentTxt: TextView
    private lateinit var sheetView: ImageView
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }
    private val memory = PieceMemory()
    @Volatile private var scanPieces = false
    @Volatile private var generation = 0
    private var pendingPlacement = ""
    private var prevBoard: Array<CharArray>? = null
    @Volatile private var myNote = ""
    private val shownPieces = LinkedHashMap<Char, Bitmap>()

    private val arbiter = Arbiter { fen, h ->
        if (fen.split(" ")[1] == side.toString()) {
            arrowView.setMove(h.move)
            val combo = h.line.joinToString(" → ") { it.take(2) + "-" + it.substring(2, 4) }
            comment(listOf(ThreatFinder.status(fen, side) ?: "", myNote, "Combo: $combo"))
        }
        lastRawSig = 0L
        setStatus("${h.source}: ${h.move} ${h.eval} [$lastMode]")
    }

    private fun comment(lines: List<String>) = handler.post {
        commentTxt.text = lines.filter { it.isNotBlank() }.joinToString("\n")
        commentTxt.visibility = if (prefs.getBoolean("comment", true) && commentTxt.text.isNotEmpty()) View.VISIBLE else View.GONE
    }

    /** Xoay man: toa do cu vo nghia, bo het ket qua dang chay. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        generation++
        lastBoardRect = RectF()
        lastRawSig = 0L
        arrowView.updateBoardRect(RectF())
        arrowView.setMove(null)
        arrowView.setThreats(emptyList(), emptyList())
    }

    private fun resetPieces() {
        memory.clear()
        shownPieces.clear()
        myNote = ""
        prevBoard = null
    }

    private fun features(bmp: Bitmap, rect: RectF): List<Pair<Bitmap, FloatArray>> = List(64) { i ->
        val k = if (side == 'b') 63 - i else i
        val w = rect.width() / 8f
        val h = rect.height() / 8f
        val x = (rect.left + (k % 8) * w).toInt().coerceIn(0, bmp.width - 2)
        val y = (rect.top + (k / 8) * h).toInt().coerceIn(0, bmp.height - 2)
        val cut = Bitmap.createBitmap(bmp, x, y, w.toInt().coerceIn(1, bmp.width - x), h.toInt().coerceIn(1, bmp.height - y))
        val small = Bitmap.createScaledBitmap(cut, 96, 96, true)
        val px = IntArray(96 * 96)
        small.getPixels(px, 0, 96, 0, 0, 96, 96)
        small to memory.feature(px, 96)
    }

    private fun learn(squares: List<Pair<Bitmap, FloatArray>>, board: Array<CharArray>) {
        memory.clear()
        shownPieces.clear()
        for (i in 0 until 64) {
            val p = board[i / 8][i % 8]
            if (p == '.') continue
            memory.learn(p, squares[i].second)
            shownPieces.getOrPut(p) { squares[i].first }
        }
    }

    private fun togglePieces() {
        if (sheetView.visibility == View.VISIBLE || shownPieces.isEmpty()) {
            sheetView.visibility = View.GONE
            if (shownPieces.isEmpty()) setStatus("Chưa có mẫu quân")
            return
        }
        val list = shownPieces.values.toList()
        val sheet = Bitmap.createBitmap(576, 96 * ((list.size + 5) / 6), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        list.forEachIndexed { i, b -> canvas.drawBitmap(b, (i % 6) * 96f, (i / 6) * 96f, null) }
        sheetView.setImageBitmap(sheet)
        sheetView.visibility = View.VISIBLE
    }

    private fun addCommentBox() {
        commentTxt = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(215, 22, 22, 22))
            setPadding(16, 10, 16, 10)
            maxWidth = resources.displayMetrics.widthPixels * 3 / 4
            visibility = View.GONE
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.START; x = 12; y = 90 }
        // keo de doi cho
        var sx = 0f
        var sy = 0f
        commentTxt.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_MOVE) {
                lp.x += (e.rawX - sx).toInt()
                lp.y -= (e.rawY - sy).toInt()
                wm.updateViewLayout(v, lp)
            }
            sx = e.rawX
            sy = e.rawY
            true
        }
        wm.addView(commentTxt, lp)
    }

    /** Nuoc cua minh vua di -> 1 cau binh luan. */
    private fun noteMyMove(old: Array<CharArray>, now: Array<CharArray>, fen: String) {
        val mine = { c: Char -> c != '.' && c.isUpperCase() == (side == 'w') }
        val cells = (0 until 64).toList()
        val gone = cells.filter { mine(old[it / 8][it % 8]) && !mine(now[it / 8][it % 8]) }
        val came = cells.filter { mine(now[it / 8][it % 8]) && old[it / 8][it % 8] != now[it / 8][it % 8] }
        val from = gone.firstOrNull { old[it / 8][it % 8].lowercaseChar() == 'k' } ?: gone.firstOrNull() ?: return
        val to = came.firstOrNull { now[it / 8][it % 8].lowercaseChar() == 'k' } ?: came.firstOrNull() ?: return
        fun sq(i: Int) = "${'a' + i % 8}${8 - i / 8}"
        myNote = MoveFacts.describe(fen, sq(from) + sq(to), old[from / 8][from % 8], old[to / 8][to % 8])
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        startNotif()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        arrowView = ArrowOverlayView(this)
        wm.addView(arrowView, fullParams())

        addControlBar()
        addCommentBox()
        setStatus("Đang tải AI ONNX...")

        thread(isDaemon = true) {
            val loaded = runCatching { BoardRecognizer(this) }.getOrNull()
            rec = loaded
            if (loaded == null) {
                setStatus("Lỗi tải ONNX model")
                return@thread
            }
            engine = StockfishEngine(this) { fen, h -> arbiter.local(fen, h) }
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
            resetPieces()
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
        row.addView(btn("RST", 0xFF6A1B9A.toInt()) {
            tracker.reset()
            resetPieces()
            arrowView.setThreats(emptyList(), emptyList())
            comment(emptyList())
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
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(btn("QUÉT", 0xFF00695C.toInt()) { scanPieces = true; thread { runScan(force = true) } })
        row2.addView(btn("MẪU", 0xFF455A64.toInt()) { togglePieces() })
        sheetView = ImageView(this).apply {
            adjustViewBounds = true
            maxWidth = 480
            visibility = View.GONE
        }
        bar.addView(row)
        bar.addView(row2)
        bar.addView(sheetView)
        bar.addView(statusTxt)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = 12; y = 90 }
        wm.addView(bar, lp)
    }

    private fun setStatus(msg: String) = handler.post {
        statusTxt.text = msg
    }

    private fun captureClean(r: BoardRecognizer): Bitmap? {
        val latch = CountDownLatch(1)
        handler.post {
            arrowView.visibility = View.INVISIBLE
            bar.visibility = View.INVISIBLE
            commentTxt.alpha = 0f
            latch.countDown()
        }
        latch.await()
        Thread.sleep(110)
        val bmp = r.captureScreen()
        handler.post {
            arrowView.visibility = View.VISIBLE
            bar.visibility = View.VISIBLE
            commentTxt.alpha = 1f
        }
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
            val squares = det?.let { features(bmp, it.boardRect) }
            bmp.recycle()
            // xoay giua chung hoac khung meo: bo, quet lai
            if (gen != generation) return
            if (det != null && kotlin.math.abs(det.boardRect.width() / det.boardRect.height() - 1f) > 0.08f) return

            if (det == null) {
                if (force) setStatus("Không thấy bàn cờ")
                return
            }

            lastBoardRect = RectF(det.boardRect)
            arrowView.updateBoardRect(det.boardRect)

            if (scanPieces) {
                scanPieces = false
                learn(squares!!, det.board)
            } else if (memory.ready) {
                for (i in 0 until 64) memory.match(squares!![i].second)?.let { det.board[i / 8][i % 8] = it }
            }
            // thay doi khong phai 1 nuoc hop le thi phai thay 2 lan moi tin
            val strict = if (tracker.hasState()) tracker.tryMatch1Ply(det.board, det.conf) else null
            val placement = tracker.placementOf(det.board)
            if (!force && strict == null && tracker.peekMode(det.board) != "SAME" && placement != pendingPlacement) {
                pendingPlacement = placement
                lastRawSig = 0L
                return
            }
            pendingPlacement = ""
            val track = strict ?: tracker.update(det.board, det.conf, side)
            if (track.mode == "NEW_GAME") resetPieces()
            if (!memory.ready && tracker.placementOf(det.board) == tracker.placementOf(track.state.board)) learn(squares!!, det.board)
            val old = track.base ?: prevBoard
            if (track.mode == "1-PLY" && old != null) noteMyMove(old, track.state.board, track.state.toFen())
            prevBoard = track.state.board
            lastMode = track.mode

            if (!force && !track.changed) {
                if (rawSig != 0L) lastRawSig = rawSig
                return
            }

            val now = if (force) track.state.toFen(turnOverride = side) else track.state.toFen()
            val other = if (side == 'w') 'b' else 'w'
            if (prefs.getBoolean("threats", true)) {
                arrowView.setThreats(ThreatFinder.find(now, other).map { it.uci }, ThreatFinder.find(now, side).map { it.uci })
            } else arrowView.setThreats(emptyList(), emptyList())
            val status = ThreatFinder.status(now, side)
            if (status != null) comment(listOf(status, myNote))

            if (!force && track.state.turn != side) {
                // Opponent's turn in AUTO mode: clear arrow and wait for their move
                arrowView.setMove(null)
                lastRawSig = 0L
                setStatus("Chờ đối thủ... [${track.mode}]")
                comment(listOf(status ?: "", myNote))
                return
            }

            val fen = if (force) track.state.toFen(turnOverride = side) else track.state.toFen()
            lastRawSig = 0L
            setStatus("Đang tính... [${track.mode}]")
            val useApi = prefs.getBoolean("api", true)
            arbiter.start(fen, useApi)
            engine.analyze(fen, prefs.getInt("ms", 650))
            if (useApi) thread { arbiter.api(fen, RemoteApi.fetch(fen, prefs.getInt("depth", 13))) }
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
        runCatching { wm.removeView(commentTxt) }
        super.onDestroy()
    }
}
