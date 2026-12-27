package com.arafeh.downloader

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

// The parts every screen is made of. Sizes and colours are those of the design.

fun Context.dp(v: Number) = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

fun Context.shape(color: Int, radius: Number, border: Int? = null) = GradientDrawable().apply {
    setColor(if (color == 0) Color.TRANSPARENT else getColor(color)); cornerRadius = dp(radius).toFloat(); if (border != null) setStroke(dp(2), getColor(border))
}

fun View.press(radius: Number, action: () -> Unit) {
    foreground = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.fg) and 0x22FFFFFF), null, context.shape(R.color.fg, radius))
    isClickable = true; isFocusable = true
    setOnClickListener { action() }
}

/** Read out as one thing, of the kind [role] names. */
fun View.say(text: String?, role: Class<out View>, on: Boolean? = null) {
    contentDescription = text
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = role.name
            if (on != null) { info.isCheckable = true; @Suppress("DEPRECATION") info.isChecked = on }
        }
    }
}

fun Context.text(v: CharSequence, size: Number, color: Int = R.color.fg, bold: Boolean = false, lines: Int = 1) = TextView(this).apply {
    text = v; textSize = size.toFloat(); setTextColor(context.getColor(color)); typeface = if (bold) BOLD else Typeface.DEFAULT
    maxLines = lines; ellipsize = TextUtils.TruncateAt.END; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
}
val BOLD: Typeface = Typeface.create(Typeface.DEFAULT, 600, false)

fun Context.icon(id: Int, color: Int, size: Number = 20) = ImageView(this).apply {
    setImageResource(id); imageTintList = ColorStateList.valueOf(context.getColor(color)); layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

fun Context.column(vararg views: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; views.forEach { addView(it) } }
fun Context.line(vararg views: View) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; views.forEach { addView(it) } }

fun <T : View> T.at(w: Number = MATCH_PARENT, h: Number = WRAP_CONTENT, top: Number = 0, start: Number = 0, weight: Float = 0f): T = apply {
    fun px(v: Number) = if (v.toInt() < 0) v.toInt() else context.dp(v)
    layoutParams = LinearLayout.LayoutParams(px(w), px(h), weight).apply { topMargin = context.dp(top); marginStart = context.dp(start) }
}

fun Context.button(v: String, main: Boolean = true, icon: Int? = null, action: () -> Unit) = LinearLayout(this).apply {
    gravity = Gravity.CENTER; background = shape(if (main) R.color.ac else R.color.card, 26)
    val c = if (main) R.color.on else R.color.fg
    if (icon != null) addView(icon(icon, c), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) })
    addView(text(v, 16, c, true))
    press(26, action); say(v, android.widget.Button::class.java)
    at(MATCH_PARENT, 52)
}

/** Two buttons beside each other. */
fun Context.buttons(a: View, b: View) = line(a.at(0, 52, weight = 1f), b.at(0, 52, start = 12, weight = 1f))

/** A small text button with room to hit it. */
fun Context.link(v: String, color: Int = R.color.ac, action: () -> Unit) = text(v, 14, color, true).apply {
    gravity = Gravity.CENTER; minHeight = dp(48); minWidth = dp(48); setPadding(dp(12), 0, dp(12), 0); press(24, action); say(v, android.widget.Button::class.java)
}

class Bar(context: Context) : View(context) {
    private val back = context.shape(R.color.line, 3); private val front = context.shape(R.color.ac, 3)
    var value = 0f; set(v) { if (v != field) { field = v; invalidate(); stateDescriptionCompat("${(v * 100).toInt()}%") } }
    private fun stateDescriptionCompat(s: String) { if (Build.VERSION.SDK_INT >= 30) stateDescription = s }
    override fun onDraw(c: android.graphics.Canvas) {
        back.setBounds(0, 0, width, height); back.draw(c)
        val w = (width * value).toInt().coerceAtLeast(if (value > 0) height else 0)
        if (layoutDirection == LAYOUT_DIRECTION_RTL) front.setBounds(width - w, 0, width, height) else front.setBounds(0, 0, w, height)
        if (w > 0) front.draw(c)
    }
}

fun View.round(radius: Number) { clipToOutline = true; outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, context.dp(radius).toFloat()) } }

/** The picture of a video, with the play mark on it. */
@SuppressLint("ViewConstructor")
class Thumb(context: Context, small: Boolean) : FrameLayout(context) {
    private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private var url: String? = null
    init {
        setBackgroundColor(context.getColor(R.color.thumb)); round(if (small) 8 else 10)
        addView(picture, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val d = context.dp(if (small) 22 else 30); val p = context.dp(if (small) 5 else 7)
        addView(ImageView(context).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF1B1B1B.toInt()) }; setImageResource(R.drawable.ic_play); setPadding(p, p, p, p) }, LayoutParams(d, d, Gravity.CENTER))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun show(to: String?) {
        if (to == url) return
        url = to; picture.setImageBitmap(to?.let { seen.get(it) })
        if (to == null || picture.drawable != null && seen.get(to) != null || !to.startsWith("https://")) return
        loader.execute { val b = load(to) ?: return@execute; seen.put(to, b); main.post { if (url == to) picture.setImageBitmap(b) } }
    }

    companion object {
        private val seen = LruCache<String, Bitmap>(80); private val loader = Executors.newFixedThreadPool(3); private val main = Handler(Looper.getMainLooper())
        fun load(url: String): Bitmap? = runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8_000; c.readTimeout = 8_000
            val bytes = c.inputStream.use { i -> val o = java.io.ByteArrayOutputStream(); val b = ByteArray(16384); while (o.size() < 6_000_000) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n) }; o.toByteArray() }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            o.inSampleSize = (minOf(o.outWidth / 360, o.outHeight / 220)).coerceAtLeast(1).takeHighestOneBit(); o.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        }.getOrNull()
    }
}

/** Keeps [content] clear of the system bars and the keyboard. */
fun Activity.clearOfBars(root: View, set: (left: Int, top: Int, right: Int, bottom: Int) -> Unit) {
    if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false) else @Suppress("DEPRECATION") run { window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN }
    root.setOnApplyWindowInsetsListener { _, i ->
        if (Build.VERSION.SDK_INT >= 30) i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()).run { set(left, top, right, bottom) }
        else @Suppress("DEPRECATION") set(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
        i
    }
}

fun Activity.openFile(uri: Uri, type: String) {
    try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri) ?: type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
    catch (_: android.content.ActivityNotFoundException) { Toast.makeText(this, "No app can open it", Toast.LENGTH_SHORT).show() }
}

fun Activity.shareFiles(uris: List<Uri>, type: String) {
    val first = uris.firstOrNull() ?: return
    val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, first) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    i.type = contentResolver.getType(first) ?: type; i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newRawUri(null, first).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    startActivity(Intent.createChooser(i, null))
}
