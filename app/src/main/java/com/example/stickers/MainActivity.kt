package com.example.stickers

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun button(title: String, action: () -> Unit) = box.addView(Button(this).apply {
            text = title
            setOnClickListener { action() }
        })
        button("1. Разрешить поверх других окон") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        button("2. Спец. возможности (для автопрокрутки)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        button("3. Запустить (выберите «Весь экран»)") {
            if (Settings.canDrawOverlays(this)) {
                val manager = getSystemService(MediaProjectionManager::class.java)
                startActivityForResult(manager.createScreenCaptureIntent(), 1)
            }
        }
        setContentView(box)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK || data == null) return
        startForegroundService(Intent(this, CaptureService::class.java)
            .putExtra("code", resultCode).putExtra("data", data))
        moveTaskToBack(true)
    }
}
