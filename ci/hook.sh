#!/usr/bin/env bash
set -uo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

HOOK_START_EPOCH="$(date +%s)"
VERSION="$(cat .fable-version 2>/dev/null || echo unknown)"
REPORT_ISSUE="${FABLE_REPORT_ISSUE:-4}"
ART="${RUNNER_TEMP:-/tmp}/hook-artifacts"; mkdir -p "$ART"
REPORT="${RUNNER_TEMP:-/tmp}/hook-report.md"; : > "$REPORT"
PKG="com.fable.browser.debug"
ACT="$PKG/com.fable.browser.MainActivity"

log() { echo "[hook] $*"; }
post() {
  if [ -n "${GITHUB_REPOSITORY:-}" ] && command -v gh >/dev/null 2>&1; then
    gh issue comment "$REPORT_ISSUE" --repo "$GITHUB_REPOSITORY" --body-file "$1" >/dev/null 2>&1 || log "could not post $1 to #$REPORT_ISSUE"
  fi
}

{ echo "HOOK-START $VERSION Fable Browser emulator verification started (API 34 x86_64)"; } > "$ART/start.md"; post "$ART/start.md"

# The outer workflow uses continue-on-error. Check the actual JUnit XML for
# the required suites as a second source of truth before we claim a pass.
DUST_JVM="FAIL"
if python3 - "$ART/dust-jvm.txt" <<'JVM_REPORT'
import pathlib,sys,xml.etree.ElementTree as ET
suites={}
for path in pathlib.Path('app/build/test-results/testDebugUnitTest').glob('TEST-*.xml'):
    root=ET.parse(path).getroot()
    if root.get('name','').startswith('com.fable.browser.mcp.'):
        suites[root.get('name').split('.')[-1]]=tuple(int(root.get(k,'0')) for k in ('tests','failures','errors','skipped'))
expected={'ChatAccessTest':8,'DustStudioTest':11,'DustDeviceTest':1,'McpSessionManagerTest':2}
lines=[f'{k}: tests={n}, failures={f}, errors={e}, skipped={sk}' for k,(n,f,e,sk) in sorted(suites.items())]
ok=all(k in suites and suites[k][0]>=count and not any(suites[k][1:]) for k,count in expected.items())
pathlib.Path(sys.argv[1]).write_text('\n'.join(lines)+'\n')
sys.exit(0 if ok else 1)
JVM_REPORT
then DUST_JVM="PASS"; fi
{ echo "DUST-JVM $VERSION $DUST_JVM"; cat "$ART/dust-jvm.txt"; } > "$ART/dust-jvm.md"
post "$ART/dust-jvm.md"

LOCAL_BLOXD_OK="yes"
[ -f local-bloxd/src/main/assets/bloxd/local_bloxd_engine.js ] || LOCAL_BLOXD_OK="MISSING"

APK_ARM_DBG="$(ls app/build/outputs/apk/debug/*arm64-v8a*.apk 2>/dev/null | head -n 1)"
APK_ARM_REL="$(ls app/build/outputs/apk/release/*arm64-v8a*.apk 2>/dev/null | head -n 1)"

log "Building :app x86_64 debug APK for Android emulator"
if ! ./gradlew :app:assembleDebug -Pfable.abis=x86_64 -q > "$ART/x86-build.log" 2>&1; then
  { echo "HOOK-RESULT $VERSION FAILED: :app x86_64 build"; echo '```'; tail -n 80 "$ART/x86-build.log"; echo '```'; } > "$REPORT"
  post "$REPORT"; exit 1
fi
APK_X86_DBG="$(ls app/build/outputs/apk/debug/*x86_64*.apk 2>/dev/null | head -n 1)"
if [ -z "$APK_X86_DBG" ] || [ ! -f "$APK_X86_DBG" ]; then
  { echo "HOOK-RESULT $VERSION FAILED: x86_64 debug APK not found"; } > "$REPORT"
  post "$REPORT"; exit 1
fi

AUDIT_SUMMARY=""
for entry in "arm64-debug:$APK_ARM_DBG:arm64-v8a" "arm64-release:$APK_ARM_REL:arm64-v8a" "x86_64-debug:$APK_X86_DBG:x86_64"; do
  IFS=: read -r lbl path abi <<< "$entry"
  if [ -n "$path" ] && [ -f "$path" ]; then
    sz="$(stat -c %s "$path" 2>/dev/null || wc -c < "$path")"
    cpp="$(unzip -l "$path" 2>/dev/null | grep -c "lib/${abi}/libfable_fast.so" || true)"
    ext="$(unzip -l "$path" 2>/dev/null | grep -c "assets/extensions/fable_shield/blocker.js" || true)"
    AUDIT_SUMMARY="${AUDIT_SUMMARY}\n- ${lbl}: $(basename "$path") (${sz}B) cpp=${cpp} shield=${ext}"
  else
    AUDIT_SUMMARY="${AUDIT_SUMMARY}\n- ${lbl}: not present"
  fi
done
AUDIT_SUMMARY="${AUDIT_SUMMARY}\n- local-bloxd-intact: ${LOCAL_BLOXD_OK}"

cat <<'PYSRV' > "$ART/test_server.py"
import base64, http.server, json, socketserver, urllib.parse

MIN_PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")
MIN_WASM = bytes([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00])
MIN_WOFF2 = b"wOF2" + b"\x00" * 44

INDEX_HTML = """<!DOCTYPE html>
<html>
<head>
  <meta charset="utf-8">
  <title>Fable Benchmark & Capture Test</title>
  <link rel="stylesheet" href="/style.css">
</head>
<body>
  <h1>Fable Browser Verification Page</h1>
  <img id="logo" src="/logo.png" width="32" height="32">
  <canvas id="c2d" width="128" height="128"></canvas>
  <pre id="status">loading</pre>
  <script src="/app.js"></script>
</body>
</html>"""

STYLE_CSS = """@font-face { font-family: 'FableTestFont'; src: url('/font.woff2') format('woff2'); font-display: swap; }
body { font-family: 'FableTestFont', sans-serif; background: #101820; color: #f1f5f9; }"""

APP_JS = """(async function() {
  window.__fableTestIntegrity = "UNTOUCHED_ORIGINAL_CODE";
  try {
    const c = document.getElementById("c2d");
    const ctx = c.getContext("2d");
    ctx.fillStyle = "#22c55e"; ctx.fillRect(0, 0, 128, 128);
    ctx.fillStyle = "#ffffff"; ctx.fillText("FABLE", 20, 64);
  } catch (e) {}
  try { localStorage.setItem("fable_ls_key", "ls_ok_v56"); sessionStorage.setItem("fable_ss_key", "ss_ok_v56"); } catch (e) {}
  try {
    const req = indexedDB.open("fable_test_db", 1);
    req.onupgradeneeded = () => req.result.createObjectStore("kv");
    req.onsuccess = () => {
      const tx = req.result.transaction("kv", "readwrite");
      tx.objectStore("kv").put({ hello: "world", ver: 56 }, "k1");
    };
  } catch (e) {}
  const apiRes = await fetch("/api/data.json").then(r => r.json()).catch(() => ({}));
  const wasmBuf = await fetch("/module.wasm").then(r => r.arrayBuffer()).catch(() => new ArrayBuffer(0));
  let frames = 0;
  function tick() {
    frames++;
    const ctx = document.getElementById("c2d").getContext("2d");
    ctx.fillStyle = (frames % 2 === 0) ? "#22c55e" : "#16a34a";
    ctx.fillRect(0, 0, 16, 16);
    if (frames < 180) requestAnimationFrame(tick);
  }
  requestAnimationFrame(tick);
  document.getElementById("status").textContent = JSON.stringify({
    integrity: window.__fableTestIntegrity,
    apiOk: apiRes.ok === true,
    wasmBytes: wasmBuf.byteLength
  });
  console.log("FABLE-PAGE-READY " + document.getElementById("status").textContent);
})();"""

PRIVACY_HTML = """<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>Privacy Probe</title></head>
<body><pre id="out">probing</pre>
<script>
(function() {
  const unauthClip = (window.FableHybridBridge && window.FableHybridBridge.getClipboardText)
    ? String(window.FableHybridBridge.getClipboardText() || "") : "NO_BRIDGE";
  const res = {
    href: location.href,
    gpc: navigator.globalPrivacyControl === true,
    dnt: navigator.doNotTrack || "",
    hasHybridMarker: typeof window.__fableHybridEngine !== "undefined",
    unauthClipBlocked: unauthClip === "" || unauthClip === "NO_BRIDGE",
    hasBattery: typeof navigator.getBattery === "function"
  };
  document.getElementById("out").textContent = JSON.stringify(res);
  console.log("FABLE-PRIVACY-PROBE " + JSON.stringify(res));
})();
</script>
<script src="/dynamic/extra.json"></script>
</body></html>"""

XORIGIN_HOST_HTML = """<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>CrazyGames-Style Cross-Origin Host</title></head>
<body>
<h3>Host Wrapper (port 18080)</h3>
<iframe id="gameFrame" src="http://127.0.0.1:18081/unity-frame.html" width="320" height="200"></iframe>
<script>
window.hostWrapperRef = document.getElementById("gameFrame").contentWindow;
</script>
</body></html>"""

UNITY_IFRAME_HTML = """<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>Unity 6 WASM Game Iframe (port 18081)</title></head>
<body>
<pre id="uout">loading unity 48mb wasm</pre>
<script>
(function() {
  var unityMem = new WebAssembly.Memory({ initial: 768, maximum: 1024 });
  var i32 = new Int32Array(unityMem.buffer);
  i32[0x2800000 >> 2] = 4976216;
  window.__keepUnityMem = unityMem;
  function checkStealth() {
    try {
      const noLeak = Object.getOwnPropertyNames(window).filter(k => /cheat|memscan|__fableMem|__fableTimeScale/i.test(k)).length === 0;
      const wasmNat = Function.prototype.toString.call(WebAssembly.Memory).indexOf("[native code]") !== -1;
      const abNat = Function.prototype.toString.call(ArrayBuffer).indexOf("[native code]") !== -1;
      return noLeak && wasmNat && abNat;
    } catch (_) { return false; }
  }
  window.addEventListener("load", function() {
    setTimeout(function() {
      const coins = new Int32Array(unityMem.buffer)[0x2800000 >> 2];
      const st = checkStealth();
      fetch("http://127.0.0.1:18080/xorigin-probe?stealth=" + st + "&coins=" + coins, { mode: "no-cors" }).catch(() => {});
    }, 6800);
  });
})();
</script></body></html>"""

MEM_HTML = """<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>Fable Memory Test</title></head>
<body>
<pre id="out">ready</pre>
<script>
(function() {
  window.gameState = { gold: 133700, hp: 500 };
  window.testWasmMem = new WebAssembly.Memory({ initial: 1 });
  new Int32Array(window.testWasmMem.buffer)[16] = 133700;
  var bigPool = new ArrayBuffer(262144);
  window.subViewNoise = new Float32Array(bigPool, 0, 16);
  new Int32Array(bigPool)[12000] = 133700;
  (function hiddenClosure() {
    var smallF32 = new Float32Array(16);
    smallF32[3] = 133700;
    window.__readClosureF32 = function() { return smallF32[3]; };
  })();
  function checkStealth() {
    try {
      const noLeak = Object.getOwnPropertyNames(window).filter(k => /cheat|memscan|__fableMem|__fableTimeScale/i.test(k)).length === 0;
      const wasmNat = Function.prototype.toString.call(WebAssembly.Memory).indexOf("[native code]") !== -1;
      const instNat = Function.prototype.toString.call(WebAssembly.instantiate).indexOf("[native code]") !== -1;
      return noLeak && wasmNat && instNat;
    } catch (_) { return false; }
  }
  const qs = new URLSearchParams(location.search);
  const tag = qs.get("tag") || "mem";
  window.addEventListener("load", function() {
    setTimeout(function() {
      const wVal = new Int32Array(window.testWasmMem.buffer)[16];
      const gVal = window.gameState.gold;
      const st = checkStealth();
      fetch("/mem-probe?tag=" + encodeURIComponent(tag) + "&stealth=" + st + "&wasm=" + wVal + "&gold=" + gVal).catch(() => {});
    }, 3800);
  });
})();
</script></body></html>"""

SPEED_HTML = """<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>Fable Speed Test</title>
<style>
@keyframes cubeMove { from { transform: translateX(0px); } to { transform: translateX(300px); } }
#cube { width: 48px; height: 48px; background: #38bdf8; animation: cubeMove 1s linear infinite; }
</style></head>
<body>
<div id="cube"></div>
<pre id="out">running</pre>
<script>
(function() {
  const qs = new URLSearchParams(location.search);
  const tag = qs.get("tag") || "run";
  const timerMs = Number(qs.get("ms") || "250");
  let animRate = 1.0;
  function readAnimRate() {
    try {
      const anims = document.getAnimations ? document.getAnimations() : [];
      if (anims.length > 0) return Number(anims[0].playbackRate.toFixed(2));
    } catch (_) {}
    return 1.0;
  }
  function checkStealth() {
    try {
      const noMarker = typeof window.__fableTimeScale === "undefined";
      const noOwnPerf = Object.getOwnPropertyDescriptor(performance, "now") === undefined;
      const stNat = Function.prototype.toString.call(setTimeout).indexOf("[native code]") !== -1;
      const dnNat = Function.prototype.toString.call(Date.now).indexOf("[native code]") !== -1;
      const pnNat = Function.prototype.toString.call(performance.now).indexOf("[native code]") !== -1;
      const rafNat = Function.prototype.toString.call(requestAnimationFrame).indexOf("[native code]") !== -1;
      const dateOk = (new Date() instanceof Date) && (new Date().constructor === Date);
      return noMarker && noOwnPerf && stNat && dnNat && pnNat && rafNat && dateOk;
    } catch (_) {
      return false;
    }
  }
  animRate = readAnimRate();
  const tStartPerf = performance.now();
  const tStartDate = Date.now();
  const afterOff = qs.get("after_off") === "1";
  function finish() {
    const vPerfDelta = Math.round(performance.now() - tStartPerf);
    const vDateDelta = Math.round(Date.now() - tStartDate);
    animRate = readAnimRate();
    const stealth = checkStealth();
    const res = { tag, stealth, animRate, timerMs, vPerfDelta, vDateDelta };
    document.getElementById("out").textContent = JSON.stringify(res);
    console.log("FABLE-SPEED-PROBE " + JSON.stringify(res));
    fetch("/speed-done?tag=" + encodeURIComponent(tag) + "&stealth=" + stealth + "&anim=" + animRate + "&ms=" + timerMs).catch(() => {});
  }
  if (afterOff) {
    // Wait until live injection turns speed ON without refreshing, then run a timer under the live engine
    let tries = 0;
    const iv = setInterval(function() {
      tries++;
      if (readAnimRate() !== 1.0 || tries >= 35) {
        clearInterval(iv);
        setTimeout(finish, timerMs);
      }
    }, 150);
  } else {
    setTimeout(finish, timerMs);
  }
})();
</script></body></html>"""


