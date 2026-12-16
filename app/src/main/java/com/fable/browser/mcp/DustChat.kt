package com.fable.browser.mcp

import kotlinx.coroutines.*
import org.json.*
import com.fable.browser.mcp.McpSessionManager.Tool

internal data class Agent(val id: String, val name: String)
internal data class ModelChoice(val provider: String, val model: String, val effort: String = "")
internal data class Reply(val conversation: String, val text: String, val verifiedAgent: Boolean)
internal fun JSONArray?.items() = if (this == null) emptyList() else (0 until length()).map { get(it) }
internal fun JSONObject.field(vararg names: String): String = names.firstNotNullOfOrNull { name ->
    (opt(name) as? String)?.trim()?.takeIf { it.isNotEmpty() }
}.orEmpty()
internal fun JSONObject.keysSet() = keys().asSequence().toSet()
internal fun Tool.properties() = schema().optJSONObject("properties") ?: JSONObject()
internal fun Tool.checkRequired(args: JSONObject) {
    val missing = schema().optJSONArray("required").items().map { it.toString() }.filterNot { args.has(it) }
    if (missing.isNotEmpty()) throw DustProblem("${name} needs ${missing.joinToString()}. Open Dust web for this workspace.")
}
internal class DustCatalog(val tools: List<Tool>) {
    private fun tool(vararg names: String) = names.firstNotNullOfOrNull { key -> tools.singleOrNull {
        val canonical=it.name.replace(Regex("([a-z0-9])([A-Z])"),"$1_$2").lowercase().replace('-','_')
        canonical == key || canonical=="dust_$key" || canonical.endsWith("__$key")
    } }
    val agents = tool("list_agents", "list_agent_configurations", "get_agents", "list_all_published_agents")
    val start = tool("create_conversation", "create_new_conversation")
    val follow = tool("create_message", "post_message", "add_message_to_conversation", "send_message", "create_conversation_message", "post_conversation_message", "add_message", "post_user_message")
    val read = tool("get_conversation_messages", "list_conversation_messages", "get_conversation", "list_messages", "get_messages")
    val models = tool("list_models", "list_available_models")
    val history = tool("list_conversations")
    val canChat get() = start != null
    val canPlan get() = start?.let { ChatBinding.addressed(it) } == true && read != null
    fun body(t: Tool) = ChatBinding.body(t)
    fun selection(t: Tool) = (body(t).optJSONObject("modelSelection") ?: t.properties().optJSONObject("modelSelection"))
    private fun shapes(schema: JSONObject?, depth: Int=0): List<JSONObject> {
        if (schema==null || depth>3) return emptyList()
        return listOf(schema) + listOf("anyOf","oneOf","allOf").flatMap { k ->
            schema.optJSONArray(k).items().filterIsInstance<JSONObject>().flatMap { shapes(it,depth+1) }
        }
    }
    fun offers(t: Tool): List<ModelChoice> = shapes(selection(t)).mapNotNull { shape ->
        val p=shape.optJSONObject("properties") ?: return@mapNotNull null
        fun value(key: String): String? {
            val field = p.optJSONObject(key) ?: return null
            return (field.opt("const") as? String) ?: field.optJSONArray("enum").items().filterIsInstance<String>().singleOrNull()
        }
        ModelChoice(value("providerId") ?: return@mapNotNull null,value("modelId") ?: return@mapNotNull null)
    }.distinct()
    fun efforts(t: Tool, choice: ModelChoice?=null): List<String> {
        return shapes(selection(t)).flatMap { shape ->
            val p=shape.optJSONObject("properties") ?: return@flatMap emptyList<String>()
            val id=p.optJSONObject("modelId")?.field("const").orEmpty()
            val provider=p.optJSONObject("providerId")?.field("const").orEmpty()
            if (choice!=null && ((id.isNotEmpty() && choice.model!=id) || (provider.isNotEmpty() && choice.provider!=provider))) return@flatMap emptyList<String>()
            shapes(p.optJSONObject("reasoningEffort")).flatMap { prop -> prop.optJSONArray("enum").items().filterIsInstance<String>() + listOfNotNull(prop.opt("const") as? String) }
        }.distinct()
    }
    fun imageField(t: Tool) = listOf("imageDataUrl", "imageDataUri").firstOrNull { body(t).optJSONObject(it)?.optString("type") == "string" }
    fun idArgs(t: Tool, conversation: String): JSONObject {
        val key = listOf("conversationId", "conversation_id", "conversationSId", "id").firstOrNull(t.properties()::has)
            ?: throw DustProblem("No supported conversation ID field. Open Dust web.")
        return JSONObject().put(key, conversation)
    }
    fun message(t: Tool, agent: Agent?, content: String, conversation: String = "", choice: ModelChoice? = null, image: String? = null) =
        ChatBinding.build(this,t,agent,content,conversation,choice,image)

}

