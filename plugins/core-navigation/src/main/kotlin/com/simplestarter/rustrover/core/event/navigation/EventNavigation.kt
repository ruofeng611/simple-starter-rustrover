package com.simplestarter.rustrover.core.event.navigation

import com.intellij.openapi.project.Project
import com.simplestarter.rustrover.core.base.navigation.NavigationTarget
import com.simplestarter.rustrover.core.base.navigation.navigationTarget
import com.simplestarter.rustrover.core.event.EventMacros
import com.simplestarter.rustrover.core.event.registry.EventIndexService

/** 事件发布调用对应的监听器实现位置。 */
internal fun eventListenerTargets(
    project: Project,
    occurrences: List<EventIndexService.ListenerOccurrence>,
): List<NavigationTarget> {
    val seen = HashSet<Pair<String, Int>>()
    val targets = ArrayList<NavigationTarget>()
    for (occurrence in occurrences) {
        val listener = occurrence.listener
        val onEventOffset = listener.onEventOffset
        val offset = onEventOffset ?: listener.listenerTypeOffset
        if (offset < 0 || !seen.add(occurrence.file.path to offset)) continue
        val label = if (onEventOffset != null) {
            "${listener.listenerType}.${EventMacros.ON_EVENT}"
        } else {
            listener.listenerType
        }
        navigationTarget(project, occurrence.file, label, offset)?.let { targets += it }
    }
    return targets
}

/** 事件监听器对应的全部发布调用位置。 */
internal fun eventPublishTargets(
    project: Project,
    occurrences: List<EventIndexService.PublishOccurrence>,
): List<NavigationTarget> {
    val seen = HashSet<Pair<String, Int>>()
    val targets = ArrayList<NavigationTarget>()
    for (occurrence in occurrences) {
        val site = occurrence.site
        if (site.callOffset < 0 || !seen.add(occurrence.file.path to site.callOffset)) continue
        val label = site.ownerName.ifBlank { site.callName }
        navigationTarget(project, occurrence.file, label, site.callOffset)?.let { targets += it }
    }
    return targets
}
