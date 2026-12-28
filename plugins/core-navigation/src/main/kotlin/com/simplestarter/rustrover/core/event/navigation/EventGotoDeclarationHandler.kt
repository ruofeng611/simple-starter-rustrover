package com.simplestarter.rustrover.core.event.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.simplestarter.rustrover.core.event.EventMacros
import com.simplestarter.rustrover.core.event.registry.EventIndexService

/**
 * 光标停在 `.publish_event(...)` / `.publish(...)` 的调用名或显式事件类型上时，
 * 跳转到监听该事件类型的 `#[event_listener]` 实现。
 */
class EventGotoDeclarationHandler : GotoDeclarationHandler {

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
        if (!EventMacros.sourceMayContainEventData(text)) return null
        val snapshot = project.service<EventIndexService>().snapshot()
        val fragment = snapshot.fragmentOf(file) ?: return null
        val publish = fragment.publishSites.firstOrNull { site ->
            offset in site.callOffset..(site.callOffset + site.callName.length) ||
                (site.eventTypeStart >= 0 && offset in site.eventTypeStart..site.eventTypeEnd)
        } ?: return null

        val occurrences = snapshot.listenersFor(publish.eventType)
        if (occurrences.isEmpty()) return null
        val targets = eventListenerTargets(project, occurrences)
        return targets.takeIf { it.isNotEmpty() }?.toTypedArray()
    }
}
