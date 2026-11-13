package com.jsxposed.x.bridge

import android.content.Context
import android.util.Log
import com.jsxposed.x.core.bridge.apk_analysis_native.ApkAnalysis
import com.jsxposed.x.core.bridge.apk_analysis_native.ApkSession
import com.jsxposed.x.core.bridge.so_analysis_native.SoAnalysis
import java.io.File

/**
 * MCP 逆向分析工具集（设备端）。
 *
 * 补齐原版内置 AI 的 12 个 APK/SO 分析工具，外加 1 个 API 手册检索工具。
 * 全部复用 App 内已有的 [ApkAnalysis] / [SoAnalysis]，不重复实现。
 *
 * 设计要点：
 *   - session 按包名缓存，避免每次调用都重新解包 APK（jadx 首次加载要几十秒）
 *   - 所有方法返回 JSON 友好的 Map，PC 端直接透传
 *   - 任何异常都转成 {success:false, error:{...}}，不让异常穿透到 WebSocket
 */
class McpTools(private val context: Context) {

    companion object {
        private const val TAG = "McpTools"
        /** 同时保留的 APK 会话上限，超出时关掉最早的 */
        private const val MAX_SESSIONS = 2
    }

    private val apkAnalysis = ApkAnalysis(context, ApkSession(context))
    private val soAnalysis = SoAnalysis(context)

