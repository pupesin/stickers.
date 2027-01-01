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

private class Seen(val sig: IntArray, val sticker: Boolean, val price: Double?)
private class Known(val sig: IntArray, val known: Boolean)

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
    private val cards = ArrayList<Known>()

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

    private fun differ(a: IntArray, b: IntArray) =
        a.indices.sumOf { abs(a[it] - b[it]) } >= 2 * a.size

    private fun work(images: ImageReader, sw: Int, sh: Int) {
        val file = File(filesDir, "stickers.db")
        val db = load(file)
        save(file, db)
        var frame: Bitmap? = null
        var prev: IntArray? = null
        var scanned: IntArray? = null
        var shown = listOf<Pair<Int, String>>()
        var shownMarks = listOf<Mark>()
        var last = "idle"
        var changed = 0L
        var stuck = 0
        var found = 0
        while (running) {
            Thread.sleep(if (mode == "idle") 300L else 30L)
            var fresh = false
            images.acquireLatestImage()?.use { image ->
                val plane = image.planes[0]
                val raw = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, sh, Bitmap.Config.ARGB_8888)
                raw.copyPixelsFromBuffer(plane.buffer)
                frame = Bitmap.createScaledBitmap(Bitmap.createBitmap(raw, 0, 0, sw, sh), W, H, true)
                fresh = true
            }
            val img = frame ?: continue
            val now = mode
            if (now != last) {
                prev = null; scanned = null; stuck = 0; last = now
                shown = emptyList(); shownMarks = emptyList(); cache.clear(); show(shown)
                fresh = true
            }
            try {
                if (now == "view" && fresh) {
                    val rows = prices(img, db)
                    if (rows != shown) { shown = rows; show(rows) }
                }
                if (now != "scan" && now != "auto") continue
                if (fresh) {
                    val marks = track(img)
                    if (marks != shownMarks) { shownMarks = marks; show(emptyList(), marks) }
                    val sample = IntArray(100 * 80) {
                        Color.green(img.getPixel(580 + it % 100 * 17, 140 + it / 100 * 17))
                    }
                    val old = prev
                    if (old == null || differ(old, sample)) changed = SystemClock.uptimeMillis()
                    prev = sample
                }
                val small = prev ?: continue
                if (SystemClock.uptimeMillis() - changed < 450) continue

                // экран остановился
                val done = scanned
                val isNewScreen = done == null || differ(done, small)
                if (isNewScreen) {
                    val result = scanPage(img, db)
                    found = result.found
                    remember(img, result.marks)
                    scanned = small
                    save(file, db)
                    say("Новых: ${result.added}, всего: ${db.size}")
                    shownMarks = track(img)
                    show(emptyList(), shownMarks)
                }

                if (now != "auto") continue
                stuck = if (isNewScreen) 0 else stuck + 1
                val scroller = ScrollService.instance
                if (scroller == null) say("Включите спец. возможности")
                else if (found == 0) { say("Откройте рынок наклеек"); scanned = null }
                else if (stuck >= 3) { mode = "idle"; say("Готово: ${db.size}") }
                else scroller.swipe(1450f * sw / W, 1300f * sh / H, 750f * sh / H)
                Thread.sleep(1200)
                changed = SystemClock.uptimeMillis()
            } catch (e: Exception) {
                say("Ошибка: ${e.message}")
            }
        }
    }

    /** Находит по жёлтым ценам, где сейчас стоят ряды карточек */
    private fun priceRows(img: Bitmap, col: Int): List<Int> {
        val w = 110
        val top = 140
        val h = H - top
        val p = IntArray(w * h)
        img.getPixels(p, 0, w, col + 300, top, w, h)
        val rows = mutableListOf<Int>()
        var run = 0
        for (y in 0 until h) {
            var gold = 0
            for (x in 0 until w step 3) {
                val c = p[y * w + x]
                val r = Color.red(c)
                val g = Color.green(c)
                if (r > 160 && g > 120 && r - Color.blue(c) > 50 && r >= g && r - g < 80) gold++
            }
            if (gold >= 2) run++
            else {
                if (run in 17..40) rows.add(top + y - run / 2)
                run = 0
            }
        }
        return rows
    }

    /** Отпечаток картинки карточки: средние цвета клеток 15x15 */
    private fun cardSignature(img: Bitmap, col: Int, y: Int): IntArray? {
        if (y - 265 < 130) return null
        val p = IntArray(240 * 150)
        img.getPixels(p, 0, 240, col + 90, y - 265, 240, 150)
        val out = IntArray(16 * 10 * 3)
        for (py in 0 until 150 step 3) for (px in 0 until 240 step 3) {
            val c = p[py * 240 + px]
            val i = (py / 15 * 16 + px / 15) * 3
            out[i] += Color.red(c)
            out[i + 1] += Color.green(c)
            out[i + 2] += Color.blue(c)
        }
        for (i in out.indices) out[i] /= 25
        return out
    }

    private fun same(a: IntArray, b: IntArray) = a.indices.sumOf { abs(a[it] - b[it]) } < 10 * a.size

    private fun remember(img: Bitmap, marks: List<Mark>) {
        for (m in marks) {
            val y = priceRows(img, m.x).firstOrNull { abs(it - m.y) < 30 } ?: continue
            val sig = cardSignature(img, m.x, y) ?: continue
            cards.removeAll { same(it.sig, sig) }
            cards.add(Known(sig, m.known))
        }
    }

    /** Ставит значки на те карточки, которые уже сканировались */
    private fun track(img: Bitmap): List<Mark> {
        val result = mutableListOf<Mark>()
        for (col in COLS) for (y in priceRows(img, col)) {
            val sig = cardSignature(img, col, y) ?: continue
            val card = cards.firstOrNull { same(it.sig, sig) } ?: continue
            result.add(Mark(col + 230, y, card.known))
        }
        return result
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
