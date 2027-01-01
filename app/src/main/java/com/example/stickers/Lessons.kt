package com.example.stickers

import android.graphics.Color
import java.io.*
import java.nio.ByteBuffer
import java.util.stream.Collectors
import kotlin.math.abs

private const val SIDE = 68
/** На реальных скриншотах: один и тот же значок даёт до 13, разные от 25 */
private const val SAME_ICON = 18.0

/** Значок из лота, который пользователь подписал сам */
class Lesson(val name: String, val pix: IntArray) {
    internal val icon by lazy { Icon(pix) }
}

/** Чуть размытый значок и маска: где сама наклейка, а где фон строки */
internal class Icon(pix: IntArray) {
    val fg: BooleanArray
    val r = IntArray(SIDE * SIDE)
    val g = IntArray(SIDE * SIDE)
    val b = IntArray(SIDE * SIDE)

    init {
        val border = pix.indices.filter {
            it < SIDE || it >= SIDE * (SIDE - 1) || it % SIDE == 0 || it % SIDE == SIDE - 1
        }
        fun median(f: (Int) -> Int) = border.map { f(pix[it]) }.sorted()[border.size / 2]
        val back = intArrayOf(median { Color.red(it) }, median { Color.green(it) }, median { Color.blue(it) })
        fg = BooleanArray(SIDE * SIDE) {
            abs(Color.red(pix[it]) - back[0]) + abs(Color.green(pix[it]) - back[1]) +
                abs(Color.blue(pix[it]) - back[2]) > 60
        }
        for (y in 0 until SIDE) for (x in 0 until SIDE) {
            var sr = 0; var sg = 0; var sb = 0
            for (dy in -1..1) for (dx in -1..1) {
                val c = pix[(y + dy).coerceIn(0, SIDE - 1) * SIDE + (x + dx).coerceIn(0, SIDE - 1)]
                sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c)
            }
            val i = y * SIDE + x
            r[i] = sr / 9; g[i] = sg / 9; b[i] = sb / 9
        }
    }
}

private fun distance(a: Icon, b: Icon): Double {
    var best = 1e9
    for (dy in -3..3) for (dx in -3..3) {
        var sum = 0; var n = 0
        for (y in maxOf(0, -dy) until SIDE - maxOf(0, dy)) {
            for (x in maxOf(0, -dx) until SIDE - maxOf(0, dx)) {
                val i = y * SIDE + x
                val j = (y + dy) * SIDE + x + dx
                if (!a.fg[i] && !b.fg[j]) continue
                sum += abs(a.r[i] - b.r[j]) + abs(a.g[i] - b.g[j]) + abs(a.b[i] - b.b[j])
                n++
            }
        }
        if (n > 0) best = minOf(best, sum / (3.0 * n))
    }
    return best
}

fun sameIcon(a: Lesson, b: Lesson) = distance(a.icon, b.icon) < SAME_ICON

/** Название, которое пользователь дал такому же значку */
fun recall(feat: Feat, lessons: List<Lesson>): String? {
    if (lessons.isEmpty()) return null
    val icon = Icon(feat.pix)
    val best = lessons.parallelStream().map { it.name to distance(icon, it.icon) }
        .collect(Collectors.toList()).minByOrNull { it.second }!!
    return if (best.second < SAME_ICON) best.first else null
}

fun writeLessons(o: DataOutputStream, lessons: List<Lesson>) {
    o.writeInt(lessons.size)
    for (lesson in lessons) {
        o.writeUTF(lesson.name)
        val bytes = ByteBuffer.allocate(SIDE * SIDE * 4)
        bytes.asIntBuffer().put(lesson.pix)
        o.write(bytes.array())
    }
}

fun readLessons(s: DataInputStream): List<Lesson> = List(s.readInt()) {
    val name = s.readUTF()
    val bytes = ByteArray(SIDE * SIDE * 4)
    s.readFully(bytes)
    val pix = IntArray(SIDE * SIDE)
    ByteBuffer.wrap(bytes).asIntBuffer().get(pix)
    Lesson(name, pix)
}

fun saveLessons(file: File, lessons: List<Lesson>) {
    val tmp = File(file.path + ".tmp")
    DataOutputStream(tmp.outputStream().buffered()).use { writeLessons(it, lessons) }
    if (!tmp.renameTo(file)) throw IOException("не удалось сохранить подсказки")
}

fun loadLessons(file: File): List<Lesson> =
    if (!file.exists()) emptyList()
    else DataInputStream(file.inputStream().buffered()).use { readLessons(it) }
