package com.fable.browser.mcp

import org.json.JSONObject

/** Inspect server failures in memory. Never surface raw messages, request bodies, headers or credentials. */
internal object DustFailure {
    fun explain(operation:String, http:Int=0, rpc:Int=0, detail:String=""): DustProblem {
        val reason=detail.take(8192).lowercase().replace('_',' ').replace('-',' ')
        val tool=operation.takeIf { it.matches(Regex("[A-Za-z0-9_./-]{1,70}")) } ?: "request"
        val stage=when {
            http>0 -> "$tool · HTTP $http"
            rpc!=0 -> "$tool · RPC $rpc"
            else -> "$tool · MCP"
        }
        val message=when {
            http==401 || "invalid token" in reason || "token expired" in reason || "unauthenticated" in reason -> "AUTH_REQUIRED · Sign in again and select the correct workspace."
            "model disabled" in reason || "model not allowed" in reason || "model unavailable" in reason || "reasoning effort" in reason -> "MODEL_UNAVAILABLE · Switch to Agent default, then try again."
            "agent" in reason && listOf("not found","not allowed","cannot use","forbidden","access denied","not accessible").any { it in reason } -> "AGENT_ACCESS · Refresh agents or select one you can use in Dust."
            "insufficient scope" in reason -> "SCOPE_REQUIRED · Reconnect to the correct workspace or use Dust web."
            http==403 || listOf("access denied","forbidden","permission denied","not authorized","not allowed","not permitted").any { it in reason } -> "ACCESS_DENIED · Check the workspace and agent in Dust web. If access differs, ask an admin to check MCP access."
            http==429 || "rate limit" in reason -> "RATE_LIMIT · Wait before retrying."
            http==400 || http==422 || rpc == -32602 || "invalid arguments" in reason || "invalid params" in reason -> "INVALID_INPUT · Unsupported message format. Check the tool schema or use Dust web."
            http==404 || rpc == -32601 -> "NOT_FOUND · Reconnect to refresh the tool catalog and verify the thread."
            else -> "REQUEST_FAILED · Check the conversation in Dust before retrying."
        }
        return DustProblem("$stage · $message")
    }
    fun rejectIfError(operation:String, result:JSONObject) {
        val structured=result.optJSONObject("structuredContent")
        if(result.optBoolean("isError") || !result.isNull("error") || (structured!=null &&
                (!structured.isNull("error") || (structured.has("success") && !structured.optBoolean("success",true))))) {
            throw explain(operation,detail=result.toString())
        }
        if (structured==null) {
            val item=result.optJSONArray("content")?.optJSONObject(0)
            val text=item?.field("text").orEmpty().trim()
            if (text.length<=8192 && text.startsWith("{")) {
                val obj=runCatching { JSONObject(text) }.getOrNull()
                if (obj!=null && !obj.isNull("error") && !obj.has("messages")) throw explain(operation,detail=text)
            }
            if (Regex("^(?:error[: ]+)?(?:access[ _]denied|permission denied|forbidden|unauthenticated)(?:[ .:]|$)",RegexOption.IGNORE_CASE).containsMatchIn(text))
                throw explain(operation,detail=text)
        }
    }
}
