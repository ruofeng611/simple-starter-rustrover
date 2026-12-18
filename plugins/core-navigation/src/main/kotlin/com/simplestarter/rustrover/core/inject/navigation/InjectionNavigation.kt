package com.simplestarter.rustrover.core.inject.navigation

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.model.ConditionSpec
import com.simplestarter.rustrover.core.inject.model.ProxiedMethod
import com.simplestarter.rustrover.core.inject.resolve.AdviceResolver
import com.simplestarter.rustrover.core.navigation.NavigationTarget
import com.simplestarter.rustrover.core.navigation.relativePath

/** 把解析出的注册项映射为可跳转目标；行号按声明偏移计算。 */
internal fun navigationTargets(
    project: Project,
    registrations: List<ComponentRegistration>,
    snapshot: InjectionIndexService.Snapshot,
    labelOf: (ComponentRegistration) -> String = { it.name },
): List<NavigationTarget> {
    val psiManager = PsiManager.getInstance(project)
    val baseDir = project.guessProjectDir()
    return registrations.mapNotNull { registration ->
        val virtualFile = snapshot.fileOf(registration) ?: return@mapNotNull null
        val psiFile = psiManager.findFile(virtualFile) ?: return@mapNotNull null
        val location = "${relativePath(virtualFile, baseDir)}:${lineNumber(virtualFile, registration.declarationOffset)}"
        val baseLabel = labelOf(registration)
        val label = if (registration.condition == ConditionSpec.Unknown) {
            "$baseLabel (conditional)"
        } else {
            baseLabel
        }
        NavigationTarget(psiFile, label, location, registration.declarationOffset)
    }
}

/** 把反向查询到的注入站点映射为可跳转目标，名称采用 `宿主.字段/参数`。 */
internal fun injectionNavigationTargets(
    project: Project,
    occurrences: List<InjectionIndexService.SiteOccurrence>,
): List<NavigationTarget> {
    val psiManager = PsiManager.getInstance(project)
    val baseDir = project.guessProjectDir()
    return occurrences.mapNotNull { occurrence ->
        val psiFile = psiManager.findFile(occurrence.file) ?: return@mapNotNull null
        val site = occurrence.site
        val location = "${relativePath(occurrence.file, baseDir)}:${lineNumber(occurrence.file, site.nameOffset)}"
        NavigationTarget(psiFile, "${site.ownerName}.${site.fieldName}", location, site.nameOffset)
    }
}

/**
 * 被代理方法生效的 advice 实现位置。
 *
 * advice 按具体类型解析，只保留存在组件注册的类型；强类型切面取 `impl Around` 的 around 方法，
 * 轻量切面取 `impl SimpleAspect` 的 before / after 方法，未解析到具体方法时退回到 impl 声明处。
 */
internal fun adviceNavigationTargets(
    project: Project,
    method: ProxiedMethod,
    snapshot: InjectionIndexService.Snapshot,
): List<NavigationTarget> {
    val traitName = AdviceResolver.traitFor(method.mode)
    val registeredTypes = snapshot.registrations.asSequence().map { it.typeName }.toHashSet()
    val seen = HashSet<Pair<String, Int>>()
    val targets = ArrayList<NavigationTarget>()
    fun add(file: VirtualFile, label: String, offset: Int) {
        if (offset < 0 || !seen.add(file.path to offset)) return
        navigationTarget(project, file, label, offset)?.let { targets += it }
    }
    for (typeName in method.adviceTypeNames) {
        if (typeName !in registeredTypes) continue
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

internal fun navigationTarget(
    project: Project,
    file: VirtualFile,
    label: String,
    offset: Int,
): NavigationTarget? {
    val psiFile = PsiManager.getInstance(project).findFile(file) ?: return null
    val baseDir = project.guessProjectDir()
    val location = "${relativePath(file, baseDir)}:${lineNumber(file, offset)}"
    return NavigationTarget(psiFile, label, location, offset)
}

private fun lineNumber(file: VirtualFile, offset: Int): Int {
    val document = FileDocumentManager.getInstance().getDocument(file) ?: return 1
    return document.getLineNumber(offset.coerceAtMost(document.textLength)) + 1
}
