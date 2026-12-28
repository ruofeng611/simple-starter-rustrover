package com.simplestarter.rustrover.core.event.navigation

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.simplestarter.rustrover.core.base.navigation.NavigationTarget
import com.simplestarter.rustrover.core.base.navigation.anchorsByOffset
import com.simplestarter.rustrover.core.base.navigation.navigateToTargets
import com.simplestarter.rustrover.core.event.EventMacros
import com.simplestarter.rustrover.core.event.model.EventListenerImpl
import com.simplestarter.rustrover.core.event.model.EventPublishSite
import com.simplestarter.rustrover.core.event.registry.EventIndexService
import com.simplestarter.rustrover.core.i18n.SimpleStarterCoreBundle
import java.awt.event.MouseEvent

/**
 * 事件发布与监听声明的 gutter 图标。
 *
 * - `.publish_event(...)` / `.publish(...)`：点击列出监听该事件的实现；
 * - `#[event_listener] impl EventListener<E>` 的事件类型：点击列出发布该事件的位置。
 */
class EventLineMarkerProvider : LineMarkerProvider {

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

    override fun collectSlowLineMarkers(
        elements: MutableList<out PsiElement>,
        result: MutableCollection<in LineMarkerInfo<*>>,
    ) {
        val file = elements.firstOrNull()?.containingFile ?: return
        val virtualFile = file.virtualFile ?: return
        if (virtualFile.extension != "rs") return
        val project = file.project
        if (DumbService.isDumb(project)) return

        val text = file.text
        if (!EventMacros.sourceMayContainEventData(text)) return
        val snapshot = project.service<EventIndexService>().snapshot()
        val fragment = snapshot.fragmentOf(virtualFile) ?: return
        if (fragment.listeners.isEmpty() && fragment.publishSites.isEmpty()) return
        val anchors = anchorsByOffset(elements)
        val listenerTargetsByEvent = HashMap<String, List<NavigationTarget>>()
        val publishTargetsByEvent = HashMap<String, List<NavigationTarget>>()

        for (site in fragment.publishSites) {
            val anchor = anchors[site.callOffset] ?: continue
            val targets = listenerTargetsByEvent.getOrPut(site.eventType) {
                eventListenerTargets(project, snapshot.listenersFor(site.eventType))
            }
            if (targets.isEmpty()) continue
            result += publishMarker(anchor, site, targets)
        }

        for (listener in fragment.listeners) {
            val anchor = anchors[listener.eventTypeStart] ?: continue
            val targets = publishTargetsByEvent.getOrPut(listener.eventType) {
                eventPublishTargets(project, snapshot.publishSitesFor(listener.eventType))
            }
            if (targets.isEmpty()) continue
            result += listenerMarker(anchor, listener, targets)
        }
    }

    private fun publishMarker(
        anchor: PsiElement,
        site: EventPublishSite,
        targets: List<NavigationTarget>,
    ): LineMarkerInfo<PsiElement> {
        val tooltip = if (targets.size == 1) {
            SimpleStarterCoreBundle.text("event.listener.single", targets[0].name)
        } else {
            SimpleStarterCoreBundle.text(
                "event.listener.multiple",
                targets.size,
                targets.take(4).joinToString(", ") { it.name },
                if (targets.size > 4) ", …" else "",
            )
        }
        val range = TextRange(site.callOffset, site.callOffset + site.callName.length)
        return LineMarkerInfo(
            anchor,
            range,
            EVENT_ICON,
            { _: PsiElement -> tooltip },
            {
                event: MouseEvent, _: PsiElement ->
                navigateToTargets(targets, SimpleStarterCoreBundle.text("event.listener.title"), event)
            },
            GutterIconRenderer.Alignment.LEFT,
            { SimpleStarterCoreBundle.text("event.listener.accessible") },
        )
    }

    private fun listenerMarker(
        anchor: PsiElement,
        listener: EventListenerImpl,
        targets: List<NavigationTarget>,
    ): LineMarkerInfo<PsiElement> {
        val tooltip = if (targets.size == 1) {
            SimpleStarterCoreBundle.text("event.publish.single", targets[0].name)
        } else {
            SimpleStarterCoreBundle.text(
                "event.publish.multiple",
                targets.size,
                targets.take(4).joinToString(", ") { it.name },
                if (targets.size > 4) ", …" else "",
            )
        }
        val range = TextRange(listener.eventTypeStart, listener.eventTypeEnd)
        return LineMarkerInfo(
            anchor,
            range,
            REVERSE_ICON,
            { _: PsiElement -> tooltip },
            {
                event: MouseEvent, _: PsiElement ->
                navigateToTargets(targets, SimpleStarterCoreBundle.text("event.publish.title"), event)
            },
            GutterIconRenderer.Alignment.LEFT,
            { SimpleStarterCoreBundle.text("event.publish.accessible") },
        )
    }

    private companion object {
        private val EVENT_ICON =
            IconLoader.getIcon("/icons/simpleStarterEvent.svg", EventLineMarkerProvider::class.java)
        private val REVERSE_ICON =
            IconLoader.getIcon("/icons/simpleStarterEventReverse.svg", EventLineMarkerProvider::class.java)
    }
}
