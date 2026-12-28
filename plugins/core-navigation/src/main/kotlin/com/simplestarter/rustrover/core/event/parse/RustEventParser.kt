package com.simplestarter.rustrover.core.event.parse

import com.simplestarter.rustrover.core.base.macro.MacroAttribute
import com.simplestarter.rustrover.core.base.macro.parseMacroAttribute
import com.simplestarter.rustrover.core.base.parse.findAttributeEnd
import com.simplestarter.rustrover.core.base.parse.findBodyStart
import com.simplestarter.rustrover.core.base.parse.findMethodBodyStart
import com.simplestarter.rustrover.core.base.parse.findTopLevelWord
import com.simplestarter.rustrover.core.base.parse.identifierEnd
import com.simplestarter.rustrover.core.base.parse.isIdentifierPart
import com.simplestarter.rustrover.core.base.parse.isIdentifierStart
import com.simplestarter.rustrover.core.base.parse.macroTokenTreeStart
import com.simplestarter.rustrover.core.base.parse.matchesWord
import com.simplestarter.rustrover.core.base.parse.matchingParen
import com.simplestarter.rustrover.core.base.parse.normalizeLineSeparators
import com.simplestarter.rustrover.core.base.parse.rawStringEnd
import com.simplestarter.rustrover.core.base.parse.skipBracedBlock
import com.simplestarter.rustrover.core.base.parse.skipCharOrLifetime
import com.simplestarter.rustrover.core.base.parse.skipDelimited
import com.simplestarter.rustrover.core.base.parse.skipDoubleQuoted
import com.simplestarter.rustrover.core.base.parse.skipLineComment
import com.simplestarter.rustrover.core.base.parse.skipBlockComment
import com.simplestarter.rustrover.core.base.parse.skipTriviaForward
import com.simplestarter.rustrover.core.event.EventMacros
import com.simplestarter.rustrover.core.event.model.EventListenerImpl
import com.simplestarter.rustrover.core.event.model.EventPublishSite
import com.simplestarter.rustrover.core.event.model.EventSource

/**
 * 从 Rust 源码中提取 simple-starter 事件监听与发布声明。
 *
 * 识别 `#[event_listener] impl EventListener<E> for Listener`，以及同一函数内
 * 可静态确定类型的 `.publish_event(...)` / `.publish(...)` 调用。
 */
object RustEventParser {

    fun parse(rawText: String): EventSource {
        val text = normalizeLineSeparators(rawText)
        val scanner = Scanner(text)
        scanner.scanItems(0, text.length, null)
        return EventSource(scanner.listeners, scanner.publishSites)
    }
}

private data class Range(val start: Int, val end: Int)

private data class EventTypeMention(
    val typeName: String,
    val start: Int,
    val end: Int,
)

private data class InferredType(
    val typeName: String,
    val start: Int,
    val end: Int,
)

private data class ParsedPublish(
    val site: EventPublishSite,
    val nextOffset: Int,
)

private data class PathSegment(
    val name: String,
    val start: Int,
    val end: Int,
)

private class ScopedVariables(initial: Map<String, String>) {

    private val values = HashMap(initial)
    private val scopes = ArrayList<HashMap<String, String?>>()

    fun enterScope() {
        scopes += HashMap()
    }

    fun leaveScope() {
        if (scopes.isEmpty()) return
        val scope = scopes.removeAt(scopes.lastIndex)
        for ((name, previous) in scope) {
            if (previous == null) {
                values.remove(name)
            } else {
                values[name] = previous
            }
        }
    }

    operator fun get(name: String): String? = values[name]

    fun set(name: String, type: String?) {
        val scope = scopes.lastOrNull()
        if (scope != null && !scope.containsKey(name)) {
            scope[name] = values[name]
        }
        if (type == null) {
            values.remove(name)
        } else {
            values[name] = type
        }
    }
}

private class Scanner(private val text: String) {

    val listeners = ArrayList<EventListenerImpl>()
    val publishSites = ArrayList<EventPublishSite>()

