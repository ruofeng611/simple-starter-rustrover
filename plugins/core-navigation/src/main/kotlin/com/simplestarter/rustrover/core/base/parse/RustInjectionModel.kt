package com.simplestarter.rustrover.core.base.parse

import com.simplestarter.rustrover.core.base.macro.BindingRegistry
import com.simplestarter.rustrover.core.base.macro.ImplicitBinding
import com.simplestarter.rustrover.core.base.macro.MacroAttribute
import com.simplestarter.rustrover.core.base.macro.MacroRegistry
import com.simplestarter.rustrover.core.base.macro.MacroRole
import com.simplestarter.rustrover.core.base.macro.ResolvedBinding
import com.simplestarter.rustrover.core.base.macro.attributeArguments
import com.simplestarter.rustrover.core.base.macro.parseMacroAttribute
import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.base.model.ConditionSpec
import com.simplestarter.rustrover.core.base.model.InjectionSite
import com.simplestarter.rustrover.core.base.model.InjectionSource
import com.simplestarter.rustrover.core.base.model.RegistrationKind
import com.simplestarter.rustrover.core.base.model.TraitImpl

/**
 * 从 Rust 源码中提取 simple-starter 注入相关的声明。
 *
 * 只识别宏生效的形态：带 `#[component]` 结构体的 `#[inject]` 字段、
 * `#[provider]` 函数的全部参数，以及 `#[component]` / `#[provider]` /
 * `#[configuration]` / `#[injectable]` 产生的注册信息。
 */
object RustInjectionModel {

