package com.fable.browser.engine

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * C++20 native DevTools core: Heap Snapshot indexer & retainer/leak scorer,
 * /proc/self/smaps_rollup + /proc/self/stat + /proc/self/task Level 4 Engine Diagnostics,
 * and C++20 CPU/Frame Flame Profile aggregator.
 * Falls back cleanly to Kotlin implementation during host JVM unit tests when libfable_fast.so is absent.
 */
object NativeDevToolsCore {

    @Volatile private var nativeReady: Boolean = false
    private val fallbackSnapshots = ConcurrentHashMap<String, JSONObject>()

    init {
        nativeReady = runCatching {
            System.loadLibrary("fable_fast")
            true
        }.getOrDefault(false)
    }

    val isNativeAvailable: Boolean get() = nativeReady

    private external fun nativeIndexHeapSnapshot(id: String, rawJson: String): String
    private external fun nativeDiffHeapSnapshots(baseId: String, targetId: String): String
    private external fun nativeReadProcessMemStats(): String
    private external fun nativeReadEngineDiagnostics(): String
    private external fun nativeReadLevel11ProcessSnapshot(): String
    private external fun nativeAggregateFlameProfile(rawJson: String): String
    private external fun nativeClearHeapSnapshots()

    fun indexHeapSnapshot(id: String, rawJson: String): String {
        if (nativeReady) {
            val out = runCatching { nativeIndexHeapSnapshot(id, rawJson) }.getOrNull()
            if (!out.isNullOrBlank()) return out
        }
        return fallbackIndex(id, rawJson)
    }

    fun diffHeapSnapshots(baseId: String, targetId: String): String {
        if (nativeReady) {
            val out = runCatching { nativeDiffHeapSnapshots(baseId, targetId) }.getOrNull()
            if (!out.isNullOrBlank()) return out
        }
        return fallbackDiff(baseId, targetId)
    }

    fun readProcessMemStats(): String {
        if (nativeReady) {
            val out = runCatching { nativeReadProcessMemStats() }.getOrNull()
            if (!out.isNullOrBlank()) return out
        }
        val rt = Runtime.getRuntime()
        val usedKb = (rt.totalMemory() - rt.freeMemory()) / 1024L
        return JSONObject().apply {
            put("ok", true)
            put("vmRssKb", usedKb)
            put("vmSizeKb", rt.maxMemory() / 1024L)
            put("vmDataKb", usedKb)
            put("vmSwapKb", 0L)
            put("threads", Thread.activeCount())
            put("fdCount", 0)
        }.toString()
    }

    fun readEngineDiagnostics(): String {
        if (nativeReady) {
            val out = runCatching { nativeReadEngineDiagnostics() }.getOrNull()
            if (!out.isNullOrBlank()) return out
        }
        val rt = Runtime.getRuntime()
        val usedKb = (rt.totalMemory() - rt.freeMemory()) / 1024L
        return JSONObject().apply {
            put("ok", true)
            put("pssKb", usedKb)
            put("privateDirtyKb", usedKb)
            put("sharedCleanKb", 0L)
            put("swapPssKb", 0L)
            put("anonKb", usedKb)
            put("vmRssKb", usedKb)
            put("threads", Thread.activeCount())
            put("fdCount", 0)
            put("utimeTicks", 0L)
            put("stimeTicks", 0L)
            put("minflt", 0L)
            put("majflt", 0L)
            put("threadGroups", JSONArray().put(JSONObject().put("n", "jvm-main").put("c", Thread.activeCount())))
        }.toString()
    }


    fun readLevel11ProcessSnapshot(): String {
        if (nativeReady) {
            val out = runCatching { nativeReadLevel11ProcessSnapshot() }.getOrNull()
            if (!out.isNullOrBlank()) return out
        }
        return fallbackLevel11ProcessSnapshot()
    }

