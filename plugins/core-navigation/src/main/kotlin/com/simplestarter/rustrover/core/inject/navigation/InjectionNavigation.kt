package com.simplestarter.rustrover.core.inject.navigation

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.model.ConditionSpec
import com.simplestarter.rustrover.core.navigation.NavigationTarget
import com.simplestarter.rustrover.core.navigation.relativePath

/** 把解析出的注册项映射为可跳转目标；行号按声明偏移计算。 */
internal fun navigationTargets(
    project: Project,
    registrations: List<ComponentRegistration>,
    snapshot: InjectionIndexService.Snapshot,
): List<NavigationTarget> {
    val psiManager = PsiManager.getInstance(project)
    val baseDir = project.guessProjectDir()
    return registrations.mapNotNull { registration ->
        val virtualFile = snapshot.fileOf(registration) ?: return@mapNotNull null
        val psiFile = psiManager.findFile(virtualFile) ?: return@mapNotNull null
        val location = "${relativePath(virtualFile, baseDir)}:${lineNumber(virtualFile, registration.declarationOffset)}"
        val label = if (registration.condition == ConditionSpec.Unknown) {
            "${registration.name} (conditional)"
        } else {
            registration.name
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

private fun lineNumber(file: VirtualFile, offset: Int): Int {
    val document = FileDocumentManager.getInstance().getDocument(file) ?: return 1
    return document.getLineNumber(offset.coerceAtMost(document.textLength)) + 1
}
