package com.fable.browser.mcp

import android.os.Handler
import android.os.Looper
import java.net.*
import java.io.*
import java.util.*
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.*

/** One transport per sign-in. No credentials, redirects or headers supplied by a page. */
object McpSessionManager {
    const val GLOBAL = "https://dust.tt/mcp"
    const val EU = "https://eu.dust.tt/mcp"
    data class Tool(val name: String, val description: String, val inputSchema: String) {
        fun schema() = JSONObject(inputSchema)
    }
    data class State(val endpoint: String = GLOBAL, val connecting: Boolean = false,
        val connected: Boolean = false, val status: String = "Signed out", val sessionId: String = "",
        val code: String = "", val verify: String = "", val tools: List<Tool> = emptyList())
    private val _state = MutableStateFlow(State())
    val state = _state.asStateFlow()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var launcher: ((String) -> Unit)? = null
    @Volatile private var active: DustWire? = null
    private var login: Job? = null
    @Volatile private var expiry: Job? = null
    fun setAuthUrlLauncher(value: ((String) -> Unit)?) { launcher = value }
    internal fun launch(url: String) {
        val open = launcher ?: throw DustProblem("Open Settings again to sign in.")
        val original = active
        val main = runCatching { Looper.getMainLooper() }.getOrNull()
        if (main == null) open(url) else Handler(main).post {
            if (original != null && active === original) runCatching { open(url) }.onFailure {
                disconnect("No external browser available. Try device code instead.")
            }
        }
    }
    @Synchronized internal fun publish(wire: DustWire, value: State) {
        if (active === wire) _state.value = value
    }
    @Synchronized private fun begin(url: String): DustWire {
        val wire = DustWire(url)
        active = wire
        _state.value = State(url, connecting = true, status = "Connecting to Dust…")
        return wire
    }
    @Synchronized private fun ready(wire: DustWire, end: Long) {
        if (active !== wire) return
        expiry = io.launch { delay((end - System.currentTimeMillis()).coerceAtLeast(1)); expire(wire) }
    }
    @Synchronized private fun expire(wire: DustWire) { if (active === wire) disconnect("Session ended. Sign in again.") }
    fun connect(eu: Boolean, device: Boolean) {
        disconnect()
        val wire = begin(if (eu) EU else GLOBAL)
        login = io.launch {
            try {
                wire.open(device, true)
                ready(wire, System.currentTimeMillis() + 3600000)
            } catch (e: Exception) {
                wire.close()
                publish(wire, State(wire.url, status = safeMessage(e)))
            }
        }
    }
    @Synchronized fun disconnect(reason: String = "Signed out") {
        val old = active
        active = null
        login?.cancel(); expiry?.cancel(); old?.close()
        _state.value = State(_state.value.endpoint, status = reason)
    }
    fun clearOAuthSession() = disconnect()
    internal fun completeMcpHandshake(endpointUrl: String, expires: Long, automaticAuth: Boolean, allowOAuthFlow: Boolean, device: Boolean = false): Boolean {
        disconnect()
        val wire = begin(endpointUrl)
        wire.open(device, automaticAuth && allowOAuthFlow)
        ready(wire, expires)
        return state.value.connected
    }
    internal fun session(): DustWire = active?.takeIf { state.value.connected } ?: throw DustProblem("Sign in first.")
    internal fun safeMessage(e: Throwable): String = when (e) {
        is DustProblem -> e.message ?: "Request failed"
        is SocketTimeoutException -> "Dust timed out. Check the conversation before retrying."
        is IOException -> "Connection interrupted. Check your network, then reconnect."
        is CancellationException -> "Stopped"
        else -> "Unexpected response. Check your permissions or open Dust web."
    }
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
}
internal class DustProblem(message: String) : Exception(message)
internal class DustWire(val url: String) {
    private val origin = URI(url).let { "${it.scheme}://${it.authority}" }
    private val loopback = URI(url).host == "127.0.0.1" && URI(url).scheme == "http"
    init { require(loopback || url == McpSessionManager.GLOBAL || url == McpSessionManager.EU) }
    private val deviceGrant = "urn:ietf:params:oauth:grant-type:device_code"
    @Volatile private var dead = false
    @Volatile private var server: ServerSocket? = null
    @Volatile private var exchange: HttpURLConnection? = null
    @Volatile private var access: String? = null
    @Volatile private var refresh: String? = null
    private var sessionId = ""
    private var id = 0
    private var protocol = "2025-11-25"
    private var clientId = ""
    private var tokenUrl = ""
    private var resource = url
    private var tools = listOf<McpSessionManager.Tool>()
    private fun alive() { if (dead || Thread.currentThread().isInterrupted) throw CancellationException("Closed") }
    fun close() {
        dead = true; access = null; refresh = null
        runCatching { server?.close() }
        val pending = exchange
        if (pending != null) CoroutineScope(Dispatchers.IO).launch { runCatching { pending.disconnect() } }
    }
    private fun status(message: String, code: String = "", verify: String = "") {
        alive(); McpSessionManager.publish(this, McpSessionManager.State(url, connecting = true, status = message, code = code, verify = verify))
    }
    private fun trusted(value: String): String {
        val uri = URI(value)
        val ok = if (loopback) uri.scheme == "http" && uri.rawAuthority == URI(origin).rawAuthority
            else uri.scheme == "https" && uri.rawAuthority in setOf("dust.tt", "eu.dust.tt", "app.dust.tt", "signin.dust.tt", "signin.eu.dust.tt", "eu.signin.dust.tt")
        if (!ok || uri.rawUserInfo != null || uri.fragment != null || '\\' in value) throw DustProblem("Unrecognized Dust endpoint. Sign-in stopped.")
        return value
    }
    private class Http(val code: Int, val meta: String?, val reason: String): Exception()
    private fun http(endpoint: String, data: String? = null, form: Boolean = false, rpc: Boolean = false,
                     expectedId: Int? = null, operation:String="request"): JSONObject {
        alive()
        val conn = URI(trusted(endpoint)).toURL().openConnection() as HttpURLConnection
        exchange = conn
        try {
            conn.instanceFollowRedirects = false; conn.useCaches = false
            conn.connectTimeout = 10000; conn.readTimeout = if (rpc) 45000 else 15000
            conn.setRequestProperty("Accept", if (rpc) "application/json, text/event-stream" else "application/json")
            if (rpc) {
                check(endpoint == url)
                conn.setRequestProperty("MCP-Protocol-Version", protocol)
                if (sessionId.isNotEmpty()) conn.setRequestProperty("Mcp-Session-Id", sessionId)
                access?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            }
            if (data != null) {
                conn.requestMethod = "POST"; conn.doOutput = true
                conn.setRequestProperty("Content-Type", if (form) "application/x-www-form-urlencoded" else "application/json")
                val bytes = data.toByteArray(); require(bytes.size <= 1500000); conn.setFixedLengthStreamingMode(bytes.size)
                alive(); conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            alive()
            if (code !in 200..299) {
                val raw = runCatching { conn.errorStream?.bufferedReader()?.use { readBounded(it, 16384) } }.getOrNull().orEmpty()
                val error=if (rpc) raw else runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                throw Http(code, conn.getHeaderField("WWW-Authenticate"), error)
            }
            if (rpc) conn.getHeaderField("Mcp-Session-Id")?.let { sessionId = it }
            if (rpc && expectedId == null) return JSONObject()
            val limit = if (rpc) 2097152 else 131072
            val result = conn.inputStream.bufferedReader().use { r ->
                if (rpc && conn.contentType.orEmpty().contains("text/event-stream", true)) sse(r, expectedId!!)
                else JSONObject(readBounded(r, limit))
            }
            alive()
            if (!rpc) return result
            if (result.optInt("id", -1) != expectedId) throw DustProblem("Mismatched MCP response.")
            if (!result.isNull("error")) throw DustFailure.explain(operation,rpc=result.optJSONObject("error")?.optInt("code",0) ?: 0,detail=result.opt("error").toString())
            return result.getJSONObject("result")
        } finally { exchange = null; conn.disconnect() }
    }
    private fun readBounded(r: Reader, limit: Int): String {
        val out = StringBuilder(); val buf = CharArray(4096)
        while (true) { alive(); val n = r.read(buf); if (n < 0) return out.toString(); require(out.length + n <= limit); out.append(buf, 0, n) }
    }
    private fun sse(r: BufferedReader, wanted: Int): JSONObject {
        val buf = StringBuilder(); val line = StringBuilder()
        repeat(2097152) {
            val n = r.read()
            if (n < 0 || n == 10) {
                alive(); val part = line.toString().trimEnd('\r'); line.clear()
                if (part.startsWith("data:")) buf.append(part.drop(5).trimStart()).append('\n')
                if ((part.isEmpty() || n < 0) && buf.isNotEmpty()) {
                    val obj = JSONObject(buf.toString()); buf.clear()
                    if (obj.optInt("id", -1) == wanted) return obj
                }
                if (n < 0) throw DustProblem("No matching response from Dust.")
            } else line.append(n.toChar())
        }
        throw DustProblem("Response too large.")
    }
    private fun rpc(method: String, params: JSONObject = JSONObject(), notify: Boolean = false): JSONObject {
        val request = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)
        val target = if (notify) null else ++id
        if (target != null) request.put("id", target)
        return http(url, request.toString(), rpc = true, expectedId = target, operation=params.field("name").ifBlank { method })
    }
    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun query(vararg fields: Pair<String,String>) = fields.joinToString("&") { enc(it.first) + "=" + enc(it.second) }
    private fun form(ep: String, vararg fields: Pair<String,String>) = http(ep, query(*fields, "client_id" to clientId, "resource" to resource), form = true)
    private fun accept(token: JSONObject) {
        alive(); val a = token.getString("access_token"); require(a.isNotBlank() && a != "null")
        access = a
        if (!token.isNull("refresh_token")) refresh = token.getString("refresh_token")
    }
    private fun auth(header: String?, device: Boolean) {
        val meta = listOfNotNull(McpSessionManager.parseResourceMetadataUrl(header), "$origin/.well-known/oauth-protected-resource/mcp", "$origin/.well-known/oauth-protected-resource").distinct().firstNotNullOfOrNull { runCatching { http(it) }.getOrNull() }
        val advertised = meta?.optString("resource").orEmpty()
        if (advertised.isNotEmpty()) { require(advertised.trimEnd('/') == url); resource = advertised }
        val issuer = trusted(meta?.optJSONArray("authorization_servers")?.optString(0)?.trimEnd('/')?.ifBlank { origin } ?: origin)
        val config = listOf("$issuer/.well-known/oauth-authorization-server", "$issuer/.well-known/openid-configuration", "$origin/.well-known/oauth-authorization-server").distinct().firstNotNullOfOrNull { runCatching { http(it) }.getOrNull() } ?: throw DustProblem("Dust sign-in metadata unavailable.")
        tokenUrl = trusted(config.getString("token_endpoint"))
        val registration = trusted(config.getString("registration_endpoint"))
        val deviceUrl = config.optString("device_authorization_endpoint")
        val grants = config.optJSONArray("grant_types_supported") ?: JSONArray()
        var deviceIssued=false
        if (device && !config.isNull("device_authorization_endpoint") && deviceUrl.isNotBlank() && (0 until grants.length()).any { grants.optString(it) == deviceGrant }) {
            try {
                status("Checking whether Dust accepts device codes for Fable…")
                // Native public client. A device grant needs no callback or code response type.
                val body = JSONObject().put("client_name", "Fable Browser").put("token_endpoint_auth_method", "none")
                    .put("grant_types", JSONArray().put(deviceGrant).put("refresh_token")).put("response_types",JSONArray())
                clientId = http(registration, body.toString()).getString("client_id")
                val result = form(trusted(deviceUrl), "scope" to "openid profile offline_access")
                deviceIssued=true
                val location = trusted(result.getString("verification_uri"))
                val code = result.getString("user_code"); require(code.matches(Regex("[A-Za-z0-9 -]{3,32}")))
                status("Enter this code on Dust and approve Fable.", code, location)
                val until = System.nanoTime() + result.getLong("expires_in").coerceIn(1L, 900L) * 1000000000L
                var seconds = result.optLong("interval", 5L).coerceIn(1L, 900L)
                while (System.nanoTime() < until) {
                    val next = minOf(until, System.nanoTime() + seconds * 1000000000L)
                    while (System.nanoTime() < next) { alive(); Thread.sleep(100) }
                    alive(); if (System.nanoTime() >= until) break
                    try { accept(form(tokenUrl, "grant_type" to deviceGrant, "device_code" to result.getString("device_code"))); return }
                    catch (e: Http) { when (e.reason) {
                        "authorization_pending" -> Unit
                        "slow_down" -> seconds += 5
                        "expired_token", "access_denied" -> throw DustProblem("Approval denied or expired. Sign in again.")
                        else -> throw e
                    } }
                }
                throw DustProblem("Device code expired. Sign in again.")
            } catch (e: Http) {
                if (deviceIssued || e.reason=="access_denied") throw DustProblem("Device approval failed or was denied. No browser login started.")
                if (e.code !in listOf(400,401,403,404,405)) throw e
            }
        }
        status(if (device) "Device grant unavailable. Opening Dust in your browser…" else "Opening Dust in your browser…")
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { socket ->
            server = socket; alive()
            val redirect = "http://127.0.0.1:${socket.localPort}/callback"
            val reg = JSONObject().put("client_name", "Fable Browser").put("redirect_uris", JSONArray().put(redirect))
                .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
                .put("response_types", JSONArray().put("code")).put("token_endpoint_auth_method", "none")
            clientId = http(registration, reg.toString()).getString("client_id")
            val (verifier, challenge) = McpSessionManager.generatePkcePair()
            val nonce = UUID.randomUUID().toString()
            val authUrl = trusted(config.getString("authorization_endpoint"))
            val args = query("response_type" to "code", "client_id" to clientId, "redirect_uri" to redirect,
                "state" to nonce, "code_challenge" to challenge, "code_challenge_method" to "S256", "resource" to resource,
                "scope" to "openid profile offline_access")
            alive(); McpSessionManager.launch(authUrl + (if ('?' in authUrl) "&" else "?") + args)
            val code = callback(socket, nonce)
            status("Checking approval…")
            accept(form(tokenUrl, "grant_type" to "authorization_code", "code" to code, "code_verifier" to verifier, "redirect_uri" to redirect))
        }
        server = null
    }
    private fun callback(socket: ServerSocket, state: String): String {
        val limit = System.nanoTime() + 180000000000L
        while (System.nanoTime() < limit) {
            alive(); socket.soTimeout = ((limit - System.nanoTime()) / 1000000L).toInt().coerceAtLeast(1)
            socket.accept().use { client ->
                client.soTimeout = 3000
                val reader = client.getInputStream().bufferedReader()
                val line = StringBuilder()
                while (line.length < 8192) { val n = reader.read(); if (n < 0 || n == 10) break; line.append(n.toChar()) }
                if (!line.startsWith("GET /callback?")) return@use
                val params = line.toString().substringAfter('?').substringBefore(' ').split('&').associate {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
                val valid = params["state"] == state
                val msg = "Return to Fable to check sign-in."
                client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nCache-Control: no-store\r\nContent-Length: ${msg.length}\r\nConnection: close\r\n\r\n$msg".toByteArray())
                if (!valid) return@use
                if (params.containsKey("error")) throw DustProblem("Browser approval declined.")
                return params["code"]?.takeIf { it.isNotBlank() } ?: throw DustProblem("Approval code missing.")
            }
        }
        throw SocketTimeoutException()
    }
    private fun initialize() {
        val hello = rpc("initialize", JSONObject().put("protocolVersion", protocol).put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "Fable Browser").put("version", "1.85.3")))
        protocol = hello.getString("protocolVersion")
        require(protocol in listOf("2025-11-25", "2025-06-18", "2025-03-26"))
        rpc("notifications/initialized", notify = true)
        val found = mutableListOf<McpSessionManager.Tool>(); val seen = mutableSetOf<String>()
        var cursor = ""
        do {
            require(seen.add(cursor) && seen.size <= 32)
            val page = rpc("tools/list", if (cursor.isEmpty()) JSONObject() else JSONObject().put("cursor", cursor))
            val rows = page.getJSONArray("tools")
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                found.add(McpSessionManager.Tool(row.getString("name"), row.optString("description").take(512), row.optJSONObject("inputSchema")?.toString() ?: "{}"))
            }
            cursor = if (page.isNull("nextCursor")) "" else page.optString("nextCursor")
        } while (cursor.isNotEmpty())
        tools = found.distinctBy { it.name }; alive()
        McpSessionManager.publish(this, McpSessionManager.State(url, connected = true, status = "Connected · ${tools.size} Dust tools", tools = tools, sessionId = sessionId))
    }
    @Synchronized fun open(device: Boolean, allow: Boolean) {
        try {
            try { initialize() } catch (e: Http) {
                if (e.code != 401 || !allow) throw e
                sessionId = ""; id = 0; auth(e.meta, device); initialize()
            }
        } catch (e: Http) { throw DustFailure.explain("sign-in",e.code,detail=e.reason) }
    }
    @Synchronized fun call(tool: McpSessionManager.Tool, args: JSONObject): JSONObject {
        alive(); require(tool in tools)
        val params = JSONObject().put("name", tool.name).put("arguments", args)
        // A write may already have been committed. Do not replay it, even after a timeout.
        val result = try { rpc("tools/call", params) } catch (e: Http) {
            if (e.code!=401 || refresh==null || !tool.name.startsWith("list_") && !tool.name.startsWith("get_"))
                throw DustFailure.explain(tool.name,e.code,detail=e.reason)
            try {
                accept(form(tokenUrl, "grant_type" to "refresh_token", "refresh_token" to refresh!!))
                rpc("tools/call",params)
            } catch (failed:Http) { throw DustFailure.explain(tool.name,failed.code,detail=failed.reason) }
        }
        DustFailure.rejectIfError(tool.name,result)
        return result
    }
}
