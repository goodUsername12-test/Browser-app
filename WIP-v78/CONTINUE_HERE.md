# Fable Browser v78-devtools-1to1-1 Continuation Record

- Base commit: `8ce761e` (`v77-devtools-pro-3`)
- Target release: `v78-devtools-1to1-1` (`v1.78.0`, `versionCode 71`)
- Changes implemented:
  1. **Bug Fix #1 (`GeckoViewHost.kt`)**: Fixed Android 16 (API 36) `IllegalThreadStateException` on `InputConnectionHandlerThread` (`GeckoSession.isOpen` / `SessionTextInput` called off main thread in Blink x Gecko `InputConnectionWrapper`) using a volatile cached flag and main-thread marshaling (`mirrorOnUiThread`).
  2. **Bug Fix #2 (GeckoView-only Cloudflare Turnstile / CAPTCHA failure)**:
     - `game_input.js`: Bail out on CAPTCHA/Turnstile hosts & `/cdn-cgi/challenge-platform`, and defer `MouseEvent`/`PointerEvent`/`TouchEvent`/`HTMLCanvasElement` prototype patching until an actual large game canvas or non-video fullscreen is detected.
     - `blocker.js`: Exempt Turnstile/CAPTCHA hosts, ancestors, and `/cdn-cgi/challenge-platform` from `webRequest.filterResponseData`, adblock cancellation, and header modification.
     - `fingerprint_shield.js`: Exempt Turnstile paths and skip challenge iframes in `shieldFrames()`.
     - `cosmetic.js`: Skip challenge/Turnstile hosts and paths.
     - `EngineManager.kt`: Add third-party (`{"firstPartyDomain":"*","thirdPartyDomain":...}`) Gecko RFP `granularOverrides` exemptions alongside first-party exemptions for Turnstile/CAPTCHA domains.
  3. **Mobile DevTools Pro 1:1 Redesign & Upgrades**:
     - `DevToolsPanel.kt`: Chrome DevTools dark theme matching reference screenshots, weight-bounded top tab bar + pinned never-clipped Settings/Refresh/Close controls + bottom nav bar + floating drag bar, responsive Landscape split Elements+Styles view, syntax-highlighted foldable DOM tree + breadcrumb + real matched CSS rules + color swatches + Box Model, Console with color-coded rows + source links + Full ES2024 JS (`async`/`await`, `$0`..`$4`, `$_`, `$`, `$$`, `$x`, `keys`, `table`, `copy`) + PC-only API warning + Safe Rebuild Shadow Preview + 1-Tap Rollback, Sources file tree + syntax-highlighted line-numbered viewer, Network table + Canvas Waterfall Timeline, Performance Canvas Timeline Graph + Total Blocking Time + Summary/Bottom-Up/Call Tree/Event Log, Memory Donut Chart + C++20 native snapshots/diff, Application sidebar + Key/Value table, Security + Zero-Footprint Audit + Capabilities, Lighthouse hero + 4 ring gauges, Recorder hero + replay + JSON export, Performance Insights hero + analyzer, Issues severity-badged list, and Graphics.
     - `devtools_agent.js` & `WebsiteDevToolsEngine.kt`: Byte-exact parity + CSP-proof GeckoView isolated-world fallback (fixes strict-CSP sites like `tempmly.com`).
     - `fable_devtools.cpp` & `NativeDevToolsCore.kt`: Added native C++20 `jsHeapLimit` preservation.
- `:local-bloxd` untouched (`FABLE-APPLY-APP`).
