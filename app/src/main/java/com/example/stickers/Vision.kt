package com.example.stickers

import android.graphics.*
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.*
import java.nio.ByteBuffer
import java.util.stream.Collectors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

const val W = 2349
const val H = 1568
private val COLS = intArrayOf(582, 1019, 1455, 1892)
private val SCALES = floatArrayOf(0.245f, 0.255f, 0.265f, 0.275f, 0.285f)
private const val MAGIC = -3

/** Рынок: pix с прозрачным фоном (0). Лот: кусок экрана и маска fg */
class Feat(val w: Int, val h: Int, val pix: IntArray, val fg: BooleanArray?) {
    internal val variants = arrayOfNulls<Variant>(5)
}
internal class Variant(val w: Int, val h: Int, val pix: IntArray, val near: BooleanArray)

class Item(val price: Double, val feat: Feat)
class Mark(val x: Int, val y: Int, val known: Boolean)
class Scan(val found: Int, val added: Int, val updated: Int, val marks: List<Mark>)
class Guess(val price: Double, val name: String)

private fun diff(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) +
    abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))

private fun isShadow(c: Int, bg: Int): Boolean {
    val k = (Color.red(c) + Color.green(c) + Color.blue(c)).toFloat() /
        maxOf(1, Color.red(bg) + Color.green(bg) + Color.blue(bg))
    if (k < 0.5f || k > 0.97f) return false
    return abs(Color.red(c) - Color.red(bg) * k) + abs(Color.green(c) - Color.green(bg) * k) +
        abs(Color.blue(c) - Color.blue(bg) * k) < 20
}

fun features(src: Bitmap, left: Int, top: Int, w: Int, h: Int): Feat? {
    val p = IntArray(w * h)
    src.getPixels(p, 0, w, left, top, w, h)
    val border = p.indices.filter { it < w || it >= w * (h - 1) || it % w == 0 || it % w == w - 1 }
    fun median(f: (Int) -> Int) = border.map { f(p[it]) }.sorted()[border.size / 2]
    val bg = Color.rgb(median { Color.red(it) }, median { Color.green(it) }, median { Color.blue(it) })

    if (w <= 100) {
        val fg = BooleanArray(w * h) { diff(p[it], bg) > 60 }
        return if (fg.count { it } < 150) null else Feat(w, h, p, fg)
    }

    val fg = BooleanArray(w * h) { diff(p[it], bg) > 50 && !isShadow(p[it], bg) }
    val seen = BooleanArray(w * h)
    fun flood(start: Int, value: (Int) -> Boolean): List<Int> {
        if (seen[start] || !value(start)) return emptyList()
        val list = mutableListOf(start)
        seen[start] = true
        var n = 0
        while (n < list.size) {
            val i = list[n++]
            for (j in intArrayOf(i - 1, i + 1, i - w, i + w)) {
                if (j < 0 || j >= w * h || abs(j % w - i % w) > 1) continue
                if (!seen[j] && value(j)) { seen[j] = true; list.add(j) }
            }
        }
        return list
    }
    border.forEach { i -> flood(i) { !fg[it] } }
    val inside = BooleanArray(w * h) { !seen[it] }
    seen.fill(false)

    val keep = BooleanArray(w * h)
    var x1 = w; var y1 = h; var x2 = -1; var y2 = -1
    for (i in p.indices) {
        val part = flood(i) { inside[it] }
        if (part.size < 60) continue
        for (j in part) {
            keep[j] = true
            x1 = minOf(x1, j % w); x2 = maxOf(x2, j % w)
            y1 = minOf(y1, j / w); y2 = maxOf(y2, j / w)
        }
    }
    val bw = x2 - x1 + 1
    val bh = y2 - y1 + 1
    if (bw < 20 || bh < 15) return null
    val out = IntArray(bw * bh) {
        val i = (y1 + it / bw) * w + x1 + it % bw
        if (keep[i]) p[i] or (0xFF shl 24) else 0
    }
    return Feat(bw, bh, out, null)
}