    private fun fallbackLevel11ProcessSnapshot(): String {
        val rt = Runtime.getRuntime()
        val usedKb = (rt.totalMemory() - rt.freeMemory()) / 1024L
        var vmRssKb = usedKb
        var vmSizeKb = rt.maxMemory() / 1024L
        var threads = Thread.activeCount().toLong()
        runCatching {
            val f = java.io.File("/proc/self/status")
            if (f.isFile) {
                f.forEachLine { line ->
                    when {
                        line.startsWith("VmRSS:") -> vmRssKb = line.filter { it.isDigit() }.toLongOrNull() ?: vmRssKb
                        line.startsWith("VmSize:") -> vmSizeKb = line.filter { it.isDigit() }.toLongOrNull() ?: vmSizeKb
                        line.startsWith("Threads:") -> threads = line.filter { it.isDigit() }.toLongOrNull() ?: threads
                    }
                }
            }
        }
        var pssKb = vmRssKb
        var privDirtyKb = usedKb
        runCatching {
            val f = java.io.File("/proc/self/smaps_rollup")
            if (f.isFile) {
                f.forEachLine { line ->
                    when {
                        line.startsWith("Pss:") -> pssKb = line.filter { it.isDigit() }.toLongOrNull() ?: pssKb
                        line.startsWith("Private_Dirty:") -> privDirtyKb = line.filter { it.isDigit() }.toLongOrNull() ?: privDirtyKb
                    }
                }
            }
        }
        var vmaRegions = 0L
        var vmaKb = 0L
        var rwxRegions = 0L
        var rwxKb = 0L
        runCatching {
            val f = java.io.File("/proc/self/maps")
            if (f.isFile) {
                f.forEachLine { line ->
                    val sp = line.indexOf(' ')
                    if (sp > 0) {
                        val dash = line.indexOf('-')
                        if (dash in 1 until sp) {
                            val s = line.substring(0, dash).toLongOrNull(16)
                            val e = line.substring(dash + 1, sp).toLongOrNull(16)
                            if (s != null && e != null && e > s) {
                                val kb = (e - s) ushr 10
                                vmaRegions++
                                vmaKb += kb
                                val perms = line.substring(sp + 1).take(4)
                                if (perms.length >= 3 && perms[1] == 'w' && perms[2] == 'x') {
                                    rwxRegions++
                                    rwxKb += kb
                                }
                            }
                        }
                    }
                }
            }
        }
        return JSONObject().apply {
            put("ok", true)
            put("level", 11)
            put("source", "jvm-procfs-fallback")
            put("process", JSONObject().apply {
                put("name", "jvm-fallback")
                put("pid", runCatching { android.os.Process.myPid() }.getOrDefault(0))
                put("threads", threads)
                put("fdCount", runCatching { java.io.File("/proc/self/fd").list()?.size ?: 0 }.getOrDefault(0))
                put("utimeTicks", 0L)
                put("stimeTicks", 0L)
                put("minflt", 0L)
                put("majflt", 0L)
            })
            put("statusKb", JSONObject().apply {
                put("vmRss", vmRssKb)
                put("vmSize", vmSizeKb)
                put("vmData", usedKb)
                put("vmSwap", 0L)
            })
            put("smapsRollupKb", JSONObject().apply {
                put("rss", vmRssKb)
                put("pss", pssKb)
                put("privateDirty", privDirtyKb)
                put("swapPss", 0L)
                put("anonymous", usedKb)
            })
            put("vmaSummary", JSONObject().apply {
                put("totalRegions", vmaRegions)
                put("totalKb", vmaKb)
                put("rwxRegions", rwxRegions)
                put("rwxKb", rwxKb)
            })
            put("vmaCategories", JSONArray())
            put("topMappings", JSONArray())
            put("threadGroups", JSONArray().put(JSONObject().put("name", "jvm-main").put("count", threads)))
            put("topThreads", JSONArray())
            put("fdCategories", JSONObject())
            put("systemMemKb", JSONObject())
            put("loadAvg", JSONArray())
        }.toString()
    }

