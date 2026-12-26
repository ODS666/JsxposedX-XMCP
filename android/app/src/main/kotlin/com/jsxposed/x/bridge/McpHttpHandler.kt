package com.jsxposed.x.bridge

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fi.iki.elonen.NanoHTTPD
import java.io.IOException

/**
 * MCP over HTTP（streamable-http transport）。
 *
 * 目的：让 MCP 客户端直接填一个 URL 就能连，不需要电脑上再跑 node 转接脚本。
 *
 * 端点：
 *   POST /mcp   JSON-RPC 请求 → JSON 响应（application/json）
 *              或 SSE 流（text/event-stream，客户端 Accept 里带 text/event-stream 时）
 *   GET  /mcp   返回服务信息（便于浏览器里确认服务活着）
 *   OPTIONS     CORS 预检
 *
 * 与 WebSocket 的关系：完全复用同一套 [McpExtras] / [McpTools] 分派逻辑，
 * 只是换个传输层。WS 保留（兼容已有客户端与事件推送），HTTP 是新增的便捷入口。
 *
 * 安全：与 WS 一致读 /data/local/tmp/jsx.token，请求头 Authorization: Bearer <token>
 *       或 query 参数 ?token=<token> 均可。
 */
class McpHttpHandler(
    private val requestHandler: (Map<String, Any?>) -> Map<String, Any?>,
    private val deviceInfo: Map<String, Any>,
    private val token: String,
    private val activity: HttpActivity,
) {
    companion object {
        private const val TAG = "McpHttp"
        const val PATH = "/mcp"
        private const val PROTOCOL_VERSION = "2024-11-05"
    }

    private val gson = Gson()

    /** 处理一次 HTTP 请求；返回 null 表示「不是 MCP 请求」，交回 NanoWSD 处理 WS 升级 */
    fun handle(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response? {
        val uri = session.uri ?: return null
        if (!uri.startsWith(PATH)) return null

        return try {
            when (session.method) {
                NanoHTTPD.Method.OPTIONS -> cors(NanoHTTPD.Response.Status.OK, "")
                NanoHTTPD.Method.GET -> handleGet(session)
                NanoHTTPD.Method.POST -> handlePost(session)
                NanoHTTPD.Method.DELETE -> {
                    if (!authorized(session)) return unauthorized()
                    val id = session.headers["mcp-session-id"]
                    if (id.isNullOrBlank()) return cors(NanoHTTPD.Response.Status.BAD_REQUEST, "")
                    activity.end(id)
                    cors(NanoHTTPD.Response.Status.OK, "")
                }
                else -> jsonRpcError(null, -32600, "Method not allowed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "handle failed", e)
            jsonRpcError(null, -32603, e.message ?: "Internal error")
        }
    }

    // ---------------- GET：服务信息 ----------------

    private fun handleGet(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        if (!authorized(session)) return unauthorized()
        val info = mapOf(
            "server" to "JsxposedX MCP",
            "transport" to "streamable-http",
            "protocolVersion" to PROTOCOL_VERSION,
            "endpoint" to PATH,
            "device" to deviceInfo,
            "hint" to "POST JSON-RPC 到此地址。MCP 客户端配置 type=streamable-http, url=http://<ip>:8765/mcp",
        )
        return cors(
            NanoHTTPD.Response.Status.OK,
            gson.toJson(info),
            "application/json",
        )
    }

    // ---------------- POST：JSON-RPC ----------------

    private fun handlePost(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        // Rejected POST bodies are unread. Do not let the next keep-alive
        // request parse those bytes as its HTTP request line.
        if (!authorized(session)) return unauthorized().apply { closeConnection(true) }

        // 读 body
        val body = HashMap<String, String>()
        try {
            session.parseBody(body)
        } catch (e: IOException) {
            return jsonRpcError(null, -32700, "读取请求体失败: ${e.message}")
        } catch (e: NanoHTTPD.ResponseException) {
            return jsonRpcError(null, -32700, "读取请求体失败: ${e.message}")
        }
        val raw = body["postData"] ?: session.queryParameterString ?: ""

        val req: JsonObject = try {
            JsonParser.parseString(raw).asJsonObject
        } catch (e: Exception) {
            return jsonRpcError(null, -32700, "Parse error: 不是合法 JSON")
        }

        // 支持批量（MCP 允许数组，这里按单条处理更稳）
        val id: JsonElement? = req.get("id")
        val method = req.get("method")?.asString
            ?: return jsonRpcError(id, -32600, "缺少 method")

        fun record(): String? {
            val agent = session.headers["user-agent"].orEmpty().take(128)
            return activity.touch(
                method == "initialize", session.headers["mcp-session-id"],
                "${session.remoteIpAddress}|$agent",
            )
        }

        // 通知类（无 id）不回包
        if (id == null || id.isJsonNull) {
            if (method == "notifications/initialized" || method.startsWith("notifications/")) {
                if (method == "notifications/initialized") record()
                return cors(NanoHTTPD.Response.Status.ACCEPTED, "")
            }
        }

        val params: Map<String, Any?>? = req.get("params")?.let {
            runCatching {
                @Suppress("UNCHECKED_CAST")
                gson.fromJson(it, Map::class.java) as Map<String, Any?>
            }.getOrNull()
        }

        val result: Any? = when (method) {
            "initialize" -> mapOf(
                "protocolVersion" to PROTOCOL_VERSION,
                "capabilities" to mapOf("tools" to mapOf("listChanged" to false)),
                "serverInfo" to mapOf("name" to "jsxposedx", "version" to "1.0.0"),
                "instructions" to
                    "JsxposedX 设备桥（HTTP 直连）。先 jsx_ping 确认连通；" +
                    "写脚本前先 jsx_api_manual 查内置 API 手册。",
            )
            "ping" -> emptyMap<String, Any?>()
            "tools/list" -> mapOf("tools" to McpToolSchemas.TOOLS)
            "tools/call" -> callTool(params)
            "resources/list" -> mapOf("resources" to emptyList<Any>())
            "prompts/list" -> mapOf("prompts" to emptyList<Any>())
            else -> return jsonRpcError(id, -32601, "Method not found: $method")
        }

        // tools/call 的错误走 result.isError，不是 JSON-RPC error
        val resp = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            add("id", id)
            add("result", gson.toJsonTree(result))
        }
        val response = cors(NanoHTTPD.Response.Status.OK, gson.toJson(resp), "application/json")
        record()?.let { response.addHeader("Mcp-Session-Id", it) }
        return response
    }

    private fun callTool(params: Map<String, Any?>?): Map<String, Any?> {
        val name = params?.get("name") as? String
            ?: return toolError("缺少工具名", "INVALID_ARGUMENTS")
        if (params.containsKey("arguments") && params["arguments"] !is Map<*, *>) {
            return toolError("arguments 必须是对象", "INVALID_ARGUMENTS")
        }
        @Suppress("UNCHECKED_CAST")
        val args = (params["arguments"] as? Map<String, Any?>) ?: emptyMap()

        McpToolSchemas.argumentError(name, args)?.let {
            return toolError(it, "INVALID_ARGUMENTS")
        }

        // Local-only text processing: never forward crash contents to the device command bus.
        if (name == "jsx_so_crash_report") {
            return try {
                toolOk(gson.toJson(NativeCrashReport.summarize(args)))
            } catch (e: IllegalArgumentException) {
                toolError(e.message ?: "无效崩溃栈", "INVALID_ARGUMENTS")
            }
        }

        // 带 action 语义的工具需要按参数决定具体协议方法
        val method = when (name) {
            "jsx_tunnel" -> when (args["action"] as? String) {
                "save" -> "tunnel.saveConfig"
                "import" -> "tunnel.importConfig"
                "read" -> "tunnel.readConfig"
                "template" -> "tunnel.template"
                "start" -> "tunnel.start"
                "stop" -> "tunnel.stop"
                "setAutoStart" -> "tunnel.setAutoStart"
                "autoStart" -> "tunnel.autoStart"
                "installFrpc" -> "tunnel.installFrpc"
                "checkFrpc" -> "tunnel.checkFrpc"
                else -> "tunnel.status"
            }
            "jsx_scope" -> when (args["action"] as? String) {
                "add" -> "scope.add"
                "remove" -> "scope.remove"
                else -> "scope.list"
            }
            "jsx_console" -> when (args["action"] as? String) {
                "start" -> "console.start"
                "stop" -> "console.stop"
                "clear" -> "console.clear"
                "set_level" -> "console.set_level"
                "set_search" -> "console.set_search"
                "set_paused" -> "console.set_paused"
                "set_autoscroll" -> "console.set_autoscroll"
                else -> "console.get_state"
            }
            "jsx_diagnose" -> "hook.status"
            else -> McpToolSchemas.methodOf(name)
        } ?: return toolError("未知工具，请刷新 tools/list", "UNKNOWN_TOOL")

        return try {
            val r = requestHandler(mapOf("method" to method, "params" to args))
            val ok = r["success"] as? Boolean ?: false
            if (ok) {
                val data = r["data"] ?: emptyMap<String, Any?>()
                toolOk(gson.toJson(data))
            } else {
                val err = r["error"] as? Map<*, *>
                toolError(
                    (err?.get("errorMessage") as? String)
                        ?: (err?.get("message") as? String)
                        ?: "设备返回失败",
                    (err?.get("errorCode") as? String) ?: "DEVICE_ERROR",
                )
            }
        } catch (e: Exception) {
            toolError(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun toolOk(text: String) = mapOf(
        "content" to listOf(mapOf("type" to "text", "text" to text)),
        "isError" to false,
    )

    private fun toolError(msg: String, code: String = "INTERNAL_ERROR") = mapOf(
        "content" to listOf(mapOf("type" to "text", "text" to "[$code] 执行失败: $msg")),
        "isError" to true,
    )

    // ---------------- 鉴权 / CORS ----------------

    private fun authorized(session: NanoHTTPD.IHTTPSession): Boolean {
        if (token.isEmpty()) return true
        val header = session.headers["authorization"]
        if (header != null && header.startsWith("Bearer ")) {
            if (header.removePrefix("Bearer ").trim() == token) return true
        }
        val q = session.getParameters()["token"]?.firstOrNull()
        return q == token
    }

    private fun unauthorized() = cors(
        NanoHTTPD.Response.Status.UNAUTHORIZED,
        gson.toJson(mapOf("error" to "unauthorized")),
        "application/json",
    )

    private fun jsonRpcError(id: JsonElement?, code: Int, message: String): NanoHTTPD.Response {
        val obj = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            if (id != null) add("id", id) else addProperty("id", null as String?)
            add("error", gson.toJsonTree(mapOf("code" to code, "message" to message)))
        }
        return cors(NanoHTTPD.Response.Status.OK, gson.toJson(obj), "application/json")
    }

    private fun cors(
        status: NanoHTTPD.Response.Status,
        body: String,
        mime: String = "text/plain",
    ): NanoHTTPD.Response {
        val r = NanoHTTPD.newFixedLengthResponse(status, mime, body)
        r.addHeader("Access-Control-Allow-Origin", "*")
        r.addHeader("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
        r.addHeader("Access-Control-Allow-Headers", "Content-Type, Authorization, Accept, Mcp-Session-Id")
        r.addHeader("Access-Control-Expose-Headers", "Mcp-Session-Id")
        r.addHeader("Access-Control-Max-Age", "86400")
        return r
    }
}
