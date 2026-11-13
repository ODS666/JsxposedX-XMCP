package com.jsxposed.x.bridge

import android.content.Context
import android.os.Build
import android.util.Log
import com.jsxposed.x.core.bridge.lsposed_native.LSPosed
import com.jsxposed.x.core.bridge.pinia_native.Pinia
import com.jsxposed.x.core.bridge.project_native.Project
import com.jsxposed.x.core.bridge.xposed_js_snapshot.XposedScriptSnapshotRepository
import com.jsxposed.x.core.utils.ApkUtils
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.zip.ZipFile

/**
 * MCP 扩展方法（设备端）。
 *
 * 只补 PC 端 agent 真正需要、而原协议缺的四类能力：
 *   1. scope.*        —— 直接可用的 LSPosed 作用域读写（带失败原因，不再只回 boolean）
 *   2. script.push    —— 写脚本 + 开开关 + 重建快照，一次 RPC 完成
 *   3. hook.status    —— 目标进程到底注入没有（logcat 实证，不是猜）
 *   4. device.network —— 局域网 IP，PC 端不用手抄
 *
 * 设计约束：不改既有方法语义，全部走 fallback；老 PC 端不认这些方法也不受影响。
 */
class McpExtras(private val context: Context) {

    companion object {
        private const val TAG = "McpExtras"
        private const val P = "pinia"
    }

    private val project = Project(context)
    private val pinia = Pinia(context)
    private val frp = FrpTunnel(context)
    private val frpcDl = FrpcDownloader(context)

    fun handle(method: String, params: Map<String, Any?>?): Map<String, Any?>? = when (method) {
        "device.network" -> success(networkInfo())
        "scope.list" -> success(mapOf("scopes" to LSPosed.listScope(), "serviceConnected" to LSPosed.isServiceConnected()))
        "scope.add" -> scopeAdd(params)
        "scope.remove" -> scopeRemove(params)
        "script.push" -> scriptPush(params)
        "app.restart" -> appRestart(params)
        "hook.status" -> success(hookStatus(params))
        // ---- 内网穿透 ----
        "tunnel.status" -> success(frp.status())
        "tunnel.saveConfig" -> success(frp.saveConfig(requireString(params, "content")))
        "tunnel.readConfig" -> success(mapOf("content" to frp.readConfig()))
        "tunnel.template" -> success(mapOf("content" to frp.buildTemplate()))
        "tunnel.start" -> success(frp.start())
        "tunnel.stop" -> success(frp.stop())
        "tunnel.setAutoStart" -> {
            val on = params?.get("enabled") as? Boolean ?: true
            frp.setAutoStart(on)
            success(mapOf("autoStart" to on))
        }
        "tunnel.autoStart" -> success(frp.autoStartIfEnabled())
        "tunnel.installFrpc" -> success(frpcDl.install())
        "tunnel.checkFrpc" -> success(mapOf(
            "installed" to frpcDl.isInstalled(),
            "version" to FrpcDownloader.VERSION,
            "downloadUrl" to FrpcDownloader.DOWNLOAD_URL,
        ))
        "tunnel.importConfig" -> {
            val content = requireString(params, "content")
            val saved = frp.saveConfig(content)
            // 导入后如果开关打开，立刻拉起
            val started = if (frp.isAutoStart()) frp.start() else emptyMap<String, Any?>()
            success(saved + mapOf("startResult" to started))
        }

        // ---- 一键配置 ----
        "mcp.config" -> success(buildMcpConfig(params))
        else -> null
    }

    // ---------------- 作用域 ----------------