/** Уменьшенная копия картинки из рынка до размера значка в лоте */
private fun variant(t: Feat, s: Int): Variant {
    t.variants[s]?.let { return it }
    val k = SCALES[s]
    val w = maxOf(1, (t.w * k).roundToInt())
    val h = maxOf(1, (t.h * k).roundToInt())
    val pix = IntArray(w * h) { i ->
        val xa = i % w * t.w / w
        val xb = maxOf(xa + 1, (i % w + 1) * t.w / w)
        val ya = i / w * t.h / h
        val yb = maxOf(ya + 1, (i / w + 1) * t.h / h)
        var r = 0; var g = 0; var b = 0; var n = 0
        for (y in ya until yb) for (x in xa until xb) {
            val c = t.pix[y * t.w + x]
            if (c != 0) { r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++ }
        }
        if (n * 2 >= (xb - xa) * (yb - ya)) Color.rgb(r / n, g / n, b / n) else 0
    }
    val nw = w + 6
    val near = BooleanArray(nw * (h + 6))
    for (y in 0 until h) for (x in 0 until w) {
        if (pix[y * w + x] == 0) continue
        for (dy in 0..6) for (dx in 0..6) near[(y + dy) * nw + x + dx] = true
    }
    return Variant(w, h, pix, near).also { t.variants[s] = it }
}

/** Чем меньше число, тем больше похоже */
private fun cost(f: Feat, v: Variant, ox: Int, oy: Int, step: Int): Double {
    var sum = 0; var n = 0; var bad = 0
    var y = 0
    while (y < f.h) {
        var x = 0
        while (x < f.w) {
            val tx = x - ox
            val ty = y - oy
            val c = if (tx >= 0 && tx < v.w && ty >= 0 && ty < v.h) v.pix[ty * v.w + tx] else 0
            if (c != 0) {
                sum += diff(c, f.pix[y * f.w + x]); n++
            } else if (f.fg!![y * f.w + x]) {
                val near = tx >= -3 && tx < v.w + 3 && ty >= -3 && ty < v.h + 3 &&
                    v.near[(ty + 3) * (v.w + 6) + tx + 3]
                if (!near) bad++
            }
            x += step
        }
        y += step
    }
    return if (n < 50) 1e9 else sum / (3.0 * n) + 60.0 * bad / n
}

private class Rough(val cost: Double, val name: String, val item: Item, val dx: Int, val dy: Int)

/** Названия из базы, от самого похожего на значок */
/**
 * Где в списке лотов стоят строки. Ищем жёлтую цену справа: она есть и там,
 * где вместо «Купить» стоит «Отмена» или лот уже продан
 */
fun priceRows(img: Bitmap): List<Int> {
    val hsv = FloatArray(3)
    val line = IntArray(160)
    val rows = mutableListOf<Int>()
    var first = -1
    var last = -1
    for (y in 440..1375) {
        img.getPixels(line, 0, 160, 1840, y, 160, 1)
        val gold = line.count {
            Color.colorToHSV(it, hsv)
            hsv[0] in 20f..60f && hsv[1] in 0.2f..0.8f && hsv[2] > 0.5f
        }
        if (gold >= 3) {
            if (first < 0) first = y
            last = y
        } else if (first >= 0 && y - last > 3) {
            if (last - first in 16..40) rows.add((first + last) / 2)
            first = -1
        }
    }
    return rows
}

fun rank(f: Feat, db: Map<String, Item>): List<Pair<String, Double>> {
    // считаем на всех ядрах процессора
    val rough = db.entries.map { it.key to it.value }.parallelStream().map { (name, item) ->
        var best = Rough(1e9, name, item, 0, 0)
        for (s in intArrayOf(1, 3)) {
            val v = variant(item.feat, s)
            for (dy in -8..8 step 4) for (dx in -8..8 step 4) {
                val c = cost(f, v, (f.w - v.w) / 2 + dx, (f.h - v.h) / 2 + dy, 2)
                if (c < best.cost) best = Rough(c, name, item, dx, dy)
            }
        }
        best
    }.collect(Collectors.toList()).sortedBy { it.cost }.take(30)

    val fine = rough.parallelStream().map { r ->
        var best = 1e9
        for (s in SCALES.indices) {
            val v = variant(r.item.feat, s)
            for (dy in r.dy - 3..r.dy + 3) for (dx in r.dx - 3..r.dx + 3) {
                best = minOf(best, cost(f, v, (f.w - v.w) / 2 + dx, (f.h - v.h) / 2 + dy, 1))
            }
        }
        r.name to best
    }.collect(Collectors.toList()).sortedBy { it.second }
    return fine
}

