package com.simplestarter.rustrover.aop.resolve

import com.simplestarter.rustrover.aop.AspectMacros
import com.simplestarter.rustrover.aop.model.AdviceMention
import com.simplestarter.rustrover.aop.model.AspectMode
import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.resolve.InjectionResolver

/** 可作为 advice 类型补全的候选组件类型名。 */
data class AdviceCandidate(val typeName: String)

/**
 * AOP advice 类型解析。
 *
 * 框架按具体类型通过 `get_component_by_type::<A>()` 解析 advice，组件名不参与匹配；
 * 强类型切面要求类型实现 `Around`，轻量切面要求实现 `SimpleAspect`。
 */
object AdviceResolver {

    fun traitFor(mode: AspectMode): String = when (mode) {
        AspectMode.TYPED -> AspectMacros.AROUND
        AspectMode.SIMPLE -> AspectMacros.SIMPLE_ASPECT
    }

    fun resolve(
        mention: AdviceMention,
        registrations: List<ComponentRegistration>,
        traitImpls: Map<String, Set<String>>,
        adviceTraitImpls: Map<String, Set<String>>,
    ): List<ComponentRegistration> {
        val traitName = traitFor(mention.mode)
        return InjectionResolver.availableRegistrations(registrations, traitImpls)
            .filter {
                it.typeName == mention.typeName &&
                    adviceTraitImpls[it.typeName]?.contains(traitName) == true
            }
    }

    /** 按 advice trait 取源码中实际实现的方法名与偏移；`SimpleAspect` 固定先 before 后 after。 */
    fun methodTargets(traitName: String, methodOffsets: Map<String, Int>): List<Pair<String, Int>> {
        val names = when (traitName) {
            AspectMacros.AROUND -> AROUND_METHODS
            AspectMacros.SIMPLE_ASPECT -> SIMPLE_METHODS
            else -> return emptyList()
        }
        return names.mapNotNull { name -> methodOffsets[name]?.let { name to it } }
    }

    fun candidates(
        mode: AspectMode,
        registrations: List<ComponentRegistration>,
        traitImpls: Map<String, Set<String>>,
        adviceTraitImpls: Map<String, Set<String>>,
    ): List<AdviceCandidate> {
        val traitName = traitFor(mode)
        return InjectionResolver.availableRegistrations(registrations, traitImpls)
            .asSequence()
            .filter { adviceTraitImpls[it.typeName]?.contains(traitName) == true }
            .map { it.typeName }
            .distinct()
            .sorted()
            .map(::AdviceCandidate)
            .toList()
    }

    private val AROUND_METHODS = listOf("around")
    private val SIMPLE_METHODS = listOf("before", "after")
}
