package com.fable.browser.engine

import com.fable.browser.data.prefs.Settings
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Level11SnapshotTest {

    @Test
    fun `native devtools core level 11 procfs snapshot returns structured process and vma fields`() {
        val raw = NativeDevToolsCore.readLevel11ProcessSnapshot()
        val obj = JSONObject(raw)
        assertTrue(obj.optBoolean("ok"))
        assertEquals(11, obj.optInt("level"))
        assertTrue(obj.has("process"))
        assertTrue(obj.has("statusKb"))
        assertTrue(obj.has("smapsRollupKb"))
        assertTrue(obj.has("vmaSummary"))
        assertTrue(obj.optJSONObject("process")!!.optLong("threads") >= 1L)
    }

    @Test
    fun `level 11 process delta computes exact memory vma thread and cpu diffs`() {
        val start = JSONObject("""
            {
              "capturedAtEpochMs": 1000,
              "process": {"threads": 20, "fdCount": 50, "utimeTicks": 100, "stimeTicks": 40, "minflt": 500, "majflt": 2, "voluntaryCtxtSwitches": 10, "nonvoluntaryCtxtSwitches": 3},
              "statusKb": {"vmRss": 100000, "vmSize": 500000, "vmData": 40000},
              "smapsRollupKb": {"pss": 80000, "privateDirty": 60000, "anonymous": 55000, "swapPss": 0},
              "vmaSummary": {"totalRegions": 300, "totalKb": 500000, "rwxRegions": 4, "rwxKb": 1024},
              "io": {"rchar": 1000, "wchar": 500, "readBytes": 0, "writeBytes": 0}
            }
        """.trimIndent())
        val end = JSONObject("""
            {
              "capturedAtEpochMs": 4500,
              "process": {"threads": 23, "fdCount": 54, "utimeTicks": 135, "stimeTicks": 52, "minflt": 620, "majflt": 3, "voluntaryCtxtSwitches": 18, "nonvoluntaryCtxtSwitches": 5},
              "statusKb": {"vmRss": 112000, "vmSize": 520000, "vmData": 44000},
              "smapsRollupKb": {"pss": 86000, "privateDirty": 64000, "anonymous": 58000, "swapPss": 128},
              "vmaSummary": {"totalRegions": 312, "totalKb": 520000, "rwxRegions": 6, "rwxKb": 2048},
              "io": {"rchar": 2500, "wchar": 1500, "readBytes": 4096, "writeBytes": 8192}
            }
        """.trimIndent())

        val delta = Level11SnapshotCollector.computeProcessDelta(start, end)
        assertTrue(delta.optBoolean("ok"))
        assertEquals(3500L, delta.optLong("elapsedMs"))
        assertEquals(12000L, delta.optLong("deltaVmRssKb"))
        assertEquals(6000L, delta.optLong("deltaPssKb"))
        assertEquals(4000L, delta.optLong("deltaPrivateDirtyKb"))
        assertEquals(12L, delta.optLong("deltaVmaRegions"))
        assertEquals(2L, delta.optLong("deltaRwxJitRegions"))
        assertEquals(1024L, delta.optLong("deltaRwxJitKb"))
        assertEquals(3L, delta.optLong("deltaThreads"))
        assertEquals(4L, delta.optLong("deltaFdCount"))
        assertEquals(35L, delta.optLong("deltaUtimeTicks"))
        assertEquals(1500L, delta.optLong("deltaIoRchar"))
        assertEquals(8192L, delta.optLong("deltaIoWriteBytes"))
    }

    @Test
    fun `gecko rdp level 11 snapshot fails gracefully when socket is unavailable`() {
        val client = GeckoRdpClient("com.fable.browser.nonexistent.test")
        val snap = client.captureLevel11Snapshot("https://example.com")
        assertFalse(snap.optBoolean("ok"))
        assertEquals(11, snap.optInt("level"))
        assertTrue(snap.optBoolean("zeroPageCodeMutation"))
        assertTrue(snap.optString("error").isNotBlank())
    }

    @Test
    fun `blink archive memory script includes all level 1 through 10 read-only collectors without page mutation`() {
        val js = HybridEngineBridge.buildBlinkArchiveScript(
            reqId = "req-l11",
            mode = "memory",
            incognito = false,
            settings = Settings(),
            continuous = true,
            extraObservedUrls = listOf("https://example.com/game.wasm")
        )
        val requiredArtifacts = listOf(
            "memory/l1-js-heap-graph.json",
            "memory/l2-dom-and-ui.json",
            "memory/l2-shadow-dom.json",
            "memory/l3-binary-buffers.json",
            "memory/l4-storage-and-origin.json",
            "memory/l5-descriptors-and-prototypes.json",
            "memory/l6-wasm-inventory.json",
            "memory/l7-workers-and-realms.json",
            "memory/l8-graphics-and-media.json",
            "memory/l9-network-and-protocols.json",
            "memory/l10-provenance-and-timeline.json",
            "heap_raw",
            "sparse-64k-pages",
            "getShaderSource",
            "getArchiveControlState",
            "Object.getOwnPropertyDescriptor"
        )
        for (marker in requiredArtifacts) {
            assertTrue("Missing $marker in Blink archive script", js.contains(marker))
        }
        // Strict zero page-code edit guarantee: must not monkey-patch page prototypes or globals
        assertFalse(js.contains("Object.defineProperty(window"))
        assertFalse(js.contains("WebAssembly.Memory ="))
        assertFalse(js.contains("window.fetch ="))
    }

    @Test
    fun `gecko rdp readPacket rejects malformed nul header immediately without hanging`() {
        val nulStream = java.io.ByteArrayInputStream(ByteArray(32))
        var threw = false
        try {
            GeckoRdpClient.readPacket(nulStream)
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue("Expected IllegalStateException on malformed NUL RDP header", threw)
    }
}
