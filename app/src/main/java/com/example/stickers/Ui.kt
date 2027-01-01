package com.example.stickers

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.TextView

/** Цвета тёмной темы iOS */
object Ios {
    val SHEET = Color.argb(245, 28, 28, 30)
    val CARD = Color.rgb(44, 44, 46)
    val CONTROL = Color.rgb(58, 58, 60)
    val SELECTED = Color.rgb(99, 99, 102)
    val BLUE = Color.rgb(10, 132, 255)
    val RED = Color.rgb(255, 69, 58)
    val GREEN = Color.rgb(48, 209, 88)
    val GOLD = Color.rgb(255, 214, 10)
    val GRAY = Color.rgb(142, 142, 147)
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun Context.round(color: Int, radius: Int) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
}

fun Context.label(value: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(color)
    typeface = Ios.MEDIUM
    gravity = Gravity.CENTER
}
