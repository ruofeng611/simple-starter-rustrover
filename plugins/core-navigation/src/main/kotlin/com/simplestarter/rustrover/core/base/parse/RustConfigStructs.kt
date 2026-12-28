package com.simplestarter.rustrover.core.base.parse

import com.simplestarter.rustrover.core.base.macro.ConfigPathAttributeRegistry
import com.simplestarter.rustrover.core.base.macro.MacroRegistry
import com.simplestarter.rustrover.core.base.macro.MacroRole
import com.simplestarter.rustrover.core.base.macro.parseMacroAttribute
import com.simplestarter.rustrover.core.base.model.RustField
import com.simplestarter.rustrover.core.base.model.RustStruct
import com.simplestarter.rustrover.core.base.model.RustTypeShape

/**
 * 从 Rust 源码文本中提取 struct 声明。
 *
 * RustRover 未公开 Rust PSI，这里只识别反向跳转需要的形态：
 * `#[configuration(...)]` 前缀、结构体名与字段名偏移、字段类型形状。
 * 未标注 `#[configuration]` 的普通 struct 也会返回，用于解析
 * `Option<HashMap<String, JobConfig>>` 这类嵌套字段类型。
 */
object RustConfigStructs {

    fun parse(rawText: String): List<RustStruct> {
        val text = normalizeLineSeparators(rawText)
        val structs = ArrayList<RustStruct>()
        var pendingPrefix: String? = null
        var i = 0
        val limit = text.length
        while (i < limit) {
            if (text[i] == 'r' || text[i] == 'b' || text[i] == 'c') {
                val rawEnd = rawStringEnd(text, i, limit)
                if (rawEnd != null) {
                    i = rawEnd
                    continue
                }
            }
            when {
                text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
                text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
                text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
                text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
                text.startsWith("#[", i) -> {
                    val close = findAttributeEnd(text, i, limit)
                    if (close < 0) {
                        i += 2
                    } else {
                        val attribute = parseMacroAttribute(text, i, close)
                        if (MacroRegistry.hasRole(attribute.name, MacroRole.CONFIGURATION)) {
                            ConfigPathAttributeRegistry.pathIn(attribute)?.let { pendingPrefix = it }
                        }
                        i = close + 1
                    }
                }
                isIdentifierStart(text[i]) -> {
                    val end = identifierEnd(text, i, limit)
                    val word = text.substring(i, end)
                    if (word == "struct") {
                        val parsed = parseStruct(text, end, pendingPrefix)
                        pendingPrefix = null
                        if (parsed != null) {
                            structs += parsed.struct
                            i = parsed.end
                        } else {
                            i = end
                        }
                    } else {
                        if (word in CLEARING_KEYWORDS) pendingPrefix = null
                        i = end
                    }
                }
                else -> i++
            }
        }
        return structs
    }

    private data class ParsedStruct(val struct: RustStruct, val end: Int)

    private fun parseStruct(text: String, from: Int, prefix: String?): ParsedStruct? {
        val limit = text.length
        var i = skipTriviaForward(text, from, limit)
        if (i >= limit || !isIdentifierStart(text[i])) return null
        val nameOffset = i
        val nameEnd = identifierEnd(text, i, limit)
        val name = text.substring(nameOffset, nameEnd)

        i = skipTriviaForward(text, nameEnd, limit)
        if (i < limit && text[i] == '<') {
            i = skipAngles(text, i, limit) ?: return null
            i = skipTriviaForward(text, i, limit)
        }
        if (i < limit && matchesWord(text, i, limit, "where")) {
            i = findBodyStart(text, i + "where".length, limit)
            if (i < 0) return null
        }
        if (i >= limit) return null

        return when (text[i]) {
            '{' -> {
                val parsed = parseFields(text, i, limit) ?: return null
                ParsedStruct(RustStruct(name, nameOffset, parsed.first, prefix), parsed.second)
            }

            ';' -> ParsedStruct(RustStruct(name, nameOffset, emptyList(), prefix), i + 1)

            '(' -> {
                val close = matchingParen(text, i, limit) ?: return null
                var end = skipTriviaForward(text, close + 1, limit)
                if (end < limit && text[end] == ';') end++
                ParsedStruct(RustStruct(name, nameOffset, emptyList(), prefix), end)
            }

            else -> null
        }
    }

