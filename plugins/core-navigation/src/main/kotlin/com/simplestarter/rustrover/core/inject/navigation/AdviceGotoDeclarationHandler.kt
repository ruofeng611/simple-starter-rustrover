package com.simplestarter.rustrover.core.inject.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.model.RustInjectionModel
import com.simplestarter.rustrover.core.inject.model.mentionsAttribute
import com.simplestarter.rustrover.core.inject.resolve.AdviceResolver

/**
 * 光标停在 `#[aspect(advice = [...])]` 或 `#[advise(...)]` 的 advice 类型上时，跳转到对应组件声明。
 *
 * advice 按具体类型解析，与组件名无关；同类型存在多个注册项时全部列出。
 */
class AdviceGotoDeclarationHandler : GotoDeclarationHandler {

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
        if (!mentionsAttribute(text, "aspect") && !mentionsAttribute(text, "advise")) return null
        val mention = RustInjectionModel.parse(text).adviceLists
            .asSequence()
            .flatMap { it.mentions.asSequence() }
            .firstOrNull { offset in it.start..it.end }
            ?: return null

        val snapshot = project.service<InjectionIndexService>().snapshot()
        val registrations = AdviceResolver.resolve(mention, snapshot.registrations)
        if (registrations.isEmpty()) return null
        val targets = navigationTargets(project, registrations, snapshot) { it.typeName }
        return targets.takeIf { it.isNotEmpty() }?.toTypedArray()
    }
}
