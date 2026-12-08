package com.simplestarter.rustrover.core.inject.index

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.simplestarter.rustrover.core.config.cargo.CargoDependencySources
import com.simplestarter.rustrover.core.config.cargo.CargoPathDependencies
import com.simplestarter.rustrover.core.inject.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.model.InjectionSite
import com.simplestarter.rustrover.core.inject.model.RustInjectionModel
import com.simplestarter.rustrover.core.inject.resolve.InjectionUse
import com.simplestarter.rustrover.core.inject.resolve.reverseInjectionUses
import java.io.File
import java.io.IOException
import java.util.IdentityHashMap

/**
 * 项目内组件注册信息的扫描缓存。
 *
 * 扫描范围与配置索引一致：项目内容根，加上 Cargo.toml 中 `path = "..."` 的依赖源码。
 * 首次查询时全量扫描，之后按 VFS 修改计数判断缓存是否失效。
 * 调用方需持有读锁（read action）。
 */
@Service(Service.Level.PROJECT)
class InjectionIndexService(private val project: Project) {

    private data class ScanResult(val snapshot: Snapshot, val sourceVersion: Long)

    /** 一条注入站点的定位信息：所在文件与解析出的站点模型。 */
    class SiteOccurrence(val file: VirtualFile, val site: InjectionSite)

    class Snapshot internal constructor(
        val registrations: List<ComponentRegistration>,
        val traitImpls: Map<String, Set<String>>,
        private val files: IdentityHashMap<ComponentRegistration, VirtualFile>,
        private val siteOccurrences: List<SiteOccurrence>,
        /** 实际参与扫描的外部依赖根（cargo 依赖源码），用于启动日志核对扫描范围。 */
        val scannedRoots: List<String>,
        /** 本次扫描读取的源码文件数（含项目内容与依赖根）。 */
        val scannedFiles: Int,
    ) {
        val sites: Int get() = siteOccurrences.size

        fun fileOf(registration: ComponentRegistration): VirtualFile? = files[registration]

        /** 声明处文件、偏移与类型名定位注册项，返回注入该注册项的全部站点。 */
        fun injectionSitesAt(file: VirtualFile, declarationOffset: Int, typeName: String): List<SiteOccurrence> {
            val registration = registrationsByFile[file]?.firstOrNull {
                it.declarationOffset == declarationOffset && it.typeName == typeName
            } ?: return emptyList()
            return reverseSites[registration] ?: emptyList()
        }

        private val registrationsByFile: Map<VirtualFile, List<ComponentRegistration>> by lazy {
            val result = HashMap<VirtualFile, MutableList<ComponentRegistration>>()
            for ((registration, file) in files) {
                result.getOrPut(file) { ArrayList() } += registration
            }
            result
        }

        private val reverseSites: Map<ComponentRegistration, List<SiteOccurrence>> by lazy {
            reverseInjectionUses(
                siteOccurrences.map { InjectionUse(it, it.site) },
                registrations,
                traitImpls,
            )
        }
    }

    @Volatile
    private var cached: Snapshot? = null

    @Volatile
    private var cachedModificationCount = -1L

    @Volatile
    private var cachedSourceVersion = -1L

    fun snapshot(): Snapshot {
        val modificationCount = VirtualFileManager.getInstance().modificationCount
        val dependencySources = project.service<CargoDependencySources>()
        val sourceVersion = dependencySources.currentVersion()
        val current = cached
        if (current != null &&
            cachedModificationCount == modificationCount &&
            cachedSourceVersion == sourceVersion
        ) {
            return current
        }

        synchronized(this) {
            val rechecked = cached
            if (rechecked != null &&
                cachedModificationCount == modificationCount &&
                cachedSourceVersion == sourceVersion
            ) {
                return rechecked
            }
            val built = scan()
            cached = built.snapshot
            cachedModificationCount = modificationCount
            cachedSourceVersion = built.sourceVersion
            return built.snapshot
        }
    }

