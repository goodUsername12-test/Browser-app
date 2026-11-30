# Fable Browser v77 Mobile DevTools Pro (`v77-devtools-pro-1`, v1.77.0 / versionCode 70)

## Built
- Native C++20 DevTools core (`app/src/main/cpp/fable_devtools.cpp`, `NativeDevToolsCore.kt`): native heap snapshot indexer, constructor histogram, detached DOM & WASM/Buffer accounting, snapshot-to-snapshot leak diff engine, and `/proc/self/status` + `/proc/self/fd` process memory telemetry.
- Zero-footprint on-demand Page Agent (`devtools_agent.js`, `WebsiteDevToolsEngine.kt`): zero load when closed, zero leaked `window` globals, native signature integrity, clean `destroy` teardown.
- Custom Safe Console (`Observe`, `Shadow Preview` Proxy sandbox with exact before/after diffs leaving real state untouched, `Approve & Run` transactional commit with 1-tap `Rollback` for JS/Storage/DOM, plus static Risk Classifier).
- 11 desktop-grade mobile panels (`Console`, `Elements/DOM/CSS/Box/A11y/Picker`, `Network/Block`, `Sources`, `Application/Storage`, `Memory/Heap Snapshot+Diff+CE bridge`, `Performance/Web Vitals/FPS`, `Graphics/WebGL/WebGPU/Canvas`, `Security + Zero-Footprint Self-Audit`, `Audit/Lighthouse-style`, `Recorder/Replay`).
- 4 selectable opening modes persisted in `SettingsStore`: `Bottom Split`, `DevTools Tab` (Kiwi-style with Target Tab switcher), `Side Split`, and `Floating Window` (draggable + collapsible `<>` pill).
- Automated GeckoView + Blink x Gecko `devtools-lab.html` CI verification in `ci/hook.sh` and `MainActivity.kt`, plus `DevToolsEngineTest.kt`.