fun match(f: Feat, db: Map<String, Item>, lessons: List<Lesson>): Guess? {
    // сначала то, что пользователь подписал сам
    recall(f, lessons)?.let { name -> priceOf(name, db)?.let { return Guess(it, name) } }
    val fine = rank(f, db)
    val top = fine.firstOrNull() ?: return null
    if (top.second > 45) return null
    val price = db.getValue(top.first).price
    val unsure = fine.any { it.second <= top.second + 3 && abs(db.getValue(it.first).price - price) > price * 0.05 }
    return if (unsure) null else Guess(price, top.first)
}

private fun norm(name: String) = name
    .replace(Regex(" #\\d+$"), "")
    .lowercase().filter { it.isLetterOrDigit() }
    .replace('0', 'o').replace('1', 'i').replace('l', 'i')

private fun isCut(name: String) = name.contains("...") || name.contains("…")

private fun same(a: Feat, b: Feat): Boolean {
    if (abs(a.w - b.w) > 4 || abs(a.h - b.h) > 4) return false
    val x = variant(a, 2)
    val y = variant(b, 2)
    var sum = 0; var n = 0
    for (j in 0 until minOf(x.h, y.h)) for (i in 0 until minOf(x.w, y.w)) {
        val c = x.pix[j * x.w + i]
        val d = y.pix[j * y.w + i]
        if (c != 0 && d != 0) { sum += diff(c, d); n++ }
    }
    return n > 0 && sum / (3.0 * n) < 14
}

private fun put(db: MutableMap<String, Item>, name: String, item: Item): Boolean {
    val n = norm(name)
    val old = db.entries.firstOrNull { (key, value) ->
        norm(key) == n && (!isCut(name) || same(item.feat, value.feat))
    }?.key
    if (old != null) db.remove(old)
    var key = name
    var i = 2
    while (db.containsKey(key)) key = "$name #${i++}"
    db[key] = item
    return old == null
}

private val reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
private fun ocr(b: Bitmap) = Tasks.await(reader.process(InputImage.fromBitmap(b, 0)))

/** Меняет только цену у той наклейки, что уже в базе. Картинка остаётся прежней */
private fun reprice(db: MutableMap<String, Item>, name: String, price: Double, feat: Feat): Boolean {
    val n = norm(name)
    val key = db.entries.firstOrNull { (key, value) ->
        norm(key) == n && (!isCut(name) || same(feat, value.feat))
    }?.key ?: return false
    db[key] = Item(price, db.getValue(key).feat)
    return true
}

