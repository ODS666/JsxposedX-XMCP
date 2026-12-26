package com.jsxposed.x.bridge

import android.app.Activity
import android.util.Log
import com.google.gson.Gson
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel

/**
 * 内网穿透的原生通道。
 *
 * 为什么不用 HTTP 自调：App 自己请求 127.0.0.1:8765 在部分 ROM/省电策略下
 * 会被拦（本地回环也要走网络栈），导致 UI 永远「服务器未响应」。
 * 直接走 MethodChannel 调 Kotlin，零网络依赖，必通。
 *
 * 只暴露隧道相关能力；其余工具仍走 HTTP/WS 给外部客户端用。
 */
class TunnelChannel(private val activity: Activity) {

    companion object {
        private const val TAG = "TunnelChannel"
        const val CHANNEL = "com.jsxposed.xmcp/tunnel"
    }

    private val gson = Gson()
    private val frp = FrpTunnel(activity.applicationContext)
    private val downloader = FrpcDownloader(activity.applicationContext)

    fun register(messenger: BinaryMessenger) {
        MethodChannel(messenger, CHANNEL).setMethodCallHandler { call, result ->
            // 全部丢到工作线程，避免阻塞 UI（下载/解压都是重活）
            Thread {
                val r: Any? = try {
                    when (call.method) {
                        "status" -> frp.status()
                        "checkFrpc" -> mapOf(
                            "installed" to downloader.isInstalled(),
                            "path" to downloader.findInstalled(),
                            "version" to FrpcDownloader.VERSION,
                            "downloadUrl" to FrpcDownloader.DOWNLOAD_URL,
                            "hasRoot" to downloader.hasRoot(),
                        )
                        "installFrpc" -> downloader.install()
                        "importConfig" -> {
                            val content = call.argument<String>("content") ?: ""
                            if (content.isBlank()) {
                                mapOf("saved" to false, "reason" to "EMPTY")
                            } else {
                                val saved = frp.saveConfig(content)
                                val started = if (saved["saved"] == true && frp.isAutoStart()) {
                                    frp.start()
                                } else emptyMap<String, Any?>()
                                saved + mapOf("startResult" to started)
                            }
                        }
                        "readConfig" -> mapOf("content" to frp.readConfig())
                        "template" -> mapOf("content" to frp.buildTemplate())
                        "start" -> frp.start()
                        "stop" -> frp.stop()
                        "setAutoStart" -> {
                            val on = call.argument<Boolean>("enabled") ?: true
                            frp.setAutoStart(on)
                            mapOf("autoStart" to on)
                        }
                        else -> null
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "method ${call.method} failed", t)
                    mapOf("error" to (t.message ?: t.javaClass.simpleName))
                }

                activity.runOnUiThread {
                    if (r == null) {
                        result.notImplemented()
                    } else {
                        // MethodChannel 只认基础类型，统一转成 JSON 字符串最稳
                        result.success(gson.toJson(r))
                    }
                }
            }.apply { isDaemon = true; start() }
        }
        Log.i(TAG, "TunnelChannel registered")
    }
}
