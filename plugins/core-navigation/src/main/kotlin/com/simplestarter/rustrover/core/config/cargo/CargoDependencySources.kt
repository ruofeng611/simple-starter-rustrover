package com.simplestarter.rustrover.core.config.cargo

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import java.io.File

/**
 * 项目级依赖源码根缓存。
 *
 * 以 `cargo metadata --offline --locked` 解析依赖包，过滤 simple-starter 包后
 * 把 manifest 所在目录作为额外扫描根。这样 path、crates.io、git 依赖走同一套
 * 扫描流程；没有 Cargo.lock、cargo 不可用或解析失败时退回现有 path 扫描。
 *
 * 结果按 Cargo.toml / Cargo.lock 修改戳缓存，刷新在后台线程执行。索引服务通过
 * [currentVersion] 感知源码根变化，避免每次 VFS 修改都重新启动 cargo 进程。
 */
@Service(Service.Level.PROJECT)
class CargoDependencySources(private val project: Project) {

    class Snapshot internal constructor(val roots: List<VirtualFile>, val version: Long)

    private data class ManifestInput(val manifestPath: String, val locked: Boolean)

    private data class RefreshKey(val stamps: List<String>)

    private data class RefreshPlan(val key: RefreshKey, val inputs: List<ManifestInput>)

    private data class Cached(val key: RefreshKey, val rootPaths: List<String>)

    private data class RefreshResult(val roots: List<String>, val failed: Boolean)

    @Volatile
    private var cached: Cached? = null

    @Volatile
    private var version = 0L

    @Volatile
    private var refreshing = false

    @Volatile
    private var lastFailed = false

    @Volatile
    private var lastFailureAt = 0L

    private val refreshLock = Any()

    fun currentVersion(): Long = version

    /**
     * 启动期同步预热，应在后台线程调用。
     *
     * cargo 进程不放在读锁内，只有收集 manifest 与修改戳时短暂持有读锁。
     */
    fun warmUp() {
        val plan = ReadAction.nonBlocking<RefreshPlan?> {
            buildPlan(collectManifests())
        }.executeSynchronously()
        if (plan == null || plan.inputs.isEmpty()) {
            clearIfStale(plan?.key)
            return
        }
        val shouldRefresh = synchronized(refreshLock) {
            if (cached?.key == plan.key || refreshing) {
                false
            } else {
                refreshing = true
                true
            }
        }
        if (shouldRefresh) refresh(plan)
    }

    /**
     * 返回当前已知的依赖源码根；调用方需持有读锁。
     *
     * 修改戳变化时只登记后台刷新，本次仍返回旧根，避免在 UI/读锁线程等待 cargo。
     */
    fun roots(manifests: List<VirtualFile>): Snapshot {
        val plan = buildPlan(manifests)
        if (plan == null || plan.inputs.isEmpty()) {
            clearIfStale(plan?.key)
        } else if (cached?.key != plan.key) {
            schedule(plan)
        } else if (lastFailed && System.currentTimeMillis() - lastFailureAt >= RETRY_DELAY_MS) {
            // 首次打开时依赖可能尚未下载；失败后按冷却时间重试，让构建完成后的源码自动进入索引。
            schedule(plan, force = true)
        }
        return currentSnapshot()
    }

    /** 根列表与版本在同一把锁内读取，避免刷新恰好完成时配对错位。 */
    private fun currentSnapshot(): Snapshot {
        val rootPaths: List<String>
        val currentVersion: Long
        synchronized(refreshLock) {
            rootPaths = cached?.rootPaths ?: emptyList()
            currentVersion = version
        }
        return Snapshot(resolveRoots(rootPaths), currentVersion)
    }

    private fun schedule(plan: RefreshPlan, force: Boolean = false) {
        val scheduled = synchronized(refreshLock) {
            if (refreshing || (!force && cached?.key == plan.key)) {
                false
            } else {
                refreshing = true
                true
            }
        }
        if (scheduled) {
            ApplicationManager.getApplication().executeOnPooledThread {
                refresh(plan)
            }
        }
    }

    private fun refresh(plan: RefreshPlan) {
        val result = try {
            collectRootPaths(plan)
        } catch (e: Exception) {
            LOG.debug("cargo metadata refresh failed", e)
            RefreshResult(emptyList(), failed = true)
        }
        synchronized(refreshLock) {
            val previous = cached
            cached = Cached(plan.key, result.roots)
            if (previous == null || previous.rootPaths != result.roots) version++
            lastFailed = result.failed
            lastFailureAt = if (result.failed) System.currentTimeMillis() else 0L
            refreshing = false
        }
        if (result.failed) {
            LOG.debug("cargo metadata source roots unavailable; will retry later")
        } else {
            LOG.info("cargo metadata source roots: ${result.roots.size}")
        }
    }

