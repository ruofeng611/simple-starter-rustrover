package com.simplestarter.rustrover.core.config.completion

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

    fun find(text: String, offset: Int): TomlCompletionContext? {
        if (offset < 0 || offset > text.length) return null
        val lineStart = text.lastIndexOf('\n', offset - 1) + 1
        val head = text.substring(lineStart, offset)
        if (head.any { it in FORBIDDEN_CHARS }) return null
        val typedPrefix = head.trim()
        if (typedPrefix.any { !isKeyChar(it) }) return null

        val entries = TomlKeys.parse(text)
        val table = entries.lastOrNull { it.kind == TomlKeyKind.TABLE && it.offset < lineStart } ?: return null
        val tablePrefix = table.path + "."
        val existingKeys = entries.asSequence()
            .filter { it.kind == TomlKeyKind.KEY && it.path.startsWith(tablePrefix) }
            .map { it.path.substring(tablePrefix.length).substringBefore('.') }
            .filter { it.isNotEmpty() }
            .toSet()
        return TomlCompletionContext(table.path.split('.'), typedPrefix, existingKeys)
    }

    private fun isKeyChar(char: Char): Boolean = char == '_' || char.isLetterOrDigit()

    private val FORBIDDEN_CHARS = charArrayOf('=', '"', '\'', '[', ']', '{', '}', '#', ',', '.')
}
