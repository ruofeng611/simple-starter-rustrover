package com.simplestarter.rustrover.core.inject.model

import com.simplestarter.rustrover.core.config.rust.findAttributeEnd
import com.simplestarter.rustrover.core.config.rust.findBodyStart
import com.simplestarter.rustrover.core.config.rust.identifierEnd
import com.simplestarter.rustrover.core.config.rust.isIdentifierStart
import com.simplestarter.rustrover.core.config.rust.isRawStringStart
import com.simplestarter.rustrover.core.config.rust.matchesWord
import com.simplestarter.rustrover.core.config.rust.matchingParen
import com.simplestarter.rustrover.core.config.rust.rawStringEnd
import com.simplestarter.rustrover.core.config.rust.skipAngles
import com.simplestarter.rustrover.core.config.rust.skipBlockComment
import com.simplestarter.rustrover.core.config.rust.skipCharOrLifetime
import com.simplestarter.rustrover.core.config.rust.skipDoubleQuoted
import com.simplestarter.rustrover.core.config.rust.skipLineComment
import com.simplestarter.rustrover.core.config.rust.skipTriviaForward
import com.simplestarter.rustrover.core.config.rust.splitTopLevel
import com.simplestarter.rustrover.core.config.rust.stringLiteral
import com.simplestarter.rustrover.core.config.text.normalizeLineSeparators

enum class RegistrationKind { COMPONENT, PROVIDER, CONFIGURATION }

/** 注册条件的静态近似；无法静态判定的条件统一记为 [Unknown]。 */
sealed interface ConditionSpec {
    data object Unconditional : ConditionSpec

    data class MissingType(val typeName: String) : ConditionSpec

    data class MissingTrait(val traitName: String) : ConditionSpec

    data object Unknown : ConditionSpec
}

/** 一个可被注入的注册项：组件名、具体类型名与声明偏移。 */
data class ComponentRegistration(
    val typeName: String,
    val name: String,
    val primary: Boolean,
    val kind: RegistrationKind,
    val declarationOffset: Int,
    val condition: ConditionSpec = ConditionSpec.Unconditional,
)

/** `#[injectable] impl Trait for Type` 建立的 trait → 实现类型映射。 */
data class TraitImpl(val typeName: String, val traitName: String)

/** `#[aspect]` 的 advice 形态：`typed` 读取参数与返回值，`simple` 只有 before/after。 */
enum class AspectMode { TYPED, SIMPLE }

/** 一处 advice 类型引用：`#[aspect(advice = [...])]` 列表项或 `#[advise(...)]` 参数。 */
data class AdviceMention(
    val typeName: String,
    val start: Int,
    val end: Int,
    val mode: AspectMode,
)

/** 一个 advice 类型列表的可编辑区间 [start, end)；空列表时 start == end。 */
data class AdviceList(
    val start: Int,
    val end: Int,
    val mode: AspectMode,
    val mentions: List<AdviceMention>,
)

/** `#[aspect]` impl 内被代理的方法及其生效的 advice 类型（impl 级 + 方法级）。 */
data class ProxiedMethod(
    val methodName: String,
    val nameOffset: Int,
    val mode: AspectMode,
    val adviceTypeNames: List<String>,
)

/** `impl Around / impl SimpleAspect for Type` 的声明与实现方法位置。 */
data class AdviceImpl(
    val typeName: String,
    val traitName: String,
    val declarationOffset: Int,
    val methodOffsets: Map<String, Int>,
)

/** `#[inject]` 字段或 provider 函数参数。 */
data class InjectionSite(
    val ownerName: String,
    val fieldName: String,
    val nameOffset: Int,
    val attributeStart: Int,
    val attributeEnd: Int,
    val type: String,
    val requestedName: String?,
    val nameStart: Int = -1,
    val nameEnd: Int = -1,
)

