# Fable Browser v79-devtools-l4-mcp-1

- Base: `v78-devtools-1to1-2` (`feb3e46`, Build `#141` PASS)
- Version: `v79-devtools-l4-mcp-1` (`v1.79.0`, `versionCode 72`)
- Changes:
  1. **Dust.tt MCP OAuth 2.1 Fix**: Full RFC 9728 / RFC 8414 / RFC 7591 DCR / PKCE S256 / RFC 8707 `resource` parameter / local loopback `127.0.0.1:<port>/callback` + 307/308 redirect preservation + non-blocking line-by-line SSE Streamable HTTP + Dust Global (`https://dust.tt/mcp`) & EU (`https://eu.dust.tt/mcp`) presets + `FableApp.kt` auth launcher + `McpSessionManagerTest` E2E test.
  2. **Ultra-Compact Mobile DevTools UI**: Single 30dp Chrome top tab bar with pinned never-clipped controls, slim 24dp footer, tighter default Bottom Split (`0.46f`) and Floating Window (`0.88x0.48`), compact pills/inputs freeing ~40% more vertical content area.
  3. **Level 2++ / Level 3 / Level 4 Upgrades**:
     - Console Autocomplete, Iframe Context Enumeration, WebSocket Frame Capture (`WS` filter), External Source Fetch + Inline Source Maps + Cross-File Search.
     - Interactive Page Debugger (Function/Conditional, XHR/Fetch, DOM Mutation, Event Breakpoints + Watch Expressions + Call Stack hits).
     - Level 3 Native GeckoView Mozilla RDP Client (`GeckoRdpClient.kt` + on-demand `EngineManager.setRemoteDebuggingEnabled`).
     - Level 4 Native C++20 Engine Diagnostics (`/proc/self/smaps_rollup` PSS/Private Dirty/Shared/Swap + `/proc/self/stat` CPU/faults + `/proc/self/task` live thread groups + C++20 Flame Profile aggregator + Heap Retainers & Leak Score).
- `:local-bloxd` untouched (`FABLE-APPLY-APP`).
