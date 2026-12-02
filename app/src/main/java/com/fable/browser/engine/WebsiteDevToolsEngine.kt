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
    PREVIEW("preview", "Safe Rebuild"),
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
    val rollbackSupported: Boolean,
    val unsupportedApis: List<String> = emptyList()
)

/**
 * Zero-footprint on-demand Mobile DevTools Page Agent + Static Console Risk & Capability Analyzer.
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

    private val PC_ONLY_API_CHECKS = listOf(
        "chrome.debugger" to Regex("""\bchrome\.debugger\b"""),
        "chrome.devtools" to Regex("""\bchrome\.devtools\b"""),
        "File System Access API (showOpenFilePicker/showSaveFilePicker)" to Regex("""\b(showOpenFilePicker|showSaveFilePicker|showDirectoryPicker)\b"""),
        "WebUSB (navigator.usb)" to Regex("""\bnavigator\.usb\b"""),
        "WebSerial (navigator.serial)" to Regex("""\bnavigator\.serial\b"""),
        "WebHID (navigator.hid)" to Regex("""\bnavigator\.hid\b"""),
        "WebBluetooth (navigator.bluetooth)" to Regex("""\bnavigator\.bluetooth\b"""),
        "Local Font Access (queryLocalFonts)" to Regex("""\bqueryLocalFonts\b"""),
        "EyeDropper API" to Regex("""\bEyeDropper\b"""),
        "Document Picture-in-Picture" to Regex("""\bdocumentPictureInPicture\b"""),
        "Node.js runtime (require/process.versions)" to Regex("""\b(process\.versions|process\.platform)\b""")
    )

    /**
     * Static Console Risk & Device Capability Classifier: inspects JavaScript BEFORE execution so the user gets
     * an explicit warning, PC-only API detection ("Not supported on this device"), detected operations, target paths,
     * and Safe Rebuild (Shadow Preview) vs. Approve+Rollback choices.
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
                rollbackSupported = false,
                unsupportedApis = emptyList()
            )
        }

        val ops = ArrayList<String>()
        val targets = LinkedHashSet<String>()
        val unsupported = ArrayList<String>()
        var level = DevToolsRiskLevel.SAFE
        var rollback = false

        for ((label, rx) in PC_ONLY_API_CHECKS) {
            if (rx.containsMatchIn(code)) unsupported += label
        }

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
        if (Regex("""\.(innerHTML|outerHTML|textContent|innerText|className|value|checked)\s*=|\.(setAttribute|removeAttribute|appendChild|removeChild|remove|replaceWith)\s*\(|\.style\.[A-Za-z]+\s*=|\.classList\.(add|remove|toggle|replace)\s*\(""").containsMatchIn(code)) {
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
        if (targets.isNotEmpty() || Regex("""\+\+|--|\bdelete\s+|\.(push|pop|splice|shift|unshift|reverse|sort)\s*\(""").containsMatchIn(code)) {
            if ("JS property write" !in ops) ops += "JavaScript property write"
            escalate(DevToolsRiskLevel.HIGH)
            rollback = true
        }

        val mutates = ops.isNotEmpty()
        val unsupportedNote = if (unsupported.isNotEmpty()) {
            "Not supported on this device/engine: ${unsupported.joinToString(", ")}. "
        } else ""
        val note = unsupportedNote + when {
            !mutates -> "Read-only expression. No page state writes detected."
            level == DevToolsRiskLevel.CRITICAL ->
                "High-impact runtime or prototype operation. Safe Rebuild runs your code in an isolated shadow without touching live page state; approving a live commit can be observed by page code."
            else ->
                "Safe Rebuild executes your code in a Proxy-isolated shadow (zero real page changes) and previews exact diffs. Approve & Run commits transactionally with 1-Tap Rollback."
        }

        return ConsoleRiskAssessment(
            code = code,
            level = level,
            mutatesPage = mutates,
            operations = ops,
            targets = targets.toList(),
            observabilityNote = note,
            rollbackSupported = rollback,
            unsupportedApis = unsupported
        )
    }

    private val JS_PART_1 = """
(function(CH, TARGET_WIN) {
  "use strict";
  var W = TARGET_WIN || window;
  var D = W.document || document;
  var _NMap = Map, _NSet = Set, _NWMap = WeakMap, _NWSet = WeakSet;
  var _NJSON = JSON, _NDate = Date, _NObj = Object, _NArr = Array;
  var _NRegExp = RegExp, _NFunc = Function, _NMath = Math;
  var _NCustomEvent = typeof CustomEvent === "function" ? CustomEvent : null;
  var _preserveLog = true;
  var _consoleClearBlocked = 0;
  var _origGetDesc = _NObj.getOwnPropertyDescriptor;
  var _origDefProp = _NObj.defineProperty;
  var _origKeys = _NObj.keys;
  var _origOwnNames = _NObj.getOwnPropertyNames;
  var _origFnToStr = Function.prototype.toString;
  var _origAddEvt = window.addEventListener.bind(window);
  var _origRemEvt = window.removeEventListener.bind(window);
  var _origDispatch = window.dispatchEvent.bind(window);

  var _destroyed = false;
  var _attachedAt = _NDate.now();
  var _preAttachKeySet = new _NSet(_origKeys(W));
  var _consoleBuf = [];
  var _netBuf = [];
  var _blockedPatterns = [];
  var _txSeq = 1;
  var _txStore = new _NMap();
  var _nodeIdMap = new _NWMap();
  var _idToNode = new _NMap();
  var _nodeSeq = 1;
  var _selectedNode = null;
  var _selHistory = [];
  var _lastResult = undefined;
  var _lastCopied = "";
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
  var _observeMutations = 0;
  var _activeHooks = [];
  var _asyncSeq = 1;
  var _wsBuf = [];
  var _origWebSocket = null;
  var _sourceCache = new _NMap();
  var _sourceMapFiles = [];
  var _watches = [];
  var _fnBps = new _NMap();
  var _xhrBps = [];
  var _domBpObs = [];
  var _eventBps = [];
  var _bpHits = [];
  var _clsNodes = [];

  var _origConsole = {};
  var _origFetch = null;
  var _origXhrOpen = null;
  var _origXhrSend = null;
  var _errHandler = null;
  var _rejHandler = null;

  function safeStr(v, maxLen) {
    var lim = maxLen || 320;
    if (v === undefined) return "undefined";
    if (v === null) return "null";
    var t = typeof v;
    if (t === "string") return v.length > lim ? v.slice(0, lim) + "..." : v;
    if (t === "number" || t === "boolean" || t === "bigint") return String(v);
    if (t === "symbol") return String(v);
    if (t === "function") return "[Function " + (v.name || "anonymous") + "]";
    try {
      if (v instanceof Error) return (v.name || "Error") + ": " + (v.message || "");
      if (v instanceof _NDate) return "Date(" + v.toISOString() + ")";
      if (v instanceof _NRegExp) return String(v);
      if (v instanceof _NMap) {
        var mItems = [], mi = 0;
        v.forEach(function(mv, mk) { if (mi++ < 8) mItems.push(safeStr(mk, 40) + " => " + safeStr(mv, 60)); });
        return "Map(" + v.size + ") {" + mItems.join(", ") + (v.size > 8 ? ", ..." : "") + "}";
      }
      if (v instanceof _NSet) {
        var sItems = [], si = 0;
        v.forEach(function(sv) { if (si++ < 8) sItems.push(safeStr(sv, 60)); });
        return "Set(" + v.size + ") {" + sItems.join(", ") + (v.size > 8 ? ", ..." : "") + "}";
      }
      if (typeof ArrayBuffer !== "undefined") {
        if (v instanceof ArrayBuffer) return "ArrayBuffer(" + v.byteLength + " bytes)";
        if (ArrayBuffer.isView && ArrayBuffer.isView(v)) {
          var tName = (v.constructor && v.constructor.name) ? v.constructor.name : "TypedArray";
          if (typeof v.length === "number") {
            var preview = [];
            for (var ti = 0; ti < _NMath.min(v.length, 8); ti++) preview.push(String(v[ti]));
            return tName + "(" + v.length + ") [" + preview.join(", ") + (v.length > 8 ? ", ..." : "") + "]";
          }
          return tName + "(" + v.byteLength + " bytes)";
        }
      }
      if (typeof Node !== "undefined" && v instanceof Node) {
        if (v.nodeType === 1) {
          var tag = (v.tagName || "").toLowerCase();
          var id = v.id ? "#" + v.id : "";
          var cls = (typeof v.className === "string" && v.className.trim())
            ? "." + v.className.trim().split(/\s+/).slice(0, 2).join(".") : "";
          return "<" + tag + id + cls + ">";
        }
        return "#node(" + v.nodeType + ")";
      }
      var seen = new _NWSet();
      var s = _NJSON.stringify(v, function(k, val) {
        if (typeof val === "bigint") return String(val) + "n";
        if (typeof val === "object" && val !== null) {
          if (seen.has(val)) return "[Circular]";
          seen.add(val);
        }
        return val;
      });
      if (s && s.length > lim) s = s.slice(0, lim) + "...";
      return s || String(v);
    } catch (_) {
      try { return String(v).slice(0, lim); } catch (_2) { return "[Object]"; }
    }
  }

  function extractCallerSource(stackStr) {
    try {
      if (!stackStr) return "";
      var lines = String(stackStr).split("\n");
      for (var i = 1; i < lines.length; i++) {
        var ln = lines[i].trim();
        if (!ln || ln.indexOf("devtools_agent") !== -1 || ln.indexOf("pushConsole") !== -1) continue;
        var m = ln.match(/([^\/\s()]+?\.[a-zA-Z0-9]{1,6}:\d+)(?::\d+)?/);
        if (m) return m[1];
      }
    } catch (_) {}
    return "";
  }

  function pushConsole(level, args, stack, explicitSource) {
    if (_consoleBuf.length >= 300) _consoleBuf.shift();
    var parts = [];
    for (var i = 0; i < args.length && i < 10; i++) parts.push(safeStr(args[i], 300));
    var src = explicitSource || extractCallerSource(stack);
    _consoleBuf.push({
      ts: _NDate.now(),
      level: level,
      text: parts.join(" "),
      source: src,
      stack: stack ? String(stack).slice(0, 280) : ""
    });
  }

  function pushNet(entry) {
    if (_netBuf.length >= 220) _netBuf.shift();
    _netBuf.push(entry);
  }

  function isBlockedUrl(url) {
    if (!_blockedPatterns.length) return false;
    var u = String(url || "").toLowerCase();
    for (var i = 0; i < _blockedPatterns.length; i++) {
      if (_blockedPatterns[i] && u.indexOf(_blockedPatterns[i]) !== -1) return true;
    }
    return false;
  }

  function shortUrlName(url) {
    try {
      var u = new URL(url, W.location ? W.location.href : "http://localhost/");
      var segs = u.pathname.split("/").filter(Boolean);
      return segs.length ? segs[segs.length - 1] + (u.search ? u.search.slice(0, 18) : "") : (u.pathname || "/");
    } catch (_) {
      var s = String(url || "");
      var idx = s.lastIndexOf("/");
      return idx >= 0 ? (s.slice(idx + 1) || "/") : s;
    }
  }

  function installHooks() {
    if (W.console) {
      var levels = ["log", "info", "warn", "error", "debug"];
      for (var i = 0; i < levels.length; i++) {
        (function(lvl) {
          var orig = W.console[lvl];
          if (typeof orig !== "function") return;
          _origConsole[lvl] = orig;
          try {
            W.console[lvl] = function() {
              var st = "";
              try { st = (new Error()).stack || ""; } catch (_) {}
              try { pushConsole(lvl, arguments, st, ""); } catch (_) {}
              return orig.apply(W.console, arguments);
            };
          } catch (_) {}
        })(levels[i]);
      }
      if (typeof W.console.clear === "function") {
        var origClear = W.console.clear;
        _origConsole.clear = origClear;
        try {
          W.console.clear = function() {
            if (_preserveLog) {
              _consoleClearBlocked++;
              try { pushConsole("info", ["[Page called console.clear() — preserved by Fable DevTools]"], "", "console"); } catch (_) {}
              return;
            }
            _consoleBuf = [];
            return origClear.apply(W.console, arguments);
          };
        } catch (_) {}
      }
      _activeHooks.push("console");
    }

    _errHandler = function(ev) {
      var src = (ev && ev.filename ? shortUrlName(ev.filename) + ":" + (ev.lineno || 0) : "");
      pushConsole("error", [(ev && ev.message) || "Uncaught Error"], src, src);
    };
    _rejHandler = function(ev) {
      pushConsole("error", ["UnhandledPromiseRejection:", ev ? ev.reason : ""], "", "");
    };
    try {
      W.addEventListener("error", _errHandler);
      W.addEventListener("unhandledrejection", _rejHandler);
      _activeHooks.push("errors");
    } catch (_) {}

    if (typeof W.fetch === "function") {
      _origFetch = W.fetch;
      try {
        W.fetch = function(input, init) {
          var url = typeof input === "string" ? input : (input && input.url ? input.url : String(input));
          var method = (init && init.method) ? String(init.method).toUpperCase() : ((input && input.method) ? String(input.method).toUpperCase() : "GET");
          var startPerf = (typeof performance !== "undefined" && performance.now) ? performance.now() : 0;
          var t0 = _NDate.now();
          if (isBlockedUrl(url)) {
            pushNet({ ts: t0, startMs: _NMath.round(startPerf), kind: "fetch", method: method, url: url, name: shortUrlName(url), status: 0, blocked: true, durationMs: 0, size: 0, mime: "blocked", preview: "Blocked by Fable DevTools" });
            return Promise.reject(new TypeError("Blocked by DevTools rule: " + url));
          }
          for (var xbi = 0; xbi < _xhrBps.length; xbi++) {
            if (_xhrBps[xbi] && url.toLowerCase().indexOf(_xhrBps[xbi]) !== -1) {
              pushBpHit("xhr", method + " " + shortUrlName(url), url.slice(0, 120), (new Error()).stack || "");
              break;
            }
          }
          var p = _origFetch.apply(this, arguments);
          p.then(function(res) {
            var dt = _NDate.now() - t0;
            var mime = "";
            var sz = 0;
            try { mime = res.headers.get("content-type") || ""; sz = Number(res.headers.get("content-length") || 0) || 0; } catch (_) {}
            var entry = { ts: t0, startMs: _NMath.round(startPerf), kind: "fetch", method: method, url: url, name: shortUrlName(url), status: res.status || 0, blocked: false, durationMs: dt, size: sz, mime: mime, preview: "" };
            pushNet(entry);
            try {
              if (res.clone && /json|text|javascript|xml/i.test(mime)) {
                res.clone().text().then(function(txt) {
                  entry.size = entry.size || txt.length;
                  entry.preview = txt.slice(0, 260);
                }).catch(function() {});
              }
            } catch (_) {}
          }, function(err) {
            pushNet({ ts: t0, startMs: _NMath.round(startPerf), kind: "fetch", method: method, url: url, name: shortUrlName(url), status: 0, blocked: false, durationMs: _NDate.now() - t0, size: 0, mime: "error", preview: safeStr(err, 120) });
          });
          return p;
        };
        _activeHooks.push("fetch");
      } catch (_) {}
    }

    if (typeof W.XMLHttpRequest === "function" && W.XMLHttpRequest.prototype) {
      _origXhrOpen = W.XMLHttpRequest.prototype.open;
      _origXhrSend = W.XMLHttpRequest.prototype.send;
      var xhrMeta = new _NWMap();
      try {
        W.XMLHttpRequest.prototype.open = function(method, url) {
          xhrMeta.set(this, { method: String(method || "GET").toUpperCase(), url: String(url || ""), t0: _NDate.now(), startMs: _NMath.round((typeof performance !== "undefined" && performance.now) ? performance.now() : 0) });
          return _origXhrOpen.apply(this, arguments);
        };
        W.XMLHttpRequest.prototype.send = function() {
          var meta = xhrMeta.get(this) || { method: "GET", url: "", t0: _NDate.now(), startMs: 0 };
          meta.t0 = _NDate.now();
          if (isBlockedUrl(meta.url)) {
            pushNet({ ts: meta.t0, startMs: meta.startMs, kind: "xhr", method: meta.method, url: meta.url, name: shortUrlName(meta.url), status: 0, blocked: true, durationMs: 0, size: 0, mime: "blocked", preview: "Blocked by Fable DevTools" });
            throw new Error("Blocked by DevTools rule: " + meta.url);
          }
          var self = this;
          this.addEventListener("loadend", function() {
            var mime = "";
            var preview = "";
            var sz = 0;
            try {
              mime = self.getResponseHeader("content-type") || "";
              if (!self.responseType || self.responseType === "text") {
                var rt = String(self.responseText || "");
                sz = rt.length;
                preview = rt.slice(0, 260);
              }
            } catch (_) {}
            pushNet({ ts: meta.t0, startMs: meta.startMs, kind: "xhr", method: meta.method, url: meta.url, name: shortUrlName(meta.url), status: self.status || 0, blocked: false, durationMs: _NDate.now() - meta.t0, size: sz, mime: mime, preview: preview });
          }, { once: true });
          return _origXhrSend.apply(this, arguments);
        };
        _activeHooks.push("xhr");
      } catch (_) {}
    }

    if (typeof W.WebSocket === "function") {
      _origWebSocket = W.WebSocket;
      try {
        var WrappedWS = function(url, protocols) {
          var ws = protocols !== undefined ? new _origWebSocket(url, protocols) : new _origWebSocket(url);
          var wsUrl = String(url || "");
          var origSend = ws.send ? ws.send.bind(ws) : null;
          if (origSend) {
            ws.send = function(data) {
              try {
                if (_wsBuf.length >= 120) _wsBuf.shift();
                var str = typeof data === "string" ? data : (data && data.byteLength ? ("[Binary " + data.byteLength + "B]") : safeStr(data, 160));
                _wsBuf.push({ ts: _NDate.now(), url: wsUrl, dir: "out", size: str.length, preview: str.slice(0, 180) });
              } catch (_) {}
              return origSend(data);
            };
          }
          try {
            ws.addEventListener("message", function(ev) {
              try {
                if (_wsBuf.length >= 120) _wsBuf.shift();
                var d = ev && ev.data;
                var str = typeof d === "string" ? d : (d && d.byteLength ? ("[Binary " + d.byteLength + "B]") : safeStr(d, 160));
                _wsBuf.push({ ts: _NDate.now(), url: wsUrl, dir: "in", size: str.length, preview: str.slice(0, 180) });
              } catch (_) {}
            });
          } catch (_) {}
          return ws;
        };
        WrappedWS.prototype = _origWebSocket.prototype;
        WrappedWS.CONNECTING = _origWebSocket.CONNECTING;
        WrappedWS.OPEN = _origWebSocket.OPEN;
        WrappedWS.CLOSING = _origWebSocket.CLOSING;
        WrappedWS.CLOSED = _origWebSocket.CLOSED;
        W.WebSocket = WrappedWS;
        _activeHooks.push("websocket");
      } catch (_) {}
    }

    if (typeof PerformanceObserver === "function") {
      try {
        var ltObs = new PerformanceObserver(function(list) {
          var entries = list.getEntries();
          for (var i = 0; i < entries.length; i++) {
            if (_longTasks.length >= 60) _longTasks.shift();
            _longTasks.push({ start: _NMath.round(entries[i].startTime), dur: _NMath.round(entries[i].duration), name: String(entries[i].name || "self") });
          }
        });
        ltObs.observe({ entryTypes: ["longtask"] });
        _perfObservers.push(ltObs);
      } catch (_) {}
      try {
        var lsObs = new PerformanceObserver(function(list) {
          var entries = list.getEntries();
          for (var i = 0; i < entries.length; i++) {
            if (!entries[i].hadRecentInput) {
              _clsTotal += entries[i].value || 0;
              try {
                if (entries[i].sources && entries[i].sources.length) {
                  for (var si = 0; si < entries[i].sources.length && _clsNodes.length < 16; si++) {
                    var sn = entries[i].sources[si].node;
                    if (sn && sn.nodeType === 1) _clsNodes.push(getCssPath(sn));
                  }
                }
              } catch (_) {}
            }
          }
        });
        lsObs.observe({ type: "layout-shift", buffered: true });
        _perfObservers.push(lsObs);
      } catch (_) {}
    }
  }

  function assignNodeId(el) {
    if (!el || el.nodeType !== 1) return 0;
    var existing = _nodeIdMap.get(el);
    if (existing) return existing;
    var id = _nodeSeq++;
    _nodeIdMap.set(el, id);
    _idToNode.set(id, el);
    return id;
  }

  function pushSelectionHistory(el) {
    if (!el || el.nodeType !== 1) return;
    _selectedNode = el;
    var next = [el];
    for (var i = 0; i < _selHistory.length && next.length < 5; i++) {
      if (_selHistory[i] !== el) next.push(_selHistory[i]);
    }
    _selHistory = next;
  }

  function getCssPath(el) {
    if (!el || el.nodeType !== 1) return "";
    var parts = [];
    var cur = el;
    var guard = 0;
    while (cur && cur.nodeType === 1 && guard++ < 8) {
      var seg = (cur.tagName || "").toLowerCase();
      if (cur.id) {
        parts.unshift(seg + "#" + cur.id);
        break;
      }
      if (typeof cur.className === "string" && cur.className.trim()) {
        var c = cur.className.trim().split(/\s+/).filter(Boolean).slice(0, 2);
        if (c.length) seg += "." + c.join(".");
      }
      parts.unshift(seg);
      cur = cur.parentElement;
    }
    return parts.join(" > ");
  }

  function getAncestors(el) {
    var list = [];
    var cur = el;
    var guard = 0;
    while (cur && cur.nodeType === 1 && guard++ < 10) {
      var seg = (cur.tagName || "").toLowerCase();
      if (cur.id) seg += "#" + cur.id;
      else if (typeof cur.className === "string" && cur.className.trim()) {
        seg += "." + cur.className.trim().split(/\s+/).filter(Boolean).slice(0, 2).join(".");
      }
      list.unshift({ nodeId: assignNodeId(cur), label: seg });
      cur = cur.parentElement;
    }
    return list;
  }

  function resolvePath(pathStr) {
    var clean = String(pathStr || "").trim().replace(/^(window|globalThis|self)\./, "");
    if (!clean) return null;
    var segs = clean.split(".").filter(Boolean);
    if (!segs.length) return null;
    var obj = W;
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

  function makeConsoleHelpers() {
    return {
      ${'$'}: function(sel, root) { try { return (root || D).querySelector(sel); } catch (_) { return null; } },
      ${'$'}${'$'}: function(sel, root) { try { return _NArr.from((root || D).querySelectorAll(sel)); } catch (_) { return []; } },
      ${'$'}x: function(xp, root) {
        var out = [];
        try {
          var r = D.evaluate(xp, root || D, null, 7, null);
          for (var i = 0; i < r.snapshotLength; i++) out.push(r.snapshotItem(i));
        } catch (_) {}
        return out;
      },
      keys: function(o) { return o ? _origKeys(o) : []; },
      values: function(o) { return o ? _origKeys(o).map(function(k) { return o[k]; }) : []; },
      dir: function(o) { return safeStr(o, 600); },
      table: function(d) {
        try { return _NJSON.stringify(d, null, 2).slice(0, 700); } catch (_) { return safeStr(d, 500); }
      },
      clear: function() { _consoleBuf = []; return "Console cleared"; },
      copy: function(v) { _lastCopied = typeof v === "string" ? v : safeStr(v, 2000); return "Copied (" + _lastCopied.length + " chars)"; }
    };
  }

  // Safe Rebuild v2 / Deep Copy-on-Write Shadow Sandbox Preview:
  // Isolates JS objects, Arrays, Maps, Sets, DOM text/attrs/innerHTML/classList/style, Storage, Cookies, fetch/XHR/WebSocket.
  // GUARANTEES ZERO real page mutation!
  function runShadowPreview(code) {
    var diffs = [];
    var shadowLogs = [];
    var rebuiltPlan = [];
    var shadowProps = new _NMap();
    var shadowLs = snapshotStorageAll(typeof W.localStorage !== "undefined" ? W.localStorage : null);
    var shadowSs = snapshotStorageAll(typeof W.sessionStorage !== "undefined" ? W.sessionStorage : null);
    var shadowDomTexts = new _NWMap();
    var shadowDomHtml = new _NWMap();
    var shadowDomAttrs = new _NWMap();
    var shadowDomClasses = new _NWMap();
    var shadowDomStyles = new _NWMap();
    var shadowCookie = "";
    try { shadowCookie = String(D.cookie || ""); } catch (_) {}

    var shadowConsole = {
      log: function() { shadowLogs.push(_NArr.prototype.map.call(arguments, function(a) { return safeStr(a, 200); }).join(" ")); },
      info: function() { shadowLogs.push("[info] " + _NArr.prototype.map.call(arguments, function(a) { return safeStr(a, 200); }).join(" ")); },
      warn: function() { shadowLogs.push("[warn] " + _NArr.prototype.map.call(arguments, function(a) { return safeStr(a, 200); }).join(" ")); },
      error: function() { shadowLogs.push("[error] " + _NArr.prototype.map.call(arguments, function(a) { return safeStr(a, 200); }).join(" ")); },
      clear: function() { shadowLogs.push("[shadow console.clear()]"); }
    };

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
          rebuiltPlan.push({ kind: label, op: "set", target: ks, val: vs });
        },
        removeItem: function(k) {
          var ks = String(k);
          var prev = baseMap.has(ks) ? baseMap.get(ks) : "(unset)";
          baseMap.delete(ks);
          diffs.push({ kind: label, target: ks, before: safeStr(prev, 120), after: "(removed)" });
          rebuiltPlan.push({ kind: label, op: "remove", target: ks, val: "" });
        },
        clear: function() {
          diffs.push({ kind: label, target: "*", before: baseMap.size + " keys", after: "0 keys" });
          rebuiltPlan.push({ kind: label, op: "clear", target: "*", val: "" });
          baseMap.clear();
        }
      };
    }

    function getShadowClassSet(el) {
      if (shadowDomClasses.has(el)) return shadowDomClasses.get(el);
      var set = new _NSet();
      try {
        var raw = typeof el.className === "string" ? el.className.trim() : "";
        if (raw) raw.split(/\s+/).forEach(function(c) { if (c) set.add(c); });
      } catch (_) {}
      shadowDomClasses.set(el, set);
      return set;
    }

    function makeShadowClassList(el) {
      var p = getCssPath(el);
      function snapStr(s) { return _NArr.from(s).join(" "); }
      return {
        add: function() {
          var s = getShadowClassSet(el);
          var before = snapStr(s);
          for (var i = 0; i < arguments.length; i++) s.add(String(arguments[i]));
          var after = snapStr(s);
          if (before !== after) {
            diffs.push({ kind: "dom_class", target: p + ".classList", before: before, after: after });
            rebuiltPlan.push({ kind: "dom_class", op: "set", target: p, val: after });
          }
        },
        remove: function() {
          var s = getShadowClassSet(el);
          var before = snapStr(s);
          for (var i = 0; i < arguments.length; i++) s.delete(String(arguments[i]));
          var after = snapStr(s);
          if (before !== after) {
            diffs.push({ kind: "dom_class", target: p + ".classList", before: before, after: after });
            rebuiltPlan.push({ kind: "dom_class", op: "set", target: p, val: after });
          }
        },
        toggle: function(c, force) {
          var s = getShadowClassSet(el);
          var before = snapStr(s);
          var cs = String(c);
          var has = s.has(cs);
          var addIt = force !== undefined ? !!force : !has;
          if (addIt) s.add(cs); else s.delete(cs);
          var after = snapStr(s);
          if (before !== after) {
            diffs.push({ kind: "dom_class", target: p + ".classList", before: before, after: after });
            rebuiltPlan.push({ kind: "dom_class", op: "set", target: p, val: after });
          }
          return addIt;
        },
        contains: function(c) { return getShadowClassSet(el).has(String(c)); },
        toString: function() { return snapStr(getShadowClassSet(el)); }
      };
    }

    function makeShadowStyle(el) {
      if (!shadowDomStyles.has(el)) shadowDomStyles.set(el, new _NMap());
      var stMap = shadowDomStyles.get(el);
      var p = getCssPath(el);
      var realStyle = el.style || {};
      return new Proxy(realStyle, {
        get: function(t, prop) {
          if (prop === "setProperty") {
            return function(name, val) {
              var oldV = stMap.has(name) ? stMap.get(name) : (t.getPropertyValue ? t.getPropertyValue(name) : "");
              stMap.set(String(name), String(val));
              diffs.push({ kind: "dom_style", target: p + ".style." + name, before: safeStr(oldV, 80), after: safeStr(val, 80) });
              rebuiltPlan.push({ kind: "dom_style", op: "set", target: p, attr: String(name), val: String(val) });
            };
          }
          if (stMap.has(String(prop))) return stMap.get(String(prop));
          var v = t[prop];
          return typeof v === "function" ? v.bind(t) : v;
        },
        set: function(t, prop, val) {
          var k = String(prop);
          var oldV = stMap.has(k) ? stMap.get(k) : (t[k] || "");
          stMap.set(k, String(val));
          diffs.push({ kind: "dom_style", target: p + ".style." + k, before: safeStr(oldV, 80), after: safeStr(val, 80) });
          rebuiltPlan.push({ kind: "dom_style", op: "set", target: p, attr: k, val: String(val) });
          return true;
        }
      });
    }

    var wrappedCache = new _NWMap();
    function wrapShadowObj(target, pathPrefix) {
      if (!target || (typeof target !== "object" && typeof target !== "function")) return target;
      if (wrappedCache.has(target)) return wrappedCache.get(target);

      // Copy-on-Write shadow for Array
      if (_NArr.isArray(target)) {
        var arrClone = target.slice();
        var arrProxy = new Proxy(arrClone, {
          get: function(t, prop) {
            if (prop === "push" || prop === "pop" || prop === "shift" || prop === "unshift" || prop === "splice" || prop === "reverse" || prop === "sort") {
              return function() {
                var before = safeStr(t, 100);
                var ret = _NArr.prototype[prop].apply(t, arguments);
                diffs.push({ kind: "js_array", target: pathPrefix + "." + String(prop) + "()", before: before, after: safeStr(t, 100) });
                return ret;
              };
            }
            var v = t[prop];
            return typeof v === "function" ? v.bind(t) : v;
          },
          set: function(t, prop, val) {
            var before = t[prop];
            t[prop] = val;
            diffs.push({ kind: "js_array", target: pathPrefix + "[" + String(prop) + "]", before: safeStr(before, 80), after: safeStr(val, 80) });
            return true;
          }
        });
        wrappedCache.set(target, arrProxy);
        return arrProxy;
      }

      // Copy-on-Write shadow for Map
      if (target instanceof _NMap) {
        var mapClone = new _NMap(target);
        var mapProxy = {
          get size() { return mapClone.size; },
          get: function(k) { return mapClone.get(k); },
          has: function(k) { return mapClone.has(k); },
          keys: function() { return mapClone.keys(); },
          values: function() { return mapClone.values(); },
          entries: function() { return mapClone.entries(); },
          forEach: function(cb, ctx) { return mapClone.forEach(cb, ctx); },
          set: function(k, v) {
            var prev = mapClone.has(k) ? mapClone.get(k) : "(unset)";
            mapClone.set(k, v);
            diffs.push({ kind: "js_map", target: pathPrefix + ".set(" + safeStr(k, 40) + ")", before: safeStr(prev, 80), after: safeStr(v, 80) });
            return mapProxy;
          },
          delete: function(k) {
            var prev = mapClone.has(k) ? mapClone.get(k) : "(unset)";
            var ok = mapClone.delete(k);
            if (ok) diffs.push({ kind: "js_map", target: pathPrefix + ".delete(" + safeStr(k, 40) + ")", before: safeStr(prev, 80), after: "(deleted)" });
            return ok;
          },
          clear: function() {
            diffs.push({ kind: "js_map", target: pathPrefix + ".clear()", before: mapClone.size + " entries", after: "0 entries" });
            mapClone.clear();
          }
        };
        wrappedCache.set(target, mapProxy);
        return mapProxy;
      }

      // Copy-on-Write shadow for Set
      if (target instanceof _NSet) {
        var setClone = new _NSet(target);
        var setProxy = {
          get size() { return setClone.size; },
          has: function(v) { return setClone.has(v); },
          values: function() { return setClone.values(); },
          forEach: function(cb, ctx) { return setClone.forEach(cb, ctx); },
          add: function(v) {
            if (!setClone.has(v)) {
              setClone.add(v);
              diffs.push({ kind: "js_set", target: pathPrefix + ".add()", before: "(absent)", after: safeStr(v, 80) });
            }
            return setProxy;
          },
          delete: function(v) {
            var ok = setClone.delete(v);
            if (ok) diffs.push({ kind: "js_set", target: pathPrefix + ".delete()", before: safeStr(v, 80), after: "(deleted)" });
            return ok;
          },
          clear: function() {
            diffs.push({ kind: "js_set", target: pathPrefix + ".clear()", before: setClone.size + " items", after: "0 items" });
            setClone.clear();
          }
        };
        wrappedCache.set(target, setProxy);
        return setProxy;
      }

      var localEdits = new _NMap();
      var proxy = new Proxy(target, {
        get: function(t, prop, recv) {
          if (localEdits.has(prop)) return localEdits.get(prop);
          if (typeof Node !== "undefined" && t instanceof Node) {
            if (prop === "textContent" && shadowDomTexts.has(t)) return shadowDomTexts.get(t);
            if (prop === "innerHTML" && shadowDomHtml.has(t)) return shadowDomHtml.get(t);
            if (prop === "style") return makeShadowStyle(t);
            if (prop === "classList") return makeShadowClassList(t);
            if (prop === "className" && shadowDomClasses.has(t)) return _NArr.from(shadowDomClasses.get(t)).join(" ");
            if (prop === "getAttribute") {
              return function(attr) {
                var am = shadowDomAttrs.get(t);
                if (am && am.has(String(attr))) return am.get(String(attr));
                return t.getAttribute ? t.getAttribute(attr) : null;
              };
            }
            if (prop === "setAttribute") {
              return function(attr, val) {
                var oldA = t.getAttribute ? t.getAttribute(attr) : null;
                if (!shadowDomAttrs.has(t)) shadowDomAttrs.set(t, new _NMap());
                shadowDomAttrs.get(t).set(String(attr), String(val));
                var p = getCssPath(t);
                diffs.push({ kind: "dom_attr", target: p + "[" + attr + "]", before: safeStr(oldA, 80), after: safeStr(val, 80) });
                rebuiltPlan.push({ kind: "dom_attr", op: "set", target: p, attr: String(attr), val: String(val) });
              };
            }
            if (prop === "removeAttribute") {
              return function(attr) {
                var oldA = t.getAttribute ? t.getAttribute(attr) : null;
                if (!shadowDomAttrs.has(t)) shadowDomAttrs.set(t, new _NMap());
                shadowDomAttrs.get(t).set(String(attr), null);
                var p = getCssPath(t);
                diffs.push({ kind: "dom_attr", target: p + "[" + attr + "]", before: safeStr(oldA, 80), after: "(removed)" });
                rebuiltPlan.push({ kind: "dom_attr", op: "remove", target: p, attr: String(attr), val: "" });
              };
            }
            if (prop === "remove") {
              return function() {
                var p = getCssPath(t);
                diffs.push({ kind: "dom_tree", target: p + ".remove()", before: safeStr(t, 80), after: "(removed in shadow)" });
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
          if (typeof Node !== "undefined" && t instanceof Node && (prop === "textContent" || prop === "innerHTML" || prop === "className")) {
            var p = getCssPath(t);
            if (prop === "textContent") shadowDomTexts.set(t, String(val));
            if (prop === "innerHTML") shadowDomHtml.set(t, String(val));
            if (prop === "className") shadowDomClasses.set(t, new _NSet(String(val).trim().split(/\s+/).filter(Boolean)));
            diffs.push({ kind: prop === "className" ? "dom_class" : "dom_text", target: p + "." + String(prop), before: safeStr(prev, 100), after: safeStr(val, 100) });
            rebuiltPlan.push({ kind: prop === "className" ? "dom_class" : "dom_text", op: "set", target: p, val: String(val) });
          } else {
            diffs.push({ kind: "js", target: fullP, before: safeStr(prev, 120), after: safeStr(val, 120) });
            rebuiltPlan.push({ kind: "js", op: "set", target: fullP, val: safeStr(val, 240), rawType: typeof val, rawNum: typeof val === "number" ? val : null, rawBool: typeof val === "boolean" ? val : null });
          }
          return true;
        }
      });
      wrappedCache.set(target, proxy);
      return proxy;
    }

    function ShadowXHR() {
      this._m = "GET";
      this._u = "";
      this.status = 0;
      this.responseText = "";
    }
    ShadowXHR.prototype.open = function(m, u) { this._m = String(m || "GET"); this._u = String(u || ""); };
    ShadowXHR.prototype.setRequestHeader = function() {};
    ShadowXHR.prototype.send = function() {
      diffs.push({ kind: "network", target: "XHR " + this._m + " " + this._u, before: "(no request)", after: "INTERCEPTED in Safe Rebuild Shadow" });
    };

    function ShadowWS(u) {
      this.url = String(u || "");
      this.readyState = 3;
      diffs.push({ kind: "network", target: "WS " + this.url, before: "(no socket)", after: "INTERCEPTED in Safe Rebuild Shadow" });
    }
    ShadowWS.prototype.send = function() {};
    ShadowWS.prototype.close = function() {};

    var shadowDoc = new Proxy(D, {
      get: function(t, prop) {
        if (prop === "cookie") return shadowCookie;
        if (prop === "body" || prop === "documentElement" || prop === "head") {
          var b = t[prop];
          return b ? wrapShadowObj(b, getCssPath(b) || String(prop)) : b;
        }
        if (prop === "querySelector" || prop === "getElementById") {
          return function(arg) {
            var el = t[prop](arg);
            return el ? wrapShadowObj(el, getCssPath(el) || String(arg)) : null;
          };
        }
        if (prop === "querySelectorAll") {
          return function(arg) {
            var els = _NArr.from(t.querySelectorAll(arg));
            return els.map(function(el) { return wrapShadowObj(el, getCssPath(el)); });
          };
        }
        var v = t[prop];
        return typeof v === "function" ? v.bind(t) : v;
      },
      set: function(t, prop, val) {
        if (prop === "cookie") {
          diffs.push({ kind: "cookie", target: "document.cookie", before: safeStr(shadowCookie, 80), after: safeStr(val, 80) });
          shadowCookie = String(val);
          return true;
        }
        diffs.push({ kind: "dom", target: "document." + String(prop), before: safeStr(t[prop], 80), after: safeStr(val, 80) });
        return true;
      }
    });

    var shadowWin = new Proxy(W, {
      get: function(t, prop) {
        if (prop === "window" || prop === "globalThis" || prop === "self") return shadowWin;
        if (prop === "document") return shadowDoc;
        if (prop === "console") return shadowConsole;
        if (prop === "localStorage") return makeShadowStorage(shadowLs, "localStorage");
        if (prop === "sessionStorage") return makeShadowStorage(shadowSs, "sessionStorage");
        if (prop === "XMLHttpRequest") return ShadowXHR;
        if (prop === "WebSocket") return ShadowWS;
        if (prop === "fetch") {
          return function(u) {
            diffs.push({ kind: "network", target: String(u), before: "(no request)", after: "INTERCEPTED in Safe Rebuild Shadow" });
            return Promise.resolve({ ok: false, status: 0, text: function() { return Promise.resolve(""); }, json: function() { return Promise.resolve({}); } });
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
        rebuiltPlan.push({ kind: "js", op: "set", target: String(prop), val: safeStr(val, 240), rawType: typeof val, rawNum: typeof val === "number" ? val : null, rawBool: typeof val === "boolean" ? val : null });
        return true;
      },
      has: function(t, prop) {
        return shadowProps.has(prop) || (prop in t);
      }
    });

    var shadowSelected = _selectedNode ? wrapShadowObj(_selectedNode, getCssPath(_selectedNode)) : null;
    try {
      function wrapShTail(body) {
        var tr = body.replace(/;\s*$/, "");
        var ls = tr.lastIndexOf(";");
        if (ls > 0) {
          var hd = tr.slice(0, ls + 1);
          var tl = tr.slice(ls + 1).trim();
          if (tl && !/^(var|let|const|if|for|while|switch|try|throw|return|function|class)\b/.test(tl)) {
            return hd + " return (" + tl + ");";
          }
        }
        return body;
      }
      var fn;
      try {
        fn = new _NFunc("window", "self", "globalThis", "document", "console", "localStorage", "sessionStorage", "fetch", "XMLHttpRequest", "WebSocket", "${'$'}0", "${'$'}_", "${'$'}", "${'$'}${'$'}",
          "with(window){ return (function(){ return (" + code + "); })(); }");
      } catch (_syn) {
        try {
          fn = new _NFunc("window", "self", "globalThis", "document", "console", "localStorage", "sessionStorage", "fetch", "XMLHttpRequest", "WebSocket", "${'$'}0", "${'$'}_", "${'$'}", "${'$'}${'$'}",
            "with(window){ return (function(){" + wrapShTail(code) + "})(); }");
        } catch (_syn2) {
          fn = new _NFunc("window", "self", "globalThis", "document", "console", "localStorage", "sessionStorage", "fetch", "XMLHttpRequest", "WebSocket", "${'$'}0", "${'$'}_", "${'$'}", "${'$'}${'$'}",
            "with(window){ return (function(){" + code + "})(); }");
        }
      }
      var out = fn(
        shadowWin, shadowWin, shadowWin, shadowDoc, shadowConsole,
        makeShadowStorage(shadowLs, "localStorage"),
        makeShadowStorage(shadowSs, "sessionStorage"),
        shadowWin.fetch, ShadowXHR, ShadowWS, shadowSelected, _lastResult,
        function(sel) { return shadowDoc.querySelector(sel); },
        function(sel) { return shadowDoc.querySelectorAll(sel); }
      );
      return {
        ok: true,
        mode: "preview",
        result: safeStr(out, 600),
        shadowLogs: shadowLogs.slice(0, 20),
        diffs: diffs,
        rebuiltPlan: rebuiltPlan.slice(0, 30),
        realStateUntouched: true
      };
    } catch (err) {
      return {
        ok: false,
        mode: "preview",
        error: safeStr(err, 400),
        shadowLogs: shadowLogs.slice(0, 20),
        diffs: diffs,
        rebuiltPlan: rebuiltPlan.slice(0, 30),
        realStateUntouched: true
      };
    }
  }

  function evalWithFullJs(code, readOnly) {
    var helpers = makeConsoleHelpers();
    var hasTopAwait = /\bawait\b/.test(code) && !/^\s*async\b/.test(code);
    var devConsole = {
      log: function() { pushConsole("log", arguments, "", "console"); if (_origConsole.log) try { _origConsole.log.apply(W.console, arguments); } catch (_) {} },
      info: function() { pushConsole("info", arguments, "", "console"); if (_origConsole.info) try { _origConsole.info.apply(W.console, arguments); } catch (_) {} },
      warn: function() { pushConsole("warn", arguments, "", "console"); if (_origConsole.warn) try { _origConsole.warn.apply(W.console, arguments); } catch (_) {} },
      error: function() { pushConsole("error", arguments, "", "console"); if (_origConsole.error) try { _origConsole.error.apply(W.console, arguments); } catch (_) {} },
      debug: function() { pushConsole("debug", arguments, "", "console"); if (_origConsole.debug) try { _origConsole.debug.apply(W.console, arguments); } catch (_) {} },
      clear: function() { _consoleBuf = []; }
    };
    var argNames = ["window", "document", "__fdtCon", "${'$'}0", "${'$'}1", "${'$'}2", "${'$'}3", "${'$'}4", "${'$'}_", "${'$'}", "${'$'}${'$'}", "${'$'}x", "keys", "values", "dir", "table", "clear", "copy"];
    var argVals = [
      W, D, devConsole,
      _selHistory[0] || _selectedNode, _selHistory[1] || null, _selHistory[2] || null, _selHistory[3] || null, _selHistory[4] || null,
      _lastResult, helpers.${'$'}, helpers.${'$'}${'$'}, helpers.${'$'}x, helpers.keys, helpers.values, helpers.dir, helpers.table, helpers.clear, helpers.copy
    ];
    function wrapMultiStmt(body) {
      var trimmed = body.replace(/;\s*$/, "");
      var lastSemi = trimmed.lastIndexOf(";");
      if (lastSemi > 0) {
        var head = trimmed.slice(0, lastSemi + 1);
        var tail = trimmed.slice(lastSemi + 1).trim();
        if (tail && !/^(var|let|const|if|for|while|switch|try|throw|return|function|class)\b/.test(tail)) {
          return head + " return (" + tail + ");";
        }
      }
      return body;
    }
    var fn;
    if (hasTopAwait) {
      try {
        fn = _NFunc.apply(null, argNames.concat(["with(window){ return (async function(console){ return (" + code + "); })(__fdtCon); }"]));
      } catch (_s1) {
        try {
          fn = _NFunc.apply(null, argNames.concat(["with(window){ return (async function(console){ " + wrapMultiStmt(code) + " })(__fdtCon); }"]));
        } catch (_s1b) {
          fn = _NFunc.apply(null, argNames.concat(["with(window){ return (async function(console){ " + code + " })(__fdtCon); }"]));
        }
      }
    } else {
      try {
        fn = _NFunc.apply(null, argNames.concat(["with(window){ return (function(console){ return (" + code + "); })(__fdtCon); }"]));
      } catch (_s2) {
        try {
          fn = _NFunc.apply(null, argNames.concat(["with(window){ return (function(console){ " + wrapMultiStmt(code) + " })(__fdtCon); }"]));
        } catch (_s2b) {
          fn = _NFunc.apply(null, argNames.concat(["with(window){ return (function(console){ " + code + " })(__fdtCon); }"]));
        }
      }
    }
    var out = fn.apply(W, argVals);
    if (out && typeof out.then === "function") {
      var aid = "async_" + (_asyncSeq++);
      out.then(function(resolved) {
        _lastResult = resolved;
        pushConsole("info", ["[Promise " + aid + " resolved]", resolved], "", "console");
      }, function(rej) {
        pushConsole("error", ["[Promise " + aid + " rejected]", rej], "", "console");
      });
      return { value: "Promise {<pending> " + aid + "} (resolved value will appear in Console)", isPromise: true };
    }
    _lastResult = out;
    return { value: safeStr(out, 800), isPromise: false };
  }

  function runConsoleExec(cmd) {
    var code = String(cmd.code || "").trim();
    var mode = String(cmd.mode || "observe");
    if (!code) return { ok: false, error: "empty_code" };
    _lastCopied = "";

    if (mode === "preview" || mode === "rebuild") {
      return runShadowPreview(code);
    }

    if (mode === "observe") {
      if (/(?:[^=!<>]=[^=]|\+\+|--|\.setItem\s*\(|\.removeItem\s*\(|\.clear\s*\(|\.setAttribute\s*\(|\.removeAttribute\s*\(|\.classList\.(?:add|remove|toggle|replace)\s*\(|\.remove\s*\(|\.appendChild\s*\(|\.innerHTML\s*=|\.textContent\s*=|\.style\.[A-Za-z]+\s*=|document\.cookie\s*=|\beval\s*\(|\bFunction\s*\(|\bfetch\s*\(|\bXMLHttpRequest\b|\bWebSocket\b)/i.test(code)) {
        return { ok: false, blocked: true, mode: "observe", error: "Blocked in Observe (read-only) mode. Use Safe Rebuild or Approve & Run." };
      }
      try {
        var ev = evalWithFullJs(code, true);
        return { ok: true, mode: "observe", result: ev.value, copied: _lastCopied, diffs: [], txId: "" };
      } catch (err) {
        return { ok: false, mode: "observe", error: safeStr(err, 400) };
      }
    }

    // mode === "commit": transactional snapshot + isolated execution + 1-tap rollback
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
    var preLs = snapshotStorageAll(typeof W.localStorage !== "undefined" ? W.localStorage : null);
    var preSs = snapshotStorageAll(typeof W.sessionStorage !== "undefined" ? W.sessionStorage : null);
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

    var evalResult = "";
    var evalErr = null;
    try {
      var ev2 = evalWithFullJs(code, false);
      evalResult = ev2.value;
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
    diffStorage(preLs, typeof W.localStorage !== "undefined" ? W.localStorage : null, "localStorage", diffs, rollbackOps);
    diffStorage(preSs, typeof W.sessionStorage !== "undefined" ? W.sessionStorage : null, "sessionStorage", diffs, rollbackOps);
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
    return { ok: true, mode: "commit", result: evalResult, copied: _lastCopied, diffs: diffs, txId: txId, rollbackAvailable: rollbackOps.length > 0 };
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
        } else if (op.kind === "localStorage" && typeof W.localStorage !== "undefined") {
          if (op.existed) W.localStorage.setItem(op.key, op.oldVal);
          else W.localStorage.removeItem(op.key);
          restored++;
        } else if (op.kind === "sessionStorage" && typeof W.sessionStorage !== "undefined") {
          if (op.existed) W.sessionStorage.setItem(op.key, op.oldVal);
          else W.sessionStorage.removeItem(op.key);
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

  function runRollbackAll() {
    var ids = _NArr.from(_txStore.keys()).reverse();
    var totalRestored = 0;
    var count = 0;
    for (var i = 0; i < ids.length; i++) {
      var r = runRollback(ids[i]);
      if (r && r.ok) { totalRestored += (r.restored || 0); count++; }
    }
    return { ok: true, rolledBackCount: count, restored: totalRestored };
  }

  function attrsSummary(el) {
    var arr = [];
    if (el && el.attributes) {
      for (var i = 0; i < el.attributes.length && arr.length < 4; i++) {
        var a = el.attributes[i];
        arr.push({ k: a.name, v: String(a.value || "").slice(0, 48) });
      }
    }
    return arr;
  }

  function handleDomTree(cmd) {
    var q = String(cmd.query || "").trim();
    var maxNodes = _NMath.min(cmd.maxNodes || 160, 280);
    var items = [];
    var doctype = "";
    try {
      if (D.doctype && D.doctype.name) doctype = "<!DOCTYPE " + D.doctype.name + ">";
    } catch (_) {}
    if (q) {
      var matched = [];
      try { matched = _NArr.from(D.querySelectorAll(q)).slice(0, maxNodes); } catch (_) {}
      if (!matched.length) {
        var ql = q.toLowerCase();
        var all = D.querySelectorAll ? D.querySelectorAll("*") : [];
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
          attrs: attrsSummary(e),
          text: e.children && e.children.length === 0 ? (e.textContent || "").trim().slice(0, 80) : "",
          childCount: e.children ? e.children.length : 0,
          path: getCssPath(e)
        });
      }
      return { ok: true, doctype: doctype, count: items.length, nodes: items };
    }
    var root = D.documentElement || D.body;
    if (!root) return { ok: true, doctype: doctype, count: 0, nodes: [] };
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
        attrs: attrsSummary(el2),
        text: el2.children && el2.children.length === 0 ? (el2.textContent || "").trim().slice(0, 80) : "",
        childCount: el2.children ? el2.children.length : 0,
        path: getCssPath(el2)
      });
      if (cur.depth < 8 && el2.children) {
        for (var ci = el2.children.length - 1; ci >= 0; ci--) {
          stack.push({ el: el2.children[ci], depth: cur.depth + 1 });
        }
      }
    }
    return { ok: true, doctype: doctype, count: items.length, nodes: items };
  }

  function extractMatchedCssRules(el) {
    var rules = [];
    try {
      if (el.style && el.style.length > 0) {
        var inlineDecls = [];
        for (var si = 0; si < el.style.length && inlineDecls.length < 24; si++) {
          var prop = el.style[si];
          inlineDecls.push({ k: prop, v: el.style.getPropertyValue(prop) });
        }
        if (inlineDecls.length) rules.push({ selector: "element.style", source: "inline", decls: inlineDecls });
      }
    } catch (_) {}
    try {
      var sheets = D.styleSheets || [];
      for (var i = 0; i < sheets.length && rules.length < 18; i++) {
        var sh = sheets[i];
        var src = sh.href ? shortUrlName(sh.href) : "<style>";
        var cssRules;
        try { cssRules = sh.cssRules || sh.rules; } catch (_) { continue; }
        if (!cssRules) continue;
        for (var j = 0; j < cssRules.length && rules.length < 18; j++) {
          var r = cssRules[j];
          if (!r || !r.selectorText || !r.style) continue;
          var matched = false;
          try { matched = el.matches ? el.matches(r.selectorText) : false; } catch (_) {}
          if (!matched) continue;
          var decls = [];
          for (var di = 0; di < r.style.length && decls.length < 20; di++) {
            var p = r.style[di];
            decls.push({ k: p, v: r.style.getPropertyValue(p) });
          }
          if (decls.length) {
            rules.push({ selector: String(r.selectorText).slice(0, 80), source: src + ":" + (j + 1), decls: decls });
          }
        }
      }
    } catch (_) {}
    return rules;
  }

  function handleDomInspect(cmd) {
    var el = cmd.nodeId ? _idToNode.get(Number(cmd.nodeId)) : null;
    if (!el && cmd.selector) {
      try { el = D.querySelector(String(cmd.selector)); } catch (_) {}
    }
    if (!el || el.nodeType !== 1) return { ok: false, error: "node_not_found" };
    pushSelectionHistory(el);
    var nid = assignNodeId(el);
    var attrs = [];
    if (el.attributes) {
      for (var i = 0; i < el.attributes.length; i++) {
        attrs.push({ k: el.attributes[i].name, v: String(el.attributes[i].value).slice(0, 200) });
      }
    }
    var cs = null;
    try { cs = W.getComputedStyle ? W.getComputedStyle(el) : null; } catch (_) {}
    var styleKeys = ["display", "position", "width", "height", "color", "backgroundColor", "fontSize", "fontFamily", "lineHeight", "margin", "padding", "zIndex", "opacity", "overflow", "flexDirection", "justifyContent", "alignItems", "transform", "pointerEvents"];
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
    var classes = (typeof el.className === "string" && el.className.trim()) ? el.className.trim().split(/\s+/).filter(Boolean) : [];

    return {
      ok: true,
      nodeId: nid,
      tag: (el.tagName || "").toLowerCase(),
      path: getCssPath(el),
      ancestors: getAncestors(el),
      classes: classes,
      text: (el.textContent || "").trim().slice(0, 300),
      attrs: attrs,
      styles: styles,
      matchedRules: extractMatchedCssRules(el),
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
      if (el.style) {
        var sk = String(cmd.key || "");
        var sv = String(cmd.val || "");
        if (!sv) el.style.removeProperty(sk);
        else el.style.setProperty(sk, sv);
      }
      ops.push({ kind: "dom_attr", el: el, attr: "style", existed: existedS, oldVal: oldS });
    } else if (cmd.editKind === "toggle_class") {
      var oldC = el.getAttribute("class");
      var existedC = el.hasAttribute("class");
      if (el.classList && cmd.key) el.classList.toggle(String(cmd.key));
      ops.push({ kind: "dom_attr", el: el, attr: "class", existed: existedC, oldVal: oldC });
    }
    var txId = "tx_" + (_txSeq++);
    _txStore.set(txId, { id: txId, ts: _NDate.now(), code: "DOM " + cmd.editKind + " " + (cmd.key || ""), ops: ops });
    return { ok: true, txId: txId };
  }

  function stopPicker() {
    _pickerActive = false;
    if (_pickerMoveHandler) { D.removeEventListener("pointermove", _pickerMoveHandler, true); _pickerMoveHandler = null; }
    if (_pickerClickHandler) { D.removeEventListener("click", _pickerClickHandler, true); _pickerClickHandler = null; }
    if (_pickerOverlay && _pickerOverlay.parentNode) { _pickerOverlay.parentNode.removeChild(_pickerOverlay); }
    _pickerOverlay = null;
  }

  function startPicker() {
    stopPicker();
    _pickerActive = true;
    try {
      var ov = D.createElement("div");
      ov.style.cssText = "position:fixed;pointer-events:none;z-index:2147483647;border:2px solid #4C8DF6;background:rgba(76,141,246,0.18);top:0;left:0;width:0;height:0;box-sizing:border-box;";
      (D.documentElement || D.body).appendChild(ov);
      _pickerOverlay = ov;
      _pickerMoveHandler = function(ev) {
        var t = ev.target;
        if (!t || t === _pickerOverlay || !t.getBoundingClientRect) return;
""".trimIndent()

    private val JS_PART_2 = """
        var r = t.getBoundingClientRect();
        ov.style.left = r.left + "px"; ov.style.top = r.top + "px";
        ov.style.width = r.width + "px"; ov.style.height = r.height + "px";
      };
      _pickerClickHandler = function(ev) {
        ev.preventDefault(); ev.stopPropagation();
        var t = ev.target;
        if (t && t.nodeType === 1 && t !== _pickerOverlay) {
          pushSelectionHistory(t);
          assignNodeId(t);
        }
        stopPicker();
      };
      D.addEventListener("pointermove", _pickerMoveHandler, true);
      D.addEventListener("click", _pickerClickHandler, true);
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
        var navs = performance.getEntriesByType("navigation") || [];
        if (navs.length && navs[0].name && !seenUrls.has(navs[0].name)) {
          seenUrls.add(navs[0].name);
          items.unshift({
            ts: 0, startMs: 0, kind: "document", method: "GET",
            url: navs[0].name, name: shortUrlName(navs[0].name),
            status: navs[0].responseStatus || 200, blocked: false,
            durationMs: _NMath.max(1, _NMath.round(navs[0].duration || 0)),
            size: navs[0].transferSize || navs[0].encodedBodySize || 0,
            mime: "text/html", preview: ""
          });
        }
        var res = performance.getEntriesByType("resource") || [];
        for (var i = 0; i < res.length && items.length < 220; i++) {
          var r = res[i];
          if (!r || !r.name || seenUrls.has(r.name)) continue;
          seenUrls.add(r.name);
          items.push({
            ts: _NMath.round(r.startTime || 0),
            startMs: _NMath.round(r.startTime || 0),
            kind: r.initiatorType || "res",
            method: "GET",
            url: r.name,
            name: shortUrlName(r.name),
            status: r.responseStatus || 200,
            blocked: false,
            durationMs: _NMath.max(1, _NMath.round(r.duration || 0)),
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
      var docHtml = D.documentElement ? String(D.documentElement.outerHTML || "") : "";
      items.push({
        id: "doc#0",
        kind: "document",
        url: (W.location && W.location.href) ? W.location.href : "(index)",
        folder: (W.location && W.location.host) ? W.location.host : "page",
        name: "(index)",
        size: docHtml.length,
        preview: docHtml.slice(0, 6000)
      });
      var scripts = D.querySelectorAll ? D.querySelectorAll("script") : [];
      for (var i = 0; i < scripts.length && items.length < 120; i++) {
        var s = scripts[i];
        var src = s.src || "";
        var txt = src ? "" : (s.textContent || "");
        var folder = "inline";
        var nm = "inline-script-" + i + ".js";
        if (src) {
          try {
            var u = new URL(src, W.location ? W.location.href : "http://localhost/");
            var segs = u.pathname.split("/").filter(Boolean);
            nm = segs.length ? segs[segs.length - 1] : "script.js";
            folder = u.host + (segs.length > 1 ? "/" + segs.slice(0, -1).join("/") : "");
          } catch (_) { nm = shortUrlName(src); }
        }
        items.push({ id: "script#" + i, kind: src ? "script" : "inline-js", url: src || nm, folder: folder, name: nm, size: txt.length, preview: txt.slice(0, 6000) });
      }
      var links = D.querySelectorAll ? D.querySelectorAll('link[rel="stylesheet"], style') : [];
      for (var j = 0; j < links.length && items.length < 180; j++) {
        var l = links[j];
        var href = l.href || "";
        var css = href ? "" : (l.textContent || "");
        var cFolder = "inline";
        var cNm = "inline-style-" + j + ".css";
        if (href) {
          try {
            var u2 = new URL(href, W.location ? W.location.href : "http://localhost/");
            var segs2 = u2.pathname.split("/").filter(Boolean);
            cNm = segs2.length ? segs2[segs2.length - 1] : "style.css";
            cFolder = u2.host + (segs2.length > 1 ? "/" + segs2.slice(0, -1).join("/") : "");
          } catch (_) { cNm = shortUrlName(href); }
        }
        items.push({ id: "css#" + j, kind: href ? "stylesheet" : "inline-css", url: href || cNm, folder: cFolder, name: cNm, size: css.length, preview: css.slice(0, 6000) });
      }
    } catch (_) {}
    for (var si = 0; si < items.length; si++) {
      if (!items[si].preview && _sourceCache.has(items[si].url)) {
        var cachedTxt = _sourceCache.get(items[si].url);
        items[si].preview = cachedTxt.slice(0, 8000);
        items[si].size = cachedTxt.length;
      }
      if (items[si].preview && items[si].preview.indexOf("sourceMappingURL=data:") !== -1) {
        tryDecodeInlineSourceMap(items[si].preview, items[si].url);
      }
    }
    for (var smi = 0; smi < _sourceMapFiles.length && items.length < 210; smi++) {
      items.push(_sourceMapFiles[smi]);
    }
    return { ok: true, count: items.length, items: items };
  }

  function handleStorageSnapshot() {
    var ls = [], ss = [], cookies = [];
    try {
      if (typeof W.localStorage !== "undefined") {
        for (var i = 0; i < _NMath.min(W.localStorage.length, 140); i++) {
          var k = W.localStorage.key(i);
          if (k !== null) ls.push({ k: k, v: String(W.localStorage.getItem(k) || "").slice(0, 400) });
        }
      }
    } catch (_) {}
    try {
      if (typeof W.sessionStorage !== "undefined") {
        for (var j = 0; j < _NMath.min(W.sessionStorage.length, 140); j++) {
          var k2 = W.sessionStorage.key(j);
          if (k2 !== null) ss.push({ k: k2, v: String(W.sessionStorage.getItem(k2) || "").slice(0, 400) });
        }
      }
    } catch (_) {}
    try {
      var rawC = D.cookie || "";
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
      var ml = D.querySelector ? D.querySelector('link[rel="manifest"]') : null;
      if (ml && ml.href) manifest = ml.href;
    } catch (_) {}
    var swSupported = typeof navigator !== "undefined" && "serviceWorker" in navigator;
    var swController = (swSupported && navigator.serviceWorker && navigator.serviceWorker.controller) ? String(navigator.serviceWorker.controller.scriptURL || "active") : "";
    var cacheSupported = typeof W.caches !== "undefined";
    return {
      ok: true,
      localStorage: ls,
      sessionStorage: ss,
      cookies: cookies,
      manifest: manifest,
      swSupported: swSupported,
      swController: swController,
      cacheSupported: cacheSupported,
      origin: (W.location && W.location.origin) ? W.location.origin : ""
    };
  }

  function handleStorageEdit(cmd) {
    var store = cmd.store === "sessionStorage" ? W.sessionStorage : W.localStorage;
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
    var q = [{ obj: W, depth: 0, path: "window" }];
    var retainers = [];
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
          if (o.isConnected === false) { detachedDom++; if (retainers.length < 14) retainers.push((cur.path || "window") + " -> " + cname + " (detached)"); }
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
              if (av && typeof av === "object" && !visited.has(av)) q.push({ obj: av, depth: cur.depth + 1, path: (cur.path || "window") + "[" + ai + "]" });
            } catch (_) {}
          }
        } else if (o instanceof _NMap) {
          var mc = 0;
          try {
            o.forEach(function(mv) {
              if (mc++ < 64 && mv && typeof mv === "object" && !visited.has(mv)) q.push({ obj: mv, depth: cur.depth + 1, path: (cur.path || "window") + ".MapVal" });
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
              if (v && typeof v === "object" && !visited.has(v)) q.push({ obj: v, depth: cur.depth + 1, path: (cur.path || "window") + "." + k });
            } catch (_) {}
          }
        }
      }
    }

    var domNodes = 0;
    try { domNodes = D.querySelectorAll ? D.querySelectorAll("*").length : 0; } catch (_) {}
    var jsUsed = 0, jsTotal = 0, jsLimit = 0;
    try {
      if (typeof performance !== "undefined" && performance.memory) {
        jsUsed = performance.memory.usedJSHeapSize || 0;
        jsTotal = performance.memory.totalJSHeapSize || 0;
        jsLimit = performance.memory.jsHeapSizeLimit || 0;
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
      jsHeapLimit: jsLimit,
      retainers: retainers,
      ctors: ctors
    };
  }

  function handlePerfSnapshot() {
    var nav = null;
    var events = [];
    var bottomUp = [];
    try {
      var navs = performance.getEntriesByType ? performance.getEntriesByType("navigation") : [];
      if (navs && navs.length) {
        var n = navs[0];
        nav = {
          ttfbMs: _NMath.max(0, _NMath.round(n.responseStart - n.requestStart)),
          dclMs: _NMath.max(0, _NMath.round(n.domContentLoadedEventEnd)),
          loadMs: _NMath.max(0, _NMath.round(n.loadEventEnd)),
          transferBytes: n.transferSize || 0
        };
        events.push({ tsMs: 0, type: "nav", name: "Document Navigation", durMs: nav.loadMs || nav.dclMs });
        if (nav.dclMs > 0) events.push({ tsMs: nav.dclMs, type: "dom", name: "DOMContentLoaded", durMs: 1 });
      }
    } catch (_) {}
    var fcpMs = 0;
    try {
      var paints = performance.getEntriesByType ? performance.getEntriesByType("paint") : [];
      for (var i = 0; i < paints.length; i++) {
        events.push({ tsMs: _NMath.round(paints[i].startTime), type: "paint", name: paints[i].name, durMs: 1 });
        if (paints[i].name === "first-contentful-paint") fcpMs = _NMath.round(paints[i].startTime);
      }
    } catch (_) {}
    var tbtMs = 0;
    for (var lt = 0; lt < _longTasks.length; lt++) {
      var over = _longTasks[lt].dur - 50;
      if (over > 0) tbtMs += over;
      bottomUp.push({ name: "Long Task (" + _longTasks[lt].name + ")", kind: "task", selfMs: _longTasks[lt].dur, totalMs: _longTasks[lt].dur });
      events.push({ tsMs: _longTasks[lt].start, type: "task", name: "Long Task", durMs: _longTasks[lt].dur });
    }
    try {
      var res = performance.getEntriesByType ? performance.getEntriesByType("resource") : [];
      var sortedRes = _NArr.from(res).sort(function(a, b) { return (b.duration || 0) - (a.duration || 0); }).slice(0, 12);
      for (var ri = 0; ri < sortedRes.length; ri++) {
        var r = sortedRes[ri];
        var dMs = _NMath.round(r.duration || 0);
        bottomUp.push({ name: shortUrlName(r.name), kind: r.initiatorType || "res", selfMs: dMs, totalMs: dMs });
        events.push({ tsMs: _NMath.round(r.startTime || 0), type: "net", name: shortUrlName(r.name), durMs: dMs });
      }
    } catch (_) {}
    bottomUp.sort(function(a, b) { return b.totalMs - a.totalMs; });
    events.sort(function(a, b) { return a.tsMs - b.tsMs; });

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
      tbtMs: tbtMs,
      cls: _NMath.round(_clsTotal * 1000) / 1000,
      longTaskCount: _longTasks.length,
      longTasks: _longTasks.slice(-10),
      fps: fps,
      avgFrameMs: avgFrame,
      p95FrameMs: p95Frame,
      frameSamples: _perfFrames.length,
      frameHistory: _perfFrames.slice(-72).map(function(x) { return _NMath.round(x * 10) / 10; }),
      jankFrames: _perfFrames.filter(function(f) { return f > 16.7; }).length,
      severeJankFrames: _perfFrames.filter(function(f) { return f > 50.0; }).length,
      clsNodes: _clsNodes.slice(0, 8),
      profileSamples: bottomUp.slice(0, 16).map(function(b) { return { n: b.name, k: b.kind, ms: b.totalMs }; }),
      bottomUp: bottomUp.slice(0, 14),
      events: events.slice(0, 24)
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
      var els = D.querySelectorAll ? D.querySelectorAll("canvas") : [];
      for (var i = 0; i < _NMath.min(els.length, 24); i++) {
        canvases.push({ id: els[i].id || ("canvas#" + i), w: els[i].width || 0, h: els[i].height || 0, path: getCssPath(els[i]) });
      }
    } catch (_) {}
    var webgl = { available: false, vendor: "", renderer: "", version: "", maxTex: 0, extCount: 0 };
    try {
      var tc = D.createElement ? D.createElement("canvas") : null;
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
    var curKeys = _origKeys(W);
    var ownNames = _origOwnNames(W);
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
      var metas = D.querySelectorAll ? D.querySelectorAll('meta[http-equiv="Content-Security-Policy"]') : [];
      for (var i = 0; i < metas.length; i++) cspMetas.push(String(metas[i].content || "").slice(0, 200));
    } catch (_) {}
    try {
      var ifs = D.querySelectorAll ? D.querySelectorAll("iframe") : [];
      for (var j = 0; j < _NMath.min(ifs.length, 30); j++) {
        var f = ifs[j];
        var same = false;
        try { same = !!f.contentDocument; } catch (_) {}
        iframes.push({ src: String(f.src || "about:blank").slice(0, 140), sameOrigin: same, sandbox: String(f.getAttribute("sandbox") || "") });
      }
    } catch (_) {}
    try {
      if (W.location && W.location.protocol === "https:" && performance.getEntriesByType) {
        var rs = performance.getEntriesByType("resource") || [];
        for (var k = 0; k < rs.length; k++) {
          if (String(rs[k].name || "").indexOf("http://") === 0) mixedCount++;
        }
      }
    } catch (_) {}
    return {
      ok: true,
      origin: (W.location && W.location.origin) ? W.location.origin : "",
      host: (W.location && W.location.hostname) ? W.location.hostname : "",
      protocol: (W.location && W.location.protocol) ? W.location.protocol : "",
      isSecureContext: !!W.isSecureContext,
      crossOriginIsolated: !!W.crossOriginIsolated,
      referrer: String(D.referrer || "").slice(0, 120),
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
      var domCount = D.querySelectorAll ? D.querySelectorAll("*").length : 0;
      if (domCount > 1500) { perfScore -= 20; issues.push({ cat: "Performance", sev: "warn", msg: "Large DOM size (" + domCount + " nodes)" }); }
      if (_longTasks.length > 3) { perfScore -= 15; issues.push({ cat: "Performance", sev: "warn", msg: _longTasks.length + " long main-thread tasks detected" }); }
      if (_clsTotal > 0.1) { perfScore -= 15; issues.push({ cat: "Performance", sev: "warn", msg: "Cumulative Layout Shift is " + (_NMath.round(_clsTotal * 1000) / 1000) }); }

      var imgs = D.querySelectorAll ? D.querySelectorAll("img") : [];
      var noAlt = 0;
      for (var i = 0; i < imgs.length; i++) { if (!imgs[i].getAttribute("alt")) noAlt++; }
      if (noAlt > 0) { a11yScore -= _NMath.min(35, noAlt * 7); issues.push({ cat: "Accessibility", sev: "warn", msg: noAlt + " image(s) missing alt text" }); }
      if (D.documentElement && !D.documentElement.getAttribute("lang")) {
        a11yScore -= 10; issues.push({ cat: "Accessibility", sev: "info", msg: "<html> is missing a lang attribute" });
      }
      var errCount = _consoleBuf.filter(function(x) { return x.level === "error"; }).length;
      if (errCount > 0) { bpScore -= _NMath.min(30, errCount * 10); issues.push({ cat: "Best Practices", sev: "error", msg: errCount + " console error(s) logged" }); }
      if (W.location && W.location.protocol !== "https:" && W.location.hostname !== "127.0.0.1" && W.location.hostname !== "localhost") {
        bpScore -= 25; issues.push({ cat: "Best Practices", sev: "error", msg: "Page served over insecure HTTP" });
      }
      if (!D.title || !D.title.trim()) { seoScore -= 20; issues.push({ cat: "SEO", sev: "warn", msg: "Missing document <title>" }); }
      var vp = D.querySelector ? D.querySelector('meta[name="viewport"]') : null;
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

  function handleInsightsRun() {
    var insights = [];
    try {
      var perf = handlePerfSnapshot();
      if (perf.tbtMs > 50 || perf.longTaskCount > 0) {
        insights.push({ sev: perf.tbtMs > 200 ? "error" : "warn", title: "Main-thread blocking (" + perf.tbtMs + " ms TBT)", metric: perf.longTaskCount + " long tasks", detail: "Break long JavaScript tasks (>50ms) into smaller chunks or defer non-critical work." });
      }
      var domCount = D.querySelectorAll ? D.querySelectorAll("*").length : 0;
      if (domCount > 800) {
        insights.push({ sev: domCount > 1500 ? "warn" : "info", title: "DOM tree depth & size", metric: domCount + " nodes", detail: "Keep DOM size lean to reduce style recalculation and mobile layout cost." });
      }
      var blockingScripts = 0;
      var headScripts = D.querySelectorAll ? D.querySelectorAll("head script[src]:not([async]):not([defer])") : [];
      blockingScripts = headScripts.length;
      if (blockingScripts > 0) {
        insights.push({ sev: "warn", title: "Render-blocking scripts in <head>", metric: blockingScripts + " script(s)", detail: "Add defer or async to non-critical scripts in <head> to improve FCP." });
      }
      var imgs = D.querySelectorAll ? D.querySelectorAll("img") : [];
      var unsized = 0;
      for (var i = 0; i < imgs.length; i++) {
        if (!imgs[i].getAttribute("width") || !imgs[i].getAttribute("height")) unsized++;
      }
      if (unsized > 0) {
        insights.push({ sev: "warn", title: "Unsized images risk layout shift", metric: unsized + " img(s)", detail: "Set explicit width and height attributes to prevent Cumulative Layout Shift (CLS)." });
      }
      if (perf.nav && perf.nav.ttfbMs > 400) {
        insights.push({ sev: "warn", title: "Slow server response (TTFB)", metric: perf.nav.ttfbMs + " ms", detail: "Initial document TTFB exceeded 400ms." });
      }
      if (perf.bottomUp && perf.bottomUp.length > 0 && perf.bottomUp[0].totalMs > 150) {
        insights.push({ sev: "info", title: "Heaviest resource: " + perf.bottomUp[0].name, metric: perf.bottomUp[0].totalMs + " ms", detail: "Consider caching, compression, or lazy-loading the slowest asset." });
      }
      if (!insights.length) {
        insights.push({ sev: "ok", title: "Page performance looks healthy", metric: "TBT " + perf.tbtMs + " ms · DOM " + domCount, detail: "No critical render-blocking or main-thread bottlenecks detected on this page." });
      }
    } catch (_) {}
    return { ok: true, insights: insights };
  }

  function handleIssuesRun() {
    var items = [];
    try {
      var depNodes = D.querySelectorAll ? D.querySelectorAll("font, center, marquee, blink, frameset") : [];
      if (depNodes.length > 0) {
        items.push({ sev: "error", count: depNodes.length, title: "Avoid using deprecated HTML elements", detail: depNodes.length + " legacy tag(s) (<font>/<center>/<marquee>) detected." });
      }
      var errs = _consoleBuf.filter(function(x) { return x.level === "error"; });
      if (errs.length > 0) {
        items.push({ sev: "error", count: errs.length, title: "Console runtime errors detected", detail: errs[0].text.slice(0, 140) });
      }
      var failedNet = _netBuf.filter(function(x) { return !x.blocked && (x.status === 0 || x.status >= 400); });
      if (failedNet.length > 0) {
        items.push({ sev: "error", count: failedNet.length, title: "Failed network resource requests", detail: failedNet[0].name + " (" + failedNet[0].status + ")" });
      }
      var imgs = D.querySelectorAll ? D.querySelectorAll("img") : [];
      var noSize = 0, noAlt = 0;
      for (var i = 0; i < imgs.length; i++) {
        if (!imgs[i].getAttribute("width") || !imgs[i].getAttribute("height")) noSize++;
        if (!imgs[i].getAttribute("alt")) noAlt++;
      }
      if (noSize > 0) {
        items.push({ sev: "warn", count: noSize, title: "Image elements do not have explicit width and height", detail: "Add width and height attributes to prevent layout shifts." });
      }
      if (noAlt > 0) {
        items.push({ sev: "warn", count: noAlt, title: "Image elements missing alt attributes", detail: "Provide descriptive alt text for screen readers and accessibility." });
      }
      var fontFaceMissingSwap = 0;
      try {
        var sheets = D.styleSheets || [];
        for (var si = 0; si < sheets.length; si++) {
          var rs;
          try { rs = sheets[si].cssRules; } catch (_) { continue; }
          if (!rs) continue;
          for (var ri = 0; ri < rs.length; ri++) {
            if (rs[ri].type === 5 && rs[ri].style && !rs[ri].style.fontDisplay) fontFaceMissingSwap++;
          }
        }
      } catch (_) {}
      if (fontFaceMissingSwap > 0) {
        items.push({ sev: "info", count: fontFaceMissingSwap, title: "Ensure text remains visible during webfont load", detail: fontFaceMissingSwap + " @font-face rule(s) without font-display: swap." });
      }
      if (W.location && W.location.protocol !== "https:" && W.location.hostname !== "127.0.0.1" && W.location.hostname !== "localhost") {
        items.push({ sev: "error", count: 1, title: "Page loaded over unencrypted HTTP", detail: "Switch to HTTPS to protect cookies, storage, and transport integrity." });
      }
      var csp = D.querySelectorAll ? D.querySelectorAll('meta[http-equiv="Content-Security-Policy"]').length : 0;
      if (csp === 0) {
        items.push({ sev: "info", count: 1, title: "No meta Content-Security-Policy detected", detail: "Note: CSP may still be sent via HTTP response headers." });
      }
    } catch (_) {}
    return { ok: true, count: items.length, issues: items };
  }

  function handleCapabilitiesInspect() {
    var caps = [
      { name: "Full Modern JS (ES2024 + async/await)", status: "Supported" },
      { name: "WebAssembly", status: typeof WebAssembly !== "undefined" ? "Supported" : "Not supported on this device" },
      { name: "WebGL / WebGL2", status: handleGraphicsInspect().webgl.available ? "Supported" : "Not supported on this device" },
      { name: "WebGPU", status: (typeof navigator !== "undefined" && !!navigator.gpu) ? "Supported" : "Not supported on this device" },
      { name: "performance.memory JS Heap", status: (typeof performance !== "undefined" && !!performance.memory) ? "Supported" : "Limited (GeckoView: C++20 VmRSS + walked graph)" },
      { name: "Desktop CDP / Native Breakpoints", status: "Not supported on this device (mobile WebView/GeckoView)" },
      { name: "Desktop WebUSB / WebSerial / WebHID", status: (typeof navigator !== "undefined" && (navigator.usb || navigator.serial || navigator.hid)) ? "Supported" : "Not supported on this device" }
    ];
    return { ok: true, capabilities: caps };
  }

  function stopRecorder() {
    _recActive = false;
    if (_recClickHandler) { D.removeEventListener("click", _recClickHandler, true); _recClickHandler = null; }
    if (_recInputHandler) { D.removeEventListener("change", _recInputHandler, true); _recInputHandler = null; }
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
    D.addEventListener("click", _recClickHandler, true);
    D.addEventListener("change", _recInputHandler, true);
    return { ok: true, recording: true, steps: [] };
  }

  function replayRecorder(steps) {
    var list = _NArr.isArray(steps) ? steps : _recSteps;
    var ran = 0, failed = 0;
    for (var i = 0; i < list.length; i++) {
      var st = list[i];
      try {
        var el = D.querySelector(st.selector);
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


  function pushBpHit(kind, target, detail, stackStr) {
    if (_bpHits.length >= 60) _bpHits.shift();
    _bpHits.push({
      ts: _NDate.now(),
      kind: kind,
      target: String(target || "").slice(0, 80),
      detail: String(detail || "").slice(0, 180),
      stack: String(stackStr || "").split("\n").slice(1, 5).join(" | ").slice(0, 240)
    });
  }

  function handleContextsList() {
    var list = [{ idx: 0, label: "top (" + ((W.location && W.location.host) || "page") + ")", sameOrigin: true }];
    try {
      var ifs = D.querySelectorAll ? D.querySelectorAll("iframe") : [];
      for (var i = 0; i < ifs.length && list.length < 16; i++) {
        var same = false;
        var lbl = "iframe#" + i;
        try {
          if (ifs[i].contentWindow && ifs[i].contentDocument) {
            same = true;
            lbl = "iframe#" + i + " (" + shortUrlName(ifs[i].src || ifs[i].contentWindow.location.href || "about:blank") + ")";
          }
        } catch (_) {}
        if (same) list.push({ idx: i + 1, label: lbl, sameOrigin: true });
      }
    } catch (_) {}
    return { ok: true, contexts: list };
  }

  function handleConsoleComplete(cmd) {
    var expr = String(cmd.prefix || "").trim();
    var out = [];
    try {
      var lastDot = expr.lastIndexOf(".");
      var baseObj = W;
      var needle = expr;
      if (lastDot >= 0) {
        var basePath = expr.slice(0, lastDot);
        needle = expr.slice(lastDot + 1);
        var parts = basePath.split(".").filter(Boolean);
        for (var i = 0; i < parts.length; i++) {
          if (parts[i] === "${'$'}0") baseObj = _selectedNode;
          else if (parts[i] === "window" || parts[i] === "globalThis") baseObj = W;
          else if (parts[i] === "document") baseObj = D;
          else baseObj = baseObj ? baseObj[parts[i]] : null;
        }
      }
      if (baseObj && (typeof baseObj === "object" || typeof baseObj === "function")) {
        var seen = new _NSet();
        var cur = baseObj;
        var depth = 0;
        var nl = needle.toLowerCase();
        while (cur && depth++ < 3 && out.length < 16) {
          var names = [];
          try { names = _origOwnNames(cur); } catch (_) {}
          for (var j = 0; j < names.length && out.length < 16; j++) {
            var nm = names[j];
            if (seen.has(nm) || nm.indexOf("__") === 0) continue;
            if (!nl || nm.toLowerCase().indexOf(nl) === 0) {
              seen.add(nm);
              out.push(lastDot >= 0 ? (expr.slice(0, lastDot + 1) + nm) : nm);
            }
          }
          try { cur = _NObj.getPrototypeOf(cur); } catch (_) { cur = null; }
        }
      }
    } catch (_) {}
    return { ok: true, completions: out };
  }

  function tryDecodeInlineSourceMap(codeText, parentUrl) {
    try {
      var m = String(codeText || "").match(/\/\/[#@]\s*sourceMappingURL=data:application\/json[^,]*;base64,([A-Za-z0-9+/=]+)/);
      if (!m || !m[1] || typeof atob !== "function") return;
      var parsed = _NJSON.parse(atob(m[1]));
      if (parsed && _NArr.isArray(parsed.sources) && _NArr.isArray(parsed.sourcesContent)) {
        for (var i = 0; i < parsed.sources.length && _sourceMapFiles.length < 24; i++) {
          var sName = String(parsed.sources[i] || ("src_" + i));
          var sBody = String(parsed.sourcesContent[i] || "");
          if (sBody) {
            _sourceMapFiles.push({
              id: "map#" + _sourceMapFiles.length,
              kind: "sourcemap",
              url: parentUrl + " -> " + sName,
              folder: "sourcemap",
              name: shortUrlName(sName),
              size: sBody.length,
              preview: sBody.slice(0, 8000)
            });
          }
        }
      }
    } catch (_) {}
  }

  function handleSourcesFetch(cmd) {
    var url = String(cmd.url || "").trim();
    if (!url || !/^https?:/i.test(url)) return { ok: false, error: "invalid_url" };
    if (_sourceCache.has(url)) {
      var cached = _sourceCache.get(url);
      return { ok: true, url: url, fetched: true, size: cached.length, preview: cached.slice(0, 12000) };
    }
    try {
      var fn = _origFetch || W.fetch;
      if (typeof fn === "function") {
        fn.call(W, url, { cache: "force-cache", credentials: "same-origin" })
          .then(function(r) { return r.ok ? r.text() : ""; })
          .then(function(txt) {
            if (txt) {
              _sourceCache.set(url, txt.slice(0, 64000));
              tryDecodeInlineSourceMap(txt, url);
            }
          })
          .catch(function() {});
      }
    } catch (_) {}
    return { ok: true, url: url, fetched: false, pending: true };
  }

  function handleSourcesSearch(cmd) {
    var q = String(cmd.query || "").trim().toLowerCase();
    if (!q) return { ok: true, matches: [] };
    var matches = [];
    var list = handleSourcesList().items || [];
    for (var i = 0; i < list.length && matches.length < 30; i++) {
      var item = list[i];
      var text = _sourceCache.get(item.url) || item.preview || "";
      if (!text) continue;
      var lines = text.split("\n");
      for (var li = 0; li < lines.length && matches.length < 30; li++) {
        if (lines[li].toLowerCase().indexOf(q) !== -1) {
          matches.push({ file: item.name || item.url, line: li + 1, snippet: lines[li].trim().slice(0, 110) });
        }
      }
    }
    return { ok: true, matches: matches };
  }

  function handleDebugWatchEval(cmd) {
    if (_NArr.isArray(cmd.watches)) _watches = cmd.watches.slice(0, 20);
    var out = [];
    for (var i = 0; i < _watches.length; i++) {
      var expr = String(_watches[i] || "").trim();
      if (!expr) continue;
      try {
        var ev = evalWithFullJs(expr, true);
        out.push({ expr: expr, value: ev.value, ok: true });
      } catch (err) {
        out.push({ expr: expr, value: safeStr(err, 120), ok: false });
      }
    }
    return { ok: true, watches: out };
  }

  function handleDebugBpAdd(cmd) {
    var kind = String(cmd.kind || "fn");
    var target = String(cmd.target || "").trim();
    var cond = String(cmd.condition || "").trim();
    if (!target) return { ok: false, error: "empty_target" };
    if (kind === "xhr") {
      var pat = target.toLowerCase();
      if (_xhrBps.indexOf(pat) === -1) _xhrBps.push(pat);
      return { ok: true, kind: "xhr", target: pat };
    }
    if (kind === "dom") {
      try {
        var el = D.querySelector(target);
        if (!el) return { ok: false, error: "dom_target_not_found" };
        var obs = new MutationObserver(function(muts) {
          for (var i = 0; i < muts.length; i++) {
            pushBpHit("dom", target, muts[i].type + (muts[i].attributeName ? ("[" + muts[i].attributeName + "]") : ""), "");
          }
        });
        obs.observe(el, { attributes: true, childList: true, subtree: true, characterData: true });
        _domBpObs.push({ target: target, obs: obs });
        return { ok: true, kind: "dom", target: target };
      } catch (e) { return { ok: false, error: safeStr(e, 120) }; }
    }
    if (kind === "event") {
      var evName = target.toLowerCase();
      var handler = function(ev) {
        var tPath = ev && ev.target && ev.target.nodeType === 1 ? getCssPath(ev.target) : evName;
        pushBpHit("event", evName, tPath, "");
      };
      D.addEventListener(evName, handler, true);
      _eventBps.push({ target: evName, fn: handler });
      return { ok: true, kind: "event", target: evName };
    }
    // kind === "fn": wrap function path with optional condition + call stack + timing
    if (_fnBps.has(target)) return { ok: true, kind: "fn", target: target, alreadySet: true };
    var resolved = resolvePath(target);
    if (!resolved || typeof resolved.parent[resolved.key] !== "function") {
      return { ok: false, error: "function_not_found:" + target };
    }
    var origFn = resolved.parent[resolved.key];
    var condFn = null;
    if (cond) {
      try { condFn = new _NFunc("args", "return !!(" + cond + ");"); } catch (_) {}
    }
    var wrapped = function() {
      var argsArr = _NArr.prototype.slice.call(arguments);
      var shouldLog = true;
      if (condFn) { try { shouldLog = !!condFn(argsArr); } catch (_) { shouldLog = false; } }
      var t0 = (typeof performance !== "undefined" && performance.now) ? performance.now() : _NDate.now();
      var ret = origFn.apply(this, arguments);
      var dt = _NMath.round((((typeof performance !== "undefined" && performance.now) ? performance.now() : _NDate.now()) - t0) * 10) / 10;
      if (shouldLog) {
        pushBpHit("fn", target, "args=" + safeStr(argsArr, 80) + " -> " + safeStr(ret, 60) + " (" + dt + "ms)", (new Error()).stack || "");
      }
      return ret;
    };
    try {
      resolved.parent[resolved.key] = wrapped;
      _fnBps.set(target, { parent: resolved.parent, key: resolved.key, orig: origFn, cond: cond });
      return { ok: true, kind: "fn", target: target };
    } catch (e) {
      return { ok: false, error: safeStr(e, 120) };
    }
  }

  function clearAllBreakpoints() {
    _fnBps.forEach(function(rec) {
      try { rec.parent[rec.key] = rec.orig; } catch (_) {}
    });
    _fnBps.clear();
    _xhrBps = [];
    for (var i = 0; i < _domBpObs.length; i++) { try { _domBpObs[i].obs.disconnect(); } catch (_) {} }
    _domBpObs = [];
    for (var j = 0; j < _eventBps.length; j++) { try { D.removeEventListener(_eventBps[j].target, _eventBps[j].fn, true); } catch (_) {} }
    _eventBps = [];
    return { ok: true };
  }

  function handleDebugState() {
    var active = [];
    _fnBps.forEach(function(rec, k) { active.push({ kind: "fn", target: k, cond: rec.cond || "" }); });
    for (var i = 0; i < _xhrBps.length; i++) active.push({ kind: "xhr", target: _xhrBps[i], cond: "" });
    for (var j = 0; j < _domBpObs.length; j++) active.push({ kind: "dom", target: _domBpObs[j].target, cond: "" });
    for (var k = 0; k < _eventBps.length; k++) active.push({ kind: "event", target: _eventBps[k].target, cond: "" });
    return { ok: true, breakpoints: active, hits: _bpHits.slice(-30) };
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
      try { W.console[k] = _origConsole[k]; } catch (_) {}
    }
    if (_errHandler) { try { W.removeEventListener("error", _errHandler); } catch (_) {} }
    if (_rejHandler) { try { W.removeEventListener("unhandledrejection", _rejHandler); } catch (_) {} }
    if (typeof _origFetch === "function") { try { W.fetch = _origFetch; } catch (_) {} }
    if (_origXhrOpen) { try { W.XMLHttpRequest.prototype.open = _origXhrOpen; } catch (_) {} }
    if (_origXhrSend) { try { W.XMLHttpRequest.prototype.send = _origXhrSend; } catch (_) {} }
    if (_origWebSocket) { try { W.WebSocket = _origWebSocket; } catch (_) {} }
    clearAllBreakpoints();
    _wsBuf = [];
    _bpHits = [];
    _sourceCache.clear();
    _sourceMapFiles = [];
    _origRemEvt(CH, onCommand);
    _consoleBuf = [];
    _netBuf = [];
    _txStore.clear();
    _idToNode.clear();
    _selectedNode = null;
    _selHistory = [];
    return { ok: true, destroyed: true };
  }

  function handleCmd(cmd) {
    var op = cmd && cmd.op ? String(cmd.op) : "";
    switch (op) {
      case "ping": return { ok: true, attachedAt: _attachedAt, url: (W.location && W.location.href) || "", title: D.title || "", isolatedFallback: W !== window };
      case "console_drain": { var c = _consoleBuf.slice(); return { ok: true, count: c.length, logs: c }; }
      case "console_clear": { _consoleBuf = []; return { ok: true }; }
      case "console_exec": return runConsoleExec(cmd);
      case "console_rollback": return runRollback(String(cmd.txId || ""));
      case "console_rollback_all": return runRollbackAll();
      case "console_preserve_log": {
        if (typeof cmd.enabled === "boolean") _preserveLog = cmd.enabled;
        return { ok: true, preserveLog: _preserveLog, blockedClears: _consoleClearBlocked };
      }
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
      case "insights_run": return handleInsightsRun();
      case "issues_run": return handleIssuesRun();
      case "capabilities_inspect": return handleCapabilitiesInspect();
      case "recorder_start": return startRecorder();
      case "recorder_stop": return stopRecorder();
      case "recorder_drain": return { ok: true, recording: _recActive, steps: _recSteps.slice() };
      case "recorder_replay": return replayRecorder(cmd.steps);
      case "contexts_list": return handleContextsList();
      case "console_complete": return handleConsoleComplete(cmd);
      case "ws_drain": return { ok: true, count: _wsBuf.length, frames: _wsBuf.slice(-80) };
      case "sources_fetch": return handleSourcesFetch(cmd);
      case "sources_search": return handleSourcesSearch(cmd);
      case "debug_watch_eval": return handleDebugWatchEval(cmd);
      case "debug_bp_add": return handleDebugBpAdd(cmd);
      case "debug_bp_clear": return clearAllBreakpoints();
      case "debug_state": return handleDebugState();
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
      var CtorCE = _NCustomEvent || CustomEvent; _origDispatch(new CtorCE(CH + "_ret", { detail: _NJSON.stringify(reply) }));
    } catch (_) {}
  }

  installHooks();
  _origAddEvt(CH, onCommand);
})(__DT_CH_ARG__);
""".trimIndent()
}