    fun parse(rawText: String): InjectionSource {
        val text = normalizeLineSeparators(rawText)
        val registrations = ArrayList<ComponentRegistration>()
        val traitImpls = ArrayList<TraitImpl>()
        val sites = ArrayList<InjectionSite>()
        val attributes = ArrayList<MacroAttribute>()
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
                text.startsWith("#![", i) -> {
                    val close = findAttributeEnd(text, i, limit)
                    i = if (close < 0) i + 3 else close + 1
                }

                text.startsWith("#[", i) -> {
                    val close = findAttributeEnd(text, i, limit)
                    if (close < 0) {
                        i += 2
                    } else {
                        attributes += parseMacroAttribute(text, i, close)
                        i = close + 1
                    }
                }

                isIdentifierStart(text[i]) -> {
                    val end = identifierEnd(text, i, limit)
                    val word = text.substring(i, end)
                    val macroTree = macroTokenTreeStart(text, end, limit)
                    when {
                        word == "struct" -> {
                            val parsed = parseStructItem(text, end, attributes, limit)
                            val component = attributes.lastOrNull { MacroRegistry.hasRole(it.name, MacroRole.COMPONENT) }
                            val configuration =
                                attributes.lastOrNull { MacroRegistry.hasRole(it.name, MacroRole.CONFIGURATION) }
                            attributes.clear()
                            if (parsed != null) {
                                when {
                                    component != null -> registrations += ComponentRegistration(
                                        typeName = parsed.name,
                                        name = declaredName(component, parsed.name),
                                        primary = false,
                                        kind = RegistrationKind.COMPONENT,
                                        declarationOffset = parsed.nameOffset,
                                        condition = conditionOf(component),
                                    )

                                    configuration != null -> registrations += ComponentRegistration(
                                        typeName = parsed.name,
                                        name = namedArgument(configuration) ?: parsed.name,
                                        primary = false,
                                        kind = RegistrationKind.CONFIGURATION,
                                        declarationOffset = parsed.nameOffset,
                                        condition = conditionOf(configuration),
                                    )
                                }
                                sites += parsed.sites
                                i = parsed.end
                            } else {
                                i = end
                            }
                        }

                        word == "fn" -> {
                            val provider = attributes.lastOrNull { MacroRegistry.hasRole(it.name, MacroRole.PROVIDER) }
                            attributes.clear()
                            if (provider != null) {
                                val parsed = parseProviderItem(text, end, provider, limit)
                                if (parsed != null) {
                                    parsed.registration?.let { registrations += it }
                                    sites += parsed.sites
                                    i = parsed.end
                                } else {
                                    i = end
                                }
                            } else {
                                i = end
                            }
                        }

                        word == "impl" -> {
                            val injectable = attributes.any { MacroRegistry.hasRole(it.name, MacroRole.INJECTABLE) }
                            attributes.clear()
                            val parsed = parseImpl(text, end, limit)
                            if (parsed != null) {
                                if (injectable) parsed.impl?.let { traitImpls += it }
                                i = parsed.end
                            } else {
                                val body = findBodyStart(text, end, limit)
                                i = if (body >= 0 && text[body] == '{') {
                                    skipBracedBlock(text, body, limit)
                                } else {
                                    end
                                }
                            }
                        }

                        word == "macro_rules" -> {
                            attributes.clear()
                            val body = findBodyStart(text, end, limit)
                            i = if (body >= 0 && text[body] == '{') {
                                skipBracedBlock(text, body, limit)
                            } else {
                                end
                            }
                        }

                        macroTree >= 0 -> {
                            attributes.clear()
                            i = skipDelimited(text, macroTree, limit)
                        }

                        else -> {
                            if (word in CLEARING_KEYWORDS) attributes.clear()
                            i = end
                        }
                    }
                }

                else -> i++
            }
        }
        return InjectionSource(
            registrations = registrations,
            traitImpls = traitImpls,
            sites = sites,
        )
    }

    private data class ParsedStruct(
        val name: String,
        val nameOffset: Int,
        val end: Int,
        val sites: List<InjectionSite>,
    )

    private data class ParsedProvider(
        val registration: ComponentRegistration?,
        val sites: List<InjectionSite>,
        val end: Int,
    )

    private data class ParsedImpl(
        val impl: TraitImpl?,
        val end: Int,
    )

    private fun parseStructItem(
        text: String,
        from: Int,
        attributes: List<MacroAttribute>,
        limit: Int,
    ): ParsedStruct? {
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

        val isComponent = attributes.any { MacroRegistry.hasRole(it.name, MacroRole.COMPONENT) }
        return when (text[i]) {
            '{' -> {
                val body = parseStructBody(text, i, name, limit) ?: return null
                ParsedStruct(name, nameOffset, body.end, if (isComponent) body.sites else emptyList())
            }

            ';' -> ParsedStruct(name, nameOffset, i + 1, emptyList())

            '(' -> {
                val close = matchingParen(text, i, limit) ?: return null
                var end = skipTriviaForward(text, close + 1, limit)
                if (end < limit && text[end] == ';') end++
                ParsedStruct(name, nameOffset, end, emptyList())
            }

            else -> null
        }
    }

    private data class ParsedBody(val sites: List<InjectionSite>, val end: Int)

    private fun parseStructBody(text: String, openBrace: Int, ownerName: String, limit: Int): ParsedBody? {
        val sites = ArrayList<InjectionSite>()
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

                text[i] == '{' -> {
                    braceDepth++
                    i++
                }

                text[i] == '}' -> {
                    if (braceDepth == 1 && parenDepth == 0 && bracketDepth == 0 && angleDepth == 0) {
                        parseInjectedField(text, segmentStart, i, ownerName)?.let { sites += it }
                        return ParsedBody(sites, i + 1)
                    }
                    braceDepth--
                    i++
                }

                text[i] == ',' && braceDepth == 1 && parenDepth == 0 &&
                    bracketDepth == 0 && angleDepth == 0 -> {
                    parseInjectedField(text, segmentStart, i, ownerName)?.let { sites += it }
                    i++
                    segmentStart = i
                }

                else -> i++
            }
        }
        return null
    }

    private fun parseInjectedField(text: String, start: Int, end: Int, ownerName: String): InjectionSite? {
        var i = skipTriviaForward(text, start, end)
        val attrs = ArrayList<MacroAttribute>()
        while (i < end && text[i] == '#' && i + 1 < end && text[i + 1] == '[') {
            val close = findAttributeEnd(text, i, end)
            if (close < 0) return null
            attrs += parseMacroAttribute(text, i, close)
            i = skipTriviaForward(text, close + 1, end)
        }
        if (i >= end) return null
        val binding = BindingRegistry.resolve(
            BindingRegistry.parse(attrs),
            ImplicitBinding.DEFAULT,
        ) as? ResolvedBinding.Container ?: return null

        val wordEnd = identifierEnd(text, i, end)
        if (text.substring(i, wordEnd) == "pub") {
            i = skipTriviaForward(text, wordEnd, end)
            if (i < end && text[i] == '(') {
                val close = matchingParen(text, i, end) ?: return null
                i = skipTriviaForward(text, close + 1, end)
            }
        }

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
        return site(ownerName, name, nameOffset, binding, typeText)
    }

    private fun parseProviderItem(
        text: String,
        from: Int,
        provider: MacroAttribute,
        limit: Int,
    ): ParsedProvider? {
        var i = skipTriviaForward(text, from, limit)
        if (i < limit && text[i] == '<') {
            i = skipAngles(text, i, limit) ?: return null
            i = skipTriviaForward(text, i, limit)
        }
        if (i >= limit || !isIdentifierStart(text[i])) return null
        val fnNameOffset = i
        val fnNameEnd = identifierEnd(text, i, limit)
        val fnName = text.substring(fnNameOffset, fnNameEnd)

        i = skipTriviaForward(text, fnNameEnd, limit)
        if (i < limit && text[i] == '<') {
            i = skipAngles(text, i, limit) ?: return null
            i = skipTriviaForward(text, i, limit)
        }
        if (i >= limit || text[i] != '(') return null
        val close = matchingParen(text, i, limit) ?: return null
        val sites = parseParams(text, i + 1, close, fnName)

        var j = skipTriviaForward(text, close + 1, limit)
        var resultType: String? = null
        if (j + 1 < limit && text[j] == '-' && text[j + 1] == '>') {
            val typeStart = skipTriviaForward(text, j + 2, limit)
            val typeEnd = findReturnTypeEnd(text, typeStart, limit)
            if (typeEnd > typeStart) resultType = typeTextUntil(text, typeStart, typeEnd)
            j = typeEnd
        }

        val bodyStart = findBodyStart(text, j, limit)
        val end = when {
            bodyStart < 0 -> limit
            text[bodyStart] == '{' -> skipBracedBlock(text, bodyStart, limit)
            else -> bodyStart + 1
        }

        val registration = resultType?.let {
            val typeName = shortTypeName(resultInner(it))
            if (typeName.isEmpty()) {
                null
            } else {
                ComponentRegistration(
                    typeName = typeName,
                    name = declaredName(provider, typeName),
                    primary = hasPrimaryFlag(provider),
                    kind = RegistrationKind.PROVIDER,
                    declarationOffset = fnNameOffset,
                    declarationName = fnName,
                    condition = conditionOf(provider),
                )
            }
        }
        return ParsedProvider(registration, sites, end)
    }

    private fun parseParams(text: String, start: Int, end: Int, ownerName: String): List<InjectionSite> {
        val sites = ArrayList<InjectionSite>()
        var segmentStart = start
        var i = start
        var angleDepth = 0
        var parenDepth = 0
        var bracketDepth = 0
        var braceDepth = 0
        while (i < end) {
            when {
                text.startsWith("//", i) -> i = skipLineComment(text, i, end)
                text.startsWith("/*", i) -> i = skipBlockComment(text, i, end)
                text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, end) ?: (i + 1)
                text[i] == '"' -> i = skipDoubleQuoted(text, i, end)
                text[i] == '\'' -> i = skipCharOrLifetime(text, i, end).coerceAtLeast(i + 1)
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

                text[i] == '{' -> {
                    braceDepth++
                    i++
                }

                text[i] == '}' -> {
                    if (braceDepth > 0) braceDepth--
                    i++
                }

                text[i] == ',' && angleDepth == 0 && parenDepth == 0 &&
                    bracketDepth == 0 && braceDepth == 0 -> {
                    parseParam(text, segmentStart, i, ownerName)?.let { sites += it }
                    i++
                    segmentStart = i
                }

                else -> i++
            }
        }
        parseParam(text, segmentStart, end, ownerName)?.let { sites += it }
        return sites
    }

    private fun parseParam(text: String, start: Int, end: Int, ownerName: String): InjectionSite? {
        var i = skipTriviaForward(text, start, end)
        val attrs = ArrayList<MacroAttribute>()
        while (i < end && text[i] == '#' && i + 1 < end && text[i + 1] == '[') {
            val close = findAttributeEnd(text, i, end)
            if (close < 0) return null
            attrs += parseMacroAttribute(text, i, close)
            i = skipTriviaForward(text, close + 1, end)
        }
        if (i >= end) return null
        val binding = BindingRegistry.resolve(
            BindingRegistry.parse(attrs),
            ImplicitBinding.CONTAINER,
        ) as? ResolvedBinding.Container ?: return null
        if (matchesWord(text, i, end, "mut")) i = skipTriviaForward(text, i + "mut".length, end)
        if (i + 1 < end && text[i] == 'r' && text[i + 1] == '#') i += 2

        val colon = findParamColon(text, i, end) ?: return null
        val nameStart = i
        val name = text.substring(nameStart, colon).trim()
        if (name.isEmpty() || name == "self" || name.startsWith("&")) return null
        val typeStart = skipTriviaForward(text, colon + 1, end)
        val typeText = typeTextUntil(text, typeStart, end)
        if (typeText.isEmpty()) return null
        return site(ownerName, name, skipTriviaForward(text, nameStart, colon), binding, typeText)
    }

    private fun parseImpl(text: String, from: Int, limit: Int): ParsedImpl? {
        var i = skipTriviaForward(text, from, limit)
        if (i < limit && text[i] == '<') {
            i = skipAngles(text, i, limit) ?: return null
            i = skipTriviaForward(text, i, limit)
        }
        val bodyStart = findBodyStart(text, i, limit)
        if (bodyStart < 0) return null

        val header = text.substring(i, bodyStart)
        val forIndex = findTopLevelWord(header, "for")
        var impl: TraitImpl? = null
        if (forIndex >= 0) {
            val traitText = header.substring(0, forIndex).trim()
            var typeText = header.substring(forIndex + "for".length).trim()
            val whereIndex = findTopLevelWord(typeText, "where")
            if (whereIndex >= 0) typeText = typeText.substring(0, whereIndex).trim()
            val traitName = shortTypeName(traitText)
            val typeName = shortTypeName(typeText)
            if (traitName.isNotEmpty() && typeName.isNotEmpty()) impl = TraitImpl(typeName, traitName)
        }
        val end = if (text[bodyStart] == '{') skipBracedBlock(text, bodyStart, limit) else bodyStart + 1
        return ParsedImpl(impl, end)
    }

    private fun site(
        ownerName: String,
        fieldName: String,
        nameOffset: Int,
        binding: ResolvedBinding.Container,
        type: String,
    ): InjectionSite = InjectionSite(
        ownerName = ownerName,
        fieldName = fieldName,
        nameOffset = nameOffset,
        attributeStart = if (binding.attributeStart >= 0) binding.attributeStart else nameOffset,
        attributeEnd = if (binding.attributeEnd >= 0) binding.attributeEnd else nameOffset,
        type = type,
        requestedName = binding.requestedName,
        nameStart = binding.nameStart,
        nameEnd = binding.nameEnd,
    )
}

