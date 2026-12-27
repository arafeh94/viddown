package com.arafeh.downloader

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout

/** A panel from the bottom, over the page it belongs to. */
class Sheet(context: Context) : Dialog(context, R.style.Panel) {
    val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; isClickable = true
        background = GradientDrawable().apply { setColor(context.getColor(R.color.bg)); val r = context.dp(28).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        addView(View(context).apply { background = context.shape(R.color.f3, 2) }, LinearLayout.LayoutParams(context.dp(36), context.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = context.dp(12) })
    }
    private val root = FrameLayout(context).apply {
        setBackgroundColor(0x8C000000.toInt()); setOnClickListener { leave() }
        addView(body, FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels, context.dp(560)), WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
    }
    private var leaving = false

    override fun show() {
        setContentView(root)
        val w = window!!; w.setLayout(MATCH_PARENT, MATCH_PARENT)
        if (Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false) else @Suppress("DEPRECATION") run { w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN }
        root.setOnApplyWindowInsetsListener { _, i ->
            val b = if (Build.VERSION.SDK_INT >= 30) i.getInsets(WindowInsets.Type.systemBars()).bottom else @Suppress("DEPRECATION") i.systemWindowInsetBottom
            body.setPadding(context.dp(20), 0, context.dp(20), b + context.dp(12)); i
        }
        root.alpha = 0f; root.animate().alpha(1f).setDuration(180)
        body.post { body.translationY = body.height.toFloat(); body.animate().translationY(0f).setDuration(220) }
        super.show()
    }

    fun leave() {
        if (leaving) return
        leaving = true; root.animate().alpha(0f).setDuration(140)
        body.animate().translationY(body.height.toFloat()).setDuration(140).withEndAction { if (isShowing) runCatching { dismiss() } }
    }
    @Deprecated("Deprecated in Java") override fun onBackPressed() = leave()
}
