package com.fable.browser.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class DevToolsEngineTest {

    @Test
    fun `console risk classifier distinguishes read-only vs mutating vs critical vs pc-only commands`() {
        val safe = WebsiteDevToolsEngine.analyzeCommandRisk("document.title + ' ' + window.innerWidth")
        assertFalse(safe.mutatesPage)
        assertEquals(DevToolsRiskLevel.SAFE, safe.level)
        assertTrue(safe.unsupportedApis.isEmpty())

        val propWrite = WebsiteDevToolsEngine.analyzeCommandRisk("player.coins = 999999")
        assertTrue(propWrite.mutatesPage)
        assertEquals(DevToolsRiskLevel.HIGH, propWrite.level)
        assertTrue(propWrite.rollbackSupported)
        assertTrue(propWrite.targets.contains("player.coins"))

        val storageWrite = WebsiteDevToolsEngine.analyzeCommandRisk("""localStorage.setItem("save", "1")""")
        assertTrue(storageWrite.mutatesPage)
        assertEquals(DevToolsRiskLevel.HIGH, storageWrite.level)
        assertTrue(storageWrite.rollbackSupported)

        val domWrite = WebsiteDevToolsEngine.analyzeCommandRisk("""el.setAttribute("data-x", "1")""")
        assertTrue(domWrite.mutatesPage)
        assertEquals(DevToolsRiskLevel.MEDIUM, domWrite.level)

        val critical = WebsiteDevToolsEngine.analyzeCommandRisk("""eval("alert(1)")""")
        assertTrue(critical.mutatesPage)
        assertEquals(DevToolsRiskLevel.CRITICAL, critical.level)

        val proto = WebsiteDevToolsEngine.analyzeCommandRisk("""Object.defineProperty(window, "x", { value: 1 })""")
        assertTrue(proto.mutatesPage)
        assertEquals(DevToolsRiskLevel.CRITICAL, proto.level)

        val pcOnly = WebsiteDevToolsEngine.analyzeCommandRisk("navigator.usb.requestDevice({ filters: [] })")
        assertTrue(pcOnly.unsupportedApis.isNotEmpty())
        assertTrue(pcOnly.observabilityNote.contains("Not supported on this device/engine"))

        val cdpOnly = WebsiteDevToolsEngine.analyzeCommandRisk("chrome.debugger.attach({ tabId: 1 }, '1.3')")
        assertTrue(cdpOnly.unsupportedApis.isNotEmpty())
    }

    @Test
    fun `native devtools core indexes diffs retainers leakScore engineDiagnostics and flameProfile`() {
        NativeDevToolsCore.clearSnapshots()
        val s1 = """{"ts":1000,"domNodes":20,"detachedDom":0,"abBytes":1024,"wasmBytes":0,"jsHeapUsed":50000,"jsHeapTotal":100000,"jsHeapLimit":32000000,"retainers":[],"ctors":[{"n":"Object","c":50,"b":5000}]}"""
        val s2 = """{"ts":2000,"domNodes":24,"detachedDom":3,"abBytes":4096,"wasmBytes":65536,"jsHeapUsed":95000,"jsHeapTotal":100000,"jsHeapLimit":32000000,"retainers":["window.leaks[0] -> HTMLDivElement"],"ctors":[{"n":"Object","c":220,"b":120000},{"n":"LeakNode","c":80,"b":9600}]}"""

        val r1 = JSONObject(NativeDevToolsCore.indexHeapSnapshot("t1", s1))
        val r2 = JSONObject(NativeDevToolsCore.indexHeapSnapshot("t2", s2))
        val diff = JSONObject(NativeDevToolsCore.diffHeapSnapshots("t1", "t2"))

        assertTrue(r1.optBoolean("ok"))
        assertEquals(50L, r1.optLong("totalObjects"))
        assertEquals(32000000L, r1.optLong("jsHeapLimit"))
        assertTrue(r2.optBoolean("ok"))
        assertEquals(300L, r2.optLong("totalObjects"))
        assertEquals(3L, r2.optLong("detachedDom"))
        assertEquals(1, r2.optJSONArray("retainers")?.length())
        assertTrue(diff.optBoolean("ok"))
        assertEquals(250L, diff.optLong("deltaObjects"))
        assertEquals(3L, diff.optLong("deltaDetachedDom"))
        assertTrue(diff.optInt("leakScore") > 0)
        assertTrue(JSONObject(NativeDevToolsCore.readProcessMemStats()).optBoolean("ok"))

        val diag = JSONObject(NativeDevToolsCore.readEngineDiagnostics())
        assertTrue(diag.optBoolean("ok"))
        assertTrue((diag.optJSONArray("threadGroups")?.length() ?: 0) >= 1)

        val flame = JSONObject(NativeDevToolsCore.aggregateFlameProfile("""[{"n":"render","k":"js","ms":60},{"n":"render","k":"js","ms":20},{"n":"paint","k":"dom","ms":20}]"""))
        assertTrue(flame.optBoolean("ok"))
        assertEquals(100L, flame.optLong("totalMs"))
        assertEquals(80, flame.optJSONArray("nodes")?.optJSONObject(0)?.optInt("pct"))
    }

    @Test
    fun `gecko rdp packet framing roundtrips cleanly`() {
        val req = JSONObject().put("to", "root").put("type", "listTabs")
        val encoded = GeckoRdpClient.encodeRdpPacket(req)
        val decoded = GeckoRdpClient.readPacket(ByteArrayInputStream(encoded))
        assertNotNull(decoded)
        assertEquals("root", decoded?.optString("to"))
        assertEquals("listTabs", decoded?.optString("type"))
    }

    @Test
    fun `open modes console modes and 14 panel tabs roundtrip cleanly`() {
        DevToolsOpenMode.entries.forEach { m ->
            assertEquals(m, DevToolsOpenMode.fromCode(m.code))
        }
        DevToolsConsoleMode.entries.forEach { m ->
            assertEquals(m, DevToolsConsoleMode.fromCode(m.code))
        }
        assertEquals(14, DevToolsPanelTab.entries.size)
        val boot = WebsiteDevToolsEngine.buildBootstrapScript()
        assertTrue(boot.contains(WebsiteDevToolsEngine.CHANNEL_ID))
        assertFalse(boot.contains("__DT_CH_ARG__"))
    }

    @Test
    fun `console risk classifier flags classList style and array mutations for safe rebuild`() {
        val cls = WebsiteDevToolsEngine.analyzeCommandRisk("""document.querySelector('#b').classList.add('x')""")
        assertTrue(cls.mutatesPage)
        assertTrue(cls.rollbackSupported)

        val arr = WebsiteDevToolsEngine.analyzeCommandRisk("dtLab.items.push(999)")
        assertTrue(arr.mutatesPage)

        val boot = WebsiteDevToolsEngine.buildBootstrapScript()
        assertTrue(boot.contains("console_rollback_all"))
        assertTrue(boot.contains("console_preserve_log"))
        assertTrue(boot.contains("ShadowXHR"))
        assertTrue(boot.contains("ShadowWS"))
    }
}
