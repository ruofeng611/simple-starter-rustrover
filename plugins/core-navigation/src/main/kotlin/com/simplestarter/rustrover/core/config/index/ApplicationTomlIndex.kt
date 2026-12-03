package com.simplestarter.rustrover.core.config.index

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.indexing.DataIndexer
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexExtension
import com.intellij.util.indexing.FileContent
import com.intellij.util.indexing.ID
import com.intellij.util.io.DataExternalizer
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.KeyDescriptor
import com.simplestarter.rustrover.core.config.text.TomlKeyKind
import com.simplestarter.rustrover.core.config.text.TomlKeys
import java.io.DataInput
import java.io.DataOutput

/** 某个 TOML 文件内、同一路径的所有出现位置。 */
data class KeyOccurrence(val kind: TomlKeyKind, val offset: Int, val length: Int)

data class KeyOccurrences(val occurrences: List<KeyOccurrence>)

/**
 * `application*.toml` 的键索引：key 为点分路径，value 为该文件内的出现位置。
 *
 * 使用平台索引而不是自建缓存，可直接获得增量更新与持久化；
 * 查询范围限定在项目内容根，避免命中依赖库中的同名文件。
 */
class ApplicationTomlIndex : FileBasedIndexExtension<String, KeyOccurrences>() {

    override fun getName(): ID<String, KeyOccurrences> = INDEX_ID

    override fun getIndexer(): DataIndexer<String, KeyOccurrences, FileContent> =
        object : DataIndexer<String, KeyOccurrences, FileContent> {
            override fun map(inputData: FileContent): Map<String, KeyOccurrences> {
                val entries = TomlKeys.parse(inputData.contentAsText.toString())
                if (entries.isEmpty()) return emptyMap()
                return entries.groupBy { it.path }.mapValues { (_, group) ->
                    KeyOccurrences(group.map { KeyOccurrence(it.kind, it.offset, it.length) })
                }
            }
        }

    override fun getKeyDescriptor(): KeyDescriptor<String> = EnumeratorStringDescriptor.INSTANCE

    override fun getValueExternalizer(): DataExternalizer<KeyOccurrences> = OccurrencesExternalizer

    override fun getVersion(): Int = 2

    override fun dependsOnFileContent(): Boolean = true

    override fun getInputFilter(): FileBasedIndex.InputFilter =
        FileBasedIndex.InputFilter { file -> isApplicationToml(file.name) }

    companion object {
        val INDEX_ID: ID<String, KeyOccurrences> = ID.create("simpleStarter.applicationToml")

        /** 与配置加载器一致：application.toml 与 application-{profile}.toml。 */
        fun isApplicationToml(fileName: String): Boolean = APPLICATION_TOML.matches(fileName)

        private val APPLICATION_TOML = Regex("""application(?:-[^/]+)?\.toml""")
    }
}

private object OccurrencesExternalizer : DataExternalizer<KeyOccurrences> {

    override fun save(out: DataOutput, value: KeyOccurrences) {
        out.writeInt(value.occurrences.size)
        for ((kind, offset, length) in value.occurrences) {
            out.writeByte(if (kind == TomlKeyKind.TABLE) 1 else 0)
            out.writeInt(offset)
            out.writeInt(length)
        }
    }

    override fun read(input: DataInput): KeyOccurrences {
        val size = input.readInt()
        val occurrences = ArrayList<KeyOccurrence>(size)
        repeat(size) {
            val kind = if (input.readByte().toInt() == 1) TomlKeyKind.TABLE else TomlKeyKind.KEY
            occurrences += KeyOccurrence(kind, input.readInt(), input.readInt())
        }
        return KeyOccurrences(occurrences)
    }
}

/** 命中位置：文件、条目类型与字符偏移。 */
data class ConfigKeyLocation(val file: VirtualFile, val kind: TomlKeyKind, val offset: Int)

/**
 * 按点分路径查询配置索引。
 *
 * 优先返回与调用语义匹配的目标（表或键）；没有匹配类型时回退到另一种，
 * 这样标量前缀（如 `#[configuration("logger")]` 实为表）仍能跳转。
 */
object ConfigKeyIndex {

    fun lookup(project: Project, path: String, preferTable: Boolean): List<ConfigKeyLocation> {
        val tables = ArrayList<ConfigKeyLocation>()
        val keys = ArrayList<ConfigKeyLocation>()

        val processor = FileBasedIndex.ValueProcessor<KeyOccurrences> { file, value ->
            for ((kind, offset) in value.occurrences) {
                val location = ConfigKeyLocation(file, kind, offset)
                if (kind == TomlKeyKind.TABLE) tables += location else keys += location
            }
            true
        }

        FileBasedIndex.getInstance().processValues(
            ApplicationTomlIndex.INDEX_ID,
            path,
            null,
            processor,
            GlobalSearchScope.projectScope(project),
        )

        val chosen = if (preferTable) tables.ifEmpty { keys } else keys.ifEmpty { tables }
        return chosen.sortedWith(
            compareBy({ it.file.name != BASE_FILE_NAME }, { it.file.path }, { it.offset }),
        )
    }

    private const val BASE_FILE_NAME = "application.toml"
}
