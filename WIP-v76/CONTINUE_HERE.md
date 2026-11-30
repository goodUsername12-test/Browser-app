# Fable Browser v76 PERFECTION (`v76-perfection-1`, v1.76.0 / versionCode 69)

## Fixes & Optimizations Over v75-apex-speed-2
1. **Fixed v75 CE `externally-restored` Regression (92 games -> restored to writable)**:
   - Fixed `collectJsAndTypedArrays` where inherited getter-only prototype properties fell through `if (desc)` into `else { isWritable = true; }`. Now `findPropertyDescriptorChain` assigns `desc = pCh.desc` whenever present so getter-only prototype properties are cleanly rejected.
   - Added `O(1)` `Object.isFrozen(obj)` check on plain JS objects and guarded `tv === "function"` traversal against native built-in constructors (`[native code]`) and `WRAPPER_PATH_RE` functions.
   - Upgraded `handleLiveAudit` to probe up to 4 top non-UI/non-wrapper candidates so a single guarded constant never hides writable gameplay fields right below it.
2. **Fixed v74/v75 `physics=0` Regression on 200 Real Games**:
   - Restored `handleScanPhysics` depth `< 8`, seeded bounded `closureObjRefs` (up to 80 closures), and narrowed the skip regex (`PHYS_SKIP_RE`) to ad/analytics/Next.js hydration blobs without blocking `crazygames` game-runtime containers.
3. **Browser Recomposition & Pinned Heap Reduction**:
   - `FableApp.kt`: Isolated `themeMode` (`settings.map { it.themeMode }.distinctUntilChanged()`) so changing non-theme settings never recomposes `FableApp`/`FableTheme`.
   - `BrowserScreen.kt`: Isolated Room `topSites` Flow inside `IsolatedNewTabPage` (only active on `about:blank`), eliminating Room `topSites` query invalidations and whole-screen recompositions during normal browsing.
   - `HybridEngineBridge.kt` & `WebsiteMemoryEngine.kt`: Reduced bootstrap LRU cache from 6 to 2 entries and switched default CE bootstrap cache to `SoftReference<String>` so ART GC reclaims ~3 MB of pinned UTF-16 strings under pressure.