MULTI_ENGINE_HTML = """<!doctype html><html><head><meta charset="utf-8"><title>Fable Multi-Engine Lab</title></head>
<body><pre id="out">multi-engine-lab</pre>
<script>
(function() {
  const qs = new URLSearchParams(location.search);
  const tag = qs.get("tag") || "multi";
  // 1. Unity/Godot WASM Memory (i32 + 4B-aligned f64)
  const wMem = new WebAssembly.Memory({ initial: 4 });
  const wI32 = new Int32Array(wMem.buffer);
  wI32[16] = 777111;
  new DataView(wMem.buffer).setFloat64(0x104, 777111.0, true);
  // 2. Phaser reactive getter/setter
  let _pCoins = 777111;
  window.Phaser = { GAMES: [{ scene: { scenes: [{ registry: { get coins(){ return _pCoins; }, set coins(v){ _pCoins = v; } } }] } }] };
  // 3. PlayCanvas getApplication()
  const _pcApp = { root: { gold: 777111 } };
  window.pc = { Application: { getApplication(){ return _pcApp; } } };
  // 4. Cocos director.getScene()
  const _ccScene = { hero: { hp: 777111 } };
  window.cc = { director: { getScene(){ return _ccScene; } } };
  // 5. Babylon Engine.Instances
  window.BABYLON = { Engine: { Instances: [{ score: 777111 }] } };
  // 6. RPG Maker
  window.$gameParty = { _gold: 777111 };
  // 7. Closure JSON.parse & Map
  const hiddenSave = JSON.parse('{"hiddenCoins":777111}');
  const hiddenMap = new Map([["gems", 777111]]);
  // 8. localStorage JSON save blob
  try { localStorage.setItem("saveV63", JSON.stringify({ coins: 777111 })); } catch (_) {}
  window.__keepMulti = function(){ return wI32[16] + hiddenSave.hiddenCoins + hiddenMap.get("gems"); };

  function checkStealth() {
    try {
      const noLeak = Object.getOwnPropertyNames(window).every(k => !/^(__fableMem|__fableTimeScale|_mev_|cheat|memscan)/i.test(k));
      const natW = Function.prototype.toString.call(WebAssembly.Memory).indexOf("[native code]") !== -1;
      const natM = Function.prototype.toString.call(Map).indexOf("[native code]") !== -1;
      const natJ = Function.prototype.toString.call(JSON.parse).indexOf("[native code]") !== -1;
      const natS = Function.prototype.toString.call(Storage.prototype.setItem).indexOf("[native code]") !== -1;
      return noLeak && natW && natM && natJ && natS;
    } catch (_) { return false; }
  }

  let reported = false;
  const poll = setInterval(function() {
    if (reported) return;
    if (window.$gameParty._gold === 888222) {
      reported = true;
      clearInterval(poll);
      // Wait 550ms for bulk freeze to engage, then hammer values aggressively!
      setTimeout(function() {
        let jsSlips = 0, lsSlips = 0, accSlips = 0;
        let ticks = 0;
        const hammer = setInterval(function() {
          ticks++;
          window.$gameParty._gold = 1;
          if (window.$gameParty._gold !== 888222) jsSlips++;
          window.Phaser.GAMES[0].scene.scenes[0].registry.coins = 1;
          if (_pCoins !== 888222) accSlips++;
          try {
            localStorage.setItem("saveV63", JSON.stringify({ coins: 1 }));
            if (ticks === 4) localStorage.removeItem("saveV63");
            const rawLs = localStorage.getItem("saveV63");
            if (!rawLs || JSON.parse(rawLs).coins !== 888222) lsSlips++;
          } catch (_) {}
          wI32[16] = 1;
          if (ticks >= 12) {
            clearInterval(hammer);
            setTimeout(function() {
              const wasmHeld = (wI32[16] === 888222);
              const allEdited = (_pcApp.root.gold === 888222 && _ccScene.hero.hp === 888222 &&
                window.BABYLON.Engine.Instances[0].score === 888222 &&
                hiddenSave.hiddenCoins === 888222 && hiddenMap.get("gems") === 888222);
              const stealth = checkStealth();
              const q = "tag=" + encodeURIComponent(tag) + "&stealth=" + stealth +
                "&jsLocked=" + (jsSlips === 0) + "&accLocked=" + (accSlips === 0) +
                "&lsLocked=" + (lsSlips === 0) +
                "&wasmLocked=" + wasmHeld + "&allEdited=" + allEdited;
              document.getElementById("out").textContent = q;
              fetch("/multi-engine-probe?" + q).catch(() => {});
            }, 60);
          }
        }, 30);
      }, 550);
    }
  }, 80);
})();
</script></body></html>"""


CE_ULTRA_HTML = """<!doctype html><html><head><meta charset="utf-8"><title>Fable CE Ultra Lab</title></head>
<body><pre id="out">ce-ultra-lab</pre>
<script>
(function() {
  const qs = new URLSearchParams(location.search);
  const tag = qs.get("tag") || "ultra";
  const wMem = new WebAssembly.Memory({ initial: 2 });
  const dv = new DataView(wMem.buffer);
  dv.setInt32(0x40, 100, true);
  dv.setInt32(0x200, -500, true);
  dv.setFloat32(0x204, 33.5, true);
  dv.setInt32(0x208, 7777, true);
  dv.setUint32(0x300, 0x5A3C91E7, true);
  dv.setUint32(0x304, (123456 ^ 0x5A3C91E7) >>> 0, true);
  dv.setUint32(0x400, 0x200, true);
  window.ultraHero = { hp: 100, mana: 50 };
  window.__keepUltra = function() { return wMem.buffer.byteLength + dv.getInt32(0x40, true) + dv.getInt32(0x208, true); };

  function checkStealth() {
    try {
      const noLeak = Object.getOwnPropertyNames(window).every(k => !/^(__fableMem|__fableTimeScale|_mev_|cheat|memscan)/i.test(k));
      const natW = Function.prototype.toString.call(WebAssembly.Memory).indexOf("[native code]") !== -1;
      const natS = Function.prototype.toString.call(Storage.prototype.setItem).indexOf("[native code]") !== -1;
      const natR = Function.prototype.toString.call(Storage.prototype.removeItem).indexOf("[native code]") !== -1;
      return noLeak && natW && natS && natR;
    } catch (_) { return false; }
  }

  let didBump = false;
  let didDamage = false;
  let reported = false;
  function applyHeroDamage() {
    window.ultraHero.hp = window.ultraHero.hp - 25;
  }
  const iv = setInterval(function() {
    const sig = dv.getInt32(0x40, true);
    if (!didBump && sig === 200) {
      didBump = true;
      window.ultraHero.hp = 250;
    }
    if (!didDamage && sig === 300) {
      didDamage = true;
      applyHeroDamage();
      setTimeout(applyHeroDamage, 80);
    }
    const xorDec = ((dv.getUint32(0x304, true) ^ dv.getUint32(0x300, true)) | 0);
    if (!reported && xorDec === 999888) {
      reported = true;
      clearInterval(iv);
      const h50 = [dv.getUint8(0x50), dv.getUint8(0x51), dv.getUint8(0x52), dv.getUint8(0x53)]
        .map(b => b.toString(16).toUpperCase().padStart(2, "0")).join("");
      const q = "tag=" + encodeURIComponent(tag) + "&stealth=" + checkStealth() +
        "&xorDec=" + xorDec + "&hex50=" + h50;
      document.getElementById("out").textContent = q;
      fetch("/ce-ultra-probe?" + q).catch(() => {});
    }
  }, 40);
})();
</script></body></html>"""


CE_APEX_HTML = """<!doctype html><html><head><meta charset="utf-8"><title>Fable CE v68 APEX Lab</title></head>
<body>
<input id="ui-coins" type="text" value="6543" />
<div id="gem-box" data-gems="7788"></div>
<span id="fake-coin-label">6543</span>
<pre id="out">ce-apex-lab</pre>
<script>
(function() {
  const qs = new URLSearchParams(location.search);
  const tag = qs.get("tag") || "apex";
  const wMem = new WebAssembly.Memory({ initial: 2 });
  const dv = new DataView(wMem.buffer);
  dv.setUint32(0x40, 3200000000, true);
  dv.setInt32(0x60, 8832 * 1000, true);
  dv.setFloat64(0x80, 4521.87, true);
  dv.setInt32(0xC0, 55555, true);
  window.apexGame = { uiDrivenCoins: 6543 };
  window.__keepApex = function() { return wMem.buffer.byteLength + dv.getUint32(0x40, true) + dv.getInt32(0xC0, true); };

  const inp = document.getElementById("ui-coins");
  inp.addEventListener("input", function() {
    const n = Number(inp.value);
    if (Number.isFinite(n)) window.apexGame.uiDrivenCoins = n;
  });

  function checkStealth() {
    try {
      const noLeak = Object.getOwnPropertyNames(window).every(k => !/^(__fableMem|__fableTimeScale|_mev_|cheat|memscan)/i.test(k));
      const natW = Function.prototype.toString.call(WebAssembly.Memory).indexOf("[native code]") !== -1;
      const natS = Function.prototype.toString.call(Storage.prototype.setItem).indexOf("[native code]") !== -1;
      return noLeak && natW && natS;
    } catch (_) { return false; }
  }

  let sawClamp = false;
  let reported = false;
  const iv = setInterval(function() {
    if (!sawClamp && dv.getInt32(0xC0, true) === 2147483647) {
      sawClamp = true;
      dv.setUint32(0xC0, 3200000000, true);
    }
    if (!reported && window.apexGame.uiDrivenCoins === 99887) {
      reported = true;
      clearInterval(iv);
      const q = "tag=" + encodeURIComponent(tag) + "&stealth=" + checkStealth() +
        "&sawClamp=" + sawClamp + "&uiCoins=" + window.apexGame.uiDrivenCoins + "&u32Val=" + dv.getUint32(0xC0, true);
      document.getElementById("out").textContent = q;
      fetch("/ce-apex-probe?" + q).catch(() => {});
    }
  }, 40);
})();
</script></body></html>"""


CE_TITAN_HTML = """<!doctype html><html><head><meta charset="utf-8"><title>Fable CE v69 TITAN Lab</title></head>
<body>
<span id="ui-speed-label">12.5</span>
<input id="ro-score" type="text" value="999" readonly />
<pre id="out">ce-titan-lab</pre>
<script>
(function() {
  const qs = new URLSearchParams(location.search);
  const tag = qs.get("tag") || "titan";
  const wMem = new WebAssembly.Memory({ initial: 4 });
  const dv = new DataView(wMem.buffer);
  dv.setUint32(0x100, 0x12345678, true);
  dv.setUint32(0x104, 7, true);
  dv.setFloat32(0x300, -9.81, true);
  let _ms = 12.5;
  window.titanPlayer = {
    pos: { x: 10.5, y: 2.0, z: -4.25 },
    velocity: { x: 12.5, y: 0.0, z: 0.0 },
    gravity: -9.81,
    jumpForce: 14.2,
    get moveSpeed() { return _ms; },
    set moveSpeed(v) { _ms = v; this.velocity.x = v; }
  };
  let _guarded = 500;
  window.protLab = {
    syncCoins: 777666,
    syncCoinsBackup: 777666
  };
  Object.defineProperty(window.protLab, "loopGuardedHp", {
    enumerable: true, configurable: true,
    get() { return _guarded; },
    set(_) { _guarded = 500; }
  });
  window.__keepTitan = function() { return wMem.buffer.byteLength + dv.getUint32(0x100, true) + window.titanPlayer.moveSpeed; };

  function checkStealth() {
    try {
      const noLeak = Object.getOwnPropertyNames(window).every(k => !/^(__fableMem|__fableTimeScale|_mev_|cheat|memscan)/i.test(k));
      const natW = Function.prototype.toString.call(WebAssembly.Memory).indexOf("[native code]") !== -1;
      const natS = Function.prototype.toString.call(Storage.prototype.setItem).indexOf("[native code]") !== -1;
      return noLeak && natW && natS;
    } catch (_) { return false; }
  }

  let reported = false;
  const iv = setInterval(function() {
    if (!reported && window.protLab.syncCoins === 888999 && window.protLab.syncCoinsBackup === 888999) {
      reported = true;
      clearInterval(iv);
      const q = "tag=" + encodeURIComponent(tag) + "&stealth=" + checkStealth() +
        "&moveSpeed=" + window.titanPlayer.moveSpeed + "&syncCoins=" + window.protLab.syncCoins + "&syncBackup=" + window.protLab.syncCoinsBackup;
      document.getElementById("out").textContent = q;
      fetch("/ce-titan-probe?" + q).catch(() => {});
    }
  }, 40);
})();
</script></body></html>"""





FABLE_BENCH_HTML = """<!doctype html><html><head><meta charset="utf-8"><title>Fable Full-Stack Browser Benchmark</title>
<style>
body{font-family:sans-serif;margin:8px}
.row{display:flex;justify-content:space-between;padding:2px 4px;border-bottom:1px solid #eee}
.done{text-decoration:line-through;opacity:.6}
</style></head>
<body>
<div id="app"></div>
<canvas id="c2d" width="320" height="180"></canvas>
<canvas id="glc" width="256" height="256"></canvas>
<pre id="out">running...</pre>
<script>
(function() {
  const qs = new URLSearchParams(location.search);
  const eng = qs.get("eng") || "unknown";
  function benchDom() {
    const app = document.getElementById("app");
    const t0 = performance.now();
    for (let round = 0; round < 6; round++) {
      const frag = document.createDocumentFragment();
      for (let i = 0; i < 120; i++) {
        const d = document.createElement("div");
        d.className = "row";
        d.innerHTML = "<span>Item " + round + "-" + i + "</span><b>" + (i * 3) + "</b>";
        frag.appendChild(d);
      }
      app.appendChild(frag);
      const rows = app.children;
      let hSum = 0;
      for (let i = 0; i < rows.length; i += 2) rows[i].classList.add("done");
      hSum += app.offsetHeight;
      for (let i = rows.length - 1; i >= 0; i--) if (i % 3 === 0) app.removeChild(rows[i]);
      hSum += app.offsetHeight;
      app.textContent = "";
    }
    return +(performance.now() - t0).toFixed(2);
  }
  function benchJs() {
    const t0 = performance.now();
    let acc = 0;
    for (let r = 0; r < 12; r++) {
      const arr = [];
      for (let i = 0; i < 600; i++) arr.push({ id: i, score: ((i * 2654435761) >>> 0) % 10000, tag: "t" + (i & 15) });
      arr.sort((a, b) => a.score - b.score);
      const raw = JSON.stringify(arr);
      const parsed = JSON.parse(raw);
      for (let i = 0; i < parsed.length; i++) acc += parsed[i].score;
    }
    return +(performance.now() - t0).toFixed(2);
  }
  function benchCanvas2d() {
    const cv = document.getElementById("c2d");
    const ctx = cv.getContext("2d");
    const t0 = performance.now();
    for (let f = 0; f < 10; f++) {
      ctx.clearRect(0, 0, 320, 180);
      for (let i = 0; i < 200; i++) {
        ctx.fillStyle = "hsl(" + ((i * 7 + f * 13) % 360) + ",70%,50%)";
        ctx.fillRect((i * 19 + f * 5) % 300, (i * 11 + f * 3) % 160, 18, 14);
      }
      ctx.fillStyle = "#000";
      ctx.fillText("Frame " + f, 10, 20);
    }
    return +(performance.now() - t0).toFixed(2);
  }
  function benchWebGl() {
    const cv = document.getElementById("glc");
    const t0 = performance.now();
    const gl = cv.getContext("webgl2") || cv.getContext("webgl");
    if (!gl) return -1;
    const vs = gl.createShader(gl.VERTEX_SHADER);
    gl.shaderSource(vs, "attribute vec2 p; void main(){ gl_Position=vec4(p,0.0,1.0); }");
    gl.compileShader(vs);
    const fs = gl.createShader(gl.FRAGMENT_SHADER);
    gl.shaderSource(fs, "precision mediump float; uniform vec4 c; void main(){ gl_FragColor=c; }");
    gl.compileShader(fs);
    const pr = gl.createProgram();
    gl.attachShader(pr, vs); gl.attachShader(pr, fs); gl.linkProgram(pr); gl.useProgram(pr);
    const buf = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, buf);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-0.8,-0.8, 0.8,-0.8, 0.0,0.8]), gl.STATIC_DRAW);
    const loc = gl.getAttribLocation(pr, "p");
    gl.enableVertexAttribArray(loc);
    gl.vertexAttribPointer(loc, 2, gl.FLOAT, false, 0, 0);
    const cLoc = gl.getUniformLocation(pr, "c");
    for (let i = 0; i < 120; i++) {
      gl.uniform4f(cLoc, (i % 10) / 10, 0.4, 0.8, 1.0);
      gl.drawArrays(gl.TRIANGLES, 0, 3);
    }
    gl.finish();
    return +(performance.now() - t0).toFixed(2);
  }
  function benchWasm() {
    const t0 = performance.now();
    // Minimal valid WASM module: export func f(n: i32) -> i32 summing 0..n
    const bytes = new Uint8Array([0,97,115,109,1,0,0,0,1,6,1,96,1,127,1,127,3,2,1,0,7,5,1,1,102,0,0,10,38,1,36,1,2,127,65,0,33,1,65,0,33,2,3,64,32,2,32,1,106,33,2,32,1,65,1,106,34,1,32,0,73,13,0,11,32,2,11]);
    const inst = new WebAssembly.Instance(new WebAssembly.Module(bytes));
    let s = 0;
    for (let r = 0; r < 10; r++) s += inst.exports.f(100000);
    return +(performance.now() - t0).toFixed(2);
  }
  setTimeout(function() {
    const domMs = benchDom();
    const jsMs = benchJs();
    const c2dMs = benchCanvas2d();
    const glMs = benchWebGl();
    const wasmMs = benchWasm();
    const totalMs = +(domMs + jsMs + c2dMs + Math.max(0, glMs) + wasmMs).toFixed(2);
    const score = +(10000 / Math.max(1, totalMs)).toFixed(2);
    const q = "eng=" + encodeURIComponent(eng) + "&domMs=" + domMs + "&jsMs=" + jsMs +
      "&c2dMs=" + c2dMs + "&glMs=" + glMs + "&wasmMs=" + wasmMs + "&totalMs=" + totalMs + "&score=" + score;
    document.getElementById("out").textContent = q;
    fetch("/fable-bench-done?" + q).catch(() => {});
  }, 300);
})();
</script></body></html>"""

