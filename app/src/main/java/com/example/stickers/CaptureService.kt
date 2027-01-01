
package com.example.stickers

import android.app.*
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.TypedValue
import android.provider.MediaStore
import android.view.*
import android.widget.*
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.concurrent.thread

class Labels(context: Context) : View(context) {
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
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 50 * k
        for (m in marks) {
            paint.color = if (m.known) Color.rgb(70, 230, 90) else Color.rgb(255, 60, 60)
            c.drawText(if (m.known) "✓" else "✗",
                m.x.toFloat() * screenW / W - at[0], (m.y + 18) * k - at[1], paint)
        }
    }
}

private class Seen(val sig: IntArray, val feat: Feat?, val price: Guess?)

private class Row(val cy: Int, val text: String, val slots: List<Seen>)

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
    private val chips = ArrayList<TextView>()
    private val lessons = CopyOnWriteArrayList<Lesson>()
    @Volatile private var db: MutableMap<String, Item> = LinkedHashMap()
    private var picker: Picker? = null
    @Volatile private var picking = false
    private var screenW = 1
    private var screenH = 1
    private val buttons = HashMap<String, TextView>()
    @Volatile private var exportWanted = false
    private val IDLE = Color.rgb(58, 55, 88)
    private val ACTIVE = Color.rgb(112, 92, 210)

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
        screenW = sw
        screenH = sh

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

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Color.rgb(24, 22, 40), 16)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(this).apply {
            text = "Цены наклеек  ▾"
            setTextColor(Color.rgb(255, 211, 107))
            typeface = Typeface.DEFAULT_BOLD
            textSize = 13f
            setPadding(dp(4), dp(2), dp(4), dp(4))
            setOnClickListener {
                val hide = body.visibility == View.VISIBLE
                body.visibility = if (hide) View.GONE else View.VISIBLE
                text = if (hide) "Цены  ▸" else "Цены наклеек  ▾"
            }
        }
        panel.addView(title)
        panel.addView(body)
        status = TextView(this).apply {
            setTextColor(Color.rgb(220, 220, 235)); textSize = 12f
            setPadding(dp(4), 0, dp(4), dp(4))
        }
        body.addView(status, LinearLayout.LayoutParams(dp(184), -2))

        val actions = listOf(listOf("Скан" to "scan", "Авто" to "auto"),
            listOf("Цены" to "view", "Стоп" to "idle"),
            listOf("Сохранить базу" to "export", "Закрыть" to "exit"))
        for (pair in actions) {
            val line = LinearLayout(this)
            for ((name, value) in pair) {
                val button = TextView(this).apply {
                    text = name
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    textSize = if (value == "export") 11f else 14f
                    background = round(IDLE, 10)
                    setOnClickListener {
                        when (value) {
                            "exit" -> stopSelf()
                            "export" -> { exportWanted = true; say("Сохраняю базу...") }
                            else -> { say(name); select(value) }
                        }
                    }
                }
                buttons[value] = button
                line.addView(button, LinearLayout.LayoutParams(dp(89), dp(40)).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            body.addView(line)
        }
        val corner = params(-2, -2, 0)
        corner.gravity = Gravity.BOTTOM or Gravity.LEFT
        corner.x = dp(6)
        corner.y = dp(6)
        wm.addView(panel, corner)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun round(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    /** Меняет режим и подсвечивает его кнопку */
    private fun select(value: String) {
        mode = value
        main.post {
            for ((key, button) in buttons) {
                button.background = round(if (key == value && value != "idle") ACTIVE else IDLE, 10)
            }
        }
    }

    private fun exportBase(db: Map<String, Item>) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "stickers-base-${System.currentTimeMillis() / 1000}.zip")
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw java.io.IOException("нет доступа к Загрузкам")
        export(contentResolver.openOutputStream(uri)!!, db, lessons)
        say("База (${db.size}) сохранена\nв папку Загрузки")
    }

    private fun show(rows: List<Row>, marks: List<Mark> = emptyList()) = main.post {
        labels.marks = marks
        labels.invalidate()
        while (chips.size > rows.size) wm.removeView(chips.removeAt(chips.size - 1))
        rows.forEachIndexed { i, row -> chip(i, row) }
    }

    /** Цена строки: отдельное маленькое окно, нажатие открывает выбор наклейки */
    private fun chip(i: Int, row: Row) {
        val k = screenH.toFloat() / H
        val height = (60 * k).toInt()
        val p = params(-2, height, WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        p.gravity = Gravity.TOP or Gravity.RIGHT
        p.x = screenW - 1430 * screenW / W
        p.y = (row.cy * k).toInt() - height / 2
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        val old = chips.getOrNull(i)
        val view = old ?: TextView(this).apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = round(Color.rgb(22, 20, 36), 8)
        }
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, 32 * k)
        view.setPadding((18 * k).toInt(), 0, (18 * k).toInt(), 0)
        view.setTextColor(if (row.text == "?") Color.LTGRAY else Color.rgb(255, 211, 107))
        view.text = row.text
        view.setOnClickListener { openPicker(row) }
        if (old == null) { chips.add(view); wm.addView(view, p) } else wm.updateViewLayout(view, p)
    }

    private fun openPicker(row: Row) {
        if (picker != null) return
        picking = true
        show(emptyList())
        val icons = row.slots.mapNotNull { it.feat }
        val view = Picker(this, db, icons, row.slots.map { it.price?.name }.toMutableList(),
            ::learn, { recall(it, lessons) }, ::closePicker)
        // это окно берёт фокус, чтобы работала клавиатура
        val p = WindowManager.LayoutParams(-1, -1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT)
        picker = view
        wm.addView(view, p)
    }

    private fun closePicker() {
        picker?.let { wm.removeView(it) }
        picker = null
        picking = false
    }

    /** name = null: забыть, что говорили про этот значок */
    private fun learn(feat: Feat, name: String?) {
        val lesson = Lesson(name ?: "", feat.pix)
        lessons.removeAll { sameIcon(it, lesson) }
        if (name != null) lessons.add(lesson)
        try {
            saveLessons(File(filesDir, "lessons.db"), lessons)
        } catch (e: Exception) {
            say("ОШИБКА: ${e.message}")
        }
    }

    private fun say(text: String) = main.post { status.text = text }

    /** Быстрая проба экрана там, где нет наших меток цен */
    private fun sample(img: Bitmap, sw: Int, sh: Int, view: Boolean): IntArray {
        val x0 = if (view) 1440 else 580
        val y0 = if (view) 440 else 140
        val nx = ((if (view) 2300 else 2330) - x0) / 12
        val ny = ((if (view) 1370 else 1500) - y0) / 8
        return IntArray(nx * ny) {
            val x = (x0 + it % nx * 12) * sw / W
            val y = (y0 + it / nx * 8) * sh / H
            Color.green(img.getPixel(x, y))
        }
    }

    private fun moved(a: IntArray, b: IntArray) =
        a.size != b.size || a.indices.count { abs(a[it] - b[it]) > 30 } > a.size * 15 / 1000

    private fun seconds(from: Long) = "%.1f с".format((SystemClock.uptimeMillis() - from) / 1000.0)

    private fun describe(e: Throwable) = "ОШИБКА ${e.javaClass.simpleName}: ${e.message}" +
        (e.stackTrace.firstOrNull { it.className.startsWith("com.example") }
            ?.let { "\n${it.fileName}:${it.lineNumber}" } ?: "")

    private fun work(images: ImageReader, sw: Int, sh: Int) {
        val file = File(filesDir, "stickers2.db")
        try {
            db = load(file)
            lessons.addAll(loadLessons(File(filesDir, "lessons.db")))
            say("База: ${db.size}")
        } catch (e: Throwable) {
            say("База не читается\n${describe(e)}")
        }
        var raw: Bitmap? = null
        var ref: IntArray? = null
        var scanned: IntArray? = null
        var marks = listOf<Mark>()
        var last = "idle"
        var changed = 0L
        var reported = 0L
        var moves = 0
        var done = false
        var visible = false
        var stuck = 0
        var found = 0

        /** Берёт свежий кадр и замечает, что экран сдвинулся */
        fun poll() {
            if (picking) return
            images.acquireLatestImage()?.use { image ->
                val plane = image.planes[0]
                val bitmap = raw ?: Bitmap.createBitmap(plane.rowStride / plane.pixelStride, sh,
                    Bitmap.Config.ARGB_8888).also { raw = it }
                bitmap.copyPixelsFromBuffer(plane.buffer)
                val current = sample(bitmap, sw, sh, mode == "view")
                val old = ref
                if (old == null || moved(old, current)) {
                    ref = current
                    changed = SystemClock.uptimeMillis()
                    done = false
                    moves++
                    if (visible) { show(emptyList()); visible = false }
                }
            }
        }

        var paused = false
        while (running) {
            if (picking) {
                // пока открыт выбор, кадры выбрасываем
                images.acquireLatestImage()?.close()
                paused = true
                Thread.sleep(50)
                continue
            }
            if (paused) { paused = false; last = "" }
            val now = mode
            Thread.sleep(if (now == "idle") 200L else 15L)
            try {
                if (exportWanted) { exportWanted = false; exportBase(db) }
                if (now != last) {
                    // берём последний кадр сразу: на неподвижном экране новых кадров не будет
                    ref = raw?.let { sample(it, sw, sh, now == "view") }
                    changed = SystemClock.uptimeMillis()
                    scanned = null; done = false; stuck = 0; last = now; moves = 0
                    cache.clear(); show(emptyList()); visible = false
                }
                poll()
                if (now == "idle" || done) continue
                val time = SystemClock.uptimeMillis()
                val source = raw
                val current = ref
                if (source == null || current == null) {
                    if (time - reported > 1000) { say("Нет кадров с экрана"); reported = time }
                    continue
                }
                if (time - changed < 200) {
                    if (time - reported > 1000) {
                        say("Жду остановки экрана\nсдвигов: $moves\nБаза: ${db.size}")
                        reported = time
                    }
                    continue
                }
                // экран остановился
                done = true
                val img = Bitmap.createScaledBitmap(Bitmap.createBitmap(source, 0, 0, sw, sh), W, H, true)
                if (now == "view") {
                    val start = moves
                    visible = true
                    prices(img, db) { poll(); running && !picking && mode == now && moves == start }
                    continue
                }
                val before = scanned
                val isNew = before == null || moved(before, current)
                if (isNew) {
                    say("Читаю рынок...\nБаза: ${db.size}")
                    val result = scanPage(img, db)
                    val readTime = seconds(time)
                    val saveStart = SystemClock.uptimeMillis()
                    found = result.found
                    marks = result.marks
                    scanned = current
                    save(file, db)
                    say("Новых: ${result.added} из ${result.found}\nВ базе: ${db.size}\n" +
                        "Чтение $readTime, запись ${seconds(saveStart)}")
                }
                show(emptyList(), marks)
                visible = true

                if (now != "auto") continue
                stuck = if (isNew) 0 else stuck + 1
                val scroller = ScrollService.instance
                if (scroller == null) say("Включите спец. возможности")
                else if (found == 0) say("Откройте рынок наклеек")
                else if (stuck >= 3) { select("idle"); say("Готово\nВ базе: ${db.size}") }
                else {
                    show(emptyList()); visible = false
                    scroller.swipe(1450f * sw / W, 1300f * sh / H, 750f * sh / H)
                    Thread.sleep(1300)
                    done = false
                    changed = SystemClock.uptimeMillis()
                }
            } catch (e: Throwable) {
                say("${describe(e)}\nБаза: ${db.size}")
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
        val result = Seen(sig, feat, feat?.let { match(it, db, lessons) })
        if (cache.size >= 300) cache.removeAt(0)
        cache.add(result)
        return result
    }

    private fun money(v: Double) = "%.2f".format(v)

    /** Ищет строки по кнопкам КУПИТЬ и считает 4 слота по отдельности */
    private fun prices(img: Bitmap, db: Map<String, Item>, alive: () -> Boolean) {
        val time = SystemClock.uptimeMillis()
        val centers = mutableListOf<Int>()
        var run = 0
        for (y in 430..1380) {
            val c = img.getPixel(2050, y)
            if (abs(Color.red(c) - 135) + abs(Color.green(c) - 153) + abs(Color.blue(c) - 200) < 60) {
                run++
                continue
            }
            if (run > 66) centers.add(y - run / 2)
            run = 0
        }

        val result = mutableListOf<Row>()
        var stickers = 0
        var recognized = 0
        fun report(title: String) {
            say("$title · ${seconds(time)}\nУзнано $recognized из $stickers\nВ базе: ${db.size}")
        }

        for ((row, cy) in centers.withIndex()) {
            val found = mutableListOf<Seen>()
            for (x in listOf(1490, 1558, 1627, 1695)) {
                report("Считаю строку ${row + 1}")
                if (!alive()) return report("Прервано: экран изменился")
                val seen = slot(img, x, cy, db)
                if (seen.feat == null) continue
                stickers++
                if (seen.price != null) recognized++
                found.add(seen)
            }
            if (found.isEmpty()) continue
            val known = found.mapNotNull { it.price }
            var total = money(known.sumOf { it.price })
            if (known.isEmpty()) total = "?"
            else total = if (known.size < found.size) "$total G + ?" else "$total G"
            result.add(Row(cy, total, found))
            // показываем сразу, не дожидаясь остальных строк
            if (!alive()) return report("Прервано: экран изменился")
            show(result.toList())
        }
        report("Готово")
        if (result.isNotEmpty()) say("Готово · ${seconds(time)}\nУзнано $recognized из $stickers\nНажмите на цену,\nчтобы исправить")
    }

    override fun onDestroy() {
        running = false
        if (::labels.isInitialized) {
            chips.forEach { wm.removeView(it) }
            chips.clear()
            closePicker()
            wm.removeView(labels)
            wm.removeView(panel)
        }
        projection?.stop()
        super.onDestroy()
    }
}