private fun resultInner(raw: String): String {
    val type = raw.trim()
    val open = type.indexOf('<')
    if (open < 0 || !type.endsWith(">")) return type
    val head = type.substring(0, open).trim().substringAfterLast("::")
    if (head != "Result") return type
    return splitTopLevel(type.substring(open + 1, type.length - 1)).firstOrNull()?.trim() ?: type
}

private fun namedArgument(attribute: MacroAttribute): String? =
    attributeArguments(attribute.args)
        .firstOrNull { it.first == "name" }
        ?.second
        ?.let(::stringLiteral)

/** 组件名：`name = "..."` 优先，其次 `#[component("...")]` / `#[provider("...")]` 位置简写。 */
private fun declaredName(attribute: MacroAttribute, fallback: String): String =
    namedArgument(attribute) ?: positionalStringArgument(attribute) ?: fallback

private fun positionalStringArgument(attribute: MacroAttribute): String? =
    attributeArguments(attribute.args)
        .firstOrNull { it.first == null }
        ?.second
        ?.let(::stringLiteral)

/** 静态近似注册条件：只识别 `on_missing_type` / `on_missing_trait`，其余记为 Unknown。 */
private fun conditionOf(attribute: MacroAttribute): ConditionSpec {
    val expression = attributeArguments(attribute.args)
        .firstOrNull { it.first == "condition" }
        ?.second
        ?: return ConditionSpec.Unconditional
    genericArgument(expression, "on_missing_type")?.let { argument ->
        val typeName = shortTypeName(argument)
        if (typeName.isNotEmpty()) return ConditionSpec.MissingType(typeName)
    }
    genericArgument(expression, "on_missing_trait")?.let { argument ->
        val traitName = conditionTraitName(argument)
        if (traitName.isNotEmpty()) return ConditionSpec.MissingTrait(traitName)
    }
    return ConditionSpec.Unknown
}

