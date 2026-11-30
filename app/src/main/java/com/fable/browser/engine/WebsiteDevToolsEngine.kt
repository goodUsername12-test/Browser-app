package com.fable.browser.engine

import org.json.JSONObject

enum class DevToolsOpenMode(val code: String, val label: String, val shortLabel: String) {
    BOTTOM_SPLIT("bottom", "Bottom Split", "Bottom"),
    FULL_TAB("tab", "DevTools Tab", "Tab"),
    SIDE_SPLIT("side", "Side Split", "Side"),
    FLOATING_DOCK("float", "Floating Window", "Float");

    companion object {
        fun fromCode(code: String?): DevToolsOpenMode =
            entries.firstOrNull { it.code == code } ?: BOTTOM_SPLIT
    }
}

enum class DevToolsConsoleMode(val code: String, val label: String) {
    OBSERVE("observe", "Observe"),
    PREVIEW("preview", "Shadow Preview"),
    COMMIT("commit", "Approve & Run");

    companion object {
        fun fromCode(code: String?): DevToolsConsoleMode =
            entries.firstOrNull { it.code == code } ?: OBSERVE
    }
}

enum class DevToolsRiskLevel(val label: String) {
    SAFE("SAFE (Read-Only)"),
    LOW("LOW"),
    MEDIUM("MEDIUM"),
    HIGH("HIGH"),
    CRITICAL("CRITICAL")
}

data class ConsoleRiskAssessment(
    val code: String,
    val level: DevToolsRiskLevel,
    val mutatesPage: Boolean,
    val operations: List<String>,
    val targets: List<String>,
    val observabilityNote: String,
    val rollbackSupported: Boolean
)

/**
 * Zero-footprint on-demand Mobile DevTools Page Agent + Static Console Risk Analyzer.
 * ZERO scripts load onto websites while DevTools is closed.
 * Byte-exact parity with app/src/main/assets/extensions/fable_shield/devtools_agent.js.
 */
object WebsiteDevToolsEngine {
    const val CHANNEL_ID = "_fdt_ch_9a7e4c"

    private val cachedBootstrap: String by lazy {
        buildBootstrapInternal(CHANNEL_ID)
    }

    fun buildBootstrapScript(channelId: String = CHANNEL_ID): String =
        if (channelId == CHANNEL_ID) cachedBootstrap else buildBootstrapInternal(channelId)

    private fun buildBootstrapInternal(channelId: String): String {
        val quoted = JSONObject.quote(channelId)
        val raw = JS_PART_1 + "\n" + JS_PART_2
        return raw.replace("__DT_CH_ARG__", quoted)
    }

    fun buildCommandScript(cmdJson: String, channelId: String = CHANNEL_ID): String {
        val ch = JSONObject.quote(channelId)
        val chRet = JSONObject.quote("${channelId}_ret")
        val payload = JSONObject.quote(cmdJson)
        return """
            (function(){
              var out = null;
              var fn = function(ev){ out = ev.detail; };
              window.addEventListener($chRet, fn);
              try { window.dispatchEvent(new CustomEvent($ch, { detail: $payload })); } catch(e) { out = JSON.stringify({ ok:false, error:String(e) }); }
              window.removeEventListener($chRet, fn);
              return out || JSON.stringify({ ok:false, error:"not_attached" });
            })();
        """.trimIndent()
    }

    /**
     * Static Console Risk Classifier: inspects JavaScript BEFORE execution so the user gets
     * an explicit warning, detected operations, target paths, and Preview vs. Approve+Rollback choices.
     */
    fun analyzeCommandRisk(rawCode: String): ConsoleRiskAssessment {
        val code = rawCode.trim()
        if (code.isEmpty()) {
            return ConsoleRiskAssessment(
                code = code,
                level = DevToolsRiskLevel.SAFE,
                mutatesPage = false,
                operations = emptyList(),
                targets = emptyList(),
                observabilityNote = "Empty expression.",
                rollbackSupported = false
            )
        }

        val ops = ArrayList<String>()
        val targets = LinkedHashSet<String>()
        var level = DevToolsRiskLevel.SAFE
        var rollback = false

        fun escalate(next: DevToolsRiskLevel) {
            if (next.ordinal > level.ordinal) level = next
        }

        if (Regex("""\b(eval|Function)\s*\(|document\.write\s*\(|createElement\s*\(\s*['"]script['"]""").containsMatchIn(code)) {
            ops += "Dynamic code / script injection"
            escalate(DevToolsRiskLevel.CRITICAL)
        }
        if (Regex("""Object\.(defineProperty|setPrototypeOf)|__proto__|\.prototype\.""").containsMatchIn(code)) {
            ops += "Prototype or property descriptor mutation"
            escalate(DevToolsRiskLevel.CRITICAL)
        }
        if (Regex("""\b(fetch|XMLHttpRequest|WebSocket|sendBeacon)\b""").containsMatchIn(code)) {
            ops += "Network request (fetch / XHR / WebSocket)"
            escalate(DevToolsRiskLevel.HIGH)
        }
        if (Regex("""\b(location\.(href|assign|replace|reload)|history\.(pushState|replaceState))""").containsMatchIn(code)) {
            ops += "Page navigation or history mutation"
            escalate(DevToolsRiskLevel.HIGH)
        }
        if (Regex("""\b(localStorage|sessionStorage)\.(setItem|removeItem|clear)\s*\(|document\.cookie\s*=""").containsMatchIn(code)) {
            ops += "Storage or cookie write"
            escalate(DevToolsRiskLevel.HIGH)
            rollback = true
        }
        if (Regex("""\.(innerHTML|outerHTML|textContent|innerText)\s*=|\.(setAttribute|removeAttribute|appendChild|removeChild|remove|replaceWith)\s*\(|\.style\.[A-Za-z]+\s*=""").containsMatchIn(code)) {
            ops += "DOM tree, attribute, or style mutation"
            escalate(DevToolsRiskLevel.MEDIUM)
            rollback = true
        }
        if (Regex("""\b(Int8|Uint8|Int16|Uint16|Int32|Uint32|Float32|Float64|BigInt64)Array\b|\bDataView\b|\bWebAssembly\b""").containsMatchIn(code) &&
            Regex("""[^=!<>]=[^=]""").containsMatchIn(code)) {
            ops += "TypedArray / WebAssembly buffer write"
            escalate(DevToolsRiskLevel.HIGH)
        }

        val assignRegex = Regex("""\b((?:window|globalThis|self)\.)?([A-Za-z_$$][\w$$]*(?:\.[A-Za-z_$$][\w$$]*)*)\s*(?:\+|-|\*|/)?=(?!=)""")
        for (m in assignRegex.findAll(code)) {
            val t = m.groupValues[2]
            if (t.isNotBlank() && t !in setOf("var", "let", "const", "return", "if", "for", "while")) {
                targets += t
            }
        }
        if (targets.isNotEmpty() || Regex("""\+\+|--|\bdelete\s+""").containsMatchIn(code)) {
            if ("JS property write" !in ops) ops += "JavaScript property write"
            escalate(DevToolsRiskLevel.HIGH)
            rollback = true
        }

        val mutates = ops.isNotEmpty()
        val note = if (!mutates) {
            "Read-only expression. No page state writes detected."
        } else if (level == DevToolsRiskLevel.CRITICAL) {
            "High-impact runtime or prototype operation. Page code and rendering can directly observe changes; full rollback may not cover dynamic side effects."
        } else {
            "Page code, DOM observers, rendering, or network sync may observe committed changes. Preview runs in an isolated shadow without mutating live state."
        }

        return ConsoleRiskAssessment(
            code = code,
            level = level,
            mutatesPage = mutates,
            operations = ops,
            targets = targets.toList(),
            observabilityNote = note,
            rollbackSupported = rollback
        )
    }

