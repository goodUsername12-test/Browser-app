package com.fable.browser.mcp

import com.fable.browser.mcp.McpSessionManager.Tool
import org.json.JSONArray
import org.json.JSONObject

/** Only attach the identifiers requested by the signed-in server. Never infer a Pod or a user. */
internal object ChatBinding {
    private val messageKeys = listOf("message", "initialMessage", "userMessage", "initial_message")
    private val textKeys = listOf("content", "message", "text", "prompt", "messageContent", "userMessage", "initialMessage", "initial_message", "message_content")
    private val targets = listOf("mentions", "agentConfigurationId", "agentConfigurationSId", "agentSId", "agentId", "agent_id", "agentConfigurationIds", "agentIds", "agentName", "agent_name", "agentNames", "agent")
    private val requiredOnly = setOf("title", "blocking", "visibility", "context")
    private fun required(shape: JSONObject) = shape.optJSONArray("required").items().filterIsInstance<String>()
    private fun props(shape: JSONObject) = shape.optJSONObject("properties") ?: JSONObject()
    private fun reject() : Nothing = throw DustProblem("CHAT_SCHEMA · This tool requires a different message format. Use Dust web. Nothing sent.")
    private fun alternatives(value: JSONObject): List<JSONObject> = listOf(value) + listOf("anyOf","oneOf","allOf").flatMap { value.optJSONArray(it).items().filterIsInstance<JSONObject>() }
    private fun objectShape(value: JSONObject?): JSONObject? = value?.let { v -> alternatives(v).firstOrNull { it.has("properties") } }
    private fun nested(top: JSONObject): Pair<String,JSONObject>? = messageKeys.firstNotNullOfOrNull { key ->
        objectShape(props(top).optJSONObject(key))?.takeIf { shape -> textKeys.any { props(shape).has(it) } }?.let { key to it }
    }
    fun body(t: Tool): JSONObject = props(nested(t.schema())?.second ?: t.schema())
    fun addressed(t: Tool) = targets.any { body(t).has(it) || t.properties().has(it) }
    private fun textField(shape: JSONObject): String {
        val fields = props(shape)
        return (required(shape)+textKeys).firstOrNull { key -> key in textKeys && fields.has(key) &&
            fields.optJSONObject(key)?.optString("type") !in listOf("object","array","integer","number","boolean") } ?: reject()
    }
    private fun reference(shape: JSONObject, agent: Agent, fallback: String): Any {
        val objectSchema = objectShape(shape)
        val id = agent.id; val name = agent.name.removePrefix("@")
        if (objectSchema == null && shape.optString("type")=="string") return if (fallback=="name") name else id
        if (objectSchema == null && fallback=="name" && shape.optString("type")!="object") return name
        val fields = objectSchema?.let { props(it) } ?: JSONObject()
        val key = listOf("configurationId","agentConfigurationId","agentId","sId","id","name","agentName").firstOrNull { fields.has(it) }
            ?: if (objectSchema==null) "configurationId" else reject()
        val ref = JSONObject().put(key, if (key=="agentName" || key=="name") name else id)
        if (objectSchema!=null) for (required in required(objectSchema)) {
            if (ref.has(required)) continue
            val field = fields.optJSONObject(required)
            when {
                required in listOf("name","agentName") -> ref.put(required,name)
                required=="type" && (field?.field("const")=="agent" || "agent" in field?.optJSONArray("enum").items()) -> ref.put(required,"agent")
                else -> reject()
            }
        }
        return ref
    }
    private fun fill(shape: JSONObject, out: JSONObject, agent: Agent?, content: String, withContent: Boolean, bindTarget: Boolean) {
        val fields = props(shape); val req = required(shape)
        if (withContent) out.put(textField(shape),content)
        val declared = targets.filter { fields.has(it) }
        if (bindTarget || declared.any { it in req }) {
            val wanted = declared.filter { it in req }.ifEmpty { declared.take(1) }
            for (key in wanted) {
                if (agent==null) { if (key in req) reject() else continue }
                val schema = fields.optJSONObject(key) ?: JSONObject()
                val name = agent.name.removePrefix("@")
                val value: Any = when (key) {
                    "mentions" -> JSONArray().put(reference(schema.optJSONObject("items") ?: JSONObject(),agent,"configurationId"))
                    "agentName","agent_name" -> name
                    "agent" -> reference(schema,agent,"name")
                    "agentConfigurationIds","agentIds" -> JSONArray().put(agent.id)
                    "agentNames" -> JSONArray().put(name)
                    else -> agent.id
                }
                out.put(key,value)
            }
        }
        for (key in req) if (key in requiredOnly && !out.has(key)) {
            val field = fields.optJSONObject(key) ?: JSONObject()
            when (key) {
                "title" -> out.put(key,"Fable chat")
                "blocking" -> out.put(key,false)
                "visibility" -> {
                    val choices=field.optJSONArray("enum").items()
                    if (choices.isNotEmpty() && "private" !in choices) reject()
                    out.put(key,"private")
                }
                "context" -> {
                    val ctx=JSONObject(); val ctxShape=objectShape(field) ?: reject()
                    for (k in required(ctxShape)) {
                        if (k!="timezone") reject()
                        ctx.put(k,java.util.TimeZone.getDefault().id)
                    }
                    out.put(key,ctx)
                }
            }
        }
    }
    fun build(catalog: DustCatalog,t: Tool,agent: Agent?,content:String,conversation:String,choice:ModelChoice?,image:String?):JSONObject {
        require(content.isNotBlank() && content.length<=24000)
        val root=t.schema(); val nested=nested(root)
        val args=if (conversation.isBlank()) JSONObject() else catalog.idArgs(t,conversation)
        val msg=if (nested!=null) JSONObject().also { args.put(nested.first,it) } else args
        val inside=nested!=null && targets.any { props(nested.second).has(it) }
        val requiredOuter=targets.any { it in required(root) }
        fill(root,args,agent,content,nested==null,!inside || requiredOuter)
        if (nested!=null) fill(nested.second,msg,agent,content,true,inside && !requiredOuter)
        if (choice!=null) {
            if(catalog.selection(t)==null) throw DustProblem("No model override on this tool. Choose Agent default before sending.")
            require(choice.provider.isNotBlank() && choice.model.isNotBlank())
            val model = JSONObject().put("providerId",choice.provider).put("modelId",choice.model)
            if(choice.effort.isNotBlank()) {
                if(choice.effort !in catalog.efforts(t,choice)) throw DustProblem("Reasoning choice unavailable. Select the agent default.")
                model.put("reasoningEffort",choice.effort)
            }
            (if(body(t).has("modelSelection")) msg else args).put("modelSelection",model)
        }
        if(image!=null) msg.put(catalog.imageField(t) ?: reject(),image)
        if(nested!=null && required(nested.second).any { !msg.has(it) }) reject()
        if(required(root).any { !args.has(it) }) reject()
        return args
    }
}
