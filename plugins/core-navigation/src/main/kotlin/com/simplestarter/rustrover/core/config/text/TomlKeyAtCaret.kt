package com.simplestarter.rustrover.core.config.text

/** 光标处 TOML 条目的点分路径与类型（表头或键）。 */
data class TomlKeyRef(val path: String, val kind: TomlKeyKind)

/**
 * 在 TOML 文本中定位光标所在的表头或键。
 *
 * 复用 [TomlKeys] 的扫描结果，只在条目自身的字符范围内命中；
 * 光标落在值上时返回 null，避免误跳转。
 */
object TomlKeyAtCaret {

    fun find(text: String, offset: Int): TomlKeyRef? {
        if (text.isEmpty() || offset < 0 || offset > text.length) return null
        var found: TomlKeyEntry? = null
        for (entry in TomlKeys.parse(text)) {
            val end = entry.offset + entry.length
            if (offset in entry.offset..end && (found == null || entry.offset >= found.offset)) {
                found = entry
            }
        }
        return found?.let { TomlKeyRef(it.path, it.kind) }
    }
}
