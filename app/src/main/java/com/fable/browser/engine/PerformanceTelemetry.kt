package com.fable.browser.engine

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class PerfSnapshot(
    val coldStartMs: Long = 0L,
    val lastPageLoadMs: Long = 0L,
    val avgPageLoadMs: Long = 0L,
    val pageLoadsMeasured: Int = 0,
    val fps: Int = 60,
    val frameP50Ms: Float = 0f,
    val frameP95Ms: Float = 0f,
    val frameP99Ms: Float = 0f,
    val jankFrames: Long = 0L,
    val severeJankFrames: Long = 0L,
    val totalFrames: Long = 0L,
    val jankPercent: Float = 0f,
    val displayHz: Float = 60f,
    val activeEngine: String = "GeckoView",
    val heapUsedMb: Int = 0,
    val cookieFlushCount: Int = 0,
    val lastCookieFlushAtMs: Long = 0L,
    val lastUrl: String = ""
)

object PerformanceTelemetry {
    private const val TAG = "FABLE-PERF"
    @Volatile private var lateFrameNs = com.fable.browser.util.DisplayPacing.lateFrameNs(60f)

    private val appCreateMs = AtomicLong(0L)
    private val firstFrameMs = AtomicLong(0L)
    private val navStartMs = AtomicLong(0L)
    private val totalPageLoadMs = AtomicLong(0L)
    private val pageLoadCount = AtomicInteger(0)
    private val cookieFlushes = AtomicInteger(0)

    private val samples = FrameWindow()
    private val sampler = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val resetLock = Any()

    @Volatile private var activeEngineLabel: String = "GeckoView"
    @Volatile private var currentDisplayHz: Float = 60f
    @Volatile private var currentUrl: String = ""
    @Volatile var hudEnabled: Boolean = false

    private val _snapshot = MutableStateFlow(PerfSnapshot())
    val snapshot: StateFlow<PerfSnapshot> = _snapshot.asStateFlow()

    private fun nowElapsedMs(): Long {
        val elapsed = try { SystemClock.elapsedRealtime() } catch (_: RuntimeException) { 0L }
        return if (elapsed > 0L) elapsed else (System.nanoTime() / 1_000_000L).coerceAtLeast(1L)
    }

    private fun logInfo(msg: String) {
        runCatching { Log.i(TAG, msg) }
    }

    fun markAppCreated() {
        val now = nowElapsedMs()
        appCreateMs.compareAndSet(0L, now)
    }

    fun setDisplayHz(displayHz: Float) {
        if (!displayHz.isFinite() || displayHz !in 30f..240f || currentDisplayHz == displayHz) return
        currentDisplayHz = displayHz
        lateFrameNs = com.fable.browser.util.DisplayPacing.lateFrameNs(displayHz)
        _snapshot.update { it.copy(displayHz = displayHz) }
    }

    fun markFirstFrame(displayHz: Float) {
        setDisplayHz(displayHz)
        val now = nowElapsedMs()
        if (firstFrameMs.compareAndSet(0L, now)) {
            val start = appCreateMs.get()
            val cold = if (start > 0L && now >= start) now - start else 0L
            val heapMb = currentHeapMb()
            _snapshot.update { it.copy(
                coldStartMs = cold,
                displayHz = currentDisplayHz,
                heapUsedMb = heapMb
            ) }
            logInfo("COLD_START ms=$cold displayHz=${currentDisplayHz.toInt()} heapMb=$heapMb")
        }
    }

    fun setActiveEngine(engine: String) {
        if (activeEngineLabel == engine) return
        activeEngineLabel = engine
        _snapshot.update { it.copy(activeEngine = engine) }
    }

    fun markNavigationStart(url: String, engine: String) {
        if (url.isBlank() || url == "about:blank") return
        activeEngineLabel = engine
        currentUrl = url
        navStartMs.set(nowElapsedMs())
    }

    fun markPageLoaded(url: String, engine: String) {
        if (url.isBlank() || url == "about:blank") return
        activeEngineLabel = engine
        currentUrl = url
        val started = navStartMs.getAndSet(0L)
        if (started <= 0L) return
        val elapsed = (nowElapsedMs() - started).coerceAtLeast(1L)
        val count = pageLoadCount.incrementAndGet()
        val sum = totalPageLoadMs.addAndGet(elapsed)
        val avg = sum / count
        val heapMb = currentHeapMb()
        _snapshot.update { it.copy(
            lastPageLoadMs = elapsed,
            avgPageLoadMs = avg,
            pageLoadsMeasured = count,
            activeEngine = engine,
            heapUsedMb = heapMb,
            lastUrl = url.take(120)
        ) }
        logInfo("PAGE_LOAD engine=$engine ms=$elapsed avgMs=$avg count=$count heapMb=$heapMb url=${url.take(120)}")
    }

    fun recordFrameDeltaNs(deltaNs: Long, fpsHint: Int = 0) {
        val sample = samples.record(deltaNs, lateFrameNs, fpsHint, nowElapsedMs()) ?: return
        sampler.launch {
            try {
                sample.compute()
                val heap = currentHeapMb()
                synchronized(resetLock) {
                    if (samples.current(sample)) {
                        _snapshot.update { old ->
                            old.copy(
                                fps = sample.fps,
                                frameP50Ms = sample.p50,
                                frameP95Ms = sample.p95,
                                frameP99Ms = sample.p99,
                                jankFrames = sample.late,
                                severeJankFrames = sample.severe,
                                totalFrames = sample.total,
                                jankPercent = sample.late * 100f / sample.total.toFloat(),
                                displayHz = currentDisplayHz,
                                activeEngine = activeEngineLabel,
                                heapUsedMb = heap
                            )
                        }
                    }
                }
            } finally {
                samples.release(sample)
            }
        }
    }

    fun recordCookieFlush() {
        val count = cookieFlushes.incrementAndGet()
        val now = System.currentTimeMillis()
        _snapshot.update { it.copy(
            cookieFlushCount = count,
            lastCookieFlushAtMs = now
        ) }
    }

    fun dumpSummary(reason: String = "check"): String {
        val s = _snapshot.value
        val msg = "SUMMARY[$reason] coldStartMs=${s.coldStartMs} lastLoadMs=${s.lastPageLoadMs} avgLoadMs=${s.avgPageLoadMs} " +
            "fps=${s.fps} p50=${"%.1f".format(s.frameP50Ms)}ms p95=${"%.1f".format(s.frameP95Ms)}ms p99=${"%.1f".format(s.frameP99Ms)}ms " +
            "jank=${s.jankFrames}/${s.totalFrames} (${"%.1f".format(s.jankPercent)}%) severeJank=${s.severeJankFrames} " +
            "hz=${s.displayHz.toInt()} heapMb=${s.heapUsedMb} engine=${s.activeEngine} cookieFlushes=${s.cookieFlushCount}"
        logInfo(msg)
        return msg
    }

    fun resetForTest() {
        synchronized(resetLock) { samples.reset() }
        appCreateMs.set(0L)
        firstFrameMs.set(0L)
        navStartMs.set(0L)
        totalPageLoadMs.set(0L)
        pageLoadCount.set(0)
        cookieFlushes.set(0)
        setDisplayHz(60f)
        _snapshot.value = PerfSnapshot()
    }

    private fun currentHeapMb(): Int {
        val rt = Runtime.getRuntime()
        return (((rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)) / (1024L * 1024L)).toInt()
    }
}