/** 取 `marker::<…>` 中尖括号内的内容；要求 marker 作为完整路径段并紧跟 `::`，避免误认嵌套调用或同名前缀。 */
private fun genericArgument(expression: String, marker: String): String? {
    var from = 0
    while (true) {
        val name = expression.indexOf(marker, from)
        if (name < 0) return null
        from = name + marker.length
        val beforeOk = name == 0 || !isIdentifierPart(expression[name - 1])
        val after = name + marker.length
        val afterOk = after >= expression.length || !isIdentifierPart(expression[after])
        if (!beforeOk || !afterOk) continue
        if (!isConditionPathStart(expression, name)) continue

        var i = after
        while (i < expression.length && expression[i].isWhitespace()) i++
        if (i + 1 >= expression.length || expression[i] != ':' || expression[i + 1] != ':') continue
        i += 2
        while (i < expression.length && expression[i].isWhitespace()) i++
        if (i >= expression.length || expression[i] != '<') continue
        val open = i
        var depth = 0
        while (i < expression.length) {
            when (expression[i]) {
                '<' -> depth++
                '>' -> {
                    depth--
                    if (depth == 0) return expression.substring(open + 1, i)
                }
            }
            i++
        }
        return null
    }
}

private fun isConditionPathStart(expression: String, nameStart: Int): Boolean {
    var i = nameStart - 1
    while (i >= 0 && expression[i].isWhitespace()) i--
    while (i >= 0) {
        if (i < 1 || expression[i] != ':' || expression[i - 1] != ':') return false
        i -= 2
        while (i >= 0 && expression[i].isWhitespace()) i--
        if (i < 0) return true
        if (!isIdentifierPart(expression[i])) return false
        while (i >= 0 && isIdentifierPart(expression[i])) i--
        while (i >= 0 && expression[i].isWhitespace()) i--
    }
    return true
}

