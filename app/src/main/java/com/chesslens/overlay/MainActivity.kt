package com.chesslens.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.chesslens.overlay.overlay.OverlayService

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("chesslens_prefs", Context.MODE_PRIVATE)
        val hasRoot = try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", "id")).waitFor() == 0
        } catch (_: Exception) {
            false
        }

        val status = TextView(this).apply {
            text = "Root: ${if (hasRoot) "OK" else "CHƯA CÓ"}\nEngine: Stockfish ARM64 + ONNX YOLOv8"
            textSize = 15f
            setPadding(0, 16, 0, 24)
        }

        val keyLabel = TextView(this).apply {
            text = "Gemini API Key (tuỳ chọn — để trống dùng bình luận offline):"
            textSize = 13f
            setPadding(0, 16, 0, 6)
        }

        val keyInput = EditText(this).apply {
            hint = "AIza..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("gemini_api_key", ""))
        }

        val btnSaveKey = Button(this).apply {
            text = "Lưu API Key"
            setOnClickListener {
                val k = keyInput.text.toString().trim()
                prefs.edit().putString("gemini_api_key", k).apply()
                Toast.makeText(
                    this@MainActivity,
                    if (k.isNotEmpty()) "Đã lưu Gemini API Key" else "Đã xoá Key (dùng offline)",
                    Toast.LENGTH_SHORT
                ).show()
            }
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
                    val k = keyInput.text.toString().trim()
                    prefs.edit().putString("gemini_api_key", k).apply()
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
            setPadding(48, 64, 48, 48)
            addView(status)
            addView(btnStart)
            addView(btnStop)
            addView(keyLabel)
            addView(keyInput)
            addView(btnSaveKey)
        }
        setContentView(layout)
    }
}
