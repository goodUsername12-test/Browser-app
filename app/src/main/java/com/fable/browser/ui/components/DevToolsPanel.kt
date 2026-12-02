package com.fable.browser.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.TrendingUp
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fable.browser.engine.ConsoleRiskAssessment
import com.fable.browser.engine.DevToolsConsoleMode
import com.fable.browser.engine.DevToolsCssRule
import com.fable.browser.engine.DevToolsDiffRow
import com.fable.browser.engine.DevToolsDomNode
import com.fable.browser.engine.DevToolsManager
import com.fable.browser.engine.DevToolsNetworkItem
import com.fable.browser.engine.DevToolsNodeDetail
import com.fable.browser.engine.DevToolsOpenMode
import com.fable.browser.engine.DevToolsPanelTab
import com.fable.browser.engine.DevToolsRiskLevel
import com.fable.browser.engine.DevToolsUiState
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

private val DtCanvas = Color(0xFF13161C)
private val DtChrome = Color(0xFF1B1F27)
private val DtSurface = Color(0xFF1F242E)
private val DtSurfaceAlt = Color(0xFF171B22)
private val DtBorder = Color(0xFF2B313C)
private val DtText = Color(0xFFE6EDF3)
private val DtSub = Color(0xFF8B949E)
private val DtBlue = Color(0xFF4C8DF6)
private val DtBlueSoft = Color(0xFF1D3557)
private val DtSelectBg = Color(0xFF1E3A5F)
private val DtGreen = Color(0xFF3FB950)
private val DtTeal = Color(0xFF39C5CF)
private val DtAmber = Color(0xFFE3B341)
private val DtRed = Color(0xFFF85149)
private val DtPurple = Color(0xFFA371F7)
private val DtTagColor = Color(0xFF5CB3FF)
private val DtAttrName = Color(0xFF9CDCFE)
private val DtAttrVal = Color(0xFFF28B82)
private val DtKeyword = Color(0xFFC678DD)
private val DtString = Color(0xFF98C379)

private fun panelIcon(tab: DevToolsPanelTab): ImageVector = when (tab) {
    DevToolsPanelTab.ELEMENTS -> Icons.Outlined.Code
    DevToolsPanelTab.CONSOLE -> Icons.Outlined.Terminal
    DevToolsPanelTab.SOURCES -> Icons.Outlined.Description
    DevToolsPanelTab.NETWORK -> Icons.Outlined.Wifi
    DevToolsPanelTab.DEBUGGER -> Icons.Outlined.BugReport
    DevToolsPanelTab.PERFORMANCE -> Icons.Outlined.Speed
    DevToolsPanelTab.MEMORY -> Icons.Outlined.Memory
    DevToolsPanelTab.APPLICATION -> Icons.Outlined.Storage
    DevToolsPanelTab.SECURITY -> Icons.Outlined.Security
    DevToolsPanelTab.AUDIT -> Icons.Outlined.Lightbulb
    DevToolsPanelTab.RECORDER -> Icons.Outlined.Videocam
    DevToolsPanelTab.INSIGHTS -> Icons.Outlined.TrendingUp
    DevToolsPanelTab.ISSUES -> Icons.Outlined.ErrorOutline
    DevToolsPanelTab.GRAPHICS -> Icons.Outlined.Layers
}

@Composable
fun DevToolsHostOverlay(
    state: DevToolsUiState,
    manager: DevToolsManager,
    floatingPosX: Float,
    floatingPosY: Float,
    onFloatingPosChanged: (Float, Float) -> Unit,
    onOpenMemoryEngine: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!state.isOpen) return

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val maxWPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val maxHPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val isLandscapeWide = maxWidth >= 560.dp

        when (state.openMode) {
            DevToolsOpenMode.BOTTOM_SPLIT -> {
                Surface(
                    color = DtCanvas,
                    shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                    shadowElevation = 18.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(state.dockHeightFraction.coerceIn(0.32f, 0.90f))
                        .border(1.dp, DtBorder, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                ) {
                    DevToolsMainShell(state, manager, onOpenMemoryEngine, isLandscapeWide, false, false)
                }
            }

            DevToolsOpenMode.FULL_TAB -> {
                Surface(color = DtCanvas, modifier = Modifier.fillMaxSize()) {
                    DevToolsMainShell(state, manager, onOpenMemoryEngine, isLandscapeWide, false, true)
                }
            }

            DevToolsOpenMode.SIDE_SPLIT -> {
                Surface(
                    color = DtCanvas,
                    shape = RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp),
                    shadowElevation = 18.dp,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxWidth(if (isLandscapeWide) 0.56f else 0.78f)
                        .fillMaxHeight()
                        .border(1.dp, DtBorder, RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp))
                ) {
                    DevToolsMainShell(state, manager, onOpenMemoryEngine, false, false, false)
                }
            }

            DevToolsOpenMode.FLOATING_DOCK -> {
                val winW = (maxWidth * 0.88f).coerceIn(260.dp, 430.dp)
                val winH = (maxHeight * 0.48f).coerceIn(240.dp, 460.dp)
                val winWPx = with(density) { winW.toPx() }
                val winHPx = with(density) { winH.toPx() }
                var offX by remember(floatingPosX, maxWPx) {
                    mutableFloatStateOf((floatingPosX * maxWPx).coerceIn(0f, (maxWPx - winWPx).coerceAtLeast(0f)))
                }
                var offY by remember(floatingPosY, maxHPx) {
                    mutableFloatStateOf((floatingPosY * maxHPx).coerceIn(0f, (maxHPx - winHPx).coerceAtLeast(0f)))
                }

                if (state.floatingCollapsed) {
                    Surface(
                        color = DtChrome,
                        shape = RoundedCornerShape(22.dp),
                        shadowElevation = 14.dp,
                        modifier = Modifier
                            .offset { IntOffset(offX.coerceIn(0f, (maxWPx - 160f).coerceAtLeast(0f)).roundToInt(), offY.coerceIn(0f, (maxHPx - 72f).coerceAtLeast(0f)).roundToInt()) }
                            .border(1.5.dp, DtBlue, RoundedCornerShape(22.dp))
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragEnd = { onFloatingPosChanged((offX / maxWPx).coerceIn(0f, 0.85f), (offY / maxHPx).coerceIn(0f, 0.85f)) }
                                ) { change, drag ->
                                    change.consume()
                                    offX = (offX + drag.x).coerceIn(0f, (maxWPx - 140f).coerceAtLeast(0f))
                                    offY = (offY + drag.y).coerceIn(0f, (maxHPx - 64f).coerceAtLeast(0f))
                                }
                            }
                            .clickable { manager.toggleFloatingCollapsed() }
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Icon(Icons.Outlined.Code, null, tint = DtBlue, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("DevTools", color = DtText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    Surface(
                        color = DtCanvas,
                        shape = RoundedCornerShape(14.dp),
                        shadowElevation = 20.dp,
                        modifier = Modifier
                            .offset { IntOffset(offX.coerceIn(0f, (maxWPx - winWPx).coerceAtLeast(0f)).roundToInt(), offY.coerceIn(0f, (maxHPx - winHPx).coerceAtLeast(0f)).roundToInt()) }
                            .size(winW, winH)
                            .border(1.5.dp, DtBlue.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
                    ) {
                        DevToolsMainShell(
                            state, manager, onOpenMemoryEngine, false, true, false,
                            dragModifier = Modifier.pointerInput(Unit) {
                                detectDragGestures(
                                    onDragEnd = { onFloatingPosChanged((offX / maxWPx).coerceIn(0f, 0.85f), (offY / maxHPx).coerceIn(0f, 0.85f)) }
                                ) { change, drag ->
                                    change.consume()
                                    offX = (offX + drag.x).coerceIn(0f, (maxWPx - winWPx).coerceAtLeast(0f))
                                    offY = (offY + drag.y).coerceIn(0f, (maxHPx - winHPx).coerceAtLeast(0f))
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DevToolsMainShell(
    state: DevToolsUiState,
    manager: DevToolsManager,
    onOpenMemoryEngine: () -> Unit,
    isWide: Boolean,
    isFloating: Boolean,
    showTargetBar: Boolean,
    dragModifier: Modifier = Modifier
) {
    var showDockDrawer by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(DtCanvas)) {
        if (isFloating) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = dragModifier.fillMaxWidth().background(Color(0xFF151921)).padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Box(Modifier.width(28.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(DtSub.copy(alpha = 0.6f)))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (state.engineLabel.contains("Blink")) "Blink x Gecko" else "GeckoView",
                    color = if (state.engineLabel.contains("Blink")) DtBlue else DtPurple,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { manager.toggleFloatingCollapsed() }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Outlined.Remove, "Minimize", tint = DtSub, modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { manager.setOpenMode(DevToolsOpenMode.BOTTOM_SPLIT) }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Outlined.UnfoldMore, "Dock Bottom", tint = DtBlue, modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { manager.close() }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Outlined.Close, "Close", tint = DtRed, modifier = Modifier.size(16.dp))
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
        }

        // 1. Ultra-Compact Chrome DevTools Top Tab Strip (weight(1f) scroll + pinned never-clipped controls!)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().background(DtChrome).padding(horizontal = 3.dp, vertical = 2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(1.dp),
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState())
            ) {
                DevToolsPanelTab.entries.forEach { panel ->
                    val sel = state.activeTab == panel
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (sel) DtBlueSoft else Color.Transparent)
                            .clickable { manager.selectPanel(panel) }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(panelIcon(panel), panel.label, tint = if (sel) DtBlue else DtSub, modifier = Modifier.size(12.dp))
                            Text(panel.shortLabel, color = if (sel) DtText else DtSub, fontSize = 10.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
                        }
                        Box(Modifier.width(if (sel) 22.dp else 0.dp).height(1.5.dp).background(DtBlue))
                    }
                }
            }
            Box(Modifier.width(1.dp).height(18.dp).background(DtBorder))
            IconButton(onClick = { showDockDrawer = !showDockDrawer }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Outlined.Settings, "Dock & Settings", tint = if (showDockDrawer) DtBlue else DtSub, modifier = Modifier.size(15.dp))
            }
            IconButton(onClick = { manager.refreshCurrentPanel() }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Outlined.Refresh, "Refresh", tint = DtSub, modifier = Modifier.size(15.dp))
            }
            if (!isFloating) {
                IconButton(onClick = { manager.close() }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Outlined.Close, "Close DevTools", tint = DtRed, modifier = Modifier.size(16.dp))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        // 2. Collapsible Dock / Layout / Target Bar
        if (showDockDrawer || showTargetBar) {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                ) {
                    Text("Dock:", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    DevToolsOpenMode.entries.forEach { m ->
                        DtPill(m.shortLabel, DtBlue, state.openMode == m) { manager.setOpenMode(m) }
                    }
                    if (state.openMode == DevToolsOpenMode.BOTTOM_SPLIT) {
                        DtPill("Height ↕", DtSub, false) { manager.cycleDockHeight() }
                    }
                    if (state.openMode == DevToolsOpenMode.FLOATING_DOCK) {
                        DtPill("Minimize", DtSub, false) { manager.toggleFloatingCollapsed() }
                    }
                    DtPill(if (state.engineLabel.contains("Blink")) "Blink" else "Gecko", if (state.engineLabel.contains("Blink")) DtBlue else DtPurple, true) {}
                }
                if (showTargetBar || state.availableTabs.size > 1) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    ) {
                        Text("Tab:", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        state.availableTabs.forEach { t ->
                            DtPill(t.title.take(18), if (t.isBlink) DtBlue else DtPurple, t.id == state.targetTabId) { manager.selectTargetTab(t.id) }
                        }
                        DtPill("Reload", DtGreen, false) { manager.reloadTargetTab() }
                    }
                }
                Text("${state.statusLine} · ${state.targetUrl.take(48)}", color = if (state.busy) DtAmber else DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
        }

        // 3. Active Panel Body
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (state.activeTab) {
                DevToolsPanelTab.ELEMENTS -> ElementsPanel(state, manager, isWide)
                DevToolsPanelTab.CONSOLE -> ConsolePanel(state, manager)
                DevToolsPanelTab.SOURCES -> SourcesPanel(state, manager, isWide)
                DevToolsPanelTab.NETWORK -> NetworkPanel(state, manager)
                DevToolsPanelTab.DEBUGGER -> DebuggerPanel(state, manager)
                DevToolsPanelTab.PERFORMANCE -> PerformancePanel(state, manager)
                DevToolsPanelTab.MEMORY -> MemoryPanel(state, manager, onOpenMemoryEngine)
                DevToolsPanelTab.APPLICATION -> ApplicationPanel(state, manager, isWide)
                DevToolsPanelTab.SECURITY -> SecurityPanel(state)
                DevToolsPanelTab.AUDIT -> LighthousePanel(state, manager)
                DevToolsPanelTab.RECORDER -> RecorderPanel(state, manager)
                DevToolsPanelTab.INSIGHTS -> PerformanceInsightsPanel(state, manager)
                DevToolsPanelTab.ISSUES -> IssuesPanel(state, manager)
                DevToolsPanelTab.GRAPHICS -> GraphicsPanel(state)
            }
        }

        // 4. Ultra-Slim 24dp Quick Footer (frees ~40dp vertical space on mobile screens!)
        if (!isFloating) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().background(DtChrome).padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    if (state.engineLabel.contains("Blink")) "Blink" else "Gecko",
                    color = if (state.engineLabel.contains("Blink")) DtBlue else DtPurple,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    state.statusLine,
                    color = if (state.busy) DtAmber else DtSub,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (state.openMode == DevToolsOpenMode.BOTTOM_SPLIT) {
                    Text(
                        "↕",
                        color = DtBlue,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { manager.cycleDockHeight() }.padding(horizontal = 4.dp)
                    )
                }
                Text(
                    state.openMode.shortLabel,
                    color = DtSub,
                    fontSize = 9.sp,
                    modifier = Modifier.clickable { showDockDrawer = !showDockDrawer }.padding(horizontal = 3.dp)
                )
            }
        }
    }
}

