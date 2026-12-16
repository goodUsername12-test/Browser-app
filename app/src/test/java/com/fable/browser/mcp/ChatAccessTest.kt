package com.fable.browser.mcp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import com.fable.browser.mcp.McpSessionManager.Tool

class ChatAccessTest {
    private val agent=Agent("cfg123","@Dust")
    private fun send(properties:String, required:String="[]", agentArg:Agent?=agent):JSONObject {
        val t=Tool("create_conversation","","""{"properties":$properties,"required":$required}""")
        return DustCatalog(listOf(t)).message(t,agentArg,"hi")
    }
    @Test fun nestedMessageUsesConfigurationId() {
        val data=send("""{"podId":{},"workspaceId":{},"title":{},"message":{"type":"object","required":["content","mentions"],"properties":{"content":{"type":"string"},"mentions":{"type":"array","items":{"type":"object","properties":{"configurationId":{}}}}}}}""")
        assertEquals(setOf("message"),data.keysSet()); val row=data.getJSONObject("message")
        assertEquals("hi",row.getString("content"));assertEquals("cfg123",row.getJSONArray("mentions").getJSONObject(0).getString("configurationId"))
    }
    @Test fun requiredAddressBeatsGuessedOptionalId() {
        val data=send("""{"agentId":{},"agentName":{},"visibility":{"enum":["private","workspace"]},"content":{},"blocking":{}}""","""["content","agentName","visibility"]""")
        assertEquals("Dust",data.getString("agentName")); assertFalse(data.has("agentId")); assertEquals("private",data.getString("visibility")); assertFalse(data.has("blocking"))
    }
    @Test fun plainConversationDoesNotRequireInventedAgent() {
        val data=send("""{"message":{"type":"string"},"podId":{}}""",agentArg=null)
        assertEquals(setOf("message"),data.keysSet()); assertEquals("hi",data.getString("message"))
        val catalog=DustCatalog(listOf(Tool("createConversation","","""{"properties":{"message":{"type":"string"}}}""")))
        assertTrue(catalog.canChat); assertFalse(catalog.canPlan)
    }
    @Test fun cannotGuessRequiredPodOrEscalateVisibility() {
        assertTrue(runCatching { send("""{"content":{},"podId":{}}""","""["podId"]""") }.exceptionOrNull() is DustProblem)
        assertTrue(runCatching { send("""{"content":{},"visibility":{"enum":["workspace"]}}""","""["visibility"]""") }.exceptionOrNull() is DustProblem)
    }
    @Test fun noMessageEchoInErrors() {
        val op="create_conversation"
        for (body in listOf("""{"isError":true,"content":[{"type":"text","text":"access denied confidential-text"}]}""",
            """{"structuredContent":{"error":{"type":"access_denied","message":"confidential-text"}}}""",
            """{"content":[{"type":"text","text":"Access denied: confidential-text"}]}""")) {
            val e=runCatching { DustFailure.rejectIfError(op,JSONObject(body)) }.exceptionOrNull()
            assertTrue(e is DustProblem); val detail=e?.message.orEmpty()
            assertTrue(detail.contains("ACCESS_DENIED"));assertFalse(detail.contains("confidential-text"))
        }
        assertTrue(DustFailure.explain(op,403).message.orEmpty().contains("HTTP 403"))
        assertTrue(DustFailure.explain(op,rpc=-32602).message.orEmpty().contains("INVALID_INPUT"))
        assertTrue(DustFailure.explain(op,403,detail="model_disabled").message.orEmpty().contains("MODEL_UNAVAILABLE"))
    }
    @Test fun correctAgentIdAndFilteredAgents() {
        val obj=JSONObject("""{"agents":[{"sId":"wrong","name":"Dust","configurationId":"cfg123"},{"sId":"a","name":"gone","canUse":false},{"sId":"b","name":"old","status":"archived"}]}""")
        assertEquals("cfg123",DustData.agents(listOf(obj)).single().id)
    }
    @Test fun doNotSuppressIdenticalTextInNewAnswer() {
        val msg=JSONObject("""{"role":"assistant","sId":"answer1","content":"hi","agentId":"cfg123"}""")
        val previous=setOf(DustData.stamp(msg)); assertNull(DustData.answer(listOf(msg),agent,null,previous))
        msg.put("sId","answer2");assertEquals("hi",DustData.answer(listOf(msg),agent,null,previous)?.first)
        assertNull(DustData.answer(listOf(msg),null,"hi"))
    }
    @Test fun schemaSupportsStringMentionsAndNestedInitialMessage() {
        val data=send("""{"initialMessage":{"anyOf":[{"type":"null"},{"properties":{"text":{},"mentions":{"items":{"type":"string"}}}}]}}""")
        assertEquals("cfg123",data.getJSONObject("initialMessage").getJSONArray("mentions").getString(0))
    }
}
