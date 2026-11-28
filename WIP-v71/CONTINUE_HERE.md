# Fable Browser v71 NOVA (`v71-ce-nova-1`, v1.71.0 / versionCode 64)

## Completed & Locally Verified
1. **10 Root-Cause HTML5/Canvas/Storage/IDB/Wrapper Fixes (`WebsiteMemoryEngine.kt` + synced `memory_scanner.js`)**:
   - Fixed `scanStorage` >256-byte Base64 cutoff bug (now decodes Base64 saves up to 65 KB before short-string checks) + added URI-encoded JSON (`lsuri`/`ssuri`) read/write + `origJsonParse` self-capture guard.
   - Added first-class `canvas2d` scanning across both `CanvasRenderingContext2D` and `OffscreenCanvasRenderingContext2D` (`fillText`/`strokeText`, `[native code]` masked) with coordinate slots, live updates, and formatted/suffix number parsing (`$54,321`, `1.5K`, `2.5M`).
   - Added existing IndexedDB passive hydration (`hydrateExistingIdb` via `indexedDB.databases()` + `IDBObjectStore.prototype.get`/`getAll` read capture + real IndexedDB write-back).
   - Replaced narrow 23-keyword DOM HUD query with universal bounded numeric leaf-element walker + arbitrary `data-*` attribute discovery + website-chrome separation (`role: "wrapper"`, never silently deleted).
   - Fixed scan starvation: `scanStorage` + `scanDomUiState` now run BEFORE general `window` BFS; game engine roots seeded BEFORE `window`; `WRAPPER_PATH_RE` globals (`__NEXT_DATA__`, ads, analytics, Next.js) deferred and ranked below real game/HTML5/Canvas/Storage/WASM hits.
   - Deepened React Fiber hook-chain traversal (up to 32 `.memoizedState` links) and added Construct 2/3, PixiJS, Svelte, Alpine, ImpactJS, MelonJS, RPG Maker root seeding.
   - Added `clickPlay` + upgraded `liveAudit` (`gameHits`, `wrapperHits`, `canvasHits`, `deepFreezeOk`).
2. **UI Source-Category Filter Chips (`MemoryEnginePanel.kt`, `MemoryEngineManager.kt`)**:
   - Added horizontally scrollable source filters (`All · Game · WASM · Buf · HTML5 · Canvas · Store · JS · Iframe · Wrap`) and distinct color-coded `[CANVAS]`, `[DOM]`, `[STORE]`, `[WRAP]`, `[WASM]`, `[GAME]` result badges.
3. **v71 NOVA Lab (`ce-nova-lab.html`) + 200 Real Browser Games Matrix (`ci/hook.sh`, `MainActivity.kt`, `MemoryEngineTest.kt`)**:
   - `ce-nova-lab.html` tested on BOTH GeckoView and Blink x Gecko (`bigB64 > 600B`, `uriJSON`, `Canvas2D`, `IndexedDB`, minified DOM leaf, compact `1.5K`, custom `data-*`, 12-hook React Fiber, wrapper deprioritization, stealth).
   - 200 unique real browser games (196 CrazyGames titles + `veck.io`, `slither.io`, `play2048.co`, `sandspiel.club`) in 10 batches x 20, including 30 deep games with auto-Play click + non-destructive Write/Freeze/Restore verification.

## Next
Monitor GitHub Actions Build APK & Android API 34 Emulator `HOOK-RESULT v71-ce-nova-1` / `CI-RESULT v71-ce-nova-1`, inspect all 200 game metrics and every lab verdict, and fix & rerun if any bug or weakness appears.