@Composable
private fun ElementsPanel(state: DevToolsUiState, manager: DevToolsManager, isWide: Boolean) {
    var query by rememberSaveable { mutableStateOf(state.domQuery) }
    var subTab by rememberSaveable { mutableStateOf("Styles") }
    var portraitPane by rememberSaveable { mutableStateOf("Tree") }
    var collapsedIds by remember { mutableStateOf(setOf<Int>()) }

    val visibleNodes = remember(state.domNodes, collapsedIds) {
        if (collapsedIds.isEmpty()) state.domNodes
        else {
            val out = ArrayList<DevToolsDomNode>(state.domNodes.size)
            var skipDepth = Int.MAX_VALUE
            for (n in state.domNodes) {
                if (n.depth > skipDepth) continue
                skipDepth = Int.MAX_VALUE
                out += n
                if (n.nodeId in collapsedIds) skipDepth = n.depth
            }
            out
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            IconButton(
                onClick = { manager.toggleElementPicker() },
                modifier = Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).background(if (state.pickerActive) DtBlueSoft else Color.Transparent)
            ) {
                Icon(Icons.Outlined.TouchApp, "Inspect Element", tint = if (state.pickerActive) DtBlue else DtSub, modifier = Modifier.size(16.dp))
            }
            DtCompactInput(value = query, onValueChange = { query = it }, placeholder = "Find selector, #id, or text...", modifier = Modifier.weight(1f))
            DtPill("Find", DtBlue, true) { manager.refreshDomTree(query) }
            if (!isWide) {
                DtPill(if (portraitPane == "Tree") "Styles" else "DOM", DtPurple, portraitPane != "Tree") {
                    portraitPane = if (portraitPane == "Tree") "Inspector" else "Tree"
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        if (isWide) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                ElementsDomTreePane(state.domDoctype, visibleNodes, state.selectedNode, collapsedIds, { id -> collapsedIds = if (id in collapsedIds) collapsedIds - id else collapsedIds + id }, { manager.inspectDomNode(it) }, Modifier.weight(1.05f).fillMaxHeight())
                Box(Modifier.width(1.dp).fillMaxHeight().background(DtBorder))
                ElementsInspectorPane(state.selectedNode, subTab, { subTab = it }, manager, Modifier.weight(0.95f).fillMaxHeight())
            }
        } else {
            if (portraitPane == "Tree") {
                ElementsDomTreePane(state.domDoctype, visibleNodes, state.selectedNode, collapsedIds, { id -> collapsedIds = if (id in collapsedIds) collapsedIds - id else collapsedIds + id }, { manager.inspectDomNode(it) }, Modifier.weight(1f).fillMaxWidth())
            } else {
                ElementsInspectorPane(state.selectedNode, subTab, { subTab = it }, manager, Modifier.weight(1f).fillMaxWidth())
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            val crumbs = state.selectedNode?.ancestors.orEmpty()
            if (crumbs.isEmpty()) {
                Text("html > body", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            } else {
                crumbs.forEachIndexed { idx, c ->
                    if (idx > 0) Text(">", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    val isLast = idx == crumbs.lastIndex
                    Text(
                        c.label, color = if (isLast) DtBlue else DtText, fontSize = 10.sp, fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { manager.inspectDomNode(c.nodeId) }.padding(horizontal = 3.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ElementsDomTreePane(
    doctype: String,
    nodes: List<DevToolsDomNode>,
    selected: DevToolsNodeDetail?,
    collapsedIds: Set<Int>,
    onToggleCollapse: (Int) -> Unit,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(modifier = modifier.background(DtCanvas).padding(vertical = 4.dp)) {
        item {
            Text(doctype, color = DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
        }
        items(nodes, key = { it.nodeId }) { n ->
            val isSel = selected?.nodeId == n.nodeId
            val isCollapsed = n.nodeId in collapsedIds
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (isSel) DtSelectBg else Color.Transparent)
                    .clickable { onSelect(n.nodeId) }
                    .padding(start = (n.depth * 11 + 4).dp, end = 6.dp, top = 2.5.dp, bottom = 2.5.dp)
            ) {
                if (n.childCount > 0) {
                    Icon(
                        if (isCollapsed) Icons.Outlined.ChevronRight else Icons.Outlined.ExpandMore, null, tint = DtSub,
                        modifier = Modifier.size(14.dp).clickable { onToggleCollapse(n.nodeId) }
                    )
                } else Spacer(Modifier.width(14.dp))
                val styled = remember(n, isSel, isCollapsed) {
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = DtTagColor)) { append("<${n.tag}") }
                        if (n.attrs.isNotEmpty()) {
                            n.attrs.take(3).forEach { (k, v) ->
                                withStyle(SpanStyle(color = DtAttrName)) { append(" $k") }
                                withStyle(SpanStyle(color = DtSub)) { append("=") }
                                withStyle(SpanStyle(color = DtAttrVal)) { append("\"${v.take(28)}\"") }
                            }
                        } else {
                            if (n.id.isNotBlank()) {
                                withStyle(SpanStyle(color = DtAttrName)) { append(" id") }
                                withStyle(SpanStyle(color = DtSub)) { append("=") }
                                withStyle(SpanStyle(color = DtAttrVal)) { append("\"${n.id}\"") }
                            }
                            if (n.cls.isNotBlank()) {
                                withStyle(SpanStyle(color = DtAttrName)) { append(" class") }
                                withStyle(SpanStyle(color = DtSub)) { append("=") }
                                withStyle(SpanStyle(color = DtAttrVal)) { append("\"${n.cls.take(26)}\"") }
                            }
                        }
                        withStyle(SpanStyle(color = DtTagColor)) { append(">") }
                        if (isCollapsed && n.childCount > 0) {
                            withStyle(SpanStyle(color = DtSub)) { append(" … ") }
                            withStyle(SpanStyle(color = DtTagColor)) { append("</${n.tag}>") }
                        } else if (n.text.isNotBlank()) {
                            withStyle(SpanStyle(color = DtText)) { append(n.text.take(40)) }
                            withStyle(SpanStyle(color = DtTagColor)) { append("</${n.tag}>") }
                        }
                        if (isSel) withStyle(SpanStyle(color = DtSub, fontWeight = FontWeight.Medium)) { append(" == \$0") }
                    }
                }
                Text(styled, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ElementsInspectorPane(
    node: DevToolsNodeDetail?,
    subTab: String,
    onSubTab: (String) -> Unit,
    manager: DevToolsManager,
    modifier: Modifier = Modifier
) {
    var styleFilter by rememberSaveable { mutableStateOf("") }
    var showAddRule by rememberSaveable { mutableStateOf(false) }
    var showClsBar by rememberSaveable { mutableStateOf(false) }
    var newProp by rememberSaveable { mutableStateOf("") }
    var newVal by rememberSaveable { mutableStateOf("") }
    var newClass by rememberSaveable { mutableStateOf("") }
    var disabledProps by remember(node?.nodeId) { mutableStateOf(setOf<String>()) }

    Column(modifier = modifier.background(DtSurfaceAlt)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxWidth().background(DtChrome).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 3.dp)
        ) {
            listOf("Styles", "Computed", "Layout", "Listeners").forEach { t ->
                val sel = subTab == t
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onSubTab(t) }.padding(horizontal = 8.dp, vertical = 3.dp)) {
                    Text(t, color = if (sel) DtBlue else DtSub, fontSize = 11.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.width(if (sel) 26.dp else 0.dp).height(2.dp).background(DtBlue))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        if (node == null) {
            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                Text("Select an element in the DOM tree to inspect Styles, Computed CSS, Layout, and Event Listeners.", color = DtSub, fontSize = 11.sp, textAlign = TextAlign.Center)
            }
            return
        }

        when (subTab) {
            "Styles" -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                    DtCompactInput(value = styleFilter, onValueChange = { styleFilter = it }, placeholder = "Filter styles", modifier = Modifier.weight(1f))
                    DtPill(".cls", DtBlue, showClsBar) { showClsBar = !showClsBar }
                    IconButton(onClick = { showAddRule = !showAddRule }, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Outlined.Add, "Add inline style", tint = if (showAddRule) DtBlue else DtText, modifier = Modifier.size(16.dp))
                    }
                }
                if (showClsBar) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().background(DtSurface).padding(horizontal = 8.dp, vertical = 4.dp)) {
                        DtCompactInput(value = newClass, onValueChange = { newClass = it }, placeholder = "Toggle class...", modifier = Modifier.weight(1f))
                        DtPill("Toggle", DtGreen, true) { if (newClass.isNotBlank()) { manager.editDomNode(node.nodeId, "toggle_class", newClass.trim(), ""); newClass = "" } }
                    }
                }
                if (showAddRule) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().background(DtSurface).padding(horizontal = 8.dp, vertical = 4.dp)) {
                        DtCompactInput(value = newProp, onValueChange = { newProp = it }, placeholder = "property", modifier = Modifier.weight(0.9f))
                        DtCompactInput(value = newVal, onValueChange = { newVal = it }, placeholder = "value", modifier = Modifier.weight(1.1f))
                        DtPill("Apply", DtAmber, true) { if (newProp.isNotBlank()) { manager.editDomNode(node.nodeId, "style", newProp.trim(), newVal.trim()); newProp = ""; newVal = "" } }
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    val rules = node.matchedRules.ifEmpty { listOf(DevToolsCssRule(node.path, "computed", node.styles.take(10))) }
                    items(rules) { rule ->
                        val decls = if (styleFilter.isBlank()) rule.decls else rule.decls.filter { it.first.contains(styleFilter, true) || it.second.contains(styleFilter, true) }
                        if (decls.isNotEmpty()) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${rule.selector} {", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text(rule.source, color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, textDecoration = TextDecoration.Underline)
                                }
                                decls.forEach { (prop, value) ->
                                    val key = "${rule.selector}|$prop"
                                    val enabled = key !in disabledProps
                                    val swatch = parseCssColorOrNull(value)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            if (enabled) { disabledProps = disabledProps + key; manager.editDomNode(node.nodeId, "style", prop, "unset") }
                                            else { disabledProps = disabledProps - key; manager.editDomNode(node.nodeId, "style", prop, value) }
                                        }.padding(start = 10.dp, top = 2.dp, bottom = 2.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(13.dp).clip(RoundedCornerShape(3.dp)).background(if (enabled) DtBlue else DtBorder)) {
                                            if (enabled) Icon(Icons.Outlined.Check, null, tint = Color.White, modifier = Modifier.size(10.dp))
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Text("$prop: ", color = DtAttrName, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        if (swatch != null) {
                                            Box(Modifier.size(10.dp).background(swatch).border(0.5.dp, DtText.copy(alpha = 0.5f)))
                                            Spacer(Modifier.width(4.dp))
                                        }
                                        Text("$value;", color = if (enabled) DtText else DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace, textDecoration = if (enabled) TextDecoration.None else TextDecoration.LineThrough, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Text("}", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
                        }
                    }
                }
            }
            "Computed" -> {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    items(node.styles) { (k, v) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(k, color = DtAttrName, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.48f))
                            Text(v, color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.52f))
                        }
                    }
                }
            }
            "Layout" -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(10.dp)) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().border(1.dp, DtAmber.copy(alpha = 0.7f), RoundedCornerShape(4.dp)).background(DtAmber.copy(alpha = 0.10f)).padding(10.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                            Text("margin  ${node.margin}", color = DtAmber, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                            Spacer(Modifier.height(4.dp))
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().border(1.dp, DtBlue.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).background(DtGreen.copy(alpha = 0.12f)).padding(10.dp)) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                                    Text("padding  ${node.padding}  ·  border  ${node.border}", color = DtGreen, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                    Spacer(Modifier.height(4.dp))
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().background(DtBlueSoft).border(1.dp, DtBlue).padding(vertical = 10.dp)) {
                                        Text("${node.boxW} × ${node.boxH} px", color = DtText, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                    }
                                }
                            }
                        }
                    }
                    DtCard("Accessibility") {
                        Text("Role: ${node.a11yRole} · TabIndex: ${node.a11yTabIndex}", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        if (node.a11yName.isNotBlank()) Text("Name: \"${node.a11yName}\"", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            else -> {
                Column(Modifier.weight(1f).fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Inline Event Listeners (${node.listeners.size})", color = DtBlue, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    if (node.listeners.isEmpty()) Text("No inline on* attributes found on \$0.", color = DtSub, fontSize = 11.sp)
                    else node.listeners.forEach { l -> Text("• $l", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                    Text("Note: addEventListener() internal closures require desktop CDP and are not exposed to mobile page JS.", color = DtSub, fontSize = 10.sp)
                }
            }
        }
    }
}

private fun parseCssColorOrNull(raw: String): Color? {
    val s = raw.trim()
    if (s.startsWith("#")) {
        val hex = s.removePrefix("#")
        return runCatching {
            when (hex.length) {
                3 -> Color("${hex[0]}${hex[0]}".toInt(16), "${hex[1]}${hex[1]}".toInt(16), "${hex[2]}${hex[2]}".toInt(16))
                6 -> Color((0xFF000000L or hex.toLong(16)).toInt())
                8 -> Color(hex.toLong(16).toInt())
                else -> null
            }
        }.getOrNull()
    }
    val rgbM = Regex("""rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)""").find(s)
    if (rgbM != null) {
        return runCatching {
            Color(rgbM.groupValues[1].toInt().coerceIn(0, 255), rgbM.groupValues[2].toInt().coerceIn(0, 255), rgbM.groupValues[3].toInt().coerceIn(0, 255))
        }.getOrNull()
    }
    return null
}

@Composable
private fun ConsolePanel(state: DevToolsUiState, manager: DevToolsManager) {
    var input by rememberSaveable { mutableStateOf("") }
    var filterQuery by rememberSaveable { mutableStateOf("") }
    var histIndex by remember { mutableIntStateOf(-1) }
    val clipboard = LocalClipboardManager.current

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = { manager.clearConsole() }, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Outlined.Block, "Clear console", tint = DtSub, modifier = Modifier.size(15.dp))
            }
            Text("top ▾", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            DtCompactInput(value = filterQuery, onValueChange = { filterQuery = it }, placeholder = "Filter", modifier = Modifier.weight(1f))
            listOf("all" to "All", "info" to "Info", "warn" to "Warn", "error" to "Err").forEach { (code, lbl) ->
                DtPill(lbl, if (code == "error") DtRed else if (code == "warn") DtAmber else DtBlue, state.consoleLevelFilter == code) {
                    manager.setConsoleLevelFilter(code)
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.fillMaxWidth().background(DtChrome).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            DevToolsConsoleMode.entries.forEach { m ->
                val col = when (m) {
                    DevToolsConsoleMode.OBSERVE -> DtGreen
                    DevToolsConsoleMode.PREVIEW -> DtBlue
                    DevToolsConsoleMode.COMMIT -> DtAmber
                }
                DtPill(m.label, col, state.consoleMode == m) { manager.setConsoleMode(m) }
            }
            DtPill(if (state.preserveLog) "Preserve ✓" else "Preserve", DtTeal, state.preserveLog) { manager.togglePreserveLog() }
            Spacer(Modifier.width(4.dp))
            listOf("\$0" to "\$0", "Title" to "document.title", "Keys" to "keys(window).slice(-12)", "Async" to "await Promise.resolve(1+1)").forEach { (lbl, sn) ->
                DtPill(lbl, DtPurple, false) { input = sn }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        state.pendingRisk?.let { risk ->
            ConsoleRiskCard(risk, state.lastPreviewResult, state.previewShadowLogs, state.previewDiffs, { manager.dismissPendingRisk() }, { manager.previewPendingCommand() }, { manager.approveAndRunPendingCommand() })
        }

        val allActiveTx = state.transactions.filterNot { it.rolledBack }
        val activeTx = allActiveTx.take(2)
        if (activeTx.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth().background(Color(0xFF1A202C)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                if (allActiveTx.size >= 2) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("${allActiveTx.size} active console transactions", color = DtSub, fontSize = 10.sp, modifier = Modifier.weight(1f))
                        DtPill("Undo All", DtRed, true) { manager.rollbackAllTransactions() }
                    }
                }
                activeTx.forEach { tx ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("${tx.txId} (${tx.diffs.size} diff) · ${tx.code.take(36)}", color = DtAmber, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        DtPill("Rollback", DtRed, true) { manager.rollbackTransaction(tx.txId) }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
        }

        val filtered = remember(state.consoleLogs, state.consoleLevelFilter, filterQuery) {
            state.consoleLogs.filter { entry ->
                val lvlOk = state.consoleLevelFilter == "all" || entry.level == state.consoleLevelFilter
                val qOk = filterQuery.isBlank() || entry.text.contains(filterQuery, true) || entry.source.contains(filterQuery, true)
                lvlOk && qOk
            }
        }

        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth().background(DtCanvas)) {
            if (filtered.isEmpty()) {
                item {
                    Text(
                        "Console ready (${state.consoleMode.label}). Full ES2024 JS + async/await + \$0/\$\$/keys/table. Mutating code prompts with Safe Rebuild & 1-Tap Rollback.",
                        color = DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(10.dp)
                    )
                }
            } else {
                items(filtered) { log ->
                    val (bgCol, fgCol, icon, iconCol) = when (log.level) {
                        "error" -> Quad(Color(0xFF2B1418), Color(0xFFFF8080), Icons.Outlined.ErrorOutline, DtRed)
                        "warn" -> Quad(Color(0xFF2B2312), Color(0xFFF2CC60), Icons.Outlined.Warning, DtAmber)
                        "info" -> Quad(Color.Transparent, DtText, Icons.Outlined.Info, DtBlue)
                        else -> Quad(Color.Transparent, DtText, Icons.Outlined.ChevronRight, DtSub)
                    }
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth().background(bgCol).clickable { clipboard.setText(AnnotatedString(log.text)) }.padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Icon(icon, null, tint = iconCol, modifier = Modifier.padding(top = 1.dp).size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(log.text, color = fgCol, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                        if (log.source.isNotBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Text(log.source, color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, textDecoration = TextDecoration.Underline, maxLines = 1)
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(DtBorder.copy(alpha = 0.6f)))
                }
            }
        }

        if (state.consoleCompletions.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth().background(DtChrome).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                state.consoleCompletions.take(8).forEach { comp ->
                    DtPill(comp, DtTeal, false) { input = comp; manager.requestConsoleCompletions("") }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 6.dp, vertical = 3.dp)
        ) {
            Text(">", color = DtBlue, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            BasicTextField(
                value = input,
                onValueChange = { input = it; manager.requestConsoleCompletions(it) },
                textStyle = TextStyle(color = DtText, fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                cursorBrush = SolidColor(DtBlue),
                maxLines = 4,
                modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                decorationBox = { inner ->
                    if (input.isEmpty()) Text("Run JS expression, async/await, or command...", color = DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    inner()
                }
            )
            if (state.consoleHistory.isNotEmpty()) {
                IconButton(onClick = { histIndex = (histIndex + 1).coerceAtMost(state.consoleHistory.lastIndex); input = state.consoleHistory[histIndex] }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Outlined.KeyboardArrowUp, "History", tint = DtSub, modifier = Modifier.size(16.dp))
                }
            }
            Button(
                onClick = { val cmd = input.trim(); if (cmd.isNotEmpty()) { histIndex = -1; manager.submitConsoleCommand(cmd) } },
                colors = ButtonDefaults.buttonColors(containerColor = DtBlue),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Text("Run", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
            }
        }
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

@Composable
private fun ConsoleRiskCard(
    risk: ConsoleRiskAssessment,
    previewResult: String,
    previewShadowLogs: List<String>,
    previewDiffs: List<DevToolsDiffRow>,
    onCancel: () -> Unit,
    onPreview: () -> Unit,
    onApproveRun: () -> Unit
) {
    val badgeCol = when (risk.level) {
        DevToolsRiskLevel.CRITICAL -> DtRed
        DevToolsRiskLevel.HIGH -> DtAmber
        DevToolsRiskLevel.MEDIUM -> DtBlue
        else -> DtGreen
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().background(Color(0xFF1F1A14)).border(1.dp, badgeCol).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DtPill("RISK: ${risk.level.label}", badgeCol, true) {}
            if (risk.rollbackSupported) DtPill("1-Tap Rollback", DtGreen, false) {}
            if (risk.unsupportedApis.isNotEmpty()) DtPill("PC-Only API", DtRed, true) {}
        }
        if (risk.unsupportedApis.isNotEmpty()) {
            Text("Not supported on this device/engine: ${risk.unsupportedApis.joinToString(", ")}", color = DtRed, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        if (risk.operations.isNotEmpty()) Text("Operations: ${risk.operations.joinToString(", ")}", color = DtText, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        Text(risk.observabilityNote, color = DtSub, fontSize = 10.sp)

        if (previewDiffs.isNotEmpty() || previewResult.isNotBlank() || previewShadowLogs.isNotEmpty()) {
            Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(Color(0xFF0E1B14)).border(1.dp, DtGreen.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(6.dp)) {
                Text("Safe Rebuild Shadow Result (real page untouched):", color = DtGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                if (previewResult.isNotBlank()) Text("← $previewResult", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                previewShadowLogs.take(3).forEach { sl -> Text("log: $sl", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                previewDiffs.take(6).forEach { d -> Text("[${d.kind}] ${d.target}: ${d.before} → ${d.after}", color = DtBlue, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            OutlinedButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) { Text("Cancel", color = DtSub, fontSize = 11.sp) }
            OutlinedButton(onClick = onPreview, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) { Text("Safe Rebuild", color = DtBlue, fontSize = 11.sp) }
            Button(onClick = onApproveRun, colors = ButtonDefaults.buttonColors(containerColor = badgeCol), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) {
                Text("Approve & Run", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun SourcesPanel(state: DevToolsUiState, manager: DevToolsManager, isWide: Boolean) {
    val clipboard = LocalClipboardManager.current
    var showTree by rememberSaveable { mutableStateOf(true) }
    val grouped = remember(state.sources) { state.sources.groupBy { it.folder.ifBlank { "page" } } }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            DtPill("Page", DtBlue, showTree) { showTree = !showTree }
            Text(state.selectedSource?.shortName ?: "Select file", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            state.selectedSource?.let { s ->
                if (s.preview.isBlank() && s.url.startsWith("http", true)) {
                    DtPill("Fetch", DtGreen, true) { manager.fetchExternalSource(s.url) }
                }
                IconButton(onClick = { clipboard.setText(AnnotatedString(s.preview.ifBlank { s.url })) }, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Outlined.ContentCopy, "Copy", tint = DtSub, modifier = Modifier.size(14.dp))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        Row(Modifier.weight(1f).fillMaxWidth()) {
            if (showTree) {
                LazyColumn(modifier = Modifier.weight(if (isWide) 0.36f else 0.44f).fillMaxHeight().background(DtSurfaceAlt).padding(vertical = 4.dp)) {
                    grouped.forEach { (folder, files) ->
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp)) {
                                Icon(Icons.Outlined.Folder, null, tint = DtBlue, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(folder.take(22), color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        items(files) { file ->
                            val sel = state.selectedSource?.id == file.id
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().background(if (sel) DtSelectBg else Color.Transparent).clickable { manager.selectSource(file) }.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                            ) {
                                Icon(Icons.Outlined.InsertDriveFile, null, tint = if (file.kind.contains("css")) DtPurple else if (file.kind == "document") DtTagColor else DtAmber, modifier = Modifier.size(12.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(file.shortName, color = if (sel) DtText else DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(DtBorder))
            }

            val src = state.selectedSource
            val lines = remember(src) {
                val raw = src?.preview?.ifBlank { "// External resource URL:\n// ${src.url}\n// (${src.size} bytes)" } ?: "// Select a file from the Page tree."
                raw.lines().take(240)
            }
            LazyColumn(modifier = Modifier.weight(if (showTree) (if (isWide) 0.64f else 0.56f) else 1f).fillMaxHeight().background(DtCanvas).padding(vertical = 4.dp)) {
                itemsIndexed(lines) { idx, line ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 1.dp)) {
                        Text("${idx + 1}", color = DtSub.copy(alpha = 0.6f), fontSize = 10.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.End, modifier = Modifier.width(26.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(highlightCodeLine(line), fontSize = 10.sp, fontFamily = FontFamily.Monospace, softWrap = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 8.dp, vertical = 3.dp)) {
            Text("Line 1, Column 1 · ${state.sources.size} resource(s)", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

private fun highlightCodeLine(line: String): AnnotatedString = buildAnnotatedString {
    val trimmed = line.trimStart()
    if (trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")) {
        withStyle(SpanStyle(color = DtSub)) { append(line) }
        return@buildAnnotatedString
    }
    var i = 0
    val n = line.length
    val keywords = setOf("function", "return", "const", "let", "var", "export", "default", "import", "from", "if", "else", "for", "while", "async", "await", "class", "new", "try", "catch")
    while (i < n) {
        val c = line[i]
        if (c == '"' || c == '\'' || c == '`') {
            val q = c
            val start = i++
            while (i < n && line[i] != q) { if (line[i] == '\\') i++; i++ }
            if (i < n) i++
            withStyle(SpanStyle(color = DtString)) { append(line.substring(start, i)) }
        } else if (c.isLetter() || c == '_' || c == '$') {
            val start = i++
            while (i < n && (line[i].isLetterOrDigit() || line[i] == '_' || line[i] == '$')) i++
            val word = line.substring(start, i)
            withStyle(SpanStyle(color = if (word in keywords) DtKeyword else DtText)) { append(word) }
        } else if (c == '<' || c == '>') {
            withStyle(SpanStyle(color = DtTagColor)) { append(c) }
            i++
        } else {
            withStyle(SpanStyle(color = DtText)) { append(c) }
            i++
        }
    }
}

@Composable
private fun NetworkPanel(state: DevToolsUiState, manager: DevToolsManager) {
    var filterText by rememberSaveable { mutableStateOf("") }
    var showBlockBar by rememberSaveable { mutableStateOf(false) }
    var blockInput by rememberSaveable { mutableStateOf("") }
    var selectedItem by remember { mutableStateOf<DevToolsNetworkItem?>(null) }

    val filtered = remember(state.networkItems, state.networkFilter, filterText) {
        state.networkItems.filter { item ->
            val typeOk = when (state.networkFilter) {
                "all" -> true
                "blocked" -> item.blocked
                else -> item.kind.equals(state.networkFilter, ignoreCase = true)
            }
            val textOk = filterText.isBlank() || item.url.contains(filterText, true) || item.shortName.contains(filterText, true)
            typeOk && textOk
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(DtRed))
            IconButton(onClick = { manager.clearNetworkLog() }, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Outlined.Block, "Clear network", tint = DtSub, modifier = Modifier.size(15.dp))
            }
            IconButton(onClick = { showBlockBar = !showBlockBar }, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Outlined.FilterList, "Block URL rules", tint = if (showBlockBar || state.blockedPatterns.isNotEmpty()) DtRed else DtSub, modifier = Modifier.size(15.dp))
            }
            DtCompactInput(value = filterText, onValueChange = { filterText = it }, placeholder = "Filter", modifier = Modifier.weight(1f))
            DtPill(state.networkFilter.uppercase(), DtBlue, true) {
                val order = listOf("all", "fetch", "xhr", "ws", "script", "img", "blocked")
                manager.setNetworkFilter(order[(order.indexOf(state.networkFilter) + 1) % order.size])
            }
        }
        if (showBlockBar) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth().background(DtSurface).padding(horizontal = 8.dp, vertical = 4.dp)) {
                DtCompactInput(value = blockInput, onValueChange = { blockInput = it }, placeholder = "Block substring (e.g. analytics)", modifier = Modifier.weight(1f))
                DtPill("Block", DtRed, true) { manager.addNetworkBlockPattern(blockInput); blockInput = "" }
                if (state.blockedPatterns.isNotEmpty()) DtPill("Clear (${state.blockedPatterns.size})", DtAmber, false) { manager.clearNetworkBlocks() }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        Row(Modifier.fillMaxWidth().background(DtChrome).padding(horizontal = 8.dp, vertical = 4.dp)) {
            Text("Name", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1.4f))
            Text("Status", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(42.dp))
            Text("Type", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(48.dp))
            Text("Size", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, modifier = Modifier.width(50.dp))
            Text("Time", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, modifier = Modifier.width(46.dp))
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        LazyColumn(Modifier.weight(1f).fillMaxWidth().background(DtCanvas)) {
            if (state.networkFilter == "ws") {
                if (state.wsFrames.isEmpty()) {
                    item { Text("No WebSocket frames captured while DevTools is open.", color = DtSub, fontSize = 10.sp, modifier = Modifier.padding(10.dp)) }
                } else {
                    items(state.wsFrames) { wf ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp)) {
                            Text(if (wf.dir == "out") "↑OUT" else "↓IN ", color = if (wf.dir == "out") DtAmber else DtGreen, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.width(36.dp))
                            Text(wf.preview, color = DtText, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("${wf.size}B", color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                        }
                        Box(Modifier.fillMaxWidth().height(0.5.dp).background(DtBorder.copy(alpha = 0.5f)))
                    }
                }
            } else items(filtered) { item ->
                val stCol = when {
                    item.blocked -> DtRed
                    item.status in 200..299 -> DtGreen
                    item.status >= 400 || item.status == 0 -> DtRed
                    else -> DtAmber
                }
                val isSel = selectedItem === item
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().background(if (isSel) DtSelectBg else Color.Transparent).clickable { selectedItem = if (isSel) null else item }.padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(item.shortName, color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1.4f))
                    Text(if (item.blocked) "BLK" else "${item.status}", color = stCol, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(42.dp))
                    Text(item.kind.take(7), color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(48.dp))
                    Text(formatCompactBytes(item.size), color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.End, modifier = Modifier.width(50.dp))
                    Text("${item.durationMs}ms", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.End, modifier = Modifier.width(46.dp))
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(DtBorder.copy(alpha = 0.5f)))
            }
        }

        selectedItem?.let { sel ->
            Column(Modifier.fillMaxWidth().background(DtSurface).border(1.dp, DtBlue).padding(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${sel.method} ${sel.url}", color = DtBlue, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    DtPill("Close", DtSub, false) { selectedItem = null }
                }
                if (sel.preview.isNotBlank()) Text(sel.preview.take(160), color = DtText, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
        NetworkWaterfallView(items = filtered.take(8))
    }
}

@Composable
private fun NetworkWaterfallView(items: List<DevToolsNetworkItem>) {
    val maxEnd = remember(items) { (items.maxOfOrNull { it.startMs + it.durationMs.coerceAtLeast(1L) } ?: 200L).coerceAtLeast(100L) }
    Column(Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 8.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("0 ms", color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            Text("${maxEnd / 2} ms", color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            Text("$maxEnd ms", color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
        }
        Canvas(modifier = Modifier.fillMaxWidth().height(34.dp)) {
            val w = size.width
            val h = size.height
            drawLine(DtBorder, Offset(w * 0.5f, 0f), Offset(w * 0.5f, h), strokeWidth = 1f)
            val rows = items.size.coerceAtLeast(1)
            val rowH = (h / rows).coerceIn(3f, 8f)
            items.forEachIndexed { idx, it ->
                val x0 = (it.startMs.toFloat() / maxEnd.toFloat()).coerceIn(0f, 0.96f) * w
                val bw = (it.durationMs.coerceAtLeast(2L).toFloat() / maxEnd.toFloat() * w).coerceIn(6f, w - x0)
                val col = when {
                    it.blocked || it.status >= 400 -> DtRed
                    it.kind.contains("script") -> DtBlue
                    it.kind.contains("css") || it.kind.contains("link") -> DtPurple
                    it.kind.contains("img") -> DtGreen
                    else -> DtTeal
                }
                drawRect(color = col, topLeft = Offset(x0, idx * rowH + 1f), size = Size(bw, (rowH - 2f).coerceAtLeast(2f)))
            }
        }
    }
}

@Composable
private fun PerformancePanel(state: DevToolsUiState, manager: DevToolsManager) {
    var subTab by rememberSaveable { mutableStateOf("Summary") }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(26.dp).clip(CircleShape).background(if (state.perf.recording) DtRed else DtSurface).border(1.dp, if (state.perf.recording) DtRed else DtBorder, CircleShape).clickable { manager.togglePerfRecording() }
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (state.perf.recording) Color.White else DtRed))
            }
            Text(if (state.perf.recording) "Recording FPS..." else "Record", color = if (state.perf.recording) DtRed else DtText, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable { manager.togglePerfRecording() })
            Spacer(Modifier.weight(1f))
            DtPill("Refresh", DtBlue, false) { manager.refreshPerf() }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        Column(Modifier.fillMaxWidth().background(DtCanvas).padding(horizontal = 8.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("0 ms", color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                Text("${(state.perf.loadMs / 2).coerceAtLeast(500)} ms", color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                Text("${state.perf.loadMs.coerceAtLeast(1000)} ms", color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            }
            Spacer(Modifier.height(3.dp))
            Canvas(modifier = Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF0E1218)).border(0.5.dp, DtBorder, RoundedCornerShape(4.dp))) {
                val w = size.width
                val h = size.height
                val samples = state.perf.frameHistory.ifEmpty { listOf(16f, 16.5f, 18f, 16.2f, 22f, 16.4f, 17f, 16f, 19f, 16.3f, 16.7f, 17.2f) }
                val maxV = (samples.maxOrNull() ?: 33f).coerceAtLeast(33f)
                val stepX = w / (samples.size - 1).coerceAtLeast(1)
                val fillPath = Path().apply {
                    moveTo(0f, h)
                    samples.forEachIndexed { idx, v -> lineTo(idx * stepX, h - ((v / maxV).coerceIn(0.05f, 1f) * (h * 0.85f))) }
                    lineTo(w, h)
                    close()
                }
                drawPath(fillPath, color = DtGreen.copy(alpha = 0.25f))
                for (i in 0 until samples.size - 1) {
                    val y1 = h - ((samples[i] / maxV).coerceIn(0.05f, 1f) * (h * 0.85f))
                    val y2 = h - ((samples[i + 1] / maxV).coerceIn(0.05f, 1f) * (h * 0.85f))
                    drawLine(if (samples[i + 1] > 28f) DtAmber else DtTeal, Offset(i * stepX, y1), Offset((i + 1) * stepX, y2), strokeWidth = 2f)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().background(DtChrome).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) {
            listOf("Summary", "Bottom-Up", "Call Tree", "Event Log").forEach { t ->
                val sel = subTab == t
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { subTab = t }.padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Text(t, color = if (sel) DtBlue else DtSub, fontSize = 11.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                    Box(Modifier.width(if (sel) 28.dp else 0.dp).height(2.dp).background(DtBlue))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (subTab) {
                "Summary" -> {
                    Text("Total Blocking Time", color = DtSub, fontSize = 11.sp)
                    Text("${state.perf.tbtMs} ms", color = if (state.perf.tbtMs > 200) DtRed else if (state.perf.tbtMs > 50) DtAmber else DtText, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricTile("TTFB", "${state.perf.ttfbMs}ms", DtBlue, Modifier.weight(1f))
                        MetricTile("FCP", "${state.perf.fcpMs}ms", DtGreen, Modifier.weight(1f))
                        MetricTile("Load", "${state.perf.loadMs}ms", DtPurple, Modifier.weight(1f))
                        MetricTile("CLS", "${state.perf.cls}", DtAmber, Modifier.weight(1f))
                    }
                    DtCard("Frame Timing (${state.perf.frameSamples} samples)") {
                        Text("FPS: ${state.perf.fps} · Avg: ${state.perf.avgFrameMs} ms · p95: ${state.perf.p95FrameMs} ms · Long Tasks: ${state.perf.longTaskCount}", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
                "Bottom-Up", "Call Tree" -> {
                    if (state.perf.bottomUp.isEmpty()) Text("No resource or long-task breakdown recorded yet.", color = DtSub, fontSize = 11.sp)
                    else state.perf.bottomUp.forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Text("${row.totalMs} ms", color = if (row.totalMs > 100) DtAmber else DtBlue, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(58.dp))
                            Text(row.name, color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(row.kind, color = DtSub, fontSize = 10.sp)
                        }
                    }
                }
                else -> {
                    if (state.perf.events.isEmpty()) Text("No timeline events recorded yet.", color = DtSub, fontSize = 11.sp)
                    else state.perf.events.forEach { ev ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text("${ev.tsMs}ms", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(54.dp))
                            Text(ev.name, color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${ev.durMs}ms", color = DtBlue, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryPanel(state: DevToolsUiState, manager: DevToolsManager, onOpenMemoryEngine: () -> Unit) {
    val latest = state.heapSnapshots.lastOrNull()
    val hasPerfMem = (latest?.jsHeapUsed ?: 0L) > 0L
    val usedMb = if (hasPerfMem) (latest!!.jsHeapUsed / (1024f * 1024f)) else (state.processMem.vmRssKb / 1024f)
    val allocMb = if (hasPerfMem) (latest!!.jsHeapTotal / (1024f * 1024f)).coerceAtLeast(usedMb) else ((state.processMem.vmDataKb / 1024f).coerceAtLeast(usedMb))
    val limitMb = if (hasPerfMem && latest!!.jsHeapLimit > 0L) (latest.jsHeapLimit / (1024f * 1024f)).coerceAtLeast(allocMb) else (allocMb * 1.6f).coerceAtLeast(64f)

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(horizontal = 8.dp, vertical = 4.dp)) {
            Text("Summary ▾", color = DtText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = { manager.clearHeapSnapshots() }, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Outlined.Delete, "Clear snapshots", tint = DtSub, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.weight(1f))
            DtPill("Snapshot (C++20)", DtBlue, true) { manager.takeHeapSnapshot() }
            DtPill("Open CE", DtPurple, false) { onOpenMemoryEngine() }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(if (hasPerfMem) "Total JS Heap Size" else "Process RSS (GeckoView)", color = DtSub, fontSize = 11.sp)
                    Text(String.format("%.1f MB", usedMb), color = DtText, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    if (!hasPerfMem) Text("JS heap API not exposed in GeckoView; showing C++20 VmRSS + walked graph.", color = DtSub, fontSize = 9.sp)
                }
                Box(Modifier.size(86.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize().padding(6.dp)) {
                        val stroke = Stroke(width = 14.dp.toPx(), cap = StrokeCap.Butt)
                        val usedSweep = ((usedMb / limitMb).coerceIn(0.05f, 1f)) * 360f
                        val allocSweep = (((allocMb - usedMb).coerceAtLeast(0f) / limitMb).coerceIn(0f, 1f - usedSweep / 360f)) * 360f
                        drawArc(Color(0xFF4B5563), -90f, 360f, false, style = stroke)
                        drawArc(DtPurple, -90f + usedSweep, allocSweep, false, style = stroke)
                        drawArc(DtBlue, -90f, usedSweep, false, style = stroke)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    LegendRow(DtBlue, "Used", String.format("%.1f MB", usedMb))
                    LegendRow(DtPurple, "Allocated", String.format("%.1f MB", allocMb))
                    LegendRow(Color(0xFF6B7280), "Limit", String.format("%.1f MB", limitMb))
                }
            }

            DtCard("Native Process Memory (C++20 ${if (state.processMem.nativeCoreActive) "ACTIVE" else "JVM"})") {
                Text("VmRSS: ${state.processMem.vmRssKb / 1024} MB · VmData: ${state.processMem.vmDataKb / 1024} MB · Threads: ${state.processMem.threads} · FDs: ${state.processMem.fdCount}", color = DtGreen, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }

            state.heapDiff?.let { diff ->
                DtCard("Leak Diff (${diff.baseId} → ${diff.targetId})") {
                    Text("ΔObjects: ${if (diff.deltaObjects >= 0) "+" else ""}${diff.deltaObjects} · ΔBytes: ${diff.deltaBytes / 1024} KB · ΔDetached: ${diff.deltaDetachedDom} · LeakScore: ${diff.leakScore}/100", color = if (diff.leakScore >= 40) DtRed else if (diff.deltaObjects > 0 || diff.deltaDetachedDom > 0) DtAmber else DtGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    diff.deltas.take(6).forEach { r ->
                        Text("${r.name}: ${if (r.deltaCount >= 0) "+" else ""}${r.deltaCount} objs (${r.deltaBytes}B)", color = if (r.deltaBytes > 0) DtRed else DtGreen, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }

            latest?.let { snap ->
                DtCard("${snap.label} · ${snap.totalObjects} objs · ${snap.detachedDom} detached DOM") {
                    Text("DOM: ${snap.domNodes} · ArrayBuf: ${snap.abBytes / 1024} KB · WASM: ${snap.wasmBytes / 1024} KB", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    if (snap.retainers.isNotEmpty()) {
                        Text("Detached Retainers:", color = DtAmber, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                        snap.retainers.take(5).forEach { r -> Text("↳ $r", color = DtRed, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace) }
                    }
                    snap.topCtors.take(10).forEach { c ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(c.name, color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                            Text("${c.count} (${c.bytes / 1024} KB)", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LegendRow(dot: Color, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(dot))
        Text(label, color = DtSub, fontSize = 10.sp)
        Text(value, color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ApplicationPanel(state: DevToolsUiState, manager: DevToolsManager, isWide: Boolean) {
    var section by rememberSaveable { mutableStateOf("Local Storage") }
    var newKey by rememberSaveable { mutableStateOf("") }
    var newVal by rememberSaveable { mutableStateOf("") }

    Row(Modifier.fillMaxSize()) {
        Column(modifier = Modifier.width(if (isWide) 150.dp else 116.dp).fillMaxHeight().background(DtSurfaceAlt).verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
            Text("Application", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
            listOf("Manifest", "Service Workers", "Storage").forEach { item -> AppSideItem(item, section == item) { section = item } }
            Spacer(Modifier.height(6.dp))
            Text("Storage", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
            listOf("Local Storage", "Session Storage", "Cookies").forEach { item -> AppSideItem(item, section == item) { section = item } }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(DtBorder))

        Column(Modifier.weight(1f).fillMaxHeight().background(DtCanvas)) {
            when (section) {
                "Manifest" -> Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Web App Manifest", color = DtBlue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(state.manifestUrl.ifBlank { "No <link rel=\"manifest\"> found on this page." }, color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
                "Service Workers" -> Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Service Workers", color = DtBlue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("API Supported: ${state.swSupported}", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    Text("Active Controller: ${state.swController.ifBlank { "None" }}", color = DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
                "Storage" -> Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Site Storage Summary", color = DtBlue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("Local Storage keys: ${state.localStorage.size}", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    Text("Session Storage keys: ${state.sessionStorage.size}", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    Text("Document cookies: ${state.cookies.size}", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    Text("Cache Storage API: ${state.cacheSupported}", color = DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
                else -> {
                    val storeKey = if (section == "Session Storage") "sessionStorage" else "localStorage"
                    val rows = when (section) { "Session Storage" -> state.sessionStorage; "Cookies" -> state.cookies; else -> state.localStorage }
                    Row(Modifier.fillMaxWidth().background(DtChrome).padding(horizontal = 8.dp, vertical = 5.dp)) {
                        Text("Key", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(0.42f))
                        Text("Value", color = DtSub, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(0.58f))
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
                    if (section != "Cookies") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).padding(6.dp)) {
                            DtCompactInput(value = newKey, onValueChange = { newKey = it }, placeholder = "Key", modifier = Modifier.weight(0.42f))
                            DtCompactInput(value = newVal, onValueChange = { newVal = it }, placeholder = "Value", modifier = Modifier.weight(0.58f))
                            DtPill("Save", DtGreen, true) { if (newKey.isNotBlank()) { manager.editStorage(storeKey, newKey.trim(), newVal, deleteKey = false); newKey = ""; newVal = "" } }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        items(rows) { (k, v) ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp)) {
                                Text(k, color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.42f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(v, color = DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.50f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (section != "Cookies") {
                                    IconButton(onClick = { manager.editStorage(storeKey, k, "", deleteKey = true) }, modifier = Modifier.size(24.dp)) {
                                        Icon(Icons.Outlined.Delete, "Delete", tint = DtRed, modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                            Box(Modifier.fillMaxWidth().height(0.5.dp).background(DtBorder.copy(alpha = 0.5f)))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppSideItem(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().background(if (selected) DtSelectBg else Color.Transparent).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(label, color = if (selected) DtText else DtSub, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SecurityPanel(state: DevToolsUiState) {
    val sec = state.security
    val secure = sec.isSecureContext || sec.protocol == "https:"
    val fp = sec.footprint
    var showDetails by rememberSaveable { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Lock, null, tint = if (secure) DtGreen else DtRed, modifier = Modifier.size(20.dp))
            Text(if (secure) "Secure connection" else "Not secure (${sec.protocol})", color = if (secure) DtGreen else DtRed, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(DtSurface).border(1.dp, DtBorder, RoundedCornerShape(8.dp)).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(18.dp).clip(CircleShape).background(if (secure) DtGreen else DtRed)) {
                    Icon(if (secure) Icons.Outlined.Check else Icons.Outlined.Warning, null, tint = Color.Black, modifier = Modifier.size(12.dp))
                }
                Text(if (secure) "Connection & Origin Valid" else "Insecure Origin", color = if (secure) DtGreen else DtRed, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(2.dp))
            Text("Issued to: ${sec.host.ifBlank { sec.origin }}", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            Text("Protocol: ${sec.protocol} · SecureContext: ${sec.isSecureContext}", color = DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            Text("CrossOriginIsolated: ${sec.crossOriginIsolated} · Mixed content: ${sec.mixedContentCount}", color = DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(4.dp))
            OutlinedButton(onClick = { showDetails = !showDetails }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(30.dp)) {
                Text(if (showDetails) "Hide details" else "View certificate & CSP", color = DtText, fontSize = 11.sp)
            }
            if (showDetails) {
                Text("Note: Mobile WebView/GeckoView JS cannot read raw X.509 certificate chains; TLS validation is enforced natively by the browser engine.", color = DtSub, fontSize = 10.sp)
                Text("Iframes: ${sec.iframeCount} (${sec.crossOriginIframeCount} cross-origin) · CSP metas: ${sec.cspMetas.size}", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }
        DtCard("DevTools Zero-Footprint Self-Audit") {
            Text(if (fp.clean) "PASS · 0 leaked globals · native signatures intact" else "WARNING · Footprint check flagged issues", color = if (fp.clean) DtGreen else DtRed, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text("Leaked globals: ${fp.leakedGlobalsCount} · Added keys: ${fp.addedDevToolsKeysCount} · Hooks (detached on close): ${fp.activeHooks.joinToString(", ")}", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
        if (state.capabilities.isNotEmpty()) {
            DtCard("Device & Engine Capabilities") {
                state.capabilities.forEach { cap ->
                    val col = when { cap.status.startsWith("Supported") -> DtGreen; cap.status.startsWith("Limited") -> DtAmber; else -> DtRed }
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(cap.name, color = DtText, fontSize = 10.sp, modifier = Modifier.weight(1f))
                        Text(cap.status, color = col, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun LighthousePanel(state: DevToolsUiState, manager: DevToolsManager) {
    val report = state.audit
    if (report == null) {
        DevToolsHeroCard(Icons.Outlined.Lightbulb, DtBlue, "Run Lighthouse", "to analyze your site.", "Run audit") { manager.runPageAudit() }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                LighthouseRing("Performance", report.perfScore)
                LighthouseRing("Accessibility", report.a11yScore)
                LighthouseRing("Best Practices", report.bestPracticesScore)
                LighthouseRing("SEO", report.seoScore)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { DtPill("Re-run Audit", DtBlue, true) { manager.runPageAudit() } }
            DtCard("Audit Findings (${report.issues.size})") {
                if (report.issues.isEmpty()) Text("All checks passed cleanly.", color = DtGreen, fontSize = 11.sp)
                report.issues.forEach { i ->
                    val col = when (i.severity) { "error" -> DtRed; "warn" -> DtAmber; else -> DtBlue }
                    Text("[${i.category}] ${i.message}", color = col, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun LighthouseRing(label: String, score: Int) {
    val col = when { score >= 90 -> DtGreen; score >= 50 -> DtAmber; else -> DtRed }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(4.dp)) {
                val stroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                drawArc(col.copy(alpha = 0.2f), -90f, 360f, false, style = stroke)
                drawArc(col, -90f, (score.coerceIn(0, 100) / 100f) * 360f, false, style = stroke)
            }
            Text("$score", color = col, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(3.dp))
        Text(label, color = DtSub, fontSize = 9.sp, maxLines = 1)
    }
}

@Composable
private fun RecorderPanel(state: DevToolsUiState, manager: DevToolsManager) {
    val clipboard = LocalClipboardManager.current
    if (!state.recorderActive && state.recordedSteps.isEmpty()) {
        DevToolsHeroCard(Icons.Outlined.Videocam, DtBlue, "Record a user flow", "Capture, replay and export flows.", "▶ Start recording") { manager.toggleRecorder() }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { manager.toggleRecorder() }, colors = ButtonDefaults.buttonColors(containerColor = if (state.recorderActive) DtRed else DtBlue), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(34.dp)) {
                    Icon(if (state.recorderActive) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, null, tint = Color.White, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (state.recorderActive) "Stop" else "Start recording", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                if (state.recordedSteps.isNotEmpty() && !state.recorderActive) {
                    DtPill("Replay (${state.recordedSteps.size})", DtGreen, true) { manager.replayRecordedSteps() }
                    DtPill("Export JSON", DtSub, false) {
                        val arr = JSONArray()
                        state.recordedSteps.forEach { s -> arr.put(JSONObject().put("action", s.action).put("selector", s.selector).put("value", s.value)) }
                        clipboard.setText(AnnotatedString(arr.toString(2)))
                    }
                }
            }
            if (state.lastReplaySummary.isNotBlank()) Text(state.lastReplaySummary, color = DtGreen, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            DtCard("Recorded Steps (${state.recordedSteps.size})") {
                if (state.recordedSteps.isEmpty()) Text("Interact with the page to capture clicks and inputs...", color = DtSub, fontSize = 11.sp)
                state.recordedSteps.forEachIndexed { idx, s ->
                    Text("${idx + 1}. ${s.action.uppercase()} ${s.selector} ${if (s.value.isNotBlank()) "= \"${s.value}\"" else ""}", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun PerformanceInsightsPanel(state: DevToolsUiState, manager: DevToolsManager) {
    if (!state.insightsRan) {
        DevToolsHeroCard(Icons.Outlined.TrendingUp, DtBlue, "Get actionable insights", "Analyze performance and get recommendations.", "▶ Analyze") { manager.runInsights() }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Performance Insights (${state.insights.size})", color = DtText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                DtPill("Re-analyze", DtBlue, true) { manager.runInsights() }
            }
            state.insights.forEach { ins ->
                val col = when (ins.severity) { "error" -> DtRed; "warn" -> DtAmber; "ok" -> DtGreen; else -> DtBlue }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(DtSurface).border(1.dp, col.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(9.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(ins.title, color = col, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(ins.metric, color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                    Text(ins.detail, color = DtSub, fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun IssuesPanel(state: DevToolsUiState, manager: DevToolsManager) {
    var expandedIdx by remember { mutableIntStateOf(-1) }

    Column(Modifier.fillMaxSize().background(DtCanvas)) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (state.issues.isEmpty()) {
                item { Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { Text("No issues detected on this page.", color = DtGreen, fontSize = 12.sp) } }
            } else {
                itemsIndexed(state.issues) { idx, issue ->
                    val badgeCol = when (issue.severity) { "error" -> DtRed; "warn" -> DtAmber; else -> DtBlue }
                    val badgeSym = when (issue.severity) { "error" -> "!"; "warn" -> "${issue.count}"; else -> "i" }
                    val expanded = expandedIdx == idx
                    Column(Modifier.fillMaxWidth().clickable { expandedIdx = if (expanded) -1 else idx }.padding(horizontal = 12.dp, vertical = 9.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(18.dp).clip(CircleShape).background(badgeCol)) {
                                Text(badgeSym, color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(issue.title, color = DtText, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(8.dp))
                            Text("${issue.count} issue${if (issue.count == 1) "" else "s"}", color = DtSub, fontSize = 10.sp)
                            Icon(if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight, null, tint = DtSub, modifier = Modifier.size(16.dp))
                        }
                        if (expanded) {
                            Spacer(Modifier.height(6.dp))
                            Text(issue.detail, color = DtSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 28.dp))
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(DtBorder))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().background(DtSurfaceAlt).clickable { manager.refreshIssues() }.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text("Refresh page issues", color = DtBlue, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Icon(Icons.Outlined.ChevronRight, null, tint = DtSub, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun GraphicsPanel(state: DevToolsUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp)) {
        DtCard("WebGL / WebGPU / WebAssembly") {
            Text("WebGL: ${if (state.graphics.webglAvailable) state.graphics.webglVersion else "Unavailable"}", color = DtBlue, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            if (state.graphics.webglAvailable) {
                Text("Vendor: ${state.graphics.webglVendor}", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Text("Renderer: ${state.graphics.webglRenderer}", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Text("MaxTex: ${state.graphics.maxTextureSize} · Extensions: ${state.graphics.extCount}", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Text("WebGPU: ${state.graphics.webgpuAvailable} · WebAssembly: ${state.graphics.wasmAvailable}", color = DtGreen, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
        DtCard("Live Canvases (${state.graphics.canvases.size})") {
            if (state.graphics.canvases.isEmpty()) Text("No <canvas> elements found.", color = DtSub, fontSize = 11.sp)
            state.graphics.canvases.forEach { c -> Text(c, color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
        }
    }
}

@Composable
private fun DevToolsHeroCard(icon: ImageVector, iconTint: Color, title: String, subtitle: String, buttonText: String, onAction: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.fillMaxSize().background(DtCanvas).padding(20.dp)) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(DtBlueSoft)) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(title, color = DtText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(subtitle, color = DtSub, fontSize = 12.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))
        Button(onClick = onAction, colors = ButtonDefaults.buttonColors(containerColor = DtBlue), shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
            Text(buttonText, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier.clip(RoundedCornerShape(6.dp)).background(DtSurface).border(1.dp, DtBorder, RoundedCornerShape(6.dp)).padding(vertical = 6.dp)) {
        Text(value, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Text(label, color = DtSub, fontSize = 9.sp)
    }
}

@Composable
private fun DtCard(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(DtSurface).border(1.dp, DtBorder, RoundedCornerShape(8.dp)).padding(9.dp)) {
        Text(title, color = DtBlue, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun DtPill(text: String, color: Color, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (selected) color.copy(alpha = 0.22f) else DtSurface).border(1.dp, if (selected) color else DtBorder, RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.5.dp)
    ) {
        Text(text = text, color = if (selected) color else DtSub, fontSize = 9.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun DtCompactInput(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier.height(24.dp).clip(RoundedCornerShape(5.dp)).background(DtSurface).border(1.dp, DtBorder, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp)
    ) {
        BasicTextField(
            value = value, onValueChange = onValueChange, singleLine = true,
            textStyle = TextStyle(color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
            cursorBrush = SolidColor(DtBlue), modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (value.isEmpty()) Text(placeholder, color = DtSub, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                inner()
            }
        )
    }
}

private fun formatCompactBytes(bytes: Long): String = when {
    bytes <= 0L -> "0 B"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format("%.1f kB", bytes / 1024.0)
    else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
}


// =========================================================================
// LEVEL 3 + LEVEL 4 DEBUGGER & NATIVE ENGINE DIAGNOSTICS PANEL
// =========================================================================
@Composable
private fun DebuggerPanel(state: DevToolsUiState, manager: DevToolsManager) {
    var subTab by rememberSaveable { mutableStateOf("Breakpoints") }
    var bpKind by rememberSaveable { mutableStateOf("fn") }
    var bpTarget by rememberSaveable { mutableStateOf("") }
    var bpCond by rememberSaveable { mutableStateOf("") }
    var watchInput by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.fillMaxWidth().background(DtChrome).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 3.dp)
        ) {
            listOf("Breakpoints", "Watches", "Native RDP", "Engine (L4)").forEach { t ->
                val sel = subTab == t
                DtPill(t, DtBlue, sel) {
                    subTab = t
                    if (t == "Engine (L4)") manager.refreshNativeDiagnostics()
                    else manager.refreshDebugger()
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DtBorder))

        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp)
        ) {
            when (subTab) {
                "Breakpoints" -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        listOf("fn" to "Function", "xhr" to "XHR/Fetch", "dom" to "DOM", "event" to "Event").forEach { (k, lbl) ->
                            DtPill(lbl, DtPurple, bpKind == k) { bpKind = k }
                        }
                        if (state.breakpoints.isNotEmpty()) DtPill("Clear All", DtRed, false) { manager.clearAllBreakpoints() }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        DtCompactInput(
                            value = bpTarget,
                            onValueChange = { bpTarget = it },
                            placeholder = when (bpKind) { "fn" -> "window.obj.fn"; "xhr" -> "/api/path"; "dom" -> "#app"; else -> "click" },
                            modifier = Modifier.weight(1f)
                        )
                        if (bpKind == "fn") {
                            DtCompactInput(value = bpCond, onValueChange = { bpCond = it }, placeholder = "cond (args[0]>0)", modifier = Modifier.weight(0.75f))
                        }
                        DtPill("Add", DtGreen, true) {
                            manager.addBreakpoint(bpKind, bpTarget, bpCond)
                            bpTarget = ""; bpCond = ""
                        }
                    }
                    DtCard("Active Breakpoints (${state.breakpoints.size})") {
                        if (state.breakpoints.isEmpty()) Text("Add a function, XHR/Fetch, DOM mutation, or event breakpoint above.", color = DtSub, fontSize = 10.sp)
                        state.breakpoints.forEach { bp ->
                            Text("[${bp.kind.uppercase()}] ${bp.target}${if (bp.cond.isNotBlank()) " if (${bp.cond})" else ""}", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                    DtCard("Breakpoint Hits & Call Stacks (${state.bpHits.size})") {
                        if (state.bpHits.isEmpty()) Text("No breakpoint hits recorded yet.", color = DtSub, fontSize = 10.sp)
                        state.bpHits.take(15).forEach { hit ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                Text("[${hit.kind.uppercase()}] ${hit.target} · ${hit.detail}", color = DtAmber, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                if (hit.stack.isNotBlank()) Text(hit.stack, color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
                            }
                        }
                    }
                }

                "Watches" -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        DtCompactInput(value = watchInput, onValueChange = { watchInput = it }, placeholder = "JS watch expression...", modifier = Modifier.weight(1f))
                        DtPill("Watch", DtBlue, true) { manager.addWatch(watchInput); watchInput = "" }
                        DtPill("Eval", DtGreen, false) { manager.refreshDebugger() }
                    }
                    DtCard("Watch Expressions (${state.watchResults.size})") {
                        state.watchResults.forEach { w ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                Text("${w.expr} = ", color = DtAttrName, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                Text(w.value, color = if (w.ok) DtText else DtRed, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                IconButton(onClick = { manager.removeWatch(w.expr) }, modifier = Modifier.size(20.dp)) {
                                    Icon(Icons.Outlined.Close, "Remove", tint = DtSub, modifier = Modifier.size(12.dp))
                                }
                            }
                        }
                    }
                }

                "Native RDP" -> {
                    val rdp = state.rdpStatus
                    DtCard("Native Engine Debugger (GeckoView Mozilla RDP)") {
                        Text(rdp.note, color = if (rdp.connected) DtGreen else DtAmber, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            DtPill(if (rdp.connected) "Reconnect RDP" else "Connect Gecko RDP", DtBlue, true) { manager.connectNativeRdp() }
                            if (rdp.connected) {
                                DtPill("Pause", DtAmber, rdp.paused) { manager.rdpPause() }
                                DtPill("Resume", DtGreen, !rdp.paused) { manager.rdpResume(null) }
                                DtPill("Step Over", DtPurple, false) { manager.rdpResume("next") }
                                DtPill("Step In", DtPurple, false) { manager.rdpResume("step") }
                                DtPill("Step Out", DtPurple, false) { manager.rdpResume("finish") }
                            }
                        }
                        if (rdp.frames.isNotEmpty()) {
                            Text("Call Stack (${rdp.frames.size}):", color = DtBlue, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            rdp.frames.take(10).forEachIndexed { i, f -> Text("#$i $f", color = DtText, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace) }
                        }
                        if (rdp.sources.isNotEmpty()) {
                            Text("SpiderMonkey Sources (${rdp.sources.size}):", color = DtSub, fontSize = 10.sp)
                            rdp.sources.take(8).forEach { src -> Text("• $src", color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }

                else -> {
                    val d = state.engineDiag
                    DtCard("Level 4 Native C++20 Process & Renderer Diagnostics") {
                        Text("PSS: ${d.pssKb / 1024} MB · Private Dirty: ${d.privateDirtyKb / 1024} MB · Shared: ${d.sharedCleanKb / 1024} MB · SwapPss: ${d.swapPssKb / 1024} MB", color = DtGreen, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        Text("VmRSS: ${d.vmRssKb / 1024} MB · Anon: ${d.anonKb / 1024} MB · Threads: ${d.threads} · FDs: ${d.fdCount}", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        Text("CPU Ticks (user/sys): ${d.utimeTicks}/${d.stimeTicks} · Page Faults (min/maj): ${d.minflt}/${d.majflt}", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                    DtCard("C++20 Flame Profile Hotspots (${state.flameNodes.size})") {
                        if (state.flameNodes.isEmpty()) Text("Open Performance panel or reload page to populate flame hotspots.", color = DtSub, fontSize = 10.sp)
                        state.flameNodes.take(8).forEach { fn ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 1.5.dp)) {
                                Text("${fn.pct}%", color = if (fn.pct >= 30) DtRed else DtAmber, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, modifier = Modifier.width(34.dp))
                                Text(fn.name, color = DtText, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text("${fn.selfMs}ms (${fn.hits}x)", color = DtBlue, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                    DtCard("Live Native Thread Groups (/proc/self/task)") {
                        d.threadGroups.take(12).forEach { (name, count) ->
                            Row(Modifier.fillMaxWidth()) {
                                Text(name, color = DtText, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                Text("×$count", color = DtBlue, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
            }
        }
    }
}
