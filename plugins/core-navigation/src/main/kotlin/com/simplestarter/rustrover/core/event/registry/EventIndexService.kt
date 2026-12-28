package com.simplestarter.rustrover.core.event.registry

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.simplestarter.rustrover.core.base.registry.ProjectRegistryService
import com.simplestarter.rustrover.core.event.model.EventListenerImpl
import com.simplestarter.rustrover.core.event.model.EventPublishSite
import com.simplestarter.rustrover.core.event.model.EventRegistryFragment
import com.simplestarter.rustrover.core.event.model.EventSnapshot

/**
 * 事件监听与发布站点的查询视图。
 *
 * 数据来自 core 统一注册表快照中事件扩展贡献的部分；偏移在查询时按摘要索引
 * 从当前文件片段解析。调用方需持有读锁（read action）。
 */
@Service(Service.Level.PROJECT)
class EventIndexService(private val project: Project) {

    private val invalidationListener = ProjectRegistryService.SnapshotInvalidationListener { cached = null }

    init {
        project.service<ProjectRegistryService>().addSnapshotInvalidationListener(invalidationListener)
    }

    class ListenerOccurrence(val file: VirtualFile, val listener: EventListenerImpl)

    class PublishOccurrence(val file: VirtualFile, val site: EventPublishSite)

    class Snapshot internal constructor(private val source: ProjectRegistryService.Snapshot) {
        private val event: EventSnapshot? = source.registry.feature(EventRegistryFeature.ID)

        val listeners: List<ListenerOccurrence> by lazy {
            if (event == null) {
                emptyList()
            } else {
                val result = ArrayList<ListenerOccurrence>()
                for (summary in event.listeners) {
                    val file = source.fileOf(summary.filePath) ?: continue
                    val record = source.registry.files[summary.filePath] ?: continue
                    val fragment = record.features[EventRegistryFeature.ID] as? EventRegistryFragment ?: continue
                    val listener = fragment.listeners.getOrNull(summary.index) ?: continue
                    result += ListenerOccurrence(file, listener)
                }
                result
            }
        }

        val publishSites: List<PublishOccurrence> by lazy {
            if (event == null) {
                emptyList()
            } else {
                val result = ArrayList<PublishOccurrence>()
                for (summary in event.publishSites) {
                    val file = source.fileOf(summary.filePath) ?: continue
                    val record = source.registry.files[summary.filePath] ?: continue
                    val fragment = record.features[EventRegistryFeature.ID] as? EventRegistryFragment ?: continue
                    val site = fragment.publishSites.getOrNull(summary.index) ?: continue
                    result += PublishOccurrence(file, site)
                }
                result
            }
        }

        private val listenersByEvent: Map<String, List<ListenerOccurrence>> by lazy {
            listeners.groupBy { it.listener.eventType }
        }

        private val publishSitesByEvent: Map<String, List<PublishOccurrence>> by lazy {
            publishSites.groupBy { it.site.eventType }
        }

        fun fragmentOf(file: VirtualFile): EventRegistryFragment? =
            source.recordOf(file)?.features?.get(EventRegistryFeature.ID) as? EventRegistryFragment

        /** 返回监听指定事件类型的全部实现位置。 */
        fun listenersFor(eventType: String): List<ListenerOccurrence> =
            listenersByEvent[eventType].orEmpty()

        /** 返回发布指定事件类型的全部调用位置。 */
        fun publishSitesFor(eventType: String): List<PublishOccurrence> =
            publishSitesByEvent[eventType].orEmpty()
    }

    private class Cached(
        val source: ProjectRegistryService.Snapshot,
        val snapshot: Snapshot,
    )

    @Volatile
    private var cached: Cached? = null

    fun snapshot(): Snapshot {
        val source = project.service<ProjectRegistryService>().snapshot()
        cached?.takeIf { it.source === source }?.let { return it.snapshot }

        synchronized(this) {
            val rechecked = cached
            if (rechecked != null && rechecked.source === source) return rechecked.snapshot
            val snapshot = Snapshot(source)
            cached = Cached(source, snapshot)
            return snapshot
        }
    }
}
