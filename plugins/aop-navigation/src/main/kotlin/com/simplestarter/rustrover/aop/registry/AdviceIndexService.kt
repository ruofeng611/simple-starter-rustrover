package com.simplestarter.rustrover.aop.registry

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.simplestarter.rustrover.aop.model.AdviceImpl
import com.simplestarter.rustrover.aop.model.AdviceRegistryFragment
import com.simplestarter.rustrover.aop.model.AdviceSnapshot
import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.base.registry.ProjectRegistryService

/**
 * AOP advice 的查询视图。
 *
 * 数据来自 core 的统一注册表快照中 AOP 扩展贡献的部分；调用方需持有读锁（read action）。
 */
@Service(Service.Level.PROJECT)
class AdviceIndexService(private val project: Project) {

    private val invalidationListener = ProjectRegistryService.SnapshotInvalidationListener { cached = null }

    init {
        project.service<ProjectRegistryService>().addSnapshotInvalidationListener(invalidationListener)
    }

    /** 一个 advice trait 实现的定位信息：所在文件与实现方法偏移。 */
    class AdviceImplOccurrence(val file: VirtualFile, val adviceImpl: AdviceImpl)

    class Snapshot internal constructor(private val source: ProjectRegistryService.Snapshot) {
        private val advice: AdviceSnapshot? = source.registry.feature(AdviceRegistryFeature.ID)

        val registrations: List<ComponentRegistration> get() = source.registry.registrations

        val traitImpls: Map<String, Set<String>> get() = source.registry.traitImpls

        /** `impl Around / impl SimpleAspect` 映射，用于按切面模式筛选 advice 补全候选。 */
        val adviceTraitImpls: Map<String, Set<String>> get() = advice?.adviceTraitImpls.orEmpty()

        private val adviceImplsByTypeAndTrait: Map<Pair<String, String>, List<AdviceImplOccurrence>> by lazy {
            val result = HashMap<Pair<String, String>, MutableList<AdviceImplOccurrence>>()
            for (summary in advice?.adviceImpls.orEmpty()) {
                val file = source.fileOf(summary.filePath) ?: continue
                val record = source.registry.files[summary.filePath] ?: continue
                val fragment = record.features[AdviceRegistryFeature.ID] as? AdviceRegistryFragment ?: continue
                val impl = fragment.adviceImpls.getOrNull(summary.index) ?: continue
                result.getOrPut(impl.typeName to impl.traitName) { ArrayList() } +=
                    AdviceImplOccurrence(file, impl)
            }
            result
        }

        /** 返回指定类型与 advice trait 的源码实现位置。 */
        fun adviceImplsFor(typeName: String, traitName: String): List<AdviceImplOccurrence> =
            adviceImplsByTypeAndTrait[typeName to traitName] ?: emptyList()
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