private fun digits(img: Bitmap, left: Int, top: Int): Bitmap? {
    val w = 200
    val h = 50
    val p = IntArray(w * h)
    img.getPixels(p, 0, w, left, top, w, h)
    val hsv = FloatArray(3)
    val gold = BooleanArray(w * h) {
        Color.colorToHSV(p[it], hsv)
        hsv[0] in 20f..60f && hsv[1] in 0.23f..0.8f && hsv[2] > 0.55f
    }
    val xs = (0 until w).filter { x -> (0 until h).any { gold[it * w + x] } }
    val gap = (1 until xs.size).firstOrNull { xs[it] - xs[it - 1] > 3 } ?: return null
    val start = maxOf(xs[gap] - 3, 0)
    val end = minOf(xs.last() + 4, w)
    val out = IntArray(w * h) {
        val x = it % w + start
        if (x < end && gold[it / w * w + x]) Color.BLACK else Color.WHITE
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}

private class Card(val name: String, val feat: Feat, val col: Int, val y: Int, val price: Bitmap?)

fun scanPage(img: Bitmap, db: MutableMap<String, Item>, onlyPrices: Boolean = false): Scan {
    val words = ocr(img).textBlocks.flatMap { it.lines }.flatMap { it.elements }
        .filter { it.boundingBox != null }
    val all = mutableListOf<Card>()
    var found = 0
    for (word in words) {
        if (!word.text.startsWith("Stick", true)) continue
        val box = word.boundingBox!!
        val y = box.centerY()
        val col = COLS.minByOrNull { abs(it + 10 - box.left) }!!
        if (abs(col + 10 - box.left) > 60) continue
        found++
        if (y - 248 < 127 || y + 76 > H) continue
        val name = words.filter {
            val b = it.boundingBox!!
            abs(b.centerY() - y) < 15 && b.left >= col && b.left < col + 420
        }.sortedBy { it.boundingBox!!.left }.joinToString(" ") { it.text }
        val feat = features(img, col + 8, y - 245, 406, 217) ?: continue
        all.add(Card(name, feat, col + 230, y + 52, digits(img, col + 220, y + 26)))
    }

    var added = 0
    var updated = 0
    val done = mutableSetOf<Card>()
    val cards = all.filter { it.price != null }
    if (cards.isNotEmpty()) {
        val strip = Bitmap.createBitmap(500, 130 * cards.size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(strip)
        canvas.drawColor(Color.WHITE)
        cards.forEachIndexed { i, c ->
            canvas.drawBitmap(c.price!!, null, Rect(50, 130 * i + 15, 450, 130 * i + 115), null)
        }
        for (line in ocr(strip).textBlocks.flatMap { it.lines }) {
            val i = (line.boundingBox ?: continue).centerY() / 130
            val text = line.text.replace(" ", "").replace(',', '.').replace('O', '0')
            if (i in cards.indices && text.matches(Regex("\\d+\\.\\d\\d"))) {
                val card = cards[i]
                if (onlyPrices) {
                    if (reprice(db, card.name, text.toDouble(), card.feat)) { updated++; done.add(card) }
                } else {
                    if (put(db, card.name, Item(text.toDouble(), card.feat))) added++
                    done.add(card)
                }
            }
        }
    }

    val marks = all.map { c ->
        Mark(c.col, c.y, c in done ||
            (!onlyPrices && !isCut(c.name) && db.keys.any { norm(it) == norm(c.name) }))
    }
    return Scan(found, added, updated, marks)
}

/** half = уменьшенная вдвое копия для выгрузки */
private fun write(o: DataOutputStream, db: Map<String, Item>, half: Boolean) {
    o.writeInt(MAGIC)
    o.writeInt(db.size)
    val k = if (half) 2 else 1
    for ((name, item) in db) {
        val f = item.feat
        val w = (f.w + k - 1) / k
        val h = (f.h + k - 1) / k
        o.writeUTF(name)
        o.writeDouble(item.price)
        o.writeInt(w)
        o.writeInt(h)
        val pix = if (half) IntArray(w * h) { f.pix[it / w * k * f.w + it % w * k] } else f.pix
        // пишем картинку целиком: по одному пикселю это в разы дольше
        val bytes = ByteBuffer.allocate(pix.size * 4)
        bytes.asIntBuffer().put(pix)
        o.write(bytes.array())
    }
}

private fun read(s: DataInputStream, scale: Int): MutableMap<String, Item> {
    val db = LinkedHashMap<String, Item>()
    if (s.readInt() != MAGIC) throw IOException("это не файл базы")
    repeat(s.readInt()) {
        val name = s.readUTF()
        val price = s.readDouble()
        val w = s.readInt()
        val h = s.readInt()
        val bytes = ByteArray(w * h * 4)
        s.readFully(bytes)
        var pix = IntArray(w * h)
        ByteBuffer.wrap(bytes).asIntBuffer().get(pix)
        if (scale > 1) {
            val small = pix
            pix = IntArray(w * scale * h * scale) {
                small[it / (w * scale) / scale * w + it % (w * scale) / scale]
            }
        }
        db[name] = Item(price, Feat(w * scale, h * scale, pix, null))
    }
    return db
}

fun save(file: File, db: Map<String, Item>) {
    val tmp = File(file.path + ".tmp")
    DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { write(it, db, false) }
    if (!tmp.renameTo(file)) throw IOException("не удалось сохранить базу")
}

fun load(file: File): MutableMap<String, Item> =
    if (!file.exists()) LinkedHashMap()
    else DataInputStream(file.inputStream().buffered(1 shl 16)).use { read(it, 1) }

fun export(out: OutputStream, db: Map<String, Item>, lessons: List<Lesson>) {
    ZipOutputStream(out.buffered()).use { zip ->
        val data = DataOutputStream(zip)
        zip.putNextEntry(ZipEntry("stickers.db"))
        write(data, db, true)
        data.flush()
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("lessons.db"))
        writeLessons(data, lessons)
        data.flush()
        zip.closeEntry()
    }
}

fun restore(input: InputStream): Pair<MutableMap<String, Item>, List<Lesson>> =
    ZipInputStream(input.buffered()).use { zip ->
        zip.nextEntry ?: throw IOException("это не файл базы")
        val db = read(DataInputStream(zip), 2)
        val lessons = if (zip.nextEntry == null) emptyList() else readLessons(DataInputStream(zip))
        db to lessons
    }
