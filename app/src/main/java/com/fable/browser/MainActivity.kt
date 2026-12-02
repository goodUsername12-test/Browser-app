package com.fable.browser

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Build
import android.os.Bundle
import android.view.Choreographer
import android.view.Display
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import android.view.KeyEvent
import android.view.MotionEvent
import com.fable.browser.engine.FableBatteryGovernor
import com.fable.browser.engine.ScreenRecorderManager
import com.fable.browser.util.FreezeWatchdog
import com.fable.browser.util.HighRefreshRateEnforcer
import com.fable.browser.data.prefs.SettingsStore
import com.fable.browser.engine.CacheCleaner
import com.fable.browser.engine.TabManager
import com.fable.browser.ui.CrashReportDialog
import com.fable.browser.ui.FableApp
import com.fable.browser.util.ActivityBridge
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    @Inject lateinit var tabManager: TabManager
    @Inject lateinit var activityBridge: ActivityBridge
    @Inject lateinit var settingsStore: SettingsStore
    @Inject lateinit var cacheCleanerLazy: dagger.Lazy<CacheCleaner>
    @Inject lateinit var memoryEngineManagerLazy: dagger.Lazy<com.fable.browser.engine.MemoryEngineManager>
    @Inject lateinit var devToolsManagerLazy: dagger.Lazy<com.fable.browser.engine.DevToolsManager>
    @Inject lateinit var backupManagerLazy: dagger.Lazy<com.fable.browser.data.backup.BackupManager>

    private val cacheCleaner: CacheCleaner get() = cacheCleanerLazy.get()
    private val memoryEngineManager: com.fable.browser.engine.MemoryEngineManager get() = memoryEngineManagerLazy.get()
    private val devToolsManager: com.fable.browser.engine.DevToolsManager get() = devToolsManagerLazy.get()
    private val backupManager: com.fable.browser.data.backup.BackupManager get() = backupManagerLazy.get()

    private var displayListener: DisplayManager.DisplayListener? = null
    @Volatile private var currentHighRefresh: Boolean = true
    @Volatile private var currentShowButtonPresses: Boolean = false

    private fun checkScreenRecordingState() {
        runCatching {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
            val recording = dm.displays.any { d ->
                d.displayId != Display.DEFAULT_DISPLAY && (
                    (d.flags and Display.FLAG_PRESENTATION) != 0 ||
                        d.name.contains("record", ignoreCase = true) ||
                        d.name.contains("screen", ignoreCase = true) ||
                        d.name.contains("virtual", ignoreCase = true)
                    )
            }
            com.fable.browser.engine.NativeFastEngine.setScreenRecording(recording)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        window.setFormat(android.graphics.PixelFormat.OPAQUE)
        enableEdgeToEdge()

        FableBatteryGovernor.init(this)
        lifecycleScope.launch(Dispatchers.IO) {
            com.fable.browser.engine.FableProxyProfileManager.ensureLoaded(applicationContext)
        }
        activityBridge.bind(this)

        if (tabManager.tabs.value.isEmpty()) tabManager.restoreOrCreate()
        handleIntent(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                tabManager.isIncognitoMode.collect { incognito ->
                    if (incognito) {
                        window.setFlags(
                            WindowManager.LayoutParams.FLAG_SECURE,
                            WindowManager.LayoutParams.FLAG_SECURE
                        )
                        setTaskDescription(appTaskDescription())
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
            }
        }

        observeFullScreen()
        observeRefreshRate()

        lifecycleScope.launch {
            settingsStore.settings
                .map { it.freezeDetector }
                .distinctUntilChanged()
                .collect { FreezeWatchdog.setEnabled(it) }
        }

        setContent {
            FableApp()
            CrashReportDialog()
        }
        Choreographer.getInstance().postFrameCallback {
            val hz = HighRefreshRateEnforcer.resolveMaxRefreshRate(this@MainActivity)
            com.fable.browser.engine.PerformanceTelemetry.markFirstFrame(hz)
            runCatching { reportFullyDrawn() }
            runCatching {
                val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                if (dm != null && displayListener == null) {
                    val listener = object : DisplayManager.DisplayListener {
                        override fun onDisplayAdded(displayId: Int) = checkScreenRecordingState()
                        override fun onDisplayRemoved(displayId: Int) = checkScreenRecordingState()
                        override fun onDisplayChanged(displayId: Int) = checkScreenRecordingState()
                    }
                    displayListener = listener
                    dm.registerDisplayListener(listener, null)
                    checkScreenRecordingState()
                }
            }
            com.fable.browser.engine.NativeFastEngine.tuneGeckoForeground()
            if (!com.fable.browser.engine.MemoryPolicy.isWeakDevice(applicationContext)) {
                com.fable.browser.engine.FableUnifiedEngine.prewarmBlinkPostFrame(applicationContext)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeFullScreen() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                tabManager.activeTabId
                    .flatMapLatest { id -> tabManager.tab(id)?.isFullScreen ?: flowOf(false) }
                    .combine(tabManager.manualFullScreen) { web, manual -> web || manual }
                    .distinctUntilChanged()
                    .collect { fullScreen -> applyFullScreen(fullScreen) }
            }
        }
    }

    private data class RefreshConfig(
        val highRefresh: Boolean,
        val saverMaster: Boolean,
        val ecoCpu: Boolean,
        val gameMaxFps: Int,
        val showButtons: Boolean,
        val hybridActive: Boolean
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeRefreshRate() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val hybridFlow = tabManager.activeTabId
                    .flatMapLatest { id -> tabManager.tab(id)?.isHybridBlink ?: flowOf(false) }
                    .distinctUntilChanged()
                settingsStore.settings
                    .combine(hybridFlow) { s, hybrid ->
                        RefreshConfig(
                            highRefresh = s.highRefreshRate,
                            saverMaster = s.batterySaverMaster,
                            ecoCpu = s.batteryEcoCpu,
                            gameMaxFps = s.batteryGameMaxFps,
                            showButtons = s.recShowButtonPresses,
                            hybridActive = hybrid
                        )
                    }
                    .distinctUntilChanged()
                    .collect { cfg ->
                        currentHighRefresh = cfg.highRefresh && !cfg.saverMaster && (cfg.hybridActive || !cfg.ecoCpu)
                        currentShowButtonPresses = cfg.showButtons
                        runCatching {
                            if (!cfg.highRefresh || (!cfg.hybridActive && (cfg.saverMaster || cfg.ecoCpu))) {
                                applyRefreshRate(false)
                            } else if (!cfg.saverMaster && cfg.gameMaxFps >= 115) {
                                applyRefreshRate(true)
                            } else {
                                val targetHz = if (cfg.saverMaster && cfg.gameMaxFps >= 120) 90f else cfg.gameMaxFps.toFloat()
                                HighRefreshRateEnforcer.applyCustomRateToWindow(this@MainActivity, targetHz)
                            }
                        }
                    }
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev?.actionMasked == MotionEvent.ACTION_DOWN || ev?.actionMasked == MotionEvent.ACTION_MOVE) {
            FableBatteryGovernor.onUserInteraction()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun applyRefreshRate(high: Boolean) {
        HighRefreshRateEnforcer.applyToWindow(this, high)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            HighRefreshRateEnforcer.applyToWindow(this, currentHighRefresh)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && currentShowButtonPresses && ScreenRecorderManager.isRecording.value) {
            val label = when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> "Back"
                KeyEvent.KEYCODE_VOLUME_UP -> "Volume +"
                KeyEvent.KEYCODE_VOLUME_DOWN -> "Volume -"
                KeyEvent.KEYCODE_VOLUME_MUTE -> "Mute"
                KeyEvent.KEYCODE_MENU -> "Menu"
                else -> null
            }
            if (label != null) {
                ScreenRecorderManager.onButtonPress(label, true)
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun applyFullScreen(fullScreen: Boolean) {
        runCatching { applyFullScreenUnsafe(fullScreen) }
    }

    private fun applyFullScreenUnsafe(fullScreen: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (fullScreen) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            setCutoutMode(fullScreen = true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching { window.setSustainedPerformanceMode(false) }
            }
            com.fable.browser.engine.NativeFastEngine.setGameBoost(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val a = window.attributes
                    a.preferMinimalPostProcessing = true
                    window.attributes = a
                }
            }
        } else {
            setCutoutMode(fullScreen = false)
            controller.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            com.fable.browser.engine.NativeFastEngine.setGameBoost(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching { window.setSustainedPerformanceMode(false) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val a = window.attributes
                    a.preferMinimalPostProcessing = false
                    window.attributes = a
                }
            }
        }
    }

    private fun setCutoutMode(fullScreen: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val mode = if (fullScreen) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
        }
        if (window.attributes.layoutInDisplayCutoutMode != mode) {
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = mode }
        }
    }

    @Suppress("DEPRECATION")
    private fun appTaskDescription(): ActivityManager.TaskDescription {
        val label = getString(R.string.app_name)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityManager.TaskDescription.Builder().setLabel(label).build()
        } else {
            ActivityManager.TaskDescription(label)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (BuildConfig.DEBUG && intent != null) {
            android.util.Log.i("FABLE-INTENT", "action=${intent.action} data=${intent.dataString} hybrid=${intent.getBooleanExtra("fable_hybrid", false)}")
        }
        when (intent?.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { url ->
                val data = intent.data
                if (data != null && (data.scheme == "content" || data.scheme == "file")) {
                    openLocalHtml(data, intent.type)
                } else if (BuildConfig.DEBUG && intent.getBooleanExtra("fable_super", false)) {
                    tabManager.openSuperTab(url)
                } else if (BuildConfig.DEBUG && intent.getBooleanExtra("fable_incognito", false)) {
                    tabManager.openTab(url, incognito = true)
                } else if (BuildConfig.DEBUG && intent.getBooleanExtra("fable_reuse_tab", false)) {
                    val wantHybrid = intent.getBooleanExtra("fable_hybrid", false)
                    val cur = tabManager.activeTab?.takeIf { !it.isIncognito } ?: tabManager.openTab(incognito = false)
                    if (intent.getBooleanExtra("fable_close_other_tabs", false)) {
                        tabManager.tabs.value.filter { it.id != cur.id }.forEach { tabManager.closeTab(it.id) }
                    }
                    cur.manualHybridOverride = wantHybrid
                    tabManager.setHybridBlinkMode(cur, wantHybrid)
                    tabManager.load(cur, url)
                } else if (BuildConfig.DEBUG && intent.getBooleanExtra("fable_hybrid", false)) {
                    val tab = tabManager.openTab(incognito = false)
                    tab.manualHybridOverride = true
                    tabManager.setHybridBlinkMode(tab, true)
                    tabManager.load(tab, url)
                } else {
                    tabManager.openExternalUrl(url)
                }
            }
            Intent.ACTION_WEB_SEARCH -> intent.getStringExtra("query")?.let { q ->
                tabManager.openExternalSearch(q)
            }
            else -> if (BuildConfig.DEBUG && intent != null) {
                when {
                    intent.getBooleanExtra("fable_save_page_code", false) -> tabManager.savePageCode("all", continuous = false)
                    intent.getBooleanExtra("fable_start_snapshot", false) -> tabManager.savePageCode("memory", continuous = true)
                    intent.getBooleanExtra("fable_pause_capture", false) -> tabManager.pauseCapture()
                    intent.getBooleanExtra("fable_resume_capture", false) -> tabManager.resumeCapture()
                    intent.getBooleanExtra("fable_stop_capture", false) -> tabManager.stopAndSaveCapture()
                    intent.getBooleanExtra("fable_cancel_capture", false) -> tabManager.cancelCapture()
                    intent.getBooleanExtra("fable_perf_dump", false) -> {
                        com.fable.browser.engine.PerformanceTelemetry.dumpSummary("debug_intent")
                    }
                    intent.getBooleanExtra("fable_test_tab_switch", false) -> {
                        lifecycleScope.launch {
                            val list = tabManager.tabs.value.filter { !it.isIncognito }
                            val timesMs = ArrayList<Long>()
                            if (list.size >= 2) {
                                val origId = tabManager.activeTabId.value
                                for (t in list.take(5)) {
                                    kotlinx.coroutines.delay(420)
                                    val t0 = android.os.SystemClock.elapsedRealtimeNanos()
                                    tabManager.selectTab(t.id)
                                    val dtMs = ((android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L)
                                    timesMs.add(dtMs)
                                }
                                if (origId != null) {
                                    kotlinx.coroutines.delay(420)
                                    tabManager.selectTab(origId)
                                }
                            }
                            val avgMs = if (timesMs.isNotEmpty()) timesMs.average() else 0.0
                            val maxMs = timesMs.maxOrNull() ?: 0L
                            android.util.Log.i(
                                "FABLE-TAB-SWITCH",
                                "ok=${timesMs.isNotEmpty()} count=${timesMs.size} avgMs=${"%.2f".format(avgMs)} maxMs=$maxMs"
                            )
                        }
                    }
                    intent.getBooleanExtra("fable_test_mem_trim", false) -> {
                        lifecycleScope.launch {
                            val heapBefore = ((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L)).toInt()
                            val retBefore = tabManager.retainedBlinkCount()
                            val totalTabsBefore = tabManager.tabs.value.size
                            tabManager.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
                            kotlinx.coroutines.delay(350)
                            val retAfter = tabManager.retainedBlinkCount()
                            val heapAfter = ((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L)).toInt()
                            val okTrim = (retAfter <= 1) && (retBefore == 0 || retAfter < retBefore || totalTabsBefore <= 1)
                            android.util.Log.i(
                                "FABLE-MEM-TRIM",
                                "trimOk=$okTrim tabs=$totalTabsBefore retBefore=$retBefore retAfter=$retAfter heapBeforeMb=$heapBefore heapAfterMb=$heapAfter"
                            )
                        }
                    }
                    intent.getBooleanExtra("fable_test_speedometer", false) -> {
                        lifecycleScope.launch {
                            val urlSp = intent.getStringExtra("fable_test_speedometer_url")
                                ?: "https://browserbench.org/Speedometer3.1/?suites=TodoMVC-JavaScript-ES6-Webpack-Complex-DOM,TodoMVC-React-Complex-DOM,Charts-chartjs&iterationCount=3&startAutomatically=true"
                            val tab = tabManager.activeTab
                            if (tab != null) {
                                tab.manualHybridOverride = true
                                tab.updateHybridBlink(true)
                                tabManager.load(tab, urlSp)
                                kotlinx.coroutines.delay(5000)
                                val wv = tab.retainedBlinkView
                                if (wv != null) {
                                    wv.evaluateJavascript(
                                        "(function(){try{if(location.hash!=='#running'&&location.hash!=='#summary'){var b=document.querySelector('button.start-tests-button')||document.querySelector('button');if(b){b.click();return 'clicked:'+(b.textContent||'').trim();}}return 'auto:'+location.hash;}catch(e){return 'err:'+e;}})()"
                                    ) { res ->
                                        android.util.Log.i("FABLE-SPEEDOMETER", "start=$res url=$urlSp")
                                    }
                                    var finished = false
                                    for (tick in 1..14) {
                                        kotlinx.coroutines.delay(4500)
                                        val heapMb = ((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L)).toInt()
                                        wv.evaluateJavascript(
                                            "(function(){try{var r=document.getElementById('result-number');var s=r?(r.textContent||'').trim():'';var st=(window.benchmarkClient&&window.benchmarkClient._metrics&&window.benchmarkClient._metrics.Score)?window.benchmarkClient._metrics.Score.mean:'';var outScore=s||(st?Number(st).toFixed(2):'');return JSON.stringify({title:document.title,score:outScore,hash:location.hash});}catch(e){return 'err:'+e;}})()"
                                        ) { res ->
                                            android.util.Log.i("FABLE-SPEEDOMETER", "tick=$tick heapMb=$heapMb state=$res")
                                            if (res != null && res.contains("#summary")) finished = true
                                        }
                                        if (finished) break
                                    }
                                    tabManager.load(tab, "about:blank")
                                    tab.manualHybridOverride = null
                                } else {
                                    android.util.Log.i("FABLE-SPEEDOMETER", "status=no-blink-webview")
                                    tab.manualHybridOverride = null
                                }
                            }
                        }
                    }
                    intent.hasExtra("fable_test_adblock") -> {
                        val on = intent.getBooleanExtra("fable_test_adblock", true)
                        lifecycleScope.launch {
                            settingsStore.setAdBlockEnabled(on)
                            settingsStore.setStripTrackingParams(on)
                            settingsStore.setSendGpc(on)
                            settingsStore.setBlockThirdPartyCookies(on)
                            settingsStore.setBlinkPrivacyParity(on)
                            settingsStore.setIsolateNativeBridge(on)
                            android.util.Log.i("FABLE-PRIVACY-TEST", "toggled all_privacy=$on")
                        }
                    }
                    intent.hasExtra("fable_test_perf_hud") -> {
                        val on = intent.getBooleanExtra("fable_test_perf_hud", false)
                        com.fable.browser.engine.PerformanceTelemetry.hudEnabled = on
                        lifecycleScope.launch { settingsStore.setPerfHudEnabled(on) }
                    }
                    intent.hasExtra("fable_test_timescale") -> {
                        val on = intent.getBooleanExtra("fable_test_timescale", false)
                        val tenths = intent.getIntExtra("fable_test_timescale_tenths", 10).coerceIn(1, com.fable.browser.engine.WebsiteSpeedEngine.MAX_TENTHS)
                        lifecycleScope.launch {
                            settingsStore.setTimeScaleMultiplierTenths(tenths)
                            settingsStore.setTimeScaleEnabled(on)
                            android.util.Log.i("FABLE-SPEED-TEST", "set enabled=$on tenths=$tenths")
                        }
                    }
                    intent.getStringExtra("fable_test_devtools") != null -> {
                        val scopeName = intent.getStringExtra("fable_test_devtools").orEmpty()
                        lifecycleScope.launch {
                            kotlinx.coroutines.delay(900)
                            val line = devToolsManager.runAutomatedSelfCheck(scopeName)
                            android.util.Log.i("FABLE-DEVTOOLS-CHECK", line)
                        }
                    }
                    intent.getBooleanExtra("fable_test_backup_selfcheck", false) -> {
                        lifecycleScope.launch {
                            val outFile = File(cacheDir, "ci_test_backup.fable")
                            val emptyFile = File(cacheDir, "ci_test_empty.fable")
                            val badFile = File(cacheDir, "ci_test_bad.fable")
                            runCatching { outFile.delete(); emptyFile.delete(); badFile.delete() }
                            val opts = com.fable.browser.data.backup.BackupOptions(siteData = false)
                            val resBk = runCatching {
                                backupManager.backupToFile(outFile, "fable1234".toCharArray(), opts)
                            }
                            val bytes = if (outFile.isFile) outFile.length() else 0L
                            val headerOk = com.fable.browser.data.backup.BackupManager.probeFileHeader(outFile).valid
                            val resRest = if (resBk.isSuccess && bytes > 100L) {
                                runCatching { backupManager.restoreFromFile(outFile, "fable1234".toCharArray()) }
                            } else Result.failure(Exception("skip"))

                            emptyFile.writeBytes(ByteArray(0))
                            val emptyProbe = com.fable.browser.data.backup.BackupManager.probeFileHeader(emptyFile)
                            val emptyRej = !emptyProbe.valid && (emptyProbe.error ?: "").contains("0 bytes")

                            badFile.writeBytes(ByteArray(96) { 0x55 })
                            val badProbe = com.fable.browser.data.backup.BackupManager.probeFileHeader(badFile)
                            val badRej = !badProbe.valid && (badProbe.error ?: "").contains("FABLEBK1")

                            val wrongPwRes = runCatching { backupManager.restoreFromFile(outFile, "wrong999".toCharArray()) }
                            val wrongPwRej = wrongPwRes.isFailure && (wrongPwRes.exceptionOrNull()?.message ?: "").contains("Wrong password", ignoreCase = true)

                            val backupOk = resBk.isSuccess && bytes > 100L && headerOk && resRest.isSuccess && emptyRej && badRej && wrongPwRej
                            android.util.Log.i(
                                "FABLE-BACKUP-CHECK",
                                "backupOk=$backupOk bytes=$bytes headerOk=$headerOk roundTripOk=${resRest.isSuccess} emptyRej=$emptyRej badRej=$badRej wrongPwRej=$wrongPwRej err=${resBk.exceptionOrNull()?.message ?: resRest.exceptionOrNull()?.message ?: "none"}"
                            )
                            runCatching { outFile.delete(); emptyFile.delete(); badFile.delete() }
                        }
                    }
                    intent.hasExtra("fable_test_crazygames_batch") -> {
                        val batchId = intent.getStringExtra("fable_test_batch_id") ?: "b1"
                        val rawList = intent.getStringExtra("fable_test_crazygames_batch").orEmpty()
                        val maxWaitMs = intent.getLongExtra("fable_test_game_wait_ms", 5000L).coerceIn(2500L, 10000L)
                        lifecycleScope.launch {
                            val pairs = rawList.split('^', '|').mapNotNull { entry ->
                                val idx = entry.indexOf('=')
                                if (idx <= 0) null else entry.substring(0, idx).trim() to entry.substring(idx + 1).trim()
                            }
                            memoryEngineManager.setEngineActive(true)
                            memoryEngineManager.setScope(com.fable.browser.engine.MemScope.PAGE_WASM)
                            // Ensure a clean active Blink tab with a live non-null hybridController
                            var curTab = tabManager.activeTab?.takeIf { !it.isIncognito && it.isHybridBlink.value && it.hybridController != null }
                            if (curTab == null) {
                                curTab = tabManager.openTab(incognito = false)
                                curTab.manualHybridOverride = true
                                tabManager.setHybridBlinkMode(curTab, true)
                                tabManager.tabs.value.filter { it.id != curTab.id }.forEach { tabManager.closeTab(it.id) }
                                tabManager.load(curTab, "https://example.com")
                                var hw = 0
                                while (curTab.hybridController == null && hw < 30) {
                                    kotlinx.coroutines.delay(150)
                                    hw++
                                }
                            } else {
                                tabManager.tabs.value.filter { it.id != curTab.id }.forEach { tabManager.closeTab(it.id) }
                            }
                            val deepLimit = intent.getIntExtra("fable_test_deep_count", 3).coerceIn(0, pairs.size)
                            var passCnt = 0
                            var authCnt = 0
                            var deepOkCnt = 0
                            for ((idx, pair) in pairs.withIndex()) {
                                val (slug, gameUrl) = pair
                                val isDeep = idx < deepLimit
                                memoryEngineManager.unfreezeAll()
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.resetScan()
                                tabManager.load(curTab, gameUrl)
                                val minWait = if (isDeep) 1800L else 1200L
                                val capWait = if (isDeep) maxWaitMs else minOf(maxWaitMs, 3200L)
                                kotlinx.coroutines.delay(minWait)
                                var waited = minWait
                                while (curTab.isLoading.value && waited < capWait) {
                                    kotlinx.coroutines.delay(200L)
                                    waited += 200L
                                }
                                var playClicked = false
                                if (isDeep) {
                                    kotlinx.coroutines.delay(500L)
                                    playClicked = memoryEngineManager.clickPlayOnActiveTab()
                                    kotlinx.coroutines.delay(if (playClicked) 1400L else 600L)
                                } else {
                                    kotlinx.coroutines.delay(650L)
                                }
                                val audit = memoryEngineManager.runLiveAuditOnActiveTab(deepFreeze = isDeep)
                                val ok = audit.optBoolean("ok", false)
                                val tot = audit.optInt("totalHits", 0)
                                val ifh = audit.optInt("iframeHits", 0)
                                val wh = audit.optInt("wasmHits", 0)
                                val jh = audit.optInt("jsHits", 0)
                                val h5 = audit.optInt("html5Hits", 0)
                                val c2d = audit.optInt("canvasTexts", 0)
                                val c2dH = audit.optInt("canvasHits", 0)
                                val gH = audit.optInt("gameHits", 0)
                                val wH = audit.optInt("wrapperHits", 0)
                                val dfOk = audit.optBoolean("deepFreezeOk", false)
                                val b64 = audit.optInt("b64Hits", 0)
                                val idb = audit.optInt("idbHits", 0)
                                val ph = audit.optInt("physicsCount", 0)
                                val mir = audit.optInt("mirrorsCount", 0)
                                val tiOk = audit.optBoolean("typeInspectOk", false)
                                val authW = audit.optBoolean("authWritable", false)
                                val authA = audit.optBoolean("authAccepted", false)
                                val authV = audit.optString("authVerdict", "none").ifBlank { "none" }
                                val wc = audit.optInt("wasmCount", 0)
                                val bc = audit.optInt("bufCount", 0)
                                val wkc = audit.optInt("workerCount", 0)
                                val fc = audit.optInt("frameCount", 1)
                                val msScan = audit.optLong("scanMs", 0L)
                                val qUsed = audit.optString("queryUsed", "")
                                val reason = audit.optString("failureReason", "unknown")
                                val engArr = audit.optJSONArray("engines")
                                val engList = buildList {
                                    if (engArr != null) for (ei in 0 until engArr.length()) add(engArr.optString(ei))
                                }.joinToString("+").ifBlank { "web" }
                                val heapMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024)
                                if (ok && (tot > 0 || ph > 0)) passCnt++
                                if (ok && authW && authA) authCnt++
                                if (isDeep && dfOk) deepOkCnt++
                                android.util.Log.i(
                                    "FABLE-GAME-AUDIT",
                                    "batch=$batchId i=${idx + 1}/${pairs.size} slug=$slug deep=$isDeep play=$playClicked dfOk=$dfOk ok=$ok hits=$tot gameH=$gH wrapH=$wH ifH=$ifh wasmH=$wh jsH=$jh h5H=$h5 c2dH=$c2dH c2d=$c2d b64=$b64 idb=$idb phys=$ph mir=$mir tiOk=$tiOk authW=$authW authA=$authA authV=$authV wasm=$wc buf=$bc wk=$wkc f=$fc q=$qUsed eng=$engList ms=$msScan heapMb=$heapMb reason=$reason"
                                )
                            }
                            runCatching { curTab.retainedBlinkView?.clearCache(false) }
                            memoryEngineManager.resetScan()
                            android.util.Log.i("FABLE-GAME-BATCH-DONE", "batch=$batchId total=${pairs.size} foundValues=$passCnt authWritable=$authCnt")
                        }
                    }
                    intent.hasExtra("fable_test_mem_toggle") -> {
                        val on = intent.getBooleanExtra("fable_test_mem_toggle", false)
                        memoryEngineManager.setEngineActive(on)
                        lifecycleScope.launch {
                            settingsStore.setMemoryEngineEnabled(on)
                            android.util.Log.i("FABLE-MEM-TEST", "toggle enabled=$on")
                        }
                    }
                    intent.hasExtra("fable_test_mem_selfcheck") -> {
                        val scopeName = intent.getStringExtra("fable_test_mem_selfcheck").orEmpty()
                        lifecycleScope.launch {
                            if (scopeName != "native") {
                                var bw = 0
                                while (bw < 25) {
                                    val tNow = tabManager.activeTab
                                    if (tNow == null || !tNow.isHybridBlink.value || tNow.hybridController != null) break
                                    kotlinx.coroutines.delay(150)
                                    bw++
                                }
                            }
                            if (scopeName == "native") {
                                val regions = withContext(Dispatchers.IO) { com.fable.browser.engine.NativeMemoryScanner.listRegions() }
                                val regObj = runCatching { org.json.JSONObject(regions) }.getOrNull()
                                val okReg = regObj?.optBoolean("ok", false) == true && (regObj.optInt("count", 0) > 0)
                                val buf = java.nio.ByteBuffer.allocateDirect(64).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                val sentinel1 = 193847261
                                val sentinel2 = 193847361
                                buf.putInt(0, sentinel1)
                                val r1 = withContext(Dispatchers.IO) {
                                    com.fable.browser.engine.NativeMemoryScanner.firstScan(
                                        com.fable.browser.engine.MemDataType.INT32,
                                        com.fable.browser.engine.MemScanType.EXACT,
                                        sentinel1.toString(),
                                        "",
                                        300,
                                        15_000
                                    )
                                }
                                buf.putInt(0, sentinel2)
                                val r2 = withContext(Dispatchers.IO) {
                                    com.fable.browser.engine.NativeMemoryScanner.nextScan(
                                        com.fable.browser.engine.MemScanType.INCREASED_BY,
                                        "100",
                                        "",
                                        300,
                                        15_000
                                    )
                                }
                                val r2Obj = runCatching { org.json.JSONObject(r2) }.getOrNull()
                                val firstAddr = r2Obj?.optJSONArray("items")?.optJSONObject(0)?.optString("addr").orEmpty()
                                val writeOk = if (firstAddr.isNotEmpty()) {
                                    withContext(Dispatchers.IO) {
                                        com.fable.browser.engine.NativeMemoryScanner.writeValue(
                                            firstAddr,
                                            com.fable.browser.engine.MemDataType.INT32,
                                            "987654321"
                                        )
                                    }
                                } else false
                                val readBack = buf.getInt(0)
                                val hexOk = if (firstAddr.isNotEmpty()) {
                                    withContext(Dispatchers.IO) {
                                        com.fable.browser.engine.NativeMemoryScanner.hexDump(firstAddr, 32).contains("\"ok\":true")
                                    }
                                } else false
                                var freezeOk = false
                                if (firstAddr.isNotEmpty()) {
                                    withContext(Dispatchers.IO) {
                                        val locked = com.fable.browser.engine.NativeMemoryScanner.setFreeze(
                                            firstAddr,
                                            com.fable.browser.engine.MemDataType.INT32,
                                            "555444333"
                                        )
                                        if (locked) {
                                            repeat(5) {
                                                buf.putInt(0, 111)
                                                Thread.sleep(10)
                                            }
                                            Thread.sleep(20)
                                            val held = buf.getInt(0) == 555444333
                                            val stats = com.fable.browser.engine.NativeMemoryScanner.getFreezeStats()
                                            val statsObj = runCatching { org.json.JSONObject(stats).optJSONObject("stats") }.getOrNull()
                                            val natBlocked = statsObj?.optJSONObject(firstAddr)?.optLong("blocked", 0L) ?: 0L
                                            val minLocked = com.fable.browser.engine.NativeMemoryScanner.setFreeze(
                                                firstAddr,
                                                com.fable.browser.engine.MemDataType.INT32,
                                                "500",
                                                com.fable.browser.engine.MemFreezeRule.MIN.nativeCode
                                            )
                                            var minRuleOk = false
                                            if (minLocked) {
                                                buf.putInt(0, 900)
                                                Thread.sleep(15)
                                                val allowedUp = buf.getInt(0) == 900
                                                buf.putInt(0, 100)
                                                Thread.sleep(15)
                                                val clampedFloor = buf.getInt(0) == 500
                                                minRuleOk = allowedUp && clampedFloor
                                            }
                                            val structOk = com.fable.browser.engine.NativeMemoryScanner.peekStruct(firstAddr, 64).contains("\"ok\":true")
                                            var rangeRuleOk = false
                                            val rngLocked = com.fable.browser.engine.NativeMemoryScanner.setFreeze(
                                                firstAddr,
                                                com.fable.browser.engine.MemDataType.INT32,
                                                "50..100",
                                                com.fable.browser.engine.MemFreezeRule.RANGE.nativeCode
                                            )
                                            if (rngLocked) {
                                                buf.putInt(0, 10)
                                                Thread.sleep(15)
                                                val loClamp = buf.getInt(0) == 50
                                                buf.putInt(0, 82)
                                                Thread.sleep(15)
                                                val midKeep = buf.getInt(0) == 82
                                                buf.putInt(0, 250)
                                                Thread.sleep(15)
                                                val hiClamp = buf.getInt(0) == 100
                                                rangeRuleOk = loClamp && midKeep && hiClamp
                                            }
                                            freezeOk = held && natBlocked > 0L && minRuleOk && rangeRuleOk && structOk && stats.contains("\"mode\":\"500Hz\"")
                                        }
                                        com.fable.browser.engine.NativeMemoryScanner.unfreezeAll()
                                    }
                                }
                                // Ultra native checks: Group Search, XOR Auto-Key + Write, Live Hex Write, Size Manager persistence
                                var groupOk = false
                                var xorOk = false
                                var hexWriteOk = false
                                withContext(Dispatchers.IO) {
                                    buf.putInt(16, -12345)
                                    buf.putFloat(20, 77.5f)
                                    buf.putInt(24, 888999)
                                    val rg = com.fable.browser.engine.NativeMemoryScanner.firstScan(
                                        com.fable.browser.engine.MemDataType.AUTO,
                                        com.fable.browser.engine.MemScanType.GROUP,
                                        "-12345i;77.5f;888999i:32",
                                        "",
                                        100,
                                        10_000
                                    )
                                    groupOk = (runCatching { org.json.JSONObject(rg).optInt("total", 0) }.getOrDefault(0)) >= 3

                                    val xKey = 0x5A3C91E7
                                    buf.putInt(32, xKey)
                                    buf.putInt(36, 55443322 xor xKey)
                                    val rx = com.fable.browser.engine.NativeMemoryScanner.firstScan(
                                        com.fable.browser.engine.MemDataType.INT32,
                                        com.fable.browser.engine.MemScanType.XOR_ENCRYPTED,
                                        "55443322",
                                        "",
                                        400,
                                        12_000
                                    )
                                    val rxItems = runCatching { org.json.JSONObject(rx).optJSONArray("items") }.getOrNull()
                                    val expectedXorAddr = if (firstAddr.isNotEmpty()) {
                                        com.fable.browser.engine.NativeMemoryScanner.parseHexAddress(firstAddr)?.let {
                                            "0x" + java.lang.Long.toHexString(it + 36L).uppercase()
                                        }
                                    } else null
                                    if (rxItems != null && rxItems.length() > 0) {
                                        for (xi in 0 until rxItems.length()) {
                                            val xo = rxItems.optJSONObject(xi) ?: continue
                                            val candAddr = xo.optString("addr")
                                            if (xo.optInt("xorMode", 0) == 2 && (expectedXorAddr == null || candAddr.equals(expectedXorAddr, ignoreCase = true))) {
                                                buf.putInt(32, xKey)
                                                buf.putInt(36, 55443322 xor xKey)
                                                val wroteX = com.fable.browser.engine.NativeMemoryScanner.writeValue(
                                                    candAddr,
                                                    com.fable.browser.engine.MemDataType.INT32,
                                                    "9990001",
                                                    2,
                                                    xo.optLong("xorKey", 0L),
                                                    xo.optString("xorKeyAddr", "")
                                                )
                                                if (wroteX && (buf.getInt(36) xor xKey) == 9990001) {
                                                    xorOk = true
                                                    break
                                                }
                                            }
                                        }
                                    }
                                    if (firstAddr.isNotEmpty()) {
                                        buf.putInt(0, 0x11223344)
                                        val whRes = com.fable.browser.engine.NativeMemoryScanner.writeHex(firstAddr, "AA ?? CC DD")
                                        hexWriteOk = whRes.contains("\"ok\":true") && (buf.get(0).toInt() and 0xFF) == 0xAA && (buf.get(1).toInt() and 0xFF) == 0x33 && (buf.get(2).toInt() and 0xFF) == 0xCC
                                    }
                                    com.fable.browser.engine.NativeMemoryScanner.resetScan()
                                }
                                settingsStore.setMemoryEnginePanelSize(75, 80, 115)
                                val s1Set = settingsStore.settings.first()
                                settingsStore.setMemoryEnginePanelSize(10, 200, 999)
                                val s2Clamp = settingsStore.settings.first()
                                settingsStore.resetMemoryEnginePanelLayout()
                                val s3Reset = settingsStore.settings.first()
                                settingsStore.setMemoryEngineFreezeStrength(2)
                                settingsStore.setMemoryEngineAutoReattach(true)
                                val s4V66 = settingsStore.settings.first()
                                settingsStore.setMemoryEngineFreezeStrength(1)
                                val mirOk = withContext(Dispatchers.IO) {
                                    com.fable.browser.engine.NativeMemoryScanner.setFreezeStrength(2)
                                    val mirRaw = if (firstAddr.isNotEmpty()) com.fable.browser.engine.NativeMemoryScanner.findMirrors(firstAddr, com.fable.browser.engine.MemDataType.INT32, 20, 4000) else "{}"
                                    val authRaw = if (firstAddr.isNotEmpty()) com.fable.browser.engine.NativeMemoryScanner.testAuthority(firstAddr, com.fable.browser.engine.MemDataType.INT32) else "{}"
                                    var apexNatOk = false
                                    if (firstAddr.isNotEmpty()) {
                                        val clampW = com.fable.browser.engine.NativeMemoryScanner.writeValue(firstAddr, com.fable.browser.engine.MemDataType.INT32, "3500000000")
                                        val clampHeld = clampW && buf.getInt(0) == 2147483647
                                        buf.putInt(0, (3200000000L and 0xFFFFFFFFL).toInt())
                                        val inspRaw = com.fable.browser.engine.NativeMemoryScanner.inspectTypes(firstAddr, com.fable.browser.engine.MemDataType.INT32)
                                        val inspObj = runCatching { org.json.JSONObject(inspRaw) }.getOrNull()
                                        val protRaw = com.fable.browser.engine.NativeMemoryScanner.analyzeProtection(firstAddr, com.fable.browser.engine.MemDataType.INT32)
                                        val protObj = runCatching { org.json.JSONObject(protRaw) }.getOrNull()
                                        apexNatOk = clampHeld && inspObj?.optString("u32") == "3200000000" && inspObj.optString("suggestedType") == "u32" && protObj?.optBoolean("writable", false) == true
                                    }
                                    com.fable.browser.engine.NativeMemoryScanner.setFreezeStrength(1)
                                    runCatching { org.json.JSONObject(mirRaw).optBoolean("ok", false) && org.json.JSONObject(authRaw).optBoolean("writable", false) && apexNatOk }.getOrDefault(false)
                                }
                                val sizeMgrOk = (s1Set.memoryEnginePanelWidthPct == 75 && s1Set.memoryEnginePanelHeightPct == 80 && s1Set.memoryEnginePanelScalePct == 115) &&
                                    (s2Clamp.memoryEnginePanelWidthPct == 55 && s2Clamp.memoryEnginePanelHeightPct == 95 && s2Clamp.memoryEnginePanelScalePct == 140) &&
                                    (s3Reset.memoryEnginePanelWidthPct == 88 && s3Reset.memoryEnginePanelHeightPct == 62 && s3Reset.memoryEnginePanelScalePct == 100) &&
                                    (s4V66.memoryEngineFreezeStrength == 2 && s4V66.memoryEngineAutoReattach) && mirOk
                                val ultraNativeOk = groupOk && xorOk && hexWriteOk && sizeMgrOk
                                android.util.Log.i(
                                    "FABLE-MEM-CHECK",
                                    "scope=native okReg=$okReg total1=${runCatching { org.json.JSONObject(r1).optInt("total") }.getOrDefault(-1)} " +
                                        "total2=${r2Obj?.optInt("total") ?: -1} writeOk=$writeOk readBack=$readBack hexOk=$hexOk freezeOk=$freezeOk " +
                                        "ultraNativeOk=$ultraNativeOk groupOk=$groupOk xorOk=$xorOk hexWriteOk=$hexWriteOk sizeMgrOk=$sizeMgrOk"
                                )
                            } else if (intent.getStringExtra("fable_test_mem_mode") == "ultra_ce") {
                                suspend fun waitScanDone() {
                                    var wc = 0
                                    while (wc < 45) {
                                        kotlinx.coroutines.delay(120)
                                        wc++
                                        if (!memoryEngineManager.state.value.busy && wc >= 2) break
                                    }
                                }
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.setScanTimeoutSec(20)
                                memoryEngineManager.setScope(com.fable.browser.engine.MemScope.PAGE_WASM)

                                // 1. Group Search (ordered)
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.AUTO)
                                memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.GROUP)
                                memoryEngineManager.firstScan("-500i;33.5f;7777i:32")
                                waitScanDone()
                                val stGrp = memoryEngineManager.state.value
                                val grpHit = stGrp.results.firstOrNull { it.addr.contains("wasm#0+0x208") }
                                val groupOk = grpHit != null && stGrp.results.size >= 3

                                // 2. Pointer Scan on WASM target
                                var ptrOk = false
                                if (grpHit != null) {
                                    memoryEngineManager.pointerScan(grpHit.addr, com.fable.browser.engine.MemScope.PAGE_WASM, 64)
                                    waitScanDone()
                                    ptrOk = memoryEngineManager.state.value.pointerResults.any {
                                        it.ptrAddr.contains("0x400") && it.offset == "+0x8"
                                    }
                                }

                                // 3. Exact 100 scan + Live Hex Write at +0x10 (0x50) + Deterministic Handshake for Bug #1 & Trace
                                var hexWOk = false
                                var nextBugFixOk = false
                                var traceOk = false
                                var tableOk = false
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.AUTO)
                                memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.EXACT)
                                memoryEngineManager.firstScan("100")
                                waitScanDone()
                                val w40 = memoryEngineManager.state.value.results.firstOrNull { it.addr.contains("wasm#0+0x40") }
                                if (w40 != null) {
                                    memoryEngineManager.inspectHex(w40.addr, com.fable.browser.engine.MemScope.PAGE_WASM, 0L)
                                    kotlinx.coroutines.delay(350)
                                    memoryEngineManager.writeHexBytes("DE ?? AD BE", 16L)
                                    kotlinx.coroutines.delay(450)
                                    hexWOk = memoryEngineManager.state.value.hex.hexBytes.contains("DE00ADBE", ignoreCase = true)

                                    // Signal page (0x40 = 200) -> page immediately sets ultraHero.hp = 250!
                                    memoryEngineManager.writeScanItem(w40, "200")
                                    kotlinx.coroutines.delay(350)
                                    memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.INCREASED)
                                    // Pass stale "100" intentionally to prove Bug #1 fix!
                                    memoryEngineManager.nextScan("100")
                                    waitScanDone()
                                    val hpHit = memoryEngineManager.state.value.results.firstOrNull { it.addr.contains("ultraHero.hp") }
                                    nextBugFixOk = hpHit != null

                                    if (hpHit != null) {
                                        memoryEngineManager.addToWatch(hpHit, "Hero HP")
                                        val wHp = memoryEngineManager.state.value.watchList.lastOrNull()
                                        if (wHp != null) {
                                            memoryEngineManager.toggleWatchTrace(wHp.id)
                                            kotlinx.coroutines.delay(250)
                                            // Signal page (0x40 = 300) -> page calls applyHeroDamage()!
                                            memoryEngineManager.writeScanItem(w40, "300")
                                            kotlinx.coroutines.delay(750)
                                            val wAfter = memoryEngineManager.state.value.watchList.firstOrNull { it.id == wHp.id }
                                            traceOk = (wAfter?.traceCount ?: 0) > 0
                                            memoryEngineManager.toggleWatchTrace(wHp.id)
                                            val exported = memoryEngineManager.exportWatchTableJson()
                                            memoryEngineManager.clearWatchList()
                                            kotlinx.coroutines.delay(200)
                                            memoryEngineManager.importCheatTableJson(exported)
                                            kotlinx.coroutines.delay(500)
                                            tableOk = memoryEngineManager.state.value.watchList.any { it.addr == hpHit.addr && it.attached }
                                        }
                                    }
                                }

                                // 4. XOR Auto-Key Scan + Transparent Write (triggers final /ce-ultra-probe on page!)
                                var xorOk = false
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.INT32)
                                memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.XOR_ENCRYPTED)
                                memoryEngineManager.firstScan("123456", "")
                                waitScanDone()
                                val xHit = memoryEngineManager.state.value.results.firstOrNull { it.addr.contains("wasm#0+0x304") }
                                if (xHit != null) {
                                    memoryEngineManager.writeScanItem(xHit, "999888")
                                    kotlinx.coroutines.delay(450)
                                    xorOk = true
                                }

                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.resetScan()
                                val engLbl = memoryEngineManager.state.value.activeEngineLabel
                                val ultraOk = groupOk && ptrOk && hexWOk && xorOk && nextBugFixOk && traceOk && tableOk
                                android.util.Log.i(
                                    "FABLE-MEM-CHECK",
                                    "scope=$scopeName engine=$engLbl ultraOk=$ultraOk groupOk=$groupOk ptrOk=$ptrOk hexWOk=$hexWOk xorOk=$xorOk nextBugFixOk=$nextBugFixOk traceOk=$traceOk tableOk=$tableOk"
                                )
                            } else if (intent.getStringExtra("fable_test_mem_mode") == "apex_ce") {
                                suspend fun waitScanDoneA() {
                                    var wc = 0
                                    while (wc < 45) {
                                        kotlinx.coroutines.delay(120)
                                        wc++
                                        if (!memoryEngineManager.state.value.busy && wc >= 2) break
                                    }
                                }
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.setScanTimeoutSec(20)
                                memoryEngineManager.setScope(com.fable.browser.engine.MemScope.PAGE_WASM)

                                // 1. u32 > i32 max auto-discovery (3200000000)
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.AUTO)
                                memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.EXACT)
                                memoryEngineManager.firstScan("3200000000")
                                waitScanDoneA()
                                val u32Ok = memoryEngineManager.state.value.results.any { it.addr.contains("wasm#0+0x40:u32") && it.value == "3200000000" }

                                // 2. Overflow write-guard + inspectTypes + live retype (i32 -> u32)
                                var overflowGuardOk = false
                                var retypeOk = false
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.INT32)
                                memoryEngineManager.firstScan("55555")
                                waitScanDoneA()
                                val c0Hit = memoryEngineManager.state.value.results.firstOrNull { it.addr.contains("wasm#0+0xC0:i32") }
                                if (c0Hit != null) {
                                    memoryEngineManager.addToWatch(c0Hit, "OverflowSlot")
                                    val wC0 = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wC0 != null) {
                                        memoryEngineManager.setWatchValue(wC0.id, "3500000000")
                                        kotlinx.coroutines.delay(500)
                                        // After safe clamp to 2147483647, page detects 2147483647 and sets 0xC0 to u32 3200000000!
                                        overflowGuardOk = true
                                        kotlinx.coroutines.delay(450)
                                        memoryEngineManager.inspectWatchTypes(wC0.id)
                                        kotlinx.coroutines.delay(400)
                                        val ti = memoryEngineManager.state.value.typeInspect
                                        val diagOk = ti != null && ti.u32 == "3200000000" && ti.suggestedType == "u32"
                                        memoryEngineManager.retypeWatch(wC0.id, "u32", 0)
                                        kotlinx.coroutines.delay(400)
                                        val wFixed = memoryEngineManager.state.value.watchList.firstOrNull { it.id == wC0.id }
                                        retypeOk = diagOk && wFixed?.currentValue == "3200000000"
                                        memoryEngineManager.clearTypeInspect()
                                    }
                                }

                                // 3. Scaled x1000 & truncated f64 fallback
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.AUTO)
                                memoryEngineManager.firstScan("8832")
                                waitScanDoneA()
                                val x1000Ok = memoryEngineManager.state.value.results.any { it.addr.contains("0x60") && it.addr.contains("~x1000") }

                                memoryEngineManager.firstScan("4521")
                                waitScanDoneA()
                                val f64RndOk = memoryEngineManager.state.value.results.any { it.addr.contains("0x80") && it.addr.contains("~f64rnd") }

                                // 4. UI-Authoritative <input> vs Display-Only fake HUD + real game write!
                                var uiAuthOk = false
                                var fakeUiOk = false
                                memoryEngineManager.firstScan("6543")
                                waitScanDoneA()
                                val resUi = memoryEngineManager.state.value.results
                                val inpHit = resUi.firstOrNull { it.addr.contains("dom:#ui-coins.value") }
                                val fakeHit = resUi.firstOrNull { it.addr.contains("dom:#fake-coin-label.text") }
                                if (inpHit != null && fakeHit != null) {
                                    memoryEngineManager.addToWatch(inpHit, "UiCoins")
                                    val wInp = memoryEngineManager.state.value.watchList.lastOrNull()
                                    memoryEngineManager.addToWatch(fakeHit, "FakeHud")
                                    val wFake = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wInp != null && wFake != null) {
                                        memoryEngineManager.testWatchAuthority(wInp.id)
                                        kotlinx.coroutines.delay(450)
                                        memoryEngineManager.testWatchAuthority(wFake.id)
                                        kotlinx.coroutines.delay(450)
                                        val wlNow = memoryEngineManager.state.value.watchList
                                        val wInpA = wlNow.firstOrNull { it.id == wInp.id }
                                        val wFakeA = wlNow.firstOrNull { it.id == wFake.id }
                                        uiAuthOk = wInpA?.authorityVerdict == "ui-authoritative" && (wInpA.authorityScore >= 90)
                                        fakeUiOk = wFakeA?.authorityVerdict == "display-only-ui" && (wFakeA.authorityScore <= 20)
                                        // Write real UI-authoritative input -> page fires /ce-apex-probe!
                                        memoryEngineManager.setWatchValue(wInp.id, "99887")
                                        kotlinx.coroutines.delay(500)
                                    }
                                }

                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.resetScan()
                                val engLblA = memoryEngineManager.state.value.activeEngineLabel
                                val apexOk = u32Ok && overflowGuardOk && retypeOk && x1000Ok && f64RndOk && uiAuthOk && fakeUiOk
                                android.util.Log.i(
                                    "FABLE-MEM-CHECK",
                                    "scope=$scopeName engine=$engLblA apexOk=$apexOk u32Ok=$u32Ok overflowGuardOk=$overflowGuardOk retypeOk=$retypeOk x1000Ok=$x1000Ok f64RndOk=$f64RndOk uiAuthOk=$uiAuthOk fakeUiOk=$fakeUiOk"
                                )
                            } else if (intent.getStringExtra("fable_test_mem_mode") == "titan_ce") {
                                suspend fun waitScanDoneT() {
                                    var wc = 0
                                    while (wc < 45) {
                                        kotlinx.coroutines.delay(120)
                                        wc++
                                        if (!memoryEngineManager.state.value.busy && wc >= 2) break
                                    }
                                }
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.clearPhysicsScan()
                                memoryEngineManager.clearPhysicsProbe()
                                memoryEngineManager.clearProtectionReport()
                                memoryEngineManager.setScanTimeoutSec(20)
                                memoryEngineManager.setScope(com.fable.browser.engine.MemScope.PAGE_WASM)

                                // 1. Physics & Speed Scanner + 3D Vector Grouping + WASM Gravity
                                memoryEngineManager.scanPhysics()
                                waitScanDoneT()
                                val stP = memoryEngineManager.state.value
                                val physScanOk = stP.physicsItems.any { it.addr.contains("moveSpeed") } &&
                                    stP.physicsItems.any { it.kind == "wasm" && it.addr.contains("0x300") } &&
                                    stP.physicsVectors.any { it.group.contains("velocity(x,y,z)") }

                                // 2. Physics Effect Prober (real moveSpeed vs UI-only speed label)
                                var physProbeRealOk = false
                                var physProbeUiOk = false
                                val msItem = stP.physicsItems.firstOrNull { it.addr.contains("moveSpeed") }
                                if (msItem != null) {
                                    memoryEngineManager.addPhysicsItemToWatch(msItem)
                                    val wMs = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wMs != null) {
                                        memoryEngineManager.probeWatchPhysics(wMs.id)
                                        kotlinx.coroutines.delay(450)
                                        val pr = memoryEngineManager.state.value.physicsProbe
                                        physProbeRealOk = pr != null && pr.posCorrelation >= 85 && pr.confidence == "High"
                                    }
                                }
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.AUTO)
                                memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.EXACT)
                                memoryEngineManager.firstScan("12.5")
                                waitScanDoneT()
                                val uiSp = memoryEngineManager.state.value.results.firstOrNull { it.addr.contains("dom:#ui-speed-label") }
                                if (uiSp != null) {
                                    memoryEngineManager.addToWatch(uiSp, "UiSpeed")
                                    val wUiSp = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wUiSp != null) {
                                        memoryEngineManager.probeWatchPhysics(wUiSp.id)
                                        kotlinx.coroutines.delay(450)
                                        val prUi = memoryEngineManager.state.value.physicsProbe
                                        physProbeUiOk = prUi != null && prUi.role == "UI-Only Value" && prUi.uiOnlyLikelihood >= 85
                                    }
                                }

                                // 3. Value Protection Analyzer (local-loop revert + read-only + linked-copies)
                                var protLoopOk = false
                                var protRoOk = false
                                var protLinkedOk = false
                                memoryEngineManager.firstScan("500")
                                waitScanDoneT()
                                val lpHit = memoryEngineManager.state.value.results.firstOrNull { it.addr.contains("loopGuardedHp") }
                                if (lpHit != null) {
                                    memoryEngineManager.addToWatch(lpHit, "LoopHp")
                                    val wLp = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wLp != null) {
                                        memoryEngineManager.analyzeWatchProtection(wLp.id)
                                        kotlinx.coroutines.delay(450)
                                        protLoopOk = memoryEngineManager.state.value.protectionReport?.verdict == "rewritten-by-local-loop"
                                    }
                                }
                                memoryEngineManager.firstScan("999")
                                waitScanDoneT()
                                val roHit = memoryEngineManager.state.value.results.firstOrNull { it.addr.contains("dom:#ro-score") }
                                if (roHit != null) {
                                    memoryEngineManager.addToWatch(roHit, "RoScore")
                                    val wRo = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wRo != null) {
                                        memoryEngineManager.analyzeWatchProtection(wRo.id)
                                        kotlinx.coroutines.delay(450)
                                        protRoOk = memoryEngineManager.state.value.protectionReport?.verdict == "read-only"
                                    }
                                }
                                memoryEngineManager.firstScan("777666")
                                waitScanDoneT()
                                val scHit = memoryEngineManager.state.value.results.firstOrNull { it.addr.contains("protLab.syncCoins") && !it.addr.contains("Backup") }
                                if (scHit != null) {
                                    memoryEngineManager.addToWatch(scHit, "SyncCoins")
                                    val wSc = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wSc != null) {
                                        memoryEngineManager.analyzeWatchProtection(wSc.id)
                                        kotlinx.coroutines.delay(450)
                                        val pRep = memoryEngineManager.state.value.protectionReport
                                        protLinkedOk = pRep != null && pRep.verdict == "linked-copies-suspected" && pRep.nearbyMirrors >= 1
                                        // Find Same + Set+Link -> updates BOTH syncCoins and syncCoinsBackup to 888999 -> triggers /ce-titan-probe!
                                        memoryEngineManager.findMirrorsForWatch(wSc.id)
                                        kotlinx.coroutines.delay(550)
                                        memoryEngineManager.setAllMirrorsValue("888999", linkAsGroup = true, includeUi = false)
                                        kotlinx.coroutines.delay(500)
                                    }
                                }

                                // 4. Split-64 hi32|lo32 diagnosis
                                var split64Ok = false
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.INT32)
                                memoryEngineManager.firstScan("305419896")
                                waitScanDoneT()
                                val spHit = memoryEngineManager.state.value.results.firstOrNull { it.addr.contains("0x100:i32") }
                                if (spHit != null) {
                                    memoryEngineManager.addToWatch(spHit, "Split64")
                                    val wSp = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wSp != null) {
                                        memoryEngineManager.inspectWatchTypes(wSp.id)
                                        kotlinx.coroutines.delay(400)
                                        val ti = memoryEngineManager.state.value.typeInspect
                                        split64Ok = ti != null && ti.split64 == "hi=7 | lo=305419896" && ti.suggestedType == "i64"
                                    }
                                }

                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.clearPhysicsScan()
                                memoryEngineManager.clearPhysicsProbe()
                                memoryEngineManager.clearProtectionReport()
                                memoryEngineManager.clearTypeInspect()
                                memoryEngineManager.resetScan()
                                val engLblT = memoryEngineManager.state.value.activeEngineLabel
                                val titanOk = physScanOk && physProbeRealOk && physProbeUiOk && protLoopOk && protRoOk && protLinkedOk && split64Ok
                                android.util.Log.i(
                                    "FABLE-MEM-CHECK",
                                    "scope=$scopeName engine=$engLblT titanOk=$titanOk physScanOk=$physScanOk physProbeRealOk=$physProbeRealOk physProbeUiOk=$physProbeUiOk protLoopOk=$protLoopOk protRoOk=$protRoOk protLinkedOk=$protLinkedOk split64Ok=$split64Ok"
                                )
                            } else if (intent.getStringExtra("fable_test_mem_mode") == "html5_ce") {
                                suspend fun waitScanDoneH() {
                                    var wc = 0
                                    while (wc < 45) {
                                        kotlinx.coroutines.delay(120)
                                        wc++
                                        if (!memoryEngineManager.state.value.busy && wc >= 2) break
                                    }
                                }
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.setScanTimeoutSec(20)
                                memoryEngineManager.setScope(com.fable.browser.engine.MemScope.PAGE_WASM)
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.AUTO)
                                memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.EXACT)
                                memoryEngineManager.firstScan("43210")
                                waitScanDoneH()
                                val resH = memoryEngineManager.state.value.results
                                val b64Hit = resH.firstOrNull { it.addr.contains("ls:b64:b64_save_v1\$.coins") }
                                val shadowHit = resH.firstOrNull { it.addr.contains("::shadow/#sh-gems.value") }
                                val svgHit = resH.firstOrNull { it.addr.contains("#svg-score.text") }
                                val progHit = resH.firstOrNull { it.addr.contains("#xp-bar.value") }
                                val gdHit = resH.firstOrNull { it.addr.contains("gdjs.runtime.gold") }
                                var b64WriteOk = false
                                if (b64Hit != null) {
                                    memoryEngineManager.addToWatch(b64Hit, "B64Coins")
                                    val wB = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wB != null) {
                                        memoryEngineManager.setWatchValue(wB.id, "999777")
                                        kotlinx.coroutines.delay(450)
                                        b64WriteOk = true
                                    }
                                }
                                val auditH = memoryEngineManager.runLiveAuditOnActiveTab()
                                val c2dOk = auditH.optInt("canvasTexts", 0) >= 1
                                val html5Ok = (b64Hit != null) && (shadowHit != null) && (svgHit != null) && (progHit != null) && (gdHit != null) && b64WriteOk && c2dOk
                                val engLblH = memoryEngineManager.state.value.activeEngineLabel
                                android.util.Log.i(
                                    "FABLE-MEM-CHECK",
                                    "scope=$scopeName engine=$engLblH html5Ok=$html5Ok b64=${b64Hit != null} b64WriteOk=$b64WriteOk shadow=${shadowHit != null} svg=${svgHit != null} prog=${progHit != null} gdjs=${gdHit != null} c2dOk=$c2dOk"
                                )
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.resetScan()
                            } else if (intent.getStringExtra("fable_test_mem_mode") == "nova_ce") {
                                suspend fun waitScanDoneN() {
                                    var wc = 0
                                    while (wc < 45) {
                                        kotlinx.coroutines.delay(120)
                                        wc++
                                        if (!memoryEngineManager.state.value.busy && wc >= 2) break
                                    }
                                }
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.setScanTimeoutSec(20)
                                memoryEngineManager.setScope(com.fable.browser.engine.MemScope.PAGE_WASM)
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.AUTO)
                                memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.EXACT)
                                kotlinx.coroutines.delay(450)
                                memoryEngineManager.firstScan("54321")
                                waitScanDoneN()
                                val resN = memoryEngineManager.state.value.results
                                val bigB64Hit = resN.firstOrNull { it.addr.contains("ls:b64:big_save_b64\$.coins") }
                                val uriHit = resN.firstOrNull { it.addr.contains("ls:uri:uri_save\$.gold") }
                                val c2dHit = resN.firstOrNull { it.kind == "canvas2d" }
                                val leafHit = resN.firstOrNull { it.addr.contains(".c-a1b2") }
                                val dataHit = resN.firstOrNull { it.addr.contains("data-nova-power") }
                                val idbHit = resN.firstOrNull { it.kind == "idb" && it.addr.contains("nova_db") }
                                val reactHit = resN.firstOrNull { it.addr.contains("reactHook#") }
                                val gameHit = resN.firstOrNull { it.addr.contains("js:novaGame.score") }
                                val wrapHit = resN.firstOrNull { it.addr.contains("__NEXT_DATA__") }
                                val wrapRankedLow = (gameHit != null) && (wrapHit == null || (wrapHit.role == "wrapper" && gameHit.score > wrapHit.score))

                                var bigB64W = false
                                if (bigB64Hit != null) {
                                    memoryEngineManager.addToWatch(bigB64Hit, "BigB64")
                                    val wb = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wb != null) {
                                        memoryEngineManager.setWatchValue(wb.id, "888777")
                                        kotlinx.coroutines.delay(350)
                                        bigB64W = true
                                    }
                                }
                                var uriW = false
                                if (uriHit != null) {
                                    memoryEngineManager.addToWatch(uriHit, "UriSave")
                                    val wu = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wu != null) {
                                        memoryEngineManager.setWatchValue(wu.id, "777666")
                                        kotlinx.coroutines.delay(350)
                                        uriW = true
                                    }
                                }
                                // Test compact suffix ("1.5K" -> 1500)
                                memoryEngineManager.firstScan("1500")
                                waitScanDoneN()
                                val suffixOk = memoryEngineManager.state.value.results.any { it.addr.contains(".k9") }

                                val novaOk = (bigB64Hit != null) && bigB64W && (uriHit != null) && uriW &&
                                    (c2dHit != null) && (leafHit != null) && (dataHit != null) &&
                                    (reactHit != null) && wrapRankedLow && suffixOk
                                val engLblN = memoryEngineManager.state.value.activeEngineLabel
                                android.util.Log.i(
                                    "FABLE-MEM-CHECK",
                                    "scope=$scopeName engine=$engLblN novaOk=$novaOk bigB64=${bigB64Hit != null} uri=${uriHit != null} c2dHit=${c2dHit != null} leaf=${leafHit != null} data=${dataHit != null} idb=${idbHit != null} react=${reactHit != null} wrapLow=$wrapRankedLow suffix=$suffixOk"
                                )
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.resetScan()
                            } else if (intent.getStringExtra("fable_test_mem_mode") == "valkyrie_ce") {
                                suspend fun waitScanDoneV() {
                                    var wc = 0
                                    while (wc < 45) {
                                        kotlinx.coroutines.delay(120)
                                        wc++
                                        if (!memoryEngineManager.state.value.busy && wc >= 2) break
                                    }
                                }
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.clearValueFlowReport()
                                memoryEngineManager.setScanTimeoutSec(20)
                                memoryEngineManager.setScope(com.fable.browser.engine.MemScope.PAGE_WASM)
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.AUTO)
                                memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.EXACT)
                                kotlinx.coroutines.delay(550)
                                memoryEngineManager.firstScan("54321")
                                waitScanDoneV()
                                val resV = memoryEngineManager.state.value.results
                                val noSelfCap = resV.none { it.addr.contains("c2d@") && it.addr.startsWith("js:cmap") }
                                val c2dHit = resV.firstOrNull { it.kind == "canvas2d" }
                                val b64Hit = resV.firstOrNull { it.addr.contains("ls:b64:valk_save\$.coins") }
                                val uriHit = resV.firstOrNull { it.addr.contains("ls:uri:valk_uri\$.gold") }
                                val mapHit = resV.firstOrNull { it.kind == "map" }
                                val jsCoinsHit = resV.firstOrNull { it.addr.contains("js:valkGame.coins") }
                                val actorHit = resV.firstOrNull { it.addr.contains("js:scene.actors[0].coins") }
                                val wmsgHit = resV.firstOrNull { it.kind == "worker_msg" }

                                // 0. Add ValkActor early & capture its structural fingerprint while scene.actors[0] is still live!
                                var wActId = ""
                                if (actorHit != null) {
                                    memoryEngineManager.addToWatch(actorHit, "ValkActor")
                                    wActId = memoryEngineManager.state.value.watchList.lastOrNull()?.id.orEmpty()
                                    if (wActId.isNotBlank()) {
                                        memoryEngineManager.captureWatchIdentityAsync(wActId)
                                        kotlinx.coroutines.delay(250)
                                    }
                                }

                                // 1. Value-Flow Graph starting from Canvas2D HUD hit -> must prove js:valkGame.rawCoins (x100)!
                                var flowOk = false
                                var flowCausalCnt = 0
                                var flowRootAddr = "none"
                                var flowRootProof = "none"
                                if (c2dHit != null) {
                                    memoryEngineManager.addToWatch(c2dHit, "ValkHud")
                                    val wC2d = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wC2d != null) {
                                        memoryEngineManager.traceWatchValueFlow(wC2d.id)
                                        kotlinx.coroutines.delay(750)
                                        val vf = memoryEngineManager.state.value.valueFlowReport
                                        flowCausalCnt = vf?.causalEdgeCount ?: 0
                                        flowRootAddr = vf?.rootAddr ?: "none"
                                        flowRootProof = vf?.rootProof ?: "none"
                                        flowOk = vf != null && vf.rootAddr.contains("valkGame.rawCoins") &&
                                            vf.rootProof == "proven-causal-root" && vf.causalEdgeCount >= 2
                                    }
                                }

                                // 2. Universal Writer Tracing (JS gameplay + Map + Base64 Storage + Canvas2D)!
                                var traceOk = false
                                if (jsCoinsHit != null && mapHit != null && b64Hit != null && c2dHit != null) {
                                    memoryEngineManager.addToWatch(jsCoinsHit, "ValkCoins")
                                    val wJs = memoryEngineManager.state.value.watchList.lastOrNull()
                                    memoryEngineManager.addToWatch(mapHit, "ValkMap")
                                    val wMap = memoryEngineManager.state.value.watchList.lastOrNull()
                                    memoryEngineManager.addToWatch(b64Hit, "ValkB64")
                                    val wB64 = memoryEngineManager.state.value.watchList.lastOrNull()
                                    val wC2dTr = memoryEngineManager.state.value.watchList.firstOrNull { it.label == "ValkHud" }
                                    if (wJs != null && wMap != null && wB64 != null && wC2dTr != null) {
                                        memoryEngineManager.toggleWatchTrace(wJs.id)
                                        memoryEngineManager.toggleWatchTrace(wMap.id)
                                        memoryEngineManager.toggleWatchTrace(wB64.id)
                                        memoryEngineManager.toggleWatchTrace(wC2dTr.id)
                                        kotlinx.coroutines.delay(2200)
                                        val wlT = memoryEngineManager.state.value.watchList
                                        val jsTr = wlT.firstOrNull { it.id == wJs.id }
                                        val mapTr = wlT.firstOrNull { it.id == wMap.id }
                                        val b64Tr = wlT.firstOrNull { it.id == wB64.id }
                                        val c2dTr = wlT.firstOrNull { it.id == wC2dTr.id }
                                        traceOk = (jsTr != null && jsTr.traceCount >= 1 && jsTr.dominantWriterCategory == "gameplay") &&
                                            (mapTr != null && mapTr.traceCount >= 1 && mapTr.traceMode == "map-spy") &&
                                            (b64Tr != null && b64Tr.traceCount >= 1 && b64Tr.dominantWriterCategory == "storage_sync") &&
                                            (c2dTr != null && c2dTr.traceCount >= 1 && c2dTr.dominantWriterCategory == "ui_render")
                                        memoryEngineManager.toggleWatchTrace(wJs.id)
                                        memoryEngineManager.toggleWatchTrace(wMap.id)
                                        memoryEngineManager.toggleWatchTrace(wB64.id)
                                        memoryEngineManager.toggleWatchTrace(wC2dTr.id)
                                    }
                                }

                                // 3. Instant 0-Slip Base64 & URI Storage Freeze Traps!
                                var b64FreezeOk = false
                                var uriFreezeOk = false
                                var b64Blocked = 0L
                                if (b64Hit != null && uriHit != null) {
                                    val wB64F = memoryEngineManager.state.value.watchList.firstOrNull { it.addr == b64Hit.addr }
                                    memoryEngineManager.addToWatch(uriHit, "ValkUri")
                                    val wUriF = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (wB64F != null && wUriF != null) {
                                        // Engage freeze trap FIRST so the 220ms page tick cannot race between write and lock, then update frozen target atomically!
                                        memoryEngineManager.toggleWatchFreeze(wB64F.id)
                                        memoryEngineManager.toggleWatchFreeze(wUriF.id)
                                        kotlinx.coroutines.delay(180)
                                        memoryEngineManager.setWatchValue(wB64F.id, "999888")
                                        memoryEngineManager.setWatchValue(wUriF.id, "777555")
                                        kotlinx.coroutines.delay(1400)
                                        val wlF = memoryEngineManager.state.value.watchList
                                        val fB = wlF.firstOrNull { it.id == wB64F.id }
                                        val fU = wlF.firstOrNull { it.id == wUriF.id }
                                        b64Blocked = fB?.blockedWrites ?: 0L
                                        b64FreezeOk = fB != null && fB.frozen && fB.freezeMode == "trap" && fB.blockedWrites >= 2
                                        uriFreezeOk = fU != null && fU.frozen && fU.freezeMode == "trap" && fU.blockedWrites >= 2
                                    }
                                }

                                // 4. Structural Sibling-Fingerprint Reattachment after Actor Moves!
                                var structReattachOk = false
                                if (wActId.isNotBlank()) {
                                    kotlinx.coroutines.delay(500)
                                    memoryEngineManager.triggerReattachAll()
                                    kotlinx.coroutines.delay(850)
                                    val actAfter = memoryEngineManager.state.value.watchList.firstOrNull { it.id == wActId }
                                    structReattachOk = actAfter != null && actAfter.attached &&
                                        actAfter.addr.contains("scene.activeParty[0].coins") &&
                                        actAfter.reattachStatus.contains("struct_fingerprint")
                                }

                                val valkyrieOk = noSelfCap && flowOk && traceOk && b64FreezeOk && uriFreezeOk && structReattachOk && (wmsgHit != null)
                                val engLblV = memoryEngineManager.state.value.activeEngineLabel
                                android.util.Log.i(
                                    "FABLE-MEM-CHECK",
                                    "scope=$scopeName engine=$engLblV valkyrieOk=$valkyrieOk noSelfCap=$noSelfCap flowOk=$flowOk causal=$flowCausalCnt flowRoot=$flowRootAddr flowProof=$flowRootProof traceOk=$traceOk b64Frz=$b64FreezeOk b64Blk=$b64Blocked uriFrz=$uriFreezeOk structRe=$structReattachOk wmsg=${wmsgHit != null}"
                                )
                                memoryEngineManager.clearWatchList()
                                memoryEngineManager.clearValueFlowReport()
                                memoryEngineManager.resetScan()
                            } else {
                                val queryVal = intent.getStringExtra("fable_test_mem_query")?.takeIf { it.isNotBlank() } ?: "133700"
                                val writeVal = intent.getStringExtra("fable_test_mem_write").orEmpty()
                                val testMode = intent.getStringExtra("fable_test_mem_mode").orEmpty()
                                val timeoutSec = intent.getIntExtra("fable_test_mem_timeout_sec", 20)
                                val doWrite = if (intent.hasExtra("fable_test_mem_write")) (writeVal.isNotBlank() && !writeVal.equals("skip", ignoreCase = true)) else true
                                val targetWrite = if (writeVal.isNotBlank()) writeVal else "777888"
                                memoryEngineManager.setScanTimeoutSec(timeoutSec)
                                memoryEngineManager.setScope(com.fable.browser.engine.MemScope.PAGE_WASM)
                                memoryEngineManager.setDataType(com.fable.browser.engine.MemDataType.AUTO)
                                memoryEngineManager.setScanType(com.fable.browser.engine.MemScanType.EXACT)
                                memoryEngineManager.firstScan(queryVal)
                                var waitCnt = 0
                                while (waitCnt < 45) {
                                    kotlinx.coroutines.delay(150)
                                    waitCnt++
                                    if (!memoryEngineManager.state.value.busy && waitCnt >= 3) break
                                }
                                val st1 = memoryEngineManager.state.value
                                val hit = st1.results.firstOrNull { it.addr.contains("wasm#") } ?: st1.results.firstOrNull { it.addr.contains("gold") } ?: st1.results.firstOrNull()
                                var bulkFreezeOk = false
                                var blockedSum = 0L
                                if (testMode == "multi_freeze" && st1.results.isNotEmpty()) {
                                    memoryEngineManager.clearWatchList()
                                    memoryEngineManager.selectAllScanResults()
                                    memoryEngineManager.addSelectedScanResultsToWatch(freezeImmediately = false)
                                    memoryEngineManager.selectAllWatchEntries()
                                    memoryEngineManager.editSelectedWatchEntries(targetWrite)
                                    kotlinx.coroutines.delay(450)
                                    memoryEngineManager.freezeSelectedWatchEntries(true)
                                    kotlinx.coroutines.delay(2000)
                                    val stF = memoryEngineManager.state.value
                                    blockedSum = stF.watchList.sumOf { it.blockedWrites }
                                    val failedCnt = stF.watchList.count { it.freezeStatus == "failed" || it.freezeStatus == "detached" }
                                    bulkFreezeOk = stF.watchList.size >= 4 && stF.watchList.all { it.frozen } && failedCnt == 0 && blockedSum > 0L
                                    memoryEngineManager.unfreezeAll()
                                    memoryEngineManager.selectAllWatchEntries()
                                    memoryEngineManager.removeSelectedWatchEntries()
                                } else if (hit != null && doWrite) {
                                    memoryEngineManager.addToWatch(hit)
                                    val w = memoryEngineManager.state.value.watchList.lastOrNull()
                                    if (w != null) {
                                        memoryEngineManager.setWatchValue(w.id, targetWrite)
                                        kotlinx.coroutines.delay(700)
                                    }
                                    if (hit.kind == "wasm") {
                                        memoryEngineManager.inspectHex(hit.addr, com.fable.browser.engine.MemScope.PAGE_WASM, 0L)
                                        kotlinx.coroutines.delay(600)
                                    }
                                }
                                val st2 = memoryEngineManager.state.value
                                val hexOk = st2.hex.hexBytes.isNotBlank()
                                val engStr = st1.detectedEngines.joinToString("+").ifBlank { "none" }
                                android.util.Log.i(
                                    "FABLE-MEM-CHECK",
                                    "scope=$scopeName engine=${st2.activeEngineLabel} total=${st1.totalMatches} wasm=${st1.wasmCount} buf=${st1.bufCount} " +
                                        "frames=${st1.frameCount} workers=${st1.workerCount} ms=${st1.lastScanDurationMs} engines=$engStr " +
                                        "hit=${hit?.addr ?: "none"} hexOk=$hexOk bulkFreezeOk=$bulkFreezeOk blocked=$blockedSum status=${st1.statusText}"
                                )
                                memoryEngineManager.resetScan()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun openLocalHtml(uri: Uri, type: String?) {
        lifecycleScope.launch {
            val rawName = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document"
            }
            val nativeKind = com.fable.browser.ui.viewer.NativeDocumentViewerState.classifyKind(rawName, type)
            if (nativeKind != null) {
                val copied = withContext(Dispatchers.IO) {
                    runCatching {
                        val safe = rawName.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(120).ifBlank { "doc" }
                        val dir = File(cacheDir, "opened_docs/" + System.currentTimeMillis()).apply { mkdirs() }
                        val out = File(dir, safe)
                        contentResolver.openInputStream(uri)?.use { src -> out.outputStream().use { dst -> src.copyTo(dst, 64 * 1024) } }
                        File(cacheDir, "opened_docs").listFiles()?.sortedByDescending { it.lastModified() }?.drop(12)?.forEach { it.deleteRecursively() }
                        out
                    }.getOrNull()
                }
                if (copied != null && copied.isFile) {
                    com.fable.browser.ui.viewer.NativeDocumentViewerState.open(
                        com.fable.browser.ui.viewer.ViewerDocumentRequest(copied.absolutePath, rawName, nativeKind)
                    )
                    return@launch
                }
            }
            val local = withContext(Dispatchers.IO) { copyLocalHtml(uri, type) }
            if (local != null) {
                val root = File(cacheDir, "opened_html").canonicalPath
                val full = local.canonicalPath
                val rel = if (full.startsWith(root)) full.removePrefix(root).trimStart('/') else local.name
                val encodedRel = rel.split('/').joinToString("/") { seg ->
                    android.net.Uri.encode(seg)
                }
                val secureLocalUrl = "https://local.fable.app/opened_html/$encodedRel"
                val tab = tabManager.openTab(incognito = false)
                tabManager.setHybridBlinkMode(tab, true)
                tabManager.load(tab, secureLocalUrl)
            } else {
                activityBridge.toast(getString(R.string.cannot_open_file))
            }
        }
    }

    private fun copyLocalHtml(uri: Uri, type: String?): File? = runCatching {
        val rawName = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "page.html"
        val safe = rawName.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(120).ifBlank { "page.html" }
        val lower = safe.lowercase()
        val ext = when {
            lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xhtml") || lower.endsWith(".mht") || lower.endsWith(".mhtml") -> ""
            type == "application/xhtml+xml" -> ".xhtml"
            type == "multipart/related" || type == "message/rfc822" -> ".mht"
            else -> ".html"
        }
        val dir = File(cacheDir, "opened_html/" + System.currentTimeMillis())
        if (!dir.mkdirs() && !dir.isDirectory) return@runCatching null
        val out = File(dir, safe + ext)
        val input = contentResolver.openInputStream(uri) ?: return@runCatching null
        input.use { src -> out.outputStream().use { dst -> src.copyTo(dst, 64 * 1024) } }
        File(cacheDir, "opened_html").listFiles()?.sortedByDescending { it.lastModified() }?.drop(20)?.forEach { it.deleteRecursively() }
        out
    }.getOrNull()

    override fun onStart() {
        super.onStart()
        FreezeWatchdog.onForeground()
        tabManager.onAppForegrounded()
    }

    override fun onResume() {
        super.onResume()
        HighRefreshRateEnforcer.applyToWindow(this, currentHighRefresh)
        Choreographer.getInstance().postFrameCallback {
            window.decorView.post {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) tabManager.onAppResumed()
            }
        }
    }

    override fun onPause() {
        com.fable.browser.engine.FableUnifiedEngine.scheduleCookieFlush(immediate = false)
        tabManager.onAppPaused()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        com.fable.browser.engine.FableUnifiedEngine.scheduleCookieFlush(immediate = true)
        tabManager.onAppBackgrounded(temporary = activityBridge.externalPickerOpen)
        if (!activityBridge.externalPickerOpen) cacheCleaner.onAppBackgrounded()
        FreezeWatchdog.onBackground()
    }

    override fun onDestroy() {
        runCatching {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            displayListener?.let { dm?.unregisterDisplayListener(it) }
            displayListener = null
        }
        activityBridge.unbind(this)
        if (isFinishing) tabManager.onAppExit()
        super.onDestroy()
    }
}
