package com.fable.localbloxd

import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import android.webkit.WebResourceResponse
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class LocalBloxdAssetServer(context: Context, private val pack: ClientPack) {
    private val appContext = context.applicationContext
    private val assets = appContext.assets
    private val ramCache = ConcurrentHashMap<String, ByteArray>(256)
    private val existingFiles: Set<String>
    private val profile = appContext.getSharedPreferences("local_identity", Context.MODE_PRIVATE)
    private val localId = profile.getString("uid", null) ?: java.util.UUID.randomUUID().toString().also {
        profile.edit().putString("uid", it).apply()
    }
    init {
        NativeBloxdBridge.ensureLoaded(appContext)
        if (NativeBloxdBridge.persistedPlayerName.isEmpty()) {
            NativeBloxdBridge.updatePlayerName(appContext, "Player " + localId.take(6))
        }
        existingFiles = setOf("local-device.js", "device-services.mjs", "peer.js", "original-terrain.js", "local_bloxd_engine.js",
            "bloxd_protocol_map.json", "bloxd_world_meta.json", "static/js/7rp1w.156.69c43f4d.chunk.js").map { "bloxd/$it" }.toSet()
    }
    private fun deviceProfile(): String = JSONObject().apply {
        put("name", NativeBloxdBridge.persistedPlayerName)
        put("localId", localId)
        put("cosmetics", JSONObject())
        for (k in listOf("ranks", "availableUserContextTypes", "ownedCosmeticPacks", "recentlyPlayedGames")) put(k, org.json.JSONArray())
        for (k in listOf("accountRecovery", "deleted", "ranksMayChange", "appTrafficCode", "showSuperRankWelcome")) put(k, false)
        for (k in listOf("superRankInfo", "newPlayerDeal", "gifting", "dailyDrop", "personalWorldLobbyName")) put(k, JSONObject.NULL)
        put("totalPlayMinutes", 0)
    }.toString()

    private fun headerValue(requestHeaders: Map<String, String>, name: String): String? {
        requestHeaders[name]?.let { return it }
        for ((k, v) in requestHeaders.entries) {
            if (k.equals(name, ignoreCase = true)) return v
        }
        return null
    }

    private fun reasonPhraseFor(status: Int): String = when (status) {
        200 -> "OK"
        204 -> "No Content"
        206 -> "Partial Content"
        400 -> "Bad Request"
        403 -> "Forbidden"
        404 -> "Not Found"
        409 -> "Conflict"
        416 -> "Range Not Satisfiable"
        435 -> "Offline Action Error"
        500 -> "Internal Server Error"
        else -> if (status in 200..299) "OK" else "Error"
    }

    private fun headers(
        mime: String,
        immutable: Boolean,
        requestHeaders: Map<String, String> = emptyMap(),
        isPreflight: Boolean = false
    ): Map<String, String> {
        val origin = headerValue(requestHeaders, "Origin")?.trim()?.takeIf { it.isNotEmpty() }
        val reqAllowHeaders = headerValue(requestHeaders, "Access-Control-Request-Headers")?.trim()?.takeIf { it.isNotEmpty() }
        val out = LinkedHashMap<String, String>(8)
        if (origin != null) {
            out["Access-Control-Allow-Origin"] = origin
            out["Access-Control-Allow-Credentials"] = "true"
            out["Vary"] = "Origin"
        } else {
            out["Access-Control-Allow-Origin"] = "*"
        }
        out["Access-Control-Allow-Methods"] = "GET, POST, PUT, PATCH, DELETE, OPTIONS"
        out["Access-Control-Allow-Headers"] = reqAllowHeaders
            ?: "Content-Type, Accept, X-Fable-Post-Id, X-Requested-With, Authorization"
        if (isPreflight) {
            out["Access-Control-Max-Age"] = "600"
        }
        out["Cache-Control"] = if (immutable) "public, max-age=31536000, immutable" else "no-store"
        out["Cross-Origin-Resource-Policy"] = "cross-origin"
        if (mime == "text/html") {
            out["Cross-Origin-Opener-Policy"] = "same-origin"
            out["Cross-Origin-Embedder-Policy"] = "require-corp"
            out["Content-Security-Policy"] = "default-src 'self' https://*.bloxd.io data: blob:; script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:; worker-src 'self' blob:; style-src 'self' 'unsafe-inline'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"
        }
        out["Content-Type"] = mime
        return out
    }

    private fun parseByteRange(rangeHeader: String?, totalLen: Int): Pair<Int, Int>? {
        if (rangeHeader.isNullOrBlank() || totalLen <= 0) return null
        val trimmed = rangeHeader.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null
        val spec = trimmed.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startStr = spec.substring(0, dash).trim()
        val endStr = spec.substring(dash + 1).trim()
        return if (startStr.isEmpty()) {
            val suffix = endStr.toIntOrNull() ?: return null
            if (suffix <= 0) return null
            val start = (totalLen - suffix).coerceAtLeast(0)
            start to (totalLen - 1)
        } else {
            val start = startStr.toIntOrNull() ?: return null
            val end = if (endStr.isEmpty()) totalLen - 1 else (endStr.toIntOrNull() ?: return null)
            if (start < 0 || start >= totalLen || end < start) return null
            start to end.coerceAtMost(totalLen - 1)
        }
    }

    private fun responseBytes(
        mime: String,
        bytes: ByteArray,
        status: Int = 200,
        reason: String = reasonPhraseFor(status),
        immutable: Boolean = false,
        requestHeaders: Map<String, String> = emptyMap(),
        isPreflight: Boolean = false
    ): WebResourceResponse {
        val encoding = if (mime.startsWith("text/") || mime.contains("json") || mime.contains("javascript") || mime.contains("svg")) "utf-8" else null
        val hdrs = LinkedHashMap(headers(mime, immutable, requestHeaders, isPreflight))
        hdrs["Accept-Ranges"] = "bytes"
        if (status == 200 && !isPreflight) {
            val rangeHdr = headerValue(requestHeaders, "Range")
            if (!rangeHdr.isNullOrBlank() && bytes.isNotEmpty()) {
                val range = parseByteRange(rangeHdr, bytes.size)
                if (range != null) {
                    val (start, end) = range
                    val sliceLen = end - start + 1
                    val slice = bytes.copyOfRange(start, end + 1)
                    hdrs["Content-Range"] = "bytes $start-$end/${bytes.size}"
                    hdrs["Content-Length"] = sliceLen.toString()
                    return WebResourceResponse(
                        mime.substringBefore(';'),
                        encoding,
                        206,
                        "Partial Content",
                        hdrs,
                        ByteArrayInputStream(slice)
                    )
                } else {
                    hdrs["Content-Range"] = "bytes */${bytes.size}"
                    hdrs["Content-Length"] = "0"
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        416,
                        "Range Not Satisfiable",
                        hdrs,
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
            }
        }
        hdrs["Content-Length"] = bytes.size.toString()
        return WebResourceResponse(
            mime.substringBefore(';'),
            encoding,
            status,
            reason,
            hdrs,
            ByteArrayInputStream(bytes)
        )
    }

    private fun responseJson(
        status: Int,
        json: String,
        requestHeaders: Map<String, String>
    ): WebResourceResponse = responseBytes(
        mime = "application/json",
        bytes = json.toByteArray(Charsets.UTF_8),
        status = status,
        reason = reasonPhraseFor(status),
        immutable = false,
        requestHeaders = requestHeaders
    )

    private fun responseAsset(
        assetPath: String,
        mime: String,
        immutable: Boolean,
        requestHeaders: Map<String, String>
    ): WebResourceResponse? {
        if (assetPath.split('/').any { it == ".." }) return null
        ramCache[assetPath]?.let { cached ->
            return responseBytes(mime, cached, 200, "OK", immutable, requestHeaders)
        }
        if (assetPath !in existingFiles) return null
        val stream: InputStream = runCatching {
            assets.open(assetPath, AssetManager.ACCESS_STREAMING)
        }.getOrNull() ?: return null
        val availableEst = runCatching { stream.available() }.getOrDefault(0)
        val wantsRange = !headerValue(requestHeaders, "Range").isNullOrBlank()
        if ((availableEst in 1..(256 * 1024)) || (wantsRange && availableEst in 1..(2 * 1024 * 1024))) {
            val bytes = runCatching { stream.use { it.readBytes() } }.getOrNull() ?: return null
            if (bytes.size <= 256 * 1024) {
                ramCache[assetPath] = bytes
            }
            return responseBytes(mime, bytes, 200, "OK", immutable, requestHeaders)
        }
        val encoding = if (mime.startsWith("text/") || mime.contains("json") || mime.contains("javascript") || mime.contains("svg")) "utf-8" else null
        val hdrs = LinkedHashMap(headers(mime, immutable, requestHeaders))
        hdrs["Accept-Ranges"] = "bytes"
        return WebResourceResponse(
            mime.substringBefore(';'),
            encoding,
            200,
            "OK",
            hdrs,
            stream
        )
    }

    private fun guessMime(path: String): String {
        val lower = path.lowercase(Locale.US)
        return when {
            lower.endsWith(".html") -> "text/html"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".wasm") -> "application/wasm"
            lower.endsWith(".woff2") -> "font/woff2"
            lower.endsWith(".ttf") -> "font/ttf"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".glb") -> "model/gltf-binary"
            lower.endsWith(".mp3") -> "audio/mpeg"
            lower.endsWith(".ogg") -> "audio/ogg"
            else -> "application/octet-stream"
        }
    }

    fun intercept(
        uri: Uri,
        method: String,
        requestHeaders: Map<String, String> = emptyMap(),
        mainFrame: Boolean = false
    ): WebResourceResponse {
        // Handle CORS preflight immediately without consuming any staged POST body token
        if (method.equals("OPTIONS", ignoreCase = true)) {
            return responseBytes(
                mime = "text/plain",
                bytes = ByteArray(0),
                status = 200,
                reason = "OK",
                immutable = false,
                requestHeaders = requestHeaders,
                isPreflight = true
            )
        }

        val host = (uri.host ?: "").lowercase(Locale.US)
        val rawPath = uri.path ?: "/"
        val postToken = headerValue(requestHeaders, "X-Fable-Post-Id")
        val postBodyBytes = if (!postToken.isNullOrBlank()) {
            NativeBloxdBridge.consumeStagedPostBody(postToken)
        } else {
            null
        }

        if (uri.scheme != "https" || !(host == "bloxd.io" || host.endsWith(".bloxd.io")) || rawPath.contains("..") || rawPath.length > 2048) {
            return responseJson(403, "{}", requestHeaders)
        }
        val rel = rawPath.trimStart('/')
        if (method == "GET" || method == "HEAD") {
            val page = host == "bloxd.io" && (mainFrame || ClientRoutes.action(rawPath) == null)
            val target = if (page) "index.html" else ClientRoutes.asset(rel)
            ClientRoutes.readForDevice(pack, target)?.let { return responseBytes(guessMime(target), it, 200, "OK", false, requestHeaders) }
            responseAsset("bloxd/$target", guessMime(target), false, requestHeaders)?.let { return it }
        }
        if (rawPath.endsWith("/index/name/update")) {
            val (status, json) = NativeBloxdBridge.handleNameUpdateHttp(
                appContext,
                postBodyBytes,
                uri.getQueryParameter("name")
            )
            return responseJson(status, json, requestHeaders)
        }

        if (rawPath.endsWith("/index/metrics/cookies")) {
            return responseJson(200, deviceProfile(), requestHeaders)
        }

        if (rawPath.endsWith("/index/schematic/get-owned-schematics")) {
            return responseJson(200, "[]", requestHeaders)
        }

        if (rawPath.endsWith("/code/get-lobby-code")) {
            val (status, json) = NativeBloxdBridge.handleGetLobbyCodeHttp(
                appContext,
                postBodyBytes,
                uri.getQueryParameter("path")
            )
            return responseJson(status, json, requestHeaders)
        }

        if (rawPath.endsWith("/code/get-code-block")) {
            val (status, json) = NativeBloxdBridge.handleGetCodeBlockHttp(
                appContext,
                postBodyBytes,
                uri.getQueryParameter("pos")
            )
            return responseJson(status, json, requestHeaders)
        }

        if (rawPath.endsWith("/code/collab-push")) {
            val (status, json) = NativeBloxdBridge.handleCollabPushHttp(appContext, postBodyBytes)
            return responseJson(status, json, requestHeaders)
        }

        if (rawPath.endsWith("/code/collab-pull")) {
            val (status, json) = NativeBloxdBridge.handleCollabPullHttp(appContext, postBodyBytes)
            return responseJson(status, json, requestHeaders)
        }

        if (rawPath.endsWith("/code/schematics")) {
            val (status, json) = NativeBloxdBridge.handleSchematicsHttp(appContext, postBodyBytes)
            return responseJson(status, json, requestHeaders)
        }

        if (rawPath.contains("/social/bloxd-matchmake")) {
            val json = NativeBloxdBridge.handleMatchmakeHttp(
                appContext,
                postBodyBytes,
                uri.getQueryParameter("game"),
                uri.getQueryParameter("lobby")
            )
            return responseJson(200, json, requestHeaders)
        }

        if (rawPath.contains("/matchmake/joinOrCreate/") || rawPath.contains("/matchmake/join/") || rawPath.contains("/matchmake/create/") || rawPath.contains("/matchmake/reconnect/")) {
            val json = NativeBloxdBridge.handleColyseusMatchmakeHttp(appContext, rawPath, postBodyBytes)
            return responseJson(200, json, requestHeaders)
        }

        return when (rawPath) {
            "/social/get-published-game-previews" -> responseJson(200, "{\"results\":[],\"hasMore\":false}", requestHeaders)
            "/social/get-top-published-game-previews" -> responseJson(200, "{}", requestHeaders)
            "/persisted/keep-alive" -> responseJson(200, "{}", requestHeaders)
            "/social/get-friends", "/social/get-notifications" -> responseJson(200, "[]", requestHeaders)
            else -> responseJson(404, "{\"error\":\"unavailable_offline\"}", requestHeaders)
        }
    }
}
