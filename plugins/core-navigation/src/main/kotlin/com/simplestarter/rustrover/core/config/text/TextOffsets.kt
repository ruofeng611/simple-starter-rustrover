package com.simplestarter.rustrover.core.config.text

/**
 * 把换行统一成 `\n`。
 *
 * 编辑器 Document 加载文件时会把 CRLF/CR 归一成 LF，而 [com.intellij.openapi.vfs.VfsUtilCore.loadText]
 * 保留原始换行；基于文本计算的文件偏移必须先归一，否则行数越多偏差越大。
 */
internal fun normalizeLineSeparators(text: String): String {
    if (text.indexOf('\r') < 0) return text
    return text.replace("\r\n", "\n").replace('\r', '\n')
}