private val CONDITION_DYN_PREFIX = Regex("""^dyn(?:\s*\(\s*|\s+)""")

private fun conditionTraitName(raw: String): String {
    val value = raw.trim()
    val prefix = CONDITION_DYN_PREFIX.find(value)
    val rest = if (prefix == null) value else value.substring(prefix.range.last + 1)
    var traitText = rest.substringBefore('+').trim()
    if (prefix != null && prefix.value.contains('(')) {
        traitText = traitText.removeSuffix(")").trim()
    }
    return shortTypeName(traitText)
}

private fun hasPrimaryFlag(attribute: MacroAttribute): Boolean =
    attributeArguments(attribute.args).any { it.first == null && it.second == "primary" }

private fun findParamColon(text: String, start: Int, end: Int): Int? {
    var i = start
    var angleDepth = 0
    var parenDepth = 0
    var bracketDepth = 0
    var braceDepth = 0
    while (i < end) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, end)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, end)
            text[i] == 'r' || text[i] == 'b' || text[i] == 'c' -> i = rawStringEnd(text, i, end) ?: (i + 1)
            text[i] == '"' -> i = skipDoubleQuoted(text, i, end)
            text[i] == '\'' -> i = skipCharOrLifetime(text, i, end).coerceAtLeast(i + 1)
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

            text[i] == '{' -> {
                braceDepth++
                i++
            }

            text[i] == '}' -> {
                if (braceDepth > 0) braceDepth--
                i++
            }

            text[i] == ':' && angleDepth == 0 && parenDepth == 0 &&
                bracketDepth == 0 && braceDepth == 0 -> {
                if (i + 1 < end && text[i + 1] == ':') {
                    i += 2
                } else {
                    return i
                }
            }

            else -> i++
        }
    }
    return null
}

private fun findReturnTypeEnd(text: String, start: Int, limit: Int): Int {
    var i = start
    var angleDepth = 0
    var parenDepth = 0
    var bracketDepth = 0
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

            (text[i] == '{' || text[i] == ';') &&
                angleDepth == 0 && parenDepth == 0 && bracketDepth == 0 -> return i

            angleDepth == 0 && parenDepth == 0 && bracketDepth == 0 &&
                matchesWord(text, i, limit, "where") -> return i

            else -> i++
        }
    }
    return limit
}

private val CLEARING_KEYWORDS = setOf(
    "enum", "trait", "union", "mod", "use", "const", "static", "type", "let",
)
