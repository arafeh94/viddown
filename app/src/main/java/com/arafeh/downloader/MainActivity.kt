package com.arafeh.downloader

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.concurrent.thread

/** The page behind the icon: paste a link, update, sign out. */
class MainActivity : Activity() {
    private lateinit var field: EditText
    private lateinit var wrong: View
    private lateinit var version: android.widget.TextView
    private lateinit var update: android.widget.TextView
    private lateinit var account: LinearLayout

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        field = EditText(this).apply {
            id = 1; hint = "Paste a link"; textSize = 16f; setTextColor(getColor(R.color.fg)); setHintTextColor(getColor(R.color.f3)); background = shape(R.color.card, 16); setPadding(dp(16), dp(14), dp(16), dp(14))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_MULTI_LINE; maxLines = 4
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        wrong = text("No video link here", 14, R.color.bad).at(top = 8).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        version = text("", 13, R.color.f3)
        update = link("Update") { update() }
        account = line(column(text("Instagram", 16), text("Signed in on this phone", 13, R.color.f3).at(top = 2)).at(0, weight = 1f), link("Sign out") { Instagram.signOut(this); showAccount() })
        val card = { v: View -> v.apply { background = shape(R.color.card, 16); setPadding(dp(16), dp(10), dp(4), dp(10)) } }
        val page = column(
            text("VidDown", 28, bold = true),
            text("Videos from YouTube, TikTok and Instagram", 15, R.color.f2, lines = 2).at(top = 6),
            field.at(top = 24), wrong,
            buttons(button("Paste", false) { paste() }, button("Download") { go() }).at(top = 12),
            card(line(column(text("Site support", 16), version.at(top = 2)).at(0, weight = 1f), update)).at(top = 32),
            card(account).at(top = 12),
            link("Licences", R.color.f2) { startActivity(Intent(this, LicencesActivity::class.java)) }.at(WRAP_CONTENT, top = 12).also { (it.layoutParams as LinearLayout.LayoutParams).marginStart = dp(4) })
        val root = ScrollView(this).apply { addView(page); isFillViewport = true; clipToPadding = false }
        setContentView(root)
        clearOfBars(root) { l, t, r, b -> root.setPadding(l + dp(20), t + dp(32), r + dp(20), b + dp(24)) }
        showVersion()
    }

    override fun onResume() { super.onResume(); showAccount() }
    private fun showAccount() { account.visibility = if (Instagram.signedIn(this)) View.VISIBLE else View.GONE }

    private fun paste() {
        val t = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)
        if (!t.isNullOrBlank()) { field.setText(t); field.setSelection(field.length()); wrong.visibility = View.GONE }
    }

    private fun go() {
        val t = field.text.toString()
        val any = Links.find(t).isNotEmpty()
        wrong.visibility = if (any) View.GONE else View.VISIBLE
        if (any) startActivity(Intent(this, PanelActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, t))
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
}
