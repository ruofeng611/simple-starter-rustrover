package com.simplestarter.rustrover.core.config.rust

import com.simplestarter.rustrover.core.config.text.normalizeLineSeparators

/** 字段类型的可解析形状；只关心能否继续向下定位，原始类型文本另行保留。 */
sealed interface RustTypeShape {
    data class Named(val name: String) : RustTypeShape

    data class Optional(val inner: RustTypeShape?) : RustTypeShape

    data class Sequence(val inner: RustTypeShape?) : RustTypeShape

    data class MapValue(val value: RustTypeShape?) : RustTypeShape

    data object Unknown : RustTypeShape
}

data class RustField(
    val name: String,
    val nameOffset: Int,
    val type: String,
    val shape: RustTypeShape,
)

data class RustStruct(
    val name: String,
    val nameOffset: Int,
    val fields: List<RustField>,
    val configurationPrefix: String?,
)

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
            when {
                text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
                text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
                isRawStringStart(text, i, limit) -> i = rawStringEnd(text, i, limit) ?: limit
                text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
                text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
                text.startsWith("#[", i) -> {
                    val close = findAttributeEnd(text, i, limit)
                    if (close < 0) {
                        i += 2
                    } else {
                        parseConfigurationPrefix(text.substring(i + 2, close))?.let { pendingPrefix = it }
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
                isRawStringStart(text, i, limit) -> i = rawStringEnd(text, i, limit) ?: limit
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
        val typeText = text.substring(typeStart, end).trim()
        if (typeText.isEmpty()) return null
        return RustField(name, nameOffset, typeText, TypeShapeParser.parse(typeText))
    }

    private fun parseConfigurationPrefix(content: String): String? {
        val match = CONFIGURATION_ATTRIBUTE.find(content) ?: return null
        val open = match.range.last
        val close = matchingParen(content, open, content.length) ?: return null
        var positional: String? = null
        for (argument in splitTopLevel(content.substring(open + 1, close))) {
            val trimmed = argument.trim()
            if (trimmed.isEmpty()) continue
            val equals = trimmed.indexOf('=')
            if (equals >= 0) {
                if (trimmed.substring(0, equals).trim() == "prefix") {
                    stringLiteral(trimmed.substring(equals + 1))?.let { return it }
                }
            } else if (positional == null) {
                positional = stringLiteral(trimmed)
            }
        }
        return positional
    }

    private val CONFIGURATION_ATTRIBUTE =
        Regex("""^\s*(?:::\s*)?(?:[A-Za-z_][A-Za-z0-9_]*\s*::\s*)*configuration\s*\(""")

    private val CLEARING_KEYWORDS = setOf(
        "fn", "enum", "trait", "impl", "mod", "use", "const", "static", "type", "macro_rules",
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

/** 反向定位结果：字段为 null 表示落在结构体声明本身。 */
data class ConfigStructTarget(val struct: RustStruct, val rustField: RustField?) {
    val display: String
        get() = rustField?.let { "${struct.name}.${it.name}" } ?: struct.name
}

/**
 * 把 TOML 点分路径解析到 `#[configuration]` 结构体或字段。
 *
 * 前缀取最长匹配；`HashMap` 的动态键不参与字段匹配，而是继续用值类型向下解析，
 * 这样 `cron.jobs.<任务名>.every` 能落到 `JobConfig.every`，而
 * `cron.jobs.<任务名>` 落到 `CronConfig.jobs`。
 */
object ConfigStructResolver {

    fun resolve(
        path: String,
        configs: List<RustStruct>,
        structsByName: Map<String, RustStruct>,
    ): List<ConfigStructTarget> {
        val matched = configs.filter { config ->
            val prefix = config.configurationPrefix ?: return@filter false
            prefix.isNotEmpty() && (path == prefix || path.startsWith("$prefix."))
        }
        if (matched.isEmpty()) return emptyList()

        val longest = matched.maxOf { it.configurationPrefix!!.length }
        return matched
            .filter { it.configurationPrefix!!.length == longest }
            .flatMap { resolveWithin(path, it, structsByName) }
    }

    private fun resolveWithin(
        path: String,
        config: RustStruct,
        structsByName: Map<String, RustStruct>,
    ): List<ConfigStructTarget> {
        val prefix = config.configurationPrefix ?: return emptyList()
        val rest = path.removePrefix(prefix).removePrefix(".")
        if (rest.isEmpty()) return listOf(ConfigStructTarget(config, null))
        return resolveFromStruct(
            config,
            rest.split('.'),
            0,
            structsByName,
            last = null,
            visited = HashSet(),
        )
    }

    private fun resolveFromStruct(
        struct: RustStruct,
        segments: List<String>,
        index: Int,
        structsByName: Map<String, RustStruct>,
        last: ConfigStructTarget?,
        visited: MutableSet<String>,
    ): List<ConfigStructTarget> {
        if (index >= segments.size) return fallback(last)
        if (!visited.add(struct.name)) return fallback(last)

        val field = struct.fields.firstOrNull { it.name == segments[index] } ?: return fallback(last)
        val target = ConfigStructTarget(struct, field)
        if (index == segments.lastIndex) return listOf(target)
        return resolveFromShape(field.shape, segments, index + 1, structsByName, target, visited)
    }

    private fun resolveFromShape(
        shape: RustTypeShape,
        segments: List<String>,
        index: Int,
        structsByName: Map<String, RustStruct>,
        last: ConfigStructTarget?,
        visited: MutableSet<String>,
    ): List<ConfigStructTarget> = when (shape) {
        is RustTypeShape.Optional ->
            shape.inner?.let { resolveFromShape(it, segments, index, structsByName, last, visited) }
                ?: fallback(last)

        is RustTypeShape.Sequence ->
            shape.inner?.let { resolveFromShape(it, segments, index, structsByName, last, visited) }
                ?: fallback(last)

        is RustTypeShape.Named ->
            structsByName[shape.name]?.let {
                resolveFromStruct(it, segments, index, structsByName, last, visited)
            } ?: fallback(last)

        is RustTypeShape.MapValue -> when {
            // 当前段是 map 的键；键就是最后一段时停在 map 字段本身
            index >= segments.size -> fallback(last)
            index == segments.lastIndex -> fallback(last)
            else -> shape.value?.let {
                resolveFromShape(it, segments, index + 1, structsByName, last, visited)
            } ?: fallback(last)
        }

        RustTypeShape.Unknown -> fallback(last)
    }

    private fun fallback(last: ConfigStructTarget?): List<ConfigStructTarget> =
        if (last == null) emptyList() else listOf(last)
}

internal fun isIdentifierStart(char: Char): Boolean = char == '_' || char.isLetter()

private fun isIdentifierPart(char: Char): Boolean = char == '_' || char.isLetterOrDigit()

internal fun identifierEnd(text: String, start: Int, limit: Int): Int {
    var i = start
    while (i < limit && isIdentifierPart(text[i])) i++
    return i
}

internal fun matchesWord(text: String, start: Int, limit: Int, word: String): Boolean {
    if (!text.startsWith(word, start)) return false
    val end = start + word.length
    return end >= limit || !isIdentifierPart(text[end])
}

/** 跳过空白与注释，返回下一个有效字符下标。 */
internal fun skipTriviaForward(text: String, start: Int, limit: Int): Int {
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

internal fun findAttributeEnd(text: String, start: Int, limit: Int): Int {
    var depth = 0
    var i = start + 1
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '[' -> { depth++; i++ }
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

internal fun matchingParen(text: String, open: Int, limit: Int): Int? {
    var depth = 0
    var i = open
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '(' -> { depth++; i++ }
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

internal fun splitTopLevel(arguments: String): List<String> {
    val parts = ArrayList<String>()
    var depth = 0
    var start = 0
    var i = 0
    while (i < arguments.length) {
        when {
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

internal fun stringLiteral(raw: String): String? {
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

internal fun findBodyStart(text: String, start: Int, limit: Int): Int {
    var i = start
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '{' || text[i] == ';' -> return i
            else -> i++
        }
    }
    return -1
}

internal fun skipAngles(text: String, open: Int, limit: Int): Int? {
    var depth = 0
    var i = open
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, limit)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, limit).coerceAtLeast(i + 1)
            text[i] == '<' -> { depth++; i++ }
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

internal fun isRawStringStart(text: String, start: Int, limit: Int): Boolean =
    rawStringEnd(text, start, limit) != null

/** 识别 `r"..."`、`r#"..."#`、`br#"..."#`、`cr#"..."#`，返回 token 结束位置。 */
internal fun rawStringEnd(text: String, start: Int, limit: Int): Int? {
    var i = start
    if (text[i] == 'b' || text[i] == 'c') i++
    if (i >= limit || text[i] != 'r') return null
    i++
    var hashes = 0
    while (i < limit && text[i] == '#') {
        hashes++
        i++
    }
    if (i >= limit || text[i] != '"') return null
    val closing = "\"" + "#".repeat(hashes)
    val close = text.indexOf(closing, i + 1)
    return if (close < 0) limit else close + closing.length
}

/** 返回闭合引号之后的下标；允许跨行，避免错位。 */
internal fun skipDoubleQuoted(text: String, quote: Int, limit: Int): Int {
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

internal fun skipCharOrLifetime(text: String, start: Int, limit: Int): Int {
    if (start + 1 < limit && text[start + 1] == '\\') {
        var i = start + 2
        while (i < limit) {
            if (text[i] == '\'') return i + 1
            i++
        }
        return limit
    }
    if (start + 2 < limit && text[start + 2] == '\'') return start + 3
    return start + 1
}

internal fun skipLineComment(text: String, start: Int, limit: Int): Int {
    val newline = text.indexOf('\n', start)
    return if (newline < 0 || newline >= limit) limit else newline + 1
}

internal fun skipBlockComment(text: String, start: Int, limit: Int): Int {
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
