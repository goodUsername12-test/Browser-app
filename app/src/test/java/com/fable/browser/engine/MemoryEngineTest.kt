package com.fable.browser.engine

import com.fable.browser.data.prefs.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryEngineTest {

    @Test
    fun offByDefaultAndZeroLoadWhenOff() {
        val defaults = Settings()
        assertFalse(defaults.memoryEngineEnabled)
        assertEquals(88, defaults.memoryEnginePanelWidthPct)
        assertEquals(62, defaults.memoryEnginePanelHeightPct)
        assertEquals(100, defaults.memoryEnginePanelScalePct)
        assertEquals(15, defaults.memoryEngineTimeoutSec)
        assertEquals("", WebsiteMemoryEngine.buildBootstrapScript(defaults))

        val bootOff = HybridEngineBridge.buildCombinedBootstrapScript(
            settings = defaults,
            isIncognito = false,
            isSuper = false,
            superIdentity = null,
            pageUrl = "https://example.com"
        )
        assertFalse(bootOff.contains("trackWasmMem"))
    }

    @Test
    fun enabledEmitsStealthUltraScannerWithNoLeakyGlobals() {
        val enabled = Settings(memoryEngineEnabled = true)
        val boot = WebsiteMemoryEngine.buildBootstrapScript(enabled)
        assertTrue(boot.contains("trackWasmMem"))
        assertTrue(boot.contains("Function.prototype"))
        assertTrue(boot.contains("WebAssembly"))
        assertTrue(boot.contains("detectEngines"))
        assertTrue(boot.contains("installFreezeEntry"))
        assertTrue(boot.contains("findPropertyDescriptorChain"))
        assertTrue(boot.contains("captureTargetBytes"))
        assertTrue(boot.contains("peekStruct"))
        assertTrue(boot.contains("captureUnknownSnapshots"))
        assertTrue(boot.contains("scanBufferFallback"))
        assertTrue(boot.contains("scanBufferGroup"))
        assertTrue(boot.contains("scanBufferXor"))
        assertTrue(boot.contains("installTraceEntry"))
        assertTrue(boot.contains("pointerScan"))
        assertTrue(boot.contains("writeHex"))
        assertTrue(boot.contains("reattach"))
        assertFalse(boot.contains("__fableMemory"))
        assertFalse(boot.contains("window.__fable"))

        val cmdScript = WebsiteMemoryEngine.buildBlinkCommandScript("{\"op\":\"firstScan\",\"val1\":\"100\",\"timeoutMs\":15000}")
        assertTrue(cmdScript.contains("JSON.stringify"))
        assertTrue(cmdScript.contains("CustomEvent"))

        val resetOnly = WebsiteMemoryEngine.buildBlinkResetIfInstalledScript()
        assertTrue(resetOnly.contains("\"reset\""))
        assertTrue(resetOnly.contains("clearFreezes"))
        assertFalse(resetOnly.contains("trackWasmMem"))
    }

    @Test
    fun parsesHexClampsWidthHeightScaleTimeoutAndRules() {
        assertEquals(0x1A40L, NativeMemoryScanner.parseHexAddress("0x1A40"))
        assertEquals(0x7FFC6FF489A8L, NativeMemoryScanner.parseHexAddress("0x7FFC6FF489A8"))
        assertNull(NativeMemoryScanner.parseHexAddress(""))
        assertNull(NativeMemoryScanner.parseHexAddress("not_hex"))

        assertEquals(55, WebsiteMemoryEngine.clampPanelWidthPct(10))
        assertEquals(100, WebsiteMemoryEngine.clampPanelWidthPct(180))
        assertEquals(80, WebsiteMemoryEngine.clampPanelWidthPct(80))

        assertEquals(40, WebsiteMemoryEngine.clampPanelHeightPct(10))
        assertEquals(95, WebsiteMemoryEngine.clampPanelHeightPct(200))
        assertEquals(70, WebsiteMemoryEngine.clampPanelHeightPct(70))

        assertEquals(60, WebsiteMemoryEngine.clampPanelScalePct(20))
        assertEquals(140, WebsiteMemoryEngine.clampPanelScalePct(300))
        assertEquals(110, WebsiteMemoryEngine.clampPanelScalePct(110))

        assertEquals(1, WebsiteMemoryEngine.clampTimeoutSec(0))
        assertEquals(80, WebsiteMemoryEngine.clampTimeoutSec(120))
        assertEquals(42, WebsiteMemoryEngine.clampTimeoutSec(42))

        assertEquals(MemFreezeRule.MIN, MemFreezeRule.EXACT.next())
        assertEquals(MemFreezeRule.MAX, MemFreezeRule.MIN.next())
        assertEquals(MemFreezeRule.RANGE, MemFreezeRule.MAX.next())
        assertEquals(MemFreezeRule.STEP, MemFreezeRule.RANGE.next())
        assertEquals(MemFreezeRule.ON_CHANGE_SET, MemFreezeRule.STEP.next())
        assertEquals(MemFreezeRule.EXACT, MemFreezeRule.UNLIMITED_MAX.next())
        assertEquals(MemFreezeRule.RANGE, MemFreezeRule.fromCode("range"))
        assertEquals(MemFreezeRule.STEP, MemFreezeRule.fromCode("step"))
    }

    @Test
    fun evaluatesRelativeMathAndNormalizesInputs() {
        assertEquals("4976216", WebsiteMemoryEngine.normalizeNumericInput("4,976,216", MemDataType.AUTO))
        assertEquals("4976216", WebsiteMemoryEngine.normalizeNumericInput(" 4 976 216 ", MemDataType.INT32))
        assertEquals("255", WebsiteMemoryEngine.normalizeNumericInput("0xFF", MemDataType.INT32))
        assertEquals("50..100", WebsiteMemoryEngine.normalizeNumericInput("50..100", MemDataType.INT32))
        assertEquals("100;200::64", WebsiteMemoryEngine.normalizeNumericInput("100;200::64", MemDataType.AUTO))
        assertEquals("4,976,216", WebsiteMemoryEngine.normalizeNumericInput("4,976,216", MemDataType.STRING))

        assertEquals("350", WebsiteMemoryEngine.evaluateRelativeMath("250", "+100", MemDataType.INT32))
        assertEquals("200", WebsiteMemoryEngine.evaluateRelativeMath("250", "--50", MemDataType.INT32))
        assertEquals("500", WebsiteMemoryEngine.evaluateRelativeMath("250", "x2", MemDataType.INT32))
        assertEquals("750", WebsiteMemoryEngine.evaluateRelativeMath("250", "*3", MemDataType.INT32))
        assertEquals("125", WebsiteMemoryEngine.evaluateRelativeMath("250", "/2", MemDataType.INT32))
        assertEquals("12.5", WebsiteMemoryEngine.evaluateRelativeMath("25", "/2", MemDataType.FLOAT))
        assertEquals("-50", WebsiteMemoryEngine.evaluateRelativeMath("250", "-50", MemDataType.INT32))
    }

    @Test
    fun cheatTableCodecRoundTripsAndRejectsMalformedJson() {
        val tbl = MemSavedTable(
            id = "tbl_1",
            name = "Test Game",
            origin = "example.com",
            savedAtMs = 123456L,
            entries = listOf(
                MemWatchEntry(
                    id = "PAGE_WASM|js:player.coins",
                    scope = MemScope.PAGE_WASM,
                    addr = "js:player.coins",
                    label = "Coins",
                    dataType = MemDataType.INT32,
                    currentValue = "999",
                    originalValue = "100",
                    frozen = true,
                    frozenValue = "50..1000",
                    freezeRule = MemFreezeRule.RANGE
                )
            )
        )
        val encoded = MemoryCheatTableCodec.encodeSingleTable(tbl)
        val decoded = MemoryCheatTableCodec.decodeSingleTable(encoded)
        assertNotNull(decoded)
        assertEquals("Test Game", decoded!!.name)
        assertEquals(1, decoded.entries.size)
        assertEquals(MemFreezeRule.RANGE, decoded.entries[0].freezeRule)
        assertEquals("50..1000", decoded.entries[0].frozenValue)
        // Safety invariant: imported entries never auto-freeze or pretend attached before reattach verification
        assertFalse(decoded.entries[0].frozen)
        assertFalse(decoded.entries[0].attached)

        assertNull(MemoryCheatTableCodec.decodeSingleTable("not json"))
        assertNull(MemoryCheatTableCodec.decodeSingleTable("{\"name\":\"empty\",\"entries\":[]}"))
    }

    @Test
    fun mergesMultiFrameResultsTracesPointersAndHonestFreezeBatch() {
        val (fId, rawId) = WebsiteMemoryEngine.splitFrameAddr("@f_game1|wasm#0+0x2800000:i32")
        assertEquals("f_game1", fId)
        assertEquals("wasm#0+0x2800000:i32", rawId)

        val topFrame = """{"ok":true,"frameId":"f0","total":1,"canUndo":true,"undoDepth":2,"wasmCount":0,"bufCount":0,"workerCount":1,"elapsedMs":12,"engines":["Phaser"],"items":[{"addr":"js:ui.label","val":"4976216","type":"i32","kind":"js","engine":"Phaser"}]}"""
        val gameFrame = """{"ok":true,"frameId":"f_game1","total":1,"canUndo":false,"undoDepth":0,"wasmCount":1,"bufCount":2,"workerCount":1,"elapsedMs":45,"engines":["Unity"],"items":[{"addr":"@f_game1|wasm#0+0x2800000:i32","val":"4976216","type":"i32","kind":"wasm","engine":"Unity"}]}"""
        val merged = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(topFrame, gameFrame), "firstScan", 300))
        assertTrue(merged.getBoolean("ok"))
        assertEquals(2, merged.getInt("total"))
        assertEquals(2, merged.getInt("undoDepth"))
        assertEquals(1, merged.getInt("wasmCount"))
        assertEquals(2, merged.getInt("frameCount"))
        assertEquals("@f_game1|wasm#0+0x2800000:i32", merged.getJSONArray("items").getJSONObject(0).getString("addr"))

        val rb1 = """{"ok":true,"values":{"js:a":"99"},"freezeStats":{"js:a":{"mode":"accessor-trap","rule":"eq","blocked":5,"status":"enforcing"}},"traces":{"js:a":{"active":true,"count":2,"events":[]}}}"""
        val rb2 = """{"ok":true,"values":{"@f1|wasm#0+0x40:i32":"777"},"freezeStats":{"@f1|wasm#0+0x40:i32":{"mode":"250Hz","rule":"range","blocked":12,"status":"enforcing"}},"traces":{}}"""
        val rbMerged = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(rb1, rb2), "readBatch", 300))
        assertEquals("99", rbMerged.getJSONObject("values").getString("js:a"))
        assertEquals("777", rbMerged.getJSONObject("values").getString("@f1|wasm#0+0x40:i32"))
        assertEquals(2, rbMerged.getJSONObject("traces").getJSONObject("js:a").getInt("count"))

        val fbEmpty1 = """{"ok":false,"locked":0,"lockedIds":[],"failedIds":["js:missing"],"freezeStats":{}}"""
        val fbEmpty2 = """{"ok":false,"locked":0,"lockedIds":[],"failedIds":[],"freezeStats":{}}"""
        val fbEmptyMerged = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(fbEmpty1, fbEmpty2), "freezeBatch", 300))
        assertFalse(fbEmptyMerged.getBoolean("ok"))
        assertEquals(0, fbEmptyMerged.getInt("locked"))

        val ptr1 = """{"ok":false,"error":"not in frame"}"""
        val ptr2 = """{"ok":true,"count":1,"items":[{"ptrAddr":"@f1|wasm#0+0x400:u32","pointsTo":"0x200","offset":"+0x8","region":"wasm#0"}]}"""
        val ptrMerged = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(ptr1, ptr2), "pointerScan", 300))
        assertTrue(ptrMerged.getBoolean("ok"))
        assertEquals(1, ptrMerged.getInt("count"))

        // v66: ping merge preserves docGen, hookedEarly, engines, wasmCount
        val p1 = """{"ok":true,"frameId":"f0","docGen":"d_abc123","hookedEarly":true,"freezeStrength":2,"wasmCount":0,"bufCount":2,"workerCount":1,"engines":["Cocos"]}"""
        val p2 = """{"ok":true,"frameId":"f_sub","docGen":"d_sub99","hookedEarly":false,"freezeStrength":2,"wasmCount":1,"bufCount":3,"workerCount":0,"engines":["Unity"]}"""
        val pMerged = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(p1, p2), "ping", 300))
        assertTrue(pMerged.getBoolean("ok"))
        assertEquals("d_abc123", pMerged.getString("docGen"))
        assertTrue(pMerged.getBoolean("hookedEarly"))
        assertEquals(1, pMerged.getInt("wasmCount"))
        assertEquals(5, pMerged.getInt("bufCount"))
        assertEquals(2, pMerged.getInt("frameCount"))

        // v66: score-based authority sorting places GAME hits ahead of UI? hits across frames
        val sUi = """{"ok":true,"frameId":"f0","total":1,"items":[{"addr":"js:cc._node._string","val":"17","type":"str","kind":"js","role":"ui","score":8}]}"""
        val sGame = """{"ok":true,"frameId":"f1","total":1,"items":[{"addr":"@f1|js:board.moves","val":"17","type":"i32","kind":"js","role":"game","score":96}]}"""
        val sMerged = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(sUi, sGame), "firstScan", 300))
        assertEquals("@f1|js:board.moves", sMerged.getJSONArray("items").getJSONObject(0).getString("addr"))
        assertEquals(MemFreezeStrength.MAX, MemFreezeStrength.fromLevel(2))
        assertEquals(MemFreezeStrength.STRONG, MemFreezeStrength.fromLevel(99))

        // v67: 10 persistent rules + recipe codec + performance profiles + reattachIdentity merge
        assertEquals(10, MemFreezeRule.entries.size)
        assertEquals(MemFreezeRule.ON_DEC_RESTORE, MemFreezeRule.fromCode("on_dec_restore"))
        assertEquals(MemFreezeRule.UNLIMITED_MAX, MemFreezeRule.fromCode("unlimited_max"))
        assertEquals(MemPerfProfile.MAX_FIGHTING, MemPerfProfile.fromLevel(3))
        val recList = listOf(
            MemCheatRecipe(
                id = "r1", name = "Infinite Coins", origin = "game.local",
                targetAddr = "wasm#0+0x10C:i32", targetType = MemDataType.INT32,
                savedSig = "BE BA FE CA ?? ?? ?? ?? 44 33 22 11", rule = MemFreezeRule.UNLIMITED_MAX, targetValue = "999999"
            )
        )
        val recEnc = MemCheatRecipeCodec.encode(recList)
        val recDec = MemCheatRecipeCodec.decode(recEnc)
        assertEquals(1, recDec.size)
        assertEquals("Infinite Coins", recDec[0].name)
        assertEquals(MemFreezeRule.UNLIMITED_MAX, recDec[0].rule)
    }

    @Test
    fun mergeMultiFrameReadBatchPreservesTypeHintsAndInspectOps() {
        val f1 = """{"ok":true,"values":{"wasm#0+0xC0:i32":"-1094967296"},"typeHints":{"wasm#0+0xC0:i32":{"diagnosis":"Signed i32 overflow! Unsigned u32 = 3200000000","suggestedType":"u32"}},"freezeStats":{},"traces":{}}"""
        val f2 = """{"ok":true,"values":{"@f2|js:a":"42"},"typeHints":{},"freezeStats":{},"traces":{}}"""
        val merged = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(f1, f2), "readBatch"))
        assertTrue(merged.optBoolean("ok"))
        assertEquals("u32", merged.optJSONObject("typeHints")?.optJSONObject("wasm#0+0xC0:i32")?.optString("suggestedType"))

        val inspSkip = """{"ok":false,"skippedFrame":true}"""
        val inspHit = """{"ok":true,"u32":"3200000000","suggestedType":"u32"}"""
        val mergedInsp = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(inspSkip, inspHit), "inspectTypes"))
        assertTrue(mergedInsp.optBoolean("ok"))
        assertEquals("3200000000", mergedInsp.optString("u32"))
    }

    @Test
    fun mergeMultiFrameHandlesPhysicsProtectionAndLiveAudit() {
        val p1 = """{"ok":true,"elapsedMs":18,"engines":["WASM"],"vectors":[{"group":"p.vel(x,y,z)","role":"Velocity Vector","display":"x=1 y=2","addrs":["js:p.vel.x"]}],"items":[{"addr":"js:p.speed","val":"12.5","type":"f64","kind":"js","category":"move_speed","role":"Movement Speed","confidenceScore":93,"uiOnlyLikelihood":7}]}"""
        val p2 = """{"ok":true,"elapsedMs":25,"engines":["Unity"],"vectors":[],"items":[{"addr":"@f1|wasm#0+0x300:f32","val":"-9.81","type":"f32","kind":"wasm","category":"gravity","role":"WASM Gravity Constant","confidenceScore":86,"uiOnlyLikelihood":4}]}"""
        val mergedP = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(p1, p2), "scanPhysics"))
        assertTrue(mergedP.optBoolean("ok"))
        assertEquals(2, mergedP.optInt("total"))
        assertEquals(1, mergedP.optJSONArray("vectors")?.length())

        val a1 = """{"ok":true,"engines":["HTML5"],"wasmCount":0,"bufCount":2,"workerCount":0,"sabCount":0,"queryUsed":"100","totalHits":0,"wasmHits":0,"jsHits":0,"domHits":0,"storageHits":0,"physicsCount":0,"physicsRoles":[],"topHit":"","topKind":"","topRole":"","topType":"","mirrorsCount":0,"typeInspectOk":false,"scanMs":40,"failureReason":"canvas-loading-or-no-local-state"}"""
        val a2 = """{"ok":true,"engines":["Unity","WASM"],"wasmCount":1,"bufCount":4,"workerCount":1,"sabCount":0,"queryUsed":"100","totalHits":14,"wasmHits":10,"jsHits":4,"domHits":0,"storageHits":0,"physicsCount":3,"physicsRoles":["Gravity"],"topHit":"@f1|wasm#0+0x40:i32","topKind":"wasm","topRole":"game","topType":"i32","mirrorsCount":2,"typeInspectOk":true,"scanMs":85,"failureReason":"none"}"""
        val mergedA = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(a1, a2), "liveAudit"))
        assertTrue(mergedA.optBoolean("ok"))
        assertEquals(14, mergedA.optInt("totalHits"))
        assertEquals(10, mergedA.optInt("wasmHits"))
        assertEquals(3, mergedA.optInt("physicsCount"))
        assertEquals("none", mergedA.optString("failureReason"))
        assertTrue(mergedA.optBoolean("typeInspectOk"))
    }

    @Test
    fun mergeMultiFrameClickPlayAndNovaLiveAuditFields() {
        val cp1 = """{"ok":true,"clicked":false}"""
        val cp2 = """{"ok":true,"clicked":true,"label":"Play Now"}"""
        val mergedCp = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(cp1, cp2), "clickPlay"))
        assertTrue(mergedCp.optBoolean("clicked"))
        assertEquals("Play Now", mergedCp.optString("label"))

        val la1 = """{"ok":true,"frameId":"f0","totalHits":10,"gameHits":3,"wrapperHits":7,"canvasHits":1,"deepFreezeOk":false}"""
        val la2 = """{"ok":true,"frameId":"f1","totalHits":15,"gameHits":15,"wrapperHits":0,"canvasHits":2,"deepFreezeOk":true}"""
        val mergedLa = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(la1, la2), "liveAudit"))
        assertEquals(25, mergedLa.optInt("totalHits"))
        assertEquals(18, mergedLa.optInt("gameHits"))
        assertEquals(7, mergedLa.optInt("wrapperHits"))
        assertEquals(3, mergedLa.optInt("canvasHits"))
        assertTrue(mergedLa.optBoolean("deepFreezeOk"))
    }

    @Test
    fun mergeMultiFrameTraceValueFlowAndFingerprintCodecRoundTrip() {
        val vfSkip = """{"ok":false,"skippedFrame":true}"""
        val vfHit = """{"ok":true,"targetAddr":"canvas2d:c2d@20,40#0","targetVal":"54321","nodeCount":4,"edgeCount":3,"causalEdgeCount":2,"recommendedRoot":{"addr":"js:valkGame.rawCoins","proof":"proven-causal-root","relation":"x100"}}"""
        val mergedVf = org.json.JSONObject(WebsiteMemoryEngine.mergeMultiFrameResults(listOf(vfSkip, vfHit), "traceValueFlow"))
        assertTrue(mergedVf.optBoolean("ok"))
        assertEquals(2, mergedVf.optInt("causalEdgeCount"))
        assertEquals("js:valkGame.rawCoins", mergedVf.optJSONObject("recommendedRoot")?.optString("addr"))

        val fpJson = """{"kind":"js","sib":["hp","mana","armor"],"toks":["scene","actors","coins"]}"""
        val entry = MemWatchEntry(
            id = "PAGE_WASM|js:scene.actors[0].coins",
            scope = MemScope.PAGE_WASM,
            addr = "js:scene.actors[0].coins",
            label = "ActorCoins",
            dataType = MemDataType.INT32,
            currentValue = "54321",
            originalValue = "54321",
            savedFingerprint = fpJson
        )
        val table = MemSavedTable("t_v72", "Valkyrie Table", "127.0.0.1", 1000L, listOf(entry))
        val decTable = MemoryCheatTableCodec.decodeSingleTable(MemoryCheatTableCodec.encodeSingleTable(table))
        assertTrue(decTable != null)
        assertEquals(fpJson, decTable!!.entries[0].savedFingerprint)

        val recipe = MemCheatRecipe(
            id = "r_v72",
            name = "ActorCoins",
            origin = "127.0.0.1",
            targetAddr = "js:scene.actors[0].coins",
            targetType = MemDataType.INT32,
            savedFingerprint = fpJson,
            rule = MemFreezeRule.EXACT,
            targetValue = "999999"
        )
        val decRec = MemCheatRecipeCodec.decode(MemCheatRecipeCodec.encode(listOf(recipe)))
        assertEquals(1, decRec.size)
        assertEquals(fpJson, decRec[0].savedFingerprint)
    }

    @Test
    fun benchmarkHostDetectionCoversSpeedometer31() {
        assertTrue(HybridEngineBridge.isBenchmarkUrl("https://browserbench.org/Speedometer3.1/"))
        assertTrue(HybridEngineBridge.isHeavy3dGameUrl("https://browserbench.org/Speedometer3.1/"))
        assertFalse(HybridEngineBridge.isPure3dGameUrl("https://browserbench.org/Speedometer3.1/"))
    }

    @Test
    fun contentBlockerHostCacheAndBootstrapCacheClear() {
        val fs = ContentBlocker.parse("||ads.example.com^\n||tracker.net^\n@@||safe.ads.example.com^")
        assertTrue(ContentBlocker.shouldBlock(fs, "https://ads.example.com/banner.js", "news.org"))
        assertTrue(ContentBlocker.shouldBlock(fs, "https://ads.example.com/pixel.gif", "news.org"))
        assertFalse(ContentBlocker.shouldBlock(fs, "https://safe.ads.example.com/ok.js", "news.org"))
        assertFalse(ContentBlocker.shouldBlock(fs, "https://ads.example.com/self.js", "ads.example.com"))
        HybridEngineBridge.clearBootstrapCache()
    }
}
