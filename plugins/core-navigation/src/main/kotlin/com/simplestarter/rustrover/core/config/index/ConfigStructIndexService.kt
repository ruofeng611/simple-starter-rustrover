package com.simplestarter.rustrover.core.config.index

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
import com.simplestarter.rustrover.core.config.rust.ConfigStructBinding
import com.simplestarter.rustrover.core.config.rust.RustConfigBindings
import com.simplestarter.rustrover.core.config.rust.RustConfigStructs
import com.simplestarter.rustrover.core.config.rust.RustStruct
import java.io.File
import java.io.IOException
import java.util.IdentityHashMap

/**
 * 项目内 Rust 配置结构体的扫描缓存。
 *
 * 扫描范围：项目内容根，加上 Cargo.toml 中 `path = "..."` 声明的路径依赖源码。
 * 首次查询时全量扫描，之后按 VFS 修改计数判断缓存是否失效。
 * 调用方需持有读锁（read action）。
 */
@Service(Service.Level.PROJECT)
class ConfigStructIndexService(private val project: Project) {

    private data class ScanResult(val snapshot: Snapshot, val sourceVersion: Long)

    class Snapshot internal constructor(
        val configs: List<RustStruct>,
        val structsByName: Map<String, RustStruct>,
        private val files: IdentityHashMap<RustStruct, VirtualFile>,
        /** 实际参与扫描的外部依赖根（cargo 依赖源码），用于启动日志核对扫描范围。 */
        val scannedRoots: List<String>,
        /** 本次扫描读取的源码文件数（含项目内容与依赖根）。 */
        val scannedFiles: Int,
    ) {
        /** 结构体声明所在文件；嵌套解析得到的是同一批结构体实例，可按身份查找。 */
        fun fileOf(struct: RustStruct): VirtualFile? = files[struct]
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
        val configs = ArrayList<RustStruct>()
        val structsByName = HashMap<String, RustStruct>()
        val files = IdentityHashMap<RustStruct, VirtualFile>()
        val projectFileIndex = ProjectFileIndex.getInstance(project)

        val bindings = LinkedHashSet<ConfigStructBinding>()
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
            // 绑定可能出现在不含 struct 声明的文件（插件装配代码）里
            bindings += RustConfigBindings.parse(text)
            if (!text.contains("struct")) return
            for (struct in RustConfigStructs.parse(text)) {
                structsByName.putIfAbsent(struct.name, struct)
                files[struct] = file
                if (struct.configurationPrefix != null) configs += struct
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
                // 项目内容根已整体遍历过，外部依赖才需要单独扫描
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

        applyBindings(bindings, configs, structsByName, files)
        return ScanResult(
            Snapshot(configs, structsByName, files, scannedExternalRoots, seenFiles.size),
            dependencySnapshot.version,
        )
    }

    /**
     * 把调用点发现的配置前缀补充到结构体上，使其可被反跳命中。
     *
     * 显式 `#[configuration]` 优先；同一结构体被多个前缀加载时各自生成一份。
     * 只有 `configs` 列表需要副本，`structsByName` 保持原始声明供嵌套解析。
     */
    private fun applyBindings(
        bindings: Collection<ConfigStructBinding>,
        configs: MutableList<RustStruct>,
        structsByName: Map<String, RustStruct>,
        files: IdentityHashMap<RustStruct, VirtualFile>,
    ) {
        for (binding in bindings) {
            val base = structsByName[binding.structName] ?: continue
            if (base.configurationPrefix != null) continue
            if (configs.any { it.name == base.name && it.configurationPrefix == binding.prefix }) continue
            val file = files[base] ?: continue
            val specialized = base.copy(configurationPrefix = binding.prefix)
            files[specialized] = file
            configs += specialized
        }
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
