package com.jsxposed.x.bridge

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 内网穿透（frp）隧道管理。
 *
 * 场景：手机与电脑不在同一局域网（或跨运营商），靠 ChmlFrp 之类把
 * 本机 8765 映射到公网，PC 端就能用固定地址连。
 *
 * 配置格式：同时支持两种
 *   - frpc.toml  （frp v0.52+，ChmlFrp 现在给的就是这个）
 *   - frpc.ini   （老版本）
 *
 * 这里不内嵌 frpc 二进制（体积 + 架构适配成本高），只做：
 *   1. 保存/读取配置（原样落盘，格式由 frpc 自己认）
 *   2. 用 root 起停 frpc 进程
 *   3. 解析配置里的 serverAddr / remotePort，直接算出公网地址给 UI 显示
 *   4. 记住「开机/启动 App 自动拉起」的开关
 */
class FrpTunnel(private val context: Context) {

    companion object {
        private const val TAG = "FrpTunnel"
        private const val DIR = "/data/local/tmp/jsx-frpc"
        const val TOML_PATH = "$DIR/frpc.toml"
        const val INI_PATH = "$DIR/frpc.ini"
        const val BIN_PATH = "$DIR/frpc"
        const val LOG_PATH = "$DIR/frpc.log"
        const val PID_PATH = "$DIR/frpc.pid"

        private const val PREF = "frp_tunnel"
        private const val KEY_AUTO_START = "auto_start"
    }

    // ---------------- 基础执行 ----------------

    private fun su(cmd: String, timeoutSec: Long = 20): String {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val out = StringBuilder()
            val t = Thread {
                runCatching {
                    p.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { out.append(it).append('\n') }
                    }
                }
            }.apply { isDaemon = true; start() }

