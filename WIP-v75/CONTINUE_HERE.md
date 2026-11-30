# Fable Browser v75 APEX-SPEED (`v75-apex-speed-1`, v1.75.0 / versionCode 68)
- 1.61x faster JS scanning (`_PlainObjCtor` / `_PlainArrCtor` fast path, zero descriptor allocations on non-matching primitives, skipped prototype walk on plain objects)
- 2-level WASM pointer chain discovery (`pointerScan` L2 `[base + off1] + off2 -> target`)
- 1-tap `Lock Root` pill on Value-Flow Graph card (`watchAndLockValueFlowNode`)
- `ContentBlocker`: streaming line-by-line filter parser, right-sized startup sets (`1,024` vs `131,072`), 512-entry fast host cache, `clearRulesJsonCache()`
- `FaviconStore.trimMemory(level)` + `HybridEngineBridge.clearBootstrapCache()` wired into `FableApplication.onTrimMemory` & `TabManager.onTrimMemory`
- `BrowserScreen`: fragment-safe bookmark query (zero Room DB queries on `about:blank` or `#running`/`#summary` hash changes)
