package com.simplestarter.rustrover.aop.parse

import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.simplestarter.rustrover.aop.model.AdviceSource

/**
 * 编辑器侧按文件缓存单文件 AOP 解析结果。
 *
 * 统一注册表只保存聚合所需的精简片段；跳转、补全与图标使用的完整
 * [AdviceSource]（含列表区间与被代理方法）由这里按文件复用，缓存命中由
 * 文档修订戳与文本长度/哈希判定，不保留整份源码文本。
 */
@Service(Service.Level.PROJECT)
class AdviceLocalParseService {

    private class Entry(
        val stamp: Long,
        val length: Int,
        val hash: Int,
        val source: AdviceSource,
    )

    private val cache = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > MAX_ENTRIES
    }

    @Synchronized
    fun parse(file: VirtualFile, text: String): AdviceSource {
        val key = FileUtil.toSystemIndependentName(file.path)
        val stamp = FileDocumentManager.getInstance().getCachedDocument(file)?.modificationStamp
            ?: file.modificationStamp
        val length = text.length
        val hash = text.hashCode()
        val cached = cache[key]
        if (cached != null && cached.stamp == stamp && cached.length == length && cached.hash == hash) {
            return cached.source
        }
        val parsed = RustAdviceParser.parse(text)
        cache[key] = Entry(stamp, length, hash, parsed)
        return parsed
    }

    private companion object {
        private const val MAX_ENTRIES = 16
    }
}
