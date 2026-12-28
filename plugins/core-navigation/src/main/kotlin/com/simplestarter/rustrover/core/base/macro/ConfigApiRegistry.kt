package com.simplestarter.rustrover.core.base.macro

/** 配置 API 函数名常量；规则表与结构体绑定解析共用。 */
internal object ConfigApiFunctions {
    const val GET_CONFIG_TO_STRUCT = "get_config_to_struct"
    const val GET_CONFIG_VALUE_BY_PATH = "get_config_value_by_path"
    const val ON_PROPERTY = "on_property"
    const val ON_PROPERTY_EQ = "on_property_eq"
}

/** 一条配置 API 调用规则：路径参数下标、表/键优先以及是否产生结构体前缀绑定。 */
internal data class ConfigApiRule(
    val functionName: String,
    val methodPathArgumentIndex: Int,
    val freePathArgumentIndex: Int,
    val preferTable: Boolean,
    val bindsConfigStruct: Boolean = false,
) {
    fun pathArgumentIndex(isMethod: Boolean): Int =
        if (isMethod) methodPathArgumentIndex else freePathArgumentIndex
}

/** 配置 API 调用规则登记处；新增带配置路径参数的 API 时在此追加规则。 */
internal object ConfigApiRegistry {

    val rules: List<ConfigApiRule> = listOf(
        ConfigApiRule(
            functionName = ConfigApiFunctions.GET_CONFIG_TO_STRUCT,
            methodPathArgumentIndex = 0,
            freePathArgumentIndex = 1,
            preferTable = true,
            bindsConfigStruct = true,
        ),
        ConfigApiRule(
            functionName = ConfigApiFunctions.GET_CONFIG_VALUE_BY_PATH,
            methodPathArgumentIndex = 0,
            freePathArgumentIndex = 1,
            preferTable = false,
        ),
        ConfigApiRule(
            functionName = ConfigApiFunctions.ON_PROPERTY,
            methodPathArgumentIndex = 0,
            freePathArgumentIndex = 0,
            preferTable = false,
        ),
        ConfigApiRule(
            functionName = ConfigApiFunctions.ON_PROPERTY_EQ,
            methodPathArgumentIndex = 0,
            freePathArgumentIndex = 0,
            preferTable = false,
        ),
    )

    private val rulesByName: Map<String, ConfigApiRule> =
        rules.associateBy { it.functionName }

    val structBindingRules: List<ConfigApiRule> =
        rules.filter { it.bindsConfigStruct }

    fun rule(functionName: String): ConfigApiRule? = rulesByName[functionName]
}
