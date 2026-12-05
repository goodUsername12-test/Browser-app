(() => {
  if (globalThis.__fablePageTools) return;
  globalThis.__fablePageTools = true;

  const IS_PRIVATE = (() => {
    try {
      return browser.extension.inIncognitoContext === true;
    } catch (e) {
      return false;
    }
  })();

  let blockedCount = 0;

  const retainedBlobs = new Map();
  let retainedBlobBytes = 0;
  const consoleLogs = [];
  const runtimeErrors = [];
  const MAX_RETAINED_BLOBS = 80;
  const MAX_RETAINED_BLOB_BYTES = 96 * 1024 * 1024;

  window.addEventListener("error", (ev) => {
    try {
      if (runtimeErrors.length < 300) {
        runtimeErrors.push({ time: Date.now(), message: String(ev.message || ""), file: String(ev.filename || ""), line: ev.lineno || 0, col: ev.colno || 0 });
      }
    } catch (e) {}
  }, true);

  function installDeepHooksIfEnabled() {
    try {
      const W = window.wrappedJSObject;
      if (!W || typeof exportFunction !== "function") return;
      if (window.URL && typeof window.URL.createObjectURL === "function" && W.URL) {
        const xCreate = window.URL.createObjectURL.bind(window.URL);
        W.URL.createObjectURL = exportFunction(function (obj) {
          let u = "";
          try {
            u = xCreate(obj);
            if (u && obj && typeof obj.size === "number" && typeof obj.arrayBuffer === "function") {
              if (obj.size > 0 && obj.size <= 32 * 1024 * 1024 && retainedBlobs.size < MAX_RETAINED_BLOBS && retainedBlobBytes + obj.size <= MAX_RETAINED_BLOB_BYTES) {
                retainedBlobs.set(String(u), { blob: obj, size: obj.size, type: String(obj.type || "") });
                retainedBlobBytes += obj.size;
              }
            }
          } catch (e) {}
          return u;
        }, window);
      }
      if (W.console) {
        for (const level of ["log", "info", "warn", "error"]) {
          const xFn = console[level] ? console[level].bind(console) : null;
          if (!xFn) continue;
          W.console[level] = exportFunction(function () {
            try {
              if (consoleLogs.length < 500) {
                const parts = [];
                for (let i = 0; i < arguments.length && i < 6; i++) parts.push(String(arguments[i]).slice(0, 400));
                consoleLogs.push({ time: Date.now(), level, text: parts.join(" ") });
              }
            } catch (e) {}
            try { return xFn.apply(console, arguments); } catch (e) { return undefined; }
          }, window);
        }
      }
    } catch (e) {}
  }

  try {
    browser.runtime.sendMessage({ type: "fable-get-config" }).then((cfg) => {
      if (cfg && cfg.archive && cfg.archive.readOnly === false && cfg.archive.deepHooks === true) {
        installDeepHooksIfEnabled();
      }
    }).catch(() => {});
  } catch (e) {}

  let readerActive = false;
  let savedBodyHtml = null;

  function scoreNode(node) {
    const text = node.textContent || "";
    const links = node.querySelectorAll("a").length;
    const paragraphs = node.querySelectorAll("p").length;
    return text.length + paragraphs * 120 - links * 60;
  }

  function extractArticle() {
    const candidates = Array.from(
      document.querySelectorAll("article, main, [role=main], .post, .content, #content, body div")
    ).filter((n) => (n.textContent || "").length > 400);
    if (candidates.length === 0) return null;
    return candidates.reduce((best, n) => (scoreNode(n) > scoreNode(best) ? n : best));
  }

  function toggleReader() {
    if (readerActive) {
      if (savedBodyHtml !== null) document.body.innerHTML = savedBodyHtml;
      document.documentElement.removeAttribute("data-fable-reader");
      readerActive = false;
      return;
    }
    const article = extractArticle();
    if (!article) return;

    savedBodyHtml = document.body.innerHTML;
    const title = document.title || "";
    const html = article.innerHTML;

    document.body.innerHTML =
      '<div id="fable-reader">' +
      (title ? "<h1>" + title.replace(/[<>]/g, "") + "</h1>" : "") +
      html +
      "</div>";

    const style = document.createElement("style");
    style.textContent =
      "#fable-reader{max-width:42rem;margin:0 auto;padding:2rem 1.25rem 6rem;" +
      "font:1.125rem/1.7 -apple-system,Segoe UI,Roboto,sans-serif;}" +
      "#fable-reader h1{font-size:2rem;line-height:1.2;margin:0 0 1.5rem;}" +
      "#fable-reader img,#fable-reader video{max-width:100%;height:auto;border-radius:.5rem;}" +
      "#fable-reader pre{overflow-x:auto;padding:1rem;border-radius:.5rem;}" +
      "#fable-reader aside,#fable-reader nav,#fable-reader footer,#fable-reader iframe{display:none!important;}";
    document.body.appendChild(style);

    document.documentElement.setAttribute("data-fable-reader", "true");
    readerActive = true;
  }

  browser.runtime.onMessage.addListener((msg) => {
    if (!msg) return undefined;
    if (msg.type === "reader-toggle") {
      toggleReader();
      return Promise.resolve({ ok: true });
    }
    if (msg.type === "fable-blocked") {
      blockedCount++;
      return undefined;
    }
    if (msg.type === "fable-capture-control") {
      const act = String(msg.action || "");
      const cid = String(msg.id || "");
      if (!cid || !activeCaptureCtl.id || activeCaptureCtl.id === cid) {
        if (act === "pause") activeCaptureCtl.paused = true;
        else if (act === "resume") activeCaptureCtl.paused = false;
        else if (act === "stop") activeCaptureCtl.stopped = true;
        else if (act === "cancel") { activeCaptureCtl.cancelled = true; activeCaptureCtl.stopped = true; }
      }
      return undefined;
    }
    if (msg.type === "fable-save-page") {
      if (window.top !== window) return undefined;
      const want = stripHash(msg.url || "").replace(/\/+$/, "");
      const here = stripHash(location.href).replace(/\/+$/, "");
      if (!msg.force && want && here !== want) return undefined;
      savePageCode(msg);
      return Promise.resolve({ started: true, url: location.href });
    }
    return undefined;
  });

  const SAVE_MAX_FILES = 2500;
  const SAVE_MAX_TOTAL = 400 * 1024 * 1024;
  const SAVE_MAX_FILE = 80 * 1024 * 1024;
  const SAVE_CHUNK = 512 * 1024;
  const ASSET_EXT = "wasm|js|mjs|cjs|json|css|html|htm|png|jpe?g|webp|avif|gif|svg|ico|bmp|glb|gltf|bin|obj|mtl|fbx|stl|babylon|env|dds|ktx2?|basis|hdr|exr|mp3|ogg|oga|wav|m4a|aac|flac|mp4|webm|woff2?|ttf|otf|eot|data|mem|wat|map|txt|xml|csv|atlas|fnt|frag|vert|glsl|wgsl|zip|pck";
  const ASSET_LITERAL = new RegExp("[\"'`]((?:https?:)?[\\w./%~@:+-]{1,300}\\.(?:" + ASSET_EXT + "))(?:[?#][^\"'`\\s]{0,200})?[\"'`]", "gi");
  let saving = false;
  let activeCaptureCtl = { id: "", paused: false, stopped: true, cancelled: false };

async function collectLevel1To10Memory(opts) {
  const {
    pageWin,
    doc,
    sendText,
    sendBytes,
    sendHeapRaw,
    incCookies,
    incognito,
    incCanvas,
    incStorage,
    maxTotalBytes,
    totalRef,
    index,
    addUrl,
    hashFn,
    safePartFn,
    extFromTypeFn,
    isContinuous,
    getControlState,
  } = opts;

  const tStart = Date.now();
  const safeOwnDesc = (obj, k) => {
    try { return Object.getOwnPropertyDescriptor(obj, k); } catch (_) { return null; }
  };
  const safeProtoName = (obj) => {
    try {
      if (obj === null) return "null";
      const c = obj.constructor;
      if (c && typeof c.name === "string" && c.name) return c.name;
      const tag = Object.prototype.toString.call(obj);
      return tag.slice(8, -1) || "Object";
    } catch (_) { return "Object"; }
  };
  const isNodeObj = (v) => {
    try { return !!(v && typeof v === "object" && typeof v.nodeType === "number" && typeof v.nodeName === "string"); } catch (_) { return false; }
  };
  const isWindowLike = (v) => {
    try {
      if (!v || typeof v !== "object") return false;
      if (v === pageWin || v === window) return true;
      const tag = Object.prototype.toString.call(v);
      return tag === "[object Window]" || tag === "[object global]" || tag === "[object Location]";
    } catch (_) { return true; }
  };
  const isBufferView = (v) => {
    try {
      if (typeof ArrayBuffer !== "undefined" && ArrayBuffer.isView(v)) return true;
      if (pageWin && pageWin.ArrayBuffer && pageWin.ArrayBuffer.isView && pageWin.ArrayBuffer.isView(v)) return true;
      return !!(v && typeof v === "object" && typeof v.byteLength === "number" && typeof v.byteOffset === "number" && v.buffer && isArrayBuf(v.buffer));
    } catch (_) { return false; }
  };
  const isArrayBuf = (v) => {
    try {
      if (typeof ArrayBuffer !== "undefined" && v instanceof ArrayBuffer) return true;
      if (typeof SharedArrayBuffer !== "undefined" && v instanceof SharedArrayBuffer) return true;
      const tag = Object.prototype.toString.call(v);
      return tag === "[object ArrayBuffer]" || tag === "[object SharedArrayBuffer]";
    } catch (_) { return false; }
  };
  const isSharedBuf = (v) => {
    try {
      if (typeof SharedArrayBuffer !== "undefined" && v instanceof SharedArrayBuffer) return true;
      return Object.prototype.toString.call(v) === "[object SharedArrayBuffer]";
    } catch (_) { return false; }
  };
  const extractPrintableStrings = (u8, maxStrings, minLen) => {
    const out = [];
    const scanLim = Math.min(u8.length, 262144);
    let cur = "";
    for (let i = 0; i < scanLim && out.length < maxStrings; i++) {
      const b = u8[i];
      if (b >= 0x20 && b <= 0x7e) {
        cur += String.fromCharCode(b);
        if (cur.length >= 96) { out.push(cur); cur = ""; }
      } else {
        if (cur.length >= minLen) out.push(cur);
        cur = "";
      }
    }
    if (cur.length >= minLen && out.length < maxStrings) out.push(cur);
    return out;
  };
  const bytesEntropyAndStats = (u8) => {
    const n = Math.min(u8.length, 65536);
    if (n === 0) return { entropy: 0, nonZeroRatio: 0 };
    const counts = new Uint32Array(256);
    let nz = 0;
    for (let i = 0; i < n; i++) {
      const b = u8[i];
      counts[b]++;
      if (b !== 0) nz++;
    }
    let ent = 0;
    for (let i = 0; i < 256; i++) {
      if (counts[i] > 0) {
        const p = counts[i] / n;
        ent -= p * Math.log2(p);
      }
    }
    return { entropy: Number(ent.toFixed(3)), nonZeroRatio: Number((nz / n).toFixed(4)) };
  };
  const toHexSlice = (u8, off, len) => {
    const end = Math.min(u8.length, off + len);
    let s = "";
    for (let i = off; i < end; i++) s += (u8[i] < 16 ? "0" : "") + u8[i].toString(16);
    return s;
  };

  const DEFAULT_WIN_GLOBALS = new Set([
    "window","self","document","name","location","customElements","history","navigation",
    "locationbar","menubar","personalbar","scrollbars","statusbar","toolbar","status","closed",
    "frames","length","top","opener","parent","frameElement","navigator","origin","external",
    "screen","innerWidth","innerHeight","scrollX","pageXOffset","scrollY","pageYOffset",
    "visualViewport","screenX","screenY","outerWidth","outerHeight","devicePixelRatio","event",
    "clientInformation","offscreenBuffering","styleMedia","performance","crypto","indexedDB",
    "sessionStorage","localStorage","caches","isSecureContext","crossOriginIsolated",
    "speechSynthesis","fetch","btoa","atob","setTimeout","clearTimeout","setInterval",
    "clearInterval","queueMicrotask","createImageBitmap","structuredClone","requestAnimationFrame",
    "cancelAnimationFrame","postMessage","blur","focus","close","stop","open","alert","confirm",
    "prompt","print","find","getComputedStyle","matchMedia","moveTo","moveBy","resizeTo",
    "resizeBy","scroll","scrollTo","scrollBy","getSelection","reportError","setImmediate",
    "clearImmediate","requestIdleCallback","cancelIdleCallback","trustedTypes","scheduler",
    "cookieStore","launchQueue","FableHybridBridge","__fablePageTools","__fableHybridEngine"
  ]);
  const BUILTIN_GLOBAL_RE = /^(on[a-z]|webkit|moz|MS|HTML|SVG|CSS|WebGL|Audio|Media|RTC|IDB|DOM|Performance|Readable|Writable|Transform|Text|URL|Blob|File|FormData|Headers|Request|Response|Abort|Event|CustomEvent|Message|Worker|Shared|Service|Broadcast|Notification|Push|Payment|Credential|PublicKey|Storage|History|Location|Navigator|Screen|Visual|BarProp|Crypto|Subtle|Geolocation|Battery|Network|Bluetooth|USB|HID|Serial|NFC|WakeLock|Sensor|Accelerometer|Gyroscope|Magnetometer|Orientation|Device|Gamepad|MIDIAccess|XR|Xr|Speech|Canvas|Offscreen|Image|Path2D|Font|Animation|Keyframe|Intersection|Mutation|Resize|Reporting|Idle|Lock|EyeDropper|Compression|Decompression|Highlight|Selection|Range|Node|Element|Document|CharacterData|Attr|Comment|ShadowRoot|TreeWalker|NodeIterator|XML|XPath|XSLT|Intl|JSON|Math|Reflect|Proxy|Promise|Symbol|Map|Set|WeakMap|WeakSet|Array|Object|Function|String|Number|Boolean|RegExp|Date|Error|TypeError|RangeError|SyntaxError|ReferenceError|EvalError|URIError|AggregateError|BigInt|DataView|Float|Int|Uint|WebAssembly|Atomics|FinalizationRegistry|WeakRef|GPU|Clipboard|Permissions|WakeLock|Sanitizer|ViewTransition|Navigation)/;

  // Discovery registries populated during strictly READ-ONLY Level 1 BFS
  const ctorMap = new Map();
  const bumpCtor = (name, estBytes) => {
    const prev = ctorMap.get(name);
    if (prev) { prev.c++; prev.b += estBytes; }
    else ctorMap.set(name, { c: 1, b: estBytes });
  };

  const discoveredBuffers = new Map(); // ArrayBuffer/SAB -> { id, buf, isShared, paths:[], views:[] }
  const discoveredWasmMems = [];
  const discoveredWasmInstances = [];
  const discoveredWasmModules = [];
  const discoveredWasmTables = [];
  const discoveredWasmGlobals = [];
  const discoveredBlobs = [];
  const discoveredWorkers = [];
  const discoveredSockets = [];
  const discoveredRtcPcs = [];
  const discoveredGlContexts = new Set();
  const discoveredGlPrograms = [];
  const discoveredAudioCtxs = [];
  const detachedDomNodes = [];
  const frozenContainers = [];
  const accessorDescriptors = [];
  const symbolProperties = [];
  const numericStateIndex = [];
  const retainers = [];
  const trackedNumericRoots = []; // for continuous timeline delta sampling
  const customGlobals = {};
  const enginesDetected = [];

  const registerBuffer = (buf, path, viewType, byteOffset, byteLength) => {
    try {
      if (!buf || typeof buf.byteLength !== "number") return;
      let rec = discoveredBuffers.get(buf);
      if (!rec) {
        rec = {
          idx: discoveredBuffers.size + 1,
          buf,
          byteLength: buf.byteLength,
          isShared: isSharedBuf(buf),
          paths: [],
          views: [],
        };
        discoveredBuffers.set(buf, rec);
        if (buf.byteLength >= 1024 && retainers.length < 180) {
          retainers.push(path + " -> " + (rec.isShared ? "SharedArrayBuffer" : "ArrayBuffer") + "(" + buf.byteLength + "B)");
        }
      }
      if (rec.paths.length < 6 && rec.paths.indexOf(path) < 0) rec.paths.push(path);
      if (viewType && rec.views.length < 8) {
        rec.views.push({ type: viewType, byteOffset: byteOffset || 0, byteLength: byteLength || buf.byteLength });
      }
    } catch (_) {}
  };

  // Detect game engines & frameworks strictly read-only
  const detectFramework = (name, prop) => {
    const d = safeOwnDesc(pageWin, prop);
    if (d && "value" in d && d.value !== undefined && d.value !== null) {
      enginesDetected.push({ name, global: prop, type: safeProtoName(d.value) });
      return d.value;
    }
    return null;
  };
  const frameworkSeeds = [];
  const pushSeed = (obj, path) => {
    if (obj && (typeof obj === "object" || typeof obj === "function")) {
      frameworkSeeds.push({ obj, path });
    }
  };
  [
    ["Unity", "unityInstance"], ["Unity", "gameInstance"], ["Emscripten", "Module"],
    ["Three.js", "THREE"], ["Babylon.js", "BABYLON"], ["PixiJS", "PIXI"],
    ["PixiJS", "__PIXI_APP__"], ["Phaser", "Phaser"], ["Godot", "Engine"],
    ["RPGMaker", "\x24gameParty"], ["RPGMaker", "\x24gameVariables"], ["Next.js", "__NEXT_DATA__"],
    ["Nuxt", "__NUXT__"], ["Redux", "__REDUX_STORE__"]
  ].forEach(([eng, g]) => {
    const v = detectFramework(eng, g);
    if (v) pushSeed(v, "window." + g);
  });

  // Discover React Fiber / Vue / Svelte / Alpine roots attached to DOM elements (read-only)
  try {
    const rootEls = doc.querySelectorAll("#root,#app,#__next,#game,#game-container,canvas,[id*='game']");
    for (let i = 0; i < Math.min(rootEls.length, 12); i++) {
      const rawEl = rootEls[i];
      const el = (rawEl && rawEl.wrappedJSObject) ? rawEl.wrappedJSObject : rawEl;
      if (!el) continue;
      let eks = [];
      try { eks = Object.getOwnPropertyNames(el); } catch (_) { continue; }
      for (let j = 0; j < Math.min(eks.length, 32); j++) {
        const k = eks[j];
        if (k.startsWith("__reactFiber") || k.startsWith("__reactContainer") || k.startsWith("__reactProps") ||
            k === "__vue__" || k === "__vue_app__" || k === "__vueParentComponent" || k === "\x24\x24" || k === "_x_dataStack") {
          const d = safeOwnDesc(el, k);
          if (d && "value" in d && d.value && typeof d.value === "object") {
            if (k.startsWith("__react")) enginesDetected.push({ name: "React", global: k.slice(0, 24), type: "Fiber" });
            else if (k.startsWith("__vue")) enginesDetected.push({ name: "Vue", global: k, type: "App" });
            else if (k === "\x24\x24") enginesDetected.push({ name: "Svelte", global: "\x24\x24", type: "Component" });
            pushSeed(d.value, "dom[" + i + "]." + k.slice(0, 28));
          }
        }
      }
    }
  } catch (_) {}

  // Collect own custom globals on pageWin strictly via getOwnPropertyDescriptor
  const visited = new WeakSet();
  const bfsQueue = [];
  let qHead = 0;
  let totalObjects = 0;
  let totalEstBytes = 0;
  let totalAbBytes = 0;
  let totalWasmBytes = 0;

  const summarizeLeaf = (v, depth) => {
    if (v === null) return null;
    const t = typeof v;
    if (t === "undefined") return "[undefined]";
    if (t === "boolean" || t === "number") return Number.isNaN(v) ? "NaN" : (v === Infinity ? "Infinity" : (v === -Infinity ? "-Infinity" : v));
    if (t === "bigint") return String(v) + "n";
    if (t === "symbol") return String(v);
    if (t === "string") return v.length > 4096 ? v.slice(0, 4096) + "...(" + v.length + " chars)" : v;
    if (t === "function") {
      let srcPreview = "";
      try {
        const fs = Function.prototype.toString.call(v);
        if (fs.indexOf("[native code]") < 0) srcPreview = fs.slice(0, 320);
      } catch (_) {}
      return { __fn: v.name || "anonymous", arity: v.length || 0, preview: srcPreview || "[native]" };
    }
    const cls = safeProtoName(v);
    const tagStr = (() => { try { return Object.prototype.toString.call(v); } catch (_) { return ""; } })();
    if (tagStr === "[object Date]" || cls === "Date") return { __type: "Date", iso: (typeof v.getTime === "function" && !isNaN(v.getTime())) ? v.toISOString() : "Invalid" };
    if (tagStr === "[object RegExp]" || cls === "RegExp") return { __type: "RegExp", source: String(v.source || ""), flags: String(v.flags || "") };
    if (tagStr === "[object Error]" || cls.endsWith("Error")) return { __type: cls, message: String(v.message || "").slice(0, 400), stack: String(v.stack || "").slice(0, 600) };
    if (isArrayBuf(v)) return { __type: isSharedBuf(v) ? "SharedArrayBuffer" : "ArrayBuffer", byteLength: v.byteLength };
    if (isBufferView(v)) return { __type: cls, byteOffset: v.byteOffset, byteLength: v.byteLength, length: v.length || v.byteLength };
    if (isNodeObj(v)) return { __type: cls, tag: v.nodeName, id: v.id || "", connected: !!v.isConnected };
    if (Array.isArray(v)) {
      if (depth >= 2) return { __type: "Array", length: v.length };
      return { __type: "Array", length: v.length, sample: v.slice(0, 12).map((x) => summarizeLeaf(x, depth + 1)) };
    }
    if (cls === "Map") {
      const entries = [];
      try {
        let mi = 0;
        v.forEach((mv, mk) => {
          if (mi++ < 16) entries.push([String(mk).slice(0, 80), summarizeLeaf(mv, depth + 1)]);
        });
      } catch (_) {}
      return { __type: "Map", size: v.size || 0, sample: entries };
    }
    if (cls === "Set") {
      const items = [];
      try {
        let si = 0;
        v.forEach((sv) => { if (si++ < 16) items.push(summarizeLeaf(sv, depth + 1)); });
      } catch (_) {}
      return { __type: "Set", size: v.size || 0, sample: items };
    }
    if (depth >= 2) return { __type: cls };
    const out = { __type: cls };
    try {
      const ks = Object.getOwnPropertyNames(v).slice(0, 28);
      for (const k of ks) {
        const d = safeOwnDesc(v, k);
        if (!d) continue;
        if ("value" in d) out[k] = summarizeLeaf(d.value, depth + 1);
        else out[k] = { __accessor: true, get: typeof d.get === "function", set: typeof d.set === "function" };
      }
    } catch (_) {}
    return out;
  };

  let winKeys = [];
  try { winKeys = Object.getOwnPropertyNames(pageWin).slice(0, 3500); } catch (_) {}
  let customCount = 0;
  for (let i = 0; i < winKeys.length; i++) {
    const k = winKeys[i];
    if (DEFAULT_WIN_GLOBALS.has(k) || BUILTIN_GLOBAL_RE.test(k)) continue;
    const d = safeOwnDesc(pageWin, k);
    if (!d) continue;
    if (!("value" in d)) {
      if (accessorDescriptors.length < 250) {
        accessorDescriptors.push({ path: "window." + k, hasGet: typeof d.get === "function", hasSet: typeof d.set === "function", configurable: !!d.configurable, enumerable: !!d.enumerable });
      }
      continue;
    }
    const v = d.value;
    if (customCount < 350) {
      customCount++;
      customGlobals[k] = summarizeLeaf(v, 0);
    }
    if (typeof v === "number" && Number.isFinite(v)) {
      if (numericStateIndex.length < 600) numericStateIndex.push({ path: "window." + k, val: v, kind: Number.isInteger(v) ? "i32" : "f64" });
      if (trackedNumericRoots.length < 64) trackedNumericRoots.push({ obj: pageWin, key: k, path: "window." + k, initial: v });
    } else if (v && (typeof v === "object" || typeof v === "function") && !isWindowLike(v)) {
      bfsQueue.push({ obj: v, path: "window." + k, depth: 1 });
    }
  }
  for (const s of frameworkSeeds) {
    if (!isWindowLike(s.obj)) bfsQueue.push({ obj: s.obj, path: s.path, depth: 1 });
  }

  // Same-origin iframe custom globals
  const iframeInfos = [];
  try {
    const frames = doc.querySelectorAll("iframe, frame");
    for (let fi = 0; fi < Math.min(frames.length, 20); fi++) {
      const fr = frames[fi];
      const fMeta = {
        index: fi + 1,
        src: fr.getAttribute("src") || "",
        name: fr.getAttribute("name") || "",
        id: fr.id || "",
        sandbox: fr.getAttribute("sandbox") || "",
        allow: fr.getAttribute("allow") || "",
        width: fr.clientWidth || 0,
        height: fr.clientHeight || 0,
        sameOrigin: false,
        customGlobalCount: 0,
      };
      try {
        const fw = (fr.contentWindow && fr.contentWindow.wrappedJSObject) ? fr.contentWindow.wrappedJSObject : fr.contentWindow;
        const fdoc = fr.contentDocument;
        if (fw && fdoc && fdoc.documentElement) {
          fMeta.sameOrigin = true;
          fMeta.title = fdoc.title || "";
          fMeta.domNodes = fdoc.querySelectorAll("*").length;
          const fks = Object.getOwnPropertyNames(fw).slice(0, 1000);
          for (const fk of fks) {
            if (DEFAULT_WIN_GLOBALS.has(fk) || BUILTIN_GLOBAL_RE.test(fk)) continue;
            fMeta.customGlobalCount++;
            const fd = safeOwnDesc(fw, fk);
            if (fd && "value" in fd && fd.value && typeof fd.value === "object" && !isWindowLike(fd.value) && bfsQueue.length < 5000) {
              bfsQueue.push({ obj: fd.value, path: "iframe#" + (fi + 1) + "." + fk, depth: 1 });
            }
          }
        }
      } catch (_) {}
      iframeInfos.push(fMeta);
    }
  } catch (_) {}

  // Bounded Level 1-10 Object Graph BFS (strictly READ-ONLY, max 4000 nodes, max 850ms)
  const bfsDeadline = Date.now() + 850;
  const MAX_NODES = 4000;
  const MAX_DEPTH = 6;
  while (qHead < bfsQueue.length && totalObjects < MAX_NODES) {
    if ((totalObjects & 127) === 0 && Date.now() > bfsDeadline) break;
    const item = bfsQueue[qHead++];
    const obj = item.obj;
    if (!obj || (typeof obj !== "object" && typeof obj !== "function")) continue;
    if (isWindowLike(obj)) continue;
    try {
      if (visited.has(obj)) continue;
      visited.add(obj);
    } catch (_) { continue; }

    totalObjects++;
    const cls = safeProtoName(obj);
    let estBytes = 64;

    // Classify specialized browser / game / runtime objects
    try {
      if (isArrayBuf(obj)) {
        estBytes = 64 + (obj.byteLength || 0);
        totalAbBytes += (obj.byteLength || 0);
        registerBuffer(obj, item.path, isSharedBuf(obj) ? "SharedArrayBuffer" : "ArrayBuffer", 0, obj.byteLength || 0);
        bumpCtor(cls, estBytes);
        totalEstBytes += estBytes;
        continue;
      }
      if (isBufferView(obj)) {
        estBytes = 64 + (obj.byteLength || 0);
        if (obj.buffer) registerBuffer(obj.buffer, item.path, cls, obj.byteOffset || 0, obj.byteLength || 0);
        bumpCtor(cls, estBytes);
        totalEstBytes += estBytes;
        continue;
      }
      const WasmNS = (pageWin && pageWin.WebAssembly) || (typeof WebAssembly !== "undefined" ? WebAssembly : null);
      if (WasmNS) {
        const objTag = (() => { try { return Object.prototype.toString.call(obj); } catch (_) { return ""; } })();
        if (objTag === "[object WebAssembly.Memory]" || cls === "Memory" || (WasmNS.Memory && obj instanceof WasmNS.Memory)) {
          const b = obj.buffer;
          const bl = b ? b.byteLength : 0;
          estBytes = 128 + bl;
          totalWasmBytes += bl;
          if (discoveredWasmMems.length < 32) {
            discoveredWasmMems.push({ path: item.path, mem: obj, byteLength: bl, pages: Math.floor(bl / 65536), isShared: isSharedBuf(b) });
          }
          if (retainers.length < 180) retainers.push(item.path + " -> WebAssembly.Memory(" + bl + "B)");
          bumpCtor("WebAssembly.Memory", estBytes);
          totalEstBytes += estBytes;
          continue;
        }
        if (objTag === "[object WebAssembly.Instance]" || cls === "Instance" || (WasmNS.Instance && obj instanceof WasmNS.Instance)) {
          if (discoveredWasmInstances.length < 32) discoveredWasmInstances.push({ path: item.path, inst: obj });
          if (obj.exports && typeof obj.exports === "object" && item.depth < MAX_DEPTH) {
            bfsQueue.push({ obj: obj.exports, path: item.path + ".exports", depth: item.depth + 1 });
          }
          bumpCtor("WebAssembly.Instance", 256);
          totalEstBytes += 256;
          continue;
        }
        if (objTag === "[object WebAssembly.Module]" || cls === "Module" || (WasmNS.Module && obj instanceof WasmNS.Module)) {
          if (discoveredWasmModules.length < 32) discoveredWasmModules.push({ path: item.path, mod: obj });
          bumpCtor("WebAssembly.Module", 256);
          totalEstBytes += 256;
          continue;
        }
        if (objTag === "[object WebAssembly.Table]" || cls === "Table" || (WasmNS.Table && obj instanceof WasmNS.Table)) {
          if (discoveredWasmTables.length < 32) discoveredWasmTables.push({ path: item.path, length: obj.length || 0 });
          bumpCtor("WebAssembly.Table", 128);
          totalEstBytes += 128;
          continue;
        }
        if (objTag === "[object WebAssembly.Global]" || cls === "Global" || (WasmNS.Global && obj instanceof WasmNS.Global)) {
          if (discoveredWasmGlobals.length < 64) {
            let gv = null;
            try { gv = typeof obj.value === "bigint" ? String(obj.value) + "n" : obj.value; } catch (_) {}
            discoveredWasmGlobals.push({ path: item.path, value: gv });
          }
          bumpCtor("WebAssembly.Global", 48);
          totalEstBytes += 48;
          continue;
        }
      }
      if (cls === "Blob" || cls === "File") {
        const sz = Number(obj.size) || 0;
        estBytes = 96 + sz;
        if (discoveredBlobs.length < 48) {
          discoveredBlobs.push({ path: item.path, blob: obj, size: sz, type: String(obj.type || ""), name: cls === "File" ? String(obj.name || "") : "" });
        }
        if (retainers.length < 180) retainers.push(item.path + " -> " + cls + "(" + sz + "B)");
        bumpCtor(cls, estBytes);
        totalEstBytes += estBytes;
        continue;
      }
      if (cls === "Worker" || cls === "SharedWorker" || cls === "MessagePort" || cls === "BroadcastChannel" || cls === "OffscreenCanvas") {
        if (discoveredWorkers.length < 64) {
          discoveredWorkers.push({
            path: item.path,
            type: cls,
            name: typeof obj.name === "string" ? obj.name : "",
            width: cls === "OffscreenCanvas" ? (obj.width || 0) : undefined,
            height: cls === "OffscreenCanvas" ? (obj.height || 0) : undefined,
          });
        }
        if (retainers.length < 180) retainers.push(item.path + " -> " + cls);
        bumpCtor(cls, 512);
        totalEstBytes += 512;
        continue;
      }
      if (cls === "WebSocket") {
        if (discoveredSockets.length < 48) {
          discoveredSockets.push({
            path: item.path,
            url: String(obj.url || ""),
            readyState: obj.readyState,
            protocol: String(obj.protocol || ""),
            extensions: String(obj.extensions || ""),
            bufferedAmount: obj.bufferedAmount || 0,
            binaryType: String(obj.binaryType || ""),
          });
        }
        if (retainers.length < 180) retainers.push(item.path + " -> WebSocket(" + String(obj.url || "").slice(0, 80) + ")");
        bumpCtor("WebSocket", 512);
        totalEstBytes += 512;
        continue;
      }
      if (cls === "RTCPeerConnection") {
        if (discoveredRtcPcs.length < 16) discoveredRtcPcs.push({ path: item.path, pc: obj });
        if (retainers.length < 180) retainers.push(item.path + " -> RTCPeerConnection");
        bumpCtor("RTCPeerConnection", 1024);
        totalEstBytes += 1024;
        continue;
      }
      if (cls === "WebGLRenderingContext" || cls === "WebGL2RenderingContext") {
        discoveredGlContexts.add(obj);
        if (retainers.length < 180) retainers.push(item.path + " -> " + cls);
        bumpCtor(cls, 2048);
        totalEstBytes += 2048;
        continue;
      }
      if (cls === "WebGLProgram") {
        if (discoveredGlPrograms.length < 64) discoveredGlPrograms.push({ path: item.path, prog: obj });
        bumpCtor(cls, 256);
        totalEstBytes += 256;
        continue;
      }
      if (cls === "AudioContext" || cls === "OfflineAudioContext" || cls === "webkitAudioContext") {
        if (discoveredAudioCtxs.length < 16) {
          discoveredAudioCtxs.push({
            path: item.path,
            type: cls,
            sampleRate: obj.sampleRate || 0,
            state: String(obj.state || ""),
            currentTime: obj.currentTime || 0,
            baseLatency: obj.baseLatency || 0,
            channelCount: obj.destination ? (obj.destination.channelCount || 0) : 0,
          });
        }
        bumpCtor(cls, 1024);
        totalEstBytes += 1024;
        continue;
      }
      if (isNodeObj(obj)) {
        const connected = !!obj.isConnected;
        if (!connected && detachedDomNodes.length < 200) {
          detachedDomNodes.push({
            path: item.path,
            tag: obj.nodeName,
            id: obj.id || "",
            className: typeof obj.className === "string" ? obj.className.slice(0, 120) : "",
            childCount: obj.childElementCount || 0,
          });
          if (retainers.length < 180) retainers.push(item.path + " -> Detached<" + obj.nodeName + ">");
        }
        bumpCtor(cls, 192);
        totalEstBytes += 192;
        continue;
      }
    } catch (_) {}

    // Check frozen/sealed/non-extensible state for Level 5
    try {
      if (item.depth <= 3 && frozenContainers.length < 120 && typeof obj === "object") {
        if (Object.isFrozen(obj)) frozenContainers.push({ path: item.path, cls, state: "frozen" });
        else if (Object.isSealed(obj)) frozenContainers.push({ path: item.path, cls, state: "sealed" });
        else if (!Object.isExtensible(obj)) frozenContainers.push({ path: item.path, cls, state: "non-extensible" });
      }
      if (item.depth <= 3 && symbolProperties.length < 120 && typeof obj === "object") {
        const syms = Object.getOwnPropertySymbols(obj);
        if (syms.length > 0) {
          symbolProperties.push({ path: item.path, symbols: syms.slice(0, 12).map((s) => String(s)) });
        }
      }
    } catch (_) {}

    // Walk Map / Set / Array / Plain Object children
    if (cls === "Map") {
      estBytes = 96 + (obj.size || 0) * 32;
      bumpCtor("Map", estBytes);
      totalEstBytes += estBytes;
      if (item.depth < MAX_DEPTH) {
        try {
          let mi = 0;
          obj.forEach((mv, mk) => {
            if (mi++ >= 80) return;
            const mp = item.path + "[" + String(mk).slice(0, 32) + "]";
            if (typeof mv === "number" && Number.isFinite(mv) && numericStateIndex.length < 600) {
              numericStateIndex.push({ path: mp, val: mv, kind: Number.isInteger(mv) ? "i32" : "f64" });
            } else if (mv && (typeof mv === "object" || typeof mv === "function") && !isWindowLike(mv) && bfsQueue.length < 9000) {
              bfsQueue.push({ obj: mv, path: mp, depth: item.depth + 1 });
            }
          });
        } catch (_) {}
      }
      continue;
    }
    if (cls === "Set") {
      estBytes = 96 + (obj.size || 0) * 24;
      bumpCtor("Set", estBytes);
      totalEstBytes += estBytes;
      if (item.depth < MAX_DEPTH) {
        try {
          let si = 0;
          obj.forEach((sv) => {
            if (si++ >= 60) return;
            if (sv && (typeof sv === "object" || typeof sv === "function") && !isWindowLike(sv) && bfsQueue.length < 9000) {
              bfsQueue.push({ obj: sv, path: item.path + "{#" + si + "}", depth: item.depth + 1 });
            }
          });
        } catch (_) {}
      }
      continue;
    }

    if (Array.isArray(obj)) {
      estBytes = 64 + Math.min(obj.length, 4096) * 8;
      if (obj.length >= 200 && retainers.length < 180) retainers.push(item.path + " -> Array(" + obj.length + ")");
      bumpCtor("Array", estBytes);
      totalEstBytes += estBytes;
      if (item.depth < MAX_DEPTH) {
        const lim = Math.min(obj.length, 48);
        for (let ai = 0; ai < lim; ai++) {
          const d = safeOwnDesc(obj, String(ai));
          if (!d || !("value" in d)) continue;
          const av = d.value;
          if (typeof av === "string") totalEstBytes += Math.min(av.length * 2, 32768);
          else if (typeof av === "number" && Number.isFinite(av) && numericStateIndex.length < 600 && ai < 12) {
            numericStateIndex.push({ path: item.path + "[" + ai + "]", val: av, kind: Number.isInteger(av) ? "i32" : "f64" });
          } else if (av && (typeof av === "object" || typeof av === "function") && !isWindowLike(av) && bfsQueue.length < 9000) {
            bfsQueue.push({ obj: av, path: item.path + "[" + ai + "]", depth: item.depth + 1 });
          }
        }
      }
      continue;
    }

    let ownKeys = [];
    try { ownKeys = Object.getOwnPropertyNames(obj); } catch (_) { continue; }
    estBytes = 64 + Math.min(ownKeys.length, 256) * 24;
    bumpCtor(cls, estBytes);
    totalEstBytes += estBytes;

    if (item.depth >= MAX_DEPTH) continue;
    const kLim = Math.min(ownKeys.length, 96);
    for (let ki = 0; ki < kLim; ki++) {
      const k = ownKeys[ki];
      if (k === "__proto__" || k === "prototype" || k === "constructor") continue;
      const d = safeOwnDesc(obj, k);
      if (!d) continue;
      const np = item.path + "." + k;
      if (!("value" in d)) {
        if (accessorDescriptors.length < 250 && item.depth <= 3) {
          accessorDescriptors.push({ path: np, hasGet: typeof d.get === "function", hasSet: typeof d.set === "function", configurable: !!d.configurable, enumerable: !!d.enumerable });
        }
        continue;
      }
      if ((d.writable === false || d.configurable === false) && item.depth <= 2 && accessorDescriptors.length < 250) {
        accessorDescriptors.push({ path: np, writable: !!d.writable, configurable: !!d.configurable, enumerable: !!d.enumerable, valueType: typeof d.value });
      }
      const v = d.value;
      if (typeof v === "string") {
        totalEstBytes += Math.min(v.length * 2, 32768);
      } else if (typeof v === "number" && Number.isFinite(v)) {
        if (numericStateIndex.length < 600) numericStateIndex.push({ path: np, val: v, kind: Number.isInteger(v) ? "i32" : "f64" });
        if (trackedNumericRoots.length < 64 && item.depth <= 2) trackedNumericRoots.push({ obj, key: k, path: np, initial: v });
      } else if (v && (typeof v === "object" || typeof v === "function") && !isWindowLike(v) && bfsQueue.length < 9000) {
        bfsQueue.push({ obj: v, path: np, depth: item.depth + 1 });
      }
    }
  }

  // Deduplicate enginesDetected
  const uniqEngines = [];
  const engSeen = new Set();
  for (const e of enginesDetected) {
    const sig = e.name + ":" + e.global;
    if (!engSeen.has(sig)) { engSeen.add(sig); uniqEngines.push(e); }
  }

  // Build C++20 Heap Snapshot raw payload & dispatch to NativeDevToolsCore.indexHeapSnapshot!
  const domNodeCount = (() => { try { return doc.querySelectorAll("*").length; } catch (_) { return 0; } })();
  const ctorArr = Array.from(ctorMap.entries())
    .sort((a, b) => b[1].b - a[1].b)
    .slice(0, 120)
    .map(([n, v]) => ({ n, c: v.c, b: v.b }));
  const perfMem = (performance && performance.memory) ? {
    usedJSHeapSize: performance.memory.usedJSHeapSize || 0,
    totalJSHeapSize: performance.memory.totalJSHeapSize || 0,
    jsHeapSizeLimit: performance.memory.jsHeapSizeLimit || 0,
  } : null;
  const heapRawPayload = {
    ts: Date.now(),
    domNodes: domNodeCount,
    detachedDom: detachedDomNodes.length,
    abBytes: totalAbBytes,
    wasmBytes: totalWasmBytes,
    jsHeapUsed: perfMem ? perfMem.usedJSHeapSize : 0,
    jsHeapTotal: perfMem ? perfMem.totalJSHeapSize : 0,
    jsHeapLimit: perfMem ? perfMem.jsHeapSizeLimit : 0,
    retainers: retainers.slice(0, 64),
    ctors: ctorArr,
  };
  if (typeof sendHeapRaw === "function") {
    try { await sendHeapRaw(1, JSON.stringify(heapRawPayload)); } catch (_) {}
  }

  // LEVEL 1 output
  const l1Data = {
    level: 1,
    zeroPageCodeMutation: true,
    capturedAt: new Date().toISOString(),
    bfsMs: Date.now() - tStart,
    objectsWalked: totalObjects,
    estimatedBytes: totalEstBytes,
    arrayBufferBytes: totalAbBytes,
    wasmMemoryBytes: totalWasmBytes,
    jsHeap: perfMem,
    enginesDetected: uniqEngines,
    ctorHistogram: ctorArr,
    customGlobalsCount: Object.keys(customGlobals).length,
    customGlobals,
    numericStateCount: numericStateIndex.length,
    numericStateIndex,
  };
  await sendText("memory/l1-js-heap-graph.json", JSON.stringify(l1Data, null, 2));

  // LEVEL 2: Deep DOM, Shadow DOM, Detached DOM, Controls, CSS vars, Web Animations, Media
  try {
    const tagCounts = {};
    const dataAttrs = [];
    const shadowTrees = [];
    const allEls = doc.querySelectorAll("*");
    const elLim = Math.min(allEls.length, 6000);
    for (let i = 0; i < elLim; i++) {
      const el = allEls[i];
      const tn = el.tagName || "UNKNOWN";
      tagCounts[tn] = (tagCounts[tn] || 0) + 1;
      if (el.shadowRoot && shadowTrees.length < 32) {
        try {
          shadowTrees.push({
            hostTag: tn,
            hostId: el.id || "",
            hostClass: typeof el.className === "string" ? el.className.slice(0, 120) : "",
            mode: el.shadowRoot.mode || "open",
            html: String(el.shadowRoot.innerHTML || "").slice(0, 65536),
          });
        } catch (_) {}
      }
      if (dataAttrs.length < 200 && el.attributes) {
        let dObj = null;
        for (let ai = 0; ai < el.attributes.length; ai++) {
          const at = el.attributes[ai];
          if (at && at.name && at.name.startsWith("data-")) {
            if (!dObj) dObj = {};
            dObj[at.name] = String(at.value || "").slice(0, 200);
          }
        }
        if (dObj) dataAttrs.push({ tag: tn, id: el.id || "", data: dObj });
      }
    }

    const controls = [];
    const ctrlNodes = doc.querySelectorAll("input,textarea,select,progress,meter,[contenteditable='true'],[aria-valuenow]");
    for (let i = 0; i < Math.min(ctrlNodes.length, 300); i++) {
      const el = ctrlNodes[i];
      const inputType = String(el.type || "").toLowerCase();
      const isSecret = inputType === "password" && (!incCookies || incognito);
      controls.push({
        tag: el.tagName,
        id: el.id || "",
        name: el.name || "",
        type: inputType,
        role: el.getAttribute("role") || "",
        ariaValueNow: el.getAttribute("aria-valuenow"),
        value: isSecret ? "[REDACTED_PASSWORD]" : String(el.value !== undefined ? el.value : (el.textContent || "")).slice(0, 500),
        checked: typeof el.checked === "boolean" ? el.checked : undefined,
        disabled: !!el.disabled,
        readOnly: !!el.readOnly,
      });
    }

    const scriptsInv = Array.from(doc.querySelectorAll("script")).slice(0, 250).map((s, idx) => {
      const src = s.getAttribute("src") || "";
      const txt = src ? "" : String(s.textContent || "");
      return {
        idx,
        src,
        type: s.getAttribute("type") || "text/javascript",
        async: !!s.async,
        defer: !!s.defer,
        inlineChars: txt.length,
        inlineHash: txt ? (hashFn(txt.slice(0, 65536)) >>> 0).toString(16) : "",
      };
    });

    const metas = Array.from(doc.querySelectorAll("meta")).slice(0, 100).map((m) => ({
      name: m.getAttribute("name") || m.getAttribute("property") || m.getAttribute("http-equiv") || "",
      content: String(m.getAttribute("content") || "").slice(0, 500),
    }));

    const mediaEls = Array.from(doc.querySelectorAll("video,audio")).slice(0, 32).map((m) => {
      const bufRanges = [];
      try {
        for (let bi = 0; bi < Math.min(m.buffered.length, 8); bi++) {
          bufRanges.push([Number(m.buffered.start(bi).toFixed(2)), Number(m.buffered.end(bi).toFixed(2))]);
        }
      } catch (_) {}
      return {
        tag: m.tagName,
        id: m.id || "",
        src: m.currentSrc || m.getAttribute("src") || "",
        currentTime: Number((m.currentTime || 0).toFixed(3)),
        duration: Number.isFinite(m.duration) ? Number(m.duration.toFixed(3)) : null,
        paused: !!m.paused,
        muted: !!m.muted,
        volume: m.volume,
        readyState: m.readyState,
        networkState: m.networkState,
        videoWidth: m.videoWidth || 0,
        videoHeight: m.videoHeight || 0,
        buffered: bufRanges,
      };
    });

    const cssVars = {};
    try {
      const cs = getComputedStyle(doc.documentElement);
      let vc = 0;
      for (let i = 0; i < cs.length && vc < 200; i++) {
        const prop = cs[i];
        if (prop && prop.startsWith("--")) {
          cssVars[prop] = cs.getPropertyValue(prop).trim().slice(0, 200);
          vc++;
        }
      }
    } catch (_) {}

    const activeAnims = [];
    try {
      if (typeof doc.getAnimations === "function") {
        const anims = doc.getAnimations();
        for (let i = 0; i < Math.min(anims.length, 80); i++) {
          const a = anims[i];
          activeAnims.push({
            id: a.id || "",
            name: a.animationName || "",
            playState: a.playState || "",
            currentTime: a.currentTime,
            startTime: a.startTime,
            playbackRate: a.playbackRate,
          });
        }
      }
    } catch (_) {}

    const l2Data = {
      level: 2,
      totalElements: allEls.length,
      tagCounts,
      viewport: {
        innerWidth: window.innerWidth,
        innerHeight: window.innerHeight,
        scrollX: window.scrollX || 0,
        scrollY: window.scrollY || 0,
        dpr: window.devicePixelRatio || 1,
        visualViewport: window.visualViewport ? {
          width: window.visualViewport.width,
          height: window.visualViewport.height,
          scale: window.visualViewport.scale,
          offsetTop: window.visualViewport.offsetTop,
          offsetLeft: window.visualViewport.offsetLeft,
        } : null,
      },
      visibilityState: doc.visibilityState || "",
      compatMode: doc.compatMode || "",
      activeElement: doc.activeElement ? { tag: doc.activeElement.tagName, id: doc.activeElement.id || "" } : null,
      metas,
      scripts: scriptsInv,
      controls,
      dataAttributes: dataAttrs,
      rootCssCustomProperties: cssVars,
      activeAnimations: activeAnims,
      mediaElements: mediaEls,
      shadowRootCount: shadowTrees.length,
      detachedDomCount: detachedDomNodes.length,
      detachedDomNodes,
    };
    await sendText("memory/l2-dom-and-ui.json", JSON.stringify(l2Data, null, 2));
    if (shadowTrees.length > 0) {
      await sendText("memory/l2-shadow-dom.json", JSON.stringify(shadowTrees, null, 2));
    }
  } catch (_) {}

  // LEVEL 3: Binary Buffers (ArrayBuffer, SharedArrayBuffer, TypedArrays, DataViews, discovered Blobs)
  try {
    const binaryMeta = [];
    let binaryDumpBytes = 0;
    const MAX_BINARY_DUMP_TOTAL = 16 * 1024 * 1024;
    const MAX_SINGLE_BINARY_DUMP = 4 * 1024 * 1024;
    for (const rec of discoveredBuffers.values()) {
      const bl = rec.byteLength || 0;
      let u8 = null;
      let detached = false;
      try { u8 = new Uint8Array(rec.buf); } catch (_e1) { try { u8 = new pageWin.Uint8Array(rec.buf); } catch (_e2) { detached = true; } }
      const entry = {
        idx: rec.idx,
        byteLength: bl,
        isSharedArrayBuffer: rec.isShared,
        detached,
        paths: rec.paths,
        views: rec.views,
      };
      if (u8 && bl > 0) {
        const st = bytesEntropyAndStats(u8);
        entry.entropy = st.entropy;
        entry.nonZeroRatio = st.nonZeroRatio;
        entry.hexHead = toHexSlice(u8, 0, 64);
        if (bl > 64) entry.hexTail = toHexSlice(u8, Math.max(64, bl - 32), 32);
        entry.stringsSample = extractPrintableStrings(u8, 24, 5);
        // Dump actual binary file for non-zero buffers within RAM/ZIP budget!
        if (st.nonZeroRatio > 0 && bl <= MAX_SINGLE_BINARY_DUMP && binaryDumpBytes + bl <= MAX_BINARY_DUMP_TOTAL && totalRef.bytes + bl < maxTotalBytes) {
          const vType = safePartFn((rec.views[0] && rec.views[0].type) || (rec.isShared ? "sab" : "ab"));
          const bpath = "memory/binary/buf-" + rec.idx + "_" + vType + "_" + bl + "B.bin";
          // Copy slice in case SharedArrayBuffer or live mutation occurs while encoding
          const copy = new Uint8Array(bl);
          copy.set(u8);
          await sendBytes(bpath, copy);
          binaryDumpBytes += bl;
          totalRef.bytes += bl;
          entry.dumpedPath = bpath;
          index.push({ path: bpath, url: "memory://binary/" + rec.idx, kind: "memory:binary-buffer", type: "application/octet-stream", size: bl });
        }
      }
      binaryMeta.push(entry);
    }

    const blobMeta = [];
    for (let bi = 0; bi < discoveredBlobs.length; bi++) {
      const b = discoveredBlobs[bi];
      const bm = { idx: bi + 1, path: b.path, size: b.size, type: b.type, name: b.name };
      if (b.size > 0 && b.size <= MAX_SINGLE_BINARY_DUMP && binaryDumpBytes + b.size <= MAX_BINARY_DUMP_TOTAL && totalRef.bytes + b.size < maxTotalBytes) {
        try {
          const ab = await b.blob.arrayBuffer();
          const u8 = new Uint8Array(ab);
          const bp = "memory/blobs/discovered-" + (bi + 1) + extFromTypeFn(b.type, ".bin");
          await sendBytes(bp, u8);
          binaryDumpBytes += u8.length;
          totalRef.bytes += u8.length;
          bm.dumpedPath = bp;
          index.push({ path: bp, url: "memory://blob/" + (bi + 1), kind: "memory:discovered-blob", type: b.type || "application/octet-stream", size: u8.length });
        } catch (_) {}
      }
      blobMeta.push(bm);
    }

    await sendText("memory/l3-binary-buffers.json", JSON.stringify({
      level: 3,
      totalBuffersDiscovered: binaryMeta.length,
      totalArrayBufferBytes: totalAbBytes,
      totalBinaryBytesDumped: binaryDumpBytes,
      buffers: binaryMeta,
      discoveredBlobs: blobMeta,
    }, null, 2));
  } catch (_) {}

  // LEVEL 4: Extended Origin Storage (StorageManager estimate, OPFS, Permissions, Cookie metadata, History/Origin)
  if (incStorage) {
    try {
      const storageEst = (navigator.storage && typeof navigator.storage.estimate === "function")
        ? await navigator.storage.estimate().catch(() => null)
        : null;
      const persisted = (navigator.storage && typeof navigator.storage.persisted === "function")
        ? await navigator.storage.persisted().catch(() => null)
        : null;

      // Origin Private File System (OPFS) read-only recursive inspection & small file dump
      const opfsFiles = [];
      let opfsDumpedBytes = 0;
      const MAX_OPFS_DUMP = 6 * 1024 * 1024;
      try {
        if (navigator.storage && typeof navigator.storage.getDirectory === "function") {
          const rootDir = await navigator.storage.getDirectory();
          const walkOpfs = async (dirHandle, prefix, depth) => {
            if (depth > 4 || opfsFiles.length >= 100 || !dirHandle || typeof dirHandle.entries !== "function") return;
            for await (const [name, handle] of dirHandle.entries()) {
              if (opfsFiles.length >= 100) break;
              const rel = prefix ? (prefix + "/" + safePartFn(name)) : safePartFn(name);
              if (handle.kind === "directory") {
                opfsFiles.push({ path: rel, kind: "directory" });
                await walkOpfs(handle, rel, depth + 1);
              } else if (handle.kind === "file") {
                try {
                  const file = await handle.getFile();
                  const row = { path: rel, kind: "file", size: file.size, type: file.type || "", lastModified: file.lastModified };
                  if (file.size > 0 && file.size <= 2 * 1024 * 1024 && opfsDumpedBytes + file.size <= MAX_OPFS_DUMP) {
                    const u8 = new Uint8Array(await file.arrayBuffer());
                    const outP = "memory/opfs/" + rel;
                    await sendBytes(outP, u8);
                    opfsDumpedBytes += u8.length;
                    totalRef.bytes += u8.length;
                    row.dumpedPath = outP;
                    index.push({ path: outP, url: "opfs://" + rel, kind: "memory:opfs", type: file.type || "application/octet-stream", size: u8.length });
                  }
                  opfsFiles.push(row);
                } catch (_) {}
              }
            }
          };
          await walkOpfs(rootDir, "", 0);
        }
      } catch (_) {}

      const permissions = {};
      if (navigator.permissions && typeof navigator.permissions.query === "function") {
        for (const pname of ["notifications", "geolocation", "persistent-storage", "camera", "microphone", "clipboard-read", "midi"]) {
          try {
            const st = await navigator.permissions.query({ name: pname });
            if (st && st.state) permissions[pname] = st.state;
          } catch (_) {}
        }
      }

      const rawCookie = (() => { try { return String(doc.cookie || ""); } catch (_) { return ""; } })();
      const cookieNames = rawCookie ? rawCookie.split(";").map((c) => c.trim().split("=")[0]).filter(Boolean) : [];

      await sendText("memory/l4-storage-and-origin.json", JSON.stringify({
        level: 4,
        origin: location.origin || "",
        href: location.href || "",
        referrer: doc.referrer || "",
        historyLength: window.history ? window.history.length : 0,
        isSecureContext: !!window.isSecureContext,
        crossOriginIsolated: !!window.crossOriginIsolated,
        storageEstimate: storageEst,
        storagePersisted: persisted,
        opfsEntryCount: opfsFiles.length,
        opfsFiles,
        permissions,
        documentCookieCount: cookieNames.length,
        documentCookieNames: cookieNames,
        documentCookiesRaw: (incCookies && !incognito) ? rawCookie : "[REDACTED_BY_PRIVACY_POLICY]",
      }, null, 2));
    } catch (_) {}
  }

  // LEVEL 5: Property Descriptors, Frozen/Sealed State, Symbols & Read-Only Native API Integrity Audit
  try {
    const checkApi = (label, fn) => {
      try {
        if (typeof fn !== "function") return { api: label, status: "absent" };
        const src = Function.prototype.toString.call(fn);
        const isNat = src.indexOf("[native code]") >= 0;
        return { api: label, status: isNat ? "native" : "wrapped_or_modified", preview: isNat ? "[native code]" : src.slice(0, 160) };
      } catch (e) {
        return { api: label, status: "unreadable" };
      }
    };
    const apiAudit = [
      checkApi("window.fetch", pageWin.fetch),
      checkApi("XMLHttpRequest.prototype.open", pageWin.XMLHttpRequest && pageWin.XMLHttpRequest.prototype && pageWin.XMLHttpRequest.prototype.open),
      checkApi("window.WebSocket", pageWin.WebSocket),
      checkApi("WebAssembly.instantiate", pageWin.WebAssembly && pageWin.WebAssembly.instantiate),
      checkApi("WebAssembly.instantiateStreaming", pageWin.WebAssembly && pageWin.WebAssembly.instantiateStreaming),
      checkApi("WebAssembly.Memory", pageWin.WebAssembly && pageWin.WebAssembly.Memory),
      checkApi("window.ArrayBuffer", pageWin.ArrayBuffer),
      checkApi("window.SharedArrayBuffer", pageWin.SharedArrayBuffer),
      checkApi("window.Worker", pageWin.Worker),
      checkApi("window.requestAnimationFrame", pageWin.requestAnimationFrame),
      checkApi("Date.now", pageWin.Date && pageWin.Date.now),
      checkApi("performance.now", pageWin.performance && pageWin.performance.now),
      checkApi("Storage.prototype.getItem", pageWin.Storage && pageWin.Storage.prototype && pageWin.Storage.prototype.getItem),
      checkApi("Object.defineProperty", pageWin.Object && pageWin.Object.defineProperty),
      checkApi("JSON.parse", pageWin.JSON && pageWin.JSON.parse),
      checkApi("JSON.stringify", pageWin.JSON && pageWin.JSON.stringify),
      checkApi("crypto.getRandomValues", pageWin.crypto && pageWin.crypto.getRandomValues),
      checkApi("HTMLCanvasElement.prototype.toDataURL", pageWin.HTMLCanvasElement && pageWin.HTMLCanvasElement.prototype && pageWin.HTMLCanvasElement.prototype.toDataURL),
      checkApi("CanvasRenderingContext2D.prototype.fillText", pageWin.CanvasRenderingContext2D && pageWin.CanvasRenderingContext2D.prototype && pageWin.CanvasRenderingContext2D.prototype.fillText),
      checkApi("WebGLRenderingContext.prototype.drawElements", pageWin.WebGLRenderingContext && pageWin.WebGLRenderingContext.prototype && pageWin.WebGLRenderingContext.prototype.drawElements),
      checkApi("WebGL2RenderingContext.prototype.drawElements", pageWin.WebGL2RenderingContext && pageWin.WebGL2RenderingContext.prototype && pageWin.WebGL2RenderingContext.prototype.drawElements),
      checkApi("console.log", pageWin.console && pageWin.console.log),
    ];
    await sendText("memory/l5-descriptors-and-prototypes.json", JSON.stringify({
      level: 5,
      zeroPageCodeMutation: true,
      frozenOrSealedCount: frozenContainers.length,
      frozenOrSealedContainers: frozenContainers,
      accessorAndRestrictedCount: accessorDescriptors.length,
      accessorAndRestrictedDescriptors: accessorDescriptors,
      symbolKeyObjectsCount: symbolProperties.length,
      symbolKeyObjects: symbolProperties,
      nativeApiIntegrityAudit: apiAudit,
    }, null, 2));
  } catch (_) {}

  // LEVEL 6: WebAssembly Linear Memory (Raw or Sparse Non-Zero 64KB Page Dumps!), Modules, Instances, Tables, Globals
  try {
    const wasmMemMeta = [];
    let wasmDumpTotal = 0;
    const MAX_WASM_DUMP_TOTAL = 16 * 1024 * 1024;
    for (let wi = 0; wi < discoveredWasmMems.length; wi++) {
      const wm = discoveredWasmMems[wi];
      const buf = wm.mem.buffer;
      const bl = buf ? buf.byteLength : 0;
      const pages = Math.floor(bl / 65536);
      const row = {
        idx: wi + 1,
        path: wm.path,
        byteLength: bl,
        pages,
        isShared: wm.isShared,
        nonZeroPages: 0,
        zeroPages: 0,
        stringsSample: [],
      };
      if (buf && bl > 0) {
        const u8 = (() => { try { return new Uint8Array(buf); } catch (_) { return new pageWin.Uint8Array(buf); } })();
        const nonZeroPageIds = [];
        for (let p = 0; p < pages; p++) {
          const base = p * 65536;
          let hasNz = false;
          // Fast stride check with uint32 view
          const u32 = (() => { try { return new Uint32Array(buf, base, 16384); } catch (_) { return new pageWin.Uint32Array(buf, base, 16384); } })();
          for (let k = 0; k < 16384; k++) {
            if (u32[k] !== 0) { hasNz = true; break; }
          }
          if (hasNz) nonZeroPageIds.push(p);
        }
        row.nonZeroPages = nonZeroPageIds.length;
        row.zeroPages = pages - nonZeroPageIds.length;
        row.nonZeroBytes = nonZeroPageIds.length * 65536;
        // Extract printable strings from first several non-zero pages
        const strs = [];
        for (let ni = 0; ni < Math.min(nonZeroPageIds.length, 8) && strs.length < 300; ni++) {
          const pOff = nonZeroPageIds[ni] * 65536;
          const ps = extractPrintableStrings(u8.subarray(pOff, pOff + 65536), 60, 6);
          for (const s of ps) { if (strs.length < 300) strs.push(s); }
        }
        row.stringsSample = strs;

        if (bl <= 4 * 1024 * 1024 && nonZeroPageIds.length > 0 && wasmDumpTotal + bl <= MAX_WASM_DUMP_TOTAL) {
          const copy = new Uint8Array(bl);
          copy.set(u8);
          const wp = "memory/wasm/linear-mem-" + (wi + 1) + "_" + pages + "p.bin";
          await sendBytes(wp, copy);
          wasmDumpTotal += bl;
          totalRef.bytes += bl;
          row.dumpMode = "full";
          row.dumpedPath = wp;
          index.push({ path: wp, url: "wasm://memory/" + (wi + 1), kind: "memory:wasm-linear", type: "application/octet-stream", size: bl });
        } else if (nonZeroPageIds.length > 0 && wasmDumpTotal < MAX_WASM_DUMP_TOTAL) {
          // Sparse 64KB non-zero page dump (handles 48MB+ Unity WASM heaps cleanly!)
          const maxPagesToDump = Math.min(nonZeroPageIds.length, Math.floor((MAX_WASM_DUMP_TOTAL - wasmDumpTotal) / 65536));
          if (maxPagesToDump > 0) {
            const sparseBuf = new Uint8Array(maxPagesToDump * 65536);
            const pageMap = [];
            for (let pi = 0; pi < maxPagesToDump; pi++) {
              const pId = nonZeroPageIds[pi];
              const srcOff = pId * 65536;
              const dstOff = pi * 65536;
              sparseBuf.set(u8.subarray(srcOff, srcOff + 65536), dstOff);
              pageMap.push({ wasmPageIndex: pId, wasmByteOffset: srcOff, fileByteOffset: dstOff, length: 65536 });
            }
            const wp = "memory/wasm/linear-mem-" + (wi + 1) + "_sparse.bin";
            const mp = "memory/wasm/linear-mem-" + (wi + 1) + ".pagemap.json";
            await sendBytes(wp, sparseBuf);
            await sendText(mp, JSON.stringify({ totalWasmBytes: bl, totalPages: pages, dumpedNonZeroPages: maxPagesToDump, totalNonZeroPages: nonZeroPageIds.length, pageMap }, null, 2));
            wasmDumpTotal += sparseBuf.length;
            totalRef.bytes += sparseBuf.length;
            row.dumpMode = "sparse-64k-pages";
            row.dumpedPath = wp;
            row.pageMapPath = mp;
            index.push({ path: wp, url: "wasm://memory/" + (wi + 1), kind: "memory:wasm-linear-sparse", type: "application/octet-stream", size: sparseBuf.length });
          }
        }
      }
      wasmMemMeta.push(row);
    }

    const wasmModMeta = discoveredWasmModules.map((wm, idx) => {
      const m = wm.mod;
      const customSecs = {};
      for (const secName of ["name", "sourceMappingURL", "producers", "build_id"]) {
        try {
          const secs = WebAssembly.Module.customSections(m, secName);
          if (secs && secs.length > 0) {
            customSecs[secName] = secs.map((ab) => ({ byteLength: ab.byteLength, strings: extractPrintableStrings(new Uint8Array(ab), 32, 4) }));
          }
        } catch (_) {}
      }
      return {
        idx: idx + 1,
        path: wm.path,
        exports: (() => { try { return WebAssembly.Module.exports(m).slice(0, 300); } catch (_) { return []; } })(),
        imports: (() => { try { return WebAssembly.Module.imports(m).slice(0, 300); } catch (_) { return []; } })(),
        customSections: customSecs,
      };
    });

    const wasmInstMeta = discoveredWasmInstances.map((wi, idx) => {
      const exps = [];
      try {
        const ks = Object.keys(wi.inst.exports || {}).slice(0, 300);
        for (const k of ks) {
          const ev = wi.inst.exports[k];
          if (typeof ev === "function") exps.push({ name: k, kind: "function", arity: ev.length || 0 });
          else if (ev instanceof WebAssembly.Memory) exps.push({ name: k, kind: "memory", byteLength: ev.buffer ? ev.buffer.byteLength : 0 });
          else if (ev instanceof WebAssembly.Table) exps.push({ name: k, kind: "table", length: ev.length || 0 });
          else if (ev instanceof WebAssembly.Global) exps.push({ name: k, kind: "global", value: typeof ev.value === "bigint" ? String(ev.value) + "n" : ev.value });
          else exps.push({ name: k, kind: typeof ev });
        }
      } catch (_) {}
      return { idx: idx + 1, path: wi.path, exportCount: exps.length, exports: exps };
    });

    await sendText("memory/l6-wasm-inventory.json", JSON.stringify({
      level: 6,
      memoriesCount: wasmMemMeta.length,
      totalWasmMemoryBytes: totalWasmBytes,
      wasmBytesDumped: wasmDumpTotal,
      memories: wasmMemMeta,
      modules: wasmModMeta,
      instances: wasmInstMeta,
      tables: discoveredWasmTables,
      globals: discoveredWasmGlobals,
    }, null, 2));
  } catch (_) {}

  // LEVEL 7: Web Workers, SharedWorkers, ServiceWorkers, Web Locks, Iframes & Realm Threading
  try {
    const webLocks = (navigator.locks && typeof navigator.locks.query === "function")
      ? await navigator.locks.query().catch(() => null)
      : null;
    const workerUrls = [];
    try {
      const res = performance.getEntriesByType("resource") || [];
      for (const r of res) {
        if (r && r.name && (/worker/i.test(r.name) || r.initiatorType === "other" && /\.m?js(\?|$)/i.test(r.name))) {
          if (workerUrls.length < 64) workerUrls.push({ url: r.name, initiatorType: r.initiatorType || "", transferSize: r.transferSize || 0 });
        }
      }
    } catch (_) {}
    await sendText("memory/l7-workers-and-realms.json", JSON.stringify({
      level: 7,
      crossOriginIsolated: !!window.crossOriginIsolated,
      sharedArrayBufferSupported: typeof SharedArrayBuffer !== "undefined",
      atomicsSupported: typeof Atomics !== "undefined",
      hardwareConcurrency: navigator.hardwareConcurrency || 0,
      deviceMemory: navigator.deviceMemory || 0,
      discoveredWorkerObjects: discoveredWorkers,
      workerResourceHints: workerUrls,
      webLocks,
      serviceWorkerController: (navigator.serviceWorker && navigator.serviceWorker.controller) ? {
        scriptURL: navigator.serviceWorker.controller.scriptURL,
        state: navigator.serviceWorker.controller.state,
      } : null,
      windowFramesLength: window.frames ? window.frames.length : 0,
      iframes: iframeInfos,
    }, null, 2));
  } catch (_) {}

  // LEVEL 8: Canvas, WebGL/WebGL2, LIVE GLSL Shaders, Active Uniforms/Attributes, WebGPU & AudioContext
  try {
    const glContextsToInspect = Array.from(discoveredGlContexts);
    const canvasInfos = [];
    const canvases = Array.from(doc.querySelectorAll("canvas")).slice(0, 16);
    for (let ci = 0; ci < canvases.length; ci++) {
      const c = canvases[ci];
      const rawC = (c && c.wrappedJSObject) ? c.wrappedJSObject : c;
      canvasInfos.push({ index: ci + 1, id: c.id || "", className: typeof c.className === "string" ? c.className : "", width: c.width || 0, height: c.height || 0 });
      // Check if any already-discovered GL context belongs to this canvas
      let alreadyHasGl = false;
      for (const g of glContextsToInspect) {
        try { if (g.canvas === c || g.canvas === rawC) { alreadyHasGl = true; break; } } catch (_) {}
      }
      // Only probe getContext on already-sized canvases (avoid binding uninitialized 300x150 blank canvases)
      if (!alreadyHasGl && c.width > 0 && c.height > 0 && (c.width !== 300 || c.height !== 150)) {
        try {
          const gl = rawC.getContext("webgl2") || rawC.getContext("webgl") || rawC.getContext("experimental-webgl");
          if (gl && typeof gl.getParameter === "function") glContextsToInspect.push(gl);
        } catch (_) {}
      }
    }

    const glDumps = [];
    let shaderCount = 0;
    for (let gi = 0; gi < Math.min(glContextsToInspect.length, 8); gi++) {
      const gl = glContextsToInspect[gi];
      try {
        const dbg = gl.getExtension ? gl.getExtension("WEBGL_debug_renderer_info") : null;
        const safeParam = (p) => {
          try {
            const v = gl.getParameter(p);
            if (v && typeof v === "object" && typeof v.length === "number") return Array.from(v);
            return v;
          } catch (_) { return null; }
        };
        const programsInfo = [];
        const seenProgs = new Set();
        const inspectProgram = async (prog, label) => {
          if (!prog || seenProgs.has(prog) || programsInfo.length >= 24) return;
          seenProgs.add(prog);
          try {
            const pObj = { label, uniforms: [], attributes: [], shaders: [] };
            const numU = gl.getProgramParameter(prog, gl.ACTIVE_UNIFORMS) || 0;
            for (let ui = 0; ui < Math.min(numU, 64); ui++) {
              const u = gl.getActiveUniform(prog, ui);
              if (u) pObj.uniforms.push({ name: u.name, type: u.type, size: u.size });
            }
            const numA = gl.getProgramParameter(prog, gl.ACTIVE_ATTRIBUTES) || 0;
            for (let ai = 0; ai < Math.min(numA, 32); ai++) {
              const a = gl.getActiveAttrib(prog, ai);
              if (a) pObj.attributes.push({ name: a.name, type: a.type, size: a.size });
            }
            const attached = gl.getAttachedShaders(prog) || [];
            for (let si = 0; si < attached.length; si++) {
              const sh = attached[si];
              const sType = gl.getShaderParameter(sh, gl.SHADER_TYPE);
              const kind = sType === gl.VERTEX_SHADER ? "vert" : (sType === gl.FRAGMENT_SHADER ? "frag" : "shader");
              const src = gl.getShaderSource(sh) || "";
              let shPath = "";
              if (src && shaderCount < 48) {
                shaderCount++;
                shPath = "memory/shaders/ctx" + (gi + 1) + "_prog" + programsInfo.length + "_" + kind + ".glsl";
                await sendText(shPath, src);
                index.push({ path: shPath, url: "webgl://shader/" + shaderCount, kind: "memory:glsl-shader", type: "text/plain", size: src.length });
              }
              pObj.shaders.push({ kind, sourceChars: src.length, dumpedPath: shPath });
            }
            programsInfo.push(pObj);
          } catch (_) {}
        };
        const curProg = safeParam(gl.CURRENT_PROGRAM);
        if (curProg) await inspectProgram(curProg, "CURRENT_PROGRAM");
        for (const dp of discoveredGlPrograms) {
          try {
            if (gl.isProgram && gl.isProgram(dp.prog)) await inspectProgram(dp.prog, dp.path);
          } catch (_) {}
        }
        glDumps.push({
          contextIndex: gi + 1,
          isWebGL2: safeProtoName(gl) === "WebGL2RenderingContext",
          drawingBufferWidth: gl.drawingBufferWidth || 0,
          drawingBufferHeight: gl.drawingBufferHeight || 0,
          version: safeParam(gl.VERSION),
          glslVersion: safeParam(gl.SHADING_LANGUAGE_VERSION),
          vendor: safeParam(gl.VENDOR),
          renderer: safeParam(gl.RENDERER),
          unmaskedVendor: dbg ? safeParam(dbg.UNMASKED_VENDOR_WEBGL) : null,
          unmaskedRenderer: dbg ? safeParam(dbg.UNMASKED_RENDERER_WEBGL) : null,
          contextAttributes: gl.getContextAttributes ? gl.getContextAttributes() : null,
          limits: {
            maxTextureSize: safeParam(gl.MAX_TEXTURE_SIZE),
            maxCubeMapTextureSize: safeParam(gl.MAX_CUBE_MAP_TEXTURE_SIZE),
            maxRenderbufferSize: safeParam(gl.MAX_RENDERBUFFER_SIZE),
            maxViewportDims: safeParam(gl.MAX_VIEWPORT_DIMS),
            maxVertexAttribs: safeParam(gl.MAX_VERTEX_ATTRIBS),
            maxVertexUniformVectors: safeParam(gl.MAX_VERTEX_UNIFORM_VECTORS),
            maxFragmentUniformVectors: safeParam(gl.MAX_FRAGMENT_UNIFORM_VECTORS),
            maxTextureImageUnits: safeParam(gl.MAX_TEXTURE_IMAGE_UNITS),
            maxCombinedTextureImageUnits: safeParam(gl.MAX_COMBINED_TEXTURE_IMAGE_UNITS),
          },
          state: {
            viewport: safeParam(gl.VIEWPORT),
            scissorBox: safeParam(gl.SCISSOR_BOX),
            clearColor: safeParam(gl.COLOR_CLEAR_VALUE),
            blend: safeParam(gl.BLEND),
            depthTest: safeParam(gl.DEPTH_TEST),
            cullFace: safeParam(gl.CULL_FACE),
          },
          extensions: (gl.getSupportedExtensions && gl.getSupportedExtensions()) || [],
          programs: programsInfo,
        });
      } catch (_) {}
    }

    // WebGPU read-only adapter info (strictly 400ms timeout)
    let webgpuInfo = null;
    try {
      if (navigator.gpu && typeof navigator.gpu.requestAdapter === "function") {
        const adapter = await Promise.race([
          navigator.gpu.requestAdapter().catch(() => null),
          new Promise((r) => setTimeout(() => r(null), 400)),
        ]);
        if (adapter) {
          const info = adapter.info || (typeof adapter.requestAdapterInfo === "function" ? await adapter.requestAdapterInfo().catch(() => null) : null);
          webgpuInfo = {
            available: true,
            isFallbackAdapter: !!adapter.isFallbackAdapter,
            info: info ? { vendor: info.vendor || "", architecture: info.architecture || "", device: info.device || "", description: info.description || "" } : null,
            features: adapter.features ? Array.from(adapter.features).slice(0, 64) : [],
          };
        }
      }
    } catch (_) {}

    await sendText("memory/l8-graphics-and-media.json", JSON.stringify({
      level: 8,
      canvases: canvasInfos,
      webglContextCount: glDumps.length,
      glslShadersDumped: shaderCount,
      webglContexts: glDumps,
      webgpu: webgpuInfo,
      audioContexts: discoveredAudioCtxs,
    }, null, 2));
  } catch (_) {}

  // LEVEL 9: Network Analytics, Performance Marks/Paints, Live WebSockets & WebRTC Stats
  try {
    const resEntries = (performance && performance.getEntriesByType) ? (performance.getEntriesByType("resource") || []) : [];
    const paintEntries = (performance && performance.getEntriesByType) ? (performance.getEntriesByType("paint") || []) : [];
    const markEntries = (performance && performance.getEntriesByType) ? (performance.getEntriesByType("mark") || []).slice(0, 120) : [];
    const measureEntries = (performance && performance.getEntriesByType) ? (performance.getEntriesByType("measure") || []).slice(0, 120) : [];
    const hostSummary = {};
    const byInitiator = {};
    let firstPartyCount = 0, thirdPartyCount = 0;
    for (const r of resEntries) {
      const it = r.initiatorType || "other";
      byInitiator[it] = (byInitiator[it] || 0) + 1;
      try {
        const u = new URL(r.name);
        const h = u.host;
        if (!hostSummary[h]) hostSummary[h] = { count: 0, transferBytes: 0, decodedBytes: 0 };
        hostSummary[h].count++;
        hostSummary[h].transferBytes += Number(r.transferSize) || 0;
        hostSummary[h].decodedBytes += Number(r.decodedBodySize) || 0;
        if (u.origin === location.origin) firstPartyCount++; else thirdPartyCount++;
      } catch (_) {}
    }

    const rtcDumps = [];
    for (const item of discoveredRtcPcs) {
      const pc = item.pc;
      const row = {
        path: item.path,
        connectionState: pc.connectionState || "",
        iceConnectionState: pc.iceConnectionState || "",
        signalingState: pc.signalingState || "",
        stats: [],
      };
      try {
        if (typeof pc.getStats === "function") {
          const stMap = await Promise.race([
            pc.getStats().catch(() => null),
            new Promise((r) => setTimeout(() => r(null), 400)),
          ]);
          if (stMap && typeof stMap.forEach === "function") {
            stMap.forEach((v) => { if (row.stats.length < 40) row.stats.push(v); });
          }
        }
      } catch (_) {}
      rtcDumps.push(row);
    }

    await sendText("memory/l9-network-and-protocols.json", JSON.stringify({
      level: 9,
      origin: location.origin || "",
      resourceCount: resEntries.length,
      firstPartyResources: firstPartyCount,
      thirdPartyResources: thirdPartyCount,
      byInitiatorType: byInitiator,
      hostSummary,
      paintTimings: paintEntries,
      performanceMarks: markEntries,
      performanceMeasures: measureEntries,
      liveWebSockets: discoveredSockets,
      liveRtcPeerConnections: rtcDumps,
    }, null, 2));
  } catch (_) {}

  // LEVEL 10: Object Retainer Provenance Summary + Continuous Live Delta Timeline Loop
  try {
    await sendText("memory/l10-provenance-and-timeline.json", JSON.stringify({
      level: 10,
      zeroPageCodeMutation: true,
      continuousMode: !!isContinuous,
      retainerCount: retainers.length,
      retainers,
      trackedNumericRootCount: trackedNumericRoots.length,
      trackedNumericRoots: trackedNumericRoots.map((t) => ({ path: t.path, initial: t.initial })),
      summary: {
        objectsWalked: totalObjects,
        buffersDiscovered: discoveredBuffers.size,
        wasmMemoriesDiscovered: discoveredWasmMems.length,
        detachedDomNodes: detachedDomNodes.length,
        liveWebSockets: discoveredSockets.length,
        workersDiscovered: discoveredWorkers.length,
        elapsedMs: Date.now() - tStart,
      },
    }, null, 2));
  } catch (_) {}

  // Continuous live timeline delta sampler (strictly READ-ONLY, honors pause/resume/stop/cancel!)
  if (isContinuous && typeof getControlState === "function") {
    let lastResCount = (() => { try { return (performance.getEntriesByType("resource") || []).length; } catch (_) { return 0; } })();
    const prevVals = trackedNumericRoots.map((t) => t.initial);
    let sampleNum = 0;
    const startLoop = () => {
      const tick = async () => {
        const ctl = getControlState();
        if (!ctl || ctl.stopped || ctl.cancelled || sampleNum >= 40) return;
        if (!ctl.paused) {
          sampleNum++;
          try {
            const changes = [];
            for (let i = 0; i < trackedNumericRoots.length; i++) {
              const tr = trackedNumericRoots[i];
              const d = safeOwnDesc(tr.obj, tr.key);
              if (d && "value" in d && typeof d.value === "number" && Number.isFinite(d.value)) {
                if (d.value !== prevVals[i]) {
                  changes.push({ path: tr.path, prev: prevVals[i], cur: d.value, delta: d.value - prevVals[i] });
                  prevVals[i] = d.value;
                }
              }
            }
            const curRes = (performance && performance.getEntriesByType) ? (performance.getEntriesByType("resource") || []) : [];
            const newRes = curRes.slice(lastResCount, lastResCount + 60).map((r) => ({ url: r.name, initiatorType: r.initiatorType || "", transferSize: r.transferSize || 0 }));
            lastResCount = curRes.length;
            if (typeof addUrl === "function") {
              newRes.forEach((r) => addUrl(r.url, location.href, "live"));
            }
            const curDom = (() => { try { return doc.querySelectorAll("*").length; } catch (_) { return 0; } })();
            const curPerfMem = (performance && performance.memory) ? {
              usedJSHeapSize: performance.memory.usedJSHeapSize || 0,
              totalJSHeapSize: performance.memory.totalJSHeapSize || 0,
              jsHeapSizeLimit: performance.memory.jsHeapSizeLimit || 0,
            } : null;
            const sampleObj = {
              sampleIndex: sampleNum,
              capturedAt: new Date().toISOString(),
              domNodes: curDom,
              jsHeap: curPerfMem,
              newResourcesCount: newRes.length,
              newResources: newRes,
              numericStateChanges: changes,
            };
            await sendText("memory/timeline/sample-" + sampleNum + ".json", JSON.stringify(sampleObj, null, 2));
            if (typeof sendHeapRaw === "function") {
              const deltaHeap = {
                ts: Date.now(),
                domNodes: curDom,
                detachedDom: detachedDomNodes.length,
                abBytes: totalAbBytes,
                wasmBytes: totalWasmBytes,
                jsHeapUsed: curPerfMem ? curPerfMem.usedJSHeapSize : 0,
                jsHeapTotal: curPerfMem ? curPerfMem.totalJSHeapSize : 0,
                jsHeapLimit: curPerfMem ? curPerfMem.jsHeapSizeLimit : 0,
                retainers: retainers.slice(0, 32),
                ctors: ctorArr.slice(0, 40),
              };
              await sendHeapRaw(sampleNum + 1, JSON.stringify(deltaHeap));
            }
          } catch (_) {}
        }
        const ctlAfter = getControlState();
        if (ctlAfter && !ctlAfter.stopped && !ctlAfter.cancelled && sampleNum < 40) {
          setTimeout(tick, 2500);
        }
      };
      setTimeout(tick, 2500);
    };
    startLoop();
  }
}

  function stripHash(u) {
    const i = String(u).indexOf("#");
    return i < 0 ? String(u) : String(u).slice(0, i);
  }

  function absolute(u, base) {
    try {
      const url = new URL(u, base || location.href);
      if (!/^(https?:|data:|blob:)$/.test(url.protocol)) return null;
      return stripHash(url.href);
    } catch (e) {
      return null;
    }
  }

  const latin1Dec = (() => {
    try { return new TextDecoder("latin1"); } catch (e) { return null; }
  })();

  const wasmHasher = (() => {
    try {
      const code = new Uint8Array([0,97,115,109,1,0,0,0,1,7,1,96,2,127,127,1,127,3,2,1,0,5,3,1,0,1,7,15,2,3,109,101,109,2,0,5,102,110,118,49,97,0,0,10,61,1,59,1,2,127,65,197,157,242,136,120,33,2,32,0,32,1,106,33,3,2,64,3,64,32,0,32,3,79,13,1,32,2,32,0,45,0,0,115,65,147,131,128,8,108,33,2,32,0,65,1,106,33,0,12,0,11,11,32,2,11]);
      const inst = new WebAssembly.Instance(new WebAssembly.Module(code));
      const mem = new Uint8Array(inst.exports.mem.buffer);
      const fnv = inst.exports.fnv1a;
      return (bytes) => {
        if (!bytes || !bytes.length) return "00000000";
        const n = Math.min(bytes.length, 65536);
        mem.set(bytes.subarray(0, n), 0);
        let h = fnv(0, n) >>> 0;
        if (bytes.length > 65536) {
          const tail = bytes.subarray(bytes.length - 32768);
          mem.set(tail, 0);
          h = ((h ^ (fnv(0, tail.length) >>> 0)) * 16777619) >>> 0;
        }
        return (h >>> 0).toString(16).padStart(8, "0") + "-" + bytes.length;
      };
    } catch (e) {
      return (bytes) => String(bytes ? bytes.length : 0);
    }
  })();

  function b64(bytes) {
    if (!bytes || !bytes.length) return "";
    if (latin1Dec && bytes.length <= 2 * 1024 * 1024) {
      try {
        return btoa(latin1Dec.decode(bytes));
      } catch (e) {}
    }
    let out = "";
    const step = 0x8000;
    for (let i = 0; i < bytes.length; i += step) {
      out += String.fromCharCode.apply(null, bytes.subarray(i, Math.min(bytes.length, i + step)));
    }
    return btoa(out);
  }

  function safePart(s) {
    return String(s).replace(/[\\:*?"<>|\x00-\x1f]/g, "_").replace(/\.\.+/g, ".").slice(0, 120) || "_";
  }

  function pathFor(url, type, used) {
    let path;
    try {
      if (url.startsWith("data:")) {
        const ext = (/^data:[^/]+\/([a-z0-9.+-]+)/i.exec(url) || [0, "bin"])[1].replace("svg+xml", "svg").replace(/[^a-z0-9]/gi, "");
        path = "inline/data-" + (hashStr(url) >>> 0).toString(16) + "." + (ext || "bin");
      } else if (url.startsWith("blob:")) {
        path = "inline/blob-" + (hashStr(url) >>> 0).toString(16) + extFromType(type, ".bin");
      } else {
        const u = new URL(url);
        const segs = u.pathname.split("/").filter(Boolean).map((x) => {
          try {
            return safePart(decodeURIComponent(x));
          } catch (e) {
            return safePart(x);
          }
        });
        if (segs.length === 0 || u.pathname.endsWith("/")) segs.push("index" + extFromType(type, ".html"));
        let last = segs[segs.length - 1];
        if (u.search) {
          const dot = last.lastIndexOf(".");
          const tag = "_q" + (hashStr(u.search) >>> 0).toString(16);
          last = dot > 0 ? last.slice(0, dot) + tag + last.slice(dot) : last + tag;
        }
        if (last.indexOf(".") < 0) last += extFromType(type, "");
        segs[segs.length - 1] = last;
        path = "files/" + safePart(u.host) + "/" + segs.join("/");
      }
    } catch (e) {
      path = "files/other/" + (hashStr(url) >>> 0).toString(16);
    }
    let candidate = path;
    let n = 1;
    while (used.has(candidate)) {
      const dot = path.lastIndexOf(".");
      candidate = dot > path.lastIndexOf("/") ? path.slice(0, dot) + "_" + n + path.slice(dot) : path + "_" + n;
      n++;
    }
    used.add(candidate);
    return candidate;
  }

  function hashStr(s) {
    let h = 2166136261;
    for (let i = 0; i < s.length; i++) {
      h ^= s.charCodeAt(i);
      h = Math.imul(h, 16777619);
    }
    return h;
  }

  function extFromType(type, fallback) {
    const t = String(type || "").toLowerCase();
    if (t.includes("html")) return ".html";
    if (t.includes("css")) return ".css";
    if (t.includes("wasm")) return ".wasm";
    if (t.includes("javascript") || t.includes("ecmascript")) return ".js";
    if (t.includes("json")) return ".json";
    if (t.includes("svg")) return ".svg";
    if (t.includes("png")) return ".png";
    if (t.includes("jpeg")) return ".jpg";
    if (t.includes("webp")) return ".webp";
    if (t.includes("gif")) return ".gif";
    if (t.includes("woff2")) return ".woff2";
    if (t.includes("woff")) return ".woff";
    if (t.includes("font")) return ".font";
    if (t.includes("audio")) return ".audio";
    if (t.includes("video")) return ".video";
    if (t.includes("xml")) return ".xml";
    if (t.includes("text/plain")) return ".txt";
    return fallback;
  }

  function isTextual(type, url) {
    const t = String(type || "").toLowerCase();
    if (/css|javascript|ecmascript|html|json|xml|text\//.test(t)) return true;
    return /\.(css|m?js|html?|json|svg)(\?|$)/i.test(url);
  }

  function cssUrls(text, base, add) {
    const re = /url\(\s*(["']?)([^"')]+)\1\s*\)|@import\s+(["'])([^"']+)\3/gi;
    let m;
    while ((m = re.exec(text))) add(m[2] || m[4], base, "css");
  }

  function scriptUrls(text, base, add) {
    let m;
    let n = 0;
    ASSET_LITERAL.lastIndex = 0;
    while ((m = ASSET_LITERAL.exec(text)) && n < 400) {
      const raw = m[1];
      if (raw.length < 4 || /^[.\/]*$/.test(raw)) continue;
      add(raw, base, "guess");
      if (base !== location.href && !/^(https?:)?\/\//i.test(raw)) add(raw, location.href, "guess");
      n++;
    }
  }

  function domUrls(add) {
    const attrs = [
      ["script[src]", "src"],
      ["link[href]", "href"],
      ["img[src]", "src"],
      ["source[src]", "src"],
      ["video[src]", "src"],
      ["video[poster]", "poster"],
      ["audio[src]", "src"],
      ["track[src]", "src"],
      ["iframe[src]", "src"],
      ["embed[src]", "src"],
      ["object[data]", "data"],
      ["input[src]", "src"],
      ["image[href]", "href"],
      ["use[href]", "href"],
    ];
    for (const [sel, attr] of attrs) {
      for (const el of document.querySelectorAll(sel)) {
        const v = el.getAttribute(attr);
        if (v) add(v, location.href, "dom");
      }
    }
    for (const el of document.querySelectorAll("img[srcset], source[srcset]")) {
      for (const part of String(el.getAttribute("srcset") || "").split(",")) {
        const u = part.trim().split(/\s+/)[0];
        if (u) add(u, location.href, "dom");
      }
    }
    for (const el of document.querySelectorAll("[style*='url(']")) cssUrls(el.getAttribute("style") || "", location.href, add);
    for (const el of document.querySelectorAll("style")) cssUrls(el.textContent || "", location.href, add);
    for (const el of document.querySelectorAll("script:not([src])")) scriptUrls(el.textContent || "", location.href, add);
    for (const el of document.querySelectorAll("img, video, audio")) {
      try {
        if (el.currentSrc) add(el.currentSrc, location.href, "dom");
      } catch (e) {
      }
    }
    try {
      for (const sheet of document.styleSheets) {
        try {
          if (sheet.href) add(sheet.href, location.href, "dom");
          const rules = sheet.cssRules;
          const base = sheet.href || location.href;
          for (let i = 0; i < rules.length && i < 20000; i++) cssUrls(rules[i].cssText || "", base, add);
        } catch (e) {
        }
      }
    } catch (e) {
    }
  }

  function perfUrls(add) {
    try {
      for (const e of performance.getEntriesByType("resource")) add(e.name, location.href, "loaded:" + (e.initiatorType || ""));
    } catch (e) {
    }
    try {
      for (const e of performance.getEntriesByType("navigation")) add(e.name, location.href, "page");
    } catch (e) {
    }
  }

  async function savePageCode(msg) {
    if (window.top !== window) return;
    if (saving) return;
    saving = true;
    const id = String(msg.id || "");
    const mode = msg.mode === "memory" ? "memory" : "all";
    const cfg = Object.assign({
      readOnly: true,
      networkStream: true,
      includeMemory: true,
      includeCanvas: true,
      includeStorage: true,
      guessAssets: true,
      deepHooks: false,
      maxFiles: 4000,
      maxTotalMb: 600,
      maxFileMb: 120,
    }, msg.cfg || {});
    const maxFiles = Math.max(100, Number(cfg.maxFiles) || 4000);
    const maxTotalBytes = Math.max(50, Number(cfg.maxTotalMb) || 600) * 1024 * 1024;
    const maxFileBytes = Math.max(10, Number(cfg.maxFileMb) || 120) * 1024 * 1024;
    activeCaptureCtl = { id, paused: false, stopped: false, cancelled: false };
    const send = (m) => browser.runtime.sendMessage(Object.assign({ type: "fable-save", id, mode }, m)).catch(() => {});
    try {
      await send({ op: "begin", continuous: !!msg.continuous, readOnly: cfg.readOnly !== false, includeCookies: !!cfg.includeCookies, page: location.href, title: document.title || "", mode });
      const used = new Set();
      const seen = new Map();
      const queue = [];
      const index = [];
      let total = 0;
      let sent = 0;

      const add = (raw, base, why) => {
        const abs = absolute(raw, base);
        if (!abs || seen.has(abs) || seen.size >= maxFiles) return;
        if (abs.startsWith("blob:") && why === "guess") return;
        seen.set(abs, why);
        queue.push(abs);
      };

      let sendChain = Promise.resolve();
      const sendBytes = (path, bytes) => {
        const job = sendChain.then(async () => {
          if (!bytes.length) {
            await send({ op: "file", path, seq: 0, last: true, data: "" });
            return;
          }
          let seq = 0;
          for (let off = 0; off < bytes.length; off += SAVE_CHUNK) {
            const end = Math.min(bytes.length, off + SAVE_CHUNK);
            await send({ op: "file", path, seq: seq++, last: end >= bytes.length, data: b64(bytes.subarray(off, end)) });
            sent += end - off;
            if (sent > 16 * 1024 * 1024) {
              sent = 0;
              await new Promise((r) => setTimeout(r, 4));
            }
          }
        }).catch(() => {});
        sendChain = job;
        return job;
      };
      const enc = new TextEncoder();

      const rendered = "<!DOCTYPE html>\n" + document.documentElement.outerHTML;
      try {
        if (document.fonts && typeof document.fonts.forEach === "function") {
          const flist = [];
          document.fonts.forEach((f) => {
            flist.push({ family: f.family, status: f.status, style: f.style, weight: f.weight, display: f.display || "" });
          });
          if (flist.length > 0) {
            const fBytes = enc.encode(JSON.stringify(flist, null, 2));
            await sendBytes("memory/fonts.json", fBytes);
            index.push({ path: "memory/fonts.json", url: location.href, kind: "memory:fonts", size: fBytes.length });
          }
        }
      } catch (_) {}
      await sendBytes("page/rendered-dom.html", enc.encode(rendered));
      index.push({ path: "page/rendered-dom.html", url: location.href, kind: "current DOM" });

      try {
        await new Promise((resolve) => {
          let doneRaf = false;
          const finish = () => { if (!doneRaf) { doneRaf = true; resolve(); } };
          setTimeout(finish, 120);
          try { requestAnimationFrame(finish); } catch (e) { finish(); }
        });
        const canvases = Array.from(document.querySelectorAll("canvas")).slice(0, 16);
        let ci = 0;
        for (const c of canvases) {
          ci++;
          try {
            if (!c.width || !c.height) continue;
            const dataUrl = c.toDataURL("image/png");
            const comma = dataUrl.indexOf(",");
            if (comma > 0) {
              const raw = atob(dataUrl.slice(comma + 1));
              const bytes = new Uint8Array(raw.length);
              for (let k = 0; k < raw.length; k++) bytes[k] = raw.charCodeAt(k);
              const cpath = "memory/canvas-" + ci + "-" + c.width + "x" + c.height + ".png";
              total += bytes.length;
              await sendBytes(cpath, bytes);
              index.push({ path: cpath, url: "memory://canvas/" + ci, kind: "memory:canvas", type: "image/png", size: bytes.length });
            }
          } catch (e) {
          }
        }
        const snap = {
          url: location.href,
          title: document.title || "",
          viewport: { width: window.innerWidth, height: window.innerHeight, dpr: window.devicePixelRatio },
          canvasCount: canvases.length,
          localStorageKeys: (() => { try { return Object.keys(localStorage).slice(0, 200); } catch (e) { return []; } })(),
          sessionStorageKeys: (() => { try { return Object.keys(sessionStorage).slice(0, 200); } catch (e) { return []; } })(),
        };
        const snapBytes = enc.encode(JSON.stringify(snap, null, 2));
        await sendBytes("memory/runtime-state.json", snapBytes);
        index.push({ path: "memory/runtime-state.json", url: "memory://runtime-state", kind: "memory:state", type: "application/json", size: snapBytes.length });

        let cssDump = "";
        try {
          let si = 0;
          for (const sheet of document.styleSheets) {
            si++;
            try {
              const rules = sheet.cssRules;
              if (!rules || !rules.length) continue;
              cssDump += "/* Stylesheet #" + si + " " + (sheet.href || "inline/cssom") + " */\n";
              for (let ri = 0; ri < rules.length && ri < 10000; ri++) {
                cssDump += (rules[ri].cssText || "") + "\n";
              }
            } catch (e) {
            }
          }
        } catch (e) {
        }
        if (cssDump) {
          const cssBytes = enc.encode(cssDump);
          total += cssBytes.length;
          await sendBytes("memory/computed-stylesheets.css", cssBytes);
          index.push({ path: "memory/computed-stylesheets.css", url: "memory://stylesheets", kind: "memory:cssom", type: "text/css", size: cssBytes.length });
        }

        let bi = 0;
        for (const [burl, info] of retainedBlobs.entries()) {
          bi++;
          if (total >= maxTotalBytes) break;
          try {
            const ab = await info.blob.arrayBuffer();
            const bbytes = new Uint8Array(ab);
            if (bbytes.length > 0 && bbytes.length <= maxFileBytes) {
              const bpath = "memory/blobs/blob-" + bi + extFromType(info.type, ".bin");
              total += bbytes.length;
              await sendBytes(bpath, bbytes);
              seen.set(burl, "memory:blob");
              index.push({ path: bpath, url: burl, kind: "memory:blob", type: info.type, size: bbytes.length });
            }
          } catch (e) {
          }
        }
      } catch (e) {
      }

      if (mode === "memory" || cfg.includeStorage !== false) {
        try {
          const dumpStorage = (st) => {
            const out = {};
            try {
              for (let i = 0; i < st.length && i < 1000; i++) {
                const k = st.key(i);
                if (k !== null) out[k] = String(st.getItem(k) || "").slice(0, 65536);
              }
            } catch (e) {}
            return out;
          };
          const lsBytes = enc.encode(JSON.stringify(dumpStorage(localStorage), null, 2));
          await sendBytes("memory/local-storage.json", lsBytes);
          index.push({ path: "memory/local-storage.json", url: "memory://local-storage", kind: "memory:storage", type: "application/json", size: lsBytes.length });

          const ssBytes = enc.encode(JSON.stringify(dumpStorage(sessionStorage), null, 2));
          await sendBytes("memory/session-storage.json", ssBytes);
          index.push({ path: "memory/session-storage.json", url: "memory://session-storage", kind: "memory:storage", type: "application/json", size: ssBytes.length });
        } catch (e) {}

        try {
          if (window.indexedDB && typeof window.indexedDB.databases === "function") {
            const dbs = await window.indexedDB.databases();
            for (const dbInfo of (dbs || []).slice(0, 12)) {
              if (!dbInfo || !dbInfo.name) continue;
              const dbDump = await new Promise((resolve) => {
                const t = setTimeout(() => resolve(null), 1500);
                try {
                  const req = window.indexedDB.open(dbInfo.name);
                  req.onerror = () => { clearTimeout(t); resolve(null); };
                  req.onsuccess = () => {
                    const db = req.result;
                    const names = Array.from(db.objectStoreNames || []).slice(0, 20);
                    if (!names.length) { db.close(); clearTimeout(t); resolve({ name: dbInfo.name, version: db.version, stores: {} }); return; }
                    const stores = {};
                    let pending = names.length;
                    const tx = db.transaction(names, "readonly");
                    for (const sname of names) {
                      try {
                        const getReq = tx.objectStore(sname).getAll(null, 250);
                        getReq.onsuccess = () => { stores[sname] = getReq.result || []; if (--pending <= 0) { db.close(); clearTimeout(t); resolve({ name: dbInfo.name, version: db.version, stores }); } };
                        getReq.onerror = () => { if (--pending <= 0) { db.close(); clearTimeout(t); resolve({ name: dbInfo.name, version: db.version, stores }); } };
                      } catch (e) {
                        if (--pending <= 0) { db.close(); clearTimeout(t); resolve({ name: dbInfo.name, version: db.version, stores }); }
                      }
                    }
                  };
                } catch (e) { clearTimeout(t); resolve(null); }
              });
              if (dbDump) {
                const idbBytes = enc.encode(JSON.stringify(dbDump, null, 2));
                const idbPath = "memory/indexeddb/" + safePart(dbInfo.name) + ".json";
                total += idbBytes.length;
                await sendBytes(idbPath, idbBytes);
                index.push({ path: idbPath, url: "indexeddb://" + dbInfo.name, kind: "memory:indexeddb", type: "application/json", size: idbBytes.length });
              }
            }
          }
        } catch (e) {}

        try {
          if (window.caches && typeof window.caches.keys === "function") {
            const ckeys = await window.caches.keys();
            let cCount = 0;
            for (const ck of (ckeys || []).slice(0, 8)) {
              const cache = await window.caches.open(ck);
              const reqs = await cache.keys();
              for (const rq of (reqs || []).slice(0, 80)) {
                if (total >= maxTotalBytes || ++cCount > 150) break;
                const resp = await cache.match(rq);
                if (!resp) continue;
                const ctype = resp.headers.get("content-type") || "";
                const cbuf = new Uint8Array(await resp.arrayBuffer());
                if (cbuf.length > 0 && cbuf.length <= maxFileBytes) {
                  const cpath = "memory/cache-storage/" + safePart(ck) + "/" + pathFor(rq.url, ctype, used);
                  total += cbuf.length;
                  await sendBytes(cpath, cbuf);
                  seen.set(stripHash(rq.url), "memory:cache-storage");
                  index.push({ path: cpath, url: rq.url, kind: "memory:cache-storage", type: ctype, size: cbuf.length });
                }
              }
            }
          }
        } catch (e) {}

        try {
          if (navigator.serviceWorker && typeof navigator.serviceWorker.getRegistrations === "function") {
            const regs = await navigator.serviceWorker.getRegistrations();
            const swList = (regs || []).map((r) => ({
              scope: r.scope,
              active: r.active ? r.active.scriptURL : null,
              waiting: r.waiting ? r.waiting.scriptURL : null,
            }));
            const swBytes = enc.encode(JSON.stringify(swList, null, 2));
            await sendBytes("memory/service-workers.json", swBytes);
            index.push({ path: "memory/service-workers.json", url: "memory://service-workers", kind: "memory:service-workers", type: "application/json", size: swBytes.length });
          }
        } catch (e) {}

        try {
          const perfDump = {
            navigation: performance.getEntriesByType("navigation"),
            resources: performance.getEntriesByType("resource").slice(0, 1500),
          };
          const perfBytes = enc.encode(JSON.stringify(perfDump, null, 2));
          await sendBytes("devtools/performance.json", perfBytes);
          index.push({ path: "devtools/performance.json", url: "devtools://performance", kind: "devtools:performance", type: "application/json", size: perfBytes.length });
        } catch (e) {}

        if (consoleLogs.length > 0) {
          const clBytes = enc.encode(consoleLogs.map((x) => JSON.stringify(x)).join("\n") + "\n");
          await sendBytes("devtools/console.jsonl", clBytes);
          index.push({ path: "devtools/console.jsonl", url: "devtools://console", kind: "devtools:console", type: "application/x-ndjson", size: clBytes.length });
        }
        if (runtimeErrors.length > 0) {
          const erBytes = enc.encode(JSON.stringify(runtimeErrors, null, 2));
          await sendBytes("devtools/errors.json", erBytes);
          index.push({ path: "devtools/errors.json", url: "devtools://errors", kind: "devtools:errors", type: "application/json", size: erBytes.length });
        }
      }

      try {
        const defaultGlobals = new Set(["window","self","document","name","location","customElements","history","navigation","locationbar","menubar","personalbar","scrollbars","statusbar","toolbar","status","closed","frames","length","top","opener","parent","frameElement","navigator","origin","external","screen","innerWidth","innerHeight","scrollX","pageXOffset","scrollY","pageYOffset","visualViewport","screenX","screenY","outerWidth","outerHeight","devicePixelRatio","event","clientInformation","offscreenBuffering","styleMedia","performance","crypto","indexedDB","sessionStorage","localStorage","caches","isSecureContext","crossOriginIsolated","speechSynthesis","fetch","btoa","atob","setTimeout","clearTimeout","setInterval","clearInterval","queueMicrotask","createImageBitmap","structuredClone","requestAnimationFrame","cancelAnimationFrame","postMessage","blur","focus","close","stop","open","alert","confirm","prompt","print","find","getComputedStyle","matchMedia","moveTo","moveBy","resizeTo","resizeBy","scroll","scrollTo","scrollBy","getSelection"]);
        const customGlobals = {};
        const winKeys = Object.getOwnPropertyNames(window).slice(0, 2500);
        let gCount = 0;
        for (const k of winKeys) {
          if (defaultGlobals.has(k) || /^(on|webkit|moz|MS|HTML|SVG|CSS|WebGL|Audio|Media|RTC|IDB|DOM|Performance|Readable|Writable|Transform|Text|URL|Blob|File|FormData|Headers|Request|Response|Abort|Event|CustomEvent|Message|Worker|Shared|Service|Broadcast|Notification|Push|Payment|Credential|PublicKey|Storage|History|Location|Navigator|Screen|Visual|BarProp|Crypto|Subtle|Geolocation|Battery|Network|Bluetooth|USB|HID|Serial|NFC|WakeLock|Sensor|Accelerometer|Gyroscope|Magnetometer|Orientation|Device|Gamepad|MIDIAccess|Xr|XR|Speech|Canvas|Offscreen|Image|Path2D|Font|Animation|Keyframe|Intersection|Mutation|Resize|Reporting|Idle|Lock|EyeDropper|Compression|Decompression|Highlight|Selection|Range|Node|Element|Document|CharacterData|Attr|Text|Comment|ShadowRoot|TreeWalker|NodeIterator|XML|XPath|XSLT|Intl|JSON|Math|Reflect|Proxy|Promise|Symbol|Map|Set|WeakMap|WeakSet|Array|Object|Function|String|Number|Boolean|RegExp|Date|Error|TypeError|RangeError|SyntaxError|ReferenceError|EvalError|URIError|AggregateError|BigInt|DataView|Float|Int|Uint|WebAssembly)/.test(k)) continue;
          if (++gCount > 250) break;
          try {
            const v = window[k];
            const t = typeof v;
            if (v === null || t === "string" || t === "number" || t === "boolean") {
              customGlobals[k] = typeof v === "string" ? v.slice(0, 2000) : v;
            } else if (t === "function") {
              customGlobals[k] = "[Function " + (v.name || k) + "]";
            } else if (Array.isArray(v)) {
              customGlobals[k] = { type: "Array", length: v.length, sample: v.slice(0, 10).map((x) => (typeof x === "object" ? "[Object]" : String(x).slice(0, 200))) };
            } else if (t === "object") {
              customGlobals[k] = { type: (v.constructor && v.constructor.name) || "Object", keys: Object.keys(v).slice(0, 40) };
            }
          } catch (e) {}
        }
        const glStates = [];
        for (const c of Array.from(document.querySelectorAll("canvas")).slice(0, 8)) {
          try {
            const gl = c.getContext("webgl2") || c.getContext("webgl") || c.getContext("experimental-webgl");
            if (gl && typeof gl.getParameter === "function") {
              const dbg = gl.getExtension("WEBGL_debug_renderer_info");
              glStates.push({
                width: c.width,
                height: c.height,
                version: gl.getParameter(gl.VERSION),
                shadingLanguageVersion: gl.getParameter(gl.SHADING_LANGUAGE_VERSION),
                vendor: gl.getParameter(gl.VENDOR),
                renderer: gl.getParameter(gl.RENDERER),
                unmaskedVendor: dbg ? gl.getParameter(dbg.UNMASKED_VENDOR_WEBGL) : null,
                unmaskedRenderer: dbg ? gl.getParameter(dbg.UNMASKED_RENDERER_WEBGL) : null,
                maxTextureSize: gl.getParameter(gl.MAX_TEXTURE_SIZE),
                drawingBufferWidth: gl.drawingBufferWidth,
                drawingBufferHeight: gl.drawingBufferHeight,
                extensions: (gl.getSupportedExtensions && gl.getSupportedExtensions()) || [],
              });
            }
          } catch (e) {}
        }
        const heapBytes = enc.encode(JSON.stringify({ customWindowGlobals: customGlobals, webglContexts: glStates }, null, 2));
        total += heapBytes.length;
        await sendBytes("memory/js-heap-and-webgl.json", heapBytes);
        index.push({ path: "memory/js-heap-and-webgl.json", url: "memory://js-heap-and-webgl", kind: "memory:heap-webgl", type: "application/json", size: heapBytes.length });
      } catch (e) {}

      if (mode === "memory" || cfg.includeMemory !== false) {
        try {
          const totalRef = { bytes: total };
          const pageWinRef = (typeof window.wrappedJSObject !== "undefined" && window.wrappedJSObject) ? window.wrappedJSObject : window;
          await collectLevel1To10Memory({
            pageWin: pageWinRef,
            doc: document,
            sendText: async (p, t) => {
              const b = enc.encode(String(t || ""));
              totalRef.bytes += b.length;
              await sendBytes(p, b);
              index.push({ path: p, url: "memory://" + p, kind: "memory:level11", type: "application/json", size: b.length });
            },
            sendBytes: async (p, b) => {
              await sendBytes(p, b);
            },
            sendHeapRaw: async (sampleIdx, payload) => {
              await send({ op: "heap_raw", sampleIdx, payload });
            },
            incCookies: cfg.includeCookies === true,
            incognito: IS_PRIVATE,
            incCanvas: cfg.includeCanvas !== false,
            incStorage: cfg.includeStorage !== false,
            maxTotalBytes,
            totalRef,
            index,
            addUrl: add,
            hashFn: hashStr,
            safePartFn: safePart,
            extFromTypeFn: extFromType,
            isContinuous: !!msg.continuous,
            getControlState: () => activeCaptureCtl,
          });
          total = totalRef.bytes;
        } catch (_) {}
      }

      perfUrls(add);
      domUrls(add);
      add(location.href, location.href, "page");

      try {
        const frames = Array.from(document.querySelectorAll("iframe, frame")).slice(0, 16);
        let fi = 0;
        for (const fr of frames) {
          fi++;
          try {
            const fdoc = fr.contentDocument;
            if (fdoc && fdoc.documentElement) {
              const fhtml = "<!DOCTYPE html>\n" + fdoc.documentElement.outerHTML;
              const fbytes = enc.encode(fhtml);
              const fpath = "memory/frames/frame-" + fi + ".html";
              total += fbytes.length;
              await sendBytes(fpath, fbytes);
              index.push({ path: fpath, url: fr.src || ("frame://" + fi), kind: "memory:iframe-dom", type: "text/html", size: fbytes.length, hash: wasmHasher(fbytes) });
            }
          } catch (e) {}
        }
      } catch (e) {}

      let done = 0;
      const seenHashes = new Map();
      const processNext = async () => {
        while (queue.length) {
          const url = queue.shift();
          if (!url) continue;
          const why = seen.get(url) || "";
          const curDone = ++done;
          if (curDone % 12 === 0) send({ op: "progress", done: curDone, total: curDone + queue.length });
          if (total >= maxTotalBytes) {
            index.push({ url, kind: why, skipped: "size limit" });
            continue;
          }
          let res;
          try {
            res = await fetch(url, { cache: "force-cache", credentials: "include", redirect: "follow" });
          } catch (e) {
            try {
              res = await fetch(url, { credentials: "omit" });
            } catch (x) {
              if (why !== "guess") index.push({ url, kind: why, error: String(x && x.message ? x.message : x) });
              continue;
            }
          }
          if (!res.ok && res.type !== "opaque") {
            if (why !== "guess") index.push({ url, kind: why, status: res.status });
            continue;
          }
          const type = res.headers.get("content-type") || "";
          if (why === "guess" && /text\/html/i.test(type) && !/\.html?(\?|$)/i.test(url)) continue;
          let buf;
          try {
            buf = new Uint8Array(await res.arrayBuffer());
          } catch (e) {
            index.push({ url, kind: why, error: "read failed" });
            continue;
          }
          if (buf.length > maxFileBytes) {
            index.push({ url, kind: why, skipped: "file too large", size: buf.length });
            continue;
          }
          const fastHash = wasmHasher(buf);
          const path = url === stripHash(location.href) ? "page/original.html" : pathFor(url, type, used);
          total += buf.length;
          await sendBytes(path, buf);
          seenHashes.set(url, fastHash);
          index.push({ path, url, kind: why, type, size: buf.length, hash: fastHash });
          if (isTextual(type, url) && buf.length < 12 * 1024 * 1024) {
            let text = "";
            try {
              text = new TextDecoder().decode(buf);
            } catch (e) {
            }
            if (text) {
              if (/css/i.test(type) || /\.css(\?|$)/i.test(url)) cssUrls(text, url, add);
              else if (/html/i.test(type) && why === "dom") {
                const re = /(?:src|href)\s*=\s*["']([^"']+)["']/gi;
                let m;
                while ((m = re.exec(text))) add(m[1], url, "frame");
              } else if (/javascript|ecmascript|json/i.test(type) || /\.m?js(\?|$)/i.test(url)) scriptUrls(text, url, add);
            }
          }
        }
      };
      while (queue.length) {
        const workers = [];
        const nWorkers = Math.min(6, queue.length);
        for (let w = 0; w < nWorkers; w++) workers.push(processNext());
        await Promise.all(workers);
      }

      try {
        const netRes = await browser.runtime.sendMessage({
          type: "fable-net-flush",
          id,
          includeBodies: cfg.networkStream !== false,
          seenUrls: Array.from(seen.keys()),
        }).catch(() => null);
        if (netRes && Array.isArray(netRes.flushed)) {
          for (const f of netRes.flushed) {
            total += Number(f.size) || 0;
            index.push(f);
          }
        }
      } catch (e) {}

      const info = {
        page: location.href,
        title: document.title || "",
        mode,
        readOnlyMode: cfg.readOnly !== false,
        settings: cfg,
        savedAt: new Date().toISOString(),
        userAgent: navigator.userAgent,
        files: index,
      };
      await sendBytes("index.json", enc.encode(JSON.stringify(info, null, 2)));
      await send({ op: msg.continuous ? "phase_snapshot_ready" : "end", count: index.filter((x) => x.path).length, bytes: total });
    } catch (e) {
      await send({ op: "error", message: String(e && e.message ? e.message : e) });
    } finally {
      saving = false;
    }
  }


  function iconCandidates() {
    const out = [];
    const links = document.querySelectorAll("link[rel][href]");
    for (const link of links) {
      const rel = (link.getAttribute("rel") || "").toLowerCase();
      if (!/(^|\s)(icon|apple-touch-icon|apple-touch-icon-precomposed|shortcut)(\s|$)/.test(rel)) continue;
      if (rel.includes("mask-icon")) continue;
      const href = link.href;
      if (!href) continue;
      const type = (link.getAttribute("type") || "").toLowerCase();
      if (type.includes("svg") || /\.svg(\?|#|$)/i.test(href)) continue;
      if (href.startsWith("data:") && href.length > 150000) continue;
      if (!/^(https?:|data:image\/)/i.test(href)) continue;
      let size = 0;
      const sizes = (link.getAttribute("sizes") || "").toLowerCase();
      const m = sizes.match(/(\d+)x(\d+)/);
      if (m) size = parseInt(m[1], 10);
      let score = size || 32;
      if (rel.includes("apple-touch-icon")) score = Math.max(score, 180) + 20;
      if (score > 260) score = 260 - (score - 260) / 10;
      out.push({ href, score });
    }
    out.sort((a, b) => b.score - a.score);
    return out.map((c) => c.href);
  }

  function reportIcon() {
    if (IS_PRIVATE) return;
    if (window.top !== window) return;
    if (!/^https?:$/.test(location.protocol)) return;
    const icons = iconCandidates();
    try {
      browser.runtime
        .sendMessage({
          type: "fable-icon",
          page: location.href,
          icons: icons.slice(0, 3),
        })
        .catch(() => {});
    } catch (e) {
    }
  }

  function reportPageDiag() {
    try {
      if (window.top !== window) return;
      const h = location.hostname.toLowerCase();
      if (h.includes("whatismybrowser.com")) {
        const bodyText = String((document.body && document.body.innerText) || "").replace(/\s+/g, " ").slice(0, 300);
        browser.runtime.sendMessage({ type: "fable-diag", text: "js-page " + location.href + " text=" + bodyText }).catch(() => {});
      } else if (h.includes("coveryourtracks.eff.org")) {
        setTimeout(() => {
          try {
            const statusEl = document.getElementById("fp_status") || document.body;
            const st = String((statusEl && statusEl.innerText) || "").replace(/\s+/g, " ").slice(0, 350);
            browser.runtime.sendMessage({ type: "fable-diag", text: "eff-page status=" + st }).catch(() => {});
          } catch (e) {}
        }, 6000);
      }
    } catch (e) {}
  }

  if (document.readyState === "complete") {
    setTimeout(reportIcon, 600);
    setTimeout(reportPageDiag, 1200);
  } else {
    window.addEventListener("load", () => {
      setTimeout(reportIcon, 600);
      setTimeout(reportPageDiag, 1200);
    }, { once: true });
  }
})();
