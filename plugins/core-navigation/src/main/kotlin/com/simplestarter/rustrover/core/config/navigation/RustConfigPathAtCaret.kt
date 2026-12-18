package com.simplestarter.rustrover.core.config.navigation

/**
 * 光标处识别出的配置路径引用。
 *
 * [preferTable] 为 true 表示路径指向配置表（`#[configuration]` / `get_config_to_struct`），
 * 为 false 表示指向具体键（`get_config_value_by_path` / `on_property`）。
 */
data class ConfigPathRef(val path: String, val preferTable: Boolean)

/**
 * 在 Rust 源码文本中判断光标处的字符串是否承载配置路径。
 *
 * RustRover 未提供公开的 Rust PSI，因此这里基于文本回溯：
 * 1. 定位光标所在的字符串字面量（普通串、原始串）；
 * 2. 校验内容是否为合法点分路径；
 * 3. 回溯识别上下文：`#[configuration(...)]` 的前缀参数，或白名单配置 API 的路径参数。
 */
object RustConfigPathAtCaret {

    fun find(text: String, offset: Int): ConfigPathRef? {
        if (text.isEmpty() || offset < 0 || offset > text.length) return null
        val literal = findLiteral(text, offset) ?: findLiteral(text, offset - 1) ?: return null
        val path = literal.content
        if (!isConfigPath(path)) return null
        return detectAttribute(text, literal, path) ?: detectCall(text, literal, path)
    }

    private data class Literal(
        val tokenStart: Int,
        val contentStart: Int,
        val contentEnd: Int,
        val content: String,
    )

    private fun findLiteral(text: String, caret: Int): Literal? {
        if (caret < 0 || caret > text.length) return null
        val windowStart = maxOf(0, caret - CONTEXT_WINDOW)
        val windowEnd = minOf(text.length, caret + CONTEXT_WINDOW)
        var i = windowStart
        while (i < windowEnd) {
            when (text[i]) {
                '/' -> i = skipComment(text, i, windowEnd)
                '\'' -> i = skipCharOrLifetime(text, i, windowEnd).coerceAtLeast(i + 1)
                '"' -> {
                    val close = skipNormalString(text, i, windowEnd)
                    if (isClosedQuote(text, i, close)) {
                        // 光标偏移是字符间隙：close-1 为闭合引号位置，光标可停在它之前
                        if (i < caret && caret < close) {
                            return Literal(i, i + 1, close - 1, text.substring(i + 1, close - 1))
                        }
                        i = close
                    } else {
                        i = maxOf(close, i + 1)
                    }
                }
                'r', 'b', 'c' -> {
                    val raw = tryRawString(text, i, windowEnd)
                    if (raw != null) {
                        if (i < caret && caret <= raw.contentEnd) {
                            return Literal(
                                i,
                                raw.contentStart,
                                raw.contentEnd,
                                text.substring(raw.contentStart, raw.contentEnd),
                            )
                        }
                        i = raw.tokenEnd
                    } else {
                        i++
                    }
                }
                else -> i++
            }
        }
        return null
    }

    private fun detectAttribute(text: String, literal: Literal, path: String): ConfigPathRef? {
        val windowStart = maxOf(0, literal.tokenStart - CONTEXT_WINDOW)
        val before = text.substring(windowStart, literal.tokenStart)
        val match = CONFIGURATION_ATTRIBUTE.findAll(before).lastOrNull() ?: return null
        val openParen = windowStart + match.range.last
        if (openParen >= literal.tokenStart) return null
        // 只有属性的直接参数才是前缀；条件表达式内嵌调用里的字符串不算
        if (parenDepthAt(text, openParen, literal.tokenStart) != 1) return null
        return when (classifyAttributeArgument(text, literal.tokenStart)) {
            AttributeArgument.POSITIONAL, AttributeArgument.PREFIX ->
                ConfigPathRef(path, preferTable = true)
            AttributeArgument.OTHER -> null
        }
    }

    private fun detectCall(text: String, literal: Literal, path: String): ConfigPathRef? {
        val windowStart = maxOf(0, literal.tokenStart - CONTEXT_WINDOW)
        val prefix = text.substring(windowStart, literal.tokenStart)
        val openLocal = findEnclosingParen(prefix) ?: return null
        val open = windowStart + openLocal
        val callee = readCallee(text, open) ?: return null

        val isValueApi = callee.name == "get_config_value_by_path"
        val isStructApi = callee.name == "get_config_to_struct"
        val isConditionApi = callee.name == "on_property" || callee.name == "on_property_eq"
        if (!isValueApi && !isStructApi && !isConditionApi) return null

        // 方法调用：路径是第一个参数；自由/关联函数：前两个 API 的路径是第二个参数
        val expectedIndex = if (isConditionApi || callee.isMethod) 0 else 1
        val argumentIndex = countTopLevelCommas(text, open + 1, literal.tokenStart)
        if (argumentIndex != expectedIndex) return null

        return ConfigPathRef(path, preferTable = isStructApi)
    }

