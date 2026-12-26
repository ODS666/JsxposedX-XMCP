package com.jsxposed.x.bridge

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoWSD
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 原生 WebSocket 服务器，用于桌面端-设备端桥接通信。
 * 运行在独立线程，不依赖 Flutter Engine 状态。
 */
class NativeWebSocketServer(
    private val port: Int = 8765,
    private val deviceInfo: Map<String, Any>,
    private val requestHandler: (Map<String, Any?>) -> Map<String, Any?>,
) : NanoWSD(port) {
    // 空串 = 不鉴权（沿用原行为）。启用方式：
    //   adb shell "su -c 'echo YOUR_TOKEN > /data/local/tmp/jsx.token'"
    private val jsxToken: String = readToken()

    private val TAG = "NativeWebSocketServer"
    private val gson = Gson()
    private val connections = CopyOnWriteArraySet<BridgeWebSocket>()

    /**
     * 请求处理线程池。
     *
     * 必须与 NanoWSD 的 IO 线程隔离：业务里有 shell.exec（可能等 root 授权）、
     * jadx 反编译（可能几十秒）这类长任务，同步跑会把连接卡死。
     * 用固定 8 线程 + 无界队列，够并发处理多个 MCP 客户端的请求。
     */
    private val worker: java.util.concurrent.ExecutorService =
        java.util.concurrent.Executors.newFixedThreadPool(8) { r ->
            Thread(r, "jsx-ws-worker").apply { isDaemon = true }
        }
    // 与 lib/core/transport/jsxposed_protocol.dart 的 jsxposedProtocolVersion = '1.0' 对齐
    private val jsxposedVersion = "1.0"

    /**
     * MCP over HTTP：/mcp 端点。
     *
     * NanoWSD 继承自 NanoHTTPD，WebSocket 升级请求会先经过 serve()。
     * 这里只拦 /mcp 路径，其余（含 WS 升级）原样交回父类，
     * 所以同一个 8765 端口同时支持：
     *   ws://ip:8765            （旧客户端 / 事件推送）
     *   http://ip:8765/mcp      （MCP streamable-http，客户端只填 URL）
     */
    private val reporter = DesktopConnectionReporter { connections.size }
    private val mcpHttp by lazy {
        McpHttpHandler(requestHandler, deviceInfo, jsxToken, reporter.activity)
    }

    override fun serve(session: IHTTPSession): Response {
        mcpHttp.handle(session)?.let { return it }
        return super.serve(session)
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket {
        return BridgeWebSocket(handshake)
    }

    inner class BridgeWebSocket(handshake: IHTTPSession) : NanoWSD.WebSocket(handshake) {
        override fun onOpen() {
            connections.add(this)
            reporter.socketsChanged()
        }

        override fun onClose(
            code: NanoWSD.WebSocketFrame.CloseCode,
            reason: String?,
            initiatedByRemote: Boolean
        ) {
            connections.remove(this)
            reporter.socketsChanged()
        }

        override fun onMessage(message: NanoWSD.WebSocketFrame) {
            val text = try {
                message.textPayload
            } catch (e: Exception) {
                Log.e(TAG, "read payload failed", e)
                return
            }

            // 关键：绝不能在 NanoWSD 的 IO 线程上同步跑业务逻辑。
            // 之前 shell.exec 里的 `su -c` 一旦挂住（等 root 授权/命令不返回），
            // 这条连接的处理线程就被永久占用，后续所有请求全部排队超时。
            // 这里改成丢到独立线程池，IO 线程立刻返回。
            try {
                worker.execute {
                    try {
                        val request = gson.fromJson(text, Map::class.java) as Map<String, Any?>
                        if (!authorize(request)) {
                            send(gson.toJson(mapOf(
                                "type" to "response",
                                "id" to (request["id"] as? String),
                                "success" to false,
                                "error" to mapOf("errorCode" to "UNAUTHORIZED", "errorMessage" to "token mismatch")
                            )))
                            return@execute
                        }

                        val response = handleRequest(request)
                        send(gson.toJson(response))
                    } catch (e: Exception) {
                        Log.e(TAG, "Error handling message", e)
                        try {
                            send(gson.toJson(mapOf(
                                "type" to "response",
                                "id" to null,
                                "success" to false,
                                "error" to mapOf(
                                    "errorCode" to "INTERNAL_ERROR",
                                    "errorMessage" to (e.message ?: e.javaClass.simpleName)
                                )
                            )))
                        } catch (sendError: IOException) {
                            Log.e(TAG, "Failed to send error response", sendError)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "dispatch failed", e)
            }
        }

        override fun onPong(pong: NanoWSD.WebSocketFrame) {
        }

        override fun onException(exception: IOException) {
            Log.e(TAG, "WebSocket exception", exception)
        }
    }

    private fun readToken(): String = runCatching {
        java.io.File("/data/local/tmp/jsx.token").readText().trim()
    }.getOrDefault("")

    private fun authorize(request: Map<String, Any?>): Boolean {
        if (jsxToken.isEmpty()) return true
        val params = request["params"] as? Map<String, Any?>
        val supplied = (params?.get("__token") as? String)
            ?: (request["token"] as? String)
        return supplied == jsxToken
    }

    private fun handleRequest(request: Map<String, Any?>): Map<String, Any?> {
        // 桌面端协议使用 "method" 字段
        val method = (request["method"] ?: request["action"]) as? String
        val requestId = request["id"] as? String
        val params = request["params"] as? Map<String, Any?>
        
        val result = when (method) {
            "handshake" -> {
                mapOf(
                    "protocolVersion" to (params?.get("protocolVersion") ?: "1.0"),
                    "server" to "JsxposedX Android Native",
                    "deviceId" to deviceInfo["deviceId"]
                )
            }
            "heartbeat" -> {
                mapOf("timestamp" to System.currentTimeMillis())
            }
            "device.get_info" -> {
                deviceInfo
            }
            else -> {
                // 业务请求交给前台服务的原生处理器
                val handlerResult = requestHandler(request)
                return mapOf(
                    "type" to "response",
                    "id" to requestId,
                    "success" to handlerResult["success"],
                    "result" to handlerResult["data"],
                    "error" to handlerResult["error"]
                )
            }
        }
        
        return mapOf(
            "type" to "response",
            "id" to requestId,
            "success" to true,
            "result" to result
        )
    }

    /**
     * 主动向所有已连接的桌面端推送事件帧（log.entry / console.state / shell.output / shell.exit）。
     * 协议事件 payload 放在 "result" 字段，与桌面端 JsxposedMessage.event 一致。
     */
    fun broadcast(event: String, payload: Any?) {
        if (connections.isEmpty()) return
        val frame = mapOf(
            "type" to "event",
            "version" to jsxposedVersion,
            "event" to event,
            "deviceId" to deviceInfo["deviceId"],
            "result" to payload
        )
        val json = gson.toJson(frame)
        connections.forEach { ws ->
            try {
                ws.send(json)
            } catch (e: IOException) {
                Log.e(TAG, "broadcast($event) failed", e)
            }
        }
    }

    fun startServer() {
        try {
            // timeout=0 表示不设置读超时，WebSocket 长连接不会被服务器主动断开
            start(0, false)
        } catch (e: IOException) {
            Log.e(TAG, "Failed to start server", e)
            throw e
        }
    }

    fun stopServer() {
        stop()
        connections.forEach { 
            try {
                it.close(NanoWSD.WebSocketFrame.CloseCode.NormalClosure, "Server stopping", false)
            } catch (e: IOException) {
                Log.e(TAG, "Error closing connection", e)
            }
        }
        connections.clear()
        reporter.stop()
        worker.shutdownNow()
    }
}