DEVTOOLS_LAB_HTML = """<!doctype html>
<html lang="en"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Fable DevTools Pro Lab</title>
<style>body{background:#0d1117;color:#e6edf3;font-family:sans-serif} #dt-badge{padding:8px;margin:4px;border:1px solid #30363d}</style>
</head><body>
<h1>Fable DevTools Pro Verification Lab</h1>
<div id="dt-badge" data-tier="gold">Score: 100</div>
<canvas id="dt-cv" width="160" height="60"></canvas>
<script>
  try { localStorage.setItem("dt_lab_key", "orig"); } catch(_) {}
  try { document.cookie = "dt_cookie=ok_v77; path=/"; } catch(_) {}
  function LeakRecord(i){ this.idx = i; this.buf = new Uint8Array(64); }
  window.dtLab = {
    score: 100,
    leaks: [],
    detached: [],
    allocLeak: function(n) {
      for (var i = 0; i < (n || 200); i++) this.leaks.push(new LeakRecord(i));
      for (var d = 0; d < 4; d++) {
        var sp = document.createElement("span");
        sp.textContent = "detached_" + d;
        this.detached.push(sp);
      }
      return this.leaks.length;
    }
  };
  console.log("dt_lab_ready", window.dtLab.score);
  try { fetch("/api/ping?dt=1").catch(function(){}); } catch(_) {}
</script>
</body></html>"""

CE_VALKYRIE_HTML = """<!doctype html><html><head><meta charset="utf-8"><title>Fable CE v72 VALKYRIE Lab</title></head>
<body>
<span id="valk-hud">54321</span>
<canvas id="valk-cv" width="320" height="80"></canvas>
<pre id="out">ce-valkyrie-lab</pre>
<script>
(function() {
  const qs = new URLSearchParams(location.search);
  const tag = qs.get("tag") || "valkyrie";
  window.valkGame = {
    _rawCoins: 5432100,
    _coins: 54321,
    baseAtk: 300,
    bonusAtk: 150,
    totalAtk: 450,
    get rawCoins() { return this._rawCoins; },
    set rawCoins(v) {
      this._rawCoins = v;
      this._coins = Math.floor(v / 100);
      document.getElementById("valk-hud").textContent = String(this._coins);
    },
    get coins() { return this._coins; },
    set coins(v) {
      this._coins = v;
      document.getElementById("valk-hud").textContent = String(v);
    }
  };
  window.valkMap = new Map([["gems", 54321]]);
  const initB64 = { pad: "v".repeat(320), coins: 54321, keep: "valk_ok" };
  try { localStorage.setItem("valk_save", btoa(JSON.stringify(initB64))); } catch (_) {}
  try { localStorage.setItem("valk_uri", encodeURIComponent(JSON.stringify({ gold: 54321, stage: 3 }))); } catch (_) {}
  window.scene = {
    actors: [{ hp: 100, mana: 50, armor: 20, coins: 54321 }],
    decoys: [
      { idx: 0, tag: "d0", coins: 54321 },
      { idx: 1, tag: "d1", coins: 54321 }
    ]
  };
  const ctx = document.getElementById("valk-cv").getContext("2d");
  function drawCanvasScore(n) {
    ctx.clearRect(0, 0, 320, 80);
    ctx.font = "18px monospace";
    ctx.fillText("Score: " + n, 20, 40);
  }
  drawCanvasScore(54321);

  // Real inline Blob Web Worker sending & receiving numeric payload!
  try {
    const wCode = "self.onmessage = function(e) { self.postMessage({ workerScore: (e.data && e.data.physicsCoins) || 54321 }); };";
    const blobUrl = URL.createObjectURL(new Blob([wCode], { type: "application/javascript" }));
    window._valkWorker = new Worker(blobUrl);
    window._valkWorker.postMessage({ physicsCoins: 54321 });
  } catch (_) {}

  function addCoinsGameplay(v) { window.valkGame.coins = v; }
  function updateInventoryMap(v) { window.valkMap.set("gems", v); }
  function saveB64Progress(v) {
    try {
      const o = JSON.parse(atob(localStorage.getItem("valk_save")));
      o.coins = v;
      localStorage.setItem("valk_save", btoa(JSON.stringify(o)));
    } catch (_) {}
  }
  function saveUriProgress(v) {
    try {
      const o = JSON.parse(decodeURIComponent(localStorage.getItem("valk_uri")));
      o.gold = v;
      localStorage.setItem("valk_uri", encodeURIComponent(JSON.stringify(o)));
    } catch (_) {}
  }

  let tick = 0;
  let movedActors = false;
  let reported = false;
  function checkStealth() {
    try {
      const noLeak = Object.getOwnPropertyNames(window).every(k => !/^(__fableMem|__fableTimeScale|_mev_|cheat|memscan)/i.test(k));
      const natS = Function.prototype.toString.call(Storage.prototype.setItem).indexOf("[native code]") !== -1;
      const natC = Function.prototype.toString.call(CanvasRenderingContext2D.prototype.fillText).indexOf("[native code]") !== -1;
      return noLeak && natS && natC;
    } catch (_) { return false; }
  }

  // Periodic loop after 2.4s so initial firstScan & Value-Flow see exact 54321,
  // then tracing & storage freeze traps observe live named game writes!
  setTimeout(function() {
    const iv = setInterval(function() {
      tick++;
      const curVal = (tick % 2 === 1) ? 54322 : 54321;
      addCoinsGameplay(curVal);
      updateInventoryMap(curVal);
      drawCanvasScore(curVal);
      saveB64Progress(curVal);
      saveUriProgress(curVal);
      try {
        const objB = JSON.parse(atob(localStorage.getItem("valk_save")));
        const objU = JSON.parse(decodeURIComponent(localStorage.getItem("valk_uri")));
        if (!movedActors && objB.coins === 999888) {
          movedActors = true;
          window.scene.actors = [];
          window.scene.activeParty = [{ hp: 100, mana: 50, armor: 20, coins: 54321 }];
        }
        if (!reported && objB.coins === 999888 && objB.keep === "valk_ok" && objU.gold === 777555 && objU.stage === 3) {
          reported = true;
          const q = "tag=" + encodeURIComponent(tag) + "&stealth=" + checkStealth() +
            "&b64=" + objB.coins + "&keep=" + objB.keep + "&uri=" + objU.gold;
          document.getElementById("out").textContent = q;
          fetch("/ce-valkyrie-probe?" + q).catch(() => {});
        }
      } catch (_) {}
      if (tick > 60) clearInterval(iv);
    }, 220);
  }, 2800);
})();
</script></body></html>"""

CE_NOVA_HTML = """<!doctype html><html><head><meta charset="utf-8"><title>Fable CE v71 NOVA HTML5 Lab</title></head>
<body>
<nav><span id="nav-count">54321</span></nav>
<div id="root"></div>
<span class="c-a1b2">$54,321</span>
<div class="k9">1.5K</div>
<div id="nova-box" data-nova-power="54321"></div>
<canvas id="nova-cv" width="320" height="80"></canvas>
<pre id="out">ce-nova-lab</pre>
<script>
(function() {
  const qs = new URLSearchParams(location.search);
  const tag = qs.get("tag") || "nova";
  // 1. Large > 600-byte Base64 save (previously skipped by >256B bug!)
  const bigSave = { padding: "p".repeat(480), coins: 54321, level: 7, siblingKeep: "ok_nova" };
  try { localStorage.setItem("big_save_b64", btoa(JSON.stringify(bigSave))); } catch (_) {}
  // 2. URI-encoded JSON save
  try { localStorage.setItem("uri_save", encodeURIComponent(JSON.stringify({ gold: 54321, stage: 3 }))); } catch (_) {}
  // 3. Pre-populated IndexedDB save
  try {
    const req = indexedDB.open("nova_db", 1);
    req.onupgradeneeded = function() {
      const db = req.result;
      if (!db.objectStoreNames.contains("saves")) db.createObjectStore("saves");
    };
    req.onsuccess = function() {
      const db = req.result;
      const tx = db.transaction("saves", "readwrite");
      tx.objectStore("saves").put({ gems: 67890, coins: 54321 }, "slot1");
      tx.oncomplete = function() { db.close(); };
    };
  } catch (_) {}
  // 4. Deep 12-hook React Fiber chain
  let hk = { memoizedState: 54321, next: null };
  for (let d = 0; d < 12; d++) hk = { memoizedState: d, next: hk };
  document.getElementById("root")["__reactFiber$nova"] = { memoizedState: hk, child: null, sibling: null };
  // 5. Heavy wrapper noise (200 decoy copies in __NEXT_DATA__) + real game object
  window.__NEXT_DATA__ = { props: { items: Array.from({ length: 200 }, (_, i) => ({ decoy: 54321, idx: i })) } };
  window.novaGame = { score: 54321 };
  // 6. Canvas2D live score render
  const ctx = document.getElementById("nova-cv").getContext("2d");
  function drawHud() {
    ctx.clearRect(0, 0, 320, 80);
    ctx.font = "18px monospace";
    ctx.fillText("Score: 54,321", 20, 40);
  }
  drawHud();
  setInterval(drawHud, 300);

  function checkStealth() {
    try {
      const noLeak = Object.getOwnPropertyNames(window).every(k => !/^(__fableMem|__fableTimeScale|_mev_|cheat|memscan)/i.test(k));
      const natF = Function.prototype.toString.call(CanvasRenderingContext2D.prototype.fillText).indexOf("[native code]") !== -1;
      const natW = Function.prototype.toString.call(WebAssembly.Memory).indexOf("[native code]") !== -1;
      return noLeak && natF && natW;
    } catch (_) { return false; }
  }

  let reported = false;
  const iv = setInterval(function() {
    try {
      const rawB = localStorage.getItem("big_save_b64");
      const rawU = localStorage.getItem("uri_save");
      if (!rawB || !rawU) return;
      const objB = JSON.parse(atob(rawB));
      const objU = JSON.parse(decodeURIComponent(rawU));
      if (!reported && objB.coins === 888777 && objB.siblingKeep === "ok_nova" && objU.gold === 777666) {
        reported = true;
        clearInterval(iv);
        const q = "tag=" + encodeURIComponent(tag) + "&stealth=" + checkStealth() +
          "&bigB64=" + objB.coins + "&uriGold=" + objU.gold + "&sib=" + objB.siblingKeep;
        document.getElementById("out").textContent = q;
        fetch("/ce-nova-probe?" + q).catch(() => {});
      }
    } catch (_) {}
  }, 50);
})();
</script></body></html>"""

CE_HTML5_HTML = """<!doctype html><html><head><meta charset="utf-8"><title>Fable CE v70 HTML5 Lab</title></head>
<body>
<canvas id="c2d-hud" width="240" height="60"></canvas>
<div id="shadow-host"></div>
<svg width="160" height="40"><text id="svg-score" x="8" y="24">43210</text></svg>
<progress id="xp-bar" value="43210" max="100000"></progress>
<pre id="out">ce-html5-lab</pre>
<script>
(function() {
  const qs = new URLSearchParams(location.search);
  const tag = qs.get("tag") || "html5";
  try {
    const c = document.getElementById("c2d-hud");
    const ctx = c.getContext("2d");
    ctx.fillStyle = "#111"; ctx.fillRect(0, 0, 240, 60);
    ctx.fillStyle = "#0f0"; ctx.font = "20px monospace";
    ctx.fillText("Score: 43210", 10, 35);
  } catch (_) {}
  try {
    const host = document.getElementById("shadow-host");
    const sr = host.attachShadow({ mode: "open" });
    sr.innerHTML = '<input id="sh-gems" type="text" value="43210" />';
  } catch (_) {}
  try {
    localStorage.setItem("b64_save_v1", btoa(JSON.stringify({ coins: 43210, level: 9 })));
  } catch (_) {}
  window.gdjs = { runtime: { gold: 43210 } };

  function checkStealth() {
    try {
      const noLeak = Object.getOwnPropertyNames(window).every(k => !/^(__fableMem|__fableTimeScale|_mev_|cheat|memscan)/i.test(k));
      const natW = Function.prototype.toString.call(WebAssembly.Memory).indexOf("[native code]") !== -1;
      const natC = Function.prototype.toString.call(CanvasRenderingContext2D.prototype.fillText).indexOf("[native code]") !== -1;
      return noLeak && natW && natC;
    } catch (_) { return false; }
  }

  let reported = false;
  const iv = setInterval(function() {
    if (reported) return;
    try {
      const raw = localStorage.getItem("b64_save_v1") || "";
      const dec = JSON.parse(atob(raw));
      if (dec && dec.coins === 999777 && dec.level === 9) {
        reported = true;
        clearInterval(iv);
        const q = "tag=" + encodeURIComponent(tag) + "&stealth=" + checkStealth() + "&b64Coins=" + dec.coins + "&level=" + dec.level;
        document.getElementById("out").textContent = q;
        fetch("/ce-html5-probe?" + q).catch(() => {});
      }
    } catch (_) {}
  }, 60);
})();
</script></body></html>"""