    /** packageName -> sessionId */
    private val sessions = object : LinkedHashMap<String, String>(4, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, String>,
        ): Boolean {
            if (size > MAX_SESSIONS) {
                runCatching { apkAnalysis.closeSession(eldest.value) }
                return true
            }
            return false
        }
    }

    fun handle(method: String, params: Map<String, Any?>?): Map<String, Any?>? {
        return try {
            when (method) {
                // ---- APK 静态分析 ----
                "apk.manifest" -> apkManifest(params)
                "apk.files" -> apkFiles(params)
                "apk.packages" -> apkPackages(params)
                "apk.classes" -> apkClasses(params)
                "apk.search" -> apkSearch(params)
                "apk.smali" -> apkSmali(params)
                "apk.decompile" -> apkDecompile(params)

                // ---- SO 分析 ----
                "so.info" -> soInfo(params)
                "so.symbols" -> soSymbols(params)
                "so.strings" -> soStrings(params)
                "so.jni" -> soJni(params)

                // ---- 调试辅助 ----
                "device.screenshot" -> screenshot(params)

                // ---- 文档 ----
                "doc.apiManual" -> apiManual(params)

                else -> null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "handle $method failed", t)
            fail("INTERNAL_ERROR", t.message ?: t.javaClass.simpleName)
        }
    }

    // ==================== APK 分析 ====================

    /** 打开（或复用）目标 APK 的会话，返回 sessionId */
    private fun sessionFor(params: Map<String, Any?>?): String {
        val pkg = requireString(params, "packageName")
        sessions[pkg]?.let { return it }
        val sid = apkAnalysis.openSession(pkg)
        sessions[pkg] = sid
        return sid
    }

    /** 当前会话里的 dex 路径列表（每次现查，APK 更新后能跟上） */
    private fun dexPathsOf(sid: String): List<String> =
        apkAnalysis.getApkAssets(sid)
            .filter { !it.isDirectory && it.name.endsWith(".dex") }
            .map { it.path }

    private fun apkManifest(params: Map<String, Any?>?): Map<String, Any?> {
        val sid = sessionFor(params)
        val m = apkAnalysis.parseManifest(sid)
        return success(
            mapOf(
                "packageName" to m.packageName,
                "versionName" to m.versionName,
                "versionCode" to m.versionCode,
                "minSdk" to m.minSdk,
                "targetSdk" to m.targetSdk,
                "applicationLabel" to m.applicationLabel,
                "debuggable" to m.debuggable,
                "allowBackup" to m.allowBackup,
                "permissions" to m.permissions.filterNotNull(),
                "activities" to m.activities.filterNotNull().map { component(it) },
                "services" to m.services.filterNotNull().map { component(it) },
                "receivers" to m.receivers.filterNotNull().map { component(it) },
                "providers" to m.providers.filterNotNull().map { component(it) },
            )
        )
    }

    private fun component(c: com.jsxposed.x.core.bridge.apk_analysis_native.ApkComponent) =
        mapOf(
            "name" to c.name,
            "exported" to c.exported,
            "process" to c.process,
            "intentActions" to c.intentActions.filterNotNull(),
        )

    private fun apkFiles(params: Map<String, Any?>?): Map<String, Any?> {
        val sid = sessionFor(params)
        val path = (params?.get("path") as? String) ?: ""
        val limit = (params?.get("limit") as? Number)?.toInt() ?: 200
        val assets = apkAnalysis.getApkAssetsAt(sid, path)
        return success(
            mapOf(
                "path" to path,
                "total" to assets.size,
                "entries" to assets.take(limit).map {
                    mapOf(
                        "path" to it.path,
                        "name" to it.name,
                        "size" to it.size,
                        "isDirectory" to it.isDirectory,
                    )
                },
                "truncated" to (assets.size > limit),
            )
        )
    }

    private fun apkPackages(params: Map<String, Any?>?): Map<String, Any?> {
        val sid = sessionFor(params)
        val prefix = (params?.get("prefix") as? String) ?: ""
        val list = apkAnalysis.getDexPackages(sid, dexPathsOf(sid), prefix)
        return success(mapOf("prefix" to prefix, "count" to list.size, "packages" to list))
    }

    private fun apkClasses(params: Map<String, Any?>?): Map<String, Any?> {
        val sid = sessionFor(params)
        val pkg = requireString(params, "packageName")
        val limit = (params?.get("limit") as? Number)?.toInt() ?: 300
        val list = apkAnalysis.getDexClasses(sid, dexPathsOf(sid), pkg)
        return success(
            mapOf(
                "packageName" to pkg,
                "total" to list.size,
                "classes" to list.take(limit).map {
                    mapOf(
                        "name" to it.className,
                        "superClass" to it.superClass,
                        "interfaces" to it.interfaces.filterNotNull(),
                        "methodCount" to it.methodCount,
                        "fieldCount" to it.fieldCount,
                        "isAbstract" to it.isAbstract,
                        "isInterface" to it.isInterface,
                        "isEnum" to it.isEnum,
                    )
                },
                "truncated" to (list.size > limit),
            )
        )
    }

    private fun apkSearch(params: Map<String, Any?>?): Map<String, Any?> {
        val sid = sessionFor(params)
        val keyword = requireString(params, "keyword")
        val list = apkAnalysis.searchDexClasses(sid, dexPathsOf(sid), keyword)
        return success(mapOf("keyword" to keyword, "count" to list.size, "classes" to list))
    }

    private fun apkSmali(params: Map<String, Any?>?): Map<String, Any?> {
        val sid = sessionFor(params)
        val cls = requireString(params, "className")
        val code = apkAnalysis.getClassSmali(sid, dexPathsOf(sid), cls)
        return success(mapOf("className" to cls, "smali" to code))
    }

    private fun apkDecompile(params: Map<String, Any?>?): Map<String, Any?> {
        val sid = sessionFor(params)
        val cls = requireString(params, "className")
        val code = apkAnalysis.decompileClass(sid, dexPathsOf(sid), cls)
        return success(mapOf("className" to cls, "java" to code))
    }

    // ==================== SO 分析 ====================

    /**
     * SoAnalysis 的公开方法都要求 (sessionId, soPath)，其中 soPath 是 APK 内的
     * 相对路径（如 lib/arm64-v8a/libfoo.so）。这里统一注册会话后调用。
     */
    private fun soSession(params: Map<String, Any?>?): Pair<String, String> {
        val sid = sessionFor(params)
        val soPath = requireString(params, "soPath")
        val pkg = requireString(params, "packageName")
        val apkPath = context.packageManager.getApplicationInfo(pkg, 0).sourceDir
        soAnalysis.registerSession(sid, apkPath)
        return sid to soPath
    }

    private fun soInfo(params: Map<String, Any?>?): Map<String, Any?> {
        val (sid, soPath) = soSession(params)
        val h = soAnalysis.parseSoHeader(sid, soPath)
        return success(
            mapOf(
                "soPath" to soPath,
                "magic" to h.magic,
                "classType" to h.classType,
                "dataEncoding" to h.dataEncoding,
                "osAbi" to h.osAbi,
                "fileType" to h.fileType,
                "machine" to h.machine,
                "entryPoint" to h.entryPoint,
                "sectionHeaderCount" to h.sectionHeaderCount,
                "programHeaderCount" to h.programHeaderCount,
            )
        )
    }

    private fun soSymbols(params: Map<String, Any?>?): Map<String, Any?> {
        val (sid, soPath) = soSession(params)
        val kind = (params?.get("kind") as? String) ?: "exported"
        val limit = (params?.get("limit") as? Number)?.toInt() ?: 500
        val list = if (kind == "imported") {
            soAnalysis.getImportedSymbols(sid, soPath)
        } else {
            soAnalysis.getExportedSymbols(sid, soPath)
        }
        return success(
            mapOf(
                "soPath" to soPath,
                "kind" to kind,
                "total" to list.size,
                "symbols" to list.take(limit).map {
                    mapOf(
                        "name" to it.name,
                        "type" to it.type,
                        "binding" to it.binding,
                        "visibility" to it.visibility,
                        "address" to it.address,
                        "size" to it.size,
                    )
                },
                "truncated" to (list.size > limit),
            )
        )
    }

    private fun soStrings(params: Map<String, Any?>?): Map<String, Any?> {
        val (sid, soPath) = soSession(params)
        val keyword = params?.get("keyword") as? String
        val limit = (params?.get("limit") as? Number)?.toInt() ?: 200
        val all = soAnalysis.getSoStrings(sid, soPath)
        val list = if (keyword.isNullOrBlank()) all else all.filter { it.value.contains(keyword, true) }
        return success(
            mapOf(
                "soPath" to soPath,
                "keyword" to keyword,
                "total" to list.size,
                "strings" to list.take(limit).map {
                    mapOf("value" to it.value, "offset" to it.offset, "section" to it.section)
                },
                "truncated" to (list.size > limit),
            )
        )
    }

    private fun soJni(params: Map<String, Any?>?): Map<String, Any?> {
        val (sid, soPath) = soSession(params)
        val list = soAnalysis.getJniFunctions(sid, soPath)
        return success(
            mapOf(
                "soPath" to soPath,
                "total" to list.size,
                "functions" to list.map {
                    mapOf(
                        "symbolName" to it.symbolName,
                        "javaClass" to it.javaClass,
                        "javaMethod" to it.javaMethod,
                        "signature" to it.signature,
                        "address" to it.address,
                        "isDynamic" to it.isDynamic,
                    )
                },
            )
        )
    }

    // ==================== 调试辅助 ====================

    private fun screenshot(params: Map<String, Any?>?): Map<String, Any?> {
        val out = File(context.cacheDir, "mcp_screenshot.png")
        val cmd = "screencap -p ${out.absolutePath}"
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        val done = p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)
        if (!done) {
            p.destroyForcibly()
            return fail("TIMEOUT", "screencap 超时（可能需要 root 授权）")
        }
        if (!out.exists() || out.length() == 0L) {
            return fail("FAILED", "截图文件为空，检查 root 权限")
        }
        val b64 = android.util.Base64.encodeToString(out.readBytes(), android.util.Base64.NO_WRAP)
        return success(mapOf("mime" to "image/png", "size" to out.length(), "base64" to b64))
    }

    // ==================== API 手册 ====================

    /**
     * 读取 App 内置的 JsXposedX API 手册。
     *
     * PC 端 agent 原来拿不到这份文档，只能上网瞎搜 —— 而这份手册是唯一权威的
     * `Jx.*` API 清单（26KB）。这里支持：
     *   section: 空=返回目录；否则按标题关键字返回对应章节正文
     *   query:   全文关键字搜索，返回命中的小节
     */
    private fun apiManual(params: Map<String, Any?>?): Map<String, Any?> {
        val lang = (params?.get("lang") as? String) ?: "zh"
        val section = params?.get("section") as? String
        val query = params?.get("query") as? String

        val assetName = if (lang == "en") "JsxposedX_API_en.md" else "JsxposedX_API.md"
        val text = context.assets.open("flutter_assets/assets/raws/$assetName")
            .bufferedReader().use { it.readText() }

        // 按 1/2 级标题切块
        val blocks = splitByHeading(text)

        if (query != null && query.isNotBlank()) {
            val hits = blocks.filter { it.body.contains(query, ignoreCase = true) }
            return success(
                mapOf(
                    "lang" to lang,
                    "query" to query,
                    "count" to hits.size,
                    "sections" to hits.take(10).map {
                        mapOf("title" to it.title, "level" to it.level, "content" to it.body.trim())
                    },
                )
            )
        }

        if (section.isNullOrBlank()) {
            return success(
                mapOf(
                    "lang" to lang,
                    "totalChars" to text.length,
                    "toc" to blocks.filter { it.level <= 2 }.map {
                        mapOf("title" to it.title, "level" to it.level, "chars" to it.body.length)
                    },
                    "hint" to "传 section=\"零、脚本编写规范\" 取该章全文；或传 query=\"hookMethod\" 全文搜索",
                )
            )
        }

        val hit = blocks.firstOrNull { it.title.contains(section, ignoreCase = true) }
            ?: return fail("SECTION_NOT_FOUND", "没有匹配「$section」的章节，先不传 section 看目录")

        return success(
            mapOf(
                "lang" to lang,
                "title" to hit.title,
                "level" to hit.level,
                "chars" to hit.body.length,
                "content" to hit.body.trim(),
            )
        )
    }

    private data class MdBlock(val level: Int, val title: String, val body: String)

    /** 把 Markdown 按 1~2 级标题切块（含子级内容） */
    private fun splitByHeading(text: String): List<MdBlock> {
        val lines = text.lines()
        val out = mutableListOf<MdBlock>()
        var curLevel = 0
        var curTitle = ""
        val buf = StringBuilder()

        fun flush() {
            if (curTitle.isNotEmpty()) {
                out.add(MdBlock(curLevel, curTitle, buf.toString()))
            }
            buf.clear()
        }

        for (line in lines) {
            val m = Regex("^(#{1,2})\\s+(.+)$").find(line)
            if (m != null) {
                flush()
                curLevel = m.groupValues[1].length
                curTitle = m.groupValues[2].trim()
            } else {
                buf.append(line).append('\n')
            }
        }
        flush()
        return out
    }

    // ==================== 工具 ====================

    private fun requireString(params: Map<String, Any?>?, key: String): String {
        val v = params?.get(key)
        if (v is String && v.isNotEmpty()) return v
        throw IllegalArgumentException("缺少必填参数: $key")
    }

    private fun success(data: Map<String, Any?>) = mapOf("success" to true, "data" to data)

    private fun fail(code: String, message: String) =
        mapOf("success" to false, "error" to mapOf("errorCode" to code, "errorMessage" to message))
}
