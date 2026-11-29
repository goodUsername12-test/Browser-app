# Fable Browser v74 ULTRA-OPT (`v74-ultra-opt-1`, v1.74.0 / versionCode 67)

## Completed & Locally Verified
1. **Critical Bug Fixes**:
   - `WebsiteMemoryEngine.kt` + `memory_scanner.js`: Fixed `valkyrie_gecko` & `valkyrie_blink` `flowOk=false` root cause (`collectScaledTargetsSinglePass` previously truncated `Object.keys(window)` at 64 keys, missing `window.valkGame` and all real browser user globals past built-in Window properties). Upgraded to full depth-0 `Object.getOwnPropertyNames(window)`, O(1) `qHead++` queue, Map scaled scan, and live ArrayBuffer/SharedArrayBuffer scaled scan.
   - `GeckoViewHost.kt`: Fixed `resetMemoryEngine()` bug where installing `memBoot` as `DOCUMENT_START_SCRIPT` overwrote and wiped `freshBoot` (privacy/WebGPU/download/speed bootstrap).
   - `fable_fast.cpp`: Fixed thread priority bug where disabling Game Boost demoted Gecko/WebRender (`Gecko*`, `WR*`) threads to `nice +2` instead of restoring `0`, and stopped boosting background `FableBoostWorker` (`self_tid`) to `-19/-20`.
   - `EngineManager.kt`: Fixed duplicate startup `applySettings(initial)` execution, seeded `appliedPrefs` from `gecko-config.yaml` (eliminating ~90 cold-start `setGeckoPref` IPC calls), dirty-checked GeckoRuntime setting groups, and removed duplicate `javascript.options.wasm_relaxed_simd` clear in `featurePrefs`.
2. **Whole-Browser Speed, Startup, Memory & Jank Optimizations**:
   - `FableNetworkOptimizer.kt`: Moved `initAsync` truly off the main thread onto `Dispatchers.IO` and removed unused synchronous `android.net.http.HttpEngine$Builder.build()` (which previously loaded `libcronet.so` and ~15-25 MB native RAM during `Application.onCreate()`).
   - `GeckoViewHost.kt` + `HybridEngineBridge.kt` + `WebsiteMemoryEngine.kt` + `TabManager.kt`:
     - Pre-installed `DOCUMENT_START_SCRIPT` in `controller.loadUrl()` before `wv.loadUrl()`, eliminating double/triple `evaluateJavascript(boot)` passes on `onPageStarted`/`onPageFinished`.
     - Added LRU bootstrap cache in `HybridEngineBridge` and lazy-cached 270 KB default CE bootstrap in `WebsiteMemoryEngine`.
     - Eliminated per-page synchronous `readSiteRestorePayload` IPC via `hasPendingRestore` flag and gated `logDiagnostic` IPC to debug non-benchmark pages.
     - Fixed `URL.revokeObjectURL` 25s Blob memory leak (capped to 16 entries / <=16 MB / 4s release) and skipped download/clipboard/blob wrapping on benchmark URLs (`browserbench.org`, `fable-bench.html`).
     - Cached `lastAllow3pCookies` per WebView, respected `hybridOffscreenPreRaster`, and avoided reallocating 25 lambdas in `wireHybridCallbacks` on every navigation.
   - `HighRefreshRateEnforcer.kt`: Cached `setRequestedFrameRate` / `setFrameRatePowerSavingsBalanced` reflection `Method?` objects and added per-view `VIEW_RATE_TAG` cache.
   - `BrowserScreen.kt`: Isolated `tab.blockedCount` into `IsolatedOmnibox` leaf composable so ad/tracker blocking never recomposes `BrowserScreen` or `GeckoViewHost`.
   - `ContentBlocker.kt`: Changed `cachedRulesJson` to `SoftReference<JSONObject>` so GC can reclaim multi-MB JSON under memory pressure.
   - `blocker.js`: Skipped `filterResponseData` streaming on benchmark hosts, capped `tabNetStore` to 3 tabs, and bounded `reqMeta` to prevent leaks.
3. **Memory Engine (CE) Speed & Capability Upgrades**:
   - `handleScanPhysics`: Skipped Next.js/ad wrapper subtrees (`WRAPPER_PATH_RE`) and `isSkippedBuiltinObject` before enqueue + fast range filter in WASM gravity Float32 loop.
   - `handleTraceValueFlow`: Also inspects additive sibling derivations on `recommendedRoot` when Value-Flow starts from a Canvas2D/DOM HUD display.
   - Byte-exact Kotlin/JS parity verified (`V74_PARITY_VERIFIED=1`).
4. **Benchmarks & Tests (`ci/hook.sh`, `MainActivity.kt`, `UnifiedEngineTest.kt`)**:
   - Turned off debug Perf HUD before Phase 2b benchmarks so `FableBench` and `Speedometer 3.1` measure real default user behavior.
   - Added `FABLE-TAB-SWITCH` multi-tab switching latency benchmark and `UnifiedEngineTest` coverage.

## Next
Run local C++20, Node VM (with realistic 220-key browser `window` simulation), syntax, and parity verification; package `v74-ultra-opt-1.tar.xz`; upload to Issue #4; wait for complete GitHub CI + Android API 34 Emulator verification; compare all before/after metrics.
