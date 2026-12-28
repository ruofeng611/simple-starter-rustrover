package com.simplestarter.rustrover.core.base.facet

/**
 * 从单个 Cargo.toml 文本中提取 simple-starter 系依赖名。
 *
 * 只扫描依赖/补丁相关表：支持普通键、重命名依赖的 `package = "..."`、
 * `[dependencies.alias]` 形式的子表，以及 workspace / target / patch 下的同类写法。
 */
internal object SimpleStarterDependencyNames {

    private val SIMPLE_STARTER_NAME = Regex("""^simple-starter(?:-[A-Za-z0-9_]+)*$""")

    private sealed interface Section {
        data object None : Section
        data object Dependencies : Section
        data class DependencyTable(val alias: String) : Section
    }

    fun parse(text: String): List<String> {
        val names = LinkedHashSet<String>()
        var section: Section = Section.None
        val source = text.removePrefix("\uFEFF")
        for (line in source.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (trimmed.startsWith("[[")) {
                section = Section.None
                continue
            }
            if (trimmed.startsWith("[")) {
                val header = parseTableHeader(trimmed) ?: ""
                section = classify(header)
                if (section is Section.DependencyTable) addIfDependency(section.alias, names)
                continue
            }
            when (val current = section) {
                Section.None -> Unit
                Section.Dependencies -> {
                    val assignment = parseAssignment(line) ?: continue
                    val keyPath = assignment.first
                    val value = assignment.second
                    addIfDependency(keyPath.first(), names)
                    if (keyPath.size > 1) {
                        if (keyPath.last() == "package") {
                            parseTomlString(value)?.let { addIfDependency(it, names) }
                        }
                    } else if (value.startsWith("{")) {
                        packageInInlineTable(value)?.let { addIfDependency(it, names) }
                    }
                }

                is Section.DependencyTable -> {
                    packageValue(line)?.let { addIfDependency(it, names) }
                }
            }
        }
        return names.sorted()
    }

    private fun parseTableHeader(trimmed: String): String? {
        var quote: Char? = null
        var i = 1
        while (i < trimmed.length) {
            val ch = trimmed[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\' && i + 1 < trimmed.length) {
                    i += 2
                    continue
                }
                if (ch == quote) quote = null
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> quote = ch
                ']' -> return trimmed.substring(1, i)
                '#' -> return null
            }
            i++
        }
        return null
    }

    private fun parseAssignment(line: String): Pair<List<String>, String>? {
        val equals = findUnquotedEquals(line) ?: return null
        val keyParts = splitTomlPath(line.substring(0, equals).trim())
        if (keyParts.isEmpty() || keyParts.any { it.isEmpty() }) return null
        return keyParts to line.substring(equals + 1).trimStart()
    }

    private fun findUnquotedEquals(line: String): Int? {
        var quote: Char? = null
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\' && i + 1 < line.length) {
                    i += 2
                    continue
                }
                if (ch == quote) quote = null
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> quote = ch
                '=' -> return i
                '#' -> return null
            }
            i++
        }
        return null
    }

    private fun packageInInlineTable(value: String): String? {
        var i = 1
        var quote: Char? = null
        var nestedDepth = 0
        var fieldStart = 1
        while (i < value.length) {
            val ch = value[i]
            if (quote != null) {
                if (quote == '"' && ch == '\\' && i + 1 < value.length) {
                    i += 2
                    continue
                }
                if (ch == quote) quote = null
                i++
                continue
            }
            when (ch) {
                '"', '\'' -> quote = ch
                '{', '[' -> nestedDepth++
                ']' -> if (nestedDepth > 0) nestedDepth--
                '}' -> {
                    if (nestedDepth == 0) {
                        return packageValue(value.substring(fieldStart, i))
                    }
                    nestedDepth--
                }
                '#' -> return null
                ',' -> if (nestedDepth == 0) {
                    packageValue(value.substring(fieldStart, i))?.let { return it }
                    fieldStart = i + 1
                }
            }
            i++
        }
        return null
    }

    private fun packageValue(field: String): String? {
        val assignment = parseAssignment(field) ?: return null
        val keyPath = assignment.first
        if (keyPath.size != 1 || keyPath[0] != "package") return null
        return parseTomlString(assignment.second)
    }

    private fun parseTomlString(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val quote = value[0]
        if (quote != '"' && quote != '\'') return null
        val builder = StringBuilder()
        var i = 1
        while (i < value.length) {
            val ch = value[i]
            if (quote == '"' && ch == '\\' && i + 1 < value.length) {
                builder.append(value[i + 1])
                i += 2
                continue
            }
            if (ch == quote) return builder.toString()
            builder.append(ch)
            i++
        }
        return null
    }

    private fun classify(header: String): Section {
        val parts = splitTomlPath(header)
        if (parts.isEmpty()) return Section.None
        val markers = setOf("dependencies", "dev-dependencies", "build-dependencies")
        val markerIndex = parts.indexOfFirst { it in markers }
        if (markerIndex >= 0) {
            val validScope = when (markerIndex) {
                0 -> true
                1 -> parts[0] == "workspace"
                else -> parts[0] == "target"
            }
            if (!validScope) return Section.None
            val after = parts.drop(markerIndex + 1)
            return when (after.size) {
                0 -> Section.Dependencies
                1 -> Section.DependencyTable(after[0])
                else -> Section.None
            }
        }
        val patchIndex = parts.indexOf("patch")
        if (patchIndex == 0) {
            val after = parts.drop(1)
            return when (after.size) {
                1 -> Section.Dependencies
                2 -> Section.DependencyTable(after[1])
                else -> Section.None
            }
        }
        return Section.None
    }

    private fun splitTomlPath(raw: String): List<String> {
        val parts = ArrayList<String>()
        var i = 0
        while (i < raw.length) {
            while (i < raw.length && raw[i].isWhitespace()) i++
            if (i >= raw.length) break
            val quote = raw[i]
            if (quote == '"' || quote == '\'') {
                i++
                val sb = StringBuilder()
                while (i < raw.length && raw[i] != quote) {
                    if (quote == '"' && raw[i] == '\\' && i + 1 < raw.length) {
                        sb.append(raw[i + 1])
                        i += 2
                    } else {
                        sb.append(raw[i])
                        i++
                    }
                }
                if (i < raw.length) i++
                parts += sb.toString()
            } else {
                val start = i
                while (i < raw.length && raw[i] != '.') i++
                parts += raw.substring(start, i).trim()
            }
            while (i < raw.length && raw[i].isWhitespace()) i++
            if (i < raw.length) i++
        }
        return parts
    }

    private fun addIfDependency(candidate: String, names: MutableSet<String>) {
        val value = candidate.trim()
        if (SIMPLE_STARTER_NAME.matches(value)) names += value
    }
}
