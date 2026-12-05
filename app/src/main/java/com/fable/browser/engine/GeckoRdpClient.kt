package com.fable.browser.engine

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Level 3 Native GeckoView Mozilla Remote Debugging Protocol (RDP) local socket client.
 * Connects strictly on-demand inside the app's own process to GeckoView's debugger socket
 * (`<packageName>/firefox-debugger-socket`) when `setRemoteDebuggingEnabled(true)` is active.
 * Exposes genuine SpiderMonkey thread pause/resume/step, call-stack frames, sources, and breakpoints.
 */
class GeckoRdpClient(private val packageName: String) {
    data class RdpStatus(
        val connected: Boolean = false,
        val paused: Boolean = false,
        val socketName: String = "",
        val appType: String = "",
        val threadActor: String = "",
        val targetActor: String = "",
        val consoleActor: String = "",
        val memoryActor: String = "",
        val pauseReason: String = "",
        val frames: List<String> = emptyList(),
        val sources: List<String> = emptyList(),
        val note: String = "Disconnected (tap Connect RDP on GeckoView)"
    )

    private var socket: LocalSocket? = null
    private var input: BufferedInputStream? = null
    private var output: OutputStream? = null
    private var current = RdpStatus()

    @Synchronized
    fun status(): RdpStatus = current

    @Synchronized
    fun connect(): RdpStatus {
        disconnect()
        val candidates = listOf(
            "$packageName/firefox-debugger-socket",
            "firefox-debugger-socket"
        )
        var lastErr = "GeckoView RDP socket not found"
        for (addrName in candidates) {
            val s = LocalSocket()
            try {
                s.connect(LocalSocketAddress(addrName, LocalSocketAddress.Namespace.ABSTRACT))
                s.soTimeout = 3_500
                val ins = BufferedInputStream(s.inputStream, 8192)
                val outs = s.outputStream
                val greeting = readPacket(ins)
                    ?: throw IllegalStateException("Empty RDP greeting")
                socket = s
                input = ins
                output = outs

                val appType = greeting.optString("applicationType", "browser")
                // Query root listTabs to find active tab target & thread actors
                val tabsResp = sendAndWait("root", JSONObject().put("type", "listTabs"), "tabs")
                val tabs = tabsResp?.optJSONArray("tabs") ?: JSONArray()
                var targetActor = ""
                var threadActor = ""
                var consoleActor = ""
                var memoryActor = ""
                if (tabs.length() > 0) {
                    val tabObj = tabs.optJSONObject(0)
                    targetActor = tabObj?.optString("actor").orEmpty()
                    consoleActor = tabObj?.optString("consoleActor").orEmpty()
                    memoryActor = tabObj?.optString("memoryActor").orEmpty()
                    threadActor = tabObj?.optString("threadActor").orEmpty()
                    if (targetActor.isNotBlank() && threadActor.isBlank()) {
                        val tgt = sendAndWait(targetActor, JSONObject().put("type", "getTarget"), "frame")
                        val frame = tgt?.optJSONObject("frame") ?: tgt
                        threadActor = frame?.optString("threadActor").orEmpty()
                        if (consoleActor.isBlank()) consoleActor = frame?.optString("consoleActor").orEmpty()
                        if (memoryActor.isBlank()) memoryActor = frame?.optString("memoryActor").orEmpty()
                    }
                    if (threadActor.isNotBlank()) {
                        sendAndWait(threadActor, JSONObject().put("type", "attach"), null)
                    }
                }
                val sources = fetchSourcesInternal(threadActor)
                current = RdpStatus(
                    connected = true,
                    paused = false,
                    socketName = "@$addrName",
                    appType = appType,
                    threadActor = threadActor,
                    targetActor = targetActor,
                    consoleActor = consoleActor,
                    memoryActor = memoryActor,
                    sources = sources,
                    note = if (threadActor.isNotBlank()) "Connected native SpiderMonkey RDP ($threadActor)" else "Connected RDP root ($appType, ${tabs.length()} tab(s))"
                )
                return current
            } catch (t: Throwable) {
                lastErr = t.message ?: t::class.java.simpleName
                runCatching { s.close() }
            }
        }
        current = RdpStatus(connected = false, note = "Gecko RDP unavailable: $lastErr")
        return current
    }

