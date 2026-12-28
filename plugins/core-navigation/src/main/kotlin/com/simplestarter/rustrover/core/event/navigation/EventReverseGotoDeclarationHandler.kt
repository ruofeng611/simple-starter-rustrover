package com.simplestarter.rustrover.core.event.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.simplestarter.rustrover.core.event.EventMacros
import com.simplestarter.rustrover.core.event.registry.EventIndexService

/**
 * 光标停在 `#[event_listener] impl EventListener<E> for Listener` 的事件类型 `E` 上时，
 * 跳转到所有发布 `E` 的调用位置。
 */
class EventReverseGotoDeclarationHandler : GotoDeclarationHandler {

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
        val listener = fragment.listeners.firstOrNull { listener ->
            offset in listener.eventTypeStart..listener.eventTypeEnd
        } ?: return null

        val occurrences = snapshot.publishSitesFor(listener.eventType)
        if (occurrences.isEmpty()) return null
        val targets = eventPublishTargets(project, occurrences)
        return targets.takeIf { it.isNotEmpty() }?.toTypedArray()
    }
}
