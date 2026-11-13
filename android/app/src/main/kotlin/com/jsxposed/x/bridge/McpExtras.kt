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
 * MCP 鎵╁睍鏂规硶锛堣澶囩锛夈€? *
 * 鍙ˉ PC 绔?agent 鐪熸闇€瑕併€佽€屽師鍗忚缂虹殑鍥涚被鑳藉姏锛? *   1. scope.*        鈥斺€?鐩存帴鍙敤鐨?LSPosed 浣滅敤鍩熻鍐欙紙甯﹀け璐ュ師鍥狅紝涓嶅啀鍙洖 boolean锛? *   2. script.push    鈥斺€?鍐欒剼鏈?+ 寮€寮€鍏?+ 閲嶅缓蹇収锛屼竴娆?RPC 瀹屾垚
 *   3. hook.status    鈥斺€?鐩爣杩涚▼鍒板簳娉ㄥ叆娌℃湁锛坙ogcat 瀹炶瘉锛屼笉鏄寽锛? *   4. device.network 鈥斺€?灞€鍩熺綉 IP锛孭C 绔笉鐢ㄦ墜鎶? *
 * 璁捐绾︽潫锛氫笉鏀规棦鏈夋柟娉曡涔夛紝鍏ㄩ儴璧?fallback锛涜€?PC 绔笉璁よ繖浜涙柟娉曚篃涓嶅彈褰卞搷銆? */
class McpExtras(private val context: Context) {

    companion object {
        private const val TAG = "McpExtras"
        private const val P = "pinia"
    }

    private val project = Project(context)
    private val pinia = Pinia(context)

    fun handle(method: String, params: Map<String, Any?>?): Map<String, Any?>? = when (method) {
        "device.network" -> success(networkInfo())
        "scope.list" -> success(mapOf("scopes" to LSPosed.listScope(), "serviceConnected" to LSPosed.isServiceConnected()))
        "scope.add" -> scopeAdd(params)
        "scope.remove" -> scopeRemove(params)
        "script.push" -> scriptPush(params)
        "app.restart" -> appRestart(params)
        "hook.status" -> success(hookStatus(params))
        else -> null
    }

    // ---------------- 浣滅敤鍩?----------------

    /**
     * 璧?LSPosed 瀹樻柟 requestScope锛堜細寮圭獥/閫氱煡锛夛紝骞舵妸澶辫触鍘熷洜鍘熸牱甯﹀洖鍘汇€?     * 寮逛笉鍑烘潵鐨勪笁涓湡瀹炲師鍥狅紝閮戒綋鐜板湪 errorCode 閲岋細
     *   SERVICE_NULL      妯″潡娌″湪 LSPosed 閲屽惎鐢紙鎴栨鏋惰烦杩囦簡鏈ā鍧楋紝鍏稿瀷鏄?api102 鍖呰鍦?API101 妗嗘灦涓婏級
     *   NO_PROMPT         妗嗘灦鏀跺埌璇锋眰浣嗘病寮癸紙Android 13+ 閫氱煡鏉冮檺娌℃巿 鈫?閫氱煡琚潤榛樹涪寮冿級
     *   DENIED/TIMEOUT    鐢ㄦ埛鐐逛簡鎷掔粷 / 瓒呮椂
     */
    private fun scopeAdd(params: Map<String, Any?>?): Map<String, Any?> {
        val pkg = requireString(params, "packageName")
        val existing = LSPosed.listScope()
        if (existing.contains(pkg)) {
            return success(mapOf("approved" to true, "alreadyInScope" to true, "packageName" to pkg))
        }

        if (!LSPosed.isServiceConnected()) {
            return fail("SERVICE_NULL", "XposedService 鏈繛鎺ワ細妯″潡娌″湪 LSPosed 閲屽惎鐢紝鎴栧綋鍓嶈鐨勬槸 api102 鍖呰€屾鏋跺彧鏀寔 API101")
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
                    result = fail("DENIED", "鐢ㄦ埛鎷掔粷浜嗕綔鐢ㄥ煙鐢宠锛?packageName")
                    lock.notifyAll()
                }
            }

            override fun onTimeout(packageName: String) {
                synchronized(lock) {
                    settled = true
                    result = fail("TIMEOUT", "浣滅敤鍩熺敵璇疯秴鏃讹紙鐢ㄦ埛娌＄偣锛夛細$packageName")
                    lock.notifyAll()
                }
            }