    @Synchronized
    fun pause(): RdpStatus {
        val ta = current.threadActor
        if (!current.connected || ta.isBlank()) return current.copy(note = "Connect GeckoView RDP first")
        return runCatching {
            val res = sendAndWait(ta, JSONObject().put("type", "interrupt"), "why")
            val reason = res?.optJSONObject("why")?.optString("type").orEmpty().ifBlank { "interrupted" }
            val frames = fetchFramesInternal(ta)
            current = current.copy(paused = true, pauseReason = reason, frames = frames, note = "Paused ($reason) · ${frames.size} frame(s)")
            current
        }.getOrElse { e ->
            current = current.copy(note = "Pause failed: ${e.message}")
            current
        }
    }

    @Synchronized
    fun resume(limitType: String? = null): RdpStatus {
        val ta = current.threadActor
        if (!current.connected || ta.isBlank()) return current.copy(note = "Connect GeckoView RDP first")
        return runCatching {
            val req = JSONObject().put("type", "resume")
            if (!limitType.isNullOrBlank()) {
                req.put("resumeLimit", JSONObject().put("type", limitType))
            }
            sendAndWait(ta, req, null)
            val frames = if (limitType != null) fetchFramesInternal(ta) else emptyList()
            current = current.copy(
                paused = limitType != null,
                pauseReason = limitType ?: "",
                frames = frames,
                note = if (limitType != null) "Stepped ($limitType)" else "Resumed execution"
            )
            current
        }.getOrElse { e ->
            current = current.copy(note = "Resume failed: ${e.message}")
            current
        }
    }

    @Synchronized
    fun setBreakpoint(sourceUrl: String, line: Int, condition: String = ""): String {
        val ta = current.threadActor
        if (!current.connected || ta.isBlank()) return "Connect GeckoView RDP first"
        return runCatching {
            val loc = JSONObject().put("sourceUrl", sourceUrl).put("line", line.coerceAtLeast(1))
            val req = JSONObject().put("type", "setBreakpoint").put("location", loc)
            if (condition.isNotBlank()) req.put("options", JSONObject().put("condition", condition))
            sendAndWait(ta, req, null)
            "Native RDP breakpoint set at $sourceUrl:$line"
        }.getOrElse { "RDP breakpoint failed: ${it.message}" }
    }

