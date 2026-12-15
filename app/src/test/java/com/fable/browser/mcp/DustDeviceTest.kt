package com.fable.browser.mcp

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DustDeviceTest {
    @Test fun pendingThenApprovalAndCatalogPagination() {
        val host=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val base="http://127.0.0.1:${host.address.port}"
        val polls=AtomicInteger(); val resource=AtomicBoolean()
        host.createContext("/") { conn ->
            val raw=conn.requestBody.bufferedReader().readText()
            var status=200
            val reply=when(conn.requestURI.path) {
                "/.well-known/oauth-protected-resource/mcp" -> """{"resource":"$base/mcp","authorization_servers":["$base"]}"""
                "/.well-known/oauth-authorization-server" -> """{"device_authorization_endpoint":"$base/device","grant_types_supported":["urn:ietf:params:oauth:grant-type:device_code"],"registration_endpoint":"$base/register","token_endpoint":"$base/token"}"""
                "/register" -> """{"client_id":"test"}"""
                "/device" -> { resource.set("resource=" in raw); """{"user_code":"DEMO-1234","device_code":"fixture","expires_in":30,"interval":1,"verification_uri":"$base/approve"}""" }
                "/token" -> if(polls.incrementAndGet()==1) { status=400; """{"error":"authorization_pending"}""" } else """{"access_token":"demo"}"""
                "/mcp" -> if (conn.requestHeaders.getFirst("Authorization") != "Bearer demo") { status=401; "{}" } else {
                    val req=JSONObject(raw); val id=req.optInt("id")
                    val result=when(req.getString("method")) {
                        "initialize" -> """{"protocolVersion":"2025-11-25"}"""
                        "tools/list" -> if (req.getJSONObject("params").has("cursor")) """{"tools":[{"name":"create_conversation"}]}""" else """{"tools":[{"name":"list_agents"}],"nextCursor":"two"}"""
                        else -> "{}"
                    }
                    """{"jsonrpc":"2.0","id":$id,"result":$result}"""
                }
                else -> {status=404; "{}"}
            }.toByteArray()
            conn.responseHeaders.add("Content-Type","application/json")
            conn.sendResponseHeaders(status,reply.size.toLong()); conn.responseBody.use{it.write(reply)}
        }
        host.start()
        try {
            McpSessionManager.completeMcpHandshake("$base/mcp",System.currentTimeMillis()+30000,true,true,device=true)
            assertTrue(resource.get()); assertEquals(2,polls.get()); assertTrue(McpSessionManager.state.value.connected)
            assertEquals(listOf("list_agents","create_conversation"),McpSessionManager.state.value.tools.map{it.name})
            assertEquals("",McpSessionManager.state.value.code)
        } finally { McpSessionManager.disconnect(); host.stop(0) }
    }
}
