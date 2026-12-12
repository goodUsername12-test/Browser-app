package com.fable.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.fable.browser.data.prefs.SettingsStore
import com.fable.browser.engine.ContentBlocker
import com.fable.browser.engine.FableBatteryGovernor
import com.fable.browser.engine.FablePrivacyPolicy
import com.fable.browser.engine.FableUnifiedEngine
import com.fable.browser.util.HighRefreshRateEnforcer
import com.fable.browser.util.HttpAuthority
import dagger.hilt.android.AndroidEntryPoint
import java.io.ByteArrayInputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** A normal-profile WebView, independent of the hybrid page bootstrap and archive pipeline. */
@AndroidEntryPoint
class CleanGameActivity : ComponentActivity() {
    @Inject lateinit var preferences: SettingsStore
    @Inject lateinit var blocker: ContentBlocker
    private var game: WebView? = null
    @Volatile private var filter = true
    private data class Options(val rate: Int, val blockCookies: Boolean, val filter: Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FableBatteryGovernor.init(applicationContext)
        onBackPressedDispatcher.addCallback(this) {
            val current = game
            if (current != null && current.canGoBack()) current.goBack() else finish()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                combine(preferences.settings, FableBatteryGovernor.snapshot) { prefs, power ->
                    Options(
                        HighRefreshRateEnforcer.requestedHz(prefs, power, gaming = true),
                        prefs.blockThirdPartyCookies,
                        prefs.adBlockEnabled && prefs.hybridGeckoAdBlock && prefs.blinkPrivacyParity &&
                            !FablePrivacyPolicy.isAdBlockAllowedSite(HOST, prefs)
                    )
                }.distinctUntilChanged().collect { options ->
                    if (isFinishing || isDestroyed) return@collect
                    filter = options.filter
                    val first = game == null
                    val view = game ?: createGameView().also { game = it; setContentView(it) }
                    CookieManager.getInstance().setAcceptThirdPartyCookies(view, !options.blockCookies)
                    HighRefreshRateEnforcer.applyCustomRateToWindow(this@CleanGameActivity, options.rate.toFloat())
                    if (first) view.loadUrl("https://$HOST/")
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createGameView(): WebView = WebView(this).apply {
        keepScreenOn = true
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            offscreenPreRaster = false
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame && !allowed(request.url)

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.isForMainFrame) return if (allowed(request.url)) null else blocked()
                if (!filter) return null
                val url = request.url.toString()
                if (HttpAuthority.samePlainHost(url, HOST)) return null
                return if (blocker.shouldBlock(url, HOST)) blocked() else null
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (game === view) {
                    disposeGame()
                    Toast.makeText(this@CleanGameActivity, "Game renderer stopped. Reopen from a new tab.", Toast.LENGTH_LONG).show()
                    finish()
                }
                return true
            }
        }
    }

    private fun allowed(uri: Uri): Boolean = uri.scheme == "https" &&
        (uri.host == HOST || uri.host == "www.$HOST") && uri.userInfo == null &&
        (uri.port == -1 || uri.port == 443)

    private fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
        emptyMap(), ByteArrayInputStream(ByteArray(0)))

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onResume() {
        super.onResume()
        game?.onResume()
    }

    override fun onPause() {
        game?.onPause()
        FableUnifiedEngine.scheduleCookieFlush()
        super.onPause()
    }

    private fun disposeGame() {
        val view = game ?: return
        game = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    override fun onDestroy() {
        disposeGame()
        super.onDestroy()
    }

    companion object {
        private const val HOST = "bloxd.io"
        fun start(context: Context) = context.startActivity(Intent(context, CleanGameActivity::class.java))
    }
}
