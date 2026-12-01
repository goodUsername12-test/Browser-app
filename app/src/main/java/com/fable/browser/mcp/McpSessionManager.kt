package com.fable.browser.mcp

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

object McpSessionManager {
    data class Tool(
        val name: String,
        val description: String,
        val inputSchema: String,
        val builtIn: Boolean = false
    )

    data class ClickMarker(
        val x: Float,
        val y: Float,
        val label: String,
        val timestampMs: Long = SystemClock.uptimeMillis()
    )

    data class State(
        val endpoint: String = "https://dust.tt/mcp",
        val connected: Boolean = false,
        val connecting: Boolean = false,
        val awaitingOAuth: Boolean = false,
        val paused: Boolean = false,
        val showLiveHud: Boolean = true,
        val automaticAuth: Boolean = true,
        val customHeaders: Boolean = false,
        val customHeaderText: String = "",
        val expiresAtMs: Long? = null,
        val remainingMinutes: Int = 0,
        val sessionId: String = "",
        val oauthAccountNote: String = "",
        val status: String = "Disconnected",
        val currentAction: String = "Idle",
        val lastClick: ClickMarker? = null,
        val tools: List<Tool> = emptyList(),
        val activity: List<String> = emptyList()
    )

    interface BrowserController {
        fun currentUrl(): String
        fun currentTitle(): String
        fun navigate(url: String)
        fun reload()
        fun goBack()
        fun goForward()
        fun openNewTab(url: String?, incognito: Boolean)
        fun closeActiveTab()
        fun listTabsSummary(): String
        fun activeBlinkWebView(): WebView?
        fun activeRootView(): View?
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val _state = MutableStateFlow(State(tools = builtInTools()))
    val state: StateFlow<State> = _state.asStateFlow()
    private var expiryJob: Job? = null
    private var connectJob: Job? = null
    private var requestId = 0
    private val SUPPORTED_PROTOCOL_VERSIONS = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
    @Volatile private var protocolVersion = "2025-06-18"
    @Volatile private var mcpSessionIdHeader: String? = null
    @Volatile private var controllerRef: BrowserController? = null
    @Volatile private var authUrlLauncher: ((String) -> Unit)? = null

    // OAuth 2.1 + PKCE + RFC 8707 resource token state (kept in memory for session)
    @Volatile private var oauthAccessToken: String? = null
    @Volatile private var oauthRefreshToken: String? = null
    @Volatile private var oauthTokenEndpoint: String? = null
    @Volatile private var oauthClientId: String? = null
    @Volatile private var oauthResourceUrl: String? = null
    @Volatile private var oauthEndpointOrigin: String? = null
    @Volatile private var activeCallbackServer: ServerSocket? = null

    fun bindBrowserController(controller: BrowserController?) {
        controllerRef = controller
    }

    fun setAuthUrlLauncher(launcher: ((String) -> Unit)?) {
        authUrlLauncher = launcher
    }

    fun setShowLiveHud(show: Boolean) {
        _state.value = _state.value.copy(showLiveHud = show)
    }

    fun setCustomHeaderText(value: String) {
        _state.value = _state.value.copy(customHeaderText = value)
    }

    fun togglePause() {
        val next = !_state.value.paused
        val msg = if (next) "Paused AI / MCP execution" else "Resumed AI / MCP execution"
        _state.value = _state.value.copy(
            paused = next,
            currentAction = if (next) "Paused" else "Ready",
            status = msg,
            activity = appendLog(msg)
        )
    }

