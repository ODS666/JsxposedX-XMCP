package com.jsxposed.x.bridge

/**
 * MCP 工具清单（设备端）。
 *
 * 与 pc-bridge/mcp-server.mjs 的 TOOLS 表保持一致 —— HTTP 模式下客户端
 * 直接从设备拿 schema，不再依赖那个 node 脚本。
 *
 * 每个条目：工具名 → (协议方法, 描述, 参数 schema)
 */
object McpToolSchemas {

    private fun s(
        props: Map<String, Map<String, Any?>> = emptyMap(),
        required: List<String> = emptyList(),
    ): Map<String, Any?> = mapOf(
        "type" to "object",
        "properties" to props,
        "required" to required,
        "additionalProperties" to false,
    )

    private fun str(desc: String) = mapOf("type" to "string", "description" to desc)
    private fun num(desc: String) = mapOf("type" to "number", "description" to desc)
    private fun bool(desc: String) = mapOf("type" to "boolean", "description" to desc)
    private fun en(desc: String, values: List<String>) =
        mapOf("type" to "string", "description" to desc, "enum" to values)

    /** 工具名 → 协议方法（大部分同名，少数做映射） */
    private val METHOD_MAP: Map<String, String> = mapOf(
        "jsx_ping" to "device.get_info",
        "jsx_capabilities" to "device.get_capabilities",
        "jsx_projects" to "project.list",
        "jsx_scripts" to "script.list",
        "jsx_script_read" to "script.read",
        "jsx_script_write" to "script.write",
        "jsx_script_toggle" to "script.toggle",
        "jsx_script_delete" to "script.delete",
        "jsx_script_push" to "script.push",
        "jsx_run" to "script.run",
        "jsx_app_restart" to "app.restart",
        "jsx_shell" to "shell.exec",
        "jsx_logs" to "log.query",
        "jsx_scope" to "scope.list",
        "jsx_hook_status" to "hook.status",
        "jsx_diagnose" to "hook.status",
        "jsx_manifest" to "apk.manifest",
        "jsx_apk_files" to "apk.files",
        "jsx_apk_packages" to "apk.packages",
        "jsx_apk_classes" to "apk.classes",
        "jsx_apk_search" to "apk.search",
        "jsx_smali" to "apk.smali",
        "jsx_decompile" to "apk.decompile",
        "jsx_so_crash_report" to "so.crash_report",
        "jsx_so_info" to "so.info",
        "jsx_so_symbols" to "so.symbols",
        "jsx_so_strings" to "so.strings",
        "jsx_so_jni" to "so.jni",
        "jsx_screenshot" to "device.screenshot",
        "jsx_api_manual" to "doc.apiManual",
        "jsx_mcp_config" to "mcp.config",
        "jsx_tunnel" to "tunnel.status",
    )

    fun methodOf(toolName: String): String? = METHOD_MAP[toolName]

    private data class Tool(
        val name: String,
        val desc: String,
        val schema: Map<String, Any?>,
    )

