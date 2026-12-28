package com.simplestarter.rustrover.core.config.completion

import com.simplestarter.rustrover.core.base.parse.normalizeLineSeparators
import com.simplestarter.rustrover.core.config.text.TomlKeyKind
import com.simplestarter.rustrover.core.config.text.TomlKeys

/** 光标处可补全的键名上下文。 */
data class TomlCompletionContext(
    val tablePath: List<String>,
    val typedPrefix: String,
    val existingKeys: Set<String>,
)

/**
 * 判断光标是否位于可写键名的位置。
 *
 * 只接受"空行或仅含字段名"的行：出现 `=`、引号、方括号、注释符等
 * 说明光标已经进入值或表头，不再补全键名。
 */
object TomlCompletionContexts {

    fun find(rawText: String, rawOffset: Int): TomlCompletionContext? {
        if (rawOffset < 0 || rawOffset > rawText.length) return null
        val (text, offset) = normalizeWithOffset(rawText, rawOffset)
        val lineStart = text.lastIndexOf('\n', offset - 1) + 1
        val head = text.substring(lineStart, offset)
        if (head.any { it in FORBIDDEN_CHARS }) return null
        val typedPrefix = head.trim()
        if (typedPrefix.any { !isKeyChar(it) }) return null

        val scan = TomlKeys.scan(text)
        if (lineStart in scan.continuationLineStarts) return null
        val entries = scan.entries
        val tableIndex = entries.indexOfLast { it.kind == TomlKeyKind.TABLE && it.offset < lineStart }
        if (tableIndex < 0) return null
        val table = entries[tableIndex]
        val blockEnd = entries.subList(tableIndex + 1, entries.size)
            .firstOrNull { it.kind == TomlKeyKind.TABLE }
            ?.offset
            ?: text.length
        val tablePrefix = table.path + "."
        val existingKeys = entries.asSequence()
            .filter {
                it.kind == TomlKeyKind.KEY &&
                    it.offset > table.offset &&
                    it.offset < blockEnd &&
                    it.path.startsWith(tablePrefix)
            }
            .map { it.path.substring(tablePrefix.length).substringBefore('.') }
            .filter { it.isNotEmpty() }
            .toSet()
        return TomlCompletionContext(table.path.split('.'), typedPrefix, existingKeys)
    }

    private fun normalizeWithOffset(raw: String, offset: Int): Pair<String, Int> {
        val bounded = offset.coerceIn(0, raw.length)
        if (raw.indexOf('\r') < 0) return raw to bounded
        val normalized = normalizeLineSeparators(raw)
        var rawIndex = 0
        var normalizedIndex = 0
        while (rawIndex < bounded) {
            if (raw[rawIndex] == '\r') {
                if (rawIndex + 1 < raw.length && raw[rawIndex + 1] == '\n') {
                    if (rawIndex + 2 <= bounded) {
                        rawIndex += 2
                        normalizedIndex += 1
                    } else {
                        rawIndex = bounded
                        break
                    }
                } else {
                    rawIndex += 1
                    normalizedIndex += 1
                }
            } else {
                rawIndex += 1
                normalizedIndex += 1
            }
        }
        return normalized to normalizedIndex.coerceIn(0, normalized.length)
    }

    private fun isKeyChar(char: Char): Boolean = char == '_' || char.isLetterOrDigit()

    private val FORBIDDEN_CHARS = charArrayOf('=', '"', '\'', '[', ']', '{', '}', '#', ',', '.')
}