    private data class RawSpan(
        val contentStart: Int,
        val contentEnd: Int,
        val tokenEnd: Int,
    )

    /** 识别 `r"..."`、`r#"..."#`、`br#"..."#` 等原始字符串。 */
    private fun tryRawString(text: String, start: Int, limit: Int): RawSpan? {
        var i = start
        if (text[i] == 'b' || text[i] == 'c') i++
        if (i >= limit || text[i] != 'r') return null
        i++
        val hashStart = i
        while (i < limit && text[i] == '#') i++
        if (i >= limit || text[i] != '"') return null
        val hashes = i - hashStart
        val contentStart = i + 1
        val closing = "\"" + "#".repeat(hashes)
        val close = text.indexOf(closing, contentStart)
        if (close < 0 || close >= limit) return null
        return RawSpan(contentStart, close, close + closing.length)
    }

    private data class Callee(val name: String, val isMethod: Boolean)

    private fun readCallee(text: String, openParen: Int): Callee? {
        var i = openParen - 1
        while (i >= 0 && text[i].isWhitespace()) i--
        // 跳过 turbofish：::<CronConfig>
        if (i >= 0 && text[i] == '>') {
            var depth = 0
            while (i >= 0) {
                when (text[i]) {
                    '>' -> depth++
                    '<' -> {
                        depth--
                        if (depth == 0) {
                            i--
                            break
                        }
                    }
                }
                i--
            }
            // 跳过后停在 `::` 之前，继续回退到函数名
            if (i >= 1 && text[i] == ':' && text[i - 1] == ':') i -= 2
            while (i >= 0 && text[i].isWhitespace()) i--
        }

        val nameEnd = i + 1
        while (i >= 0 && (text[i].isLetterOrDigit() || text[i] == '_')) i--
        val name = text.substring(i + 1, nameEnd)
        if (name.isEmpty() || !(name[0].isLetter() || name[0] == '_')) return null

        // `.` 表示方法调用；`::` / 空白表示自由或关联函数
        val isMethod = i >= 0 && text[i] == '.'
        return Callee(name, isMethod)
    }

    /** 统计从开括号到当前参数之间、括号深度为 0 的逗号数量。 */
    private fun countTopLevelCommas(text: String, from: Int, until: Int): Int {
        var depth = 0
        var commas = 0
        var i = from
        while (i < until) {
            when (text[i]) {
                '(', '[', '{' -> { depth++; i++ }
                ')', ']', '}' -> { if (depth > 0) depth--; i++ }
                ',' -> { if (depth == 0) commas++; i++ }
                '/' -> i = skipComment(text, i, until).coerceAtLeast(i + 1)
                '\'' -> i = skipCharOrLifetime(text, i, until).coerceAtLeast(i + 1)
                '"' -> i = skipNormalString(text, i, until).coerceAtLeast(i + 1)
                'r', 'b', 'c' -> {
                    val raw = tryRawString(text, i, until)
                    i = raw?.tokenEnd ?: (i + 1)
                }
                else -> i++
            }
        }
        return commas
    }

    /** 返回前缀文本中最后一个未闭合的 `(`，即字符串所在调用的开括号。 */
    private fun findEnclosingParen(prefix: String): Int? {
        val stack = ArrayDeque<Int>()
        var i = 0
        while (i < prefix.length) {
            when (prefix[i]) {
                '(' -> { stack.addLast(i); i++ }
                ')' -> { if (stack.isNotEmpty()) stack.removeLast(); i++ }
                '/' -> i = skipComment(prefix, i, prefix.length).coerceAtLeast(i + 1)
                '\'' -> i = skipCharOrLifetime(prefix, i, prefix.length).coerceAtLeast(i + 1)
                '"' -> i = skipNormalString(prefix, i, prefix.length).coerceAtLeast(i + 1)
                'r', 'b', 'c' -> {
                    val raw = tryRawString(prefix, i, prefix.length)
                    i = raw?.tokenEnd ?: (i + 1)
                }
                else -> i++
            }
        }
        return stack.lastOrNull()
    }

