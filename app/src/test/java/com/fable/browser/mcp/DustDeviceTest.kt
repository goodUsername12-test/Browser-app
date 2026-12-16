package com.fable.browser.mcp

import java.net.ServerSocket
import java.net.InetAddress
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DustDeviceTest {
    @Test fun pendingThenApprovalAndCatalogPagination() {
        val host=ServerSocket(0,16,InetAddress.getByName("127.0.0.1"))
        val base="http://127.0.0.1:${host.localPort}"
        val denied=AtomicInteger(); val greetings=AtomicInteger()
        val polls=AtomicInteger(); val resource=AtomicBoolean()
        fun respond(path: String, raw: String, auth: String?): Pair<Int, ByteArray> {
            var status=200
            val reply=when(path) {
                "/.well-known/oauth-protected-resource/mcp" -> """{"resource":"$base/mcp","authorization_servers":["$base"]}"""
                "/.well-known/oauth-authorization-server" -> """{"device_authorization_endpoint":"$base/device","grant_types_supported":["urn:ietf:params:oauth:grant-type:device_code"],"registration_endpoint":"$base/register","token_endpoint":"$base/token"}"""
                "/register" -> {
                    val registration=JSONObject(raw)
                    require(registration.getJSONArray("response_types").length()==0 && registration.getString("client_name")=="Fable Browser")
                    """{"client_id":"test"}"""
                }
                "/device" -> { resource.set("resource=" in raw); """{"user_code":"DEMO-1234","device_code":"fixture","expires_in":30,"interval":1,"verification_uri":"$base/approve"}""" }
                "/token" -> if(polls.incrementAndGet()==1) { status=400; """{"error":"authorization_pending"}""" } else """{"access_token":"demo"}"""
                "/mcp" -> if (auth != "Bearer demo") { status=401; "{}" } else {
                    val req=JSONObject(raw); val id=req.optInt("id")
                    val result=when(req.getString("method")) {
                        "initialize" -> """{"protocolVersion":"2025-11-25"}"""
                        "tools/list" -> if (req.getJSONObject("params").has("cursor"))
                            """{"tools":[{"name":"create_conversation","inputSchema":{"properties":{"message":{"type":"string"},"agentName":{"type":"string"},"modelSelection":{"properties":{"reasoningEffort":{"enum":["low","high"]}}}}}},{"name":"get_conversation","inputSchema":{"properties":{"conversationId":{"type":"string"}}}}]}"""
                            else """{"tools":[{"name":"list_agents"}],"nextCursor":"two"}"""
                        "tools/call" -> {
                            val params=req.getJSONObject("params"); val args=params.getJSONObject("arguments")
                            when (params.getString("name")) {
                                "list_agents" -> """{"structuredContent":{"agents":[{"name":"Test","sId":"agent-test"}]}}"""
                                "create_conversation" -> {
                                    require(args.getString("agentName")=="Test")
                                    when(args.getString("message")) {
                                        "hi" -> {
                                            require(!args.has("modelSelection") && !args.has("podId")); greetings.incrementAndGet()
                                            """{"structuredContent":{"conversationId":"conv-hi","agentMessage":{"role":"agent_message","configurationId":"agent-test","status":"succeeded","content":"Hello!"}}}"""
                                        }
                                        "restricted" -> { denied.incrementAndGet(); status=403; """{"error":"access_denied"}""" }
                                        else -> {
                                            require(args.getString("message")=="Plan a short wait")
                                            require(args.getJSONObject("modelSelection").getString("reasoningEffort")=="high")
                                            """{"structuredContent":{"conversationId":"conv-test"}}"""
                                        }
                                    }
                                }
                                "get_conversation" -> {
                                    require(args.getString("conversationId")=="conv-test")
                                    val text="""{"nonce":"n-test","steps":[{"op":"wait","ms":25}]}"""
                                    """{"structuredContent":{"messages":[{"role":"agent_message","status":"succeeded","agentId":"agent-test","content":${JSONObject.quote(text)}}]}}"""
                                }
                                else -> """{"isError":true}"""
                            }
                        }
                        else -> "{}"
                    }
                    """{"jsonrpc":"2.0","id":$id,"result":$result}"""
                }
                else -> {status=404; "{}"}
            }.toByteArray()
            return status to reply
        }
        val server=thread(isDaemon=true) {
            while (!host.isClosed) {
                val client=runCatching { host.accept() }.getOrNull() ?: break
                client.use { socket ->
                    socket.soTimeout=3000
                    val reader=socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val path=reader.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                    val headers=HashMap<String,String>()
                    while (true) {
                        val line=reader.readLine() ?: return@use
                        if (line.isEmpty()) break
                        headers[line.substringBefore(':').lowercase()]=line.substringAfter(':').trim()
                    }
                    val size=headers["content-length"]?.toIntOrNull() ?: 0
                    require(size in 0..65536)
                    val body=CharArray(size)
                    var offset=0
                    while (offset<size) {
                        val n=reader.read(body,offset,size-offset); if (n<=0) return@use
                        offset+=n
                    }
                    val (status,reply)=respond(path,String(body),headers["authorization"])
                    val reason=if (status==200) "OK" else "Error"
                    val head="HTTP/1.1 $status $reason\r\nContent-Type: application/json\r\nContent-Length: ${reply.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().use { out -> out.write(head.toByteArray()); out.write(reply) }
                }
            }
        }
        try {
            McpSessionManager.completeMcpHandshake("$base/mcp",System.currentTimeMillis()+30000,true,true,device=true)
            assertTrue(resource.get()); assertEquals(2,polls.get()); assertTrue(McpSessionManager.state.value.connected)
            assertEquals(listOf("list_agents","create_conversation","get_conversation"),McpSessionManager.state.value.tools.map{it.name})
            val catalog=DustCatalog(McpSessionManager.state.value.tools)
            val chat=DustChat(McpSessionManager.session(),catalog)
            runBlocking {
                withTimeout(12000L) {
                    val agent=DustData.agents(chat.call(requireNotNull(catalog.agents))).single()
                    val greeting=chat.send(agent,"hi","",null)
                    assertEquals("conv-hi",greeting.conversation);assertEquals("Hello!",greeting.text);assertEquals(1,greetings.get())
                    val error=runCatching { chat.send(agent,"restricted","",null) }.exceptionOrNull()
                    assertTrue(error?.message.orEmpty().contains("HTTP 403"));assertEquals(1,denied.get())
                    val reply=chat.send(agent,"Plan a short wait","",ModelChoice("fake","local-test","high"),"n-test")
                    assertEquals("conv-test",reply.conversation); assertTrue(reply.verifiedAgent)
                    assertEquals(25,LiveSpec.parse(reply.text,"n-test").single().ms)
                }
            }
            assertEquals("",McpSessionManager.state.value.code)
        } finally { McpSessionManager.disconnect(); host.close(); server.join(1000) }
    }
}