    fun aggregateFlameProfile(rawJson: String): String {
        if (nativeReady) {
            val out = runCatching { nativeAggregateFlameProfile(rawJson) }.getOrNull()
            if (!out.isNullOrBlank()) return out
        }
        val arr = runCatching { JSONArray(rawJson) }.getOrNull() ?: JSONArray()
        val map = LinkedHashMap<String, Triple<String, Long, Long>>()
        var total = 0L
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val n = o.optString("n")
            if (n.isBlank()) continue
            val k = o.optString("k").ifBlank { "js" }
            val ms = o.optLong("ms", 0L).coerceAtLeast(0L)
            val prev = map[n]
            map[n] = Triple(prev?.first ?: k, (prev?.second ?: 0L) + ms, (prev?.third ?: 0L) + 1L)
            total += ms
        }
        val sorted = map.entries.sortedByDescending { it.value.second }
        val nodes = JSONArray()
        sorted.take(25).forEach { (n, tr) ->
            val pct = if (total > 0L) ((tr.second * 100L) / total).toInt() else 0
            nodes.put(JSONObject().put("n", n).put("k", tr.first).put("ms", tr.second).put("hits", tr.third).put("pct", pct))
        }
        return JSONObject().put("ok", true).put("totalMs", total).put("nodes", nodes).toString()
    }

    fun clearSnapshots() {
        fallbackSnapshots.clear()
        if (nativeReady) {
            runCatching { nativeClearHeapSnapshots() }
        }
    }

    private fun fallbackIndex(id: String, rawJson: String): String {
        val raw = runCatching { JSONObject(rawJson) }.getOrElse { JSONObject() }
        val ctors = raw.optJSONArray("ctors") ?: JSONArray()
        val agg = LinkedHashMap<String, Pair<Long, Long>>()
        var totalObj = 0L
        var totalBytes = 0L
        for (i in 0 until ctors.length()) {
            val o = ctors.optJSONObject(i) ?: continue
            val n = o.optString("n")
            if (n.isBlank()) continue
            val c = o.optLong("c", 0L).coerceAtLeast(0L)
            val b = o.optLong("b", 0L).coerceAtLeast(0L)
            val prev = agg[n]
            agg[n] = ((prev?.first ?: 0L) + c) to ((prev?.second ?: 0L) + b)
            totalObj += c
            totalBytes += b
        }
        val sorted = agg.entries.sortedWith(
            compareByDescending<Map.Entry<String, Pair<Long, Long>>> { it.value.second }
                .thenByDescending { it.value.first }
        )
        val topArr = JSONArray()
        sorted.take(40).forEach { (n, pair) ->
            topArr.put(JSONObject().put("n", n).put("c", pair.first).put("b", pair.second))
        }
        val retainers = raw.optJSONArray("retainers") ?: JSONArray()
        val res = JSONObject().apply {
            put("ok", true)
            put("id", id)
            put("ts", raw.optLong("ts", System.currentTimeMillis()))
            put("totalObjects", totalObj)
            put("totalBytes", totalBytes)
            put("domNodes", raw.optLong("domNodes", 0L))
            put("detachedDom", raw.optLong("detachedDom", 0L))
            put("abBytes", raw.optLong("abBytes", 0L))
            put("wasmBytes", raw.optLong("wasmBytes", 0L))
            put("jsHeapUsed", raw.optLong("jsHeapUsed", 0L))
            put("jsHeapTotal", raw.optLong("jsHeapTotal", 0L))
            put("jsHeapLimit", raw.optLong("jsHeapLimit", 0L))
            put("ctorKinds", sorted.size)
            put("retainers", retainers)
            put("top", topArr)
        }
        fallbackSnapshots[id] = res
        return res.toString()
    }

    private fun fallbackDiff(baseId: String, targetId: String): String {
        val base = fallbackSnapshots[baseId] ?: return """{"ok":false,"error":"snapshot_not_found"}"""
        val target = fallbackSnapshots[targetId] ?: return """{"ok":false,"error":"snapshot_not_found"}"""
        val baseMap = HashMap<String, Pair<Long, Long>>()
        val bTop = base.optJSONArray("top") ?: JSONArray()
        for (i in 0 until bTop.length()) {
            val o = bTop.optJSONObject(i) ?: continue
            baseMap[o.optString("n")] = o.optLong("c") to o.optLong("b")
        }
        val targetMap = HashMap<String, Pair<Long, Long>>()
        val tTop = target.optJSONArray("top") ?: JSONArray()
        for (i in 0 until tTop.length()) {
            val o = tTop.optJSONObject(i) ?: continue
            targetMap[o.optString("n")] = o.optLong("c") to o.optLong("b")
        }
        val keys = (baseMap.keys + targetMap.keys)
        data class Row(val n: String, val dc: Long, val db: Long, val c: Long, val b: Long)
        val rows = keys.mapNotNull { k ->
            val bp = baseMap[k] ?: (0L to 0L)
            val tp = targetMap[k] ?: (0L to 0L)
            val dc = tp.first - bp.first
            val db = tp.second - bp.second
            if (dc == 0L && db == 0L) null else Row(k, dc, db, tp.first, tp.second)
        }.sortedWith(compareByDescending<Row> { it.db }.thenByDescending { it.dc })

        val dObj = target.optLong("totalObjects") - base.optLong("totalObjects")
        val dBytes = target.optLong("totalBytes") - base.optLong("totalBytes")
        val dDet = target.optLong("detachedDom") - base.optLong("detachedDom")
        val leakScore = ((if (dDet > 0) (dDet * 12).coerceAtMost(50) else 0) +
            (if (dObj > 100) (dObj / 20).coerceAtMost(30) else 0) +
            (if (dBytes > 65536) (dBytes / 65536).coerceAtMost(20) else 0)).toInt().coerceIn(0, 100)

        val arr = JSONArray()
        rows.take(30).forEach { r ->
            arr.put(JSONObject().put("n", r.n).put("dc", r.dc).put("db", r.db).put("c", r.c).put("b", r.b))
        }
        return JSONObject().apply {
            put("ok", true)
            put("baseId", baseId)
            put("targetId", targetId)
            put("deltaObjects", dObj)
            put("deltaBytes", dBytes)
            put("deltaDom", target.optLong("domNodes") - base.optLong("domNodes"))
            put("deltaDetachedDom", dDet)
            put("deltaAbBytes", target.optLong("abBytes") - base.optLong("abBytes"))
            put("deltaWasmBytes", target.optLong("wasmBytes") - base.optLong("wasmBytes"))
            put("leakScore", leakScore)
            put("deltas", arr)
        }.toString()
    }
}