    /** 解析结构体花括号内的字段，返回字段与右花括号之后的位置。 */
    private fun parseFields(text: String, openBrace: Int, limit: Int): Pair<List<RustField>, Int>? {
        val fields = ArrayList<RustField>()
        var braceDepth = 1
        var parenDepth = 0
        var bracketDepth = 0
        var angleDepth = 0
        var segmentStart = openBrace + 1
        var i = openBrace + 1
        while (i < limit) {
            when {
                text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
                text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
                text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, limit) ?: (i + 1)
                text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
                text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
                text[i] == '(' -> { parenDepth++; i++ }
                text[i] == ')' -> { if (parenDepth > 0) parenDepth--; i++ }
                text[i] == '[' -> { bracketDepth++; i++ }
                text[i] == ']' -> { if (bracketDepth > 0) bracketDepth--; i++ }
                text[i] == '<' -> { angleDepth++; i++ }
                text[i] == '>' -> { if (angleDepth > 0) angleDepth--; i++ }
                text[i] == '{' -> { braceDepth++; i++ }
                text[i] == '}' -> {
                    if (braceDepth == 1 && parenDepth == 0 && bracketDepth == 0 && angleDepth == 0) {
                        parseField(text, segmentStart, i)?.let { fields += it }
                        return fields to i + 1
                    }
                    braceDepth--
                    i++
                }

                text[i] == ',' && braceDepth == 1 && parenDepth == 0 &&
                    bracketDepth == 0 && angleDepth == 0 -> {
                    parseField(text, segmentStart, i)?.let { fields += it }
                    i++
                    segmentStart = i
                }

                else -> i++
            }
        }
        return null
    }

    private fun parseField(text: String, start: Int, end: Int): RustField? {
        var i = skipTriviaForward(text, start, end)
        // 字段可能带文档注释外的属性，如 #[serde(default)]
        while (i < end && text[i] == '#' && i + 1 < end && text[i + 1] == '[') {
            val close = findAttributeEnd(text, i, end)
            if (close < 0) return null
            i = skipTriviaForward(text, close + 1, end)
        }
        if (i >= end) return null

        val wordEnd = identifierEnd(text, i, end)
        if (text.substring(i, wordEnd) == "pub") {
            i = skipTriviaForward(text, wordEnd, end)
            if (i < end && text[i] == '(') {
                val close = matchingParen(text, i, end) ?: return null
                i = skipTriviaForward(text, close + 1, end)
            }
        }

        // 原始标识符 r#name 的偏移指向 name 本身
        if (i + 1 < end && text[i] == 'r' && text[i + 1] == '#') i += 2
        if (i >= end || !isIdentifierStart(text[i])) return null
        val nameOffset = i
        val nameEnd = identifierEnd(text, i, end)
        val name = text.substring(nameOffset, nameEnd)

        i = skipTriviaForward(text, nameEnd, end)
        if (i >= end || text[i] != ':') return null
        val typeStart = skipTriviaForward(text, i + 1, end)
        val typeText = typeTextUntil(text, typeStart, end)
        if (typeText.isEmpty()) return null
        return RustField(name, nameOffset, typeText, TypeShapeParser.parse(typeText))
    }

    private val CLEARING_KEYWORDS = setOf(
        "fn", "enum", "trait", "impl", "mod", "use", "const", "static", "type", "macro_rules", "union",
    )
}

/**
 * 把 `Option<HashMap<String, JobConfig>>` 这类类型归一成可递归解析的形状。
 * 只处理配置结构体常见写法，其余一律视为 Unknown，定位时停在最近一层字段。
 */
private object TypeShapeParser {

    fun parse(type: String): RustTypeShape {
        val parser = Parser(type)
        val shape = parser.parseType() ?: return RustTypeShape.Unknown
        parser.skipTrivia()
        return if (parser.atEnd()) shape else RustTypeShape.Unknown
    }

    private class Parser(private val text: String) {
        private var i = 0

        fun atEnd(): Boolean = i >= text.length

        fun skipTrivia() {
            while (i < text.length && text[i].isWhitespace()) i++
        }

        fun parseType(): RustTypeShape? {
            skipTrivia()
            if (i >= text.length) return null
            val path = parsePath() ?: return null
            skipTrivia()
            val arguments = if (i < text.length && text[i] == '<') parseArguments() ?: return null else emptyList()
            val name = path.substringAfterLast("::").trim()
            return when {
                name == "Option" && arguments.size == 1 -> RustTypeShape.Optional(arguments[0])
                name in SEQUENCES && arguments.size == 1 -> RustTypeShape.Sequence(arguments[0])
                name in MAPS && arguments.size == 2 -> RustTypeShape.MapValue(arguments[1])
                name in TRANSPARENT && arguments.size == 1 -> arguments[0]
                name in PRIMITIVES && arguments.isEmpty() -> RustTypeShape.Unknown
                else -> RustTypeShape.Named(name)
            }
        }

        private fun parsePath(): String? {
            skipTrivia()
            if (i >= text.length || !isIdentifierStart(text[i])) return null
            val start = i
            while (i < text.length) {
                if (isIdentifierPart(text[i])) {
                    i++
                } else if (text[i] == ':' && i + 1 < text.length && text[i + 1] == ':') {
                    i += 2
                    skipTrivia()
                } else {
                    break
                }
            }
            return text.substring(start, i)
        }

        private fun parseArguments(): List<RustTypeShape>? {
            if (i >= text.length || text[i] != '<') return null
            i++
            val arguments = ArrayList<RustTypeShape>()
            while (true) {
                skipTrivia()
                if (i >= text.length) return null
                if (text[i] == '>') {
                    i++
                    return arguments
                }
                arguments += parseType() ?: return null
                skipTrivia()
                when {
                    i >= text.length -> return null
                    text[i] == ',' -> i++
                    text[i] == '>' -> {
                        i++
                        return arguments
                    }

                    else -> return null
                }
            }
        }
    }

    private val SEQUENCES = setOf("Vec", "VecDeque", "HashSet", "BTreeSet")
    private val MAPS = setOf("HashMap", "BTreeMap")
    private val TRANSPARENT = setOf("Box", "Arc", "Rc")
    private val PRIMITIVES = setOf(
        "String", "str", "bool", "char",
        "u8", "u16", "u32", "u64", "u128", "usize",
        "i8", "i16", "i32", "i64", "i128", "isize",
        "f32", "f64",
    )
}
