package com.simplestarter.rustrover.core.base.macro

import com.simplestarter.rustrover.core.base.parse.stringLiteral

/** 属性中承载字符串的实参位置。 */
sealed interface AttributeArgumentKind {
    data object Positional : AttributeArgumentKind

    data class Named(val name: String) : AttributeArgumentKind

    data object Other : AttributeArgumentKind
}

/** 一条属性路径规则：哪些实参位置表示配置路径，以及跳转时表/键谁优先。 */
internal data class ConfigPathAttributeRule(
    val attributeName: String,
    val acceptPositional: Boolean,
    val acceptedNamedArguments: Set<String>,
    val preferTable: Boolean,
) {
    fun accepts(argument: AttributeArgumentKind): Boolean = when (argument) {
        AttributeArgumentKind.Positional -> acceptPositional
        is AttributeArgumentKind.Named -> argument.name in acceptedNamedArguments
        AttributeArgumentKind.Other -> false
    }

    /** 按规则从属性实参中取出配置路径：接受的具名参数优先，其次首个位置参数。 */
    fun extractPath(attribute: MacroAttribute): String? {
        var positional: String? = null
        var named: String? = null
        for ((key, value) in attributeArguments(attribute.args)) {
            val kind = if (key == null) AttributeArgumentKind.Positional else AttributeArgumentKind.Named(key)
            if (!accepts(kind)) continue
            val path = stringLiteral(value) ?: continue
            if (key == null) {
                if (positional == null) positional = path
            } else if (named == null) {
                named = path
            }
        }
        return named ?: positional
    }
}

/** 配置路径属性规则登记处；新增带配置路径参数的属性时在此追加规则。 */
internal object ConfigPathAttributeRegistry {

    val rules: List<ConfigPathAttributeRule> = listOf(
        ConfigPathAttributeRule(
            attributeName = MacroAttributes.CONFIGURATION,
            acceptPositional = true,
            acceptedNamedArguments = setOf("prefix"),
            preferTable = true,
        ),
        ConfigPathAttributeRule(
            attributeName = MacroAttributes.VALUE,
            acceptPositional = true,
            acceptedNamedArguments = setOf("path"),
            preferTable = false,
        ),
    )

    private val rulesByName: Map<String, ConfigPathAttributeRule> =
        rules.associateBy { it.attributeName }

    fun rule(attributeName: String): ConfigPathAttributeRule? = rulesByName[attributeName]

    fun pathIn(attribute: MacroAttribute): String? =
        rule(attribute.name)?.extractPath(attribute)
}
