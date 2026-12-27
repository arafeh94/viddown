package com.arafeh.downloader

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/** The page behind the icon: paste a link, and the videos of this phone and the person's other devices. Screens A1 and A2 of the design. */
class MainActivity : Activity() {
    private lateinit var field: EditText
    private lateinit var wrong: View
    private lateinit var go: TextView
    private lateinit var list: ListView
    private lateinit var empty: LinearLayout
    private lateinit var signIn: View
    private lateinit var said: TextView
    private lateinit var out: View
    private var sheet: Sheet? = null
    private val rows = Rows()
    private val main = Handler(Looper.getMainLooper())
    private val listener = { show() }
    private val minute = object : Runnable { override fun run() { Library.look(); show(); main.postDelayed(this, 60_000) } }
    private val look = Runnable { Library.look() }
    private val gallery = object : ContentObserver(main) { override fun onChange(self: Boolean) { main.removeCallbacks(look); main.postDelayed(look, 400) } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        field = EditText(this).apply {
            id = 1; hint = "Paste a link"; textSize = 16f; setTextColor(getColor(R.color.fg)); setHintTextColor(getColor(R.color.f3)); background = null; setPadding(0, dp(14), 0, dp(14))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_MULTI_LINE; maxLines = 4
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { wrong.visibility = View.GONE; go.text = if (s.isNullOrBlank()) "Paste" else "Download"; go.contentDescription = go.text }
            })
        }
        go = link("Paste") { if (field.text.isBlank()) paste() else go() }
        wrong = text("No video link here", 14, R.color.bad).at(top = 8, start = 20).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val settings = FrameLayout(this).apply { addView(icon(R.drawable.ic_settings, R.color.f2, 24), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)); press(24) { startActivity(Intent(context, SettingsActivity::class.java)) }; say("Settings", android.widget.Button::class.java) }
        val top = line(text("VidDown", 26, bold = true).at(0, start = 20, weight = 1f), settings.at(48, 48)).apply { setPadding(0, 0, dp(12), 0) }
        val paste = line(icon(R.drawable.ic_link, R.color.f3, 20).at(20, 20, start = 16), field.at(0, start = 10, weight = 1f), go).apply { background = shape(R.color.card, 16); minimumHeight = dp(54); setPadding(0, 0, dp(4), 0) }
        list = ListView(this).apply {
            adapter = rows; divider = ColorDrawable(Color.TRANSPARENT); dividerHeight = dp(8); selector = ColorDrawable(Color.TRANSPARENT); isVerticalScrollBarEnabled = false; itemsCanFocus = true
            clipToPadding = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(12))
        }
        signIn = button("Sign in with My Apps") { signIn(this) }.apply { addView(ImageView(context).apply { setImageResource(R.drawable.myapps) }, 0, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) }); setPadding(dp(24), 0, dp(24), 0) }
        said = text("", 15, R.color.f2, lines = 3)
        empty = column(icon(R.drawable.ic_cloud, R.color.f3, 56), said.apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER }.at(top = 12), signIn.at(WRAP_CONTENT, 52, top = 24))
            .apply { gravity = Gravity.CENTER; setPadding(dp(32), 0, dp(32), dp(64)) }
        val body = FrameLayout(this).apply { addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); addView(empty, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        out = line(text("See the videos from your PC", 15, lines = 4).at(0, weight = 1f).apply { setPadding(0, dp(8), 0, dp(8)) }, link("Sign in") { signIn(this) }).apply { background = shape(R.color.card, 16); minimumHeight = dp(56); setPadding(dp(16), 0, dp(4), 0); visibility = View.GONE }
        val page = column(top.at(h = 56), paste.at(top = 8, start = 16).also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(16) }, wrong, out.at(top = 16, start = 16).also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(16) }, body.at(MATCH_PARENT, 0, top = 8, weight = 1f))
        page.isFocusableInTouchMode = true // so the keyboard waits for a tap
        setContentView(page)
        clearOfBars(page) { l, t, r, b -> page.setPadding(l, t + dp(8), r, 0); list.setPadding(dp(16), dp(8), dp(16), b + dp(16)) }
    }

    override fun onStart() {
        super.onStart()
        Library.listeners += listener; Library.watch(true); Library.plan(); minute.run()
        listOf(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI).forEach { contentResolver.registerContentObserver(it, true, gallery) }
    }
    override fun onStop() { super.onStop(); Library.listeners -= listener; Library.watch(false); contentResolver.unregisterContentObserver(gallery); main.removeCallbacksAndMessages(null) }
    override fun onDestroy() { sheet?.dismiss(); super.onDestroy() }
    @Deprecated("Deprecated in Java") override fun onActivityResult(code: Int, result: Int, data: Intent?) { if (code == SIGN_IN && result == RESULT_OK) Library.signIn(data) }

    private fun show() {
        val was = rows.all; rows.all = Library.all
        // Rebuilding the list would swallow a tap that is going on, so rows that stay where they are change in place.
        if (was.size == rows.all.size && was.indices.all { was[it].id == rows.all[it].id }) for (i in 0 until list.childCount) (list.getChildAt(i) as? RowView)?.let { v -> rows.all.getOrNull(list.firstVisiblePosition + i)?.let(v::show) }
        else rows.notifyDataSetChanged()
        val none = rows.all.isEmpty()
        empty.visibility = if (none) View.VISIBLE else View.GONE; said.text = if (Library.signedIn && Library.closed) "No videos yet." else "Your videos, on all your devices."; signIn.visibility = if (Library.signedIn) View.GONE else View.VISIBLE
        out.visibility = if (none || Library.signedIn) View.GONE else View.VISIBLE
    }

    private fun paste() {
        val t = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)
        if (!t.isNullOrBlank()) { field.setText(t); field.setSelection(field.length()); go() }
    }

    private fun go() {
        val t = field.text.toString()
        val any = Links.find(t).isNotEmpty()
        if (any) { field.setText(""); field.clearFocus(); startActivity(Intent(this, PanelActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, t)) }
        wrong.visibility = if (any) View.GONE else View.VISIBLE
    }

    private fun open(c: Clip) = openFile(Uri.parse(c.uri), c.type)
    private fun fetch(c: Clip) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Library.fetch(c.id) // it also works without the notification
    }

    private fun more(c: Clip) {
        val s = Sheet(this); sheet = s
        s.body.addView(line(Picture(this).apply { show(c) }.at(92, 60), column(text(c.title, 16, bold = true, lines = 2), text(c.sub, 13, R.color.f3).at(top = 4)).at(0, start = 14, weight = 1f)).at(top = 18))
        var first = true
        fun row(name: String, icon: Int, color: Int = R.color.fg, action: () -> Unit) {
            if (!first) s.body.addView(View(this).apply { setBackgroundColor(getColor(R.color.line)) }.at(h = 1, start = 44))
            s.body.addView(line(icon(icon, color, 22).at(22, 22, start = 7), text(name, 16, color).at(0, start = 15, weight = 1f)).apply { press(12) { s.leave(); action() }; say(name, android.widget.Button::class.java) }.at(h = 55, top = if (first) 18 else 0)); first = false
        }
        if (c.id in Library.getting) row("Cancel", R.drawable.ic_close) { Library.stop(c.id) }
        else if (c.here) { row("Open", R.drawable.ic_open) { open(c) }; row("Share", R.drawable.ic_share) { shareFiles(listOf(Uri.parse(c.uri)), c.type) } }
        else row("Download", R.drawable.ic_down) { fetch(c) }
        if (c.file != null || c.upload != null) row("Stop sharing", R.drawable.ic_unshare) { Library.unshare(c.id) }
        if (c.here) row("Delete here", R.drawable.ic_delete, R.color.bad) { Library.deleteHere(c.id) }
        s.show()
    }

    private inner class Rows : BaseAdapter() {
        var all = emptyList<Clip>()
        override fun getCount() = all.size
        override fun getItem(i: Int) = all[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup) = (old as? RowView ?: RowView()).apply { show(all[i]) }
    }

    private inner class RowView : LinearLayout(this) {
        private var clip: Clip? = null
        private val picture = Picture(context)
        private val title = text("", 15, bold = true); private val sub = text("", 13, R.color.f3); private val place = text("", 13, R.color.f2, lines = 4).apply { setPadding(0, 0, 0, dp(4)) }
        private val action = text("", 14, R.color.ac, true).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END; minWidth = dp(48); setPadding(dp(2), 0, dp(12), dp(4)); press(16) { act() } }
        private val more = FrameLayout(context).apply { addView(icon(R.drawable.ic_more, R.color.f2), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.END).apply { topMargin = dp(13); marginEnd = dp(10) }); press(16) { clip?.let(::more) } }
        init {
            gravity = Gravity.CENTER_VERTICAL; background = shape(R.color.card, 16); minimumHeight = dp(88)
            addView(picture.at(92, 64, start = 12))
            addView(column(
                line(column(title, sub.at(top = 2)).at(0, start = 12, weight = 1f).apply { setPadding(0, dp(12), 0, 0) }, more.at(48, 48)).apply { gravity = Gravity.TOP },
                line(place.at(0, start = 12, weight = 1f), action.apply { minHeight = dp(38) }.at(WRAP_CONTENT)).apply { setPadding(0, 0, 0, dp(2)) }).at(0, weight = 1f))
            press(16) { act() }; setOnLongClickListener { clip?.let(::more); true }
        }

        private fun act() {
            val c = clip ?: return; val g = Library.getting[c.id]
            when { c.here -> open(c); g != null && g.problem == null -> Library.stop(c.id); else -> fetch(c) }
        }

        fun show(c: Clip) {
            if (clip?.id != c.id || clip?.audio != c.audio) picture.show(c)
            clip = c
            val g = Library.getting[c.id]; val now = System.currentTimeMillis()
            val said = if (g == null) c.place(now, Library.tooBig(c)) else g.problem ?: "Downloading, ${(g.part * 100).toInt()}%"
            val does = if (c.here) "Open" else if (g == null) "Download" else if (g.problem == null) "Cancel" else "Retry"
            title.set(c.title); sub.set(c.sub); place.set(said); place.setTextColor(getColor(if (g?.problem != null) R.color.bad else R.color.f2))
            if (action.text != does) { action.text = does; action.setTextColor(getColor(if (does == "Cancel") R.color.f2 else R.color.ac)) }
            action.contentDescription = "$does ${c.title}"; more.contentDescription = "More for ${c.title}"; contentDescription = "${c.title}, ${c.sub}, $said"
        }
        private fun TextView.set(v: String) { if (text.toString() != v) text = v }
    }

    companion object {
        const val SIGN_IN = 3
        /** My Apps asks the person; without it, its page opens. */
        fun signIn(from: Activity) {
            val i = Library.cloud.signInIntent()
            @Suppress("DEPRECATION") if (i != null) from.startActivityForResult(i, SIGN_IN) else runCatching { from.startActivity(Library.cloud.openMyApps()) }
        }
    }
}

/** The picture of a row in the list. */
class Picture(context: android.content.Context) : FrameLayout(context) {
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val note = context.icon(R.drawable.ic_music, R.color.onsoft, 24)
    private var id: String? = null
    init { round(10); addView(image, LayoutParams(MATCH_PARENT, MATCH_PARENT)); addView(note, LayoutParams(context.dp(24), context.dp(24), Gravity.CENTER)); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    fun show(c: Clip) {
        id = c.id; setBackgroundColor(context.getColor(if (c.audio) R.color.soft else R.color.thumb)); note.visibility = if (c.audio) VISIBLE else GONE
        image.setImageBitmap(if (c.audio) null else Library.picture(c.id) { if (id == c.id) image.setImageBitmap(it) })
    }
}
