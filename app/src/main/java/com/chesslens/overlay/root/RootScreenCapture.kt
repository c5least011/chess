package com.chesslens.overlay.root

import android.graphics.Bitmap
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Persistent root shell screen grabber using raw RGBA `screencap`.
 * Avoids PNG compression overhead (~30-100ms per frame vs ~600ms PNG).
 * Handles portrait & landscape automatically via raw frame header.
 */
object RootScreenCapture {

    private var process: Process? = null
    private var stdin: DataOutputStream? = null
    private var stdout: DataInputStream? = null

    fun hasRoot(): Boolean {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
            val code = p.waitFor()
            code == 0
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun captureFrame(): Bitmap? {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "screencap"))
            val input = DataInputStream(p.inputStream)

            // Header format: width (int32 LE), height (int32 LE), pixelFormat (int32 LE), [colorspace int32 LE on API 30+]
            val header = ByteArray(12)
            input.readFully(header)
            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val width = buf.int
            val height = buf.int
            val format = buf.int
            if (width <= 0 || height <= 0 || width > 4096 || height > 4096) {
                p.destroy()
                return null
            }

            val expectedBytes = width * height * 4
            val pixels = ByteArray(expectedBytes)

            // Check optional 4-byte colorspace field present on Android 10+
            val availCheck = ByteArray(4)
            input.readFully(availCheck)
            val csBuf = ByteBuffer.wrap(availCheck).order(ByteOrder.LITTLE_ENDIAN)
            val maybeCs = csBuf.int
            if (maybeCs in 0..3 && format == 1) {
                // Likely colorspace header -> read full pixel buffer
                input.readFully(pixels)
            } else {
                // No colorspace header -> first 4 bytes are pixel[0]
                System.arraycopy(availCheck, 0, pixels, 0, 4)
                input.readFully(pixels, 4, expectedBytes - 4)
            }

            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            p.waitFor()
            bmp
        } catch (_: Exception) {
            null
        }
    }
}
