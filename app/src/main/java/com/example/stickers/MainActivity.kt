package com.example.stickers

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        fun add(view: View, top: Int) = page.addView(view,
            LinearLayout.LayoutParams(dp(520), -2).apply { topMargin = dp(top) })

        add(label("Цены наклеек", 34f).apply { gravity = Gravity.START }, 0)

        fun group(header: String, vararg rows: Pair<String, () -> Unit>) {
            add(label(header, 13f, Ios.GRAY).apply { gravity = Gravity.START; setPadding(dp(16), 0, 0, 0) }, 22)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = round(Color.rgb(28, 28, 30), 14)
            }
            rows.forEachIndexed { i, (title, action) ->
                if (i > 0) card.addView(View(this).apply { setBackgroundColor(Ios.CONTROL) },
                    LinearLayout.LayoutParams(-1, 1).apply { leftMargin = dp(16) })
                val line = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), 0, dp(16), 0)
                    setOnClickListener { action() }
                }
                line.addView(label(title, 17f).apply { gravity = Gravity.START },
                    LinearLayout.LayoutParams(0, -2, 1f))
                line.addView(label("›", 22f, Ios.GRAY))
                card.addView(line, LinearLayout.LayoutParams(-1, dp(52)))
            }
            add(card, 6)
        }

        group("РАЗРЕШЕНИЯ",
            "Поверх других окон" to {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            },
            "Специальные возможности (автопрокрутка)" to {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            })
        group("БАЗА",
            "Загрузить базу из файла" to {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip"), 2)
            })
        add(label("Запустить", 17f).apply {
            background = round(Ios.BLUE, 14)
            setPadding(0, dp(15), 0, dp(15))
            setOnClickListener {
                if (Settings.canDrawOverlays(this@MainActivity)) {
                    val manager = getSystemService(MediaProjectionManager::class.java)
                    startActivityForResult(manager.createScreenCaptureIntent(), 1)
                } else toast("Сначала разрешите показ поверх других окон")
            }
        }, 28)
        add(label("В окне Android выберите «Весь экран»", 13f, Ios.GRAY), 8)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFillViewport = true
            addView(page)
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
