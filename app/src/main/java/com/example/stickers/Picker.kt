package com.example.stickers

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import kotlin.concurrent.thread

/** Цена по названию. Название "=12.5" означает цену, введённую вручную */
fun priceOf(name: String, db: Map<String, Item>): Double? =
    if (name.startsWith("=")) name.drop(1).toDoubleOrNull() else db[name]?.price

private enum class Sort(val title: String) { LIKE("Похожие"), NAME("По названию"), PRICE("По цене") }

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
    private val tabs = LinearLayout(context)
    private val search = EditText(context)
    private val hint = context.label("", 13f, Ios.GRAY)
    private val thumbs = LruCache<String, Bitmap>(160)
    private var selected = maxOf(0, names.indexOf(null))
    private var sort = Sort.LIKE
    private var cheapFirst = false
    private var shown = listOf<String>()
    /** похожие считаются один раз для каждого значка */
    private val similar = HashMap<Int, List<String>>()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup) =
            card(convertView as LinearLayout?, shown[position])
    }

    private fun dp(v: Int) = context.dp(v)

    init {
        gravity = Gravity.CENTER
        setBackgroundColor(Color.argb(150, 0, 0, 0))
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            background = context.round(Ios.SHEET, 24)
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }

        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(context.label("Забыть", 16f, Ios.RED).apply {
            setOnClickListener {
                learn(icons[selected], null)
                names[selected] = null
                refresh()
            }
        }, LayoutParams(dp(90), dp(34)))
        head.addView(context.label("Какая это наклейка?", 18f), LayoutParams(0, -2, 1f))
        head.addView(context.label("Готово", 16f, Ios.BLUE).apply { setOnClickListener { close() } },
            LayoutParams(dp(90), dp(34)))
        box.addView(head)
        box.addView(slots.apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) })

        box.addView(tabs.apply {
            background = context.round(Ios.CARD, 10)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }, LayoutParams(-1, dp(36)))

        box.addView(search.apply {
            hint = "Поиск по названию"
            setHintTextColor(Ios.GRAY)
            setTextColor(Color.WHITE)
            textSize = 15f
            isSingleLine = true
            background = context.round(Ios.CARD, 10)
            setPadding(dp(12), 0, dp(12), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = showList()
            })
        }, LayoutParams(-1, dp(38)).apply { topMargin = dp(8) })

        box.addView(hint)
        box.addView(GridView(context).apply {
            numColumns = 4
            horizontalSpacing = dp(8)
            verticalSpacing = dp(8)
            adapter = this@Picker.adapter
            setOnItemClickListener { _, _, position, _ -> choose(shown[position]) }
        }, LayoutParams(-1, 0, 1f))

        val manual = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val price = EditText(context).apply {
            hint = "Нет в списке? Впишите цену"
            setHintTextColor(Ios.GRAY)
            setTextColor(Color.WHITE)
            textSize = 15f
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            background = context.round(Ios.CARD, 10)
            setPadding(dp(12), 0, dp(12), 0)
        }
        manual.addView(price, LayoutParams(0, dp(40), 1f))
        manual.addView(context.label("Сохранить", 15f).apply {
            background = context.round(Ios.BLUE, 10)
            setOnClickListener {
                val value = price.text.toString().replace(',', '.').toDoubleOrNull()
                if (value != null) { price.setText(""); choose("=$value") }
            }
        }, LayoutParams(dp(120), dp(40)).apply { leftMargin = dp(8) })
        box.addView(manual, LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val screen = resources.displayMetrics
        addView(box, LayoutParams(dp(600), screen.heightPixels * 92 / 100))
        refresh()
    }

    /** Значки строки сверху, вкладки и список */
    private fun refresh() {
        slots.removeAllViews()
        icons.forEachIndexed { i, feat ->
            val cell = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                background = context.round(if (i == selected) Ios.BLUE else Ios.CARD, 14)
                setPadding(dp(6), dp(6), dp(6), dp(4))
                setOnClickListener { selected = i; search.setText(""); refresh() }
            }
            cell.addView(ImageView(context).apply {
                setImageBitmap(Bitmap.createBitmap(feat.pix, feat.w, feat.h, Bitmap.Config.ARGB_8888))
            }, LayoutParams(dp(50), dp(50)))
            val name = names[i]
            val price = name?.let { priceOf(it, db) }
            cell.addView(context.label(price?.let { "%.2f G".format(it) } ?: "?", 13f))
            cell.addView(context.label(when {
                name == null -> "не узнана"
                name.startsWith("=") -> "своя цена"
                else -> name.removePrefix("Sticker ")
            }, 10f, Color.LTGRAY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            slots.addView(cell, LayoutParams(dp(104), -2).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        showTabs()
        showList()
    }

    private fun showTabs() {
        tabs.removeAllViews()
        for (value in Sort.values()) {
            val arrow = if (value == Sort.PRICE && sort == value) (if (cheapFirst) " ↑" else " ↓") else ""
            tabs.addView(context.label(value.title + arrow, 14f).apply {
                if (sort == value) background = context.round(Ios.SELECTED, 8)
                setOnClickListener {
                    // повторное нажатие на «По цене» меняет порядок
                    if (sort == Sort.PRICE && value == Sort.PRICE) cheapFirst = !cheapFirst
                    sort = value
                    showTabs()
                    showList()
                }
            }, LayoutParams(0, -1, 1f))
        }
    }

    private fun showList() {
        val query = search.text.toString().trim()
        val wanted = selected
        val found = db.keys.filter { query.isEmpty() || it.contains(query, true) }
        hint.text = ""
        shown = when {
            sort == Sort.NAME -> found.sortedBy { it.lowercase() }
            sort == Sort.PRICE && cheapFirst -> found.sortedBy { db.getValue(it).price }
            sort == Sort.PRICE -> found.sortedByDescending { db.getValue(it).price }
            query.isNotEmpty() -> found
            else -> similar[wanted] ?: emptyList<String>().also {
                hint.text = "Ищу похожие..."
                thread {
                    val like = rank(icons[wanted], db).map { it.first }
                    main.post { similar[wanted] = like; if (wanted == selected) showList() }
                }
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun thumb(name: String): Bitmap = thumbs.get(name) ?: db.getValue(name).feat.let { f ->
        val full = Bitmap.createBitmap(f.pix, f.w, f.h, Bitmap.Config.ARGB_8888)
        Bitmap.createScaledBitmap(full, 200, maxOf(1, 200 * f.h / f.w), true)
    }.also { thumbs.put(name, it) }

    private fun card(old: LinearLayout?, name: String): LinearLayout {
        val view = old ?: LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
            addView(ImageView(context), LayoutParams(-1, dp(68)))
            addView(context.label("", 11f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            addView(context.label("", 13f, Ios.GOLD))
        }
        view.background = context.round(if (name == names[selected]) Ios.BLUE else Ios.CARD, 14)
        (view.getChildAt(0) as ImageView).setImageBitmap(thumb(name))
        (view.getChildAt(1) as TextView).text = name.removePrefix("Sticker ")
        (view.getChildAt(2) as TextView).text = "%.2f G".format(db.getValue(name).price)
        return view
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
