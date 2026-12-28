package com.simplestarter.rustrover.aop.navigation

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.simplestarter.rustrover.aop.model.ProxiedMethod
import com.simplestarter.rustrover.aop.registry.AdviceIndexService
import com.simplestarter.rustrover.aop.resolve.AdviceResolver
import com.simplestarter.rustrover.core.base.navigation.NavigationTarget
import com.simplestarter.rustrover.core.base.navigation.navigationTarget
import com.simplestarter.rustrover.core.inject.resolve.InjectionResolver

/**
 * 被代理方法生效的 advice 实现位置。
 *
 * advice 按具体类型解析，只保留存在组件注册的类型；强类型切面取 `impl Around` 的 around 方法，
 * 轻量切面取 `impl SimpleAspect` 的 before / after 方法，未解析到具体方法时退回到 impl 声明处。
 */
internal fun adviceNavigationTargets(
    project: Project,
    method: ProxiedMethod,
    snapshot: AdviceIndexService.Snapshot,
): List<NavigationTarget> {
    val traitName = AdviceResolver.traitFor(method.mode)
    val availableTypes = InjectionResolver.availableRegistrations(snapshot.registrations, snapshot.traitImpls)
        .asSequence()
        .filter { snapshot.adviceTraitImpls[it.typeName]?.contains(traitName) == true }
        .map { it.typeName }
        .toHashSet()
    val seen = HashSet<Pair<String, Int>>()
    val targets = ArrayList<NavigationTarget>()
    fun add(file: VirtualFile, label: String, offset: Int) {
        if (offset < 0 || !seen.add(file.path to offset)) return
        navigationTarget(project, file, label, offset)?.let { targets += it }
    }
    for (typeName in method.adviceTypeNames) {
        if (typeName !in availableTypes) continue
        for (occurrence in snapshot.adviceImplsFor(typeName, traitName)) {
            val impl = occurrence.adviceImpl
            val methods = AdviceResolver.methodTargets(traitName, impl.methodOffsets)
            if (methods.isEmpty()) {
                add(occurrence.file, "$typeName (${impl.traitName})", impl.declarationOffset)
            } else {
                for ((name, offset) in methods) {
                    add(occurrence.file, "$typeName.$name", offset)
                }
            }
        }
    }
    return targets
}