class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass
    def do_GET(self):
        parsed = urllib.parse.urlsplit(self.path)
        p = parsed.path
        if p == "/index.html" or p == "/":
            self._send(200, "text/html; charset=utf-8", INDEX_HTML.encode())
        elif p == "/style.css":
            self._send(200, "text/css; charset=utf-8", STYLE_CSS.encode())
        elif p == "/app.js":
            self._send(200, "application/javascript; charset=utf-8", APP_JS.encode())
        elif p == "/logo.png":
            self._send(200, "image/png", MIN_PNG)
        elif p == "/font.woff2":
            self._send(200, "font/woff2", MIN_WOFF2)
        elif p == "/module.wasm":
            self._send(200, "application/wasm", MIN_WASM)
        elif p == "/api/data.json":
            self._send(200, "application/json", json.dumps({"ok": True, "items": [1, 2, 3], "engine": "fable"}).encode())
        elif p == "/dynamic/extra.json":
            self._send(200, "application/json", json.dumps({"dynamic": True, "ts": 56}).encode())
        elif p == "/privacy.html":
            hdrs = {k.lower(): v for k, v in self.headers.items()}
            print(f"REQ_PRIVACY path={self.path} gpc={hdrs.get('sec-gpc','')} dnt={hdrs.get('dnt','')} xff={hdrs.get('x-forwarded-for','')}", flush=True)
            self._send(200, "text/html; charset=utf-8", PRIVACY_HTML.encode())
        elif p == "/cookie-set":
            print("REQ_COOKIE_SET", flush=True)
            body = b"<html><body>Cookie set</body></html>"
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Set-Cookie", "fable_persist=ok_v56; Path=/; Max-Age=86400; SameSite=Lax")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif p == "/speed.html":
            qs = urllib.parse.parse_qs(parsed.query)
            tag = qs.get("tag", ["run"])[0]
            import time
            print(f"SPEED_START tag={tag} ts={time.monotonic():.3f}", flush=True)
            self._send(200, "text/html; charset=utf-8", SPEED_HTML.encode())
        elif p == "/xorigin-unity.html":
            self._send(200, "text/html; charset=utf-8", XORIGIN_HOST_HTML.encode())
        elif p == "/unity-frame.html":
            self._send(200, "text/html; charset=utf-8", UNITY_IFRAME_HTML.encode())
        elif p == "/xorigin-probe":
            print(f"XORIGIN_UNITY_PROBE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/mem.html":
            self._send(200, "text/html; charset=utf-8", MEM_HTML.encode())
        elif p == "/multi-engine-lab.html":
            self._send(200, "text/html; charset=utf-8", MULTI_ENGINE_HTML.encode())
        elif p == "/multi-engine-probe":
            print(f"MULTI_ENGINE_PROBE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/ce-ultra-lab.html":
            self._send(200, "text/html; charset=utf-8", CE_ULTRA_HTML.encode())
        elif p == "/ce-ultra-probe":
            print(f"CE_ULTRA_PROBE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/ce-apex-lab.html":
            self._send(200, "text/html; charset=utf-8", CE_APEX_HTML.encode())
        elif p == "/ce-apex-probe":
            print(f"CE_APEX_PROBE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/ce-titan-lab.html":
            self._send(200, "text/html; charset=utf-8", CE_TITAN_HTML.encode())
        elif p == "/ce-titan-probe":
            print(f"CE_TITAN_PROBE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/ce-html5-lab.html":
            self._send(200, "text/html; charset=utf-8", CE_HTML5_HTML.encode())
        elif p == "/ce-html5-probe":
            print(f"CE_HTML5_PROBE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/ce-nova-lab.html":
            self._send(200, "text/html; charset=utf-8", CE_NOVA_HTML.encode())
        elif p == "/ce-nova-probe":
            print(f"CE_NOVA_PROBE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/ce-valkyrie-lab.html":
            self._send(200, "text/html; charset=utf-8", CE_VALKYRIE_HTML.encode())
        elif p == "/ce-valkyrie-probe":
            print(f"CE_VALKYRIE_PROBE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/devtools-lab.html":
            self._send(200, "text/html; charset=utf-8", DEVTOOLS_LAB_HTML.encode())
        elif p == "/fable-bench.html":
            self._send(200, "text/html; charset=utf-8", FABLE_BENCH_HTML.encode())
        elif p == "/fable-bench-done":
            print(f"FABLE_BENCH_DONE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/mem-probe":
            print(f"MEM_PROBE q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/speed-done":
            qs = urllib.parse.parse_qs(parsed.query)
            tag = qs.get("tag", ["run"])[0]
            import time
            print(f"SPEED_DONE tag={tag} ts={time.monotonic():.3f} q={parsed.query}", flush=True)
            self._send(200, "application/json", b'{"ok":true}')
        elif p == "/cookie-check":
            ck = self.headers.get("Cookie", "")
            ok = "fable_persist=ok_v56" in ck
            print(f"REQ_COOKIE_CHECK ok={ok} cookie={ck}", flush=True)
            self._send(200, "text/html; charset=utf-8", f"<html><body>COOKIE_PERSIST={ok}</body></html>".encode())
        else:
            self._send(404, "text/plain", b"not found")
    def _send(self, code, ctype, data):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

import threading
class ReusableThreadingServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
srv18081 = ReusableThreadingServer(("127.0.0.1", 18081), Handler)
threading.Thread(target=srv18081.serve_forever, daemon=True).start()
with ReusableThreadingServer(("127.0.0.1", 18080), Handler) as httpd:
    print("TEST_SERVER_READY 18080+18081", flush=True)
    httpd.serve_forever()
PYSRV

python3 "$ART/test_server.py" > "$ART/server.log" 2>&1 &
SRV_PID=$!
sleep 1

log "Enabling KVM"
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
sudo udevadm control --reload-rules && sudo udevadm trigger --name-match=kvm

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
export PATH="$SDK/cmdline-tools/latest/bin:$SDK/emulator:$SDK/platform-tools:$PATH"
export ANDROID_SDK_ROOT="$SDK" ANDROID_HOME="$SDK"
export ANDROID_USER_HOME="$HOME/.android" ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"

yes | sdkmanager --licenses > "$ART/licenses.log" 2>&1 || true
AVD_OK=""
for IMG in "system-images;android-34;google_apis;x86_64" "system-images;android-33;google_apis;x86_64" "system-images;android-34;default;x86_64"; do
  log "Installing $IMG"
  timeout 360 sdkmanager --install "$IMG" "emulator" "platform-tools" >> "$ART/sdkmanager.log" 2>&1 || true
  IMG_DIR="$SDK/$(echo "$IMG" | tr ';' '/')"
  if [ ! -d "$IMG_DIR" ]; then
    sudo -E env "PATH=$PATH" timeout 300 sdkmanager --install "$IMG" "emulator" >> "$ART/sdkmanager.log" 2>&1 || true
    sudo chown -R "$(id -u):$(id -g)" "$SDK" >/dev/null 2>&1 || true
  fi
  echo no | avdmanager create avd -n fable -k "$IMG" --force >> "$ART/avdmanager.log" 2>&1 || true
  if { emulator -list-avds 2>/dev/null; avdmanager list avd -c 2>/dev/null; } | grep -qx fable; then AVD_OK="$IMG"; break; fi
done
if [ -z "$AVD_OK" ]; then
  { echo "HOOK-RESULT $VERSION FAILED: no AVD"; tail -n 30 "$ART/sdkmanager.log"; } > "$REPORT"
  post "$REPORT"; kill "$SRV_PID" >/dev/null 2>&1 || true; exit 1
fi

./gradlew --stop >/dev/null 2>&1 || true
adb start-server >/dev/null 2>&1 || true

BOOTED=""
EMU_PID=""
GPU_USED=""
for GPU_MODE in lavapipe swangle_indirect; do
  log "Booting emulator with -gpu $GPU_MODE"
  : > "$ART/emulator.log"
  emulator -avd fable -no-window -no-audio -no-boot-anim -no-snapshot -gpu "$GPU_MODE" \
    -camera-back none -camera-front none -memory 4096 -cores 4 > "$ART/emulator.log" 2>&1 &
  EMU_PID=$!
  timeout 180 adb wait-for-device || true
  for i in $(seq 1 120); do
    kill -0 "$EMU_PID" 2>/dev/null || break
    if [ "$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
      BOOTED="1"; GPU_USED="$GPU_MODE"; break
    fi
    sleep 2
  done
  [ "$BOOTED" = "1" ] && kill -0 "$EMU_PID" 2>/dev/null && break
  kill "$EMU_PID" >/dev/null 2>&1 || true; sleep 2
done

if [ "$BOOTED" != "1" ]; then
  { echo "HOOK-RESULT $VERSION FAILED: emulator did not boot"; tail -n 60 "$ART/emulator.log"; } > "$REPORT"
  post "$REPORT"; kill "$SRV_PID" >/dev/null 2>&1 || true; exit 1
fi

adb shell settings put global window_animation_scale 0 || true
adb shell settings put global transition_animation_scale 0 || true
adb shell settings put global animator_duration_scale 0 || true
adb shell input keyevent 82 || true
adb reverse tcp:18080 tcp:18080 || true
adb reverse tcp:18081 tcp:18081 || true
for _bw in 1 2 3 4 5; do
  adb shell pm path android >/dev/null 2>&1 && break
  sleep 2
done
sleep 10

if ! timeout 240 adb install -r -g "$APK_X86_DBG" > "$ART/install.log" 2>&1; then
  { echo "HOOK-RESULT $VERSION FAILED: adb install"; cat "$ART/install.log"; } > "$REPORT"
  post "$REPORT"; kill "$EMU_PID" "$SRV_PID" >/dev/null 2>&1 || true; exit 1
fi

shot() {
  timeout 15 adb exec-out screencap -p > "$ART/$1.png" 2>/dev/null || return
  if command -v convert >/dev/null 2>&1; then
    convert "$ART/$1.png" -resize 360x -quality 60 "$ART/$1.jpg" 2>/dev/null
    { echo "HOOK-SHOT $VERSION $1"; base64 -w 76 "$ART/$1.jpg"; } > "$ART/$1.shot"
    post "$ART/$1.shot"
  fi
}
alive() { adb shell pidof "$PKG" 2>/dev/null | tr -d '\r'; }

STEPS="\n- Dust JVM handshake, planner and schema tests: $DUST_JVM"
STEP_FAIL=0
step() {
  local pid; pid="$(alive)"
  if [ -n "$pid" ]; then
    STEPS="${STEPS}\n- $1: PASS (pid=${pid})"
  else
    STEPS="${STEPS}\n- $1: FAIL (NOT RUNNING)"
    STEP_FAIL=1
  fi
}

# Exercise only the local, non-networked test class on the same installed debug APK.
DUST_TEST="FAIL"
if ./gradlew :app:assembleDebugAndroidTest -Pfable.abis=x86_64 -q > "$ART/dust-test-build.log" 2>&1; then
  DUST_APK="$(find app/build/outputs/apk/androidTest/debug -name '*.apk' ! -name '*arm64*' -print -quit)"
  if [ -f "$DUST_APK" ] && timeout 90 adb install -r -t "$DUST_APK" >"$ART/dust-install.log" 2>&1; then
    timeout 90 adb shell am instrument -w -e class com.fable.browser.mcp.LiveInputTest "$PKG.test/com.fable.browser.HiltTestRunner" > "$ART/dust-input.log" 2>&1
    if grep -q 'OK (5 tests)' "$ART/dust-input.log"; then DUST_TEST="PASS"; fi
  fi
fi
if [ "$DUST_TEST" != PASS ]; then
  { echo "DUST-INPUT $VERSION failed"; grep -E -m 15 '(^e:|Could not resolve |^FAILURE|^Execution failed)' "$ART/dust-test-build.log" || true
    tail -n 24 "$ART/dust-test-build.log"; test ! -f "$ART/dust-install.log" || tail -n 5 "$ART/dust-install.log"
    test ! -f "$ART/dust-input.log" || tail -n 40 "$ART/dust-input.log"; } > "$ART/dust-failure.md"
  post "$ART/dust-failure.md"
else
  { echo "DUST-INPUT $VERSION PASS"; tail -n 5 "$ART/dust-input.log"; } > "$ART/dust-success.md"
  post "$ART/dust-success.md"
fi
adb shell am force-stop "$PKG" || true
STEPS="${STEPS}\n- Native Dust input instrumentation (5 cases): $DUST_TEST"

adb logcat -c

log "Phase 1: Cold & Warm Launch Benchmark"
timeout 90 adb shell am start -W -n "$ACT" > "$ART/cold-start-1.txt" 2>&1
sleep 14; step "cold start #1 (new tab)"; shot 1-cold-start
adb shell am start -n "$ACT" --ez fable_test_perf_hud true >/dev/null 2>&1 || true
sleep 2

log "Phase 2: Multi-Asset Page Load (GeckoView & Blink Combined)"
adb shell dumpsys gfxinfo "$PKG" reset >/dev/null 2>&1 || true
timeout 90 adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:18080/index.html" -n "$ACT" >> "$ART/nav.txt" 2>&1
sleep 14; step "load local multi-asset page (GeckoView)"; shot 2-gecko-page

timeout 90 adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:18080/index.html" --ez fable_hybrid true -n "$ACT" >> "$ART/nav.txt" 2>&1
sleep 14; step "load local multi-asset page (Blink Combined)"; shot 3-blink-page
adb shell am start -n "$ACT" --ez fable_perf_dump true >/dev/null 2>&1 || true
sleep 2
adb shell dumpsys gfxinfo "$PKG" > "$ART/gfxinfo.txt" 2>/dev/null || true
adb shell am start -n "$ACT" --ez fable_test_perf_hud false >/dev/null 2>&1 || true
sleep 1

log "Phase 2b: Full-Stack Browser Benchmark (DOM/JS/Canvas2D/WebGL/WASM on GeckoView & Blink) + Tab Switch + Memory Trim + Speedometer 3.1"
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/fable-bench.html?eng=gecko' --ez fable_reuse_tab true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 7; step "FableBench full-stack benchmark (GeckoView)"
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/fable-bench.html?eng=blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 7; step "FableBench full-stack benchmark (Blink x Gecko)"

# Open 2 extra Blink tabs, then trigger TRIM_MEMORY_RUNNING_CRITICAL and verify background Blink eviction!
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/index.html?bg=1' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 3
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/index.html?bg=2' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 3
adb shell am start -n "$ACT" --ez fable_test_tab_switch true >/dev/null 2>&1 || true
sleep 4; step "multi-tab switching latency benchmark"
adb shell am start -n "$ACT" --ez fable_test_mem_trim true >/dev/null 2>&1 || true
sleep 2; step "background Blink WebView trim & eviction self-check"

# Live Speedometer 3.1 public benchmark on Blink x Gecko (official focused suites so it completes with real score on software lavapipe!)
adb shell am start -n "$ACT" --ez fable_test_speedometer true --es fable_test_speedometer_url "https://browserbench.org/Speedometer3.1/?suites=TodoMVC-JavaScript-ES6-Webpack-Complex-DOM,TodoMVC-React-Complex-DOM,Charts-chartjs&iterationCount=3&startAutomatically=true" >/dev/null 2>&1 || true
sleep 72; step "Speedometer 3.1 live benchmark (Blink x Gecko)"
adb shell dumpsys gfxinfo "$PKG" > "$ART/gfxinfo.txt" 2>/dev/null || true

log "Phase 3: Privacy ON vs OFF Verification"
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/privacy.html?utm_source=ci_on&fbclid=abc123&keep=1' -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 12; step "privacy ON probe (GeckoView)"
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/privacy.html?utm_source=ci_blink_on&fbclid=xyz&keep=2' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 12; step "privacy ON probe (Blink Combined)"; shot 4-privacy-on

adb shell am start -n "$ACT" --ez fable_test_adblock false >/dev/null 2>&1 || true
sleep 3
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/privacy.html?utm_source=ci_off&keep=3' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 12; step "privacy OFF probe (verifying optional toggles)"
adb shell am start -n "$ACT" --ez fable_test_adblock true >/dev/null 2>&1 || true
sleep 2

log "Phase 4: Zero-Mutation Full Page Code ZIP Collector"
adb shell ls /sdcard/Download > "$ART/dl-before-code.txt" 2>/dev/null || true
timeout 90 adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:18080/index.html" -n "$ACT" >> "$ART/nav.txt" 2>&1
sleep 12
adb shell am start -n "$ACT" --ez fable_save_page_code true >/dev/null 2>&1 || true
sleep 25; shot 5-after-page-code
adb shell ls /sdcard/Download > "$ART/dl-after-code.txt" 2>/dev/null || true
CODE_ZIP="$(comm -13 <(sort "$ART/dl-before-code.txt") <(sort "$ART/dl-after-code.txt") | tr -d '\r' | grep -i '\.zip$' | head -n 1)"
CODE_ZIP_REPORT="NO ZIP CREATED"
if [ -n "$CODE_ZIP" ]; then
  adb pull "/sdcard/Download/$CODE_ZIP" "$ART/page-code.zip" >/dev/null 2>&1 || true
  CODE_ZIP_REPORT="$(python3 - "$ART/page-code.zip" <<'PYZIP'
import json, sys, zipfile
try:
    z = zipfile.ZipFile(sys.argv[1])
    names = z.namelist()
    man = json.loads(z.read("capture-manifest.json").decode()) if "capture-manifest.json" in names else {}
    has_js = any(n.endswith(".js") for n in names)
    has_css = any(n.endswith(".css") for n in names)
    has_png = any(n.endswith(".png") for n in names)
    has_wasm = any(n.endswith(".wasm") for n in names)
    has_json = any("data.json" in n for n in names)
    has_har = any(n.endswith(".har") for n in names)
    has_ls = any("local-storage.json" in n for n in names)
    has_journal = "capture-journal.jsonl" in names
    tot = sum(i.file_size for i in z.infolist())
    print(f"OK {len(names)} files ({tot//1024}KB) schema={man.get('schema')} status={man.get('status')} zeroMut={man.get('zeroMutation')} cookies={man.get('containsSensitiveData')} js={has_js} css={has_css} png={has_png} wasm={has_wasm} api={has_json} har={has_har} ls={has_ls} journal={has_journal}")
except Exception as e:
    print(f"BAD ZIP: {e}")
PYZIP
)"
fi
step "zero-mutation full page ZIP ($CODE_ZIP_REPORT)"

log "Phase 5: Controllable Live Memory Snapshot (Start -> Pause -> Resume -> Stop & Save)"
adb shell ls /sdcard/Download > "$ART/dl-before-snap.txt" 2>/dev/null || true
timeout 90 adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:18080/index.html" --ez fable_hybrid true -n "$ACT" >> "$ART/nav.txt" 2>&1
sleep 10
adb shell am start -n "$ACT" --ez fable_start_snapshot true >/dev/null 2>&1 || true
sleep 6; shot 6-snap-capturing
adb shell am start -n "$ACT" --ez fable_pause_capture true >/dev/null 2>&1 || true
sleep 3; shot 7-snap-paused
adb shell am start -n "$ACT" --ez fable_resume_capture true >/dev/null 2>&1 || true
sleep 3
adb shell am start -n "$ACT" --ez fable_stop_capture true >/dev/null 2>&1 || true
sleep 14; shot 8-snap-saved
adb shell ls /sdcard/Download > "$ART/dl-after-snap.txt" 2>/dev/null || true
SNAP_ZIP="$(comm -13 <(sort "$ART/dl-before-snap.txt") <(sort "$ART/dl-after-snap.txt") | tr -d '\r' | grep -i '\.zip$' | head -n 1)"
SNAP_ZIP_REPORT="NO SNAPSHOT ZIP CREATED"
if [ -n "$SNAP_ZIP" ]; then
  adb pull "/sdcard/Download/$SNAP_ZIP" "$ART/snapshot.zip" >/dev/null 2>&1 || true
  SNAP_ZIP_REPORT="$(python3 - "$ART/snapshot.zip" <<'PYSNAP'
import json, sys, zipfile
try:
    z = zipfile.ZipFile(sys.argv[1])
    names = set(z.namelist())
    man = json.loads(z.read("capture-manifest.json").decode()) if "capture-manifest.json" in names else {}
    l11 = man.get("level11", {})
    req = [
        "memory/l1-js-heap-graph.json",
        "memory/l2-dom-and-ui.json",
        "memory/l3-binary-buffers.json",
        "memory/l4-storage-and-origin.json",
        "memory/l5-descriptors-and-prototypes.json",
        "memory/l6-wasm-inventory.json",
        "memory/l7-workers-and-realms.json",
        "memory/l8-graphics-and-media.json",
        "memory/l9-network-and-protocols.json",
        "memory/l10-provenance-and-timeline.json",
        "native/l11-process-procfs-start.json",
        "native/l11-process-procfs-end.json",
        "native/l11-process-delta.json",
        "native/l11-android-memory-and-processes.json",
        "native/l10-heap-index-cpp20.json",
        "capture-journal.jsonl",
    ]
    missing = [r for r in req if r not in names]
    l1 = json.loads(z.read("memory/l1-js-heap-graph.json").decode()) if "memory/l1-js-heap-graph.json" in names else {}
    p_end = json.loads(z.read("native/l11-process-procfs-end.json").decode()) if "native/l11-process-procfs-end.json" in names else {}
    a_end = json.loads(z.read("native/l11-android-memory-and-processes.json").decode()) if "native/l11-android-memory-and-processes.json" in names else {}
    integ = l1.get("customGlobals", {}).get("__fableTestIntegrity")
    vmas = p_end.get("vmaSummary", {}).get("totalRegions", 0)
    procs = len(a_end.get("appAndChildProcesses", []))
    tot = sum(i.file_size for i in z.infolist())
    if missing or integ != "UNTOUCHED_ORIGINAL_CODE" or vmas <= 0:
        print(f"BAD SNAPSHOT L11 missing={missing} integ={integ} vmas={vmas}")
    else:
        print(f"OK {len(names)} files ({tot//1024}KB) schema={man.get('schema')} maxL={l11.get('maxLevelReached')} layers={len(l11.get('layersCaptured', []))} status={man.get('status')} continuous={man.get('continuous')} zeroMut={man.get('zeroMutation')} integ=OK cpp20={l11.get('nativeCpp20LibraryLoaded')} vmas={vmas} procs={procs} timeline={l11.get('timelineSamples')}")
except Exception as e:
    print(f"BAD SNAPSHOT ZIP: {e}")
PYSNAP
)"
fi
step "controllable live snapshot Pause/Resume/Stop Blink L11 ($SNAP_ZIP_REPORT)"

log "Phase 5B: GeckoView Level 11 Live Memory Snapshot (wrappedJSObject + C++20 Procfs + SpiderMonkey RDP + TLS)"
adb shell ls /sdcard/Download > "$ART/dl-before-gecko-snap.txt" 2>/dev/null || true
timeout 90 adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:18080/index.html" --ez fable_reuse_tab true --ez fable_hybrid false -n "$ACT" >> "$ART/nav.txt" 2>&1
sleep 10
adb shell am start -n "$ACT" --ez fable_start_snapshot true >/dev/null 2>&1 || true
sleep 8
adb shell am start -n "$ACT" --ez fable_stop_capture true >/dev/null 2>&1 || true
sleep 14
adb shell ls /sdcard/Download > "$ART/dl-after-gecko-snap.txt" 2>/dev/null || true
GECKO_SNAP_ZIP="$(comm -13 <(sort "$ART/dl-before-gecko-snap.txt") <(sort "$ART/dl-after-gecko-snap.txt") | tr -d '\r' | grep -i '\.zip$' | head -n 1)"
GECKO_SNAP_REPORT="NO GECKO SNAPSHOT ZIP CREATED"
if [ -n "$GECKO_SNAP_ZIP" ]; then
  adb pull "/sdcard/Download/$GECKO_SNAP_ZIP" "$ART/gecko-snapshot.zip" >/dev/null 2>&1 || true
  GECKO_SNAP_REPORT="$(python3 - "$ART/gecko-snapshot.zip" <<'PYGSNAP'
import json, sys, zipfile
try:
    z = zipfile.ZipFile(sys.argv[1])
    names = set(z.namelist())
    man = json.loads(z.read("capture-manifest.json").decode()) if "capture-manifest.json" in names else {}
    l11 = man.get("level11", {})
    req = [
        "memory/l1-js-heap-graph.json",
        "memory/l2-dom-and-ui.json",
        "memory/l3-binary-buffers.json",
        "memory/l4-storage-and-origin.json",
        "memory/l5-descriptors-and-prototypes.json",
        "memory/l6-wasm-inventory.json",
        "memory/l7-workers-and-realms.json",
        "memory/l8-graphics-and-media.json",
        "memory/l9-network-and-protocols.json",
        "memory/l10-provenance-and-timeline.json",
        "native/l11-process-procfs-start.json",
        "native/l11-process-procfs-end.json",
        "native/l11-process-delta.json",
        "native/l11-android-memory-and-processes.json",
        "native/l11-gecko-rdp-spidermonkey.json",
        "native/l10-heap-index-cpp20.json",
    ]
    missing = [r for r in req if r not in names]
    l1 = json.loads(z.read("memory/l1-js-heap-graph.json").decode()) if "memory/l1-js-heap-graph.json" in names else {}
    rdp = json.loads(z.read("native/l11-gecko-rdp-spidermonkey.json").decode()) if "native/l11-gecko-rdp-spidermonkey.json" in names else {}
    p_end = json.loads(z.read("native/l11-process-procfs-end.json").decode()) if "native/l11-process-procfs-end.json" in names else {}
    integ = l1.get("customGlobals", {}).get("__fableTestIntegrity")
    vmas = p_end.get("vmaSummary", {}).get("totalRegions", 0)
    rdp_ok = rdp.get("ok", False)
    rdp_src = rdp.get("spiderMonkeySourcesCount", 0)
    rdp_census = "census" in rdp.get("spiderMonkeyMemory", {})
    tot = sum(i.file_size for i in z.infolist())
    if missing or integ != "UNTOUCHED_ORIGINAL_CODE" or vmas <= 0:
        print(f"BAD GECKO L11 missing={missing} integ={integ} vmas={vmas} rdp_ok={rdp_ok}")
    else:
        print(f"OK {len(names)} files ({tot//1024}KB) layers={len(l11.get('layersCaptured', []))} zeroMut={man.get('zeroMutation')} integ=OK vmas={vmas} rdp_ok={rdp_ok} rdp_sources={rdp_src} rdp_census={rdp_census} tls={'devtools/tls-and-connections.json' in names}")
except Exception as e:
    print(f"BAD GECKO SNAPSHOT ZIP: {e}")
PYGSNAP
)"
fi
step "GeckoView Level 11 snapshot ($GECKO_SNAP_REPORT)"

log "Phase 6: Website Speed Control v58 (OFF -> 0.1x -> 3.5x -> Live Blink no-refresh -> 300x -> OFF + stealth)"
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/speed.html?tag=off_blink&ms=300' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 5; step "speed OFF zero-load (Blink)"

# Start Blink page while speed is OFF, then turn ON 10x LIVE without refreshing!
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/speed.html?tag=off_to_live_blink&ms=2000&after_off=1' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --ez fable_test_timescale true --ei fable_test_timescale_tenths 100 >/dev/null 2>&1 || true
sleep 4; step "speed OFF->10x LIVE no-refresh (Blink)"

adb shell am start -n "$ACT" --ez fable_test_timescale true --ei fable_test_timescale_tenths 1 >/dev/null 2>&1 || true
sleep 3
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/speed.html?tag=slow_gecko&ms=200' -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 7; step "speed 0.1x slow (GeckoView)"
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/speed.html?tag=slow_blink&ms=200' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 7; step "speed 0.1x slow (Blink)"; shot 8b-speed-01x

# Exact fractional 3.5x (35 tenths) in Blink Combined
adb shell am start -n "$ACT" --ez fable_test_timescale true --ei fable_test_timescale_tenths 35 >/dev/null 2>&1 || true
sleep 3
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/speed.html?tag=exact35_blink&ms=3500' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 5; step "speed 3.5x exact (Blink)"

# LIVE no-refresh test in Blink x Gecko: load 8000ms timer at 0.1x (would take 80s!), then switch LIVE to 300x WITHOUT reloading!
adb shell am start -n "$ACT" --ez fable_test_timescale true --ei fable_test_timescale_tenths 1 >/dev/null 2>&1 || true
sleep 2
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/speed.html?tag=live_blink_noreload&ms=8000' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --ez fable_test_timescale true --ei fable_test_timescale_tenths 3000 >/dev/null 2>&1 || true
sleep 4; step "speed LIVE 0.1x->300x no-refresh (Blink)"

# Max 300x on fresh GeckoView & Blink pages
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/speed.html?tag=turbo300_gecko&ms=5000' -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 5; step "speed 300x max 5s timer (GeckoView)"
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/speed.html?tag=turbo300_blink&ms=5000' --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 5; step "speed 300x max 5s timer (Blink)"

adb shell am start -n "$ACT" --ez fable_test_timescale false --ei fable_test_timescale_tenths 10 >/dev/null 2>&1 || true
sleep 3
timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/speed.html?tag=off_after_gecko&ms=200' -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 5; step "speed back OFF unloaded (GeckoView)"


log "Phase 6a: .fable Encrypted Backup & Restore E2E + Mobile DevTools Pro Verification"
adb shell am start -n "$ACT" --ez fable_test_backup_selfcheck true >/dev/null 2>&1 || true
sleep 6; step ".fable encrypted backup & restore E2E self-check"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/devtools-lab.html?eng=gecko' --ez fable_reuse_tab true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_devtools dt_gecko >/dev/null 2>&1 || true
sleep 6; step "Mobile DevTools Pro (ZeroFootprint+ShadowPreview+Rollback+DOM+Cpp20Heap+11Panels, GeckoView)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/devtools-lab.html?eng=blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_devtools dt_blink >/dev/null 2>&1 || true
sleep 6; step "Mobile DevTools Pro (ZeroFootprint+ShadowPreview+Rollback+DOM+Cpp20Heap+11Panels, Blink x Gecko)"

log "Phase 6b: Memory Engine CE (Native C++ + GeckoView + Blink x Gecko + Ultra + APEX + v69 TITAN + Stealth)"
adb shell am start -n "$ACT" --ez fable_test_mem_toggle true >/dev/null 2>&1 || true
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck native >/dev/null 2>&1 || true
sleep 3; step "memory engine native C++ self-scan & write"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/mem.html?tag=mem_gecko' --ez fable_reuse_tab true --ez fable_close_other_tabs true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck page_gecko >/dev/null 2>&1 || true
sleep 5; step "memory engine GeckoView WASM+JS scan & write"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/mem.html?tag=mem_blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck page_blink >/dev/null 2>&1 || true
sleep 5; step "memory engine Blink x Gecko WASM+JS scan & write"


timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/xorigin-unity.html?eng=gecko' --ez fable_reuse_tab true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 3
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck xorigin_gecko --es fable_test_mem_query "4,976,216" --es fable_test_mem_write "9999999" >/dev/null 2>&1 || true
sleep 7; step "memory engine cross-origin 48MB Unity WASM iframe (GeckoView)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/xorigin-unity.html?eng=blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 3
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck xorigin_blink --es fable_test_mem_query "4,976,216" --es fable_test_mem_write "9999999" >/dev/null 2>&1 || true
sleep 7; step "memory engine cross-origin 48MB Unity WASM iframe (Blink x Gecko)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/multi-engine-lab.html?tag=multi_gecko' --ez fable_reuse_tab true --ez fable_close_other_tabs true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck multi_gecko --es fable_test_mem_mode multi_freeze --es fable_test_mem_query "777111" --es fable_test_mem_write "888222" --ei fable_test_mem_timeout_sec 25 >/dev/null 2>&1 || true
sleep 7; step "memory engine ALL-IN-ONE multi-engine + Titanium Freeze (GeckoView)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/multi-engine-lab.html?tag=multi_blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck multi_blink --es fable_test_mem_mode multi_freeze --es fable_test_mem_query "777111" --es fable_test_mem_write "888222" --ei fable_test_mem_timeout_sec 25 >/dev/null 2>&1 || true
sleep 7; step "memory engine ALL-IN-ONE multi-engine + Titanium Freeze (Blink x Gecko)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-ultra-lab.html?tag=ultra_gecko' --ez fable_reuse_tab true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck ultra_gecko --es fable_test_mem_mode ultra_ce >/dev/null 2>&1 || true
sleep 11; step "memory engine v65 ULTRA (Group+XOR+Ptr+HexWrite+Trace+Table+NextFix, GeckoView)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-ultra-lab.html?tag=ultra_blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck ultra_blink --es fable_test_mem_mode ultra_ce >/dev/null 2>&1 || true
sleep 8; step "memory engine v65 ULTRA (Group+XOR+Ptr+HexWrite+Trace+Table+NextFix, Blink x Gecko)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-apex-lab.html?tag=apex_gecko' --ez fable_reuse_tab true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck apex_gecko --es fable_test_mem_mode apex_ce >/dev/null 2>&1 || true
sleep 11; step "memory engine v68 APEX (u32+OverflowGuard+Retype+x1000+f64rnd+UiAuth, GeckoView)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-apex-lab.html?tag=apex_blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck apex_blink --es fable_test_mem_mode apex_ce >/dev/null 2>&1 || true
sleep 9; step "memory engine v68 APEX (u32+OverflowGuard+Retype+x1000+f64rnd+UiAuth, Blink x Gecko)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-titan-lab.html?tag=titan_gecko' --ez fable_reuse_tab true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck titan_gecko --es fable_test_mem_mode titan_ce >/dev/null 2>&1 || true
sleep 12; step "memory engine v69 TITAN (Physics+Vectors+Probe+Protection+Split64+LinkedSync, GeckoView)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-titan-lab.html?tag=titan_blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck titan_blink --es fable_test_mem_mode titan_ce >/dev/null 2>&1 || true
sleep 10; step "memory engine v69 TITAN (Physics+Vectors+Probe+Protection+Split64+LinkedSync, Blink x Gecko)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-html5-lab.html?tag=html5_gecko' --ez fable_reuse_tab true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck html5_gecko --es fable_test_mem_mode html5_ce >/dev/null 2>&1 || true
sleep 8; step "memory engine v70 HTML5 (Canvas2D+Base64Save+ShadowDOM+SVG+Progress+GDevelop, GeckoView)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-html5-lab.html?tag=html5_blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck html5_blink --es fable_test_mem_mode html5_ce >/dev/null 2>&1 || true
sleep 8; step "memory engine v70 HTML5 (Canvas2D+Base64Save+ShadowDOM+SVG+Progress+GDevelop, Blink x Gecko)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-nova-lab.html?tag=nova_gecko' --ez fable_reuse_tab true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck nova_gecko --es fable_test_mem_mode nova_ce >/dev/null 2>&1 || true
sleep 8; step "memory engine v71 NOVA (BigB64+UriJSON+Canvas2D+IDB+LeafDOM+ReactFiber+WrapTier, GeckoView)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-nova-lab.html?tag=nova_blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 2
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck nova_blink --es fable_test_mem_mode nova_ce >/dev/null 2>&1 || true
sleep 8; step "memory engine v71 NOVA (BigB64+UriJSON+Canvas2D+IDB+LeafDOM+ReactFiber+WrapTier, Blink x Gecko)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-valkyrie-lab.html?tag=valkyrie_gecko' --ez fable_reuse_tab true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 1
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck valkyrie_gecko --es fable_test_mem_mode valkyrie_ce >/dev/null 2>&1 || true
sleep 12; step "memory engine v72 VALKYRIE (ValueFlow+WriterTrace+B64UriTrap+StructReattach+WorkerMsg, GeckoView)"

timeout 90 adb shell "am start -W -a android.intent.action.VIEW -d 'http://127.0.0.1:18080/ce-valkyrie-lab.html?tag=valkyrie_blink' --ez fable_reuse_tab true --ez fable_hybrid true -n '$ACT'" >> "$ART/nav.txt" 2>&1
sleep 1
adb shell am start -n "$ACT" --es fable_test_mem_selfcheck valkyrie_blink --es fable_test_mem_mode valkyrie_ce >/dev/null 2>&1 || true
sleep 12; step "memory engine v72 VALKYRIE (ValueFlow+WriterTrace+B64UriTrap+StructReattach+WorkerMsg, Blink x Gecko)"

log "Phase 6c: 200 Real CrazyGames & Browser Games Live CE Matrix (10 batches x 20 + 30 deep Play/Write/Freeze, 34-min watchdog)"
run_crazy_batch() {
  local bid="$1"
  local payload="$2"
  local elapsed=$(( $(date +%s) - HOOK_START_EPOCH ))
  if [ "$elapsed" -gt 2040 ]; then
    log "Watchdog: skipping $bid at ${elapsed}s to guarantee HOOK-RESULT before 40m limit"
    return
  fi
  if [ -z "$(alive)" ]; then
    timeout 60 adb shell am start -W -n "$ACT" >> "$ART/nav.txt" 2>&1 || true
    sleep 4
  fi
  adb shell "am start -n '$ACT' --es fable_test_batch_id '$bid' --es fable_test_crazygames_batch '$payload' --el fable_test_game_wait_ms 3800 --ei fable_test_deep_count 3" >/dev/null 2>&1 || true
  local w=0
  while [ "$w" -lt 105 ]; do
    sleep 2
    w=$((w + 1))
    if adb logcat -d -s FABLE-GAME-BATCH-DONE:I 2>/dev/null | grep -q "batch=$bid "; then
      break
    fi
    if [ -z "$(alive)" ]; then
      break
    fi
  done
  step "CrazyGames 200-game live CE batch $bid"
}

run_crazy_batch "b1" "shellshockersio=https://www.crazygames.com/game/shellshockersio^smash-karts=https://www.crazygames.com/game/smash-karts^ragdoll-archers=https://www.crazygames.com/game/ragdoll-archers^crazy-flips-3d=https://www.crazygames.com/game/crazy-flips-3d^deadshot-io=https://www.crazygames.com/game/deadshot-io^voxiom-io=https://www.crazygames.com/game/voxiom-io^bullet-force=https://www.crazygames.com/game/bullet-force-multiplayer^forward-assault=https://www.crazygames.com/game/forward-assault^hazmob-fps=https://www.crazygames.com/game/hazmob-fps-online-shooter^bloxdhop-io=https://www.crazygames.com/game/bloxdhop-io^buildnow-gg=https://www.crazygames.com/game/buildnow-gg^krunker-io=https://www.crazygames.com/game/krunker-io^1v1-lol=https://www.crazygames.com/game/1v1-lol^time-shooter-2=https://www.crazygames.com/game/time-shooter-2^kirka-io=https://www.crazygames.com/game/kirka-io^kour-io=https://www.crazygames.com/game/kour-io^time-shooter-3-swat=https://www.crazygames.com/game/time-shooter-3-swat^pixel-warfare=https://www.crazygames.com/game/pixel-warfare^masked-forces=https://www.crazygames.com/game/masked-forces^ev-io=https://www.crazygames.com/game/ev-io"
run_crazy_batch "b2" "turbo-trail-txl=https://www.crazygames.com/game/turbo-trail-txl^drift-hunters=https://www.crazygames.com/game/drift-hunters^madalin-stunt-cars-2=https://www.crazygames.com/game/madalin-stunt-cars-2^moto-x3m=https://www.crazygames.com/game/moto-x3m^polytrack=https://www.crazygames.com/game/polytrack^drive-mad=https://www.crazygames.com/game/drive-mad^racing-limits=https://www.crazygames.com/game/racing-limits^egg-car=https://www.crazygames.com/game/egg-car^drift-boss=https://www.crazygames.com/game/drift-boss^escape-road=https://www.crazygames.com/game/escape-road^highway-racer=https://www.crazygames.com/game/highway-racer^mr-racer-car-racing=https://www.crazygames.com/game/mr-racer-car-racing^rally-racer-dirt=https://www.crazygames.com/game/rally-racer-dirt^smashy-road=https://www.crazygames.com/game/smashy-road^burnout-drift=https://www.crazygames.com/game/burnout-drift^moto-x3m-4-winter=https://www.crazygames.com/game/moto-x3m-4-winter^moto-x3m-5-pool-party=https://www.crazygames.com/game/moto-x3m-5-pool-party^moto-x3m-6-spooky-land=https://www.crazygames.com/game/moto-x3m-6-spooky-land^super-star-car=https://www.crazygames.com/game/super-star-car^night-city-racing=https://www.crazygames.com/game/night-city-racing"
run_crazy_batch "b3" "space-waves=https://www.crazygames.com/game/space-waves^geometry-dash=https://www.crazygames.com/game/geometry-dash-online^fireboy-watergirl=https://www.crazygames.com/game/fireboy-and-watergirl-the-forest-temple^slice-master=https://www.crazygames.com/game/slice-master^helix-jump=https://www.crazygames.com/game/helix-jump^paper-io-2=https://www.crazygames.com/game/paper-io-2^hole-io=https://www.crazygames.com/game/hole-io^slither-cg=https://www.crazygames.com/game/slither-io^wormate-io=https://www.crazygames.com/game/wormate-io^run-3=https://www.crazygames.com/game/run-3^slope=https://www.crazygames.com/game/slope^tunnel-rush=https://www.crazygames.com/game/tunnel-rush^flappy-bird=https://www.crazygames.com/game/flappy-bird^pacman-30th=https://www.crazygames.com/game/pacman-30th-anniversary^snake-io=https://www.crazygames.com/game/snake-io^snow-rider-3d=https://www.crazygames.com/game/snow-rider-3d^crazy-roll-3d=https://www.crazygames.com/game/crazy-roll-3d^subway-clash-3d=https://www.crazygames.com/game/subway-clash-3d^temple-run-2=https://www.crazygames.com/game/temple-run-2^fruit-ninja=https://www.crazygames.com/game/fruit-ninja"
run_crazy_batch "b4" "capybara-clicker=https://www.crazygames.com/game/capybara-clicker^planet-clicker-2=https://www.crazygames.com/game/planet-clicker-2^doge-miner=https://www.crazygames.com/game/doge-miner^idle-breakout=https://www.crazygames.com/game/idle-breakout^clicker-heroes=https://www.crazygames.com/game/clicker-heroes^babel-tower=https://www.crazygames.com/game/babel-tower^idle-dice=https://www.crazygames.com/game/idle-dice^room-clicker=https://www.crazygames.com/game/room-clicker^mine-clicker=https://www.crazygames.com/game/mine-clicker^candy-clicker-2=https://www.crazygames.com/game/candy-clicker-2^adventure-capitalist=https://www.crazygames.com/game/adventure-capitalist^grindcraft=https://www.crazygames.com/game/grindcraft^cookie-clicker=https://www.crazygames.com/game/cookie-clicker^doge-miner-2=https://www.crazygames.com/game/doge-miner-2^idle-mining-empire=https://www.crazygames.com/game/idle-mining-empire^idle-web-tycoon=https://www.crazygames.com/game/idle-web-tycoon^papa-s-pizzeria=https://www.crazygames.com/game/papa-s-pizzeria^papa-s-freezeria=https://www.crazygames.com/game/papa-s-freezeria^papa-s-burgeria=https://www.crazygames.com/game/papa-s-burgeria^monkey-mart=https://www.crazygames.com/game/monkey-mart"
run_crazy_batch "b5" "2048-cg=https://www.crazygames.com/game/2048^chess-free=https://www.crazygames.com/game/chess-free^cut-the-rope=https://www.crazygames.com/game/cut-the-rope-experiments^mahjongg-solitaire=https://www.crazygames.com/game/mahjongg-solitaire^sudoku=https://www.crazygames.com/game/sudoku^minesweeper=https://www.crazygames.com/game/minesweeper^tetris=https://www.crazygames.com/game/tetris^word-wipe=https://www.crazygames.com/game/word-wipe^block-puzzle=https://www.crazygames.com/game/block-puzzle^unblock-it=https://www.crazygames.com/game/unblock-it^water-sort-puzzle=https://www.crazygames.com/game/water-sort-puzzle^connect-4=https://www.crazygames.com/game/4-in-a-row^solitaire-klondike=https://www.crazygames.com/game/klondike-solitaire^spider-solitaire=https://www.crazygames.com/game/spider-solitaire^freecell-solitaire=https://www.crazygames.com/game/freecell-solitaire^checkers-free=https://www.crazygames.com/game/checkers-free^tic-tac-toe=https://www.crazygames.com/game/tic-tac-toe^ludo-hero=https://www.crazygames.com/game/ludo-hero^uno-online=https://www.crazygames.com/game/uno-online^bubble-shooter=https://www.crazygames.com/game/bubble-shooter"
run_crazy_batch "b6" "basketball-stars=https://www.crazygames.com/game/basketball-stars-2019^basket-random=https://www.crazygames.com/game/basket-random^soccer-random=https://www.crazygames.com/game/soccer-random^boxing-random=https://www.crazygames.com/game/boxing-random^8-ball-billiards=https://www.crazygames.com/game/8-ball-billiards-classic^table-tennis-world-tour=https://www.crazygames.com/game/table-tennis-world-tour^archery-world-tour=https://www.crazygames.com/game/archery-world-tour^mini-golf-club=https://www.crazygames.com/game/mini-golf-club^football-legends=https://www.crazygames.com/game/football-legends-2021^penalty-shooters-2=https://www.crazygames.com/game/penalty-shooters-2^volleyball-random=https://www.crazygames.com/game/volleyball-random^retro-bowl=https://www.crazygames.com/game/retro-bowl^soccer-legends=https://www.crazygames.com/game/soccer-legends-2021^basketball-legends=https://www.crazygames.com/game/basketball-legends-2020^golf-orbit=https://www.crazygames.com/game/golf-orbit^tennis-masters=https://www.crazygames.com/game/tennis-masters^boxing-physics-2=https://www.crazygames.com/game/boxing-physics-2^a-small-world-cup=https://www.crazygames.com/game/a-small-world-cup^head-soccer-2022=https://www.crazygames.com/game/head-soccer-2022^tap-tap-shots=https://www.crazygames.com/game/tap-tap-shots"
run_crazy_batch "b7" "stickman-dragon-fight=https://www.crazygames.com/game/stickman-dragon-fight^rooftop-snipers=https://www.crazygames.com/game/rooftop-snipers^getaway-shootout=https://www.crazygames.com/game/getaway-shootout^happy-wheels=https://www.crazygames.com/game/happy-wheels^short-life-2=https://www.crazygames.com/game/short-life-2^sandbox-city=https://www.crazygames.com/game/sandbox-city---cars-zombies-ragdolls^ovo=https://www.crazygames.com/game/ovo^count-masters=https://www.crazygames.com/game/count-masters-stickman-games^cubes-2048-io=https://www.crazygames.com/game/cubes-2048-io^man-runner-2048=https://www.crazygames.com/game/man-runner-2048^stack-ball=https://www.crazygames.com/game/stack-ball^stickman-hook=https://www.crazygames.com/game/stickman-hook^stickman-destruction-3=https://www.crazygames.com/game/stickman-destruction-3-heroes^vex-3=https://www.crazygames.com/game/vex-3^vex-4=https://www.crazygames.com/game/vex-4^vex-5=https://www.crazygames.com/game/vex-5^vex-6=https://www.crazygames.com/game/vex-6^vex-7=https://www.crazygames.com/game/vex-7^red-ball-4=https://www.crazygames.com/game/red-ball-4^johnny-trigger=https://www.crazygames.com/game/johnny-trigger"
run_crazy_batch "b8" "diep-io=https://www.crazygames.com/game/diep-io^agar-io=https://www.crazygames.com/game/agar-io^gulper-io=https://www.crazygames.com/game/gulper-io^stabfish-io=https://www.crazygames.com/game/stabfish-io^wings-io=https://www.crazygames.com/game/wings-io^little-alchemy-2=https://www.crazygames.com/game/little-alchemy-2^territorial-io=https://www.crazygames.com/game/territorial-io^splix-io=https://www.crazygames.com/game/splix-io^zombs-royale=https://www.crazygames.com/game/zombs-royale^surviv-io=https://www.crazygames.com/game/surviv-io^moomoo-io=https://www.crazygames.com/game/moomoo-io^starblast-io=https://www.crazygames.com/game/starblast-io^deeeep-io=https://www.crazygames.com/game/deeeep-io^taming-io=https://www.crazygames.com/game/taming-io^bonk-io=https://www.crazygames.com/game/bonk-io^skribbl-io=https://www.crazygames.com/game/skribbl-io^gartic-io=https://www.crazygames.com/game/gartic-io^lordz-io=https://www.crazygames.com/game/lordz-io^powerline-io=https://www.crazygames.com/game/powerline-io^hexanaut-io=https://www.crazygames.com/game/hexanaut-io"
run_crazy_batch "b9" "bloons-td-4=https://www.crazygames.com/game/bloons-tower-defense-4^kingdom-rush=https://www.crazygames.com/game/kingdom-rush^age-of-war=https://www.crazygames.com/game/age-of-war^stick-war=https://www.crazygames.com/game/stick-war^cursed-treasure-2=https://www.crazygames.com/game/cursed-treasure-2^goodgame-empire=https://www.crazygames.com/game/goodgame-empire^battle-for-gondor=https://www.crazygames.com/game/battle-for-gondor^warfare-1917=https://www.crazygames.com/game/warfare-1917^warfare-1944=https://www.crazygames.com/game/warfare-1944^plants-vs-zombies=https://www.crazygames.com/game/plants-vs-zombies^bad-ice-cream=https://www.crazygames.com/game/bad-ice-cream^bad-ice-cream-2=https://www.crazygames.com/game/bad-ice-cream-2^bad-ice-cream-3=https://www.crazygames.com/game/bad-ice-cream-3^bob-the-robber=https://www.crazygames.com/game/bob-the-robber^bob-the-robber-2=https://www.crazygames.com/game/bob-the-robber-2^snail-bob=https://www.crazygames.com/game/snail-bob^wheely-2=https://www.crazygames.com/game/wheely-2^sugar-sugar=https://www.crazygames.com/game/sugar-sugar^world-s-hardest-game=https://www.crazygames.com/game/worlds-hardest-game^world-s-hardest-game-2=https://www.crazygames.com/game/worlds-hardest-game-2"
run_crazy_batch "b10" "five-nights-at-winston=https://www.crazygames.com/game/backrooms^granny-horror=https://www.crazygames.com/game/scary-teacher-3d^among-us-single=https://www.crazygames.com/game/impostor^superhot-proto=https://www.crazygames.com/game/superhot-prototype^cluster-rush=https://www.crazygames.com/game/cluster-rush^tanuki-sunset=https://www.crazygames.com/game/tanuki-sunset^drift-hunters-max=https://www.crazygames.com/game/super-tunnel-rush^bullet-bonanza=https://www.crazygames.com/game/bullet-bonanza^crazy-shooters-2=https://www.crazygames.com/game/crazy-shooters-2^combat-reloaded=https://www.crazygames.com/game/combat-reloaded^pixel-gun-apocalypse-3=https://www.crazygames.com/game/pixel-gun-apocalypse-3^zombie-derby-pixel=https://www.crazygames.com/game/zombie-derby-pixel-survival^earn-to-die-2012=https://www.crazygames.com/game/earn-to-die-2012^hill-climb-racing-2=https://www.crazygames.com/game/hill-climb-racing-lite^duck-life-4=https://www.crazygames.com/game/duck-life-4^learn-to-fly-2=https://www.crazygames.com/game/learn-to-fly-2^veck-io=https://veck.io^slither-live=https://slither.io^play2048-live=https://play2048.co^sandspiel-live=https://sandspiel.club"

adb shell am start -n "$ACT" --ez fable_test_mem_toggle false >/dev/null 2>&1 || true
sleep 2

log "Phase 7: Cookie Persistence across Force-Stop"
timeout 90 adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:18080/cookie-set" -n "$ACT" >> "$ART/nav.txt" 2>&1
sleep 8
timeout 90 adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:18080/cookie-set" --ez fable_hybrid true -n "$ACT" >> "$ART/nav.txt" 2>&1
sleep 10
adb shell input keyevent KEYCODE_HOME; sleep 4
adb shell am force-stop "$PKG"; sleep 2
timeout 90 adb shell am start -W -a android.intent.action.VIEW -d "http://127.0.0.1:18080/cookie-check" --ez fable_hybrid true -n "$ACT" >> "$ART/nav.txt" 2>&1
sleep 8; step "cookie persistence after force-stop"

log "Phase 7: Live Web Smoke + Background/Foreground x3"
timeout 90 adb shell am start -W -a android.intent.action.VIEW -d "https://example.com" -n "$ACT" >> "$ART/nav.txt" 2>&1
sleep 10
for n in 1 2 3; do
  adb shell input keyevent KEYCODE_HOME; sleep 3
  timeout 90 adb shell am start -W -n "$ACT" >> "$ART/nav.txt" 2>&1; sleep 3
done
step "background/foreground lifecycle x3"; shot 9-final

adb logcat -d -v brief > "$ART/logcat.txt" 2>/dev/null || true
adb logcat -d -b events -v brief 2>/dev/null | grep -E "(am_anr|am_crash|am_proc_died).*fable" > "$ART/events.txt" || true
FREEZE="$(adb shell run-as "$PKG" cat files/freeze_report.txt 2>/dev/null | head -c 4000 || true)"

APP_CRASHES="$(grep -E "am_crash.*fable|am_anr.*fable" "$ART/events.txt" | wc -l | tr -d ' ')"
FATAL_JAVA="$(awk '/FATAL EXCEPTION/{flag=1; buf=$0"\n"; next} flag{buf=buf $0"\n"; if(NF==0 || /^[^ \tE]/){if(buf ~ /com\.fable\.browser/) print buf; flag=0}} END{if(flag && buf ~ /com\.fable\.browser/) print buf}' "$ART/logcat.txt")"
FATAL_NATIVE="$(grep -E "Fatal signal.*fable|Abort message.*fable" "$ART/logcat.txt" || true)"
PERF_LINES="$(grep -E "FABLE-PERF" "$ART/logcat.txt" | tail -n 25)"
CAPTURE_LINES="$(grep -E "FABLE-CAPTURE" "$ART/logcat.txt" | tail -n 20)"
PRIVACY_LINES="$(grep -E "FABLE-PRIVACY-PROBE|FABLE-PRIVACY-TEST|FABLE-PAGE-READY|FABLE-SPEED-PROBE|FABLE-SPEED-TEST|FABLE-INTENT" "$ART/logcat.txt" | tail -n 55)"
GFX_SUMMARY="$(grep -E "Total frames rendered|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile" "$ART/gfxinfo.txt" | head -n 12)"

OVERALL_FAIL=0
FAIL_REASONS=""
[ "$DUST_JVM" = PASS ] || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} dust-jvm"; }
[ "$DUST_TEST" = PASS ] || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} dust-input"; }
[ "$STEP_FAIL" -ne 0 ] && OVERALL_FAIL=1 && FAIL_REASONS="${FAIL_REASONS} process-died"
[ "${APP_CRASHES:-0}" -gt 0 ] && OVERALL_FAIL=1 && FAIL_REASONS="${FAIL_REASONS} am_crash/anr(${APP_CRASHES})"
[ -n "$FATAL_JAVA" ] && OVERALL_FAIL=1 && FAIL_REASONS="${FAIL_REASONS} fatal-java"
[ -n "$FATAL_NATIVE" ] && OVERALL_FAIL=1 && FAIL_REASONS="${FAIL_REASONS} fatal-native"
[ "$LOCAL_BLOXD_OK" != "yes" ] && OVERALL_FAIL=1 && FAIL_REASONS="${FAIL_REASONS} local-bloxd-missing"
echo "$CODE_ZIP_REPORT" | grep -q "^OK " || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} page-code-zip"; }
echo "$SNAP_ZIP_REPORT" | grep -q "^OK " || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} snapshot-zip"; }
echo "$GECKO_SNAP_REPORT" | grep -q "^OK " || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} gecko-l11-snapshot-zip"; }
grep -q "REQ_COOKIE_CHECK ok=True" "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} cookie-persist"; }
grep -q "REQ_PRIVACY path=/privacy.html?keep=2 gpc=1" "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} blink-privacy-on-hdr"; }
grep -q 'FABLE-PRIVACY-PROBE.*"gpc":true.*"hasHybridMarker":false.*"hasBattery":false' "$ART/logcat.txt" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} blink-privacy-on-js"; }
grep -q 'FABLE-PRIVACY-PROBE.*"gpc":false.*"hasHybridMarker":true.*"hasBattery":true' "$ART/logcat.txt" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} blink-privacy-off-js"; }
SPEED_CHECK="$(python3 - "$ART/server.log" <<'PYSPEED'
import re, sys
txt = open(sys.argv[1]).read()
starts_list = {}
for m in re.finditer(r'SPEED_START tag=(\S+) ts=([0-9.]+)', txt):
    starts_list.setdefault(m.group(1), []).append(float(m.group(2)))
