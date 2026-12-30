package com.chesslens.overlay

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.chesslens.overlay.overlay.OverlayService

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val hasRoot = try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", "id")).waitFor() == 0
        } catch (_: Exception) {
            false
        }

        val status = TextView(this).apply {
            text = "Root: ${if (hasRoot) "OK" else "CHƯA CÓ"}\nEngine: Stockfish ARM64 + ONNX YOLOv8"
            textSize = 15f
            setPadding(48, 64, 48, 24)
        }

        val btnStart = Button(this).apply {
            text = "Bật ChessLens"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                    Toast.makeText(this@MainActivity, "Cấp quyền hiển thị trên ứng dụng khác", Toast.LENGTH_SHORT).show()
                } else {
                    startForegroundService(Intent(this@MainActivity, OverlayService::class.java))
                    moveTaskToBack(true)
                }
            }
        }

        val btnStop = Button(this).apply {
            text = "Tắt Panel"
            setOnClickListener {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
            }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            addView(status)
            addView(btnStart)
            addView(btnStop)
        }
        setContentView(layout)
    }
}
