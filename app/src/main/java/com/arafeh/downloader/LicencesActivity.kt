package com.arafeh.downloader

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.ScrollView

/** What the app is made of, and the licence it is under. */
class LicencesActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        fun read(id: Int) = resources.openRawResource(id).use { it.reader().readText().replace("\r", "").trim() }
        val back = FrameLayout(this).apply { addView(icon(R.drawable.ic_back, R.color.fg, 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)); press(24) { finish() }; say("Back", android.widget.Button::class.java) }
        val body = column(text(read(R.raw.components), 15, R.color.f2, lines = Int.MAX_VALUE).apply { ellipsize = null; setLineSpacing(0f, 1.25f) },
            text(read(R.raw.gpl), 12, R.color.f3, lines = Int.MAX_VALUE).apply { ellipsize = null }.at(top = 28)).apply { setPadding(dp(20), dp(8), dp(20), dp(24)) }
        val root = column(line(back.at(48, 48), text("Licences", 20, bold = true).at(0, start = 4, weight = 1f)).at(h = 56).apply { setPadding(dp(8), 0, dp(16), 0) }, ScrollView(this).apply { addView(body) }.at(MATCH_PARENT, 0, weight = 1f))
        setContentView(root)
        clearOfBars(root) { l, t, r, b -> root.setPadding(l, t, r, b) }
    }
}