    private val JS_PART_1 = """
(function(CH) {
  "use strict";
  var _NMap = Map, _NSet = Set, _NWMap = WeakMap, _NWSet = WeakSet;
  var _NJSON = JSON, _NDate = Date, _NObj = Object, _NArr = Array;
  var _NRegExp = RegExp, _NFunc = Function, _NMath = Math;
  var _origAddEvt = window.addEventListener.bind(window);
  var _origRemEvt = window.removeEventListener.bind(window);
  var _origDispatch = window.dispatchEvent.bind(window);
  var _origKeys = _NObj.keys;
  var _origOwnNames = _NObj.getOwnPropertyNames;
  var _origGetDesc = _NObj.getOwnPropertyDescriptor;
  var _origDefProp = _NObj.defineProperty;
  var _origFnToStr = _NFunc.prototype.toString;
  var _preAttachKeySet = new _NSet(_origKeys(window));
  var _attachedAt = _NDate.now();
  var _observeMutations = 0;

  // Private closure state (ZERO globals added to window!)
  var _consoleBuf = [];
  var _netBuf = [];
  var _blockedPatterns = [];
  var _txStore = new _NMap();
  var _txSeq = 1;
  var _nodeToId = new _NWMap();
  var _idToNode = new _NMap();
  var _nodeSeq = 1;
  var _selectedNode = null;
  var _pickerActive = false;
  var _pickerOverlay = null;
  var _pickerMoveHandler = null;
  var _pickerClickHandler = null;
  var _recActive = false;
  var _recSteps = [];
  var _recClickHandler = null;
  var _recInputHandler = null;
  var _perfRecActive = false;
  var _perfFrames = [];
  var _perfRafId = 0;
  var _perfLastTs = 0;
  var _longTasks = [];
  var _clsTotal = 0;
  var _perfObservers = [];
  var _activeHooks = [];
  var _destroyed = false;

  // Captured originals for clean teardown
  var _origConsole = {};
  var _origFetch = window.fetch;
  var _origXhrOpen = typeof XMLHttpRequest !== "undefined" && XMLHttpRequest.prototype ? XMLHttpRequest.prototype.open : null;
  var _origXhrSend = typeof XMLHttpRequest !== "undefined" && XMLHttpRequest.prototype ? XMLHttpRequest.prototype.send : null;
  var _origWS = typeof WebSocket !== "undefined" ? WebSocket : null;
  var _errHandler = null;
  var _rejHandler = null;

  function safeStr(v, maxLen) {
    maxLen = maxLen || 320;
    try {
      if (v === null) return "null";
      if (v === undefined) return "undefined";
      if (typeof v === "string") return v.length > maxLen ? v.slice(0, maxLen) + "..." : v;
      if (typeof v === "number" || typeof v === "boolean" || typeof v === "bigint") return String(v);
      if (typeof v === "symbol") return v.toString();
      if (typeof v === "function") return "[Function " + (v.name || "anonymous") + "]";
      if (v instanceof Error) return (v.name || "Error") + ": " + (v.message || "");
      if (typeof Node !== "undefined" && v instanceof Node) {
        if (v.nodeType === 1) {
          var t = v.tagName ? v.tagName.toLowerCase() : "el";
          var id = v.id ? ("#" + v.id) : "";
          var cls = (v.className && typeof v.className === "string") ? ("." + v.className.trim().split(/\s+/).slice(0, 2).join(".")) : "";
          return "<" + t + id + cls + ">";
        }
        return "#node(" + v.nodeType + ")";
      }
      var seen = new _NWSet();
      var s = _NJSON.stringify(v, function(k, val) {
        if (val && typeof val === "object") {
          if (seen.has(val)) return "[Circular]";
          seen.add(val);
        }
        if (typeof val === "bigint") return val.toString() + "n";
        if (typeof val === "function") return "[Fn]";
        return val;
      });
      if (!s) s = String(v);
      return s.length > maxLen ? s.slice(0, maxLen) + "..." : s;
    } catch (_) {
      try { return String(v).slice(0, maxLen); } catch (_2) { return "[Unserializable]"; }
    }
  }

  function pushConsole(level, args, stack) {
    if (_consoleBuf.length >= 400) _consoleBuf.shift();
    var parts = [];
    for (var i = 0; i < args.length; i++) parts.push(safeStr(args[i], 400));
    _consoleBuf.push({
      ts: _NDate.now(),
      level: level,
      text: parts.join(" "),
      stack: stack ? String(stack).slice(0, 400) : ""
    });
  }

  function pushNet(entry) {
    if (_netBuf.length >= 300) _netBuf.shift();
    _netBuf.push(entry);
  }

  function matchesBlocked(url) {
    if (!_blockedPatterns.length) return false;
    var u = String(url || "").toLowerCase();
    for (var i = 0; i < _blockedPatterns.length; i++) {
      var p = _blockedPatterns[i];
      if (p && u.indexOf(p) !== -1) return true;
    }
    return false;
  }

  // Install minimal on-demand hooks (ONLY runs because DevTools was explicitly opened!)
  function installHooks() {
    var levels = ["log", "info", "warn", "error", "debug"];
    if (typeof console !== "undefined" && console) {
      for (var i = 0; i < levels.length; i++) {
        (function(lvl) {
          var fn = console[lvl];
          if (typeof fn === "function") {
            _origConsole[lvl] = fn;
            try {
              console[lvl] = function() {
                pushConsole(lvl, arguments, lvl === "error" || lvl === "warn" ? (new Error().stack || "").split("\n").slice(2, 5).join(" | ") : "");
                return fn.apply(this, arguments);
              };
            } catch (_) {}
          }
        })(levels[i]);
      }
      _activeHooks.push("console");
    }

    _errHandler = function(ev) {
      pushConsole("error", [ev.message || "Uncaught Error", (ev.filename || "") + ":" + (ev.lineno || 0)], ev.error && ev.error.stack ? ev.error.stack : "");
    };
    _rejHandler = function(ev) {
      pushConsole("error", ["UnhandledRejection:", ev.reason], ev.reason && ev.reason.stack ? ev.reason.stack : "");
    };
    _origAddEvt("error", _errHandler);
    _origAddEvt("unhandledrejection", _rejHandler);
    _activeHooks.push("error-events");

    if (typeof _origFetch === "function") {
      try {
        window.fetch = function(input, init) {
          var url = typeof input === "string" ? input : (input && input.url ? input.url : String(input));
          var method = (init && init.method) ? String(init.method).toUpperCase() : ((input && input.method) ? String(input.method).toUpperCase() : "GET");
          if (matchesBlocked(url)) {
            pushNet({ ts: _NDate.now(), kind: "fetch", method: method, url: url, status: 0, blocked: true, durationMs: 0, size: 0, mime: "blocked", preview: "Blocked by Fable DevTools rule" });
            return Promise.reject(new TypeError("Blocked by Fable DevTools Network rule: " + url));
          }
          var t0 = _NDate.now();
          return _origFetch.apply(this, arguments).then(function(resp) {
            var dt = _NDate.now() - t0;
            var ct = "";
            var cl = 0;
            try { ct = resp.headers ? (resp.headers.get("content-type") || "") : ""; } catch (_) {}
            try { cl = parseInt(resp.headers ? (resp.headers.get("content-length") || "0") : "0", 10) || 0; } catch (_) {}
            var entry = { ts: t0, kind: "fetch", method: method, url: url, status: resp.status, blocked: false, durationMs: dt, size: cl, mime: ct, preview: "" };
            pushNet(entry);
            try {
              if (resp.clone && (/json|text|javascript|xml/i.test(ct) || !ct)) {
                resp.clone().text().then(function(txt) {
                  if (!entry.size) entry.size = txt.length;
                  entry.preview = txt.slice(0, 800);
                }).catch(function() {});
              }
            } catch (_) {}
            return resp;
          }, function(err) {
            pushNet({ ts: t0, kind: "fetch", method: method, url: url, status: 0, blocked: false, durationMs: _NDate.now() - t0, size: 0, mime: "error", preview: safeStr(err, 200) });
            throw err;
          });
        };
        _activeHooks.push("fetch");
      } catch (_) {}
    }

    if (_origXhrOpen && _origXhrSend) {
      try {
        XMLHttpRequest.prototype.open = function(method, url) {
          this.__fdt_m = String(method || "GET").toUpperCase();
          this.__fdt_u = String(url || "");
          return _origXhrOpen.apply(this, arguments);
        };
        XMLHttpRequest.prototype.send = function(body) {
          var self = this;
          var url = self.__fdt_u || "";
          var method = self.__fdt_m || "GET";
          if (matchesBlocked(url)) {
            pushNet({ ts: _NDate.now(), kind: "xhr", method: method, url: url, status: 0, blocked: true, durationMs: 0, size: 0, mime: "blocked", preview: "Blocked by Fable DevTools rule" });
            try { self.abort(); } catch (_) {}
            return;
          }
          var t0 = _NDate.now();
          try {
            self.addEventListener("loadend", function() {
              var ct = "";
              try { ct = self.getResponseHeader("content-type") || ""; } catch (_) {}
              var txt = "";
              try { if (typeof self.responseText === "string") txt = self.responseText; } catch (_) {}
              pushNet({ ts: t0, kind: "xhr", method: method, url: url, status: self.status || 0, blocked: false, durationMs: _NDate.now() - t0, size: txt.length, mime: ct, preview: txt.slice(0, 800) });
            }, { once: true });
          } catch (_) {}
          return _origXhrSend.apply(this, arguments);
        };
        _activeHooks.push("xhr");
      } catch (_) {}
    }

    if (typeof PerformanceObserver !== "undefined") {
      try {
        var poLt = new PerformanceObserver(function(list) {
          var entries = list.getEntries();
          for (var i = 0; i < entries.length; i++) {
            if (_longTasks.length >= 60) _longTasks.shift();
            _longTasks.push({ start: _NMath.round(entries[i].startTime), dur: _NMath.round(entries[i].duration), name: entries[i].name || "self" });
          }
        });
        poLt.observe({ entryTypes: ["longtask"] });
        _perfObservers.push(poLt);
      } catch (_) {}
      try {
        var poLs = new PerformanceObserver(function(list) {
          var entries = list.getEntries();
          for (var i = 0; i < entries.length; i++) {
            if (!entries[i].hadRecentInput && typeof entries[i].value === "number") _clsTotal += entries[i].value;
          }
        });
        poLs.observe({ entryTypes: ["layout-shift"] });
        _perfObservers.push(poLs);
      } catch (_) {}
    }
  }

  function assignNodeId(el) {
    if (!el || typeof el !== "object") return 0;
    var existing = _nodeToId.get(el);
    if (existing) return existing;
    var id = _nodeSeq++;
    _nodeToId.set(el, id);
    _idToNode.set(id, el);
    return id;
  }

  function getCssPath(el) {
    if (!el || el.nodeType !== 1) return "";
    if (el.id) return "#" + el.id;
    var parts = [];
    var cur = el;
    var guard = 0;
    while (cur && cur.nodeType === 1 && guard++ < 6) {
      var seg = cur.tagName.toLowerCase();
      if (cur.id) { parts.unshift("#" + cur.id); break; }
      if (cur.className && typeof cur.className === "string") {
        var c = cur.className.trim().split(/\s+/).filter(Boolean).slice(0, 2);
        if (c.length) seg += "." + c.join(".");
      }
      parts.unshift(seg);
      cur = cur.parentElement;
    }
    return parts.join(" > ");
  }

  function resolvePath(pathStr) {
    var clean = String(pathStr || "").trim().replace(/^(window|globalThis|self)\./, "");
    if (!clean) return null;
    var segs = clean.split(".").filter(Boolean);
    if (!segs.length) return null;
    var obj = window;
    for (var i = 0; i < segs.length - 1; i++) {
      if (obj == null || (typeof obj !== "object" && typeof obj !== "function")) return null;
      obj = obj[segs[i]];
    }
    if (obj == null || (typeof obj !== "object" && typeof obj !== "function")) return null;
    return { parent: obj, key: segs[segs.length - 1], fullPath: clean };
  }

  function extractWriteTargets(code) {
    var targets = [];
    var seen = new _NSet();
    var assignRe = /\b((?:window|globalThis|self)\.)?([A-Za-z_${'$'}][\w${'$'}]*(?:\.[A-Za-z_${'$'}][\w${'$'}]*)*)\s*(?:\+|-|\*|\/)?=(?!=)/g;
    var m;
    while ((m = assignRe.exec(code)) !== null) {
      var full = m[2];
      if (!full || /^(var|let|const|return|if|for|while)${'$'}/.test(full)) continue;
      if (!seen.has(full)) {
        seen.add(full);
        targets.push(full);
      }
    }
    return targets;
  }

  function snapshotStorageAll(st) {
    var map = new _NMap();
    try {
      if (st && typeof st.length === "number") {
        var lim = _NMath.min(st.length, 250);
        for (var i = 0; i < lim; i++) {
          var k = st.key(i);
          if (k !== null) map.set(k, st.getItem(k));
        }
      }
    } catch (_) {}
    return map;
  }

  function diffStorage(beforeMap, st, prefix, outDiffs, rollbackOps) {
    var afterMap = snapshotStorageAll(st);
    beforeMap.forEach(function(oldVal, k) {
      if (!afterMap.has(k)) {
        outDiffs.push({ kind: prefix, target: k, before: safeStr(oldVal, 120), after: "(removed)" });
        rollbackOps.push({ kind: prefix, key: k, existed: true, oldVal: oldVal });
      } else if (afterMap.get(k) !== oldVal) {
        outDiffs.push({ kind: prefix, target: k, before: safeStr(oldVal, 120), after: safeStr(afterMap.get(k), 120) });
        rollbackOps.push({ kind: prefix, key: k, existed: true, oldVal: oldVal });
      }
    });
    afterMap.forEach(function(newVal, k) {
      if (!beforeMap.has(k)) {
        outDiffs.push({ kind: prefix, target: k, before: "(unset)", after: safeStr(newVal, 120) });
        rollbackOps.push({ kind: prefix, key: k, existed: false, oldVal: null });
      }
    });
  }

  // Shadow Sandbox Preview (executes code against Proxy-isolated shadow objects; ZERO real page mutation!)
  function runShadowPreview(code) {
    var diffs = [];
    var shadowProps = new _NMap();
    var shadowLs = snapshotStorageAll(typeof localStorage !== "undefined" ? localStorage : null);
    var shadowSs = snapshotStorageAll(typeof sessionStorage !== "undefined" ? sessionStorage : null);
    var shadowDomTexts = new _NWMap();
    var shadowDomAttrs = new _NWMap();

    function makeShadowStorage(baseMap, label) {
      return {
        get length() { return baseMap.size; },
        key: function(i) { var ks = _NArr.from(baseMap.keys()); return ks[i] !== undefined ? ks[i] : null; },
        getItem: function(k) { return baseMap.has(String(k)) ? baseMap.get(String(k)) : null; },
        setItem: function(k, v) {
          var ks = String(k), vs = String(v);
          var prev = baseMap.has(ks) ? baseMap.get(ks) : "(unset)";
          baseMap.set(ks, vs);
          diffs.push({ kind: label, target: ks, before: safeStr(prev, 120), after: safeStr(vs, 120) });
        },
        removeItem: function(k) {
          var ks = String(k);
          var prev = baseMap.has(ks) ? baseMap.get(ks) : "(unset)";
          baseMap.delete(ks);
          diffs.push({ kind: label, target: ks, before: safeStr(prev, 120), after: "(removed)" });
        },
        clear: function() {
          diffs.push({ kind: label, target: "*", before: baseMap.size + " keys", after: "0 keys" });
          baseMap.clear();
        }
      };
    }

    var wrappedCache = new _NWMap();
    function wrapShadowObj(target, pathPrefix) {
      if (!target || (typeof target !== "object" && typeof target !== "function")) return target;
      if (wrappedCache.has(target)) return wrappedCache.get(target);
      var localEdits = new _NMap();
      var proxy = new Proxy(target, {
        get: function(t, prop, recv) {
          if (localEdits.has(prop)) return localEdits.get(prop);
          if (typeof Node !== "undefined" && t instanceof Node) {
            if (prop === "textContent" && shadowDomTexts.has(t)) return shadowDomTexts.get(t);
            if (prop === "setAttribute") {
              return function(attr, val) {
                var oldA = t.getAttribute ? t.getAttribute(attr) : null;
                if (!shadowDomAttrs.has(t)) shadowDomAttrs.set(t, new _NMap());
                shadowDomAttrs.get(t).set(String(attr), String(val));
                diffs.push({ kind: "dom_attr", target: getCssPath(t) + "[" + attr + "]", before: safeStr(oldA, 80), after: safeStr(val, 80) });
              };
            }
          }
          var val = t[prop];
          if (typeof val === "function") return val.bind(t);
          if (val && typeof val === "object" && pathPrefix.length < 80) {
            return wrapShadowObj(val, pathPrefix ? (pathPrefix + "." + String(prop)) : String(prop));
          }
          return val;
        },
        set: function(t, prop, val) {
          var fullP = pathPrefix ? (pathPrefix + "." + String(prop)) : String(prop);
          var prev;
          try { prev = localEdits.has(prop) ? localEdits.get(prop) : t[prop]; } catch (_) { prev = undefined; }
          localEdits.set(prop, val);
          if (typeof Node !== "undefined" && t instanceof Node && prop === "textContent") {
            shadowDomTexts.set(t, String(val));
            diffs.push({ kind: "dom_text", target: getCssPath(t), before: safeStr(prev, 100), after: safeStr(val, 100) });
          } else {
            diffs.push({ kind: "js", target: fullP, before: safeStr(prev, 120), after: safeStr(val, 120) });
          }
          return true;
        }
      });
      wrappedCache.set(target, proxy);
      return proxy;
    }

    var shadowDoc = new Proxy(document, {
      get: function(t, prop) {
        if (prop === "querySelector" || prop === "getElementById") {
          return function(arg) {
            var el = t[prop](arg);
            return el ? wrapShadowObj(el, getCssPath(el) || String(arg)) : null;
          };
        }
        var v = t[prop];
        return typeof v === "function" ? v.bind(t) : v;
      }
    });

    var shadowWin = new Proxy(window, {
      get: function(t, prop) {
        if (prop === "window" || prop === "globalThis" || prop === "self") return shadowWin;
        if (prop === "document") return shadowDoc;
        if (prop === "localStorage") return makeShadowStorage(shadowLs, "localStorage");
        if (prop === "sessionStorage") return makeShadowStorage(shadowSs, "sessionStorage");
        if (prop === "fetch") {
          return function(u) {
            diffs.push({ kind: "network", target: String(u), before: "(no request)", after: "BLOCKED in Shadow Preview" });
            return Promise.resolve({ ok: false, status: 0, text: function() { return Promise.resolve(""); } });
          };
        }
        if (shadowProps.has(prop)) return shadowProps.get(prop);
        var v = t[prop];
        if (typeof v === "function") return v.bind(t);
        if (v && typeof v === "object") return wrapShadowObj(v, String(prop));
        return v;
      },
      set: function(t, prop, val) {
        var prev;
        try { prev = shadowProps.has(prop) ? shadowProps.get(prop) : t[prop]; } catch (_) { prev = undefined; }
        shadowProps.set(prop, val);
        diffs.push({ kind: "js", target: String(prop), before: safeStr(prev, 120), after: safeStr(val, 120) });
        return true;
      },
      has: function(t, prop) {
        return shadowProps.has(prop) || (prop in t);
      }
    });

    var shadowSelected = _selectedNode ? wrapShadowObj(_selectedNode, getCssPath(_selectedNode)) : null;
    try {
      var fn;
      try {
        fn = new _NFunc("window", "self", "globalThis", "document", "localStorage", "sessionStorage", "fetch", "${'$'}0",
          "with(window){ return (function(){ return (" + code + "); })(); }");
      } catch (_syn) {
        fn = new _NFunc("window", "self", "globalThis", "document", "localStorage", "sessionStorage", "fetch", "${'$'}0",
          "with(window){ return (function(){" + code + "})(); }");
      }
      var out = fn(
        shadowWin, shadowWin, shadowWin, shadowDoc,
        makeShadowStorage(shadowLs, "localStorage"),
        makeShadowStorage(shadowSs, "sessionStorage"),
        shadowWin.fetch, shadowSelected
      );
      return { ok: true, mode: "preview", result: safeStr(out, 600), diffs: diffs, realStateUntouched: true };
    } catch (err) {
      return { ok: false, mode: "preview", error: safeStr(err, 400), diffs: diffs, realStateUntouched: true };
    }
  }

  function runConsoleExec(cmd) {
    var code = String(cmd.code || "").trim();
    var mode = String(cmd.mode || "observe");
    if (!code) return { ok: false, error: "empty_code" };

    if (mode === "preview") {
      return runShadowPreview(code);
    }

    if (mode === "observe") {
      // Strictly read-only evaluation (rejects obvious mutations even if called directly)
      if (/(?:[^=!<>]=[^=]|\+\+|--|\.setItem\s*\(|\.removeItem\s*\(|\.clear\s*\(|\.setAttribute\s*\(|\.remove\s*\(|\.appendChild\s*\(|\.innerHTML\s*=|\.textContent\s*=|\beval\s*\(|\bFunction\s*\(|\bfetch\s*\()/i.test(code)) {
        return { ok: false, blocked: true, mode: "observe", error: "Blocked in Observe (read-only) mode. Switch to Preview or Approve & Run." };
      }
      try {
        var rFn = new _NFunc("window", "${'$'}0", "${'$'}${'$'}", "with(window){ return (" + code + "); }");
        var res = rFn(window, _selectedNode, function(sel) { return _NArr.from(document.querySelectorAll(sel)); });
        return { ok: true, mode: "observe", result: safeStr(res, 800), diffs: [], txId: "" };
      } catch (err) {
        return { ok: false, mode: "observe", error: safeStr(err, 400) };
      }
    }

    // mode === "commit": snapshot JS targets, Storage, and selected DOM node before running, then record rollback tx!
    var targetPaths = extractWriteTargets(code);
    var preJs = [];
    for (var i = 0; i < targetPaths.length; i++) {
      var r = resolvePath(targetPaths[i]);
      if (r) {
        var existed = Object.prototype.hasOwnProperty.call(r.parent, r.key);
        var desc = null;
        try { desc = _origGetDesc(r.parent, r.key); } catch (_) {}
        var oldVal;
        try { oldVal = r.parent[r.key]; } catch (_) { oldVal = undefined; }
        preJs.push({ parent: r.parent, key: r.key, fullPath: r.fullPath, existed: existed, desc: desc, oldVal: oldVal });
      }
    }
    var preLs = snapshotStorageAll(typeof localStorage !== "undefined" ? localStorage : null);
    var preSs = snapshotStorageAll(typeof sessionStorage !== "undefined" ? sessionStorage : null);
    var preSel = null;
    if (_selectedNode && _selectedNode.nodeType === 1) {
      var attrs = {};
      if (_selectedNode.attributes) {
        for (var ai = 0; ai < _selectedNode.attributes.length; ai++) {
          attrs[_selectedNode.attributes[ai].name] = _selectedNode.attributes[ai].value;
        }
      }
      preSel = { el: _selectedNode, text: _selectedNode.textContent, attrs: attrs, path: getCssPath(_selectedNode) };
    }

    var evalResult;
    var evalErr = null;
    try {
      var cFn;
      try {
        cFn = new _NFunc("window", "${'$'}0", "${'$'}${'$'}", "with(window){ return (" + code + "); }");
      } catch (_syn2) {
        cFn = new _NFunc("window", "${'$'}0", "${'$'}${'$'}", "with(window){ " + code + " }");
      }
      evalResult = cFn(window, _selectedNode, function(sel) { return _NArr.from(document.querySelectorAll(sel)); });
    } catch (err) {
      evalErr = err;
    }

    var diffs = [];
    var rollbackOps = [];
    for (var j = 0; j < preJs.length; j++) {
      var pj = preJs[j];
      var curVal;
      try { curVal = pj.parent[pj.key]; } catch (_) { curVal = undefined; }
      if (curVal !== pj.oldVal) {
        diffs.push({ kind: "js", target: pj.fullPath, before: safeStr(pj.oldVal, 120), after: safeStr(curVal, 120) });
        rollbackOps.push({ kind: "js", parent: pj.parent, key: pj.key, existed: pj.existed, desc: pj.desc, oldVal: pj.oldVal });
      }
    }
    diffStorage(preLs, typeof localStorage !== "undefined" ? localStorage : null, "localStorage", diffs, rollbackOps);
    diffStorage(preSs, typeof sessionStorage !== "undefined" ? sessionStorage : null, "sessionStorage", diffs, rollbackOps);
    if (preSel && preSel.el) {
      if (preSel.el.textContent !== preSel.text) {
        diffs.push({ kind: "dom_text", target: preSel.path, before: safeStr(preSel.text, 100), after: safeStr(preSel.el.textContent, 100) });
        rollbackOps.push({ kind: "dom_text", el: preSel.el, oldText: preSel.text });
      }
      if (preSel.el.attributes) {
        var curAttrs = {};
        for (var ci = 0; ci < preSel.el.attributes.length; ci++) curAttrs[preSel.el.attributes[ci].name] = preSel.el.attributes[ci].value;
        var allA = new _NSet(_origKeys(preSel.attrs).concat(_origKeys(curAttrs)));
        allA.forEach(function(ak) {
          if (preSel.attrs[ak] !== curAttrs[ak]) {
            diffs.push({ kind: "dom_attr", target: preSel.path + "[" + ak + "]", before: safeStr(preSel.attrs[ak], 80), after: safeStr(curAttrs[ak], 80) });
            rollbackOps.push({ kind: "dom_attr", el: preSel.el, attr: ak, existed: ak in preSel.attrs, oldVal: preSel.attrs[ak] });
          }
        });
      }
    }

    var txId = "";
    if (rollbackOps.length > 0) {
      txId = "tx_" + (_txSeq++);
      if (_txStore.size >= 40) {
        var oldest = _txStore.keys().next().value;
        _txStore.delete(oldest);
      }
      _txStore.set(txId, { id: txId, ts: _NDate.now(), code: code.slice(0, 160), ops: rollbackOps });
    }

    if (evalErr) {
      return { ok: false, mode: "commit", error: safeStr(evalErr, 400), diffs: diffs, txId: txId };
    }
    return { ok: true, mode: "commit", result: safeStr(evalResult, 800), diffs: diffs, txId: txId, rollbackAvailable: rollbackOps.length > 0 };
  }

  function runRollback(txId) {
    var tx = _txStore.get(txId);
    if (!tx) return { ok: false, error: "tx_not_found" };
    var restored = 0;
    for (var i = tx.ops.length - 1; i >= 0; i--) {
      var op = tx.ops[i];
      try {
        if (op.kind === "js") {
          if (!op.existed) {
            delete op.parent[op.key];
          } else if (op.desc && (op.desc.get || op.desc.set)) {
            if (op.desc.set) op.parent[op.key] = op.oldVal;
            else _origDefProp(op.parent, op.key, op.desc);
          } else {
            op.parent[op.key] = op.oldVal;
          }
          restored++;
        } else if (op.kind === "localStorage" && typeof localStorage !== "undefined") {
          if (op.existed) localStorage.setItem(op.key, op.oldVal);
          else localStorage.removeItem(op.key);
          restored++;
        } else if (op.kind === "sessionStorage" && typeof sessionStorage !== "undefined") {
          if (op.existed) sessionStorage.setItem(op.key, op.oldVal);
          else sessionStorage.removeItem(op.key);
          restored++;
        } else if (op.kind === "dom_text" && op.el) {
          op.el.textContent = op.oldText;
          restored++;
        } else if (op.kind === "dom_attr" && op.el) {
          if (op.existed) op.el.setAttribute(op.attr, op.oldVal);
          else op.el.removeAttribute(op.attr);
          restored++;
        }
      } catch (_) {}
    }
    _txStore.delete(txId);
    return { ok: true, txId: txId, restored: restored };
  }

  function handleDomTree(cmd) {
    var q = String(cmd.query || "").trim();
    var maxNodes = _NMath.min(cmd.maxNodes || 140, 260);
    var items = [];
    if (q) {
      var matched = [];
      try { matched = _NArr.from(document.querySelectorAll(q)).slice(0, maxNodes); } catch (_) {}
      if (!matched.length) {
        var ql = q.toLowerCase();
        var all = document.querySelectorAll ? document.querySelectorAll("*") : [];
        for (var i = 0; i < all.length && matched.length < maxNodes; i++) {
          var el = all[i];
          var txt = (el.tagName || "") + " " + (el.id || "") + " " + (typeof el.className === "string" ? el.className : "") + " " + (el.children && el.children.length === 0 ? (el.textContent || "").slice(0, 60) : "");
          if (txt.toLowerCase().indexOf(ql) !== -1) matched.push(el);
        }
      }
      for (var mi = 0; mi < matched.length; mi++) {
        var e = matched[mi];
        items.push({
          nodeId: assignNodeId(e),
          depth: 0,
          tag: (e.tagName || "").toLowerCase(),
          id: e.id || "",
          cls: typeof e.className === "string" ? e.className.trim().slice(0, 60) : "",
          text: e.children && e.children.length === 0 ? (e.textContent || "").trim().slice(0, 80) : "",
          childCount: e.children ? e.children.length : 0,
          path: getCssPath(e)
        });
      }
      return { ok: true, count: items.length, nodes: items };
    }
    var root = document.documentElement || document.body;
    if (!root) return { ok: true, count: 0, nodes: [] };
    var stack = [{ el: root, depth: 0 }];
    while (stack.length && items.length < maxNodes) {
      var cur = stack.pop();
      var el2 = cur.el;
      if (!el2 || el2.nodeType !== 1) continue;
      if (el2 === _pickerOverlay) continue;
      items.push({
        nodeId: assignNodeId(el2),
        depth: cur.depth,
        tag: (el2.tagName || "").toLowerCase(),
        id: el2.id || "",
        cls: typeof el2.className === "string" ? el2.className.trim().slice(0, 60) : "",
        text: el2.children && el2.children.length === 0 ? (el2.textContent || "").trim().slice(0, 80) : "",
        childCount: el2.children ? el2.children.length : 0,
        path: getCssPath(el2)
      });
      if (cur.depth < 7 && el2.children) {
        for (var ci = el2.children.length - 1; ci >= 0; ci--) {
          stack.push({ el: el2.children[ci], depth: cur.depth + 1 });
        }
      }
    }
    return { ok: true, count: items.length, nodes: items };
""".trimStart('\n').trimEnd('\n')