    /**
     * 走 LSPosed 官方 requestScope（会弹窗/通知），并把失败原因原样带回去。
     * 弹不出来的三个真实原因，都体现在 errorCode 里：
     *   SERVICE_NULL      模块没在 LSPosed 里启用（或框架跳过了本模块，典型是 api102 包装在 API101 框架上）
     *   NO_PROMPT         框架收到请求但没弹（Android 13+ 通知权限没授 → 通知被静默丢弃）
     *   DENIED/TIMEOUT    用户点了拒绝 / 超时
     */
    private fun scopeAdd(params: Map<String, Any?>?): Map<String, Any?> {
        val pkg = requireString(params, "packageName")
        val existing = LSPosed.listScope()
        if (existing.contains(pkg)) {
            return success(mapOf("approved" to true, "alreadyInScope" to true, "packageName" to pkg))
        }

        if (!LSPosed.isServiceConnected()) {
            return fail("SERVICE_NULL", "XposedService 未连接：模块没在 LSPosed 里启用，或当前装的是 api102 包而框架只支持 API101")
        }

        var prompted = false
        var settled = false
        var result: Map<String, Any?>? = null
        val lock = Object()

        LSPosed.requestScope(pkg, object : LSPosed.ScopeCallback {
            override fun onPrompted(packageName: String) {
                prompted = true
                Log.d(TAG, "scope prompt shown: $packageName")
            }

            override fun onApproved(packageName: String) {
                synchronized(lock) {
                    settled = true
                    result = success(mapOf("approved" to true, "packageName" to packageName))
                    lock.notifyAll()
                }
            }

            override fun onDenied(packageName: String) {
                synchronized(lock) {
                    settled = true
                    result = fail("DENIED", "用户拒绝了作用域申请：$packageName")
                    lock.notifyAll()
                }
            }

            override fun onTimeout(packageName: String) {
                synchronized(lock) {
                    settled = true
                    result = fail("TIMEOUT", "作用域申请超时（用户没点）：$packageName")
                    lock.notifyAll()
                }
            }

            override fun onFailed(packageName: String, message: String) {
                synchronized(lock) {
                    settled = true
                    result = fail("REQUEST_FAILED", "LSPosed 拒绝该申请：$message")
                    lock.notifyAll()
                }
            }
        })

        // 等回调，最多 20s
        synchronized(lock) {
            val deadline = System.currentTimeMillis() + 20_000
            while (!settled) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                try {
                    lock.wait(left)
                } catch (_: InterruptedException) {
                    break
                }
            }
            if (settled) return result!!
        }

