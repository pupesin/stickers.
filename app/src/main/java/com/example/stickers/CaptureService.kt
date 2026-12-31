package com.example.stickers

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.*
import android.widget.*
import java.io.File
import kotlin.math.abs
import kotlin.concurrent.thread

class Labels(context: Context) : View(context) {
    var rows = listOf<Pair<Int, String>>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.DEFAULT_BOLD
    }
    var screenW = 1
    var screenH = 1

    override fun onDraw(c: Canvas) {
        val at = IntArray(2)
        getLocationOnScreen(at)
        val k = screenH.toFloat() / H
        paint.textSize = 30 * k
        for ((y, text) in rows) {
            val x = 1420f * screenW / W - at[0]
            val cy = y * k - at[1]
            paint.color = Color.BLACK
            c.drawRect(x - paint.measureText(text) - 10, cy - 25 * k, x + 10, cy + 20 * k, paint)
            paint.color = Color.rgb(255, 211, 107)
            c.drawText(text, x, cy + 10 * k, paint)
        }
    }
}

class CaptureService : Service() {
    @Volatile private var mode = "idle"
    @Volatile private var running = true
    private var projection: MediaProjection? = null
    private lateinit var wm: WindowManager
    private lateinit var labels: Labels
    private lateinit var panel: LinearLayout
    private lateinit var status: TextView
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (projection != null || intent == null) return START_NOT_STICKY
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("c", "Захват экрана", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "c")
            .setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("Цены наклеек").build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        wm = getSystemService(WindowManager::class.java)
        val screen = wm.maximumWindowMetrics.bounds
        val sw = screen.width()
        val sh = screen.height()

        projection = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra<Intent>("data")!!)
        projection!!.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stopSelf()
        }, main)
        val images = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 2)
        projection!!.createVirtualDisplay("s", sw, sh, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, images.surface, null, null)

        createOverlay(sw, sh)
        thread { work(images, sw, sh) }
        return START_NOT_STICKY
    }

    private fun params(w: Int, h: Int, extra: Int) = WindowManager.LayoutParams(w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or extra, PixelFormat.TRANSLUCENT)

    private fun createOverlay(sw: Int, sh: Int) {
        labels = Labels(this).apply { screenW = sw; screenH = sh }
        val full = params(sw, sh, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        full.gravity = Gravity.TOP or Gravity.LEFT
        full.alpha = 0.8f // иначе Android не пропустит касания в игру
        full.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        wm.addView(labels, full)

        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.WHITE); setBackgroundColor(Color.BLACK) }
        panel.addView(status)
        for ((title, value) in listOf("Скан" to "scan", "Авто" to "auto",
                "Цены" to "view", "Стоп" to "idle", "Закрыть" to "exit")) {
            panel.addView(Button(this).apply {
                text = title
                setOnClickListener {
                    if (value == "exit") stopSelf() else { mode = value; status.text = title }
                }
            })
        }
        val corner = params(-2, -2, 0)
        corner.gravity = Gravity.BOTTOM or Gravity.LEFT
        wm.addView(panel, corner)
    }

    private fun show(rows: List<Pair<Int, String>>) = main.post { labels.rows = rows; labels.invalidate() }
    private fun say(text: String) = main.post { status.text = text }

    private fun work(images: ImageReader, sw: Int, sh: Int) {
        val file = File(filesDir, "stickers.db")
        val db = load(file)
        var frame: Bitmap? = null
        var prev: IntArray? = null
        var last = "idle"
        var same = 0
        var found = 0
        while (running) {
            Thread.sleep(if (mode == "auto") 800 else 500)
            images.acquireLatestImage()?.use { image ->
                val plane = image.planes[0]
                val raw = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, sh, Bitmap.Config.ARGB_8888)
                raw.copyPixelsFromBuffer(plane.buffer)
                frame = Bitmap.createScaledBitmap(Bitmap.createBitmap(raw, 0, 0, sw, sh), W, H, true)
            }
            val img = frame ?: continue
            val now = mode
            if (now != last) { prev = null; same = 0; last = now; show(emptyList()) }
            try {
                if (now == "view") show(prices(img, db))
                if (now != "scan" && now != "auto") continue
                val small = IntArray(100 * 80) {
                    Color.green(img.getPixel(580 + it % 100 * 17, 140 + it / 100 * 17))
                }
                val old = prev
                prev = small
                if (old != null && small.indices.sumOf { abs(small[it] - old[it]) } < 2 * small.size) {
                    same++
                } else {
                    same = 0
                    found = scanPage(img, db)
                    save(file, db)
                    say("Запомнено: ${db.size}")
                }
                if (now != "auto") continue
                val scroller = ScrollService.instance
                if (scroller == null) say("Включите спец. возможности")
                else if (found == 0) { say("Откройте рынок наклеек"); prev = null }
                else if (same >= 3) { mode = "idle"; say("Готово: ${db.size}") }
                else scroller.swipe(1450f * sw / W, 1300f * sh / H, 750f * sh / H)
                Thread.sleep(800)
            } catch (e: Exception) {
                say("Ошибка: ${e.message}")
            }
        }
    }

    /** Ищет строки по кнопкам КУПИТЬ и считает 4 слота по отдельности */
    private fun prices(img: Bitmap, db: Map<String, Item>): List<Pair<Int, String>> {
        val result = mutableListOf<Pair<Int, String>>()
        var run = 0
        for (y in 430..1380) {
            val c = img.getPixel(2050, y)
            if (abs(Color.red(c) - 135) + abs(Color.green(c) - 153) + abs(Color.blue(c) - 200) < 60) {
                run++
                continue
            }
            if (run > 70) {
                val cy = y - run / 2
                val found = intArrayOf(1490, 1558, 1627, 1695)
                    .mapNotNull { x -> features(img, x - 34, cy - 34, 68, 68) }
                    .map { match(it, db) }
                if (found.isNotEmpty()) {
                    val known = found.filterNotNull()
                    var total = "%.2f".format(known.sum())
                    if (known.size < found.size) total = if (known.isEmpty()) "?" else "минимум $total"
                    val parts = found.joinToString(" + ") { if (it == null) "?" else "%.2f".format(it) }
                    result.add(cy to "$total G ($parts)")
                }
            }
            run = 0
        }
        return result
    }

    override fun onDestroy() {
        running = false
        if (::labels.isInitialized) { wm.removeView(labels); wm.removeView(panel) }
        projection?.stop()
        super.onDestroy()
    }
}
