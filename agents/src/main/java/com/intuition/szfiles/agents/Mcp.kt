package com.intuition.szfiles.agents

import org.json.JSONArray
import org.json.JSONObject

/** An HTTP answer, whatever carries it (local server, relay frame, on-device service). */
class HttpAnswer(val status: Int, val body: ByteArray = ByteArray(0), val contentType: String? = "application/json") {
    companion object {
        fun json(status: Int, o: Any) = HttpAnswer(status, o.toString().toByteArray())
        fun empty(status: Int) = HttpAnswer(status, ByteArray(0), null)
    }
}

/**
 * The MCP server: streamable HTTP transport (JSON answers only; no server-initiated stream, so GET is 405),
 * JSON-RPC 2.0. The same handler serves every path; the caller identity is always a [Grant].
 */
object Mcp {
    private val VERSIONS = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
    const val SERVER_NAME = "SZ Files"

    suspend fun http(method: String, headers: Map<String, String>, body: ByteArray?, grantId: String): HttpAnswer {
        return when (method.uppercase()) {
            "POST" -> {
                val text = body?.toString(Charsets.UTF_8).orEmpty()
                val out = runCatching { handleText(text, grantId) }.getOrElse {
                    return HttpAnswer.json(400, rpcError(null, -32700, "Parse error"))
                }
                if (out == null) HttpAnswer.empty(202) else HttpAnswer.json(200, out)
            }
            "DELETE" -> HttpAnswer.empty(200)
            else -> HttpAnswer.empty(405) // GET: no server-initiated messages
        }
    }

    /** Handles one JSON-RPC message or a batch; returns the answer, or null when there is nothing to answer. */
    suspend fun handleText(text: String, grantId: String): Any? {
        val t = text.trim()
        return if (t.startsWith("[")) {
            val a = JSONArray(t)
            val out = JSONArray()
            for (i in 0 until a.length()) handleOne(a.getJSONObject(i), grantId)?.let { out.put(it) }
            if (out.length() == 0) null else out
        } else handleOne(JSONObject(t), grantId)
    }

    private suspend fun handleOne(msg: JSONObject, grantId: String): JSONObject? {
        val id = if (msg.has("id")) msg.get("id") else null
        val method = msg.optString("method")
        if (method.isEmpty()) return null // a response from the client; we never ask it anything
        if (id == null) return null       // notification (initialized, cancelled...)
        val params = msg.optJSONObject("params") ?: JSONObject()
        val grant = Store.grant(grantId) ?: return rpcError(id, -32001, "This app's access was removed.")
        return try {
            when (method) {
                "initialize" -> {
                    val asked = params.optString("protocolVersion")
                    Store.logUse(grant.id, null, emptyList())
                    result(id, JSONObject()
                        .put("protocolVersion", if (asked in VERSIONS) asked else VERSIONS[1])
                        .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                        .put("serverInfo", JSONObject().put("name", SERVER_NAME).put("version", "0.1"))
                        .put("instructions", Tools.INSTRUCTIONS))
                }
                "ping" -> result(id, JSONObject())
                "tools/list" -> result(id, JSONObject().put("tools", Tools.definitions(grant)))
                "tools/call" -> {
                    val name = params.optString("name")
                    val args = params.optJSONObject("arguments") ?: JSONObject()
                    val r = Tools.call(name, args, grant)
                    Store.logUse(grant.id, name, r.paths, !r.isError)
                    result(id, JSONObject().put("content", r.content).put("isError", r.isError))
                }
                "resources/list" -> result(id, JSONObject().put("resources", JSONArray()))
                "prompts/list" -> result(id, JSONObject().put("prompts", JSONArray()))
                else -> rpcError(id, -32601, "Method not found: $method")
            }
        } catch (e: Exception) {
            rpcError(id, -32603, e.message ?: "Internal error")
        }
    }

    private fun result(id: Any, r: JSONObject) = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", r)

    fun rpcError(id: Any?, code: Int, message: String): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message))
}
