package com.chesshint

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 120, 48, 48)
        }
        val btnStart = Button(this).apply {
            text = "Start Overlay"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } else {
                    startForegroundService(Intent(this@MainActivity, OverlayService::class.java))
                    finish()
                }
            }
        }
        val btnStop = Button(this).apply {
            text = "Stop Overlay"
            setOnClickListener { stopService(Intent(this@MainActivity, OverlayService::class.java)) }
        }
        root.addView(btnStart)
        root.addView(btnStop)

        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        fun toggle(label: String, key: String) = root.addView(Switch(this).apply {
            text = label
            isChecked = prefs.getBoolean(key, key != "api")
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply() }
        })
        fun slider(label: String, key: String, def: Int, min: Int, top: Int) {
            val t = TextView(this).apply { text = "$label: ${prefs.getInt(key, def)}"; setPadding(0, 32, 0, 0) }
            root.addView(t)
            root.addView(SeekBar(this).apply {
                this.max = top - min
                progress = prefs.getInt(key, def) - min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) {
                        t.text = "$label: ${p + min}"
                        prefs.edit().putInt(key, p + min).apply()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
        }
        toggle("Ưu tiên Stockfish API", "api")
        slider("Sức mạnh local", "elo", 20, 0, 20)
        root.addView(android.widget.EditText(this).apply {
            hint = "Gemini API key (cho AI cmt / tâm lí)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("key", ""))
            setOnFocusChangeListener { _, _ -> prefs.edit().putString("key", text.toString().trim()).apply() }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) { prefs.edit().putString("key", s.toString().trim()).apply() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        })
        slider("Depth API", "depth", 13, 6, 15)
        slider("Thời gian local (ms)", "ms", 3000, 200, 10000)
        setContentView(android.widget.ScrollView(this).apply { addView(root) })
    }
}
