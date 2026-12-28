package com.simplestarter.rustrover.core.base.model

/** 字段类型的可解析形状；只关心能否继续向下定位，原始类型文本另行保留。 */
sealed interface RustTypeShape {
    data class Named(val name: String) : RustTypeShape

    data class Optional(val inner: RustTypeShape?) : RustTypeShape

    data class Sequence(val inner: RustTypeShape?) : RustTypeShape

    data class MapValue(val value: RustTypeShape?) : RustTypeShape

    data object Unknown : RustTypeShape
}

data class RustField(
    val name: String,
    val nameOffset: Int,
    val type: String,
    val shape: RustTypeShape,
)

data class RustStruct(
    val name: String,
    val nameOffset: Int,
    val fields: List<RustField>,
    val configurationPrefix: String?,
)

/**
 * `get_config_to_struct` 调用点给出的「配置前缀 → 结构体」绑定。
 *
 * 框架内建配置（`web`、`cron`、`app` 等）的结构体并不带 `#[configuration]`，
 * 前缀只出现在反序列化调用处，例如：
 * - `ctx.get_config_to_struct::<WebConfig>("web")`
 * - `let logger_config: LoggerConfig = get_config_to_struct(config, "logger")`
 */
data class ConfigStructBinding(val structName: String, val prefix: String)
