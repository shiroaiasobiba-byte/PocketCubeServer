package jp.shiroai.pocketcube

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * 画面の部品をまとめたもの。XML のレイアウトを使わず、コードで組み立てる。
 * 色は画面案どおり: 暗い背景に緑のアクセント1色。
 */
object C {
    val BG = Color.parseColor("#111311")
    val SURFACE = Color.parseColor("#1A1D1A")
    val SURFACE2 = Color.parseColor("#232723")
    val LINE = Color.parseColor("#2E332E")
    val TEXT = Color.parseColor("#E7EAE4")
    val TEXT2 = Color.parseColor("#A2A89F")
    val TEXT3 = Color.parseColor("#6E746B")
    val ACCENT = Color.parseColor("#8FD694")
    val ACCENT_DARK = Color.parseColor("#1F3A22")
    val ON_ACCENT = Color.parseColor("#0E2411")
    val WARN = Color.parseColor("#E8C26A")
    val WARN_BG = Color.parseColor("#2E2817")
    val ERROR = Color.parseColor("#EF8A80")
    val ERROR_BG = Color.parseColor("#33201E")
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun View.dp(v: Int): Int = context.dp(v)

fun roundRect(color: Int, radiusDp: Float, ctx: Context, stroke: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * ctx.resources.displayMetrics.density
        if (stroke != null) setStroke(ctx.dp(1), stroke)
    }

fun View.clickable(radiusDp: Float = 12f, onClick: () -> Unit): View {
    val mask = roundRect(Color.WHITE, radiusDp, context)
    val base = background
    background = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#22FFFFFF")), base, mask)
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }
    return this
}

fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
    LinearLayout.LayoutParams(w, h)

fun LinearLayout.LayoutParams.margins(ctx: Context, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) = apply {
    setMargins(ctx.dp(l), ctx.dp(t), ctx.dp(r), ctx.dp(b))
}

fun Context.vbox(padH: Int = 0, padV: Int = 0): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
}

fun Context.hbox(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun Context.text(s: CharSequence, size: Float = 15f, color: Int = C.TEXT, bold: Boolean = false): TextView =
    TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setLineSpacing(0f, 1.15f)
    }

fun Context.title(s: String): TextView = text(s, 24f, C.TEXT, bold = true)
fun Context.label(s: String): TextView = text(s, 13f, C.TEXT2)
fun Context.sectionLabel(s: String): TextView = text(s, 13f, C.ACCENT, bold = true).apply {
    setPadding(dp(4), dp(18), 0, dp(8))
}

/** 角の丸い面（カード） */
fun Context.card(padDp: Int = 16): LinearLayout = vbox(padDp, padDp).apply {
    background = roundRect(C.SURFACE, 16f, this@card)
}

/**
 * 足す。区切り線など、自分で大きさを決めてある部品はその大きさのまま足す。
 * （上書きすると高さが「中身に合わせる」になり、短い画面で区切り線が画面いっぱいに伸びていた）
 */
fun <T : View> LinearLayout.add(v: T, params: LinearLayout.LayoutParams = (v.layoutParams as? LinearLayout.LayoutParams) ?: lp()): T {
    addView(v, params); return v
}

fun LinearLayout.gap(dpH: Int) {
    addView(View(context), lp(1, context.dp(dpH)))
}

fun Context.weightSpacer(): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

enum class BtnStyle { PRIMARY, SECONDARY, TEXT, DANGER }

fun Context.button(s: String, style: BtnStyle = BtnStyle.PRIMARY, onClick: () -> Unit): TextView =
    TextView(this).apply {
        text = s
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(dp(18), dp(12), dp(18), dp(12))
        minHeight = dp(46)
        when (style) {
            BtnStyle.PRIMARY -> { setTextColor(C.ON_ACCENT); background = roundRect(C.ACCENT, 23f, this@button) }
            BtnStyle.SECONDARY -> { setTextColor(C.TEXT); background = roundRect(C.SURFACE2, 23f, this@button, C.LINE) }
            BtnStyle.TEXT -> { setTextColor(C.ACCENT); background = roundRect(Color.TRANSPARENT, 23f, this@button) }
            BtnStyle.DANGER -> { setTextColor(C.ERROR); background = roundRect(C.SURFACE2, 23f, this@button, C.LINE) }
        }
        clickable(23f, onClick)
    }

fun TextView.setEnabledLook(enabled: Boolean) {
    isEnabled = enabled
    alpha = if (enabled) 1f else 0.4f
}

