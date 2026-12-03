package com.simplestarter.rustrover.core.config.completion

import com.simplestarter.rustrover.core.config.rust.ConfigStructResolver
import com.simplestarter.rustrover.core.config.rust.RustField
import com.simplestarter.rustrover.core.config.rust.RustStruct
import com.simplestarter.rustrover.core.config.rust.RustTypeShape

/**
 * 按 TOML 表路径找出可补全的字段。
 *
 * 表落在动态 map 键上时（如 `[cron.jobs.<任务名>]`）继续下钻到值类型；
 * 同一前缀命中多个结构体时合并字段并按名字去重。
 */
object ConfigCompletionFields {

    fun fieldsFor(
        tablePath: List<String>,
        configs: List<RustStruct>,
        structsByName: Map<String, RustStruct>,
    ): List<RustField> {
        val targets = ConfigStructResolver.resolve(tablePath.joinToString("."), configs, structsByName)
        val fields = LinkedHashMap<String, RustField>()
        for (target in targets) {
            val field = target.rustField
            val container = if (field == null) target.struct else structOf(field.shape, structsByName) ?: continue
            for (item in container.fields) fields.putIfAbsent(item.name, item)
        }
        return fields.values.toList()
    }

    private fun structOf(shape: RustTypeShape, structsByName: Map<String, RustStruct>): RustStruct? =
        when (shape) {
            is RustTypeShape.Named -> structsByName[shape.name]
            is RustTypeShape.Optional -> shape.inner?.let { structOf(it, structsByName) }
            is RustTypeShape.Sequence -> shape.inner?.let { structOf(it, structsByName) }
            is RustTypeShape.MapValue -> shape.value?.let { structOf(it, structsByName) }
            RustTypeShape.Unknown -> null
        }
}