dones = {m.group(1): (float(m.group(2)), m.group(3)) for m in re.finditer(r'SPEED_DONE tag=(\S+) ts=([0-9.]+) q=(\S+)', txt)}
starts = {}
for tag, (dts, _q) in dones.items():
    cands = [s for s in starts_list.get(tag, []) if s <= dts + 0.05]
    if cands:
        starts[tag] = cands[-1]
errs = []
def check(tag, min_dt, max_dt, anim_sub=None, require_stealth=True):
    if tag not in dones or tag not in starts:
        errs.append(f"missing:{tag}")
        return
    dt = dones[tag][0] - starts[tag]
    q = dones[tag][1]
    if require_stealth and "stealth=true" not in q:
        errs.append(f"{tag}:stealth_failed:{q}")
    if anim_sub and anim_sub not in q:
        errs.append(f"{tag}:{anim_sub}_not_in_{q}")
    if not (min_dt <= dt <= max_dt):
        errs.append(f"{tag}:dt={dt:.2f}s_out_of_[{min_dt},{max_dt}]")
check("off_blink", 0.15, 3.0, "anim=1&")
check("off_to_live_blink", 0.5, 5.5, "anim=10&")
check("slow_gecko", 1.3, 6.5, "anim=0.1&")
check("slow_blink", 1.3, 6.5, "anim=0.1&")
check("exact35_blink", 0.5, 3.0, "anim=3.5&")
check("live_blink_noreload", 0.8, 6.0, "anim=300&")
check("turbo300_gecko", 0.005, 2.0, "anim=300&")
check("turbo300_blink", 0.005, 2.0, "anim=300&")
check("off_after_gecko", 0.05, 3.0, "anim=1&")
if errs:
    print("FAIL " + " ".join(errs))
