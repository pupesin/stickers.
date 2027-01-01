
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
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.concurrent.thread

class Labels(context: Context) : View(context) {
    var rows = listOf<Pair<Int, String>>()
    var marks = listOf<Mark>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
    }
    var screenW = 1
    var screenH = 1

    override fun onDraw(c: Canvas) {
        val at = IntArray(2)
        getLocationOnScreen(at)
        val k = screenH.toFloat() / H
        paint.textAlign = Paint.Align.RIGHT
        paint.textSize = 30 * k
        for ((y, text) in rows) {
            val x = 1420f * screenW / W - at[0]
            val cy = y * k - at[1]
            paint.color = Color.BLACK
            c.drawRect(x - paint.measureText(text) - 10, cy - 25 * k, x + 10, cy + 20 * k, paint)
            paint.color = Color.rgb(255, 211, 107)
            c.drawText(text, x, cy + 10 * k, paint)
        }
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 50 * k
        for (m in marks) {
            paint.color = if (m.known) Color.rgb(70, 230, 90) else Color.rgb(255, 60, 60)
            c.drawText(if (m.known) "✓" else "✗",
                m.x.toFloat() * screenW / W - at[0], (m.y + 18) * k - at[1], paint)
        }
    }
}

private class Seen(val sig: IntArray, val sticker: Boolean, val price: Guess?)

class CaptureService : Service() {
    @Volatile private var mode = "idle"
    @Volatile private var running = true
    private var projection: MediaProjection? = null
    private lateinit var wm: WindowManager
    private lateinit var labels: Labels
    private lateinit var panel: LinearLayout
    private lateinit var status: TextView
    private val main = Handler(Looper.getMainLooper())
    private val cache = ArrayList<Seen>()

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

    private fun show(rows: List<Pair<Int, String>>, marks: List<Mark> = emptyList()) = main.post {
        labels.rows = rows
        labels.marks = marks
        labels.invalidate()
    }

    private fun say(text: String) = main.post { status.text = text }

    /** Быстрая проба экрана там, где нет наших меток цен */
    private fun sample(buf: ByteBuffer, row: Int, step: Int, sw: Int, sh: Int, view: Boolean): IntArray {
        val x0 = if (view) 1440 else 580
        val y0 = if (view) 440 else 140
        val nx = ((if (view) 2300 else 2330) - x0) / 12
        val ny = ((if (view) 1370 else 1500) - y0) / 8
        return IntArray(nx * ny) {
            val x = (x0 + it % nx * 12) * sw / W
            val y = (y0 + it / nx * 8) * sh / H
            buf.get(y * row + x * step + 1).toInt() and 255
        }
    }

    private fun moved(a: IntArray, b: IntArray) =
        a.size != b.size || a.indices.count { abs(a[it] - b[it]) > 30 } > a.size * 15 / 1000

    private fun work(images: ImageReader, sw: Int, sh: Int) {
        val file = File(filesDir, "stickers2.db")
        val db = load(file)
        var raw: Bitmap? = null
        var ref: IntArray? = null
        var scanned: IntArray? = null
        var marks = listOf<Mark>()
        var last = "idle"
        var changed = 0L
        var done = false
        var visible = false
        var stuck = 0
        var found = 0
        while (running) {
            val now = mode
            Thread.sleep(if (now == "idle") 200L else 15L)
            if (now != last) {
                ref = null; scanned = null; done = false; stuck = 0; last = now
                cache.clear(); show(emptyList()); visible = false
            }
            try {
                images.acquireLatestImage()?.use { image ->
                    val plane = image.planes[0]
                    val buf = plane.buffer
                    val current = sample(buf, plane.rowStride, plane.pixelStride, sw, sh, now == "view")
                    val old = ref
                    if (old == null || moved(old, current)) {
                        ref = current
                        changed = SystemClock.uptimeMillis()
                        done = false
                        if (visible) { show(emptyList()); visible = false }
                    }
                    val bitmap = raw ?: Bitmap.createBitmap(plane.rowStride / plane.pixelStride, sh,
                        Bitmap.Config.ARGB_8888).also { raw = it }
                    bitmap.copyPixelsFromBuffer(buf)
                }
                if (now == "idle" || done || SystemClock.uptimeMillis() - changed < 200) continue
                val source = raw ?: continue
                val current = ref ?: continue
                // экран остановился
                done = true
                val img = Bitmap.createScaledBitmap(Bitmap.createBitmap(source, 0, 0, sw, sh), W, H, true)
                if (now == "view") {
                    show(prices(img, db))
                    visible = true
                    continue
                }
                val before = scanned
                val isNew = before == null || moved(before, current)
                if (isNew) {
                    val result = scanPage(img, db)
                    found = result.found
                    marks = result.marks
                    scanned = current
                    save(file, db)
                    say("Новых: ${result.added}, всего: ${db.size}")
                }
                show(emptyList(), marks)
                visible = true

                if (now != "auto") continue
                stuck = if (isNew) 0 else stuck + 1
                Thread.sleep(300)
                val scroller = ScrollService.instance
                if (scroller == null) say("Включите спец. возможности")
                else if (found == 0) say("Откройте рынок наклеек")
                else if (stuck >= 3) { mode = "idle"; say("Готово: ${db.size}") }
                else {
                    show(emptyList()); visible = false
                    scroller.swipe(1450f * sw / W, 1300f * sh / H, 750f * sh / H)
                    Thread.sleep(1300)
                    done = false
                    changed = SystemClock.uptimeMillis()
                }
            } catch (e: Exception) {
                say("Ошибка: ${e.message}")
            }
        }
    }

    private fun signature(img: Bitmap, x: Int, cy: Int): IntArray {
        val crop = Bitmap.createBitmap(img, x - 34, cy - 34, 68, 68)
        val out = IntArray(144)
        Bitmap.createScaledBitmap(crop, 12, 12, true).getPixels(out, 0, 12, 0, 0, 12, 12)
        return out
    }

    /** Берёт слот из памяти, если такую картинку уже распознавали */
    private fun slot(img: Bitmap, x: Int, cy: Int, db: Map<String, Item>): Seen {
        val sig = signature(img, x, cy)
        val old = cache.firstOrNull { seen ->
            var sum = 0
            for (i in sig.indices) {
                val a = sig[i]
                val b = seen.sig[i]
                sum += abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) +
                    abs(Color.blue(a) - Color.blue(b))
            }
            sum < 6 * 3 * sig.size
        }
        if (old != null) return old
        val feat = features(img, x - 34, cy - 34, 68, 68)
        val result = Seen(sig, feat != null, feat?.let { match(it, db) })
        if (cache.size >= 300) cache.removeAt(0)
        cache.add(result)
        return result
    }

    private fun money(v: Double) = "%.2f".format(v)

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
            if (run > 66) {
                val cy = y - run / 2
                val found = listOf(1490, 1558, 1627, 1695)
                    .map { x -> slot(img, x, cy, db) }
                    .filter { it.sticker }
                    .map { it.price }
                if (found.isNotEmpty()) {
                    val known = found.filterNotNull()
                    var total = money(known.sumOf { it.min })
                    if (known.isEmpty()) total = "?"
                    else if (known.size < found.size || known.any { it.max > it.min }) total = "от $total"
                    val parts = found.joinToString(" + ") {
                        if (it == null) "?"
                        else if (it.max > it.min) "${money(it.min)}…${money(it.max)}"
                        else money(it.min)
                    }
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