    private fun scan(): ScanResult {
        val registrations = ArrayList<ComponentRegistration>()
        val files = IdentityHashMap<ComponentRegistration, VirtualFile>()
        val traitImpls = HashMap<String, MutableSet<String>>()
        val siteOccurrences = ArrayList<SiteOccurrence>()
        val projectFileIndex = ProjectFileIndex.getInstance(project)

        val seenFiles = HashSet<String>()
        val seenManifests = HashSet<String>()
        val scannedRoots = HashSet<String>()
        val externalRoots = ArrayDeque<VirtualFile>()
        val contentManifests = ArrayList<VirtualFile>()

        fun readSource(file: VirtualFile) {
            if (!seenFiles.add(file.path)) return
            val text = try {
                VfsUtilCore.loadText(file)
            } catch (_: IOException) {
                return
            }
            if (!text.contains("component") && !text.contains("provider") &&
                !text.contains("injectable") && !text.contains("configuration")
            ) {
                return
            }
            val source = RustInjectionModel.parse(text)
            for (registration in source.registrations) {
                registrations += registration
                files[registration] = file
            }
            for (impl in source.traitImpls) {
                traitImpls.getOrPut(impl.typeName) { HashSet() } += impl.traitName
            }
            for (site in source.sites) {
                siteOccurrences += SiteOccurrence(file, site)
            }
        }

        fun collectPathDependencies(manifest: VirtualFile) {
            if (!seenManifests.add(manifest.path)) return
            val text = try {
                VfsUtilCore.loadText(manifest)
            } catch (_: IOException) {
                return
            }
            for (relative in CargoPathDependencies.parse(text)) {
                val root = resolveDirectory(manifest.parent, relative) ?: continue
                if (!projectFileIndex.isInContent(root)) externalRoots.addLast(root)
            }
        }

        fun walk(root: VirtualFile) {
            val stack = ArrayDeque<VirtualFile>()
            stack.addLast(root)
            while (stack.isNotEmpty()) {
                val directory = stack.removeLast()
                for (child in directory.children) {
                    if (child.isDirectory) {
                        if (child.name != "target" && !child.name.startsWith(".")) stack.addLast(child)
                    } else {
                        when {
                            child.extension == "rs" -> readSource(child)
                            child.name == "Cargo.toml" -> collectPathDependencies(child)
                        }
                    }
                }
            }
        }

        projectFileIndex.iterateContent { file ->
            if (file.isValid && !file.isDirectory) {
                when {
                    file.extension == "rs" -> readSource(file)
                    file.name == "Cargo.toml" -> {
                        contentManifests += file
                        collectPathDependencies(file)
                    }
                }
            }
            true
        }

        // cargo metadata 能覆盖 crates.io / git / 已发布的 path 依赖，路径依赖扫描作为兜底。
        val dependencySnapshot = project.service<CargoDependencySources>().roots(contentManifests)
        for (root in dependencySnapshot.roots) {
            if (!projectFileIndex.isInContent(root)) externalRoots.addLast(root)
        }

        val scannedExternalRoots = ArrayList<String>()
        while (externalRoots.isNotEmpty()) {
            val root = externalRoots.removeFirst()
            if (!root.isValid || !root.isDirectory) continue
            if (!scannedRoots.add(root.path)) continue
            scannedExternalRoots += root.path
            walk(root)
        }

        return ScanResult(
            Snapshot(
                registrations,
                traitImpls,
                files,
                siteOccurrences,
                scannedExternalRoots,
                seenFiles.size,
            ),
            dependencySnapshot.version,
        )
    }

    private fun resolveDirectory(manifestDir: VirtualFile?, relative: String): VirtualFile? {
        if (manifestDir == null) return null
        val directory = try {
            File(manifestDir.path, relative).canonicalFile
        } catch (_: IOException) {
            return null
        }
        if (!directory.isDirectory) return null
        val path = FileUtil.toSystemIndependentName(directory.path)
        return LocalFileSystem.getInstance().findFileByPath(path)?.takeIf { it.isDirectory }
    }
}
