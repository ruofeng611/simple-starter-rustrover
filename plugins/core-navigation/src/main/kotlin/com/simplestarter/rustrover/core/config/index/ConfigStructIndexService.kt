package com.simplestarter.rustrover.core.config.index

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.simplestarter.rustrover.core.base.model.RustStruct
import com.simplestarter.rustrover.core.base.registry.ProjectRegistryService

/**
 * 配置结构体索引的查询视图。
 *
 * 数据来自 [ProjectRegistryService] 的统一注册表快照，保留原有查询入口；
 * 调用方需持有读锁（read action）。
 */
@Service(Service.Level.PROJECT)
class ConfigStructIndexService(private val project: Project) {

    private val invalidationListener = ProjectRegistryService.SnapshotInvalidationListener { cached = null }

    init {
        project.service<ProjectRegistryService>().addSnapshotInvalidationListener(invalidationListener)
    }

    class Snapshot internal constructor(private val source: ProjectRegistryService.Snapshot) {
        val configs: List<RustStruct> get() = source.registry.configs

        val structsByName: Map<String, RustStruct> get() = source.registry.structsByName

        /** 实际参与扫描的外部依赖根（cargo 依赖源码），用于启动日志核对扫描范围。 */
        val scannedRoots: List<String> get() = source.scannedRoots

        /** 本次扫描读取的源码文件数（含项目内容与依赖根）。 */
        val scannedFiles: Int get() = source.scannedFiles

        /** 结构体声明所在文件；嵌套解析得到的是同一批结构体实例，可按身份查找。 */
        fun fileOf(struct: RustStruct): VirtualFile? {
            val path = source.registry.configPathOf(struct) ?: return null
            return source.fileOf(path)
        }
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