    private val list: List<Tool> = listOf(
        Tool("jsx_ping", "检查设备是否可达，返回设备信息、能力位与局域网地址。", s()),
        Tool("jsx_capabilities", "xposed / frida / root / shell / screenshot 能力位。", s()),
        Tool("jsx_api_manual",
            "读 App 内置的 JsXposedX API 手册（Jx.* 全部接口）。写脚本前必须先查，不要凭记忆编 API。不传参返回目录；传 section 取该章全文；传 query 全文搜索。",
            s(
                mapOf(
                    "section" to str("章节标题关键字，如「一、基础 API」"),
                    "query" to str("全文搜索关键字，如 hookMethod"),
                    "lang" to en("语言", listOf("zh", "en")),
                )
            )),
        Tool("jsx_projects", "列出已建立的项目（每个项目 = 一个被 hook 的目标 app）。", s()),
        Tool("jsx_scripts", "列出某个目标 app 的 Xposed JS 脚本及启停状态。",
            s(mapOf("packageName" to str("目标应用包名")), listOf("packageName"))),
        Tool("jsx_script_read", "读取脚本源码。",
            s(mapOf("packageName" to str("包名"), "localPath" to str("路径或文件名")),
                listOf("packageName", "localPath"))),
        Tool("jsx_script_write", "写入脚本（覆盖同名），不会自动启用。",
            s(mapOf("packageName" to str("包名"), "localPath" to str("文件名"),
                    "content" to str("脚本全文")),
                listOf("packageName", "localPath", "content"))),
        Tool("jsx_script_toggle", "启用/停用脚本（写开关 + 重建注入快照）。",
            s(mapOf("packageName" to str("包名"), "localPath" to str("路径"),
                    "enabled" to bool("是否启用")),
                listOf("packageName", "localPath", "enabled"))),
        Tool("jsx_script_delete", "删除脚本。",
            s(mapOf("packageName" to str("包名"), "localPath" to str("路径")),
                listOf("packageName", "localPath"))),
        Tool("jsx_script_push", "一步下发：写脚本 + 启用 + 重建快照。",
            s(mapOf("packageName" to str("包名"), "name" to str("文件名"),
                    "content" to str("脚本全文"), "enabled" to bool("默认 true")),
                listOf("packageName", "name", "content"))),
        Tool("jsx_run", "拉起目标应用。",
            s(mapOf("packageName" to str("包名"), "restart" to bool("先 killall")),
                listOf("packageName"))),
        Tool("jsx_app_restart", "强制重启目标应用（改 scope 后必做）。",
            s(mapOf("packageName" to str("包名")), listOf("packageName"))),
        Tool("jsx_manifest", "解析 APK Manifest：权限、四大组件、SDK 版本、debuggable。",
            s(mapOf("packageName" to str("包名")), listOf("packageName"))),
        Tool("jsx_apk_files", "列出 APK 内的文件/目录。",
            s(mapOf("packageName" to str("包名"), "path" to str("路径前缀"),
                    "limit" to num("条数上限")),
                listOf("packageName"))),
        Tool("jsx_apk_packages", "列出 dex 里的包名。",
            s(mapOf("packageName" to str("包名"), "prefix" to str("包名前缀")),
                listOf("packageName"))),
        Tool("jsx_apk_classes", "列出指定包下的所有类。",
            s(mapOf("packageName" to str("包名"), "package" to str("要列类的包名"),
                    "limit" to num("条数上限")),
                listOf("packageName", "package"))),
        Tool("jsx_apk_search", "按关键字搜索类名。",
            s(mapOf("packageName" to str("包名"), "keyword" to str("关键字")),
                listOf("packageName", "keyword"))),
        Tool("jsx_smali", "获取指定类的 Smali 字节码。",
            s(mapOf("packageName" to str("包名"), "className" to str("完整类名")),
                listOf("packageName", "className"))),
        Tool("jsx_decompile", "用 jadx 反编译成 Java 源码（首次较慢）。",
            s(mapOf("packageName" to str("包名"), "className" to str("完整类名")),
                listOf("packageName", "className"))),
        Tool("jsx_so_crash_report", "离线汇总一份脱敏 Android native 崩溃栈的 ABI、信号、SO 栈帧及 Build ID；不读取进程，不定位源码行。", s(
            mapOf(
                "trace" to str("单次崩溃的文本栈，最多 131072 字符"),
                "library" to str("可选，只看指定文件名，例如 libdemo.so"),
                "expectedBuildId" to str("可选，核对该库符号文件对应的十六进制 Build ID；同时提供 library"),
            ),
            listOf("trace"),
        )),
        Tool("jsx_so_info", "解析 SO 的 ELF 头。",
            s(mapOf("packageName" to str("包名"),
                    "soPath" to str("APK 内路径，如 lib/arm64-v8a/libfoo.so")),
                listOf("packageName", "soPath"))),
        Tool("jsx_so_symbols", "列出 SO 的导出/导入符号。",
            s(mapOf("packageName" to str("包名"), "soPath" to str("SO 路径"),
                    "kind" to en("类型", listOf("exported", "imported")),
                    "limit" to num("条数上限")),
                listOf("packageName", "soPath"))),
        Tool("jsx_so_strings", "提取 SO 里的字符串。",
            s(mapOf("packageName" to str("包名"), "soPath" to str("SO 路径"),
                    "keyword" to str("过滤关键字"), "limit" to num("条数上限")),
                listOf("packageName", "soPath"))),
        Tool("jsx_so_jni", "列出 SO 里的 JNI 函数。",
            s(mapOf("packageName" to str("包名"), "soPath" to str("SO 路径")),
                listOf("packageName", "soPath"))),
        Tool("jsx_screenshot", "截取当前屏幕（需 root），返回本机保存路径。", s()),
        Tool("jsx_shell", "以 root（默认）或 shell 执行命令。",
            s(mapOf("command" to str("命令"), "useSu" to bool("是否用 su")),
                listOf("command"))),
        Tool("jsx_console", "控制台 logcat 采集控制。",
            s(mapOf(
                "action" to en("操作", listOf("state", "start", "stop", "clear",
                    "set_level", "set_search", "set_paused", "set_autoscroll")),
                "packageName" to str("包名"), "level" to str("V/D/I/W/E"),
                "query" to str("搜索"), "paused" to bool("暂停"),
                "autoScroll" to bool("自动滚动"),
            ))),
        Tool("jsx_logs", "只读旧版历史库；不是当前手机日志。需要旧版会话 ID。", s(
            mapOf(
                "conversationId" to str("旧版会话 ID，不能用应用包名代替"),
                "limit" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 500),
            ),
            listOf("conversationId"),
        )),
        Tool("jsx_scope", "LSPosed 作用域：list / add / remove。",
            s(mapOf(
                "action" to en("操作", listOf("list", "add", "remove")),
                "packageName" to str("包名"), "userId" to num("用户 id"),
            ))),
        Tool("jsx_hook_status", "汇总注入状态：service 连接、能力位、作用域。",
            s(mapOf("packageName" to str("包名")))),
        Tool("jsx_diagnose", "兼容别名，与 jsx_hook_status 返回相同状态，不做额外诊断。",
            s(mapOf("packageName" to str("包名")))),
        Tool("jsx_mcp_config", "生成可粘贴的 MCP 客户端配置（三种地址变体）。",
            s(mapOf("serverPath" to str("mcp-server.mjs 路径（HTTP 模式可忽略）")))),
        Tool("jsx_tunnel", "内网穿透（frp）：status / template / save / start / stop。",
            s(mapOf(
                "action" to en("操作", listOf("status", "template", "save", "read", "start", "stop")),
                "content" to str("frpc.ini 全文（action=save）"),
            ))),
    )

    private val byName = list.associateBy { it.name }

    // Validate the published flat schema before dispatch. Do not echo argument values.
    fun argumentError(name: String, args: Map<String, Any?>): String? {
        val schema = byName[name]?.schema ?: return null
        val properties = schema["properties"] as Map<*, *>
        val required = schema["required"] as List<*>
        for (key in required) {
            val value = args[key]
            if (value == null || (value is String && value.isBlank())) return "缺少必填字段: $key"
        }
        for ((key, value) in args) {
            // Leave compatibility extensions to the existing handlers.
            val rule = properties[key] as? Map<*, *> ?: continue
            val valid = when (rule["type"]) {
                "string" -> value is String
                "boolean" -> value is Boolean
                "number" -> value is Number && value.toDouble().isFinite()
                "integer" -> value is Number && value.toDouble() % 1.0 == 0.0
                else -> true
            }
            if (!valid) return "字段类型错误: $key，应为 ${rule["type"]}"
            val allowed = rule["enum"] as? List<*>
            if (allowed != null && value !in allowed) return "枚举值无效: $key"
            if (value is Number) {
                val min = rule["minimum"] as? Number
                val max = rule["maximum"] as? Number
                if (min != null && value.toDouble() < min.toDouble()) return "$key 不能小于 $min"
                if (max != null && value.toDouble() > max.toDouble()) return "$key 不能大于 $max"
            }
        }
        return null
    }

    /** MCP tools/list 要求的格式 */
    val TOOLS: List<Map<String, Any?>> = list.map {
        mapOf(
            "name" to it.name,
            "description" to it.desc,
            "inputSchema" to it.schema,
        )
    }
}
