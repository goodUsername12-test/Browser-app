package com.fable.browser.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject

/**
 * Level 11 Native Browser-Process, Android Runtime, Child-Process (GeckoView :tab/:gpu & Blink),
 * and GeckoView SpiderMonkey RDP snapshot collector.
 * Strictly read-only: NEVER edits or patches any website page code.
 */
object Level11SnapshotCollector {

    fun captureProcfsSnapshot(): JSONObject {
        val raw = runCatching { NativeDevToolsCore.readLevel11ProcessSnapshot() }.getOrNull()
        return runCatching { JSONObject(raw ?: "{}") }.getOrElse {
            JSONObject().put("ok", false).put("error", it.message ?: "procfs_error")
        }.apply {
            put("capturedAtEpochMs", System.currentTimeMillis())
            put("nativeCpp20Active", NativeDevToolsCore.isNativeAvailable)
        }
    }

    fun computeProcessDelta(start: JSONObject?, end: JSONObject?): JSONObject {
        if (start == null || end == null) {
            return JSONObject().put("ok", false).put("reason", "missing_start_or_end")
        }
        val sProc = start.optJSONObject("process") ?: JSONObject()
        val eProc = end.optJSONObject("process") ?: JSONObject()
        val sStatus = start.optJSONObject("statusKb") ?: JSONObject()
        val eStatus = end.optJSONObject("statusKb") ?: JSONObject()
        val sSmaps = start.optJSONObject("smapsRollupKb") ?: JSONObject()
        val eSmaps = end.optJSONObject("smapsRollupKb") ?: JSONObject()
        val sVma = start.optJSONObject("vmaSummary") ?: JSONObject()
        val eVma = end.optJSONObject("vmaSummary") ?: JSONObject()
        val sIo = start.optJSONObject("io") ?: JSONObject()
        val eIo = end.optJSONObject("io") ?: JSONObject()

        return JSONObject().apply {
            put("ok", true)
            put("elapsedMs", (end.optLong("capturedAtEpochMs", 0L) - start.optLong("capturedAtEpochMs", 0L)).coerceAtLeast(0L))
            put("deltaVmRssKb", eStatus.optLong("vmRss", 0L) - sStatus.optLong("vmRss", 0L))
            put("deltaVmSizeKb", eStatus.optLong("vmSize", 0L) - sStatus.optLong("vmSize", 0L))
            put("deltaVmDataKb", eStatus.optLong("vmData", 0L) - sStatus.optLong("vmData", 0L))
            put("deltaPssKb", eSmaps.optLong("pss", 0L) - sSmaps.optLong("pss", 0L))
            put("deltaPrivateDirtyKb", eSmaps.optLong("privateDirty", 0L) - sSmaps.optLong("privateDirty", 0L))
            put("deltaAnonymousKb", eSmaps.optLong("anonymous", 0L) - sSmaps.optLong("anonymous", 0L))
            put("deltaSwapPssKb", eSmaps.optLong("swapPss", 0L) - sSmaps.optLong("swapPss", 0L))
            put("deltaVmaRegions", eVma.optLong("totalRegions", 0L) - sVma.optLong("totalRegions", 0L))
            put("deltaVmaTotalKb", eVma.optLong("totalKb", 0L) - sVma.optLong("totalKb", 0L))
            put("deltaRwxJitRegions", eVma.optLong("rwxRegions", 0L) - sVma.optLong("rwxRegions", 0L))
            put("deltaRwxJitKb", eVma.optLong("rwxKb", 0L) - sVma.optLong("rwxKb", 0L))
            put("deltaThreads", eProc.optLong("threads", 0L) - sProc.optLong("threads", 0L))
            put("deltaFdCount", eProc.optLong("fdCount", 0L) - sProc.optLong("fdCount", 0L))
            put("deltaUtimeTicks", eProc.optLong("utimeTicks", 0L) - sProc.optLong("utimeTicks", 0L))
            put("deltaStimeTicks", eProc.optLong("stimeTicks", 0L) - sProc.optLong("stimeTicks", 0L))
            put("deltaMinorPageFaults", eProc.optLong("minflt", 0L) - sProc.optLong("minflt", 0L))
            put("deltaMajorPageFaults", eProc.optLong("majflt", 0L) - sProc.optLong("majflt", 0L))
            put("deltaVoluntaryCtxSwitches", eProc.optLong("voluntaryCtxtSwitches", 0L) - sProc.optLong("voluntaryCtxtSwitches", 0L))
            put("deltaNonvoluntaryCtxSwitches", eProc.optLong("nonvoluntaryCtxtSwitches", 0L) - sProc.optLong("nonvoluntaryCtxtSwitches", 0L))
            if (sIo.optLong("rchar", -1L) >= 0L && eIo.optLong("rchar", -1L) >= 0L) {
                put("deltaIoRchar", eIo.optLong("rchar") - sIo.optLong("rchar"))
                put("deltaIoWchar", eIo.optLong("wchar") - sIo.optLong("wchar"))
                put("deltaIoReadBytes", eIo.optLong("readBytes") - sIo.optLong("readBytes"))
                put("deltaIoWriteBytes", eIo.optLong("writeBytes") - sIo.optLong("writeBytes"))
            }
        }
    }