    private enum class AttributeArgument { POSITIONAL, PREFIX, OTHER }

    /** 判断字符串位于 `#[configuration(...)]` 中哪个参数：位置参数、prefix、还是其他。 */
    private fun classifyAttributeArgument(text: String, literalStart: Int): AttributeArgument {
        var i = literalStart - 1
        while (i >= 0 && text[i].isWhitespace()) i--
        if (i < 0) return AttributeArgument.OTHER
        return when (text[i]) {
            '(', ',' -> AttributeArgument.POSITIONAL
            '=' -> {
                var j = i - 1
                while (j >= 0 && text[j].isWhitespace()) j--
                val nameEnd = j + 1
                while (j >= 0 && (text[j].isLetterOrDigit() || text[j] == '_')) j--
                val name = text.substring(j + 1, nameEnd)
                if (name == "prefix") AttributeArgument.PREFIX else AttributeArgument.OTHER
            }
            else -> AttributeArgument.OTHER
        }
    }

    /**
     * 返回属性开括号到目标字符串处的括号深度；<= 0 表示属性在字符串之前已闭合。
     * 深度 1 表示字符串是属性的直接参数。
     */
    private fun parenDepthAt(text: String, openParen: Int, until: Int): Int {
        var depth = 1
        var i = openParen + 1
        while (i < until) {
            when (text[i]) {
                '"' -> i = skipNormalString(text, i, until).coerceAtLeast(i + 1)
                '\'' -> i = skipCharOrLifetime(text, i, until).coerceAtLeast(i + 1)
                '/' -> i = skipComment(text, i, until).coerceAtLeast(i + 1)
                'r', 'b', 'c' -> {
                    val raw = tryRawString(text, i, until)
                    i = raw?.tokenEnd ?: (i + 1)
                }
                '(' -> { depth++; i++ }
                ')' -> {
                    depth--
                    if (depth <= 0) return 0
                    i++
                }
                ']' -> return 0
                else -> i++
            }
        }
        return depth
    }

    private fun isConfigPath(path: String): Boolean {
        if (path.isEmpty() || path.length > MAX_PATH_LENGTH) return false
        return path.split('.').all { segment ->
            segment.isNotEmpty() && segment.all { it.isLetterOrDigit() || it == '_' || it == '-' }
        }
    }

    private fun isClosedQuote(text: String, quote: Int, close: Int): Boolean =
        close > quote + 1 && close <= text.length && text[close - 1] == '"'

    /** 返回闭合引号之后的下标；遇到换行视为未闭合（普通字符串不能跨行）。 */
    private fun skipNormalString(text: String, quote: Int, limit: Int): Int {
        var i = quote + 1
        while (i < limit) {
            when (text[i]) {
                '\\' -> i += 2
                '"' -> return i + 1
                '\n' -> return i
                else -> i++
            }
        }
        return limit
    }

    private fun skipCharOrLifetime(text: String, start: Int, limit: Int): Int {
        if (start + 1 < limit && text[start + 1] == '\\') {
            var i = start + 2
            while (i < limit) {
                if (text[i] == '\n') return i
                if (text[i] == '\'') return i + 1
                i++
            }
            return limit
        }
        if (start + 2 < limit && text[start + 2] == '\'') return start + 3
        return start + 1
    }

    private fun skipComment(text: String, start: Int, limit: Int): Int {
        if (start + 1 >= limit) return start + 1
        return when (text[start + 1]) {
            '/' -> {
                val newline = text.indexOf('\n', start)
                if (newline < 0 || newline >= limit) limit else newline + 1
            }
            '*' -> skipBlockComment(text, start, limit)
            else -> start + 1
        }
    }

    private fun skipBlockComment(text: String, start: Int, limit: Int): Int {
        var depth = 0
        var i = start
        while (i < limit) {
            when {
                text.startsWith("/*", i) -> { depth++; i += 2 }
                text.startsWith("*/", i) -> {
                    depth--
                    i += 2
                    if (depth == 0) return i
                }
                else -> i++
            }
        }
        return limit
    }

    private val CONFIGURATION_ATTRIBUTE =
        Regex("""#\[\s*(?:::\s*)?(?:[A-Za-z_][A-Za-z0-9_]*\s*::\s*)*configuration\s*\(""")

    private const val CONTEXT_WINDOW = 2000
    private const val MAX_PATH_LENGTH = 256
}