else:
    keys = ["off_blink","off_to_live_blink","slow_gecko","slow_blink","exact35_blink","live_blink_noreload","turbo300_gecko","turbo300_blink","off_after_gecko"]
    parts = [f"{k}={dones[k][0]-starts[k]:.2f}s" for k in keys]
    print("OK " + " ".join(parts))
PYSPEED
)"
echo "$SPEED_CHECK" | grep -q "^OK " || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} speed-control(${SPEED_CHECK})"; }


MEM_NATIVE_LINE="$(grep 'FABLE-MEM-CHECK.*scope=native' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_GECKO_LINE="$(grep 'FABLE-MEM-CHECK.*scope=page_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_BLINK_LINE="$(grep 'FABLE-MEM-CHECK.*scope=page_blink' "$ART/logcat.txt" | tail -n 1 || true)"
echo "$MEM_NATIVE_LINE" | grep -q 'okReg=true.*writeOk=true readBack=987654321 hexOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-native(${MEM_NATIVE_LINE:-missing})"; }
echo "$MEM_GECKO_LINE" | grep -qE 'engine=GeckoView total=([2-9]|[1-9][0-9]+).*hexOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-gecko(${MEM_GECKO_LINE:-missing})"; }
echo "$MEM_BLINK_LINE" | grep -qE 'engine=Blink x Gecko total=([2-9]|[1-9][0-9]+).*hexOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-blink(${MEM_BLINK_LINE:-missing})"; }
grep -q 'MEM_PROBE q=tag=mem_gecko&stealth=true' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-gecko-stealth"; }
grep -q 'MEM_PROBE q=tag=mem_blink&stealth=true' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-blink-stealth"; }


MEM_XORIG_GECKO="$(grep 'FABLE-MEM-CHECK.*scope=xorigin_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_XORIG_BLINK="$(grep 'FABLE-MEM-CHECK.*scope=xorigin_blink' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_MULTI_GECKO="$(grep 'FABLE-MEM-CHECK.*scope=multi_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_MULTI_BLINK="$(grep 'FABLE-MEM-CHECK.*scope=multi_blink' "$ART/logcat.txt" | tail -n 1 || true)"
echo "$MEM_NATIVE_LINE" | grep -q 'freezeOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-native-freeze(${MEM_NATIVE_LINE:-missing})"; }
echo "$MEM_XORIG_GECKO" | grep -q 'engine=GeckoView total=[1-9].*hit=@f_.*wasm#.*hexOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-xorigin-gecko(${MEM_XORIG_GECKO:-missing})"; }
echo "$MEM_XORIG_BLINK" | grep -q 'engine=Blink x Gecko total=[1-9].*hit=@f_.*wasm#.*hexOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-xorigin-blink(${MEM_XORIG_BLINK:-missing})"; }
grep -q 'XORIGIN_UNITY_PROBE q=stealth=true&coins=9999999' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-xorigin-write-stealth"; }
echo "$MEM_MULTI_GECKO" | grep -qE 'engine=GeckoView total=([5-9]|[1-9][0-9]+).*bulkFreezeOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-multi-gecko(${MEM_MULTI_GECKO:-missing})"; }
echo "$MEM_MULTI_BLINK" | grep -qE 'engine=Blink x Gecko total=([5-9]|[1-9][0-9]+).*bulkFreezeOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-multi-blink(${MEM_MULTI_BLINK:-missing})"; }
grep -q 'MULTI_ENGINE_PROBE q=tag=multi_gecko&stealth=true&jsLocked=true&accLocked=true&lsLocked=true&wasmLocked=true&allEdited=true' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-multi-gecko-probe"; }
grep -q 'MULTI_ENGINE_PROBE q=tag=multi_blink&stealth=true&jsLocked=true&accLocked=true&lsLocked=true&wasmLocked=true&allEdited=true' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-multi-blink-probe"; }
MEM_ULTRA_GECKO="$(grep 'FABLE-MEM-CHECK.*scope=ultra_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_ULTRA_BLINK="$(grep 'FABLE-MEM-CHECK.*scope=ultra_blink' "$ART/logcat.txt" | tail -n 1 || true)"
echo "$MEM_NATIVE_LINE" | grep -q 'ultraNativeOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-native-ultra(${MEM_NATIVE_LINE:-missing})"; }
echo "$MEM_ULTRA_GECKO" | grep -q 'engine=GeckoView ultraOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-ultra-gecko(${MEM_ULTRA_GECKO:-missing})"; }
echo "$MEM_ULTRA_BLINK" | grep -q 'engine=Blink x Gecko ultraOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-ultra-blink(${MEM_ULTRA_BLINK:-missing})"; }
grep -q 'CE_ULTRA_PROBE q=tag=ultra_gecko&stealth=true&xorDec=999888&hex50=DE00ADBE' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-ultra-gecko-probe"; }
grep -q 'CE_ULTRA_PROBE q=tag=ultra_blink&stealth=true&xorDec=999888&hex50=DE00ADBE' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-ultra-blink-probe"; }
BACKUP_CHECK_LINE="$(grep 'FABLE-BACKUP-CHECK' "$ART/logcat.txt" | tail -n 1 || true)"
echo "$BACKUP_CHECK_LINE" | grep -q 'backupOk=true.*roundTripOk=true emptyRej=true badRej=true wrongPwRej=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} fable-backup(${BACKUP_CHECK_LINE:-missing})"; }

MEM_APEX_GECKO="$(grep 'FABLE-MEM-CHECK.*scope=apex_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_APEX_BLINK="$(grep 'FABLE-MEM-CHECK.*scope=apex_blink' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_TITAN_GECKO="$(grep 'FABLE-MEM-CHECK.*scope=titan_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_TITAN_BLINK="$(grep 'FABLE-MEM-CHECK.*scope=titan_blink' "$ART/logcat.txt" | tail -n 1 || true)"
GAME_AUDIT_LINES="$(grep 'FABLE-GAME-AUDIT' "$ART/logcat.txt" | sed -E 's/^.*FABLE-GAME-AUDIT[^:]*:[[:space:]]*//' || true)"
GAME_AUDIT_COUNT="$(printf '%s
' "$GAME_AUDIT_LINES" | grep -c 'slug=' || true)"
GAME_AUDIT_FOUND="$(printf '%s
' "$GAME_AUDIT_LINES" | grep -E 'ok=true.*(hits=[1-9]|phys=[1-9])' | wc -l | tr -d ' ')"

echo "$MEM_APEX_GECKO" | grep -q 'engine=GeckoView apexOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-apex-gecko(${MEM_APEX_GECKO:-missing})"; }
echo "$MEM_APEX_BLINK" | grep -q 'engine=Blink x Gecko apexOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-apex-blink(${MEM_APEX_BLINK:-missing})"; }
grep -q 'CE_APEX_PROBE q=tag=apex_gecko&stealth=true&sawClamp=true&uiCoins=99887&u32Val=3200000000' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-apex-gecko-probe"; }
grep -q 'CE_APEX_PROBE q=tag=apex_blink&stealth=true&sawClamp=true&uiCoins=99887&u32Val=3200000000' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-apex-blink-probe"; }
echo "$MEM_TITAN_GECKO" | grep -q 'engine=GeckoView titanOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-titan-gecko(${MEM_TITAN_GECKO:-missing})"; }
echo "$MEM_TITAN_BLINK" | grep -q 'engine=Blink x Gecko titanOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-titan-blink(${MEM_TITAN_BLINK:-missing})"; }
grep -q 'CE_TITAN_PROBE q=tag=titan_gecko&stealth=true&moveSpeed=12.5&syncCoins=888999&syncBackup=888999' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-titan-gecko-probe"; }
grep -q 'CE_TITAN_PROBE q=tag=titan_blink&stealth=true&moveSpeed=12.5&syncCoins=888999&syncBackup=888999' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-titan-blink-probe"; }
MEM_HTML5_GECKO="$(grep 'FABLE-MEM-CHECK.*scope=html5_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_HTML5_BLINK="$(grep 'FABLE-MEM-CHECK.*scope=html5_blink' "$ART/logcat.txt" | tail -n 1 || true)"
echo "$MEM_HTML5_GECKO" | grep -q 'engine=GeckoView html5Ok=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-html5-gecko(${MEM_HTML5_GECKO:-missing})"; }
echo "$MEM_HTML5_BLINK" | grep -q 'engine=Blink x Gecko html5Ok=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-html5-blink(${MEM_HTML5_BLINK:-missing})"; }
grep -q 'CE_HTML5_PROBE q=tag=html5_gecko&stealth=true&b64Coins=999777&level=9' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-html5-gecko-probe"; }
grep -q 'CE_HTML5_PROBE q=tag=html5_blink&stealth=true&b64Coins=999777&level=9' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-html5-blink-probe"; }
MEM_NOVA_GECKO="$(grep 'FABLE-MEM-CHECK.*scope=nova_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_NOVA_BLINK="$(grep 'FABLE-MEM-CHECK.*scope=nova_blink' "$ART/logcat.txt" | tail -n 1 || true)"
echo "$MEM_NOVA_GECKO" | grep -q 'engine=GeckoView novaOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-nova-gecko(${MEM_NOVA_GECKO:-missing})"; }
echo "$MEM_NOVA_BLINK" | grep -q 'engine=Blink x Gecko novaOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-nova-blink(${MEM_NOVA_BLINK:-missing})"; }
grep -q 'CE_NOVA_PROBE q=tag=nova_gecko&stealth=true&bigB64=888777&uriGold=777666&sib=ok_nova' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-nova-gecko-probe"; }
grep -q 'CE_NOVA_PROBE q=tag=nova_blink&stealth=true&bigB64=888777&uriGold=777666&sib=ok_nova' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-nova-blink-probe"; }
MEM_VALK_GECKO="$(grep 'FABLE-MEM-CHECK.*scope=valkyrie_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_VALK_BLINK="$(grep 'FABLE-MEM-CHECK.*scope=valkyrie_blink' "$ART/logcat.txt" | tail -n 1 || true)"
echo "$MEM_VALK_GECKO" | grep -q 'engine=GeckoView valkyrieOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-valkyrie-gecko(${MEM_VALK_GECKO:-missing})"; }
echo "$MEM_VALK_BLINK" | grep -q 'engine=Blink x Gecko valkyrieOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-valkyrie-blink(${MEM_VALK_BLINK:-missing})"; }
grep -q 'CE_VALKYRIE_PROBE q=tag=valkyrie_gecko&stealth=true&b64=999888&keep=valk_ok&uri=777555' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-valkyrie-gecko-probe"; }
grep -q 'CE_VALKYRIE_PROBE q=tag=valkyrie_blink&stealth=true&b64=999888&keep=valk_ok&uri=777555' "$ART/server.log" || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-valkyrie-blink-probe"; }
DT_GECKO_LINE="$(grep 'FABLE-DEVTOOLS-CHECK.*scope=dt_gecko' "$ART/logcat.txt" | tail -n 1 || true)"
DT_BLINK_LINE="$(grep 'FABLE-DEVTOOLS-CHECK.*scope=dt_blink' "$ART/logcat.txt" | tail -n 1 || true)"
echo "$DT_GECKO_LINE" | grep -q 'engine=GeckoView dtOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} devtools-gecko(${DT_GECKO_LINE:-missing})"; }
echo "$DT_BLINK_LINE" | grep -q 'engine=Blink x Gecko dtOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} devtools-blink(${DT_BLINK_LINE:-missing})"; }
BENCH_GECKO="$(grep 'FABLE_BENCH_DONE q=eng=gecko' "$ART/server.log" | tail -n 1 || true)"
BENCH_BLINK="$(grep 'FABLE_BENCH_DONE q=eng=blink' "$ART/server.log" | tail -n 1 || true)"
TAB_SWITCH_LINE="$(grep 'FABLE-TAB-SWITCH' "$ART/logcat.txt" | tail -n 1 || true)"
MEM_TRIM_LINE="$(grep 'FABLE-MEM-TRIM' "$ART/logcat.txt" | tail -n 1 || true)"
SPEEDO_LINES="$(grep 'FABLE-SPEEDOMETER' "$ART/logcat.txt" | tail -n 6 || true)"
[ -n "$BENCH_GECKO" ] || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} fable-bench-gecko"; }
[ -n "$BENCH_BLINK" ] || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} fable-bench-blink"; }
echo "$MEM_TRIM_LINE" | grep -q 'trimOk=true' || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} mem-trim(${MEM_TRIM_LINE:-missing})"; }
[ "${GAME_AUDIT_COUNT:-0}" -ge 160 ] || { OVERALL_FAIL=1; FAIL_REASONS="${FAIL_REASONS} crazygames-matrix-short(${GAME_AUDIT_COUNT:-0}/200)"; }
GAME_AUDIT_SUMMARY="$(python3 - "$ART/logcat.txt" <<'PYGA'
import re, sys, statistics
from collections import Counter
lines = [l for l in open(sys.argv[1], errors="ignore") if "FABLE-GAME-AUDIT" in l]
rows = []
for l in lines:
    kv = dict(re.findall(r'(\w+)=([^\s]+)', l.split("FABLE-GAME-AUDIT", 1)[1]))
    if "slug" in kv:
        rows.append(kv)