    private fun nowStamp(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    private fun appendLog(entry: String): List<String> =
        (_state.value.activity + "[${nowStamp()}] $entry").takeLast(100)

    internal fun normalizeEndpointUrl(rawInput: String): Pair<String, String?> {
        val raw = rawInput.trim().ifBlank { "local://fable-mcp" }
        if (raw.startsWith("local://", true) || raw.equals("local", true)) {
            return "local://fable-mcp" to null
        }
        val fixedScheme = if (!raw.startsWith("http://", true) && !raw.startsWith("https://", true) &&
            (raw.contains("dust.tt", true) || raw.contains("."))
        ) "https://$raw" else raw

        val lower = fixedScheme.lowercase(Locale.US).trimEnd('/')
        return when {
            lower == "https://dust.tt" || lower == "https://app.dust.tt" || lower == "https://dust.tt/api/mcp" || lower == "https://app.dust.tt/api/mcp" ->
                "https://dust.tt/mcp" to "Normalized Dust MCP URL to https://dust.tt/mcp"
            lower == "https://eu.dust.tt" || lower == "https://eu.dust.tt/api/mcp" ->
                "https://eu.dust.tt/mcp" to "Normalized Dust EU MCP URL to https://eu.dust.tt/mcp"
            else -> fixedScheme to null
        }
    }

    fun builtInTools(): List<Tool> = listOf(
        Tool("browser_navigate", "Navigate the active Fable tab to a URL or search query. Args: {\"url\":\"https://bloxd.io\"}", "{\"type\":\"object\",\"properties\":{\"url\":{\"type\":\"string\"}}}", true),
        Tool("browser_read_page", "Read the active tab URL, title, visible text summary, and interactive buttons/inputs.", "{\"type\":\"object\",\"properties\":{}}", true),
        Tool("browser_click", "Click a DOM selector or screen coordinates (x, y) in the active tab with a live visual marker.", "{\"type\":\"object\",\"properties\":{\"selector\":{\"type\":\"string\"},\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"}}}", true),
        Tool("browser_type", "Type text into the focused input or matching CSS selector.", "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"},\"selector\":{\"type\":\"string\"},\"submit\":{\"type\":\"boolean\"}}}", true),
        Tool("browser_scroll", "Scroll the active page by (dx, dy) pixels.", "{\"type\":\"object\",\"properties\":{\"dx\":{\"type\":\"number\"},\"dy\":{\"type\":\"number\"}}}", true),
        Tool("browser_tabs", "Manage browser tabs (list, new, close, back, forward, reload).", "{\"type\":\"object\",\"properties\":{\"action\":{\"type\":\"string\"},\"url\":{\"type\":\"string\"}}}", true),
        Tool("browser_eval_js", "Evaluate JavaScript in the active Blink tab and return the result.", "{\"type\":\"object\",\"properties\":{\"script\":{\"type\":\"string\"}}}", true),
        Tool("browser_game_input", "Send keyboard/game action (KeyW, KeyA, KeyS, KeyD, Space) to the active game tab.", "{\"type\":\"object\",\"properties\":{\"key\":{\"type\":\"string\"},\"durationMs\":{\"type\":\"number\"}}}", true)
    )

    fun clearOAuthSession() {
        oauthAccessToken = null
        oauthRefreshToken = null
        oauthTokenEndpoint = null
        oauthClientId = null
        oauthResourceUrl = null
        oauthEndpointOrigin = null
        closeCallbackServer()
        _state.value = _state.value.copy(
            oauthAccountNote = "",
            activity = appendLog("Cleared cached MCP OAuth tokens")
        )
    }

    private fun closeCallbackServer() {
        runCatching { activeCallbackServer?.close() }
        activeCallbackServer = null
    }

    fun connect(
        endpoint: String,
        durationMinutes: Int,
        automaticAuth: Boolean,
        customHeaders: Boolean,
        customHeaderText: String = _state.value.customHeaderText
    ) {
        val (normalized, normNote) = normalizeEndpointUrl(endpoint)
        val mins = durationMinutes.coerceIn(1, 1440)
        val expires = System.currentTimeMillis() + mins * 60_000L
        expiryJob?.cancel()
        connectJob?.cancel()
        closeCallbackServer()
        mcpSessionIdHeader = null

        if (normalized == "local://fable-mcp") {
            val localTools = builtInTools()
            _state.value = State(
                endpoint = "local://fable-mcp",
                connected = true,
                connecting = false,
                awaitingOAuth = false,
                paused = false,
                showLiveHud = true,
                automaticAuth = automaticAuth,
                customHeaders = customHeaders,
                customHeaderText = customHeaderText,
                expiresAtMs = expires,
                remainingMinutes = mins,
                sessionId = "local-${System.currentTimeMillis() % 100000}",
                status = "Connected (Local Fable MCP · ${localTools.size} live browser tools ready)",
                currentAction = "Watching browser session",
                tools = localTools,
                activity = appendLog("Started local Fable MCP session ($mins min) with ${localTools.size} browser control tools")
            )
            startExpiry(expires)
            return
        }

        if (!normalized.startsWith("https://", true) && !normalized.startsWith("http://", true)) {
            update("Enter an HTTP(S) MCP URL (e.g. https://dust.tt/mcp) or local://fable-mcp", false)
            return
        }
        val parsedUri = runCatching { URI(normalized) }.getOrNull()
        if (parsedUri == null || parsedUri.host.isNullOrBlank()) {
            update("Invalid MCP URL: $normalized", false)
            return
        }

        val originKey = "${parsedUri.scheme}://${parsedUri.authority}"
        if (oauthEndpointOrigin != null && oauthEndpointOrigin != originKey) {
            oauthAccessToken = null
            oauthRefreshToken = null
            oauthClientId = null
        }

        if (normNote != null) {
            _state.value = _state.value.copy(activity = appendLog(normNote))
        }

        _state.value = _state.value.copy(
            endpoint = normalized,
            connected = false,
            connecting = true,
            awaitingOAuth = false,
            paused = false,
            showLiveHud = true,
            automaticAuth = automaticAuth,
            customHeaders = customHeaders,
            customHeaderText = customHeaderText,
            expiresAtMs = expires,
            remainingMinutes = mins,
            status = "Connecting to $normalized...",
            currentAction = "MCP handshake",
            activity = appendLog("Connecting MCP Streamable HTTP -> $normalized")
        )

        connectJob = scope.launch {
            try {
                completeMcpHandshake(normalized, expires, automaticAuth, allowOAuthFlow = true)
            } catch (e: Throwable) {
                closeCallbackServer()
                _state.value = _state.value.copy(
                    connecting = false,
                    awaitingOAuth = false,
                    currentAction = "Connection error",
                    status = "MCP connection failed: ${e.message ?: "unknown error"}",
                    activity = appendLog("MCP connection failed: ${e.message ?: e::class.java.simpleName}")
                )
            }
        }
    }

    /**
     * Synchronous/suspending entry point also used by JVM unit tests to verify the complete
     * OAuth 2.1 + PKCE + DCR + RFC 8707 resource + Streamable HTTP SSE handshake cleanly.
     */
    internal fun completeMcpHandshake(
        endpointUrl: String,
        expires: Long,
        automaticAuth: Boolean,
        allowOAuthFlow: Boolean
    ): Boolean {
        try {
            val init = initializeWithVersionNegotiation(endpointUrl)
            protocolVersion = init.optString("protocolVersion", protocolVersion)
            runCatching { rpc(endpointUrl, "notifications/initialized", null, notification = true) }
            val list = runCatching { rpc(endpointUrl, "tools/list", JSONObject()) }.getOrDefault(JSONObject())
            val remoteTools = parseTools(list.optJSONArray("tools"))
            val merged = (remoteTools + builtInTools()).distinctBy { it.name }
            _state.value = _state.value.copy(
                connected = true,
                connecting = false,
                awaitingOAuth = false,
                sessionId = mcpSessionIdHeader.orEmpty(),
                status = "Connected · ${remoteTools.size} remote + ${builtInTools().size} browser tools",
                currentAction = "Connected & Ready",
                tools = merged,
                activity = appendLog("Connected MCP ($protocolVersion) · ${remoteTools.size} remote tools + ${builtInTools().size} browser tools")
            )
            startExpiry(expires)
            return true
        } catch (auth: AuthRequired) {
            // Try refresh token once if we already have one
            if (tryRefreshOAuthToken()) {
                return completeMcpHandshake(endpointUrl, expires, automaticAuth, allowOAuthFlow = false)
            }
            if (!automaticAuth || !allowOAuthFlow) {
                _state.value = _state.value.copy(
                    connecting = false,
                    awaitingOAuth = false,
                    currentAction = "Auth Required",
                    status = "Authentication required (HTTP ${auth.httpCode}). Enable Automatic OAuth or provide a Bearer header.",
                    activity = appendLog("MCP auth required (HTTP ${auth.httpCode}); OAuth disabled or declined")
                )
                return false
            }
            // Run full MCP OAuth 2.1 + PKCE (S256) + Dynamic Client Registration + RFC 8707 resource flow!
            runOAuth21PkceFlow(endpointUrl, auth.wwwAuthenticate, expires)
            return _state.value.connected
        }
    }

    private fun initializeWithVersionNegotiation(endpointUrl: String): JSONObject {
        var lastErr: Throwable? = null
        for (ver in SUPPORTED_PROTOCOL_VERSIONS) {
            protocolVersion = ver
            try {
                return rpc(endpointUrl, "initialize", JSONObject().apply {
                    put("protocolVersion", ver)
                    put("capabilities", JSONObject().put("roots", JSONObject().put("listChanged", true)))
                    put("clientInfo", JSONObject().put("name", "Fable Browser").put("version", "1.79.0"))
                })
            } catch (a: AuthRequired) {
                throw a
            } catch (t: Throwable) {
                lastErr = t
                val msg = t.message.orEmpty()
                if (!msg.contains("400") && !msg.contains("protocol", true) && !msg.contains("version", true)) {
                    throw t
                }
            }
        }
        throw lastErr ?: IllegalStateException("MCP initialize failed")
    }

    // =========================================================================
    // FULL MCP OAUTH 2.1 + PKCE (S256) + RFC 9728 + RFC 8414 + RFC 7591 + RFC 8707
    // =========================================================================
    internal data class OAuthDiscovery(
        val resource: String,
        val authServer: String,
        val authorizationEndpoint: String,
        val tokenEndpoint: String,
        val registrationEndpoint: String?,
        val scopes: List<String>
    )

    internal fun discoverOAuthMetadata(endpointUrl: String, wwwAuthenticate: String?): OAuthDiscovery {
        val uri = URI(endpointUrl)
        val origin = "${uri.scheme}://${uri.authority}"
        val path = uri.path.orEmpty().trimEnd('/')

        // 1. Protected Resource Metadata (RFC 9728)
        val candidateResourceMetaUrls = ArrayList<String>()
        parseResourceMetadataUrl(wwwAuthenticate)?.let { candidateResourceMetaUrls += it }
        if (path.isNotEmpty()) candidateResourceMetaUrls += "$origin/.well-known/oauth-protected-resource$path"
        candidateResourceMetaUrls += "$origin/.well-known/oauth-protected-resource"

        var resourceUrl = endpointUrl
        var authServer = origin
        for (metaUrl in candidateResourceMetaUrls.distinct()) {
            val obj = runCatching { httpGetJson(metaUrl) }.getOrNull() ?: continue
            val r = obj.optString("resource").trim()
            if (r.isNotBlank()) resourceUrl = r
            val servers = obj.optJSONArray("authorization_servers")
            if (servers != null && servers.length() > 0) {
                val first = servers.optString(0).trim().trimEnd('/')
                if (first.isNotBlank()) authServer = first
            }
            break
        }

        // 2. Authorization Server Metadata (RFC 8414 / OIDC fallback)
        val authMetaCandidates = listOf(
            "$authServer/.well-known/oauth-authorization-server",
            "$authServer/.well-known/openid-configuration",
            "$origin/.well-known/oauth-authorization-server"
        ).distinct()

        var authzEp = ""
        var tokenEp = ""
        var regEp: String? = null
        val scopes = ArrayList<String>()

        for (amUrl in authMetaCandidates) {
            val obj = runCatching { httpGetJson(amUrl) }.getOrNull() ?: continue
            val a = obj.optString("authorization_endpoint").trim()
            val t = obj.optString("token_endpoint").trim()
            if (a.isNotBlank() && t.isNotBlank()) {
                authzEp = a
                tokenEp = t
                regEp = obj.optString("registration_endpoint").trim().takeIf { it.isNotBlank() }
                val scArr = obj.optJSONArray("scopes_supported")
                if (scArr != null) {
                    for (i in 0 until scArr.length()) {
                        val s = scArr.optString(i).trim()
                        if (s.isNotBlank()) scopes += s
                    }
                }
                break
            }
        }

        if (authzEp.isBlank() || tokenEp.isBlank()) {
            throw IllegalStateException("OAuth discovery failed for $endpointUrl (no authorization/token endpoints found)")
        }
        return OAuthDiscovery(resourceUrl, authServer, authzEp, tokenEp, regEp, scopes)
    }

    internal fun parseResourceMetadataUrl(wwwAuth: String?): String? {
        if (wwwAuth.isNullOrBlank()) return null
        val m = Regex("""resource_metadata\s*=\s*"([^"]+)"""").find(wwwAuth)
            ?: Regex("""resource_metadata\s*=\s*([^\s,]+)""").find(wwwAuth)
        return m?.groupValues?.getOrNull(1)?.trim()
    }

    internal fun generatePkcePair(): Pair<String, String> {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        return verifier to challenge
    }

    private fun runOAuth21PkceFlow(endpointUrl: String, wwwAuthenticate: String?, expires: Long) {
        _state.value = _state.value.copy(
            status = "Discovering OAuth 2.1 metadata for $endpointUrl...",
            currentAction = "OAuth discovery",
            activity = appendLog("HTTP 401 -> starting MCP OAuth 2.1 + PKCE discovery")
        )
        val meta = discoverOAuthMetadata(endpointUrl, wwwAuthenticate)
        _state.value = _state.value.copy(
            activity = appendLog("OAuth discovered: resource=${meta.resource}, auth=${meta.authServer}")
        )

        // Start ephemeral local loopback server on 127.0.0.1:<port>/callback (RFC 8252)
        closeCallbackServer()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 180_000 // 3 min for user to finish Dust login + workspace selection
        activeCallbackServer = server
        val redirectUri = "http://127.0.0.1:${server.localPort}/callback"

        // Dynamic Client Registration (RFC 7591)
        val regEp = meta.registrationEndpoint
            ?: throw IllegalStateException("Server ${meta.authServer} does not advertise registration_endpoint for OAuth DCR")
        val regBody = JSONObject().apply {
            put("client_name", "Fable Browser")
            put("redirect_uris", JSONArray().put(redirectUri))
            put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            put("response_types", JSONArray().put("code"))
            put("token_endpoint_auth_method", "none")
        }
        val regResp = httpPostJson(regEp, regBody)
        val clientId = regResp.optString("client_id").trim()
        if (clientId.isBlank()) {
            closeCallbackServer()
            throw IllegalStateException("OAuth Dynamic Client Registration returned empty client_id")
        }

        val (codeVerifier, codeChallenge) = generatePkcePair()
        val stateBytes = ByteArray(18).also { SecureRandom().nextBytes(it) }
        val oauthState = Base64.getUrlEncoder().withoutPadding().encodeToString(stateBytes)

        fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
        val scopeParam = meta.scopes.filter { it in setOf("openid", "profile", "email", "offline_access") }
            .ifEmpty { listOf("openid", "profile", "email", "offline_access") }
            .joinToString(" ")
        val sep = if ('?' in meta.authorizationEndpoint) "&" else "?"
        val authUrl = buildString {
            append(meta.authorizationEndpoint).append(sep)
            append("response_type=code")
            append("&client_id=").append(enc(clientId))
            append("&redirect_uri=").append(enc(redirectUri))
            append("&code_challenge=").append(enc(codeChallenge))
            append("&code_challenge_method=S256")
            append("&state=").append(enc(oauthState))
            append("&resource=").append(enc(meta.resource))
            if (scopeParam.isNotBlank()) append("&scope=").append(enc(scopeParam))
        }

        _state.value = _state.value.copy(
            connecting = true,
            awaitingOAuth = true,
            currentAction = "Sign in to authorize MCP",
            status = "Waiting for OAuth sign-in in browser (resource: ${meta.resource})...",
            activity = appendLog("Opening OAuth login tab (DCR client=${clientId.take(12)}…, loopback=$redirectUri)")
        )

        val launched = launchAuthUrl(authUrl)
        if (!launched) {
            closeCallbackServer()
            throw IllegalStateException("Could not open OAuth browser tab. Return to Browser tab and retry Connect.")
        }

        // Wait for loopback OAuth redirect callback
        val authCode = waitForLoopbackAuthCode(server, oauthState)
        closeCallbackServer()

        _state.value = _state.value.copy(
            awaitingOAuth = false,
            currentAction = "Exchanging OAuth token",
            status = "Exchanging authorization code for MCP access token...",
            activity = appendLog("OAuth callback received; exchanging code with resource=${meta.resource}")
        )

        // Exchange code -> access_token WITH required RFC 8707 `resource` parameter!
        val form = listOf(
            "grant_type" to "authorization_code",
            "code" to authCode,
            "redirect_uri" to redirectUri,
            "client_id" to clientId,
            "code_verifier" to codeVerifier,
            "resource" to meta.resource
        )
        val tokenObj = httpPostForm(meta.tokenEndpoint, form)
        val access = tokenObj.optString("access_token").trim()
        if (access.isBlank()) {
            throw IllegalStateException("OAuth token endpoint returned no access_token: ${tokenObj.toString().take(160)}")
        }
        oauthAccessToken = access
        oauthRefreshToken = tokenObj.optString("refresh_token").trim().takeIf { it.isNotBlank() }
        oauthTokenEndpoint = meta.tokenEndpoint
        oauthClientId = clientId
        oauthResourceUrl = meta.resource
        val u = URI(endpointUrl)
        oauthEndpointOrigin = "${u.scheme}://${u.authority}"

        _state.value = _state.value.copy(
            oauthAccountNote = "OAuth 2.1 active (${meta.resource})",
            activity = appendLog("OAuth token granted; completing MCP initialize handshake")
        )

        // Complete MCP handshake with the new Bearer token!
        completeMcpHandshake(endpointUrl, expires, automaticAuth = false, allowOAuthFlow = false)
    }

    private fun runOnMainOrDirect(block: () -> Unit) {
        val looper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (looper != null) {
            mainHandler.post { runCatching { block() } }
        } else {
            runCatching { block() }
        }
    }

    private fun launchAuthUrl(authUrl: String): Boolean {
        val direct = authUrlLauncher
        if (direct != null) {
            runOnMainOrDirect { direct.invoke(authUrl) }
            return true
        }
        val ctrl = controllerRef
        if (ctrl != null) {
            runOnMainOrDirect { ctrl.openNewTab(authUrl, false) }
            return true
        }
        return false
    }

    private fun waitForLoopbackAuthCode(server: ServerSocket, expectedState: String): String {
        val deadline = System.currentTimeMillis() + 180_000L
        while (System.currentTimeMillis() < deadline) {
            val socket = try {
                server.accept()
            } catch (e: SocketTimeoutException) {
                throw IllegalStateException("OAuth sign-in timed out (3 min). Tap Connect to retry.")
            }
            socket.use { sock ->
                sock.soTimeout = 5_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val reqLine = reader.readLine().orEmpty()
                val rawPath = reqLine.split(' ').getOrNull(1).orEmpty()
                if (!rawPath.startsWith("/callback")) {
                    val notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    sock.getOutputStream().write(notFound.toByteArray())
                    sock.getOutputStream().flush()
                    return@use
                }
                val query = rawPath.substringAfter('?', "")
                val params = HashMap<String, String>()
                query.split('&').forEach { pair ->
                    if (pair.isNotBlank()) {
                        val k = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
                        val v = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                        params[k] = v
                    }
                }
                val err = params["error"]
                val code = params["code"]
                val gotState = params["state"]
                val html = when {
                    !err.isNullOrBlank() -> "<html><body style='background:#13161c;color:#f85149;font-family:sans-serif;padding:24px'><h2>MCP OAuth Error</h2><p>$err: ${params["error_description"].orEmpty()}</p></body></html>"
                    gotState != expectedState -> "<html><body style='background:#13161c;color:#f85149;font-family:sans-serif;padding:24px'><h2>State Mismatch</h2><p>OAuth state verification failed.</p></body></html>"
                    else -> "<html><body style='background:#13161c;color:#3fb950;font-family:sans-serif;padding:24px'><h2>Fable MCP Authorized</h2><p>Connected! You can close this tab or return to Settings → MCP.</p></body></html>"
                }
                val respBytes = html.toByteArray(Charsets.UTF_8)
                val hdr = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${respBytes.size}\r\nConnection: close\r\n\r\n"
                sock.getOutputStream().write(hdr.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().write(respBytes)
                sock.getOutputStream().flush()

                if (!err.isNullOrBlank()) {
                    throw IllegalStateException("OAuth error: $err (${params["error_description"].orEmpty()})")
                }
                if (gotState != expectedState) {
                    throw IllegalStateException("OAuth state mismatch")
                }
                if (code.isNullOrBlank()) {
                    throw IllegalStateException("OAuth callback missing authorization code")
                }
                return code
            }
        }
        throw IllegalStateException("OAuth sign-in timed out")
    }

    private fun tryRefreshOAuthToken(): Boolean {
        val rt = oauthRefreshToken ?: return false
        val ep = oauthTokenEndpoint ?: return false
        val cid = oauthClientId ?: return false
        val res = oauthResourceUrl ?: return false
        return runCatching {
            val obj = httpPostForm(ep, listOf(
                "grant_type" to "refresh_token",
                "refresh_token" to rt,
                "client_id" to cid,
                "resource" to res
            ))
            val next = obj.optString("access_token").trim()
            if (next.isBlank()) return@runCatching false
            oauthAccessToken = next
            obj.optString("refresh_token").trim().takeIf { it.isNotBlank() }?.let { oauthRefreshToken = it }
            true
        }.getOrDefault(false)
    }

    fun callTool(name: String, arguments: JSONObject = JSONObject()) {
        val st = _state.value
        if (!st.connected) {
            update("Connect MCP session first before running $name", false)
            return
        }
        if (st.paused) {
            update("MCP is paused. Resume before running $name", false)
            return
        }
        val builtIn = builtInTools().any { it.name == name }
        if (builtIn) {
            executeBuiltInBrowserTool(name, arguments)
            return
        }
        val url = st.endpoint
        scope.launch {
            _state.value = _state.value.copy(
                currentAction = "Running $name",
                activity = appendLog("Calling remote MCP tool: $name ${arguments.toString().take(120)}")
            )
            runCatching {
                try {
                    rpc(url, "tools/call", JSONObject().put("name", name).put("arguments", arguments))
                } catch (auth: AuthRequired) {
                    if (tryRefreshOAuthToken()) {
                        rpc(url, "tools/call", JSONObject().put("name", name).put("arguments", arguments))
                    } else throw auth
                }
            }.onSuccess { result ->
                _state.value = _state.value.copy(
                    currentAction = "Done: $name",
                    activity = appendLog("Tool result ($name): ${result.toString().take(360)}")
                )
                val actionObj = result.optJSONObject("browserAction")
                if (actionObj != null) {
                    val actName = actionObj.optString("tool")
                    val actArgs = actionObj.optJSONObject("arguments") ?: JSONObject()
                    if (actName.isNotBlank()) executeBuiltInBrowserTool(actName, actArgs)
                }
            }.onFailure { e ->
                _state.value = _state.value.copy(
                    currentAction = "Error: $name",
                    activity = appendLog("Tool error ($name): ${e.message ?: "unknown"}")
                )
            }
        }
    }

    private fun executeBuiltInBrowserTool(name: String, args: JSONObject) {
        val ctrl = controllerRef
        _state.value = _state.value.copy(
            currentAction = "$name(${args.toString().take(60)})",
            activity = appendLog("AI Action -> $name ${args.toString().take(140)}")
        )
        if (ctrl == null) {
            _state.value = _state.value.copy(activity = appendLog("Browser tab controller not attached yet; open the Browser screen"))
            return
        }
        mainHandler.post {
            try {
                when (name) {
                    "browser_navigate" -> {
                        val target = args.optString("url").ifBlank { "https://bloxd.io" }
                        ctrl.navigate(target)
                        logActionResult(name, "Navigated active tab to $target")
                    }
                    "browser_read_page" -> {
                        val wv = ctrl.activeBlinkWebView()
                        if (wv != null) {
                            wv.evaluateJavascript(
                                "(function(){try{const btns=Array.from(document.querySelectorAll('button,a,input,[role=button]')).slice(0,12).map(e=>(e.innerText||e.value||e.placeholder||e.tagName||'').trim()).filter(Boolean);return JSON.stringify({title:document.title,url:location.href,text:(document.body&&document.body.innerText||'').slice(0,260),interactive:btns});}catch(e){return String(e);}})()"
                            ) { res -> logActionResult(name, "Page state: ${res?.take(340) ?: ctrl.currentUrl()}") }
                        } else {
                            logActionResult(name, "Tab title='${ctrl.currentTitle()}' url='${ctrl.currentUrl()}'")
                        }
                    }
                    "browser_click" -> {
                        val selector = args.optString("selector")
                        val wv = ctrl.activeBlinkWebView()
                        val root = wv ?: ctrl.activeRootView()
                        if (selector.isNotBlank() && wv != null) {
                            val escaped = JSONObject.quote(selector)
                            wv.evaluateJavascript(
                                "(function(){try{const el=document.querySelector($escaped);if(!el)return 'not_found';const r=el.getBoundingClientRect();el.click();return JSON.stringify({clicked:true,x:Math.round(r.left+r.width/2),y:Math.round(r.top+r.height/2),text:(el.innerText||el.tagName||'').slice(0,40)});}catch(e){return String(e);}})()"
                            ) { res -> logActionResult(name, "Clicked selector $selector -> $res") }
                        } else if (root != null) {
                            val x = args.optDouble("x", (root.width / 2.0).coerceAtLeast(100.0)).toFloat()
                            val y = args.optDouble("y", (root.height / 2.0).coerceAtLeast(100.0)).toFloat()
                            dispatchSyntheticTap(root, x, y)
                            _state.value = _state.value.copy(lastClick = ClickMarker(x, y, "Click (${x.toInt()}, ${y.toInt()})"))
                            logActionResult(name, "Tapped screen coordinates (${x.toInt()}, ${y.toInt()})")
                        } else logActionResult(name, "No active browser view available to click")
                    }
                    "browser_type" -> {
                        val text = args.optString("text", "Hello from Fable MCP")
                        val selector = args.optString("selector", "input,textarea,[contenteditable=true]")
                        val submit = args.optBoolean("submit", false)
                        val wv = ctrl.activeBlinkWebView()
                        if (wv != null) {
                            val qSel = JSONObject.quote(selector)
                            val qTxt = JSONObject.quote(text)
                            wv.evaluateJavascript(
                                "(function(){try{const el=document.querySelector($qSel)||document.activeElement;if(!el)return 'no_input';el.focus();if('value' in el){el.value=$qTxt;el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));}else{el.innerText=$qTxt;}if($submit && el.form){el.form.requestSubmit?el.form.requestSubmit():el.form.submit();}return 'typed:'+($qTxt).slice(0,40);}catch(e){return String(e);}})()"
                            ) { res -> logActionResult(name, "Typed into page -> $res") }
                        } else logActionResult(name, "Switch tab to Blink × Gecko for DOM typing or use URL navigation")
                    }
                    "browser_scroll" -> {
                        val dx = args.optInt("dx", 0)
                        val dy = args.optInt("dy", 360)
                        val wv = ctrl.activeBlinkWebView()
                        if (wv != null) {
                            wv.scrollBy(dx, dy)
                            wv.evaluateJavascript("window.scrollBy($dx,$dy);", null)
                            logActionResult(name, "Scrolled page by dx=$dx, dy=$dy")
                        } else logActionResult(name, "Scroll requested (dx=$dx, dy=$dy)")
                    }
                    "browser_tabs" -> {
                        when (args.optString("action", "list").lowercase(Locale.US)) {
                            "new" -> { val u = args.optString("url").ifBlank { "https://www.google.com" }; ctrl.openNewTab(u, false); logActionResult(name, "Opened new tab: $u") }
                            "close" -> { ctrl.closeActiveTab(); logActionResult(name, "Closed active tab") }
                            "back" -> { ctrl.goBack(); logActionResult(name, "Navigated back") }
                            "forward" -> { ctrl.goForward(); logActionResult(name, "Navigated forward") }
                            "reload" -> { ctrl.reload(); logActionResult(name, "Reloaded active tab") }
                            else -> logActionResult(name, ctrl.listTabsSummary())
                        }
                    }
                    "browser_eval_js" -> {
                        val script = args.optString("script", "document.title + ' | ' + location.href")
                        val wv = ctrl.activeBlinkWebView()
                        if (wv != null) wv.evaluateJavascript(script) { res -> logActionResult(name, "JS result: ${res?.take(300)}") }
                        else logActionResult(name, "Blink WebView not active on current tab")
                    }
                    "browser_game_input" -> {
                        val key = args.optString("key", "KeyW")
                        val dur = args.optLong("durationMs", 350L).coerceIn(50L, 5_000L)
                        val wv = ctrl.activeBlinkWebView()
                        if (wv != null) {
                            val qKey = JSONObject.quote(key)
                            wv.evaluateJavascript(
                                "(function(){try{const k=$qKey;const down=new KeyboardEvent('keydown',{code:k,key:k,bubbles:true});window.dispatchEvent(down);document.dispatchEvent(down);setTimeout(()=>{const up=new KeyboardEvent('keyup',{code:k,key:k,bubbles:true});window.dispatchEvent(up);document.dispatchEvent(up);},$dur);return 'sent:'+k+' for '+$dur+'ms';}catch(e){return String(e);}})()"
                            ) { res -> logActionResult(name, "Game input -> $res") }
                        } else logActionResult(name, "Open a game in Blink × Gecko mode to dispatch game keys")
                    }
                }
            } catch (t: Throwable) {
                logActionResult(name, "Error: ${t.message ?: "failed"}")
            }
        }
    }

    private fun dispatchSyntheticTap(view: View, x: Float, y: Float) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + 45L, MotionEvent.ACTION_UP, x, y, 0)
        try {
            view.dispatchTouchEvent(down)
            view.dispatchTouchEvent(up)
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private fun logActionResult(toolName: String, message: String) {
        _state.value = _state.value.copy(
            currentAction = "$toolName: ${message.take(56)}",
            activity = appendLog("$toolName -> $message")
        )
    }

    fun disconnect(reason: String = "Disconnected by user") {
        expiryJob?.cancel()
        expiryJob = null
        connectJob?.cancel()
        connectJob = null
        closeCallbackServer()
        mcpSessionIdHeader = null
        _state.value = _state.value.copy(
            connected = false,
            connecting = false,
            awaitingOAuth = false,
            paused = false,
            expiresAtMs = null,
            remainingMinutes = 0,
            sessionId = "",
            currentAction = "Idle",
            lastClick = null,
            status = reason,
            activity = appendLog(reason)
        )
    }

    private fun startExpiry(expires: Long) {
        expiryJob?.cancel()
        expiryJob = scope.launch {
            while (System.currentTimeMillis() < expires && _state.value.connected) {
                val remMin = ((expires - System.currentTimeMillis() + 59_999L) / 60_000L).toInt().coerceAtLeast(0)
                if (_state.value.remainingMinutes != remMin) {
                    _state.value = _state.value.copy(remainingMinutes = remMin)
                }
                delay(2_000L)
            }
            if (_state.value.connected) disconnect("Session expired")
        }
    }

    private fun parseTools(arr: JSONArray?): List<Tool> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                Tool(
                    name = it.optString("name"),
                    description = it.optString("description"),
                    inputSchema = it.optJSONObject("inputSchema")?.toString().orEmpty(),
                    builtIn = false
                )
            }
        }
    }

    // =========================================================================
    // STREAMABLE HTTP RPC (307/308 redirect safe + non-blocking line-by-line SSE!)
    // =========================================================================
    private fun rpc(url: String, method: String, params: JSONObject?, notification: Boolean = false): JSONObject {
        val id = if (notification) null else ++requestId
        val body = JSONObject().put("jsonrpc", "2.0").put("method", method)
        if (id != null) body.put("id", id)
        if (params != null) body.put("params", params)
        val payloadBytes = body.toString().toByteArray(Charsets.UTF_8)

        var currentUrl = url
        var redirects = 0
        while (redirects < 4) {
            val conn = URI(currentUrl).toURL().openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 12_000
            conn.readTimeout = 25_000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json, text/event-stream")
            conn.setRequestProperty("MCP-Protocol-Version", protocolVersion)
            mcpSessionIdHeader?.takeIf { it.isNotBlank() }?.let { sid ->
                conn.setRequestProperty("Mcp-Session-Id", sid)
            }
            var hasExplicitAuth = false
            val st = _state.value
            if (st.customHeaders && st.customHeaderText.isNotBlank()) {
                st.customHeaderText.lineSequence().forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) {
                        if (':' in trimmed) {
                            val k = trimmed.substringBefore(':').trim()
                            val v = trimmed.substringAfter(':').trim()
                            if (k.isNotEmpty() && v.isNotEmpty()) {
                                if (k.equals("Authorization", true)) hasExplicitAuth = true
                                conn.setRequestProperty(k, v)
                            }
                        } else {
                            hasExplicitAuth = true
                            conn.setRequestProperty("Authorization", if (trimmed.startsWith("Bearer ", true)) trimmed else "Bearer $trimmed")
                        }
                    }
                }
            }
            if (!hasExplicitAuth) {
                oauthAccessToken?.takeIf { it.isNotBlank() }?.let { tok ->
                    conn.setRequestProperty("Authorization", "Bearer $tok")
                }
            }

            conn.outputStream.use { it.write(payloadBytes) }
            val code = conn.responseCode
            val respSessionId = conn.getHeaderField("Mcp-Session-Id") ?: conn.getHeaderField("mcp-session-id")
            if (!respSessionId.isNullOrBlank()) mcpSessionIdHeader = respSessionId

            if (code in setOf(301, 302, 307, 308)) {
                val loc = conn.getHeaderField("Location").orEmpty()
                conn.disconnect()
                if (loc.isBlank()) throw IllegalStateException("HTTP $code redirect with no Location")
                currentUrl = URI(currentUrl).resolve(loc).toString()
                redirects++
                continue
            }
            if (code == 401 || code == 403) {
                val wwwAuth = conn.getHeaderField("WWW-Authenticate") ?: conn.getHeaderField("www-authenticate")
                conn.disconnect()
                throw AuthRequired(code, wwwAuth)
            }
            if (code !in 200..299) {
                val msg = runCatching { conn.errorStream?.bufferedReader()?.readText().orEmpty() }.getOrDefault("")
                conn.disconnect()
                throw IllegalStateException("HTTP $code ${msg.take(200)}")
            }
            if (notification || code == 202 || code == 204) {
                conn.disconnect()
                return JSONObject()
            }

            val contentType = conn.contentType.orEmpty().lowercase(Locale.US)
            val jsonText = if (contentType.contains("text/event-stream")) {
                readFirstJsonRpcFromSse(conn, id)
            } else {
                conn.inputStream.bufferedReader().use { it.readText() }.trim()
            }
            conn.disconnect()

            if (jsonText.isBlank()) return JSONObject()
            val response = JSONObject(jsonText)
            if (response.has("error") && !response.isNull("error")) {
                throw IllegalStateException(response.optJSONObject("error")?.toString() ?: "MCP error")
            }
            return response.optJSONObject("result") ?: response
        }
        throw IllegalStateException("Too many MCP redirects")
    }

    /**
     * Reads SSE `text/event-stream` line-by-line and returns IMMEDIATELY as soon as the JSON-RPC response
     * matching `expectedId` arrives, instead of hanging until EOF / socket timeout!
     */
    private fun readFirstJsonRpcFromSse(conn: HttpURLConnection, expectedId: Int?): String {
        val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
        val dataBuf = StringBuilder()
        var fallbackJson = ""
        while (true) {
            val line = reader.readLine() ?: break
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                if (dataBuf.isNotEmpty()) {
                    val candidate = dataBuf.toString().trim()
                    dataBuf.setLength(0)
                    if (candidate.startsWith("{")) {
                        fallbackJson = candidate
                        val obj = runCatching { JSONObject(candidate) }.getOrNull()
                        if (obj != null && (expectedId == null || obj.optInt("id", -999) == expectedId || obj.has("result") || obj.has("error"))) {
                            return candidate
                        }
                    }
                }
            } else if (trimmed.startsWith("data:")) {
                val piece = trimmed.substringAfter("data:").trim()
                if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                dataBuf.append(piece)
            }
        }
        if (dataBuf.isNotEmpty()) {
            val tail = dataBuf.toString().trim()
            if (tail.startsWith("{")) return tail
        }
        return fallbackJson
    }

    private fun httpGetJson(url: String): JSONObject {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 10_000
        conn.readTimeout = 12_000
        conn.setRequestProperty("Accept", "application/json")
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw IllegalStateException("GET $url -> HTTP $code")
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        return JSONObject(text)
    }

    private fun httpPostJson(url: String, body: JSONObject): JSONObject {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "application/json")
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = if (code in 200..299) conn.inputStream.bufferedReader().use { it.readText() }
        else conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()
        if (code !in 200..299) throw IllegalStateException("POST $url -> HTTP $code ${text.take(180)}")
        return JSONObject(text)
    }

    private fun httpPostForm(url: String, fields: List<Pair<String, String>>): JSONObject {
        val encoded = fields.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        conn.setRequestProperty("Accept", "application/json")
        conn.outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = if (code in 200..299) conn.inputStream.bufferedReader().use { it.readText() }
        else conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()
        if (code !in 200..299) throw IllegalStateException("Token POST -> HTTP $code ${text.take(180)}")
        return JSONObject(text)
    }

    private fun update(status: String, connecting: Boolean) {
        _state.value = _state.value.copy(
            status = status,
            connecting = connecting,
            activity = appendLog(status)
        )
    }

    internal class AuthRequired(val httpCode: Int = 401, val wwwAuthenticate: String? = null) : Exception("HTTP $httpCode")
}
