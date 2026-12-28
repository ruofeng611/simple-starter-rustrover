package com.simplestarter.rustrover.core.config.completion

import com.simplestarter.rustrover.core.base.model.RustField
import com.simplestarter.rustrover.core.base.model.RustStruct
import com.simplestarter.rustrover.core.base.model.RustTypeShape
import com.simplestarter.rustrover.core.config.resolve.ConfigStructResolver

/**
 * 按 TOML 表路径找出可补全的字段。
 *
 * 表落在动态 map 键上时（如 `[cron.jobs.<任务名>]`）继续下钻到值类型；
 * map 字段自身的表头（`[cron.jobs]`）只允许输入动态键，不补全值类型字段。
 * 同一前缀命中多个结构体时合并字段并按名字去重。
 */
object ConfigCompletionFields {

    fun fieldsFor(
        tablePath: List<String>,
        configs: List<RustStruct>,
        structsByName: Map<String, RustStruct>,
    ): List<RustField> {
        val path = tablePath.joinToString(".")
        val matched = ConfigStructResolver.matchLongestPrefix(path, configs)
        if (matched.isEmpty()) return emptyList()
        val fields = LinkedHashMap<String, RustField>()
        for (config in matched) {
            for (item in fieldsForConfig(path, config, structsByName)) fields.putIfAbsent(item.name, item)
        }
        return fields.values.toList()
    }

    private fun fieldsForConfig(
        path: String,
        config: RustStruct,
        structsByName: Map<String, RustStruct>,
    ): List<RustField> {
        val prefix = config.configurationPrefix ?: return emptyList()
        val rest = path.removePrefix(prefix).removePrefix(".")
        val segments = if (rest.isEmpty()) emptyList() else rest.split('.')
        var shape: RustTypeShape = RustTypeShape.Named(config.name)
        var index = 0
        while (true) {
            shape = unwrapOptional(shape)
            when (shape) {
                is RustTypeShape.Named -> {
                    val struct = structsByName[shape.name] ?: return emptyList()
                    if (index >= segments.size) return struct.fields
                    val field = struct.fields.firstOrNull { it.name == segments[index] } ?: return emptyList()
                    shape = field.shape
                    index++
                }

                is RustTypeShape.MapValue -> {
                    // 停在 map 字段表头时下一段是动态键，不能补全值类型字段
                    if (index >= segments.size) return emptyList()
                    index++
                    shape = shape.value ?: return emptyList()
                }

                is RustTypeShape.Sequence -> {
                    shape = shape.inner ?: return emptyList()
                }

                is RustTypeShape.Optional -> {
                    shape = shape.inner ?: return emptyList()
                }

                RustTypeShape.Unknown -> return emptyList()
            }
        }
    }

    private fun unwrapOptional(shape: RustTypeShape): RustTypeShape {
        var current = shape
        while (current is RustTypeShape.Optional) {
            current = current.inner ?: return RustTypeShape.Unknown
        }
        return current
    }
}
