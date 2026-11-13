package com.jsxposed.x.bridge

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * frpc 二进制下载器。
 *
 * 从本项目的 GitHub Release 下载预编译的 frpc（Android arm64），
 * 解压后推到 /data/local/tmp/jsx-frpc/frpc 并 chmod 755。
 *
 * 为什么不用 App 内置：frpc 17MB，且要分架构；放 Release 让用户按需下载。
 */
class FrpcDownloader(private val context: Context) {

    companion object {
        private const val TAG = "FrpcDownloader"

        /** 与本项目 Release 对齐；换版本改这里 */
        const val VERSION = "0.72.0"
        const val DOWNLOAD_URL =
            "https://github.com/ODS666/JsxposedX-XMCP/releases/download/frpc-v0.72.0/frpc-arm64-v0.72.0.zip"

        /** 官方备用源（Release 挂了时兜底） */
        const val FALLBACK_URL =
            "https://github.com/fatedier/frp/releases/download/v0.72.0/frp_0.72.0_android_arm64.tar.gz"

        private const val TARGET = "/data/local/tmp/jsx-frpc/frpc"
        private const val DIR = "/data/local/tmp/jsx-frpc"
    }

    private fun su(cmd: String, timeoutSec: Long = 30): String {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val out = StringBuilder()
            val t = Thread {
                runCatching {
                    p.inputStream.bufferedReader().useLines { ls ->
                        ls.forEach { out.append(it).append('\n') }
                    }
                }
            }.apply { isDaemon = true; start() }
            if (!p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly(); t.join(800); "[timeout]"
            } else {
                t.join(800); out.toString()
            }
        } catch (e: Exception) {
            Log.w(TAG, "su failed: $cmd", e); ""
        }
    }

    /**
     * 检测二进制是否已就位（不要求可执行，存在即算）。
     * 与 FrpTunnel.isBinaryInstalled 保持一致的多路径探测。
     */
    fun isInstalled(): Boolean = findInstalled() != null

    private val CANDIDATES = listOf(
        TARGET,
        "$DIR/frpc-arm64",
        "/data/local/tmp/frpc",
        "/data/adb/frpc",
    )

    fun findInstalled(): String? {
        for (p in CANDIDATES) {
            if (su("[ -f '$p' ] && echo yes").contains("yes")) {
                // 补执行权限
                if (!su("[ -x '$p' ] && echo yes").contains("yes")) {
                    su("chmod 755 '$p' 2>/dev/null")
                }
                return p
            }
        }
        return null
    }

    /** root 是否可用（su 能跑通） */
    fun hasRoot(): Boolean {
        val r = su("id 2>/dev/null")
        return r.contains("uid=0")
    }

    /**
     * 下载并安装。返回进度回调给 UI。
     * @param onProgress (bytesRead, totalBytes) -> Unit
     */
    fun install(
        onProgress: ((Long, Long) -> Unit)? = null,
        onLog: ((String) -> Unit)? = null,
    ): Map<String, Any?> {
        findInstalled()?.let {
            return mapOf(
                "installed" to true,
                "alreadyInstalled" to true,
                "path" to it,
            )
        }

        // 没 root 根本写不进 /data/local/tmp/jsx-frpc（并且 su 会卡住等待弹窗）
        if (!hasRoot()) {
            return mapOf(
                "installed" to false,
                "reason" to "NO_ROOT",
                "hint" to "需要 root 权限写入 $TARGET；请在 Magisk/KernelSU 里给本应用授权",
            )
        }

        val tmpZip = File(context.cacheDir, "frpc-download.zip")
        return try {
            onLog?.invoke("开始下载…")
            val ok = download(DOWNLOAD_URL, tmpZip, onProgress)
            if (!ok) {
                onLog?.invoke("主源失败，尝试官方源…")
                if (!downloadFallback(tmpZip, onProgress)) {
                    return mapOf("installed" to false, "reason" to "DOWNLOAD_FAILED")
                }
            }
            onLog?.invoke("下载完成 ${tmpZip.length()} bytes，开始解压…")

            val bin = extractFrpc(tmpZip)
                ?: return mapOf("installed" to false, "reason" to "EXTRACT_FAILED")

            onLog?.invoke("解压完成 ${bin.length()} bytes，写入设备…")
            val pushed = pushToDevice(bin)
            bin.delete()
            tmpZip.delete()

            if (!pushed) {
                return mapOf("installed" to false, "reason" to "PUSH_FAILED")
            }

            onLog?.invoke("安装完成")
            mapOf(
                "installed" to isInstalled(),
                "path" to TARGET,
                "version" to VERSION,
                "size" to (su("stat -c %s $TARGET 2>/dev/null").trim().toLongOrNull() ?: 0L),
            )
        } catch (e: Exception) {
            Log.e(TAG, "install failed", e)
            mapOf("installed" to false, "reason" to "EXCEPTION", "message" to (e.message ?: ""))
        }
    }

    // ---------------- 下载 ----------------

    private fun download(url: String, dest: File, onProgress: ((Long, Long) -> Unit)?): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "JsxposedX-MCP")
            }
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "download $url -> ${conn.responseCode}")
                return false
            }
            val total = conn.contentLengthLong
            var read = 0L
            conn.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        read += n
                        onProgress?.invoke(read, total)
                    }
                }
            }
            read > 0
        } catch (e: Exception) {
            Log.e(TAG, "download failed", e)
            false
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * 官方源是 .tar.gz，这里用简单办法：解 gzip 后按 tar 格式扫 frpc。
     * 不引第三方库 —— tar 结构够简单。
     */
    private fun downloadFallback(dest: File, onProgress: ((Long, Long) -> Unit)?): Boolean {
        val tgz = File(context.cacheDir, "frpc-download.tar.gz")
        if (!download(FALLBACK_URL, tgz, onProgress)) return false
        return try {
            val bin = extractFrpcFromTarGz(tgz)
            if (bin == null) {
                tgz.delete(); return false
            }
            val moved = pushToDevice(bin)
            bin.delete(); tgz.delete()
            moved
        } catch (e: Exception) {
            Log.e(TAG, "fallback failed", e)
            false
        }
    }

    // ---------------- 解压 ----------------

    /** 从 zip 里取 frpc */
    private fun extractFrpc(zip: File): File? {
        return try {
            ZipInputStream(zip.inputStream().buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.endsWith("frpc")) {
                        val out = File(context.cacheDir, "frpc-bin")
                        out.outputStream().use { o -> zis.copyTo(o) }
                        return out
                    }
                    entry = zis.nextEntry
                }
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "unzip failed", e)
            null
        }
    }

    /** 从 tar.gz 里取 frpc（tar 头 512 字节，名字在前 100 字节，大小在 124..136 八进制） */
    private fun extractFrpcFromTarGz(tgz: File): File? {
        return try {
            java.util.zip.GZIPInputStream(tgz.inputStream().buffered()).use { gz ->
                val header = ByteArray(512)
                while (true) {
                    var got = 0
                    while (got < 512) {
                        val n = gz.read(header, got, 512 - got)
                        if (n <= 0) break
                        got += n
                    }
                    if (got < 512) break
                    if (header.all { it == 0.toByte() }) break

                    val name = String(header, 0, 100, Charsets.UTF_8).trimEnd('\u0000')
                    val sizeStr = String(header, 124, 12, Charsets.UTF_8).trim('\u0000', ' ')
                    val size = sizeStr.toLongOrNull(8) ?: 0L

                    if (name.endsWith("frpc") && size > 0) {
                        val out = File(context.cacheDir, "frpc-bin")
                        out.outputStream().use { o ->
                            var left = size
                            val buf = ByteArray(64 * 1024)
                            while (left > 0) {
                                val n = gz.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n <= 0) break
                                o.write(buf, 0, n)
                                left -= n
                            }
                        }
                        return out
                    } else {
                        // 跳过内容（512 对齐）
                        var left = (size + 511) / 512 * 512
                        val buf = ByteArray(64 * 1024)
                        while (left > 0) {
                            val n = gz.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n <= 0) break
                            left -= n
                        }
                    }
                }
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "untar failed", e)
            null
        }
    }

    // ---------------- 推送到设备 ----------------

    private fun pushToDevice(bin: File): Boolean {
        return try {
            su("mkdir -p $DIR")
            // 用 cat 写二进制：base64 编码后由设备侧解码，避开权限与重定向问题
            val b64 = android.util.Base64.encodeToString(bin.readBytes(), android.util.Base64.NO_WRAP)
            val tmp = "$DIR/frpc.b64"
            // 分块写，避免命令行过长
            su("rm -f $tmp")
            b64.chunked(60_000).forEach { chunk ->
                su("echo '$chunk' >> $tmp")
            }
            su("base64 -d $tmp > $TARGET && chmod 755 $TARGET && rm -f $tmp")
            val ok = su("[ -x $TARGET ] && echo yes").contains("yes")
            Log.i(TAG, "push to device: $ok")
            ok
        } catch (e: Exception) {
            Log.e(TAG, "push failed", e)
            false
        }
    }
}
