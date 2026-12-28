package com.simplestarter.rustrover.core.inject.navigation

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.psi.PsiManager
import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.base.model.ConditionSpec
import com.simplestarter.rustrover.core.base.navigation.NavigationTarget
import com.simplestarter.rustrover.core.base.navigation.lineNumber
import com.simplestarter.rustrover.core.base.navigation.relativePath
import com.simplestarter.rustrover.core.i18n.SimpleStarterCoreBundle
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService

/** 把解析出的注册项映射为可跳转目标；行号按声明偏移计算。 */
fun navigationTargets(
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
            SimpleStarterCoreBundle.text("injection.conditional", baseLabel)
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
