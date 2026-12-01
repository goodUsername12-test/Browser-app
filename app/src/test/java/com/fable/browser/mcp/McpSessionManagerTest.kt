package com.fable.browser.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class McpSessionManagerTest {

    @Test
    fun `normalizes Dust MCP URLs and parses WWW-Authenticate resource_metadata`() {
        assertEquals("https://dust.tt/mcp", McpSessionManager.normalizeEndpointUrl("https://dust.tt/api/mcp").first)
        assertEquals("https://dust.tt/mcp", McpSessionManager.normalizeEndpointUrl("dust.tt").first)
        assertEquals("https://eu.dust.tt/mcp", McpSessionManager.normalizeEndpointUrl("https://eu.dust.tt/api/mcp").first)
        assertEquals("local://fable-mcp", McpSessionManager.normalizeEndpointUrl("").first)

        val metaUrl = McpSessionManager.parseResourceMetadataUrl(
            """Bearer realm="dust", resource_metadata="https://dust.tt/.well-known/oauth-protected-resource/mcp""""
        )
        assertEquals("https://dust.tt/.well-known/oauth-protected-resource/mcp", metaUrl)
        val (ver, chal) = McpSessionManager.generatePkcePair()
        assertTrue(ver.length >= 40)
        assertTrue(chal.length >= 40)
    }

    @Test
    fun `end to end OAuth 2_1 PKCE DCR resource parameter and SSE MCP handshake succeeds`() {
        val sawResourceInAuth = AtomicBoolean(false)
        val sawResourceInToken = AtomicBoolean(false)
        val sawPkceInAuth = AtomicBoolean(false)
        val mockServer = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port = mockServer.localPort
        val baseUrl = "http://127.0.0.1:$port"
        val mcpUrl = "$baseUrl/mcp"
        val running = AtomicBoolean(true)

        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { mockServer.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        val reqLine = reader.readLine().orEmpty()
                        val parts = reqLine.split(' ')
                        val method = parts.getOrElse(0) { "GET" }
                        val path = parts.getOrElse(1) { "/" }
                        val headers = HashMap<String, String>()
                        var contentLen = 0
                        while (true) {
                            val h = reader.readLine() ?: break
                            if (h.isEmpty()) break
                            val k = h.substringBefore(':').trim().lowercase()
                            val v = h.substringAfter(':').trim()
                            headers[k] = v
                            if (k == "content-length") contentLen = v.toIntOrNull() ?: 0
                        }
                        val bodyChars = CharArray(contentLen)
                        var read = 0
                        while (read < contentLen) {
                            val r = reader.read(bodyChars, read, contentLen - read)
                            if (r <= 0) break
                            read += r
                        }
                        val body = String(bodyChars, 0, read)

                        fun respond(status: String, ctype: String, payload: String, extraHeaders: String = "") {
                            val bytes = payload.toByteArray(Charsets.UTF_8)
                            val hdr = "HTTP/1.1 $status\r\nContent-Type: $ctype\r\nContent-Length: ${bytes.size}\r\n${extraHeaders}Connection: close\r\n\r\n"
                            s.getOutputStream().write(hdr.toByteArray(Charsets.US_ASCII))
                            s.getOutputStream().write(bytes)
                            s.getOutputStream().flush()
                        }

                        when {
                            path == "/.well-known/oauth-protected-resource/mcp" || path == "/.well-known/oauth-protected-resource" -> {
                                respond("200 OK", "application/json", """{"resource":"$mcpUrl","authorization_servers":["$baseUrl"]}""")
                            }
                            path == "/.well-known/oauth-authorization-server" -> {
                                respond("200 OK", "application/json", """{"authorization_endpoint":"$baseUrl/oauth2/authorize","token_endpoint":"$baseUrl/oauth2/token","registration_endpoint":"$baseUrl/oauth2/register","scopes_supported":["openid","offline_access"]}""")
                            }
                            path == "/oauth2/register" && method == "POST" -> {
                                respond("201 Created", "application/json", """{"client_id":"fable_test_client_123"}""")
                            }
                            path == "/oauth2/token" && method == "POST" -> {
                                if (body.contains("resource=") && body.contains("code_verifier=")) {
                                    sawResourceInToken.set(true)
                                }
                                respond("200 OK", "application/json", """{"access_token":"dust_test_tok_999","refresh_token":"dust_ref_888","token_type":"Bearer"}""")
                            }
                            path == "/mcp" && method == "POST" -> {
                                val auth = headers["authorization"].orEmpty()
                                if (auth != "Bearer dust_test_tok_999") {
                                    respond("401 Unauthorized", "application/json", """{"error":"unauthorized"}""",
                                        "WWW-Authenticate: Bearer resource_metadata=\"$baseUrl/.well-known/oauth-protected-resource/mcp\"\r\n")
                                } else if (body.contains("\"initialize\"")) {
                                    val sse = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\",\"serverInfo\":{\"name\":\"MockDustMCP\"}}}\n\n"
                                    respond("200 OK", "text/event-stream", sse, "Mcp-Session-Id: sid_dust_42\r\n")
                                } else if (body.contains("\"tools/list\"")) {
                                    val sse = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"dust_search\",\"description\":\"Search Dust\"}]}}\n\n"
                                    respond("200 OK", "text/event-stream", sse)
                                } else {
                                    respond("202 Accepted", "application/json", "")
                                }
                            }
                            else -> respond("404 Not Found", "text/plain", "not found")
                        }
                    }
                }
            }
        }

        try {
            McpSessionManager.clearOAuthSession()
            // Simulate the browser opening the OAuth authorize URL and redirecting to Fable's loopback callback!
            McpSessionManager.setAuthUrlLauncher { authUrl ->
                thread(isDaemon = true) {
                    val q = URI(authUrl).rawQuery.orEmpty()
                    val map = q.split('&').associate {
                        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
                    }
                    if (map["resource"] == mcpUrl) sawResourceInAuth.set(true)
                    if (!map["code_challenge"].isNullOrBlank() && map["code_challenge_method"] == "S256") sawPkceInAuth.set(true)
                    val redirect = map["redirect_uri"]!!
                    val st = map["state"]!!
                    val cbConn = URI("$redirect?code=auth_code_777&state=$st").toURL().openConnection()
                    cbConn.getInputStream().use { it.readBytes() }
                }
            }
            val ok = McpSessionManager.completeMcpHandshake(mcpUrl, System.currentTimeMillis() + 60_000L, automaticAuth = true, allowOAuthFlow = true)
            assertTrue("Expected OAuth + MCP handshake to succeed", ok)
            assertTrue("Expected RFC 8707 resource parameter in authorize request", sawResourceInAuth.get())
            assertTrue("Expected PKCE S256 in authorize request", sawPkceInAuth.get())
            assertTrue("Expected RFC 8707 resource parameter in token exchange", sawResourceInToken.get())
            assertTrue(McpSessionManager.state.value.tools.any { it.name == "dust_search" })
            assertEquals("sid_dust_42", McpSessionManager.state.value.sessionId)
        } finally {
            McpSessionManager.disconnect("test done")
            McpSessionManager.setAuthUrlLauncher(null)
            running.set(false)
            runCatching { mockServer.close() }
            serverThread.join(1000)
        }
    }
}
