package com.arafeh.downloader

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/** Instagram's own sign-in page. The app reads nothing from it; it only waits for the page to be signed in. */
class SignInActivity : Activity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled") // the page doesn't work without it
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val address = text("", 16, bold = true)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            settings.allowFileAccess = false; settings.allowContentAccess = false; settings.setGeolocationEnabled(false)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = !(r.url.scheme == "https" && ours(r.url.host))
                override fun onPageStarted(v: WebView, url: String?, icon: Bitmap?) { address.text = android.net.Uri.parse(url.orEmpty()).host; check() }
                override fun onPageFinished(v: WebView, url: String?) = check()
                override fun doUpdateVisitedHistory(v: WebView, url: String?, again: Boolean) = check()
            }
        }
        val close = FrameLayout(this).apply { addView(icon(R.drawable.ic_close, R.color.fg, 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)); press(24) { finish() }; say("Close", android.widget.Button::class.java) }
        val root = column(line(close.at(48, 48), address.at(0, start = 8, weight = 1f)).at(h = 56).apply { setPadding(dp(8), 0, dp(16), 0) }, web.at(MATCH_PARENT, 0, weight = 1f))
        setContentView(root)
        clearOfBars(root) { l, t, r, b -> root.setPadding(l, t, r, b) }
        if (state == null) Instagram.clearPage()
        web.loadUrl("https://www.instagram.com/accounts/login/")
    }

    private fun ours(host: String?) = host != null && (host == "instagram.com" || host.endsWith(".instagram.com"))
    private fun check() { if (!isFinishing && Instagram.keep(this)) { setResult(RESULT_OK); finish() } }
    @Deprecated("Deprecated in Java") override fun onBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
    override fun onDestroy() { (web.parent as? android.view.ViewGroup)?.removeView(web); web.destroy(); if (isFinishing) Instagram.clearPage(); super.onDestroy() }
}
