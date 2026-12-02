package com.fable.browser.engine

import android.content.Context
import com.fable.browser.data.prefs.SettingsStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

enum class DevToolsPanelTab(val label: String, val shortLabel: String) {
    ELEMENTS("Elements", "Elements"),
    CONSOLE("Console", "Console"),
    SOURCES("Sources", "Sources"),
    NETWORK("Network", "Network"),
    DEBUGGER("Debugger", "Debug"),
    PERFORMANCE("Performance", "Performance"),
    MEMORY("Memory", "Memory"),
    APPLICATION("Application", "Application"),
    SECURITY("Security", "Security"),
    AUDIT("Lighthouse", "Lighthouse"),
    RECORDER("Recorder", "Recorder"),
    INSIGHTS("Performance Insights", "Insights"),
    ISSUES("Issues", "Issues"),
    GRAPHICS("Graphics", "GPU")
}

data class DevToolsConsoleEntry(
    val ts: Long,
    val level: String,
    val text: String,
    val stack: String = "",
    val source: String = ""
)

data class DevToolsDiffRow(
    val kind: String,
    val target: String,
    val before: String,
    val after: String
)

data class DevToolsTxRecord(
    val txId: String,
    val ts: Long,
    val code: String,
    val mode: String,
    val result: String,
    val diffs: List<DevToolsDiffRow>,
    val rolledBack: Boolean = false
)

data class DevToolsDomNode(
    val nodeId: Int,
    val depth: Int,
    val tag: String,
    val id: String,
    val cls: String,
    val text: String,
    val childCount: Int,
    val path: String,
    val attrs: List<Pair<String, String>> = emptyList()
)

data class DevToolsCssRule(
    val selector: String,
    val source: String,
    val decls: List<Pair<String, String>>
)

data class DevToolsBreadcrumb(
    val nodeId: Int,
    val label: String
)

data class DevToolsNodeDetail(
    val nodeId: Int,
    val tag: String,
    val path: String,
    val text: String,
    val attrs: List<Pair<String, String>>,
    val styles: List<Pair<String, String>>,
    val boxW: Int,
    val boxH: Int,
    val margin: String,
    val border: String,
    val padding: String,
    val a11yRole: String,
    val a11yName: String,
    val a11yTabIndex: Int,
    val listeners: List<String>,
    val matchedRules: List<DevToolsCssRule> = emptyList(),
    val classes: List<String> = emptyList(),
    val ancestors: List<DevToolsBreadcrumb> = emptyList()
)

data class DevToolsNetworkItem(
    val ts: Long,
    val kind: String,
    val method: String,
    val url: String,
    val status: Int,
    val blocked: Boolean,
    val durationMs: Long,
    val size: Long,
    val mime: String,
    val preview: String,
    val startMs: Long = 0L,
    val shortName: String = ""
)

data class DevToolsSourceItem(
    val id: String,
    val kind: String,
    val url: String,
    val size: Int,
    val preview: String,
    val folder: String = "",
    val shortName: String = ""
)

data class DevToolsHeapCtor(
    val name: String,
    val count: Long,
    val bytes: Long,
    val deltaCount: Long = 0L,
    val deltaBytes: Long = 0L
)

data class DevToolsHeapSnapshot(
    val id: String,
    val label: String,
    val ts: Long,
    val totalObjects: Long,
    val totalBytes: Long,
    val domNodes: Long,
    val detachedDom: Long,
    val abBytes: Long,
    val wasmBytes: Long,
    val jsHeapUsed: Long,
    val jsHeapTotal: Long,
    val jsHeapLimit: Long = 0L,
    val retainers: List<String> = emptyList(),
    val topCtors: List<DevToolsHeapCtor>
)

data class DevToolsHeapDiff(
    val baseId: String,
    val targetId: String,
    val deltaObjects: Long,
    val deltaBytes: Long,
    val deltaDom: Long,
    val deltaDetachedDom: Long,
    val deltaAbBytes: Long,
    val deltaWasmBytes: Long,
    val leakScore: Int = 0,
    val deltas: List<DevToolsHeapCtor>
)

data class DevToolsProcessMem(
    val vmRssKb: Long = 0L,
    val vmDataKb: Long = 0L,
    val threads: Long = 0L,
    val fdCount: Long = 0L,
    val nativeCoreActive: Boolean = false
)

data class DevToolsPerfRow(
    val name: String,
    val kind: String,
    val selfMs: Long,
    val totalMs: Long
)

data class DevToolsPerfEvent(
    val tsMs: Long,
    val type: String,
    val name: String,
    val durMs: Long
)

data class DevToolsPerfSnapshot(
    val recording: Boolean = false,
    val ttfbMs: Long = 0L,
    val dclMs: Long = 0L,
    val loadMs: Long = 0L,
    val fcpMs: Long = 0L,
    val tbtMs: Long = 0L,
    val cls: Double = 0.0,
    val longTaskCount: Int = 0,
    val fps: Int = 0,
    val avgFrameMs: Double = 0.0,
    val p95FrameMs: Double = 0.0,
    val frameSamples: Int = 0,
    val frameHistory: List<Float> = emptyList(),
    val bottomUp: List<DevToolsPerfRow> = emptyList(),
    val events: List<DevToolsPerfEvent> = emptyList()
)

data class DevToolsGraphicsInfo(
    val canvases: List<String> = emptyList(),
    val webglAvailable: Boolean = false,
    val webglVendor: String = "",
    val webglRenderer: String = "",
    val webglVersion: String = "",
    val maxTextureSize: Int = 0,
    val extCount: Int = 0,
    val webgpuAvailable: Boolean = false,
    val wasmAvailable: Boolean = false
)

data class DevToolsFootprintAudit(
    val clean: Boolean = true,
    val leakedGlobalsCount: Int = 0,
    val addedDevToolsKeysCount: Int = 0,
    val nativeSignaturesIntact: Boolean = true,
    val observeMutations: Int = 0,
    val activeHooks: List<String> = emptyList()
)

data class DevToolsSecurityInfo(
    val origin: String = "",
    val host: String = "",
    val protocol: String = "",
    val isSecureContext: Boolean = false,
    val crossOriginIsolated: Boolean = false,
    val cspMetas: List<String> = emptyList(),
    val mixedContentCount: Int = 0,
    val iframeCount: Int = 0,
    val crossOriginIframeCount: Int = 0,
    val footprint: DevToolsFootprintAudit = DevToolsFootprintAudit()
)

data class DevToolsAuditIssue(
    val category: String,
    val severity: String,
    val message: String
)

data class DevToolsAuditReport(
    val perfScore: Int,
    val a11yScore: Int,
    val bestPracticesScore: Int,
    val seoScore: Int,
    val issues: List<DevToolsAuditIssue>
)

data class DevToolsInsightItem(
    val severity: String,
    val title: String,
    val metric: String,
    val detail: String
)

data class DevToolsIssueItem(
    val severity: String,
    val count: Int,
    val title: String,
    val detail: String
)

data class DevToolsCapabilityItem(
    val name: String,
    val status: String
)

data class DevToolsRecorderStep(
    val ts: Long,
    val action: String,
    val selector: String,
    val value: String
)

data class DevToolsTargetTabInfo(
    val id: String,
    val title: String,
    val url: String,
    val isBlink: Boolean
)


data class DevToolsWsFrame(val ts: Long, val url: String, val dir: String, val size: Int, val preview: String)
data class DevToolsSourceMatch(val file: String, val line: Int, val snippet: String)
data class DevToolsWatchItem(val expr: String, val value: String, val ok: Boolean)
data class DevToolsBreakpointItem(val kind: String, val target: String, val cond: String)
data class DevToolsBpHit(val ts: Long, val kind: String, val target: String, val detail: String, val stack: String)
data class DevToolsFlameNode(val name: String, val kind: String, val selfMs: Long, val hits: Long, val pct: Int)
data class DevToolsEngineDiag(
    val pssKb: Long = 0L,
    val privateDirtyKb: Long = 0L,
    val sharedCleanKb: Long = 0L,
    val swapPssKb: Long = 0L,
    val anonKb: Long = 0L,
    val vmRssKb: Long = 0L,
    val threads: Long = 0L,
    val fdCount: Long = 0L,
    val utimeTicks: Long = 0L,
    val stimeTicks: Long = 0L,
    val minflt: Long = 0L,
    val majflt: Long = 0L,
    val threadGroups: List<Pair<String, Int>> = emptyList()
)

