package com.arafeh.downloader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import java.util.Locale
import kotlin.concurrent.thread

/** Screen A3 of the design. */
class SettingsActivity : Activity() {
    private lateinit var account: LinearLayout
    private lateinit var sharing: LinearLayout
    private lateinit var instagram: LinearLayout
    private lateinit var version: android.widget.TextView
    private lateinit var update: android.widget.TextView
    private lateinit var used: android.widget.TextView
    private lateinit var bar: Bar
    private lateinit var wifi: View
    private var shown: String? = null
    private val listener = { show() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val back = FrameLayout(this).apply { addView(icon(R.drawable.ic_back, R.color.fg, 24), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)); press(24) { finish() }; say("Back", android.widget.Button::class.java) }
        account = card(); instagram = card()
        version = text("", 13, R.color.f3); used = text("", 13, R.color.f3); bar = Bar(this)
        update = link("Update") { update() }
        wifi = toggle("Wi-Fi only", null, Library.wifiOnly) { Library.wifiOnly = it }.at(top = 8)
        sharing = column(
            toggle("Share to my devices", "For ${Clips.DAYS} days", Library.sharing) { Library.sharing = it; show() }, wifi,
            card(names("Space used", used), bar.at(140, 4).also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(12) }).at(top = 8)).at(top = 20)
        val page = column(account, sharing, instagram.at(top = 20), card(names("Site support", version), update).at(top = 8),
            link("Licences", R.color.f2) { startActivity(Intent(this, LicencesActivity::class.java)) }.at(WRAP_CONTENT, top = 8, start = 4))
        val scroll = ScrollView(this).apply { addView(page); clipToPadding = false }
        val root = column(line(back.at(48, 48, start = 6), text("Settings", 22, bold = true).at(0, start = 2, weight = 1f)).at(h = 56), scroll.at(MATCH_PARENT, 0, weight = 1f))
        setContentView(root)
        clearOfBars(root) { l, t, r, b -> root.setPadding(l, t + dp(8), r, 0); scroll.setPadding(dp(16), dp(8), dp(16), b + dp(24)) }
        showVersion()
    }

    override fun onStart() { super.onStart(); Library.listeners += listener; Library.watch(true); shown = null; show() }
    override fun onStop() { super.onStop(); Library.listeners -= listener; Library.watch(false) }
    @Deprecated("Deprecated in Java") override fun onActivityResult(code: Int, result: Int, data: Intent?) { if (code == MainActivity.SIGN_IN && result == RESULT_OK) Library.signIn(data) }

    private fun card(vararg views: View) = line(*views).apply { background = shape(R.color.card, 16); minimumHeight = dp(72); setPadding(dp(16), dp(10), dp(4), dp(10)) }
    private fun names(title: String, sub: View?) = column(text(title, 16, lines = 2)).apply { if (sub != null) addView(sub.at(top = 3)) }.at(0, weight = 1f)

    private fun toggle(name: String, sub: String?, now: Boolean, set: (Boolean) -> Unit): View {
        val t = Toggle(this, now)
        return card(names(name, sub?.let { text(it, 13, R.color.f3) }), t.at(48, 30).also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(12) }).apply {
            fun say() = say(listOfNotNull(name, sub).joinToString(", "), Switch::class.java, t.on)
            press(16) { t.on = !t.on; say(); set(t.on) }; say()
        }
    }

    private fun show() {
        val on = Library.signedIn; val insta = Instagram.signedIn(this); val name = Library.cloud.accountName; val email = Library.cloud.accountEmail
        val next = "$on $insta $name $email"
        wifi.visibility = if (Library.sharing) View.VISIBLE else View.GONE
        sharing.visibility = if (on && !Library.closed) View.VISIBLE else View.GONE
        if (next == shown) return
        shown = next
        account.removeAllViews(); instagram.removeAllViews()
        if (on) {
            val who = name?.ifBlank { null } ?: email.orEmpty()
            account.addView(text(who.take(1).uppercase(), 17, R.color.onsoft, true).apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_CENTER; background = shape(R.color.soft, 20); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }.at(40, 40))
            account.addView(column(text(who, 16), text(email.orEmpty(), 13, R.color.f3).at(top = 3)).at(0, start = 12, weight = 1f))
            account.addView(link("Sign out") { Library.cloud.signOut() })
            space()
        } else { account.addView(names("My Apps", text("Not signed in", 13, R.color.f3))); account.addView(link("Sign in") { MainActivity.signIn(this) }) }
        instagram.addView(names("Instagram", text(if (insta) "Signed in on this phone" else "Not signed in", 13, R.color.f3)))
        instagram.addView(if (insta) link("Sign out") { Instagram.signOut(this); show() } else link("Sign in") { @Suppress("DEPRECATION") startActivityForResult(Intent(this, SignInActivity::class.java), 2) })
    }
    private fun space() = Library.space { s ->
        if (s == null) { used.text = "No connection"; return@space }
        fun gb(b: Long) = "%.1f".format(Locale.US, b / 1073741824.0).removeSuffix(".0")
        used.text = "${gb(s.used)} of ${gb(s.limit)} GB"; bar.value = if (s.limit > 0) (s.used.toFloat() / s.limit).coerceIn(0f, 1f) else 0f
    }

    private fun showVersion(before: String = "") { thread { val v = runCatching { Engine.prepare(applicationContext); Engine.version(applicationContext) }.getOrNull(); runOnUiThread { version.text = before + (v?.let { "Version $it" } ?: "") } } }

    private fun update() {
        update.isEnabled = false; version.text = "Updating\u2026"
        thread {
            val r = runCatching { Engine.prepare(applicationContext); Engine.update(applicationContext) }
            runOnUiThread {
                update.isEnabled = true
                if (r.isFailure) version.text = "The update didn't work. Check your connection." else showVersion(if (r.getOrThrow()) "Updated. " else "Up to date. ")
            }
        }
    }

    private class Toggle(context: Context, on: Boolean) : View(context) {
        var on = on; set(v) { field = v; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val w = width.toFloat(); val right = on != (layoutDirection == LAYOUT_DIRECTION_RTL)
            paint.color = context.getColor(if (on) R.color.ac else R.color.line); c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
            paint.color = context.getColor(if (on) R.color.on else R.color.f3); c.drawCircle(if (right) w - h / 2 else h / 2, h / 2, h * 11 / 30, paint)
        }
    }
}
