package com.simplestarter.rustrover.core.base.parse

/**
 * 把换行统一成 `\n`。
 *
 * 编辑器 Document 加载文件时会把 CRLF/CR 归一成 LF，而 `VfsUtilCore.loadText` 保留原始换行；
 * 基于文本计算的文件偏移必须先归一，否则行数越多偏差越大。
 */
fun normalizeLineSeparators(text: String): String {
    if (text.indexOf('\r') < 0) return text
    return text.replace("\r\n", "\n").replace('\r', '\n')
}

fun isIdentifierStart(char: Char): Boolean = char == '_' || char.isLetter()

fun isIdentifierPart(char: Char): Boolean = char == '_' || char.isLetterOrDigit()

fun identifierEnd(text: String, start: Int, limit: Int): Int {
    var i = start
    while (i < limit && isIdentifierPart(text[i])) i++
    return i
}

fun matchesWord(text: String, start: Int, limit: Int, word: String): Boolean {
    if (start > 0 && isIdentifierPart(text[start - 1])) return false
    if (!text.startsWith(word, start)) return false
    val end = start + word.length
    return end >= limit || !isIdentifierPart(text[end])
}

/** 跳过空白与注释，返回下一个有效字符下标。 */
fun skipTriviaForward(text: String, start: Int, limit: Int): Int {
    var i = start
    while (i < limit) {
        when {
            text[i].isWhitespace() -> i++
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            else -> return i
        }
    }
    return i
}

fun findAttributeEnd(text: String, start: Int, limit: Int): Int {
    var depth = 0
    var i = start + 1
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, limit) ?: (i + 1)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '[' -> {
                depth++
                i++
            }

            text[i] == ']' -> {
                depth--
                if (depth == 0) return i
                i++
            }

            else -> i++
        }
    }
    return -1
}

fun matchingParen(text: String, open: Int, limit: Int): Int? {
    var depth = 0
    var i = open
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, limit) ?: (i + 1)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '(' -> {
                depth++
                i++
            }

            text[i] == ')' -> {
                depth--
                if (depth == 0) return i
                i++
            }

            else -> i++
        }
    }
    return null
}

fun splitTopLevel(arguments: String): List<String> {
    val parts = ArrayList<String>()
    var depth = 0
    var start = 0
    var i = 0
    while (i < arguments.length) {
        when {
            arguments.startsWith("//", i) -> i = skipLineComment(arguments, i, arguments.length)
            arguments.startsWith("/*", i) -> i = skipBlockComment(arguments, i, arguments.length)
            arguments[i] == 'r' || arguments[i] == 'b' || arguments[i] == 'c' ->
                i = rawStringEnd(arguments, i, arguments.length) ?: (i + 1)

            arguments[i] == '"' -> i = skipDoubleQuoted(arguments, i, arguments.length)
            arguments[i] == '\'' -> i = skipCharOrLifetime(arguments, i, arguments.length).coerceAtLeast(i + 1)
            arguments[i] == '(' || arguments[i] == '[' || arguments[i] == '{' || arguments[i] == '<' -> {
                depth++
                i++
            }

            arguments[i] == ')' || arguments[i] == ']' || arguments[i] == '}' || arguments[i] == '>' -> {
                if (depth > 0) depth--
                i++
            }

            arguments[i] == ',' && depth == 0 -> {
                parts += arguments.substring(start, i)
                i++
                start = i
            }

            else -> i++
        }
    }
    parts += arguments.substring(start)
    return parts
}

fun stringLiteral(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty() || value[0] != '"') return null
    val builder = StringBuilder()
    var i = 1
    while (i < value.length) {
        when (val char = value[i]) {
            '\\' -> {
                if (i + 1 >= value.length) return null
                builder.append(value[i + 1])
                i += 2
            }

            '"' -> return builder.toString()

            else -> {
                builder.append(char)
                i++
            }
        }
    }
    return null
}

fun findBodyStart(text: String, start: Int, limit: Int): Int {
    var i = start
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, limit) ?: (i + 1)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '{' || text[i] == ';' -> return i
            else -> i++
        }
    }
    return -1
}

fun skipAngles(text: String, open: Int, limit: Int): Int? {
    var depth = 0
    var i = open
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, limit) ?: (i + 1)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '<' -> {
                depth++
                i++
            }

            text[i] == '>' -> {
                depth--
                i++
                if (depth == 0) return i
            }

            else -> i++
        }
    }
    return null
}

internal data class RawStringSpan(
    val contentStart: Int,
    val contentEnd: Int,
    val tokenEnd: Int,
)

