package com.simplestarter.rustrover.core.config.text

import com.simplestarter.rustrover.core.base.parse.normalizeLineSeparators

/** TOML 中被索引的条目类型。 */
enum class TomlKeyKind { TABLE, KEY }

/**
 * 一条可跳转的 TOML 位置。
 *
 * [path] 是点分路径；[offset] 与 [length] 是文件内字符偏移，
 * 分别指向表头的 `[` 或键的起始字符。
 */
data class TomlKeyEntry(
    val path: String,
    val kind: TomlKeyKind,
    val offset: Int,
    val length: Int,
)

/**
 * 轻量 TOML 键扫描器。
 *
 * 只提取"表头 + 键"的位置，不构建完整语法树：RustRover 的 TOML 支持属于闭源内部 API，
 * 基于文本的扫描在平台升级时更稳定，也足够支撑单向跳转。
 *
 * 覆盖：`[a.b]` / `[[a.b]]` 表头、点分键 `a.b = 1`、引号键、`"..."` 与 `'...'` 字符串、
 * `"""..."""` / `'''...'''` 多行字符串、跨行数组与内联表、行注释。
 */
object TomlKeys {

    fun parse(rawText: String): List<TomlKeyEntry> = scan(rawText).entries

    internal fun scan(rawText: String): TomlScan {
        val text = normalizeLineSeparators(rawText)
        val entries = ArrayList<TomlKeyEntry>()
        val continuationLineStarts = HashSet<Int>()
        var tablePath: List<String> = emptyList()
        val state = ScanState()

        var lineStart = 0
        while (lineStart <= text.length) {
            var lineEnd = text.indexOf('\n', lineStart)
            if (lineEnd < 0) lineEnd = text.length

            // 值跨行时，整行都属于上一个键的值，不能再按"键行"解析
            val continuation = state.multiline != null || state.bracketDepth > 0 || state.braceDepth > 0
            if (continuation) continuationLineStarts += lineStart

            var pos = lineStart
            while (pos < lineEnd && (text[pos] == ' ' || text[pos] == '\t')) pos++

            var valueStart = -1
            if (continuation) {
                valueStart = lineStart
            } else if (pos < lineEnd && text[pos] != '#') {
                if (text.startsWith("[[", pos)) {
                    val close = findHeaderEnd(text, pos + 2, lineEnd, "]]")
                    if (close >= 0) {
                        val path = parseDottedKey(text.substring(pos + 2, close))
                        if (path.isNotEmpty()) {
                            tablePath = path
                            entries += TomlKeyEntry(path.joinToString("."), TomlKeyKind.TABLE, pos, close + 2 - pos)
                        }
                        valueStart = close + 2
                    }
                } else if (text[pos] == '[') {
                    val close = findHeaderEnd(text, pos + 1, lineEnd, "]")
                    if (close >= 0) {
                        val path = parseDottedKey(text.substring(pos + 1, close))
                        if (path.isNotEmpty()) {
                            tablePath = path
                            entries += TomlKeyEntry(path.joinToString("."), TomlKeyKind.TABLE, pos, close + 1 - pos)
                        }
                        valueStart = close + 1
                    }
                } else {
                    val equals = findEquals(text, pos, lineEnd)
                    if (equals > pos) {
                        val keyText = text.substring(pos, equals).trimEnd()
                        val segments = parseDottedKey(keyText)
                        if (segments.isNotEmpty()) {
                            val path = (tablePath + segments).joinToString(".")
                            entries += TomlKeyEntry(path, TomlKeyKind.KEY, pos, keyText.length)
                        }
                        valueStart = equals + 1
                    }
                }
            }

            // 扫描值区域以维护跨行状态（字符串、数组、内联表）
            if (valueStart in 0..lineEnd) {
                scanValue(text, valueStart, lineEnd, state)
            }

            if (lineEnd >= text.length) break
            lineStart = lineEnd + 1
        }
        return TomlScan(entries, continuationLineStarts)
    }

