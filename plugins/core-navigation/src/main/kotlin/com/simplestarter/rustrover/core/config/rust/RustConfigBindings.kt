package com.simplestarter.rustrover.core.config.rust

import com.simplestarter.rustrover.core.config.text.normalizeLineSeparators

/**
 * `get_config_to_struct` 调用点给出的「配置前缀 → 结构体」绑定。
 *
 * 框架内建配置（`web`、`cron`、`app` 等）的结构体并不带 `#[configuration]`，
 * 前缀只出现在反序列化调用处，例如：
 * - `ctx.get_config_to_struct::<WebConfig>("web")`
 * - `let logger_config: LoggerConfig = get_config_to_struct(config, "logger")`
 */
data class ConfigStructBinding(val structName: String, val prefix: String)

object RustConfigBindings {

    private const val CALL = "get_config_to_struct"

    fun parse(rawText: String): List<ConfigStructBinding> {
        val text = normalizeLineSeparators(rawText)
        if (!text.contains(CALL)) return emptyList()

        val bindings = LinkedHashSet<ConfigStructBinding>()
        for (match in TURBOFISH.findAll(text)) {
            val structName = simpleName(match.groupValues[1])
            val args = argumentText(text, match.range.last) ?: continue
            val prefix = lastStringLiteral(args) ?: continue
            bindings += ConfigStructBinding(structName, prefix)
        }
        // 函数形式从 let 绑定上的类型标注取结构体名，例如
        // `let app_config: AppConfig = match get_config_to_struct(config, "app") { ... }`
        for (match in ANNOTATED.findAll(text)) {
            val structName = simpleName(match.groupValues[1])
            // 正则匹配恰好结束于调用名末尾，回溯出它的起点
            val callStart = match.range.last - CALL.length + 1
            val args = argumentText(text, callStart) ?: continue
            val prefix = lastStringLiteral(args) ?: continue
            bindings += ConfigStructBinding(structName, prefix)
        }
        return bindings.toList()
    }

    private fun simpleName(path: String): String = path.substringAfterLast(':')

    /** 从调用名之后找到首个实参括号，按括号深度截取实参文本（字符串内的括号不参与计数）。 */
    private fun argumentText(text: String, afterCall: Int): String? {
        val open = text.indexOf('(', afterCall)
        if (open < 0) return null
        var depth = 0
        var i = open
        while (i < text.length) {
            when (text[i]) {
                // skipString 已返回闭引号之后的位置，不能再自增，否则会吞掉后续字符
                '"' -> {
                    i = skipString(text, i)
                    continue
                }
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return text.substring(open + 1, i)
                }
            }
            i++
        }
        return null
    }

    private fun skipString(text: String, quote: Int): Int {
        var i = quote + 1
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                '"' -> return i + 1
                else -> i++
            }
        }
        return text.length
    }

    private fun lastStringLiteral(args: String): String? =
        STRING_LITERAL.findAll(args).lastOrNull()?.groupValues?.get(1)

    private val TURBOFISH = Regex("""get_config_to_struct\s*::\s*<\s*([A-Za-z_][A-Za-z0-9_:]*)\s*>""")

    private val ANNOTATED =
        Regex("""let\s+[A-Za-z_][A-Za-z0-9_]*\s*:\s*([A-Za-z_][A-Za-z0-9_:]*)\s*=[\s\S]{0,120}?$CALL""")

    private val STRING_LITERAL = Regex("\"([^\"]*)\"")
}
