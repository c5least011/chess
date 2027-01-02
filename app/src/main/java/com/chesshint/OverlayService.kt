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

    @Volatile private var shownHint: Hint? = null
    @Volatile private var result: AnalysisResult? = null
    @Volatile private var curFen = ""
    @Volatile private var threats = emptyList<String>()
    @Volatile private var ourThreats = emptyList<String>()
    @Volatile private var quality = ""
    @Volatile private var psychText = ""
    private var reqId = 0L
    private val contexts = java.util.concurrent.ConcurrentHashMap<Long, MoveContext>()

    private val arbiter = Arbiter { _, h ->
        shownHint = h
        lastRawSig = 0L
        setStatus("${h.source}: ${h.move} ${h.eval} [$lastMode]")
        render()
    }

    private fun on(key: String) = prefs.getBoolean(key, key != "api" && key != "border" && key != "watch" && key != "aicmt")

    /** Moi thu luon duoc tinh, toggle chi quyet dinh hien hay an. */
    private fun render() = handler.post {
        val myTurn = curFen.split(" ").getOrNull(1) == side.toString()
        val h = shownHint?.takeIf { myTurn || on("watch") }
        val res = result?.takeIf { it.fen == curFen }
        val combo = h?.line.orEmpty()
        val psych = res?.psychArrow?.let { arrowUci(it) }.orEmpty()
        arrowView.show(Layers(
            best = if (on("best")) h?.move.orEmpty() else "",
            threats = if (on("threats")) threats else emptyList(),
            ours = if (on("threats")) ourThreats else emptyList(),
            psych = if (on("psych") && h != null) psych else "",
            combo = if (on("combo")) combo else emptyList(),
            border = on("border")
        ))
        comment(listOf(
            ThreatFinder.status(curFen, side) ?: "",
            if (on("analyze")) quality else "",
            if (on("comment")) myNote else "",
            if (on("psych") && h != null) psychText else "",
            if (on("combo") && combo.isNotEmpty()) "Combo: " + combo.joinToString(" → ") { it.take(2) + "-" + it.substring(2, 4) } else "",
            if (on("combo")) Attack.describe(curFen, combo) else ""
        ))
    }

    private fun arrowUci(m: MoveArrow): String {
        // MoveArrow theo toa do man hinh
        val f = if (side == 'b') 7 - m.fromFile else m.fromFile
        val t = if (side == 'b') 7 - m.toFile else m.toFile
        val r1 = if (side == 'b') m.fromRank else 7 - m.fromRank
        val r2 = if (side == 'b') m.toRank else 7 - m.toRank
        return "${'a' + f}${r1 + 1}${'a' + t}${r2 + 1}"
    }

    private fun onResult(res: AnalysisResult) {
        val ctx = contexts.remove(res.requestId)
        val key = prefs.getString("key", "").orEmpty()
        // cham nc cua minh vua di (ke ca khi bot da dap tiep)
        if (ctx != null && res.isCleanMove) {
            quality = "${res.quality.symbol} ${res.quality.label}"
            thread {
                myNote = CommentaryGenerator.buildWithOptionalAi(res, ctx, if (on("aicmt")) key else "")
                render()
            }
        }
        if (res.fen != curFen) return
        result = res
        psychText = ""
        val sign = if (res.fen.split(" ")[1] == "b") -1 else 1
        val eval = res.mateIn?.let { "#${it * sign}" } ?: String.format(java.util.Locale.US, "%+.1f", res.evalCp * sign / 100.0)
        arbiter.local(res.fen, Hint("Local", res.bestMoveUci, eval, res.pvLine))
        render()
        if (key.isNotBlank() && on("psych") && res.fen.split(" ")[1] == side.toString()) thread {
            val ai = CommentaryGenerator.predictOpponentPsychAi(res.fen, res.bestMoveUci, res.threatUci, res.psychCandidates, key)
            if (ai != null && res.fen == curFen) { psychText = ai.second; render() }
        }
    }

    private fun draggable(handle: View, window: View, lp: WindowManager.LayoutParams, upIsPlus: Boolean) {
        var sx = 0f
        var sy = 0f
        handle.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_MOVE) {
                lp.x += (e.rawX - sx).toInt()
                lp.y += (e.rawY - sy).toInt() * if (upIsPlus) -1 else 1
                wm.updateViewLayout(window, lp)
            }
            sx = e.rawX
            sy = e.rawY
            true
        }
    }

    private fun comment(lines: List<String>) = handler.post {
        commentTxt.text = lines.filter { it.isNotBlank() }.joinToString("\n")
        commentTxt.visibility = if (commentTxt.text.isNotEmpty()) View.VISIBLE else View.GONE
    }

    /** Xoay man: toa do cu vo nghia, bo het ket qua dang chay. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        generation++
        lastBoardRect = RectF()
        lastRawSig = 0L
        arrowView.updateBoardRect(RectF())
        clearView()
    }

    private fun clearView() {
        curFen = ""
        shownHint = null
        threats = emptyList()
        ourThreats = emptyList()
        arrowView.show(Layers())
    }

    private fun resetPieces() {
        quality = ""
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
        draggable(commentTxt, commentTxt, lp, true)
        wm.addView(commentTxt, lp)
    }

    /** Nuoc cua minh vua di -> 1 cau binh luan. */
    private fun myMove(old: Array<CharArray>, now: Array<CharArray>, fen: String): MoveContext? {
        val mine = { c: Char -> c != '.' && c.isUpperCase() == (side == 'w') }
        val cells = (0 until 64).toList()
        val gone = cells.filter { mine(old[it / 8][it % 8]) && !mine(now[it / 8][it % 8]) }
        val came = cells.filter { mine(now[it / 8][it % 8]) && old[it / 8][it % 8] != now[it / 8][it % 8] }
        val from = gone.firstOrNull { old[it / 8][it % 8].lowercaseChar() == 'k' } ?: gone.firstOrNull() ?: return null
        val to = came.firstOrNull { now[it / 8][it % 8].lowercaseChar() == 'k' } ?: came.firstOrNull() ?: return null
        fun sq(i: Int) = "${'a' + i % 8}${8 - i / 8}"
        val piece = old[from / 8][from % 8]
        return MoveContext(
            lastMoveUci = sq(from) + sq(to), movedPiece = piece, capturedPiece = old[to / 8][to % 8],
            isCastle = piece.lowercaseChar() == 'k' && kotlin.math.abs(from % 8 - to % 8) == 2,
            isPromotion = now[to / 8][to % 8] != piece, fen = fen
        )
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
            engine = StockfishEngine(this) { res -> onResult(res) }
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
            clearView()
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
            clearView()
            comment(emptyList())
            clearView()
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
        val toggles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        var line = LinearLayout(this)
        listOf("best" to "Gợi ý", "threats" to "Đe dọa", "psych" to "Tâm lí", "combo" to "Combo", "analyze" to "Analyze",
            "comment" to "Bình luận", "aicmt" to "AI cmt", "border" to "Khung bàn", "watch" to "Quan sát"
        ).forEachIndexed { i, (key, label) ->
            if (i % 3 == 0) { line = LinearLayout(this); toggles.addView(line) }
            fun tint(v: Boolean) = if (v) 0xFF2E7D32.toInt() else 0xFF555555.toInt()
            line.addView(btn(label, tint(on(key))) { b ->
                val v = !on(key)
                prefs.edit().putBoolean(key, v).apply()
                b.setBackgroundColor(tint(v))
                render()
            })
        }
        row2.addView(btn("BẬT/TẮT", 0xFF37474F.toInt()) {
            toggles.visibility = if (toggles.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        bar.addView(toggles)
        bar.addView(sheetView)
        bar.addView(statusTxt)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 12; y = 90 }
        // keo bang dong trang thai "⠿"
        statusTxt.setPadding(8, 14, 8, 14)
        draggable(statusTxt, bar, lp, false)
        wm.addView(bar, lp)
    }

    private fun setStatus(msg: String) = handler.post {
        statusTxt.text = "⠿ $msg"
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
            val moved = if (track.mode == "1-PLY" && old != null) myMove(old, track.state.board, track.state.toFen()) else null
            prevBoard = track.state.board
            lastMode = track.mode

            if (!force && !track.changed) {
                if (rawSig != 0L) lastRawSig = rawSig
                return
            }

            val fen = if (force) track.state.toFen(turnOverride = side) else track.state.toFen()
            val other = if (side == 'w') 'b' else 'w'
            if (fen != curFen) {
                shownHint = null
                psychText = ""
                if (moved != null) { quality = ""; myNote = "" }
            }
            curFen = fen
            threats = ThreatFinder.find(fen, other).map { it.uci }
            ourThreats = ThreatFinder.find(fen, side).map { it.uci }
            lastRawSig = 0L
            val wantHint = fen.split(" ")[1] == side.toString() || on("watch")
            setStatus(if (wantHint) "Đang tính... [${track.mode}]" else "Chờ đối thủ... [${track.mode}]")
            val useApi = on("api") && wantHint
            arbiter.start(fen, useApi)
            val id = ++reqId
            if (moved != null) contexts[id] = moved
            engine.analyze(
                id, fen, EngineConfig(prefs.getInt("elo", 20), prefs.getInt("ms", 3000), true), side == 'b',
                movedWasWhite = if (moved != null) side == 'w' else null,
                movedPiece = moved?.movedPiece ?: '.', capturedPiece = moved?.capturedPiece ?: '.',
                isCleanMove = moved != null
            )
            if (useApi) thread { arbiter.api(fen, RemoteApi.fetch(fen, prefs.getInt("depth", 13))) }
            render()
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