/** Decode only explicit response envelopes. Never turn arbitrary conversation text into a command. */
internal object DustData {
    fun unpack(result: JSONObject): List<Any> {
        val out = mutableListOf<Any>()
        result.optJSONObject("structuredContent")?.let { out.add(it) }
        for (item in result.optJSONArray("content").items().filterIsInstance<JSONObject>()) {
            val text = when (item.optString("type")) {
                "text" -> item.optString("text")
                "resource" -> item.optJSONObject("resource")?.optString("text").orEmpty()
                else -> ""
            }.trim()
            if (text.isNotBlank()) out.add(runCatching {
                when { text.startsWith("{") -> JSONObject(text); text.startsWith("[") -> JSONArray(text); else -> text }
            }.getOrDefault(text))
        }
        return out
    }
    fun rows(data: List<Any>, vararg containers: String): List<JSONObject> {
        val rows = ArrayList<JSONObject>()
        fun visit(v: Any?, depth: Int) {
            if (depth > 6 || rows.size >= 1000) return
            if (v is JSONArray) v.items().forEach { visit(it, depth+1) }
            if (v is JSONObject) {
                rows.add(v)
                for (k in containers) visit(v.opt(k),depth+1)
            }
        }
        data.forEach { visit(it,0) }; return rows
    }
    fun agents(data: List<Any>) = rows(data,"agents","agentConfigurations","results","data","items","configurations").mapNotNull { row ->
        val config=row.optJSONObject("configuration") ?: row.optJSONObject("agentConfiguration")
        val id = row.field("configurationId","agentConfigurationId","agentConfigurationSId").ifBlank {
            config?.field("sId","configurationId","id").orEmpty().ifBlank { row.field("sId","agentId","id") }
        }
        val name=row.field("name","agentName").ifBlank { config?.field("name").orEmpty() }
        if (id.isNotBlank() && name.isNotBlank() && !row.optBoolean("disabled") && row.optBoolean("canUse",true) && row.field("status") !in setOf("archived","disabled","deleted")) Agent(id,name) else null
    }.distinctBy { it.id }
    fun models(data: List<Any>) = rows(data,"models","results","data").mapNotNull {
        val model = it.field("modelId"); val provider = it.field("providerId")
        if (model.isNotEmpty() && provider.isNotEmpty() && !it.optBoolean("disabled")) ModelChoice(provider, model) else null
    }.distinct()
    fun conversation(data: List<Any>): String {
        for (obj in rows(data,"data","result")) {
            val id = obj.field("conversationId", "conversationSId", "conversation_id").ifEmpty { obj.optJSONObject("conversation")?.field("sId","id").orEmpty() }
                .ifEmpty { if (obj.has("messages") || obj.has("title") || obj.has("visibility")) obj.field("sId","id") else "" }
            if (id.matches(Regex("[a-zA-Z0-9_-]{3,100}"))) return id
        }
        return ""
    }
    fun messages(data: List<Any>) = rows(data,"conversation","messages","content","data","agentMessage","versions","results","items").filter {
        it.field("role","type") in setOf("agent_message","assistant","agent")
    }
    fun stamp(row: JSONObject) = row.field("sId","messageId","id").ifEmpty { "text:"+row.field("content","text","answer") }
    fun answer(data: List<Any>, agent: Agent?, nonce: String?, skip: Set<String> = emptySet()): Pair<String,Boolean>? {
        for (obj in messages(data).asReversed()) {
            if (stamp(obj) in skip) continue
            if (obj.field("role", "type") !in setOf("agent_message", "assistant", "agent")) continue
            val status = obj.field("status")
            if (status in setOf("failed","cancelled","canceled","error")) {
                if (nonce==null && obj.field("agentId", "agentConfigurationId", "configurationId")==agent?.id)
                    throw DustProblem("Agent run stopped. Check Dust for details.")
                continue
            }
            if (status !in setOf("", "succeeded", "done", "completed", "success")) continue
            val from = obj.optJSONObject("configuration") ?: obj.optJSONObject("agentConfiguration") ?: obj.optJSONObject("agent")
            val id = from?.field("sId","id")?.takeIf { it.isNotEmpty() } ?: obj.field("agentId","agentConfigurationId","configurationId")
            if (agent!=null && id.isNotEmpty() && id != agent.id) continue
            val text = obj.field("content","text","answer")
            if (text.isBlank() || (nonce != null && (agent==null || status.isEmpty() || id != agent.id || !text.contains(nonce)))) continue
            return text to (agent!=null && id==agent.id)
        }
        return null
    }
}
internal class DustChat(val wire: DustWire, val catalog: DustCatalog) {
    suspend fun call(t: Tool, args: JSONObject = JSONObject()): List<Any> {
        t.checkRequired(args)
        return runInterruptible(Dispatchers.IO) { DustData.unpack(wire.call(t, args)) }
    }
    suspend fun send(agent: Agent?, prompt: String, conversation: String, choice: ModelChoice?, nonce: String? = null, image: String? = null,
                     onCreated: (String) -> Unit = {}): Reply {
        val t = (if (conversation.isEmpty()) catalog.start else catalog.follow) ?: throw DustProblem("Message tool unavailable. Use Dust web.")
        val read = catalog.read
        suspend fun messages(id: String) = if (read != null) call(read, catalog.idArgs(read, id)) else emptyList()
        if (nonce!=null && (agent==null || !ChatBinding.addressed(t))) throw DustProblem("Agent identity required for tab control.")
        val selected=agent.takeIf { ChatBinding.addressed(t) }
        val payload=catalog.message(t,selected,prompt,conversation,choice,image)
        val previous=if (conversation.isNotEmpty() && nonce==null) DustData.messages(messages(conversation)).map { DustData.stamp(it) }.toSet() else emptySet()
        val data=call(t,payload)
        val id=conversation.ifBlank { DustData.conversation(data) }
        if(id.isNotBlank()) onCreated(id)
        fun answer(rows: List<Any>): Reply? {
            val (text, verified)=DustData.answer(rows,selected,nonce,previous) ?: return null
            return Reply(id,text,verified)
        }
        answer(data)?.let { return it }
        if (id.isNotBlank() && read != null) {
            val deadline = System.nanoTime() + 90000000000L
            repeat(36) { i ->
                delay(if (i < 4) 650L else 2500L)
                currentCoroutineContext().ensureActive()
                val rows = messages(id)
                answer(rows)?.let { return it }
                if (System.nanoTime() > deadline) throw DustProblem("No final agent reply yet. Check Dust before resending.")
            }
        }
        if (nonce != null) throw DustProblem("No verifiable action reply. No input dispatched.")
        if(id.isEmpty()) throw DustProblem("CHAT_UNCONFIRMED · No conversation ID or final reply returned. Check Dust web before resending.")
        return Reply(id, "Thread returned. Check Dust web for the reply.", false)
    }
}