            if (!p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly()
                t.join(1000)
                "[timeout] $out"
            } else {
                t.join(1000)
                out.toString()
            }
        } catch (e: Exception) {
            Log.w(TAG, "su failed", e)
            ""
        }
    }

    // ---------------- 配置读写 ----------------

    /** 判断当前保存的是 toml 还是 ini */
    fun configPath(): String? = when {
        su("[ -f $TOML_PATH ] && echo y").contains("y") -> TOML_PATH
        su("[ -f $INI_PATH ] && echo y").contains("y") -> INI_PATH
        else -> null
    }

    fun readConfig(): String {
        val path = configPath() ?: return ""
        return su("cat $path 2>/dev/null").trim()
    }

    /**
     * 保存配置。按内容自动判断格式：
     * 含 `[[proxies]]` 或 `serverAddr =` → TOML；含 `[common]` → INI。
     */
    fun saveConfig(content: String): Map<String, Any?> {
        val isToml = content.contains("[[proxies]]") ||
            content.contains("serverAddr") ||
            content.contains("serverPort")
        val path = if (isToml) TOML_PATH else INI_PATH

        su("mkdir -p $DIR")
        val tmp = "$path.tmp"
        // base64 传递，避开引号/换行/中文转义
        val b64 = android.util.Base64.encodeToString(
            content.toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP,
        )
        su("echo '$b64' | base64 -d > $tmp && mv $tmp $path && chmod 600 $path")

        // A failed write must not remove the previous configuration.
        val expected = content.replace("\r\n", "\n").trim()
        if (expected.isEmpty() || su("cat $path 2>/dev/null").trim() != expected) {
            return mapOf("saved" to false, "reason" to "WRITE_FAILED")
        }

        // 另一种格式的残留文件清掉，避免 frpc 读错
        if (isToml) su("rm -f $INI_PATH") else su("rm -f $TOML_PATH")

        val back = readConfig()
        return mapOf(
            "saved" to (back == expected),
            "format" to if (isToml) "toml" else "ini",
            "path" to path,
            "bytes" to back.length,
            "endpoint" to parseEndpoint(back),
        )
    }

    // ---------------- 配置解析 ----------------

    /**
     * 从 TOML / INI 里抽 serverAddr + remotePort，拼出公网地址。
     * 返回 null 表示解析不出来（配置还没填完整）。
     */
    fun parseEndpoint(content: String): String? {
        if (content.isBlank()) return null

        val server = Regex("""serverAddr\s*=\s*"([^"]+)"""")
            .find(content)?.groupValues?.get(1)
            ?: Regex("""server_addr\s*=\s*(\S+)""")
                .find(content)?.groupValues?.get(1)
            ?: return null

        val remotePort = Regex("""remotePort\s*=\s*(\d+)""")
            .find(content)?.groupValues?.get(1)
            ?: Regex("""remote_port\s*=\s*(\d+)""")
                .find(content)?.groupValues?.get(1)
            ?: return null

        return "$server:$remotePort"
    }

    // ---------------- 进程 ----------------

    /**
     * frpc 的候选路径，按优先级排列。
     * 用户手动 push 时可能放在任意位置，这里多认几个常见目录。
     */
    private val BIN_CANDIDATES = listOf(
        BIN_PATH,                                  // 标准位置
        "$DIR/frpc-arm64",                         // 带架构后缀
        "/data/local/tmp/frpc",                    // 直接放 tmp
        "/data/adb/frpc",                          // Magisk 目录
        "/system/bin/frpc",                        // 系统目录
        "/data/local/tmp/jsx-frpc/frpc-linux-arm64",
    )

    /** 找到第一个存在的 frpc 路径（不要求可执行） */
    fun findBinary(): String? {
        for (path in BIN_CANDIDATES) {
            if (su("[ -f '$path' ] && echo yes").contains("yes")) return path
        }
        return null
    }

    /**
     * 检测是否可用。
     *
     * 注意：原实现用 `[ -x ]`，用户手动 push 但没 chmod 时会误判为「未安装」，
     * 于是 UI 一直提示下载。这里改成：
     *   1. 只要文件存在就算「已安装」
     *   2. 顺便自动补 chmod 755（失败也不影响判定）
     */
    fun isBinaryInstalled(): Boolean {
        val path = findBinary() ?: return false
        // 尝试修复执行权限（幂等，失败无害）
        if (!su("[ -x '$path' ] && echo yes").contains("yes")) {
            su("chmod 755 '$path' 2>/dev/null")
        }
        return true
    }

    /** 当前实际使用的二进制路径 */
    fun binaryPath(): String = findBinary() ?: BIN_PATH

    /** 是否可执行（给 UI 显示细节用） */
    fun isBinaryExecutable(): Boolean {
        val path = findBinary() ?: return false
        return su("[ -x '$path' ] && echo yes").contains("yes")
    }

    fun isRunning(): Boolean {
        val pid = su("cat $PID_PATH 2>/dev/null").trim()
        if (pid.isEmpty() || !pid.all { it.isDigit() }) return false
        return su("kill -0 $pid 2>/dev/null && echo alive").contains("alive")
    }

    fun start(): Map<String, Any?> {
        if (!isBinaryInstalled()) {
            return mapOf(
                "started" to false,
                "reason" to "BINARY_MISSING",
                "hint" to "把对应架构的 frpc 推到 $BIN_PATH 并 chmod 755",
            )
        }
        val cfg = configPath()
        if (cfg == null) {
            return mapOf(
                "started" to false,
                "reason" to "CONFIG_MISSING",
                "hint" to "先导入面板生成的配置（frpc.toml）",
            )
        }
        if (isRunning()) {
            return mapOf("started" to true, "alreadyRunning" to true, "pid" to readPid())
        }

        su("mkdir -p $DIR")
        val bin = binaryPath()
        su("nohup $bin -c $cfg > $LOG_PATH 2>&1 & echo \$! > $PID_PATH")
        Thread.sleep(1800)

        val running = isRunning()
        return mapOf(
            "started" to running,
            "pid" to readPid(),
            "configPath" to cfg,
            "endpoint" to parseEndpoint(readConfig()),
            "log" to tailLog(15),
        )
    }

    fun stop(): Map<String, Any?> {
        val pid = readPid()
        if (pid.isNotEmpty()) su("kill $pid 2>/dev/null")
        su("rm -f $PID_PATH")
        Thread.sleep(500)
        return mapOf("stopped" to !isRunning())
    }

    private fun readPid(): String = su("cat $PID_PATH 2>/dev/null").trim()

    fun status(): Map<String, Any?> {
        val cfg = configPath()
        val content = if (cfg != null) su("cat $cfg 2>/dev/null").trim() else ""
        val endpoint = parseEndpoint(content)
        val log = tailLog(60)
        val running = isRunning()

        // frpc 成功的标志
        val connected = running && (
            log.contains("start proxy success", true) ||
                log.contains("隧道启动成功", true)
            )

        return mapOf(
            "binaryInstalled" to isBinaryInstalled(),
            "binaryExecutable" to isBinaryExecutable(),
            "configSaved" to (cfg != null),
            "configPath" to cfg,
            "format" to when (cfg) {
                TOML_PATH -> "toml"
                INI_PATH -> "ini"
                else -> null
            },
            "running" to running,
            "connected" to connected,
            "endpoint" to endpoint,
            "autoStart" to isAutoStart(),
            "addresses" to listOfNotNull(endpoint),
            "binaryPath" to binaryPath(),
            "logTail" to log.takeLast(2000),
        )
    }

    private fun tailLog(lines: Int): String =
        su("tail -n $lines $LOG_PATH 2>/dev/null").trim()

    // ---------------- 自动启动 ----------------

    fun isAutoStart(): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_START, true)   // 默认开

    fun setAutoStart(enabled: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_START, enabled).apply()
    }

    /**
     * App / 前台服务启动时调用：满足条件就自动拉起隧道。
     * 条件：开关打开 + 二进制在 + 配置在 + 当前没在跑。
     */
    fun autoStartIfEnabled(): Map<String, Any?> {
        if (!isAutoStart()) return mapOf("skipped" to true, "reason" to "autoStart off")
        if (!isBinaryInstalled()) return mapOf("skipped" to true, "reason" to "binary missing")
        if (configPath() == null) return mapOf("skipped" to true, "reason" to "config missing")
        if (isRunning()) return mapOf("skipped" to true, "reason" to "already running")
        return start()
    }

    /** 用户从面板复制的配置模板（TOML，frp v0.52+） */
    fun buildTemplate(): String = """
        |serverAddr = "你的节点地址"
        |serverPort = 7200
        |user = "你的用户ID"
        |dnsServer = "223.6.6.6"
        |
        |[auth]
        |method = "token"
        |token = "你的令牌"
        |
        |[transport]
        |tcpMux = true
        |protocol = "tcp"
        |tls.enable = false
        |
        |[[proxies]]
        |name = "jsxposedx-mcp"
        |type = "tcp"
        |localIP = "127.0.0.1"
        |localPort = 8765
        |remotePort = 你的外网端口
        |
        |[proxies.transport]
        |useEncryption = false
        |useCompression = false
    """.trimMargin()
}