data class DevToolsUiState(
    val isOpen: Boolean = false,
    val openMode: DevToolsOpenMode = DevToolsOpenMode.BOTTOM_SPLIT,
    val activeTab: DevToolsPanelTab = DevToolsPanelTab.ELEMENTS,
    val dockHeightFraction: Float = 0.46f,
    val floatingCollapsed: Boolean = false,
    val busy: Boolean = false,
    val statusLine: String = "Ready (zero load when closed)",
    val engineLabel: String = "GeckoView",
    val targetTabId: String = "",
    val targetTitle: String = "",
    val targetUrl: String = "",
    val availableTabs: List<DevToolsTargetTabInfo> = emptyList(),
    // Console + Safe Rebuild / Shadow Preview / Approve & Run / Rollback
    val consoleMode: DevToolsConsoleMode = DevToolsConsoleMode.OBSERVE,
    val consoleLevelFilter: String = "all",
    val preserveLog: Boolean = true,
    val consoleLogs: List<DevToolsConsoleEntry> = emptyList(),
    val consoleHistory: List<String> = emptyList(),
    val pendingRisk: ConsoleRiskAssessment? = null,
    val lastPreviewResult: String = "",
    val previewShadowLogs: List<String> = emptyList(),
    val previewDiffs: List<DevToolsDiffRow> = emptyList(),
    val transactions: List<DevToolsTxRecord> = emptyList(),
    // Elements
    val domQuery: String = "",
    val domDoctype: String = "<!DOCTYPE html>",
    val domNodes: List<DevToolsDomNode> = emptyList(),
    val selectedNode: DevToolsNodeDetail? = null,
    val pickerActive: Boolean = false,
    // Network
    val networkFilter: String = "all",
    val networkItems: List<DevToolsNetworkItem> = emptyList(),
    val blockedPatterns: List<String> = emptyList(),
    // Sources
    val sources: List<DevToolsSourceItem> = emptyList(),
    val selectedSource: DevToolsSourceItem? = null,
    // Application / Storage
    val localStorage: List<Pair<String, String>> = emptyList(),
    val sessionStorage: List<Pair<String, String>> = emptyList(),
    val cookies: List<Pair<String, String>> = emptyList(),
    val manifestUrl: String = "",
    val swSupported: Boolean = false,
    val swController: String = "",
    val cacheSupported: Boolean = false,
    // Memory (C++20 native indexed)
    val heapSnapshots: List<DevToolsHeapSnapshot> = emptyList(),
    val heapDiff: DevToolsHeapDiff? = null,
    val processMem: DevToolsProcessMem = DevToolsProcessMem(),
    // Performance
    val perf: DevToolsPerfSnapshot = DevToolsPerfSnapshot(),
    // Graphics
    val graphics: DevToolsGraphicsInfo = DevToolsGraphicsInfo(),
    // Security & Zero-Footprint Audit
    val security: DevToolsSecurityInfo = DevToolsSecurityInfo(),
    // Lighthouse Audit
    val audit: DevToolsAuditReport? = null,
    // Performance Insights
    val insights: List<DevToolsInsightItem> = emptyList(),
    val insightsRan: Boolean = false,
    // Issues
    val issues: List<DevToolsIssueItem> = emptyList(),
    // Capabilities
    val capabilities: List<DevToolsCapabilityItem> = emptyList(),
    // Recorder
    val recorderActive: Boolean = false,
    val recordedSteps: List<DevToolsRecorderStep> = emptyList(),
    val lastReplaySummary: String = "",
    // Level 2++ / 3 / 4 State
    val consoleCompletions: List<String> = emptyList(),
    val wsFrames: List<DevToolsWsFrame> = emptyList(),
    val sourceSearchMatches: List<DevToolsSourceMatch> = emptyList(),
    val watchExprs: List<String> = listOf("document.title", "location.pathname"),
    val watchResults: List<DevToolsWatchItem> = emptyList(),
    val breakpoints: List<DevToolsBreakpointItem> = emptyList(),
    val bpHits: List<DevToolsBpHit> = emptyList(),
    val rdpStatus: GeckoRdpClient.RdpStatus = GeckoRdpClient.RdpStatus(),
    val engineDiag: DevToolsEngineDiag = DevToolsEngineDiag(),
    val flameNodes: List<DevToolsFlameNode> = emptyList()
)