            override fun onFailed(packageName: String, message: String) {
                synchronized(lock) {
                    settled = true
                    result = fail("REQUEST_FAILED", "LSPosed 鎷掔粷璇ョ敵璇凤細$message")
                    lock.notifyAll()
                }
            }
        })

        // 绛夊洖璋冿紝鏈€澶?20s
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

        // 20s 鍐呮病鏈変换浣曞洖璋?= 妗嗘灦鏃㈡病寮圭獥涔熸病鎶ラ敊
        return fail(
            if (prompted) "TIMEOUT" else "NO_PROMPT",
            buildString {
                append("requestScope 鍙戝嚭鍚?20s 鏃犲洖璋冿紝涓?)
                append(if (prompted) "宸插脊绐椾絾鏃犱汉鎿嶄綔" else "妗嗘灦娌℃湁寮逛换浣?UI")
                append("銆傝渚濇纭锛?)
                append("鈶燣SPosed 閲屾湰妯″潡澶勪簬銆屽凡鍚敤銆嶏紱")
                append("鈶ndroid 13+ 宸叉巿浜堥€氱煡鏉冮檺锛圥OST_NOTIFICATIONS锛夛紝鍚﹀垯鐢宠閫氱煡琚潤榛樹涪寮冿紱")
                append("鈶SPosed 璁剧疆閲屾湭鍏抽棴銆屼綔鐢ㄥ煙鐢宠銆嶏紱")
                append("鈶ｆ鏋?API 鐗堟湰 鈮?93銆?)
            }
        )
    }

    private fun scopeRemove(params: Map<String, Any?>?): Map<String, Any?> {
        val pkg = requireString(params, "packageName")
        val err = LSPosed.removeScopeWithError(pkg)
        return if (err == null) success(mapOf("removed" to true, "packageName" to pkg))
        else fail("REMOVE_FAILED", err)
    }

    // ---------------- 鑴氭湰涓€姝ヤ笅鍙?----------------

    /**
     * write 鈫?toggle(on) 鈫?閲嶅缓蹇収銆傚師鏉?PC 绔杩炲彂涓夋鑴氭湰鎿嶄綔锛屼腑闂翠换涓€澶辫触灏卞崐姝荤姸鎬併€?     */
    private fun scriptPush(params: Map<String, Any?>?): Map<String, Any?> {
        val pkg = requireString(params, "packageName")
        val name = requireString(params, "name")
        val content = requireString(params, "content")
        val enabled = params?.get("enabled") as? Boolean ?: true

        project.createJsScript(pkg, content, name, false)

        // 鍐欑洏鍚庡繀椤绘寜銆岃澶囩湡瀹炲叏璺緞銆嶅彇 key 鈥斺€?ScriptLoader 鐢ㄧ殑灏辨槸鍏ㄨ矾寰勶紝
        // 鑻ヨ繖閲岀敤瑁告枃浠跺悕褰?key锛屽紑鍏虫案杩滃涓嶄笂锛岃剼鏈細涓€鐩磋璁や负 disabled銆?        val all = project.getJsScripts(pkg)
        val target = all.firstOrNull { it.endsWith("/$name") || it == name }
            ?: all.firstOrNull { java.io.File(it).name == name }
            ?: throw IllegalStateException("鍐欏叆鍚庢壘涓嶅埌鑴氭湰 $name锛屾鏌ラ」鐩洰褰曟潈闄?)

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
                "nextStep" to "force-stop 鐩爣搴旂敤鍚庨噸鏂版媺璧凤紝娉ㄥ叆鎵嶄細鐢熸晥",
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

    // ---------------- 娉ㄥ叆瀹炶瘉 ----------------

    /**
     * 涓嶇寽锛岀洿鎺ョ湅涓ゅ璇佹嵁锛?     *   ps    鈥斺€?鐩爣杩涚▼鍦ㄤ笉鍦?     *   logcat鈥斺€?鏈夋病鏈?MainHook 鎵撶殑閭ｈ finish锛堟ā鍧楃湡姝ｅ姞杞藉畬鎵嶆墦锛?     */
    private fun hookStatus(params: Map<String, Any?>?): Map<String, Any?> {
        val pkg = params?.get("packageName") as? String
        val caps = statusSummary()

        val pidOut = su("pidof -s ${pkg ?: context.packageName} 2>/dev/null || echo 0")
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
     * 璇绘湰 APK 鑷繁鐨?META-INF/xposed/module.prop銆?     * 杩欐槸鍒ゆ柇銆岃閿?flavor銆嶇殑鍞竴鍙潬璇佹嵁锛歮inApiVersion=102 鐨勫寘瑁呭埌鍙敮鎸?101 鐨勬鏋朵笂锛?     * LSPosed 浼氶潤榛樿烦杩囷紝logcat 涓€琛岄兘娌℃湁銆?     */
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

    // ---------------- 缃戠粶 ----------------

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

    // ---------------- 宸ュ叿 ----------------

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
