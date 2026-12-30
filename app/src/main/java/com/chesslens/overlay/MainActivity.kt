package com.chesslens.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.chesslens.overlay.overlay.OverlayService

class MainActivity : AppCompatActivity() {

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int = Color.TRANSPARENT, strokeDp: Int = 0) =
        GradientDrawable().apply {
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val prefs = getSharedPreferences("chesslens_prefs", Context.MODE_PRIVATE)
        val hasRoot = try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", "id")).waitFor() == 0
        } catch (_: Exception) {
            false
        }
        val hasOverlay = Settings.canDrawOverlays(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(20), dp(42), dp(20), dp(28))
        }

        // Header
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(20) }
        }
        val logoBadge = TextView(this).apply {
            text = "CL"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(18, 22, 28))
                setStroke(dp(2), Color.rgb(0, 230, 118))
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) }
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val appTitle = TextView(this).apply {
            text = "ChessLens"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        val appSub = TextView(this).apply {
            text = "Stockfish ARM64 • ONNX YOLOv8"
            textSize = 12f
            setTextColor(Color.rgb(142, 152, 170))
        }
        titleCol.addView(appTitle)
        titleCol.addView(appSub)
        titleRow.addView(logoBadge)
        titleRow.addView(titleCol)
        root.addView(titleRow)

        // Status Card
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg(Color.rgb(16, 18, 24), 16, Color.argb(80, 255, 255, 255), 1)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        fun statusPill(label: String, ok: Boolean) = TextView(this).apply {
            text = label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(if (ok) Color.rgb(0, 230, 118) else Color.rgb(255, 95, 95))
            background = roundedBg(
                if (ok) Color.argb(38, 0, 230, 118) else Color.argb(38, 255, 95, 95), 10
            )
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        statusCard.addView(
            statusPill(if (hasRoot) "Root: OK" else "Root: Chưa có", hasRoot),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        )
        statusCard.addView(
            statusPill(if (hasOverlay) "Overlay: OK" else "Overlay: Cần cấp", hasOverlay),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) }
        )
        root.addView(statusCard)

        // Action Buttons Card
        val btnStart = TextView(this).apply {
            text = "Bật ChessLens"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(10, 14, 12))
            gravity = Gravity.CENTER
            background = roundedBg(Color.rgb(0, 220, 120), 14)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(50)
            ).apply { bottomMargin = dp(10) }
        }

        val btnStop = TextView(this).apply {
            text = "Tắt Panel"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(220, 226, 236))
            gravity = Gravity.CENTER
            background = roundedBg(Color.rgb(24, 27, 36), 14, Color.argb(70, 255, 255, 255), 1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46)
            ).apply { bottomMargin = dp(20) }
        }

        // Gemini AI Key Card
        val aiCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.rgb(16, 18, 24), 16, Color.argb(80, 255, 255, 255), 1)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val keyTitle = TextView(this).apply {
            text = "Gemini API Key (AI bình luận & tâm lí)"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        val keyDesc = TextView(this).apply {
            text = "Tuỳ chọn — dùng model Flash Lite nhẹ, tốn rất ít token. Để trống sẽ dùng bình luận offline."
            textSize = 11.5f
            setTextColor(Color.rgb(142, 152, 170))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val keyInput = EditText(this).apply {
            hint = "Dán AIza... vào đây"
            setHintTextColor(Color.rgb(95, 104, 122))
            setTextColor(Color.WHITE)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("gemini_api_key", ""))
            background = roundedBg(Color.rgb(10, 12, 16), 12, Color.argb(75, 255, 255, 255), 1)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val btnSaveKey = TextView(this).apply {
            text = "Lưu API Key"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = roundedBg(Color.rgb(86, 98, 246), 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42)
            )
            setOnClickListener {
                val k = keyInput.text.toString().trim()
                prefs.edit().putString("gemini_api_key", k).apply()
                Toast.makeText(
                    this@MainActivity,
                    if (k.isNotEmpty()) "Đã lưu API Key" else "Đã xoá Key (chạy offline)",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        aiCard.addView(keyTitle)
        aiCard.addView(keyDesc)
        aiCard.addView(keyInput)
        aiCard.addView(btnSaveKey)

        btnStart.setOnClickListener {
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
        btnStop.setOnClickListener {
            stopService(Intent(this@MainActivity, OverlayService::class.java))
        }

        root.addView(btnStart)
        root.addView(btnStop)
        root.addView(aiCard)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(root)
        }
        setContentView(scroll)
    }
}