private data class RawStringHeader(val contentStart: Int, val closing: String)

private fun rawStringHeader(text: String, start: Int, limit: Int): RawStringHeader? {
    if (start < 0 || start >= limit) return null
    var i = start
    if (text[i] == 'b' || text[i] == 'c') i++
    if (i >= limit || text[i] != 'r') return null
    i++
    val hashStart = i
    while (i < limit && text[i] == '#') i++
    if (i >= limit || text[i] != '"') return null
    val hashes = i - hashStart
    return RawStringHeader(i + 1, "\"" + "#".repeat(hashes))
}

/** 识别已闭合的 `r"..."`、`r#"..."#`、`br#"..."#`、`cr#"..."#`，返回内容与 token 区间。 */
internal fun rawStringSpan(text: String, start: Int, limit: Int): RawStringSpan? {
    val header = rawStringHeader(text, start, limit) ?: return null
    val close = text.indexOf(header.closing, header.contentStart)
    if (close < 0) return null
    val tokenEnd = close + header.closing.length
    if (tokenEnd > limit) return null
    return RawStringSpan(header.contentStart, close, tokenEnd)
}

/** 识别 `r"..."`、`r#"..."#`、`br#"..."#`、`cr#"..."#`，返回 token 结束位置。 */
fun rawStringEnd(text: String, start: Int, limit: Int): Int? {
    val header = rawStringHeader(text, start, limit) ?: return null
    val close = text.indexOf(header.closing, header.contentStart)
    if (close < 0) return limit
    return (close + header.closing.length).coerceAtMost(limit)
}

/** 返回闭合引号之后的下标；允许跨行，避免错位。 */
fun skipDoubleQuoted(text: String, quote: Int, limit: Int): Int {
    var i = quote + 1
    while (i < limit) {
        when (text[i]) {
            '\\' -> i += 2
            '"' -> return i + 1
            else -> i++
        }
    }
    return limit
}

/** 返回闭合引号之后的下标；遇到换行视为未闭合（普通字符串不能跨行）。 */
fun skipSingleLineString(text: String, quote: Int, limit: Int): Int {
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

fun skipComment(text: String, start: Int, limit: Int): Int {
    if (start + 1 >= limit) return start + 1
    return when (text[start + 1]) {
        '/' -> skipLineComment(text, start, limit)
        '*' -> skipBlockComment(text, start, limit)
        else -> start + 1
    }
}

fun skipCharOrLifetime(text: String, start: Int, limit: Int): Int {
    if (start + 1 < limit && text[start + 1] == '\\') {
        var i = start + 2
        if (i < limit && text[i] != '\n') i++
        while (i < limit) {
            when (text[i]) {
                '\'' -> return i + 1
                '\n' -> return i
                else -> i++
            }
        }
        return limit
    }
    if (start + 2 < limit && text[start + 2] == '\'') return start + 3
    return start + 1
}

/**
 * 将注释、字符串、原始字符串与字符字面量替换为空格（保留换行与长度）。
 *
 * 仅用于结构扫描与正则匹配，偏移仍可直接映射回原文。
 */
fun maskCommentsAndStrings(text: String): String {
    val chars = text.toCharArray()
    fun blank(from: Int, toExclusive: Int) {
        val end = toExclusive.coerceAtMost(chars.size)
        for (j in from until end) {
            if (chars[j] != '\n' && chars[j] != '\r') chars[j] = ' '
        }
    }
    var i = 0
    val limit = text.length
    while (i < limit) {
        when {
            text.startsWith("//", i) -> {
                val end = skipLineComment(text, i, limit)
                blank(i, end)
                i = end
            }

            text.startsWith("/*", i) -> {
                val end = skipBlockComment(text, i, limit)
                blank(i, end)
                i = end
            }

            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> {
                val end = rawStringEnd(text, i, limit)
                if (end != null) {
                    blank(i, end)
                    i = end
                } else {
                    i++
                }
            }

            text[i] == '"' -> {
                val end = skipDoubleQuoted(text, i, limit)
                blank(i, end)
                i = end
            }

            text[i] == '\'' -> {
                val end = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
                if (end > i + 1) blank(i, end)
                i = end
            }

            else -> i++
        }
    }
    return String(chars)
}

fun skipLineComment(text: String, start: Int, limit: Int): Int {
    val newline = text.indexOf('\n', start)
    return if (newline < 0 || newline >= limit) limit else newline + 1
}

fun skipBlockComment(text: String, start: Int, limit: Int): Int {
    var depth = 0
    var i = start
    while (i < limit) {
        when {
            text.startsWith("/*", i) -> {
                depth++
                i += 2
            }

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

fun shortTypeName(raw: String): String {
    var value = raw.trim()
    val generic = value.indexOf('<')
    if (generic >= 0) value = value.substring(0, generic).trim()
    value = value.substringAfterLast("::").trim()
    return value.trim('!', '&', '\'')
}

fun skipBracedBlock(text: String, open: Int, limit: Int): Int {
    var depth = 0
    var i = open
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, limit) ?: (i + 1)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '{' -> {
                depth++
                i++
            }

            text[i] == '}' -> {
                depth--
                i++
                if (depth == 0) return i
            }

            else -> i++
        }
    }
    return limit
}

/** 标识符后紧跟 `!` 且下一 token 是定界符时，返回定界符下标；用于跳过宏调用体。 */
fun macroTokenTreeStart(text: String, from: Int, limit: Int): Int {
    val bang = skipTriviaForward(text, from, limit)
    if (bang >= limit || text[bang] != '!') return -1
    if (bang + 1 < limit && text[bang + 1] == '=') return -1
    val open = skipTriviaForward(text, bang + 1, limit)
    if (open >= limit) return -1
    return if (text[open] == '(' || text[open] == '[' || text[open] == '{') open else -1
}

fun skipDelimited(text: String, open: Int, limit: Int): Int {
    val openChar = text[open]
    val closeChar = when (openChar) {
        '(' -> ')'
        '[' -> ']'
        else -> '}'
    }
    var depth = 0
    var i = open
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, limit) ?: (i + 1)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == openChar -> {
                depth++
                i++
            }

            text[i] == closeChar -> {
                depth--
                i++
                if (depth == 0) return i
            }

            else -> i++
        }
    }
    return limit
}

