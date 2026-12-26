package com.jsxposed.x.bridge

/** Parses a supplied Android native crash excerpt. No process, filesystem or logcat access. */
internal object NativeCrashReport {
    private val library = Regex("""[A-Za-z0-9_.+-]{1,180}\.so""")
    private val hex = Regex("""(?:[0-9A-Fa-f]{2}){1,64}""")
    private val frame = Regex("""(?:^|\s)#(\d{1,4})\s+pc\s+[0-9a-fA-F]{1,16}\s+(\S{1,1024})""")
    private val build = Regex("""\(BuildId:\s*([0-9a-fA-F]{2,128})\)""", RegexOption.IGNORE_CASE)
    private val signal = Regex("""\bsignal\s+\d+\s+\((SIG[A-Z0-9]{1,18})\)""")
    private val abi = Regex("""\bABI:\s*['"]?([a-zA-Z0-9_-]{1,32})""")

    fun summarize(args: Map<String, Any?>): Map<String, Any> {
        val text = args["trace"] as? String ?: ""
        require(text.length in 1..131072 && text.isNotBlank()) { "trace 必须为 1 至 131072 字符" }
        val target = args["library"] as? String
        val expected = (args["expectedBuildId"] as? String)?.lowercase()
        require(target == null || library.matches(target)) { "library 请填 .so 文件名，不含路径" }
        require(expected == null || (target != null && hex.matches(expected))) {
            "比较 Build ID 时需指定 library 和偶数位十六进制 expectedBuildId"
        }
        var arch = "unknown"
        var sig = "unknown"
        var seen = 0
        var matched = 0
        var skipped = 0
        val ids = linkedSetOf<String>()
        val frames = mutableListOf<Map<String, Any>>()
        for (line in text.lineSequence()) {
            if (line.length > 4096) { skipped++; continue }
            if (arch == "unknown") abi.find(line)?.let { arch = it.groupValues[1] }
            if (sig == "unknown") signal.find(line)?.let { sig = it.groupValues[1] }
            val hit = frame.find(line) ?: continue
            val name = hit.groupValues[2].substringAfterLast('/').substringAfterLast('!')
            if (!library.matches(name)) continue
            seen++
            if (target != null && name != target) continue
            matched++
            val id = build.find(line, hit.range.last + 1)?.groupValues?.get(1)
                ?.lowercase()?.takeIf { hex.matches(it) }
            if (id != null) ids.add(id)
            if (frames.size < 64) frames.add(mapOf(
                "frame" to hit.groupValues[1].toInt(),
                "library" to name,
                "buildId" to (id ?: "unknown"),
            ))
        }
        require(seen > 0) { "未识别到 #00 pc … libxxx.so 格式的栈帧，请提供单次 native 崩溃栈" }
        val status = when {
            matched == 0 -> "LIBRARY_NOT_IN_TRACE"
            expected == null -> "NOT_COMPARED"
            ids.isEmpty() -> "BUILD_ID_MISSING"
            ids.size > 1 -> "AMBIGUOUS_BUILD_IDS"
            expected in ids -> "MATCH"
            else -> "MISMATCH"
        }
        return mapOf(
            "abi" to arch, "signal" to sig, "soFrames" to seen,
            "matchedFrames" to matched, "frames" to frames,
            "truncated" to (matched > frames.size), "skippedLongLines" to skipped,
            "buildIdStatus" to status,
        )
    }
}
