package com.fable.localbloxd

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Launching the app or playing locally must not open the online site. */
class Launcher : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(20))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(19, 50, 65), Color.rgb(13, 24, 46)))
        }
        fun line(value: String, size: Float, bold: Boolean = false) {
            panel.addView(TextView(this).apply {
                text = value
                textSize = size
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(5))
                setTextColor(if (bold) Color.WHITE else Color.rgb(183, 211, 223))
                if (bold) setTypeface(typeface, Typeface.BOLD)
            })
        }
        fun choice(label: String, primary: Boolean, action: () -> Unit) {
            val button = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (primary) Color.rgb(13, 43, 45) else Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (primary) Color.rgb(106, 227, 182) else Color.rgb(49, 76, 119))
                }
                setOnClickListener { action() }
            }
            val width = minOf(dp(395), (resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(160)))
            panel.addView(button, LinearLayout.LayoutParams(width, dp(54)).apply { topMargin = dp(10) })
        }
        line("Local Bloxd", 31f, true)
        line("Choose how to play", 15f)
        choice("Play offline", true) { startActivity(Intent(this, LocalBloxdActivity::class.java)) }
        line("Peaceful • This phone hosts and saves your world", 13f)
        choice("Play online", false) { Online.open(this) }
        line("Official site • Internet required • Separate saves", 13f)
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(panel) })
    }
}

/** The live site never receives the offline activity's interfaces, workers, storage or URL handlers. */
class Online : Activity() {
    private var page: WebView? = null
    companion object {
        private const val SITE = "https://bloxd.io/"
        private var initialized = false
        fun open(host: Activity) {
            if (Build.VERSION.SDK_INT >= 28) host.startActivity(Intent(host, Online::class.java))
            else browser(host)
        }
        private fun browser(host: Activity) {
            runCatching { host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SITE))) }
                .onFailure { Toast.makeText(host, "No browser installed.", Toast.LENGTH_LONG).show() }
        }
    }
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Build.VERSION.SDK_INT < 28 || !Application.getProcessName().endsWith(":official")) {
            browser(this)
            finish()
            return
        }
        try {
            if (!initialized) {
                WebView.setDataDirectorySuffix("official")
                initialized = true
            }
            val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
            val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun button(label: String, action: () -> Unit) {
                bar.addView(Button(this).apply {
                    text = label
                    isAllCaps = false
                    setOnClickListener { action() }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            button("Back to modes") { finish() }
            button("Reload") { page?.reload() }
            button("Use browser") { browser(this) }
            wrap.addView(bar)
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            wrap.addView(progress, -1, 6)
            val web = WebView(this)
            page = web
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
                setSupportMultipleWindows(false)
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val uri = request.url
                    if (uri.scheme != "https" || uri.userInfo != null || uri.port !in listOf(-1, 443)) return true
                    if (!request.isForMainFrame) return false
                    val host = uri.host?.lowercase() ?: return true
                    return host != "bloxd.io" && !host.endsWith(".bloxd.io")
                }
            }
            web.webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, value: Int) {
                    progress.progress = value
                    progress.visibility = if (value >= 100) View.GONE else View.VISIBLE
                }
            }
            wrap.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
            setContentView(wrap)
            web.loadUrl(SITE)
        } catch (_: RuntimeException) {
            Toast.makeText(this, "Opening the official site in your browser.", Toast.LENGTH_SHORT).show()
            browser(this)
            finish()
        }
    }
    override fun onPause() { page?.onPause(); super.onPause() }
    override fun onResume() { super.onResume(); page?.onResume() }
    override fun onDestroy() {
        page?.let { it.stopLoading(); (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        page = null
        super.onDestroy()
    }
}
