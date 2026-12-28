package com.simplestarter.rustrover.core.base.macro

import com.simplestarter.rustrover.core.base.parse.skipCharOrLifetime
import com.simplestarter.rustrover.core.base.parse.skipDoubleQuoted

/** 源码中解析出的 Rust 属性：末段名、括号内参数文本与偏移。 */
data class MacroAttribute(
    val name: String,
    val args: String,
    val start: Int,
    val end: Int,
    val argsStart: Int,
)

fun parseMacroAttribute(text: String, start: Int, close: Int): MacroAttribute {
    val content = text.substring(start + 2, close)
    val open = content.indexOf('(')
    val name = (if (open < 0) content else content.substring(0, open))
        .trim()
        .substringAfterLast("::")
        .trim()
    val args = if (open >= 0) {
        val closeParen = content.lastIndexOf(')')
        if (closeParen > open) content.substring(open + 1, closeParen) else ""
    } else {
        ""
    }
    val argsStart = if (open >= 0) start + 2 + open + 1 else -1
    return MacroAttribute(name, args, start, close + 1, argsStart)
}

fun splitTopLevelRanges(arguments: String): List<Pair<Int, Int>> {
    val parts = ArrayList<Pair<Int, Int>>()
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
                parts += start to i
                i++
                start = i
            }

            else -> i++
        }
    }
    parts += start to arguments.length
    return parts
}

fun attributeArguments(args: String): List<Pair<String?, String>> =
    splitTopLevelRanges(args).mapNotNull { (start, end) ->
        val raw = args.substring(start, end)
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            null
        } else {
            val equals = topLevelEquals(trimmed)
            if (equals < 0) {
                null to trimmed
            } else {
                trimmed.substring(0, equals).trim() to trimmed.substring(equals + 1).trim()
            }
        }
    }

fun topLevelEquals(raw: String): Int {
    var i = 0
    var angleDepth = 0
    var depth = 0
    while (i < raw.length) {
        when {
            raw[i] == '"' -> i = skipDoubleQuoted(raw, i, raw.length)
            raw[i] == '<' -> {
                angleDepth++
                i++
            }

            raw[i] == '>' -> {
                if (angleDepth > 0) angleDepth--
                i++
            }

            raw[i] == '(' || raw[i] == '[' || raw[i] == '{' -> {
                depth++
                i++
            }

            raw[i] == ')' || raw[i] == ']' || raw[i] == '}' -> {
                if (depth > 0) depth--
                i++
            }

            raw[i] == '=' && angleDepth == 0 && depth == 0 &&
                (i == 0 || raw[i - 1] != '=') && (i + 1 >= raw.length || raw[i + 1] != '=') -> return i

            else -> i++
        }
    }
    return -1
}
