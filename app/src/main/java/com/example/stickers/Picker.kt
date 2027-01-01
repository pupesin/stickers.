package com.example.stickers

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.*
import kotlin.concurrent.thread

/** Окно «Какая это наклейка?» */
class Picker(
    context: Context,
    private val db: Map<String, Item>,
    private val icons: List<Feat>,
    /** что сейчас узнано в каждом значке, null = не узнано */
    private val names: MutableList<String?>,
    private val learn: (Feat, String?) -> Unit,
    private val recalled: (Feat) -> String?,
    private val close: () -> Unit
) : LinearLayout(context) {
    private val main = Handler(Looper.getMainLooper())
    private val slots = LinearLayout(context)
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val search = EditText(context)
    private var selected = maxOf(0, names.indexOf(null))

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun round(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(12).toFloat()
    }

    private fun label(value: String, size: Float, color: Int = Color.WHITE) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    init {
        gravity = Gravity.CENTER
        setBackgroundColor(Color.argb(170, 0, 0, 0))
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            background = round(Color.rgb(24, 22, 40))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        box.addView(label("Какая это наклейка?", 18f, Color.rgb(255, 211, 107)))
        box.addView(slots.apply { gravity = Gravity.CENTER })
        box.addView(search.apply {
            hint = "Поиск по названию"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = refresh()
            })
        })
        box.addView(ScrollView(context).apply { addView(list) }, LayoutParams(-1, 0, 1f))
        val bottom = LinearLayout(context).apply { gravity = Gravity.CENTER }
        fun button(title: String, action: () -> Unit) = bottom.addView(label(title, 14f).apply {
            background = round(Color.rgb(58, 55, 88))
            setOnClickListener { action() }
        }, LayoutParams(dp(200), dp(40)).apply { setMargins(dp(6), dp(6), dp(6), 0) })
        button("Забыть мой выбор") {
            learn(icons[selected], null)
            names[selected] = null
            refresh()
        }
        button("Готово") { close() }
        box.addView(bottom)
        val screen = resources.displayMetrics
        addView(box, LayoutParams(dp(560), screen.heightPixels * 85 / 100))
        refresh()
    }

    /** Значки строки сверху и список вариантов снизу */
    private fun refresh() {
        slots.removeAllViews()
        icons.forEachIndexed { i, feat ->
            val cell = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                background = round(if (i == selected) Color.rgb(112, 92, 210) else Color.TRANSPARENT)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { selected = i; search.setText(""); refresh() }
            }
            cell.addView(ImageView(context).apply {
                setImageBitmap(Bitmap.createBitmap(feat.pix, feat.w, feat.h, Bitmap.Config.ARGB_8888))
            }, LayoutParams(dp(56), dp(56)))
            cell.addView(label(names[i]?.let { db[it] }?.let { "%.2f".format(it.price) } ?: "?", 12f))
            slots.addView(cell)
        }

        val wanted = selected
        val query = search.text.toString().trim()
        list.removeAllViews()
        if (query.isNotEmpty()) {
            fill(db.keys.filter { it.contains(query, true) }.take(40))
            return
        }
        list.addView(label("Ищу похожие...", 13f, Color.GRAY))
        thread {
            val found = rank(icons[wanted], db).take(16).map { it.first }
            main.post {
                if (wanted != selected || search.text.isNotEmpty()) return@post
                list.removeAllViews()
                fill(listOfNotNull(names[wanted]) + found.filter { it != names[wanted] })
            }
        }
    }

    private fun fill(found: List<String>) {
        if (found.isEmpty()) {
            list.addView(label("Нет в базе. Отсканируйте эту наклейку в рынке.", 13f, Color.GRAY))
        }
        for (four in found.chunked(4)) {
            val line = LinearLayout(context)
            for (name in four) {
                val item = db[name] ?: continue
                val card = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    background = round(if (name == names[selected]) Color.rgb(70, 60, 130) else Color.rgb(74, 72, 96))
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    setOnClickListener { choose(name) }
                }
                val f = item.feat
                card.addView(ImageView(context).apply {
                    setImageBitmap(Bitmap.createBitmap(f.pix, f.w, f.h, Bitmap.Config.ARGB_8888))
                }, LayoutParams(-1, dp(72)))
                card.addView(label(name.removePrefix("Sticker "), 11f).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                card.addView(label("%.2f G".format(item.price), 12f, Color.rgb(255, 211, 107)))
                line.addView(card, LayoutParams(dp(126), -2).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            list.addView(line)
        }
    }

    private fun choose(name: String) {
        learn(icons[selected], name)
        names[selected] = name
        // такие же значки в строке теперь тоже известны
        icons.indices.filter { names[it] == null }.forEach { names[it] = recalled(icons[it]) }
        val next = names.indexOf(null)
        search.setText("")
        if (next < 0) close() else { selected = next; refresh() }
    }
}
