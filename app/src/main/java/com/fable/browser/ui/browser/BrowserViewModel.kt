package com.fable.browser.ui.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fable.browser.data.model.SearchEngine
import com.fable.browser.data.prefs.Settings
import com.fable.browser.data.prefs.SettingsStore
import com.fable.browser.data.repo.BookmarkRepository
import com.fable.browser.data.repo.HistoryRepository
import com.fable.browser.engine.BrowserTab
import com.fable.browser.engine.ContentMenuAction
import com.fable.browser.engine.Downloader
import com.fable.browser.engine.EngineManager
import com.fable.browser.engine.FingerprintShield
import com.fable.browser.engine.PromptBridge
import com.fable.browser.engine.TabManager
import com.fable.browser.util.ActivityBridge
import com.fable.browser.util.BiometricGate
import com.fable.browser.util.UrlUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.fable.browser.data.model.TopSite
import javax.inject.Inject

data class Suggestion(val title: String, val url: String, val isBookmark: Boolean)

@HiltViewModel
class BrowserViewModel @Inject constructor(
    private val tabManager: TabManager,
    private val settingsStore: SettingsStore,
    private val bookmarkRepository: BookmarkRepository,
    private val historyRepository: HistoryRepository,
    private val promptBridge: PromptBridge,
    private val downloader: Downloader,
    private val engineManager: EngineManager,
    private val activityBridge: ActivityBridge,
    private val biometricGate: BiometricGate,
    val memoryEngineManager: com.fable.browser.engine.MemoryEngineManager,
    val devToolsManager: com.fable.browser.engine.DevToolsManager
) : ViewModel() {
    val memoryEngineState = memoryEngineManager.state
    val devToolsState = devToolsManager.state
    val tabs: StateFlow<List<BrowserTab>> = tabManager.tabs
    val activeTabId: StateFlow<String?> = tabManager.activeTabId
    val isIncognito: StateFlow<Boolean> = tabManager.isIncognitoMode
    val topSites: StateFlow<List<TopSite>> = historyRepository.topSites()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val toolbarVisible: StateFlow<Boolean> = tabManager.toolbarVisible
    val incognitoLocked: StateFlow<Boolean> = tabManager.incognitoLocked
    val contextMenu = tabManager.contextMenu
    val prompt = promptBridge.current
    val activeDownloads: StateFlow<Int> = downloader.activeCount
    val captureState: StateFlow<com.fable.browser.engine.CaptureUiState> = tabManager.captureState
    val perfSnapshot: StateFlow<com.fable.browser.engine.PerfSnapshot> = com.fable.browser.engine.PerformanceTelemetry.snapshot

    val settings: StateFlow<Settings> = settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, Settings())

    private val _omniboxText = MutableStateFlow("")
    val omniboxText: StateFlow<String> = _omniboxText.asStateFlow()

    var omniboxValue by androidx.compose.runtime.mutableStateOf("")
        private set

    private fun setOmnibox(value: String) {
        omniboxValue = value
        _omniboxText.value = value
    }

    private val _omniboxFocused = MutableStateFlow(false)
    val omniboxFocused: StateFlow<Boolean> = _omniboxFocused.asStateFlow()

    private val _suggestions = MutableStateFlow<List<Suggestion>>(emptyList())
    val suggestions: StateFlow<List<Suggestion>> = _suggestions.asStateFlow()

    private val _findQuery = MutableStateFlow<String?>(null)
    val findQuery: StateFlow<String?> = _findQuery.asStateFlow()

    private val _showDisclosure = MutableStateFlow(false)
    val showDisclosure: StateFlow<Boolean> = _showDisclosure.asStateFlow()

    val activeTab: BrowserTab? get() = tabManager.tab(activeTabId.value)

    init {
        viewModelScope.launch {
            @OptIn(FlowPreview::class)
            _omniboxText.debounce(120).collect { query -> refreshSuggestions(query) }
        }
        viewModelScope.launch {
            @OptIn(FlowPreview::class)
            _omniboxText.debounce(400).collect { query ->
                val s = settings.value
                val q = query.trim()
                if (s.preconnectTyped && !isIncognito.value && _omniboxFocused.value &&
                    q.length > 3 && UrlUtils.isLikelyUrl(q)
                ) {
                    engineManager.speculativeConnect(UrlUtils.toUrlOrSearch(q, s.searchEngine))
                }
            }
        }
    }

    fun onOmniboxChange(value: String) = setOmnibox(value)

    fun onOmniboxFocus(focused: Boolean) {
        _omniboxFocused.value = focused
        if (!focused) _suggestions.value = emptyList()
        if (focused) preconnectSearch()
    }

    private fun preconnectSearch() {
        val s = settings.value
        if (!s.preconnectSearch || isIncognito.value) return
        val home = s.searchEngine.queryUrl.substringBefore("?").substringBeforeLast("/") + "/"
        engineManager.speculativeConnect(home)
    }

    fun startEditing() {
        setOmnibox(activeTab?.url?.value?.takeIf { it != "about:blank" }.orEmpty())
        _omniboxFocused.value = true
        preconnectSearch()
    }

    private suspend fun refreshSuggestions(query: String) {
        val trimmed = query.trim()
        if (trimmed.length < 2 || isIncognito.value || !_omniboxFocused.value) {
            _suggestions.value = emptyList()
            return
        }
        val bookmarks = bookmarkRepository.searchOnce(trimmed, 4)
            .map { Suggestion(it.title, it.url, isBookmark = true) }
        val history = historyRepository.searchOnce(trimmed, 6)
            .map { Suggestion(it.title, it.url, isBookmark = false) }
        _suggestions.value = (bookmarks + history).distinctBy { it.url }.take(8)
    }

    fun submit(input: String = _omniboxText.value) {
        if (input.isBlank()) return
        tabManager.loadInActive(input)
        _omniboxFocused.value = false
        _suggestions.value = emptyList()
    }

    fun searchEngine(): SearchEngine = settings.value.searchEngine

    fun willNavigate(input: String): Boolean = UrlUtils.isLikelyUrl(input)

    fun reload() = tabManager.reload()
    fun stop() = tabManager.stop()
    fun goBack(): Boolean = tabManager.goBack()
    fun exitFullScreen() = tabManager.exitFullScreen()
    val manualFullScreen: StateFlow<Boolean> = tabManager.manualFullScreen
    fun enterFullScreen() {
        tabManager.enterFullScreen()
        toast("Full screen. Swipe from the edge and go back to exit.")
    }
    fun toggleKeepLoaded() = tabManager.toggleKeepLoaded()
    fun goForward() { tabManager.goForward() }
    fun load(url: String) = tabManager.loadInActive(url)

    fun proceedOverHttp(url: String) {
        val tab = activeTab ?: return
        tabManager.proceedOverHttp(tab, url)
    }

    fun toggleDesktopMode() = tabManager.toggleDesktopMode()
    fun toggleHybridBlinkMode() {
        tabManager.toggleHybridBlinkMode()
        val active = activeTab?.isHybridBlink?.value == true
        toast(if (active) "Gecko + Blink Combined Mode (Beta) active" else "Switched back to GeckoView")
    }
    fun toggleReaderMode() = tabManager.toggleReaderMode()

    fun openTab(url: String? = null, incognito: Boolean = isIncognito.value) {
        maybeShowDisclosure(incognito)
        tabManager.openTab(url, incognito)
    }

    fun selectTab(id: String) = tabManager.selectTab(id)

    fun openSuperTab(url: String? = null) {
        maybeShowDisclosure(true)
        val tab = tabManager.openSuperTab(url)
        if (tab.isSuper) toast("Super incognito: new fake device for this session")
    }
    fun closeTab(id: String) = tabManager.closeTabWithUndo(id)

    val recentlyClosed: StateFlow<TabManager.ClosedTab?> = tabManager.recentlyClosed

    fun undoClose() = tabManager.undoClose()

    fun dismissUndo() = tabManager.dismissUndo()
    fun setPinned(id: String, pinned: Boolean) = tabManager.setPinned(id, pinned)
    fun closeAll(incognito: Boolean) = tabManager.closeAllTabs(incognito)

    fun setIncognitoMode(enabled: Boolean) {
        maybeShowDisclosure(enabled)
        tabManager.setIncognitoMode(enabled)
    }

    fun setThumbnail(tabId: String, bitmap: android.graphics.Bitmap?) =
        tabManager.setThumbnail(tabId, bitmap)

    private fun maybeShowDisclosure(incognito: Boolean) {
        if (!incognito) return
        if (!settings.value.incognitoDisclosureShown) _showDisclosure.value = true
    }

    fun acknowledgeDisclosure() {
        _showDisclosure.value = false
        viewModelScope.launch { settingsStore.setIncognitoDisclosureShown(true) }
    }

    fun panicWipe() {
        tabManager.wipeIncognito()
        engineManager.clearAllBrowsingData()
        activityBridge.toast("Incognito wiped")
    }

    fun unlockIncognito(onFailure: () -> Unit = {}) {
        biometricGate.authenticate(
            onSuccess = { tabManager.unlockIncognito() },
            onFailure = onFailure
        )
    }

    fun openFingerprintTest() =
        tabManager.openTab(FingerprintShield.FINGERPRINT_TEST_URL, incognito = true)

    fun openFind() { _findQuery.value = "" }

    fun onFindQuery(value: String) {
        _findQuery.value = value
        tabManager.findInPage(value, forward = true)
    }

    fun findNext(forward: Boolean) {
        _findQuery.value?.let { tabManager.findInPage(it, forward) }
    }

    fun closeFind() {
        _findQuery.value = null
        tabManager.clearFind()
    }

    fun toggleBookmark() {
        val tab = activeTab ?: return
        val url = tab.url.value
        if (!url.startsWith("http")) return
        viewModelScope.launch { bookmarkRepository.toggle(tab.title.value, url) }
    }

    fun isBookmarked(url: String) = bookmarkRepository.isBookmarked(url)

    fun sharePage() {
        val tab = activeTab ?: return
        activityBridge.sharePage(tab.title.value, tab.url.value)
    }

    fun addToHomeScreen() {
        val tab = activeTab ?: return
        activityBridge.addToHomeScreen(tab.title.value, tab.url.value, tab.thumbnail.value)
    }

    fun savePageCode() {
        if (!tabManager.savePageCode("all", continuous = false)) activityBridge.toast("This page cannot be saved")
    }

    fun saveMemorySnapshot() {
        if (!tabManager.savePageCode("memory", continuous = settings.value.archiveContinuousCapture)) {
            activityBridge.toast("This page cannot be saved")
        }
    }

    fun pauseCapture() = tabManager.pauseCapture()
    fun resumeCapture() = tabManager.resumeCapture()
    fun stopAndSaveCapture() = tabManager.stopAndSaveCapture()
    fun cancelCapture() = tabManager.cancelCapture()

    private val _timeScalePaused = MutableStateFlow(false)
    val timeScalePaused: StateFlow<Boolean> = _timeScalePaused.asStateFlow()
    private val _timeScaleSmooth = MutableStateFlow(false)
    val timeScaleSmooth: StateFlow<Boolean> = _timeScaleSmooth.asStateFlow()
    private val _timeScaleFrameThrottle = MutableStateFlow(false)
    val timeScaleFrameThrottle: StateFlow<Boolean> = _timeScaleFrameThrottle.asStateFlow()

    fun setTimeScaleEnabled(enabled: Boolean) {
        if (!enabled) _timeScalePaused.value = false
        val cur = settings.value
        tabManager.applyTimeScaleLive(
            enabled = enabled,
            tenths = cur.timeScaleMultiplierTenths,
            css = cur.timeScaleCssAnimations,
            media = cur.timeScaleMedia,
            workers = cur.timeScaleWorkers,
            paused = enabled && _timeScalePaused.value,
            smooth = enabled && _timeScaleSmooth.value,
            frameThrottle = enabled && _timeScaleFrameThrottle.value
        )
        viewModelScope.launch {
            settingsStore.setTimeScaleEnabled(enabled)
        }
        toast(if (enabled) "Website speed control ON (${com.fable.browser.engine.WebsiteSpeedEngine.formatTenths(cur.timeScaleMultiplierTenths)})" else "Website speed control OFF")
    }

    fun previewTimeScaleLive(tenths: Int) {
        val clamped = com.fable.browser.engine.WebsiteSpeedEngine.clampTenths(tenths)
        val cur = settings.value
        tabManager.applyTimeScaleLive(
            enabled = true,
            tenths = clamped,
            css = cur.timeScaleCssAnimations,
            media = cur.timeScaleMedia,
            workers = cur.timeScaleWorkers,
            paused = _timeScalePaused.value,
            smooth = _timeScaleSmooth.value,
            frameThrottle = _timeScaleFrameThrottle.value
        )
    }

    fun setTimeScaleTenths(tenths: Int) {
        val clamped = com.fable.browser.engine.WebsiteSpeedEngine.clampTenths(tenths)
        val cur = settings.value
        tabManager.applyTimeScaleLive(
            enabled = true,
            tenths = clamped,
            css = cur.timeScaleCssAnimations,
            media = cur.timeScaleMedia,
            workers = cur.timeScaleWorkers,
            paused = _timeScalePaused.value,
            smooth = _timeScaleSmooth.value,
            frameThrottle = _timeScaleFrameThrottle.value
        )
        viewModelScope.launch {
            settingsStore.setTimeScaleMultiplierTenths(clamped)
            if (!cur.timeScaleEnabled) settingsStore.setTimeScaleEnabled(true)
        }
    }

    fun toggleTimeScalePaused() {
        val nextPaused = !_timeScalePaused.value
        _timeScalePaused.value = nextPaused
        val cur = settings.value
        tabManager.applyTimeScaleLive(
            enabled = true,
            tenths = cur.timeScaleMultiplierTenths,
            css = cur.timeScaleCssAnimations,
            media = cur.timeScaleMedia,
            workers = cur.timeScaleWorkers,
            paused = nextPaused,
            smooth = _timeScaleSmooth.value,
            frameThrottle = _timeScaleFrameThrottle.value
        )
    }

    fun stepTimeScaleFrame(stepMs: Double = 16.667) {
        _timeScalePaused.value = true
        val cur = settings.value
        tabManager.applyTimeScaleLive(
            enabled = true,
            tenths = cur.timeScaleMultiplierTenths,
            css = cur.timeScaleCssAnimations,
            media = cur.timeScaleMedia,
            workers = cur.timeScaleWorkers,
            paused = true,
            stepMs = stepMs,
            smooth = _timeScaleSmooth.value,
            frameThrottle = _timeScaleFrameThrottle.value
        )
    }

    fun toggleTimeScaleSmooth() {
        val nextSmooth = !_timeScaleSmooth.value
        _timeScaleSmooth.value = nextSmooth
        val cur = settings.value
        tabManager.applyTimeScaleLive(
            enabled = cur.timeScaleEnabled,
            tenths = cur.timeScaleMultiplierTenths,
            css = cur.timeScaleCssAnimations,
            media = cur.timeScaleMedia,
            workers = cur.timeScaleWorkers,
            paused = _timeScalePaused.value,
            smooth = nextSmooth,
            frameThrottle = _timeScaleFrameThrottle.value
        )
    }

    fun toggleTimeScaleFrameThrottle() {
        val nextFt = !_timeScaleFrameThrottle.value
        _timeScaleFrameThrottle.value = nextFt
        val cur = settings.value
        tabManager.applyTimeScaleLive(
            enabled = cur.timeScaleEnabled,
            tenths = cur.timeScaleMultiplierTenths,
            css = cur.timeScaleCssAnimations,
            media = cur.timeScaleMedia,
            workers = cur.timeScaleWorkers,
            paused = _timeScalePaused.value,
            smooth = _timeScaleSmooth.value,
            frameThrottle = nextFt
        )
    }

    fun setTimeScalePanelPosition(x: Float, y: Float) {
        viewModelScope.launch {
            settingsStore.setTimeScalePanelPosition(x, y)
        }
    }

    fun setTimeScalePanelExpanded(expanded: Boolean) {
        viewModelScope.launch {
            settingsStore.setTimeScalePanelExpanded(expanded)
        }
    }

    fun setMemoryEngineEnabled(enabled: Boolean) {
        memoryEngineManager.setEngineActive(enabled)
        viewModelScope.launch { settingsStore.setMemoryEngineEnabled(enabled) }
        toast(if (enabled) "Memory Engine (Mobile CE) ON" else "Memory Engine OFF")
    }

    fun setMemoryEnginePanelPosition(x: Float, y: Float) {
        viewModelScope.launch { settingsStore.setMemoryEnginePanelPosition(x, y) }
    }

    fun setMemoryEnginePanelExpanded(expanded: Boolean) {
        viewModelScope.launch { settingsStore.setMemoryEnginePanelExpanded(expanded) }
    }

    fun setDevToolsFloatingPos(x: Float, y: Float) {
        viewModelScope.launch { settingsStore.setDevToolsFloatingPos(x, y) }
    }

    fun setMemoryEngineTimeoutSec(sec: Int) {
        val clamped = com.fable.browser.engine.WebsiteMemoryEngine.clampTimeoutSec(sec)
        memoryEngineManager.setScanTimeoutSec(clamped)
        viewModelScope.launch { settingsStore.setMemoryEngineTimeoutSec(clamped) }
    }

    fun setMemoryEngineFreezeStrength(strength: com.fable.browser.engine.MemFreezeStrength) {
        memoryEngineManager.setFreezeStrength(strength)
        viewModelScope.launch { settingsStore.setMemoryEngineFreezeStrength(strength.level) }
    }

    fun setMemoryEnginePerfProfile(profile: com.fable.browser.engine.MemPerfProfile) {
        memoryEngineManager.setPerfProfile(profile)
        viewModelScope.launch {
            settingsStore.setMemoryEnginePerfProfile(profile.level)
            settingsStore.setMemoryEngineFreezeStrength(profile.defaultFreezeStrength.level)
        }
    }


    fun saveAsPdf() {
        val tab = activeTab ?: return
        val name = (tab.title.value.ifBlank { UrlUtils.displayHost(tab.url.value) })
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .take(80)
        tab.session.saveAsPdf().accept { stream ->
            if (stream == null) {
                activityBridge.toast("This page cannot be printed")
            } else {
                downloader.savePdf(stream, "$name.pdf", fromIncognito = tab.isIncognito)
            }
        }
    }

    fun handleContextAction(action: ContentMenuAction) {
        val target = contextMenu.value ?: return
        tabManager.dismissContextMenu()
        when (action) {
            ContentMenuAction.OPEN_IN_NEW_TAB ->
                target.linkUri?.let { tabManager.openTab(it, incognito = target.isIncognito) }
            ContentMenuAction.OPEN_IN_NEW_INCOGNITO_TAB -> target.linkUri?.let {
                maybeShowDisclosure(true)
                tabManager.openTab(it, incognito = true)
            }
            ContentMenuAction.DOWNLOAD_LINK -> target.linkUri?.let {
                downloader.enqueueUrl(it, null, fromIncognito = target.isIncognito)
            }
            ContentMenuAction.DOWNLOAD_IMAGE -> target.imageUri?.let {
                downloader.enqueueUrl(it, null, fromIncognito = target.isIncognito)
            }
            ContentMenuAction.SHARE_LINK ->
                (target.linkUri ?: target.imageUri)?.let {
                    activityBridge.sharePage(target.title.orEmpty(), it)
                }
        }
    }

    fun dismissContextMenu() = tabManager.dismissContextMenu()

    fun toast(message: String) = activityBridge.toast(message)

    fun currentHomepage(): String = settings.value.homepage

    fun setTextZoom(percent: Int) {
        viewModelScope.launch { settingsStore.setTextZoomPercent(percent) }
    }

    suspend fun settingsSnapshot(): Settings = settingsStore.settings.first()

    override fun onCleared() {
        promptBridge.dismissAll()
        super.onCleared()
    }
}
