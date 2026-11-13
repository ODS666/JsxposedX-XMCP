package com.jsxposed.x.bridge

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 内网穿透（frp）隧道管理。
 *
 * 场景：手机与电脑不在同一局域网（或跨运营商），靠 ChmlFrp 之类把
 * 本机 8765 映射到公网域名，PC 端就能用固定的 wss://xxx 连。
 *
 * 这里不内嵌 frpc 二进制（体积 + 架构适配成本高），只做三件事：
 *   1. 保存/读取用户从面板拿到的 frpc.ini 配置
 *   2. 用 root 起停 frpc 进程（如果用户自己推了二进制）
 *   3. 解析 frpc 日志，回显隧道是否已建立 + 公网地址
 */
class FrpTunnel(private val context: Context) {

    companion object {
        private const val TAG = "FrpTunnel"
        const val CONFIG_PATH = "/data/local/tmp/jsx-frpc/frpc.ini"
        const val BIN_PATH = "/data/local/tmp/jsx-frpc/frpc"
        const val LOG_PATH = "/data/local/tmp/jsx-frpc/frpc.log"
        const val PID_PATH = "/data/local/tmp/jsx-frpc/frpc.pid"
    }

    private fun su(cmd: String, timeoutSec: Long = 15): String {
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
            Log.w(TAG, "su failed: $cmd", e)
            ""
        }
    }

    /** 读用户填的 frpc.ini */
    fun readConfig(): String = su("cat $CONFIG_PATH 2>/dev/null").trim()

    /** 保存 frpc.ini（内容原样写入，不做校验） */
    fun saveConfig(content: String): Map<String, Any?> {
        val dir = CONFIG_PATH.substringBeforeLast('/')
        su("mkdir -p $dir")
        val tmp = "$CONFIG_PATH.tmp"
        // 用 base64 传递，避开引号/换行转义问题
        val b64 = android.util.Base64.encodeToString(
            content.toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP,
        )
        su("echo '$b64' | base64 -d > $tmp && mv $tmp $CONFIG_PATH && chmod 600 $CONFIG_PATH")
        val back = readConfig()
        return mapOf(
            "saved" to back.isNotBlank(),
            "bytes" to back.length,
            "path" to CONFIG_PATH,
        )
    }

    fun isBinaryInstalled(): Boolean =
        su("[ -x $BIN_PATH ] && echo yes || echo no").contains("yes")

    fun isRunning(): Boolean {
        val pid = su("cat $PID_PATH 2>/dev/null").trim()
        if (pid.isEmpty()) return false
        return su("kill -0 $pid 2>/dev/null && echo alive || echo dead").contains("alive")
    }

    /** 启动 frpc；要求二进制与配置都已就位 */
    fun start(): Map<String, Any?> {
        if (!isBinaryInstalled()) {
            return mapOf(
                "started" to false,
                "reason" to "BINARY_MISSING",
                "hint" to "把对应架构的 frpc 推到 $BIN_PATH 并 chmod 755",
            )
        }
        if (readConfig().isBlank()) {
            return mapOf(
                "started" to false,
                "reason" to "CONFIG_MISSING",
                "hint" to "先把面板生成的 frpc.ini 内容保存进来",
            )
        }
        su("mkdir -p ${LOG_PATH.substringBeforeLast('/')}")
        su("nohup $BIN_PATH -c $CONFIG_PATH > $LOG_PATH 2>&1 & echo \$! > $PID_PATH")
        Thread.sleep(1500)
        return mapOf(
            "started" to isRunning(),
            "pid" to su("cat $PID_PATH 2>/dev/null").trim(),
            "log" to tailLog(20),
        )
    }

    fun stop(): Map<String, Any?> {
        val pid = su("cat $PID_PATH 2>/dev/null").trim()
        if (pid.isNotEmpty()) su("kill $pid 2>/dev/null")
        su("rm -f $PID_PATH")
        Thread.sleep(500)
        return mapOf("stopped" to !isRunning())
    }

    /** 从日志里抓公网地址与连接状态 */
    fun status(): Map<String, Any?> {
        val log = tailLog(60)
        val running = isRunning()
        // frpc 日志里成功后会打 "start proxy success" 或 "login to server success"
        val connected = log.contains("start proxy success", true) ||
            log.contains("login to server success", true)
        // 抓形如 "xxx.chmlfrp.net:12345" 的地址
        val addr = Regex("([A-Za-z0-9_.-]+\\.[A-Za-z]{2,}):(\\d{2,5})")
            .findAll(log)
            .map { "${it.groupValues[1]}:${it.groupValues[2]}" }
            .filterNot { it.startsWith("127.0.0.1") }
            .distinct()
            .toList()

        return mapOf(
            "binaryInstalled" to isBinaryInstalled(),
            "configSaved" to readConfig().isNotBlank(),
            "running" to running,
            "connected" to connected,
            "addresses" to addr,
            "configPath" to CONFIG_PATH,
            "binaryPath" to BIN_PATH,
            "logTail" to log.takeLast(2000),
        )
    }

    private fun tailLog(lines: Int): String =
        su("tail -n $lines $LOG_PATH 2>/dev/null").trim()

    /** 把当前 8765 端口拼成一段可用的 frpc.ini 模板，用户只需填 token/节点 */
    fun buildTemplate(): String = """
        |# ChmlFrp 面板：隧道管理 → 配置文件 → 生成，把内容整段替换到这里
        |# 关键三项必须是：type=tcp  local_ip=127.0.0.1  local_port=8765
        |[common]
        |server_addr = 你的节点地址
        |server_port = 7000
        |token = 你的用户令牌
        |
        |[jsxposedx-mcp]
        |type = tcp
        |local_ip = 127.0.0.1
        |local_port = 8765
        |remote_port = 你的外网端口
    """.trimMargin()
}