data class InjectionSource(
    val registrations: List<ComponentRegistration>,
    val traitImpls: List<TraitImpl>,
    val sites: List<InjectionSite>,
    /** 带 `#[aspect]` 代理的类型：仅可按 trait 注入，具体类型注入在运行期不可用。 */
    val aspectTypes: Set<String> = emptySet(),
    /** `#[aspect(advice = [...])]` 与 `#[advise(...)]` 中的 advice 类型列表。 */
    val adviceLists: List<AdviceList> = emptyList(),
    /** 源码中的 `impl Around / impl SimpleAspect` 声明与实现方法。 */
    val adviceImpls: List<AdviceImpl> = emptyList(),
    /** `#[aspect]` impl 内被代理的方法及其生效的 advice 类型。 */
    val proxiedMethods: List<ProxiedMethod> = emptyList(),
)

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
        val aspectTypes = HashSet<String>()
        val sites = ArrayList<InjectionSite>()
        val adviceLists = ArrayList<AdviceList>()
        val adviceImpls = ArrayList<AdviceImpl>()
        val proxiedMethods = ArrayList<ProxiedMethod>()
        val attributes = ArrayList<Attribute>()
        var i = 0
        val limit = text.length
        while (i < limit) {
            when {
                text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
                text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
                isRawStringStart(text, i, limit) -> i = rawStringEnd(text, i, limit) ?: limit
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
                        attributes += parseAttribute(text, i, close)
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
                            val component = attributes.lastOrNull { it.name == "component" }
                            val configuration = attributes.lastOrNull { it.name == "configuration" }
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
                            val provider = attributes.lastOrNull { it.name == "provider" }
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
                            val aspect = attributes.lastOrNull { it.name == "aspect" }
                            val injectable = attributes.any { it.name == "injectable" }
                            attributes.clear()
                            val parsed = parseImpl(text, end, aspect, limit)
                            if (parsed != null) {
                                val impl = parsed.impl
                                if (impl != null) {
                                    if (injectable || aspect != null) {
                                        traitImpls += impl
                                        if (aspect != null) aspectTypes += impl.typeName
                                    }
                                    parsed.adviceImpl?.let { adviceImpls += it }
                                }
                                adviceLists += parsed.adviceLists
                                proxiedMethods += parsed.proxiedMethods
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

                        macroTree >= 0 -> i = skipDelimited(text, macroTree, limit)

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
            aspectTypes = aspectTypes,
            adviceLists = adviceLists,
            adviceImpls = adviceImpls,
            proxiedMethods = proxiedMethods,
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
        val adviceLists: List<AdviceList> = emptyList(),
        val adviceImpl: AdviceImpl? = null,
        val proxiedMethods: List<ProxiedMethod> = emptyList(),
    )

    private data class ImplMethod(
        val name: String,
        val nameOffset: Int,
        val adviseLists: List<AdviceList>,
    )

    private data class ImplBodyScan(
        val methods: List<ImplMethod> = emptyList(),
        val adviseLists: List<AdviceList> = emptyList(),
    )

    private fun parseAttribute(text: String, start: Int, close: Int): Attribute {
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
        return Attribute(name, args, start, close + 1, argsStart)
    }

    private fun parseStructItem(
        text: String,
        from: Int,
        attributes: List<Attribute>,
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

        val isComponent = attributes.any { it.name == "component" }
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
                isRawStringStart(text, i, limit) -> i = rawStringEnd(text, i, limit) ?: limit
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
        var inject: Attribute? = null
        while (i < end && text[i] == '#' && i + 1 < end && text[i + 1] == '[') {
            val close = findAttributeEnd(text, i, end)
            if (close < 0) return null
            val attribute = parseAttribute(text, i, close)
            if (attribute.name == "inject") inject = attribute
            i = skipTriviaForward(text, close + 1, end)
        }
        if (inject == null || i >= end) return null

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
        return site(ownerName, name, nameOffset, inject, typeText)
    }

    private fun parseProviderItem(
        text: String,
        from: Int,
        provider: Attribute,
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
                isRawStringStart(text, i, end) -> i = rawStringEnd(text, i, end) ?: end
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
        var inject: Attribute? = null
        while (i < end && text[i] == '#' && i + 1 < end && text[i + 1] == '[') {
            val close = findAttributeEnd(text, i, end)
            if (close < 0) return null
            val attribute = parseAttribute(text, i, close)
            if (attribute.name == "inject") inject = attribute
            i = skipTriviaForward(text, close + 1, end)
        }
        if (i >= end) return null
        if (matchesWord(text, i, end, "mut")) i = skipTriviaForward(text, i + "mut".length, end)

        val colon = findParamColon(text, i, end) ?: return null
        val nameStart = i
        val name = text.substring(nameStart, colon).trim()
        if (name.isEmpty() || name == "self" || name.startsWith("&")) return null
        val typeStart = skipTriviaForward(text, colon + 1, end)
        val typeText = typeTextUntil(text, typeStart, end)
        if (typeText.isEmpty()) return null
        return site(ownerName, name, skipTriviaForward(text, nameStart, colon), inject, typeText)
    }

    private fun parseImpl(text: String, from: Int, aspect: Attribute?, limit: Int): ParsedImpl? {
        var i = skipTriviaForward(text, from, limit)
        if (i < limit && text[i] == '<') {
            i = skipAngles(text, i, limit) ?: return null
            i = skipTriviaForward(text, i, limit)
        }
        val bodyStart = findBodyStart(text, i, limit)
        if (bodyStart < 0) return null

        val headerStart = i
        val header = text.substring(i, bodyStart)
        val forIndex = findTopLevelWord(header, "for")
        var impl: TraitImpl? = null
        var typeNameOffset = bodyStart
        if (forIndex >= 0) {
            val traitText = header.substring(0, forIndex).trim()
            var typeText = header.substring(forIndex + "for".length).trim()
            val whereIndex = findTopLevelWord(typeText, "where")
            if (whereIndex >= 0) typeText = typeText.substring(0, whereIndex).trim()
            val traitName = shortTypeName(traitText)
            val typeName = shortTypeName(typeText)
            if (traitName.isNotEmpty() && typeName.isNotEmpty()) impl = TraitImpl(typeName, traitName)
            typeNameOffset = skipTriviaForward(text, headerStart + forIndex + "for".length, bodyStart)
        }
        val end = if (text[bodyStart] == '{') skipBracedBlock(text, bodyStart, limit) else bodyStart + 1
        val hasBody = text[bodyStart] == '{'
        val interiorEnd = if (hasBody && end <= limit && end > bodyStart && text[end - 1] == '}') end - 1 else end
        val mode = aspect?.let(::aspectMode)
        val needsAdviceImpl = impl?.traitName in ADVICE_TRAITS
        val scanned = if (hasBody && (aspect != null || needsAdviceImpl)) {
            scanImplMethods(text, bodyStart + 1, interiorEnd, mode)
        } else {
            ImplBodyScan()
        }

        val adviceLists = ArrayList<AdviceList>()
        var proxiedMethods: List<ProxiedMethod> = emptyList()
        var adviceImpl: AdviceImpl? = null
        if (aspect != null && mode != null) {
            val aspectList = adviceListFromAspect(text, aspect, mode)
            aspectList?.let { adviceLists += it }
            adviceLists += scanned.adviseLists
            val baseMentions = aspectList?.mentions.orEmpty()
            proxiedMethods = scanned.methods.map { method ->
                ProxiedMethod(
                    methodName = method.name,
                    nameOffset = method.nameOffset,
                    mode = mode,
                    adviceTypeNames = (baseMentions + method.adviseLists.flatMap { it.mentions })
                        .map { it.typeName }
                        .distinct(),
                )
            }
        } else if (needsAdviceImpl && impl != null) {
            adviceImpl = AdviceImpl(
                typeName = impl.typeName,
                traitName = impl.traitName,
                declarationOffset = typeNameOffset,
                methodOffsets = scanned.methods.associate { it.name to it.nameOffset },
            )
        }
        return ParsedImpl(impl, end, adviceLists, adviceImpl, proxiedMethods)
    }

    private fun aspectMode(attribute: Attribute): AspectMode {
        val mode = attributeArguments(attribute.args)
            .firstOrNull { it.first == "mode" }
            ?.second
            ?.let(::stringLiteral)
        return if (mode == "simple") AspectMode.SIMPLE else AspectMode.TYPED
    }

    /** 解析 `#[aspect(advice = [Type, ...])]` 列表，保留每个类型的源码区间供跳转与补全使用。 */
    private fun adviceListFromAspect(text: String, attribute: Attribute, mode: AspectMode): AdviceList? {
        if (attribute.argsStart < 0) return null
        val args = attribute.args
        for ((segStart, segEnd) in splitTopLevelRanges(args)) {
            var s = segStart
            while (s < segEnd && args[s].isWhitespace()) s++
            val segment = args.substring(s, segEnd)
            val equals = topLevelEquals(segment)
            if (equals < 0) continue
            if (segment.substring(0, equals).trim() != "advice") continue
            var valueStart = s + equals + 1
            while (valueStart < segEnd && args[valueStart].isWhitespace()) valueStart++
            if (valueStart >= segEnd || args[valueStart] != '[') return null
            var valueEnd = segEnd
            while (valueEnd > valueStart && args[valueEnd - 1].isWhitespace()) valueEnd--
            if (valueEnd - valueStart < 2 || args[valueEnd - 1] != ']') return null
            return buildAdviceList(
                text,
                attribute.argsStart + valueStart + 1,
                attribute.argsStart + valueEnd - 1,
                mode,
            )
        }
        return null
    }

    private fun adviseAttributeList(text: String, attribute: Attribute, mode: AspectMode): AdviceList? {
        if (attribute.argsStart < 0) return null
        return buildAdviceList(text, attribute.argsStart, attribute.argsStart + attribute.args.length, mode)
    }

    private fun buildAdviceList(text: String, start: Int, end: Int, mode: AspectMode): AdviceList {
        val content = text.substring(start, end)
        val mentions = ArrayList<AdviceMention>()
        for ((relStart, relEnd) in splitTopLevelRanges(content)) {
            var s = relStart
            while (s < relEnd && content[s].isWhitespace()) s++
            var e = relEnd
            while (e > s && content[e - 1].isWhitespace()) e--
            if (s >= e) continue
            val typeName = shortTypeName(content.substring(s, e))
            if (typeName.isEmpty()) continue
            mentions += AdviceMention(typeName, start + s, start + e, mode)
        }
        return AdviceList(start, end, mode, mentions)
    }

    /** 扫描 impl 体内的顶层方法及其 `#[advise(...)]`；跳过注释、字符串、宏调用与已记录方法的方法体。 */
    private fun scanImplMethods(
        text: String,
        start: Int,
        end: Int,
        mode: AspectMode?,
    ): ImplBodyScan {
        val methods = ArrayList<ImplMethod>()
        val adviseLists = ArrayList<AdviceList>()
        val pendingAdvise = ArrayList<AdviceList>()
        var i = start
        while (i < end) {
            when {
                text.startsWith("//", i) -> i = skipLineComment(text, i, end)
                text.startsWith("/*", i) -> i = skipBlockComment(text, i, end)
                isRawStringStart(text, i, end) -> i = rawStringEnd(text, i, end) ?: end
                text[i] == '"' -> i = skipDoubleQuoted(text, i, end)
                text[i] == '\'' -> i = skipCharOrLifetime(text, i, end).coerceAtLeast(i + 1)
                text.startsWith("#![", i) -> {
                    val close = findAttributeEnd(text, i, end)
                    i = if (close < 0) i + 3 else close + 1
                }

                text.startsWith("#[", i) -> {
                    val close = findAttributeEnd(text, i, end)
                    if (close < 0) {
                        i += 2
                    } else {
                        if (mode != null) {
                            val attribute = parseAttribute(text, i, close)
                            if (attribute.name == "advise") {
                                adviseAttributeList(text, attribute, mode)?.let {
                                    adviseLists += it
                                    pendingAdvise += it
                                }
                            }
                        }
                        i = close + 1
                    }
                }

                isIdentifierStart(text[i]) -> {
                    val identEnd = identifierEnd(text, i, end)
                    val word = text.substring(i, identEnd)
                    val macroTree = macroTokenTreeStart(text, identEnd, end)
                    when {
                        word == "macro_rules" -> {
                            val body = findBodyStart(text, identEnd, end)
                            i = if (body >= 0 && text[body] == '{') skipBracedBlock(text, body, end) else identEnd
                            pendingAdvise.clear()
                        }

                        macroTree >= 0 -> {
                            i = skipDelimited(text, macroTree, end)
                            pendingAdvise.clear()
                        }

                        word == "fn" -> {
                            var nameStart = skipTriviaForward(text, identEnd, end)
                            if (nameStart + 1 < end && text[nameStart] == 'r' && text[nameStart + 1] == '#') {
                                nameStart += 2
                            }
                            if (nameStart < end && isIdentifierStart(text[nameStart])) {
                                val nameEnd = identifierEnd(text, nameStart, end)
                                methods += ImplMethod(
                                    name = text.substring(nameStart, nameEnd),
                                    nameOffset = nameStart,
                                    adviseLists = pendingAdvise.toList(),
                                )
                                pendingAdvise.clear()
                                val bodyStart = findMethodBodyStart(text, nameEnd, end)
                                i = when {
                                    bodyStart < 0 -> nameEnd
                                    text[bodyStart] == '{' -> skipBracedBlock(text, bodyStart, end)
                                    else -> bodyStart + 1
                                }
                            } else {
                                i = identEnd
                            }
                        }

                        else -> i = identEnd
                    }
                }

                else -> i++
            }
        }
        return ImplBodyScan(methods, adviseLists)
    }

    /** 方法签名结束后的方法体起点；跳过括号/方括号/尖括号内的 `;`，避免误判数组返回类型。 */
    private fun findMethodBodyStart(text: String, start: Int, limit: Int): Int {
        var i = start
        var parenDepth = 0
        var bracketDepth = 0
        var angleDepth = 0
        while (i < limit) {
            when {
                text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
                text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
                isRawStringStart(text, i, limit) -> i = rawStringEnd(text, i, limit) ?: limit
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

    private fun site(
        ownerName: String,
        fieldName: String,
        nameOffset: Int,
        inject: Attribute?,
        type: String,
    ): InjectionSite {
        val literal = inject?.let { injectNameLiteral(it.argsStart, it.args) }
        return InjectionSite(
            ownerName = ownerName,
            fieldName = fieldName,
            nameOffset = nameOffset,
            attributeStart = inject?.start ?: nameOffset,
            attributeEnd = inject?.end ?: nameOffset,
            type = type,
            requestedName = inject?.let { injectName(it) },
            nameStart = literal?.first ?: -1,
            nameEnd = literal?.second ?: -1,
        )
    }
}

private data class Attribute(
    val name: String,
    val args: String,
    val start: Int,
    val end: Int,
    val argsStart: Int,
)

internal fun shortTypeName(raw: String): String {
    var value = raw.trim()
    val generic = value.indexOf('<')
    if (generic >= 0) value = value.substring(0, generic).trim()
    value = value.substringAfterLast("::").trim()
    return value.trim('!', '&', '\'')
}

private fun resultInner(raw: String): String {
    val type = raw.trim()
    val open = type.indexOf('<')
    if (open < 0 || !type.endsWith(">")) return type
    val head = type.substring(0, open).trim().substringAfterLast("::")
    if (head != "Result") return type
    return splitTopLevel(type.substring(open + 1, type.length - 1)).firstOrNull()?.trim() ?: type
}

private fun namedArgument(attribute: Attribute): String? =
    attributeArguments(attribute.args)
        .firstOrNull { it.first == "name" }
        ?.second
        ?.let(::stringLiteral)

/** 组件名：`name = "..."` 优先，其次 `#[component("...")]` / `#[provider("...")]` 位置简写。 */
private fun declaredName(attribute: Attribute, fallback: String): String =
    namedArgument(attribute) ?: positionalStringArgument(attribute) ?: fallback

private fun positionalStringArgument(attribute: Attribute): String? =
    attributeArguments(attribute.args)
        .firstOrNull { it.first == null }
        ?.second
        ?.let(::stringLiteral)

/** 静态近似注册条件：只识别 `on_missing_type` / `on_missing_trait`，其余记为 Unknown。 */
private fun conditionOf(attribute: Attribute): ConditionSpec {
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

/** 取 `marker::<…>` 中尖括号内的内容；要求 marker 后紧跟 `::`，避免误认同名标识符。 */
private fun genericArgument(expression: String, marker: String): String? {
    val name = expression.indexOf(marker)
    if (name < 0) return null
    val open = expression.indexOf('<', name + marker.length)
    if (open < 0) return null
    if (expression.substring(name + marker.length, open).filterNot { it.isWhitespace() } != "::") return null
    var depth = 0
    var i = open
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

private fun conditionTraitName(raw: String): String {
    val value = raw.trim().removePrefix("dyn").trim().substringBefore('+').trim()
    return shortTypeName(value)
}

private fun injectName(attribute: Attribute): String? {
    for ((key, value) in attributeArguments(attribute.args)) {
        if (key == null || key == "name") {
            stringLiteral(value)?.let { return it }
        }
    }
    return null
}

private fun hasPrimaryFlag(attribute: Attribute): Boolean =
    attributeArguments(attribute.args).any { it.first == null && it.second == "primary" }

/** 与 [injectName] 同口径定位名字字面量，返回内容区间 [start, endExclusive)，不含引号。 */
private fun injectNameLiteral(argsStart: Int, args: String): Pair<Int, Int>? {
    if (argsStart < 0) return null
    for ((segStart, segEnd) in splitTopLevelRanges(args)) {
        var s = segStart
        while (s < segEnd && args[s].isWhitespace()) s++
        val equals = topLevelEquals(args.substring(s, segEnd))
        val key = if (equals < 0) null else args.substring(s, s + equals).trim()
        if (key != null && key != "name") continue
        var v = if (equals < 0) s else s + equals + 1
        while (v < segEnd && args[v].isWhitespace()) v++
        if (v >= segEnd || args[v] != '"') continue
        val afterQuote = skipDoubleQuoted(args, v, segEnd).coerceAtMost(segEnd)
        val contentEnd = if (afterQuote > v + 1 && args[afterQuote - 1] == '"') afterQuote - 1 else afterQuote
        return (argsStart + v + 1) to (argsStart + contentEnd)
    }
    return null
}

private fun splitTopLevelRanges(arguments: String): List<Pair<Int, Int>> {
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

private fun attributeArguments(args: String): List<Pair<String?, String>> =
    splitTopLevel(args).mapNotNull { raw ->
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

private fun topLevelEquals(raw: String): Int {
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
            isRawStringStart(text, i, end) -> i = rawStringEnd(text, i, end) ?: end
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
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            isRawStringStart(text, i, limit) -> i = rawStringEnd(text, i, limit) ?: limit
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

private fun skipBracedBlock(text: String, open: Int, limit: Int): Int {
    var depth = 0
    var i = open
    while (i < limit) {
        when {
            text.startsWith("//", i) -> i = skipLineComment(text, i, limit)
            text.startsWith("/*", i) -> i = skipBlockComment(text, i, limit)
            isRawStringStart(text, i, limit) -> i = rawStringEnd(text, i, limit) ?: limit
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
private fun macroTokenTreeStart(text: String, from: Int, limit: Int): Int {
    val bang = skipTriviaForward(text, from, limit)
    if (bang >= limit || text[bang] != '!') return -1
    if (bang + 1 < limit && text[bang + 1] == '=') return -1
    val open = skipTriviaForward(text, bang + 1, limit)
    if (open >= limit) return -1
    return if (text[open] == '(' || text[open] == '[' || text[open] == '{') open else -1
}

private fun skipDelimited(text: String, open: Int, limit: Int): Int {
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
            isRawStringStart(text, i, limit) -> i = rawStringEnd(text, i, limit) ?: limit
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

private fun typeTextUntil(text: String, start: Int, end: Int): String {
    var i = start
    while (i < end) {
        when {
            text.startsWith("//", i) || text.startsWith("/*", i) -> return text.substring(start, i).trim()
            isRawStringStart(text, i, end) -> i = rawStringEnd(text, i, end) ?: end
            text[i] == '"' -> i = skipDoubleQuoted(text, i, end)
            else -> i++
        }
    }
    return text.substring(start, end).trim()
}

private fun findTopLevelWord(text: String, word: String): Int {
    var i = 0
    var angleDepth = 0
    var parenDepth = 0
    var bracketDepth = 0
    while (i < text.length) {
        when {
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

/** 入口快速剪枝：判断文本是否出现指定宏属性（含 `#[path::name]` 限定路径写法）。 */
internal fun mentionsAttribute(text: String, name: String): Boolean =
    ATTRIBUTE_MENTIONS[name]?.containsMatchIn(text) == true

private val ATTRIBUTE_MENTIONS = listOf(
    "component", "provider", "configuration", "inject", "injectable", "aspect", "advise",
).associateWith { name ->
    Regex("""#\[\s*(?:::\s*)?(?:[A-Za-z_][A-Za-z0-9_]*\s*::\s*)*$name\b""")
}

private val ADVICE_TRAITS = setOf("Around", "SimpleAspect")

private val CLEARING_KEYWORDS = setOf(
    "enum", "trait", "union", "mod", "use", "const", "static", "type", "let",
)