    private val JS_PART_2 = """
  }

  function handleDomInspect(cmd) {
    var el = cmd.nodeId ? _idToNode.get(Number(cmd.nodeId)) : null;
    if (!el && cmd.selector) {
      try { el = document.querySelector(String(cmd.selector)); } catch (_) {}
    }
    if (!el || el.nodeType !== 1) return { ok: false, error: "node_not_found" };
    _selectedNode = el;
    var nid = assignNodeId(el);
    var attrs = [];
    if (el.attributes) {
      for (var i = 0; i < el.attributes.length; i++) {
        attrs.push({ k: el.attributes[i].name, v: String(el.attributes[i].value).slice(0, 200) });
      }
    }
    var cs = null;
    try { cs = window.getComputedStyle ? window.getComputedStyle(el) : null; } catch (_) {}
    var styleKeys = ["display", "position", "width", "height", "color", "backgroundColor", "fontSize", "fontFamily", "zIndex", "opacity", "overflow", "flexDirection", "justifyContent", "alignItems", "transform", "pointerEvents"];
    var styles = [];
    var box = { w: 0, h: 0, mt: 0, mr: 0, mb: 0, ml: 0, bt: 0, br: 0, bb: 0, bl: 0, pt: 0, pr: 0, pb: 0, pl: 0 };
    if (cs) {
      for (var si = 0; si < styleKeys.length; si++) {
        var sk = styleKeys[si];
        var sv = cs[sk];
        if (sv !== undefined && sv !== "") styles.push({ k: sk, v: String(sv).slice(0, 80) });
      }
      box.mt = parseFloat(cs.marginTop) || 0; box.mr = parseFloat(cs.marginRight) || 0; box.mb = parseFloat(cs.marginBottom) || 0; box.ml = parseFloat(cs.marginLeft) || 0;
      box.bt = parseFloat(cs.borderTopWidth) || 0; box.br = parseFloat(cs.borderRightWidth) || 0; box.bb = parseFloat(cs.borderBottomWidth) || 0; box.bl = parseFloat(cs.borderLeftWidth) || 0;
      box.pt = parseFloat(cs.paddingTop) || 0; box.pr = parseFloat(cs.paddingRight) || 0; box.pb = parseFloat(cs.paddingBottom) || 0; box.pl = parseFloat(cs.paddingLeft) || 0;
    }
    try {
      var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
      if (rect) { box.w = _NMath.round(rect.width); box.h = _NMath.round(rect.height); }
    } catch (_) {}

    var role = el.getAttribute ? (el.getAttribute("role") || "") : "";
    if (!role) {
      var tg = (el.tagName || "").toLowerCase();
      if (tg === "button") role = "button";
      else if (tg === "a") role = "link";
      else if (tg === "img") role = "img";
      else if (tg === "input") role = "textbox";
      else if (/^h[1-6]${'$'}/.test(tg)) role = "heading";
    }
    var a11y = {
      role: role || "generic",
      name: (el.getAttribute && (el.getAttribute("aria-label") || el.getAttribute("alt") || el.getAttribute("title"))) || (el.textContent || "").trim().slice(0, 80),
      tabIndex: typeof el.tabIndex === "number" ? el.tabIndex : -1,
      hidden: el.getAttribute ? el.getAttribute("aria-hidden") === "true" : false
    };

    var listeners = [];
    for (var li = 0; li < attrs.length; li++) {
      if (attrs[li].k.indexOf("on") === 0) listeners.push(attrs[li].k);
    }

    return {
      ok: true,
      nodeId: nid,
      tag: (el.tagName || "").toLowerCase(),
      path: getCssPath(el),
      text: (el.textContent || "").trim().slice(0, 300),
      attrs: attrs,
      styles: styles,
      box: box,
      a11y: a11y,
      listeners: listeners
    };
  }

  function handleDomEdit(cmd) {
    var el = _idToNode.get(Number(cmd.nodeId));
    if (!el || el.nodeType !== 1) return { ok: false, error: "node_not_found" };
    var ops = [];
    if (cmd.editKind === "attr") {
      var k = String(cmd.key || "");
      var existed = el.hasAttribute(k);
      var oldV = el.getAttribute(k);
      el.setAttribute(k, String(cmd.val || ""));
      ops.push({ kind: "dom_attr", el: el, attr: k, existed: existed, oldVal: oldV });
    } else if (cmd.editKind === "text") {
      var oldT = el.textContent;
      el.textContent = String(cmd.val || "");
      ops.push({ kind: "dom_text", el: el, oldText: oldT });
    } else if (cmd.editKind === "style") {
      var oldS = el.getAttribute("style");
      var existedS = el.hasAttribute("style");
      if (el.style) el.style[String(cmd.key || "")] = String(cmd.val || "");
      ops.push({ kind: "dom_attr", el: el, attr: "style", existed: existedS, oldVal: oldS });
    }
    var txId = "tx_" + (_txSeq++);
    _txStore.set(txId, { id: txId, ts: _NDate.now(), code: "DOM " + cmd.editKind + " " + (cmd.key || ""), ops: ops });
    return { ok: true, txId: txId };
  }

  function stopPicker() {
    _pickerActive = false;
    if (_pickerMoveHandler) { document.removeEventListener("pointermove", _pickerMoveHandler, true); _pickerMoveHandler = null; }
    if (_pickerClickHandler) { document.removeEventListener("click", _pickerClickHandler, true); _pickerClickHandler = null; }
    if (_pickerOverlay && _pickerOverlay.parentNode) { _pickerOverlay.parentNode.removeChild(_pickerOverlay); }
    _pickerOverlay = null;
  }

  function startPicker() {
    stopPicker();
    _pickerActive = true;
    try {
      var ov = document.createElement("div");
      ov.style.cssText = "position:fixed;pointer-events:none;z-index:2147483647;border:2px solid #38bdf8;background:rgba(56,189,248,0.18);top:0;left:0;width:0;height:0;box-sizing:border-box;";
      (document.documentElement || document.body).appendChild(ov);
      _pickerOverlay = ov;
      _pickerMoveHandler = function(ev) {
        var t = ev.target;
        if (!t || t === _pickerOverlay || !t.getBoundingClientRect) return;
        var r = t.getBoundingClientRect();
        ov.style.left = r.left + "px"; ov.style.top = r.top + "px";
        ov.style.width = r.width + "px"; ov.style.height = r.height + "px";
      };
      _pickerClickHandler = function(ev) {
        ev.preventDefault(); ev.stopPropagation();
        var t = ev.target;
        if (t && t.nodeType === 1 && t !== _pickerOverlay) {
          _selectedNode = t;
          assignNodeId(t);
        }
        stopPicker();
      };
      document.addEventListener("pointermove", _pickerMoveHandler, true);
      document.addEventListener("click", _pickerClickHandler, true);
      return { ok: true, active: true };
    } catch (err) {
      return { ok: false, error: safeStr(err, 120) };
    }
  }

  function handleNetworkDrain() {
    var items = _netBuf.slice();
    var seenUrls = new _NSet(items.map(function(x) { return x.url; }));
    try {
      if (typeof performance !== "undefined" && performance.getEntriesByType) {
        var res = performance.getEntriesByType("resource") || [];
        for (var i = 0; i < res.length && items.length < 220; i++) {
          var r = res[i];
          if (!r || !r.name || seenUrls.has(r.name)) continue;
          seenUrls.add(r.name);
          items.push({
            ts: _NMath.round(r.startTime || 0),
            kind: r.initiatorType || "res",
            method: "GET",
            url: r.name,
            status: r.responseStatus || 200,
            blocked: false,
            durationMs: _NMath.round(r.duration || 0),
            size: r.transferSize || r.encodedBodySize || 0,
            mime: r.initiatorType || "",
            preview: ""
          });
        }
      }
    } catch (_) {}
    return { ok: true, count: items.length, blockedPatterns: _blockedPatterns.slice(), items: items };
  }

  function handleSourcesList() {
    var items = [];
    try {
      var scripts = document.querySelectorAll ? document.querySelectorAll("script") : [];
      for (var i = 0; i < scripts.length && items.length < 120; i++) {
        var s = scripts[i];
        var src = s.src || "";
        var txt = src ? "" : (s.textContent || "");
        items.push({ id: "script#" + i, kind: src ? "script" : "inline-js", url: src || ("inline-script-#" + i), size: txt.length, preview: txt.slice(0, 600) });
      }
      var links = document.querySelectorAll ? document.querySelectorAll('link[rel="stylesheet"], style') : [];
      for (var j = 0; j < links.length && items.length < 180; j++) {
        var l = links[j];
        var href = l.href || "";
        var css = href ? "" : (l.textContent || "");
        items.push({ id: "css#" + j, kind: href ? "stylesheet" : "inline-css", url: href || ("inline-style-#" + j), size: css.length, preview: css.slice(0, 600) });
      }
    } catch (_) {}
    return { ok: true, count: items.length, items: items };
  }

  function handleStorageSnapshot() {
    var ls = [], ss = [], cookies = [];
    try {
      if (typeof localStorage !== "undefined") {
        for (var i = 0; i < _NMath.min(localStorage.length, 120); i++) {
          var k = localStorage.key(i);
          if (k !== null) ls.push({ k: k, v: String(localStorage.getItem(k) || "").slice(0, 400) });
        }
      }
    } catch (_) {}
    try {
      if (typeof sessionStorage !== "undefined") {
        for (var j = 0; j < _NMath.min(sessionStorage.length, 120); j++) {
          var k2 = sessionStorage.key(j);
          if (k2 !== null) ss.push({ k: k2, v: String(sessionStorage.getItem(k2) || "").slice(0, 400) });
        }
      }
    } catch (_) {}
    try {
      var rawC = document.cookie || "";
      if (rawC) {
        var parts = rawC.split(";");
        for (var ci = 0; ci < parts.length; ci++) {
          var p = parts[ci].trim();
          var eq = p.indexOf("=");
          if (eq > 0) cookies.push({ k: p.slice(0, eq), v: p.slice(eq + 1).slice(0, 200) });
        }
      }
    } catch (_) {}
    var manifest = "";
    try {
      var ml = document.querySelector ? document.querySelector('link[rel="manifest"]') : null;
      if (ml && ml.href) manifest = ml.href;
    } catch (_) {}
    return { ok: true, localStorage: ls, sessionStorage: ss, cookies: cookies, manifest: manifest, origin: location.origin || "" };
  }

  function handleStorageEdit(cmd) {
    var store = cmd.store === "sessionStorage" ? sessionStorage : localStorage;
    var k = String(cmd.key || "");
    if (!k) return { ok: false, error: "empty_key" };
    var existed = store.getItem(k) !== null;
    var oldVal = store.getItem(k);
    if (cmd.deleteKey) store.removeItem(k);
    else store.setItem(k, String(cmd.val || ""));
    var txId = "tx_" + (_txSeq++);
    _txStore.set(txId, { id: txId, ts: _NDate.now(), code: cmd.store + "." + (cmd.deleteKey ? "removeItem" : "setItem") + "(" + k + ")", ops: [{ kind: cmd.store, key: k, existed: existed, oldVal: oldVal }] });
    return { ok: true, txId: txId };
  }

  function handleHeapSnapshot() {
    var ctorCounts = new _NMap();
    var visited = new _NWSet();
    var q = [{ obj: window, depth: 0 }];
    var qHead = 0;
    var nodesWalked = 0;
    var detachedDom = 0;
    var abBytes = 0;
    var wasmBytes = 0;
    var seenBuffers = new _NWSet();

    function addCtor(name, bytes) {
      var cur = ctorCounts.get(name);
      if (cur) { cur.c++; cur.b += bytes; }
      else ctorCounts.set(name, { n: name, c: 1, b: bytes });
    }

    while (qHead < q.length && nodesWalked < 3500) {
      var cur = q[qHead++];
      var o = cur.obj;
      if (!o || typeof o !== "object") continue;
      if (visited.has(o)) continue;
      visited.add(o);
      nodesWalked++;

      var cname = "Object";
      try { cname = (o.constructor && o.constructor.name) ? String(o.constructor.name) : "Object"; } catch (_) {}
      var estBytes = 64;
      try {
        if (typeof Node !== "undefined" && o instanceof Node) {
          estBytes = 128;
          if (o.isConnected === false) detachedDom++;
        } else if (o instanceof ArrayBuffer || (typeof SharedArrayBuffer !== "undefined" && o instanceof SharedArrayBuffer)) {
          estBytes = o.byteLength || 0;
          if (!seenBuffers.has(o)) { seenBuffers.add(o); abBytes += estBytes; }
        } else if (typeof WebAssembly !== "undefined" && WebAssembly.Memory && o instanceof WebAssembly.Memory) {
          var wb = o.buffer ? o.buffer.byteLength : 0;
          estBytes = wb;
          if (o.buffer && !seenBuffers.has(o.buffer)) { seenBuffers.add(o.buffer); wasmBytes += wb; }
        } else if (ArrayBuffer.isView && ArrayBuffer.isView(o)) {
          estBytes = o.byteLength || 64;
          if (o.buffer && !seenBuffers.has(o.buffer)) { seenBuffers.add(o.buffer); abBytes += o.buffer.byteLength || 0; }
        } else if (_NArr.isArray(o)) {
          estBytes = 48 + _NMath.min(o.length, 4096) * 8;
        }
      } catch (_) {}
      addCtor(cname, estBytes);

      if (cur.depth < 5) {
        if (_NArr.isArray(o)) {
          var al = _NMath.min(o.length, 64);
          for (var ai = 0; ai < al; ai++) {
            try {
              var av = o[ai];
              if (av && typeof av === "object" && !visited.has(av)) q.push({ obj: av, depth: cur.depth + 1 });
            } catch (_) {}
          }
        } else if (o instanceof _NMap) {
          var mc = 0;
          try {
            o.forEach(function(mv) {
              if (mc++ < 64 && mv && typeof mv === "object" && !visited.has(mv)) q.push({ obj: mv, depth: cur.depth + 1 });
            });
          } catch (_) {}
        } else {
          var ks = [];
          try { ks = cur.depth === 0 ? _origKeys(o) : _origKeys(o).slice(0, 80); } catch (_) {}
          for (var ki = 0; ki < ks.length; ki++) {
            var k = ks[ki];
            if (cur.depth === 0 && /^(document|location|navigator|history|screen|frames|top|parent|self|window|globalThis|performance|console|caches|indexedDB|crypto|localStorage|sessionStorage)${'$'}/.test(k)) continue;
            try {
              var v = o[k];
              if (v && typeof v === "object" && !visited.has(v)) q.push({ obj: v, depth: cur.depth + 1 });
            } catch (_) {}
          }
        }
      }
    }

    var domNodes = 0;
    try { domNodes = document.querySelectorAll ? document.querySelectorAll("*").length : 0; } catch (_) {}
    var jsUsed = 0, jsTotal = 0;
    try {
      if (typeof performance !== "undefined" && performance.memory) {
        jsUsed = performance.memory.usedJSHeapSize || 0;
        jsTotal = performance.memory.totalJSHeapSize || 0;
      }
    } catch (_) {}

    var ctors = [];
    ctorCounts.forEach(function(v) { ctors.push(v); });
    return {
      ok: true,
      ts: _NDate.now(),
      domNodes: domNodes,
      detachedDom: detachedDom,
      abBytes: abBytes,
      wasmBytes: wasmBytes,
      jsHeapUsed: jsUsed,
      jsHeapTotal: jsTotal,
      ctors: ctors
    };
  }

  function handlePerfSnapshot() {
    var nav = null;
    try {
      var navs = performance.getEntriesByType ? performance.getEntriesByType("navigation") : [];
      if (navs && navs.length) {
        var n = navs[0];
        nav = {
          ttfbMs: _NMath.round(n.responseStart - n.requestStart),
          dclMs: _NMath.round(n.domContentLoadedEventEnd),
          loadMs: _NMath.round(n.loadEventEnd),
          transferBytes: n.transferSize || 0
        };
      }
    } catch (_) {}
    var fcpMs = 0;
    try {
      var paints = performance.getEntriesByType ? performance.getEntriesByType("paint") : [];
      for (var i = 0; i < paints.length; i++) {
        if (paints[i].name === "first-contentful-paint") fcpMs = _NMath.round(paints[i].startTime);
      }
    } catch (_) {}
    var avgFrame = 0, p95Frame = 0, fps = 0;
    if (_perfFrames.length > 0) {
      var sorted = _perfFrames.slice().sort(function(a, b) { return a - b; });
      var sum = 0;
      for (var fi = 0; fi < sorted.length; fi++) sum += sorted[fi];
      avgFrame = _NMath.round((sum / sorted.length) * 10) / 10;
      p95Frame = _NMath.round(sorted[_NMath.min(sorted.length - 1, _NMath.floor(sorted.length * 0.95))] * 10) / 10;
      fps = avgFrame > 0 ? _NMath.round(1000 / avgFrame) : 0;
    }
    return {
      ok: true,
      recording: _perfRecActive,
      nav: nav,
      fcpMs: fcpMs,
      cls: _NMath.round(_clsTotal * 1000) / 1000,
      longTaskCount: _longTasks.length,
      longTasks: _longTasks.slice(-10),
      fps: fps,
      avgFrameMs: avgFrame,
      p95FrameMs: p95Frame,
      frameSamples: _perfFrames.length
    };
  }

  function startPerfRecord() {
    if (_perfRecActive) return { ok: true, recording: true };
    _perfRecActive = true;
    _perfFrames = [];
    _perfLastTs = 0;
    function tick(ts) {
      if (!_perfRecActive) return;
      if (_perfLastTs > 0) {
        var dt = ts - _perfLastTs;
        if (dt > 0 && dt < 2000) {
          if (_perfFrames.length >= 240) _perfFrames.shift();
          _perfFrames.push(dt);
        }
      }
      _perfLastTs = ts;
      if (typeof requestAnimationFrame === "function") _perfRafId = requestAnimationFrame(tick);
    }
    if (typeof requestAnimationFrame === "function") _perfRafId = requestAnimationFrame(tick);
    return { ok: true, recording: true };
  }

  function stopPerfRecord() {
    _perfRecActive = false;
    if (_perfRafId && typeof cancelAnimationFrame === "function") {
      try { cancelAnimationFrame(_perfRafId); } catch (_) {}
      _perfRafId = 0;
    }
    return handlePerfSnapshot();
  }

  function handleGraphicsInspect() {
    var canvases = [];
    try {
      var els = document.querySelectorAll ? document.querySelectorAll("canvas") : [];
      for (var i = 0; i < _NMath.min(els.length, 24); i++) {
        canvases.push({ id: els[i].id || ("canvas#" + i), w: els[i].width || 0, h: els[i].height || 0, path: getCssPath(els[i]) });
      }
    } catch (_) {}
    var webgl = { available: false, vendor: "", renderer: "", version: "", maxTex: 0, extCount: 0 };
    try {
      var tc = document.createElement ? document.createElement("canvas") : null;
      if (tc && tc.getContext) {
        tc.width = 1; tc.height = 1;
        var gl = tc.getContext("webgl2") || tc.getContext("webgl");
        if (gl) {
          webgl.available = true;
          webgl.version = String(gl.getParameter(gl.VERSION) || "");
          webgl.maxTex = Number(gl.getParameter(gl.MAX_TEXTURE_SIZE) || 0);
          var dbg = gl.getExtension("WEBGL_debug_renderer_info");
          webgl.vendor = dbg ? String(gl.getParameter(dbg.UNMASKED_VENDOR_WEBGL) || "") : String(gl.getParameter(gl.VENDOR) || "");
          webgl.renderer = dbg ? String(gl.getParameter(dbg.UNMASKED_RENDERER_WEBGL) || "") : String(gl.getParameter(gl.RENDERER) || "");
          var exts = gl.getSupportedExtensions ? gl.getSupportedExtensions() : [];
          webgl.extCount = exts ? exts.length : 0;
          var lose = gl.getExtension("WEBGL_lose_context");
          if (lose) lose.loseContext();
        }
      }
    } catch (_) {}
    var hasWebGpu = typeof navigator !== "undefined" && !!navigator.gpu;
    var hasWasm = typeof WebAssembly !== "undefined";
    return { ok: true, canvases: canvases, webgl: webgl, webgpuAvailable: hasWebGpu, wasmAvailable: hasWasm };
  }

  function handleFootprintAudit() {
    var curKeys = _origKeys(window);
    var ownNames = _origOwnNames(window);
    var leaked = [];
    for (var i = 0; i < ownNames.length; i++) {
      var k = ownNames[i];
      if (/^(__fableDevTools|__FABLE_DT|fableDevTools)/i.test(k)) leaked.push(k);
    }
    var addedKeys = [];
    for (var j = 0; j < curKeys.length; j++) {
      if (!_preAttachKeySet.has(curKeys[j]) && /^(__fable|__dt|devtools)/i.test(curKeys[j])) {
        addedKeys.push(curKeys[j]);
      }
    }
    var nativeIntact = true;
    try {
      nativeIntact = _origFnToStr.call(_NJSON.stringify).indexOf("[native code]") !== -1 &&
        _origFnToStr.call(_NObj.defineProperty).indexOf("[native code]") !== -1;
    } catch (_) {}
    return {
      ok: true,
      leakedGlobalsCount: leaked.length,
      leakedGlobals: leaked,
      addedDevToolsKeysCount: addedKeys.length,
      nativeSignaturesIntact: nativeIntact,
      observeMutations: _observeMutations,
      activeHooks: _activeHooks.slice(),
      clean: leaked.length === 0 && addedKeys.length === 0 && nativeIntact && _observeMutations === 0
    };
  }

  function handleSecurityInspect() {
    var cspMetas = [];
    var iframes = [];
    var mixedCount = 0;
    try {
      var metas = document.querySelectorAll ? document.querySelectorAll('meta[http-equiv="Content-Security-Policy"]') : [];
      for (var i = 0; i < metas.length; i++) cspMetas.push(String(metas[i].content || "").slice(0, 200));
    } catch (_) {}
    try {
      var ifs = document.querySelectorAll ? document.querySelectorAll("iframe") : [];
      for (var j = 0; j < _NMath.min(ifs.length, 30); j++) {
        var f = ifs[j];
        var same = false;
        try { same = !!f.contentDocument; } catch (_) {}
        iframes.push({ src: String(f.src || "about:blank").slice(0, 140), sameOrigin: same, sandbox: String(f.getAttribute("sandbox") || "") });
      }
    } catch (_) {}
    try {
      if (location.protocol === "https:" && performance.getEntriesByType) {
        var rs = performance.getEntriesByType("resource") || [];
        for (var k = 0; k < rs.length; k++) {
          if (String(rs[k].name || "").indexOf("http://") === 0) mixedCount++;
        }
      }
    } catch (_) {}
    return {
      ok: true,
      origin: location.origin || "",
      protocol: location.protocol || "",
      isSecureContext: !!window.isSecureContext,
      crossOriginIsolated: !!window.crossOriginIsolated,
      referrer: String(document.referrer || "").slice(0, 120),
      cspMetas: cspMetas,
      mixedContentCount: mixedCount,
      iframes: iframes,
      footprint: handleFootprintAudit()
    };
  }

  function handleAuditRun() {
    var issues = [];
    var perfScore = 100, a11yScore = 100, bpScore = 100, seoScore = 100;
    try {
      var domCount = document.querySelectorAll ? document.querySelectorAll("*").length : 0;
      if (domCount > 1500) { perfScore -= 20; issues.push({ cat: "Performance", sev: "warn", msg: "Large DOM size (" + domCount + " nodes)" }); }
      if (_longTasks.length > 3) { perfScore -= 15; issues.push({ cat: "Performance", sev: "warn", msg: _longTasks.length + " long main-thread tasks detected" }); }
      if (_clsTotal > 0.1) { perfScore -= 15; issues.push({ cat: "Performance", sev: "warn", msg: "Cumulative Layout Shift is " + (_NMath.round(_clsTotal * 1000) / 1000) }); }

      var imgs = document.querySelectorAll ? document.querySelectorAll("img") : [];
      var noAlt = 0;
      for (var i = 0; i < imgs.length; i++) { if (!imgs[i].getAttribute("alt")) noAlt++; }
      if (noAlt > 0) { a11yScore -= _NMath.min(35, noAlt * 7); issues.push({ cat: "Accessibility", sev: "warn", msg: noAlt + " image(s) missing alt text" }); }
      if (document.documentElement && !document.documentElement.getAttribute("lang")) {
        a11yScore -= 10; issues.push({ cat: "Accessibility", sev: "info", msg: "<html> is missing a lang attribute" });
      }
      var errCount = _consoleBuf.filter(function(x) { return x.level === "error"; }).length;
      if (errCount > 0) { bpScore -= _NMath.min(30, errCount * 10); issues.push({ cat: "Best Practices", sev: "error", msg: errCount + " console error(s) logged" }); }
      if (location.protocol !== "https:" && location.hostname !== "127.0.0.1" && location.hostname !== "localhost") {
        bpScore -= 25; issues.push({ cat: "Best Practices", sev: "error", msg: "Page served over insecure HTTP" });
      }
      if (!document.title || !document.title.trim()) { seoScore -= 20; issues.push({ cat: "SEO", sev: "warn", msg: "Missing document <title>" }); }
      var vp = document.querySelector ? document.querySelector('meta[name="viewport"]') : null;
      if (!vp) { seoScore -= 20; issues.push({ cat: "SEO", sev: "warn", msg: "Missing mobile viewport <meta> tag" }); }
    } catch (_) {}
    return {
      ok: true,
      scores: {
        performance: _NMath.max(0, perfScore),
        accessibility: _NMath.max(0, a11yScore),
        bestPractices: _NMath.max(0, bpScore),
        seo: _NMath.max(0, seoScore)
      },
      issues: issues
    };
  }

  function stopRecorder() {
    _recActive = false;
    if (_recClickHandler) { document.removeEventListener("click", _recClickHandler, true); _recClickHandler = null; }
    if (_recInputHandler) { document.removeEventListener("change", _recInputHandler, true); _recInputHandler = null; }
    return { ok: true, recording: false, steps: _recSteps.slice() };
  }

  function startRecorder() {
    stopRecorder();
    _recActive = true;
    _recSteps = [];
    _recClickHandler = function(ev) {
      var t = ev.target;
      if (!t || t.nodeType !== 1 || t === _pickerOverlay) return;
      if (_recSteps.length < 100) _recSteps.push({ ts: _NDate.now(), action: "click", selector: getCssPath(t), value: "" });
    };
    _recInputHandler = function(ev) {
      var t = ev.target;
      if (!t || t.nodeType !== 1) return;
      if (_recSteps.length < 100) _recSteps.push({ ts: _NDate.now(), action: "input", selector: getCssPath(t), value: String(t.value || "").slice(0, 120) });
    };
    document.addEventListener("click", _recClickHandler, true);
    document.addEventListener("change", _recInputHandler, true);
    return { ok: true, recording: true, steps: [] };
  }

  function replayRecorder(steps) {
    var list = _NArr.isArray(steps) ? steps : _recSteps;
    var ran = 0, failed = 0;
    for (var i = 0; i < list.length; i++) {
      var st = list[i];
      try {
        var el = document.querySelector(st.selector);
        if (!el) { failed++; continue; }
        if (st.action === "click") { el.click(); ran++; }
        else if (st.action === "input") {
          el.value = st.value;
          el.dispatchEvent(new Event("input", { bubbles: true }));
          el.dispatchEvent(new Event("change", { bubbles: true }));
          ran++;
        }
      } catch (_) { failed++; }
    }
    return { ok: failed === 0, ran: ran, failed: failed };
  }

  function destroyAll() {
    if (_destroyed) return { ok: true, destroyed: true };
    _destroyed = true;
    stopPicker();
    stopRecorder();
    stopPerfRecord();
    for (var i = 0; i < _perfObservers.length; i++) {
      try { _perfObservers[i].disconnect(); } catch (_) {}
    }
    _perfObservers = [];
    for (var k in _origConsole) {
      try { console[k] = _origConsole[k]; } catch (_) {}
    }
    if (_errHandler) _origRemEvt("error", _errHandler);
    if (_rejHandler) _origRemEvt("unhandledrejection", _rejHandler);
    if (typeof _origFetch === "function") { try { window.fetch = _origFetch; } catch (_) {} }
    if (_origXhrOpen) { try { XMLHttpRequest.prototype.open = _origXhrOpen; } catch (_) {} }
    if (_origXhrSend) { try { XMLHttpRequest.prototype.send = _origXhrSend; } catch (_) {} }
    _origRemEvt(CH, onCommand);
    _consoleBuf = [];
    _netBuf = [];
    _txStore.clear();
    _idToNode.clear();
    _selectedNode = null;
    return { ok: true, destroyed: true };
  }

  function handleCmd(cmd) {
    var op = cmd && cmd.op ? String(cmd.op) : "";
    switch (op) {
      case "ping": return { ok: true, attachedAt: _attachedAt, url: location.href || "", title: document.title || "" };
      case "console_drain": { var c = _consoleBuf.slice(); return { ok: true, count: c.length, logs: c }; }
      case "console_clear": { _consoleBuf = []; return { ok: true }; }
      case "console_exec": return runConsoleExec(cmd);
      case "console_rollback": return runRollback(String(cmd.txId || ""));
      case "dom_tree": return handleDomTree(cmd);
      case "dom_inspect": return handleDomInspect(cmd);
      case "dom_edit": return handleDomEdit(cmd);
      case "dom_pick_start": return startPicker();
      case "dom_pick_stop": { stopPicker(); return { ok: true, active: false }; }
      case "network_drain": return handleNetworkDrain();
      case "network_clear": { _netBuf = []; return { ok: true }; }
      case "network_block": {
        var pat = String(cmd.pattern || "").trim().toLowerCase();
        if (cmd.clear) _blockedPatterns = [];
        else if (pat && _blockedPatterns.indexOf(pat) === -1) _blockedPatterns.push(pat);
        return { ok: true, blockedPatterns: _blockedPatterns.slice() };
      }
      case "sources_list": return handleSourcesList();
      case "storage_snapshot": return handleStorageSnapshot();
      case "storage_edit": return handleStorageEdit(cmd);
      case "heap_snapshot": return handleHeapSnapshot();
      case "perf_snapshot": return handlePerfSnapshot();
      case "perf_record_start": return startPerfRecord();
      case "perf_record_stop": return stopPerfRecord();
      case "graphics_inspect": return handleGraphicsInspect();
      case "security_inspect": return handleSecurityInspect();
      case "footprint_audit": return handleFootprintAudit();
      case "audit_run": return handleAuditRun();
      case "recorder_start": return startRecorder();
      case "recorder_stop": return stopRecorder();
      case "recorder_drain": return { ok: true, recording: _recActive, steps: _recSteps.slice() };
      case "recorder_replay": return replayRecorder(cmd.steps);
      case "destroy": return destroyAll();
      default: return { ok: false, error: "unknown_op:" + op };
    }
  }

  function onCommand(ev) {
    var reply;
    try {
      var cmd = typeof ev.detail === "string" ? _NJSON.parse(ev.detail) : ev.detail;
      reply = handleCmd(cmd);
    } catch (err) {
      reply = { ok: false, error: safeStr(err, 300) };
    }
    try {
      _origDispatch(new CustomEvent(CH + "_ret", { detail: _NJSON.stringify(reply) }));
    } catch (_) {}
  }

  installHooks();
  _origAddEvt(CH, onCommand);
})(__DT_CH_ARG__);
""".trimStart('\n').trimEnd('\n')
}