    private fun collectRootPaths(plan: RefreshPlan): RefreshResult {
        val cargo = findCargo() ?: run {
            LOG.debug("cargo executable not found; fall back to path dependencies")
            return RefreshResult(emptyList(), failed = true)
        }
        val roots = LinkedHashSet<String>()
        var failed = false
        for (input in plan.inputs) {
            val json = runMetadata(cargo, input)
            if (json == null) {
                failed = true
                continue
            }
            roots += CargoMetadata.dependencySourceDirectories(json)
        }
        val valid = roots.filter { File(it).isDirectory }
        return RefreshResult(valid, failed)
    }

    private fun runMetadata(cargo: String, input: ManifestInput): String? {
        val commandLine = GeneralCommandLine(
            listOf(cargo) + CargoMetadata.arguments(input.manifestPath, input.locked),
        ).withCharset(Charsets.UTF_8)
        File(input.manifestPath).parentFile?.let { commandLine.setWorkDirectory(it) }

        val output = try {
            CapturingProcessHandler(commandLine).runProcess(TIMEOUT_MS)
        } catch (e: Exception) {
            LOG.debug("cargo metadata failed to start", e)
            return null
        }
        if (output.isTimeout || output.exitCode != 0) {
            LOG.debug(
                "cargo metadata failed: manifest=${input.manifestPath}, " +
                    "exit=${output.exitCode}, timeout=${output.isTimeout}",
            )
            return null
        }
        return output.stdout
    }

    private fun buildPlan(manifests: List<VirtualFile>): RefreshPlan? {
        val valid = manifests.filter { it.isValid && it.name == CARGO_TOML }
        if (valid.isEmpty()) return null

        val allPaths = valid.mapTo(HashSet()) { normalize(it.path) }
        val workspaceRoots = valid.filter { !hasAncestorManifest(it, allPaths) }
        val inputs = workspaceRoots.mapNotNull { manifest ->
            val parent = manifest.parent ?: return@mapNotNull null
            val lock = File(parent.path, CARGO_LOCK)
            if (!lock.isFile) return@mapNotNull null
            ManifestInput(manifest.path, locked = true)
        }

        val stamps = valid.map { "${normalize(it.path)}:${it.modificationStamp}:${it.length}" } +
            workspaceRoots.map { manifest ->
                val lock = manifest.parent?.let { File(it.path, CARGO_LOCK) }
                val path = lock?.path?.let(::normalize) ?: ""
                "$path:${lock?.lastModified()}:${lock?.length()}"
            }
        return RefreshPlan(RefreshKey(stamps.sorted()), inputs)
    }

    private fun hasAncestorManifest(manifest: VirtualFile, allPaths: Set<String>): Boolean {
        var directory = manifest.parent
        while (directory != null) {
            if ("${normalize(directory.path)}/$CARGO_TOML" in allPaths) return true
            directory = directory.parent
        }
        return false
    }

    private fun collectManifests(): List<VirtualFile> {
        val manifests = ArrayList<VirtualFile>()
        ProjectFileIndex.getInstance(project).iterateContent { file ->
            if (!file.isDirectory && file.name == CARGO_TOML) manifests += file
            true
        }
        return manifests
    }

    private fun resolveRoots(paths: List<String>): List<VirtualFile> {
        if (paths.isEmpty()) return emptyList()
        val fileIndex = ProjectFileIndex.getInstance(project)
        val seen = HashSet<String>()
        val roots = ArrayList<VirtualFile>()
        for (path in paths) {
            val root = LocalFileSystem.getInstance().findFileByPath(normalize(path)) ?: continue
            if (!root.isValid || !root.isDirectory || fileIndex.isInContent(root)) continue
            if (seen.add(root.path)) roots += root
        }
        return roots
    }

    /** 没有可解析的 workspace 或锁文件时清掉旧根，避免继续使用过期结果。 */
    private fun clearIfStale(key: RefreshKey?) {
        synchronized(refreshLock) {
            val previous = cached
            if (previous?.key == key) return
            cached = key?.let { Cached(it, emptyList()) }
            if (previous != null && previous.rootPaths.isNotEmpty()) version++
            if (key == null) {
                lastFailed = false
                lastFailureAt = 0L
            }
        }
    }

    private fun findCargo(): String? {
        System.getenv("CARGO")?.let { configured ->
            if (File(configured).isFile) return configured
        }
        val names = if (System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)) {
            listOf("cargo.exe", "cargo")
        } else {
            listOf("cargo")
        }
        for (directory in System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)) {
            if (directory.isBlank()) continue
            for (name in names) {
                val file = File(directory, name)
                if (file.isFile) return file.path
            }
        }
        val cargoHome = System.getenv("CARGO_HOME")
            ?: File(System.getProperty("user.home") ?: ".", ".cargo").path
        for (name in names) {
            val file = File(File(cargoHome, "bin"), name)
            if (file.isFile) return file.path
        }
        return null
    }

    private fun normalize(path: String): String = FileUtil.toSystemIndependentName(path)

    companion object {
        private val LOG = logger<CargoDependencySources>()
        private const val CARGO_TOML = "Cargo.toml"
        private const val CARGO_LOCK = "Cargo.lock"
        private const val TIMEOUT_MS = 20_000
        private const val RETRY_DELAY_MS = 60_000L
    }
}
