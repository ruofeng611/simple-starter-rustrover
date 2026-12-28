package com.simplestarter.rustrover.core.inject.resolve

import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.base.model.InjectionSite
import java.util.IdentityHashMap

/** 一条注入使用记录；payload 承载反向查询需要的定位信息。 */
internal class InjectionUse<T>(val payload: T, val site: InjectionSite)

/**
 * 按正向解析结果聚合注入使用记录：站点能解析到哪些注册项，就记到哪些注册项名下。
 *
 * 键使用注册项对象身份，避免同名同偏移的重复声明互相覆盖。
 */
internal fun <T> reverseInjectionUses(
    uses: List<InjectionUse<T>>,
    registrations: List<ComponentRegistration>,
    traitImpls: Map<String, Set<String>>,
    excludedConcreteTypes: Set<String> = emptySet(),
): Map<ComponentRegistration, List<T>> {
    val result = IdentityHashMap<ComponentRegistration, MutableList<T>>()
    val available = InjectionResolver.availableRegistrations(registrations, traitImpls)
    for (use in uses) {
        val kind = InjectionResolver.kindOf(use.site)
        if (kind == InjectKind.Unsupported) continue
        for (registration in InjectionResolver.resolveAmong(kind, available, traitImpls, excludedConcreteTypes)) {
            result.getOrPut(registration) { ArrayList() } += use.payload
        }
    }
    return result
}
