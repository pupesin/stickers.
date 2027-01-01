package com.example.stickers

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        box.addView(TextView(this).apply {
            text = "Цены наклеек"
            textSize = 28f
            setTextColor(Color.rgb(255, 211, 107))
            setPadding(0, 0, 0, dp(16))
        })
        fun button(title: String, color: Int, action: () -> Unit) = box.addView(TextView(this).apply {
            text = title
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(color); cornerRadius = dp(14).toFloat() }
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(dp(420), dp(56)).apply { bottomMargin = dp(12) })
        val gray = Color.rgb(58, 55, 88)

        button("1. Разрешить поверх других окон", gray) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        button("2. Спец. возможности (для автопрокрутки)", gray) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        button("3. Запустить («Весь экран»)", Color.rgb(112, 92, 210)) {
            if (Settings.canDrawOverlays(this)) {
                val manager = getSystemService(MediaProjectionManager::class.java)
                startActivityForResult(manager.createScreenCaptureIntent(), 1)
            } else toast("Сначала нажмите кнопку 1")
        }
        button("Загрузить базу из файла", gray) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip"), 2)
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(20, 18, 34))
            isFillViewport = true
            addView(box)
        })
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == 2) {
            val uri = data.data ?: return
            // работающий захват держит старую базу в памяти, поэтому останавливаем его
            stopService(Intent(this, CaptureService::class.java))
            toast("Загружаю базу...")
            thread {
                val message = try {
                    val (db, lessons) = restore(contentResolver.openInputStream(uri)!!)
                    save(File(filesDir, "stickers2.db"), db)
                    if (lessons.isNotEmpty()) saveLessons(File(filesDir, "lessons.db"), lessons)
                    "Загружено наклеек: ${db.size}"
                } catch (e: Throwable) {
                    "Не получилось: ${e.message}"
                }
                runOnUiThread { toast(message) }
            }
            return
        }
        startForegroundService(Intent(this, CaptureService::class.java)
            .putExtra("code", resultCode).putExtra("data", data))
        moveTaskToBack(true)
    }
}
