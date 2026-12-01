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

    companion object {
        fun encodeRdpPacket(json: JSONObject): ByteArray {
            val body = json.toString().toByteArray(Charsets.UTF_8)
            val prefix = "${body.size}:".toByteArray(Charsets.US_ASCII)
            return prefix + body
        }

        fun readPacket(ins: InputStream): JSONObject? {
            val lenBuf = ByteArrayOutputStream(16)
            while (true) {
                val b = ins.read()
                if (b < 0) return null
                if (b == ':'.code) break
                if (b in '0'.code..'9'.code) lenBuf.write(b)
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
