package com.fable.browser.engine

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * C++20 native DevTools Heap Snapshot indexer, leak diff engine, and process memory telemetry.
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

        val arr = JSONArray()
        rows.take(30).forEach { r ->
            arr.put(JSONObject().put("n", r.n).put("dc", r.dc).put("db", r.db).put("c", r.c).put("b", r.b))
        }
        return JSONObject().apply {
            put("ok", true)
            put("baseId", baseId)
            put("targetId", targetId)
            put("deltaObjects", target.optLong("totalObjects") - base.optLong("totalObjects"))
            put("deltaBytes", target.optLong("totalBytes") - base.optLong("totalBytes"))
            put("deltaDom", target.optLong("domNodes") - base.optLong("domNodes"))
            put("deltaDetachedDom", target.optLong("detachedDom") - base.optLong("detachedDom"))
            put("deltaAbBytes", target.optLong("abBytes") - base.optLong("abBytes"))
            put("deltaWasmBytes", target.optLong("wasmBytes") - base.optLong("wasmBytes"))
            put("deltas", arr)
        }.toString()
    }
}