    @Synchronized
    fun disconnect() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { socket?.close() }
        input = null
        output = null
        socket = null
        current = RdpStatus(connected = false, note = "Disconnected")
    }

    private fun fetchFramesInternal(threadActor: String): List<String> {
        if (threadActor.isBlank()) return emptyList()
        val resp = runCatching { sendAndWait(threadActor, JSONObject().put("type", "frames").put("start", 0).put("count", 20), "frames") }.getOrNull()
        val arr = resp?.optJSONArray("frames") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val f = arr.optJSONObject(i) ?: return@mapNotNull null
            val where = f.optJSONObject("where")
            val src = where?.optJSONObject("source")?.optString("url").orEmpty().substringAfterLast('/').ifBlank { "(anon)" }
            val line = where?.optInt("line", 0) ?: 0
            val fn = f.optString("displayName").ifBlank { "(anonymous)" }
            "$fn @ $src:$line"
        }
    }

    private fun fetchSourcesInternal(threadActor: String): List<String> {
        if (threadActor.isBlank()) return emptyList()
        val resp = runCatching { sendAndWait(threadActor, JSONObject().put("type", "sources"), "sources") }.getOrNull()
        val arr = resp?.optJSONArray("sources") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.optString("url")?.takeIf { it.isNotBlank() }
        }.take(60)
    }

    private fun sendAndWait(toActor: String, payload: JSONObject, expectedKey: String?): JSONObject? {
        val outs = output ?: return null
        val ins = input ?: return null
        payload.put("to", toActor)
        outs.write(encodeRdpPacket(payload))
        outs.flush()
        repeat(6) {
            val pkt = readPacket(ins) ?: return null
            if (pkt.optString("from") == toActor || expectedKey == null || pkt.has(expectedKey) || pkt.has("error")) {
                return pkt
            }
        }
        return null
    }


    /**
     * Level 11 Non-Invasive SpiderMonkey / GeckoView Native RDP Snapshot.
     * Queries GeckoView's own debugger socket strictly read-only without pausing page execution
     * or editing a single byte of website code:
     *  - root: getRoot, listTabs, listProcesses, listWorkers, listServiceWorkerRegistrations
     *  - deviceActor: getDescription (Gecko/SpiderMonkey build, hardware, arch, RAM)
     *  - memoryActor: attach, getState, measure, residentUnique, takeCensus (C++ GC coarseType/objectClass/scripts/strings/internalType), detach
     *  - threadActor: attach, sources (all JS/WASM scripts including eval/dynamic/sourceMaps), detach
     *  - styleSheetsActor: getStyleSheets (cross-origin CSS rule counts)
     */
    @Synchronized
    fun captureLevel11Snapshot(activePageUrl: String = ""): JSONObject {
        val t0 = System.currentTimeMillis()
        val result = JSONObject().apply {
            put("ok", false)
            put("level", 11)
            put("source", "geckoview-spidermonkey-rdp")
            put("activePageUrl", activePageUrl)
            put("zeroPageCodeMutation", true)
        }
        val candidates = listOf(
            "$packageName/firefox-debugger-socket",
            "firefox-debugger-socket"
        )
        var s: LocalSocket? = null
        var ins: BufferedInputStream? = null
        var outs: OutputStream? = null
        var lastErr = "GeckoView RDP socket unavailable"
        var connectedAddr = ""

        for (addrName in candidates) {
            val cand = LocalSocket()
            try {
                cand.connect(LocalSocketAddress(addrName, LocalSocketAddress.Namespace.ABSTRACT))
                cand.soTimeout = 2_200
                val bi = BufferedInputStream(cand.inputStream, 16384)
                val bo = cand.outputStream
                val greeting = readPacket(bi) ?: throw IllegalStateException("Empty RDP greeting")
                s = cand
                ins = bi
                outs = bo
                connectedAddr = "@$addrName"
                result.put("greeting", greeting)
                break
            } catch (t: Throwable) {
                lastErr = t.message ?: t::class.java.simpleName
                runCatching { cand.close() }
            }
        }

        val connSocket = s
        val connIn = ins
        val connOut = outs
        if (connSocket == null || connIn == null || connOut == null) {
            result.put("error", lastErr)
            result.put("elapsedMs", System.currentTimeMillis() - t0)
            return result
        }

        fun req(toActor: String, payload: JSONObject, expectedKeys: Set<String> = emptySet()): JSONObject? {
            return runCatching {
                payload.put("to", toActor)
                connOut.write(encodeRdpPacket(payload))
                connOut.flush()
                repeat(14) {
                    val pkt = readPacket(connIn) ?: return@runCatching null
                    val from = pkt.optString("from")
                    if (from == toActor) {
                        if (pkt.has("error")) return@runCatching pkt
                        if (expectedKeys.isEmpty() || expectedKeys.any { pkt.has(it) }) return@runCatching pkt
                        // Skip unsolicited event packets from same actor (e.g. newSource / frameUpdate)
                        val evType = pkt.optString("type")
                        if (evType.isEmpty() || evType !in UNSOLICITED_RDP_EVENTS) return@runCatching pkt
                    }
                }
                null
            }.getOrNull()
        }

        try {
            result.put("ok", true)
            result.put("socket", connectedAddr)

            val rootInfo = req("root", JSONObject().put("type", "getRoot"), setOf("deviceActor", "preferenceActor", "heapSnapshotFileActor", "performanceActor"))
            if (rootInfo != null) result.put("root", rootInfo)

            val deviceActor = rootInfo?.optString("deviceActor").orEmpty()
            if (deviceActor.isNotBlank()) {
                val devDesc = req(deviceActor, JSONObject().put("type", "getDescription"), setOf("value"))
                if (devDesc != null) result.put("deviceDescription", devDesc.optJSONObject("value") ?: devDesc)
            }

            val procs = req("root", JSONObject().put("type", "listProcesses"), setOf("processes"))
            if (procs != null) result.put("processes", procs.optJSONArray("processes") ?: procs)

            val workers = req("root", JSONObject().put("type", "listWorkers"), setOf("workers"))
            if (workers != null) result.put("workers", workers.optJSONArray("workers") ?: workers)

            val swRegs = req("root", JSONObject().put("type", "listServiceWorkerRegistrations"), setOf("registrations"))
            if (swRegs != null) result.put("serviceWorkerRegistrations", swRegs.optJSONArray("registrations") ?: swRegs)

            val tabsResp = req("root", JSONObject().put("type", "listTabs"), setOf("tabs"))
            val tabs = tabsResp?.optJSONArray("tabs") ?: JSONArray()
            result.put("tabCount", tabs.length())
            val tabSummary = JSONArray()
            var chosenTab: JSONObject? = null
            val cleanActive = activePageUrl.substringBefore('#').trimEnd('/')
            for (i in 0 until tabs.length()) {
                val t = tabs.optJSONObject(i) ?: continue
                val tUrl = t.optString("url")
                tabSummary.put(JSONObject().apply {
                    put("actor", t.optString("actor"))
                    put("url", tUrl)
                    put("title", t.optString("title"))
                    put("outerWindowID", t.optLong("outerWindowID", -1L))
                    put("browsingContextID", t.optLong("browsingContextID", -1L))
                })
                if (chosenTab == null) chosenTab = t
                if (cleanActive.isNotBlank() && tUrl.substringBefore('#').trimEnd('/') == cleanActive) {
                    chosenTab = t
                }
            }
            result.put("tabs", tabSummary)

            if (chosenTab != null) {
                var targetActor = chosenTab.optString("actor")
                var threadActor = chosenTab.optString("threadActor")
                var consoleActor = chosenTab.optString("consoleActor")
                var memoryActor = chosenTab.optString("memoryActor")
                var styleSheetsActor = chosenTab.optString("styleSheetsActor")

                if (targetActor.isNotBlank() && (memoryActor.isBlank() || threadActor.isBlank())) {
                    val tgt = req(targetActor, JSONObject().put("type", "getTarget"), setOf("frame", "memoryActor", "threadActor"))
                    val frame = tgt?.optJSONObject("frame") ?: tgt
                    if (frame != null) {
                        if (threadActor.isBlank()) threadActor = frame.optString("threadActor")
                        if (consoleActor.isBlank()) consoleActor = frame.optString("consoleActor")
                        if (memoryActor.isBlank()) memoryActor = frame.optString("memoryActor")
                        if (styleSheetsActor.isBlank()) styleSheetsActor = frame.optString("styleSheetsActor")
                        result.put("targetFrame", JSONObject().apply {
                            put("actor", frame.optString("actor"))
                            put("url", frame.optString("url"))
                            put("title", frame.optString("title"))
                            put("browsingContextID", frame.optLong("browsingContextID", -1L))
                            put("outerWindowID", frame.optLong("outerWindowID", -1L))
                            put("threadActor", threadActor)
                            put("consoleActor", consoleActor)
                            put("memoryActor", memoryActor)
                            put("styleSheetsActor", styleSheetsActor)
                        })
                    }
                }

                // SpiderMonkey native C++ GC Memory Actor (measure, residentUnique, takeCensus)
                if (memoryActor.isNotBlank()) {
                    val memObj = JSONObject().put("actor", memoryActor)
                    val attachRes = req(memoryActor, JSONObject().put("type", "attach"))
                    memObj.put("attached", attachRes != null && !attachRes.has("error"))
                    val stateRes = req(memoryActor, JSONObject().put("type", "getState"), setOf("state"))
                    if (stateRes != null) memObj.put("state", stateRes.optString("state"))
                    val measureRes = req(memoryActor, JSONObject().put("type", "measure"), setOf("total", "objects", "strings", "scripts", "other"))
                    if (measureRes != null) memObj.put("measure", measureRes)
                    val ussRes = req(memoryActor, JSONObject().put("type", "residentUnique"), setOf("value"))
                    if (ussRes != null) memObj.put("residentUniqueBytes", ussRes.optLong("value", -1L))

                    // Full SpiderMonkey C++ GC heap census (coarseType -> JSClass / script filename / strings / internalType!)
                    val breakdown = JSONObject().apply {
                        put("by", "coarseType")
                        put("objects", JSONObject().put("by", "objectClass").put("then", JSONObject().put("by", "count").put("count", true).put("bytes", true)))
                        put("scripts", JSONObject().put("by", "filename").put("then", JSONObject().put("by", "count").put("count", true).put("bytes", true)))
                        put("strings", JSONObject().put("by", "count").put("count", true).put("bytes", true))
                        put("other", JSONObject().put("by", "internalType").put("then", JSONObject().put("by", "count").put("count", true).put("bytes", true)))
                    }
                    val censusRes = req(
                        memoryActor,
                        JSONObject().put("type", "takeCensus").put("breakdown", breakdown),
                        setOf("objects", "scripts", "strings", "other")
                    )
                    if (censusRes != null) {
                        val censusStr = censusRes.toString()
                        if (censusStr.length <= 1_500_000) {
                            memObj.put("census", censusRes)
                        } else {
                            memObj.put("censusTruncatedBytes", censusStr.length)
                            memObj.put("censusStrings", censusRes.optJSONObject("strings") ?: JSONObject())
                            memObj.put("censusOther", censusRes.optJSONObject("other") ?: JSONObject())
                        }
                    }
                    req(memoryActor, JSONObject().put("type", "detach"))
                    result.put("spiderMonkeyMemory", memObj)
                }

                // SpiderMonkey Thread Actor loaded JS/WASM sources (attach -> sources -> immediate detach; never pauses!)
                if (threadActor.isNotBlank()) {
                    val attachTh = req(
                        threadActor,
                        JSONObject().put("type", "attach").put("options", JSONObject().put("pauseOnExceptions", false))
                    )
                    val srcResp = req(threadActor, JSONObject().put("type", "sources"), setOf("sources"))
                    val srcArr = srcResp?.optJSONArray("sources") ?: JSONArray()
                    val cleanSources = JSONArray()
                    for (i in 0 until minOf(srcArr.length(), 300)) {
                        val so = srcArr.optJSONObject(i) ?: continue
                        cleanSources.put(JSONObject().apply {
                            put("url", so.optString("url"))
                            put("introductionType", so.optString("introductionType"))
                            put("sourceMapURL", so.optString("sourceMapURL"))
                            put("isBlackBoxed", so.optBoolean("isBlackBoxed", false))
                            put("extensionName", so.optString("extensionName"))
                        })
                    }
                    req(threadActor, JSONObject().put("type", "detach"))
                    result.put("spiderMonkeySourcesCount", srcArr.length())
                    result.put("spiderMonkeySources", cleanSources)
                    result.put("threadAttached", attachTh != null && !attachTh.has("error"))
                }

                // Gecko StyleSheets Actor (includes cross-origin sheets & rule counts)
                if (styleSheetsActor.isNotBlank()) {
                    val ssResp = req(styleSheetsActor, JSONObject().put("type", "getStyleSheets"), setOf("styleSheets"))
                    val ssArr = ssResp?.optJSONArray("styleSheets")
                    if (ssArr != null) {
                        val outSs = JSONArray()
                        for (i in 0 until minOf(ssArr.length(), 120)) {
                            val st = ssArr.optJSONObject(i) ?: continue
                            outSs.put(JSONObject().apply {
                                put("href", st.optString("href"))
                                put("ruleCount", st.optInt("ruleCount", 0))
                                put("disabled", st.optBoolean("disabled", false))
                                put("system", st.optBoolean("system", false))
                            })
                        }
                        result.put("geckoStyleSheets", outSs)
                    }
                }
            }
        } catch (t: Throwable) {
            result.put("partialError", t.message ?: t::class.java.simpleName)
        } finally {
            runCatching { connIn.close() }
            runCatching { connOut.close() }
            runCatching { connSocket.close() }
        }
        result.put("elapsedMs", System.currentTimeMillis() - t0)
        return result
    }

    companion object {
        private val UNSOLICITED_RDP_EVENTS = setOf(
            "newSource", "tabListChanged", "workerListChanged", "serviceWorkerRegistrationListChanged",
            "processListChanged", "frameUpdate", "documentEvent", "resource-available-form",
            "resources-available-array", "networkEvent", "consoleAPICall", "pageError"
        )

        fun encodeRdpPacket(json: JSONObject): ByteArray {
            val body = json.toString().toByteArray(Charsets.UTF_8)
            val prefix = "${body.size}:".toByteArray(Charsets.US_ASCII)
            return prefix + body
        }

        fun readPacket(ins: InputStream): JSONObject? {
            val lenBuf = ByteArrayOutputStream(16)
            var headerBytes = 0
            while (true) {
                val b = ins.read()
                if (b < 0) return null
                if (++headerBytes > 16) throw IllegalStateException("Malformed RDP packet header")
                if (b == ':'.code) break
                if (b in '0'.code..'9'.code) {
                    lenBuf.write(b)
                } else if (b != ' '.code && b != '
'.code && b != ''.code) {
                    throw IllegalStateException("Unexpected RDP header byte: $b")
                }
                if (lenBuf.size() > 12) throw IllegalStateException("Malformed RDP packet header")
            }
            val length = lenBuf.toString(Charsets.US_ASCII.name()).toIntOrNull()
                ?.takeIf { it in 2..(4 * 1024 * 1024) }
                ?: return null
            val data = ByteArray(length)
            var off = 0
            while (off < length) {
                val r = ins.read(data, off, length - off)
                if (r <= 0) return null
                off += r
            }
            return JSONObject(String(data, Charsets.UTF_8))
        }
    }
}
