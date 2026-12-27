package com.arafeh.downloader

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.Toast
import kotlin.concurrent.thread

/** The panel over the current app: choose, progress, saved. Screens 31 to 33, 35, 39 and 40 of the design. */
class PanelActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var sheet: LinearLayout
    private var session: Session? = null
    private var quality = false // the page of sizes for several videos
    private var updating = false
    private var gone = false // the app was stopped meanwhile, and what this panel showed with it
    private var leaving = false
    private var staying = false // it opened something itself
    private var updated: String? = null
    private var shape: String? = null
    private val live = mutableListOf<() -> Unit>()
    private val listener = { render() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = GradientDrawable().apply { setColor(getColor(R.color.bg)); val r = dp(28).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        }
        root = object : FrameLayout(this) {
            override fun onMeasure(w: Int, h: Int) { // not wider than a phone, not higher than most of the screen
                (sheet.layoutParams as LayoutParams).width = minOf(MeasureSpec.getSize(w), dp(560)); super.onMeasure(w, h)
            }
        }.apply {
            setBackgroundColor(0x8C000000.toInt()); setOnClickListener { leave() }
            addView(sheet, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }
        setContentView(root)
        clearOfBars(root) { l, t, r, b -> root.setPadding(l, t, r, 0); sheet.setPadding(dp(20), 0, dp(20), b + dp(24)) }
        root.alpha = 0f; root.animate().alpha(1f).setDuration(180)
        sheet.post { sheet.translationY = sheet.height.toFloat(); sheet.animate().translationY(0f).setDuration(220) }
        drag()
        val old = state?.getInt(SESSION, 0) ?: 0
        if (old != 0) { session = Downloads.session(old); quality = state!!.getBoolean("quality"); gone = session == null } else take(intent)
        if (gone) root.post { if (gone) finish() } // unless a new link is on its way in
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isFinishing) return startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) // just closed: a new panel takes it
        setIntent(intent)
        leaving = false; root.animate().cancel(); root.alpha = 1f; sheet.animate().cancel(); sheet.translationY = 0f // it may have been closing
        session?.let { Downloads.close(it) }; quality = false; updated = null; shape = null; gone = false
        take(intent); DownloadService.open = session?.id; render()
    }

    /** Home was pressed: there is no way back to a panel but its notification, so it doesn't wait behind. */
    override fun onUserLeaveHint() { if (!staying) finish() }
    override fun onResume() { super.onResume(); staying = false }
    @Deprecated("Deprecated in Java") override fun startActivityForResult(i: Intent, code: Int, options: Bundle?) { staying = true; @Suppress("DEPRECATION") super.startActivityForResult(i, code, options) }

    private fun take(i: Intent) {
        val id = i.getIntExtra(SESSION, 0)
        session = if (id != 0) Downloads.session(id) ?: return finish()
        else Links.find(i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()).ifEmpty { null }?.let { Downloads.open(it) }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt(SESSION, session?.id ?: 0); out.putBoolean("quality", quality) }
    override fun onStart() { super.onStart(); DownloadService.open = session?.id; Downloads.listeners += listener; render() }
    override fun onStop() { super.onStop(); DownloadService.open = null; Downloads.listeners -= listener }
    override fun onDestroy() { if (isFinishing) session?.let { Downloads.close(it) }; super.onDestroy() }
    @Deprecated("Deprecated in Java") override fun onBackPressed() { if (quality) { quality = false; render() } else leave() }

    private fun leave() {
        leaving = true
        root.animate().alpha(0f).setDuration(140)
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(140).withEndAction { if (leaving) finish(); @Suppress("DEPRECATION") overridePendingTransition(0, 0) }
    }

    /** Pull the panel down by its top to close it. */
    @SuppressLint("ClickableViewAccessibility") // closing has the back button and the space above too
    private fun drag() {
        var from = 0f
        sheet.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> from = e.rawY
                MotionEvent.ACTION_MOVE -> sheet.translationY = (e.rawY - from).coerceAtLeast(0f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (sheet.translationY > dp(90)) leave() else sheet.animate().translationY(0f).setDuration(140)
            }
            true
        }
    }

    /** Builds a screen only when it is another one; otherwise its [live] parts take over what changed. */
    private fun render() {
        if (isFinishing || gone) return
        val s = session
        val one = s?.rows?.singleOrNull()
        val next = when {
            s == null -> "none"
            one == null -> if (quality) "quality" else if (s.started) "work" else "list"
            else -> "one ${one.state} ${one.problem} ${s.audio} $updating $updated ${System.identityHashCode(one.video)}"
        }
        if (next != shape) {
            shape = next; live.clear(); sheet.removeAllViews()
            sheet.addView(View(this).apply { background = shape(R.color.f3, 2) }, LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(12) })
            when {
                s == null -> message("No video link here", "Copy or share a link from YouTube, TikTok or Instagram.") { button("Close") { leave() } }
                one != null -> single(s, one)
                quality -> qualities(s)
                else -> several(s)
            }
        }
        live.toList().forEach { it() }
    }

    private fun message(title: String, text: String, buttons: () -> View) {
        sheet.addView(text(title, 20, bold = true, lines = 2).at(top = 28))
        sheet.addView(text(text, 15, R.color.f2, lines = 4).at(top = 10))
        sheet.addView(buttons().also { if (it.layoutParams == null) it.at() ; (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(28) })
    }

    // One video

    private fun head(title: String, sub: String, thumb: String?) = line(Thumb(this, false).apply { show(thumb) }.at(112, 72), column(text(title, 16, bold = true, lines = 2), text(sub, 13, R.color.f3).at(top = 4)).at(0, start = 16, weight = 1f)).at(top = 20)

    private fun single(s: Session, r: Row) {
        val v = r.video
        val choice = s.choice(r)
        val what = listOfNotNull(if (s.audio) "Audio" else choice?.side?.let { "${it}p" }, choice?.bytes?.let(::size)).joinToString(", ").ifEmpty { v?.sub.orEmpty() }
        when (r.state) {
            State.LOOKING -> skeleton()
            State.READY -> {
                sheet.addView(head(v!!.title, v.sub, v.thumb))
                sheet.addView(kinds(s).at(h = 48, top = 20))
                sheet.addView(if (s.audio) options(listOf(Triple("Best, M4A", v.audio?.bytes, 0)), 0) {} else if (v.choices.isEmpty()) options(Media.TIERS.mapIndexed { i, t -> Triple(Media.name(i, t.second), null, i) }, s.tier) { s.tier = it }
                    else options(v.choices.map { (i, c) -> Triple(Media.name(i, c.side), c.bytes, i) }, s.tier) { s.tier = it })
                sheet.addView(button("Download", icon = R.drawable.ic_down) { download(s) }.at(h = 52, top = 18))
            }
            State.WAITING, State.RUNNING -> {
                sheet.addView(head(v!!.title, what, v.thumb))
                val percent = text("", 14, R.color.f2)
                val bar = Bar(this)
                sheet.addView(line(text(if (r.state == State.WAITING) "Waiting" else "Downloading", 14, bold = true).at(0, weight = 1f), percent).at(top = 24))
                sheet.addView(bar.at(h = 6, top = 8))
                live += { percent.text = "${(r.done * 100).toInt()}%"; bar.value = r.done }
                sheet.addView(buttons(button("Cancel", false) { Downloads.cancel(r); leave() }, button("Hide") { leave() }).at(top = 24))
            }
            State.SAVED -> {
                sheet.addView(head(v!!.title, what, v.thumb))
                sheet.addView(line(icon(R.drawable.ic_check, R.color.ok), text(if (s.audio) "Saved to Music" else "Saved to your gallery", 14, bold = true).at(0, start = 8, weight = 1f)).at(top = 18))
                sheet.addView(buttons(button("Share", false) { share(s, listOf(r)) }, button("Open") { open(s, r) }).at(top = 18))
            }
            State.CANCELLED -> leave()
            State.REFUSED, State.FAILED -> {
                val p = r.problem!!
                message(p.title, updated ?: p.text) {
                    when {
                        p == Problem.SIGN_IN -> buttons(button("Not now", false) { leave() }, button("Sign in") { signIn() })
                        updating -> button("Updating\u2026", false) {}
                        p == Problem.CHANGED && updated == null -> buttons(button("Close", false) { leave() }, button("Update") { update() })
                        p == Problem.GONE || p == Problem.NO_VIDEO || p == Problem.PROTECTED -> button("Close") { leave() }
                        else -> buttons(button("Close", false) { leave() }, button("Try again") { updated = null; Downloads.retry(s, r) })
                    }
                }
            }
        }
    }

    /** The shape of what comes, while the site is asked. */
    private fun skeleton() {
        fun box(w: Number, h: Number, r: Number, top: Number = 0) = View(this).apply { background = shape(R.color.card, r) }.at(w, h, top)
        val all = column(
            line(box(112, 72, 10), column(box(MATCH_PARENT, 16, 6), box(120, 16, 6, 8), box(80, 12, 6, 8)).at(0, start = 16, weight = 1f)),
            box(MATCH_PARENT, 48, 24, 20), box(MATCH_PARENT, 168, 16, 16), box(MATCH_PARENT, 52, 26, 18)).at(top = 20)
        all.contentDescription = "Looking for the video"
        all.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        sheet.addView(all); breathe(all)
    }

    private fun breathe(v: View) { v.animate().alpha(if (v.alpha > 0.8f) 0.55f else 1f).setDuration(700).withEndAction { if (v.isAttachedToWindow && android.animation.ValueAnimator.areAnimatorsEnabled()) breathe(v) else v.alpha = 1f } }

    private fun kinds(s: Session): View {
        val parts = listOf(Triple("Video", R.drawable.ic_play, false), Triple("Audio", R.drawable.ic_music, true)).map { (name, ic, audio) ->
            LinearLayout(this).apply {
                gravity = Gravity.CENTER
                fun fill() {
                    val on = s.audio == audio; removeAllViews()
                    background = if (on) shape(R.color.soft, 20) else null
                    val c = if (on) R.color.onsoft else R.color.f2
                    addView(icon(ic, c, 16)); addView(text(name, 15, c, on).at(WRAP_CONTENT, start = 8)); say(name, RadioButton::class.java, on)
                }
                live += { fill() }
                press(20) { s.audio = audio; render() }
            }
        }
        return line(*parts.map { it.at(0, MATCH_PARENT, weight = 1f) }.toTypedArray()).apply { background = shape(R.color.card, 24); setPadding(dp(4), dp(4), dp(4), dp(4)) }
    }

    private fun options(list: List<Triple<String, Long?, Int>>, now: Int, pick: (Int) -> Unit): View {
        var chosen = list.lastOrNull { it.third <= now }?.third ?: list.first().third
        val fills = mutableListOf<() -> Unit>()
        val box = column().apply { background = shape(R.color.card, 16) }.at(top = 16)
        list.forEachIndexed { n, (name, bytes, tier) ->
            if (n > 0) box.addView(View(this).apply { setBackgroundColor(getColor(R.color.line)) }.at(h = 1, start = 16).also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(16) })
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0) }
            fills += {
                val on = chosen == tier; row.removeAllViews()
                row.addView(FrameLayout(this).apply {
                    background = shape(0, 10, if (on) R.color.ac else R.color.f3)
                    if (on) addView(View(this@PanelActivity).apply { background = shape(R.color.ac, 5) }, FrameLayout.LayoutParams(dp(10), dp(10), Gravity.CENTER))
                }.at(20, 20))
                row.addView(text(name, 15, bold = on).at(0, start = 12, weight = 1f))
                if (bytes != null) row.addView(text(size(bytes), 14, R.color.f3))
                row.say(listOfNotNull(name, bytes?.let(::size)).joinToString(", "), RadioButton::class.java, on)
            }
            row.press(16) { chosen = tier; pick(tier); fills.forEach { it() } }
            box.addView(row.at(h = 56))
        }
        fills.forEach { it() }
        return box
    }

    // Several videos

    private fun qualities(s: Session) {
        sheet.addView(line(FrameLayout(this).apply { addView(icon(R.drawable.ic_back, R.color.fg, 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)); press(24) { quality = false; render() }; say("Back", android.widget.Button::class.java) }.at(48, 48), text("Quality", 20, bold = true)).at(top = 8).also { (it.layoutParams as LinearLayout.LayoutParams).marginStart = dp(-13) })
        sheet.addView(options(Media.TIERS.mapIndexed { i, (n, p) -> Triple("$n, ${p}p", null, i) }, s.tier) { s.tier = it; quality = false; render() }.at(top = 4))
    }

    private fun several(s: Session) {
        val title = text("", 20, bold = true)
        val all = link("") { val on = s.rows.any { !it.ticked && tickable(it) }; s.rows.forEach { if (tickable(it)) it.ticked = on }; render() }
        sheet.addView(line(title.at(0, weight = 1f), all).at(h = 48, top = 12).also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(-12) })
        val total = Bar(this)
        if (s.started) sheet.addView(total.at(h = 6, top = 2))
        val adapter = Rows(s)
        val list = object : ListView(this) {
            override fun onMeasure(w: Int, h: Int) { // as high as its rows, but the buttons stay on the screen
                val most = (root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) - dp(if (s.started) 250 else 340)
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(minOf(dp(64) * s.rows.size, maxOf(most, dp(128))), View.MeasureSpec.EXACTLY))
            }
        }.apply { this.adapter = adapter; divider = null; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT); isVerticalScrollBarEnabled = false; itemsCanFocus = true }
        sheet.addView(list.at(top = if (s.started) 12 else 0))
        if (!s.started) {
            val value = text("", 15, R.color.f2); val go = button("", icon = null) { if (ready(s)) download(s) }
            sheet.addView(kinds(s).at(h = 48, top = 12))
            sheet.addView(line(text("Quality", 15).at(0, weight = 1f), value, icon(R.drawable.ic_next, R.color.f3, 16).at(16, 16, start = 6)).apply { setPadding(dp(4), 0, dp(4), 0); press(12) { quality = true; render() } }.at(h = 52, top = 2).also { row -> live += { row.visibility = if (s.audio) View.GONE else View.VISIBLE; row.say("Quality, ${Media.TIERS[s.tier].first}", android.widget.Button::class.java) } })
            sheet.addView(go.at(h = 52, top = 4))
            live += {
                val n = s.rows.size
                title.text = "$n ${if (n == 1) "video" else "videos"}"
                all.text = if (s.rows.any { !it.ticked && tickable(it) }) "Select all" else "Select none"; all.contentDescription = all.text
                value.text = Media.TIERS[s.tier].first
                val sizes = s.chosen.map { s.choice(it)?.bytes }
                val label = if (sizes.isEmpty() || null in sizes) (if (s.chosen.size > 1) "Download ${s.chosen.size}" else "Download") else "Download, ${size(sizes.sumOf { it!! })}"
                (go.getChildAt(0) as android.widget.TextView).text = label; go.contentDescription = label
                go.isEnabled = ready(s); go.alpha = if (ready(s)) 1f else 0.45f
            }
        } else {
            all.visibility = View.GONE
            val foot = FrameLayout(this); var end: Boolean? = null
            sheet.addView(foot.at(top = 14))
            live += {
                val saved = s.rows.count { it.state == State.SAVED }
                title.text = "$saved of ${s.rows.size} saved"
                total.value = s.rows.sumOf { it.done.toDouble() }.toFloat() / s.rows.size
                if (end != s.finished) {
                    end = s.finished; foot.removeAllViews()
                    foot.addView(if (!s.finished) buttons(button("Cancel", false) { Downloads.cancel(s); if (saved == 0) leave() }, button("Hide") { leave() })
                        else if (saved > 0) buttons(button("Share", false) { share(s, s.rows.filter { it.state == State.SAVED }) }, button("Done") { leave() }) else button("Close") { leave() })
                }
            }
        }
        live += { adapter.notifyDataSetChanged(); if (list.childCount != minOf(s.rows.size, list.childCount)) list.requestLayout() }
        var count = s.rows.size
        live += { if (count != s.rows.size) { count = s.rows.size; list.requestLayout() } }
    }

    private fun tickable(r: Row) = r.state == State.READY
    private fun ready(s: Session) = s.chosen.isNotEmpty() && s.rows.none { it.ticked && it.state == State.LOOKING }

    private inner class Rows(val s: Session) : BaseAdapter() {
        override fun getCount() = s.rows.size
        override fun getItem(i: Int) = s.rows[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val v = old as? RowView ?: RowView()
            v.show(s, s.rows[i]); return v
        }
    }

    private inner class RowView : LinearLayout(this) {
        private val thumb = Thumb(context, true)
        private val title = text("", 15, bold = true); private val sub = text("", 13, R.color.f3)
        private val end = FrameLayout(context); private var was: String? = null
        init {
            gravity = Gravity.CENTER_VERTICAL; layoutParams = android.widget.AbsListView.LayoutParams(MATCH_PARENT, dp(64))
            addView(thumb.at(72, 48)); addView(column(title, sub.at(top = 2)).at(0, start = 12, weight = 1f)); addView(end.at(WRAP_CONTENT, 48, start = 8))
        }

        fun show(s: Session, r: Row) {
            val v = r.video
            thumb.show(v?.thumb)
            title.text = v?.title ?: r.link.site.label
            sub.text = when (r.state) {
                State.LOOKING -> "Looking\u2026"
                State.READY -> listOfNotNull(v?.sub, s.choice(r)?.bytes?.let(::size)).joinToString(", ")
                State.REFUSED -> if (r.problem == Problem.SIGN_IN) "Needs an Instagram sign-in" else r.problem!!.title
                State.WAITING -> "Waiting"; State.RUNNING -> "Downloading, ${(r.done * 100).toInt()}%"; State.SAVED -> "Saved"; State.CANCELLED -> "Cancelled"
                State.FAILED -> if (r.problem == Problem.CHANGED) "Couldn't download" else r.problem!!.title
            }
            sub.setTextColor(getColor(if (r.state == State.FAILED || r.state == State.REFUSED) R.color.bad else R.color.f3))
            val now = "${System.identityHashCode(r)} ${r.state} ${r.ticked} ${r.problem}"
            if (now == was) return
            was = now; end.removeAllViews(); setOnClickListener(null); isClickable = false; foreground = null; accessibilityDelegate = null; contentDescription = null
            fun mark(view: View, size: Int) = end.addView(view, FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER_VERTICAL or Gravity.END))
            fun pill(name: String, action: () -> Unit) = end.addView(text(name, 14, bold = true).apply { gravity = Gravity.CENTER; background = shape(R.color.card, 20); setPadding(dp(16), 0, dp(16), 0); press(20, action); say(name, android.widget.Button::class.java) }, FrameLayout.LayoutParams(WRAP_CONTENT, dp(44), Gravity.CENTER))
            when (r.state) {
                State.READY -> {
                    mark(FrameLayout(context).apply { background = if (r.ticked) shape(R.color.ac, 7) else shape(0, 7, R.color.f3); if (r.ticked) addView(icon(R.drawable.ic_check, R.color.on, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)) }, 24)
                    press(8) { r.ticked = !r.ticked; render() }; say("${title.text}, ${sub.text}", CheckBox::class.java, r.ticked)
                }
                State.SAVED -> { mark(icon(R.drawable.ic_check, R.color.ok), 20); press(8) { open(s, r) } }
                State.WAITING, State.RUNNING -> end.addView(FrameLayout(context).apply { addView(icon(R.drawable.ic_close, R.color.f2, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)); press(24) { Downloads.cancel(r) }; say("Cancel ${title.text}", android.widget.Button::class.java) }, FrameLayout.LayoutParams(dp(48), dp(48)))
                State.REFUSED, State.FAILED -> when (r.problem) {
                    Problem.SIGN_IN -> pill("Sign in") { signIn() }
                    Problem.GONE, Problem.NO_VIDEO, Problem.PROTECTED -> {}
                    else -> pill("Retry") { Downloads.retry(s, r) }
                }
                State.CANCELLED -> pill("Retry") { Downloads.retry(s, r) }
                State.LOOKING -> {}
            }
        }
    }

    // What the buttons do

    private fun download(s: Session) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) { staying = true; requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
        Downloads.download(s) // it also works without the notification
    }

    private fun type(s: Session) = if (s.audio) "audio/mp4" else "video/mp4"
    private fun uriType(s: Session, u: Uri) = contentResolver.getType(u) ?: type(s)

    private fun open(s: Session, r: Row) {
        val u = r.saved ?: return
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, uriType(s, u)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (_: android.content.ActivityNotFoundException) { Toast.makeText(this, "No app can open it", Toast.LENGTH_SHORT).show() }
    }

    private fun share(s: Session, rows: List<Row>) {
        val all = ArrayList(rows.mapNotNull { it.saved }); val first = all.firstOrNull() ?: return
        val i = if (all.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, first) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, all)
        i.type = uriType(s, first); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri(null, first).apply { all.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        startActivity(Intent.createChooser(i, null))
    }

    private fun signIn() = startActivityForResult(Intent(this, SignInActivity::class.java), 2)

    @Deprecated("Deprecated in Java") override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val s = session
        if (code == 2 && result == RESULT_OK && s != null) s.rows.filter { it.problem == Problem.SIGN_IN }.forEach { Downloads.retry(s, it) }
    }

    private fun update() {
        updating = true; render()
        val app = applicationContext
        thread {
            val r = runCatching { Engine.prepare(app); Engine.update(app) }
            runOnUiThread {
                updating = false
                if (r.getOrNull() == true) session?.let { s -> s.rows.filter { it.problem == Problem.CHANGED }.forEach { Downloads.retry(s, it) } }
                else updated = if (r.isFailure) "The update didn't work. Check your connection." else "There is no newer version yet. Try again in a few days."
                render()
            }
        }
    }

    companion object { const val SESSION = "session" }
}