@Singleton
class DevToolsManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tabManager: TabManager,
    private val proxyConfig: ProxyConfig,
    private val settingsStore: SettingsStore,
    private val engineManager: EngineManager
) {
    private val rdpClient: GeckoRdpClient by lazy { GeckoRdpClient(context.packageName) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(DevToolsUiState())
    val state: StateFlow<DevToolsUiState> = _state.asStateFlow()

    private var pollJob: Job? = null
    private var snapSeq = 1

    init {
        scope.launch {
            val savedMode = runCatching { settingsStore.settings.first().devToolsOpenMode }.getOrDefault("bottom")
            _state.update { it.copy(openMode = DevToolsOpenMode.fromCode(savedMode)) }
        }
    }

    fun open(mode: DevToolsOpenMode? = null) {
        val targetMode = mode ?: _state.value.openMode
        syncTabList()
        _state.update {
            it.copy(
                isOpen = true,
                openMode = targetMode,
                floatingCollapsed = false,
                statusLine = "Connecting DevTools..."
            )
        }
        if (mode != null) {
            scope.launch { runCatching { settingsStore.setDevToolsOpenMode(mode.code) } }
        }
        startLivePoll()
        scope.launch {
            val ping = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "ping"))) }.getOrNull()
            if (ping?.optBoolean("ok", false) == true) {
                val iso = if (ping.optBoolean("isolatedFallback", false)) " (CSP-isolated)" else ""
                _state.update { it.copy(statusLine = "Attached$iso") }
            }
            refreshCurrentPanel()
        }
    }

    fun close() {
        pollJob?.cancel()
        pollJob = null
        val wasOpen = _state.value.isOpen
        _state.update {
            it.copy(
                isOpen = false,
                pickerActive = false,
                pendingRisk = null,
                previewDiffs = emptyList(),
                previewShadowLogs = emptyList(),
                statusLine = "Closed (hooks detached)"
            )
        }
        if (wasOpen) {
            scope.launch {
                runCatching { rdpClient.disconnect(); engineManager.setRemoteDebuggingEnabled(false) }
                runPageCmd(JSONObject().put("op", "destroy"))
            }
        }
    }

    fun toggle(mode: DevToolsOpenMode? = null) {
        if (_state.value.isOpen) close() else open(mode)
    }

    fun setOpenMode(mode: DevToolsOpenMode) {
        _state.update { it.copy(openMode = mode, floatingCollapsed = false) }
        scope.launch { runCatching { settingsStore.setDevToolsOpenMode(mode.code) } }
    }

    fun cycleDockHeight() {
        _state.update {
            val next = when {
                it.dockHeightFraction < 0.50f -> 0.62f
                it.dockHeightFraction < 0.75f -> 0.86f
                else -> 0.44f
            }
            it.copy(dockHeightFraction = next)
        }
    }

    fun toggleFloatingCollapsed() {
        _state.update { it.copy(floatingCollapsed = !it.floatingCollapsed) }
    }

    fun selectPanel(tab: DevToolsPanelTab) {
        _state.update { it.copy(activeTab = tab) }
        refreshPanel(tab)
    }

    fun selectTargetTab(tabId: String) {
        val target = tabManager.tabs.value.firstOrNull { it.id == tabId } ?: return
        tabManager.selectTab(target.id)
        syncTabList()
        _state.update {
            it.copy(
                targetTabId = target.id,
                targetTitle = target.title.value.ifBlank { target.url.value },
                targetUrl = target.url.value,
                selectedNode = null,
                pendingRisk = null,
                previewDiffs = emptyList(),
                previewShadowLogs = emptyList()
            )
        }
        refreshCurrentPanel()
    }

    fun reloadTargetTab() {
        val t = resolveTargetTab()
        if (t != null) {
            if (t.isHybridBlink.value) t.hybridController?.reload() else t.session.reload()
        }
        scope.launch {
            delay(650)
            refreshCurrentPanel()
        }
    }

    fun onActiveTabChanged() {
        if (!_state.value.isOpen) return
        syncTabList()
        refreshCurrentPanel()
    }

    fun setConsoleMode(mode: DevToolsConsoleMode) {
        _state.update { it.copy(consoleMode = mode, pendingRisk = null) }
    }

    fun setConsoleLevelFilter(level: String) {
        _state.update { it.copy(consoleLevelFilter = level) }
    }

    fun clearConsole() {
        scope.launch {
            runPageCmd(JSONObject().put("op", "console_clear"))
            _state.update { it.copy(consoleLogs = emptyList(), statusLine = "Console cleared") }
        }
    }

    fun togglePreserveLog() {
        val next = !_state.value.preserveLog
        _state.update { it.copy(preserveLog = next, statusLine = if (next) "Preserve Log ON (guards against page console.clear)" else "Preserve Log OFF") }
        scope.launch {
            runPageCmd(JSONObject().put("op", "console_preserve_log").put("enabled", next))
        }
    }

    fun rollbackAllTransactions() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "console_rollback_all"))
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            val ok = obj?.optBoolean("ok", false) == true
            val cnt = obj?.optInt("rolledBackCount", 0) ?: 0
            val restored = obj?.optInt("restored", 0) ?: 0
            _state.update { st ->
                st.copy(
                    transactions = if (ok) st.transactions.map { it.copy(rolledBack = true) } else st.transactions,
                    statusLine = if (ok) "Rolled back $cnt transaction(s) ($restored change(s) restored)" else "Rollback all failed"
                )
            }
            refreshCurrentPanel()
        }
    }

    fun dismissPendingRisk() {
        _state.update { it.copy(pendingRisk = null, previewDiffs = emptyList(), previewShadowLogs = emptyList(), lastPreviewResult = "") }
    }

    fun submitConsoleCommand(rawCode: String) {
        val code = rawCode.trim()
        if (code.isEmpty()) return
        val risk = WebsiteDevToolsEngine.analyzeCommandRisk(code)
        _state.update {
            val hist = (listOf(code) + it.consoleHistory.filterNot { h -> h == code }).take(30)
            it.copy(consoleHistory = hist)
        }

        if (risk.unsupportedApis.isNotEmpty()) {
            _state.update {
                it.copy(
                    pendingRisk = risk,
                    previewDiffs = emptyList(),
                    previewShadowLogs = emptyList(),
                    lastPreviewResult = "Not supported on this device/engine: ${risk.unsupportedApis.joinToString(", ")}",
                    statusLine = "PC-only API detected: ${risk.unsupportedApis.first()}"
                )
            }
            return
        }

        if (!risk.mutatesPage) {
            executeConsoleInternal(code, DevToolsConsoleMode.OBSERVE, risk)
            return
        }

        when (_state.value.consoleMode) {
            DevToolsConsoleMode.PREVIEW -> {
                _state.update { it.copy(pendingRisk = risk) }
                executeConsoleInternal(code, DevToolsConsoleMode.PREVIEW, risk)
            }
            DevToolsConsoleMode.OBSERVE, DevToolsConsoleMode.COMMIT -> {
                _state.update {
                    it.copy(
                        pendingRisk = risk,
                        previewDiffs = emptyList(),
                        previewShadowLogs = emptyList(),
                        lastPreviewResult = "",
                        statusLine = "Warning: ${risk.level.label} — choose Safe Rebuild or Approve & Run"
                    )
                }
            }
        }
    }

    fun previewPendingCommand() {
        val risk = _state.value.pendingRisk ?: return
        executeConsoleInternal(risk.code, DevToolsConsoleMode.PREVIEW, risk)
    }

    fun approveAndRunPendingCommand() {
        val risk = _state.value.pendingRisk ?: return
        executeConsoleInternal(risk.code, DevToolsConsoleMode.COMMIT, risk)
    }

    fun rollbackTransaction(txId: String) {
        if (txId.isBlank()) return
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "console_rollback").put("txId", txId))
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            val ok = obj?.optBoolean("ok", false) == true
            val restored = obj?.optInt("restored", 0) ?: 0
            _state.update { st ->
                st.copy(
                    transactions = st.transactions.map { t -> if (t.txId == txId && ok) t.copy(rolledBack = true) else t },
                    statusLine = if (ok) "Rolled back $txId ($restored change(s) restored)" else "Rollback failed: ${obj?.optString("error")}"
                )
            }
            refreshCurrentPanel()
        }
    }

    private fun executeConsoleInternal(code: String, mode: DevToolsConsoleMode, risk: ConsoleRiskAssessment) {
        scope.launch {
            _state.update { it.copy(busy = true) }
            val raw = runPageCmd(JSONObject().apply {
                put("op", "console_exec")
                put("mode", mode.code)
                put("code", code)
            })
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            val ok = obj?.optBoolean("ok", false) == true
            val resText = obj?.optString("result").orEmpty()
            val errText = obj?.optString("error").orEmpty()
            val txId = obj?.optString("txId").orEmpty()
            val diffs = parseDiffs(obj?.optJSONArray("diffs"))
            val sLogsArr = obj?.optJSONArray("shadowLogs")
            val sLogs = if (sLogsArr != null) (0 until sLogsArr.length()).map { sLogsArr.optString(it) } else emptyList()

            _state.update { st ->
                val nextLogs = (st.consoleLogs + DevToolsConsoleEntry(
                    ts = System.currentTimeMillis(),
                    level = if (ok) "info" else "error",
                    text = "[${mode.label}] > $code\n${if (ok) "← $resText" else "✖ $errText"}",
                    source = "console"
                )).takeLast(400)

                val nextTx = if (mode == DevToolsConsoleMode.COMMIT && (txId.isNotBlank() || diffs.isNotEmpty())) {
                    (listOf(DevToolsTxRecord(txId, System.currentTimeMillis(), code, mode.label, if (ok) resText else errText, diffs)) + st.transactions).take(30)
                } else st.transactions

                st.copy(
                    busy = false,
                    consoleLogs = nextLogs,
                    pendingRisk = if (mode == DevToolsConsoleMode.PREVIEW) risk else null,
                    previewDiffs = if (mode == DevToolsConsoleMode.PREVIEW) diffs else emptyList(),
                    previewShadowLogs = if (mode == DevToolsConsoleMode.PREVIEW) sLogs else emptyList(),
                    lastPreviewResult = if (mode == DevToolsConsoleMode.PREVIEW) (if (ok) resText else "Error: $errText") else "",
                    transactions = nextTx,
                    statusLine = when {
                        mode == DevToolsConsoleMode.PREVIEW && ok -> "Safe Rebuild: ${diffs.size} diff(s) simulated — real page untouched"
                        mode == DevToolsConsoleMode.COMMIT && ok && txId.isNotBlank() -> "Committed ($txId, ${diffs.size} change(s) — Rollback ready)"
                        ok -> "Evaluated (${mode.label})"
                        else -> "Console error: $errText"
                    }
                )
            }
            drainConsole()
        }
    }

    // --- Elements / DOM ---
    fun refreshDomTree(query: String = _state.value.domQuery) {
        _state.update { it.copy(domQuery = query) }
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "dom_tree").put("query", query).put("maxNodes", 160))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            val arr = obj.optJSONArray("nodes") ?: JSONArray()
            val nodes = ArrayList<DevToolsDomNode>(arr.length())
            for (i in 0 until arr.length()) {
                val n = arr.optJSONObject(i) ?: continue
                nodes += DevToolsDomNode(
                    nodeId = n.optInt("nodeId"),
                    depth = n.optInt("depth"),
                    tag = n.optString("tag"),
                    id = n.optString("id"),
                    cls = n.optString("cls"),
                    text = n.optString("text"),
                    childCount = n.optInt("childCount"),
                    path = n.optString("path"),
                    attrs = parseKvArray(n.optJSONArray("attrs"))
                )
            }
            val dt = obj.optString("doctype").ifBlank { "<!DOCTYPE html>" }
            _state.update { it.copy(domDoctype = dt, domNodes = nodes, statusLine = "DOM: ${nodes.size} nodes") }
            if (_state.value.selectedNode == null && nodes.isNotEmpty()) {
                val bodyNode = nodes.firstOrNull { it.tag == "body" } ?: nodes.first()
                inspectDomNode(bodyNode.nodeId)
            }
        }
    }

    fun inspectDomNode(nodeId: Int) {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "dom_inspect").put("nodeId", nodeId))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            if (!obj.optBoolean("ok", false)) return@launch
            val attrs = parseKvArray(obj.optJSONArray("attrs"))
            val styles = parseKvArray(obj.optJSONArray("styles"))
            val box = obj.optJSONObject("box") ?: JSONObject()
            val a11y = obj.optJSONObject("a11y") ?: JSONObject()
            val listArr = obj.optJSONArray("listeners") ?: JSONArray()
            val listeners = (0 until listArr.length()).map { listArr.optString(it) }
            val clsArr = obj.optJSONArray("classes") ?: JSONArray()
            val classes = (0 until clsArr.length()).map { clsArr.optString(it) }
            val ancArr = obj.optJSONArray("ancestors") ?: JSONArray()
            val ancestors = (0 until ancArr.length()).mapNotNull { i ->
                val a = ancArr.optJSONObject(i) ?: return@mapNotNull null
                DevToolsBreadcrumb(a.optInt("nodeId"), a.optString("label"))
            }
            val rulesArr = obj.optJSONArray("matchedRules") ?: JSONArray()
            val rules = (0 until rulesArr.length()).mapNotNull { i ->
                val r = rulesArr.optJSONObject(i) ?: return@mapNotNull null
                DevToolsCssRule(
                    selector = r.optString("selector"),
                    source = r.optString("source"),
                    decls = parseKvArray(r.optJSONArray("decls"))
                )
            }
            val detail = DevToolsNodeDetail(
                nodeId = obj.optInt("nodeId"),
                tag = obj.optString("tag"),
                path = obj.optString("path"),
                text = obj.optString("text"),
                attrs = attrs,
                styles = styles,
                boxW = box.optInt("w"),
                boxH = box.optInt("h"),
                margin = "${box.optInt("mt")}/${box.optInt("mr")}/${box.optInt("mb")}/${box.optInt("ml")}",
                border = "${box.optInt("bt")}/${box.optInt("br")}/${box.optInt("bb")}/${box.optInt("bl")}",
                padding = "${box.optInt("pt")}/${box.optInt("pr")}/${box.optInt("pb")}/${box.optInt("pl")}",
                a11yRole = a11y.optString("role", "generic"),
                a11yName = a11y.optString("name"),
                a11yTabIndex = a11y.optInt("tabIndex", -1),
                listeners = listeners,
                matchedRules = rules,
                classes = classes,
                ancestors = ancestors
            )
            _state.update { it.copy(selectedNode = detail, statusLine = "Selected \$0 = ${detail.path}") }
        }
    }

    fun editDomNode(nodeId: Int, editKind: String, key: String, value: String) {
        scope.launch {
            val raw = runPageCmd(JSONObject().apply {
                put("op", "dom_edit")
                put("nodeId", nodeId)
                put("editKind", editKind)
                put("key", key)
                put("val", value)
            })
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            val txId = obj?.optString("txId").orEmpty()
            if (obj?.optBoolean("ok", false) == true && txId.isNotBlank()) {
                _state.update { st ->
                    val rec = DevToolsTxRecord(txId, System.currentTimeMillis(), "DOM $editKind $key=$value", "DOM Edit", "ok", listOf(DevToolsDiffRow("dom_$editKind", key.ifBlank { "text" }, "(prev)", value)))
                    st.copy(transactions = (listOf(rec) + st.transactions).take(30), statusLine = "DOM edited ($txId — Rollback ready)")
                }
                inspectDomNode(nodeId)
                refreshDomTree()
            }
        }
    }

    fun toggleElementPicker() {
        val next = !_state.value.pickerActive
        scope.launch {
            runPageCmd(JSONObject().put("op", if (next) "dom_pick_start" else "dom_pick_stop"))
            _state.update { it.copy(pickerActive = next, statusLine = if (next) "Tap any element on page to inspect" else "Element picker off") }
        }
    }

    // --- Network ---
    fun setNetworkFilter(filter: String) { _state.update { it.copy(networkFilter = filter) } }

    fun refreshNetwork() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "network_drain"))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val items = ArrayList<DevToolsNetworkItem>(arr.length())
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val url = it.optString("url")
                items += DevToolsNetworkItem(
                    ts = it.optLong("ts"),
                    kind = it.optString("kind"),
                    method = it.optString("method", "GET"),
                    url = url,
                    status = it.optInt("status"),
                    blocked = it.optBoolean("blocked"),
                    durationMs = it.optLong("durationMs"),
                    size = it.optLong("size"),
                    mime = it.optString("mime"),
                    preview = it.optString("preview"),
                    startMs = it.optLong("startMs", it.optLong("ts")),
                    shortName = it.optString("name").ifBlank { url.substringAfterLast('/').ifBlank { "/" } }
                )
            }
            val bpArr = obj.optJSONArray("blockedPatterns") ?: JSONArray()
            val blocked = (0 until bpArr.length()).map { bpArr.optString(it) }
            val wsRaw = runPageCmd(JSONObject().put("op", "ws_drain"))
            val wsArr = runCatching { JSONObject(wsRaw).optJSONArray("frames") }.getOrNull() ?: JSONArray()
            val wsList = (0 until wsArr.length()).mapNotNull { i ->
                val f = wsArr.optJSONObject(i) ?: return@mapNotNull null
                DevToolsWsFrame(f.optLong("ts"), f.optString("url"), f.optString("dir"), f.optInt("size"), f.optString("preview"))
            }.reversed()
            _state.update { it.copy(networkItems = items, blockedPatterns = blocked, wsFrames = wsList) }
        }
    }

    fun addNetworkBlockPattern(pattern: String) {
        if (pattern.isBlank()) return
        scope.launch {
            runPageCmd(JSONObject().put("op", "network_block").put("pattern", pattern.trim()))
            refreshNetwork()
        }
    }

    fun clearNetworkBlocks() {
        scope.launch {
            runPageCmd(JSONObject().put("op", "network_block").put("clear", true))
            refreshNetwork()
        }
    }

    fun clearNetworkLog() {
        scope.launch {
            runPageCmd(JSONObject().put("op", "network_clear"))
            refreshNetwork()
        }
    }

    // --- Sources ---
    fun refreshSources() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "sources_list"))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val list = ArrayList<DevToolsSourceItem>(arr.length())
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val url = it.optString("url")
                list += DevToolsSourceItem(
                    id = it.optString("id"),
                    kind = it.optString("kind"),
                    url = url,
                    size = it.optInt("size"),
                    preview = it.optString("preview"),
                    folder = it.optString("folder").ifBlank { "page" },
                    shortName = it.optString("name").ifBlank { url.substringAfterLast('/').ifBlank { "(index)" } }
                )
            }
            _state.update { st ->
                val keepSel = st.selectedSource?.let { s -> list.firstOrNull { it.id == s.id } } ?: list.firstOrNull()
                st.copy(sources = list, selectedSource = keepSel, statusLine = "Sources: ${list.size} files")
            }
        }
    }

    fun selectSource(item: DevToolsSourceItem?) { _state.update { it.copy(selectedSource = item) } }

    // --- Application / Storage ---
    fun refreshStorage() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "storage_snapshot"))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            _state.update {
                it.copy(
                    localStorage = parseKvArray(obj.optJSONArray("localStorage")),
                    sessionStorage = parseKvArray(obj.optJSONArray("sessionStorage")),
                    cookies = parseKvArray(obj.optJSONArray("cookies")),
                    manifestUrl = obj.optString("manifest"),
                    swSupported = obj.optBoolean("swSupported", false),
                    swController = obj.optString("swController"),
                    cacheSupported = obj.optBoolean("cacheSupported", false)
                )
            }
        }
    }

    fun editStorage(store: String, key: String, value: String, deleteKey: Boolean = false) {
        scope.launch {
            val raw = runPageCmd(JSONObject().apply {
                put("op", "storage_edit")
                put("store", store)
                put("key", key)
                put("val", value)
                put("deleteKey", deleteKey)
            })
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            val txId = obj?.optString("txId").orEmpty()
            if (obj?.optBoolean("ok", false) == true && txId.isNotBlank()) {
                _state.update { st ->
                    val rec = DevToolsTxRecord(txId, System.currentTimeMillis(), "$store.$key", "Storage Edit", "ok", listOf(DevToolsDiffRow(store, key, "(prev)", if (deleteKey) "(removed)" else value)))
                    st.copy(transactions = (listOf(rec) + st.transactions).take(30), statusLine = "Storage updated ($txId — Rollback ready)")
                }
                refreshStorage()
            }
        }
    }

    // --- Memory (C++20 Native Heap Snapshot Engine) ---
    fun takeHeapSnapshot() {
        scope.launch {
            _state.update { it.copy(busy = true, statusLine = "Capturing JS/DOM/WASM heap snapshot...") }
            val rawJs = runPageCmd(JSONObject().put("op", "heap_snapshot"))
            val snapId = "snap_${snapSeq++}"
            val indexedJson = NativeDevToolsCore.indexHeapSnapshot(snapId, rawJs)
            val procJson = NativeDevToolsCore.readProcessMemStats()
            val idxObj = runCatching { JSONObject(indexedJson) }.getOrNull()
            val procObj = runCatching { JSONObject(procJson) }.getOrNull()

            val procMem = DevToolsProcessMem(
                vmRssKb = procObj?.optLong("vmRssKb") ?: 0L,
                vmDataKb = procObj?.optLong("vmDataKb") ?: 0L,
                threads = procObj?.optLong("threads") ?: 0L,
                fdCount = procObj?.optLong("fdCount") ?: 0L,
                nativeCoreActive = NativeDevToolsCore.isNativeAvailable
            )

            if (idxObj != null && idxObj.optBoolean("ok", false)) {
                val topArr = idxObj.optJSONArray("top") ?: JSONArray()
                val ctors = (0 until topArr.length()).mapNotNull { i ->
                    val c = topArr.optJSONObject(i) ?: return@mapNotNull null
                    DevToolsHeapCtor(c.optString("n"), c.optLong("c"), c.optLong("b"))
                }
                val snap = DevToolsHeapSnapshot(
                    id = snapId,
                    label = "Snapshot #${_state.value.heapSnapshots.size + 1}",
                    ts = idxObj.optLong("ts", System.currentTimeMillis()),
                    totalObjects = idxObj.optLong("totalObjects"),
                    totalBytes = idxObj.optLong("totalBytes"),
                    domNodes = idxObj.optLong("domNodes"),
                    detachedDom = idxObj.optLong("detachedDom"),
                    abBytes = idxObj.optLong("abBytes"),
                    wasmBytes = idxObj.optLong("wasmBytes"),
                    jsHeapUsed = idxObj.optLong("jsHeapUsed"),
                    jsHeapTotal = idxObj.optLong("jsHeapTotal"),
                    jsHeapLimit = idxObj.optLong("jsHeapLimit"),
                    retainers = idxObj.optJSONArray("retainers")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
                    topCtors = ctors
                )
                val updatedList = (_state.value.heapSnapshots + snap).takeLast(6)
                var diffObj: DevToolsHeapDiff? = _state.value.heapDiff
                if (updatedList.size >= 2) {
                    diffObj = computeHeapDiff(updatedList[updatedList.size - 2].id, updatedList.last().id)
                }
                _state.update {
                    it.copy(
                        busy = false,
                        heapSnapshots = updatedList,
                        heapDiff = diffObj,
                        processMem = procMem,
                        statusLine = "C++20 indexed ${snap.totalObjects} objects (${snap.detachedDom} detached DOM)"
                    )
                }
            } else {
                _state.update { it.copy(busy = false, processMem = procMem, statusLine = "Heap snapshot failed") }
            }
        }
    }

    fun clearHeapSnapshots() {
        NativeDevToolsCore.clearSnapshots()
        _state.update { it.copy(heapSnapshots = emptyList(), heapDiff = null, statusLine = "Heap snapshots cleared") }
    }

    private fun computeHeapDiff(baseId: String, targetId: String): DevToolsHeapDiff? {
        val raw = NativeDevToolsCore.diffHeapSnapshots(baseId, targetId)
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (!obj.optBoolean("ok", false)) return null
        val arr = obj.optJSONArray("deltas") ?: JSONArray()
        val deltas = (0 until arr.length()).mapNotNull { i ->
            val d = arr.optJSONObject(i) ?: return@mapNotNull null
            DevToolsHeapCtor(d.optString("n"), d.optLong("c"), d.optLong("b"), d.optLong("dc"), d.optLong("db"))
        }
        return DevToolsHeapDiff(
            baseId = baseId,
            targetId = targetId,
            deltaObjects = obj.optLong("deltaObjects"),
            deltaBytes = obj.optLong("deltaBytes"),
            deltaDom = obj.optLong("deltaDom"),
            deltaDetachedDom = obj.optLong("deltaDetachedDom"),
            deltaAbBytes = obj.optLong("deltaAbBytes"),
            deltaWasmBytes = obj.optLong("deltaWasmBytes"),
            leakScore = obj.optInt("leakScore", 0),
            deltas = deltas
        )
    }

    // --- Performance ---
    fun refreshPerf() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "perf_snapshot"))
            applyPerfJson(raw)
        }
    }

    fun togglePerfRecording() {
        val next = !_state.value.perf.recording
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", if (next) "perf_record_start" else "perf_record_stop"))
            applyPerfJson(raw)
        }
    }

    private fun applyPerfJson(raw: String) {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (!obj.optBoolean("ok", false)) return
        val nav = obj.optJSONObject("nav")
        val fhArr = obj.optJSONArray("frameHistory")
        val fh = if (fhArr != null) (0 until fhArr.length()).map { fhArr.optDouble(it, 16.6).toFloat() } else emptyList()
        val buArr = obj.optJSONArray("bottomUp")
        val bu = if (buArr != null) (0 until buArr.length()).mapNotNull { i ->
            val o = buArr.optJSONObject(i) ?: return@mapNotNull null
            DevToolsPerfRow(o.optString("name"), o.optString("kind"), o.optLong("selfMs"), o.optLong("totalMs"))
        } else emptyList()
        val evArr = obj.optJSONArray("events")
        val evs = if (evArr != null) (0 until evArr.length()).mapNotNull { i ->
            val o = evArr.optJSONObject(i) ?: return@mapNotNull null
            DevToolsPerfEvent(o.optLong("tsMs"), o.optString("type"), o.optString("name"), o.optLong("durMs"))
        } else emptyList()

        val samplesArr = obj.optJSONArray("profileSamples") ?: JSONArray()
        val flameObj = runCatching { JSONObject(NativeDevToolsCore.aggregateFlameProfile(samplesArr.toString())) }.getOrNull()
        val fnArr = flameObj?.optJSONArray("nodes") ?: JSONArray()
        val flameList = (0 until fnArr.length()).mapNotNull { i ->
            val n = fnArr.optJSONObject(i) ?: return@mapNotNull null
            DevToolsFlameNode(n.optString("n"), n.optString("k"), n.optLong("ms"), n.optLong("hits"), n.optInt("pct"))
        }
        _state.update {
            it.copy(
                flameNodes = flameList,
                perf = DevToolsPerfSnapshot(
                    recording = obj.optBoolean("recording"),
                    ttfbMs = nav?.optLong("ttfbMs") ?: it.perf.ttfbMs,
                    dclMs = nav?.optLong("dclMs") ?: it.perf.dclMs,
                    loadMs = nav?.optLong("loadMs") ?: it.perf.loadMs,
                    fcpMs = obj.optLong("fcpMs"),
                    tbtMs = obj.optLong("tbtMs"),
                    cls = obj.optDouble("cls", 0.0),
                    longTaskCount = obj.optInt("longTaskCount"),
                    fps = obj.optInt("fps"),
                    avgFrameMs = obj.optDouble("avgFrameMs", 0.0),
                    p95FrameMs = obj.optDouble("p95FrameMs", 0.0),
                    frameSamples = obj.optInt("frameSamples"),
                    frameHistory = fh,
                    bottomUp = bu,
                    events = evs
                )
            )
        }
    }

    // --- Graphics ---
    fun refreshGraphics() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "graphics_inspect"))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            if (!obj.optBoolean("ok", false)) return@launch
            val cArr = obj.optJSONArray("canvases") ?: JSONArray()
            val canvases = (0 until cArr.length()).mapNotNull { i ->
                val c = cArr.optJSONObject(i) ?: return@mapNotNull null
                "${c.optString("id")} (${c.optInt("w")}x${c.optInt("h")}) ${c.optString("path")}"
            }
            val gl = obj.optJSONObject("webgl") ?: JSONObject()
            _state.update {
                it.copy(
                    graphics = DevToolsGraphicsInfo(
                        canvases = canvases,
                        webglAvailable = gl.optBoolean("available"),
                        webglVendor = gl.optString("vendor"),
                        webglRenderer = gl.optString("renderer"),
                        webglVersion = gl.optString("version"),
                        maxTextureSize = gl.optInt("maxTex"),
                        extCount = gl.optInt("extCount"),
                        webgpuAvailable = obj.optBoolean("webgpuAvailable"),
                        wasmAvailable = obj.optBoolean("wasmAvailable")
                    )
                )
            }
        }
    }

    // --- Security & Zero-Footprint Self-Audit ---
    fun refreshSecurity() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "security_inspect"))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            if (!obj.optBoolean("ok", false)) return@launch
            val cspArr = obj.optJSONArray("cspMetas") ?: JSONArray()
            val csps = (0 until cspArr.length()).map { cspArr.optString(it) }
            val ifArr = obj.optJSONArray("iframes") ?: JSONArray()
            var xOrig = 0
            for (i in 0 until ifArr.length()) {
                if (ifArr.optJSONObject(i)?.optBoolean("sameOrigin") == false) xOrig++
            }
            val fp = obj.optJSONObject("footprint") ?: JSONObject()
            val hArr = fp.optJSONArray("activeHooks") ?: JSONArray()
            val hooks = (0 until hArr.length()).map { hArr.optString(it) }
            _state.update {
                it.copy(
                    security = DevToolsSecurityInfo(
                        origin = obj.optString("origin"),
                        host = obj.optString("host"),
                        protocol = obj.optString("protocol"),
                        isSecureContext = obj.optBoolean("isSecureContext"),
                        crossOriginIsolated = obj.optBoolean("crossOriginIsolated"),
                        cspMetas = csps,
                        mixedContentCount = obj.optInt("mixedContentCount"),
                        iframeCount = ifArr.length(),
                        crossOriginIframeCount = xOrig,
                        footprint = DevToolsFootprintAudit(
                            clean = fp.optBoolean("clean", false),
                            leakedGlobalsCount = fp.optInt("leakedGlobalsCount"),
                            addedDevToolsKeysCount = fp.optInt("addedDevToolsKeysCount"),
                            nativeSignaturesIntact = fp.optBoolean("nativeSignaturesIntact", true),
                            observeMutations = fp.optInt("observeMutations"),
                            activeHooks = hooks
                        )
                    )
                )
            }
            refreshCapabilities()
        }
    }

    fun refreshCapabilities() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "capabilities_inspect"))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            val arr = obj.optJSONArray("capabilities") ?: JSONArray()
            val caps = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                DevToolsCapabilityItem(o.optString("name"), o.optString("status"))
            }
            _state.update { it.copy(capabilities = caps) }
        }
    }

    // --- Lighthouse Audit ---
    fun runPageAudit() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "audit_run"))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            if (!obj.optBoolean("ok", false)) return@launch
            val sc = obj.optJSONObject("scores") ?: JSONObject()
            val issArr = obj.optJSONArray("issues") ?: JSONArray()
            val issues = (0 until issArr.length()).mapNotNull { i ->
                val o = issArr.optJSONObject(i) ?: return@mapNotNull null
                DevToolsAuditIssue(o.optString("cat"), o.optString("sev"), o.optString("msg"))
            }
            _state.update {
                it.copy(
                    audit = DevToolsAuditReport(
                        perfScore = sc.optInt("performance"),
                        a11yScore = sc.optInt("accessibility"),
                        bestPracticesScore = sc.optInt("bestPractices"),
                        seoScore = sc.optInt("seo"),
                        issues = issues
                    ),
                    statusLine = "Lighthouse complete (${issues.size} finding(s))"
                )
            }
        }
    }

    // --- Performance Insights ---
    fun runInsights() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "insights_run"))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            if (!obj.optBoolean("ok", false)) return@launch
            val arr = obj.optJSONArray("insights") ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                DevToolsInsightItem(o.optString("sev"), o.optString("title"), o.optString("metric"), o.optString("detail"))
            }
            _state.update { it.copy(insights = list, insightsRan = true, statusLine = "Insights: ${list.size} recommendation(s)") }
        }
    }

    // --- Issues ---
    fun refreshIssues() {
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "issues_run"))
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            if (!obj.optBoolean("ok", false)) return@launch
            val arr = obj.optJSONArray("issues") ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                DevToolsIssueItem(o.optString("sev"), o.optInt("count", 1), o.optString("title"), o.optString("detail"))
            }
            _state.update { it.copy(issues = list, statusLine = "Issues: ${list.size} group(s)") }
        }
    }

    // --- Recorder ---
    fun toggleRecorder() {
        val next = !_state.value.recorderActive
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", if (next) "recorder_start" else "recorder_stop"))
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            val steps = parseRecorderSteps(obj?.optJSONArray("steps"))
            _state.update {
                it.copy(
                    recorderActive = next,
                    recordedSteps = if (!next) steps else emptyList(),
                    statusLine = if (next) "Recording clicks & inputs..." else "Recorded ${steps.size} step(s)"
                )
            }
        }
    }

    fun replayRecordedSteps() {
        val steps = _state.value.recordedSteps
        if (steps.isEmpty()) return
        scope.launch {
            val arr = JSONArray()
            steps.forEach { s ->
                arr.put(JSONObject().put("action", s.action).put("selector", s.selector).put("value", s.value))
            }
            val raw = runPageCmd(JSONObject().put("op", "recorder_replay").put("steps", arr))
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            val ran = obj?.optInt("ran") ?: 0
            val failed = obj?.optInt("failed") ?: 0
            _state.update { it.copy(lastReplaySummary = "Replayed $ran step(s), $failed failed", statusLine = "Replay done ($ran ok, $failed failed)") }
        }
    }


    // --- Level 2++ / 3 / 4: Autocomplete, Sources Fetch/Search, Debugger, Native RDP & C++20 Engine Diagnostics ---
    fun requestConsoleCompletions(prefix: String) {
        val pfx = prefix.trim()
        if (pfx.isEmpty() || pfx.contains(' ')) {
            _state.update { it.copy(consoleCompletions = emptyList()) }
            return
        }
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "console_complete").put("prefix", pfx))
            val arr = runCatching { JSONObject(raw).optJSONArray("completions") }.getOrNull() ?: JSONArray()
            val list = (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
            _state.update { it.copy(consoleCompletions = list) }
        }
    }

    fun fetchExternalSource(url: String) {
        if (!url.startsWith("http", true)) return
        scope.launch {
            runPageCmd(JSONObject().put("op", "sources_fetch").put("url", url))
            delay(450)
            refreshSources()
        }
    }

    fun searchAllSources(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            _state.update { it.copy(sourceSearchMatches = emptyList()) }
            return
        }
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "sources_search").put("query", q))
            val arr = runCatching { JSONObject(raw).optJSONArray("matches") }.getOrNull() ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { i ->
                val m = arr.optJSONObject(i) ?: return@mapNotNull null
                DevToolsSourceMatch(m.optString("file"), m.optInt("line"), m.optString("snippet"))
            }
            _state.update { it.copy(sourceSearchMatches = list, statusLine = "Source search: ${list.size} hit(s)") }
        }
    }

    fun addWatch(expr: String) {
        val clean = expr.trim()
        if (clean.isEmpty()) return
        _state.update { it.copy(watchExprs = (it.watchExprs + clean).distinct().take(16)) }
        refreshDebugger()
    }

    fun removeWatch(expr: String) {
        _state.update { it.copy(watchExprs = it.watchExprs.filterNot { w -> w == expr }) }
        refreshDebugger()
    }

    fun addBreakpoint(kind: String, target: String, condition: String = "") {
        val t = target.trim()
        if (t.isEmpty()) return
        scope.launch {
            val raw = runPageCmd(JSONObject().put("op", "debug_bp_add").put("kind", kind).put("target", t).put("condition", condition.trim()))
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            val ok = obj?.optBoolean("ok", false) == true
            _state.update { it.copy(statusLine = if (ok) "Breakpoint active ($kind: $t)" else "BP error: ${obj?.optString("error")}") }
            refreshDebugger()
        }
    }

    fun clearAllBreakpoints() {
        scope.launch {
            runPageCmd(JSONObject().put("op", "debug_bp_clear"))
            refreshDebugger()
        }
    }

    fun refreshDebugger() {
        scope.launch {
            val wArr = JSONArray()
            _state.value.watchExprs.forEach { wArr.put(it) }
            val wRaw = runPageCmd(JSONObject().put("op", "debug_watch_eval").put("watches", wArr))
            val wObj = runCatching { JSONObject(wRaw) }.getOrNull()
            val wList = wObj?.optJSONArray("watches")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    DevToolsWatchItem(o.optString("expr"), o.optString("value"), o.optBoolean("ok"))
                }
            }.orEmpty()

            val dRaw = runPageCmd(JSONObject().put("op", "debug_state"))
            val dObj = runCatching { JSONObject(dRaw) }.getOrNull()
            val bps = dObj?.optJSONArray("breakpoints")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    DevToolsBreakpointItem(o.optString("kind"), o.optString("target"), o.optString("cond"))
                }
            }.orEmpty()
            val hits = dObj?.optJSONArray("hits")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    DevToolsBpHit(o.optLong("ts"), o.optString("kind"), o.optString("target"), o.optString("detail"), o.optString("stack"))
                }
            }.orEmpty().reversed()

            _state.update { it.copy(watchResults = wList, breakpoints = bps, bpHits = hits) }
        }
    }

    fun connectNativeRdp() {
        val tab = resolveTargetTab()
        if (tab?.isHybridBlink?.value == true) {
            _state.update {
                it.copy(
                    rdpStatus = GeckoRdpClient.RdpStatus(
                        connected = false,
                        note = "Not supported on Blink WebView (requires desktop CDP over USB). Page Breakpoints, Watches & C++20 Diagnostics remain active."
                    ),
                    statusLine = "Blink WebView: native VM pause requires desktop CDP"
                )
            }
            return
        }
        scope.launch {
            engineManager.setRemoteDebuggingEnabled(true)
            delay(250)
            val st = rdpClient.connect()
            _state.update { it.copy(rdpStatus = st, statusLine = st.note) }
        }
    }

    fun rdpPause() {
        scope.launch {
            val st = rdpClient.pause()
            _state.update { it.copy(rdpStatus = st, statusLine = st.note) }
        }
    }

    fun rdpResume(stepType: String? = null) {
        scope.launch {
            val st = rdpClient.resume(stepType)
            _state.update { it.copy(rdpStatus = st, statusLine = st.note) }
        }
    }

    fun refreshNativeDiagnostics() {
        scope.launch {
            val raw = NativeDevToolsCore.readEngineDiagnostics()
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            val tgArr = o.optJSONArray("threadGroups") ?: JSONArray()
            val tgs = (0 until tgArr.length()).mapNotNull { i ->
                val t = tgArr.optJSONObject(i) ?: return@mapNotNull null
                t.optString("n") to t.optInt("c")
            }
            _state.update {
                it.copy(
                    engineDiag = DevToolsEngineDiag(
                        pssKb = o.optLong("pssKb"),
                        privateDirtyKb = o.optLong("privateDirtyKb"),
                        sharedCleanKb = o.optLong("sharedCleanKb"),
                        swapPssKb = o.optLong("swapPssKb"),
                        anonKb = o.optLong("anonKb"),
                        vmRssKb = o.optLong("vmRssKb"),
                        threads = o.optLong("threads"),
                        fdCount = o.optLong("fdCount"),
                        utimeTicks = o.optLong("utimeTicks"),
                        stimeTicks = o.optLong("stimeTicks"),
                        minflt = o.optLong("minflt"),
                        majflt = o.optLong("majflt"),
                        threadGroups = tgs
                    )
                )
            }
        }
    }

    fun refreshCurrentPanel() {
        refreshPanel(_state.value.activeTab)
    }

    private fun refreshPanel(tab: DevToolsPanelTab) {
        when (tab) {
            DevToolsPanelTab.CONSOLE -> scope.launch { drainConsole() }
            DevToolsPanelTab.ELEMENTS -> refreshDomTree()
            DevToolsPanelTab.NETWORK -> refreshNetwork()
            DevToolsPanelTab.DEBUGGER -> { refreshDebugger(); refreshNativeDiagnostics() }
            DevToolsPanelTab.SOURCES -> refreshSources()
            DevToolsPanelTab.APPLICATION -> refreshStorage()
            DevToolsPanelTab.MEMORY -> {
                val procObj = runCatching { JSONObject(NativeDevToolsCore.readProcessMemStats()) }.getOrNull()
                _state.update {
                    it.copy(
                        processMem = DevToolsProcessMem(
                            vmRssKb = procObj?.optLong("vmRssKb") ?: 0L,
                            vmDataKb = procObj?.optLong("vmDataKb") ?: 0L,
                            threads = procObj?.optLong("threads") ?: 0L,
                            fdCount = procObj?.optLong("fdCount") ?: 0L,
                            nativeCoreActive = NativeDevToolsCore.isNativeAvailable
                        )
                    )
                }
                if (_state.value.heapSnapshots.isEmpty()) takeHeapSnapshot()
            }
            DevToolsPanelTab.PERFORMANCE -> refreshPerf()
            DevToolsPanelTab.GRAPHICS -> refreshGraphics()
            DevToolsPanelTab.SECURITY -> refreshSecurity()
            DevToolsPanelTab.AUDIT -> {}
            DevToolsPanelTab.INSIGHTS -> {}
            DevToolsPanelTab.ISSUES -> refreshIssues()
            DevToolsPanelTab.RECORDER -> scope.launch {
                val raw = runPageCmd(JSONObject().put("op", "recorder_drain"))
                val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
                _state.update { it.copy(recordedSteps = parseRecorderSteps(obj.optJSONArray("steps"))) }
            }
        }
    }

    private fun startLivePoll() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive && _state.value.isOpen) {
                syncTabList()
                when (_state.value.activeTab) {
                    DevToolsPanelTab.CONSOLE -> drainConsole()
                    DevToolsPanelTab.NETWORK -> refreshNetwork()
                    DevToolsPanelTab.PERFORMANCE -> if (_state.value.perf.recording) refreshPerf()
                    else -> {}
                }
                delay(1_200L)
            }
        }
    }

    private suspend fun drainConsole() {
        val raw = runPageCmd(JSONObject().put("op", "console_drain"))
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (!obj.optBoolean("ok", false)) return
        val arr = obj.optJSONArray("logs") ?: JSONArray()
        val pageLogs = ArrayList<DevToolsConsoleEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i) ?: continue
            pageLogs += DevToolsConsoleEntry(
                ts = l.optLong("ts"),
                level = l.optString("level", "log"),
                text = l.optString("text"),
                stack = l.optString("stack"),
                source = l.optString("source")
            )
        }
        _state.update { st ->
            val evalLogs = st.consoleLogs.filter { it.text.startsWith("[") }
            val merged = (pageLogs + evalLogs).sortedBy { it.ts }.takeLast(400)
            st.copy(consoleLogs = merged)
        }
    }

    private fun syncTabList() {
        val tabs = tabManager.tabs.value.map { t ->
            DevToolsTargetTabInfo(
                id = t.id,
                title = t.title.value.ifBlank { t.url.value.ifBlank { "New Tab" } },
                url = t.url.value,
                isBlink = t.isHybridBlink.value
            )
        }
        val active = resolveTargetTab()
        _state.update {
            it.copy(
                availableTabs = tabs,
                targetTabId = active?.id ?: "",
                targetTitle = active?.title?.value?.ifBlank { active.url.value }.orEmpty(),
                targetUrl = active?.url?.value.orEmpty(),
                engineLabel = if (active?.isHybridBlink?.value == true) "Blink x Gecko" else "GeckoView"
            )
        }
    }

    private fun resolveTargetTab(): BrowserTab? {
        val pinnedId = _state.value.targetTabId
        if (pinnedId.isNotBlank()) {
            val found = tabManager.tabs.value.firstOrNull { it.id == pinnedId }
            if (found != null) return found
        }
        return tabManager.activeTab
    }

    suspend fun runPageCmd(cmd: JSONObject): String {
        val tab = resolveTargetTab()
        if (tab != null && tab.isHybridBlink.value) {
            _state.update { it.copy(engineLabel = "Blink x Gecko") }
            val ctrl = tab.hybridController
                ?: return "{\"ok\":false,\"error\":\"Blink tab not ready\"}"
            return ctrl.runDevToolsCommand(cmd.toString())
        }
        _state.update { it.copy(engineLabel = "GeckoView") }
        return proxyConfig.executeDevToolsCommand(cmd)
    }

    suspend fun runAutomatedSelfCheck(scopeName: String): String {
        val tab = tabManager.activeTab
        val engLabel = if (tab?.isHybridBlink?.value == true) "Blink x Gecko" else "GeckoView"

        for (mode in DevToolsOpenMode.entries) {
            setOpenMode(mode)
        }
        setOpenMode(DevToolsOpenMode.BOTTOM_SPLIT)

        val pingObj = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "ping"))) }.getOrNull()
        val attachOk = pingObj?.optBoolean("ok", false) == true

        val fpObj = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "footprint_audit"))) }.getOrNull()
        val fpClean = fpObj?.optBoolean("clean", false) == true && (fpObj.optInt("leakedGlobalsCount", 99) == 0)

        // Risk classifier + PC-only detection + Observe block + Safe Rebuild Shadow Preview + Commit + Rollback
        val testCode = """dtLab.score = 99999; localStorage.setItem("dt_lab_key", "edited");"""
        val risk = WebsiteDevToolsEngine.analyzeCommandRisk(testCode)
        val pcRisk = WebsiteDevToolsEngine.analyzeCommandRisk("navigator.usb.requestDevice({})")
        val riskOk = risk.mutatesPage && risk.level == DevToolsRiskLevel.HIGH && risk.rollbackSupported &&
            pcRisk.unsupportedApis.isNotEmpty()

        val obsBlk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "observe").put("code", testCode))) }.getOrNull()
        val obsBlockOk = obsBlk?.optBoolean("blocked", false) == true

        // Full JS utilities check
        val fullJsObj = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "observe").put("code", "keys(dtLab).includes('score')"))) }.getOrNull()
        val fullJsOk = fullJsObj?.optBoolean("ok", false) == true && fullJsObj.optString("result") == "true"

        val prev = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "preview").put("code", testCode))) }.getOrNull()
        val prevDiffs = prev?.optJSONArray("diffs")?.length() ?: 0
        val afterPrevRead = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "observe").put("code", "dtLab.score + ':' + localStorage.getItem('dt_lab_key')"))) }.getOrNull()
        val previewOk = prev?.optBoolean("ok", false) == true &&
            prev.optBoolean("realStateUntouched", false) &&
            prevDiffs >= 2 &&
            afterPrevRead?.optString("result") == "100:orig"

        val comm = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "commit").put("code", testCode))) }.getOrNull()
        val txId = comm?.optString("txId").orEmpty()
        val afterCommRead = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "observe").put("code", "dtLab.score + ':' + localStorage.getItem('dt_lab_key')"))) }.getOrNull()
        val commitOk = comm?.optBoolean("ok", false) == true && txId.isNotBlank() && afterCommRead?.optString("result") == "99999:edited"

        val rb = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_rollback").put("txId", txId))) }.getOrNull()
        val afterRbRead = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "observe").put("code", "dtLab.score + ':' + localStorage.getItem('dt_lab_key')"))) }.getOrNull()
        val rollbackOk = rb?.optBoolean("ok", false) == true && afterRbRead?.optString("result") == "100:orig"

        // DOM Tree + Inspect (including ancestors) + Edit + Rollback
        val domTree = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "dom_tree").put("query", "#dt-badge"))) }.getOrNull()
        val badgeId = domTree?.optJSONArray("nodes")?.optJSONObject(0)?.optInt("nodeId") ?: 0
        val domInsp = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "dom_inspect").put("nodeId", badgeId))) }.getOrNull()
        val domEdit = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "dom_edit").put("nodeId", badgeId).put("editKind", "attr").put("key", "data-tier").put("val", "mythic"))) }.getOrNull()
        val domTx = domEdit?.optString("txId").orEmpty()
        if (domTx.isNotBlank()) runPageCmd(JSONObject().put("op", "console_rollback").put("txId", domTx))
        val domInspAfter = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "dom_inspect").put("nodeId", badgeId))) }.getOrNull()
        val domOk = badgeId > 0 && domInsp?.optBoolean("ok", false) == true &&
            (domInsp.optJSONArray("ancestors")?.length() ?: 0) >= 1 &&
            domInspAfter?.toString()?.contains("gold") == true

        // C++20 Native Heap Snapshot + Leak Allocation + Snapshot #2 + Native Diff
        NativeDevToolsCore.clearSnapshots()
        val rawS1 = runPageCmd(JSONObject().put("op", "heap_snapshot"))
        val idxS1 = runCatching { JSONObject(NativeDevToolsCore.indexHeapSnapshot("ci_s1", rawS1)) }.getOrNull()
        runPageCmd(JSONObject().put("op", "console_exec").put("mode", "commit").put("code", "dtLab.allocLeak(200)"))
        val rawS2 = runPageCmd(JSONObject().put("op", "heap_snapshot"))
        val idxS2 = runCatching { JSONObject(NativeDevToolsCore.indexHeapSnapshot("ci_s2", rawS2)) }.getOrNull()
        val diff = runCatching { JSONObject(NativeDevToolsCore.diffHeapSnapshots("ci_s1", "ci_s2")) }.getOrNull()
        val heapOk = idxS1?.optBoolean("ok", false) == true &&
            idxS2?.optBoolean("ok", false) == true &&
            diff?.optBoolean("ok", false) == true &&
            (diff.optLong("deltaObjects", 0L) > 0L) &&
            (idxS2.optLong("detachedDom", 0L) >= 3L) &&
            NativeDevToolsCore.isNativeAvailable

        // Panels: Network, Sources, Storage, Perf, Graphics, Security, Audit, Insights, Issues, Capabilities
        val netOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "network_drain"))).optBoolean("ok", false) }.getOrDefault(false)
        val srcOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "sources_list"))).optInt("count", 0) > 0 }.getOrDefault(false)
        val stoOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "storage_snapshot"))).optJSONArray("localStorage")?.length() ?: 0 }.getOrDefault(0) > 0
        val perfOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "perf_snapshot"))).optBoolean("ok", false) }.getOrDefault(false)
        val gfxOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "graphics_inspect"))).optBoolean("ok", false) }.getOrDefault(false)
        val secOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "security_inspect"))).optBoolean("ok", false) }.getOrDefault(false)
        val audOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "audit_run"))).optBoolean("ok", false) }.getOrDefault(false)
        val insOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "insights_run"))).optBoolean("ok", false) }.getOrDefault(false)
        val issOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "issues_run"))).optBoolean("ok", false) }.getOrDefault(false)
        val capOk = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "capabilities_inspect"))).optBoolean("ok", false) }.getOrDefault(false)

        // Check CAPTCHA prototype integrity on non-game page (MouseEvent.movementX & HTMLCanvasElement.getBoundingClientRect native)
        val capProtoObj = runCatching {
            JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "observe").put("code",
                "!Object.getOwnPropertyDescriptor(HTMLCanvasElement.prototype,'getBoundingClientRect') && String(Object.getOwnPropertyDescriptor(MouseEvent.prototype,'movementX').get).includes('[native code]')")))
        }.getOrNull()
        val captchaProtoOk = capProtoObj?.optBoolean("ok", false) == true && capProtoObj.optString("result") == "true"

        val blkAdd = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "network_block").put("pattern", "blocked-tracker-test"))) }.getOrNull()
        val blkClr = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "network_block").put("clear", true))) }.getOrNull()
        val netBlockOk = (blkAdd?.optJSONArray("blockedPatterns")?.length() ?: 0) == 1 &&
            (blkClr?.optJSONArray("blockedPatterns")?.length() ?: -1) == 0

        val recSteps = JSONArray().put(JSONObject().put("action", "click").put("selector", "#dt-badge").put("value", ""))
        val recRep = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "recorder_replay").put("steps", recSteps))) }.getOrNull()
        val recOk = recRep?.optBoolean("ok", false) == true && recRep.optInt("ran", 0) == 1

        // Level 3 & Level 4 verification: Autocomplete, Watch, Conditional Function BP, Native C++20 Engine Diagnostics & Flame Profiler
        val acObj = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_complete").put("prefix", "dtLab.s"))) }.getOrNull()
        val acOk = acObj?.optJSONArray("completions")?.toString()?.contains("dtLab.score") == true
        val bpAddObj = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "debug_bp_add").put("kind", "fn").put("target", "dtLab.allocLeak").put("condition", "args[0] >= 1"))) }.getOrNull()
        runPageCmd(JSONObject().put("op", "console_exec").put("mode", "commit").put("code", "dtLab.allocLeak(1)"))
        val dbgSt = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "debug_state"))) }.getOrNull()
        val l3DbgOk = bpAddObj?.optBoolean("ok", false) == true && (dbgSt?.optJSONArray("hits")?.length() ?: 0) >= 1 && acOk
        val l4DiagObj = runCatching { JSONObject(NativeDevToolsCore.readEngineDiagnostics()) }.getOrNull()
        val l4FlameObj = runCatching { JSONObject(NativeDevToolsCore.aggregateFlameProfile("""[{"n":"render","k":"js","ms":40}]""")) }.getOrNull()
        val l4Ok = l4DiagObj?.optBoolean("ok", false) == true && (l4DiagObj.optLong("threads", 0L) > 0L) &&
            l4FlameObj?.optBoolean("ok", false) == true && l4FlameObj.optLong("totalMs", 0L) == 40L

        // v81 checks: Console Guard (page console.clear preserved), Safe Rebuild v2 (style/classList/cookie zero-mutation), Rollback All
        runPageCmd(JSONObject().put("op", "console_exec").put("mode", "observe").put("code", "console.log('v81_guard_probe'); 1"))
        runPageCmd(JSONObject().put("op", "console_exec").put("mode", "commit").put("code", "window.console.clear()"))
        val guardDrain = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_drain"))) }.getOrNull()
        val consoleGuardOk = guardDrain?.toString()?.contains("v81_guard_probe") == true

        val shadowV2Code = """document.body.style.opacity = "0.25"; document.querySelector("#dt-badge").classList.add("v81-shadow"); dtLab.score = 77777; "v81-ok";"""
        val shadowV2 = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "preview").put("code", shadowV2Code))) }.getOrNull()
        val shadowV2Check = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "observe").put("code", "(!document.querySelector('#dt-badge').classList.contains('v81-shadow') && dtLab.score === 100)"))) }.getOrNull()
        val shadowV2Ok = shadowV2?.optBoolean("ok", false) == true &&
            (shadowV2.optJSONArray("diffs")?.length() ?: 0) >= 3 &&
            shadowV2Check?.optString("result") == "true"

        runPageCmd(JSONObject().put("op", "console_exec").put("mode", "commit").put("code", "dtLab.score = 555"))
        runPageCmd(JSONObject().put("op", "console_exec").put("mode", "commit").put("code", """localStorage.setItem("dt_lab_key", "v81")"""))
        val rbaObj = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_rollback_all"))) }.getOrNull()
        val afterRba = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "console_exec").put("mode", "observe").put("code", "dtLab.score + ':' + localStorage.getItem('dt_lab_key')"))) }.getOrNull()
        val rollbackAllOk = rbaObj?.optBoolean("ok", false) == true && afterRba?.optString("result") == "100:orig"

        val destObj = runCatching { JSONObject(runPageCmd(JSONObject().put("op", "destroy"))) }.getOrNull()
        val destroyOk = destObj?.optBoolean("destroyed", false) == true

        val allOk = attachOk && fpClean && riskOk && obsBlockOk && fullJsOk && previewOk && commitOk && rollbackOk &&
            domOk && heapOk && netOk && netBlockOk && srcOk && stoOk && perfOk && gfxOk && secOk && audOk &&
            insOk && issOk && capOk && captchaProtoOk && recOk && l3DbgOk && l4Ok && consoleGuardOk && shadowV2Ok && rollbackAllOk && destroyOk

        return "scope=$scopeName engine=$engLabel dtOk=$allOk attach=$attachOk fpClean=$fpClean " +
            "risk=$riskOk fullJs=$fullJsOk obsBlk=$obsBlockOk preview=$previewOk(diffs=$prevDiffs) commit=$commitOk rollback=$rollbackOk " +
            "dom=$domOk heapCpp=$heapOk(dObj=${diff?.optLong("deltaObjects") ?: 0},det=${idxS2?.optLong("detachedDom") ?: 0},leak=${diff?.optInt("leakScore") ?: 0}) " +
            "netBlk=$netBlockOk rec=$recOk l3Dbg=$l3DbgOk l4Native=$l4Ok guard=$consoleGuardOk shadowV2=$shadowV2Ok rbAll=$rollbackAllOk captchaProto=$captchaProtoOk panels=${netOk && srcOk && stoOk && perfOk && gfxOk && secOk && audOk && insOk && issOk && capOk} destroy=$destroyOk"
    }

    private fun parseDiffs(arr: JSONArray?): List<DevToolsDiffRow> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            DevToolsDiffRow(o.optString("kind"), o.optString("target"), o.optString("before"), o.optString("after"))
        }
    }

    private fun parseKvArray(arr: JSONArray?): List<Pair<String, String>> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            o.optString("k") to o.optString("v")
        }
    }

    private fun parseRecorderSteps(arr: JSONArray?): List<DevToolsRecorderStep> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            DevToolsRecorderStep(o.optLong("ts"), o.optString("action"), o.optString("selector"), o.optString("value"))
        }
    }
}
