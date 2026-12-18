package com.simplestarter.rustrover.core.inject.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.model.RustInjectionModel
import com.simplestarter.rustrover.core.inject.model.mentionsAttribute
import com.simplestarter.rustrover.core.inject.resolve.InjectKind
import com.simplestarter.rustrover.core.inject.resolve.InjectionResolver

/**
 * 光标停在 `#[inject]` 属性或注入字段/参数名上时，跳转到提供该组件的声明。
 *
 * 与图标跳转共用同一解析逻辑；索引不可用（dumb mode）时放弃。
 */
class InjectGotoDeclarationHandler : GotoDeclarationHandler {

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
        if (!mentionsAttribute(text, "inject") && !mentionsAttribute(text, "provider")) return null
        val site = RustInjectionModel.parse(text).sites.firstOrNull { source ->
            offset in source.attributeStart..source.attributeEnd ||
                offset in source.nameOffset..(source.nameOffset + source.fieldName.length)
        } ?: return null

        val kind = InjectionResolver.kindOf(site)
        if (kind == InjectKind.Unsupported) return null
        val snapshot = project.service<InjectionIndexService>().snapshot()
        val registrations = InjectionResolver.resolve(
            kind,
            snapshot.registrations,
            snapshot.traitImpls,
            snapshot.aspectTypes,
        )
        if (registrations.isEmpty()) return null
        val targets = navigationTargets(project, registrations, snapshot)
        return targets.takeIf { it.isNotEmpty() }?.toTypedArray()
    }
}
