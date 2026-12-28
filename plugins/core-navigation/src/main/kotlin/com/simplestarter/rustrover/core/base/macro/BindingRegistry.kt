package com.simplestarter.rustrover.core.base.macro

import com.simplestarter.rustrover.core.base.parse.skipDoubleQuoted
import com.simplestarter.rustrover.core.base.parse.stringLiteral

/** 字段/参数上的显式绑定标记，对应框架 `ExplicitBinding`。 */
sealed interface ExplicitBinding {
    data object None : ExplicitBinding

    data class Container(
        val requestedName: String?,
        val nameStart: Int,
        val nameEnd: Int,
        val attributeStart: Int,
        val attributeEnd: Int,
    ) : ExplicitBinding

    data class Config(val path: String?) : ExplicitBinding

    /** 重复或互相冲突的绑定标记；框架编译期会报错，插件不再视作注入点。 */
    data object Invalid : ExplicitBinding
}

/** 无显式绑定标记时的默认绑定策略。 */
enum class ImplicitBinding { CONTAINER, DEFAULT }

/** 单个字段/参数解析后的绑定结果。 */
sealed interface ResolvedBinding {
    data class Container(
        val requestedName: String?,
        val nameStart: Int = -1,
        val nameEnd: Int = -1,
        val attributeStart: Int = -1,
        val attributeEnd: Int = -1,
    ) : ResolvedBinding

    data class Config(val path: String?) : ResolvedBinding

    data object Default : ResolvedBinding

    data object Invalid : ResolvedBinding
}

/** 一个绑定属性的语法解析规则；新增绑定属性时实现并登记到 [BindingRegistry]。 */
internal interface BindingAttributeSpec {
    val attributeName: String

    fun parse(attribute: MacroAttribute): ExplicitBinding
}

internal object InjectBindingSpec : BindingAttributeSpec {
    override val attributeName: String = MacroAttributes.INJECT

    override fun parse(attribute: MacroAttribute): ExplicitBinding {
        val literal = injectNameLiteral(attribute.argsStart, attribute.args)
        return ExplicitBinding.Container(
            requestedName = injectName(attribute.args),
            nameStart = literal?.first ?: -1,
            nameEnd = literal?.second ?: -1,
            attributeStart = attribute.start,
            attributeEnd = attribute.end,
        )
    }
}

internal object ValueBindingSpec : BindingAttributeSpec {
    override val attributeName: String = MacroAttributes.VALUE

    override fun parse(attribute: MacroAttribute): ExplicitBinding {
        val path = attributeArguments(attribute.args)
            .firstOrNull { it.first == null || it.first == "path" }
            ?.second
            ?.let(::stringLiteral)
        return ExplicitBinding.Config(path)
    }
}

/**
 * 字段/参数绑定解析与解析后决策的注册表。
 *
 * 对应框架 `parse_and_strip_binding_attrs` 与 `resolve_binding` 的两段式设计：
 * 语法解析由 [BindingAttributeSpec] 负责，语义决策由 [resolve] 按显式标记和隐式策略统一给出。
 */
internal object BindingRegistry {

    private val specs: List<BindingAttributeSpec> = listOf(InjectBindingSpec, ValueBindingSpec)
    private val specsByName: Map<String, BindingAttributeSpec> = specs.associateBy { it.attributeName }

    fun parse(attributes: List<MacroAttribute>): ExplicitBinding {
        var binding: ExplicitBinding = ExplicitBinding.None
        for (attribute in attributes) {
            val spec = specsByName[attribute.name] ?: continue
            if (binding != ExplicitBinding.None) return ExplicitBinding.Invalid
            binding = spec.parse(attribute)
        }
        return binding
    }

    fun resolve(explicit: ExplicitBinding, implicit: ImplicitBinding): ResolvedBinding = when (explicit) {
        ExplicitBinding.None -> when (implicit) {
            ImplicitBinding.CONTAINER -> ResolvedBinding.Container(requestedName = null)
            ImplicitBinding.DEFAULT -> ResolvedBinding.Default
        }

        is ExplicitBinding.Container -> ResolvedBinding.Container(
            requestedName = explicit.requestedName,
            nameStart = explicit.nameStart,
            nameEnd = explicit.nameEnd,
            attributeStart = explicit.attributeStart,
            attributeEnd = explicit.attributeEnd,
        )

        is ExplicitBinding.Config -> ResolvedBinding.Config(explicit.path)
        ExplicitBinding.Invalid -> ResolvedBinding.Invalid
    }
}

private fun injectName(args: String): String? {
    for ((key, value) in attributeArguments(args)) {
        if (key == null || key == "name") {
            stringLiteral(value)?.let { return it }
        }
    }
    return null
}

/** 与 [injectName] 同口径定位名字字面量，返回内容区间 [start, endExclusive)，不含引号。 */
private fun injectNameLiteral(argsStart: Int, args: String): Pair<Int, Int>? {
    if (argsStart < 0) return null
    for ((segStart, segEnd) in splitTopLevelRanges(args)) {
        var s = segStart
        while (s < segEnd && args[s].isWhitespace()) s++
        val equals = topLevelEquals(args.substring(s, segEnd))
        val key = if (equals < 0) null else args.substring(s, s + equals).trim()
        if (key != null && key != "name") continue
        var v = if (equals < 0) s else s + equals + 1
        while (v < segEnd && args[v].isWhitespace()) v++
        if (v >= segEnd || args[v] != '"') continue
        val afterQuote = skipDoubleQuoted(args, v, segEnd).coerceAtMost(segEnd)
        val contentEnd = if (afterQuote > v + 1 && args[afterQuote - 1] == '"') afterQuote - 1 else afterQuote
        return (argsStart + v + 1) to (argsStart + contentEnd)
    }
    return null
}
