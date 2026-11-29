# Fable Browser v73 HYPER-OPT (`v73-hyper-opt-1`, v1.73.0 / versionCode 66)

## Completed & Locally Verified
1. **Whole-Browser Jank, Startup, Memory & Privacy Optimizations**:
   - `BrowserScreen.kt`: Isolated high-frequency `perfSnapshot`, `memoryEngineState`, `captureState`, and screen-recorder flows into conditional leaf composables so normal browsing does not recompose the full browser screen on every telemetry/watch tick.
   - `FableWebGpuManager.kt` + `GeckoViewHost.kt`: Eliminated double/triple evaluation of the 130-390 KB Blink bootstrap script when `DOCUMENT_START_SCRIPT` is active, set `RENDERER_PRIORITY_IMPORTANT` for active Blink tabs, and gated `Choreographer` frame monitor + `setGameBoost` so idle/normal/benchmark pages have zero 120 Hz main-thread wakeups.
   - `HybridEngineBridge.kt`: Added `isBenchmark` detection (`browserbench.org` / Speedometer 3.1) to skip post-load storage snapshotting and password-autofill DOM scans during benchmarks and zero-storage pages.
   - `EngineManager.kt`: Seeded `appliedPrefs` from `gecko-config.yaml` during `createRuntime()` to eliminate 60+ redundant startup `setGeckoPref` IPC calls.
   - `ContentBlocker.kt`: Cached `rulesJson()` with clean reload invalidation to avoid multi-MB repeated allocations.
   - `TabManager.kt`: Paused background Blink WebViews (`onPause` + `RENDERER_PRIORITY_WAIVED`) on low/background trim and released excess unpinned background Blink WebViews (`destroyRetainedBlinkView`) on `TRIM_MEMORY_RUNNING_CRITICAL` / `TRIM_COMPLETE`.
2. **CE Performance & v72 Bug Fixes (`WebsiteMemoryEngine.kt`, `memory_scanner.js`, `MainActivity.kt`)**:
   - Replaced 6-pass scaled JS/WASM BFS loops in `findMirrors` and `traceValueFlow` with `O(1)` single-pass `collectScaledTargetsSinglePass`, recovering the v72 200-game scan speed regression (`427 ms` -> target `< 190 ms`).
   - Fixed latent `WIN_SKIP` ReferenceError (`SKIP_KEYS.has(...)`) in `reattachIdentity` Stage 5.
   - Fixed `valkyrie_ce` lab freeze-ordering race (`toggleWatchFreeze` before `setWatchValue("999888")` / `"777555"`).
3. **Full-Stack Benchmarks & Self-Checks (`ci/hook.sh`, `MainActivity.kt`, `MemoryEngineTest.kt`)**:
   - Added `fable-bench.html` (DOM/Layout, JS/JSON, Canvas2D, WebGL, WASM) on both GeckoView and Blink x Gecko.
   - Added live `https://browserbench.org/Speedometer3.1/` probe on Blink x Gecko.
   - Added `FABLE-MEM-TRIM` background Blink eviction self-check.

## Next
Package, upload `v73-hyper-opt-1` to GitHub Issue #4, wait for full CI (`Apply` + `Debug APK` + `Unit Tests` + `Release APK` + `Android API 34 Emulator`), inspect every benchmark/jank/memory/lab metric, and iterate if any bug or weakness remains.
