package com.simplestarter.rustrover.core.config.resolve

import com.simplestarter.rustrover.core.base.model.RustField
import com.simplestarter.rustrover.core.base.model.RustStruct
import com.simplestarter.rustrover.core.base.model.RustTypeShape

/** 反向定位结果：字段为 null 表示落在结构体声明本身。 */
data class ConfigStructTarget(val struct: RustStruct, val rustField: RustField?) {
    val display: String
        get() = rustField?.let { "${struct.name}.${it.name}" } ?: struct.name
}

/**
 * 把 TOML 点分路径解析到 `#[configuration]` 结构体或字段。
 *
 * 前缀取最长匹配；`HashMap` 的动态键不参与字段匹配，而是继续用值类型向下解析，
 * 这样 `cron.jobs.<任务名>.every` 能落到 `JobConfig.every`，而
 * `cron.jobs.<任务名>` 落到 `CronConfig.jobs`。
 */
object ConfigStructResolver {

    fun resolve(
        path: String,
        configs: List<RustStruct>,
        structsByName: Map<String, RustStruct>,
    ): List<ConfigStructTarget> {
        val matched = matchLongestPrefix(path, configs)
        if (matched.isEmpty()) return emptyList()
        return matched.flatMap { resolveWithin(path, it, structsByName) }
    }

    internal fun matchLongestPrefix(path: String, configs: List<RustStruct>): List<RustStruct> {
        val matched = configs.filter { config ->
            val prefix = config.configurationPrefix ?: return@filter false
            prefix.isNotEmpty() && (path == prefix || path.startsWith("$prefix."))
        }
        if (matched.isEmpty()) return emptyList()
        val longest = matched.maxOf { it.configurationPrefix!!.length }
        return matched.filter { it.configurationPrefix!!.length == longest }
    }

    private fun resolveWithin(
        path: String,
        config: RustStruct,
        structsByName: Map<String, RustStruct>,
    ): List<ConfigStructTarget> {
        val prefix = config.configurationPrefix ?: return emptyList()
        val rest = path.removePrefix(prefix).removePrefix(".")
        if (rest.isEmpty()) return listOf(ConfigStructTarget(config, null))
        return resolveFromStruct(
            config,
            rest.split('.'),
            0,
            structsByName,
            last = null,
            visited = HashSet(),
        )
    }

    private fun resolveFromStruct(
        struct: RustStruct,
        segments: List<String>,
        index: Int,
        structsByName: Map<String, RustStruct>,
        last: ConfigStructTarget?,
        visited: MutableSet<String>,
    ): List<ConfigStructTarget> {
        if (index >= segments.size) return fallback(last)
        if (!visited.add(struct.name)) return fallback(last)

        val field = struct.fields.firstOrNull { it.name == segments[index] } ?: return fallback(last)
        val target = ConfigStructTarget(struct, field)
        if (index == segments.lastIndex) return listOf(target)
        return resolveFromShape(field.shape, segments, index + 1, structsByName, target, visited)
    }

    private fun resolveFromShape(
        shape: RustTypeShape,
        segments: List<String>,
        index: Int,
        structsByName: Map<String, RustStruct>,
        last: ConfigStructTarget?,
        visited: MutableSet<String>,
    ): List<ConfigStructTarget> = when (shape) {
        is RustTypeShape.Optional ->
            shape.inner?.let { resolveFromShape(it, segments, index, structsByName, last, visited) }
                ?: fallback(last)

        is RustTypeShape.Sequence ->
            shape.inner?.let { resolveFromShape(it, segments, index, structsByName, last, visited) }
                ?: fallback(last)

        is RustTypeShape.Named ->
            structsByName[shape.name]?.let {
                resolveFromStruct(it, segments, index, structsByName, last, visited)
            } ?: fallback(last)

        is RustTypeShape.MapValue -> when {
            // 当前段是 map 的键；键就是最后一段时停在 map 字段本身
            index >= segments.size -> fallback(last)
            index == segments.lastIndex -> fallback(last)
            else -> shape.value?.let {
                resolveFromShape(it, segments, index + 1, structsByName, last, visited)
            } ?: fallback(last)
        }

        RustTypeShape.Unknown -> fallback(last)
    }

    private fun fallback(last: ConfigStructTarget?): List<ConfigStructTarget> =
        if (last == null) emptyList() else listOf(last)
}
