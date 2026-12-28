package com.simplestarter.rustrover.core.inject.index

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.base.model.InjectionSite
import com.simplestarter.rustrover.core.base.registry.FileRecord
import com.simplestarter.rustrover.core.base.registry.ProjectRegistryService
import com.simplestarter.rustrover.core.inject.resolve.InjectionUse
import com.simplestarter.rustrover.core.inject.resolve.reverseInjectionUses
import java.util.IdentityHashMap

internal data class RegistrationKey(val filePath: String, val index: Int)

internal data class SiteKey(val filePath: String, val index: Int)

internal class ReverseCache(
    val structureVersion: Long,
    val sitesByRegistration: Map<RegistrationKey, List<SiteKey>>,
)

/**
 * 组件注册与注入站点的查询视图。
 *
 * 数据来自 [ProjectRegistryService] 的统一注册表快照，保留原有查询入口；
 * 调用方需持有读锁（read action）。
 */
@Service(Service.Level.PROJECT)
class InjectionIndexService(private val project: Project) {

    private val invalidationListener = ProjectRegistryService.SnapshotInvalidationListener {
        cached = null
        reverseCache = null
    }

    init {
        project.service<ProjectRegistryService>().addSnapshotInvalidationListener(invalidationListener)
    }

    /** 一条注入站点的定位信息：所在文件与解析出的站点模型。 */
    class SiteOccurrence(val file: VirtualFile, val site: InjectionSite)

    class Snapshot internal constructor(
        private val source: ProjectRegistryService.Snapshot,
        private val reverse: ReverseCache,
    ) {
        val registrations: List<ComponentRegistration> get() = source.registry.registrations

        val traitImpls: Map<String, Set<String>> get() = source.registry.traitImpls

        /** 不能按具体类型注入或作为按名候选的类型；仍可按其 trait 解析。 */
        val excludedConcreteTypes: Set<String> get() = source.registry.excludedConcreteTypes

        /** 实际参与扫描的外部依赖根（cargo 依赖源码），用于启动日志核对扫描范围。 */
        val scannedRoots: List<String> get() = source.scannedRoots

        /** 本次扫描读取的源码文件数（含项目内容与依赖根）。 */
        val scannedFiles: Int get() = source.scannedFiles

        val sites: Int get() = source.registry.sites.size

        private val files: Map<ComponentRegistration, VirtualFile> by lazy {
            val result = IdentityHashMap<ComponentRegistration, VirtualFile>()
            for (registration in registrations) {
                val path = source.registry.injectionPathOf(registration) ?: continue
                source.fileOf(path)?.let { result[registration] = it }
            }
            result
        }

        fun fileOf(registration: ComponentRegistration): VirtualFile? = files[registration]

        fun recordOf(file: VirtualFile): FileRecord? = source.recordOf(file)

        fun pathOf(file: VirtualFile): String? = source.pathOf(file)

        /** 声明处文件、偏移与类型名定位注册项，返回注入该注册项的全部站点。 */
        fun injectionSitesAt(file: VirtualFile, declarationOffset: Int, typeName: String): List<SiteOccurrence> {
            val path = source.pathOf(file) ?: return emptyList()
            val record = source.registry.files[path] ?: return emptyList()
            val index = record.injection.registrations.indexOfFirst {
                it.declarationOffset == declarationOffset && it.typeName == typeName
            }
            if (index < 0) return emptyList()
            val siteKeys = reverse.sitesByRegistration[RegistrationKey(path, index)] ?: return emptyList()
            return siteKeys.mapNotNull { key ->
                val siteFile = source.fileOf(key.filePath) ?: return@mapNotNull null
                val siteRecord = source.registry.files[key.filePath] ?: return@mapNotNull null
                val site = siteRecord.injection.sites.getOrNull(key.index) ?: return@mapNotNull null
                SiteOccurrence(siteFile, site)
            }
        }
    }

    private class Cached(
        val source: ProjectRegistryService.Snapshot,
        val snapshot: Snapshot,
    )

    @Volatile
    private var cached: Cached? = null

    @Volatile
    private var reverseCache: ReverseCache? = null

    fun snapshot(): Snapshot {
        val source = project.service<ProjectRegistryService>().snapshot()
        cached?.takeIf { it.source === source }?.let { return it.snapshot }

        synchronized(this) {
            val rechecked = cached
            if (rechecked != null && rechecked.source === source) return rechecked.snapshot
            val version = source.registry.structureVersion
            val reverse = reverseCache?.takeIf { it.structureVersion == version }
                ?: buildReverseCache(source).also { reverseCache = it }
            val snapshot = Snapshot(source, reverse)
            cached = Cached(source, snapshot)
            return snapshot
        }
    }

    private fun buildReverseCache(source: ProjectRegistryService.Snapshot): ReverseCache {
        val registry = source.registry
        val registrationKeys = IdentityHashMap<ComponentRegistration, RegistrationKey>()
        val uses = ArrayList<InjectionUse<SiteKey>>()
        for ((path, record) in registry.files) {
            record.injection.registrations.forEachIndexed { index, registration ->
                registrationKeys[registration] = RegistrationKey(path, index)
            }
            record.injection.sites.forEachIndexed { index, site ->
                uses += InjectionUse(SiteKey(path, index), site)
            }
        }
        val raw = reverseInjectionUses(
            uses,
            registry.registrations,
            registry.traitImpls,
            registry.excludedConcreteTypes,
        )
        val reverse = HashMap<RegistrationKey, MutableList<SiteKey>>()
        for ((registration, siteKeys) in raw) {
            val key = registrationKeys[registration] ?: continue
            reverse.getOrPut(key) { ArrayList() }.addAll(siteKeys)
        }
        return ReverseCache(registry.structureVersion, reverse)
    }
}