/** 小さな丸い札（「前回」「Java 21」など） */
fun Context.chip(s: String, color: Int = C.TEXT2, bg: Int = C.SURFACE2): TextView =
    text(s, 12f, color).apply {
        background = roundRect(bg, 10f, this@chip)
        setPadding(dp(8), dp(2), dp(8), dp(3))
    }

fun Context.divider(): View = View(this).apply {
    setBackgroundColor(C.LINE)
    layoutParams = lp(ViewGroup.LayoutParams.MATCH_PARENT, 1)
}

/** 見出しと説明が左、スイッチが右の行 */
fun Context.switchRow(titleText: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
    val row = hbox().apply { setPadding(0, dp(10), 0, dp(10)) }
    val left = vbox()
    left.add(text(titleText, 15f))
    if (sub != null) left.add(text(sub, 13f, C.TEXT2))
    row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val sw = Switch(this).apply {
        isChecked = checked
        thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(C.ACCENT, C.TEXT2))
        trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(C.ACCENT_DARK, C.LINE))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }
    row.addView(sw)
    return row
}

/** 左に名前、右に値（押せる行） */
fun Context.valueRow(titleText: String, value: String, sub: String? = null, onClick: (() -> Unit)? = null): LinearLayout {
    val row = hbox().apply { setPadding(0, dp(12), 0, dp(12)) }
    val left = vbox()
    left.add(text(titleText, 15f))
    if (sub != null) left.add(text(sub, 13f, C.TEXT2))
    row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(text(value, 14f, if (onClick != null) C.ACCENT else C.TEXT2))
    if (onClick != null) row.clickable(8f, onClick)
    return row
}

fun Context.input(hint: String, value: String = "", number: Boolean = false): EditText = EditText(this).apply {
    setText(value)
    this.hint = hint
    setTextColor(C.TEXT)
    setHintTextColor(C.TEXT3)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    background = roundRect(C.SURFACE2, 12f, this@input, C.LINE)
    setPadding(dp(14), dp(12), dp(14), dp(12))
    inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
    isSingleLine = true
}

/** 縦にスクロールする画面の土台 */
fun Context.scrollPage(content: LinearLayout): ScrollView = ScrollView(this).apply {
    isFillViewport = true
    addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}

/** 選べるカード（種類やバージョンの一覧） */
fun Context.choiceCard(titleText: String, sub: String?, selected: Boolean, tag: String? = null, enabled: Boolean = true, onClick: () -> Unit): LinearLayout {
    val c = hbox().apply {
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = roundRect(if (selected) C.ACCENT_DARK else C.SURFACE, 14f, this@choiceCard, if (selected) C.ACCENT else C.LINE)
    }
    val left = vbox()
    left.add(text(titleText, 16f, if (enabled) C.TEXT else C.TEXT3, bold = true))
    if (sub != null) left.add(text(sub, 13f, if (enabled) C.TEXT2 else C.TEXT3))
    c.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    if (tag != null) c.addView(chip(tag, if (selected) C.ACCENT else C.TEXT2))
    if (enabled) c.clickable(14f, onClick) else c.alpha = 0.6f
    return c
}

fun formatBytes(b: Long): String = when {
    b >= 1_000_000_000 -> String.format("%.1f GB", b / 1e9)
    b >= 1_000_000 -> String.format("%.0f MB", b / 1e6)
    b >= 1_000 -> String.format("%.0f KB", b / 1e3)
    else -> "$b B"
}

fun formatDuration(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60}時間${m % 60}分" else "${m}分"
}

/** 文字が変わるたびに呼ぶ */
fun EditText.onText(f: (String) -> Unit) {
    addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) { f(s?.toString() ?: "") }
    })
}

/** 等幅の文字（コンソール用） */
fun Context.mono(s: CharSequence, size: Float = 12f, color: Int = C.TEXT): TextView =
    text(s, size, color).apply { typeface = Typeface.MONOSPACE; setLineSpacing(0f, 1.05f) }

/** 横に流れる札の列 */
fun Context.chipRow(items: List<Pair<String, () -> Unit>>): android.widget.HorizontalScrollView {
    val row = hbox()
    for ((label, f) in items) {
        val c = text(label, 13f, C.TEXT).apply {
            background = roundRect(C.SURFACE2, 16f, this@chipRow, C.LINE)
            setPadding(dp(12), dp(7), dp(12), dp(7))
        }
        c.clickable(16f, f)
        row.addView(c, lp(ViewGroup.LayoutParams.WRAP_CONTENT).margins(this, r = 8))
    }
    return android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }
}

fun formatDate(t: Long): String =
    if (t <= 0) "まだ遊んでいない" else java.text.SimpleDateFormat("M月d日 H:mm", java.util.Locale.JAPAN).format(java.util.Date(t))
