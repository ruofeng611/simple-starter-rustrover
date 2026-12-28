package com.simplestarter.rustrover.core.base.parse

import com.simplestarter.rustrover.core.base.macro.ConfigApiRegistry
import com.simplestarter.rustrover.core.base.macro.ConfigApiRule
import com.simplestarter.rustrover.core.base.model.ConfigStructBinding

object RustConfigBindings {

    fun parse(rawText: String): List<ConfigStructBinding> {
        if (ConfigApiRegistry.structBindingRules.isEmpty()) return emptyList()
        val text = normalizeLineSeparators(rawText)
        val masked = maskCommentsAndStrings(text)

        val bindings = LinkedHashSet<ConfigStructBinding>()
        for (match in TURBOFISH.findAll(masked)) {
            val functionName = match.groupValues[1]
            val rule = structBindingRule(functionName) ?: continue
            val structName = simpleName(match.groupValues[2])
            val args = argumentText(text, masked, match.range.last + 1) ?: continue
            val prefix = pathArgument(masked, match.range.first, rule, args) ?: continue
            bindings += ConfigStructBinding(structName, prefix)
        }
        // 函数形式从 let 绑定上的类型标注取结构体名，例如
        // `let app_config: AppConfig = match get_config_to_struct(config, "app") { ... }`
        for (match in ANNOTATED.findAll(masked)) {
            val structName = simpleName(match.groupValues[1])
            val searchFrom = match.range.last + 1
            val statementEnd = statementEnd(masked, searchFrom)
            val callStart = findAnnotatedCall(masked, searchFrom, statementEnd) ?: continue
            val callNameEnd = identifierEnd(masked, callStart, statementEnd)
            val functionName = masked.substring(callStart, callNameEnd)
            val rule = structBindingRule(functionName) ?: continue
            val args = argumentText(text, masked, callNameEnd) ?: continue
            val prefix = pathArgument(masked, callStart, rule, args) ?: continue
            bindings += ConfigStructBinding(structName, prefix)
        }
        return bindings.toList()
    }

    private fun structBindingRule(functionName: String): ConfigApiRule? =
        ConfigApiRegistry.rule(functionName)?.takeIf { it.bindsConfigStruct }

    private fun simpleName(path: String): String = path.substringAfterLast(':')

    private fun pathArgument(masked: String, callStart: Int, rule: ConfigApiRule, args: String): String? {
        val isMethod = isMethodCall(masked, callStart)
        val values = splitTopLevel(args)
        // 单参数简写（如 turbofish 只传路径）按仅有的实参解析
        val raw = values.getOrNull(rule.pathArgumentIndex(isMethod))
            ?: values.singleOrNull()
            ?: return null
        val valueStart = skipTriviaForward(raw, 0, raw.length)
        if (valueStart >= raw.length) return null
        return stringLiteral(raw.substring(valueStart))
    }

    private fun isMethodCall(masked: String, callStart: Int): Boolean {
        var i = callStart - 1
        while (i >= 0 && masked[i].isWhitespace()) i--
        return i >= 0 && masked[i] == '.'
    }

    /** 找到调用名/ turbofish 后的实参括号，按括号深度截取原始实参文本。 */
    private fun argumentText(text: String, masked: String, afterCall: Int): String? {
        val open = callOpenParen(masked, afterCall) ?: return null
        var depth = 0
        var i = open
        while (i < masked.length) {
            when (masked[i]) {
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

    private fun callOpenParen(masked: String, afterCall: Int): Int? {
        var i = afterCall
        while (i < masked.length && masked[i].isWhitespace()) i++
        return if (i < masked.length && masked[i] == '(') i else null
    }

    private fun statementEnd(masked: String, from: Int): Int {
        var parenDepth = 0
        var bracketDepth = 0
        var braceDepth = 0
        var i = from
        while (i < masked.length) {
            when (masked[i]) {
                '(' -> parenDepth++
                ')' -> if (parenDepth > 0) parenDepth--
                '[' -> bracketDepth++
                ']' -> if (bracketDepth > 0) bracketDepth--
                '{' -> braceDepth++
                '}' -> if (braceDepth > 0) braceDepth--
                ';' -> if (parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) return i
            }
            i++
        }
        return masked.length
    }

    private fun findAnnotatedCall(masked: String, start: Int, end: Int): Int? {
        var i = start
        while (i < end) {
            if (masked[i] == '{') {
                i = skipDelimited(masked, i, end)
                continue
            }
            if (!isIdentifierStart(masked[i])) {
                i++
                continue
            }
            val wordEnd = identifierEnd(masked, i, end)
            val word = masked.substring(i, wordEnd)
            var after = wordEnd
            while (after < end && masked[after].isWhitespace()) after++
            if (word in API_NAMES_SET && after < end && masked[after] == '(') return i
            val macroOpen = macroTokenTreeStart(masked, wordEnd, end)
            if (macroOpen >= 0) {
                i = skipDelimited(masked, macroOpen, end)
                continue
            }
            if (after < end && (masked[after] == '(' || masked[after] == '{')) {
                i = skipDelimited(masked, after, end)
                continue
            }
            i = wordEnd
        }
        return null
    }

    private val API_NAMES_SET: Set<String> =
        ConfigApiRegistry.structBindingRules.map { it.functionName }.toSet()

    private val API_NAMES =
        ConfigApiRegistry.structBindingRules
            .sortedByDescending { it.functionName.length }
            .joinToString("|") { Regex.escape(it.functionName) }

    private val TURBOFISH =
        Regex("""(?<![A-Za-z0-9_])($API_NAMES)(?![A-Za-z0-9_])\s*::\s*<\s*([A-Za-z_][A-Za-z0-9_:]*)\s*>""")

    private val ANNOTATED =
        Regex("""\blet\s+(?:mut\s+)?[A-Za-z_][A-Za-z0-9_]*\s*:\s*([A-Za-z_][A-Za-z0-9_:]*)\s*=""")
}
