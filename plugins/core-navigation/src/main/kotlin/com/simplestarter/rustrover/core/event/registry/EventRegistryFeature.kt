package com.simplestarter.rustrover.core.event.registry

import com.simplestarter.rustrover.core.base.api.InjectionRules
import com.simplestarter.rustrover.core.base.api.RegistryFeature
import com.simplestarter.rustrover.core.event.EventMacros
import com.simplestarter.rustrover.core.event.model.EventListenerSummary
import com.simplestarter.rustrover.core.event.model.EventPublishSummary
import com.simplestarter.rustrover.core.event.model.EventRegistryFragment
import com.simplestarter.rustrover.core.event.model.EventSnapshot
import com.simplestarter.rustrover.core.event.parse.RustEventParser

private data class EventRegistryStructure(
    val listeners: List<Pair<String, String>>,
    val publishEventTypes: List<String>,
)

/** 把事件监听与发布解析结果接入 core 统一注册表的扩展。 */
class EventRegistryFeature : RegistryFeature {

    override val id: String = ID

    override fun mayHaveData(text: String): Boolean = EventMacros.sourceMayContainEventData(text)

    override fun parse(text: String): Any? {
        val source = RustEventParser.parse(text)
        if (source.listeners.isEmpty() && source.publishSites.isEmpty()) return null
        return EventRegistryFragment(
            listeners = source.listeners,
            publishSites = source.publishSites,
        )
    }

    override fun buildSnapshot(fragments: Map<String, Any>): Any? {
        if (fragments.isEmpty()) return null
        val listeners = ArrayList<EventListenerSummary>()
        val publishSites = ArrayList<EventPublishSummary>()
        for ((path, raw) in fragments) {
            val fragment = raw as? EventRegistryFragment ?: continue
            fragment.listeners.forEachIndexed { index, listener ->
                listeners += EventListenerSummary(
                    filePath = path,
                    eventType = listener.eventType,
                    listenerType = listener.listenerType,
                    index = index,
                )
            }
            fragment.publishSites.forEachIndexed { index, site ->
                publishSites += EventPublishSummary(
                    filePath = path,
                    eventType = site.eventType,
                    index = index,
                )
            }
        }
        if (listeners.isEmpty() && publishSites.isEmpty()) return null
        return EventSnapshot(listeners = listeners, publishSites = publishSites)
    }

    override fun injectionRules(snapshot: Any?): InjectionRules = InjectionRules.NONE

    override fun structuralKey(fragment: Any): Any? {
        val data = fragment as? EventRegistryFragment ?: return fragment
        return EventRegistryStructure(
            listeners = data.listeners.map { it.eventType to it.listenerType },
            publishEventTypes = data.publishSites.map { it.eventType },
        )
    }

    override val snapshotDependsOnOffsets: Boolean get() = false

    companion object {
        const val ID = "event"
    }
}