    fun captureAndroidMemoryAndProcesses(context: Context, engineLabel: String): JSONObject {
        val out = JSONObject().apply {
            put("ok", true)
            put("level", 11)
            put("source", "android-runtime-and-processes")
            put("capturedAt", java.time.Instant.now().toString())
            put("engineLabel", engineLabel)
            put("zeroPageCodeMutation", true)
            put("nativeCpp20Available", NativeDevToolsCore.isNativeAvailable)
            put("rustFastCoreAvailable", RustFastCore.isRustAvailable)
        }

        // Device & ABI metadata
        out.put("device", JSONObject().apply {
            put("sdkInt", Build.VERSION.SDK_INT)
            put("release", Build.VERSION.RELEASE ?: "")
            put("abi", Build.SUPPORTED_ABIS?.firstOrNull() ?: "")
            put("supportedAbis", JSONArray((Build.SUPPORTED_ABIS ?: emptyArray()).toList()))
            put("manufacturer", Build.MANUFACTURER ?: "")
            put("model", Build.MODEL ?: "")
            put("hardware", Build.HARDWARE ?: "")
            put("availableProcessors", Runtime.getRuntime().availableProcessors())
        })

        // ART / JVM Heap
        val rt = Runtime.getRuntime()
        val jvmTotal = rt.totalMemory()
        val jvmFree = rt.freeMemory()
        out.put("artJvmHeap", JSONObject().apply {
            put("maxBytes", rt.maxMemory())
            put("totalBytes", jvmTotal)
            put("freeBytes", jvmFree)
            put("usedBytes", (jvmTotal - jvmFree).coerceAtLeast(0L))
            put("activeThreadCount", Thread.activeCount())
        })

        // Native Heap via android.os.Debug
        runCatching {
            out.put("nativeHeap", JSONObject().apply {
                put("sizeBytes", Debug.getNativeHeapSize())
                put("allocatedBytes", Debug.getNativeHeapAllocatedSize())
                put("freeBytes", Debug.getNativeHeapFreeSize())
            })
        }

        // Self process Debug.MemoryInfo (includes summary.graphics EGL/GPU memory KB!)
        runCatching {
            val mi = Debug.MemoryInfo()
            Debug.getMemoryInfo(mi)
            val statsObj = JSONObject()
            runCatching {
                mi.memoryStats.forEach { (k, v) -> statsObj.put(k, v) }
            }
            out.put("selfMemoryInfoKb", JSONObject().apply {
                put("totalPss", mi.totalPss)
                put("totalPrivateDirty", mi.totalPrivateDirty)
                put("totalSharedDirty", mi.totalSharedDirty)
                put("totalPrivateClean", mi.totalPrivateClean)
                put("totalSharedClean", mi.totalSharedClean)
                put("dalvikPss", mi.dalvikPss)
                put("dalvikPrivateDirty", mi.dalvikPrivateDirty)
                put("nativePss", mi.nativePss)
                put("nativePrivateDirty", mi.nativePrivateDirty)
                put("otherPss", mi.otherPss)
                put("otherPrivateDirty", mi.otherPrivateDirty)
                put("memoryStats", statsObj)
            })
        }

        // System RAM & ALL App/Child Processes (main + GeckoView :tab/:gpu + Blink renderer)
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val sysMi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(sysMi)
                out.put("systemMemory", JSONObject().apply {
                    put("availMemBytes", sysMi.availMem)
                    put("totalMemBytes", sysMi.totalMem)
                    put("thresholdBytes", sysMi.threshold)
                    put("lowMemory", sysMi.lowMemory)
                    put("memoryClassMb", am.memoryClass)
                    put("largeMemoryClassMb", am.largeMemoryClass)
                    put("isLowRamDevice", am.isLowRamDevice)
                })

                val myUid = Process.myUid()
                val myPid = Process.myPid()
                val running = am.runningAppProcesses.orEmpty().filter { it.uid == myUid }
                val pids = running.map { it.pid }.toIntArray()
                val procMemInfos = if (pids.isNotEmpty()) {
                    runCatching { am.getProcessMemoryInfo(pids) }.getOrNull()
                } else null

                val procArr = JSONArray()
                running.forEachIndexed { idx, rp ->
                    val pObj = JSONObject().apply {
                        put("pid", rp.pid)
                        put("isMainSelf", rp.pid == myPid)
                        put("processName", rp.processName ?: "")
                        put("importance", rp.importance)
                        put("importanceReasonCode", rp.importanceReasonCode)
                        put("lru", rp.lru)
                    }
                    val pmi = procMemInfos?.getOrNull(idx)
                    if (pmi != null) {
                        val pStats = JSONObject()
                        runCatching { pmi.memoryStats.forEach { (k, v) -> pStats.put(k, v) } }
                        pObj.put("memoryKb", JSONObject().apply {
                            put("totalPss", pmi.totalPss)
                            put("totalPrivateDirty", pmi.totalPrivateDirty)
                            put("dalvikPss", pmi.dalvikPss)
                            put("nativePss", pmi.nativePss)
                            put("otherPss", pmi.otherPss)
                            put("memoryStats", pStats)
                        })
                    }
                    procArr.put(pObj)
                }
                out.put("appAndChildProcesses", procArr)
            }
        }

        // Browser Engine Telemetry + Thermal/Battery + Network Link state
        runCatching {
            val perf = PerformanceTelemetry.snapshot.value
            out.put("performanceTelemetry", JSONObject().apply {
                put("activeEngine", perf.activeEngine)
                put("coldStartMs", perf.coldStartMs)
                put("lastPageLoadMs", perf.lastPageLoadMs)
                put("avgPageLoadMs", perf.avgPageLoadMs)
                put("pageLoadsMeasured", perf.pageLoadsMeasured)
                put("fps", perf.fps)
                put("displayHz", perf.displayHz)
                put("frameP50Ms", perf.frameP50Ms)
                put("frameP95Ms", perf.frameP95Ms)
                put("frameP99Ms", perf.frameP99Ms)
                put("jankFrames", perf.jankFrames)
                put("severeJankFrames", perf.severeJankFrames)
                put("totalFrames", perf.totalFrames)
                put("jankPercent", perf.jankPercent)
                put("heapUsedMb", perf.heapUsedMb)
                put("cookieFlushCount", perf.cookieFlushCount)
            })
        }
        runCatching {
            val bat = FableBatteryGovernor.snapshot.value
            out.put("batteryThermal", JSONObject().apply {
                put("batteryPercent", bat.batteryPercent)
                put("isCharging", bat.isCharging)
                put("thermalStatus", bat.thermalStatus)
                put("thermalLabel", bat.thermalLabel)
                put("rustCoreActive", bat.rustCoreActive)
            })
        }
        runCatching {
            val net = FableNetworkOptimizer.snapshot.value
            out.put("networkLink", JSONObject().apply {
                put("isConnected", net.isConnected)
                put("isWifi", net.isWifi)
                put("isMetered", net.isMetered)
                put("band", net.bandLabel)
                put("tier", net.tierLabel)
                put("rssiDbm", net.rssiDbm)
                put("linkSpeedMbps", net.linkSpeedMbps)
                put("frequencyMhz", net.frequencyMhz)
                put("qualityScore", net.qualityScore)
                put("lastRttMs", net.lastRttMs ?: JSONObject.NULL)
            })
        }

        return out
    }

    fun captureGeckoSpiderMonkeyRdp(
        packageName: String,
        activePageUrl: String,
        isGeckoTab: Boolean,
        isRemoteDebuggingEnabled: (() -> Boolean)?,
        setRemoteDebuggingEnabled: ((Boolean) -> Unit)?
    ): JSONObject {
        if (!isGeckoTab) {
            return JSONObject().apply {
                put("ok", false)
                put("level", 11)
                put("source", "geckoview-spidermonkey-rdp")
                put("reason", "active_tab_is_blink_webview")
                put("note", "SpiderMonkey native RDP applies to GeckoView tabs; Blink tabs still include full C++20 /proc/self/* VMA/JIT/thread/FD analysis, child-process PSS/graphics accounting, V8 performance.memory, and Level 1-10 deep page/WASM/WebGL/storage capture.")
            }
        }
        val wasEnabled = runCatching { isRemoteDebuggingEnabled?.invoke() ?: false }.getOrDefault(false)
        if (!wasEnabled && setRemoteDebuggingEnabled != null) {
            runCatching { setRemoteDebuggingEnabled(true) }
            // Give GeckoView's local abstract debugger socket brief time to bind
            runCatching { Thread.sleep(320L) }
        }
        val client = GeckoRdpClient(packageName)
        val snap = runCatching { client.captureLevel11Snapshot(activePageUrl) }.getOrElse {
            JSONObject().put("ok", false).put("error", it.message ?: it::class.java.simpleName)
        }
        if (!wasEnabled && setRemoteDebuggingEnabled != null) {
            runCatching { setRemoteDebuggingEnabled(false) }
        }
        return snap
    }
}