/** 方法签名结束后的方法体起点；跳过括号/方括号/尖括号内的 `;`，避免误判数组返回类型。 */
fun findMethodBodyStart(text: String, start: Int, limit: Int): Int {
    var i = start
    var parenDepth = 0
    var bracketDepth = 0
    var angleDepth = 0
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, limit) ?: (i + 1)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '(' -> {
                parenDepth++
                i++
            }

            text[i] == ')' -> {
                if (parenDepth > 0) parenDepth--
                i++
            }

            text[i] == '[' -> {
                bracketDepth++
                i++
            }

            text[i] == ']' -> {
                if (bracketDepth > 0) bracketDepth--
                i++
            }

            text[i] == '<' -> {
                angleDepth++
                i++
            }

            text[i] == '>' -> {
                if (angleDepth > 0) angleDepth--
                i++
            }

            (text[i] == '{' || text[i] == ';') &&
                parenDepth == 0 && bracketDepth == 0 && angleDepth == 0 -> return i

            else -> i++
        }
    }
    return -1
}

fun typeTextUntil(text: String, start: Int, end: Int): String {
    var i = start
    while (i < end) {
        when {
            text.startsWith("//", i) || text.startsWith("/*", i) -> return text.substring(start, i).trim()
            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, end) ?: (i + 1)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, end)
            else -> i++
        }
    }
    return text.substring(start, end).trim()
}

fun findTopLevelWord(text: String, word: String): Int {
    var i = 0
    var angleDepth = 0
    var parenDepth = 0
    var bracketDepth = 0
    while (i < text.length) {
        if (text[i] == 'r' || text[i] == 'b' || text[i] == 'c') {
            val rawEnd = rawStringEnd(text, i, text.length)
            if (rawEnd != null) {
                i = rawEnd
                continue
            }
        }
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, text.length)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, text.length)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, text.length)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, text.length).coerceAtLeast(i + 1)
            text[i] == '<' -> {
                angleDepth++
                i++
            }

            text[i] == '>' -> {
                if (angleDepth > 0) angleDepth--
                i++
            }

            text[i] == '(' -> {
                parenDepth++
                i++
            }

            text[i] == ')' -> {
                if (parenDepth > 0) parenDepth--
                i++
            }

            text[i] == '[' -> {
                bracketDepth++
                i++
            }

            text[i] == ']' -> {
                if (bracketDepth > 0) bracketDepth--
                i++
            }

            isIdentifierStart(text[i]) -> {
                val end = identifierEnd(text, i, text.length)
                if (angleDepth == 0 && parenDepth == 0 && bracketDepth == 0 &&
                    text.substring(i, end) == word
                ) {
                    return i
                }
                i = end
            }

            else -> i++
        }
    }
    return -1
}
