package com.fable.browser.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fable.browser.engine.ConsoleRiskAssessment
import com.fable.browser.engine.DevToolsConsoleMode
import com.fable.browser.engine.DevToolsManager
import com.fable.browser.engine.DevToolsOpenMode
import com.fable.browser.engine.DevToolsPanelTab
import com.fable.browser.engine.DevToolsRiskLevel
import com.fable.browser.engine.DevToolsUiState
import kotlin.math.roundToInt

private val DtBg = Color(0xFF0D1117)
private val DtSurface = Color(0xFF161B22)
private val DtBorder = Color(0xFF30363D)
private val DtText = Color(0xFFE6EDF3)
private val DtSub = Color(0xFF8B949E)
private val DtBlue = Color(0xFF58A6FF)
private val DtGreen = Color(0xFF3FB950)
private val DtAmber = Color(0xFFD29922)
private val DtRed = Color(0xFFF85149)
private val DtPurple = Color(0xFFBC8CFF)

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

        when (state.openMode) {
            DevToolsOpenMode.BOTTOM_SPLIT -> {
                Surface(
                    color = DtBg,
                    shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                    shadowElevation = 16.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(state.dockHeightFraction.coerceIn(0.38f, 0.90f))
                        .border(1.dp, DtBorder, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                ) {
                    DevToolsMainContent(
                        state = state,
                        manager = manager,
                        onOpenMemoryEngine = onOpenMemoryEngine,
                        showResizeBtn = true,
                        showTargetBar = false
                    )
                }
            }

            DevToolsOpenMode.FULL_TAB -> {
                Surface(
                    color = DtBg,
                    modifier = Modifier.fillMaxSize()
                ) {
                    DevToolsMainContent(
                        state = state,
                        manager = manager,
                        onOpenMemoryEngine = onOpenMemoryEngine,
                        showResizeBtn = false,
                        showTargetBar = true
                    )
                }
            }

            DevToolsOpenMode.SIDE_SPLIT -> {
                Surface(
                    color = DtBg,
                    shape = RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp),
                    shadowElevation = 16.dp,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxWidth(0.54f)
                        .fillMaxHeight()
                        .border(1.dp, DtBorder, RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp))
                ) {
                    DevToolsMainContent(
                        state = state,
                        manager = manager,
                        onOpenMemoryEngine = onOpenMemoryEngine,
                        showResizeBtn = false,
                        showTargetBar = false
                    )
                }
            }

            DevToolsOpenMode.FLOATING_DOCK -> {
                var offX by remember(floatingPosX, maxWPx) { mutableFloatStateOf((floatingPosX * maxWPx).coerceIn(0f, maxWPx * 0.75f)) }
                var offY by remember(floatingPosY, maxHPx) { mutableFloatStateOf((floatingPosY * maxHPx).coerceIn(0f, maxHPx * 0.80f)) }

                if (state.floatingCollapsed) {
                    Surface(
                        color = DtSurface,
                        shape = RoundedCornerShape(24.dp),
                        shadowElevation = 12.dp,
                        modifier = Modifier
                            .offset { IntOffset(offX.roundToInt(), offY.roundToInt()) }
                            .border(1.5.dp, DtBlue, RoundedCornerShape(24.dp))
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragEnd = { onFloatingPosChanged((offX / maxWPx).coerceIn(0f, 0.85f), (offY / maxHPx).coerceIn(0f, 0.85f)) }
                                ) { change, drag ->
                                    change.consume()
                                    offX = (offX + drag.x).coerceIn(0f, maxWPx - 140f)
                                    offY = (offY + drag.y).coerceIn(0f, maxHPx - 80f)
                                }
                            }
                            .clickable { manager.toggleFloatingCollapsed() }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Outlined.Code, null, tint = DtBlue, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("DevTools", color = DtText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    val winW = (maxWidth * 0.90f).coerceAtMost(420.dp)
                    val winH = (maxHeight * 0.56f).coerceAtMost(480.dp)
                    Surface(
                        color = DtBg,
                        shape = RoundedCornerShape(14.dp),
                        shadowElevation = 18.dp,
                        modifier = Modifier
                            .offset { IntOffset(offX.roundToInt(), offY.roundToInt()) }
                            .size(winW, winH)
                            .border(1.5.dp, DtBlue.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                    ) {
                        DevToolsMainContent(
                            state = state,
                            manager = manager,
                            onOpenMemoryEngine = onOpenMemoryEngine,
                            showResizeBtn = false,
                            showTargetBar = false,
                            headerDragModifier = Modifier.pointerInput(Unit) {
                                detectDragGestures(
                                    onDragEnd = { onFloatingPosChanged((offX / maxWPx).coerceIn(0f, 0.85f), (offY / maxHPx).coerceIn(0f, 0.85f)) }
                                ) { change, drag ->
                                    change.consume()
                                    offX = (offX + drag.x).coerceIn(0f, maxWPx - 120f)
                                    offY = (offY + drag.y).coerceIn(0f, maxHPx - 120f)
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
private fun DevToolsMainContent(
    state: DevToolsUiState,
    manager: DevToolsManager,
    onOpenMemoryEngine: () -> Unit,
    showResizeBtn: Boolean,
    showTargetBar: Boolean,
    headerDragModifier: Modifier = Modifier
) {
    Column(Modifier.fillMaxSize()) {
        // 1. Header bar: Title, Engine Pill, Mode Selector, Refresh, Minimize/Resize, Close
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = headerDragModifier
                .fillMaxWidth()
                .background(DtSurface)
                .padding(horizontal = 8.dp, vertical = 5.dp)
        ) {
            Icon(Icons.Outlined.Code, null, tint = DtBlue, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text("DevTools", color = DtText, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(6.dp))
            DtChip(
                text = if (state.engineLabel.contains("Blink")) "Blink" else "Gecko",
                color = if (state.engineLabel.contains("Blink")) DtBlue else DtPurple,
                selected = true,
                onClick = {}
            )
            Spacer(Modifier.weight(1f))
            // Mode Switcher Chips (4 optional opening modes)
            Row(
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                DevToolsOpenMode.entries.forEach { m ->
                    DtChip(
                        text = m.shortLabel,
                        color = DtBlue,
                        selected = state.openMode == m,
                        onClick = { manager.setOpenMode(m) }
                    )
                }
            }
            if (showResizeBtn) {
                Spacer(Modifier.width(4.dp))
                DtChip(text = "↕", color = DtSub, selected = false, onClick = { manager.cycleDockHeight() })
            }
            if (state.openMode == DevToolsOpenMode.FLOATING_DOCK) {
                Spacer(Modifier.width(4.dp))
                DtChip(text = "–", color = DtSub, selected = false, onClick = { manager.toggleFloatingCollapsed() })
            }
            IconButton(onClick = { manager.refreshCurrentPanel() }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Outlined.Refresh, "Refresh", tint = DtSub, modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = { manager.close() }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Outlined.Close, "Close DevTools", tint = DtRed, modifier = Modifier.size(16.dp))
            }
        }

        // 2. Kiwi-Style Target Tab Switcher (in Dedicated Tab Mode)
        if (showTargetBar) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF11161D))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Text("Target:", color = DtSub, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                state.availableTabs.forEach { t ->
                    DtChip(
                        text = t.title.take(18),
                        color = if (t.isBlink) DtBlue else DtPurple,
                        selected = t.id == state.targetTabId,
                        onClick = { manager.selectTargetTab(t.id) }
                    )
                }
                DtChip(text = "Reload", color = DtGreen, selected = false, onClick = { manager.reloadTargetTab() })
                DtChip(text = "Back to Page", color = DtAmber, selected = false, onClick = { manager.setOpenMode(DevToolsOpenMode.BOTTOM_SPLIT) })
            }
        }

        // 3. Scrollable 11-Panel Strip
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .background(DtSurface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            DevToolsPanelTab.entries.forEach { panel ->
                DtChip(
                    text = panel.shortLabel,
                    color = DtBlue,
                    selected = state.activeTab == panel,
                    onClick = { manager.selectPanel(panel) }
                )
            }
        }

        // 4. Status strip
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0A0E14))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = state.statusLine,
                color = if (state.busy) DtAmber else DtSub,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = state.targetUrl.take(36),
                color = DtSub.copy(alpha = 0.7f),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // 5. Active Panel Body
        Box(Modifier.weight(1f).fillMaxWidth().padding(6.dp)) {
            when (state.activeTab) {
                DevToolsPanelTab.CONSOLE -> ConsolePanel(state, manager)
                DevToolsPanelTab.ELEMENTS -> ElementsPanel(state, manager)
                DevToolsPanelTab.NETWORK -> NetworkPanel(state, manager)
                DevToolsPanelTab.SOURCES -> SourcesPanel(state, manager)
                DevToolsPanelTab.APPLICATION -> ApplicationPanel(state, manager)
                DevToolsPanelTab.MEMORY -> MemoryPanel(state, manager, onOpenMemoryEngine)
                DevToolsPanelTab.PERFORMANCE -> PerformancePanel(state, manager)
                DevToolsPanelTab.GRAPHICS -> GraphicsPanel(state, manager)
                DevToolsPanelTab.SECURITY -> SecurityPanel(state, manager)
                DevToolsPanelTab.AUDIT -> AuditPanel(state, manager)
                DevToolsPanelTab.RECORDER -> RecorderPanel(state, manager)
            }
        }
    }
}

@Composable
private fun ConsolePanel(state: DevToolsUiState, manager: DevToolsManager) {
    var input by rememberSaveable { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        // Execution Mode selector + Level Filter + Clear
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        ) {
            DevToolsConsoleMode.entries.forEach { m ->
                val col = when (m) {
                    DevToolsConsoleMode.OBSERVE -> DtGreen
                    DevToolsConsoleMode.PREVIEW -> DtBlue
                    DevToolsConsoleMode.COMMIT -> DtAmber
                }
                DtChip(m.label, col, state.consoleMode == m) { manager.setConsoleMode(m) }
            }
            Spacer(Modifier.width(6.dp))
            listOf("all", "log", "warn", "error").forEach { lvl ->
                DtChip(lvl.uppercase(), DtSub, state.consoleLevelFilter == lvl) { manager.setConsoleLevelFilter(lvl) }
            }
            DtChip("Clear", DtRed, false) { manager.clearConsole() }
        }

        // Quick snippet chips
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        ) {
            listOf(
                "Title" to "document.title",
                "\$0" to "\$0",
                "URL" to "location.href",
                "Keys" to "Object.keys(window).slice(-12)",
                "Storage" to "Object.keys(localStorage)"
            ).forEach { (lbl, snippet) ->
                DtChip(lbl, DtPurple, false) { input = snippet }
            }
        }

        // Risk Warning / Approval / Shadow Preview Card
        state.pendingRisk?.let { risk ->
            ConsoleRiskCard(
                risk = risk,
                previewResult = state.lastPreviewResult,
                previewDiffs = state.previewDiffs,
                onCancel = { manager.dismissPendingRisk() },
                onPreview = { manager.previewPendingCommand() },
                onApproveRun = { manager.approveAndRunPendingCommand() }
            )
        }

        // Reversible Transactions (1-tap Rollback)
        val activeTx = state.transactions.filterNot { it.rolledBack }.take(2)
        if (activeTx.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                activeTx.forEach { tx ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF1B2430))
                            .border(1.dp, DtAmber.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("${tx.txId} · ${tx.diffs.size} change(s)", color = DtAmber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text(tx.code.take(56), color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        DtChip("Rollback", DtRed, true) { manager.rollbackTransaction(tx.txId) }
                    }
                }
            }
        }

        // Logs list
        val filtered = remember(state.consoleLogs, state.consoleLevelFilter) {
            if (state.consoleLevelFilter == "all") state.consoleLogs
            else state.consoleLogs.filter { it.level == state.consoleLevelFilter }
        }
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF090D12))
                .border(1.dp, DtBorder, RoundedCornerShape(8.dp))
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (filtered.isEmpty()) {
                item {
                    Text(
                        "Console ready (${state.consoleMode.label}). Mutating code always prompts with Shadow Preview & 1-Tap Rollback.",
                        color = DtSub,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            } else {
                items(filtered) { log ->
                    val col = when (log.level) {
                        "error" -> DtRed
                        "warn" -> DtAmber
                        "info" -> DtBlue
                        else -> DtText
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .border(0.5.dp, DtBorder.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                            .clickable { clipboard.setText(AnnotatedString(log.text)) }
                            .padding(4.dp)
                    ) {
                        Text(log.text, color = col, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        if (log.stack.isNotBlank()) {
                            Text(log.stack, color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
                        }
                    }
                }
            }
        }

        // Command input bar
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("JS expression or command...", color = DtSub, fontSize = 12.sp) },
                singleLine = false,
                maxLines = 3,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = DtText,
                    unfocusedTextColor = DtText,
                    focusedBorderColor = DtBlue,
                    unfocusedBorderColor = DtBorder,
                    focusedContainerColor = DtSurface,
                    unfocusedContainerColor = DtSurface
                ),
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    val cmd = input.trim()
                    if (cmd.isNotEmpty()) manager.submitConsoleCommand(cmd)
                },
                colors = ButtonDefaults.buttonColors(containerColor = DtBlue),
                modifier = Modifier.height(48.dp)
            ) {
                Text("Run", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ConsoleRiskCard(
    risk: ConsoleRiskAssessment,
    previewResult: String,
    previewDiffs: List<com.fable.browser.engine.DevToolsDiffRow>,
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
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1F1A14))
            .border(1.dp, badgeCol, RoundedCornerShape(8.dp))
            .padding(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DtChip("RISK: ${risk.level.label}", badgeCol, true) {}
            if (risk.rollbackSupported) DtChip("Rollback Ready", DtGreen, false) {}
        }
        Text("Operations: ${risk.operations.joinToString(", ")}", color = DtText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        if (risk.targets.isNotEmpty()) {
            Text("Targets: ${risk.targets.joinToString(", ")}", color = DtBlue, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
        Text(risk.observabilityNote, color = DtSub, fontSize = 10.sp)

        if (previewDiffs.isNotEmpty() || previewResult.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF0E1B14))
                    .border(1.dp, DtGreen.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                    .padding(6.dp)
            ) {
                Text("Shadow Preview (real page untouched):", color = DtGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                if (previewResult.isNotBlank()) {
                    Text("Result: $previewResult", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
                previewDiffs.take(6).forEach { d ->
                    Text("[${d.kind}] ${d.target}: ${d.before} -> ${d.after}", color = DtBlue, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.height(34.dp)) {
                Text("Cancel", color = DtSub, fontSize = 11.sp)
            }
            OutlinedButton(onClick = onPreview, modifier = Modifier.height(34.dp)) {
                Text("Shadow Preview", color = DtBlue, fontSize = 11.sp)
            }
            Button(
                onClick = onApproveRun,
                colors = ButtonDefaults.buttonColors(containerColor = badgeCol),
                modifier = Modifier.height(34.dp)
            ) {
                Text("Approve & Run", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun ElementsPanel(state: DevToolsUiState, manager: DevToolsManager) {
    var query by rememberSaveable { mutableStateOf(state.domQuery) }
    var editAttrKey by rememberSaveable { mutableStateOf("") }
    var editAttrVal by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("CSS selector, #id, or text...", color = DtSub, fontSize = 11.sp) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = DtText, unfocusedTextColor = DtText, focusedBorderColor = DtBlue, unfocusedBorderColor = DtBorder),
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                modifier = Modifier.weight(1f)
            )
            DtChip("Find", DtBlue, true) { manager.refreshDomTree(query) }
            DtChip(if (state.pickerActive) "Picking..." else "Pick", if (state.pickerActive) DtGreen else DtPurple, state.pickerActive) {
                manager.toggleElementPicker()
            }
        }

        // Selected node inspector ($0)
        state.selectedNode?.let { node ->
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(DtSurface)
                    .border(1.dp, DtBlue.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .padding(8.dp)
            ) {
                Text("\$0 = ${node.path} (${node.boxW}×${node.boxH}px)", color = DtBlue, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Text("Box M:${node.margin} · B:${node.border} · P:${node.padding} | A11y: ${node.a11yRole} \"${node.a11yName.take(28)}\"", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                if (node.styles.isNotEmpty()) {
                    Text(
                        node.styles.take(6).joinToString(" · ") { "${it.first}:${it.second}" },
                        color = DtGreen,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = editAttrKey,
                        onValueChange = { editAttrKey = it },
                        placeholder = { Text("attr/text", color = DtSub, fontSize = 10.sp) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                        modifier = Modifier.weight(0.9f)
                    )
                    OutlinedTextField(
                        value = editAttrVal,
                        onValueChange = { editAttrVal = it },
                        placeholder = { Text("new value", color = DtSub, fontSize = 10.sp) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                        modifier = Modifier.weight(1.1f)
                    )
                    DtChip("Set", DtAmber, true) {
                        val k = editAttrKey.trim()
                        if (k.equals("text", ignoreCase = true) || k.isEmpty()) {
                            manager.editDomNode(node.nodeId, "text", "", editAttrVal)
                        } else {
                            manager.editDomNode(node.nodeId, "attr", k, editAttrVal)
                        }
                    }
                }
            }
        }

        // DOM Tree list
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(state.domNodes) { n ->
                val isSel = state.selectedNode?.nodeId == n.nodeId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (isSel) DtBlue.copy(alpha = 0.2f) else Color.Transparent)
                        .clickable { manager.inspectDomNode(n.nodeId) }
                        .padding(start = (n.depth * 10 + 4).dp, end = 4.dp, top = 3.dp, bottom = 3.dp)
                ) {
                    val lbl = buildString {
                        append("<").append(n.tag)
                        if (n.id.isNotBlank()) append("#").append(n.id)
                        if (n.cls.isNotBlank()) append(".").append(n.cls.take(24))
                        append(">")
                        if (n.text.isNotBlank()) append(" ").append(n.text.take(36))
                    }
                    Text(lbl, color = if (isSel) DtBlue else DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun NetworkPanel(state: DevToolsUiState, manager: DevToolsManager) {
    var blockInput by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            listOf("all", "fetch", "xhr", "script", "img", "blocked").forEach { f ->
                DtChip(f.uppercase(), DtBlue, state.networkFilter == f) { manager.setNetworkFilter(f) }
            }
            DtChip("Clear", DtRed, false) { manager.clearNetworkLog() }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = blockInput,
                onValueChange = { blockInput = it },
                placeholder = { Text("Block URL substring (e.g. analytics)...", color = DtSub, fontSize = 11.sp) },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                modifier = Modifier.weight(1f)
            )
            DtChip("Block", DtRed, true) {
                manager.addNetworkBlockPattern(blockInput)
                blockInput = ""
            }
            if (state.blockedPatterns.isNotEmpty()) {
                DtChip("Unblock All", DtAmber, false) { manager.clearNetworkBlocks() }
            }
        }
        val filtered = remember(state.networkItems, state.networkFilter) {
            when (state.networkFilter) {
                "all" -> state.networkItems
                "blocked" -> state.networkItems.filter { it.blocked }
                else -> state.networkItems.filter { it.kind.equals(state.networkFilter, ignoreCase = true) }
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(filtered) { item ->
                val stCol = when {
                    item.blocked -> DtRed
                    item.status in 200..299 -> DtGreen
                    item.status >= 400 || item.status == 0 -> DtRed
                    else -> DtAmber
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(DtSurface)
                        .border(0.5.dp, DtBorder, RoundedCornerShape(6.dp))
                        .padding(6.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.method, color = DtBlue, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Text(if (item.blocked) "BLOCKED" else "${item.status}", color = stCol, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Text("${item.durationMs}ms · ${item.size}B · ${item.kind}", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                    Text(item.url, color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (item.preview.isNotBlank()) {
                        Text(item.preview.take(140), color = DtSub, fontSize = 9.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
                    }
                }
            }
        }
    }
}

@Composable
private fun SourcesPanel(state: DevToolsUiState, manager: DevToolsManager) {
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        state.selectedSource?.let { src ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF090D12))
                    .border(1.dp, DtBlue, RoundedCornerShape(8.dp))
                    .padding(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${src.kind} · ${src.url}", color = DtBlue, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DtChip("Copy", DtGreen, false) { clipboard.setText(AnnotatedString(src.preview.ifBlank { src.url })) }
                    Spacer(Modifier.width(4.dp))
                    DtChip("Close", DtSub, false) { manager.selectSource(null) }
                }
                Text(
                    src.preview.ifBlank { "(External resource URL: ${src.url})" },
                    color = DtText,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(state.sources) { s ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(DtSurface)
                        .clickable { manager.selectSource(s) }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    DtChip(s.kind, if (s.kind.contains("css")) DtPurple else DtAmber, false) {}
                    Spacer(Modifier.width(6.dp))
                    Text(s.url, color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text("${s.size}B", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun ApplicationPanel(state: DevToolsUiState, manager: DevToolsManager) {
    var storeChoice by rememberSaveable { mutableStateOf("localStorage") }
    var newKey by rememberSaveable { mutableStateOf("") }
    var newVal by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DtChip("localStorage (${state.localStorage.size})", DtBlue, storeChoice == "localStorage") { storeChoice = "localStorage" }
            DtChip("sessionStorage (${state.sessionStorage.size})", DtPurple, storeChoice == "sessionStorage") { storeChoice = "sessionStorage" }
            DtChip("Cookies (${state.cookies.size})", DtAmber, storeChoice == "cookies") { storeChoice = "cookies" }
        }
        if (storeChoice != "cookies") {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = newKey, onValueChange = { newKey = it }, placeholder = { Text("key", color = DtSub, fontSize = 10.sp) }, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace), modifier = Modifier.weight(0.9f))
                OutlinedTextField(value = newVal, onValueChange = { newVal = it }, placeholder = { Text("value", color = DtSub, fontSize = 10.sp) }, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace), modifier = Modifier.weight(1.1f))
                DtChip("Save", DtGreen, true) {
                    if (newKey.isNotBlank()) {
                        manager.editStorage(storeChoice, newKey.trim(), newVal, deleteKey = false)
                        newKey = ""; newVal = ""
                    }
                }
            }
        }
        val rows = when (storeChoice) {
            "sessionStorage" -> state.sessionStorage
            "cookies" -> state.cookies
            else -> state.localStorage
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(rows) { (k, v) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(DtSurface).padding(6.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(k, color = DtBlue, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Text(v, color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (storeChoice != "cookies") {
                        DtChip("Del", DtRed, false) { manager.editStorage(storeChoice, k, "", deleteKey = true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryPanel(state: DevToolsUiState, manager: DevToolsManager, onOpenMemoryEngine: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { manager.takeHeapSnapshot() },
                colors = ButtonDefaults.buttonColors(containerColor = DtBlue),
                modifier = Modifier.height(34.dp)
            ) {
                Text("Take Heap Snapshot (C++20)", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
            DtChip("Clear", DtRed, false) { manager.clearHeapSnapshots() }
            DtChip("Open CE", DtPurple, true) { onOpenMemoryEngine() }
        }

        // Native C++20 Process Telemetry
        DtInfoCard("Native Process Memory (C++20 ${if (state.processMem.nativeCoreActive) "ACTIVE" else "JVM"})") {
            Text(
                "VmRSS: ${state.processMem.vmRssKb / 1024} MB · VmData: ${state.processMem.vmDataKb / 1024} MB · Threads: ${state.processMem.threads} · FDs: ${state.processMem.fdCount}",
                color = DtGreen,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        // Snapshot Diff (Leak Detection)
        state.heapDiff?.let { diff ->
            DtInfoCard("Heap Diff (${diff.baseId} -> ${diff.targetId})") {
                Text(
                    "ΔObjects: ${if (diff.deltaObjects >= 0) "+" else ""}${diff.deltaObjects} · ΔBytes: ${diff.deltaBytes / 1024} KB · ΔDetached DOM: ${diff.deltaDetachedDom}",
                    color = if (diff.deltaObjects > 0 || diff.deltaDetachedDom > 0) DtAmber else DtGreen,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                diff.deltas.take(8).forEach { row ->
                    Text(
                        "${row.name}: Δcount=${if (row.deltaCount >= 0) "+" else ""}${row.deltaCount}, Δbytes=${row.deltaBytes}B (total ${row.count})",
                        color = if (row.deltaBytes > 0) DtRed else DtGreen,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // Latest Snapshot Summary
        state.heapSnapshots.lastOrNull()?.let { snap ->
            DtInfoCard("${snap.label} (${snap.totalObjects} objs · ${snap.totalBytes / 1024} KB est.)") {
                Text(
                    "DOM: ${snap.domNodes} · Detached DOM: ${snap.detachedDom} · ArrayBuf: ${snap.abBytes / 1024} KB · WASM: ${snap.wasmBytes / 1024} KB",
                    color = if (snap.detachedDom > 0) DtAmber else DtText,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
                snap.topCtors.take(10).forEach { c ->
                    Text("${c.name}: ${c.count} objs (${c.bytes / 1024} KB)", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun PerformancePanel(state: DevToolsUiState, manager: DevToolsManager) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                onClick = { manager.togglePerfRecording() },
                colors = ButtonDefaults.buttonColors(containerColor = if (state.perf.recording) DtRed else DtGreen),
                modifier = Modifier.height(34.dp)
            ) {
                Text(if (state.perf.recording) "Stop Recording" else "Record FPS & Frames", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
            DtChip("Refresh", DtBlue, false) { manager.refreshPerf() }
        }
        DtInfoCard("Core Web Vitals & Navigation Timing") {
            Text(
                "TTFB: ${state.perf.ttfbMs} ms · FCP: ${state.perf.fcpMs} ms · DCL: ${state.perf.dclMs} ms · Load: ${state.perf.loadMs} ms",
                color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace
            )
            Text(
                "CLS: ${state.perf.cls} · Long Tasks (>50ms): ${state.perf.longTaskCount}",
                color = if (state.perf.longTaskCount > 2 || state.perf.cls > 0.1) DtAmber else DtGreen,
                fontSize = 11.sp, fontFamily = FontFamily.Monospace
            )
        }
        DtInfoCard("Recorded Frame Timeline (${state.perf.frameSamples} samples)") {
            Text(
                "FPS: ${state.perf.fps} · Avg Frame: ${state.perf.avgFrameMs} ms · p95 Frame: ${state.perf.p95FrameMs} ms",
                color = DtBlue, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun GraphicsPanel(state: DevToolsUiState, manager: DevToolsManager) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DtInfoCard("WebGL / WebGPU / WASM Capabilities") {
            Text("WebGL: ${if (state.graphics.webglAvailable) state.graphics.webglVersion else "Unavailable"}", color = DtBlue, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            if (state.graphics.webglAvailable) {
                Text("Vendor: ${state.graphics.webglVendor}", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Text("Renderer: ${state.graphics.webglRenderer}", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Text("MaxTex: ${state.graphics.maxTextureSize} · Extensions: ${state.graphics.extCount}", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Text("WebGPU API: ${state.graphics.webgpuAvailable} · WebAssembly: ${state.graphics.wasmAvailable}", color = DtGreen, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
        DtInfoCard("Live Canvases (${state.graphics.canvases.size})") {
            if (state.graphics.canvases.isEmpty()) Text("No <canvas> elements found.", color = DtSub, fontSize = 10.sp)
            state.graphics.canvases.forEach { c -> Text(c, color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
        }
    }
}

@Composable
private fun SecurityPanel(state: DevToolsUiState, manager: DevToolsManager) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val fp = state.security.footprint
        DtInfoCard("DevTools Zero-Footprint Self-Audit") {
            Text(
                if (fp.clean) "PASS · 0 leaked window globals · native signatures intact" else "WARNING · Footprint check flagged issues",
                color = if (fp.clean) DtGreen else DtRed,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Text(
                "Leaked globals: ${fp.leakedGlobalsCount} · Added keys: ${fp.addedDevToolsKeysCount} · Observe mutations: ${fp.observeMutations}",
                color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace
            )
            Text("Active hooks (detached on close): ${fp.activeHooks.joinToString(", ")}", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
        DtInfoCard("Page Security & Isolation") {
            Text("Origin: ${state.security.origin} (${state.security.protocol})", color = DtText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            Text("SecureContext: ${state.security.isSecureContext} · CrossOriginIsolated: ${state.security.crossOriginIsolated}", color = DtBlue, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            Text("Mixed content: ${state.security.mixedContentCount} · Iframes: ${state.security.iframeCount} (${state.security.crossOriginIframeCount} cross-origin)", color = DtSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun AuditPanel(state: DevToolsUiState, manager: DevToolsManager) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(
            onClick = { manager.runPageAudit() },
            colors = ButtonDefaults.buttonColors(containerColor = DtBlue),
            modifier = Modifier.height(34.dp)
        ) {
            Text("Run Mobile Page Audit", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        }
        state.audit?.let { rep ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                ScoreBadge("Perf", rep.perfScore, Modifier.weight(1f))
                ScoreBadge("A11y", rep.a11yScore, Modifier.weight(1f))
                ScoreBadge("Best", rep.bestPracticesScore, Modifier.weight(1f))
                ScoreBadge("SEO", rep.seoScore, Modifier.weight(1f))
            }
            DtInfoCard("Findings (${rep.issues.size})") {
                if (rep.issues.isEmpty()) Text("No major issues detected.", color = DtGreen, fontSize = 11.sp)
                rep.issues.forEach { i ->
                    val col = when (i.severity) { "error" -> DtRed; "warn" -> DtAmber; else -> DtBlue }
                    Text("[${i.category}] ${i.message}", color = col, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun RecorderPanel(state: DevToolsUiState, manager: DevToolsManager) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                onClick = { manager.toggleRecorder() },
                colors = ButtonDefaults.buttonColors(containerColor = if (state.recorderActive) DtRed else DtGreen),
                modifier = Modifier.height(34.dp)
            ) {
                Text(if (state.recorderActive) "Stop Recording" else "Record User Flow", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
            if (state.recordedSteps.isNotEmpty() && !state.recorderActive) {
                Button(
                    onClick = { manager.replayRecordedSteps() },
                    colors = ButtonDefaults.buttonColors(containerColor = DtBlue),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text("Replay (${state.recordedSteps.size})", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
        }
        if (state.lastReplaySummary.isNotBlank()) {
            Text(state.lastReplaySummary, color = DtGreen, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
        DtInfoCard("Recorded Steps (${state.recordedSteps.size})") {
            if (state.recordedSteps.isEmpty()) Text("Tap Record, then interact with the webpage.", color = DtSub, fontSize = 10.sp)
            state.recordedSteps.forEachIndexed { idx, s ->
                Text("${idx + 1}. ${s.action.uppercase()} ${s.selector} ${if (s.value.isNotBlank()) "= \"${s.value}\"" else ""}", color = DtText, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun ScoreBadge(label: String, score: Int, modifier: Modifier = Modifier) {
    val col = when { score >= 90 -> DtGreen; score >= 60 -> DtAmber; else -> DtRed }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(DtSurface)
            .border(1.dp, col, RoundedCornerShape(8.dp))
            .padding(vertical = 8.dp)
    ) {
        Text("$score", color = col, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Text(label, color = DtSub, fontSize = 10.sp)
    }
}

@Composable
private fun DtInfoCard(title: String, content: @Composable () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(DtSurface)
            .border(1.dp, DtBorder, RoundedCornerShape(8.dp))
            .padding(8.dp)
    ) {
        Text(title, color = DtBlue, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun DtChip(text: String, color: Color, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) color.copy(alpha = 0.22f) else DtSurface)
            .border(1.dp, if (selected) color else DtBorder, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            color = if (selected) color else DtSub,
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}
