package com.fable.browser.mcp

import org.json.*
import org.junit.Assert.*
import org.junit.Test

class DustStudioTest {
    private fun parse(actions:String) = LiveSpec.parse("""{"nonce":"abc","steps":[$actions]}""","abc")
    @Test fun endpoints() {
        for (url in listOf("http://dust.tt/mcp","https://dust.tt.example/mcp","https://a@dust.tt/mcp","https://dust.tt/mcp?x=1"))
            assertTrue(runCatching { DustWire(url) }.isFailure)
        DustWire(McpSessionManager.GLOBAL).close(); DustWire(McpSessionManager.EU).close()
    }
    @Test fun noPrivatePages() {
        for (url in listOf("file:///a","http://example.org","https://example.org/%6cogin","https://signin.dust.tt/","https://example.org/payments","https://127.0.0.1/","https://a@example.org/","about:blank","https://example.org/#password"))
            assertFalse(url,LiveSpec.publicPage(url))
        assertTrue(LiveSpec.publicPage("https://example.org/play"))
    }
    @Test fun batchBounds() {
        for (s in listOf("", """{"op":"eval"}""","""{"op":"hold","keys":["W"],"ms":3001}""","""{"op":"hold","keys":["HOME"]}""",
            """{"op":"tap","x":0.5,"y":1}""", """{"op":"tap","x":0,"y":1001}""", """{"op":"wait","ms":"1"}""",
            """{"op":"replace","value":"a\nb"}""", """{"op":"scroll","x":1,"y":1,"x2":1,"y2":3}""",
            """{"op":"back"},{"op":"reload"}""", """{"op":"clear","extra":true}""", List(17){"""{"op":"measure"}"""}.joinToString(","),
            List(5){"""{"op":"wait","ms":2000}"""}.joinToString(","))) assertTrue(s,runCatching { parse(s) }.isFailure)
    }
    @Test fun nonceRequired() {
        assertTrue(runCatching { LiveSpec.parse("""{"nonce":"old","steps":[{"op":"clear"}]}""","abc") }.isFailure)
    }
    @Test fun independentModes() {
        val a=parse("""{"op":"hold","keys":["W","D"],"ms":321},{"op":"insert","value":"Hi 🎻"},{"op":"tap","x":0,"y":1000}""")
        assertEquals(321,a.first().ms); assertEquals(2,a.first().keys.size); assertEquals("Hi 🎻",a[1].value)
        assertFalse(a.first().ask(ControlMode.FAST)); assertTrue(a.first().ask(ControlMode.RISK))
        assertTrue(a[1].ask(ControlMode.FAST)); assertTrue(a.last().ask(ControlMode.FAST))
        assertTrue(Action("hold", keys=listOf("ENTER")).ask(ControlMode.FAST))
        assertTrue(Action("wait").ask(ControlMode.ASK))
    }
    @Test fun pixelEdges() {
        for (w in listOf(1,2,320,1024,1920,3840,8192)) for (n in 0..1000) assertTrue(LiveSpec.pixel(n,w) in 0f..(w-1).toFloat())
        assertEquals(1079f,LiveSpec.pixel(1000,1080),0f)
    }
    @Test fun localCompute() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",LiveSpec.compute(Action("sha256",value="abc")))
        assertEquals("1 characters, 4 bytes",LiveSpec.compute(Action("count",value="🎻")))
    }
    @Test fun modelsAreNotInvented() {
        val t=McpSessionManager.Tool("create_conversation","","""{"properties":{"agentName":{},"message":{"type":"string"},"modelSelection":{"properties":{"reasoningEffort":{"enum":["medium","high"]}}}}}""")
        val cat=DustCatalog(listOf(t)); val agent=Agent("abc","Assistant")
        val args=cat.message(t,agent,"Hello",choice=ModelChoice("future","unlisted","high"))
        assertEquals("Assistant",args.getString("agentName")); assertEquals("high",args.getJSONObject("modelSelection").getString("reasoningEffort"))
        assertFalse(cat.message(t,agent,"hi").has("modelSelection"))
        assertTrue(runCatching { cat.message(t,agent,"hi",choice=ModelChoice("a","b","maximal")) }.isFailure)
        assertTrue(runCatching { cat.message(t.copy(inputSchema="""{"properties":{"message":{},"agentId":{}}}"""),agent,"hi",choice=ModelChoice("a","b")) }.isFailure)
    }
    @Test fun verifySenderAndStatus() {
        val message=JSONObject().put("role","agent_message").put("status","succeeded").put("agentId","a").put("content","nonce-2")
        val a=Agent("a","x"); val rows=listOf(JSONObject().put("messages",JSONArray().put(message)))
        assertEquals(true,DustData.answer(rows,a,"nonce-2")?.second)
        assertNull(DustData.answer(rows,a,"nonce-1")); assertNull(DustData.answer(rows,Agent("b","y"),"nonce-2"))
        message.put("role","user_message"); assertNull(DustData.answer(rows,a,"nonce-2"))
        message.put("role","agent_message").put("status","created"); assertNull(DustData.answer(rows,a,"nonce-2"))
    }
    @Test fun modelSpecificEffortAndIsolateConsent() {
        val t=McpSessionManager.Tool("create_conversation","","""{"properties":{"modelSelection":{"oneOf":[{"properties":{"providerId":{"const":"p"},"modelId":{"const":"alpha"},"reasoningEffort":{"enum":["low","medium"]}}},{"properties":{"providerId":{"const":"p"},"modelId":{"const":"beta"},"reasoningEffort":{"enum":["max"]}}}]}}}""")
        val cat=DustCatalog(listOf(t)); assertEquals(2,cat.offers(t).size)
        assertEquals(listOf("max"),cat.efforts(t,ModelChoice("p","beta")))
        assertTrue(parse("""{"op":"isolate","value":"String(6*7)"}""").single().ask(ControlMode.FAST))
    }
    @Test fun structuredContent() {
        val result=JSONObject("""{"structuredContent":{"agents":[{"sId":"agent123","name":"Custom"}],"conversation":{"sId":"conv123"}}}""")
        val parsed=DustData.unpack(result); assertEquals("conv123",DustData.conversation(parsed)); assertEquals("Custom",DustData.agents(parsed).single().name)
    }
}
