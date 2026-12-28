package com.simplestarter.rustrover.aop.parse

import com.simplestarter.rustrover.aop.AspectMacros
import com.simplestarter.rustrover.aop.model.AdviceImpl
import com.simplestarter.rustrover.aop.model.AdviceList
import com.simplestarter.rustrover.aop.model.AdviceMention
import com.simplestarter.rustrover.aop.model.AdviceSource
import com.simplestarter.rustrover.aop.model.AspectMode
import com.simplestarter.rustrover.aop.model.ProxiedMethod
import com.simplestarter.rustrover.core.base.macro.MacroAttribute
import com.simplestarter.rustrover.core.base.macro.MacroRegistry
import com.simplestarter.rustrover.core.base.macro.MacroRole
import com.simplestarter.rustrover.core.base.macro.attributeArguments
import com.simplestarter.rustrover.core.base.macro.parseMacroAttribute
import com.simplestarter.rustrover.core.base.macro.splitTopLevelRanges
import com.simplestarter.rustrover.core.base.macro.topLevelEquals
import com.simplestarter.rustrover.core.base.model.TraitImpl
import com.simplestarter.rustrover.core.base.parse.findAttributeEnd
import com.simplestarter.rustrover.core.base.parse.findBodyStart
import com.simplestarter.rustrover.core.base.parse.findMethodBodyStart
import com.simplestarter.rustrover.core.base.parse.findTopLevelWord
import com.simplestarter.rustrover.core.base.parse.identifierEnd
import com.simplestarter.rustrover.core.base.parse.isIdentifierStart
import com.simplestarter.rustrover.core.base.parse.macroTokenTreeStart
import com.simplestarter.rustrover.core.base.parse.maskCommentsAndStrings
import com.simplestarter.rustrover.core.base.parse.matchesWord
import com.simplestarter.rustrover.core.base.parse.matchingParen
import com.simplestarter.rustrover.core.base.parse.normalizeLineSeparators
import com.simplestarter.rustrover.core.base.parse.rawStringEnd
import com.simplestarter.rustrover.core.base.parse.shortTypeName
import com.simplestarter.rustrover.core.base.parse.skipAngles
import com.simplestarter.rustrover.core.base.parse.skipBlockComment
import com.simplestarter.rustrover.core.base.parse.skipBracedBlock
import com.simplestarter.rustrover.core.base.parse.skipCharOrLifetime
import com.simplestarter.rustrover.core.base.parse.skipDelimited
import com.simplestarter.rustrover.core.base.parse.skipDoubleQuoted
import com.simplestarter.rustrover.core.base.parse.skipLineComment
import com.simplestarter.rustrover.core.base.parse.skipTriviaForward
import com.simplestarter.rustrover.core.base.parse.stringLiteral

/**
 * 从 Rust 源码中提取 simple-starter AOP 相关的声明。
 *
 * 解析 `#[aspect]` 代理实现及其 advice 列表、被代理方法，以及
 * `impl Around / impl SimpleAspect` 的声明与方法偏移。
 */
object RustAdviceParser {

    fun parse(rawText: String): AdviceSource {
        val text = normalizeLineSeparators(rawText)
        val aspectTypes = LinkedHashSet<String>()
        val traitImpls = ArrayList<TraitImpl>()
        val adviceLists = ArrayList<AdviceList>()
        val adviceImpls = ArrayList<AdviceImpl>()
        val proxiedMethods = ArrayList<ProxiedMethod>()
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
                            attributes.clear()
                            i = skipStructItem(text, end, limit) ?: end
                        }

                        word == "fn" -> {
                            val provider = attributes.any { MacroRegistry.hasRole(it.name, MacroRole.PROVIDER) }
                            attributes.clear()
                            i = if (provider) skipFnItem(text, end, limit) else end
                        }

