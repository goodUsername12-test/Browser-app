package com.fable.browser.engine

import com.fable.browser.data.prefs.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToLong

object WebsiteMemoryEngine {
    const val MIN_PANEL_WIDTH_PCT = 55
    const val MAX_PANEL_WIDTH_PCT = 100
    const val DEFAULT_PANEL_WIDTH_PCT = 88

    const val MIN_PANEL_HEIGHT_PCT = 40
    const val MAX_PANEL_HEIGHT_PCT = 95
    const val DEFAULT_PANEL_HEIGHT_PCT = 62

    const val MIN_PANEL_SCALE_PCT = 60
    const val MAX_PANEL_SCALE_PCT = 140
    const val DEFAULT_PANEL_SCALE_PCT = 100

    const val DEFAULT_PANEL_POS_X = 0.06f
    const val DEFAULT_PANEL_POS_Y = 0.20f

    const val MIN_TIMEOUT_SEC = 1
    const val MAX_TIMEOUT_SEC = 80
    const val DEFAULT_TIMEOUT_SEC = 15

    private val CHANNEL_ID: String = "_mev_" + UUID.randomUUID().toString().replace("-", "").take(14)

    fun clampPanelWidthPct(pct: Int): Int = pct.coerceIn(MIN_PANEL_WIDTH_PCT, MAX_PANEL_WIDTH_PCT)

    fun clampPanelHeightPct(pct: Int): Int = pct.coerceIn(MIN_PANEL_HEIGHT_PCT, MAX_PANEL_HEIGHT_PCT)

    fun clampPanelScalePct(pct: Int): Int = pct.coerceIn(MIN_PANEL_SCALE_PCT, MAX_PANEL_SCALE_PCT)

    fun clampTimeoutSec(sec: Int): Int = sec.coerceIn(MIN_TIMEOUT_SEC, MAX_TIMEOUT_SEC)

    fun normalizeNumericInput(raw: String, dataType: MemDataType): String {
        val t = raw.trim()
        if (dataType == MemDataType.STRING || dataType == MemDataType.AOB) return t
        if (t.contains("..") || t.contains(";") || t.contains(":")) return t
        val cleaned = t.replace(",", "").replace("_", "").replace(" ", "")
        if (cleaned.startsWith("0x", ignoreCase = true) || cleaned.startsWith("-0x", ignoreCase = true)) {
            val neg = cleaned.startsWith("-")
            val hexPart = cleaned.removePrefix("-").removePrefix("0x").removePrefix("0X")
            val parsed = runCatching { java.lang.Long.parseUnsignedLong(hexPart, 16) }.getOrNull()
            if (parsed != null) return if (neg) "-$parsed" else parsed.toString()
        }
        return if (cleaned.isNotEmpty() && cleaned.toDoubleOrNull() != null) cleaned else t
    }

    /**
     * Evaluates relative math expressions like "+500", "-25", "*2", "x10", "/2",
     * or returns the normalized direct input when not a relative expression.
     */
    fun evaluateRelativeMath(currentValStr: String, rawExpr: String, dataType: MemDataType): String {
        val expr = rawExpr.trim()
        if (expr.isEmpty()) return expr
        if (dataType == MemDataType.STRING || dataType == MemDataType.AOB) return expr
        if (expr.contains("..")) return expr
        val first = expr[0]
        val isRelOp = (first == '+' || first == '*' || first == 'x' || first == 'X' || first == '/') ||
            (first == '-' && expr.length > 1 && expr.startsWith("--"))
        if (!isRelOp) return normalizeNumericInput(expr, dataType)

        val cur = normalizeNumericInput(currentValStr, dataType).toDoubleOrNull() ?: return normalizeNumericInput(expr, dataType)
        val operandStr = when {
            expr.startsWith("--") -> expr.substring(2)
            else -> expr.substring(1)
        }.replace(",", "").replace("_", "").replace(" ", "")
        val opNum = operandStr.toDoubleOrNull() ?: return normalizeNumericInput(expr, dataType)
        val next = when {
            expr.startsWith("+") -> cur + opNum
            expr.startsWith("--") -> cur - opNum
            first == '*' || first == 'x' || first == 'X' -> cur * opNum
            first == '/' -> if (opNum != 0.0) cur / opNum else cur
            else -> opNum
        }
        if (!next.isFinite()) return currentValStr
        return when (dataType) {
            MemDataType.FLOAT, MemDataType.DOUBLE -> {
                if (next == next.roundToLong().toDouble()) next.roundToLong().toString()
                else String.format(java.util.Locale.US, "%.4f", next).trimEnd('0').trimEnd('.')
            }
            MemDataType.UINT32 -> next.roundToLong().coerceAtLeast(0L).toString()
            else -> next.roundToLong().toString()
        }
    }

    fun splitFrameAddr(addr: String): Pair<String?, String> {
        if (!addr.startsWith("@")) return null to addr
        val sep = addr.indexOf('|')
        if (sep <= 1) return null to addr
        return addr.substring(1, sep) to addr.substring(sep + 1)
    }

    fun mergeMultiFrameResults(payloads: List<String>, op: String, maxReturn: Int = 300): String {
        val parsed = payloads.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
            .filterNot { it.optBoolean("skippedFrame", false) }
        if (parsed.isEmpty()) return "{\"ok\":false,\"error\":\"Empty page response\"}"
        if (parsed.size == 1) return parsed[0].toString()

        if (op == "readBatch") {
            val mergedVals = JSONObject()
            val mergedStats = JSONObject()
            val mergedTraces = JSONObject()
            val mergedHints = JSONObject()
            for (o in parsed) {
                val vals = o.optJSONObject("values")
                if (vals != null) vals.keys().forEach { k -> mergedVals.put(k, vals.optString(k)) }
                val fs = o.optJSONObject("freezeStats")
                if (fs != null) fs.keys().forEach { k -> mergedStats.put(k, fs.opt(k)) }
                val tr = o.optJSONObject("traces")
                if (tr != null) tr.keys().forEach { k -> mergedTraces.put(k, tr.opt(k)) }
                val th = o.optJSONObject("typeHints")
                if (th != null) th.keys().forEach { k -> mergedHints.put(k, th.opt(k)) }
            }
            var docGen = ""
            var hookedEarly = false
            for (o in parsed) {
                if (docGen.isEmpty()) docGen = o.optString("docGen")
                if (o.optBoolean("hookedEarly", false)) hookedEarly = true
            }
            return JSONObject()
                .put("ok", true)
                .put("docGen", docGen)
                .put("hookedEarly", hookedEarly)
                .put("values", mergedVals)
                .put("typeHints", mergedHints)
                .put("freezeStats", mergedStats)
                .put("traces", mergedTraces)
                .toString()
        }
        if (op == "ping") {
            var docGen = ""
            var hookedEarly = false
            var freezeStrength = 1
            var wasmCount = 0
            var bufCount = 0
            var workerCount = 0
            var fc = 0
            val enginesSet = LinkedHashSet<String>()
            for (o in parsed) {
                if (!o.optBoolean("ok", false)) continue
                fc++
                if (docGen.isEmpty()) docGen = o.optString("docGen")
                if (o.optBoolean("hookedEarly", false)) hookedEarly = true
                if (o.has("freezeStrength")) freezeStrength = o.optInt("freezeStrength", freezeStrength)
                wasmCount += o.optInt("wasmCount", 0)
                bufCount += o.optInt("bufCount", 0)
                workerCount += o.optInt("workerCount", 0)
                val engs = o.optJSONArray("engines")
                if (engs != null) for (ei in 0 until engs.length()) {
                    val en = engs.optString(ei)
                    if (en.isNotBlank()) enginesSet.add(en)
                }
            }
            return JSONObject()
                .put("ok", fc > 0)
                .put("docGen", docGen)
                .put("hookedEarly", hookedEarly)
                .put("freezeStrength", freezeStrength)
                .put("wasmCount", wasmCount)
                .put("bufCount", bufCount)
                .put("workerCount", workerCount)
                .put("frameCount", fc)
                .put("engines", JSONArray(enginesSet.toList()))
                .toString()
        }
        if (op == "getTraceLogs") {
            val mergedTraces = JSONObject()
            for (o in parsed) {
                val tr = o.optJSONObject("traces")
                if (tr != null) tr.keys().forEach { k -> mergedTraces.put(k, tr.opt(k)) }
            }
            return JSONObject().put("ok", true).put("traces", mergedTraces).toString()
        }
        if (op == "writeBatch") {
            var wrote = 0
            val mergedVals = JSONObject()
            for (o in parsed) {
                if (!o.optBoolean("ok", false)) continue
                wrote += o.optInt("wrote", 0)
                val vals = o.optJSONObject("values")
                if (vals != null) vals.keys().forEach { k -> mergedVals.put(k, vals.optString(k)) }
            }
            return JSONObject().put("ok", true).put("wrote", wrote).put("values", mergedVals).toString()
        }
        if (op == "freezeBatch") {
            var locked = 0
            val lockedIds = JSONArray()
            val failedIds = JSONArray()
            val mergedStats = JSONObject()
            for (o in parsed) {
                locked += o.optInt("locked", 0)
                val lArr = o.optJSONArray("lockedIds")
                if (lArr != null) for (i in 0 until lArr.length()) lockedIds.put(lArr.optString(i))
                val fArr = o.optJSONArray("failedIds")
                if (fArr != null) for (i in 0 until fArr.length()) failedIds.put(fArr.optString(i))
                val fs = o.optJSONObject("freezeStats")
                if (fs != null) fs.keys().forEach { k -> mergedStats.put(k, fs.opt(k)) }
            }
            return JSONObject()
                .put("ok", locked > 0)
                .put("locked", locked)
                .put("lockedIds", lockedIds)
                .put("failedIds", failedIds)
                .put("freezeStats", mergedStats)
                .toString()
        }
        if (op == "unfreeze" || op == "unfreezeBatch" || op == "unfreezeAll" || op == "clearTrace" || op == "setFreezeStrength" || op == "undoLastWrite") {
            return JSONObject().put("ok", true).toString()
        }
        if (op == "write" || op == "hexDump" || op == "writeHex" || op == "setFreeze" ||
            op == "peekStruct" || op == "pointerScan" || op == "setTrace" || op == "reattach" || op == "findMirrors" || op == "captureIdentity" || op == "reattachIdentity" || op == "testAuthority" || op == "setSafeMax" || op == "takeSnapshot" || op == "inspectTypes" || op == "retype" || op == "probePhysics" || op == "analyzeProtection" || op == "traceValueFlow") {
            val hit = parsed.firstOrNull { it.optBoolean("ok", false) } ?: parsed[0]
            return hit.toString()
        }
        if (op == "scanPhysics") {
            val allPhys = ArrayList<JSONObject>()
            val allVecs = JSONArray()
            val enginesSet = LinkedHashSet<String>()
            var anyOk = false
            var maxMs = 0L
            for (o in parsed) {
                if (!o.optBoolean("ok", false)) continue
                anyOk = true
                maxMs = maxOf(maxMs, o.optLong("elapsedMs", 0L))
                val engs = o.optJSONArray("engines")
                if (engs != null) for (ei in 0 until engs.length()) {
                    val en = engs.optString(ei)
                    if (en.isNotBlank()) enginesSet.add(en)
                }
                val arr = o.optJSONArray("items")
                if (arr != null) for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(allPhys::add)
                }
                val vArr = o.optJSONArray("vectors")
                if (vArr != null) for (i in 0 until vArr.length()) {
                    if (allVecs.length() < 40) allVecs.put(vArr.get(i))
                }
            }
            if (!anyOk) return parsed[0].toString()
            allPhys.sortByDescending { it.optInt("confidenceScore", 50) }
            val outArr = JSONArray()
            for (i in 0 until minOf(allPhys.size, maxReturn.coerceIn(1, 200))) outArr.put(allPhys[i])
            return JSONObject()
                .put("ok", true)
                .put("total", allPhys.size)
                .put("elapsedMs", maxMs)
                .put("frameCount", parsed.count { it.optBoolean("ok", false) })
                .put("engines", JSONArray(enginesSet.toList()))
                .put("vectors", allVecs)
                .put("items", outArr)
                .toString()
        }
        if (op == "clickPlay") {
            var anyClicked = false
            var lbl = ""
            for (o in parsed) {
                if (o.optBoolean("clicked", false)) {
                    anyClicked = true
                    if (lbl.isEmpty()) lbl = o.optString("label")
                }
            }
            return JSONObject().put("ok", true).put("clicked", anyClicked).put("label", lbl).toString()
        }
        if (op == "liveAudit") {
            var anyOk = false
            var totalHits = 0
            var iframeHits = 0
            var wasmHits = 0
            var jsHits = 0
            var html5Hits = 0
            var domHits = 0
            var storageHits = 0
            var b64Hits = 0
            var idbHits = 0
            var canvasHits = 0
            var gameHits = 0
            var wrapperHits = 0
            var deepFreezeOk = false
            var canvasTexts = 0
            var physicsCount = 0
            var authVerdict = ""
            var authWritable = false
            var authAccepted = false
            var wasmCount = 0
            var bufCount = 0
            var workerCount = 0
            var sabCount = 0
            var mirrorsCount = 0
            var typeInspectOk = false
            var maxScanMs = 0L
            var topHit = ""
            var topKind = ""
            var topRole = ""
            var topType = ""
            var queryUsed = ""
            var failureReason = ""
            val enginesSet = LinkedHashSet<String>()
            val rolesSet = LinkedHashSet<String>()
            for (o in parsed) {
                if (!o.optBoolean("ok", false)) continue
                anyOk = true
                wasmCount += o.optInt("wasmCount", 0)
                bufCount += o.optInt("bufCount", 0)
                workerCount += o.optInt("workerCount", 0)
                sabCount += o.optInt("sabCount", 0)
                val oHits = o.optInt("totalHits", 0)
                totalHits += oHits
                if (o.optString("frameId").let { it.isNotBlank() && it != "f0" }) iframeHits += oHits
                wasmHits += o.optInt("wasmHits", 0)
                jsHits += o.optInt("jsHits", 0)
                html5Hits += o.optInt("html5Hits", 0)
                domHits += o.optInt("domHits", 0)
                storageHits += o.optInt("storageHits", 0)
                b64Hits += o.optInt("b64Hits", 0)
                idbHits += o.optInt("idbHits", 0)
                canvasHits += o.optInt("canvasHits", 0)
                gameHits += o.optInt("gameHits", 0)
                wrapperHits += o.optInt("wrapperHits", 0)
                if (o.optBoolean("deepFreezeOk", false)) deepFreezeOk = true
                canvasTexts += o.optInt("canvasTexts", 0)
                physicsCount += o.optInt("physicsCount", 0)
                if (o.optBoolean("authWritable", false)) authWritable = true
                if (o.optBoolean("authAccepted", false)) authAccepted = true
                val av = o.optString("authVerdict")
                if (av.isNotBlank() && (authVerdict.isEmpty() || o.optBoolean("authAccepted", false))) authVerdict = av
                mirrorsCount = maxOf(mirrorsCount, o.optInt("mirrorsCount", 0))
                if (o.optBoolean("typeInspectOk", false)) typeInspectOk = true
                maxScanMs = maxOf(maxScanMs, o.optLong("scanMs", 0L))
                if (queryUsed.isEmpty()) queryUsed = o.optString("queryUsed")
                val candTop = o.optString("topHit")
                if (candTop.isNotBlank() && (topHit.isEmpty() || o.optString("topKind") == "wasm")) {
                    topHit = candTop
                    topKind = o.optString("topKind")
                    topRole = o.optString("topRole")
                    topType = o.optString("topType")
                }
                if (failureReason.isEmpty()) failureReason = o.optString("failureReason")
                val engs = o.optJSONArray("engines")
                if (engs != null) for (ei in 0 until engs.length()) {
                    val en = engs.optString(ei); if (en.isNotBlank()) enginesSet.add(en)
                }
                val rls = o.optJSONArray("physicsRoles")
                if (rls != null) for (ri in 0 until rls.length()) {
                    val rl = rls.optString(ri); if (rl.isNotBlank()) rolesSet.add(rl)
                }
            }
            if (!anyOk) return parsed[0].toString()
            if (totalHits > 0 || physicsCount > 0) failureReason = "none"
            return JSONObject()
                .put("ok", true)
                .put("frameCount", parsed.count { it.optBoolean("ok", false) })
                .put("engines", JSONArray(enginesSet.toList()))
                .put("wasmCount", wasmCount)
                .put("bufCount", bufCount)
                .put("workerCount", workerCount)
                .put("sabCount", sabCount)
                .put("queryUsed", queryUsed)
                .put("totalHits", totalHits)
                .put("iframeHits", iframeHits)
                .put("wasmHits", wasmHits)
                .put("jsHits", jsHits)
                .put("html5Hits", html5Hits)
                .put("domHits", domHits)
                .put("storageHits", storageHits)
                .put("b64Hits", b64Hits)
                .put("idbHits", idbHits)
                .put("canvasHits", canvasHits)
                .put("gameHits", gameHits)
                .put("wrapperHits", wrapperHits)
                .put("deepFreezeOk", deepFreezeOk)
                .put("canvasTexts", canvasTexts)
                .put("physicsCount", physicsCount)
                .put("authVerdict", authVerdict)
                .put("authWritable", authWritable)
                .put("authAccepted", authAccepted)
                .put("physicsRoles", JSONArray(rolesSet.toList()))
                .put("topHit", topHit)
                .put("topKind", topKind)
                .put("topRole", topRole)
                .put("topType", topType)
                .put("mirrorsCount", mirrorsCount)
                .put("typeInspectOk", typeInspectOk)
                .put("scanMs", maxScanMs)
                .put("failureReason", failureReason.ifBlank { "no-discoverable-local-values" })
                .toString()
        }
        if (op == "regions") {
            var totalKb = 0L
            var workerCount = 0
            val allRegs = JSONArray()
            val enginesSet = LinkedHashSet<String>()
            var anyOk = false
            for (o in parsed) {
                if (!o.optBoolean("ok", false)) continue
                anyOk = true
                totalKb += o.optLong("totalKb", 0L)
                workerCount += o.optInt("workerCount", 0)
                val engs = o.optJSONArray("engines")
                if (engs != null) {
                    for (ei in 0 until engs.length()) {
                        val en = engs.optString(ei)
                        if (en.isNotBlank()) enginesSet.add(en)
                    }
                }
                val regs = o.optJSONArray("regions") ?: continue
                for (i in 0 until regs.length()) {
                    if (allRegs.length() < 160) allRegs.put(regs.get(i))
                }
            }
            if (!anyOk) return parsed[0].toString()
            return JSONObject()
                .put("ok", true)
                .put("count", allRegs.length())
                .put("totalKb", totalKb)
                .put("workerCount", workerCount)
                .put("frameCount", parsed.count { it.optBoolean("ok", false) })
                .put("engines", JSONArray(enginesSet.toList()))
                .put("regions", allRegs)
                .toString()
        }

        var anyOk = false
        var docGen = ""
        var hookedEarly = false
        var total = 0
        var uiHiddenCount = 0
        var canUndo = false
        var undoDepth = 0
        var wasmCount = 0
        var bufCount = 0
        var workerCount = 0
        var skippedXOrigin = 0
        var maxElapsedMs = 0L
        var anyTimedOut = false
        var anyFallback = false
        var anySnapshot = false
        var wroteTotal = 0
        var hasWrote = false
        var frameCount = 0
        var firstErr: String? = null
        val enginesSet = LinkedHashSet<String>()
        val allItems = ArrayList<JSONObject>()

        for (o in parsed) {
            if (!o.optBoolean("ok", false)) {
                if (firstErr == null) firstErr = o.optString("error").takeIf { it.isNotBlank() }
                continue
            }
            anyOk = true
            frameCount++
            if (docGen.isEmpty()) docGen = o.optString("docGen")
            if (o.optBoolean("hookedEarly", false)) hookedEarly = true
            total += o.optInt("total", 0)
            uiHiddenCount += o.optInt("uiHiddenCount", 0)
            if (o.optBoolean("canUndo", false)) canUndo = true
            undoDepth = maxOf(undoDepth, o.optInt("undoDepth", 0))
            wasmCount += o.optInt("wasmCount", 0)
            bufCount += o.optInt("bufCount", 0)
            workerCount += o.optInt("workerCount", 0)
            skippedXOrigin += o.optInt("skippedXOrigin", 0)
            maxElapsedMs = maxOf(maxElapsedMs, o.optLong("elapsedMs", 0L))
            if (o.optBoolean("timedOut", false)) anyTimedOut = true
            if (o.optBoolean("fallbackUsed", false)) anyFallback = true
            if (o.optBoolean("snapshotActive", false)) anySnapshot = true
            val engs = o.optJSONArray("engines")
            if (engs != null) {
                for (ei in 0 until engs.length()) {
                    val en = engs.optString(ei)
                    if (en.isNotBlank()) enginesSet.add(en)
                }
            }
            if (o.has("wrote")) {
                hasWrote = true
                wroteTotal += o.optInt("wrote", 0)
            }
            val arr = o.optJSONArray("items") ?: continue
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                allItems.add(item)
            }
        }
        if (!anyOk) {
            return JSONObject().put("ok", false).put("error", firstErr ?: "Scan failed").toString()
        }
        allItems.sortByDescending {
            val def = when (it.optString("kind")) {
                "wasm" -> 100
                "ab", "ta" -> 92
                else -> 50
            }
            if (it.has("score")) it.optInt("score", def) else def
        }
        val mergedItems = JSONArray()
        for (item in allItems) { if (mergedItems.length() < maxReturn) mergedItems.put(item) }

        val out = JSONObject()
            .put("ok", true)
            .put("docGen", docGen)
            .put("hookedEarly", hookedEarly)
            .put("total", total)
            .put("uiHiddenCount", uiHiddenCount)
            .put("canUndo", canUndo)
            .put("undoDepth", undoDepth)
            .put("wasmCount", wasmCount)
            .put("bufCount", bufCount)
            .put("workerCount", workerCount)
            .put("skippedXOrigin", skippedXOrigin)
            .put("frameCount", frameCount)
            .put("elapsedMs", maxElapsedMs)
            .put("timedOut", anyTimedOut)
            .put("complete", !anyTimedOut)
            .put("fallbackUsed", anyFallback)
            .put("snapshotActive", anySnapshot)
            .put("engines", JSONArray(enginesSet.toList()))
            .put("items", mergedItems)
        if (hasWrote) out.put("wrote", wroteTotal)
        return out.toString()
    }

    private val cachedDefaultBootstrapScript: String by lazy {
        buildBootstrapScriptInternal(CHANNEL_ID)
    }

    fun buildBootstrapScript(settings: Settings): String {
        if (!settings.memoryEngineEnabled) return ""
        return cachedDefaultBootstrapScript
    }

    fun buildBootstrapScriptInternal(channelId: String = CHANNEL_ID): String {
        val chJson = JSONObject.quote(channelId)
                val sb = StringBuilder(260_000)
        sb.append(JS_PART_1.replace("__CH_ARG__", chJson))
        sb.append("\n").append(JS_PART_2)
        sb.append("\n").append(JS_PART_3)
        sb.append("\n").append(JS_PART_4)
        sb.append("\n").append(JS_PART_5)
        sb.append("\n").append(JS_PART_6)
        sb.append("\n").append(JS_PART_7)
        sb.append("\n").append(JS_PART_8)
        sb.append("\n").append(JS_PART_9)
        sb.append("\n").append(JS_PART_10)
        sb.append("\n").append(JS_PART_11)
        sb.append("\n").append(JS_PART_12)
        sb.append("\n").append(JS_PART_13)
        sb.append("\n").append(JS_PART_14)
        return sb.toString()
    }

    fun buildBlinkCommandScript(cmdJson: String, reqId: String = ""): String {
        val chJson = JSONObject.quote(CHANNEL_ID)
        val reqJson = JSONObject.quote(reqId)
        return """
        (function() {
            var cmd = $cmdJson;
            cmd.__mreq = $reqJson;
            var box = { ok: false, out: null };
            cmd.box = box;
            var childFrames = 0;
            try { childFrames = window.frames ? window.frames.length : 0; } catch (_) {}
            function send() {
                try { window.dispatchEvent(new CustomEvent($chJson, { detail: cmd })); } catch (_) {}
            }
            send();
            if (!box.ok) {
                return JSON.stringify({ ok: false, notHooked: true, error: "Memory scanner auto-hooking...", childFrames: childFrames });
            }
            var res = box.out || { ok: false, error: "Empty response" };
            if (typeof res === "object" && res !== null) {
                res.childFrames = childFrames;
            }
            return JSON.stringify(res);
        })();
        """.trimIndent()
    }

    fun buildBlinkResetIfInstalledScript(): String {
        val chJson = JSONObject.quote(CHANNEL_ID)
        return """
        (function() {
            var box = { ok: false, out: null };
            try { window.dispatchEvent(new CustomEvent($chJson, { detail: { op: "reset", clearFreezes: true, box: box } })); } catch (_) {}
        })();
        """.trimIndent()
    }

    private val JS_PART_1 = """
(function() {
var CH = __CH_ARG__;
function ping() {
var box = { ok: false, out: null };
try { window.dispatchEvent(new CustomEvent(CH, { detail: { op: "ping", box: box } })); } catch (_) {}
return box.ok;
}
if (ping()) return;
var IS_TOP = false;
try { IS_TOP = (window === window.top); } catch (_) { IS_TOP = false; }
var FRAME_ID = IS_TOP ? "f0" : ("f_" + Math.random().toString(36).slice(2, 8));
var DOC_GEN = "d_" + Math.random().toString(36).slice(2, 10);
var HOOKED_EARLY = false;
try { HOOKED_EARLY = (typeof document !== "undefined" && document && document.readyState === "loading"); } catch (_) {}
var freezeStrength = 1; // 0=Normal, 1=Strong, 2=Max (Titan)
var _ceWriteHistory = [];
function pushCeWriteHistory(entries) {
if (!entries || !entries.length) return;
if (_ceWriteHistory.length >= 48) _ceWriteHistory.shift();
_ceWriteHistory.push({ ts: Date.now(), entries: entries });
}
var internalOpDepth = 0;
var burstChannel = null;
var burstPending = false;
var burstFrameStart = 0;
var burstFrameCount = 0;
var origDateNow = Date.now;
var origSetInterval = typeof window.setInterval === "function" ? window.setInterval.bind(window) : null;
var origClearInterval = typeof window.clearInterval === "function" ? window.clearInterval.bind(window) : null;
var origRAF = typeof window.requestAnimationFrame === "function" ? window.requestAnimationFrame.bind(window) : null;
var origCancelRAF = typeof window.cancelAnimationFrame === "function" ? window.cancelAnimationFrame.bind(window) : null;
var origToStr = Function.prototype.toString;
var sigMap = new WeakMap();
function mask(fn, orig, fallback) {
if (typeof fn !== "function") return fn;
var sig = "function " + (fallback || "") + "() { [native code] }";
if (typeof orig === "function") {
try {
var rawSig = origToStr.call(orig);
if (rawSig && rawSig.indexOf("[native code]") !== -1) sig = rawSig;
} catch (_) {}
try { Object.defineProperty(fn, "name", { value: orig.name, configurable: true }); } catch (_) {}
try { Object.defineProperty(fn, "length", { value: orig.length, configurable: true }); } catch (_) {}
}
sigMap.set(fn, sig);
return fn;
}
try {
var maskedTs = function toString() {
if (sigMap.has(this)) return sigMap.get(this);
return origToStr.call(this);
};
mask(maskedTs, origToStr, "toString");
Object.defineProperty(Function.prototype, "toString", {
value: maskedTs,
configurable: true,
writable: true
});
} catch (_) {}
function safeInstanceOf(obj, ctor) {
try { return typeof ctor === "function" && obj instanceof ctor; } catch (_) { return false; }
}
function safeIsView(obj) {
try { return typeof ArrayBuffer === "function" && ArrayBuffer.isView(obj); } catch (_) { return false; }
}
function isSharedBuf(ab) {
try { return typeof SharedArrayBuffer === "function" && ab instanceof SharedArrayBuffer; } catch (_) { return false; }
}
var wasmEntries = [];
var wasmSeen = new WeakSet();
var nextWasmId = 0;
var bufRefs = [];
var bufSeen = new WeakSet();
var workerRefs = [];
var workerSeen = new WeakSet();
var closureObjRefs = [];
var closureObjSeen = new WeakSet();
var closureMapRefs = [];
var closureMapSeen = new WeakSet();
var closureSetRefs = [];
var closureSetSeen = new WeakSet();
var MAX_TRACKED_BUFS = 5000;
var MAX_TRACKED_CLOSURE = 2000;
var MAX_SCAN_BYTES = 512 * 1024 * 1024;
var MAX_UNKNOWN_SNAP_BYTES = 128 * 1024 * 1024;
function mkRef(o) {
return typeof WeakRef === "function" ? new WeakRef(o) : { deref: function() { return o; } };
}
var wasmStrongPins = [];
function trackWasmMem(mem) {
try {
if (!mem || !mem.buffer || wasmSeen.has(mem)) return;
wasmSeen.add(mem);
var id = nextWasmId++;
wasmEntries.push({ id: id, ref: mkRef(mem) });
wasmStrongPins.push(mem);
if (wasmStrongPins.length > 16) wasmStrongPins.shift();
trackRawBuf(mem.buffer);
} catch (_) {}
}
function trackRawBuf(ab) {
try {
if (!ab || typeof ab.byteLength !== "number" || ab.byteLength < 16 || ab.byteLength > MAX_SCAN_BYTES) return;
if (bufSeen.has(ab)) return;
bufSeen.add(ab);
if (bufRefs.length >= MAX_TRACKED_BUFS) {
var nextB = [];
for (var i = 0; i < bufRefs.length; i++) {
var d = bufRefs[i].deref();
if (d && d.byteLength >= 16) nextB.push(bufRefs[i]);
}
bufRefs = nextB.slice(-Math.floor(MAX_TRACKED_BUFS * 0.8));
}
bufRefs.push(mkRef(ab));
} catch (_) {}
}
function trackWorker(w) {
try {
if (!w || workerSeen.has(w)) return;
workerSeen.add(w);
if (workerRefs.length > 128) {
workerRefs = workerRefs.filter(function(r) { return !!r.deref(); }).slice(-96);
}
workerRefs.push(mkRef(w));
} catch (_) {}
}
function trackClosureObj(o) {
try {
if (internalOpDepth > 0 || !o || typeof o !== "object" || closureObjSeen.has(o)) return;
closureObjSeen.add(o);
if (closureObjRefs.length >= MAX_TRACKED_CLOSURE) {
closureObjRefs = closureObjRefs.filter(function(r) { return !!r.deref(); }).slice(-Math.floor(MAX_TRACKED_CLOSURE * 0.75));
}
closureObjRefs.push(mkRef(o));
} catch (_) {}
}
function trackClosureMap(m) {
try {
if (internalOpDepth > 0 || !m || closureMapSeen.has(m)) return;
closureMapSeen.add(m);
if (closureMapRefs.length >= MAX_TRACKED_CLOSURE) {
closureMapRefs = closureMapRefs.filter(function(r) { return !!r.deref(); }).slice(-Math.floor(MAX_TRACKED_CLOSURE * 0.75));
}
closureMapRefs.push(mkRef(m));
} catch (_) {}
}
function trackClosureSet(s) {
try {
if (internalOpDepth > 0 || !s || closureSetSeen.has(s)) return;
closureSetSeen.add(s);
if (closureSetRefs.length >= 400) {
closureSetRefs = closureSetRefs.filter(function(r) { return !!r.deref(); }).slice(-300);
}
closureSetRefs.push(mkRef(s));
} catch (_) {}
}
var _NMap = Map; var _NSet = Set;
var workerMsgEntries = new _NMap();
function recordWorkerMsgNum(pathStr, numVal, dirTag) {
try {
if (typeof numVal !== "number" || !Number.isFinite(numVal)) return;
var key = String(pathStr || "val").slice(0, 64);
var nowW = origDateNow();
var prevW = workerMsgEntries.get(key);
if (prevW) {
if (prevW.num !== numVal) { prevW.prevNum = prevW.num; prevW.num = numVal; prevW.updates++; }
prevW.ts = nowW;
prevW.dir = dirTag || prevW.dir;
} else {
if (workerMsgEntries.size >= 120) {
var oldK = workerMsgEntries.keys().next().value;
if (oldK !== undefined) workerMsgEntries.delete(oldK);
}
workerMsgEntries.set(key, { path: key, num: numVal, prevNum: numVal, ts: nowW, updates: 1, dir: dirTag || "msg" });
}
} catch (_) {}
}
function inspectMessagePayload(val, depth, pathPrefix, dirTag) {
if (val === null || val === undefined || depth > 3) return;
try {
if (typeof val === "number" && dirTag) {
recordWorkerMsgNum(pathPrefix || "value", val, dirTag);
return;
}
if (typeof val !== "object") return;
if (typeof WebAssembly === "object" && safeInstanceOf(val, WebAssembly.Memory)) {
trackWasmMem(val);
return;
}
if (safeIsView(val)) {
if (val.buffer) trackRawBuf(val.buffer);
return;
}
if ((typeof ArrayBuffer === "function" && safeInstanceOf(val, ArrayBuffer)) || isSharedBuf(val)) {
trackRawBuf(val);
return;
}
if (Array.isArray(val)) {
var limA = Math.min(val.length, 24);
for (var i = 0; i < limA; i++) inspectMessagePayload(val[i], depth + 1, pathPrefix ? (pathPrefix + "[" + i + "]") : ("[" + i + "]"), dirTag);
return;
}
var ks = Object.keys(val);
var limK = Math.min(ks.length, 24);
for (var j = 0; j < limK; j++) {
var k = ks[j];
var childVal = val[k];
var nextP = pathPrefix ? (pathPrefix + "." + k) : k;
if (typeof childVal === "number" && dirTag && depth <= 2) {
recordWorkerMsgNum(nextP, childVal, dirTag);
} else if (childVal && typeof childVal === "object") {
inspectMessagePayload(childVal, depth + 1, nextP, dirTag);
}
}
} catch (_) {}
}
function scanImportsForMem(imp) {
try {
if (!imp || typeof imp !== "object") return;
var ks = Object.keys(imp);
for (var i = 0; i < ks.length; i++) {
var v = imp[ks[i]];
if (!v) continue;
if (typeof WebAssembly === "object" && safeInstanceOf(v, WebAssembly.Memory)) {
trackWasmMem(v);
} else if (typeof v === "object") {
var ks2 = Object.keys(v);
for (var j = 0; j < ks2.length; j++) {
var v2 = v[ks2[j]];
if (v2 && typeof WebAssembly === "object" && safeInstanceOf(v2, WebAssembly.Memory)) {
trackWasmMem(v2);
}
}
}
}
} catch (_) {}
}
function scanExportsForMem(inst) {
try {
var ex = inst && inst.exports ? inst.exports : (inst && inst.instance && inst.instance.exports ? inst.instance.exports : null);
if (!ex) return;
var keys = Object.keys(ex);
for (var i = 0; i < keys.length; i++) {
var v = ex[keys[i]];
if (v && typeof WebAssembly === "object" && safeInstanceOf(v, WebAssembly.Memory)) trackWasmMem(v);
}
} catch (_) {}
}
try {
if (typeof WebAssembly === "object" && WebAssembly) {
if (typeof WebAssembly.Memory === "function") {
var OrigMem = WebAssembly.Memory;
if (OrigMem.prototype && typeof OrigMem.prototype.grow === "function") {
var origWasmGrow = OrigMem.prototype.grow;
OrigMem.prototype.grow = mask(function grow() {
var ret = origWasmGrow.apply(this, arguments);
try {
trackWasmMem(this);
if (typeof rebindWasmFreezes === "function") rebindWasmFreezes(this);
} catch (_) {}
return ret;
}, origWasmGrow, "grow");
}
var ProxMem = new Proxy(OrigMem, {
construct: function(target, args, newTarget) {
var m = Reflect.construct(target, args, newTarget);
trackWasmMem(m);
return m;
}
});
sigMap.set(ProxMem, origToStr.call(OrigMem));
WebAssembly.Memory = ProxMem;
}
if (typeof WebAssembly.instantiate === "function") {
var origInst = WebAssembly.instantiate;
WebAssembly.instantiate = mask(function instantiate() {
if (arguments.length > 1) scanImportsForMem(arguments[1]);
var p = origInst.apply(WebAssembly, arguments);
if (p && typeof p.then === "function") {
p.then(function(r) { scanExportsForMem(r); }, function() {});
}
return p;
}, origInst, "instantiate");
}
if (typeof WebAssembly.instantiateStreaming === "function") {
var origInstS = WebAssembly.instantiateStreaming;
WebAssembly.instantiateStreaming = mask(function instantiateStreaming() {
if (arguments.length > 1) scanImportsForMem(arguments[1]);
var p = origInstS.apply(WebAssembly, arguments);
if (p && typeof p.then === "function") {
p.then(function(r) { scanExportsForMem(r); }, function() {});
}
return p;
}, origInstS, "instantiateStreaming");
}
if (typeof WebAssembly.Instance === "function") {
var OrigInstance = WebAssembly.Instance;
var ProxInstance = new Proxy(OrigInstance, {
construct: function(target, args, newTarget) {
if (args && args.length > 1) scanImportsForMem(args[1]);
var inst = Reflect.construct(target, args, newTarget);
scanExportsForMem(inst);
return inst;
}
});
sigMap.set(ProxInstance, origToStr.call(OrigInstance));
WebAssembly.Instance = ProxInstance;
}
}
if (typeof ArrayBuffer === "function") {
var OrigAB = ArrayBuffer;
var ProxAB = new Proxy(OrigAB, {
construct: function(target, args, newTarget) {
var ab = Reflect.construct(target, args, newTarget);
trackRawBuf(ab);
return ab;
}
});
sigMap.set(ProxAB, origToStr.call(OrigAB));
window.ArrayBuffer = ProxAB;
}
if (typeof SharedArrayBuffer === "function") {
var OrigSAB = SharedArrayBuffer;
var ProxSAB = new Proxy(OrigSAB, {
construct: function(target, args, newTarget) {
var sab = Reflect.construct(target, args, newTarget);
trackRawBuf(sab);
return sab;
}
});
sigMap.set(ProxSAB, origToStr.call(OrigSAB));
window.SharedArrayBuffer = ProxSAB;
}
["Int8Array", "Uint8Array", "Uint8ClampedArray", "Int16Array", "Uint16Array", "Int32Array", "Uint32Array", "Float32Array", "Float64Array", "BigInt64Array", "BigUint64Array", "DataView"].forEach(function(name) {
try {
var OrigView = window[name];
if (typeof OrigView !== "function") return;
var ProxView = new Proxy(OrigView, {
construct: function(target, args, newTarget) {
var view = Reflect.construct(target, args, newTarget);
if (view && view.buffer) trackRawBuf(view.buffer);
return view;
}
});
sigMap.set(ProxView, origToStr.call(OrigView));
window[name] = ProxView;
} catch (_) {}
});
if (typeof Map === "function") {
var OrigMap = Map;
var ProxMap = new Proxy(OrigMap, {
construct: function(target, args, newTarget) {
var mp = Reflect.construct(target, args, newTarget);
trackClosureMap(mp);
return mp;
}
});
sigMap.set(ProxMap, origToStr.call(OrigMap));
window.Map = ProxMap;
}
if (typeof Set === "function") {
var OrigSet = Set;
var ProxSet = new Proxy(OrigSet, {
construct: function(target, args, newTarget) {
var st = Reflect.construct(target, args, newTarget);
trackClosureSet(st);
return st;
}
});
sigMap.set(ProxSet, origToStr.call(OrigSet));
window.Set = ProxSet;
}
if (typeof JSON === "object" && typeof JSON.parse === "function") {
var origJsonParse = JSON.parse;
JSON.parse = mask(function parse() {
var res = origJsonParse.apply(JSON, arguments);
if (internalOpDepth === 0 && res && typeof res === "object") trackClosureObj(res);
return res;
}, origJsonParse, "parse");
}
try {
if (typeof ArrayBuffer === "function" && ArrayBuffer.prototype && typeof ArrayBuffer.prototype.slice === "function") {
var origAbSlice = ArrayBuffer.prototype.slice;
ArrayBuffer.prototype.slice = mask(function slice() {
var outAb = origAbSlice.apply(this, arguments);
if (outAb && outAb.byteLength >= 16) trackRawBuf(outAb);
return outAb;
}, origAbSlice, "slice");
}
if (typeof Response === "function" && Response.prototype) {
if (typeof Response.prototype.arrayBuffer === "function") {
var origRespAb = Response.prototype.arrayBuffer;
Response.prototype.arrayBuffer = mask(function arrayBuffer() {
var p = origRespAb.apply(this, arguments);
if (p && typeof p.then === "function") {
p.then(function(ab) { if (ab && ab.byteLength >= 16) trackRawBuf(ab); }, function() {});
}
return p;
}, origRespAb, "arrayBuffer");
}
if (typeof Response.prototype.json === "function") {
var origRespJson = Response.prototype.json;
Response.prototype.json = mask(function json() {
var p = origRespJson.apply(this, arguments);
if (p && typeof p.then === "function") {
p.then(function(o) { if (o && typeof o === "object") trackClosureObj(o); }, function() {});
}
return p;
}, origRespJson, "json");
}
}
} catch (_) {}
if (typeof Worker === "function") {
var OrigWorker = Worker;
var ProxWorker = new Proxy(OrigWorker, {
construct: function(target, args, newTarget) {
var w = Reflect.construct(target, args, newTarget);
trackWorker(w);
try {
w.addEventListener("message", function(ev) {
if (ev && ev.data !== undefined) inspectMessagePayload(ev.data, 0, "", "recv");
}, true);
} catch (_) {}
return w;
}
});
sigMap.set(ProxWorker, origToStr.call(OrigWorker));
window.Worker = ProxWorker;
if (OrigWorker.prototype && typeof OrigWorker.prototype.postMessage === "function") {
var origWPost = OrigWorker.prototype.postMessage;
OrigWorker.prototype.postMessage = mask(function postMessage(msg, transfer) {
inspectMessagePayload(msg, 0, "", "send");
if (Array.isArray(transfer)) inspectMessagePayload(transfer, 0, "", "");
return origWPost.apply(this, arguments);
}, origWPost, "postMessage");
}
}
if (typeof MessagePort === "function" && MessagePort.prototype && typeof MessagePort.prototype.postMessage === "function") {
var origMpPost = MessagePort.prototype.postMessage;
MessagePort.prototype.postMessage = mask(function postMessage(msg, transfer) {
inspectMessagePayload(msg, 0);
if (Array.isArray(transfer)) inspectMessagePayload(transfer, 0);
return origMpPost.apply(this, arguments);
}, origMpPost, "postMessage");
}
if (typeof MessageChannel === "function") {
var OrigMC = MessageChannel;
var ProxMC = new Proxy(OrigMC, {
construct: function(target, args, newTarget) {
var mc = Reflect.construct(target, args, newTarget);
try {
if (mc && mc.port1 && typeof mc.port1.addEventListener === "function") {
mc.port1.addEventListener("message", function(ev) { if (ev && ev.data) inspectMessagePayload(ev.data, 0); }, true);
}
if (mc && mc.port2 && typeof mc.port2.addEventListener === "function") {
mc.port2.addEventListener("message", function(ev) { if (ev && ev.data) inspectMessagePayload(ev.data, 0); }, true);
}
} catch (_) {}
return mc;
}
});
sigMap.set(ProxMC, origToStr.call(OrigMC));
window.MessageChannel = ProxMC;
}
if (typeof BroadcastChannel === "function" && BroadcastChannel.prototype && typeof BroadcastChannel.prototype.postMessage === "function") {
var origBcPost = BroadcastChannel.prototype.postMessage;
BroadcastChannel.prototype.postMessage = mask(function postMessage(msg) {
inspectMessagePayload(msg, 0);
return origBcPost.apply(this, arguments);
}, origBcPost, "postMessage");
}
try {
var taProto = Object.getPrototypeOf(Int8Array.prototype);
if (taProto && typeof taProto.subarray === "function") {
var origTaSub = taProto.subarray;
taProto.subarray = mask(function subarray() {
var outSub = origTaSub.apply(this, arguments);
if (outSub && outSub.buffer && outSub.buffer.byteLength >= 64) trackRawBuf(outSub.buffer);
return outSub;
}, origTaSub, "subarray");
}
} catch (_) {}
} catch (_) {}
var canvasHudNums = [];
var canvasHudSet = new _NSet();
var canvasHudEntries = new _NMap();
function parseDisplayNumbers(rawTxt) {
var outN = [];
if (typeof rawTxt !== "string" || !rawTxt || rawTxt.length > 96) return outN;
var reNum = /-?\d{1,3}(?:,\d{3})+(?:\.\d+)?|-?\d+(?:\.\d+)?(?:[kKmMbBtT](?![a-zA-Z]))?/g;
var ms = rawTxt.match(reNum);
if (!ms) return outN;
for (var i = 0; i < ms.length && outN.length < 4; i++) {
var tok = ms[i].replace(/,/g, "");
var mult = 1;
var lastCh = tok.charAt(tok.length - 1).toLowerCase();
if (lastCh === "k") { mult = 1e3; tok = tok.slice(0, -1); }
else if (lastCh === "m") { mult = 1e6; tok = tok.slice(0, -1); }
else if (lastCh === "b") { mult = 1e9; tok = tok.slice(0, -1); }
else if (lastCh === "t") { mult = 1e12; tok = tok.slice(0, -1); }
var n = Number(tok) * mult;
if (Number.isFinite(n) && Math.abs(n) <= 1e15) outN.push(n);
}
return outN;
}
function recordCanvasText(rawTxt, xPos, yPos, isOffscreen) {
try {
if (typeof rawTxt !== "string" || !rawTxt || rawTxt.length > 96) return;
var nums = parseDisplayNumbers(rawTxt);
if (!nums.length) return;
var rx = Number.isFinite(Number(xPos)) ? Math.round(Number(xPos) / 4) * 4 : 0;
var ry = Number.isFinite(Number(yPos)) ? Math.round(Number(yPos) / 4) * 4 : 0;
var nowT = origDateNow();
for (var ci = 0; ci < nums.length; ci++) {
var n = nums[ci];
var key = String(n);
if (n !== 0 && !canvasHudSet.has(key)) {
if (canvasHudNums.length >= 96) { var rm = canvasHudNums.shift(); canvasHudSet.delete(rm); }
canvasHudNums.push(key);
canvasHudSet.add(key);
}
var slotKey = (isOffscreen ? "off@" : "c2d@") + rx + "," + ry + "#" + ci;
var prevE = canvasHudEntries.get(slotKey);
if (prevE) {
if (prevE.num !== n) {
var oldCanvasN = prevE.num;
prevE.prevNum = oldCanvasN; prevE.num = n; prevE.updates++;
if (typeof traceMap !== "undefined" && traceMap && traceMap.size > 0 && selfWriteDepth === 0) {
var hasC2dTrace = false;
traceMap.forEach(function(teC) { if (teC && teC.rec && teC.rec.kind === "canvas2d" && teC.rec.slotKey === slotKey) hasC2dTrace = true; });
if (hasC2dTrace) {
var cCaller = extractCallerFrame();
traceMap.forEach(function(teC, tidC) {
if (teC && teC.rec && teC.rec.kind === "canvas2d" && teC.rec.slotKey === slotKey) {
recordTraceEvent(tidC, oldCanvasN, n, cCaller);
teC.lastPolledVal = n;
}
});
}
}
}
prevE.text = rawTxt.slice(0, 40);
prevE.ts = nowT;
} else {
if (canvasHudEntries.size >= 160) {
var oldestK = canvasHudEntries.keys().next().value;
if (oldestK !== undefined) canvasHudEntries.delete(oldestK);
}
canvasHudEntries.set(slotKey, { slotKey: slotKey, num: n, prevNum: n, text: rawTxt.slice(0, 40), x: rx, y: ry, ts: nowT, updates: 1, isOffscreen: !!isOffscreen });
}
}
} catch (_) {}
}
function hookCanvasProto(protoObj, isOffscreen) {
if (!protoObj) return;
if (typeof protoObj.fillText === "function") {
var origFT = protoObj.fillText;
protoObj.fillText = mask(function fillText(text, x, y) {
recordCanvasText(String(text), x, y, isOffscreen);
return origFT.apply(this, arguments);
}, origFT, "fillText");
}
if (typeof protoObj.strokeText === "function") {
var origST = protoObj.strokeText;
protoObj.strokeText = mask(function strokeText(text, x, y) {
recordCanvasText(String(text), x, y, isOffscreen);
return origST.apply(this, arguments);
}, origST, "strokeText");
}
}
try {
if (typeof CanvasRenderingContext2D === "function") hookCanvasProto(CanvasRenderingContext2D.prototype, false);
if (typeof OffscreenCanvasRenderingContext2D === "function") hookCanvasProto(OffscreenCanvasRenderingContext2D.prototype, true);
} catch (_) {}
var idbSaveCache = [];
var idbSaveIndex = new _NMap();
function recordIdbValue(dbName, storeName, keyVal, valObj) {
try {
if (valObj === null || valObj === undefined) return;
if (typeof valObj !== "number" && typeof valObj !== "object" && typeof valObj !== "string") return;
var dN = String(dbName || "");
var sN = String(storeName || "idb");
var kN = keyVal !== undefined && keyVal !== null ? String(keyVal) : "";
var mapKey = dN + "|" + sN + "|" + kN;
var rec = {
dbName: dN, store: sN, key: kN, rawKey: keyVal,
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_2 = """
ref: (valObj && typeof valObj === "object") ? mkRef(valObj) : null,
strongObj: (valObj && typeof valObj === "object" && idbSaveCache.length < 48) ? valObj : null,
prim: typeof valObj === "number" ? valObj : null,
strVal: typeof valObj === "string" ? valObj.slice(0, 32768) : null
};
if (typeof traceMap !== "undefined" && traceMap && traceMap.size > 0 && selfWriteDepth === 0) {
var hasIdbTrace = false;
traceMap.forEach(function(teI) { if (teI && teI.rec && teI.rec.kind === "idb" && teI.rec.idbDb === dN && teI.rec.idbStore === sN && String(teI.rec.idbKey) === kN) hasIdbTrace = true; });
if (hasIdbTrace) {
var idbCaller = extractCallerFrame();
traceMap.forEach(function(teI, tidI) {
if (!teI || !teI.rec || teI.rec.kind !== "idb") return;
if (teI.rec.idbDb === dN && teI.rec.idbStore === sN && String(teI.rec.idbKey) === kN) {
var newV = (valObj && typeof valObj === "object" && teI.rec.jpath && teI.rec.jpath.length)
? (function(){ var g = getJsonPathVal(valObj, teI.rec.jpath); return g.ok ? g.val : undefined; })()
: (typeof valObj === "number" ? valObj : undefined);
if (newV !== undefined && newV !== teI.lastPolledVal) {
var prevIv = teI.lastPolledVal;
teI.lastPolledVal = newV;
if (valObj && typeof valObj === "object") { teI.rec.objRef = mkRef(valObj); teI.rec.strongObj = valObj; }
recordTraceEvent(tidI, prevIv, newV, idbCaller);
}
}
});
}
}
if (idbSaveIndex.has(mapKey)) {
var idx0 = idbSaveIndex.get(mapKey);
if (idx0 >= 0 && idx0 < idbSaveCache.length) { idbSaveCache[idx0] = rec; return; }
}
if (idbSaveCache.length >= 96) {
var dropped = idbSaveCache.shift();
if (dropped) idbSaveIndex.delete(dropped.dbName + "|" + dropped.store + "|" + dropped.key);
idbSaveIndex.clear();
for (var ri = 0; ri < idbSaveCache.length; ri++) {
idbSaveIndex.set(idbSaveCache[ri].dbName + "|" + idbSaveCache[ri].store + "|" + idbSaveCache[ri].key, ri);
}
}
idbSaveIndex.set(mapKey, idbSaveCache.length);
idbSaveCache.push(rec);
} catch (_) {}
}
var idbHydratedOnce = false;
function hydrateExistingIdb() {
if (idbHydratedOnce) return;
idbHydratedOnce = true;
try {
if (!window.indexedDB || typeof window.indexedDB.databases !== "function") return;
window.indexedDB.databases().then(function(dbs) {
if (!Array.isArray(dbs)) return;
var limDb = Math.min(dbs.length, 6);
for (var di = 0; di < limDb; di++) {
(function(dbInfo) {
if (!dbInfo || !dbInfo.name) return;
try {
var req = window.indexedDB.open(dbInfo.name);
req.onsuccess = function() {
var db = req.result;
if (!db || !db.objectStoreNames) return;
try {
var names = Array.from(db.objectStoreNames).slice(0, 5);
if (!names.length) { db.close(); return; }
var tx = db.transaction(names, "readonly");
names.forEach(function(sn) {
try {
var st = tx.objectStore(sn);
var kReq = typeof st.getAllKeys === "function" ? st.getAllKeys(null, 24) : null;
var vReq = typeof st.getAll === "function" ? st.getAll(null, 24) : null;
if (vReq) {
vReq.onsuccess = function() {
var vals = vReq.result || [];
var keys = (kReq && Array.isArray(kReq.result)) ? kReq.result : [];
for (var vi = 0; vi < vals.length && vi < 24; vi++) {
var vv = vals[vi];
if (vv && typeof vv === "object" && (vv instanceof ArrayBuffer || ArrayBuffer.isView(vv) || (typeof Blob === "function" && vv instanceof Blob))) continue;
recordIdbValue(dbInfo.name, sn, keys[vi] !== undefined ? keys[vi] : ("#" + vi), vv);
}
};
}
} catch (_) {}
});
tx.oncomplete = function() { try { db.close(); } catch (_) {} };
tx.onerror = function() { try { db.close(); } catch (_) {} };
} catch (_) { try { db.close(); } catch (_) {} }
};
} catch (_) {}
})(dbs[di]);
}
}).catch(function(){});
} catch (_) {}
}
try {
if (typeof IDBObjectStore === "function" && IDBObjectStore.prototype) {
["put", "add"].forEach(function(mName) {
if (typeof IDBObjectStore.prototype[mName] === "function") {
var origIdbM = IDBObjectStore.prototype[mName];
IDBObjectStore.prototype[mName] = mask(function() {
try {
var dName = (this && this.transaction && this.transaction.db && this.transaction.db.name) || "";
recordIdbValue(dName, this && this.name, arguments[1], arguments[0]);
} catch (_) {}
return origIdbM.apply(this, arguments);
}, origIdbM, mName);
}
});
["get", "getAll"].forEach(function(gName) {
if (typeof IDBObjectStore.prototype[gName] === "function") {
var origIdbG = IDBObjectStore.prototype[gName];
IDBObjectStore.prototype[gName] = mask(function() {
var storeRef = this;
var reqKey = arguments[0];
var req = origIdbG.apply(this, arguments);
try {
if (req && typeof req.addEventListener === "function") {
req.addEventListener("success", function() {
try {
var dName = (storeRef && storeRef.transaction && storeRef.transaction.db && storeRef.transaction.db.name) || "";
var sName = (storeRef && storeRef.name) || "idb";
if (gName === "getAll" && Array.isArray(req.result)) {
for (var gi = 0; gi < req.result.length && gi < 24; gi++) recordIdbValue(dName, sName, "#" + gi, req.result[gi]);
} else {
recordIdbValue(dName, sName, reqKey, req.result);
}
} catch (_) {}
});
}
} catch (_) {}
return req;
}, origIdbG, gName);
}
});
}
} catch (_) {}
try { setTimeout(hydrateExistingIdb, 60); } catch (_) {}
function liveWasmEntries() {
var live = [];
var kept = [];
for (var i = 0; i < wasmEntries.length; i++) {
var e = wasmEntries[i];
var m = e.ref.deref();
if (m && m.buffer && m.buffer.byteLength > 0) {
kept.push(e);
live.push({ id: e.id, mem: m, ref: e.ref });
}
}
wasmEntries = kept;
return live;
}
function liveRawBuffers(excludeSet) {
var live = [];
var kept = [];
for (var i = 0; i < bufRefs.length; i++) {
var ab = bufRefs[i].deref();
if (ab && ab.byteLength >= 16) {
kept.push(bufRefs[i]);
if (!excludeSet || !excludeSet.has(ab)) live.push(ab);
}
}
bufRefs = kept;
return live;
}
function liveWorkerCount() {
var kept = [];
for (var i = 0; i < workerRefs.length; i++) {
if (workerRefs[i].deref()) kept.push(workerRefs[i]);
}
workerRefs = kept;
return kept.length;
}
function detectEngines() {
var eng = [];
function add(name) { if (eng.indexOf(name) === -1) eng.push(name); }
try {
if (window.unityInstance || window.gameInstance || typeof window.createUnityInstance === "function" ||
(window.Module && (window.Module.unityFramework || window.Module.SendMessage || window.Module.webglContextAttributes))) {
add("Unity");
}
try {
if (window.document && window.document.querySelector && window.document.querySelector("#unity-canvas,#unityContainer,[id*='unity']")) add("Unity");
} catch (_) {}
if (window.Godot || window.godot || (typeof window.Engine === "function" && window.Engine.prototype && typeof window.Engine.prototype.startGame === "function")) {
add("Godot");
}
if (window.UE4 || (window.Module && window.Module.UE4)) add("Unreal");
if (window.Phaser) add("Phaser");
if (window.PIXI) add("PixiJS");
if (window.pc && (window.pc.Application || window.pc.Entity)) add("PlayCanvas");
if (window.THREE) add("Three.js");
if (window.BABYLON) add("Babylon.js");
if (window.cc && (window.cc.director || window.cc.game)) add("Cocos");
if (window.cr_getC2Runtime || window.c3_runtimeInterface || window.C3 || window._c3Runtime) add("Construct");
if (window.EngineLoader && window.Module) add("Defold");
if (window.g_pBuiltIn || window.g_RunRoom) add("GameMaker");
if (window.${'$'}gameParty || window.${'$'}gameActors || window.${'$'}gameVariables) add("RPGMaker");
if (window.gdjs) add("GDevelop");
if (window.kaboom || window.kaplay) add("Kaboom");
if (liveWasmEntries().length > 0 && eng.length === 0) add("WASM");
try {
if (window.document && window.document.querySelector) {
var cvsD = window.document.querySelector("canvas");
if (cvsD) add("Canvas");
if (window.__NEXT_DATA__) add("Next.js");
else if (window.React || window.__REACT_DEVTOOLS_GLOBAL_HOOK__) add("React");
if (window.Vue || window.__VUE__) add("Vue");
if (window.document.querySelector("svg")) add("SVG");
}
if (liveWasmEntries().length > 0) add("WASM");
else if (abRegistry.length > 0 || taRegistry.length > 0) add("TypedArray");
} catch (_) {}
} catch (_) {}
return eng;
}
var hits = [];
var undoStack = [];
var MAX_UNDO_DEPTH = 8;
var unknownSnaps = null;
var lastType = "auto";
var taRegistry = [];
var abRegistry = [];
var watchRefs = new _NMap();
var skippedXOriginCount = 0;
var frozenMap = new _NMap();
var traceMap = new _NMap();
var MAX_TRACE_EVENTS = 40;
var selfWriteDepth = 0;
var mapWrapState = new WeakMap();
var storageProtoHook = null;
var freezeIntervalId = null;
var freezeRafId = null;
var traceRafId = null;
var lastEnforceTickMs = 0;
var SKIP_KEYS = new _NSet([
"window", "self", "globalThis", "document", "location", "navigator", "history",
"screen", "performance", "crypto", "caches", "indexedDB", "localStorage", "sessionStorage",
"chrome", "webkit", "frames", "top", "parent", "opener", "styleMedia", "visualViewport",
"customElements", "speechSynthesis", "FableHybridBridge", "external", "console",
"innerWidth", "innerHeight", "outerWidth", "outerHeight", "screenX", "screenY",
"screenLeft", "screenTop", "scrollX", "scrollY", "pageXOffset", "pageYOffset",
"devicePixelRatio", "length", "byteLength", "byteOffset", "BYTES_PER_ELEMENT",
"isSecureContext", "crossOriginIsolated", "origin", "name", "status", "closed",
"toolbar", "menubar", "personalbar", "scrollbars", "statusbar", "locationbar",
"clientInformation", "scheduler", "navigation", "cookieStore", "trustedTypes",
"credentialless", "launchQueue", "documentPictureInPicture", "CSS", "Intl",
"Reflect", "Proxy", "JSON", "Math", "Atomics", "WebAssembly", "_sentryDebugIds",
"__SENTRY__", "__sentry__", "Sentry", "dataLayer", "google_tag_manager", "gtag", "ga"
]);
var SKIP_SUBTREE_KEYS = new _NSet([
"geometry", "material", "materials", "textures", "_textures", "_materials",
"_vertexBuffers", "_indexBuffer", "attributes", "index", "uv", "normals",
"morphAttributes", "boundingBox", "boundingSphere", "matrixWorld", "matrix",
"projectionMatrix", "modelViewMatrix", "normalMatrix", "_gl", "gl",
"programs", "shaders", "style", "classList", "dataset", "children",
"childNodes", "firstChild", "lastChild", "nextSibling", "previousSibling",
"parentNode", "parentElement", "ownerDocument", "shadowRoot"
]);
var INTERNAL_KEY_RE = /^(__fable|_mev_|_ts_|Fable|__TS_|__MEM_|__reactInternal|__webpack)/;
var SENSITIVE_KEY_RE = /(password|passwd|secret|token|jwt|auth|session_?id|csrf|cookie|api_?key|credit|card)/i;
function cleanNumStr(raw) {
var s = String(raw || "").trim();
var stripped = s.replace(/[,\s_]/g, "");
if (stripped && Number.isFinite(Number(stripped))) return stripped;
return s;
}
function parseAob(txt) {
var parts = String(txt || "").trim().split(/[\s,\-]+/).filter(Boolean);
var bytes = [], maskArr = [];
for (var i = 0; i < parts.length; i++) {
var p = parts[i];
if (p === "?" || p === "??" || p === "*" || p === "**") {
bytes.push(0); maskArr.push(0);
} else {
var v = parseInt(p, 16);
if (!Number.isNaN(v) && v >= 0 && v <= 255) { bytes.push(v); maskArr.push(1); }
}
}
return { bytes: bytes, mask: maskArr };
}
function numEps(dt) {
if (dt === "f32") return 0.01;
if (dt === "f64" || dt === "auto") return 0.001;
return 0.0;
}
function matchNum(cur, prev, hasPrev, dt, sc, v1, v2) {
if (typeof cur !== "number" || !Number.isFinite(cur)) return false;
var eps = numEps(dt);
switch (sc) {
case "exact":        return Math.abs(cur - v1) <= eps;
case "bigger":       return cur > v1;
case "smaller":      return cur < v1;
case "between":      return cur >= v1 && cur <= v2;
case "unknown":      return true;
case "increased":    return hasPrev && cur > prev + eps;
case "decreased":    return hasPrev && cur < prev - eps;
case "increased_by": return hasPrev && Math.abs((cur - prev) - v1) <= (eps > 0 ? eps : 1e-6);
case "decreased_by": return hasPrev && Math.abs((prev - cur) - v1) <= (eps > 0 ? eps : 1e-6);
case "changed":      return hasPrev && Math.abs(cur - prev) > eps;
case "unchanged":    return hasPrev && Math.abs(cur - prev) <= eps;
default:             return false;
}
}
var scratchAB = new ArrayBuffer(8);
var scratchDV = new DataView(scratchAB);
var scratchI32 = new Int32Array(scratchAB);
var scratchF32 = new Float32Array(scratchAB);
var scratchF64 = new Float64Array(scratchAB);
function f32ToI32Bits(v) {
scratchF32[0] = v;
return scratchI32[0];
}
function f64ToI32Pair(v) {
scratchF64[0] = v;
return [scratchI32[0], scratchI32[1]];
}
function i32PairToF64(lo, hi) {
scratchI32[0] = lo;
scratchI32[1] = hi;
return scratchF64[0];
}
function i32PairToI64Num(lo, hi) {
scratchI32[0] = lo;
scratchI32[1] = hi;
return Number(scratchDV.getBigInt64(0, true));
}
var lastWriteOverflowWarn = "";
function readViewVal(dv, off, dt) {
try {
if (dt === "i8")  return dv.getInt8(off);
if (dt === "u8")  return dv.getUint8(off);
if (dt === "i16") return dv.getInt16(off, true);
if (dt === "u16") return dv.getUint16(off, true);
if (dt === "i32") return dv.getInt32(off, true);
if (dt === "u32") return dv.getUint32(off, true);
if (dt === "i64") {
var bi64 = dv.getBigInt64(off, true);
var n64 = Number(bi64);
return Number.isSafeInteger(n64) ? n64 : bi64.toString();
}
if (dt === "u64") {
var bu64 = dv.getBigUint64(off, true);
var nu64 = Number(bu64);
return Number.isSafeInteger(nu64) ? nu64 : bu64.toString();
}
if (dt === "f32") return dv.getFloat32(off, true);
if (dt === "f64") return dv.getFloat64(off, true);
} catch (_) {}
return NaN;
}
function clampIntRange(num, lo, hi, dtLabel) {
if (num < lo) { lastWriteOverflowWarn = "Clamped " + num + " to " + dtLabel + " min (" + lo + ")"; return lo; }
if (num > hi) { lastWriteOverflowWarn = "Clamped " + num + " to " + dtLabel + " max (" + hi + ") — tap Types for u32/i64/f64"; return hi; }
return Math.trunc(num);
}
function parseBigIntExact(rawStr, unsignedOnly) {
var cs = cleanNumStr(rawStr).trim();
if (/^-?\d+${'$'}/.test(cs)) {
var b = BigInt(cs);
if (unsignedOnly && b < 0n) { lastWriteOverflowWarn = "Clamped negative to u64 min (0)"; return 0n; }
var maxB = unsignedOnly ? 18446744073709551615n : 9223372036854775807n;
var minB = unsignedOnly ? 0n : -9223372036854775808n;
if (b > maxB) { lastWriteOverflowWarn = "Clamped to " + (unsignedOnly ? "u64" : "i64") + " max"; return maxB; }
if (b < minB) { lastWriteOverflowWarn = "Clamped to i64 min"; return minB; }
return b;
}
var n = Number(cs);
if (!Number.isFinite(n)) return null;
if (unsignedOnly && n < 0) return 0n;
return BigInt(Math.trunc(n));
}
function writeViewVal(dv, off, dt, valStr, isShared) {
lastWriteOverflowWarn = "";
try {
if (dt === "str") {
var enc = new TextEncoder().encode(String(valStr));
var u8 = new Uint8Array(dv.buffer, dv.byteOffset, dv.byteLength);
for (var i = 0; i < enc.length && (off + i) < u8.length; i++) u8[off + i] = enc[i];
return true;
}
if (dt === "aob") {
var pat = parseAob(valStr);
var u8b = new Uint8Array(dv.buffer, dv.byteOffset, dv.byteLength);
for (var j = 0; j < pat.bytes.length && (off + j) < u8b.length; j++) {
if (pat.mask[j]) u8b[off + j] = pat.bytes[j];
}
return true;
}
if (dt === "i64" || dt === "u64") {
var bv = parseBigIntExact(valStr, dt === "u64");
if (bv === null) return false;
var absOff64 = dv.byteOffset + off;
if (isShared && typeof Atomics === "object" && (absOff64 & 7) === 0) {
try {
if (dt === "i64" && typeof BigInt64Array === "function") { Atomics.store(new BigInt64Array(dv.buffer, absOff64, 1), 0, bv); return true; }
if (dt === "u64" && typeof BigUint64Array === "function") { Atomics.store(new BigUint64Array(dv.buffer, absOff64, 1), 0, bv); return true; }
} catch (_) {}
}
if (dt === "i64") { dv.setBigInt64(off, bv, true); return true; }
dv.setBigUint64(off, bv, true); return true;
}
var num = Number(cleanNumStr(valStr));
if (!Number.isFinite(num)) return false;
var absOff = dv.byteOffset + off;
var safeV = num;
if (dt === "i8") safeV = clampIntRange(num, -128, 127, "i8");
else if (dt === "u8") safeV = clampIntRange(num, 0, 255, "u8");
else if (dt === "i16") safeV = clampIntRange(num, -32768, 32767, "i16");
else if (dt === "u16") safeV = clampIntRange(num, 0, 65535, "u16");
else if (dt === "i32") safeV = clampIntRange(num, -2147483648, 2147483647, "i32");
else if (dt === "u32") safeV = clampIntRange(num, 0, 4294967295, "u32");
if (isShared && typeof Atomics === "object") {
try {
if (dt === "i8") { Atomics.store(new Int8Array(dv.buffer, absOff, 1), 0, safeV | 0); return true; }
if (dt === "u8") { Atomics.store(new Uint8Array(dv.buffer, absOff, 1), 0, safeV & 0xFF); return true; }
if (dt === "i16" && (absOff & 1) === 0) { Atomics.store(new Int16Array(dv.buffer, absOff, 1), 0, safeV | 0); return true; }
if (dt === "u16" && (absOff & 1) === 0) { Atomics.store(new Uint16Array(dv.buffer, absOff, 1), 0, safeV & 0xFFFF); return true; }
if (dt === "i32" && (absOff & 3) === 0) { Atomics.store(new Int32Array(dv.buffer, absOff, 1), 0, safeV | 0); return true; }
if (dt === "u32" && (absOff & 3) === 0) { Atomics.store(new Uint32Array(dv.buffer, absOff, 1), 0, safeV >>> 0); return true; }
if (dt === "f32" && (absOff & 3) === 0) { Atomics.store(new Int32Array(dv.buffer, absOff, 1), 0, f32ToI32Bits(num)); return true; }
} catch (_) {}
}
if (dt === "i8")  { dv.setInt8(off, safeV | 0); return true; }
if (dt === "u8")  { dv.setUint8(off, safeV & 0xFF); return true; }
if (dt === "i16") { dv.setInt16(off, safeV | 0, true); return true; }
if (dt === "u16") { dv.setUint16(off, safeV & 0xFFFF, true); return true; }
if (dt === "i32") { dv.setInt32(off, safeV | 0, true); return true; }
if (dt === "u32") { dv.setUint32(off, safeV >>> 0, true); return true; }
if (dt === "f32") { dv.setFloat32(off, num, true); return true; }
if (dt === "f64") { dv.setFloat64(off, num, true); return true; }
} catch (_) {}
return false;
}
function diagnoseBinaryBytes(h) {
if (!h || (h.kind !== "wasm" && h.kind !== "ab" && h.kind !== "ta")) return null;
var bi = getBufferForHit(h);
if (!bi || h.off < 0 || h.off >= bi.byteLen) return null;
var rem = bi.byteLen - h.off;
var dv = new DataView(bi.buf, bi.byteOff, bi.byteLen);
var u8 = new Uint8Array(bi.buf, bi.byteOff + h.off, Math.min(8, rem));
var hexParts = [];
for (var i = 0; i < u8.length; i++) hexParts.push(u8[i].toString(16).toUpperCase().padStart(2, "0"));
var out = {
hex: hexParts.join(" "),
i8: rem >= 1 ? String(dv.getInt8(h.off)) : "",
u8: rem >= 1 ? String(dv.getUint8(h.off)) : "",
i16: rem >= 2 ? String(dv.getInt16(h.off, true)) : "",
u16: rem >= 2 ? String(dv.getUint16(h.off, true)) : "",
i32: rem >= 4 ? String(dv.getInt32(h.off, true)) : "",
u32: rem >= 4 ? String(dv.getUint32(h.off, true)) : "",
i64: rem >= 8 ? dv.getBigInt64(h.off, true).toString() : "",
u64: rem >= 8 ? dv.getBigUint64(h.off, true).toString() : "",
f32: "", f64: "", x10: "", x100: "", x1000: "",
diagnosis: "", suggestedType: "", suggestedScale: 0
};
if (rem >= 4) {
var iv = dv.getInt32(h.off, true);
var uv = dv.getUint32(h.off, true);
var fv = dv.getFloat32(h.off, true);
out.f32 = Number.isFinite(fv) ? formatVal(fv, "f32") : String(fv);
out.x10 = formatVal(iv / 10, "f64");
out.x100 = formatVal(iv / 100, "f64");
out.x1000 = formatVal(iv / 1000, "f64");
if (h.dt === "i32" && iv < -1000000) {
var wasPos = typeof h.prev === "number" && h.prev >= 0;
var cleanNegF32 = !wasPos && Number.isFinite(fv) && fv <= -0.1 && fv >= -1e7 && Math.abs(fv * 10 - Math.round(fv * 10)) < 1e-3;
if (cleanNegF32) {
out.diagnosis = "Raw bits look like Float (f32 = " + out.f32 + ")";
out.suggestedType = "f32";
} else {
out.diagnosis = "Signed i32 overflow! Unsigned u32 = " + uv;
out.suggestedType = "u32";
}
} else if (h.dt === "i32" && Math.abs(iv) > 100000000 && Number.isFinite(fv) && Math.abs(fv) >= 0.001 && Math.abs(fv) <= 1e7) {
out.diagnosis = "Looks like Float (f32 = " + out.f32 + ") read as i32";
out.suggestedType = "f32";
} else if (h.dt === "i16" && rem >= 2 && dv.getInt16(h.off, true) < -1000) {
out.diagnosis = "Signed i16 overflow! Unsigned u16 = " + dv.getUint16(h.off, true);
out.suggestedType = "u16";
} else if (h.dt === "i8" && dv.getInt8(h.off) < 0) {
out.diagnosis = "Signed i8 negative! Unsigned u8 = " + dv.getUint8(h.off);
out.suggestedType = "u8";
}
}
out.split64 = "";
if (rem >= 8) {
var lo32 = dv.getUint32(h.off, true);
var hi32 = dv.getUint32(h.off + 4, true);
out.split64 = "hi=" + hi32 + " | lo=" + lo32;
var f64v = dv.getFloat64(h.off, true);
out.f64 = Number.isFinite(f64v) ? formatVal(f64v, "f64") : String(f64v);
if (!out.diagnosis && (h.dt === "i32" || h.dt === "u32") && hi32 > 0 && hi32 < 65536) {
out.diagnosis = "Split 64-bit integer (u64 = " + out.u64 + ", hi32=" + hi32 + ")";
out.suggestedType = "i64";
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_3 = """
} else if (!out.diagnosis && (h.dt === "i32" || h.dt === "u32") && Number.isFinite(f64v) && Math.abs(f64v) >= 0.01 && Math.abs(f64v) <= 1e12 && Math.abs(dv.getInt32(h.off, true)) > 100000000) {
out.diagnosis = "Looks like 64-bit Double (f64 = " + out.f64 + ")";
out.suggestedType = "f64";
}
}
return out;
}
function formatVal(v, dt) {
if (v === undefined || v === null) return String(v);
if (typeof v === "number") {
if (!Number.isFinite(v)) return String(v);
if (dt === "f32" || dt === "f64" || !Number.isInteger(v)) return Number(v.toPrecision(6)).toString();
return String(v);
}
return String(v).slice(0, 64);
}
function parseRangePair(valStr) {
var s = String(valStr || "").trim();
var parts = s.indexOf("..") !== -1 ? s.split("..") : (s.indexOf(",") !== -1 ? s.split(",") : null);
if (!parts || parts.length < 2) return null;
var a = Number(cleanNumStr(parts[0]));
var b = Number(cleanNumStr(parts[1]));
if (!Number.isFinite(a) || !Number.isFinite(b)) return null;
return a <= b ? [a, b] : [b, a];
}
function parseGroupQuery(raw) {
var s = String(raw || "").trim();
var ordered = false;
var rangeBytes = 64;
var body = s;
var dbl = s.lastIndexOf("::");
if (dbl !== -1) {
ordered = false;
body = s.slice(0, dbl);
var r1 = Number(cleanNumStr(s.slice(dbl + 2)));
if (Number.isFinite(r1)) rangeBytes = Math.max(4, Math.min(4096, Math.round(r1)));
} else {
var sgl = s.lastIndexOf(":");
if (sgl !== -1) {
ordered = true;
body = s.slice(0, sgl);
var r2 = Number(cleanNumStr(s.slice(sgl + 1)));
if (Number.isFinite(r2)) rangeBytes = Math.max(4, Math.min(4096, Math.round(r2)));
}
}
var rawTerms = body.split(";").map(function(x) { return x.trim(); }).filter(Boolean);
if (rawTerms.length < 2 || rawTerms.length > 12) return null;
var terms = [];
for (var i = 0; i < rawTerms.length; i++) {
var tok = rawTerms[i];
var dt = "auto";
var isHex = /^[-+]?0[xX]/.test(tok);
if (!isHex && tok.length >= 2) {
var last = tok.charAt(tok.length - 1).toLowerCase();
if (last === "b") { dt = "i8"; tok = tok.slice(0, -1); }
else if (last === "s") { dt = "i16"; tok = tok.slice(0, -1); }
else if (last === "i") { dt = "i32"; tok = tok.slice(0, -1); }
else if (last === "u") { dt = "u32"; tok = tok.slice(0, -1); }
else if (last === "q") { dt = "i64"; tok = tok.slice(0, -1); }
else if (last === "f") { dt = "f32"; tok = tok.slice(0, -1); }
else if (last === "d") { dt = "f64"; tok = tok.slice(0, -1); }
}
var cleaned = cleanNumStr(tok);
var num = Number(cleaned);
if (!cleaned || !Number.isFinite(num)) return null;
terms.push({ dt: dt, val: num, isInt: Number.isInteger(num) });
}
return { terms: terms, rangeBytes: rangeBytes, ordered: ordered };
}
function getBufferForHit(h) {
if (h.kind === "wasm") {
var m = h.memRef ? h.memRef.deref() : null;
if (m && m.buffer && h.off < m.buffer.byteLength) return { buf: m.buffer, byteOff: 0, byteLen: m.buffer.byteLength, shared: isSharedBuf(m.buffer) };
return null;
}
if (h.kind === "ab") {
var ab = h.abRef ? h.abRef.deref() : null;
if (ab && ab.byteLength > 0 && h.off < ab.byteLength) return { buf: ab, byteOff: 0, byteLen: ab.byteLength, shared: isSharedBuf(ab) };
return null;
}
if (h.kind === "ta") {
var ref = taRegistry[h.bufIdx];
var ta = ref ? ref.deref() : null;
if (ta && ta.buffer && h.off < ta.byteLength) return { buf: ta.buffer, byteOff: ta.byteOffset, byteLen: ta.byteLength, shared: isSharedBuf(ta.buffer) };
return null;
}
return null;
}
function getJsonPathVal(root, pathParts) {
var cur = root;
for (var i = 0; i < pathParts.length; i++) {
if (cur === null || cur === undefined || typeof cur !== "object") return { ok: false };
cur = cur[pathParts[i]];
}
return { ok: true, val: cur };
}
function setJsonPathVal(root, pathParts, newVal) {
var cur = root;
for (var i = 0; i < pathParts.length - 1; i++) {
if (cur === null || cur === undefined || typeof cur !== "object") return false;
cur = cur[pathParts[i]];
}
if (cur === null || cur === undefined || typeof cur !== "object") return false;
cur[pathParts[pathParts.length - 1]] = newVal;
return true;
}
function readLiveXorKey(h, bi) {
if (!h || !h.xorMode) return { ok: true, key: 0 };
if (h.xorMode === 1) return { ok: true, key: h.xorKey >>> 0 };
if (h.xorMode === 2) {
var b = bi || getBufferForHit(h);
if (!b || h.xorKeyOff < 0 || h.xorKeyOff + 4 > b.byteLen) return { ok: false, key: 0 };
var dv = new DataView(b.buf, b.byteOff, b.byteLen);
return { ok: true, key: dv.getUint32(h.xorKeyOff, true) >>> 0 };
}
if (h.xorMode === 3) {
var o = h.objRef ? h.objRef.deref() : null;
if (!o) return { ok: false, key: 0 };
var kv = o[h.xorKeyProp];
if (typeof kv !== "number" || !Number.isFinite(kv)) return { ok: false, key: 0 };
return { ok: true, key: kv >>> 0 };
}
return { ok: true, key: 0 };
}
function readHitCurrent(h) {
try {
if (h.kind === "js") {
var obj = h.objRef ? h.objRef.deref() : null;
if (!obj) {
var reb = resolveJsPathFromWindow(h.id);
if (reb) { obj = reb.obj; h.objRef = mkRef(obj); h.key = reb.key; }
else return { ok: false, val: "<gc>" };
}
var rawJs = obj[h.key];
if (typeof rawJs === "bigint") {
var bn = Number(rawJs);
return { ok: true, val: Number.isSafeInteger(bn) ? bn : rawJs.toString() };
}
if (h.xorMode === 3 && typeof rawJs === "number") {
var lkJ = readLiveXorKey(h, null);
if (!lkJ.ok) return { ok: false, val: "<key err>" };
return { ok: true, val: ((rawJs | 0) ^ (lkJ.key | 0)) | 0 };
}
return { ok: true, val: rawJs };
}
if (h.kind === "dom") {
var elD = h.elRef ? h.elRef.deref() : null;
if (!elD || !elD.isConnected) return { ok: false, val: "<detached>" };
var rawDom = "";
if (h.domAttr) rawDom = elD.getAttribute(h.domAttr) || "";
else if (h.domProp === "value") rawDom = String(elD.value !== undefined ? elD.value : "");
else rawDom = String(elD.textContent || "");
var cleanD = cleanNumStr(rawDom);
var numD = Number(cleanD);
return { ok: true, val: (h.dt !== "str" && cleanD.trim() !== "" && Number.isFinite(numD)) ? numD : rawDom.trim() };
}
if (h.kind === "map") {
var mp = h.objRef.deref();
if (!mp || typeof mp.get !== "function") return { ok: false, val: "<gc>" };
if (!mp.has(h.key)) return { ok: false, val: "<removed>" };
return { ok: true, val: mp.get(h.key) };
}
if (h.kind === "ls" || h.kind === "ss") {
var st = h.kind === "ls" ? window.localStorage : window.sessionStorage;
var raw = st.getItem(h.key);
if (raw === null) return { ok: false, val: "<removed>" };
var num = Number(cleanNumStr(raw));
return { ok: true, val: (h.dt !== "str" && raw.trim() !== "" && Number.isFinite(num)) ? num : raw };
}
if (h.kind === "lsb64" || h.kind === "ssb64") {
var stB = h.kind === "lsb64" ? window.localStorage : window.sessionStorage;
var rawB = stB.getItem(h.key);
if (rawB === null) return { ok: false, val: "<removed>" };
var decB = decodeB64JsonSafe(rawB);
if (!decB) return { ok: false, val: "<bad b64>" };
var gotB = getJsonPathVal(decB.obj, h.jpath);
if (!gotB.ok) return { ok: false, val: "<removed>" };
return { ok: true, val: gotB.val };
}
if (h.kind === "canvas2d") {
var ce = canvasHudEntries.get(h.slotKey);
if (!ce) return { ok: false, val: "<stale canvas>" };
return { ok: true, val: h.dt === "str" ? ce.text : ce.num };
}
if (h.kind === "worker_msg") {
var wmE = workerMsgEntries.get(h.wPath);
if (!wmE) return { ok: false, val: "<stale worker>" };
return { ok: true, val: wmE.num };
}
if (h.kind === "lsuri" || h.kind === "ssuri") {
var stU = h.kind === "lsuri" ? window.localStorage : window.sessionStorage;
var rawU = stU.getItem(h.key);
if (rawU === null) return { ok: false, val: "<removed>" };
var decU = decodeUriJsonSafe(rawU);
if (!decU) return { ok: false, val: "<bad uri>" };
var gotU = getJsonPathVal(decU, h.jpath);
return gotU.ok ? { ok: true, val: gotU.val } : { ok: false, val: "<removed>" };
}
if (h.kind === "idb") {
var io = (h.objRef ? h.objRef.deref() : null) || h.strongObj;
if (io) {
var gotI = getJsonPathVal(io, h.jpath);
return gotI.ok ? { ok: true, val: gotI.val } : { ok: false, val: "<removed>" };
}
return { ok: true, val: h.prev };
}
if (h.kind === "lsjson" || h.kind === "ssjson") {
var stJ = h.kind === "lsjson" ? window.localStorage : window.sessionStorage;
var rawJ = stJ.getItem(h.key);
if (rawJ === null) return { ok: false, val: "<removed>" };
var parsedJ = JSON.parse(rawJ);
var got = getJsonPathVal(parsedJ, h.jpath);
if (!got.ok) return { ok: false, val: "<removed>" };
return { ok: true, val: got.val };
}
if (h.kind === "wasm" || h.kind === "ta" || h.kind === "ab") {
var bi = getBufferForHit(h);
if (!bi) return { ok: false, val: "<detached>" };
if (h.dt === "str") {
var u8 = new Uint8Array(bi.buf, bi.byteOff + h.off, Math.min(h.len || 16, bi.byteLen - h.off));
return { ok: true, val: new TextDecoder().decode(u8).replace(/\0.*/, "") };
}
if (h.dt === "aob") {
var u8a = new Uint8Array(bi.buf, bi.byteOff + h.off, Math.min(h.len || 8, bi.byteLen - h.off));
var parts = [];
for (var i = 0; i < u8a.length; i++) parts.push(u8a[i].toString(16).toUpperCase().padStart(2, "0"));
return { ok: true, val: parts.join(" ") };
}
var dv = new DataView(bi.buf, bi.byteOff, bi.byteLen);
if (h.xorMode) {
var lk = readLiveXorKey(h, bi);
if (!lk.ok) return { ok: false, val: "<key err>" };
var rawEnc = dv.getUint32(h.off, true);
return { ok: true, val: ((rawEnc ^ lk.key) | 0) };
}
var rawV = readViewVal(dv, h.off, h.dt);
return { ok: true, val: h.scale ? (rawV / h.scale) : rawV };
}
} catch (_) {}
return { ok: false, val: "<err>" };
}
function parseTargetVal(h, valStr) {
var cs = cleanNumStr(valStr);
if (h.dt === "str" || h.dt === "aob") return String(valStr);
var num = Number(cs);
if (cs !== "" && Number.isFinite(num)) return num;
if (valStr === "true") return true;
if (valStr === "false") return false;
return String(valStr);
}
function findPropertyDescriptorChain(obj, key) {
var cur = obj;
var depth = 0;
while (cur && depth < 10) {
try {
var d = Object.getOwnPropertyDescriptor(cur, key);
if (d) return { desc: d, owner: cur, isOwn: cur === obj };
} catch (_) { return null; }
try { cur = Object.getPrototypeOf(cur); } catch (_) { return null; }
depth++;
}
return null;
}
function ruleEval(curVal, fe) {
var rule = fe.rule || "eq";
if (rule === "step") return { violated: false, nextVal: curVal };
if (typeof curVal === "number" && (Number.isFinite(curVal) || curVal === Infinity)) {
if (rule === "range") {
if (typeof fe.rangeLo === "number" && curVal < fe.rangeLo) return { violated: true, nextVal: fe.rangeLo };
if (typeof fe.rangeHi === "number" && curVal > fe.rangeHi) return { violated: true, nextVal: fe.rangeHi };
return { violated: false, nextVal: curVal };
}
if (rule === "on_dec_restore") {
if (typeof fe.highWater !== "number") { fe.highWater = curVal; return { violated: false, nextVal: curVal }; }
if (curVal < fe.highWater) return { violated: true, nextVal: fe.highWater };
if (curVal > fe.highWater) fe.highWater = curVal;
return { violated: false, nextVal: curVal };
}
if (rule === "on_change_set") {
if (typeof fe.lastSeen !== "number") { fe.lastSeen = curVal; return { violated: false, nextVal: curVal }; }
if (curVal !== fe.lastSeen && curVal !== fe.parsedVal) {
fe.lastSeen = fe.parsedVal;
return { violated: true, nextVal: fe.parsedVal };
}
return { violated: false, nextVal: curVal };
}
if (rule === "on_change_add") {
if (typeof fe.lastSeen !== "number") { fe.lastSeen = curVal; return { violated: false, nextVal: curVal }; }
if (curVal !== fe.lastSeen) {
var addNext = curVal + (fe.stepDelta || 10);
fe.lastSeen = addNext;
return { violated: true, nextVal: addNext };
}
return { violated: false, nextVal: curVal };
}
if (rule === "on_change_mul") {
if (typeof fe.lastSeen !== "number") { fe.lastSeen = curVal; return { violated: false, nextVal: curVal }; }
if (curVal !== fe.lastSeen) {
var mulNext = curVal * (fe.stepDelta || 2);
fe.lastSeen = mulNext;
return { violated: true, nextVal: mulNext };
}
return { violated: false, nextVal: curVal };
}
if (rule === "unlimited_max") {
var wantU = fe.parsedVal;
if (typeof wantU === "number" && curVal < wantU) return { violated: true, nextVal: wantU };
return { violated: false, nextVal: curVal };
}
if (typeof fe.parsedVal === "number" && (Number.isFinite(fe.parsedVal) || fe.parsedVal === Infinity)) {
if (rule === "min") return curVal < fe.parsedVal ? { violated: true, nextVal: fe.parsedVal } : { violated: false, nextVal: curVal };
if (rule === "max") return curVal > fe.parsedVal ? { violated: true, nextVal: fe.parsedVal } : { violated: false, nextVal: curVal };
return curVal !== fe.parsedVal ? { violated: true, nextVal: fe.parsedVal } : { violated: false, nextVal: curVal };
}
}
if (rule === "eq" && String(curVal) !== String(fe.parsedVal)) {
return { violated: true, nextVal: fe.parsedVal };
}
return { violated: false, nextVal: curVal };
}
function safeMaxForType(dt, kind) {
if (kind === "js" || kind === "dom" || kind === "map" || kind === "ls" || kind === "ss" || kind === "lsjson" || kind === "ssjson" || kind === "lsb64" || kind === "ssb64" || kind === "lsuri" || kind === "ssuri" || kind === "idb") return 9007199254740991;
if (dt === "i8") return 127;
if (dt === "u8") return 255;
if (dt === "i16") return 32767;
if (dt === "u16") return 65535;
if (dt === "i32") return 2147483647;
if (dt === "u32") return 4294967295;
if (dt === "i64" || dt === "u64") return 9007199254740991;
if (dt === "f32") return 1e30;
if (dt === "f64" || dt === "auto") return 9007199254740991;
return 2147483647;
}
function captureTargetBytes(h) {
if (h.kind !== "wasm" && h.kind !== "ta" && h.kind !== "ab") return null;
if (h.xorMode) return null;
var bi = getBufferForHit(h);
if (!bi) return null;
var sz = (h.dt === "i8" || h.dt === "u8") ? 1 : ((h.dt === "i16" || h.dt === "u16") ? 2 : ((h.dt === "i32" || h.dt === "u32" || h.dt === "f32") ? 4 : ((h.dt === "i64" || h.dt === "u64" || h.dt === "f64") ? 8 : Math.min(h.len || 16, bi.byteLen - h.off))));
if (sz <= 0 || h.off + sz > bi.byteLen) return null;
return new Uint8Array(bi.buf, bi.byteOff + h.off, sz).slice();
}
function binaryBytesDiffer(h, targetBytes) {
if (!targetBytes || !targetBytes.length) return false;
var bi = getBufferForHit(h);
if (!bi || h.off + targetBytes.length > bi.byteLen) return null;
var live = new Uint8Array(bi.buf, bi.byteOff + h.off, targetBytes.length);
for (var i = 0; i < targetBytes.length; i++) {
if (live[i] !== targetBytes[i]) return true;
}
return false;
}
function extractCallerFrame() {
try {
var st = String(new Error().stack || "");
var rows = st.split(/\r?\n/);
var skippedSetter = false;
for (var i = 1; i < rows.length && i < 14; i++) {
var line = rows[i].trim();
if (!line) continue;
if (line.indexOf("extractCallerFrame") !== -1 || line.indexOf("recordTraceEvent") !== -1 ||
line.indexOf("installJsPropertyHook") !== -1 || line.indexOf("enforceBinaryFreezes") !== -1 ||
line.indexOf("recordCanvasText") !== -1 || line.indexOf("recordIdbValue") !== -1 ||
line.indexOf("ensureMapHook") !== -1 || line.indexOf("ensureStorageHook") !== -1 ||
/^at\s+(?:Map\.set|Storage\.setItem|Object\.setItem|setItem|CanvasRenderingContext2D\.(?:fillText|strokeText)|OffscreenCanvasRenderingContext2D\.(?:fillText|strokeText)|fillText|strokeText)\b/.test(line) ||
/^(?:setItem|fillText|strokeText)@/.test(line)) continue;
if (!skippedSetter && (line.indexOf("set [as ") !== -1 || line.indexOf("Object.set") !== -1 || /^set@/.test(line))) {
skippedSetter = true;
continue;
}
return line.slice(0, 96);
}
} catch (_) {}
return "script";
}
function classifyWriterCaller(callerStr, recKind) {
var c = String(callerStr || "");
if (recKind === "canvas2d" || /(_setString|setText|updateLabel|renderText|fillText|strokeText|textContent|innerText|drawHud|renderHud|drawScore|CanvasRenderingContext2D|Label\.)/i.test(c)) return "ui_render";
if (/(react-dom|commitWork|commitMutation|scheduleUpdate|svelte|vue\.runtime|next\/dist|angular)/i.test(c)) return "framework";
if (/(localStorage|sessionStorage|setItem|indexedDB|saveGame|saveProgress|persist|serialize|btoa|storeSave|writeSave)/i.test(c) || recKind === "ls" || recKind === "ss" || recKind === "lsjson" || recKind === "ssjson" || recKind === "lsb64" || recKind === "ssb64" || recKind === "lsuri" || recKind === "ssuri" || recKind === "idb") return "storage_sync";
if (/(physics|integrate|gravity|velocity|movePlayer|fixedUpdate|stepPhysics|updatePosition|applyForce|jumpForce)/i.test(c)) return "physics_loop";
if (/(WebSocket|onmessage|fetch|syncState|applyServer|reconcile|socket|packet|serverUpdate)/i.test(c)) return "network_sync";
if (/(setInterval|setTimeout|requestAnimationFrame|^poll-|-write${'$'})/i.test(c)) return "timer_loop";
return "gameplay";
}
function normalizeWriterKey(callerStr) {
var s = String(callerStr || "write").trim();
var mAt = /^at\s+([^\s(]+)/.exec(s);
if (mAt && mAt[1]) return mAt[1].slice(0, 48);
var mSm = /^([^@\s]+)@/.exec(s);
if (mSm && mSm[1]) return mSm[1].slice(0, 48);
return s.slice(0, 48);
}
function recordTraceEvent(localId, oldVal, newVal, callerStr) {
if (selfWriteDepth > 0) return;
var te = traceMap.get(localId);
if (!te) return;
var nowT = origDateNow();
var deltaStr = "";
if (typeof oldVal === "number" && typeof newVal === "number" && Number.isFinite(oldVal) && Number.isFinite(newVal)) {
var d = newVal - oldVal;
deltaStr = (d >= 0 ? "+" : "") + formatVal(d, te.rec.dt);
}
var cleanCaller = callerStr || "write";
var cat = classifyWriterCaller(cleanCaller, te.rec ? te.rec.kind : "");
te.events.push({
ts: nowT,
oldVal: formatVal(oldVal, te.rec.dt),
newVal: formatVal(newVal, te.rec.dt),
delta: deltaStr,
caller: cleanCaller,
category: cat
});
if (te.events.length > MAX_TRACE_EVENTS) te.events.shift();
te.writeCount++;
if (!te.writerStats) te.writerStats = new _NMap();
var wKey = normalizeWriterKey(cleanCaller);
var ws = te.writerStats.get(wKey);
if (ws) {
ws.count++;
ws.lastDelta = deltaStr;
ws.lastTs = nowT;
} else if (te.writerStats.size < 24) {
te.writerStats.set(wKey, { caller: wKey, fullCaller: cleanCaller, category: cat, count: 1, lastDelta: deltaStr, lastTs: nowT });
}
}
var VALID_RULES = { eq:1, min:1, max:1, range:1, step:1, on_change_set:1, on_dec_restore:1, on_change_add:1, on_change_mul:1, unlimited_max:1 };
function configureFreezeRuleValues(fe, h, valStr, ruleStr) {
var rule = VALID_RULES[ruleStr] ? ruleStr : "eq";
fe.rule = rule;
fe.valStr = String(valStr);
fe.rangeLo = null;
fe.rangeHi = null;
fe.stepDelta = 0;
fe.highWater = undefined;
fe.lastSeen = undefined;
if (rule === "range") {
var rp = parseRangePair(valStr);
if (rp) {
fe.rangeLo = rp[0];
fe.rangeHi = rp[1];
fe.parsedVal = rp[0];
} else {
var singleN = parseTargetVal(h, valStr);
fe.rangeLo = typeof singleN === "number" ? singleN : 0;
fe.rangeHi = fe.rangeLo;
fe.parsedVal = fe.rangeLo;
}
} else if (rule === "step" || rule === "on_change_add" || rule === "on_change_mul") {
var dn = Number(cleanNumStr(valStr));
fe.stepDelta = Number.isFinite(dn) ? dn : (rule === "on_change_mul" ? 2 : 10);
fe.parsedVal = fe.stepDelta;
fe.lastStepMs = origDateNow();
} else if (rule === "unlimited_max") {
var wantInf = (String(valStr).trim().toLowerCase() === "infinity" || String(valStr).trim() === "∞") &&
(h.kind === "js" || h.dt === "f32" || h.dt === "f64");
fe.parsedVal = wantInf ? Infinity : safeMaxForType(h.dt, h.kind);
fe.valStr = String(fe.parsedVal);
} else {
if ((String(valStr).trim().toLowerCase() === "infinity") && (h.kind === "js" || h.dt === "f32" || h.dt === "f64")) {
fe.parsedVal = Infinity;
} else {
fe.parsedVal = parseTargetVal(h, valStr);
}
}
}
function writeHitValue(h, valStr, bypassFreeze) {
selfWriteDepth++;
try {
var fe = !bypassFreeze ? frozenMap.get(h.id) : null;
if (fe) {
configureFreezeRuleValues(fe, h, valStr, fe.rule);
if (fe.trapInstalled && h.kind === "js") {
if (fe.rule === "eq") {
fe.backingVal = fe.parsedVal;
} else if (fe.rule === "min" || fe.rule === "max" || fe.rule === "range") {
var curB = fe.backingVal;
var evB = ruleEval(curB, fe);
fe.backingVal = evB.violated ? evB.nextVal : (fe.rule === "min" || fe.rule === "max" ? fe.parsedVal : curB);
}
if (fe.origSet && fe.origObj) {
var rawToSet = fe.backingVal;
if (h.xorMode === 3 && typeof rawToSet === "number") {
var lkS = readLiveXorKey(h, null);
if (lkS.ok) rawToSet = ((rawToSet | 0) ^ (lkS.key | 0)) | 0;
}
try { fe.origSet.call(fe.origObj, rawToSet); } catch (_) {}
}
return true;
}
}
if (h.kind === "js") {
var obj = h.objRef ? h.objRef.deref() : null;
if (!obj) {
var rebW = resolveJsPathFromWindow(h.id);
if (rebW) { obj = rebW.obj; h.objRef = mkRef(obj); h.key = rebW.key; }
else return false;
}
var cur = undefined;
try { cur = obj[h.key]; } catch (_) {}
var cs = cleanNumStr(valStr);
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_4 = """
var isInfReq = String(valStr).trim().toLowerCase() === "infinity";
var nextJsVal = (typeof cur === "bigint" && typeof BigInt === "function" && cs !== "")
? (isInfReq ? BigInt("999999999999999999999999999999") : (function(){ var b = parseBigIntExact(cs, false); return b !== null ? b : cur; })())
: (isInfReq ? Infinity
: ((typeof cur === "number" || (h.dt !== "str" && !Number.isNaN(Number(cs)) && cs !== ""))
? Number(cs)
: (typeof cur === "boolean" ? (valStr === "true" || valStr === "1") : String(valStr))));
var rawJsWrite = nextJsVal;
if (h.xorMode === 3 && typeof nextJsVal === "number") {
var lkJw = readLiveXorKey(h, null);
if (!lkJw.ok) return false;
rawJsWrite = ((nextJsVal | 0) ^ (lkJw.key | 0)) | 0;
}
var feJs = frozenMap.get(h.id);
if (feJs && feJs.trapInstalled) {
feJs.backingVal = nextJsVal;
if (feJs.origSet) feJs.origSet.call(obj, rawJsWrite);
return true;
}
var teJs = traceMap.get(h.id);
if (teJs && teJs.trapInstalled) {
teJs.backingVal = nextJsVal;
if (teJs.origSet) teJs.origSet.call(obj, rawJsWrite);
return true;
}
obj[h.key] = rawJsWrite;
return true;
}
if (h.kind === "dom") {
var elW = h.elRef ? h.elRef.deref() : null;
if (!elW || !elW.isConnected) return false;
var strW = String(valStr);
if (h.domAttr) {
elW.setAttribute(h.domAttr, strW);
} else if (h.domProp === "value") {
try {
var protoEl = (typeof HTMLInputElement === "function" && safeInstanceOf(elW, HTMLInputElement)) ? HTMLInputElement.prototype :
((typeof HTMLTextAreaElement === "function" && safeInstanceOf(elW, HTMLTextAreaElement)) ? HTMLTextAreaElement.prototype : null);
var valDesc = protoEl ? Object.getOwnPropertyDescriptor(protoEl, "value") : null;
if (valDesc && typeof valDesc.set === "function") valDesc.set.call(elW, strW);
else elW.value = strW;
} catch (_) { elW.value = strW; }
try { elW.dispatchEvent(new Event("input", { bubbles: true })); } catch (_) {}
try { elW.dispatchEvent(new Event("change", { bubbles: true })); } catch (_) {}
} else {
elW.textContent = strW;
try { elW.dispatchEvent(new Event("input", { bubbles: true })); } catch (_) {}
}
return true;
}
if (h.kind === "map") {
var mp = h.objRef.deref();
if (!mp || typeof mp.set !== "function") return false;
var curM = mp.get(h.key);
var csM = cleanNumStr(valStr);
var vM = (typeof curM === "number" || (h.dt !== "str" && !Number.isNaN(Number(csM)) && csM !== "")) ? Number(csM) : String(valStr);
var mw = mapWrapState.get(mp);
if (mw && mw.origSet) mw.origSet.call(mp, h.key, vM);
else mp.set(h.key, vM);
return true;
}
if (h.kind === "ls" || h.kind === "ss") {
var st = h.kind === "ls" ? window.localStorage : window.sessionStorage;
if (storageProtoHook && storageProtoHook.origSetItem) storageProtoHook.origSetItem.call(st, h.key, String(valStr));
else st.setItem(h.key, String(valStr));
return true;
}
if (h.kind === "lsb64" || h.kind === "ssb64") {
var stBw = h.kind === "lsb64" ? window.localStorage : window.sessionStorage;
var rawBw = stBw.getItem(h.key);
if (rawBw === null) return false;
var decBw = decodeB64JsonSafe(rawBw);
if (!decBw) return false;
var csBw = cleanNumStr(valStr);
var curBw = getJsonPathVal(decBw.obj, h.jpath);
var nextBw = (typeof curBw.val === "number" || (h.dt !== "str" && csBw !== "" && !Number.isNaN(Number(csBw)))) ? Number(csBw) : String(valStr);
if (!setJsonPathVal(decBw.obj, h.jpath, nextBw)) return false;
var encBw = encodeB64JsonSafe(decBw.obj, decBw.urlSafe);
if (!encBw) return false;
if (storageProtoHook && storageProtoHook.origSetItem) storageProtoHook.origSetItem.call(stBw, h.key, encBw);
else stBw.setItem(h.key, encBw);
return true;
}
if (h.kind === "lsjson" || h.kind === "ssjson") {
var tagJ = h.kind === "lsjson" ? "ls" : "ss";
var stJ = tagJ === "ls" ? window.localStorage : window.sessionStorage;
var rawJ = stJ.getItem(h.key);
if (rawJ === null) return false;
var parsedJ = JSON.parse(rawJ);
var nextV = parseTargetVal(h, valStr);
if (!setJsonPathVal(parsedJ, h.jpath, nextV)) return false;
var outStr = JSON.stringify(parsedJ);
if (storageProtoHook && storageProtoHook.origSetItem) storageProtoHook.origSetItem.call(stJ, h.key, outStr);
else stJ.setItem(h.key, outStr);
return true;
}
if (h.kind === "lsuri" || h.kind === "ssuri") {
var stUw = h.kind === "lsuri" ? window.localStorage : window.sessionStorage;
var rawUw = stUw.getItem(h.key);
if (rawUw === null) return false;
var parsedUw = decodeUriJsonSafe(rawUw);
if (!parsedUw) return false;
var nextUw = parseTargetVal(h, valStr);
if (!setJsonPathVal(parsedUw, h.jpath, nextUw)) return false;
var encUw = encodeURIComponent(JSON.stringify(parsedUw));
if (storageProtoHook && storageProtoHook.origSetItem) storageProtoHook.origSetItem.call(stUw, h.key, encUw);
else stUw.setItem(h.key, encUw);
return true;
}
if (h.kind === "idb") {
var ioW = (h.objRef ? h.objRef.deref() : null) || h.strongObj;
if (!ioW) return false;
var nextIw = parseTargetVal(h, valStr);
if (!setJsonPathVal(ioW, h.jpath, nextIw)) return false;
if (h.idbDb && h.idbStore && window.indexedDB) {
try {
var openReq = window.indexedDB.open(h.idbDb);
openReq.onsuccess = function() {
var db = openReq.result;
try {
var tx = db.transaction(h.idbStore, "readwrite");
var st = tx.objectStore(h.idbStore);
if (st.keyPath) st.put(ioW);
else if (h.idbKey !== undefined && h.idbKey !== "") st.put(ioW, h.idbKey);
tx.oncomplete = function() { try { db.close(); } catch (_) {} };
tx.onerror = function() { try { db.close(); } catch (_) {} };
} catch (_) { try { db.close(); } catch (_) {} }
};
} catch (_) {}
}
return true;
}
if (h.kind === "canvas2d" || h.kind === "worker_msg") {
return false;
}
if (h.kind === "wasm" || h.kind === "ta" || h.kind === "ab") {
var bi = getBufferForHit(h);
if (!bi) return false;
var dv = new DataView(bi.buf, bi.byteOff, bi.byteLen);
var wStr = valStr;
if (h.xorMode) {
var lkW = readLiveXorKey(h, bi);
if (!lkW.ok) return false;
var plainN = Number(cleanNumStr(valStr));
if (!Number.isFinite(plainN)) return false;
var encVal = (((plainN | 0) ^ (lkW.key | 0)) >>> 0);
var okXor = writeViewVal(dv, h.off, "u32", String(encVal), bi.shared);
return okXor;
}
if (h.scale) {
var sn = Number(cleanNumStr(valStr));
if (Number.isFinite(sn)) wStr = String(Math.round(sn * h.scale));
}
var okBin = writeViewVal(dv, h.off, h.dt, wStr, bi.shared);
if (okBin && fe && fe.rule === "eq") {
fe.targetBytes = captureTargetBytes(h);
var rdB = readHitCurrent(h);
if (rdB.ok) fe.parsedVal = rdB.val;
}
return okBin;
}
} catch (_) {
} finally {
selfWriteDepth--;
}
return false;
}
function ensureStorageHook(tag) {
var st = tag === "ls" ? window.localStorage : window.sessionStorage;
if (!st) return null;
if (!storageProtoHook) {
var proto = null;
try {
proto = (typeof Storage === "function" && Storage.prototype && typeof Storage.prototype.setItem === "function")
? Storage.prototype
: Object.getPrototypeOf(st);
} catch (_) {}
var targetObj = (proto && typeof proto.setItem === "function") ? proto : st;
var origSetItem = targetObj.setItem;
var origRemoveItem = typeof targetObj.removeItem === "function" ? targetObj.removeItem : null;
var origClear = typeof targetObj.clear === "function" ? targetObj.clear : null;
if (typeof origSetItem !== "function") return null;
var state = {
targetObj: targetObj,
origSetItem: origSetItem,
origRemoveItem: origRemoveItem,
origClear: origClear,
lsKeys: new _NMap(),
ssKeys: new _NMap(),
lsTraceKeys: new _NMap(),
ssTraceKeys: new _NMap()
};
var resolveActive = function(self) {
var isLs = false, isSs = false;
try { isLs = (self === window.localStorage); } catch (_) {}
try { if (!isLs) isSs = (self === window.sessionStorage); } catch (_) {}
if (isLs) return { tag: "ls", keyMap: state.lsKeys, traceMap: state.lsTraceKeys };
if (isSs) return { tag: "ss", keyMap: state.ssKeys, traceMap: state.ssTraceKeys };
return null;
};
var decodeStorageValForRec = function(rec, rawStr) {
try {
if (rec.kind === "ls" || rec.kind === "ss") {
var nS = Number(cleanNumStr(rawStr));
return { ok: true, val: (rec.dt !== "str" && String(rawStr).trim() !== "" && Number.isFinite(nS)) ? nS : String(rawStr) };
}
if (rec.kind === "lsjson" || rec.kind === "ssjson") {
return getJsonPathVal((origJsonParse || JSON.parse)(String(rawStr)), rec.jpath);
}
if (rec.kind === "lsb64" || rec.kind === "ssb64") {
var decB = decodeB64JsonSafe(String(rawStr));
return decB ? getJsonPathVal(decB.obj, rec.jpath) : { ok: false };
}
if (rec.kind === "lsuri" || rec.kind === "ssuri") {
var decU = decodeUriJsonSafe(String(rawStr));
return decU ? getJsonPathVal(decU, rec.jpath) : { ok: false };
}
} catch (_) {}
return { ok: false };
};
var wrappedSetItem = mask(function setItem(k, v) {
var ctx = resolveActive(this);
var kStr = String(k);
var vStr = String(v);
var tSet = (ctx && selfWriteDepth === 0) ? ctx.traceMap.get(kStr) : null;
if (tSet && tSet.size > 0) {
var callerSt = extractCallerFrame();
tSet.forEach(function(te) {
var gotT = decodeStorageValForRec(te.rec, vStr);
if (gotT.ok) {
var prevTv = te.lastPolledVal;
te.lastPolledVal = gotT.val;
if (prevTv !== gotT.val) recordTraceEvent(te.localId, prevTv, gotT.val, callerSt);
}
});
}
var set = ctx ? ctx.keyMap.get(kStr) : null;
if (set && set.size > 0) {
var directOverride = null;
var jsonMod = null;
var b64Mod = null;
var b64UrlSafe = false;
var uriMod = null;
set.forEach(function(fe) {
if (fe.rec.kind === ctx.tag) {
var numV = Number(cleanNumStr(vStr));
var cmpV = (typeof fe.parsedVal === "number" && Number.isFinite(numV)) ? numV : vStr;
var ev = ruleEval(cmpV, fe);
if (ev.violated) {
fe.blocked++;
fe.recentBlocked++;
directOverride = String(ev.nextVal);
}
} else if (fe.rec.kind === ctx.tag + "json") {
try {
if (!jsonMod) jsonMod = (origJsonParse || JSON.parse)(vStr);
var curG = getJsonPathVal(jsonMod, fe.rec.jpath);
if (curG.ok) {
var evJ = ruleEval(curG.val, fe);
if (evJ.violated) {
fe.blocked++;
fe.recentBlocked++;
setJsonPathVal(jsonMod, fe.rec.jpath, evJ.nextVal);
}
}
} catch (_) {}
} else if (fe.rec.kind === ctx.tag + "b64") {
try {
if (!b64Mod) {
var decB2 = decodeB64JsonSafe(vStr);
if (decB2) { b64Mod = decB2.obj; b64UrlSafe = !!decB2.urlSafe; }
}
if (b64Mod) {
var curB2 = getJsonPathVal(b64Mod, fe.rec.jpath);
if (curB2.ok) {
var evB2 = ruleEval(curB2.val, fe);
if (evB2.violated) {
fe.blocked++;
fe.recentBlocked++;
setJsonPathVal(b64Mod, fe.rec.jpath, evB2.nextVal);
}
}
}
} catch (_) {}
} else if (fe.rec.kind === ctx.tag + "uri") {
try {
if (!uriMod) uriMod = decodeUriJsonSafe(vStr);
if (uriMod) {
var curU2 = getJsonPathVal(uriMod, fe.rec.jpath);
if (curU2.ok) {
var evU2 = ruleEval(curU2.val, fe);
if (evU2.violated) {
fe.blocked++;
fe.recentBlocked++;
setJsonPathVal(uriMod, fe.rec.jpath, evU2.nextVal);
}
}
}
} catch (_) {}
}
});
if (directOverride !== null) return origSetItem.call(this, k, directOverride);
if (jsonMod) return origSetItem.call(this, k, JSON.stringify(jsonMod));
if (b64Mod) {
var encB2 = encodeB64JsonSafe(b64Mod, b64UrlSafe);
if (encB2 !== null) return origSetItem.call(this, k, encB2);
}
if (uriMod) return origSetItem.call(this, k, encodeURIComponent(JSON.stringify(uriMod)));
}
return origSetItem.apply(this, arguments);
}, origSetItem, "setItem");
var wrappedRemoveItem = origRemoveItem ? mask(function removeItem(k) {
var ctx = resolveActive(this);
var set = ctx ? ctx.keyMap.get(String(k)) : null;
if (set && set.size > 0) {
var blockedAny = false;
set.forEach(function(fe) {
if (fe.rule !== "step") {
fe.blocked++;
fe.recentBlocked++;
blockedAny = true;
}
});
if (blockedAny) return;
}
return origRemoveItem.apply(this, arguments);
}, origRemoveItem, "removeItem") : null;
var wrappedClear = origClear ? mask(function clear() {
var ctx = resolveActive(this);
if (ctx && ctx.keyMap.size > 0) {
var saved = [];
ctx.keyMap.forEach(function(set, keyName) {
try {
var curRaw = this.getItem(keyName);
if (curRaw !== null) saved.push([keyName, curRaw]);
set.forEach(function(fe) { fe.blocked++; fe.recentBlocked++; });
} catch (_) {}
}, this);
var r = origClear.apply(this, arguments);
for (var si = 0; si < saved.length; si++) {
try { origSetItem.call(this, saved[si][0], saved[si][1]); } catch (_) {}
}
return r;
}
return origClear.apply(this, arguments);
}, origClear, "clear") : null;
var installFn = function(name, fn) {
if (!fn) return false;
try {
Object.defineProperty(targetObj, name, { value: fn, writable: true, configurable: true, enumerable: true });
return true;
} catch (_) {
try { targetObj[name] = fn; return true; } catch (_2) { return false; }
}
};
if (!installFn("setItem", wrappedSetItem)) return null;
if (wrappedRemoveItem) installFn("removeItem", wrappedRemoveItem);
if (wrappedClear) installFn("clear", wrappedClear);
storageProtoHook = state;
}
return tag === "ls"
? { keys: storageProtoHook.lsKeys, traceKeys: storageProtoHook.lsTraceKeys }
: { keys: storageProtoHook.ssKeys, traceKeys: storageProtoHook.ssTraceKeys };
}
function isStorageKind(k) {
return k === "ls" || k === "ss" || k === "lsjson" || k === "ssjson" || k === "lsb64" || k === "ssb64" || k === "lsuri" || k === "ssuri";
}
function storageTagForKind(k) {
return (k && k.indexOf("ss") === 0) ? "ss" : "ls";
}
function maybeRemoveStorageHook() {
if (!storageProtoHook) return;
if (storageProtoHook.lsKeys.size > 0 || storageProtoHook.ssKeys.size > 0 || storageProtoHook.lsTraceKeys.size > 0 || storageProtoHook.ssTraceKeys.size > 0) return;
var restoreFn = function(name, origFn) {
if (!origFn) return;
try {
Object.defineProperty(storageProtoHook.targetObj, name, { value: origFn, writable: true, configurable: true, enumerable: true });
} catch (_) {
try { storageProtoHook.targetObj[name] = origFn; } catch (_2) {}
}
};
restoreFn("setItem", storageProtoHook.origSetItem);
restoreFn("removeItem", storageProtoHook.origRemoveItem);
restoreFn("clear", storageProtoHook.origClear);
storageProtoHook = null;
}
function enforceSingleBinaryPass() {
var now = origDateNow();
var anyFightingBinary = false;
frozenMap.forEach(function(fe) {
if (now - fe.rateWindowStart >= 1000) {
fe.ratePerSec = fe.recentBlocked;
fe.recentBlocked = 0;
fe.rateWindowStart = now;
}
var h = fe.rec;
if (fe.rule === "step") {
if (now - fe.lastStepMs >= 1000) {
fe.lastStepMs = now;
var rdS = readHitCurrent(h);
if (rdS.ok && typeof rdS.val === "number" && Number.isFinite(rdS.val)) {
var nextS = rdS.val + fe.stepDelta;
if (writeHitValue(h, String(nextS), true)) {
fe.blocked++;
fe.recentBlocked++;
fe.status = "enforcing";
} else {
fe.status = "detached";
}
} else {
fe.status = "detached";
}
}
return;
}
var isStorage = (h.kind === "ls" || h.kind === "ss" || h.kind === "lsjson" || h.kind === "ssjson" || h.kind === "lsb64" || h.kind === "ssb64");
if (fe.trapInstalled && !isStorage) {
if (h.kind === "js" && fe.origObj && fe.trapGetFn) {
try {
var liveDesc = Object.getOwnPropertyDescriptor(fe.origObj, h.key);
if (!liveDesc || liveDesc.get !== fe.trapGetFn) {
if (!liveDesc || liveDesc.configurable !== false) {
fe.trapInstalled = false;
if (fe.rule === "eq" || fe.rule === "unlimited_max") writeHitValue(h, fe.valStr, true);
if (installJsPropertyHook(fe.localId, fe.origObj, h.key, fe)) {
fe.rebinds = (fe.rebinds || 0) + 1;
fe.blocked++;
fe.recentBlocked++;
}
}
}
} catch (_) {}
}
if (fe.origGet && fe.origSet && fe.origObj) {
try {
var liveAcc = fe.origGet.call(fe.origObj);
var cmpAcc = liveAcc;
if (h.xorMode === 3 && typeof liveAcc === "number") {
var lkA = readLiveXorKey(h, null);
if (lkA.ok) cmpAcc = ((liveAcc | 0) ^ (lkA.key | 0)) | 0;
}
var evAcc = ruleEval(cmpAcc, fe);
if (evAcc.violated) {
var toSet = evAcc.nextVal;
if (h.xorMode === 3 && typeof toSet === "number") {
var lkA2 = readLiveXorKey(h, null);
if (lkA2.ok) toSet = ((toSet | 0) ^ (lkA2.key | 0)) | 0;
}
selfWriteDepth++;
try { fe.origSet.call(fe.origObj, toSet); } finally { selfWriteDepth--; }
fe.backingVal = evAcc.nextVal;
fe.blocked++;
fe.recentBlocked++;
}
} catch (_) {}
}
fe.status = fe.ratePerSec >= 10 ? "fighting" : (fe.blocked > 0 ? "enforcing" : "locked");
return;
}
if ((h.kind === "wasm" || h.kind === "ta" || h.kind === "ab") && fe.rule === "eq" && fe.targetBytes && !h.xorMode) {
var diffB = binaryBytesDiffer(h, fe.targetBytes);
if (diffB === null) {
fe.status = "detached";
return;
}
if (diffB) {
var gapMs = fe.lastRevertMs > 0 ? (now - fe.lastRevertMs) : 0;
if (gapMs >= 250 && gapMs <= 15000 && fe.ratePerSec <= 4) fe.delayedReverts = (fe.delayedReverts || 0) + 1;
else if (fe.ratePerSec >= 8) fe.delayedReverts = 0;
fe.lastRevertMs = now;
if (writeHitValue(h, fe.valStr, true)) {
fe.blocked++;
fe.recentBlocked++;
anyFightingBinary = true;
if (fe.groupId) syncFrozenGroupPeers(fe.groupId, fe.localId);
} else {
fe.status = "detached";
return;
}
}
fe.status = fe.delayedReverts >= 5 ? "externally_restored" : (fe.ratePerSec >= 10 ? "fighting" : (fe.blocked > 0 ? "enforcing" : "locked"));
if (fe.status === "fighting") anyFightingBinary = true;
return;
}
var rd = readHitCurrent(h);
if (!rd.ok) {
if (isStorage && fe.rule === "eq") {
if (writeHitValue(h, fe.valStr, true)) {
fe.blocked++;
fe.recentBlocked++;
fe.mode = "trap+poll";
fe.status = "enforcing";
return;
}
}
fe.status = "detached";
return;
}
var ev = ruleEval(rd.val, fe);
if (ev.violated) {
var gapMs2 = fe.lastRevertMs > 0 ? (now - fe.lastRevertMs) : 0;
if (gapMs2 >= 250 && gapMs2 <= 15000 && fe.ratePerSec <= 4) fe.delayedReverts = (fe.delayedReverts || 0) + 1;
else if (fe.ratePerSec >= 8) fe.delayedReverts = 0;
fe.lastRevertMs = now;
if (writeHitValue(h, String(ev.nextVal), true)) {
fe.blocked++;
fe.recentBlocked++;
if (isStorage && fe.trapInstalled) fe.mode = "trap+poll";
if (!isStorage) anyFightingBinary = true;
if (fe.groupId) syncFrozenGroupPeers(fe.groupId, fe.localId);
} else {
fe.status = "detached";
return;
}
}
fe.status = fe.delayedReverts >= 5 ? "externally_restored" : (fe.ratePerSec >= 10 ? "fighting" : (fe.blocked > 0 ? "enforcing" : "locked"));
if (!isStorage && fe.status === "fighting") anyFightingBinary = true;
});
return anyFightingBinary;
}
function rebindWasmFreezes(memObj) {
if (!memObj || frozenMap.size === 0) return;
frozenMap.forEach(function(fe) {
var h = fe.rec;
if (!h || h.kind !== "wasm") return;
var curM = h.memRef ? h.memRef.deref() : null;
if (curM !== memObj) return;
if (fe.rule === "eq") {
if (writeHitValue(h, fe.valStr, true)) {
fe.targetBytes = captureTargetBytes(h);
fe.status = "enforcing";
}
} else {
var rdG = readHitCurrent(h);
if (rdG.ok) {
var evG = ruleEval(rdG.val, fe);
if (evG.violated) writeHitValue(h, String(evG.nextVal), true);
}
}
});
}
var burstFrameCpuMs = 0;
function tryRebindFrozenJs(fe) {
if (!fe || !fe.rec) return false;
if (fe.rec.kind === "dom") {
var curEl = fe.rec.elRef ? fe.rec.elRef.deref() : null;
if (curEl && curEl.isConnected !== false) return false;
if (fe.rec.domSelector && typeof document !== "undefined" && document.querySelector) {
try {
var nextEl = document.querySelector(fe.rec.domSelector);
if (nextEl && nextEl !== curEl) {
fe.rec.elRef = mkRef(nextEl);
if (fe.rule === "eq" || fe.rule === "unlimited_max") writeHitValue(fe.rec, fe.valStr, true);
fe.rebinds = (fe.rebinds || 0) + 1;
fe.status = "enforcing";
return true;
}
} catch (_) {}
}
return false;
}
if (fe.rec.kind !== "js") return false;
var curObj = fe.rec.objRef ? fe.rec.objRef.deref() : null;
var resolved = resolveJsPathFromWindow(fe.localId);
if (!resolved || !resolved.obj) return false;
if (curObj && curObj === resolved.obj) return false;
if (fe.trapInstalled && curObj) {
try { restoreJsPropertyHook(fe); } catch (_) {}
}
fe.rec.objRef = mkRef(resolved.obj);
fe.rec.key = resolved.key;
fe.trapInstalled = false;
if (fe.rule === "eq" || fe.rule === "unlimited_max") writeHitValue(fe.rec, fe.valStr, true);
installJsPropertyHook(fe.localId, resolved.obj, resolved.key, fe);
fe.rebinds = (fe.rebinds || 0) + 1;
fe.status = "enforcing";
return true;
}
function scheduleBurstPass() {
if (freezeStrength < 2 || frozenMap.size === 0 || burstPending) return;
var nowB = origDateNow();
if (nowB - burstFrameStart >= 16) {
burstFrameStart = nowB;
burstFrameCount = 0;
burstFrameCpuMs = 0;
}
if (burstFrameCount >= 6 || burstFrameCpuMs >= 2.5) return;
burstFrameCount++;
if (typeof MessageChannel === "function") {
if (!burstChannel) {
try {
burstChannel = new MessageChannel();
burstChannel.port1.onmessage = function() {
burstPending = false;
if (frozenMap.size > 0) {
var t0b = origDateNow();
var stillFight = enforceSingleBinaryPass();
burstFrameCpuMs += Math.max(0.2, origDateNow() - t0b);
if (stillFight && freezeStrength >= 2 && burstFrameCpuMs < 2.5) scheduleBurstPass();
}
};
} catch (_) { burstChannel = null; }
}
if (burstChannel) {
burstPending = true;
try { burstChannel.port2.postMessage(0); return; } catch (_) { burstPending = false; }
}
}
if (typeof Promise === "function") {
burstPending = true;
Promise.resolve().then(function() {
burstPending = false;
if (frozenMap.size > 0) enforceSingleBinaryPass();
});
}
}
function enforceBinaryFreezes() {
var nowE = origDateNow();
lastEnforceTickMs = nowE;
if (frozenMap.size === 0) {
stopFreezeLoops();
return;
}
if (freezeStrength >= 1) {
frozenMap.forEach(function(fe) {
if (!fe.rec) return;
if (fe.rec.kind === "js" && fe.rec.id && fe.rec.id.indexOf("js:") === 0) {
var liveO = fe.rec.objRef ? fe.rec.objRef.deref() : null;
if (!liveO || (nowE - (fe.lastRebindCheckMs || 0)) >= 250) {
fe.lastRebindCheckMs = nowE;
tryRebindFrozenJs(fe);
}
} else if (fe.rec.kind === "dom" && (nowE - (fe.lastRebindCheckMs || 0)) >= 250) {
fe.lastRebindCheckMs = nowE;
tryRebindFrozenJs(fe);
}
});
}
var fighting = enforceSingleBinaryPass();
if (fighting) {
if (freezeStrength >= 2) {
scheduleBurstPass();
} else if (typeof Promise === "function") {
Promise.resolve().then(function() {
if (frozenMap.size > 0) enforceSingleBinaryPass();
});
}
}
}
function activeBinaryModeLabel(hasXor) {
if (freezeStrength >= 2) return hasXor ? "MAX-XOR" : "MAX-1000Hz";
if (freezeStrength === 0) return hasXor ? "60Hz-XOR" : "60Hz";
return hasXor ? "250Hz-XOR" : "250Hz";
}
function startFreezeLoops() {
var periodMs = freezeStrength >= 2 ? 2 : (freezeStrength === 0 ? 16 : 4);
if (freezeIntervalId === null) {
var si = origSetInterval || setInterval;
freezeIntervalId = si(enforceBinaryFreezes, periodMs);
}
if (freezeStrength >= 1 && freezeRafId === null && (origRAF || typeof window.requestAnimationFrame === "function")) {
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_5 = """
var rafFn = origRAF || window.requestAnimationFrame.bind(window);
var rafTick = function() {
if (frozenMap.size === 0 || freezeStrength < 1) {
freezeRafId = null;
return;
}
enforceBinaryFreezes();
freezeRafId = rafFn(rafTick);
};
freezeRafId = rafFn(rafTick);
}
}
function stopFreezeLoops() {
burstPending = false;
if (burstChannel) {
try { burstChannel.port1.close(); burstChannel.port2.close(); } catch (_) {}
burstChannel = null;
}
if (freezeIntervalId !== null) {
try { (origClearInterval || clearInterval)(freezeIntervalId); } catch (_) {}
freezeIntervalId = null;
}
if (freezeRafId !== null) {
try {
if (origCancelRAF) origCancelRAF(freezeRafId);
else if (typeof window.cancelAnimationFrame === "function") window.cancelAnimationFrame(freezeRafId);
} catch (_) {}
freezeRafId = null;
}
}
function ensureFreezeLoopAlive() {
if (frozenMap.size === 0) return;
var now = origDateNow();
if (freezeIntervalId === null || (lastEnforceTickMs > 0 && (now - lastEnforceTickMs) > 120)) {
stopFreezeLoops();
startFreezeLoops();
enforceBinaryFreezes();
}
}
function installJsPropertyHook(localId, obj, key, ownerEntry) {
try {
var chain = findPropertyDescriptorChain(obj, key);
var ownDesc = chain && chain.isOwn ? chain.desc : null;
var chainDesc = chain ? chain.desc : null;
var isAccessor = !!(chainDesc && (typeof chainDesc.get === "function" || typeof chainDesc.set === "function"));
if (ownDesc && ownDesc.configurable === false) return false;
ownerEntry.origDesc = ownDesc;
ownerEntry.origWasOwn = !!ownDesc;
ownerEntry.origGet = isAccessor && typeof chainDesc.get === "function" ? chainDesc.get : null;
ownerEntry.origSet = isAccessor && typeof chainDesc.set === "function" ? chainDesc.set : null;
ownerEntry.origObj = obj;
var rec = ownerEntry.rec;
var curInit = undefined;
try { curInit = isAccessor && ownerEntry.origGet ? ownerEntry.origGet.call(obj) : obj[key]; } catch (_) {}
if (rec.xorMode === 3 && typeof curInit === "number") {
var lk0 = readLiveXorKey(rec, null);
if (lk0.ok) curInit = ((curInit | 0) ^ (lk0.key | 0)) | 0;
}
ownerEntry.backingVal = (ownerEntry.rule === "eq") ? ownerEntry.parsedVal : curInit;
var trapGetFn = function() {
var feNow = frozenMap.get(localId);
var teNow = traceMap.get(localId);
var holder = feNow || teNow || ownerEntry;
if (holder.origGet) {
var liveRaw = holder.origGet.call(this);
var liveCmp = liveRaw;
if (rec.xorMode === 3 && typeof liveRaw === "number") {
var lkG = readLiveXorKey(rec, null);
if (lkG.ok) liveCmp = ((liveRaw | 0) ^ (lkG.key | 0)) | 0;
}
if (feNow) {
var evG = ruleEval(liveCmp, feNow);
if (evG.violated) {
var setRaw = evG.nextVal;
if (rec.xorMode === 3 && typeof setRaw === "number") {
var lkG2 = readLiveXorKey(rec, null);
if (lkG2.ok) setRaw = ((setRaw | 0) ^ (lkG2.key | 0)) | 0;
}
if (holder.origSet) {
selfWriteDepth++;
try { holder.origSet.call(this, setRaw); } catch (_) {} finally { selfWriteDepth--; }
}
feNow.blocked++;
feNow.recentBlocked++;
feNow.backingVal = evG.nextVal;
return setRaw;
}
}
return liveRaw;
}
var valOut = feNow && feNow.rule === "eq" ? feNow.parsedVal : holder.backingVal;
if (rec.xorMode === 3 && typeof valOut === "number") {
var lkG3 = readLiveXorKey(rec, null);
if (lkG3.ok) return ((valOut | 0) ^ (lkG3.key | 0)) | 0;
}
return valOut;
};
var trapSetFn = function(attemptedRaw) {
var feNow = frozenMap.get(localId);
var teNow = traceMap.get(localId);
var holder = feNow || teNow || ownerEntry;
var attempted = attemptedRaw;
if (rec.xorMode === 3 && typeof attemptedRaw === "number") {
var lkS = readLiveXorKey(rec, null);
if (lkS.ok) attempted = ((attemptedRaw | 0) ^ (lkS.key | 0)) | 0;
}
var prevPlain = holder.backingVal;
if (teNow && selfWriteDepth === 0) {
recordTraceEvent(localId, prevPlain, attempted, extractCallerFrame());
}
if (feNow) {
var evS = ruleEval(attempted, feNow);
if (evS.violated) {
feNow.blocked++;
feNow.recentBlocked++;
feNow.backingVal = evS.nextVal;
if (teNow) teNow.backingVal = evS.nextVal;
if (holder.origSet) {
var setRaw = evS.nextVal;
if (rec.xorMode === 3 && typeof setRaw === "number") {
var lkS2 = readLiveXorKey(rec, null);
if (lkS2.ok) setRaw = ((setRaw | 0) ^ (lkS2.key | 0)) | 0;
}
selfWriteDepth++;
try { holder.origSet.call(this, setRaw); } catch (_) {} finally { selfWriteDepth--; }
}
return;
}
}
holder.backingVal = attempted;
if (feNow) feNow.backingVal = attempted;
if (teNow) teNow.backingVal = attempted;
if (holder.origSet) {
try { holder.origSet.call(this, attemptedRaw); } catch (_) {}
}
};
Object.defineProperty(obj, key, {
configurable: true,
enumerable: chainDesc ? (chainDesc.enumerable !== false) : true,
get: trapGetFn,
set: trapSetFn
});
ownerEntry.trapGetFn = trapGetFn;
ownerEntry.trapSetFn = trapSetFn;
ownerEntry.trapInstalled = true;
ownerEntry.mode = isAccessor ? "accessor-trap" : "trap";
return true;
} catch (_) {
return false;
}
}
function restoreJsPropertyHook(entry) {
try {
if (!entry || !entry.trapInstalled || !entry.origObj) return;
if (!entry.origWasOwn) {
try { delete entry.origObj[entry.rec.key]; } catch (_) {}
return;
}
var finalVal = entry.backingVal;
if (entry.rec.xorMode === 3 && typeof finalVal === "number") {
var lkR = readLiveXorKey(entry.rec, null);
if (lkR.ok) finalVal = ((finalVal | 0) ^ (lkR.key | 0)) | 0;
}
var restoreDesc = entry.origDesc || { value: finalVal, writable: true, enumerable: true, configurable: true };
if ("value" in restoreDesc) {
restoreDesc = {
value: finalVal,
writable: restoreDesc.writable !== false,
enumerable: restoreDesc.enumerable !== false,
configurable: true
};
}
Object.defineProperty(entry.origObj, entry.rec.key, restoreDesc);
} catch (_) {}
}
function ensureMapHook(mp) {
if (!mp) return null;
var mw = mapWrapState.get(mp);
if (mw) return mw;
var origSet = mp.set;
var origDel = mp.delete;
var origClr = mp.clear;
mw = { origSet: origSet, origDel: origDel, origClr: origClr, keys: new _NMap(), traceKeys: new _NMap() };
mp.set = mask(function set(mk, mv) {
var tEntry = (selfWriteDepth === 0) ? mw.traceKeys.get(mk) : null;
if (tEntry) {
var prevMv = mp.has(mk) ? mp.get(mk) : tEntry.lastPolledVal;
tEntry.lastPolledVal = mv;
recordTraceEvent(tEntry.localId, prevMv, mv, extractCallerFrame());
}
var f = mw.keys.get(mk);
if (f) {
var evM = ruleEval(mv, f);
if (evM.violated) {
f.blocked++;
f.recentBlocked++;
return origSet.call(this, mk, evM.nextVal);
}
}
return origSet.apply(this, arguments);
}, origSet, "set");
mp.delete = mask(function del(mk) {
var f = mw.keys.get(mk);
if (f) {
f.blocked++;
f.recentBlocked++;
return false;
}
return origDel.apply(this, arguments);
}, origDel, "delete");
mp.clear = mask(function clear() {
var saved = [];
mw.keys.forEach(function(feM, mk) {
saved.push([mk, feM.rule === "eq" ? feM.parsedVal : (feM.backingVal !== null ? feM.backingVal : feM.parsedVal), feM]);
});
var r = origClr.apply(this, arguments);
for (var si = 0; si < saved.length; si++) {
origSet.call(this, saved[si][0], saved[si][1]);
saved[si][2].blocked++;
saved[si][2].recentBlocked++;
}
return r;
}, origClr, "clear");
mapWrapState.set(mp, mw);
return mw;
}
function maybeRemoveMapHook(mp) {
if (!mp) return;
var mw = mapWrapState.get(mp);
if (!mw) return;
if (mw.keys.size > 0 || mw.traceKeys.size > 0) return;
try { delete mp.set; } catch (_) { mp.set = mw.origSet; }
try { delete mp.delete; } catch (_) { mp.delete = mw.origDel; }
try { delete mp.clear; } catch (_) { mp.clear = mw.origClr; }
mapWrapState.delete(mp);
}
function installFreezeEntry(localId, valStr, ruleStr, groupIdStr) {
var rec = watchRefs.get(localId);
if (!rec) return { ok: false, error: "Entry not found in frame" };
var existing = frozenMap.get(localId);
if (existing) {
if (typeof groupIdStr === "string") existing.groupId = groupIdStr;
configureFreezeRuleValues(existing, rec, valStr, ruleStr);
if (existing.rule === "eq") {
if (!writeHitValue(rec, valStr, true)) return { ok: false, error: "Write failed (detached)" };
existing.backingVal = existing.parsedVal;
} else if (existing.rule !== "step") {
var rdE = readHitCurrent(rec);
if (!rdE.ok) return { ok: false, error: "Target detached" };
var evE = ruleEval(rdE.val, existing);
if (evE.violated) {
if (!writeHitValue(rec, String(evE.nextVal), true)) return { ok: false, error: "Write failed (detached)" };
existing.backingVal = evE.nextVal;
} else {
existing.backingVal = rdE.val;
}
}
if (rec.kind === "wasm" || rec.kind === "ta" || rec.kind === "ab") {
existing.targetBytes = (existing.rule === "eq") ? captureTargetBytes(rec) : null;
var rdSnapE = readHitCurrent(rec);
if (rdSnapE.ok && existing.rule === "eq") existing.parsedVal = rdSnapE.val;
}
ensureFreezeLoopAlive();
return { ok: true, mode: existing.mode, rule: existing.rule, blocked: existing.blocked, status: existing.status };
}
var fe = {
localId: localId,
rec: rec,
valStr: String(valStr),
parsedVal: null,
rangeLo: null,
rangeHi: null,
stepDelta: 0,
lastStepMs: origDateNow(),
backingVal: null,
rule: "eq",
mode: activeBinaryModeLabel(!!rec.xorMode),
blocked: 0,
recentBlocked: 0,
ratePerSec: 0,
rateWindowStart: origDateNow(),
trapInstalled: false,
origDesc: null,
origWasOwn: false,
origGet: null,
origSet: null,
origObj: null,
targetBytes: null,
groupId: "",
lastRevertMs: 0,
delayedReverts: 0,
lastHoldMs: origDateNow(),
status: "locked"
};
if (typeof groupIdStr === "string") fe.groupId = groupIdStr;
configureFreezeRuleValues(fe, rec, valStr, ruleStr);
if (fe.rule === "eq" || fe.rule === "unlimited_max") {
if (!writeHitValue(rec, fe.valStr, true)) return { ok: false, error: "Write failed (detached)" };
fe.backingVal = fe.parsedVal;
} else if (fe.rule !== "step") {
var rdInit = readHitCurrent(rec);
if (!rdInit.ok) return { ok: false, error: "Target detached" };
var evInit = ruleEval(rdInit.val, fe);
if (evInit.violated) {
if (!writeHitValue(rec, String(evInit.nextVal), true)) return { ok: false, error: "Write failed (detached)" };
fe.backingVal = evInit.nextVal;
} else {
fe.backingVal = rdInit.val;
}
} else {
var rdSt = readHitCurrent(rec);
if (!rdSt.ok) return { ok: false, error: "Target detached" };
fe.backingVal = rdSt.val;
}
if (rec.kind === "wasm" || rec.kind === "ta" || rec.kind === "ab") {
fe.targetBytes = (fe.rule === "eq") ? captureTargetBytes(rec) : null;
var rdSnap = readHitCurrent(rec);
if (rdSnap.ok && fe.rule === "eq") fe.parsedVal = rdSnap.val;
}
if (rec.kind === "js") {
var obj = rec.objRef ? rec.objRef.deref() : null;
if (!obj) return { ok: false, error: "Object garbage-collected" };
var existingTrace = traceMap.get(localId);
if (existingTrace && existingTrace.trapInstalled) {
fe.origDesc = existingTrace.origDesc;
fe.origWasOwn = existingTrace.origWasOwn;
fe.origGet = existingTrace.origGet;
fe.origSet = existingTrace.origSet;
fe.origObj = existingTrace.origObj;
fe.trapInstalled = true;
fe.mode = existingTrace.origGet ? "accessor-trap" : "trap";
existingTrace.backingVal = fe.backingVal;
} else {
installJsPropertyHook(localId, obj, rec.key, fe);
}
} else if (rec.kind === "map") {
var mp = rec.objRef ? rec.objRef.deref() : null;
if (!mp) return { ok: false, error: "Map garbage-collected" };
try {
var mw = ensureMapHook(mp);
if (mw) {
mw.keys.set(rec.key, fe);
if (fe.rule === "eq") mw.origSet.call(mp, rec.key, fe.parsedVal);
fe.trapInstalled = true;
fe.mode = "trap";
}
} catch (_) {}
} else if (isStorageKind(rec.kind)) {
var tagS = storageTagForKind(rec.kind);
var sh = ensureStorageHook(tagS);
if (sh) {
var setS = sh.keys.get(rec.key);
if (!setS) { setS = new _NSet(); sh.keys.set(rec.key, setS); }
setS.add(fe);
fe.trapInstalled = true;
fe.mode = "trap";
}
}
frozenMap.set(localId, fe);
startFreezeLoops();
return { ok: true, mode: fe.mode, rule: fe.rule, blocked: fe.blocked, status: fe.status };
}
function removeFreezeEntry(localId) {
var fe = frozenMap.get(localId);
if (!fe) return false;
frozenMap.delete(localId);
try {
if (fe.trapInstalled && fe.rec.kind === "js" && fe.origObj) {
var teKeep = traceMap.get(localId);
if (teKeep && teKeep.trapInstalled) {
teKeep.backingVal = fe.backingVal;
} else {
restoreJsPropertyHook(fe);
}
} else if (fe.trapInstalled && fe.rec.kind === "map") {
var mp = fe.rec.objRef ? fe.rec.objRef.deref() : null;
if (mp) {
var mw = mapWrapState.get(mp);
if (mw) {
mw.keys.delete(fe.rec.key);
maybeRemoveMapHook(mp);
}
}
} else if (fe.trapInstalled && isStorageKind(fe.rec.kind)) {
var tagS = storageTagForKind(fe.rec.kind);
if (storageProtoHook) {
var kMap = tagS === "ls" ? storageProtoHook.lsKeys : storageProtoHook.ssKeys;
var setS = kMap.get(fe.rec.key);
if (setS) {
setS.delete(fe);
if (setS.size === 0) kMap.delete(fe.rec.key);
}
maybeRemoveStorageHook();
}
}
} catch (_) {}
if (frozenMap.size === 0) stopFreezeLoops();
return true;
}
function clearAllFreezes() {
var keys = Array.from(frozenMap.keys());
for (var i = 0; i < keys.length; i++) removeFreezeEntry(keys[i]);
stopFreezeLoops();
}
function collectFreezeStatsMap() {
ensureFreezeLoopAlive();
var out = {};
frozenMap.forEach(function(fe, localId) {
out[qualifyId(localId)] = {
mode: fe.mode,
rule: fe.rule || "eq",
blocked: fe.blocked,
rate: fe.ratePerSec || 0,
rebinds: fe.rebinds || 0,
status: fe.status,
authorityHint: fe.status === "externally_restored" ? "externally_restored" : (fe.status === "fighting" ? "local_loop_fighting" : (fe.status === "detached" ? "detached" : "local_locked"))
};
});
return out;
}
function pollBinaryTraces() {
if (traceMap.size === 0) {
if (traceRafId !== null) {
try { (origCancelRAF || window.cancelAnimationFrame)(traceRafId); } catch (_) {}
traceRafId = null;
}
return;
}
traceMap.forEach(function(te, localId) {
if (te.trapInstalled) return;
var rd = readHitCurrent(te.rec);
if (!rd.ok) return;
if (rd.val !== te.lastPolledVal) {
var prevV = te.lastPolledVal;
te.lastPolledVal = rd.val;
recordTraceEvent(localId, prevV, rd.val, te.rec.kind + "-write");
}
});
if (traceMap.size > 0 && (origRAF || typeof window.requestAnimationFrame === "function")) {
var rf = origRAF || window.requestAnimationFrame.bind(window);
traceRafId = rf(pollBinaryTraces);
}
}
function installTraceEntry(localId, enabled) {
if (!enabled) {
var old = traceMap.get(localId);
if (!old) return { ok: true, active: false };
traceMap.delete(localId);
if (old.trapInstalled && old.rec.kind === "js" && !frozenMap.has(localId)) {
restoreJsPropertyHook(old);
} else if (old.trapInstalled && old.rec.kind === "map") {
var mpOld = old.rec.objRef ? old.rec.objRef.deref() : null;
if (mpOld) {
var mwOld = mapWrapState.get(mpOld);
if (mwOld) { mwOld.traceKeys.delete(old.rec.key); maybeRemoveMapHook(mpOld); }
}
} else if (old.trapInstalled && isStorageKind(old.rec.kind) && storageProtoHook) {
var tTag = storageTagForKind(old.rec.kind);
var tMap = tTag === "ls" ? storageProtoHook.lsTraceKeys : storageProtoHook.ssTraceKeys;
var tSet = tMap.get(old.rec.key);
if (tSet) { tSet.delete(old); if (tSet.size === 0) tMap.delete(old.rec.key); }
maybeRemoveStorageHook();
}
return { ok: true, active: false };
}
var rec = watchRefs.get(localId);
if (!rec) return { ok: false, error: "Entry not found in frame" };
if (traceMap.has(localId)) return { ok: true, active: true, mode: traceMap.get(localId).traceMode || "js-spy" };
var rd = readHitCurrent(rec);
var te = {
localId: localId,
rec: rec,
events: [],
writerStats: new _NMap(),
writeCount: 0,
lastPolledVal: rd.ok ? rd.val : null,
backingVal: rd.ok ? rd.val : null,
trapInstalled: false,
traceMode: "poll-spy",
origDesc: null,
origWasOwn: false,
origGet: null,
origSet: null,
origObj: null,
rule: "trace"
};
if (rec.kind === "js") {
var obj = rec.objRef ? rec.objRef.deref() : null;
if (obj) {
var existingF = frozenMap.get(localId);
if (existingF && existingF.trapInstalled) {
te.origDesc = existingF.origDesc;
te.origWasOwn = existingF.origWasOwn;
te.origGet = existingF.origGet;
te.origSet = existingF.origSet;
te.origObj = existingF.origObj;
te.backingVal = existingF.backingVal;
te.trapInstalled = true;
te.traceMode = "js-spy";
} else if (installJsPropertyHook(localId, obj, rec.key, te)) {
te.traceMode = "js-spy";
}
}
} else if (rec.kind === "map") {
var mpT = rec.objRef ? rec.objRef.deref() : null;
if (mpT) {
var mwT = ensureMapHook(mpT);
if (mwT) { mwT.traceKeys.set(rec.key, te); te.trapInstalled = true; te.traceMode = "map-spy"; }
}
} else if (isStorageKind(rec.kind)) {
var shT = ensureStorageHook(storageTagForKind(rec.kind));
if (shT) {
var stSet = shT.traceKeys.get(rec.key);
if (!stSet) { stSet = new _NSet(); shT.traceKeys.set(rec.key, stSet); }
stSet.add(te);
te.trapInstalled = true;
te.traceMode = "storage-spy";
}
} else if (rec.kind === "canvas2d") {
te.trapInstalled = true;
te.traceMode = "canvas-spy";
} else if (rec.kind === "idb") {
te.trapInstalled = true;
te.traceMode = "idb-spy";
}
traceMap.set(localId, te);
if (!te.trapInstalled && traceRafId === null && (origRAF || typeof window.requestAnimationFrame === "function")) {
var rf = origRAF || window.requestAnimationFrame.bind(window);
traceRafId = rf(pollBinaryTraces);
}
return { ok: true, active: true, mode: te.traceMode };
}
function clearAllTraces() {
var ks = Array.from(traceMap.keys());
for (var i = 0; i < ks.length; i++) installTraceEntry(ks[i], false);
if (traceRafId !== null) {
try { (origCancelRAF || window.cancelAnimationFrame)(traceRafId); } catch (_) {}
traceRafId = null;
}
}
function collectTraceLogsMap() {
var out = {};
traceMap.forEach(function(te, localId) {
var writers = [];
if (te.writerStats && te.writerStats.size > 0) {
te.writerStats.forEach(function(ws) { writers.push(ws); });
writers.sort(function(a, b) { return b.count - a.count; });
}
var domCat = writers.length > 0 ? writers[0].category : "";
var topW = writers.slice(0, 4).map(function(w) {
return { caller: w.caller, category: w.category, count: w.count, lastDelta: w.lastDelta };
});
out[qualifyId(localId)] = {
active: true,
mode: te.traceMode || (te.trapInstalled ? "js-spy" : "poll-spy"),
count: te.writeCount,
dominantCategory: domCat,
likelyUiWriter: (domCat === "ui_render" || domCat === "framework"),
topWriters: topW,
events: te.events.slice(-20)
};
});
return out;
}
function scanBuffer(buf, byteOff, byteLen, kind, bufIdx, labelPrefix, dt, sc, v1, v2, s1, aob, out, cap, extraRef, deadlineMs, stateFlags) {
if (!buf || byteLen <= 0 || out.length >= cap) return;
if (deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var scanLen = Math.min(byteLen, MAX_SCAN_BYTES);
var memRef = kind === "wasm" ? extraRef : null;
var abRef = kind === "ab" ? extraRef : null;
function pushHit(off, typeStr, len, prevVal, extraTag, scaleVal) {
var idStr = labelPrefix + "+0x" + off.toString(16).toUpperCase() + (typeStr === "str" || typeStr === "aob" ? "" : (":" + typeStr)) + (extraTag || "");
out.push({
id: idStr,
kind: kind,
bufIdx: bufIdx,
memRef: memRef,
abRef: abRef,
off: off,
dt: typeStr,
len: len,
prev: prevVal,
scale: scaleVal || 0
});
}
if (dt === "str") {
var enc = new TextEncoder().encode(s1);
if (!enc.length || scanLen < enc.length) return;
var u8 = new Uint8Array(buf, byteOff, scanLen);
var lim = scanLen - enc.length;
var b0 = enc[0];
for (var o = 0; o <= lim && out.length < cap; o++) {
if ((o & 262143) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
if (u8[o] !== b0) continue;
var ok = true;
for (var k = 1; k < enc.length; k++) { if (u8[o + k] !== enc[k]) { ok = false; break; } }
if (ok) pushHit(o, "str", enc.length, s1);
}
return;
}
if (dt === "aob") {
if (!aob.bytes.length || scanLen < aob.bytes.length) return;
var u8b = new Uint8Array(buf, byteOff, scanLen);
var lim2 = scanLen - aob.bytes.length;
for (var o2 = 0; o2 <= lim2 && out.length < cap; o2++) {
if ((o2 & 262143) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var ok2 = true;
for (var k2 = 0; k2 < aob.bytes.length; k2++) {
if (aob.mask[k2] && u8b[o2 + k2] !== aob.bytes[k2]) { ok2 = false; break; }
}
if (ok2) pushHit(o2, "aob", aob.bytes.length, s1);
}
return;
}
var aligned4 = (byteOff & 3) === 0;
var aligned8 = (byteOff & 7) === 0;
if (dt === "i32" && aligned4 && sc === "exact") {
var i32Fast = new Int32Array(buf, byteOff, scanLen >>> 2);
var targetI32 = v1 | 0;
for (var fi = 0, fl = i32Fast.length; fi < fl && out.length < cap; fi++) {
if ((fi & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
if (i32Fast[fi] === targetI32) pushHit(fi << 2, "i32", 4, targetI32);
}
return;
}
if (dt === "u32" && aligned4 && sc === "exact") {
var u32Fast = new Uint32Array(buf, byteOff, scanLen >>> 2);
var targetU32 = (v1 < 0 ? 0 : v1) >>> 0;
for (var fu = 0, ful = u32Fast.length; fu < ful && out.length < cap; fu++) {
if ((fu & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
if (u32Fast[fu] === targetU32) pushHit(fu << 2, "u32", 4, targetU32);
}
return;
}
if (dt === "f32" && aligned4 && sc === "exact") {
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_6 = """
var f32Fast = new Float32Array(buf, byteOff, scanLen >>> 2);
for (var ff = 0, ffl = f32Fast.length; ff < ffl && out.length < cap; ff++) {
if ((ff & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var fv = f32Fast[ff];
if (Math.abs(fv - v1) <= 0.01) pushHit(ff << 2, "f32", 4, fv);
}
return;
}
if (dt === "f64" && aligned4 && sc === "exact") {
var i32D = new Int32Array(buf, byteOff, scanLen >>> 2);
var hiLo = f64ToI32Pair(v1 - 0.001)[1];
var hiHi = f64ToI32Pair(v1 + 0.001)[1];
var hiMin = Math.min(hiLo, hiHi), hiMax = Math.max(hiLo, hiHi);
var zeroF64 = Math.abs(v1) <= 0.001;
for (var fd = 0, fdl = i32D.length - 1; fd < fdl && out.length < cap; fd++) {
if ((fd & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var hw = i32D[fd + 1];
if (zeroF64 || (hw >= hiMin && hw <= hiMax)) {
var fdv = i32PairToF64(i32D[fd], hw);
if (Math.abs(fdv - v1) <= 0.001) pushHit(fd << 2, "f64", 8, fdv);
}
}
return;
}
if (dt === "i64" && aligned4 && sc === "exact") {
var i32Q = new Int32Array(buf, byteOff, scanLen >>> 2);
scratchDV.setBigInt64(0, BigInt(Math.round(v1)), true);
var qLo = scratchI32[0], qHi = scratchI32[1];
for (var fq = 0, fql = i32Q.length - 1; fq < fql && out.length < cap; fq++) {
if ((fq & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
if (i32Q[fq] === qLo && i32Q[fq + 1] === qHi) pushHit(fq << 2, "i64", 8, v1);
}
return;
}
if (dt === "auto" && aligned4) {
var len4 = scanLen >>> 2;
var i32a = new Int32Array(buf, byteOff, len4);
var isIntQuery = (sc !== "unknown") && Number.isInteger(v1);
var fitsI32 = isIntQuery && v1 >= -2147483648 && v1 <= 2147483647;
var fitsU32Only = isIntQuery && v1 > 2147483647 && v1 <= 4294967295;
var fitsI16 = isIntQuery && v1 >= -32768 && v1 <= 32767 && v1 !== 0;
var fitsU16Only = isIntQuery && v1 > 32767 && v1 <= 65535;
var targetU16 = (fitsI16 || fitsU16Only) ? (v1 & 0xFFFF) : -1;
var target32 = v1 | 0;
var targetU32SignedBits = fitsU32Only ? (v1 | 0) : 0;
if (sc === "exact") {
var f32CrossZero = Math.abs(v1) <= 0.01;
var f32bA = f32ToI32Bits(v1 - 0.01);
var f32bB = f32ToI32Bits(v1 + 0.01);
var f32Min = Math.min(f32bA, f32bB);
var f32Max = Math.max(f32bA, f32bB);
var f64CrossZero = Math.abs(v1) <= 0.001;
var f64HiA = f64ToI32Pair(v1 - 0.001)[1];
var f64HiB = f64ToI32Pair(v1 + 0.001)[1];
var f64HiMin = Math.min(f64HiA, f64HiB);
var f64HiMax = Math.max(f64HiA, f64HiB);
var checkI64 = isIntQuery && !fitsI32;
var i64Lo = 0, i64Hi = 0;
if (checkI64) {
scratchDV.setBigInt64(0, BigInt(Math.round(v1)), true);
i64Lo = scratchI32[0];
i64Hi = scratchI32[1];
}
var f32a = f32CrossZero ? new Float32Array(buf, byteOff, len4) : null;
var lastIdx = len4 - 1;
var canSkipZeroPages = (Math.abs(v1) > 0.05 && !f32CrossZero && !f64CrossZero && len4 >= 2048);
var wNext = len4 > 0 ? i32a[0] : 0;
for (var idx = 0; idx < len4 && out.length < cap; idx++) {
if ((idx & 262143) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
if (canSkipZeroPages && (idx & 1023) === 0 && idx + 1024 < len4 && wNext === 0) {
var nz = 0;
for (var zi = idx; zi < idx + 1024; zi += 4) {
nz = i32a[zi] | i32a[zi + 1] | i32a[zi + 2] | i32a[zi + 3];
if (nz !== 0) break;
}
if (nz === 0) {
idx += 1021;
wNext = i32a[idx + 1];
continue;
}
}
var w = wNext;
wNext = idx < lastIdx ? i32a[idx + 1] : 0;
if (fitsI32 && w === target32) {
pushHit(idx << 2, "i32", 4, target32);
continue;
}
if (fitsU32Only && w === targetU32SignedBits) {
pushHit(idx << 2, "u32", 4, v1);
continue;
}
if (checkI64 && idx < lastIdx && w === i64Lo && wNext === i64Hi) {
pushHit(idx << 2, "i64", 8, v1);
continue;
}
if (f32CrossZero) {
var fvZ = f32a[idx];
if (v1 === 0 ? fvZ === 0 : (fvZ !== 0 && Math.abs(fvZ - v1) <= 0.01)) {
pushHit(idx << 2, "f32", 4, fvZ);
continue;
}
} else if (w >= f32Min && w <= f32Max) {
scratchI32[0] = w;
var fvE = scratchF32[0];
if (fvE !== 0 && Math.abs(fvE - v1) <= 0.01) {
pushHit(idx << 2, "f32", 4, fvE);
continue;
}
}
if (idx < lastIdx && (f64CrossZero || (wNext >= f64HiMin && wNext <= f64HiMax))) {
var dvE = i32PairToF64(w, wNext);
if (v1 === 0 ? dvE === 0 : (dvE !== 0 && Math.abs(dvE - v1) <= 0.001)) {
pushHit(idx << 2, "f64", 8, dvE);
continue;
}
}
if (fitsI16 || fitsU16Only) {
var dt16 = fitsU16Only ? "u16" : "i16";
if ((w & 0xFFFF) === targetU16) pushHit(idx << 2, dt16, 2, v1);
if ((w >>> 16) === targetU16) pushHit((idx << 2) + 2, dt16, 2, v1);
}
}
return;
}
var f32n = new Float32Array(buf, byteOff, len4);
for (var idx2 = 0; idx2 < len4 && out.length < cap; idx2++) {
if ((idx2 & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var off4 = idx2 << 2;
if (sc === "unknown") {
var uv = i32a[idx2];
pushHit(off4, "i32", 4, uv);
continue;
}
var iv = i32a[idx2];
if ((fitsI32 || !isIntQuery) && matchNum(iv, 0, false, "i32", sc, v1, v2)) {
pushHit(off4, "i32", 4, iv);
continue;
}
var fv2 = f32n[idx2];
if (Number.isFinite(fv2) && (v1 === 0 || Math.abs(fv2) >= 1e-6) && matchNum(fv2, 0, false, "f32", sc, v1, v2)) {
pushHit(off4, "f32", 4, fv2);
continue;
}
if (idx2 + 1 < len4) {
var dv2 = i32PairToF64(i32a[idx2], i32a[idx2 + 1]);
if (Number.isFinite(dv2) && (v1 === 0 || Math.abs(dv2) >= 1e-6) && matchNum(dv2, 0, false, "f64", sc, v1, v2)) {
pushHit(off4, "f64", 8, dv2);
}
}
}
return;
}
var dv = new DataView(buf, byteOff, scanLen);
var sz = (dt === "i8" || dt === "u8") ? 1 : ((dt === "i16" || dt === "u16") ? 2 : ((dt === "i32" || dt === "u32" || dt === "f32") ? 4 : 8));
var endOff = scanLen - sz;
for (var off2 = 0; off2 <= endOff && out.length < cap; off2 += sz) {
if ((off2 & 262143) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var val = readViewVal(dv, off2, dt);
if (matchNum(val, 0, false, dt, sc, v1, v2)) {
pushHit(off2, dt, sz, val);
}
}
}
function scanBufferFallback(buf, byteOff, byteLen, kind, bufIdx, labelPrefix, v1, out, cap, extraRef, deadlineMs, stateFlags) {
if (!buf || byteLen < 8 || out.length >= cap || !Number.isInteger(v1) || v1 === 0) return;
if (deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var scanLen = Math.min(byteLen, MAX_SCAN_BYTES);
var memRef = kind === "wasm" ? extraRef : null;
var abRef = kind === "ab" ? extraRef : null;
function pushFb(off, typeStr, len, prevVal, tag, scaleVal) {
out.push({
id: labelPrefix + "+0x" + off.toString(16).toUpperCase() + ":" + typeStr + tag,
kind: kind,
bufIdx: bufIdx,
memRef: memRef,
abRef: abRef,
off: off,
dt: typeStr,
len: len,
prev: prevVal,
scale: scaleVal || 0
});
}
var len4 = scanLen >>> 2;
var i32a = new Int32Array(buf, byteOff, len4);
var f32LoB = f32ToI32Bits(v1 > 0 ? v1 : (v1 - 0.9999));
var f32HiB = f32ToI32Bits(v1 > 0 ? (v1 + 0.9999) : v1);
var fMin = Math.min(f32LoB, f32HiB), fMax = Math.max(f32LoB, f32HiB);
var scaled1000 = (Math.abs(v1) <= 2147483) ? (v1 * 1000) | 0 : null;
var scaled100 = (Math.abs(v1) <= 21474836) ? (v1 * 100) | 0 : null;
var scaled10 = (Math.abs(v1) <= 214748364) ? (v1 * 10) | 0 : null;
var f64LoH = f64ToI32Pair(v1 > 0 ? v1 : (v1 - 0.999999))[1];
var f64HiH = f64ToI32Pair(v1 > 0 ? (v1 + 0.999999) : v1)[1];
var f64MinH = Math.min(f64LoH, f64HiH), f64MaxH = Math.max(f64LoH, f64HiH);
for (var i = 0; i < len4 && out.length < cap; i++) {
if ((i & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var w = i32a[i];
if (w >= fMin && w <= fMax) {
scratchI32[0] = w;
var fv = scratchF32[0];
if (Math.trunc(fv) === v1) pushFb(i << 2, "f32", 4, fv, "~rnd", 0);
} else if (scaled1000 !== null && w === scaled1000) {
pushFb(i << 2, "i32", 4, v1, "~x1000", 1000);
} else if (scaled100 !== null && w === scaled100) {
pushFb(i << 2, "i32", 4, v1, "~x100", 100);
} else if (scaled10 !== null && w === scaled10) {
pushFb(i << 2, "i32", 4, v1, "~x10", 10);
}
if (i + 1 < len4) {
var hwF = i32a[i + 1];
if (hwF >= f64MinH && hwF <= f64MaxH) {
var dvF = i32PairToF64(w, hwF);
if (Number.isFinite(dvF) && Math.trunc(dvF) === v1) pushFb(i << 2, "f64", 8, dvF, "~f64rnd", 0);
}
}
}
if (out.length < cap && v1 >= -2147483648 && v1 <= 2147483647) {
var u8 = new Uint8Array(buf, byteOff, scanLen);
var t0 = v1 & 0xFF, t1 = (v1 >>> 8) & 0xFF, t2 = (v1 >>> 16) & 0xFF, t3 = (v1 >>> 24) & 0xFF;
var limU = scanLen - 4;
for (var o = 0; o <= limU && out.length < cap; o++) {
if ((o & 262143) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
if ((o & 3) === 0) continue; // already checked 4B-aligned
if (u8[o] === t0 && u8[o + 1] === t1 && u8[o + 2] === t2 && u8[o + 3] === t3) {
pushFb(o, "i32", 4, v1, "~unalign", 0);
}
}
}
}
function seedEngineAndFrameworkRoots(win, queue, visited) {
function enqueue(o, p) {
try {
if (o && (typeof o === "object" || typeof o === "function") && !visited.has(o)) {
queue.push({ obj: o, path: p, depth: 1 });
}
} catch (_) {}
}
try {
enqueue(win.unityInstance, "unityInstance");
if (win.unityInstance && win.unityInstance.Module) enqueue(win.unityInstance.Module, "unity.Module");
enqueue(win.gameInstance, "gameInstance");
if (win.gameInstance && win.gameInstance.Module) enqueue(win.gameInstance.Module, "game.Module");
enqueue(win.Module, "Module");
if (win.Module && win.Module.wasmMemory) trackWasmMem(win.Module.wasmMemory);
if (win.wasmMemory) trackWasmMem(win.wasmMemory);
enqueue(win.engine, "engine");
enqueue(win.vm, "vm");
enqueue(win.CrazyGames, "CrazyGames");
enqueue(win.PokiSDK, "PokiSDK");
enqueue(win.__REDUX_STORE__, "__REDUX_STORE__");
enqueue(win.store, "store");
enqueue(win.state, "state");
enqueue(win.UE4, "UE4");
enqueue(win.Godot, "Godot");
enqueue(win.godot, "godot");
if (win.Phaser && Array.isArray(win.Phaser.GAMES)) {
for (var pi = 0; pi < win.Phaser.GAMES.length && pi < 4; pi++) {
enqueue(win.Phaser.GAMES[pi], "Phaser.GAMES[" + pi + "]");
}
}
if (win.pc) {
enqueue(win.pc.app, "pc.app");
try {
if (win.pc.Application && typeof win.pc.Application.getApplication === "function") {
enqueue(win.pc.Application.getApplication(), "pc.Application");
}
} catch (_) {}
}
if (win.cc) {
enqueue(win.cc.game, "cc.game");
enqueue(win.cc.director, "cc.director");
enqueue(win.cc.assetManager, "cc.assetManager");
try {
if (win.cc.director) {
if (typeof win.cc.director.getScene === "function") enqueue(win.cc.director.getScene(), "cc.scene");
if (win.cc.director._scene) enqueue(win.cc.director._scene, "cc._scene");
if (win.cc.director._compScheduler) enqueue(win.cc.director._compScheduler, "cc.compSched");
if (win.cc.director._scheduler) enqueue(win.cc.director._scheduler, "cc.sched");
}
} catch (_) {}
}
if (win.System) enqueue(win.System, "System");
enqueue(win.Laya, "Laya");
enqueue(win.egret, "egret");
enqueue(win.createjs, "createjs");
enqueue(win.gdjs, "gdjs");
enqueue(win.gm, "gm");
enqueue(win.g_pBuiltIn, "g_pBuiltIn");
enqueue(win.ig, "ig");
enqueue(win.me, "me");
enqueue(win.c3_runtimeInterface, "c3_runtime");
enqueue(win.runtime, "runtime");
try { if (typeof win.cr_getC2Runtime === "function") enqueue(win.cr_getC2Runtime(), "c2_runtime"); } catch (_) {}
seedHtml5FrameworkState(win, enqueue);
enqueue(win.THREE, "THREE");
enqueue(win.spine, "spine");
enqueue(win.ig, "ig");
enqueue(win.Crafty, "Crafty");
enqueue(win.me, "me");
try {
var wTopKeys = Object.getOwnPropertyNames(win);
for (var wti = 0; wti < wTopKeys.length; wti++) {
var wtk = wTopKeys[wti];
if (wtk.indexOf("webpackChunk") === 0 || wtk.indexOf("webpackJsonp") === 0 || wtk === "__webpack_require__") {
try { enqueue(win[wtk], wtk); } catch (_) {}
}
}
} catch (_) {}
if (win.BABYLON && win.BABYLON.Engine && Array.isArray(win.BABYLON.Engine.Instances)) {
for (var bi = 0; bi < win.BABYLON.Engine.Instances.length && bi < 4; bi++) {
enqueue(win.BABYLON.Engine.Instances[bi], "BABYLON[" + bi + "]");
}
}
try { if (typeof win.cr_getC2Runtime === "function") enqueue(win.cr_getC2Runtime(), "c2Runtime"); } catch (_) {}
enqueue(win.c3_runtimeInterface, "c3_runtime");
enqueue(win._c3Runtime, "c3Runtime");
enqueue(win.C3, "C3");
enqueue(win.${'$'}gameParty, "${'$'}gameParty");
enqueue(win.${'$'}gameActors, "${'$'}gameActors");
enqueue(win.${'$'}gameVariables, "${'$'}gameVariables");
enqueue(win.${'$'}gamePlayer, "${'$'}gamePlayer");
enqueue(win.${'$'}gameSystem, "${'$'}gameSystem");
enqueue(win.g_pBuiltIn, "g_pBuiltIn");
enqueue(win.g_RunRoom, "g_RunRoom");
enqueue(win.gdjs, "gdjs");
enqueue(win.PIXI, "PIXI");
enqueue(win.game, "game");
enqueue(win.app, "app");
var doc = win.document;
if (!doc || typeof doc.querySelectorAll !== "function") return;
var els = doc.querySelectorAll("canvas,#root,#app,#game,#unity-canvas,[id*='game'],[class*='game']");
var maxEls = Math.min(els.length, 16);
for (var ei = 0; ei < maxEls; ei++) {
var el = els[ei];
if (!el) continue;
var eKeys;
try { eKeys = Object.getOwnPropertyNames(el); } catch (_) { continue; }
for (var ki = 0; ki < eKeys.length; ki++) {
var ek = eKeys[ki];
if (INTERNAL_KEY_RE.test(ek)) continue;
if (ek.indexOf("__react") === 0 || ek.indexOf("__vue") === 0 || ek.indexOf("__svelte") === 0 || ek.indexOf("_") === 0 ||
ek === "game" || ek === "engine" || ek === "scene" || ek === "state" || ek === "store") {
try {
var ev = el[ek];
if (ev && typeof ev === "object" && !visited.has(ev)) {
queue.push({ obj: ev, path: "dom." + ek.slice(0, 18), depth: 1 });
}
} catch (_) {}
}
}
}
} catch (_) {}
}
function registerAndScanFullBuffer(ab, labelHint, dt, sc, v1, v2, s1, aob, out, cap, scannedBufs, deadlineMs, stateFlags) {
if (!ab || typeof ab.byteLength !== "number" || ab.byteLength < 4 || ab.byteLength > MAX_SCAN_BYTES) return;
if (scannedBufs.has(ab)) return;
scannedBufs.add(ab);
trackRawBuf(ab);
var abIdx = abRegistry.length;
var ref = mkRef(ab);
abRegistry.push(ref);
var lbl = labelHint ? ("buf#" + abIdx + "(" + labelHint.slice(-20) + ")") : ("buf#" + abIdx);
scanBuffer(ab, 0, ab.byteLength, "ab", abIdx, lbl, dt, sc, v1, v2, s1, aob, out, cap, ref, deadlineMs, stateFlags);
}
var _PlainObjCtor = ({}).constructor;
var _PlainArrCtor = [].constructor;
function isSkippedBuiltinObject(obj) {
if (!obj) return true;
try {
var c0 = obj.constructor;
if (c0 === _PlainObjCtor || c0 === _PlainArrCtor) return false;
if (typeof Window === "function" && safeInstanceOf(obj, Window)) {
try { void obj.document; } catch (_) { skippedXOriginCount++; return true; }
}
if (safeInstanceOf(obj, typeof Node === "function" ? Node : null)) return true;
if (safeInstanceOf(obj, typeof Event === "function" ? Event : null)) return true;
if (safeInstanceOf(obj, typeof Promise === "function" ? Promise : null)) return true;
if (safeInstanceOf(obj, typeof RegExp === "function" ? RegExp : null)) return true;
if (safeInstanceOf(obj, typeof Error === "function" ? Error : null)) return true;
var ctor = null;
try { ctor = obj.constructor; } catch (_) { skippedXOriginCount++; return true; }
var cname = "";
try { cname = ctor && typeof ctor.name === "string" ? ctor.name : ""; } catch (_) { skippedXOriginCount++; return true; }
if (cname === "CSSStyleDeclaration" || cname === "DOMTokenList" || cname === "NamedNodeMap" ||
cname === "HTMLCollection" || cname === "NodeList" || cname === "Performance" ||
cname === "Navigator" || cname === "Screen" || cname === "History" || cname === "Location" ||
cname === "Window" || cname === "WindowProxy" || cname === "CrossOriginWindow" ||
cname === "WebGLRenderingContext" || cname === "WebGL2RenderingContext" ||
cname === "WebGLProgram" || cname === "WebGLShader" || cname === "WebGLBuffer" ||
cname === "WebGLTexture" || cname === "WebGLFramebuffer" || cname === "AudioContext") {
return true;
}
return false;
} catch (_) {
skippedXOriginCount++;
return true;
}
}
var WRAPPER_PATH_RE = /(?:^|[:.\[\]_\-])(__next_data__|__next|__nuxt|webpackchunk|webpackjson|crazygames|pokisdk|gtag|analytics|adsbygoogle|googlesyndication|prebid|pbjs|onetrust|cookiebot|sentry|datadog|intercom|hotjar|__emotion|chakra|palette|breakpoints|datalayer|fbq|_hjsettings|__react_devtools)(?:${'$'}|[.\[\]_\-\d])/i;
function collectJsAndTypedArrays(dt, sc, v1, v2, s1, aob, out, cap, scannedBufs, deadlineMs, stateFlags) {
var visited = new WeakSet();
var queue = [];
seedEngineAndFrameworkRoots(window, queue, visited);
queue.push({ obj: window, path: "window", depth: 0 });
var deferredWrapperQueue = [];
var maxNodes = 65000;
var nodesVisited = 0;
var qHead = 0;
var taSeen = new WeakSet();
var closureSeeded = false;
taRegistry = [];
while (nodesVisited < maxNodes && out.length < cap) {
if (qHead >= queue.length) {
if (!closureSeeded) {
closureSeeded = true;
var keptC = [];
for (var ci = 0; ci < closureObjRefs.length; ci++) {
var co = closureObjRefs[ci].deref();
if (co) { keptC.push(closureObjRefs[ci]); try { if (!visited.has(co)) queue.push({ obj: co, path: "closure#" + ci, depth: 1 }); } catch (_) {} }
}
closureObjRefs = keptC;
var keptM = [];
for (var cmi = 0; cmi < closureMapRefs.length; cmi++) {
var cm = closureMapRefs[cmi].deref();
if (cm) { keptM.push(closureMapRefs[cmi]); try { if (!visited.has(cm)) queue.push({ obj: cm, path: "cmap#" + cmi, depth: 1 }); } catch (_) {} }
}
closureMapRefs = keptM;
var keptS = [];
for (var csi = 0; csi < closureSetRefs.length; csi++) {
var cs = closureSetRefs[csi].deref();
if (cs) { keptS.push(closureSetRefs[csi]); try { if (!visited.has(cs)) queue.push({ obj: cs, path: "cset#" + csi, depth: 1 }); } catch (_) {} }
}
closureSetRefs = keptS;
} else if (deferredWrapperQueue.length > 0 && out.length < Math.min(cap, 4000)) {
var takeW = Math.min(deferredWrapperQueue.length, 40);
for (var dwi = 0; dwi < takeW; dwi++) queue.push(deferredWrapperQueue.shift());
}
if (qHead >= queue.length) break;
}
if ((nodesVisited & 511) === 0 && deadlineMs && Date.now() >= deadlineMs) {
if (stateFlags) stateFlags.timedOut = true;
break;
}
var cur = queue[qHead++];
var obj = cur.obj;
if (!obj || (typeof obj !== "object" && typeof obj !== "function")) continue;
try {
if (visited.has(obj)) continue;
visited.add(obj);
} catch (_) { skippedXOriginCount++; continue; }
nodesVisited++;
if (typeof WebAssembly === "object" && safeInstanceOf(obj, WebAssembly.Memory)) {
trackWasmMem(obj);
continue;
}
if (safeIsView(obj)) {
try {
if (obj.buffer) {
registerAndScanFullBuffer(obj.buffer, cur.path, dt, sc, v1, v2, s1, aob, out, cap, scannedBufs, deadlineMs, stateFlags);
}
if (!taSeen.has(obj) && obj.byteLength >= 4) {
taSeen.add(obj);
taRegistry.push(mkRef(obj));
}
} catch (_) {}
continue;
}
if ((typeof ArrayBuffer === "function" && safeInstanceOf(obj, ArrayBuffer)) || isSharedBuf(obj)) {
registerAndScanFullBuffer(obj, cur.path, dt, sc, v1, v2, s1, aob, out, cap, scannedBufs, deadlineMs, stateFlags);
continue;
}
if (cur.depth > 0 && isSkippedBuiltinObject(obj)) continue;
if (safeInstanceOf(obj, Map)) {
var mCount = 0;
try {
obj.forEach(function(mv, mk) {
if (mCount >= 800 || out.length >= cap) return;
mCount++;
var keyLabel = String(mk).slice(0, 28);
if (SENSITIVE_KEY_RE.test(keyLabel) || INTERNAL_KEY_RE.test(keyLabel)) return;
if (typeof mv === "number") {
if (dt !== "str" && dt !== "aob" && matchNum(mv, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: "map:" + cur.path + "[" + keyLabel + "]", kind: "map", objRef: mkRef(obj), key: mk, dt: Number.isInteger(mv) ? "i32" : "f64", prev: mv });
}
} else if (mv && typeof mv === "object" && cur.depth < 16 && !visited.has(mv)) {
queue.push({ obj: mv, path: cur.path + "[" + keyLabel + "]", depth: cur.depth + 1 });
}
});
} catch (_) {}
continue;
}
if (safeInstanceOf(obj, Set)) {
var sCount = 0;
try {
obj.forEach(function(sv) {
if (sCount >= 500 || out.length >= cap) return;
sCount++;
if (sv && typeof sv === "object" && cur.depth < 16 && !visited.has(sv)) {
queue.push({ obj: sv, path: cur.path + "{#" + sCount + "}", depth: cur.depth + 1 });
}
});
} catch (_) {}
continue;
}
var isArr = false;
try { isArr = Array.isArray(obj); } catch (_) { isArr = false; }
if (isArr) {
var arrLen = 0;
try { arrLen = obj.length; } catch (_) { continue; }
var numScanCap = Math.min(arrLen, 8192);
var objEnqueued = 0;
for (var ai = 0; ai < numScanCap && out.length < cap; ai++) {
var aval;
try { aval = obj[ai]; } catch (_) { continue; }
if (typeof aval === "number") {
if (dt !== "str" && dt !== "aob" && matchNum(aval, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: "js:" + cur.path + "[" + ai + "]", kind: "js", objRef: mkRef(obj), key: ai, dt: Number.isInteger(aval) ? "i32" : "f64", prev: aval });
}
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_7 = """
} else if (aval && typeof aval === "object" && cur.depth < 14 && objEnqueued < 220) {
try {
if (!visited.has(aval)) {
objEnqueued++;
queue.push({ obj: aval, path: cur.path + "[" + ai + "]", depth: cur.depth + 1 });
}
} catch (_) {}
}
}
continue;
}
var keys;
try {
keys = cur.depth <= 2 ? Object.getOwnPropertyNames(obj) : Object.keys(obj);
} catch (_) {
try { keys = Object.keys(obj); } catch (_2) { skippedXOriginCount++; continue; }
}
var isFastPlainPre = false;
var isFrozenPlain = false;
if (cur.depth > 0) {
try {
isFastPlainPre = (obj.constructor === _PlainObjCtor);
if (isFastPlainPre && Object.isFrozen(obj)) isFrozenPlain = true;
} catch (_) {}
}
if (!isFastPlainPre && cur.depth > 0 && cur.depth <= 4) {
try {
var proto = Object.getPrototypeOf(obj);
var kSet = null;
var hop = 0;
while (proto && proto !== Object.prototype && proto !== Array.prototype && proto !== Function.prototype && hop < 2) {
hop++;
var pKeys = Object.getOwnPropertyNames(proto);
if (pKeys.length > 0 && pKeys.length <= 96) {
if (!kSet) kSet = new _NSet(keys);
for (var pki = 0; pki < pKeys.length; pki++) {
var pk = pKeys[pki];
if (pk === "constructor" || kSet.has(pk) || SKIP_KEYS.has(pk) || INTERNAL_KEY_RE.test(pk)) continue;
var pd = null;
try { pd = Object.getOwnPropertyDescriptor(proto, pk); } catch (_) {}
if (pd && typeof pd.get === "function" && typeof pd.set === "function") {
keys.push(pk);
kSet.add(pk);
}
}
}
proto = Object.getPrototypeOf(proto);
}
} catch (_) {}
}
if (cur.depth > 0 && cur.depth <= 2 && typeof Object.getOwnPropertySymbols === "function") {
try {
var syms = Object.getOwnPropertySymbols(obj);
for (var syi = 0; syi < syms.length && syi < 16 && out.length < cap; syi++) {
var sym = syms[syi];
var sv = undefined;
try { sv = obj[sym]; } catch (_) { continue; }
if (sv && typeof sv === "object" && !visited.has(sv)) {
queue.push({ obj: sv, path: cur.path + "[Sym#" + syi + "]", depth: cur.depth + 1 });
}
}
} catch (_) {}
}
var isFastPlain = isFastPlainPre;
var wantNum = (dt !== "str" && dt !== "aob");
var wantExact = wantNum && (sc === "exact");
var wantStr = (dt === "str" || dt === "auto") && !!s1;
var effDt = dt === "auto" ? "f64" : dt;
var epsN = wantExact ? numEps(effDt) : 0;
var maxKeys = cur.depth === 0 ? keys.length : Math.min(keys.length, 450);
for (var i = 0; i < maxKeys && out.length < cap; i++) {
var k = keys[i];
if (k.length > 2 && k.charCodeAt(0) === 111 && k.charCodeAt(1) === 110 && k.charCodeAt(2) >= 97 && k.charCodeAt(2) <= 122) continue;
if (SKIP_KEYS.has(k)) continue;
var val = undefined;
var isWritable = true;
var needCheckDesc = false;
if (isFastPlain) {
try { val = obj[k]; } catch (_) { continue; }
needCheckDesc = true;
} else {
if (INTERNAL_KEY_RE.test(k) || SENSITIVE_KEY_RE.test(k)) continue;
var desc = null;
try {
desc = Object.getOwnPropertyDescriptor(obj, k);
if (!desc && cur.depth > 0) {
var pCh = findPropertyDescriptorChain(obj, k);
if (pCh && pCh.desc) desc = pCh.desc;
}
} catch (_) { skippedXOriginCount++; continue; }
isWritable = false;
if (desc) {
if ("value" in desc) {
isWritable = desc.writable === true;
val = desc.value;
} else if (cur.depth > 0 && typeof desc.get === "function" && typeof desc.set === "function") {
isWritable = true;
try { val = obj[k]; } catch (_) { continue; }
} else {
continue;
}
} else {
isWritable = true;
try { val = obj[k]; } catch (_) { continue; }
}
}
var tv = typeof val;
if (tv === "number") {
if (!wantNum) continue;
if (wantExact) { if (Math.abs(val - v1) > epsN) continue; }
else if (!matchNum(val, 0, false, effDt, sc, v1, v2)) continue;
if (needCheckDesc) {
if (isFrozenPlain || INTERNAL_KEY_RE.test(k) || SENSITIVE_KEY_RE.test(k)) continue;
try {
var dN = Object.getOwnPropertyDescriptor(obj, k);
if (dN && (("value" in dN && !dN.writable) || (!("value" in dN) && typeof dN.set !== "function"))) continue;
} catch (_) { continue; }
} else if (!isWritable) continue;
out.push({ id: "js:" + (cur.depth === 0 ? k : (cur.path + "." + k)), kind: "js", objRef: mkRef(obj), key: k, dt: Number.isInteger(val) ? "i32" : "f64", prev: val });
} else if (tv === "object" && val !== null) {
if (cur.depth >= 12 || SKIP_SUBTREE_KEYS.has(k)) continue;
if (needCheckDesc) {
if (INTERNAL_KEY_RE.test(k) || SENSITIVE_KEY_RE.test(k)) continue;
try {
var dObj = Object.getOwnPropertyDescriptor(obj, k);
if (dObj && !("value" in dObj) && typeof dObj.set !== "function") continue;
} catch (_) { continue; }
}
try {
if (!visited.has(val)) {
if (cur.depth === 0 && WRAPPER_PATH_RE.test(k)) {
if (deferredWrapperQueue.length < 64) deferredWrapperQueue.push({ obj: val, path: k, depth: 1 });
} else if (cur.depth > 0 && isSkippedBuiltinObject(val)) {
continue;
} else {
queue.push({ obj: val, path: cur.depth === 0 ? k : (cur.path + "." + k), depth: cur.depth + 1 });
}
}
} catch (_) {}
} else if (tv === "string") {
if (!wantStr || val.length > 256 || val.indexOf(s1) === -1) continue;
if (needCheckDesc) {
if (INTERNAL_KEY_RE.test(k) || SENSITIVE_KEY_RE.test(k)) continue;
try {
var dS = Object.getOwnPropertyDescriptor(obj, k);
if (dS && (("value" in dS && !dS.writable) || (!("value" in dS) && typeof dS.set !== "function"))) continue;
} catch (_) { continue; }
} else if (!isWritable) continue;
out.push({ id: "js:" + (cur.depth === 0 ? k : (cur.path + "." + k)), kind: "js", objRef: mkRef(obj), key: k, dt: "str", prev: val });
} else if (tv === "bigint") {
if (!wantNum) continue;
var bNum = Number(val);
if (!Number.isFinite(bNum) || !matchNum(bNum, 0, false, "i64", sc, v1, v2)) continue;
if (needCheckDesc) {
if (INTERNAL_KEY_RE.test(k) || SENSITIVE_KEY_RE.test(k)) continue;
try {
var dB = Object.getOwnPropertyDescriptor(obj, k);
if (dB && (("value" in dB && !dB.writable) || (!("value" in dB) && typeof dB.set !== "function"))) continue;
} catch (_) { continue; }
} else if (!isWritable) continue;
out.push({ id: "js:" + (cur.depth === 0 ? k : (cur.path + "." + k)), kind: "js", objRef: mkRef(obj), key: k, dt: "i64", prev: bNum });
} else if (tv === "function" && cur.depth <= 1) {
if (SKIP_SUBTREE_KEYS.has(k) || INTERNAL_KEY_RE.test(k)) continue;
try {
var fnStr = origToStr.call(val);
if (fnStr && fnStr.indexOf("[native code]") !== -1) continue;
if (!visited.has(val)) {
if (cur.depth === 0 && WRAPPER_PATH_RE.test(k)) {
if (deferredWrapperQueue.length < 64) deferredWrapperQueue.push({ obj: val, path: k, depth: 1 });
} else {
queue.push({ obj: val, path: cur.depth === 0 ? k : (cur.path + "." + k), depth: cur.depth + 1 });
}
}
} catch (_) {}
}
}
}
}
function scanStorage(dt, sc, v1, v2, s1, out, cap) {
var stores = [];
try { if (window.localStorage) stores.push(["ls", window.localStorage]); } catch (_) {}
try { if (window.sessionStorage) stores.push(["ss", window.sessionStorage]); } catch (_) {}
for (var si = 0; si < stores.length; si++) {
var tag = stores[si][0], st = stores[si][1];
try {
for (var i = 0; i < st.length && out.length < cap; i++) {
var k = st.key(i);
if (!k || SENSITIVE_KEY_RE.test(k) || INTERNAL_KEY_RE.test(k)) continue;
var raw = st.getItem(k);
if (raw === null || raw.length > 65536) continue;
var trimmed = raw.trim();
if ((trimmed[0] === "{" || trimmed[0] === "[") && dt !== "aob") {
try {
var jroot = origJsonParse(trimmed);
if (jroot && typeof jroot === "object") {
var jq = [{ node: jroot, jp: [] }];
var jv = 0;
while (jq.length > 0 && jv < 800 && out.length < cap) {
var jc = jq.shift(); jv++;
var jn = jc.node;
var jks = Array.isArray(jn) ? null : Object.keys(jn);
var jlen = Array.isArray(jn) ? Math.min(jn.length, 200) : Math.min(jks.length, 200);
for (var ji = 0; ji < jlen && out.length < cap; ji++) {
var jk = Array.isArray(jn) ? ji : jks[ji];
if (typeof jk === "string" && (SENSITIVE_KEY_RE.test(jk) || INTERNAL_KEY_RE.test(jk))) continue;
var jval = jn[jk];
var nextJp = jc.jp.concat([jk]);
if (typeof jval === "number") {
if (dt !== "str" && matchNum(jval, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({
id: tag + ":" + k + "${'$'}." + nextJp.join("."),
kind: tag + "json",
key: k,
jpath: nextJp,
dt: Number.isInteger(jval) ? "i32" : "f64",
prev: jval
});
}
} else if (typeof jval === "string" && (dt === "str" || dt === "auto") && s1 && jval.indexOf(s1) !== -1 && jval.length <= 256) {
out.push({
id: tag + ":" + k + "${'$'}." + nextJp.join("."),
kind: tag + "json",
key: k,
jpath: nextJp,
dt: "str",
prev: jval
});
} else if (jval && typeof jval === "object" && nextJp.length < 6) {
jq.push({ node: jval, jp: nextJp });
}
}
}
continue;
}
} catch (_) {}
}
if (trimmed.length >= 12 && trimmed.length <= 65536 && dt !== "aob" && trimmed[0] !== "{" && trimmed[0] !== "[") {
if ((trimmed.indexOf("%7B") === 0 || trimmed.indexOf("%7b") === 0 || trimmed.indexOf("%5B") === 0 || trimmed.indexOf("%5b") === 0)) {
var uriObj = decodeUriJsonSafe(trimmed);
if (uriObj && typeof uriObj === "object") {
scanJsonTreeForHits(uriObj, tag + "uri", tag + ":uri:" + k, k, dt, sc, v1, v2, s1, out, cap);
continue;
}
}
if (/^[A-Za-z0-9+/=_-]+${'$'}/.test(trimmed)) {
var b64Dec = decodeB64JsonSafe(trimmed);
if (b64Dec && b64Dec.obj && typeof b64Dec.obj === "object") {
scanJsonTreeForHits(b64Dec.obj, tag + "b64", tag + ":b64:" + k, k, dt, sc, v1, v2, s1, out, cap);
continue;
}
}
}
if (raw.length > 256) continue;
if (dt === "str") {
if (s1 && raw.indexOf(s1) !== -1) out.push({ id: tag + ":" + k, kind: tag, key: k, dt: "str", prev: raw });
} else if (dt !== "aob") {
var num = Number(cleanNumStr(raw));
if (trimmed !== "" && Number.isFinite(num) && matchNum(num, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: tag + ":" + k, kind: tag, key: k, dt: "f64", prev: num });
} else if (dt === "auto" && s1 && raw.indexOf(s1) !== -1) {
out.push({ id: tag + ":" + k, kind: tag, key: k, dt: "str", prev: raw });
}
}
}
} catch (_) {}
}
scanIdbCacheForHits(dt, sc, v1, v2, s1, out, cap);
}
function scanDomUiState(dt, sc, v1, v2, s1, out, cap) {
try {
var doc = window.document;
if (!doc || typeof doc.querySelectorAll !== "function" || out.length >= cap) return;
var seenEl = new WeakSet();
var inputs = doc.querySelectorAll("input,textarea,select,[contenteditable='true'],[contenteditable='']");
for (var ii = 0; ii < inputs.length && ii < 120 && out.length < cap; ii++) {
var inp = inputs[ii];
if (!inp || seenEl.has(inp)) continue;
seenEl.add(inp);
var tp = (inp.type || "").toLowerCase();
if (tp === "password" || tp === "hidden" && !/coin|gold|score|hp|gem|money|cash|lvl|level/i.test(inp.id + " " + inp.name)) continue;
var isCE = inp.isContentEditable && inp.tagName !== "INPUT" && inp.tagName !== "TEXTAREA";
var rawV = isCE ? String(inp.textContent || "") : String(inp.value !== undefined ? inp.value : "");
var tagLbl = inp.id ? ("#" + inp.id) : (inp.name ? ("[name=" + inp.name + "]") : (inp.tagName.toLowerCase() + "#" + ii));
if (dt === "str") {
if (s1 && rawV.indexOf(s1) !== -1 && rawV.length <= 256) {
out.push({ id: "dom:" + tagLbl + (isCE ? ".text" : ".value"), kind: "dom", elRef: mkRef(inp), domProp: isCE ? "textContent" : "value", domAttr: "", dt: "str", prev: rawV, uiInteractive: true });
}
} else if (dt !== "aob") {
var cStr = cleanNumStr(rawV);
var nV = Number(cStr);
if (cStr.trim() !== "" && Number.isFinite(nV) && matchNum(nV, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: "dom:" + tagLbl + (isCE ? ".text" : ".value"), kind: "dom", elRef: mkRef(inp), domProp: isCE ? "textContent" : "value", domAttr: "", dt: Number.isInteger(nV) ? "i32" : "f64", prev: nV, uiInteractive: true });
}
}
}
function isChromeDomEl(el) {
try { return !!(el && el.closest && el.closest("nav,header,footer,[role='banner'],[role='navigation'],[class*='cookie'],[id*='cookie'],[class*='ad-']")); } catch (_) { return false; }
}
var allLeafCand = doc.querySelectorAll("span,div,p,b,strong,td,th,button,label,h1,h2,h3,h4,output,var,data,em,small,li");
var dataScanned = 0;
var leafScanned = 0;
for (var li = 0; li < allLeafCand.length && li < 900 && out.length < cap; li++) {
var elL = allLeafCand[li];
if (!elL || seenEl.has(elL)) continue;
var inChrome = isChromeDomEl(elL);
if (elL.attributes && elL.attributes.length > 0 && dataScanned < 250) {
for (var ai = 0; ai < elL.attributes.length && out.length < cap; ai++) {
var attr = elL.attributes[ai];
if (!attr || attr.name.indexOf("data-") !== 0) continue;
if (/^data-(testid|react|next|v-|radix|headless|slot|state|sentry|ga|gtm|ad)/i.test(attr.name)) continue;
dataScanned++;
var av = String(attr.value || "");
var dTag = elL.id ? ("#" + elL.id) : (elL.tagName.toLowerCase() + "#d" + li);
if (dt === "str") {
if (s1 && av.indexOf(s1) !== -1 && av.length <= 256) {
out.push({ id: "dom:" + dTag + "[" + attr.name + "]", kind: "dom", elRef: mkRef(elL), domProp: "", domAttr: attr.name, dt: "str", prev: av, uiInteractive: true, isWrapperDom: inChrome });
}
} else if (dt !== "aob") {
var ac = cleanNumStr(av);
var an = Number(ac);
if (ac.trim() !== "" && Number.isFinite(an) && matchNum(an, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: "dom:" + dTag + "[" + attr.name + "]", kind: "dom", elRef: mkRef(elL), domProp: "", domAttr: attr.name, dt: Number.isInteger(an) ? "i32" : "f64", prev: an, uiInteractive: true, isWrapperDom: inChrome });
}
}
}
}
if (dt === "aob" || leafScanned >= 600) continue;
if (elL.children && elL.children.length > 0) continue;
seenEl.add(elL);
leafScanned++;
var txtH = String(elL.textContent || "").trim();
if (!txtH || txtH.length > 64) continue;
var clsStr = (typeof elL.className === "string" ? elL.className : "").trim().split(/\s+/)[0] || "";
var hTag = elL.id ? ("#" + elL.id) : (clsStr ? ("." + clsStr.slice(0, 20) + "#" + li) : (elL.tagName.toLowerCase() + "#" + li));
if (dt === "str") {
if (s1 && txtH.indexOf(s1) !== -1) {
out.push({ id: "dom:" + hTag + ".text", kind: "dom", elRef: mkRef(elL), domProp: "textContent", domAttr: "", dt: "str", prev: txtH, uiInteractive: false, isWrapperDom: inChrome });
}
} else {
var pNums = parseDisplayNumbers(txtH);
for (var pni = 0; pni < pNums.length && out.length < cap; pni++) {
var hn = pNums[pni];
if (matchNum(hn, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: "dom:" + hTag + ".text", kind: "dom", elRef: mkRef(elL), domProp: "textContent", domAttr: "", dt: Number.isInteger(hn) ? "i32" : "f64", prev: hn, uiInteractive: false, isWrapperDom: inChrome });
break;
}
}
}
}
scanHtml5ExtendedDom(doc, seenEl, dt, sc, v1, v2, s1, out, cap);
scanCanvasHudEntries(dt, sc, v1, v2, s1, out, cap);
} catch (_) {}
}
function captureUnknownSnapshots(dt, deadlineMs, stateFlags) {
var snaps = [];
var usedBytes = 0;
var seen = new WeakSet();
var mems = liveWasmEntries();
for (var i = 0; i < mems.length; i++) {
if (deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; break; }
var mb = mems[i].mem.buffer;
if (!mb || seen.has(mb)) continue;
seen.add(mb);
var takeLen = Math.min(mb.byteLength, MAX_UNKNOWN_SNAP_BYTES - usedBytes);
if (takeLen < 4) continue;
takeLen = takeLen & ~3;
try {
var copy = new Uint8Array(mb, 0, takeLen).slice();
usedBytes += takeLen;
snaps.push({
kind: "wasm",
bufIdx: mems[i].id,
labelPrefix: "wasm#" + mems[i].id,
memRef: mems[i].ref,
abRef: null,
snapBuf: copy.buffer,
len: takeLen,
dt: dt
});
} catch (_) {}
}
var rawBufs = liveRawBuffers(seen);
for (var bi = 0; bi < rawBufs.length && usedBytes < MAX_UNKNOWN_SNAP_BYTES; bi++) {
if (deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; break; }
var ab = rawBufs[bi];
if (!ab || seen.has(ab) || ab.byteLength < 16) continue;
seen.add(ab);
var blen = Math.min(ab.byteLength, MAX_UNKNOWN_SNAP_BYTES - usedBytes) & ~3;
if (blen < 4) continue;
try {
var ref = mkRef(ab);
var abIdx = abRegistry.length;
abRegistry.push(ref);
var bcopy = new Uint8Array(ab, 0, blen).slice();
usedBytes += blen;
snaps.push({
kind: "ab",
bufIdx: abIdx,
labelPrefix: "buf#" + abIdx,
memRef: null,
abRef: ref,
snapBuf: bcopy.buffer,
len: blen,
dt: dt
});
} catch (_) {}
}
return { snaps: snaps, totalSlots: usedBytes >>> 2, snapBytes: usedBytes };
}
function matchGroupTermBuf(dv, byteLen, off, term) {
if (term.dt !== "auto") {
var sz = term.dt === "i8" ? 1 : (term.dt === "i16" ? 2 : ((term.dt === "i32" || term.dt === "u32" || term.dt === "f32") ? 4 : 8));
if (off + sz > byteLen) return null;
var v = readViewVal(dv, off, term.dt);
if (matchNum(v, 0, false, term.dt, "exact", term.val, 0)) return { dt: term.dt, val: v, len: sz };
return null;
}
if (off + 4 <= byteLen) {
var iv = dv.getInt32(off, true);
if (term.isInt && term.val >= -2147483648 && term.val <= 2147483647 && iv === (term.val | 0)) return { dt: "i32", val: iv, len: 4 };
if (term.isInt && term.val > 2147483647 && term.val <= 4294967295 && dv.getUint32(off, true) === (term.val >>> 0)) return { dt: "u32", val: term.val >>> 0, len: 4 };
var fv = dv.getFloat32(off, true);
if (Number.isFinite(fv) && (term.val === 0 || Math.abs(fv) >= 1e-6) && Math.abs(fv - term.val) <= 0.01) return { dt: "f32", val: fv, len: 4 };
}
if (off + 8 <= byteLen) {
var dv64 = dv.getFloat64(off, true);
if (Number.isFinite(dv64) && (term.val === 0 || Math.abs(dv64) >= 1e-6) && Math.abs(dv64 - term.val) <= 0.001) return { dt: "f64", val: dv64, len: 8 };
}
return null;
}
function scanBufferGroup(buf, byteOff, byteLen, kind, bufIdx, labelPrefix, gq, out, cap, extraRef, deadlineMs, stateFlags) {
if (!buf || byteLen < 4 || !gq || out.length >= cap) return;
var scanLen = Math.min(byteLen, MAX_SCAN_BYTES);
var dv = new DataView(buf, byteOff, scanLen);
var memRef = kind === "wasm" ? extraRef : null;
var abRef = kind === "ab" ? extraRef : null;
var t0 = gq.terms[0];
var step0 = t0.dt === "i8" ? 1 : (t0.dt === "i16" ? 2 : 4);
var last0 = scanLen - Math.min(4, scanLen);
for (var off0 = 0; off0 <= last0 && out.length < cap; off0 += step0) {
if ((off0 & 262143) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var m0 = matchGroupTermBuf(dv, scanLen, off0, t0);
if (!m0) continue;
var found = [{ off: off0, dt: m0.dt, val: m0.val, len: m0.len }];
var used = [off0];
var prevOff = off0;
var allOk = true;
for (var ti = 1; ti < gq.terms.length; ti++) {
var tk = gq.terms[ti];
var stepk = tk.dt === "i8" ? 1 : (tk.dt === "i16" ? 2 : 4);
var winLo = gq.ordered ? (prevOff + 1) : Math.max(0, off0 - gq.rangeBytes);
var winHi = Math.min(scanLen, off0 + gq.rangeBytes + 1);
var aLo = Math.ceil(winLo / stepk) * stepk;
var matchedK = false;
for (var okOff = aLo; okOff < winHi; okOff += stepk) {
if (used.indexOf(okOff) !== -1) continue;
var mk = matchGroupTermBuf(dv, scanLen, okOff, tk);
if (mk) {
found.push({ off: okOff, dt: mk.dt, val: mk.val, len: mk.len });
used.push(okOff);
prevOff = okOff;
matchedK = true;
break;
}
}
if (!matchedK) { allOk = false; break; }
}
if (allOk) {
for (var fi = 0; fi < found.length && out.length < cap; fi++) {
var fh = found[fi];
out.push({
id: labelPrefix + "+0x" + fh.off.toString(16).toUpperCase() + ":" + fh.dt,
kind: kind, bufIdx: bufIdx, memRef: memRef, abRef: abRef,
off: fh.off, dt: fh.dt, len: fh.len, prev: fh.val, scale: 0
});
}
}
}
}
function scanBufferXor(buf, byteOff, byteLen, kind, bufIdx, labelPrefix, targetI32, hasExplicitKey, explicitKey, out, cap, extraRef, deadlineMs, stateFlags) {
if (!buf || byteLen < 4 || out.length >= cap) return;
var scanLen = Math.min(byteLen, MAX_SCAN_BYTES) & ~3;
if (scanLen < 4) return;
var u32 = new Uint32Array(buf, byteOff, scanLen >>> 2);
var memRef = kind === "wasm" ? extraRef : null;
var abRef = kind === "ab" ? extraRef : null;
var tU = targetI32 >>> 0;
if (hasExplicitKey) {
var enc = (tU ^ (explicitKey >>> 0)) >>> 0;
for (var i = 0; i < u32.length && out.length < cap; i++) {
if ((i & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
if (u32[i] === enc) {
var off = i << 2;
out.push({
id: labelPrefix + "+0x" + off.toString(16).toUpperCase() + ":i32^0x" + (explicitKey >>> 0).toString(16).toUpperCase(),
kind: kind, bufIdx: bufIdx, memRef: memRef, abRef: abRef,
off: off, dt: "i32", len: 4, prev: targetI32 | 0, scale: 0,
xorMode: 1, xorKey: explicitKey >>> 0, xorKeyOff: -1
});
}
}
return;
}
var deltas = [-1, 1, -2, 2, -3, 3, -4, 4];
for (var j = 0; j < u32.length && out.length < cap; j++) {
if ((j & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var w = u32[j];
if (w === 0 || w === 0xFFFFFFFF || w === tU) continue;
var needK = (w ^ tU) >>> 0;
if (needK === 0 || needK === 0xFFFFFFFF || needK === w) continue;
for (var di = 0; di < deltas.length; di++) {
var nj = j + deltas[di];
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_8 = """
if (nj < 0 || nj >= u32.length) continue;
if (u32[nj] === needK) {
var off2 = j << 2;
var koff = nj << 2;
out.push({
id: labelPrefix + "+0x" + off2.toString(16).toUpperCase() + ":i32^@0x" + koff.toString(16).toUpperCase(),
kind: kind, bufIdx: bufIdx, memRef: memRef, abRef: abRef,
off: off2, dt: "i32", len: 4, prev: targetI32 | 0, scale: 0,
xorMode: 2, xorKey: needK, xorKeyOff: koff
});
break;
}
}
}
}
function scanJsSpecial(mode, gq, targetI32, hasExplicitKey, explicitKey, out, cap, scannedBufs, deadlineMs, stateFlags) {
var visited = new WeakSet();
var queue = [{ obj: window, path: "window", depth: 0 }];
seedEngineAndFrameworkRoots(window, queue, visited);
var qHead = 0, nodesVisited = 0, maxNodes = 25000;
var closureSeeded = false;
while (nodesVisited < maxNodes && out.length < cap) {
if (qHead >= queue.length) {
if (closureSeeded) break;
closureSeeded = true;
for (var ci = 0; ci < closureObjRefs.length; ci++) {
var co = closureObjRefs[ci].deref();
if (co) { try { if (!visited.has(co)) queue.push({ obj: co, path: "closure#" + ci, depth: 1 }); } catch (_) {} }
}
if (qHead >= queue.length) break;
}
if ((nodesVisited & 511) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; break; }
var cur = queue[qHead++];
var obj = cur.obj;
if (!obj || (typeof obj !== "object" && typeof obj !== "function")) continue;
try { if (visited.has(obj)) continue; visited.add(obj); } catch (_) { continue; }
nodesVisited++;
if (typeof WebAssembly === "object" && safeInstanceOf(obj, WebAssembly.Memory)) { trackWasmMem(obj); continue; }
if (safeIsView(obj)) {
try {
if (obj.buffer && !scannedBufs.has(obj.buffer)) {
scannedBufs.add(obj.buffer);
trackRawBuf(obj.buffer);
var abIdx = abRegistry.length; var ref = mkRef(obj.buffer); abRegistry.push(ref);
var lbl = "buf#" + abIdx + "(" + cur.path.slice(-20) + ")";
if (mode === "group") scanBufferGroup(obj.buffer, 0, obj.buffer.byteLength, "ab", abIdx, lbl, gq, out, cap, ref, deadlineMs, stateFlags);
else scanBufferXor(obj.buffer, 0, obj.buffer.byteLength, "ab", abIdx, lbl, targetI32, hasExplicitKey, explicitKey, out, cap, ref, deadlineMs, stateFlags);
}
} catch (_) {}
continue;
}
if ((typeof ArrayBuffer === "function" && safeInstanceOf(obj, ArrayBuffer)) || isSharedBuf(obj)) {
if (!scannedBufs.has(obj)) {
scannedBufs.add(obj);
trackRawBuf(obj);
var abIdx2 = abRegistry.length; var ref2 = mkRef(obj); abRegistry.push(ref2);
var lbl2 = "buf#" + abIdx2 + "(" + cur.path.slice(-20) + ")";
if (mode === "group") scanBufferGroup(obj, 0, obj.byteLength, "ab", abIdx2, lbl2, gq, out, cap, ref2, deadlineMs, stateFlags);
else scanBufferXor(obj, 0, obj.byteLength, "ab", abIdx2, lbl2, targetI32, hasExplicitKey, explicitKey, out, cap, ref2, deadlineMs, stateFlags);
}
continue;
}
if (cur.depth > 0 && isSkippedBuiltinObject(obj)) continue;
var keys;
try { keys = cur.depth <= 2 ? Object.getOwnPropertyNames(obj) : Object.keys(obj); } catch (_) { continue; }
var numProps = [];
var maxK = cur.depth === 0 ? keys.length : Math.min(keys.length, 300);
for (var ki = 0; ki < maxK; ki++) {
var k = keys[ki];
if (SKIP_KEYS.has(k) || INTERNAL_KEY_RE.test(k) || SENSITIVE_KEY_RE.test(k)) continue;
var val;
try {
var d = Object.getOwnPropertyDescriptor(obj, k);
if (d && "value" in d) { if (d.writable !== true) continue; val = d.value; }
else if (cur.depth > 0 && d && typeof d.get === "function" && typeof d.set === "function") val = obj[k];
else continue;
} catch (_) { continue; }
if (typeof val === "number" && Number.isFinite(val)) {
numProps.push({ k: k, v: val });
} else if (val && (typeof val === "object" || typeof val === "function") && cur.depth < 10) {
if (SKIP_SUBTREE_KEYS.has(k)) continue;
if (typeof val === "function" && cur.depth > 1) continue;
try { if (!visited.has(val)) queue.push({ obj: val, path: cur.depth === 0 ? k : (cur.path + "." + k), depth: cur.depth + 1 }); } catch (_) {}
}
}
if (cur.depth > 0 && numProps.length >= 2) {
if (mode === "group" && gq) {
var matchedEntries = [];
var usedIdx = [];
var okAll = true;
for (var ti = 0; ti < gq.terms.length; ti++) {
var tm = gq.terms[ti];
var foundIdx = -1;
for (var pi = 0; pi < numProps.length; pi++) {
if (usedIdx.indexOf(pi) !== -1) continue;
var epsG = tm.dt === "f32" ? 0.01 : (tm.dt === "f64" || tm.dt === "auto" ? 0.001 : 0);
if (Math.abs(numProps[pi].v - tm.val) <= epsG) { foundIdx = pi; break; }
}
if (foundIdx === -1) { okAll = false; break; }
usedIdx.push(foundIdx);
matchedEntries.push(numProps[foundIdx]);
}
if (okAll) {
for (var mi = 0; mi < matchedEntries.length && out.length < cap; mi++) {
var me = matchedEntries[mi];
out.push({ id: "js:" + cur.path + "." + me.k, kind: "js", objRef: mkRef(obj), key: me.k, dt: Number.isInteger(me.v) ? "i32" : "f64", prev: me.v });
}
}
} else if (mode === "xor") {
var tI = targetI32 | 0;
if (hasExplicitKey) {
var encJ = (tI ^ (explicitKey | 0)) | 0;
for (var xi = 0; xi < numProps.length && out.length < cap; xi++) {
if (Number.isInteger(numProps[xi].v) && (numProps[xi].v | 0) === encJ) {
out.push({ id: "js:" + cur.path + "." + numProps[xi].k + "^0x" + (explicitKey >>> 0).toString(16).toUpperCase(), kind: "js", objRef: mkRef(obj), key: numProps[xi].k, dt: "i32", prev: tI, xorMode: 1, xorKey: explicitKey >>> 0 });
}
}
} else if (numProps.length <= 16) {
for (var a = 0; a < numProps.length && out.length < cap; a++) {
if (!Number.isInteger(numProps[a].v)) continue;
var va = numProps[a].v | 0;
if (va === 0 || va === -1 || va === tI) continue;
var wantK = (va ^ tI) | 0;
if (wantK === 0 || wantK === -1 || wantK === va) continue;
for (var b = 0; b < numProps.length; b++) {
if (a === b || !Number.isInteger(numProps[b].v)) continue;
if ((numProps[b].v | 0) === wantK) {
out.push({
id: "js:" + cur.path + "." + numProps[a].k + "^" + numProps[b].k,
kind: "js", objRef: mkRef(obj), key: numProps[a].k, dt: "i32", prev: tI,
xorMode: 3, xorKey: wantK >>> 0, xorKeyProp: numProps[b].k
});
break;
}
}
}
}
}
}
}
}
function diffUnknownSnapshots(snapObj, sc, v1, v2, out, cap, deadlineMs, stateFlags) {
if (!snapObj || !snapObj.snaps) return;
var skipEqual = (sc === "changed" || sc === "increased" || sc === "decreased" ||
(sc === "increased_by" && v1 > 0) || (sc === "decreased_by" && v1 > 0));
for (var si = 0; si < snapObj.snaps.length && out.length < cap; si++) {
var s = snapObj.snaps[si];
var liveBuf = null;
if (s.kind === "wasm") {
var m = s.memRef ? s.memRef.deref() : null;
if (m && m.buffer) liveBuf = m.buffer;
} else {
var a = s.abRef ? s.abRef.deref() : null;
if (a && a.byteLength > 0) liveBuf = a;
}
if (!liveBuf) continue;
var dt = s.dt || "auto";
var sz = dt === "i8" ? 1 : (dt === "i16" ? 2 : ((dt === "i64" || dt === "f64") ? 8 : 4));
var cmpLen = Math.min(s.len, liveBuf.byteLength);
cmpLen = cmpLen - (cmpLen % sz);
if (cmpLen < sz) continue;
if (dt === "i8" || dt === "i16" || dt === "u32" || dt === "i64" || dt === "f64") {
var oldDv = new DataView(s.snapBuf, 0, cmpLen);
var newDv = new DataView(liveBuf, 0, cmpLen);
for (var off = 0; off + sz <= cmpLen && out.length < cap; off += sz) {
if ((off & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var ov = readViewVal(oldDv, off, dt);
var nv = readViewVal(newDv, off, dt);
if (skipEqual && ov === nv) continue;
if (matchNum(nv, ov, true, dt, sc, v1, v2)) {
out.push({ id: s.labelPrefix + "+0x" + off.toString(16).toUpperCase() + ":" + dt, kind: s.kind, bufIdx: s.bufIdx, memRef: s.memRef, abRef: s.abRef, off: off, dt: dt, len: sz, prev: nv });
}
}
continue;
}
var len4 = cmpLen >>> 2;
var oldI32 = new Int32Array(s.snapBuf, 0, len4);
var newI32 = new Int32Array(liveBuf, 0, len4);
var oldF32 = new Float32Array(s.snapBuf, 0, len4);
var newF32 = new Float32Array(liveBuf, 0, len4);
for (var idx = 0; idx < len4 && out.length < cap; idx++) {
if ((idx & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var oi = oldI32[idx], ni = newI32[idx];
if (skipEqual && oi === ni) continue;
if (dt === "f32") {
var ofv = oldF32[idx], nfv = newF32[idx];
if (matchNum(nfv, ofv, true, "f32", sc, v1, v2)) {
out.push({ id: s.labelPrefix + "+0x" + (idx << 2).toString(16).toUpperCase() + ":f32", kind: s.kind, bufIdx: s.bufIdx, memRef: s.memRef, abRef: s.abRef, off: idx << 2, dt: "f32", len: 4, prev: nfv });
}
continue;
}
if (dt === "i32") {
if (matchNum(ni, oi, true, "i32", sc, v1, v2)) {
out.push({ id: s.labelPrefix + "+0x" + (idx << 2).toString(16).toUpperCase() + ":i32", kind: s.kind, bufIdx: s.bufIdx, memRef: s.memRef, abRef: s.abRef, off: idx << 2, dt: "i32", len: 4, prev: ni });
}
continue;
}
var ofa = oldF32[idx], nfa = newF32[idx];
var looksFloat = Number.isFinite(ofa) && Number.isFinite(nfa) &&
((Math.abs(ofa) >= 0.001 && Math.abs(ofa) <= 1e8) || (Math.abs(nfa) >= 0.001 && Math.abs(nfa) <= 1e8)) &&
(Math.abs(oi) > 100000000 || Math.abs(ni) > 100000000);
if (looksFloat) {
if (matchNum(nfa, ofa, true, "f32", sc, v1, v2)) {
out.push({ id: s.labelPrefix + "+0x" + (idx << 2).toString(16).toUpperCase() + ":f32", kind: s.kind, bufIdx: s.bufIdx, memRef: s.memRef, abRef: s.abRef, off: idx << 2, dt: "f32", len: 4, prev: nfa });
}
} else if (matchNum(ni, oi, true, "i32", sc, v1, v2)) {
out.push({ id: s.labelPrefix + "+0x" + (idx << 2).toString(16).toUpperCase() + ":i32", kind: s.kind, bufIdx: s.bufIdx, memRef: s.memRef, abRef: s.abRef, off: idx << 2, dt: "i32", len: 4, prev: ni });
}
}
}
}
function qualifyId(rawId) {
return IS_TOP ? rawId : ("@" + FRAME_ID + "|" + rawId);
}
function stripOwnFramePrefix(id) {
if (!id || typeof id !== "string") return id;
var pref = "@" + FRAME_ID + "|";
if (id.indexOf(pref) === 0) return id.slice(pref.length);
return id;
}
function isForThisFrame(fullId) {
if (typeof fullId !== "string") return false;
if (fullId.charAt(0) === "@") {
return fullId.indexOf("@" + FRAME_ID + "|") === 0;
}
return IS_TOP;
}
function pushUndoState() {
if (!hits.length && !unknownSnaps) return;
if (undoStack.length >= MAX_UNDO_DEPTH) undoStack.shift();
undoStack.push({ hits: hits.slice(), unknownSnaps: unknownSnaps, lastType: lastType });
}
var UI_PATH_RE = /(?:^|[.\[\]_\-])(node|parent|children|label|string|richtext|bitmaptext|textcontent|innertext|innerhtml|font|color|rgba|alpha|opacity|style|css|matrix|quat|rect|bounds|anchor|width|height|scalex|scaley|scalez|rotation|angle|vertex|uv|canvas|hud|tooltip|sprite|mesh|material|camera|light|shadow|view|render|display|caption|title|text)(?:${'$'}|[.\[\]_\-\d])/i;
var GAME_KEY_RE = /(?:^|[.\[\]_\-])(coin|coins|gold|gem|gems|hp|health|maxhp|life|lives|move|moves|step|steps|score|points|ammo|mana|mp|energy|stamina|star|stars|target|targets|goal|goals|count|level|stage|wave|dmg|damage|atk|attack|def|defense|speed|xp|exp|money|cash|credit|credits|diamond|diamonds|token|tokens|time|timer|cd|cooldown|shield|armor|fuel|power|qty|amount|remain|remaining|left|turn|turns|bomb|booster|hint|hints|heart|hearts|key|keys|item|items|inv|inventory|bag|wallet|bank|balance|ruby|rubies|crystal|crystals|trophy|rank|combo|streak|multiplier|progress)(?:${'$'}|[.\[\]_\-\d])/i;
function classifyHitAuthority(h) {
if (!h) return { role: "game", score: 50 };
var inChildFrame = (FRAME_ID && FRAME_ID !== "f0");
var fBoost = inChildFrame ? 4 : 0;
if (h.kind === "wasm") return { role: "wasm", score: 100 };
if (h.kind === "ab" || h.kind === "ta") return { role: "buf", score: 94 };
if (h.kind === "canvas2d") return { role: "canvas_hud", score: 74 + fBoost };
if (h.kind === "worker_msg") return { role: "worker", score: 66 + fBoost };
if (h.kind === "ls" || h.kind === "ss" || h.kind === "lsjson" || h.kind === "ssjson" || h.kind === "lsb64" || h.kind === "ssb64" || h.kind === "lsuri" || h.kind === "ssuri" || h.kind === "idb") {
if (WRAPPER_PATH_RE.test(String(h.id || ""))) return { role: "wrapper", score: 14 };
return { role: "store", score: Math.min(96, (GAME_KEY_RE.test(h.id) ? 90 : 82) + fBoost) };
}
if (h.kind === "dom") {
if (h.isWrapperDom) return { role: "wrapper", score: 12 };
if (h.uiInteractive) return { role: "ui_state", score: Math.min(92, (GAME_KEY_RE.test(h.id) ? 84 : 76) + fBoost) };
return { role: "ui", score: GAME_KEY_RE.test(h.id) ? (44 + fBoost) : (28 + fBoost) };
}
var idStr = String(h.id || "");
var keyStr = String(h.key || "");
if (WRAPPER_PATH_RE.test(idStr) || WRAPPER_PATH_RE.test(keyStr)) {
return { role: "wrapper", score: 10 };
}
var isStrDuringNum = (h.dt === "str" && lastType !== "str");
if (isStrDuringNum || UI_PATH_RE.test(idStr) || UI_PATH_RE.test(keyStr)) {
return { role: "ui", score: isStrDuringNum ? 8 : 16 };
}
if (GAME_KEY_RE.test(keyStr)) return { role: "game", score: Math.min(99, 96 + fBoost) };
if (GAME_KEY_RE.test(idStr)) return { role: "game", score: Math.min(96, 88 + fBoost) };
if (h.kind === "map") return { role: "game", score: Math.min(92, 84 + fBoost) };
return { role: "game", score: Math.min(86, 78 + fBoost) };
}
function formatHitsResult(maxRet, meta) {
var hideUi = !!(meta && meta.hideUi);
var engs = detectEngines();
var primaryEng = engs.length ? engs[0] : "";
var scored = [];
var uiFilteredOut = 0;
var scanLim = Math.min(hits.length, Math.max((maxRet || 300) * 6, 1500));
for (var si = 0; si < scanLim; si++) {
var hh = hits[si];
var cl = classifyHitAuthority(hh);
if (hideUi && (cl.role === "ui" || cl.role === "wrapper")) { uiFilteredOut++; continue; }
scored.push({ h: hh, role: cl.role, score: cl.score });
}
scored.sort(function(a, b) { return b.score - a.score; });
var lim = Math.min(scored.length, maxRet || 300);
var items = [];
for (var i = 0; i < lim; i++) {
var sh = scored[i];
var h = sh.h;
watchRefs.set(h.id, h);
var rd = readHitCurrent(h);
items.push({
addr: qualifyId(h.id),
val: formatVal(rd.val, h.dt),
prev: formatVal(h.prev, h.dt),
type: h.dt,
kind: h.kind,
role: sh.role,
score: sh.score,
engine: primaryEng
});
}
var totalSlots = unknownSnaps ? (hits.length + unknownSnaps.totalSlots) : hits.length;
return {
ok: true,
frameId: FRAME_ID,
docGen: DOC_GEN,
hookedEarly: HOOKED_EARLY,
freezeStrength: freezeStrength,
total: totalSlots,
uiHiddenCount: uiFilteredOut,
snapshotActive: !!unknownSnaps,
canUndo: undoStack.length > 0,
undoDepth: undoStack.length,
wasmCount: liveWasmEntries().length,
bufCount: abRegistry.length + taRegistry.length,
workerCount: liveWorkerCount(),
skippedXOrigin: skippedXOriginCount,
engines: engs,
elapsedMs: meta && typeof meta.elapsedMs === "number" ? meta.elapsedMs : 0,
timedOut: !!(meta && meta.timedOut),
complete: !(meta && meta.timedOut),
fallbackUsed: !!(meta && meta.fallbackUsed),
items: items
};
}
function resolveJsPathFromWindow(pathStr) {
if (!pathStr || typeof pathStr !== "string") return null;
var raw = pathStr.indexOf("js:") === 0 ? pathStr.slice(3) : pathStr;
if (!raw || raw.indexOf("^") !== -1) return null;
var segs = [];
var cur = "";
for (var i = 0; i < raw.length; i++) {
var ch = raw.charAt(i);
if (ch === ".") { if (cur) { segs.push(cur); cur = ""; } }
else if (ch === "[") { if (cur) { segs.push(cur); cur = ""; } }
else if (ch === "]") { if (cur) { segs.push(cur); cur = ""; } }
else cur += ch;
}
if (cur) segs.push(cur);
if (segs.length === 0) return null;
var obj = window;
for (var s = 0; s < segs.length - 1; s++) {
if (!obj || (typeof obj !== "object" && typeof obj !== "function")) return null;
try { obj = obj[segs[s]]; } catch (_) { return null; }
}
if (!obj || (typeof obj !== "object" && typeof obj !== "function")) return null;
var lastKey = segs[segs.length - 1];
var key = Array.isArray(obj) && /^\d+${'$'}/.test(lastKey) ? Number(lastKey) : lastKey;
if (!(key in obj)) return null;
return { obj: obj, key: key };
}
function handleCmd(cmd) {
internalOpDepth++;
try {
if (cmd.targetFrame && cmd.targetFrame !== FRAME_ID) {
return { ok: false, skippedFrame: true };
}
if (cmd.op === "ping") {
return {
ok: true,
frameId: FRAME_ID,
docGen: DOC_GEN,
hookedEarly: HOOKED_EARLY,
freezeStrength: freezeStrength,
wasmCount: liveWasmEntries().length,
bufCount: abRegistry.length + taRegistry.length,
workerCount: liveWorkerCount(),
engines: detectEngines()
};
}
if (cmd.op === "setFreezeStrength") {
var lvl = Number(cmd.level);
if (Number.isFinite(lvl)) {
freezeStrength = Math.max(0, Math.min(2, Math.round(lvl)));
frozenMap.forEach(function(fe) {
if (!fe.trapInstalled && fe.rec && (fe.rec.kind === "wasm" || fe.rec.kind === "ta" || fe.rec.kind === "ab")) {
fe.mode = activeBinaryModeLabel(!!fe.rec.xorMode);
}
});
if (frozenMap.size > 0) { stopFreezeLoops(); startFreezeLoops(); }
}
return { ok: true, frameId: FRAME_ID, freezeStrength: freezeStrength };
}
if (cmd.op === "takeSnapshot") {
var snapCnt = 0;
for (var tsi = 0; tsi < hits.length && tsi < 50000; tsi++) {
var th = hits[tsi];
var trd = readHitCurrent(th);
if (!trd.ok) continue;
if (!th.hist) th.hist = [th.prev];
th.hist.push(trd.val);
if (th.hist.length > 8) th.hist.shift();
th.prev = trd.val;
snapCnt++;
}
var maxD = hits.length > 0 && hits[0].hist ? hits[0].hist.length : 1;
return { ok: true, frameId: FRAME_ID, count: snapCnt, snapshotCount: maxD };
}
if (cmd.op === "setSafeMax") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var locSM = stripOwnFramePrefix(cmd.id);
var recSM = watchRefs.get(locSM);
if (!recSM) return { ok: false, error: "Entry not found in frame" };
var useInf = !!cmd.useInfinity && (recSM.kind === "js" || recSM.dt === "f32" || recSM.dt === "f64");
var safeVal = safeMaxForType(recSM.dt, recSM.kind);
var wantStr = useInf ? "Infinity" : String(safeVal);
var okSM = writeHitValue(recSM, wantStr, false);
var rdSM = readHitCurrent(recSM);
var fellBack = false;
if (useInf && (!okSM || !rdSM.ok || rdSM.val === null || rdSM.val === undefined || rdSM.val === 0 || (typeof rdSM.val === "number" && Number.isNaN(rdSM.val)))) {
fellBack = true;
okSM = writeHitValue(recSM, String(safeVal), false);
rdSM = readHitCurrent(recSM);
}
return { ok: okSM, frameId: FRAME_ID, val: formatVal(rdSM.val, recSM.dt), fellBackToSafeMax: fellBack, safeMax: String(safeVal) };
}
if (cmd.op === "captureIdentity") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var locId = stripOwnFramePrefix(cmd.id);
var recId = watchRefs.get(locId);
if (!recId) return { ok: false, error: "Entry not found" };
var rdId = readHitCurrent(recId);
var clId = classifyHitAuthority(recId);
var sigHex = "";
var sigOff = 12;
var nearby = [];
if (recId.kind === "wasm" || recId.kind === "ab" || recId.kind === "ta") {
var biId = getBufferForHit(recId);
if (biId && recId.off >= 12 && recId.off + 20 <= biId.byteLen) {
var u8s = new Uint8Array(biId.buf, biId.byteOff + recId.off - 12, 32);
var sp = [];
for (var bi2 = 0; bi2 < 32; bi2++) {
if (bi2 >= 12 && bi2 < 16) sp.push("??");
else sp.push(u8s[bi2].toString(16).toUpperCase().padStart(2, "0"));
}
sigHex = sp.join(" ");
var dvs = new DataView(biId.buf, biId.byteOff, biId.byteLen);
for (var nd = -8; nd <= 8; nd += 4) {
if (nd !== 0 && recId.off + nd >= 0 && recId.off + nd + 4 <= biId.byteLen) {
nearby.push({ d: nd, v: dvs.getInt32(recId.off + nd, true) });
}
}
}
} else if (recId.kind === "js") {
var objId = recId.objRef ? recId.objRef.deref() : null;
if (objId) {
try {
var oKs = Object.keys(objId).slice(0, 16);
for (var oki = 0; oki < oKs.length; oki++) {
if (oKs[oki] !== recId.key) {
var sv = objId[oKs[oki]];
nearby.push({ k: oKs[oki], t: typeof sv, v: typeof sv === "number" ? sv : undefined });
}
}
} catch (_) {}
}
}
var sibKeys = [];
for (var ski = 0; ski < nearby.length && sibKeys.length < 12; ski++) {
if (nearby[ski].k) sibKeys.push(String(nearby[ski].k));
}
var pToks = locId.replace(/^(js:|ls:|ss:|idb:|dom:|canvas2d:)/, "").split(/[.\[\]\/${'$'}:]+/).filter(function(t) { return t && !/^\d+${'$'}/.test(t); }).slice(0, 8);
var fpStr = "";
try {
fpStr = JSON.stringify({ kind: recId.kind, sib: sibKeys, toks: pToks, slot: recId.slotKey || "", attr: recId.domAttr || "" });
} catch (_) {}
return {
ok: true, frameId: FRAME_ID,
identity: {
addr: cmd.id, localId: locId, kind: recId.kind, dt: recId.dt,
lastVal: rdId.ok ? formatVal(rdId.val, recId.dt) : "",
role: clId.role, score: clId.score,
sig: sigHex, sigOff: sigOff, nearby: nearby, siblingKeys: sibKeys, parentTokens: pToks, fingerprint: fpStr
}
};
}
if (cmd.op === "reattachIdentity") {
var ident = cmd.identity || {};
var targetFull = String(ident.addr || cmd.id || "");
if (targetFull && !isForThisFrame(targetFull)) return { ok: false, skippedFrame: true };
var locRe = stripOwnFramePrefix(targetFull || String(ident.localId || ""));
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_9 = """
// Stage 1: Existing watchRef live (for binary hits with a saved AOB signature, verify signature still matches at old offset!)
var exRe = watchRefs.get(locRe);
if (exRe) {
var sigStillOk = true;
if (ident.sig && typeof ident.sig === "string" && (exRe.kind === "wasm" || exRe.kind === "ab" || exRe.kind === "ta")) {
var biChk = getBufferForHit(exRe);
var patChk = parseAob(ident.sig);
var sOffChk = Number(ident.sigOff) || 12;
if (biChk && patChk.bytes.length >= 8 && exRe.off >= sOffChk && exRe.off - sOffChk + patChk.bytes.length <= biChk.byteLen) {
var u8c = new Uint8Array(biChk.buf, biChk.byteOff + exRe.off - sOffChk, patChk.bytes.length);
for (var ciS = 0; ciS < patChk.bytes.length; ciS++) {
if (patChk.mask[ciS] && u8c[ciS] !== patChk.bytes[ciS]) { sigStillOk = false; break; }
}
} else {
sigStillOk = false;
}
}
var jsStillBound = true;
if (exRe.kind === "js" && locRe.indexOf("js:") === 0 && locRe.indexOf("js:closure#") !== 0 && locRe.indexOf("js:cmap#") !== 0) {
var livePathChk = resolveJsPathFromWindow(locRe);
var oldObjChk = exRe.objRef ? exRe.objRef.deref() : null;
if (!livePathChk || (oldObjChk && livePathChk.obj !== oldObjChk)) jsStillBound = false;
}
if (sigStillOk && jsStillBound) {
var rdEx2 = readHitCurrent(exRe);
if (rdEx2.ok) return { ok: true, frameId: FRAME_ID, addr: qualifyId(locRe), moved: false, val: formatVal(rdEx2.val, exRe.dt), method: "live", status: "reattached" };
}
}
// Stage 2: Direct JS path / Storage / WASM offset
var dtRe = ident.dt || "i32";
if (locRe.indexOf("js:") === 0) {
var resJ2 = resolveJsPathFromWindow(locRe);
if (resJ2) {
var vJ2 = resJ2.obj[resJ2.key];
var recJ2 = { id: locRe, kind: "js", objRef: mkRef(resJ2.obj), key: resJ2.key, dt: dtRe, prev: vJ2 };
watchRefs.set(locRe, recJ2);
return { ok: true, frameId: FRAME_ID, addr: qualifyId(locRe), moved: false, val: formatVal(vJ2, dtRe), method: "path", status: "reattached" };
}
}
if (locRe.indexOf("ls:") === 0 || locRe.indexOf("ss:") === 0 || locRe.indexOf("idb:") === 0 || locRe.indexOf("dom:") === 0 || locRe.indexOf("canvas2d:") === 0) {
var reOld = handleCmd({ op: "reattach", id: targetFull, dt: dtRe });
if (reOld && reOld.ok) return { ok: true, frameId: FRAME_ID, addr: reOld.addr || targetFull, moved: false, val: reOld.val, method: reOld.method || "storage", confidence: 98, status: "reattached" };
}
// Stage 3: Saved AOB Signature across live WASM & Buffers!
if (ident.sig && typeof ident.sig === "string" && ident.sig.length >= 16) {
var patS = parseAob(ident.sig);
var sOff = Number(ident.sigOff) || 12;
if (patS.bytes.length >= 8) {
var sigHits = [];
var memsS = liveWasmEntries();
for (var smi = 0; smi < memsS.length && sigHits.length < 4; smi++) {
var smb = memsS[smi].mem.buffer;
var su8 = new Uint8Array(smb, 0, Math.min(smb.byteLength, 32 * 1024 * 1024));
var plen = patS.bytes.length;
for (var offS = 0; offS + plen <= su8.length && sigHits.length < 4; offS++) {
var okS = true;
for (var piS = 0; piS < plen; piS++) { if (patS.mask[piS] && su8[offS + piS] !== patS.bytes[piS]) { okS = false; break; } }
if (okS) {
var valOff = offS + sOff;
var newLoc = "wasm#" + memsS[smi].id + "+0x" + valOff.toString(16).toUpperCase() + ":" + dtRe;
var nRec = { id: newLoc, kind: "wasm", bufIdx: memsS[smi].id, memRef: memsS[smi].ref, abRef: null, off: valOff, dt: dtRe, len: 4, prev: 0, scale: 0 };
var rdN = readHitCurrent(nRec);
if (rdN.ok) { nRec.prev = rdN.val; sigHits.push({ rec: nRec, val: formatVal(rdN.val, dtRe) }); }
}
}
}
if (sigHits.length === 1) {
watchRefs.set(sigHits[0].rec.id, sigHits[0].rec);
return { ok: true, frameId: FRAME_ID, addr: qualifyId(sigHits[0].rec.id), moved: sigHits[0].rec.id !== locRe, oldAddr: targetFull, val: sigHits[0].val, method: "signature", status: "reattached" };
}
if (sigHits.length > 1) {
return { ok: false, frameId: FRAME_ID, status: "ambiguous", candidateCount: sigHits.length, error: "Multiple signature matches (" + sigHits.length + ")" };
}
}
}
// Stage 4: Direct WASM offset fallback
if (locRe.indexOf("wasm#") === 0) {
var reW2 = handleCmd({ op: "reattach", id: targetFull, dt: dtRe });
if (reW2 && reW2.ok) return { ok: true, frameId: FRAME_ID, addr: targetFull, moved: false, val: reW2.val, method: "wasm_offset", status: "reattached" };
}
// Stage 5: JS Leaf Key + Structural Sibling-Fingerprint Disambiguation (survives array shifts & value changes!)
if (locRe.indexOf("js:") === 0) {
var leafKey = locRe.split(".").pop().replace(/\[\d+\]${'$'}/, "");
var targetNum = ident.lastVal !== "" ? Number(cleanNumStr(ident.lastVal)) : NaN;
var fpParsed = null;
if (ident.fingerprint && typeof ident.fingerprint === "string") {
try { fpParsed = (origJsonParse || JSON.parse)(ident.fingerprint); } catch (_) {}
}
var savedSibs = [];
if (Array.isArray(ident.siblingKeys)) savedSibs = ident.siblingKeys;
else if (fpParsed && Array.isArray(fpParsed.sib)) savedSibs = fpParsed.sib;
else if (Array.isArray(ident.nearby)) {
for (var ni = 0; ni < ident.nearby.length; ni++) { if (ident.nearby[ni] && ident.nearby[ni].k) savedSibs.push(String(ident.nearby[ni].k)); }
}
var savedToks = Array.isArray(ident.parentTokens) ? ident.parentTokens : ((fpParsed && Array.isArray(fpParsed.toks)) ? fpParsed.toks : []);
var savedSibSet = new _NSet(savedSibs);
if (leafKey && leafKey.length >= 2) {
var fOut = [];
var fSeen = new WeakSet();
if (Number.isFinite(targetNum)) {
collectJsAndTypedArrays("auto", "exact", targetNum, 0, "", { bytes: [], mask: [] }, fOut, 260, fSeen, Date.now() + 2200, { timedOut: false });
}
// Also do a bounded key-name BFS if exact value didn't find structural match (value may have changed after reload!)
var candMap = new _NMap();
for (var fi = 0; fi < fOut.length; fi++) {
if (fOut[fi].kind === "js" && String(fOut[fi].key) === leafKey && classifyHitAuthority(fOut[fi]).role !== "ui" && classifyHitAuthority(fOut[fi]).role !== "wrapper") {
candMap.set(fOut[fi].id, fOut[fi]);
}
}
if (candMap.size === 0 && savedSibSet.size >= 2) {
var kq = [];
var kv = new WeakSet();
seedEngineAndFrameworkRoots(window, kq, kv);
kq.push({ obj: window, path: "js:", depth: 0 });
var kVisited = 0;
while (kq.length > 0 && kVisited < 1800 && candMap.size < 32) {
var kc = kq.shift(); kVisited++;
var ko = kc.obj;
if (!ko || typeof ko !== "object") continue;
if (Object.prototype.hasOwnProperty.call(ko, leafKey)) {
var lv = ko[leafKey];
if (typeof lv === "number" && Number.isFinite(lv)) {
var cid = (kc.path === "js:" ? "js:" : (kc.path + ".")) + leafKey;
if (!WRAPPER_PATH_RE.test(cid) && !UI_PATH_RE.test(cid)) {
candMap.set(cid, { id: cid, kind: "js", objRef: mkRef(ko), key: leafKey, dt: Number.isInteger(lv) ? "i32" : "f64", prev: lv });
}
}
}
if (kc.depth >= 5) continue;
var cks = [];
try { cks = Object.keys(ko); } catch (_) { continue; }
for (var ci2 = 0; ci2 < cks.length && ci2 < 48; ci2++) {
var ck2 = cks[ci2];
if (kc.depth === 0 && (SKIP_KEYS.has(ck2) || WRAPPER_PATH_RE.test(ck2))) continue;
var cv2 = null;
try { cv2 = ko[ck2]; } catch (_) { continue; }
if (cv2 && typeof cv2 === "object" && !kv.has(cv2) && !isSkippedBuiltinObject(cv2)) {
kv.add(cv2);
var np2 = kc.path === "js:" ? ("js:" + ck2) : (Array.isArray(ko) ? (kc.path + "[" + ck2 + "]") : (kc.path + "." + ck2));
kq.push({ obj: cv2, path: np2, depth: kc.depth + 1 });
}
}
}
}
var scoredCands = [];
candMap.forEach(function(cand) {
var scS = 35;
var cObj = cand.objRef ? cand.objRef.deref() : null;
var sibOverlap = 0;
if (cObj && savedSibSet.size > 0) {
try {
var cKeys = Object.keys(cObj);
var unionSet = new _NSet(savedSibs);
for (var cki = 0; cki < cKeys.length && cki < 32; cki++) {
if (cKeys[cki] === leafKey) continue;
unionSet.add(cKeys[cki]);
if (savedSibSet.has(cKeys[cki])) sibOverlap++;
}
if (unionSet.size > 0) scS += Math.round((sibOverlap / unionSet.size) * 40);
} catch (_) {}
}
if (savedToks.length > 0) {
var tokHits = 0;
for (var ti2 = 0; ti2 < savedToks.length; ti2++) {
if (cand.id.indexOf(savedToks[ti2]) !== -1) tokHits++;
}
scS += Math.round((tokHits / savedToks.length) * 15);
}
if (Number.isFinite(targetNum) && typeof cand.prev === "number" && Math.abs(cand.prev - targetNum) <= 0.01) scS += 10;
scoredCands.push({ cand: cand, score: Math.min(100, scS), sibOverlap: sibOverlap });
});
scoredCands.sort(function(a, b) { return b.score - a.score; });
if (scoredCands.length === 1 && scoredCands[0].score >= 45) {
var w0 = scoredCands[0].cand;
watchRefs.set(w0.id, w0);
return { ok: true, frameId: FRAME_ID, addr: qualifyId(w0.id), moved: w0.id !== locRe, oldAddr: targetFull, val: formatVal(w0.prev, w0.dt), method: scoredCands[0].sibOverlap > 0 ? "struct_fingerprint" : "fingerprint", confidence: scoredCands[0].score, status: "reattached" };
}
if (scoredCands.length > 1) {
var top0 = scoredCands[0], top1 = scoredCands[1];
if (top0.score >= 65 && (top0.score - top1.score) >= 15) {
watchRefs.set(top0.cand.id, top0.cand);
return { ok: true, frameId: FRAME_ID, addr: qualifyId(top0.cand.id), moved: top0.cand.id !== locRe, oldAddr: targetFull, val: formatVal(top0.cand.prev, top0.cand.dt), method: "struct_fingerprint", confidence: top0.score, status: "reattached" };
}
return { ok: false, frameId: FRAME_ID, status: "ambiguous", candidateCount: scoredCands.length, topConfidence: top0.score, error: "Multiple candidates (" + scoredCands.length + ", top " + top0.score + "%)" };
}
}
}
return { ok: false, frameId: FRAME_ID, status: "lost", error: "Waiting for object / not found after reload" };
}
if (cmd.op === "testAuthority") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var locA = stripOwnFramePrefix(cmd.id);
var recA = watchRefs.get(locA);
if (!recA) return { ok: false, error: "Entry not found" };
var rdA0 = readHitCurrent(recA);
if (!rdA0.ok) return { ok: false, error: "Target unreadable" };
var clA = classifyHitAuthority(recA);
var origVal = rdA0.val;
var isNumA = (typeof origVal === "number" && Number.isFinite(origVal));
var probeVal = isNumA ? (origVal + 1) : (String(origVal) + "_t");
var peers = [];
if (isNumA) {
watchRefs.forEach(function(pr, pid) {
if (pid === locA || peers.length >= 24) return;
var prd = readHitCurrent(pr);
if (prd.ok && typeof prd.val === "number" && Math.abs(prd.val - origVal) <= 0.01) {
peers.push({ rec: pr, before: prd.val, role: classifyHitAuthority(pr).role });
}
});
}
var writableA = writeHitValue(recA, String(probeVal), true);
var rdA1 = readHitCurrent(recA);
var acceptedA = writableA && rdA1.ok && (isNumA ? Math.abs(Number(rdA1.val) - probeVal) <= 0.01 : String(rdA1.val) === String(probeVal));
var restoredExt = writableA && rdA1.ok && String(rdA1.val) === String(origVal);
var propGame = 0, propUi = 0;
for (var ppi = 0; ppi < peers.length; ppi++) {
var prd2 = readHitCurrent(peers[ppi].rec);
if (prd2.ok && typeof prd2.val === "number" && Math.abs(prd2.val - probeVal) <= 0.01) {
if (peers[ppi].role === "ui" || peers[ppi].role === "ui_state") propUi++;
else propGame++;
}
}
if (writableA) writeHitValue(recA, String(origVal), true);
var authScore = clA.score;
var outRole = clA.role;
var verdict = "gameplay-candidate";
if (!writableA) { authScore = 5; verdict = "read-only"; }
else if (restoredExt) { authScore = 35; verdict = "externally-restored"; }
else if ((clA.role === "ui" || clA.role === "ui_state") && propGame > 0) {
authScore = 95; outRole = "ui_auth"; verdict = "ui-authoritative";
} else if (propGame > 0 || propUi > 0) {
authScore = 98; verdict = "bidirectional-authoritative";
} else if (clA.role === "ui_state" && acceptedA) {
authScore = 86; outRole = "ui_auth"; verdict = "ui-state-writable";
} else if (clA.role === "ui") {
authScore = Math.min(authScore, 18); verdict = "display-only-ui";
} else if (acceptedA) {
authScore = Math.max(authScore, 92); verdict = "verified-writable-game";
}
return {
ok: true, frameId: FRAME_ID,
writable: writableA, accepted: acceptedA, externallyRestored: restoredExt,
propagatedGame: propGame, propagatedUi: propUi,
role: outRole, score: authScore, verdict: verdict
};
}
if (cmd.op === "inspectTypes") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var locIT = stripOwnFramePrefix(cmd.id);
var recIT = watchRefs.get(locIT);
if (!recIT) return { ok: false, error: "Entry not found in frame" };
var rdIT = readHitCurrent(recIT);
var diag = diagnoseBinaryBytes(recIT);
if (diag) {
return {
ok: true, frameId: FRAME_ID, addr: cmd.id, kind: recIT.kind, currentType: recIT.dt,
currentScale: recIT.scale || 0, currentVal: rdIT.ok ? formatVal(rdIT.val, recIT.dt) : String(rdIT.val),
hex: diag.hex, i8: diag.i8, u8: diag.u8, i16: diag.i16, u16: diag.u16,
i32: diag.i32, u32: diag.u32, i64: diag.i64, u64: diag.u64,
f32: diag.f32, f64: diag.f64, x10: diag.x10, x100: diag.x100, x1000: diag.x1000,
split64: diag.split64 || "", diagnosis: diag.diagnosis, suggestedType: diag.suggestedType, suggestedScale: diag.suggestedScale
};
}
var curV = rdIT.ok ? rdIT.val : "";
return {
ok: true, frameId: FRAME_ID, addr: cmd.id, kind: recIT.kind, currentType: recIT.dt,
currentScale: recIT.scale || 0, currentVal: formatVal(curV, recIT.dt),
hex: "", i8: "", u8: "", i16: "", u16: "",
i32: typeof curV === "number" ? String(curV | 0) : "",
u32: typeof curV === "number" ? String(curV >>> 0) : "",
i64: typeof curV === "number" ? String(Math.trunc(curV)) : String(curV),
u64: "", f32: "", f64: typeof curV === "number" ? String(curV) : "",
x10: "", x100: "", x1000: "",
diagnosis: recIT.kind === "dom" ? "DOM / UI element state" : ("JS value (" + typeof curV + ")"),
suggestedType: "", suggestedScale: 0
};
}
if (cmd.op === "retype") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var locRT = stripOwnFramePrefix(cmd.id);
var recRT = watchRefs.get(locRT);
if (!recRT) return { ok: false, error: "Entry not found in frame" };
var validDts = { i8:1, u8:1, i16:1, u16:1, i32:1, u32:1, i64:1, u64:1, f32:1, f64:1, str:1, aob:1 };
var newDt = String(cmd.dtype || recRT.dt);
if (!validDts[newDt]) return { ok: false, error: "Unsupported type: " + newDt };
recRT.dt = newDt;
if (typeof cmd.scale === "number" && Number.isFinite(cmd.scale)) recRT.scale = cmd.scale;
var rdRT = readHitCurrent(recRT);
var feRT = frozenMap.get(locRT);
if (feRT && rdRT.ok && feRT.rule === "eq") {
feRT.targetBytes = captureTargetBytes(recRT);
feRT.parsedVal = rdRT.val;
}
return { ok: rdRT.ok, frameId: FRAME_ID, dtype: recRT.dt, scale: recRT.scale || 0, val: formatVal(rdRT.val, recRT.dt) };
}
if (cmd.op === "findMirrors") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var locMir = stripOwnFramePrefix(cmd.id);
var recMir = watchRefs.get(locMir);
if (!recMir) return { ok: false, error: "Entry not found in frame" };
var rdMir = readHitCurrent(recMir);
if (!rdMir.ok) return { ok: false, error: "Target unreadable" };
var mVal = Number(cleanNumStr(rdMir.val));
if (!Number.isFinite(mVal)) return { ok: false, error: "Mirrors requires a numeric value" };
var mOut = [];
var mSeen = new WeakSet();
var mDead = Date.now() + 6000;
var mFlags = { timedOut: false };
var mCap = 400;
var mWasm = liveWasmEntries();
for (var mwi = 0; mwi < mWasm.length && mOut.length < mCap; mwi++) {
var mwb = mWasm[mwi].mem.buffer;
mSeen.add(mwb);
scanBuffer(mwb, 0, mwb.byteLength, "wasm", mWasm[mwi].id, "wasm#" + mWasm[mwi].id, "auto", "exact", mVal, 0, "", { bytes: [], mask: [] }, mOut, mCap, mWasm[mwi].ref, mDead, mFlags);
}
scanStorage("auto", "exact", mVal, 0, String(mVal), mOut, mCap);
scanDomUiState("auto", "exact", mVal, 0, String(mVal), mOut, mCap);
scanCanvasHudEntries("auto", "exact", mVal, 0, String(mVal), mOut, mCap);
scanIdbCacheForHits("auto", "exact", mVal, 0, String(mVal), mOut, mCap);
scanWorkerMsgEntries("auto", "exact", mVal, 0, String(mVal), mOut, mCap);
collectJsAndTypedArrays("auto", "exact", mVal, 0, String(mVal), { bytes: [], mask: [] }, mOut, mCap, mSeen, mDead, mFlags);
if (Number.isInteger(mVal) && mVal !== 0 && mOut.length < 40 && !mFlags.timedOut) {
for (var fwi = 0; fwi < mWasm.length && mOut.length < 120; fwi++) {
scanBufferFallback(mWasm[fwi].mem.buffer, 0, mWasm[fwi].mem.buffer.byteLength, "wasm", mWasm[fwi].id, "wasm#" + mWasm[fwi].id, mVal, mOut, 120, mWasm[fwi].ref, mDead, mFlags);
}
}
// Fast O(1) single-pass scaled mirror discovery (x10, x100, x1000, /10, /100, /1000)
if (mVal !== 0 && mOut.length < 80 && !mFlags.timedOut) {
collectScaledTargetsSinglePass(mVal, mWasm, mOut, 120, mDead, mFlags);
}
var mItems = [];
var uiItems = [];
var mSeenIds = new _NSet();
var mEng = detectEngines();
var mPrim = mEng.length ? mEng[0] : "";
for (var mri = 0; mri < mOut.length; mri++) {
var mh = mOut[mri];
if (mh.id === locMir || mSeenIds.has(mh.id)) continue;
mSeenIds.add(mh.id);
var mcl = classifyHitAuthority(mh);
watchRefs.set(mh.id, mh);
var mObj = {
addr: qualifyId(mh.id),
val: formatVal(mh.prev, mh.dt),
type: mh.dt,
kind: mh.kind,
role: mcl.role,
score: mcl.score,
relation: mh._relation || "exact",
engine: mPrim
};
if (mcl.role === "ui") uiItems.push(mObj);
else mItems.push(mObj);
}
mItems.sort(function(a, b) { return b.score - a.score; });
return { ok: true, frameId: FRAME_ID, count: Math.min(mItems.length, 60), uiCount: Math.min(uiItems.length, 20), items: mItems.slice(0, 60), uiItems: uiItems.slice(0, 20) };
}
if (cmd.op === "reset") {
hits = []; undoStack = []; unknownSnaps = null;
if (cmd.clearFreezes) { clearAllFreezes(); clearAllTraces(); }
return formatHitsResult(0, { elapsedMs: 0, timedOut: false });
}
if (cmd.op === "refreshHits") {
return formatHitsResult(cmd.maxReturn || 300, { elapsedMs: 0, hideUi: !!cmd.hideUi });
}
if (cmd.op === "undo") {
if (!undoStack.length) return { ok: false, error: "Nothing to undo" };
var prevState = undoStack.pop();
hits = prevState.hits || [];
unknownSnaps = prevState.unknownSnaps || null;
lastType = prevState.lastType || lastType;
return formatHitsResult(cmd.maxReturn || 300, { elapsedMs: 0, hideUi: !!cmd.hideUi });
}
if (cmd.op === "writeAll") {
var valAll = String(cmd.val || "");
var limW = Math.min(hits.length, cmd.maxWrite || 150);
var wrote = 0;
for (var wi = 0; wi < limW; wi++) {
if (writeHitValue(hits[wi], valAll)) wrote++;
}
var resAll = formatHitsResult(cmd.maxReturn || 300, { elapsedMs: 0 });
resAll.wrote = wrote;
return resAll;
}
if (cmd.op === "writeBatch") {
var entriesW = Array.isArray(cmd.entries) ? cmd.entries : [];
var wroteB = 0;
var valsW = {};
for (var wbi = 0; wbi < entriesW.length; wbi++) {
var ew = entriesW[wbi];
if (!ew || !isForThisFrame(ew.id)) continue;
var locW = stripOwnFramePrefix(ew.id);
var rW = watchRefs.get(locW);
if (rW && writeHitValue(rW, ew.val)) {
wroteB++;
var rdWb = readHitCurrent(rW);
valsW[ew.id] = formatVal(rdWb.val, rW.dt);
}
}
return { ok: true, frameId: FRAME_ID, wrote: wroteB, values: valsW };
}
if (cmd.op === "setFreeze") {
if (typeof cmd.strength === "number" && Number.isFinite(cmd.strength)) {
var nl = Math.max(0, Math.min(2, Math.round(cmd.strength)));
if (nl !== freezeStrength) { freezeStrength = nl; if (frozenMap.size > 0) { stopFreezeLoops(); startFreezeLoops(); } }
}
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var fr = installFreezeEntry(stripOwnFramePrefix(cmd.id), cmd.val, cmd.rule || "eq", String(cmd.groupId || ""));
fr.frameId = FRAME_ID;
return fr;
}
if (cmd.op === "freezeBatch") {
if (typeof cmd.strength === "number" && Number.isFinite(cmd.strength)) {
var nlB = Math.max(0, Math.min(2, Math.round(cmd.strength)));
if (nlB !== freezeStrength) { freezeStrength = nlB; if (frozenMap.size > 0) { stopFreezeLoops(); startFreezeLoops(); } }
}
var entriesF = Array.isArray(cmd.entries) ? cmd.entries : [];
var locked = 0;
var lockedIds = [];
var failedIds = [];
for (var fbi = 0; fbi < entriesF.length; fbi++) {
var ef = entriesF[fbi];
if (!ef || !isForThisFrame(ef.id)) continue;
var rF = installFreezeEntry(stripOwnFramePrefix(ef.id), ef.val, ef.rule || "eq", String(ef.groupId || cmd.groupId || ""));
if (rF.ok) {
locked++;
lockedIds.push(ef.id);
} else {
failedIds.push(ef.id);
}
}
return { ok: locked > 0, frameId: FRAME_ID, locked: locked, lockedIds: lockedIds, failedIds: failedIds, freezeStats: collectFreezeStatsMap() };
}
if (cmd.op === "unfreeze") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
removeFreezeEntry(stripOwnFramePrefix(cmd.id));
return { ok: true, frameId: FRAME_ID };
}
if (cmd.op === "unfreezeBatch") {
var idsU = Array.isArray(cmd.ids) ? cmd.ids : [];
for (var ubi = 0; ubi < idsU.length; ubi++) {
if (isForThisFrame(idsU[ubi])) removeFreezeEntry(stripOwnFramePrefix(idsU[ubi]));
}
return { ok: true, frameId: FRAME_ID };
}
if (cmd.op === "unfreezeAll") {
clearAllFreezes();
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_10 = """
return { ok: true, frameId: FRAME_ID };
}
if (cmd.op === "setTrace") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var tr = installTraceEntry(stripOwnFramePrefix(cmd.id), !!cmd.enabled);
tr.frameId = FRAME_ID;
return tr;
}
if (cmd.op === "getTraceLogs") {
return { ok: true, frameId: FRAME_ID, traces: collectTraceLogsMap() };
}
if (cmd.op === "clearTrace") {
if (cmd.id) {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var tOnly = traceMap.get(stripOwnFramePrefix(cmd.id));
if (tOnly) { tOnly.events = []; tOnly.writeCount = 0; }
} else {
clearAllTraces();
}
return { ok: true, frameId: FRAME_ID };
}
if (cmd.op === "reattach") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var locR = stripOwnFramePrefix(cmd.id);
var existingR = watchRefs.get(locR);
if (existingR) {
var rdEx = readHitCurrent(existingR);
if (rdEx.ok) return { ok: true, frameId: FRAME_ID, val: formatVal(rdEx.val, existingR.dt) };
}
var dtR = cmd.dt || "i32";
if (locR.indexOf("js:") === 0) {
var resJ = resolveJsPathFromWindow(locR);
if (!resJ) return { ok: false, frameId: FRAME_ID, error: "JS path not found" };
var vJ = resJ.obj[resJ.key];
var recJ = { id: locR, kind: "js", objRef: mkRef(resJ.obj), key: resJ.key, dt: dtR, prev: vJ };
watchRefs.set(locR, recJ);
return { ok: true, frameId: FRAME_ID, val: formatVal(vJ, dtR) };
}
if (locR.indexOf("ls:") === 0 || locR.indexOf("ss:") === 0) {
var tagR = locR.slice(0, 2);
var bodyR = locR.slice(3);
var recS = null;
var isB64R = bodyR.indexOf("b64:") === 0;
var isUriR = bodyR.indexOf("uri:") === 0;
var cleanBodyR = (isB64R || isUriR) ? bodyR.slice(4) : bodyR;
var jPos = cleanBodyR.indexOf("${'$'}.");
if (jPos !== -1) {
var kName = cleanBodyR.slice(0, jPos);
var jp = cleanBodyR.slice(jPos + 2).split(".");
var kindR = isB64R ? (tagR + "b64") : (isUriR ? (tagR + "uri") : (tagR + "json"));
recS = { id: locR, kind: kindR, key: kName, jpath: jp, dt: dtR, prev: 0 };
} else {
recS = { id: locR, kind: tagR, key: cleanBodyR, dt: dtR, prev: 0 };
}
var rdS = readHitCurrent(recS);
if (!rdS.ok) return { ok: false, frameId: FRAME_ID, error: "Storage key missing" };
recS.prev = rdS.val;
watchRefs.set(locR, recS);
return { ok: true, frameId: FRAME_ID, addr: qualifyId(locR), method: isB64R ? "storage_b64" : (isUriR ? "storage_uri" : "storage"), val: formatVal(rdS.val, dtR) };
}
if (locR.indexOf("idb:") === 0) {
try { hydrateExistingIdb(); } catch (_) {}
var idbRest = locR.slice(4);
var ijPos = idbRest.indexOf("${'$'}.");
var idbHead = ijPos !== -1 ? idbRest.slice(0, ijPos) : idbRest;
var idbJp = ijPos !== -1 ? idbRest.slice(ijPos + 2).split(".") : [];
for (var ii = 0; ii < idbSaveCache.length; ii++) {
var ie = idbSaveCache[ii];
var candHead = (ie.dbName ? (ie.dbName + "/") : "") + ie.store + "/" + (ie.key || ("#" + ii));
if (candHead === idbHead) {
var iObj = (ie.ref ? ie.ref.deref() : null) || ie.strongObj;
var recI = { id: locR, kind: "idb", objRef: iObj ? mkRef(iObj) : null, strongObj: iObj, idbDb: ie.dbName, idbStore: ie.store, idbKey: ie.rawKey, jpath: idbJp, dt: dtR, prev: ie.prim || 0 };
var rdI = readHitCurrent(recI);
if (rdI.ok) {
recI.prev = rdI.val;
watchRefs.set(locR, recI);
return { ok: true, frameId: FRAME_ID, addr: qualifyId(locR), method: "idb", val: formatVal(rdI.val, dtR) };
}
}
}
return { ok: false, frameId: FRAME_ID, error: "IndexedDB record not hydrated yet" };
}
if (locR.indexOf("canvas2d:") === 0) {
var cBody = locR.slice(9);
var pIdx = cBody.indexOf("(");
var slotR = pIdx !== -1 ? cBody.slice(0, pIdx) : cBody;
var ceR = canvasHudEntries.get(slotR);
if (ceR) {
var recC = { id: locR, kind: "canvas2d", slotKey: slotR, dt: dtR, prev: dtR === "str" ? ceR.text : ceR.num };
watchRefs.set(locR, recC);
return { ok: true, frameId: FRAME_ID, addr: qualifyId(locR), method: "canvas2d", val: formatVal(recC.prev, dtR) };
}
return { ok: false, frameId: FRAME_ID, error: "Canvas2D HUD slot not drawn yet" };
}
if (locR.indexOf("dom:") === 0 && window.document) {
var domBody = locR.slice(4);
var attrM = /\[([a-zA-Z0-9_\-:]+)\]${'$'}/.exec(domBody);
var domAttrR = attrM ? attrM[1] : "";
var selClean = attrM ? domBody.slice(0, attrM.index) : domBody;
selClean = selClean.replace(/^(shadow\d+>|svg>|leaf:)/, "").replace(/\.(text|value)${'$'}/, "");
var elR = null;
try { elR = window.document.querySelector(selClean); } catch (_) {}
if (elR) {
var isInp = elR.tagName === "INPUT" || elR.tagName === "TEXTAREA" || elR.tagName === "SELECT";
var recD = { id: locR, kind: "dom", elRef: mkRef(elR), domProp: isInp ? "value" : "textContent", domAttr: domAttrR || null, uiInteractive: isInp, dt: dtR, prev: 0 };
var rdD = readHitCurrent(recD);
if (rdD.ok) {
recD.prev = rdD.val;
watchRefs.set(locR, recD);
return { ok: true, frameId: FRAME_ID, addr: qualifyId(locR), method: "dom", val: formatVal(rdD.val, dtR) };
}
}
return { ok: false, frameId: FRAME_ID, error: "DOM element not found" };
}
var wm = /^wasm#(\d+)\+0x([0-9a-fA-F]+):([a-z0-9]+)${'$'}/.exec(locR);
if (wm) {
var wid = Number(wm[1]), woff = parseInt(wm[2], 16), wdt = wm[3];
var liveM = liveWasmEntries();
var foundM = null;
for (var mi = 0; mi < liveM.length; mi++) { if (liveM[mi].id === wid) { foundM = liveM[mi]; break; } }
if (!foundM || woff >= foundM.mem.buffer.byteLength) return { ok: false, frameId: FRAME_ID, error: "WASM offset invalid" };
var recW = { id: locR, kind: "wasm", bufIdx: wid, memRef: foundM.ref, abRef: null, off: woff, dt: wdt, len: 4, prev: 0, scale: 0 };
var rdWm = readHitCurrent(recW);
if (!rdWm.ok) return { ok: false, frameId: FRAME_ID, error: "WASM unreadable" };
recW.prev = rdWm.val;
watchRefs.set(locR, recW);
return { ok: true, frameId: FRAME_ID, val: formatVal(rdWm.val, wdt) };
}
return { ok: false, frameId: FRAME_ID, error: "Cannot safely reattach target" };
}
if (cmd.op === "firstScan") {
var tStart = Date.now();
var budgetMs = Math.max(1000, Math.min(80000, Number(cmd.timeoutMs) || 15000));
var deadlineMs = tStart + budgetMs;
var stateFlags = { timedOut: false, fallbackUsed: false };
undoStack = []; hits = []; abRegistry = []; unknownSnaps = null;
skippedXOriginCount = 0;
var dt = cmd.dtype || "auto";
var sc = cmd.scanType || "exact";
lastType = dt;
var out = [];
var scannedBufs = new WeakSet();
if (sc === "group") {
var gq = parseGroupQuery(cmd.val1);
if (!gq) return { ok: false, error: "Invalid group syntax (e.g. 100;200;50::64 or 100;200:32)" };
var capG = 100000;
var memsG = liveWasmEntries();
for (var gmi = 0; gmi < memsG.length && out.length < capG && !stateFlags.timedOut; gmi++) {
var gmb = memsG[gmi].mem.buffer;
scannedBufs.add(gmb);
scanBufferGroup(gmb, 0, gmb.byteLength, "wasm", memsG[gmi].id, "wasm#" + memsG[gmi].id, gq, out, capG, memsG[gmi].ref, deadlineMs, stateFlags);
}
if (!stateFlags.timedOut) scanJsSpecial("group", gq, 0, false, 0, out, capG, scannedBufs, deadlineMs, stateFlags);
var rawG = liveRawBuffers(scannedBufs);
for (var gbi = 0; gbi < rawG.length && out.length < capG && !stateFlags.timedOut; gbi++) {
scannedBufs.add(rawG[gbi]);
var giIdx = abRegistry.length; var giRef = mkRef(rawG[gbi]); abRegistry.push(giRef);
scanBufferGroup(rawG[gbi], 0, rawG[gbi].byteLength, "ab", giIdx, "buf#" + giIdx, gq, out, capG, giRef, deadlineMs, stateFlags);
}
hits = out;
return formatHitsResult(cmd.maxReturn || 300, { elapsedMs: Date.now() - tStart, timedOut: stateFlags.timedOut, hideUi: !!cmd.hideUi });
}
if (sc === "xor") {
var xs1 = cleanNumStr(cmd.val1);
var xs2 = cleanNumStr(cmd.val2);
var xv1 = Number(xs1);
if (!xs1.trim() || !Number.isFinite(xv1)) return { ok: false, error: "Enter target integer value for XOR scan" };
var hasKey = xs2.trim() !== "";
var keyVal = 0;
if (hasKey) {
var kn = Number(xs2);
if (!Number.isFinite(kn)) return { ok: false, error: "Invalid XOR key (use number or 0xHEX)" };
keyVal = kn >>> 0;
}
var capX = 100000;
var memsX = liveWasmEntries();
for (var xmi = 0; xmi < memsX.length && out.length < capX && !stateFlags.timedOut; xmi++) {
var xmb = memsX[xmi].mem.buffer;
scannedBufs.add(xmb);
scanBufferXor(xmb, 0, xmb.byteLength, "wasm", memsX[xmi].id, "wasm#" + memsX[xmi].id, xv1 | 0, hasKey, keyVal, out, capX, memsX[xmi].ref, deadlineMs, stateFlags);
}
if (!stateFlags.timedOut) scanJsSpecial("xor", null, xv1 | 0, hasKey, keyVal, out, capX, scannedBufs, deadlineMs, stateFlags);
var rawX = liveRawBuffers(scannedBufs);
for (var xbi = 0; xbi < rawX.length && out.length < capX && !stateFlags.timedOut; xbi++) {
scannedBufs.add(rawX[xbi]);
var xiIdx = abRegistry.length; var xiRef = mkRef(rawX[xbi]); abRegistry.push(xiRef);
scanBufferXor(rawX[xbi], 0, rawX[xbi].byteLength, "ab", xiIdx, "buf#" + xiIdx, xv1 | 0, hasKey, keyVal, out, capX, xiRef, deadlineMs, stateFlags);
}
hits = out;
lastType = "i32";
return formatHitsResult(cmd.maxReturn || 300, { elapsedMs: Date.now() - tStart, timedOut: stateFlags.timedOut, hideUi: !!cmd.hideUi });
}
var s1 = (dt === "str" || dt === "aob") ? String(cmd.val1 || "") : cleanNumStr(cmd.val1);
var s2 = (dt === "str" || dt === "aob") ? String(cmd.val2 || "") : cleanNumStr(cmd.val2);
var v1 = Number(s1), v2 = Number(s2);
var aob = dt === "aob" ? parseAob(s1) : { bytes: [], mask: [] };
if (dt === "str" && !s1) return { ok: false, error: "Enter text to search" };
if (dt === "aob" && !aob.bytes.length) return { ok: false, error: "Enter hex bytes (e.g. 48 8B ?? 01)" };
if (dt !== "str" && dt !== "aob" && sc !== "unknown") {
if (dt === "auto" && (!s1.trim() || !Number.isFinite(v1))) {
dt = "str"; lastType = "str";
} else if (!s1.trim() || !Number.isFinite(v1)) {
return { ok: false, error: "Enter a valid number" };
}
if (sc === "between") {
if (!s2.trim() || !Number.isFinite(v2)) return { ok: false, error: "Enter max value" };
if (v2 < v1) { var tmp = v1; v1 = v2; v2 = tmp; }
}
}
var cap = sc === "unknown" ? 60000 : 200000;
if (sc === "unknown" && dt !== "str" && dt !== "aob") {
unknownSnaps = captureUnknownSnapshots(dt, deadlineMs, stateFlags);
var memsU = liveWasmEntries();
for (var umi = 0; umi < memsU.length; umi++) scannedBufs.add(memsU[umi].mem.buffer);
var rawU = liveRawBuffers(null);
for (var ubi2 = 0; ubi2 < rawU.length; ubi2++) scannedBufs.add(rawU[ubi2]);
collectJsAndTypedArrays(dt, sc, v1, v2, s1, aob, out, 30000, scannedBufs, deadlineMs, stateFlags);
scanStorage(dt, sc, v1, v2, s1, out, 30000);
hits = out;
return formatHitsResult(cmd.maxReturn || 300, { elapsedMs: Date.now() - tStart, timedOut: stateFlags.timedOut, hideUi: !!cmd.hideUi });
}
var mems = liveWasmEntries();
for (var mi = 0; mi < mems.length && out.length < cap && !stateFlags.timedOut; mi++) {
var mb = mems[mi].mem.buffer;
scannedBufs.add(mb);
scanBuffer(mb, 0, mb.byteLength, "wasm", mems[mi].id, "wasm#" + mems[mi].id, dt, sc, v1, v2, s1, aob, out, cap, mems[mi].ref, deadlineMs, stateFlags);
}
if (!stateFlags.timedOut) {
scanStorage(dt, sc, v1, v2, s1, out, cap);
scanDomUiState(dt, sc, v1, v2, s1, out, cap);
scanWorkerMsgEntries(dt, sc, v1, v2, s1, out, cap);
}
if (!stateFlags.timedOut) {
collectJsAndTypedArrays(dt, sc, v1, v2, s1, aob, out, cap, scannedBufs, deadlineMs, stateFlags);
}
var memsAfter = liveWasmEntries();
for (var mi2 = 0; mi2 < memsAfter.length && out.length < cap && !stateFlags.timedOut; mi2++) {
var mb2 = memsAfter[mi2].mem.buffer;
if (!scannedBufs.has(mb2)) {
scannedBufs.add(mb2);
scanBuffer(mb2, 0, mb2.byteLength, "wasm", memsAfter[mi2].id, "wasm#" + memsAfter[mi2].id, dt, sc, v1, v2, s1, aob, out, cap, memsAfter[mi2].ref, deadlineMs, stateFlags);
}
}
var rawBufs = liveRawBuffers(scannedBufs);
for (var bi = 0; bi < rawBufs.length && out.length < cap && !stateFlags.timedOut; bi++) {
registerAndScanFullBuffer(rawBufs[bi], "", dt, sc, v1, v2, s1, aob, out, cap, scannedBufs, deadlineMs, stateFlags);
}
var hasBinaryExact = false;
for (var fbi0 = 0; fbi0 < out.length; fbi0++) { if (out[fbi0].kind === "wasm" || out[fbi0].kind === "ab" || out[fbi0].kind === "ta") { hasBinaryExact = true; break; } }
if (!hasBinaryExact && dt === "auto" && sc === "exact" && Number.isInteger(v1) && v1 !== 0 && !stateFlags.timedOut) {
stateFlags.fallbackUsed = true;
var fbCap = 20000;
for (var fmi = 0; fmi < memsAfter.length && out.length < fbCap && !stateFlags.timedOut; fmi++) {
var fmb = memsAfter[fmi].mem.buffer;
scanBufferFallback(fmb, 0, fmb.byteLength, "wasm", memsAfter[fmi].id, "wasm#" + memsAfter[fmi].id, v1, out, fbCap, memsAfter[fmi].ref, deadlineMs, stateFlags);
}
for (var fai = 0; fai < abRegistry.length && out.length < fbCap && !stateFlags.timedOut; fai++) {
var fab = abRegistry[fai].deref();
if (fab && fab.byteLength >= 8) {
scanBufferFallback(fab, 0, fab.byteLength, "ab", fai, "buf#" + fai, v1, out, fbCap, abRegistry[fai], deadlineMs, stateFlags);
}
}
}
hits = out;
return formatHitsResult(cmd.maxReturn || 300, {
elapsedMs: Date.now() - tStart,
timedOut: stateFlags.timedOut,
fallbackUsed: stateFlags.fallbackUsed,
hideUi: !!cmd.hideUi
});
}
if (cmd.op === "nextScan") {
var tStart2 = Date.now();
var budgetMs2 = Math.max(1000, Math.min(80000, Number(cmd.timeoutMs) || 15000));
var deadlineMs2 = tStart2 + budgetMs2;
var stateFlags2 = { timedOut: false };
if (!hits.length && !unknownSnaps) {
return formatHitsResult(cmd.maxReturn || 300, { elapsedMs: 0, hideUi: !!cmd.hideUi });
}
var sc2 = cmd.scanType || "exact";
var s1n = (lastType === "str" || lastType === "aob") ? String(cmd.val1 || "") : cleanNumStr(cmd.val1);
var s2n = (lastType === "str" || lastType === "aob") ? String(cmd.val2 || "") : cleanNumStr(cmd.val2);
var v1n = Number(s1n), v2n = Number(s2n);
if (sc2 === "unknown") {
sc2 = (s1n.trim() !== "" && Number.isFinite(v1n)) ? "exact" : "changed";
} else if (sc2 === "xor") {
sc2 = "exact";
} else if (sc2 === "group") {
sc2 = "changed";
}
var needsV1 = (sc2 === "exact" || sc2 === "bigger" || sc2 === "smaller" || sc2 === "between" || sc2 === "increased_by" || sc2 === "decreased_by");
if (lastType !== "str" && lastType !== "aob" && needsV1 && (!s1n.trim() || !Number.isFinite(v1n))) {
return { ok: false, error: "Enter the new number (or pick Changed / Inc / Dec)" };
}
if (sc2 === "between" && (!s2n.trim() || !Number.isFinite(v2n))) {
return { ok: false, error: "Enter max value" };
}
if (sc2 === "between" && v2n < v1n) { var t2 = v1n; v1n = v2n; v2n = t2; }
pushUndoState();
var next = [];
if (unknownSnaps) {
diffUnknownSnapshots(unknownSnaps, sc2, v1n, v2n, next, 150000, deadlineMs2, stateFlags2);
unknownSnaps = null;
}
for (var i = 0; i < hits.length; i++) {
if ((i & 4095) === 0 && Date.now() >= deadlineMs2) { stateFlags2.timedOut = true; break; }
var h = hits[i];
var rd = readHitCurrent(h);
if (!rd.ok) continue;
if (h.dt === "str") {
if (sc2 === "changed" ? (rd.val !== h.prev) : (sc2 === "unchanged" ? (rd.val === h.prev) : String(rd.val).indexOf(s1n) !== -1)) {
h.prev = rd.val; next.push(h);
}
} else if (h.dt === "aob") {
if (sc2 === "changed" ? (rd.val !== h.prev) : (sc2 === "unchanged" ? (rd.val === h.prev) : true)) {
h.prev = rd.val; next.push(h);
}
} else {
if (!h.hist) h.hist = [h.prev];
var matchedN = false;
if (sc2 === "always_inc") {
var seqI = h.hist.concat([rd.val]);
matchedN = seqI.length >= 2;
for (var qi = 1; qi < seqI.length && matchedN; qi++) { if (!(Number(seqI[qi]) > Number(seqI[qi - 1]))) matchedN = false; }
} else if (sc2 === "always_dec") {
var seqD = h.hist.concat([rd.val]);
matchedN = seqD.length >= 2;
for (var qd = 1; qd < seqD.length && matchedN; qd++) { if (!(Number(seqD[qd]) < Number(seqD[qd - 1]))) matchedN = false; }
} else if (sc2 === "returned_orig") {
matchedN = h.hist.length >= 2 && Number(rd.val) === Number(h.hist[0]) && Number(rd.val) !== Number(h.prev);
} else {
matchedN = matchNum(rd.val, h.prev, true, h.dt, sc2, v1n, v2n);
}
if (matchedN) {
h.hist.push(rd.val);
if (h.hist.length > 8) h.hist.shift();
h.prev = rd.val; next.push(h);
}
}
}
hits = next;
return formatHitsResult(cmd.maxReturn || 300, {
elapsedMs: Date.now() - tStart2,
timedOut: stateFlags2.timedOut,
hideUi: !!cmd.hideUi
});
}
if (cmd.op === "readBatch") {
var ids = Array.isArray(cmd.ids) ? cmd.ids : [];
var vals = {};
var typeHints = {};
for (var ri = 0; ri < ids.length; ri++) {
var fullId = ids[ri];
if (!isForThisFrame(fullId)) continue;
var localId = stripOwnFramePrefix(fullId);
var rec = watchRefs.get(localId);
if (rec) {
var r = readHitCurrent(rec);
vals[fullId] = r.ok ? formatVal(r.val, rec.dt) : String(r.val);
if (r.ok && (rec.kind === "wasm" || rec.kind === "ab" || rec.kind === "ta") && typeof r.val === "number" && (r.val < -1000000 || Math.abs(r.val) > 100000000)) {
var dg = diagnoseBinaryBytes(rec);
if (dg && dg.diagnosis) typeHints[fullId] = { diagnosis: dg.diagnosis, suggestedType: dg.suggestedType };
}
}
}
return { ok: true, frameId: FRAME_ID, docGen: DOC_GEN, hookedEarly: HOOKED_EARLY, values: vals, typeHints: typeHints, freezeStats: collectFreezeStatsMap(), traces: collectTraceLogsMap() };
}
if (cmd.op === "write") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var localW = stripOwnFramePrefix(cmd.id);
var recW = watchRefs.get(localW);
if (!recW) return { ok: false, error: "Entry not found in frame" };
var prevRdW = readHitCurrent(recW);
lastWriteOverflowWarn = "";
var okW = writeHitValue(recW, cmd.val);
var rdW = readHitCurrent(recW);
if (okW && prevRdW.ok) pushCeWriteHistory([{ id: localW, prevVal: String(prevRdW.val), newVal: String(cmd.val) }]);
return { ok: okW, frameId: FRAME_ID, val: formatVal(rdW.val, recW.dt), undoDepth: _ceWriteHistory.length, overflowWarn: lastWriteOverflowWarn };
}
if (cmd.op === "undoLastWrite") {
if (!_ceWriteHistory.length) return { ok: false, frameId: FRAME_ID, error: "No write history to undo" };
var lastTx = _ceWriteHistory.pop();
var restoredCnt = 0;
for (var ui = lastTx.entries.length - 1; ui >= 0; ui--) {
var ue = lastTx.entries[ui];
var uRec = watchRefs.get(ue.id);
if (uRec && writeHitValue(uRec, ue.prevVal, true)) restoredCnt++;
}
return { ok: restoredCnt > 0, frameId: FRAME_ID, restored: restoredCnt, undoDepth: _ceWriteHistory.length };
}
if (cmd.op === "hexDump") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var localH = stripOwnFramePrefix(cmd.id);
var recH = watchRefs.get(localH);
if (!recH || (recH.kind !== "wasm" && recH.kind !== "ta" && recH.kind !== "ab")) {
return { ok: false, error: "Hex view supports WASM / ArrayBuffer / TypedArray" };
}
var biH = getBufferForHit(recH);
if (!biH) return { ok: false, error: "Buffer detached" };
var baseOff = Math.max(0, Math.min(biH.byteLen - 16, (typeof cmd.offset === "number" ? cmd.offset : recH.off)));
var len = Math.min(256, Math.max(16, Math.min(cmd.len || 128, biH.byteLen - baseOff)));
var u8h = new Uint8Array(biH.buf, biH.byteOff + baseOff, len);
var hex = "";
for (var hi = 0; hi < u8h.length; hi++) hex += u8h[hi].toString(16).toUpperCase().padStart(2, "0");
return { ok: true, frameId: FRAME_ID, addr: "0x" + baseOff.toString(16).toUpperCase(), offset: baseOff, len: len, hex: hex };
}
if (cmd.op === "writeHex") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var localWH = stripOwnFramePrefix(cmd.id);
var recWH = watchRefs.get(localWH);
if (!recWH || (recWH.kind !== "wasm" && recWH.kind !== "ta" && recWH.kind !== "ab")) {
return { ok: false, error: "Hex write supports WASM / ArrayBuffer / TypedArray" };
}
var biWH = getBufferForHit(recWH);
if (!biWH) return { ok: false, error: "Buffer detached" };
var patWH = parseAob(cmd.hex || "");
if (!patWH.bytes.length || patWH.bytes.length > 64) return { ok: false, error: "Enter 1..64 hex bytes" };
var offWH = typeof cmd.offset === "number" ? Math.max(0, cmd.offset) : recWH.off;
if (offWH + patWH.bytes.length > biWH.byteLen) return { ok: false, error: "Hex write out of buffer bounds" };
var u8w = new Uint8Array(biWH.buf, biWH.byteOff + offWH, patWH.bytes.length);
var patchedW = 0;
selfWriteDepth++;
try {
for (var wi2 = 0; wi2 < patWH.bytes.length; wi2++) {
if (!patWH.mask[wi2]) continue;
if (biWH.shared && typeof Atomics === "object") {
Atomics.store(u8w, wi2, patWH.bytes[wi2]);
} else {
u8w[wi2] = patWH.bytes[wi2];
}
patchedW++;
}
} finally {
selfWriteDepth--;
}
var rbHex = "";
for (var ri2 = 0; ri2 < u8w.length; ri2++) rbHex += u8w[ri2].toString(16).toUpperCase().padStart(2, "0");
return { ok: true, frameId: FRAME_ID, wrote: patchedW, offset: offWH, hex: rbHex };
}
if (cmd.op === "pointerScan") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var localPtr = stripOwnFramePrefix(cmd.id);
var recPtr = watchRefs.get(localPtr);
if (!recPtr) return { ok: false, error: "Entry not found in frame" };
var maxOffP = Math.max(0, Math.min(65536, Number(cmd.maxOffset) || 4096));
var pItems = [];
if (recPtr.kind === "wasm" || recPtr.kind === "ab" || recPtr.kind === "ta") {
var biPtr = getBufferForHit(recPtr);
if (!biPtr) return { ok: false, error: "Buffer detached" };
var targetOff = recPtr.off >>> 0;
var loOff = targetOff > maxOffP ? (targetOff - maxOffP) : 0;
var u32p = new Uint32Array(biPtr.buf, biPtr.byteOff, biPtr.byteLen >>> 2);
var prefP = recPtr.id.split("+0x")[0];
for (var pi = 0; pi < u32p.length && pItems.length < 120; pi++) {
var pval = u32p[pi];
if (pval >= loOff && pval <= targetOff && (pval & 3) === 0 && (pi << 2) !== targetOff) {
var pOff = pi << 2;
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_11 = """
var pLocalId = prefP + "+0x" + pOff.toString(16).toUpperCase() + ":u32";
if (!watchRefs.has(pLocalId)) {
watchRefs.set(pLocalId, { id: pLocalId, kind: recPtr.kind, bufIdx: recPtr.bufIdx, memRef: recPtr.memRef, abRef: recPtr.abRef, off: pOff, dt: "u32", len: 4, prev: pval, scale: 0 });
}
pItems.push({
ptrAddr: qualifyId(pLocalId),
pointsTo: "0x" + pval.toString(16).toUpperCase(),
offset: "+0x" + (targetOff - pval).toString(16).toUpperCase(),
region: prefP
});
}
}
// Level-2 WASM pointer chain pass: find pointers to the top level-1 pointer bases ([base + off1] + off2 -> target)
var l1Snap = pItems.slice(0, 12);
var l1Targets = [];
for (var l1i = 0; l1i < l1Snap.length; l1i++) {
var mL1 = /\+0x([0-9A-Fa-f]+):u32${'$'}/.exec(l1Snap[l1i].ptrAddr);
if (mL1) {
var l1Off = parseInt(mL1[1], 16) >>> 0;
l1Targets.push({ off: l1Off, lo: l1Off > 256 ? (l1Off - 256) : 0, off1Str: l1Snap[l1i].offset });
}
}
if (l1Targets.length > 0 && pItems.length < 120) {
var l2Added = 0;
for (var pi2 = 0; pi2 < u32p.length && l2Added < 20 && pItems.length < 120; pi2++) {
var pv2 = u32p[pi2];
if ((pv2 & 3) !== 0 || pv2 === 0) continue;
var p2Off = pi2 << 2;
for (var ti = 0; ti < l1Targets.length; ti++) {
var t1 = l1Targets[ti];
if (pv2 >= t1.lo && pv2 <= t1.off && p2Off !== t1.off && p2Off !== targetOff) {
var p2Id = prefP + "+0x" + p2Off.toString(16).toUpperCase() + ":u32";
if (!watchRefs.has(p2Id)) {
watchRefs.set(p2Id, { id: p2Id, kind: recPtr.kind, bufIdx: recPtr.bufIdx, memRef: recPtr.memRef, abRef: recPtr.abRef, off: p2Off, dt: "u32", len: 4, prev: pv2, scale: 0 });
}
pItems.push({
ptrAddr: qualifyId(p2Id),
pointsTo: "0x" + pv2.toString(16).toUpperCase(),
offset: "+0x" + (t1.off - pv2).toString(16).toUpperCase() + " -> " + t1.off1Str,
region: prefP + " (L2)"
});
l2Added++;
break;
}
}
}
}
return { ok: true, frameId: FRAME_ID, count: pItems.length, items: pItems };
}
if (recPtr.kind === "js") {
var targetObj = recPtr.objRef ? recPtr.objRef.deref() : null;
if (!targetObj) return { ok: false, error: "Object garbage-collected" };
var visP = new WeakSet();
var qP = [{ obj: window, path: "window", depth: 0 }];
var qH = 0, visN = 0;
while (qH < qP.length && visN < 12000 && pItems.length < 60) {
var cP = qP[qH++];
var oP = cP.obj;
if (!oP || (typeof oP !== "object" && typeof oP !== "function")) continue;
try { if (visP.has(oP)) continue; visP.add(oP); } catch (_) { continue; }
visN++;
if (cP.depth > 0 && isSkippedBuiltinObject(oP)) continue;
var ksP;
try { ksP = cP.depth <= 2 ? Object.getOwnPropertyNames(oP) : Object.keys(oP); } catch (_) { continue; }
for (var kpi = 0; kpi < Math.min(ksP.length, 250) && pItems.length < 60; kpi++) {
var kk = ksP[kpi];
if (SKIP_KEYS.has(kk) || INTERNAL_KEY_RE.test(kk)) continue;
var vv;
try { vv = oP[kk]; } catch (_) { continue; }
var fullP = cP.depth === 0 ? kk : (cP.path + "." + kk);
if (vv === targetObj) {
pItems.push({ ptrAddr: "js:" + fullP, pointsTo: recPtr.id, offset: "." + String(recPtr.key), region: "JS Ref" });
} else if (vv && typeof vv === "object" && cP.depth < 7 && !SKIP_SUBTREE_KEYS.has(kk)) {
try { if (!visP.has(vv)) qP.push({ obj: vv, path: fullP, depth: cP.depth + 1 }); } catch (_) {}
}
}
}
return { ok: true, frameId: FRAME_ID, count: pItems.length, items: pItems };
}
return { ok: false, error: "Pointer scan supports WASM / Buffer / JS objects" };
}
if (cmd.op === "peekStruct") {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var localP = stripOwnFramePrefix(cmd.id);
var recP = watchRefs.get(localP);
if (!recP) return { ok: false, error: "Entry not found in frame" };
if (recP.kind === "js") {
var objP = recP.objRef ? recP.objRef.deref() : null;
if (!objP) return { ok: false, error: "Object garbage-collected" };
var jsFields = [];
var ksObj = [];
try { ksObj = Object.getOwnPropertyNames(objP); } catch (_) { try { ksObj = Object.keys(objP); } catch (_2) {} }
var parentBase = recP.id.slice(0, Math.max(3, recP.id.lastIndexOf(".")));
for (var ji = 0; ji < Math.min(ksObj.length, 64); ji++) {
var jk = ksObj[ji];
if (INTERNAL_KEY_RE.test(jk) || SENSITIVE_KEY_RE.test(jk)) continue;
var jv;
try { jv = objP[jk]; } catch (_) { continue; }
if (typeof jv === "number" || (typeof jv === "string" && jv.length <= 48)) {
var jdt = typeof jv === "number" ? (Number.isInteger(jv) ? "i32" : "f64") : "str";
var jLocalId = parentBase + "." + jk;
if (!watchRefs.has(jLocalId)) {
watchRefs.set(jLocalId, { id: jLocalId, kind: "js", objRef: mkRef(objP), key: jk, dt: jdt, prev: jv });
}
jsFields.push({
addr: qualifyId(jLocalId),
delta: "." + jk,
type: jdt,
val: formatVal(jv, jdt),
i32: typeof jv === "number" ? String(Math.round(jv)) : jv,
u32: typeof jv === "number" ? String(jv >>> 0) : "",
f32: typeof jv === "number" ? formatVal(jv, "f64") : ""
});
}
}
return { ok: true, frameId: FRAME_ID, fields: jsFields };
}
if (recP.kind !== "wasm" && recP.kind !== "ta" && recP.kind !== "ab") {
return { ok: false, error: "Struct peek supports WASM / Buffer / JS" };
}
var biP = getBufferForHit(recP);
if (!biP) return { ok: false, error: "Buffer detached" };
var rad = Math.max(32, Math.min(256, Number(cmd.radius) || 64)) & ~3;
var baseP = recP.off & ~3;
var startP = Math.max(0, baseP - rad);
var endP = Math.min(biP.byteLen, baseP + rad + 4) & ~3;
var dvP = new DataView(biP.buf, biP.byteOff, biP.byteLen);
var fields = [];
var lblPref = recP.id.split("+0x")[0];
for (var po = startP; po + 4 <= endP; po += 4) {
var delta = po - baseP;
var iv = dvP.getInt32(po, true);
var uv = dvP.getUint32(po, true);
var fv = dvP.getFloat32(po, true);
if (delta !== 0 && iv === 0) continue;
var looksF = Number.isFinite(fv) && Math.abs(fv) >= 0.001 && Math.abs(fv) <= 1e7 && Math.abs(iv) > 100000000;
var fType = looksF ? "f32" : "i32";
var fLocalId = lblPref + "+0x" + po.toString(16).toUpperCase() + ":" + fType;
if (!watchRefs.has(fLocalId)) {
watchRefs.set(fLocalId, {
id: fLocalId, kind: recP.kind, bufIdx: recP.bufIdx, memRef: recP.memRef, abRef: recP.abRef,
off: po, dt: fType, len: 4, prev: looksF ? fv : iv, scale: 0
});
}
fields.push({
addr: qualifyId(fLocalId),
delta: (delta < 0 ? "-0x" : "+0x") + Math.abs(delta).toString(16).toUpperCase(),
type: fType,
val: looksF ? formatVal(fv, "f32") : String(iv),
i32: String(iv),
u32: String(uv),
f32: (Number.isFinite(fv) && Math.abs(fv) <= 1e9) ? formatVal(fv, "f32") : "NaN"
});
}
return { ok: true, frameId: FRAME_ID, fields: fields };
}
if (cmd.op === "regions") {
var memsR = liveWasmEntries();
var regs = [];
var totalKb = 0;
var fTag = IS_TOP ? "" : ("[" + FRAME_ID + "] ");
var engTag = detectEngines().join("/");
var prefixLbl = engTag ? (fTag + engTag + " · ") : fTag;
for (var rmi = 0; rmi < memsR.length; rmi++) {
var kb = Math.round(memsR[rmi].mem.buffer.byteLength / 1024);
totalKb += kb;
var isSh = isSharedBuf(memsR[rmi].mem.buffer);
regs.push({ start: qualifyId("wasm#" + memsR[rmi].id), end: "0x" + memsR[rmi].mem.buffer.byteLength.toString(16).toUpperCase(), kb: kb, perms: isSh ? "rw-sab-wasm" : "rw-wasm", label: prefixLbl + "WebAssembly.Memory #" + memsR[rmi].id });
}
var seenR = new WeakSet();
for (var rmi2 = 0; rmi2 < memsR.length; rmi2++) seenR.add(memsR[rmi2].mem.buffer);
var rawR = liveRawBuffers(seenR);
for (var rbi = 0; rbi < Math.min(rawR.length, 60); rbi++) {
var bkb = Math.max(1, Math.round(rawR[rbi].byteLength / 1024));
totalKb += bkb;
var shB = isSharedBuf(rawR[rbi]);
regs.push({ start: qualifyId("buf#" + rbi), end: "0x" + rawR[rbi].byteLength.toString(16).toUpperCase(), kb: bkb, perms: shB ? "rw-sab" : "rw-buf", label: prefixLbl + (shB ? "SharedArrayBuffer #" : "ArrayBuffer #") + rbi });
}
for (var tai = 0; tai < Math.min(taRegistry.length, 40); tai++) {
var taObj = taRegistry[tai].deref();
if (taObj) {
try {
var tLen = taObj.byteLength;
var tkb = Math.max(1, Math.round(tLen / 1024));
var tName = "TypedArray";
try { tName = taObj.constructor && taObj.constructor.name ? taObj.constructor.name : "TypedArray"; } catch (_) {}
totalKb += tkb;
regs.push({ start: qualifyId("ta#" + tai), end: "0x" + tLen.toString(16).toUpperCase(), kb: tkb, perms: "rw-ta", label: prefixLbl + tName });
} catch (_) {}
}
}
return { ok: true, frameId: FRAME_ID, count: regs.length, totalKb: totalKb, workerCount: liveWorkerCount(), engines: detectEngines(), regions: regs };
}
if (cmd.op === "scanPhysics") return handleScanPhysics(cmd);
if (cmd.op === "probePhysics") return handleProbePhysics(cmd);
if (cmd.op === "analyzeProtection") return handleAnalyzeProtection(cmd);
if (cmd.op === "traceValueFlow") return handleTraceValueFlow(cmd);
if (cmd.op === "clickPlay") return handleClickPlay();
if (cmd.op === "liveAudit") return handleLiveAudit(cmd);
return { ok: false, error: "Unknown op" };
} catch (e) {
return { ok: false, error: String(e && e.message ? e.message : e) };
} finally {
internalOpDepth--;
}
}
function relayToChildFrames(packet) {
try {
var fc = window.frames ? window.frames.length : 0;
for (var i = 0; i < fc && i < 32; i++) {
try { window.frames[i].postMessage(packet, "*"); } catch (_) {}
}
} catch (_) {}
}
function emitFrameAck(reqId, childCount) {
try {
if (window.FableHybridBridge && typeof window.FableHybridBridge.onFrameMemAck === "function") {
window.FableHybridBridge.onFrameMemAck(String(reqId), FRAME_ID, childCount | 0);
} else if (!IS_TOP && window.top) {
window.top.postMessage({ __mch: CH, __mack: String(reqId), __mfid: FRAME_ID, __mc: childCount | 0 }, "*");
}
} catch (_) {}
}
function emitFrameResult(reqId, out) {
try {
var payload = JSON.stringify(out);
if (window.FableHybridBridge && typeof window.FableHybridBridge.onFrameMemResult === "function") {
window.FableHybridBridge.onFrameMemResult(String(reqId), FRAME_ID, payload);
} else if (!IS_TOP && window.top) {
window.top.postMessage({ __mch: CH, __mres: String(reqId), __mfid: FRAME_ID, __mp: payload }, "*");
}
} catch (_) {}
}
window.addEventListener("message", function(ev) {
try {
var d = ev && ev.data;
if (!d || typeof d !== "object" || d.__mch !== CH) return;
if (typeof ev.stopImmediatePropagation === "function") ev.stopImmediatePropagation();
if (IS_TOP && d.__mack) {
if (window.FableHybridBridge && typeof window.FableHybridBridge.onFrameMemAck === "function") {
window.FableHybridBridge.onFrameMemAck(String(d.__mack), String(d.__mfid || ""), Number(d.__mc) || 0);
}
return;
}
if (IS_TOP && d.__mres) {
if (window.FableHybridBridge && typeof window.FableHybridBridge.onFrameMemResult === "function") {
window.FableHybridBridge.onFrameMemResult(String(d.__mres), String(d.__mfid || ""), String(d.__mp || ""));
}
return;
}
if (!d.__mreq) return;
var childCnt = 0;
try { childCnt = window.frames ? window.frames.length : 0; } catch (_) {}
relayToChildFrames(d);
if (IS_TOP) return;
var cmdObj = d.cmd || { op: "ping" };
if (cmdObj.targetFrame && cmdObj.targetFrame !== FRAME_ID) return;
emitFrameAck(d.__mreq, childCnt);
var out = handleCmd(cmdObj);
if (out && out.skippedFrame) return;
emitFrameResult(d.__mreq, out);
} catch (_) {}
}, true);
window.addEventListener(CH, function(ev) {
var d = ev && ev.detail;
if (!d) return;
if (typeof d === "string") {
var parsed = null;
try { parsed = (origJsonParse || JSON.parse)(d); } catch (_) {}
var resObj = parsed ? handleCmd(parsed) : { ok: false, error: "Bad cmd" };
try { window.dispatchEvent(new CustomEvent(CH + "_ret", { detail: JSON.stringify(resObj) })); } catch (_) {}
return;
}
if (typeof d === "object" && d.box) {
if (IS_TOP && d.__mreq) {
var cleanCmd = {};
for (var ck in d) {
if (ck !== "box" && ck !== "__mreq") cleanCmd[ck] = d[ck];
}
relayToChildFrames({ __mch: CH, __mreq: d.__mreq, cmd: cleanCmd });
}
d.box.ok = true;
d.box.out = handleCmd(d);
}
}, false);
function syncFrozenGroupPeers(groupId, skipLocalId) {
if (!groupId) return;
frozenMap.forEach(function(peerFe, peerId) {
if (peerId === skipLocalId || peerFe.groupId !== groupId || !peerFe.rec) return;
try {
if (peerFe.rule === "eq") {
var dPeer = (peerFe.rec.kind === "wasm" || peerFe.rec.kind === "ta" || peerFe.rec.kind === "ab") && peerFe.targetBytes
? binaryBytesDiffer(peerFe.rec, peerFe.targetBytes) : true;
if (dPeer) writeHitValue(peerFe.rec, peerFe.valStr, true);
}
} catch (_) {}
});
}
var PHYS_MOVE_RE = /(^|_)(move|walk|run|sprint|max|base|player|hero|car|bike|ship|fly|swim|climb|dash|boost|roll)?_?(speed|maxspeed|maxvel|thrust|pace)(mul|mult|factor|cap|limit)?${'$'}/i;
var PHYS_VEL_RE = /(^|_)(vel|velocity|linvel|linearvel|vx|vy|vz|velx|vely|velz|dx|dy|dz|speedx|speedy|speedz)${'$'}/i;
var PHYS_POS_RE = /(^|_)(pos|position|posx|posy|posz|coord|transform|location)${'$'}/i;
var PHYS_GRAV_RE = /(^|_)(grav|gravity|gravityscale|fallspeed|maxfall|terminalvel|downforce)${'$'}/i;
var PHYS_JUMP_RE = /(^|_)(jump|jumpforce|jumpspeed|jumpvel|jumppower|jumpheight|hopforce|impulse)${'$'}/i;
var PHYS_ACCEL_RE = /(^|_)(accel|acceleration|decel|friction|drag|damping|aircontrol|steer|steering|turnspeed|rotspeed|torque|grip|traction)${'$'}/i;
var PHYS_TIME_RE = /(^|_)(timescale|dt|deltatime|fixeddt|fixeddeltatime|simspeed|gamespeed|animspeed|playbackrate|timestep)${'$'}/i;
var PHYS_UI_RE = /(ui|hud|label|text|display|slider|tooltip|meter|gauge|bar|dom)/i;
function classifyPhysicsKey(keyName, fullPath) {
var k = String(keyName || "");
var p = String(fullPath || "");
var isUi = PHYS_UI_RE.test(p) || PHYS_UI_RE.test(k);
if (PHYS_GRAV_RE.test(k)) return { cat: "gravity", role: "Gravity", score: isUi ? 35 : 94, uiLike: isUi ? 80 : 6 };
if (PHYS_JUMP_RE.test(k)) return { cat: "jump", role: "Jump Force", score: isUi ? 35 : 92, uiLike: isUi ? 80 : 6 };
if (PHYS_VEL_RE.test(k)) return { cat: "velocity", role: "Velocity", score: isUi ? 30 : 91, uiLike: isUi ? 78 : 8 };
if (PHYS_MOVE_RE.test(k)) return { cat: "move_speed", role: isUi ? "UI Speed Value" : "Movement Speed", score: isUi ? 32 : 93, uiLike: isUi ? 82 : 7 };
if (PHYS_ACCEL_RE.test(k)) return { cat: "accel_drag", role: "Accel / Friction", score: isUi ? 30 : 88, uiLike: isUi ? 78 : 10 };
if (PHYS_TIME_RE.test(k)) return { cat: "time_scale", role: /anim|playback/i.test(k) ? "Animation Speed" : "Time Scale", score: isUi ? 30 : 86, uiLike: isUi ? 75 : 12 };
if (PHYS_POS_RE.test(k)) return { cat: "position", role: "Position", score: isUi ? 25 : 80, uiLike: isUi ? 80 : 10 };
return null;
}
function handleScanPhysics(cmd) {
var t0 = Date.now();
var deadline = t0 + Math.max(800, Math.min(8000, Number(cmd.timeoutMs) || 3500));
var maxRet = Math.max(10, Math.min(200, Number(cmd.maxReturn) || 80));
var items = [];
var vectors = [];
var seenIds = new _NSet();
var visited = new WeakSet();
var PHYS_SKIP_RE = /(?:^|[:.\[\]_\-])(__next_data__|adsbygoogle|googlesyndication|prebid|pbjs|onetrust|cookiebot|sentry|datadog|intercom|hotjar|datalayer|fbq|_hjsettings|__react_devtools)(?:${'$'}|[.\[\]_\-\d])/i;
var queue = [{ obj: window, path: "window", depth: 0 }];
try { seedEngineAndFrameworkRoots(window, queue, visited); } catch (_) {}
for (var pci = 0; pci < closureObjRefs.length && pci < 80; pci++) {
try {
var pco = closureObjRefs[pci].deref();
if (pco && !visited.has(pco) && !isSkippedBuiltinObject(pco)) queue.push({ obj: pco, path: "closure#" + pci, depth: 1 });
} catch (_) {}
}
var qHead = 0, visitedCnt = 0;
while (qHead < queue.length && visitedCnt < 16000 && items.length < maxRet * 2) {
if ((visitedCnt & 511) === 0 && Date.now() >= deadline) break;
var cur = queue[qHead++];
var obj = cur.obj;
if (!obj || (typeof obj !== "object" && typeof obj !== "function")) continue;
try { if (visited.has(obj)) continue; visited.add(obj); } catch (_) { continue; }
visitedCnt++;
if (cur.depth > 0 && isSkippedBuiltinObject(obj)) continue;
var keys = [];
try { keys = cur.depth <= 2 ? Object.getOwnPropertyNames(obj) : Object.keys(obj); } catch (_) { continue; }
// Vector detection on objects containing {x, y[, z]} or {vx, vy[, vz]}
if (cur.depth > 0 && keys.length <= 24) {
try {
var hasXY = typeof obj.x === "number" && typeof obj.y === "number" && Number.isFinite(obj.x) && Number.isFinite(obj.y);
var hasVXY = typeof obj.vx === "number" && typeof obj.vy === "number" && Number.isFinite(obj.vx) && Number.isFinite(obj.vy);
var pLower = cur.path.toLowerCase();
var isPhysVecParent = /(vel|velocity|pos|position|speed|accel|force|grav|move|player|hero|body|rigid|ship|car)/i.test(pLower);
if ((hasXY && isPhysVecParent) || hasVXY) {
var axes = hasVXY ? (typeof obj.vz === "number" ? ["vx", "vy", "vz"] : ["vx", "vy"]) : (typeof obj.z === "number" ? ["x", "y", "z"] : ["x", "y"]);
var vecRole = (hasVXY || /vel|speed/i.test(pLower)) ? "Velocity Vector" : (/accel|force/i.test(pLower) ? "Accel Vector" : (/grav/i.test(pLower) ? "Gravity Vector" : "Position Vector"));
var vecLabel = cur.path + "(" + axes.join(",") + ")";
var compIds = [];
var valsStr = [];
for (var ai = 0; ai < axes.length; ai++) {
var ak = axes[ai];
var av = obj[ak];
if (typeof av !== "number" || !Number.isFinite(av)) continue;
var cid = "js:" + cur.path + "." + ak;
var cdt = Number.isInteger(av) ? "i32" : "f64";
if (!watchRefs.has(cid)) watchRefs.set(cid, { id: cid, kind: "js", objRef: mkRef(obj), key: ak, dt: cdt, prev: av });
compIds.push(qualifyId(cid));
valsStr.push(ak + "=" + formatVal(av, cdt));
if (!seenIds.has(cid) && items.length < maxRet * 2) {
seenIds.add(cid);
items.push({
addr: qualifyId(cid), val: formatVal(av, cdt), type: cdt, kind: "js",
category: hasVXY || /vel/i.test(pLower) ? "velocity" : "position",
role: vecRole + " (" + ak + ")", vecGroup: vecLabel,
confidenceScore: 92, uiOnlyLikelihood: 6,
evidence: "Grouped " + axes.length + "D vector: " + valsStr.join(", ")
});
}
}
if (compIds.length >= 2 && vectors.length < 30) {
vectors.push({ group: vecLabel, role: vecRole, display: valsStr.join("  "), addrs: compIds });
}
}
} catch (_) {}
}
var maxPhKeys = cur.depth === 0 ? keys.length : Math.min(keys.length, 220);
for (var ki = 0; ki < maxPhKeys && items.length < maxRet * 2; ki++) {
var k = keys[ki];
if (SKIP_KEYS.has(k) || INTERNAL_KEY_RE.test(k) || SENSITIVE_KEY_RE.test(k)) continue;
if (cur.depth === 0 && PHYS_SKIP_RE.test(k)) continue;
if (k.length > 2 && k[0] === "o" && k[1] === "n" && k[2] >= "a" && k[2] <= "z") continue;
var v;
try { v = obj[k]; } catch (_) { continue; }
var fullP = cur.depth === 0 ? k : (cur.path + "." + k);
if (typeof v === "number" && Number.isFinite(v)) {
var cls = classifyPhysicsKey(k, fullP);
if (cls && !isWebsiteChromePath(fullP)) {
var lid = "js:" + fullP;
if (!seenIds.has(lid)) {
seenIds.add(lid);
var dtp = Number.isInteger(v) ? "i32" : "f64";
if (!watchRefs.has(lid)) watchRefs.set(lid, { id: lid, kind: "js", objRef: mkRef(obj), key: k, dt: dtp, prev: v });
var pEntry = {
addr: qualifyId(lid), val: formatVal(v, dtp), type: dtp, kind: "js",
category: cls.cat, role: cls.role, vecGroup: "",
confidenceScore: cls.score, uiOnlyLikelihood: cls.uiLike,
tier: cls.uiLike >= 65 ? "ui_clue" : "physics_candidate",
evidence: "Matched physics field " + k + " = " + formatVal(v, dtp)
};
if (cls.uiLike < 65) items.push(pEntry);
}
}
} else if (v && typeof v === "object" && cur.depth < 8 && !SKIP_SUBTREE_KEYS.has(k)) {
if (PHYS_SKIP_RE.test(fullP) || isSkippedBuiltinObject(v)) continue;
try { if (!visited.has(v)) queue.push({ obj: v, path: fullP, depth: cur.depth + 1 }); } catch (_) {}
}
}
}
// Bounded WASM float32 scan for standard physics gravity constants (-9.81, -9.8, -19.62, -20.0, 9.81) + nearby speed/velocity struct fields
var memsPh = liveWasmEntries();
var gravTargets = [-9.81, -9.8, -19.62, 9.81];
for (var mIdx = 0; mIdx < memsPh.length && items.length < maxRet * 2 && Date.now() < deadline; mIdx++) {
var mbPh = memsPh[mIdx].mem.buffer;
var scanLim = Math.min(mbPh.byteLength, 4 * 1024 * 1024) >>> 2;
var f32Ph = new Float32Array(mbPh, 0, scanLim);
for (var fi = 0; fi < scanLim && items.length < maxRet * 2; fi++) {
if ((fi & 65535) === 0 && Date.now() >= deadline) break;
var fv = f32Ph[fi];
if (fv < -20.05 || fv > 9.86 || fv === 0 || !(fv === fv)) continue;
var isGrav = false;
for (var gi = 0; gi < gravTargets.length; gi++) {
if (Math.abs(fv - gravTargets[gi]) <= 0.008) { isGrav = true; break; }
}
if (isGrav) {
var offB = fi << 2;
var wid = "wasm#" + memsPh[mIdx].id + "+0x" + offB.toString(16).toUpperCase() + ":f32";
if (!seenIds.has(wid)) {
seenIds.add(wid);
if (!watchRefs.has(wid)) {
watchRefs.set(wid, { id: wid, kind: "wasm", bufIdx: memsPh[mIdx].id, memRef: memsPh[mIdx].ref, abRef: null, off: offB, dt: "f32", len: 4, prev: fv, scale: 0 });
}
items.push({
addr: qualifyId(wid), val: formatVal(fv, "f32"), type: "f32", kind: "wasm",
category: "gravity", role: "WASM Gravity Constant", vecGroup: "",
confidenceScore: 86, uiOnlyLikelihood: 4,
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_12 = """
evidence: "WASM f32 physics gravity signature (" + formatVal(fv, "f32") + ")"
});
}
}
}
}
items.sort(function(a, b) { return b.confidenceScore - a.confidenceScore; });
return {
ok: true, frameId: FRAME_ID, total: items.length, elapsedMs: Date.now() - t0,
engines: detectEngines(), vectors: vectors, items: items.slice(0, maxRet)
};
}
function handleProbePhysics(cmd) {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var loc = stripOwnFramePrefix(cmd.id);
var rec = watchRefs.get(loc);
if (!rec) return { ok: false, error: "Entry not found in frame" };
var rd0 = readHitCurrent(rec);
if (!rd0.ok || typeof rd0.val !== "number" || !Number.isFinite(rd0.val)) {
return { ok: false, error: "Physics probe requires a live numeric value" };
}
var origVal = rd0.val;
var cl = classifyHitAuthority(rec);
var leafKey = rec.kind === "js" ? String(rec.key || "") : loc;
var pCls = classifyPhysicsKey(leafKey, loc);
var uiLike = (rec.kind === "dom" || cl.role === "ui") ? 92 : (pCls ? pCls.uiLike : 25);
var posCorr = 0, accelCorr = 0;
var siblingSnaps = [];
if (rec.kind === "js" && rec.objRef) {
var pObj = rec.objRef.deref();
if (pObj) {
try {
var ks = Object.keys(pObj).slice(0, 32);
for (var i = 0; i < ks.length; i++) {
var k = ks[i];
if (k === rec.key) continue;
var sv = pObj[k];
if (typeof sv === "number" && Number.isFinite(sv)) {
siblingSnaps.push({ obj: pObj, key: k, before: sv });
} else if (sv && typeof sv === "object") {
["x", "y", "z", "vx", "vy", "vz", "speed"].forEach(function(ak) {
try { if (typeof sv[ak] === "number" && Number.isFinite(sv[ak])) siblingSnaps.push({ obj: sv, key: ak, before: sv[ak], sub: k }); } catch (_) {}
});
}
}
} catch (_) {}
}
}
var delta = Math.abs(origVal) < 0.5 ? 1.5 : (origVal * 0.25);
var probeVal = origVal + delta;
var writable = writeHitValue(rec, String(probeVal), true);
var rd1 = readHitCurrent(rec);
var accepted = writable && rd1.ok && typeof rd1.val === "number" && Math.abs(rd1.val - probeVal) <= Math.max(0.05, Math.abs(delta) * 0.15);
var restoredImm = writable && rd1.ok && typeof rd1.val === "number" && Math.abs(rd1.val - origVal) <= 0.01;
var coupledPos = 0, coupledAccel = 0, coupledUi = 0;
for (var si = 0; si < siblingSnaps.length; si++) {
try {
var nv = siblingSnaps[si].obj[siblingSnaps[si].key];
if (typeof nv === "number" && Math.abs(nv - siblingSnaps[si].before) > 1e-5) {
var sk = String(siblingSnaps[si].sub || siblingSnaps[si].key);
if (/pos|x|y|z|vel|speed/i.test(sk)) coupledPos++;
else if (/accel|grav|jump|drag/i.test(sk)) coupledAccel++;
else if (PHYS_UI_RE.test(sk)) coupledUi++;
}
} catch (_) {}
}
// Also check kinematic sibling structure even without immediate setter side-effect
var hasPosSib = siblingSnaps.some(function(x) { return /^(x|y|z|pos|posx|posy|posz)${'$'}/i.test(x.key) || /pos/i.test(String(x.sub || "")); });
var hasVelSib = siblingSnaps.some(function(x) { return /^(vx|vy|vz|vel|velx|vely|velz|speed)${'$'}/i.test(x.key) || /vel/i.test(String(x.sub || "")); });
var hasAccelSib = siblingSnaps.some(function(x) { return /accel|grav|jump|drag|friction/i.test(x.key); });
if (writable) writeHitValue(rec, String(origVal), true);
if (coupledPos > 0) posCorr = 94;
else if (pCls && (pCls.cat === "move_speed" || pCls.cat === "velocity") && (hasPosSib || hasVelSib)) posCorr = 88;
else if (pCls && pCls.cat === "position" && hasVelSib) posCorr = 90;
else if (pCls && (pCls.cat === "gravity" || pCls.cat === "jump")) posCorr = 76;
else if (rec.kind === "wasm" && rec.dt === "f32") posCorr = 68;
else posCorr = uiLike >= 70 ? 8 : 42;
if (coupledAccel > 0) accelCorr = 92;
else if (pCls && (pCls.cat === "accel_drag" || pCls.cat === "gravity" || pCls.cat === "jump")) accelCorr = 86;
else if (hasAccelSib) accelCorr = 54;
else accelCorr = 18;
if (coupledPos > 0) uiLike = Math.min(uiLike, 5);
if (rec.kind === "dom" && cl.role === "ui" && coupledPos === 0) { uiLike = 95; posCorr = 4; accelCorr = 2; }
var roleOut = uiLike >= 75 ? "UI-Only Value" : (pCls ? pCls.role : (rec.dt === "f32" || rec.dt === "f64" ? "Physics Float" : "Gameplay Scalar"));
var conf = !writable ? "Low" : (uiLike >= 75 ? "Low" : ((posCorr >= 80 || accelCorr >= 80) ? "High" : (posCorr >= 55 ? "Medium" : "Low")));
var evParts = [];
if (uiLike >= 75) evParts.push("UI-only display value (does not drive movement)");
else {
evParts.push("Pos corr " + posCorr + "%, Accel corr " + accelCorr + "%");
if (coupledPos > 0) evParts.push("coupled to " + coupledPos + " kinematic field(s)");
else if (hasPosSib || hasVelSib) evParts.push("shares player physics object with pos/vel");
}
if (restoredImm) evParts.push("reverted immediately by game");
return {
ok: true, frameId: FRAME_ID, addr: cmd.id, role: roleOut,
posCorrelation: posCorr, accelCorrelation: accelCorr, uiOnlyLikelihood: uiLike,
writable: writable, accepted: accepted, restoredByGame: restoredImm,
confidence: conf, evidence: evParts.join(" · ")
};
}
function handleAnalyzeProtection(cmd) {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var loc = stripOwnFramePrefix(cmd.id);
var rec = watchRefs.get(loc);
if (!rec) return { ok: false, error: "Entry not found in frame" };
var rd0 = readHitCurrent(rec);
if (!rd0.ok) return { ok: false, error: "Target unreadable or detached" };
var origVal = rd0.val;
var cl = classifyHitAuthority(rec);
var fe = frozenMap.get(loc);
var rewritesPerSec = fe ? (fe.ratePerSec || 0) : 0;
var likelyServer = fe ? (fe.status === "externally_restored" || (fe.delayedReverts || 0) >= 5) : false;
var readOnly = false;
var roReason = "";
if (rec.kind === "js" && rec.objRef) {
var o = rec.objRef.deref();
if (o) {
try {
if (Object.isFrozen(o)) { readOnly = true; roReason = "Object.freeze() locked container"; }
var ch = findPropertyDescriptorChain(o, rec.key);
if (ch && ch.desc) {
if ("value" in ch.desc && ch.desc.writable === false) { readOnly = true; roReason = "Property descriptor writable=false"; }
else if (typeof ch.desc.get === "function" && typeof ch.desc.set !== "function") { readOnly = true; roReason = "Getter-only computed property (no setter)"; }
}
} catch (_) {}
}
} else if (rec.kind === "dom" && rec.elRef) {
var el = rec.elRef.deref();
if (el && (el.readOnly || el.disabled)) { readOnly = true; roReason = "DOM input is readOnly/disabled"; }
}
var mirrorCount = 0;
var nearbyMirrors = 0;
var suspectChecksum = false;
var isNum = typeof origVal === "number" && Number.isFinite(origVal);
if (isNum) {
watchRefs.forEach(function(pr, pid) {
if (pid === loc) return;
var prd = readHitCurrent(pr);
if (prd.ok && typeof prd.val === "number" && Math.abs(prd.val - origVal) <= 0.01) mirrorCount++;
});
if (rec.kind === "js" && rec.objRef) {
var po = rec.objRef.deref();
if (po) {
try {
var pks = Object.keys(po);
for (var i = 0; i < pks.length && i < 64; i++) {
var pk = pks[i];
if (pk === rec.key) continue;
var pv = po[pk];
if (typeof pv === "number" && Math.abs(pv - origVal) <= 0.01) nearbyMirrors++;
if (/backup|shadow|checksum|hash|verify|guard|enc|xor|prev|mirror/i.test(pk)) suspectChecksum = true;
}
} catch (_) {}
}
} else if (rec.kind === "wasm" || rec.kind === "ab" || rec.kind === "ta") {
var bi = getBufferForHit(rec);
if (bi && rec.off >= 0 && rec.off + 4 <= bi.byteLen) {
var dvA = new DataView(bi.buf, bi.byteOff, bi.byteLen);
var s0 = Math.max(0, (rec.off - 64) & ~3);
var e0 = Math.min(bi.byteLen - 4, rec.off + 64);
for (var ofA = s0; ofA <= e0; ofA += 4) {
if (ofA === rec.off) continue;
if (Math.abs(dvA.getInt32(ofA, true) - origVal) <= 0.01) nearbyMirrors++;
}
}
}
}
var writable = false;
var restoredImm = false;
var propGame = 0;
if (!readOnly) {
var probeV = isNum ? (origVal + 1) : (String(origVal) + "_p");
var peerSnap = [];
if (isNum) {
watchRefs.forEach(function(pr2, pid2) {
if (pid2 === loc || peerSnap.length >= 16) return;
var prd2 = readHitCurrent(pr2);
if (prd2.ok && typeof prd2.val === "number" && Math.abs(prd2.val - origVal) <= 0.01) {
peerSnap.push({ rec: pr2, role: classifyHitAuthority(pr2).role });
}
});
}
writable = writeHitValue(rec, String(probeV), true);
var rd1 = readHitCurrent(rec);
if (writable && rd1.ok) {
restoredImm = isNum ? (Math.abs(Number(rd1.val) - origVal) <= 0.01) : (String(rd1.val) === String(origVal));
for (var ppi = 0; ppi < peerSnap.length; ppi++) {
var pNow = readHitCurrent(peerSnap[ppi].rec);
if (pNow.ok && typeof pNow.val === "number" && Math.abs(pNow.val - probeV) <= 0.01 && peerSnap[ppi].role !== "ui") propGame++;
}
writeHitValue(rec, String(origVal), true);
}
}
var verdict = "writable-stable";
var explanation = "Writable local game value; accepts changes cleanly";
var recommendation = "Edit directly or lock with Freeze";
if (readOnly || !writable) {
verdict = "read-only";
explanation = roReason || "Target rejected write (read-only)";
recommendation = "Trace backing variable or scan WASM/TypedArrays instead";
} else if (likelyServer) {
verdict = "likely-server-restored";
explanation = "Value holds briefly then reverts externally (server/authoritative sync)";
recommendation = "Local edits are visual only; server controls this value";
} else if (restoredImm || rewritesPerSec >= 8) {
verdict = "rewritten-by-local-loop";
explanation = restoredImm ? "Value reverted immediately after probe (setter guard or local loop)" : ("Local game loop rewriting at " + rewritesPerSec + "/s");
recommendation = (nearbyMirrors > 0 || mirrorCount > 0) ? "Use Find Same -> Set+Link & Lock All to sync all local copies" : "Use Adaptive Freeze (MAX) or Find Same to locate upstream source";
} else if ((cl.role === "ui" || cl.role === "ui_state") && propGame > 0) {
verdict = "ui-authoritative";
explanation = "UI control directly propagates into gameplay state (" + propGame + " linked target)";
recommendation = "Safe to edit or freeze this UI value directly";
} else if (cl.role === "ui") {
verdict = "display-only-ui";
explanation = "Display-only UI text with no gameplay propagation";
recommendation = "Tap Find Same to locate the real underlying gameplay variable";
} else if (nearbyMirrors > 0 || suspectChecksum || mirrorCount > 0) {
verdict = "linked-copies-suspected";
explanation = "Found " + (nearbyMirrors + mirrorCount) + " matching local copy/copies" + (suspectChecksum ? " + backup/shadow key nearby" : "");
recommendation = "Use Find Same -> Set+Link + Lock All so linked copies stay synchronized";
}
return {
ok: true, frameId: FRAME_ID, addr: cmd.id, verdict: verdict,
explanation: explanation, recommendation: recommendation,
writable: writable, readOnly: readOnly || !writable,
restoredImmediately: restoredImm, mirrorCount: mirrorCount,
nearbyMirrors: nearbyMirrors, suspectChecksum: suspectChecksum,
rewritesPerSec: rewritesPerSec, isUiOnly: verdict === "display-only-ui",
likelyServerRestored: likelyServer
};
}
function extractVisibleNumericHints() {
var found = [];
var seen = new _NSet();
try {
var nodes = document.querySelectorAll("input,span,div,p,b,strong,td,button,label,svg text");
var lim = Math.min(nodes.length, 450);
for (var i = 0; i < lim && found.length < 3; i++) {
var el = nodes[i];
if (el.children && el.children.length > 0 && el.tagName !== "INPUT") continue;
if (el.closest && el.closest("nav,header,footer")) continue;
var txt = (el.tagName === "INPUT" ? String(el.value || "") : String(el.textContent || "")).trim();
if (!txt || txt.length > 16) continue;
var m = /^-?\d+(?:[.,]\d+)?${'$'}/.exec(txt.replace(/,/g, ""));
if (!m) continue;
var n = Number(m[0]);
if (Number.isFinite(n) && Math.abs(n) >= 10 && Math.abs(n) <= 1e9 && !seen.has(n)) {
seen.add(n);
found.push(String(n));
}
}
} catch (_) {}
return found;
}
function handleLiveAudit(cmd) {
var t0 = Date.now();
var eng = detectEngines();
var mems = liveWasmEntries();
var seenB = new WeakSet();
var sabCnt = 0;
for (var i = 0; i < mems.length; i++) {
seenB.add(mems[i].mem.buffer);
if (isSharedBuf(mems[i].mem.buffer)) sabCnt++;
}
var rawB = liveRawBuffers(seenB);
for (var j = 0; j < rawB.length; j++) if (isSharedBuf(rawB[j])) sabCnt++;
var queries = [];
for (var ci = 0; ci < canvasHudNums.length && queries.length < 2; ci++) queries.push(canvasHudNums[ci]);
var domHints = extractVisibleNumericHints();
for (var di = 0; di < domHints.length && queries.length < 4; di++) {
if (queries.indexOf(domHints[di]) === -1) queries.push(domHints[di]);
}
if (queries.indexOf("100") === -1) queries.push("100");
if (queries.indexOf("1") === -1) queries.push("1");
var bestRes = null;
var usedQ = queries[0] || "100";
for (var qi = 0; qi < Math.min(queries.length, 4); qi++) {
var q = queries[qi];
var sr = handleCmd({ op: "firstScan", dtype: "auto", scanType: "exact", val1: q, maxReturn: 80, timeoutMs: 1800, hideUi: false });
if (sr && sr.ok && sr.total > 0) {
bestRes = sr;
usedQ = q;
break;
}
if (!bestRes) bestRes = sr;
}
var physRes = handleScanPhysics({ maxReturn: 25, timeoutMs: 900 });
var items = (bestRes && Array.isArray(bestRes.items)) ? bestRes.items : [];
var wasmHits = 0, jsHits = 0, domHits = 0, storageHits = 0, b64Hits = 0, idbHits = 0, canvasHits = 0, wrapperHits = 0, gameHits = 0;
for (var k = 0; k < items.length; k++) {
var kk = items[k].kind;
var rlK = items[k].role || "";
if (rlK === "wrapper") wrapperHits++; else gameHits++;
if (kk === "wasm" || kk === "ab" || kk === "ta") wasmHits++;
else if (kk === "canvas2d") canvasHits++;
else if (kk === "js" || kk === "map") jsHits++;
else if (kk === "dom") domHits++;
else if (kk === "lsb64" || kk === "ssb64") { storageHits++; b64Hits++; }
else if (kk === "idb") { storageHits++; idbHits++; }
else storageHits++;
}
var html5Hits = domHits + storageHits + canvasHits + (canvasHits === 0 && canvasHudNums.length > 0 ? 1 : 0);
var candItems = [];
for (var ti0 = 0; ti0 < items.length && candItems.length < 4; ti0++) {
if (items[ti0].role !== "ui" && items[ti0].role !== "wrapper" && items[ti0].kind !== "canvas2d" && items[ti0].kind !== "worker_msg") {
candItems.push(items[ti0]);
}
}
if (candItems.length === 0 && items.length > 0) candItems.push(items[0]);
var topItem = candItems[0] || null;
var typeInspectOk = false;
var mirrorsCount = 0;
var authVerdict = "";
var authWritable = false;
var authAccepted = false;
var deepFreezeOk = false;
for (var aci = 0; aci < candItems.length; aci++) {
var cIt = candItems[aci];
var au = handleCmd({ op: "testAuthority", id: cIt.addr });
if (au && au.ok) {
if (aci === 0 || (au.writable && au.accepted && !(authWritable && authAccepted))) {
topItem = cIt;
authVerdict = String(au.verdict || "");
authWritable = !!au.writable;
authAccepted = !!au.accepted;
}
if (authWritable && authAccepted) break;
}
}
if (topItem && topItem.addr) {
var ti = handleCmd({ op: "inspectTypes", id: topItem.addr });
typeInspectOk = !!(ti && ti.ok);
var mir = handleCmd({ op: "findMirrors", id: topItem.addr });
if (mir && mir.ok) mirrorsCount = (mir.count || 0) + (mir.uiCount || 0);
if (cmd.deepFreeze && authWritable && authAccepted) {
var locDF = stripOwnFramePrefix(topItem.addr);
var recDF = watchRefs.get(locDF);
if (recDF) {
var origDF = readHitCurrent(recDF);
if (origDF.ok && typeof origDF.val === "number" && Number.isFinite(origDF.val)) {
var probeDF = String(origDF.val + 2);
var fRes = handleCmd({ op: "setFreeze", id: topItem.addr, val: probeDF, rule: "eq", enabled: true });
var rdDF = readHitCurrent(recDF);
deepFreezeOk = !!(fRes && fRes.ok && rdDF.ok && Math.abs(Number(rdDF.val) - (origDF.val + 2)) <= 0.01);
handleCmd({ op: "unfreeze", id: topItem.addr });
writeHitValue(recDF, String(origDF.val), true);
}
}
}
}
var pRoles = [];
if (physRes && Array.isArray(physRes.items)) {
for (var pi = 0; pi < physRes.items.length && pRoles.length < 4; pi++) {
var rl = physRes.items[pi].role;
if (rl && pRoles.indexOf(rl) === -1) pRoles.push(rl);
}
}
var hasCanvas = false;
try { hasCanvas = !!(document && document.querySelector && document.querySelector("canvas")); } catch (_) {}
var failReason = "none";
if ((!bestRes || bestRes.total === 0) && (!physRes || physRes.total === 0)) {
if (mems.length > 0) failReason = "wasm-loaded-awaiting-play";
else if (hasCanvas) failReason = "canvas-loaded-awaiting-play";
else failReason = "iframe-cross-origin-or-loading";
} else if (authVerdict === "display-only-ui") {
failReason = "found-display-only-ui";
} else if (authVerdict === "externally-restored") {
failReason = "found-externally-restored";
} else if (authVerdict === "read-only") {
failReason = "found-read-only";
}
hits = []; undoStack = []; unknownSnaps = null;
return {
ok: true, frameId: FRAME_ID, engines: eng,
wasmCount: mems.length, bufCount: abRegistry.length + taRegistry.length,
workerCount: liveWorkerCount(), sabCount: sabCnt, canvasTexts: canvasHudNums.length,
queryUsed: usedQ, totalHits: bestRes ? (bestRes.total || 0) : 0,
wasmHits: wasmHits, jsHits: jsHits, html5Hits: html5Hits, domHits: domHits,
storageHits: storageHits, b64Hits: b64Hits, idbHits: idbHits,
canvasHits: canvasHits, gameHits: gameHits, wrapperHits: wrapperHits, deepFreezeOk: deepFreezeOk,
physicsCount: physRes ? (physRes.total || 0) : 0, physicsRoles: pRoles,
topHit: topItem ? topItem.addr : "", topKind: topItem ? topItem.kind : "",
topRole: topItem ? (topItem.role || "") : "", topType: topItem ? (topItem.type || "") : "",
mirrorsCount: mirrorsCount, typeInspectOk: typeInspectOk,
authVerdict: authVerdict, authWritable: authWritable, authAccepted: authAccepted,
scanMs: Date.now() - t0, failureReason: failReason
};
}
function decodeB64JsonSafe(rawStr) {
try {
if (typeof atob !== "function") return null;
var urlSafe = rawStr.indexOf("-") !== -1 || rawStr.indexOf("_") !== -1;
var norm = urlSafe ? rawStr.replace(/-/g, "+").replace(/_/g, "/") : rawStr;
while ((norm.length & 3) !== 0) norm += "=";
var dec = atob(norm);
if (!dec || (dec[0] !== "{" && dec[0] !== "[")) return null;
var obj = origJsonParse(dec);
if (!obj || typeof obj !== "object") return null;
return { obj: obj, urlSafe: urlSafe };
} catch (_) { return null; }
}
function encodeB64JsonSafe(obj, urlSafe) {
try {
if (typeof btoa !== "function") return null;
var raw = btoa(JSON.stringify(obj));
return urlSafe ? raw.replace(/\+/g, "-").replace(/\//g, "_").replace(/=+${'$'}/, "") : raw;
} catch (_) { return null; }
}
function scanJsonTreeForHits(rootObj, kindName, idPrefix, keyName, dt, sc, v1, v2, s1, out, cap) {
var jq = [{ node: rootObj, jp: [] }];
var jv = 0;
while (jq.length > 0 && jv < 600 && out.length < cap) {
var jc = jq.shift(); jv++;
var jn = jc.node;
var isA = Array.isArray(jn);
var jks = isA ? null : Object.keys(jn);
var jlen = isA ? Math.min(jn.length, 150) : Math.min(jks.length, 150);
for (var ji = 0; ji < jlen && out.length < cap; ji++) {
var jk = isA ? ji : jks[ji];
if (typeof jk === "string" && (SENSITIVE_KEY_RE.test(jk) || INTERNAL_KEY_RE.test(jk))) continue;
var jval = jn[jk];
var nextJp = jc.jp.concat([jk]);
if (typeof jval === "number" && Number.isFinite(jval)) {
if (dt !== "str" && matchNum(jval, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: idPrefix + "${'$'}." + nextJp.join("."), kind: kindName, key: keyName, jpath: nextJp, dt: Number.isInteger(jval) ? "i32" : "f64", prev: jval });
}
} else if (typeof jval === "string" && (dt === "str" || dt === "auto") && s1 && jval.indexOf(s1) !== -1 && jval.length <= 256) {
out.push({ id: idPrefix + "${'$'}." + nextJp.join("."), kind: kindName, key: keyName, jpath: nextJp, dt: "str", prev: jval });
} else if (jval && typeof jval === "object" && nextJp.length < 6) {
jq.push({ node: jval, jp: nextJp });
}
}
}
}
function decodeUriJsonSafe(rawStr) {
try {
var dec = decodeURIComponent(rawStr);
if (!dec || (dec[0] !== "{" && dec[0] !== "[")) return null;
var obj = origJsonParse(dec);
return (obj && typeof obj === "object") ? obj : null;
} catch (_) { return null; }
}

function scanWorkerMsgEntries(dt, sc, v1, v2, s1, out, cap) {
if (!workerMsgEntries.size || dt === "aob" || dt === "str" || out.length >= cap) return;
var cutoffW = origDateNow() - 180000;
workerMsgEntries.forEach(function(we) {
if (out.length >= cap || we.ts < cutoffW) return;
if (matchNum(we.num, we.prevNum, we.updates > 1, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: "wmsg:" + we.path, kind: "worker_msg", wPath: we.path, dt: Number.isInteger(we.num) ? "i32" : "f64", prev: we.num });
}
});
}
function valueFlowLayerOf(rec, role) {
if (!rec) return 3;
if (rec.kind === "idb" || isStorageKind(rec.kind)) return 0; // storage backing
if (rec.kind === "wasm" || rec.kind === "ab" || rec.kind === "ta") return 1; // binary/WASM model
if (rec.kind === "js" || rec.kind === "map") {
if (role === "ui" || role === "wrapper") return 3;
return 1; // JS game model
}
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_13 = """
if (rec.kind === "worker_msg") return 2; // worker boundary
if (rec.kind === "dom" && role === "ui_state") return 2;
return 3; // display HUD (dom ui / canvas2d)
}
function valueFlowLayerName(layerIdx, rec) {
if (layerIdx === 0) return "storage";
if (layerIdx === 1) return (rec && (rec.kind === "wasm" || rec.kind === "ab" || rec.kind === "ta")) ? "wasm_mem" : "game_model";
if (layerIdx === 2) return (rec && rec.kind === "worker_msg") ? "worker" : "ui_control";
return (rec && rec.kind === "canvas2d") ? "canvas_hud" : "dom_display";
}

function collectScaledTargetsSinglePass(baseVal, mWasm, out, cap, deadlineMs, stateFlags) {
if (!Number.isFinite(baseVal) || baseVal === 0 || out.length >= cap) return;
var scalePairs = [[10, "x10"], [100, "x100"], [1000, "x1000"], [0.1, "/10"], [0.01, "/100"], [0.001, "/1000"]];
var exactMap = new _NMap();
var i32Targets = new _NMap();
for (var spi = 0; spi < scalePairs.length; spi++) {
var sf = scalePairs[spi][0], sLbl = scalePairs[spi][1];
var stg = baseVal * sf;
if (!Number.isFinite(stg) || Math.abs(stg) < 1 || Math.abs(stg) > 9007199254740991) continue;
if (sf < 1 && Math.abs(stg - Math.round(stg)) > 0.001) continue;
var normT = Math.abs(stg - Math.round(stg)) <= 1e-6 ? Math.round(stg) : stg;
var info = { sf: sf, label: sLbl, target: normT };
exactMap.set(normT, info);
if (Number.isInteger(normT) && normT >= -2147483648 && normT <= 2147483647) {
i32Targets.set(normT | 0, info);
}
}
if (exactMap.size === 0) return;

// Single-pass WASM Int32Array scan across all live WASM memories
if (i32Targets.size > 0 && mWasm && mWasm.length > 0) {
for (var wi = 0; wi < mWasm.length && out.length < cap; wi++) {
if (deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var wb = mWasm[wi].mem.buffer;
var scanBytes = Math.min(wb.byteLength, 32 * 1024 * 1024) & ~3;
var i32 = new Int32Array(wb, 0, scanBytes >>> 2);
var wid = mWasm[wi].id;
var wref = mWasm[wi].ref;
var wHits = 0;
for (var idx = 0; idx < i32.length && wHits < 24 && out.length < cap; idx++) {
if ((idx & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var iv = i32[idx];
var hitInfo = i32Targets.get(iv);
if (hitInfo) {
var off = idx << 2;
out.push({
id: "wasm#" + wid + "+0x" + off.toString(16).toUpperCase() + ":i32",
kind: "wasm", bufIdx: wid, memRef: wref, abRef: null, off: off, dt: "i32", len: 4, prev: iv, scale: 0,
_relation: hitInfo.label, _flowRel: hitInfo.label, _flowScale: hitInfo.sf
});
wHits++;
}
}
}
}

// Single-pass live ArrayBuffer / SharedArrayBuffer Int32Array scaled scan
if (i32Targets.size > 0 && abRegistry && abRegistry.length > 0 && out.length < cap) {
var seenAbS = new WeakSet();
if (mWasm) { for (var swi = 0; swi < mWasm.length; swi++) { try { seenAbS.add(mWasm[swi].mem.buffer); } catch (_) {} } }
var abChecked = 0;
for (var abi = 0; abi < abRegistry.length && abChecked < 8 && out.length < cap; abi++) {
var abObj = abRegistry[abi] ? abRegistry[abi].deref() : null;
if (!abObj || seenAbS.has(abObj) || abObj.byteLength < 4) continue;
seenAbS.add(abObj);
abChecked++;
var abScanBytes = Math.min(abObj.byteLength, 4 * 1024 * 1024) & ~3;
var abI32 = new Int32Array(abObj, 0, abScanBytes >>> 2);
var abHits = 0;
for (var aIdx = 0; aIdx < abI32.length && abHits < 12 && out.length < cap; aIdx++) {
if ((aIdx & 131071) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; return; }
var aInfo = i32Targets.get(abI32[aIdx]);
if (aInfo) {
var aOff = aIdx << 2;
out.push({
id: "ab#" + abi + "+0x" + aOff.toString(16).toUpperCase() + ":i32",
kind: "ab", bufIdx: abi, memRef: null, abRef: abRegistry[abi], off: aOff, dt: "i32", len: 4, prev: abI32[aIdx], scale: 0,
_relation: aInfo.label, _flowRel: aInfo.label, _flowScale: aInfo.sf
});
abHits++;
}
}
}
}

// Single-pass bounded JS object + Map BFS (seeded with game/framework roots, full window keys, O(1) queue)
var q = [];
var visited = new WeakSet();
seedEngineAndFrameworkRoots(window, q, visited);
q.push({ obj: window, path: "", depth: 0 });
var qHead = 0;
var visitedCnt = 0;
var jsHits = 0;
while (qHead < q.length && visitedCnt < 2600 && jsHits < 48 && out.length < cap) {
if ((visitedCnt & 255) === 0 && deadlineMs && Date.now() >= deadlineMs) { if (stateFlags) stateFlags.timedOut = true; break; }
var cur = q[qHead++];
var obj = cur.obj;
if (!obj || (typeof obj !== "object" && typeof obj !== "function")) continue;
try { if (visited.has(obj)) continue; visited.add(obj); } catch (_) { continue; }
visitedCnt++;
if (cur.depth > 0 && isSkippedBuiltinObject(obj)) continue;
if (safeInstanceOf(obj, Map)) {
var mSeen = 0;
try {
obj.forEach(function(mv, mk) {
if (mSeen >= 160 || jsHits >= 48 || out.length >= cap) return;
mSeen++;
var mLbl = String(mk).slice(0, 28);
if (SENSITIVE_KEY_RE.test(mLbl) || INTERNAL_KEY_RE.test(mLbl)) return;
if (typeof mv === "number" && Number.isFinite(mv)) {
var mr = Math.abs(mv - Math.round(mv)) <= 1e-6 ? Math.round(mv) : mv;
var mm = exactMap.get(mr);
if (mm) {
out.push({
id: "map:" + cur.path + "[" + mLbl + "]", kind: "map", objRef: mkRef(obj), key: mk,
dt: Number.isInteger(mv) ? "i32" : "f64", prev: mv,
_relation: mm.label, _flowRel: mm.label, _flowScale: mm.sf
});
jsHits++;
}
} else if (mv && typeof mv === "object" && cur.depth < 7 && !visited.has(mv) && !isSkippedBuiltinObject(mv)) {
q.push({ obj: mv, path: cur.path + "[" + mLbl + "]", depth: cur.depth + 1 });
}
});
} catch (_) {}
continue;
}
var ks = [];
try {
ks = cur.depth === 0 ? Object.getOwnPropertyNames(obj) : Object.keys(obj);
} catch (_) {
try { ks = Object.keys(obj); } catch (_2) { continue; }
}
var kLim = cur.depth === 0 ? ks.length : Math.min(ks.length, 256);
for (var ki = 0; ki < kLim && jsHits < 48 && out.length < cap; ki++) {
var k = ks[ki];
if (SKIP_KEYS.has(k) || INTERNAL_KEY_RE.test(k) || SENSITIVE_KEY_RE.test(k)) continue;
if (cur.depth === 0 && (WRAPPER_PATH_RE.test(k) || (k.length > 2 && k[0] === "o" && k[1] === "n" && k[2] >= "a" && k[2] <= "z"))) continue;
if (SKIP_SUBTREE_KEYS.has(k)) continue;
var v = undefined;
try { v = obj[k]; } catch (_) { continue; }
var np = cur.depth === 0 ? k : (Array.isArray(obj) ? (cur.path + "[" + k + "]") : (cur.path + "." + k));
if (typeof v === "number" && Number.isFinite(v)) {
var rounded = Math.abs(v - Math.round(v)) <= 1e-6 ? Math.round(v) : v;
var mInfo = exactMap.get(rounded);
if (mInfo) {
out.push({
id: "js:" + np, kind: "js", objRef: mkRef(obj), key: k,
dt: Number.isInteger(v) ? "i32" : "f64", prev: v,
_relation: mInfo.label, _flowRel: mInfo.label, _flowScale: mInfo.sf
});
jsHits++;
}
} else if (v && typeof v === "object" && cur.depth < 7 && !visited.has(v) && !isSkippedBuiltinObject(v)) {
if (WRAPPER_PATH_RE.test(np)) continue;
q.push({ obj: v, path: np, depth: cur.depth + 1 });
}
}
}
}

function handleTraceValueFlow(cmd) {
if (!isForThisFrame(cmd.id)) return { ok: false, skippedFrame: true };
var locT = stripOwnFramePrefix(cmd.id);
var recT = watchRefs.get(locT);
if (!recT) return { ok: false, error: "Entry not found in frame" };
var rdT = readHitCurrent(recT);
if (!rdT.ok) return { ok: false, error: "Target unreadable" };
var baseVal = Number(cleanNumStr(rdT.val));
if (!Number.isFinite(baseVal)) return { ok: false, error: "Value-Flow requires a numeric value" };

var deadF = Date.now() + 5000;
var flagsF = { timedOut: false };
var rawCands = [];
var seenBufsF = new WeakSet();
var mWasmF = liveWasmEntries();
for (var wi = 0; wi < mWasmF.length && rawCands.length < 120; wi++) {
var wb = mWasmF[wi].mem.buffer; seenBufsF.add(wb);
scanBuffer(wb, 0, wb.byteLength, "wasm", mWasmF[wi].id, "wasm#" + mWasmF[wi].id, "auto", "exact", baseVal, 0, "", { bytes: [], mask: [] }, rawCands, 120, mWasmF[wi].ref, deadF, flagsF);
}
scanStorage("auto", "exact", baseVal, 0, String(baseVal), rawCands, 160);
scanDomUiState("auto", "exact", baseVal, 0, String(baseVal), rawCands, 200);
scanCanvasHudEntries("auto", "exact", baseVal, 0, String(baseVal), rawCands, 230);
scanIdbCacheForHits("auto", "exact", baseVal, 0, String(baseVal), rawCands, 260);
scanWorkerMsgEntries("auto", "exact", baseVal, 0, String(baseVal), rawCands, 280);
collectJsAndTypedArrays("auto", "exact", baseVal, 0, String(baseVal), { bytes: [], mask: [] }, rawCands, 340, seenBufsF, deadF, flagsF);

// Fast O(1) single-pass scaled candidates (x10, x100, x1000, /10, /100, /1000)
if (baseVal !== 0 && !flagsF.timedOut) {
collectScaledTargetsSinglePass(baseVal, mWasmF, rawCands, 400, deadF, flagsF);
}

// Build deduplicated node cluster (always include target first)
var nodeMap = new _NMap();
function addFlowNode(recN, relStr, scaleF) {
if (!recN || !recN.id || nodeMap.has(recN.id)) return;
var clN = classifyHitAuthority(recN);
if (clN.role === "wrapper" && recN.id !== locT) return;
var rdN = readHitCurrent(recN);
if (!rdN.ok) return;
var numN = Number(cleanNumStr(rdN.val));
if (!Number.isFinite(numN)) return;
watchRefs.set(recN.id, recN);
var lyr = valueFlowLayerOf(recN, clN.role);
var teN = traceMap.get(recN.id);
var wCat = "";
if (teN && teN.writerStats && teN.writerStats.size > 0) {
var bestW = null;
teN.writerStats.forEach(function(ws) { if (!bestW || ws.count > bestW.count) bestW = ws; });
if (bestW) wCat = bestW.category;
}
nodeMap.set(recN.id, {
localId: recN.id,
addr: qualifyId(recN.id),
rec: recN,
kind: recN.kind,
role: clN.role,
baseScore: clN.score,
layerIdx: lyr,
layer: valueFlowLayerName(lyr, recN),
relation: relStr || "exact",
scaleFactor: scaleF || 1,
origVal: numN,
valStr: formatVal(rdN.val, recN.dt),
writable: (recN.kind !== "canvas2d" && recN.kind !== "worker_msg"),
propagatedTo: 0,
receivedFrom: 0,
writerCategory: wCat,
isTarget: recN.id === locT
});
}
addFlowNode(recT, "exact", 1);
rawCands.sort(function(a, b) {
var sa = classifyHitAuthority(a).score + (a._flowRel && a._flowRel !== "exact" ? 25 : 0) - (String(a.id || "").indexOf("js:closure#") === 0 ? 50 : 0);
var sb = classifyHitAuthority(b).score + (b._flowRel && b._flowRel !== "exact" ? 25 : 0) - (String(b.id || "").indexOf("js:closure#") === 0 ? 50 : 0);
return sb - sa;
});
for (var ri = 0; ri < rawCands.length && nodeMap.size < 28; ri++) {
addFlowNode(rawCands[ri], rawCands[ri]._flowRel || "exact", rawCands[ri]._flowScale || 1);
}
var nodes = Array.from(nodeMap.values());

// Non-destructive directional causal probing across top writable nodes (up to 6 + target)
var edges = [];
var edgeKeys = new _NSet();
function pushEdge(fromAddr, toAddr, rel, proof) {
var ek = fromAddr + "->" + toAddr + ":" + proof;
if (fromAddr === toAddr || edgeKeys.has(ek)) return;
edgeKeys.add(ek);
edges.push({ from: fromAddr, to: toAddr, relation: rel || "exact", proof: proof });
}
function probePriority(n) {
var scP = n.baseScore;
if (n.isTarget) scP += 200;
if (n.relation !== "exact") scP += 45; // prioritize scaled backing candidates (e.g. x100 rawCoins)
if (n.addr.indexOf("js:closure#") === 0 || n.addr.indexOf("js:cmap#") === 0) scP -= 55;
if (n.kind === "js" && n.rec && n.rec.objRef) {
try {
var po = n.rec.objRef.deref();
var d = po ? findPropertyDescriptorChain(po, n.rec.key) : null;
if (d && d.desc && typeof d.desc.set === "function") scP += 35; // accessors/setters are prime causal hubs
} catch (_) {}
}
return scP;
}
var probeList = nodes.filter(function(n) { return n.writable; }).sort(function(a, b) {
return probePriority(b) - probePriority(a);
}).slice(0, 14);

for (var pi = 0; pi < probeList.length; pi++) {
var srcN = probeList[pi];
var delta = srcN.scaleFactor >= 1 ? Math.round(srcN.scaleFactor) : 1;
var probeVal = srcN.origVal + delta;
var beforeMap = [];
for (var bi = 0; bi < nodes.length; bi++) {
var bRd = readHitCurrent(nodes[bi].rec);
beforeMap.push(bRd.ok ? Number(cleanNumStr(bRd.val)) : NaN);
}
var wOk = writeHitValue(srcN.rec, String(probeVal), true);
if (!wOk) { srcN.writable = false; continue; }
var afterSrc = readHitCurrent(srcN.rec);
var srcChanged = afterSrc.ok && Math.abs(Number(cleanNumStr(afterSrc.val)) - probeVal) <= 0.05;
var affectedOthers = [];
for (var bj = 0; bj < nodes.length; bj++) {
var dstN = nodes[bj];
if (dstN.localId === srcN.localId) continue;
var aRd = readHitCurrent(dstN.rec);
if (!aRd.ok) continue;
var aNum = Number(cleanNumStr(aRd.val));
var bNum = beforeMap[bj];
if (!Number.isFinite(aNum) || !Number.isFinite(bNum)) continue;
var observedDelta = aNum - bNum;
if (Math.abs(observedDelta) < 0.0005) continue;
var expectedDelta = delta * (dstN.scaleFactor / srcN.scaleFactor);
var ratioOk = Math.abs(observedDelta - expectedDelta) <= Math.max(0.05, Math.abs(expectedDelta) * 0.02);
if (ratioOk) {
srcN.propagatedTo++;
dstN.receivedFrom++;
var isScaledEdge = Math.abs(dstN.scaleFactor - srcN.scaleFactor) > 0.0001;
pushEdge(srcN.addr, dstN.addr, isScaledEdge ? (dstN.relation !== "exact" ? dstN.relation : srcN.relation) : "exact", isScaledEdge ? "scaled-probe" : "causal-probe");
affectedOthers.push({ node: dstN, before: bNum });
}
}
// Restore source node cleanly, and verify any affected peers reverted too
writeHitValue(srcN.rec, String(srcN.origVal), true);
for (var rk = 0; rk < affectedOthers.length; rk++) {
var pChk = readHitCurrent(affectedOthers[rk].node.rec);
if (pChk.ok && Math.abs(Number(cleanNumStr(pChk.val)) - affectedOthers[rk].before) > 0.01 && affectedOthers[rk].node.writable) {
writeHitValue(affectedOthers[rk].node.rec, String(affectedOthers[rk].before), true);
}
}
if (!srcChanged && affectedOthers.length === 0) {
srcN.writable = false;
}
}

// Check additive derived sibling relationship on JS container (a + b === baseVal)
var derivedNotes = [];
if (recT.kind === "js" && recT.objRef) {
var pObj = recT.objRef.deref();
if (pObj) {
try {
var pKeys = Object.keys(pObj).filter(function(k) { return k !== recT.key && typeof pObj[k] === "number" && Number.isFinite(pObj[k]) && pObj[k] !== 0; }).slice(0, 16);
for (var ai = 0; ai < pKeys.length && derivedNotes.length < 2; ai++) {
for (var aj = ai + 1; aj < pKeys.length && derivedNotes.length < 2; aj++) {
if (Math.abs((pObj[pKeys[ai]] + pObj[pKeys[aj]]) - baseVal) <= 0.01) {
derivedNotes.push(pKeys[ai] + " + " + pKeys[aj] + " = " + recT.key);
}
}
}
} catch (_) {}
}
}

// Add inferred layer-mirror edges for displays (Canvas2D / read-only DOM) without synchronous causal edges
var causalEdgeCount = edges.length;
var bestBacking = nodes.filter(function(n) { return n.writable && n.layerIdx <= 1; }).sort(function(a, b) {
return (b.propagatedTo * 25 + b.baseScore) - (a.propagatedTo * 25 + a.baseScore);
})[0] || null;
if (bestBacking) {
for (var di = 0; di < nodes.length; di++) {
var dn = nodes[di];
if (dn.localId === bestBacking.localId) continue;
if (dn.layerIdx >= 2 && dn.receivedFrom === 0) {
var relD = dn.relation !== "exact" ? dn.relation : bestBacking.relation;
pushEdge(bestBacking.addr, dn.addr, relD, "layer-mirror");
}
}
}

// Rank nodes to pick the true Authoritative Root
var ranked = nodes.slice().sort(function(a, b) {
function rankScore(n) {
var s = n.baseScore;
if (!n.writable) s -= 60;
if (n.propagatedTo > 0) s += 55 + Math.min(30, n.propagatedTo * 12);
if (n.receivedFrom > 0 && n.propagatedTo === 0) s -= 40;
if (n.receivedFrom > 0 && n.propagatedTo > 0) s -= Math.min(24, n.receivedFrom * 12);
if (n.addr.indexOf("js:closure#") === 0 || n.addr.indexOf("js:cmap#") === 0) s -= 30;
if (n.writerCategory === "ui_render" || n.writerCategory === "framework") s -= 35;
if (n.writerCategory === "gameplay" || n.writerCategory === "physics_loop") s += 12;
if (n.layerIdx === 1) s += 10;
return s;
}
return rankScore(b) - rankScore(a);
});
var recRoot = ranked[0] || null;
if (derivedNotes.length === 0 && recRoot && recRoot.rec && recRoot.rec.kind === "js" && recRoot.rec.objRef) {
var rObj = recRoot.rec.objRef.deref();
if (rObj) {
try {
var rVal = Number(cleanNumStr(recRoot.valStr));
var rKeys = Object.keys(rObj).filter(function(k) { return k !== recRoot.rec.key && typeof rObj[k] === "number" && Number.isFinite(rObj[k]) && rObj[k] !== 0; }).slice(0, 16);
for (var rai = 0; rai < rKeys.length && derivedNotes.length < 2; rai++) {
for (var raj = rai + 1; raj < rKeys.length && derivedNotes.length < 2; raj++) {
if (Math.abs((rObj[rKeys[rai]] + rObj[rKeys[raj]]) - rVal) <= 0.01) {
derivedNotes.push(rKeys[rai] + " + " + rKeys[raj] + " = " + recRoot.rec.key);
}
}
}
} catch (_) {}
}
}
var rootProof = "inferred";
var rootReason = "Highest-ranked writable backing candidate";
if (recRoot) {
if (recRoot.propagatedTo > recRoot.receivedFrom) {
rootProof = "proven-causal-root";
rootReason = "Editing causally propagated to " + recRoot.propagatedTo + " downstream node(s)";
} else if (recRoot.propagatedTo > 0) {
rootProof = "proven-bidirectional";
rootReason = "Bidirectionally linked to " + recRoot.propagatedTo + " peer(s)";
} else if (!recRoot.writable) {
rootProof = "no-writable-root";
rootReason = "Only read-only / display copies found locally";
}
}
var displayNodes = ranked.filter(function(n) { return n.isTarget || n.propagatedTo > 0 || n.receivedFrom > 0 || n.addr.indexOf("js:closure#") !== 0; });
for (var oi = 0; oi < ranked.length && displayNodes.length < 16; oi++) {
if (displayNodes.indexOf(ranked[oi]) === -1) displayNodes.push(ranked[oi]);
}
var outNodes = displayNodes.slice(0, 16).map(function(n) {
return {
addr: n.addr, kind: n.kind, role: n.role, layer: n.layer, val: n.valStr,
relation: n.relation, writable: n.writable,
propagatedTo: n.propagatedTo, receivedFrom: n.receivedFrom,
writerCategory: n.writerCategory, isTarget: n.isTarget
};
});
return {
ok: true,
frameId: FRAME_ID,
targetAddr: cmd.id,
targetVal: formatVal(rdT.val, recT.dt),
nodeCount: outNodes.length,
edgeCount: edges.length,
causalEdgeCount: causalEdgeCount,
derivedNotes: derivedNotes,
nodes: outNodes,
edges: edges.slice(0, 24),
recommendedRoot: recRoot ? {
addr: recRoot.addr, kind: recRoot.kind, role: recRoot.role, layer: recRoot.layer,
val: recRoot.valStr, relation: recRoot.relation, writable: recRoot.writable,
propagatedTo: recRoot.propagatedTo, proof: rootProof, reason: rootReason
} : null
};
}

function scanCanvasHudEntries(dt, sc, v1, v2, s1, out, cap) {
if (!canvasHudEntries.size || dt === "aob" || out.length >= cap) return;
var cutoff = origDateNow() - 120000;
canvasHudEntries.forEach(function(ce) {
if (out.length >= cap || ce.ts < cutoff) return;
var idStr = "canvas2d:" + ce.slotKey + "(" + ce.text.replace(/[\r\n]/g, " ").slice(0, 22) + ")";
if (dt === "str") {
if (s1 && ce.text.indexOf(s1) !== -1) {
out.push({ id: idStr, kind: "canvas2d", slotKey: ce.slotKey, dt: "str", prev: ce.text });
}
} else if (matchNum(ce.num, ce.prevNum, ce.updates > 1, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: idStr, kind: "canvas2d", slotKey: ce.slotKey, dt: Number.isInteger(ce.num) ? "i32" : "f64", prev: ce.num });
}
});
}
function handleClickPlay() {
var clicked = false;
var label = "";
try {
var doc = window.document;
if (!doc || typeof doc.querySelectorAll !== "function") return { ok: true, frameId: FRAME_ID, clicked: false };
var sels = [
"[data-testid*='play' i]", "button[class*='play' i]", "div[class*='play-button' i]",
"button[aria-label*='play' i]", "#play-btn", "#playButton", ".play-btn"
];
for (var si = 0; si < sels.length && !clicked; si++) {
var els = doc.querySelectorAll(sels[si]);
for (var ei = 0; ei < els.length && ei < 6; ei++) {
var el = els[ei];
if (!el || typeof el.click !== "function") continue;
var txt = String(el.textContent || el.getAttribute("aria-label") || "").trim();
if (txt.length > 40) continue;
if (!txt || /play|start|continue|launch/i.test(txt)) {
el.click();
clicked = true;
label = txt || sels[si];
break;
}
}
}
if (!clicked) {
var btns = doc.querySelectorAll("button,[role='button']");
for (var bi = 0; bi < btns.length && bi < 60; bi++) {
var b = btns[bi];
var bt = String(b.textContent || "").trim();
if (/^(play|play now|start|start game|tap to play)${'$'}/i.test(bt)) {
b.click();
clicked = true;
label = bt;
break;
}
}
}
} catch (_) {}
return { ok: true, frameId: FRAME_ID, clicked: clicked, label: label };
}
function scanIdbCacheForHits(dt, sc, v1, v2, s1, out, cap) {
try { hydrateExistingIdb(); } catch (_) {}
if (!idbSaveCache.length || dt === "aob") return;
for (var i = 0; i < idbSaveCache.length && out.length < cap; i++) {
var entry = idbSaveCache[i];
var idBase = "idb:" + (entry.dbName ? (entry.dbName + "/") : "") + entry.store + "/" + (entry.key || ("#" + i));
var obj = (entry.ref ? entry.ref.deref() : null) || entry.strongObj;
if (!obj && entry.strVal) {
var sTrim = entry.strVal.trim();
if (sTrim[0] === "{" || sTrim[0] === "[") {
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_14 = """
try { obj = origJsonParse(sTrim); } catch (_) {}
} else if (/^[A-Za-z0-9+/=_-]+${'$'}/.test(sTrim)) {
var bDec = decodeB64JsonSafe(sTrim);
if (bDec && bDec.obj) obj = bDec.obj;
}
}
if (obj && typeof obj === "object") {
var jq = [{ node: obj, jp: [] }];
var jv = 0;
while (jq.length > 0 && jv < 240 && out.length < cap) {
var jc = jq.shift(); jv++;
var jn = jc.node;
var ks = Array.isArray(jn) ? null : Object.keys(jn);
var len = Array.isArray(jn) ? Math.min(jn.length, 80) : Math.min(ks.length, 80);
for (var j = 0; j < len && out.length < cap; j++) {
var k = Array.isArray(jn) ? j : ks[j];
var v = jn[k];
var np = jc.jp.concat([k]);
if (typeof v === "number" && Number.isFinite(v) && dt !== "str" && matchNum(v, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: idBase + "${'$'}." + np.join("."), kind: "idb", objRef: mkRef(obj), strongObj: obj, idbDb: entry.dbName, idbStore: entry.store, idbKey: entry.rawKey, jpath: np, dt: Number.isInteger(v) ? "i32" : "f64", prev: v });
} else if (v && typeof v === "object" && np.length < 5) {
jq.push({ node: v, jp: np });
}
}
}
} else if (typeof entry.prim === "number" && dt !== "str" && matchNum(entry.prim, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: idBase, kind: "idb", objRef: null, idbDb: entry.dbName, idbStore: entry.store, idbKey: entry.rawKey, jpath: [], dt: Number.isInteger(entry.prim) ? "i32" : "f64", prev: entry.prim });
}
}
}
function scanHtml5ExtendedDom(rootDoc, seenEl, dt, sc, v1, v2, s1, out, cap) {
if (!rootDoc || dt === "aob" || out.length >= cap) return;
function scanRoot(root, prefix, depth) {
if (!root || typeof root.querySelectorAll !== "function" || depth > 4 || out.length >= cap) return;
try {
// 1. HTML5 <progress>, <meter>, [aria-valuenow]
var meters = root.querySelectorAll("progress,meter,[aria-valuenow]");
for (var mi = 0; mi < meters.length && mi < 60 && out.length < cap; mi++) {
var mel = meters[mi];
if (!mel || seenEl.has(mel)) continue;
seenEl.add(mel);
var mTag = prefix + (mel.id ? ("#" + mel.id) : (mel.tagName.toLowerCase() + "#m" + mi));
var isAria = mel.hasAttribute && mel.hasAttribute("aria-valuenow");
var rawM = isAria ? (mel.getAttribute("aria-valuenow") || "") : String(mel.value !== undefined ? mel.value : (mel.getAttribute ? (mel.getAttribute("value") || "") : ""));
var cm = cleanNumStr(rawM);
var nm = Number(cm);
if (cm.trim() !== "" && Number.isFinite(nm) && dt !== "str" && matchNum(nm, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: "dom:" + mTag + (isAria ? "[aria-valuenow]" : ".value"), kind: "dom", elRef: mkRef(mel), domProp: isAria ? "" : "value", domAttr: isAria ? "aria-valuenow" : "", dt: Number.isInteger(nm) ? "i32" : "f64", prev: nm, uiInteractive: true });
}
}
// 2. HTML5 SVG <text> / <tspan> numeric HUD elements
var svgs = root.querySelectorAll("svg text, svg tspan");
for (var si = 0; si < svgs.length && si < 80 && out.length < cap; si++) {
var sel = svgs[si];
if (!sel || seenEl.has(sel)) continue;
seenEl.add(sel);
var stxt = String(sel.textContent || "").trim();
if (!stxt || stxt.length > 32) continue;
var sTag = prefix + (sel.id ? ("#" + sel.id) : ("svg#" + si));
var cs = cleanNumStr(stxt);
var ns = Number(cs);
if (dt === "str") {
if (s1 && stxt.indexOf(s1) !== -1) out.push({ id: "dom:" + sTag + ".text", kind: "dom", elRef: mkRef(sel), domProp: "textContent", domAttr: "", dt: "str", prev: stxt, uiInteractive: false });
} else if (cs.trim() !== "" && Number.isFinite(ns) && matchNum(ns, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: "dom:" + sTag + ".text", kind: "dom", elRef: mkRef(sel), domProp: "textContent", domAttr: "", dt: Number.isInteger(ns) ? "i32" : "f64", prev: ns, uiInteractive: false });
}
}
// 3. Open Shadow DOM traversal (for WebComponent HTML5 games)
var allEls = root.querySelectorAll("*");
var limAll = Math.min(allEls.length, 300);
for (var ai = 0; ai < limAll && out.length < cap; ai++) {
var ael = allEls[ai];
if (ael && ael.shadowRoot) {
var shPref = prefix + (ael.id ? ("#" + ael.id) : ("sh" + ai)) + "::shadow/";
// Also scan inputs inside shadow root!
var shInputs = ael.shadowRoot.querySelectorAll("input,textarea,[contenteditable='true']");
for (var shi = 0; shi < shInputs.length && shi < 40 && out.length < cap; shi++) {
var shin = shInputs[shi];
if (!shin || seenEl.has(shin)) continue;
seenEl.add(shin);
var shRaw = String(shin.value !== undefined ? shin.value : (shin.textContent || ""));
var shTag = shPref + (shin.id ? ("#" + shin.id) : ("inp" + shi));
var shC = cleanNumStr(shRaw);
var shN = Number(shC);
if (shC.trim() !== "" && Number.isFinite(shN) && dt !== "str" && matchNum(shN, 0, false, dt === "auto" ? "f64" : dt, sc, v1, v2)) {
out.push({ id: "dom:" + shTag + ".value", kind: "dom", elRef: mkRef(shin), domProp: "value", domAttr: "", dt: Number.isInteger(shN) ? "i32" : "f64", prev: shN, uiInteractive: true });
}
}
scanRoot(ael.shadowRoot, shPref, depth + 1);
}
}
} catch (_) {}
}
scanRoot(rootDoc, "", 0);
}
function seedHtml5FrameworkState(win, enqueue) {
try {
if (typeof win.cr_getC2Runtime === "function") { try { enqueue(win.cr_getC2Runtime(), "c2Runtime"); } catch (_) {} }
if (typeof win.C3_GetRuntime === "function") { try { enqueue(win.C3_GetRuntime(), "c3Runtime"); } catch (_) {} }
if (win.__PIXI_APP__) enqueue(win.__PIXI_APP__, "pixiApp");
if (win.__PIXI_STAGE__) enqueue(win.__PIXI_STAGE__, "pixiStage");
if (win.ig && win.ig.game) enqueue(win.ig.game, "ig.game");
if (win.me && win.me.game) enqueue(win.me.game, "me.game");
if (win.${'$'}gameParty) enqueue(win.${'$'}gameParty, "rpgParty");
if (win.${'$'}gameVariables) enqueue(win.${'$'}gameVariables, "rpgVars");
var doc = win.document;
if (!doc || typeof doc.querySelectorAll !== "function") return;
var roots = doc.querySelectorAll("#root,#app,#__next,#game,#game-container,canvas,[id*='game']");
for (var i = 0; i < roots.length && i < 12; i++) {
var el = roots[i];
if (!el) continue;
if (el.__vue__) enqueue(el.__vue__, "vue#" + i);
if (el.__vue_app__) enqueue(el.__vue_app__, "vueApp#" + i);
if (el.__vueParentComponent) enqueue(el.__vueParentComponent, "vueComp#" + i);
if (el._x_dataStack) enqueue(el._x_dataStack, "alpine#" + i);
if (el.__svelte_meta || el.${'$'}${'$'}) enqueue(el.${'$'}${'$'} || el.__svelte_meta, "svelte#" + i);
var ks = Object.keys(el);
for (var j = 0; j < ks.length && j < 24; j++) {
var k = ks[j];
if (k.indexOf("__reactFiber") === 0 || k.indexOf("__reactProps") === 0 || k.indexOf("__reactContainer") === 0) {
var fRoot = el[k];
enqueue(fRoot, "react#" + i);
// Walk React Fiber memoizedState hook chains (useState/useReducer) up to 32 hooks deep!
var fNodes = [fRoot];
var fVisited = 0;
while (fNodes.length > 0 && fVisited < 24) {
var fn = fNodes.shift();
fVisited++;
if (!fn || typeof fn !== "object") continue;
var hs = fn.memoizedState;
var hStep = 0;
while (hs && typeof hs === "object" && hStep < 32) {
enqueue(hs, "reactHook#" + i + "_" + fVisited + "_" + hStep);
hs = hs.next;
hStep++;
}
if (fn.child) fNodes.push(fn.child);
if (fn.sibling && fNodes.length < 24) fNodes.push(fn.sibling);
}
}
}
}
} catch (_) {}
}
function isWebsiteChromePath(fullPath) {
var p = String(fullPath || "").toLowerCase();
return /^(window\.)?(screen|navigator|location|history|performance|visualviewport|document|style|inner|outer|scroll|page[xy]|client|offset|crazygames|pokisdk|gtag|analytics|adsbygoogle|gpt|pbjs)/i.test(p) ||
/(header|navbar|footer|sidebar|cookiebanner|consent|adunit|tooltip|dropdown|modal|carousel)/i.test(p);
}
try { window.dispatchEvent(new Event(CH + "_ok")); } catch (_) {}
})();
""".trimStart('\n').trimEnd('\n')
}