    private class ScanState {
        var bracketDepth = 0
        var braceDepth = 0
        var multiline: String? = null
    }

    private fun scanValue(text: String, start: Int, end: Int, state: ScanState) {
        var i = start
        while (i < end) {
            val delimiter = state.multiline
            if (delimiter != null) {
                // 多行基本字符串里反斜杠转义下一个字符，包括引号
                if (delimiter == TRIPLE_DOUBLE && text[i] == '\\') {
                    i += 2
                    continue
                }
                if (text.startsWith(delimiter, i)) {
                    state.multiline = null
                    i += 3
                    continue
                }
                i++
                continue
            }
            when (text[i]) {
                '#' -> return
                '"' -> {
                    if (text.startsWith(TRIPLE_DOUBLE, i)) {
                        state.multiline = TRIPLE_DOUBLE
                        i += 3
                    } else {
                        i = skipBasicString(text, i, end)
                    }
                }
                '\'' -> {
                    if (text.startsWith(TRIPLE_SINGLE, i)) {
                        state.multiline = TRIPLE_SINGLE
                        i += 3
                    } else {
                        i = skipLiteralString(text, i, end)
                    }
                }
                '[' -> { state.bracketDepth++; i++ }
                ']' -> { if (state.bracketDepth > 0) state.bracketDepth--; i++ }
                '{' -> { state.braceDepth++; i++ }
                '}' -> { if (state.braceDepth > 0) state.braceDepth--; i++ }
                else -> i++
            }
        }
    }

    private fun findHeaderEnd(text: String, from: Int, end: Int, token: String): Int {
        var i = from
        while (i < end) {
            when {
                text.startsWith(token, i) -> return i
                text[i] == '"' -> i = skipBasicString(text, i, end)
                text[i] == '\'' -> i = skipLiteralString(text, i, end)
                else -> i++
            }
        }
        return -1
    }

    private fun findEquals(text: String, from: Int, end: Int): Int {
        var i = from
        while (i < end) {
            when (text[i]) {
                '=' -> return i
                '"' -> i = skipBasicString(text, i, end)
                '\'' -> i = skipLiteralString(text, i, end)
                else -> i++
            }
        }
        return -1
    }

    /** 返回闭合引号之后的下标；行内字符串未闭合时停在行尾。 */
    private fun skipBasicString(text: String, quoteIndex: Int, end: Int): Int {
        var i = quoteIndex + 1
        while (i < end) {
            when (text[i]) {
                '\\' -> i += 2
                '"' -> return i + 1
                else -> i++
            }
        }
        return end
    }

    private fun skipLiteralString(text: String, quoteIndex: Int, end: Int): Int {
        var i = quoteIndex + 1
        while (i < end) {
            if (text[i] == '\'') return i + 1
            i++
        }
        return end
    }

    /**
     * 解析点分键：按 `.` 切分，引号内的 `.` 不作为分隔符，并去掉引号。
     */
    private fun parseDottedKey(raw: String): List<String> {
        val segments = ArrayList<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaped = false
        for (char in raw) {
            if (quote != null) {
                when {
                    quote == '"' && escaped -> {
                        current.append(char)
                        escaped = false
                    }
                    quote == '"' && char == '\\' -> escaped = true
                    char == quote -> quote = null
                    else -> current.append(char)
                }
            } else {
                when (char) {
                    '"', '\'' -> quote = char
                    '.' -> {
                        segments += current.toString().trim()
                        current.clear()
                    }
                    else -> current.append(char)
                }
            }
        }
        segments += current.toString().trim()
        return segments.filter { it.isNotEmpty() }
    }

    private const val TRIPLE_DOUBLE = "\"\"\""
    private const val TRIPLE_SINGLE = "'''"
}

internal data class TomlScan(
    val entries: List<TomlKeyEntry>,
    val continuationLineStarts: Set<Int>,
)