                        word == "impl" -> {
                            val aspect = attributes.lastOrNull { AspectMacros.isAspectAttribute(it.name) }
                            attributes.clear()
                            val parsed = parseImpl(text, end, aspect, limit)
                            if (parsed != null) {
                                val impl = parsed.impl
                                if (impl != null) {
                                    if (aspect != null) {
                                        traitImpls += impl
                                        aspectTypes += impl.typeName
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
        return AdviceSource(
            aspectTypes = aspectTypes,
            traitImpls = traitImpls,
            adviceLists = adviceLists,
            adviceImpls = adviceImpls,
            proxiedMethods = proxiedMethods,
        )
    }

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

    private fun skipStructItem(text: String, from: Int, limit: Int): Int? {
        var i = skipTriviaForward(text, from, limit)
        if (i >= limit || !isIdentifierStart(text[i])) return null
        i = skipTriviaForward(text, identifierEnd(text, i, limit), limit)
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
            '{' -> skipBracedBlock(text, i, limit)
            ';' -> i + 1
            '(' -> {
                val close = matchingParen(text, i, limit) ?: return null
                var end = skipTriviaForward(text, close + 1, limit)
                if (end < limit && text[end] == ';') end++
                end
            }

            else -> null
        }
    }

    private fun skipFnItem(text: String, from: Int, limit: Int): Int {
        val body = findMethodBodyStart(text, from, limit)
        return when {
            body < 0 -> from
            text[body] == '{' -> skipBracedBlock(text, body, limit)
            else -> body + 1
        }
    }

    private fun parseImpl(text: String, from: Int, aspect: MacroAttribute?, limit: Int): ParsedImpl? {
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
            val typeRawStart = forIndex + "for".length
            val rawType = header.substring(typeRawStart)
            val whereIndex = findTopLevelWord(rawType, "where")
            val typeText = if (whereIndex >= 0) rawType.substring(0, whereIndex) else rawType
            val traitName = shortTypeName(traitText)
            val typeName = shortTypeName(typeText)
            if (traitName.isNotEmpty() && typeName.isNotEmpty()) {
                impl = TraitImpl(typeName, traitName)
                val typeEnd = if (whereIndex >= 0) headerStart + typeRawStart + whereIndex else bodyStart
                typeNameOffset = shortTypeNameOffset(text, headerStart + typeRawStart, typeEnd, typeName)
            }
        }
        val end = if (text[bodyStart] == '{') skipBracedBlock(text, bodyStart, limit) else bodyStart + 1
        val hasBody = text[bodyStart] == '{'
        val interiorEnd = if (hasBody && end <= limit && end > bodyStart && text[end - 1] == '}') end - 1 else end
        val mode = aspect?.let(::aspectMode)
        val needsAdviceImpl = impl?.traitName in AspectMacros.adviceTraitSet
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

    private fun aspectMode(attribute: MacroAttribute): AspectMode {
        val mode = attributeArguments(attribute.args)
            .firstOrNull { it.first == "mode" }
            ?.second
            ?.let(::stringLiteral)
        return if (mode == "simple") AspectMode.SIMPLE else AspectMode.TYPED
    }

    /** 解析 `#[aspect(advice = [Type, ...])]` 列表，保留每个类型的源码区间供跳转与补全使用。 */
    private fun adviceListFromAspect(text: String, attribute: MacroAttribute, mode: AspectMode): AdviceList? {
        if (attribute.argsStart < 0) return null
        val args = attribute.args
        val maskedArgs = maskCommentsAndStrings(args)
        for ((segStart, segEnd) in splitTopLevelRanges(maskedArgs)) {
            var s = segStart
            while (s < segEnd && maskedArgs[s].isWhitespace()) s++
            val segment = maskedArgs.substring(s, segEnd)
            val equals = topLevelEquals(segment)
            if (equals < 0) continue
            if (segment.substring(0, equals).trim() != "advice") continue
            var valueStart = s + equals + 1
            while (valueStart < segEnd && maskedArgs[valueStart].isWhitespace()) valueStart++
            if (valueStart >= segEnd || maskedArgs[valueStart] != '[') return null
            var valueEnd = segEnd
            while (valueEnd > valueStart && maskedArgs[valueEnd - 1].isWhitespace()) valueEnd--
            if (valueEnd - valueStart < 2 || maskedArgs[valueEnd - 1] != ']') return null
            return buildAdviceList(
                text,
                attribute.argsStart + valueStart + 1,
                attribute.argsStart + valueEnd - 1,
                mode,
            )
        }
        return null
    }

    private fun adviseAttributeList(text: String, attribute: MacroAttribute, mode: AspectMode): AdviceList? {
        if (attribute.argsStart < 0) return null
        return buildAdviceList(text, attribute.argsStart, attribute.argsStart + attribute.args.length, mode)
    }

    private fun buildAdviceList(text: String, start: Int, end: Int, mode: AspectMode): AdviceList {
        val maskedContent = maskCommentsAndStrings(text.substring(start, end))
        val mentions = ArrayList<AdviceMention>()
        for ((relStart, relEnd) in splitTopLevelRanges(maskedContent)) {
            var s = relStart
            while (s < relEnd && maskedContent[s].isWhitespace()) s++
            var e = relEnd
            while (e > s && maskedContent[e - 1].isWhitespace()) e--
            if (s >= e) continue
            val typeName = shortTypeName(maskedContent.substring(s, e))
            if (typeName.isEmpty()) continue
            mentions += AdviceMention(typeName, start + s, start + e, mode)
        }
        return AdviceList(start, end, mode, mentions)
    }

    private fun shortTypeNameOffset(text: String, start: Int, end: Int, typeName: String): Int {
        if (end <= start) return skipTriviaForward(text, start, end)
        val masked = maskCommentsAndStrings(text.substring(start, end))
        val generic = masked.indexOf('<')
        val searchEnd = if (generic >= 0) start + generic else end
        val index = text.lastIndexOf(typeName, searchEnd - 1)
        return if (index >= start && index + typeName.length <= end) {
            index
        } else {
            skipTriviaForward(text, start, end)
        }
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
            if (text[i] == 'r' || text[i] == 'b' || text[i] == 'c') {
                val rawEnd = rawStringEnd(text, i, end)
                if (rawEnd != null) {
                    i = rawEnd
                    continue
                }
            }
            when {
                text.startsWith("//", i) -> i = skipLineComment(text, i, end)
                text.startsWith("/*", i) -> i = skipBlockComment(text, i, end)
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
                            val attribute = parseMacroAttribute(text, i, close)
                            if (AspectMacros.isAdviseAttribute(attribute.name)) {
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

    private val CLEARING_KEYWORDS = setOf(
        "enum", "trait", "union", "mod", "use", "const", "static", "type", "let",
    )
}
