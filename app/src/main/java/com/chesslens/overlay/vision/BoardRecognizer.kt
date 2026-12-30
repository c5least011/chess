package com.chesslens.overlay.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.*
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * ONNX YOLOv8 chessboard + piece recognizer (based on proven ChessHintExt pipeline).
 * Detects exact board bounding box + all 12 piece classes, plus auto-orientation!
 */
class BoardRecognizer(context: Context) {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String

    companion object {
        private const val INPUT_SIZE = 640
        private const val BOARD_CLASS_ID = 12
        private const val CONF_THRESHOLD = 0.35f
        private val CLASS_TO_FEN = charArrayOf(
            'p', 'r', 'n', 'b', 'q', 'k',
            'P', 'R', 'N', 'B', 'Q', 'K'
        )
    }

    data class DetectionBox(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val conf: Float,
        val classId: Int
    )

    data class DetectionResult(
        val boardRect: RectF,
        val board: Array<CharArray>,
        val conf: Array<FloatArray>,
        val pieceCount: Int,
        val minConf: Float,
        val flipped: Boolean
    )

    init {
        val modelFile = File(context.filesDir, "chess_detection.onnx")
        val assetLen = runCatching {
            context.assets.openFd("chess_detection.onnx").use { it.length }
        }.getOrDefault(-1L)
        if (!modelFile.exists() || (assetLen > 0 && modelFile.length() != assetLen)) {
            context.assets.open("chess_detection.onnx").use { inp ->
                FileOutputStream(modelFile).use { out -> inp.copyTo(out) }
            }
        }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
        }
        session = env.createSession(modelFile.absolutePath, opts)
        opts.close()
        inputName = session.inputNames.iterator().next()
    }

    fun captureScreen(): Bitmap? {
        var p: Process? = null
        return try {
            p = ProcessBuilder("su", "-c", "screencap -p").start()
            val bmp = p.inputStream.use { BitmapFactory.decodeStream(it) }
            val finished = p.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                bmp?.recycle()
                null
            } else {
                bmp
            }
        } catch (_: Exception) {
            runCatching { p?.destroyForcibly() }
            null
        }
    }

    /** Fast coarse signature of the detected board region to skip ONNX when screen is static. */
    fun boardSignature(bmp: Bitmap, rect: RectF): Long {
        if (rect.isEmpty) return 0L
        val cw = rect.width() / 8f
        val ch = rect.height() / 8f
        var h = 1125899906842597L
        for (r in 0..7) {
            for (c in 0..7) {
                for (sy in 1..3) {
                    for (sx in 1..3) {
                        val x = (rect.left + (c + sx * 0.25f) * cw).toInt().coerceIn(0, bmp.width - 1)
                        val y = (rect.top + (r + sy * 0.25f) * ch).toInt().coerceIn(0, bmp.height - 1)
                        val px = bmp.getPixel(x, y)
                        val lum = (Color.red(px) * 30 + Color.green(px) * 59 + Color.blue(px) * 11) / 100
                        h = h * 31L + (lum / 24)
                    }
                }
            }
        }
        return h
    }

    private fun runInference(src: Bitmap): List<DetectionBox> {
        val sw = src.width
        val sh = src.height
        val scale = min(INPUT_SIZE.toFloat() / sw, INPUT_SIZE.toFloat() / sh)
        val nw = max(1, (sw * scale).toInt())
        val nh = max(1, (sh * scale).toInt())
        val xOff = (INPUT_SIZE - nw) / 2
        val yOff = (INPUT_SIZE - nh) / 2

        val canvasBmp = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBmp)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(src, null, Rect(xOff, yOff, xOff + nw, yOff + nh), Paint(Paint.FILTER_BITMAP_FLAG))

        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        canvasBmp.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        canvasBmp.recycle()

        val plane = INPUT_SIZE * INPUT_SIZE
        val inputData = FloatArray(3 * plane)
        val inv255 = 1f / 255f
        for (i in 0 until plane) {
            val px = pixels[i]
            inputData[i] = ((px shr 16) and 0xFF) * inv255
            inputData[plane + i] = ((px shr 8) and 0xFF) * inv255
            inputData[2 * plane + i] = (px and 0xFF) * inv255
        }

        val shape = longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
        val boxes = ArrayList<DetectionBox>(40)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), shape).use { tensor ->
            session.run(Collections.singletonMap(inputName, tensor)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val fb = outTensor.floatBuffer
                val total = fb.remaining()
                var idx = 0
                while (idx + 5 < total) {
                    val x1 = fb.get(idx)
                    val y1 = fb.get(idx + 1)
                    val x2 = fb.get(idx + 2)
                    val y2 = fb.get(idx + 3)
                    val conf = fb.get(idx + 4)
                    val cls = fb.get(idx + 5)
                    idx += 6
                    if (conf <= CONF_THRESHOLD || !conf.isFinite()) continue
                    val bx1 = (x1 - xOff) / scale
                    val by1 = (y1 - yOff) / scale
                    val bx2 = (x2 - xOff) / scale
                    val by2 = (y2 - yOff) / scale
                    if (bx2 <= bx1 || by2 <= by1) continue
                    boxes.add(DetectionBox(bx1, by1, bx2, by2, conf, cls.roundToInt()))
                }
            }
        }
        return boxes
    }

    private fun autoDetectFlipped(rawGrid: Array<CharArray>): Boolean {
        var whiteRowSum = 0; var whiteCnt = 0
        var blackRowSum = 0; var blackCnt = 0
        for (r in 0..7) {
            for (c in 0..7) {
                val ch = rawGrid[r][c]
                if (ch in 'A'..'Z') { whiteRowSum += r; whiteCnt++ }
                else if (ch in 'a'..'z') { blackRowSum += r; blackCnt++ }
            }
        }
        if (whiteCnt == 0 || blackCnt == 0) return false
        val wAvg = whiteRowSum.toFloat() / whiteCnt
        val bAvg = blackRowSum.toFloat() / blackCnt
        // If White average row is higher (closer to top) than Black, board is flipped (Black at bottom)
        return wAvg < bAvg
    }

    private fun parseDetections(
        boxes: List<DetectionBox>,
        bmpW: Int,
        bmpH: Int,
        forceFlipped: Boolean?
    ): DetectionResult? {
        val boardBox = boxes
            .filter { it.classId == BOARD_CLASS_ID }
            .maxByOrNull { it.conf } ?: return null

        val bx1 = boardBox.x1.coerceIn(0f, bmpW.toFloat())
        val by1 = boardBox.y1.coerceIn(0f, bmpH.toFloat())
        val bx2 = boardBox.x2.coerceIn(0f, bmpW.toFloat())
        val by2 = boardBox.y2.coerceIn(0f, bmpH.toFloat())
        val bw = bx2 - bx1
        val bh = by2 - by1
        if (bw < 120f || bh < 120f) return null

        val sqW = bw / 8f
        val sqH = bh / 8f
        val rawGrid = Array(8) { CharArray(8) { '.' } }
        val rawConf = Array(8) { FloatArray(8) { 0f } }

        for (b in boxes) {
            if (b.classId !in 0 until CLASS_TO_FEN.size) continue
            val cx = (b.x1 + b.x2) * 0.5f
            val cy = (b.y1 + b.y2) * 0.5f
            val c = floor((cx - bx1) / sqW).toInt()
            val r = floor((cy - by1) / sqH).toInt()
            if (c !in 0..7 || r !in 0..7) continue
            if (b.conf > rawConf[r][c]) {
                rawGrid[r][c] = CLASS_TO_FEN[b.classId]
                rawConf[r][c] = b.conf
            }
        }

        val flipped = forceFlipped ?: autoDetectFlipped(rawGrid)

        val board = Array(8) { CharArray(8) { '.' } }
        val conf = Array(8) { FloatArray(8) { 0f } }
        var wK = 0; var bK = 0; var total = 0; var minC = 1f

        for (r in 0..7) {
            for (c in 0..7) {
                val sr = if (flipped) 7 - r else r
                val sc = if (flipped) 7 - c else c
                val ch = rawGrid[sr][sc]
                board[r][c] = ch
                conf[r][c] = rawConf[sr][sc]
                if (ch != '.') {
                    total++
                    if (rawConf[sr][sc] < minC) minC = rawConf[sr][sc]
                    if (ch == 'K') wK++
                    if (ch == 'k') bK++
                }
            }
        }

        if (wK != 1 || bK != 1 || total !in 2..32) return null
        for (c in 0..7) {
            if (board[0][c] == 'P' || board[0][c] == 'p' ||
                board[7][c] == 'P' || board[7][c] == 'p'
            ) return null
        }

        return DetectionResult(RectF(bx1, by1, bx2, by2), board, conf, total, minC, flipped)
    }

    fun detect(bmp: Bitmap, forceFlipped: Boolean? = null): DetectionResult? {
        val boxes = runCatching { runInference(bmp) }.getOrNull() ?: return null
        val first = parseDetections(boxes, bmp.width, bmp.height, forceFlipped)
        if (first != null && first.minConf >= 0.70f) return first

        val boardBox = boxes.filter { it.classId == BOARD_CLASS_ID }.maxByOrNull { it.conf }
            ?: return first
        val pad = max(boardBox.x2 - boardBox.x1, boardBox.y2 - boardBox.y1) * 0.05f
        val cx1 = (boardBox.x1 - pad).toInt().coerceIn(0, bmp.width - 2)
        val cy1 = (boardBox.y1 - pad).toInt().coerceIn(0, bmp.height - 2)
        val cx2 = (boardBox.x2 + pad).toInt().coerceIn(cx1 + 1, bmp.width)
        val cy2 = (boardBox.y2 + pad).toInt().coerceIn(cy1 + 1, bmp.height)

        val crop = Bitmap.createBitmap(bmp, cx1, cy1, cx2 - cx1, cy2 - cy1)
        val refinedBoxes = runCatching { runInference(crop) }.getOrNull()
        crop.recycle()
        if (refinedBoxes == null) return first

        val shifted = refinedBoxes.map {
            it.copy(
                x1 = it.x1 + cx1,
                y1 = it.y1 + cy1,
                x2 = it.x2 + cx1,
                y2 = it.y2 + cy1
            )
        }
        return parseDetections(shifted, bmp.width, bmp.height, forceFlipped) ?: first
    }

    fun close() {
        runCatching { session.close() }
    }
}