if not rows:
    print("No games audited")
    sys.exit(0)
ok_cnt = sum(1 for r in rows if r.get("ok") == "true")
found_cnt = sum(1 for r in rows if r.get("ok") == "true" and (int(r.get("hits", 0)) > 0 or int(r.get("phys", 0)) > 0))
auth_cnt = sum(1 for r in rows if r.get("authW") == "true" and r.get("authA") == "true")
ti_cnt = sum(1 for r in rows if r.get("tiOk") == "true")
tot_hits = sum(int(r.get("hits", 0)) for r in rows)
tot_ifh = sum(int(r.get("ifH", 0)) for r in rows)
if_games = sum(1 for r in rows if int(r.get("ifH", 0)) > 0)
tot_wasm = sum(int(r.get("wasmH", 0)) for r in rows)
tot_js = sum(int(r.get("jsH", 0)) for r in rows)
tot_h5 = sum(int(r.get("h5H", 0)) for r in rows)
tot_c2d = sum(int(r.get("c2d", 0)) for r in rows)
tot_b64 = sum(int(r.get("b64", 0)) for r in rows)
tot_phys = sum(int(r.get("phys", 0)) for r in rows)
ms_list = [int(r.get("ms", 0)) for r in rows if r.get("ok") == "true"]
avg_ms = int(statistics.mean(ms_list)) if ms_list else 0
p50_ms = int(statistics.median(ms_list)) if ms_list else 0
p95_ms = int(sorted(ms_list)[min(len(ms_list)-1, int(len(ms_list)*0.95))]) if ms_list else 0
peak_heap = max((int(r.get("heapMb", 0)) for r in rows), default=0)
reasons = Counter(r.get("reason", "unknown") for r in rows)
engs = Counter()
for r in rows:
    for e in r.get("eng", "web").split("+"):
        engs[e] += 1
