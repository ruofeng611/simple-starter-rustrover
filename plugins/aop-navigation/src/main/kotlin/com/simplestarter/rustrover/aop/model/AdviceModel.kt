package com.simplestarter.rustrover.aop.model

import com.simplestarter.rustrover.core.base.model.TraitImpl

/** `#[aspect]` 的 advice 形态：`typed` 读取参数与返回值，`simple` 只有 before/after。 */
enum class AspectMode { TYPED, SIMPLE }

/** 一处 advice 类型引用：`#[aspect(advice = [...])]` 列表项或 `#[advise(...)]` 参数。 */
data class AdviceMention(
    val typeName: String,
    val start: Int,
    val end: Int,
    val mode: AspectMode,
)

/** 一个 advice 类型列表的可编辑区间 [start, end)；空列表时 start == end。 */
data class AdviceList(
    val start: Int,
    val end: Int,
    val mode: AspectMode,
    val mentions: List<AdviceMention>,
)

/** `#[aspect]` impl 内被代理的方法及其生效的 advice 类型（impl 级 + 方法级）。 */
data class ProxiedMethod(
    val methodName: String,
    val nameOffset: Int,
    val mode: AspectMode,
    val adviceTypeNames: List<String>,
)

/** `impl Around / impl SimpleAspect for Type` 的声明与实现方法位置。 */
data class AdviceImpl(
    val typeName: String,
    val traitName: String,
    val declarationOffset: Int,
    val methodOffsets: Map<String, Int>,
)

/** 单文件的 AOP 解析结果。 */
data class AdviceSource(
    /** 带 `#[aspect]` 代理的类型：不能按具体类型注入，仍可按 trait 解析。 */
    val aspectTypes: Set<String> = emptySet(),
    /** `#[aspect]` impl 贡献的 trait 实现。 */
    val traitImpls: List<TraitImpl> = emptyList(),
    /** `#[aspect(advice = [...])]` 与 `#[advise(...)]` 中的 advice 类型列表。 */
    val adviceLists: List<AdviceList> = emptyList(),
    /** 源码中的 `impl Around / impl SimpleAspect` 声明与实现方法。 */
    val adviceImpls: List<AdviceImpl> = emptyList(),
    /** `#[aspect]` impl 内被代理的方法及其生效的 advice 类型。 */
    val proxiedMethods: List<ProxiedMethod> = emptyList(),
)

/** 一个 advice 实现的结构摘要；具体偏移在查询时从当前文件片段解析。 */
data class AdviceImplSummary(
    val filePath: String,
    val typeName: String,
    val traitName: String,
    val methodNames: Set<String>,
    val index: Int,
)

/** 单文件贡献给项目级注册表的 AOP 片段，只保留跨文件聚合需要的数据。 */
data class AdviceRegistryFragment(
    val aspectTypes: Set<String>,
    val traitImpls: List<TraitImpl>,
    val adviceImpls: List<AdviceImpl>,
)

/** 项目级 AOP 快照，由各文件的 [AdviceRegistryFragment] 聚合得到。 */
data class AdviceSnapshot(
    val aspectTypes: Set<String> = emptySet(),
    val traitImpls: List<TraitImpl> = emptyList(),
    val adviceTraitImpls: Map<String, Set<String>> = emptyMap(),
    val adviceImpls: List<AdviceImplSummary> = emptyList(),
)