    fun scanItems(
        start: Int,
        end: Int,
        ownerType: String?,
        genericParams: Set<String> = emptySet(),
    ) {
        val attributes = ArrayList<MacroAttribute>()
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
                        attributes += parseMacroAttribute(text, i, close)
                        i = close + 1
                    }
                }

                isIdentifierStart(text[i]) -> {
                    val idEnd = identifierEnd(text, i, end)
                    val word = text.substring(i, idEnd)
                    val macroTree = macroTokenTreeStart(text, idEnd, end)
                    when {
                        word == "impl" -> {
                            val isListener = attributes.any { it.name == EventMacros.EVENT_LISTENER }
                            attributes.clear()
                            i = parseImpl(idEnd, isListener, end)
                        }

                        word == "fn" -> {
                            attributes.clear()
                            i = parseFunction(idEnd, ownerType, end, genericParams)
                        }

                        word == "mod" -> {
                            attributes.clear()
                            i = parseContainer(idEnd, ownerType, end, genericParams, parseGenerics = false)
                        }

                        word == "trait" -> {
                            attributes.clear()
                            i = parseContainer(idEnd, ownerType, end, genericParams, parseGenerics = true)
                        }

                        word == "struct" || word == "enum" || word == "union" -> {
                            attributes.clear()
                            i = skipItemTail(idEnd, end)
                        }

                        word == "macro_rules" -> {
                            attributes.clear()
                            i = skipMacroRulesDefinition(idEnd, end)
                        }

                        macroTree >= 0 -> {
                            attributes.clear()
                            i = skipDelimited(text, macroTree, end)
                        }

                        else -> {
                            if (word in CLEARING_KEYWORDS) attributes.clear()
                            i = idEnd
                        }
                    }
                }

                else -> i++
            }
        }
    }

    private fun parseContainer(
        from: Int,
        ownerType: String?,
        limit: Int,
        genericParams: Set<String>,
        parseGenerics: Boolean,
    ): Int {
        var containerGenericParams = genericParams
        if (parseGenerics) {
            var i = skipTriviaForward(text, from, limit)
            if (i < limit && isIdentifierStart(text[i])) {
                val nameEnd = identifierEnd(text, i, limit)
                val open = skipTriviaForward(text, nameEnd, limit)
                if (open < limit && text[open] == '<') {
                    val close = skipAngleBracket(open, limit)
                    if (close != null) {
                        containerGenericParams = genericParams + parseGenericParamNames(open + 1, close - 1)
                    }
                }
            }
        }
        val body = findBodyStart(text, from, limit)
        if (body < 0) return from
        return if (text[body] == '{') {
            val end = skipBracedBlock(text, body, limit)
            scanItems(body + 1, (end - 1).coerceAtLeast(body + 1), ownerType, containerGenericParams)
            end
        } else {
            body + 1
        }
    }

    private fun skipMacroRulesDefinition(from: Int, limit: Int): Int {
        var i = skipTriviaForward(text, from, limit)
        if (i >= limit || text[i] != '!') return from
        i = skipTriviaForward(text, i + 1, limit)
        if (i >= limit || !isIdentifierStart(text[i])) return i
        val nameEnd = identifierEnd(text, i, limit)
        val tree = skipTriviaForward(text, nameEnd, limit)
        if (tree < limit && (text[tree] == '{' || text[tree] == '(' || text[tree] == '[')) {
            return skipDelimited(text, tree, limit)
        }
        return nameEnd
    }

    private fun skipItemTail(from: Int, limit: Int): Int {
        val body = findBodyStart(text, from, limit)
        if (body < 0) return from
        return if (text[body] == '{') skipBracedBlock(text, body, limit) else body + 1
    }

    private fun parseImpl(from: Int, isListener: Boolean, limit: Int): Int {
        var i = skipTriviaForward(text, from, limit)
        var implGenericParams: Set<String> = emptySet()
        if (i < limit && text[i] == '<') {
            val genericEnd = skipAngleBracket(i, limit) ?: return from
            implGenericParams = parseGenericParamNames(i + 1, genericEnd - 1)
            i = skipTriviaForward(text, genericEnd, limit)
        }
        val headerStart = i
        val bodyStart = findBodyStart(text, i, limit)
        if (bodyStart < 0) return from

        val header = text.substring(headerStart, bodyStart)
        val forIndex = findTopLevelWord(header, "for")
        val end = if (text[bodyStart] == '{') skipBracedBlock(text, bodyStart, limit) else bodyStart + 1
        var implTypeName: String? = null

        if (forIndex >= 0) {
            val traitStart = headerStart
            val traitEnd = headerStart + forIndex
            val typeRawStart = headerStart + forIndex + "for".length
            val typeTail = text.substring(typeRawStart, bodyStart)
            val whereIndex = findTopLevelWord(typeTail, "where")
            val typeEnd = if (whereIndex >= 0) typeRawStart + whereIndex else bodyStart
            val typeRange = trimRange(typeRawStart, typeEnd)
            val typeName = typeRange?.let { normalizeEventTypeName(text.substring(it.start, it.end)) }
            if (typeName != null) {
                implTypeName = typeName
                if (isListener &&
                    typeName !in implGenericParams &&
                    !containsGenericParameter(typeRange.start, typeRange.end, implGenericParams)
                ) {
                    parseListenerImpl(
                        traitStart,
                        traitEnd,
                        typeRange,
                        typeName,
                        bodyStart,
                        end,
                        limit,
                        implGenericParams,
                    )?.let { listeners += it }
                }
            }
        } else {
            val typeTail = text.substring(headerStart, bodyStart)
            val whereIndex = findTopLevelWord(typeTail, "where")
            val typeEnd = if (whereIndex >= 0) headerStart + whereIndex else bodyStart
            val typeRange = trimRange(headerStart, typeEnd)
            implTypeName = typeRange?.let { normalizeEventTypeName(text.substring(it.start, it.end)) }
        }

        if (text[bodyStart] == '{') {
            val interiorEnd = if (end <= limit && end > bodyStart && text[end - 1] == '}') end - 1 else end
            scanItems(
                bodyStart + 1,
                interiorEnd.coerceAtLeast(bodyStart + 1),
                implTypeName,
                implGenericParams,
            )
        }
        return end
    }

    private fun parseListenerImpl(
        traitStart: Int,
        traitEnd: Int,
        listenerRange: Range,
        listenerType: String,
        bodyStart: Int,
        implEnd: Int,
        limit: Int,
        implGenericParams: Set<String>,
    ): EventListenerImpl? {
        val eventMention = parseEventListenerTrait(traitStart, traitEnd) ?: return null
        if (eventMention.typeName in implGenericParams ||
            containsGenericParameter(eventMention.start, eventMention.end, implGenericParams)
        ) {
            return null
        }
        val listenerTypeOffset = shortTypeNameOffset(listenerRange.start, listenerRange.end, listenerType)
        val onEventOffset = if (text[bodyStart] == '{') {
            val interiorEnd = if (implEnd <= limit && implEnd > bodyStart && text[implEnd - 1] == '}') {
                implEnd - 1
            } else {
                implEnd
            }
            findTopLevelMethodOffset(bodyStart + 1, interiorEnd.coerceAtLeast(bodyStart + 1), EventMacros.ON_EVENT)
        } else {
            null
        }
        return EventListenerImpl(
            eventType = eventMention.typeName,
            listenerType = listenerType,
            eventTypeStart = eventMention.start,
            eventTypeEnd = eventMention.end,
            listenerTypeOffset = listenerTypeOffset,
            onEventOffset = onEventOffset,
        )
    }

    private fun parseEventListenerTrait(start: Int, end: Int): EventTypeMention? {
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
                isIdentifierStart(text[i]) -> {
                    val idEnd = identifierEnd(text, i, end)
                    val word = text.substring(i, idEnd)
                    if (word == EventMacros.LISTENER_TRAIT) {
                        val open = skipTriviaForward(text, idEnd, end)
                        if (open < end && text[open] == '<') {
                            val close = skipAngleBracket(open, end) ?: return null
                            val arg = firstTopLevelRange(open + 1, close - 1) ?: return null
                            val trimmed = trimRange(arg.start, arg.end) ?: return null
                            val typeName = normalizeEventTypeName(text.substring(trimmed.start, trimmed.end))
                                ?: return null
                            return EventTypeMention(typeName, trimmed.start, trimmed.end)
                        }
                    }
                    i = idEnd
                }

                else -> i++
            }
        }
        return null
    }

    private fun parseFunction(
        afterFn: Int,
        ownerType: String?,
        limit: Int,
        enclosingGenericParams: Set<String> = emptySet(),
    ): Int {
        var i = skipTriviaForward(text, afterFn, limit)
        if (i >= limit || !isIdentifierStart(text[i])) return afterFn
        val nameOffset = i
        val nameEnd = identifierEnd(text, i, limit)
        val fnName = text.substring(nameOffset, nameEnd)

        i = skipTriviaForward(text, nameEnd, limit)
        var functionGenericParams: Set<String> = emptySet()
        if (i < limit && text[i] == '<') {
            val genericEnd = skipAngleBracket(i, limit) ?: return nameEnd
            functionGenericParams = parseGenericParamNames(i + 1, genericEnd - 1)
            i = skipTriviaForward(text, genericEnd, limit)
        }
        if (i >= limit || text[i] != '(') return nameEnd
        val paramsClose = matchingParen(text, i, limit) ?: return nameEnd
        val genericParams = if (enclosingGenericParams.isEmpty()) {
            functionGenericParams
        } else {
            enclosingGenericParams + functionGenericParams
        }
        val params = parseParams(i + 1, paramsClose, genericParams)

        val bodyStart = findMethodBodyStart(text, paramsClose + 1, limit)
        if (bodyStart < 0 || text[bodyStart] != '{') {
            return if (bodyStart >= 0) bodyStart + 1 else paramsClose + 1
        }
        val end = skipBracedBlock(text, bodyStart, limit)
        val interiorEnd = if (end <= limit && end > bodyStart && text[end - 1] == '}') end - 1 else end
        val ownerName = if (ownerType != null) "$ownerType.$fnName" else fnName
        scanFunctionBody(
            bodyStart + 1,
            interiorEnd.coerceAtLeast(bodyStart + 1),
            params,
            genericParams,
            ownerName,
        )
        return end
    }

    private fun scanFunctionBody(
        start: Int,
        end: Int,
        params: Map<String, String>,
        genericParams: Set<String>,
        ownerName: String,
    ) {
        val vars = ScopedVariables(params)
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
                text.startsWith("#[", i) -> {
                    val close = findAttributeEnd(text, i, end)
                    i = if (close < 0) i + 2 else close + 1
                }

                text[i] == '{' -> {
                    vars.enterScope()
                    i++
                }

                text[i] == '}' -> {
                    vars.leaveScope()
                    i++
                }

                text[i] == '.' &&
                    (i == start || text[i - 1] != '.') &&
                    !(i + 1 < end && text[i + 1] == '.') -> {
                    val next = skipTriviaForward(text, i + 1, end)
                    var consumed = false
                    if (next < end && isIdentifierStart(text[next])) {
                        val nextEnd = identifierEnd(text, next, end)
                        val word = text.substring(next, nextEnd)
                        if (word == EventMacros.PUBLISH_EVENT || word == EventMacros.PUBLISH) {
                            val parsed = parsePublishCall(next, nextEnd, end, vars, genericParams, ownerName)
                            if (parsed != null) {
                                publishSites += parsed.site
                                i = parsed.nextOffset
                                consumed = true
                            }
                        }
                    }
                    if (!consumed) i++
                }

                isIdentifierStart(text[i]) -> {
                    val idEnd = identifierEnd(text, i, end)
                    val word = text.substring(i, idEnd)
                    when {
                        word == "let" -> {
                            parseLet(idEnd, end, vars, genericParams)
                            i = idEnd
                        }

                        word == "fn" -> {
                            val next = skipTriviaForward(text, idEnd, end)
                            i = if (next < end && isIdentifierStart(text[next])) {
                                parseFunction(idEnd, null, end)
                            } else {
                                idEnd
                            }
                        }

                        word == "macro_rules" -> i = skipMacroRulesDefinition(idEnd, end)

                        else -> i = idEnd
                    }
                }

                else -> i++
            }
        }
    }

    private fun parsePublishCall(
        nameStart: Int,
        nameEnd: Int,
        limit: Int,
        vars: ScopedVariables,
        genericParams: Set<String>,
        ownerName: String,
    ): ParsedPublish? {
        var i = skipTriviaForward(text, nameEnd, limit)
        var mention: EventTypeMention? = null
        if (i + 1 < limit && text[i] == ':' && text[i + 1] == ':') {
            i = skipTriviaForward(text, i + 2, limit)
            if (i >= limit || text[i] != '<') return null
            val closeAngle = skipAngleBracket(i, limit) ?: return null
            val arg = firstTopLevelRange(i + 1, closeAngle - 1) ?: return null
            val trimmed = trimRange(arg.start, arg.end) ?: return null
            val typeName = normalizeEventTypeName(text.substring(trimmed.start, trimmed.end)) ?: return null
            if (typeName in genericParams ||
                containsGenericParameter(trimmed.start, trimmed.end, genericParams)
            ) {
                return null
            }
            mention = EventTypeMention(typeName, trimmed.start, trimmed.end)
            i = skipTriviaForward(text, closeAngle, limit)
        }
        if (i >= limit || text[i] != '(') return null
        val closeParen = matchingParen(text, i, limit) ?: return null
        if (mention == null) {
            val arg = firstTopLevelRange(i + 1, closeParen) ?: return null
            val inferred = inferExpressionType(arg.start, arg.end, vars, genericParams) ?: return null
            mention = EventTypeMention(inferred.typeName, inferred.start, inferred.end)
        }
        val site = EventPublishSite(
            eventType = mention.typeName,
            callOffset = nameStart,
            callName = text.substring(nameStart, nameEnd),
            eventTypeStart = mention.start,
            eventTypeEnd = mention.end,
            ownerName = ownerName,
        )
        return ParsedPublish(site, closeParen + 1)
    }

    private fun parseLet(
        letEnd: Int,
        limit: Int,
        vars: ScopedVariables,
        genericParams: Set<String>,
    ) {
        val patternStart = skipTriviaForward(text, letEnd, limit)
        if (patternStart >= limit) return

        var i = patternStart
        var parenDepth = 0
        var bracketDepth = 0
        var braceDepth = 0
        var equals = -1
        var statementEnd = -1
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

                text[i] == '=' && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0 -> {
                    val previous = if (i > patternStart) text[i - 1] else '\u0000'
                    val next = if (i + 1 < limit) text[i + 1] else '\u0000'
                    if (equals < 0 && previous !in "=!<>" && next != '=' && next != '>') equals = i
                    i++
                }

                text[i] == ';' && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0 -> {
                    statementEnd = i
                    break
                }

                else -> i++
            }
        }
        if (statementEnd < 0) return
        val patternEnd = if (equals >= 0) equals else statementEnd
        if (patternEnd <= patternStart) return

        val colon = findTopLevelColon(patternStart, patternEnd)
        val nameRange = if (colon >= 0) Range(patternStart, colon) else Range(patternStart, patternEnd)
        val trimmedName = trimRange(nameRange.start, nameRange.end) ?: return
        var name = text.substring(trimmedName.start, trimmedName.end)
        if (matchesWord(name, 0, name.length, "mut")) {
            name = name.substring(3).trim()
        }
        if (!isSimpleIdentifier(name) || name == "self") return
        val variable = name.removePrefix("r#")

        if (colon >= 0) {
            val typeRange = trimRange(colon + 1, patternEnd)
            val typeName = typeRange?.let {
                normalizeEventTypeName(text.substring(it.start, it.end))
            }
            if (typeRange != null &&
                typeName != null &&
                typeName !in genericParams &&
                !containsGenericParameter(typeRange.start, typeRange.end, genericParams)
            ) {
                vars.set(variable, typeName)
            } else {
                vars.set(variable, null)
            }
            return
        }
        if (equals >= 0) {
            val inferred = inferExpressionType(equals + 1, statementEnd, vars, genericParams)
            if (inferred != null && inferred.typeName !in genericParams) {
                vars.set(variable, inferred.typeName)
            } else {
                vars.set(variable, null)
            }
        } else {
            vars.set(variable, null)
        }
    }

    private fun inferExpressionType(
        start: Int,
        end: Int,
        vars: ScopedVariables,
        genericParams: Set<String>,
    ): InferredType? {
        var i = skipTriviaForward(text, start, end)
        while (i < end) {
            when {
                text[i] == '&' -> i = skipTriviaForward(text, i + 1, end)
                matchesWord(text, i, end, "mut") -> i = skipTriviaForward(text, i + 3, end)
                else -> break
            }
        }
        if (i >= end || !isIdentifierStart(text[i])) return null

        val pathStart = i
        val segments = ArrayList<PathSegment>()
        while (i < end) {
            if (!isIdentifierStart(text[i])) break
            val segStart = i
            val segEnd = identifierEnd(text, i, end)
            segments += PathSegment(text.substring(segStart, segEnd), segStart, segEnd)
            i = skipTriviaForward(text, segEnd, end)
            if (i < end && text[i] == '<') {
                val close = skipAngleBracket(i, end) ?: return null
                i = skipTriviaForward(text, close, end)
            }
            if (i + 1 < end && text[i] == ':' && text[i + 1] == ':') {
                i = skipTriviaForward(text, i + 2, end)
                if (i < end && text[i] == '<') {
                    val close = skipAngleBracket(i, end) ?: return null
                    i = skipTriviaForward(text, close, end)
                    if (i + 1 < end && text[i] == ':' && text[i + 1] == ':') {
                        i = skipTriviaForward(text, i + 2, end)
                        continue
                    }
                    break
                }
                if (i < end && isIdentifierStart(text[i])) continue
                break
            }
            break
        }
        if (segments.isEmpty()) return null

        val nextChar = if (i < end) text[i] else null
        if (segments.size == 1 && nextChar == null) {
            val segment = segments[0]
            val type = vars[segment.name] ?: return null
            if (type in genericParams) return null
            return InferredType(type, -1, -1)
        }
        if (nextChar != '(' && nextChar != '{') return null
        if (containsGenericParameter(pathStart, i, genericParams)) return null
        val candidate = segments.firstOrNull {
            it.name != "Self" && it.name.firstOrNull()?.isUpperCase() == true
        } ?: return null
        if (candidate.name in genericParams) return null
        return InferredType(candidate.name, pathStart, candidate.end)
    }

    private fun parseParams(start: Int, end: Int, genericParams: Set<String>): Map<String, String> {
        val params = LinkedHashMap<String, String>()
        for (range in topLevelRanges(start, end)) {
            var i = skipTriviaForward(text, range.start, range.end)
            while (i < range.end && text.startsWith("#[", i)) {
                val close = findAttributeEnd(text, i, range.end)
                if (close < 0) break
                i = skipTriviaForward(text, close + 1, range.end)
            }
            if (i >= range.end) continue
            if (matchesWord(text, i, range.end, "self")) continue
            val colon = findTopLevelColon(i, range.end)
            if (colon < 0) continue
            val nameRange = trimRange(i, colon) ?: continue
            var rawName = text.substring(nameRange.start, nameRange.end)
            if (matchesWord(rawName, 0, rawName.length, "mut")) {
                rawName = rawName.substring(3).trim()
            }
            if (!isSimpleIdentifier(rawName) || rawName == "self") continue
            val typeRange = trimRange(colon + 1, range.end) ?: continue
            val typeName = normalizeEventTypeName(text.substring(typeRange.start, typeRange.end)) ?: continue
            if (typeName in genericParams ||
                containsGenericParameter(typeRange.start, typeRange.end, genericParams)
            ) {
                continue
            }
            params[rawName.removePrefix("r#")] = typeName
        }
        return params
    }

    private fun parseGenericParamNames(start: Int, end: Int): Set<String> {
        val result = LinkedHashSet<String>()
        for (range in topLevelRanges(start, end)) {
            val trimmed = trimRange(range.start, range.end) ?: continue
            var i = trimmed.start
            if (text[i] == '\'') continue
            if (matchesWord(text, i, trimmed.end, "const")) continue
            if (!isIdentifierStart(text[i])) continue
            val idEnd = identifierEnd(text, i, trimmed.end)
            result += text.substring(i, idEnd)
        }
        return result
    }

    private fun findTopLevelMethodOffset(start: Int, end: Int, name: String): Int? {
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
                text.startsWith("#[", i) -> {
                    val close = findAttributeEnd(text, i, end)
                    i = if (close < 0) i + 2 else close + 1
                }

                isIdentifierStart(text[i]) -> {
                    val idEnd = identifierEnd(text, i, end)
                    val word = text.substring(i, idEnd)
                    val macroTree = macroTokenTreeStart(text, idEnd, end)
                    when {
                        word == "fn" -> {
                            var nameStart = skipTriviaForward(text, idEnd, end)
                            if (nameStart + 1 < end && text[nameStart] == 'r' && text[nameStart + 1] == '#') {
                                nameStart += 2
                            }
                            if (nameStart < end && isIdentifierStart(text[nameStart])) {
                                val nameEnd = identifierEnd(text, nameStart, end)
                                if (text.substring(nameStart, nameEnd) == name) return nameStart
                                val body = findMethodBodyStart(text, nameEnd, end)
                                i = when {
                                    body < 0 -> nameEnd
                                    text[body] == '{' -> skipBracedBlock(text, body, end)
                                    else -> body + 1
                                }
                            } else {
                                i = idEnd
                            }
                        }

                        macroTree >= 0 -> i = skipDelimited(text, macroTree, end)
                        else -> i = idEnd
                    }
                }

                else -> i++
            }
        }
        return null
    }

    private fun findTopLevelColon(start: Int, end: Int): Int {
        var i = start
        var parenDepth = 0
        var bracketDepth = 0
        var braceDepth = 0
        var angleDepth = 0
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

                text[i] == '<' -> {
                    angleDepth++
                    i++
                }

                text[i] == '>' -> {
                    if (angleDepth > 0 && (i == start || text[i - 1] != '-')) angleDepth--
                    i++
                }

                text[i] == ':' -> {
                    if (i + 1 < end && text[i + 1] == ':') {
                        i += 2
                    } else if (parenDepth == 0 && bracketDepth == 0 &&
                        braceDepth == 0 && angleDepth == 0
                    ) {
                        return i
                    } else {
                        i++
                    }
                }

                else -> i++
            }
        }
        return -1
    }

    private fun topLevelRanges(start: Int, end: Int): List<Range> {
        val ranges = ArrayList<Range>()
        var segmentStart = start
        var i = start
        var parenDepth = 0
        var bracketDepth = 0
        var braceDepth = 0
        var angleDepth = 0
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

                text[i] == '<' -> {
                    angleDepth++
                    i++
                }

                text[i] == '>' -> {
                    if (angleDepth > 0 && (i == start || text[i - 1] != '-')) angleDepth--
                    i++
                }

                text[i] == ',' && parenDepth == 0 && bracketDepth == 0 &&
                    braceDepth == 0 && angleDepth == 0 -> {
                    ranges += Range(segmentStart, i)
                    i++
                    segmentStart = i
                }

                else -> i++
            }
        }
        ranges += Range(segmentStart, end)
        return ranges
    }

    private fun firstTopLevelRange(start: Int, end: Int): Range? {
        if (start >= end) return null
        val first = topLevelRanges(start, end).firstOrNull() ?: return null
        return if (first.start < first.end) first else null
    }

    private fun skipAngleBracket(start: Int, limit: Int): Int? {
        var depth = 0
        var i = start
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
                    depth++
                    i++
                }

                text[i] == '>' -> {
                    if (i > start && text[i - 1] == '-') {
                        i++
                        continue
                    }
                    depth--
                    i++
                    if (depth == 0) return i
                }

                else -> i++
            }
        }
        return null
    }

    private fun containsGenericParameter(start: Int, end: Int, genericParams: Set<String>): Boolean {
        if (genericParams.isEmpty()) return false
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
                isIdentifierStart(text[i]) -> {
                    val idEnd = identifierEnd(text, i, end)
                    if (text.substring(i, idEnd) in genericParams) return true
                    i = idEnd
                }

                else -> i++
            }
        }
        return false
    }

    private fun trimRange(start: Int, end: Int): Range? {
        val s = skipTriviaForward(text, start, end)
        if (s >= end) return null
        var lastEnd = s
        var i = s
        while (i < end) {
            if (text[i] == 'r' || text[i] == 'b' || text[i] == 'c') {
                val rawEnd = rawStringEnd(text, i, end)
                if (rawEnd != null) {
                    lastEnd = rawEnd
                    i = rawEnd
                    continue
                }
            }
            when {
                text[i].isWhitespace() -> i++
                text.startsWith("//", i) -> i = skipLineComment(text, i, end)
                text.startsWith("/*", i) -> i = skipBlockComment(text, i, end)
                text[i] == '"' -> {
                    val next = skipDoubleQuoted(text, i, end).coerceAtMost(end).coerceAtLeast(i + 1)
                    lastEnd = next
                    i = next
                }

                text[i] == '\'' -> {
                    val next = skipCharOrLifetime(text, i, end).coerceAtLeast(i + 1).coerceAtMost(end)
                    lastEnd = next
                    i = next
                }

                else -> {
                    lastEnd = i + 1
                    i++
                }
            }
        }
        return if (lastEnd > s) Range(s, lastEnd) else null
    }

    private fun shortTypeNameOffset(start: Int, end: Int, typeName: String): Int {
        if (end <= start) return skipTriviaForward(text, start, end)
        val index = text.lastIndexOf(typeName, end - 1)
        return if (index >= start && index + typeName.length <= end) {
            index
        } else {
            skipTriviaForward(text, start, end)
        }
    }

    private fun isSimpleIdentifier(raw: String): Boolean {
        val value = raw.trim().removePrefix("r#")
        if (value.isEmpty() || !isIdentifierStart(value[0])) return false
        for (index in 1 until value.length) {
            if (!isIdentifierPart(value[index])) return false
        }
        return true
    }

    private fun stripComments(raw: String): String {
        if (!raw.contains("//") && !raw.contains("/*")) return raw
        val builder = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] == 'r' || raw[i] == 'b' || raw[i] == 'c') {
                val rawEnd = rawStringEnd(raw, i, raw.length)
                if (rawEnd != null) {
                    builder.append(raw, i, rawEnd)
                    i = rawEnd
                    continue
                }
            }
            when {
                raw.startsWith("//", i) -> {
                    builder.append(' ')
                    val newline = raw.indexOf('\n', i + 2)
                    i = if (newline < 0) raw.length else newline + 1
                }

                raw.startsWith("/*", i) -> {
                    builder.append(' ')
                    i = skipBlockComment(raw, i, raw.length)
                }

                raw[i] == '"' -> {
                    val end = skipDoubleQuoted(raw, i, raw.length).coerceAtMost(raw.length).coerceAtLeast(i + 1)
                    builder.append(raw, i, end)
                    i = end
                }

                raw[i] == '\'' -> {
                    val end = skipCharOrLifetime(raw, i, raw.length).coerceAtLeast(i + 1).coerceAtMost(raw.length)
                    builder.append(raw, i, end)
                    i = end
                }

                else -> {
                    builder.append(raw[i])
                    i++
                }
            }
        }
        return builder.toString()
    }

    private fun normalizeEventTypeName(raw: String): String? {
        var value = stripComments(raw).trim()
        if (value.isEmpty()) return null
        while (value.isNotEmpty()) {
            when {
                value.startsWith("&") -> value = value.substring(1).trimStart()
                matchesWord(value, 0, value.length, "mut") -> value = value.substring(3).trimStart()
                value.startsWith("'") -> {
                    if (value.length < 2 || !isIdentifierStart(value[1])) return null
                    var j = 2
                    while (j < value.length && isIdentifierPart(value[j])) j++
                    value = value.substring(j).trimStart()
                }

                else -> break
            }
        }
        if (value.isEmpty()) return null
        val generic = value.indexOf('<')
        if (generic >= 0) value = value.substring(0, generic).trim()
        if (value.isEmpty()) return null

        val segments = ArrayList<String>()
        var i = 0
        while (i < value.length) {
            while (i < value.length && value[i].isWhitespace()) i++
            if (i >= value.length || !isIdentifierStart(value[i])) return null
            val end = identifierEnd(value, i, value.length)
            segments += value.substring(i, end)
            i = end
            while (i < value.length && value[i].isWhitespace()) i++
            if (i >= value.length) break
            if (i + 1 < value.length && value[i] == ':' && value[i + 1] == ':') {
                i += 2
                continue
            }
            return null
        }
        if (segments.isEmpty()) return null
        val short = segments.last()
        if (short in DISALLOWED_TYPE_NAMES) return null
        return short
    }

    private companion object {
        val CLEARING_KEYWORDS = setOf(
            "enum", "trait", "union", "mod", "use", "const", "static", "type", "let",
        )

        val DISALLOWED_TYPE_NAMES = setOf(
            "Self", "self", "super", "crate", "dyn", "impl", "fn", "mut", "ref", "for", "where",
        )
    }
}
