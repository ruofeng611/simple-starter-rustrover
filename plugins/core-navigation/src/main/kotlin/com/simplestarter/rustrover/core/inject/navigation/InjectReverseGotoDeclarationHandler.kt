package com.simplestarter.rustrover.core.inject.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.model.RustInjectionModel
import com.simplestarter.rustrover.core.inject.model.mentionsAttribute

/**
 * 光标停在 `#[component]` / `#[provider]` / `#[configuration]` 声明名上时，
 * 跳转到注入该组件的全部站点。
 *
 * 与反向图标共用索引聚合结果；索引不可用（dumb mode）时放弃。
 */
class InjectReverseGotoDeclarationHandler : GotoDeclarationHandler {

    override fun getGotoDeclarationTargets(
        sourceElement: PsiElement?,
        offset: Int,
        editor: Editor,
    ): Array<PsiElement>? {
        val project = editor.project ?: return null
        val file = editor.virtualFile ?: return null
        if (file.extension != "rs") return null
        if (DumbService.isDumb(project)) return null

        val text = editor.document.text
        if (REGISTRATION_ATTRIBUTES.none { mentionsAttribute(text, it) }) return null
        val registration = RustInjectionModel.parse(text).registrations.firstOrNull { registration ->
            offset in registration.declarationOffset until (registration.declarationOffset + registration.typeName.length)
        } ?: return null

        val occurrences = project.service<InjectionIndexService>().snapshot()
            .injectionSitesAt(file, registration.declarationOffset, registration.typeName)
        if (occurrences.isEmpty()) return null
        val targets = injectionNavigationTargets(project, occurrences)
        return targets.takeIf { it.isNotEmpty() }?.toTypedArray()
    }

    private companion object {
        // 属性名而非 `#[component` 字面量，兼容限定路径属性
        private val REGISTRATION_ATTRIBUTES = listOf("component", "provider", "configuration")
    }
}
