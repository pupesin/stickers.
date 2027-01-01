package com.example.stickers

import kotlin.math.abs

/** Колонки, по которым следим за прокруткой: аватарки и цены. Своих надписей там нет */
val TRACK_X = IntArray(13) { 710 + it * 7 } + IntArray(8) { 1845 + it * 18 }
const val TRACK_TOP = 440
const val TRACK_STEP = 2
const val TRACK_ROWS = 465
private const val REACH = 210

/** dy: на сколько пикселей уехал список; error: насколько кадры всё ещё различаются */
class Shift(val dy: Int, val error: Double)

fun shift(old: IntArray, new: IntArray): Shift {
    val cols = TRACK_X.size
    var best = 0
    var bestError = 1e9
    // сначала маленькие сдвиги: при равенстве выигрывает меньший
    for (n in 0..REACH * 2) {
        val s = if (n % 2 == 0) n / 2 else -(n + 1) / 2
        var sum = 0
        var count = 0
        for (y in maxOf(0, -s) until TRACK_ROWS - maxOf(0, s)) {
            val a = y * cols
            val b = (y + s) * cols
            for (x in 0 until cols) sum += abs(old[a + x] - new[b + x])
            count += cols
        }
        val error = sum.toDouble() / count
        if (error < bestError - 0.05) { bestError = error; best = s }
    }
    return Shift(best * TRACK_STEP, bestError)
}
