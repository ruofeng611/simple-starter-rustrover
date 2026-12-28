package com.simplestarter.rustrover.core.base.api

import com.simplestarter.rustrover.core.base.model.TraitImpl
import com.intellij.openapi.extensions.ExtensionPointName

/** 其他插件向统一注册表贡献解析结果的扩展点契约。 */
interface RegistryFeature {

    /** 扩展标识；同一 ID 的解析片段在快照构建时聚合到一起。 */
    val id: String

    /** 源码粗筛；返回 false 时跳过 [parse]。 */
    fun mayHaveData(text: String): Boolean

    /** 解析单文件内容；返回 null 表示该文件没有本扩展的数据。 */
    fun parse(text: String): Any?

    /** 把同一项目内各文件的解析片段聚合成类型化快照。 */
    fun buildSnapshot(fragments: Map<String, Any>): Any? = null

    /** 扩展对核心注入解析的补充规则。 */
    fun injectionRules(snapshot: Any?): InjectionRules = InjectionRules.NONE

    /**
     * 返回解析片段的结构签名（忽略偏移等位置数据）。
     *
     * 结构签名不变化时，[ProjectRegistry] 会复用未受位置影响的扩展快照。
     */
    fun structuralKey(fragment: Any): Any? = fragment

    /** 扩展快照是否包含文件内偏移；为 false 时可在纯位置变化后复用快照。 */
    val snapshotDependsOnOffsets: Boolean get() = true

    companion object {
        val EP_NAME: ExtensionPointName<RegistryFeature> =
            ExtensionPointName.create("com.simplestarter.rustrover.core.registryFeature")
    }
}

/** 扩展贡献给核心注入索引的通用规则。 */
data class InjectionRules(
    /** 额外计入 trait → 实现类型映射的 trait 实现。 */
    val traitImpls: List<TraitImpl> = emptyList(),
    /** 不能按具体类型注入或作为按名候选的类型；仍可按其 trait 解析。 */
    val excludedConcreteTypes: Set<String> = emptySet(),
) {
    companion object {
        val NONE = InjectionRules()
    }
}