        // 20s 内没有任何回调 = 框架既没弹窗也没报错
        return fail(
            if (prompted) "TIMEOUT" else "NO_PROMPT",
            buildString {
                append("requestScope 发出后 20s 无回调，且")
                append(if (prompted) "已弹窗但无人操作" else "框架没有弹任何 UI")
                append("。请依次确认：")
                append("①LSPosed 里本模块处于「已启用」；")
                append("②Android 13+ 已授予通知权限（POST_NOTIFICATIONS），否则申请通知被静默丢弃；")
                append("③LSPosed 设置里未关闭「作用域申请」；")
                append("④框架 API 版本 ≥ 93。")
            }
        )
    }

    private fun scopeRemove(params: Map<String, Any?>?): Map<String, Any?> {
        val pkg = requireString(params, "packageName")
        val err = LSPosed.removeScopeWithError(pkg)
        return if (err == null) success(mapOf("removed" to true, "packageName" to pkg))
        else fail("REMOVE_FAILED", err)
    }

    // ---------------- 脚本一步下发 ----------------

    /**
     * write → toggle(on) → 重建快照。原来 PC 端要连发三次脚本操作，中间任一失败就半死状态。
     */
    private fun scriptPush(params: Map<String, Any?>?): Map<String, Any?> {
        val pkg = requireString(params, "packageName")
        val name = requireString(params, "name")
        val content = requireString(params, "content")
        val enabled = params?.get("enabled") as? Boolean ?: true

        project.createJsScript(pkg, content, name, false)

        // 写盘后必须按「设备真实全路径」取 key —— ScriptLoader 用的就是全路径，
        // 若这里用裸文件名当 key，开关永远对不上，脚本会一直被认为 disabled。
        val all = project.getJsScripts(pkg)
        val target = all.firstOrNull { it.endsWith("/$name") || it == name }
            ?: all.firstOrNull { java.io.File(it).name == name }
            ?: throw IllegalStateException("写入后找不到脚本 $name，检查项目目录权限")

        val switchKey = "xposed_check_status_${pkg}_$target"
        pinia.setValue(space = P, key = switchKey, value = enabled)

        XposedScriptSnapshotRepository(context).writeSnapshot(pkg)

        val enabledCount = all.count {
            pinia.getValue<Boolean>(space = P, key = "xposed_check_status_${pkg}_$it", defaultValue = false)
        }

        return success(
            mapOf(
                "pushed" to true,
                "packageName" to pkg,
                "localPath" to target,
                "switchKey" to switchKey,
                "enabled" to enabled,
                "enabledScriptCount" to enabledCount,
                "snapshotRebuilt" to true,
                "nextStep" to "force-stop 目标应用后重新拉起，注入才会生效",
            )
        )
    }

    private fun appRestart(params: Map<String, Any?>?): Map<String, Any?> {
        val pkg = requireString(params, "packageName")
        val out = StringBuilder()
        var killed = false
        try {
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", "am force-stop $pkg"))
            killed = proc.waitFor() == 0
            proc.inputStream.bufferedReader().readText().let { if (it.isNotBlank()) out.append(it) }
        } catch (e: Exception) {
            Log.w(TAG, "force-stop failed", e)
        }
        ApkUtils.openAppX(context, pkg)
        return success(
            mapOf(
                "restarted" to true,
                "forceStopped" to killed,
                "packageName" to pkg,
                "output" to out.toString(),
            )
        )
    }

    // ---------------- 注入实证 ----------------

    /**
     * 不猜，直接看两处证据：
     *   ps    —— 目标进程在不在
     *   logcat—— 有没有 MainHook 打的那行 finish（模块真正加载完才打）
     */
    private fun hookStatus(params: Map<String, Any?>?): Map<String, Any?> {
        val pkg = params?.get("packageName") as? String
        val caps = statusSummary()

        val pidOut = su("pidof -s ${pkg ?: "com.jsxposed.x"} 2>/dev/null || echo 0")
        val pid = pidOut.trim().toIntOrNull() ?: 0

        val grep = if (pkg != null) {
            su("logcat -d -t 800 2>/dev/null | grep -E \"MainHook.*(start|finish|skip).*$pkg\" | tail -8")
        } else {
            su("logcat -d -t 800 2>/dev/null | grep -E \"MainHook.*(start|finish)\" | tail -8")
        }

        val injected = grep.contains("MainHook.doHook finish") || grep.contains("HookProcess.register start")

        return mapOf(
            "packageName" to pkg,
            "running" to (pid > 0),
            "pid" to pid,
            "injected" to injected,
            "traces" to grep.lines().filter { it.isNotBlank() },
            "framework" to caps,
            "moduleProp" to ownModuleProp(),
        )
    }

    private fun statusSummary(): Map<String, Any?> = mapOf(
        "serviceConnected" to LSPosed.isServiceConnected(),
        "apiVersion" to runCatching { LSPosed.apiVersion() }.getOrNull(),
        "scope" to LSPosed.listScope(),
        "scopeCount" to LSPosed.listScope().size,
    )

    /**
     * 读本 APK 自己的 META-INF/xposed/module.prop。
     * 这是判断「装错 flavor」的唯一可靠证据：minApiVersion=102 的包装到只支持 101 的框架上，
     * LSPosed 会静默跳过，logcat 一行都没有。
     */
    private fun ownModuleProp(): Map<String, String> {
        val out = mutableMapOf<String, String>()
        try {
            val src = context.applicationInfo.sourceDir
            ZipFile(src).use { zip ->
                val entry = zip.getEntry("META-INF/xposed/module.prop") ?: return emptyMap()
                zip.getInputStream(entry).bufferedReader().forEachLine { line ->
                    val i = line.indexOf('=')
                    if (i > 0) out[line.substring(0, i).trim()] = line.substring(i + 1).trim()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "read module.prop failed", e)
        }
        out["_applicationId"] = context.packageName
        out["_versionName"] = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
        }.getOrDefault("?")
        return out
    }

    // ---------------- 一键配置 ----------------

    /**
     * 生成可直接粘进 MCP 客户端的完整 JSON。
     *
     * 三种地址优先级：
     *   1. 已启用的 frp 隧道（公网地址，跨网络可用）
     *   2. 局域网 IP（同 WiFi）
     *   3. 127.0.0.1（走 adb forward）
     *
     * 返回值里同时给出 allVariants，UI 可让用户切换。
     */
    private fun buildMcpConfig(params: Map<String, Any?>?): Map<String, Any?> {
        val net = networkInfo()
        val lanUrl = net["wsUrl"] as String

        // frp 隧道地址
        val frpStatus = runCatching { frp.status() }.getOrNull()
        val frpAddrs = (frpStatus?.get("addresses") as? List<*>)?.filterIsInstance<String>() ?: emptyList()
        val frpConnected = frpStatus?.get("connected") == true
        val publicUrl = if (frpConnected && frpAddrs.isNotEmpty()) {
            "ws://${frpAddrs.first()}"
        } else null

        val token = runCatching {
            java.io.File("/data/local/tmp/jsx.token").readText().trim()
        }.getOrDefault("")

        // 客户端脚本路径：优先用请求里传的，否则给占位符
        val serverPath = (params?.get("serverPath") as? String)?.takeIf { it.isNotBlank() }
            ?: "/path/to/jsxposedx-mcp/pc-bridge/mcp-server.mjs"

        fun buildJson(url: String, comment: String? = null): String {
            val env = buildString {
                append("      \"JSX_WS_URL\": \"$url\"")
                if (token.isNotEmpty()) append(",\n      \"JSX_TOKEN\": \"$token\"")
                append(",\n      \"JSX_PKG\": \"com.jsxposed.xmcp\"")
            }
            return buildString {
                if (comment != null) append("// $comment\n")
                append("{\n")
                append("  \"mcpServers\": {\n")
                append("    \"jsxposedx\": {\n")
                append("      \"command\": \"node\",\n")
                append("      \"args\": [\"${serverPath.replace("\\", "\\\\")}\"],\n")
                append("      \"env\": {\n")
                append(env)
                append("\n      }\n")
                append("    }\n")
                append("  }\n")
                append("}")
            }
        }

        val variants = linkedMapOf<String, Map<String, Any?>>()
        if (publicUrl != null) {
            variants["public"] = mapOf(
                "label" to "公网隧道（跨网络可用）",
                "url" to publicUrl,
                "json" to buildJson(publicUrl, "内网穿透地址，手机在哪都能连"),
            )
        }
        variants["lan"] = mapOf(
            "label" to "局域网（同 WiFi）",
            "url" to lanUrl,
            "json" to buildJson(lanUrl),
        )
        variants["usb"] = mapOf(
            "label" to "USB 转发（adb forward）",
            "url" to "ws://127.0.0.1:8765",
            "json" to buildJson("ws://127.0.0.1:8765", "先执行 adb forward tcp:8765 tcp:8765"),
        )

        val preferred = when {
            publicUrl != null -> "public"
            else -> "lan"
        }

        return mapOf(
            "preferred" to preferred,
            "variants" to variants,
            "json" to variants[preferred]?.get("json"),
            "lanUrl" to lanUrl,
            "publicUrl" to publicUrl,
            "hasToken" to token.isNotEmpty(),
            "tunnelConnected" to frpConnected,
            "serverPath" to serverPath,
        )
    }

    // ---------------- 网络 ----------------

    private fun networkInfo(): Map<String, Any?> {
        val addrs = mutableListOf<String>()
        var lanIp: String? = null
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        addrs.add("${nif.name}:$host")
                        if (lanIp == null && host.startsWith("192.168.")) lanIp = host
                        if (lanIp == null && (host.startsWith("10.") || host.startsWith("172."))) lanIp = host
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "networkInfo failed", e)
        }
        return mapOf(
            "lanIp" to (lanIp ?: addrs.firstOrNull()?.substringAfter(':')),
            "port" to 8765,
            "interfaces" to addrs,
            "wsUrl" to "ws://${lanIp ?: "127.0.0.1"}:8765",
            "androidVersion" to Build.VERSION.RELEASE,
        )
    }

    // ---------------- 工具 ----------------

    private fun su(cmd: String): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        p.waitFor()
        if (out.isNotBlank()) out else err
    } catch (e: Exception) {
        Log.w(TAG, "su failed: $cmd", e)
        ""
    }

    private fun requireString(params: Map<String, Any?>?, key: String): String {
        val v = params?.get(key)
        if (v is String && v.isNotEmpty()) return v
        throw IllegalArgumentException("Missing required string parameter: $key")
    }

    private fun success(data: Map<String, Any?>) = mapOf("success" to true, "data" to data)

    private fun fail(code: String, message: String) =
        mapOf("success" to false, "error" to mapOf("errorCode" to code, "errorMessage" to message))
}
