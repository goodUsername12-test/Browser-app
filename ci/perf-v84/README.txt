Fable Android performance candidate, application layer only
Baseline: goodUsername12-test/Browser-app 4c6a97388a21fc83a6c1fc1a85afeba377508e7d
No change to versionName, engine defaults, site permissions, or GeckoView dependency.

Fast path
  bash ci/perf-v84/check.sh
  bash ci/perf-v84/measure.sh
  bash ci/perf-v84/preview.sh debug arm64-v8a
Use a JDK 17 Android runner with SDK 36, NDK and CMake. The native code may be skipped by the existing Gradle config if its tools are absent: inspect APK libraries before comparing. Push a branch matching perf/fable-v84* to run the single-ABI debug build and debug unit tests. The preview workflow does not alter existing full checks. No release signing secrets are used in the preview workflow. For x86_64 or release, call preview.sh with those arguments on a configured build host. Compare only like-for-like APK variants. The preview APK is not a production release. Use fresh disposable profiles to avoid overwriting real user data.

Benchmarks
  python3 ci/perf-v84/fixture/serve.py --check
  python3 ci/perf-v84/fixture/serve.py
In a second terminal run adb reverse tcp:18080 tcp:18080 on one disposable Android device. Navigate to http://127.0.0.1:18080/ using the browser's address bar. The fixture uses the Python standard library, 12 generated 768x432 images, a generated ten-glyph WOFF and a fixed 640x360 WebGL draw buffer with 4,096 triangles. It does not send results elsewhere. Close server after use and run adb reverse --remove tcp:18080. Never substitute results from another page.

Record OS, device, orientation, GPU backend, native ABI, Chrome, WebView and GeckoView versions, variant, engine switch and actual renderer. Confirm the digit row and images visibly load and colored geometry renders. Discard hidden, blank or rotated runs. The page reports time from navigation to font readiness and to completion of image decode, then rAF intervals after warm-up, NOT GPU presents. Compare five or more interleaved runs per mode and device, splitting cold and warm caches. Confirm with frame timeline trace, total process PSS including renderers, CPU and GC pauses. Keep failed runs. Do not use headless emulation to claim POCO thermals, power, GPU or FPS.

Android regression gates (pending)
1. Run existing app tests and full Build APK workflow on a PR. Check full emulator result, not just overall status. Verify debug & release APK hashes, ABI and native libraries. Record duration through debug upload separately from full CI.
2. Exercise normal and private tabs, user-initiated popup return, closing a popup, switching tabs with a popup, auth using a test account, back, rotation, fullscreen enter/exit and game launch. Check that permission behavior, login, private separation and interactive state stay correct. No automatic login or credential copying was added.
3. Verify adaptive favicon trimming, watched icons, active transfers, offline pages, downloads, site data, bookmarks, passwords and history across background/resume. Test fresh install and upgrades with legacy cleanup set to true, false and absent. Existing explicit true preserves the older Gecko cache option. Automatic favicon pruning only runs when the app remains in background. Other existing privacy wipes and user-initiated clears are unchanged.
4. Exercise active forms, pinned and media tabs, detached WebViews and low-memory callbacks. Check repeated switches for retained activity leaks. The browser can still unload tabs under memory pressure. Never assume unsaved page state survives an engine switch.
5. Run the same workloads in v83 and the candidate for Gecko and combined mode plus official Chrome. Reject changes if functionality, private browsing, stability, battery or tail latency regresses. Never infer whole-app speedups from Java helper results.