tot_game = sum(int(r.get("gameH", 0)) for r in rows)
tot_wrap = sum(int(r.get("wrapH", 0)) for r in rows)
tot_c2dh = sum(int(r.get("c2dH", 0)) for r in rows)
tot_idb  = sum(int(r.get("idb", 0)) for r in rows)
deep_rows = [r for r in rows if r.get("deep") == "true"]
deep_play = sum(1 for r in deep_rows if r.get("play") == "true")
deep_frz  = sum(1 for r in deep_rows if r.get("dfOk") == "true")
print(f"SUMMARY: tested={len(rows)} ok={ok_cnt} foundValuesOrPhys={found_cnt} authWritableAccepted={auth_cnt} typeInspectOk={ti_cnt} deepFreeze={deep_frz}/{len(deep_rows)} playClicked={deep_play} peakHeapMb={peak_heap}")
print(f"HITS: total={tot_hits} gameHits={tot_game} wrapHits={tot_wrap} iframeHits={tot_ifh}(in {if_games} games) wasm={tot_wasm} js={tot_js} html5={tot_h5} c2dHits={tot_c2dh} c2dTxt={tot_c2d} b64={tot_b64} idb={tot_idb} physics={tot_phys}")
print(f"SPEED: avgMs={avg_ms} p50Ms={p50_ms} p95Ms={p95_ms}")
print("ENGINES: " + ", ".join(f"{k}:{v}" for k, v in engs.most_common(12)))
print("WEAKNESSES: " + ", ".join(f"{k}:{v}" for k, v in reasons.most_common(10)))
from collections import defaultdict
by_b = defaultdict(list)
for r in rows: by_b[r.get("batch", "?")].append(r)
print("--- per-batch breakdown ---")
for bk in sorted(by_b.keys(), key=lambda x: int(x[1:]) if x[1:].isdigit() else 99):
    br = by_b[bk]
    bok = sum(1 for r in br if r.get("ok") == "true")
    bg = sum(int(r.get("gameH", 0)) for r in br)
    bw = sum(int(r.get("wrapH", 0)) for r in br)
    bif = sum(int(r.get("ifH", 0)) for r in br)
    bh5 = sum(int(r.get("h5H", 0)) for r in br)
    bdf = sum(1 for r in br if r.get("dfOk") == "true")
    bms = int(statistics.mean([int(r.get("ms", 0)) for r in br])) if br else 0
    print(f"  {bk}: n={len(br)} ok={bok} gameH={bg} wrapH={bw} ifH={bif} h5H={bh5} deepFrz={bdf} avgMs={bms}")
PYGA
)"

VERDICT="PASS"
[ "$OVERALL_FAIL" -ne 0 ] && VERDICT="FAIL (${FAIL_REASONS# })"

{
  echo "HOOK-RESULT $VERSION $VERDICT — Fable Browser API 34 x86_64 Emulator (gpu=$GPU_USED)"
  echo ""
  echo "### APK Audit"
  printf '%b\n' "$AUDIT_SUMMARY"
  echo ""
  echo "### Verification Steps"
  printf '%b\n' "$STEPS"
  echo ""
  echo "### Cold Start (am start -W)"
  echo '```'
  grep -E "Status|LaunchState|TotalTime|WaitTime" "$ART/cold-start-1.txt" || true
  echo '```'
  echo "### Browser Benchmarks (FableBench + Speedometer 3.1 + Memory Trim)"
  echo '```'
  echo "FableBench Gecko: ${BENCH_GECKO:-(none)}"
  echo "FableBench Blink: ${BENCH_BLINK:-(none)}"
  echo "Tab Switch:       ${TAB_SWITCH_LINE:-(none)}"
  echo "Memory Trim:      ${MEM_TRIM_LINE:-(none)}"
  echo "--- Speedometer 3.1 Live ---"
  echo "${SPEEDO_LINES:-(none)}"
  echo '```'
  echo "### Performance Telemetry (FABLE-PERF + gfxinfo)"
  echo '```'
  echo "${PERF_LINES:-(none)}"
  echo "--- gfxinfo ---"
  echo "${GFX_SUMMARY:-(none)}"
  echo '```'
  echo "### Memory Engine (Mobile CE) Verification"
  echo '```'
  echo "Native: ${MEM_NATIVE_LINE:-(none)}"
  echo "Gecko:  ${MEM_GECKO_LINE:-(none)}"
  echo "Blink:  ${MEM_BLINK_LINE:-(none)}"
  echo "XOrigG: ${MEM_XORIG_GECKO:-(none)}"
  echo "XOrigB: ${MEM_XORIG_BLINK:-(none)}"
  echo "MultiG: ${MEM_MULTI_GECKO:-(none)}"
  echo "MultiB: ${MEM_MULTI_BLINK:-(none)}"
  echo "UltraG: ${MEM_ULTRA_GECKO:-(none)}"
  echo "UltraB: ${MEM_ULTRA_BLINK:-(none)}"
  echo "ApexG:  ${MEM_APEX_GECKO:-(none)}"
  echo "ApexB:  ${MEM_APEX_BLINK:-(none)}"
  echo "TitanG: ${MEM_TITAN_GECKO:-(none)}"
  echo "TitanB: ${MEM_TITAN_BLINK:-(none)}"
  echo "Html5G: ${MEM_HTML5_GECKO:-(none)}"
  echo "Html5B: ${MEM_HTML5_BLINK:-(none)}"
  echo "NovaG:  ${MEM_NOVA_GECKO:-(none)}"
  echo "NovaB:  ${MEM_NOVA_BLINK:-(none)}"
  echo "ValkG:  ${MEM_VALK_GECKO:-(none)}"
  echo "ValkB:  ${MEM_VALK_BLINK:-(none)}"
  echo '```'
  echo "### Mobile DevTools Pro Verification (Zero-Footprint + Safe Console + C++20 Heap)"
  echo '```'
  echo "Gecko:  ${DT_GECKO_LINE:-(none)}"
  echo "Blink:  ${DT_BLINK_LINE:-(none)}"
  echo '```'
  echo "### .fable Encrypted Backup & Restore E2E Verification"
  echo '```'
  echo "Backup: ${BACKUP_CHECK_LINE:-(none)}"
  echo '```'
  echo "### 200 Real CrazyGames & Browser Games Live CE Matrix (${GAME_AUDIT_COUNT:-0} tested, ${GAME_AUDIT_FOUND:-0} discovered live values/physics)"
  echo '```'
  echo "${GAME_AUDIT_SUMMARY:-(none)}"
  echo "--- 30 deep Play/Write/Freeze rows ---"
  printf '%s\n' "${GAME_AUDIT_LINES:-(none)}" | grep 'deep=true' | head -n 35
  echo "--- weak/failed rows (if any) ---"
  printf '%s\n' "${GAME_AUDIT_LINES:-(none)}" | grep -v 'reason=none' | head -n 40
  echo '```'
  echo "### Website Speed Control Verification"
  echo '```'
  echo "Speed Check: $SPEED_CHECK"
  echo '```'
  echo "### Privacy ON/OFF & Server Verification"
  echo '```'
  cat "$ART/server.log" | tail -n 25
  echo "--- JS probes ---"
  echo "${PRIVACY_LINES:-(none)}"
  echo '```'
  echo "### Capture & Controllable Snapshot Telemetry"
  echo '```'
  echo "Page Code ZIP: $CODE_ZIP_REPORT"
  echo "Snapshot ZIP:  $SNAP_ZIP_REPORT"
  echo "Gecko L11 ZIP: $GECKO_SNAP_REPORT"
  echo "${CAPTURE_LINES:-(none)}"
  echo '```'
  echo "### Freeze / Crash Check"
  echo '```'
  echo "AppCrashEvents: $APP_CRASHES | FreezeReport: ${FREEZE:-none}"
  [ -s "$ART/events.txt" ] && head -n 20 "$ART/events.txt"
  [ -n "$FATAL_JAVA" ] && printf '%s\n' "$FATAL_JAVA" | head -n 60
  [ -n "$FATAL_NATIVE" ] && printf '%s\n' "$FATAL_NATIVE" | head -n 40
  echo '```'
} > "$REPORT"

head -c 58000 "$REPORT" > "$REPORT.cut" && mv "$REPORT.cut" "$REPORT"
post "$REPORT"
adb emu kill >/dev/null 2>&1 || true
kill "$EMU_PID" "$SRV_PID" >/dev/null 2>&1 || true
exit "$OVERALL_FAIL"
