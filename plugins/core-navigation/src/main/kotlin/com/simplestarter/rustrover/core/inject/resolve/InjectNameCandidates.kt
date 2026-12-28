package com.simplestarter.rustrover.core.inject.resolve

import com.simplestarter.rustrover.core.base.model.ComponentRegistration

/**
 * `#[inject(name = "…")]` 可选的组件名。
 *
 * 与容器按名解析的口径一致：trait 注入按 trait 实现过滤，具体类型注入按类型过滤；
 * `Vec<Arc<dyn T>>` 与无法解析的形态不参与按名匹配。
 */
object InjectNameCandidates {

    fun forKind(
        kind: InjectKind,
        registrations: List<ComponentRegistration>,
        traitImpls: Map<String, Set<String>>,
        excludedConcreteTypes: Set<String> = emptySet(),
    ): List<ComponentRegistration> {
        val available = InjectionResolver.availableRegistrations(registrations, traitImpls)
        return when (kind) {
            is InjectKind.Trait ->
                available.filter { traitImpls[it.typeName]?.contains(kind.traitName) == true }

            is InjectKind.Concrete ->
                available.filter { it.typeName == kind.typeName && it.typeName !in excludedConcreteTypes }

            is InjectKind.AllOfTrait, InjectKind.Unsupported -> emptyList()
        }.distinctBy { it.name }.sortedBy { it.name }
    }
}
