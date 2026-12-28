package com.simplestarter.rustrover.core.base.model

enum class RegistrationKind { COMPONENT, PROVIDER, CONFIGURATION }

/** 注册条件的静态近似；无法静态判定的条件统一记为 [Unknown]。 */
sealed interface ConditionSpec {
    data object Unconditional : ConditionSpec

    data class MissingType(val typeName: String) : ConditionSpec

    data class MissingTrait(val traitName: String) : ConditionSpec

    data object Unknown : ConditionSpec
}

/** 一个可被注入的注册项：组件名、具体类型名与声明偏移。 */
data class ComponentRegistration(
    val typeName: String,
    val name: String,
    val primary: Boolean,
    val kind: RegistrationKind,
    val declarationOffset: Int,
    /** 声明处标识符长度对应的文本（provider 为函数名，其余为类型名）。 */
    val declarationName: String = typeName,
    val condition: ConditionSpec = ConditionSpec.Unconditional,
)

/** `#[injectable] impl Trait for Type` 建立的 trait → 实现类型映射。 */
data class TraitImpl(val typeName: String, val traitName: String)

/** `#[inject]` 字段或 provider 函数参数。 */
data class InjectionSite(
    val ownerName: String,
    val fieldName: String,
    val nameOffset: Int,
    val attributeStart: Int,
    val attributeEnd: Int,
    val type: String,
    val requestedName: String?,
    val nameStart: Int = -1,
    val nameEnd: Int = -1,
)

data class InjectionSource(
    val registrations: List<ComponentRegistration>,
    val traitImpls: List<TraitImpl>,
    val sites: List<InjectionSite>,
)
