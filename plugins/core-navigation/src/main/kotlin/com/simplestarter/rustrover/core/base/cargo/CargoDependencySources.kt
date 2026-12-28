package com.simplestarter.rustrover.core.base.cargo

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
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

    private data class PendingRefresh(val plan: RefreshPlan, val force: Boolean)

    private data class Cached(val key: RefreshKey, val rootPaths: List<String>)

    private data class RefreshResult(
        val roots: List<String>,
        val failed: Boolean,
        val detail: String? = null,
    )

    private sealed interface MetadataRun {
        data class Success(val json: String) : MetadataRun
        data class Failure(val detail: String) : MetadataRun
    }

    @Volatile
    private var cached: Cached? = null

    @Volatile
    private var version = 0L

    @Volatile
    private var refreshing = false

    @Volatile
    private var pendingRefresh: PendingRefresh? = null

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
        if (shouldRefresh) refresh(plan, notifyChange = false)
    }

    /**
     * 手动触发依赖源码根刷新，可在任意后台线程调用。
     *
     * Cargo.toml / Cargo.lock 变化或上次解析失败时会重新解析；
     * 结果变化后自动刷新已打开文件的守护分析。
     */
    fun refreshAsync() {
        val plan = ReadAction.nonBlocking<RefreshPlan?> {
            buildPlan(collectManifests())
        }.executeSynchronously()
        if (plan == null || plan.inputs.isEmpty()) {
            clearIfStale(plan?.key)
            return
        }
        schedule(plan, force = lastFailed)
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
        var scheduled = false
        synchronized(refreshLock) {
            if (refreshing) {
                val queuedForce = pendingRefresh?.force == true || force
                pendingRefresh = PendingRefresh(plan, queuedForce)
            } else if (force || cached?.key != plan.key) {
                refreshing = true
                scheduled = true
            }
        }
        if (scheduled) {
            ApplicationManager.getApplication().executeOnPooledThread {
                refresh(plan, notifyChange = true)
            }
        }
    }

    private fun refresh(plan: RefreshPlan, notifyChange: Boolean) {
        val result = try {
            collectRootPaths(plan)
        } catch (e: Exception) {
            LOG.debug("cargo metadata refresh failed", e)
            RefreshResult(
                emptyList(),
                failed = true,
                detail = "refresh failed: ${e.javaClass.simpleName}",
            )
        }
        var next: PendingRefresh? = null
        val (changed, wasFailed) = synchronized(refreshLock) {
            val previous = cached
            val failedBefore = lastFailed
            val rootsChanged = previous == null || previous.rootPaths != result.roots
            cached = Cached(plan.key, result.roots)
            if (rootsChanged) version++
            lastFailed = result.failed
            lastFailureAt = if (result.failed) System.currentTimeMillis() else 0L
            refreshing = false
            val pending = pendingRefresh
            pendingRefresh = null
            if (pending != null && (pending.force || pending.plan.key != plan.key)) {
                refreshing = true
                next = pending
            }
            rootsChanged to failedBefore
        }
        if (result.failed) {
            if (!wasFailed) {
                LOG.info(
                    "cargo metadata source roots incomplete or unavailable: " +
                        "${result.detail ?: "unknown reason"}; will retry later"
                )
            } else {
                LOG.debug("cargo metadata source roots still incomplete: ${result.detail}")
            }
        } else {
            val fallback = result.detail?.let { " ($it)" } ?: ""
            LOG.info("cargo metadata source roots: ${result.roots.size}$fallback")
        }
        if (notifyChange && changed) notifySourcesChanged()
        val queued = next
        if (queued != null) {
            ApplicationManager.getApplication().executeOnPooledThread {
                refresh(queued.plan, notifyChange = true)
            }
        }
    }

    private fun notifySourcesChanged() {
        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) return@invokeLater
            DaemonCodeAnalyzer.getInstance(project)
                .restart("simple-starter dependency sources updated")
        }
    }

    private fun collectRootPaths(plan: RefreshPlan): RefreshResult {
        val roots = LinkedHashSet<String>()
        val failures = ArrayList<String>()
        var fallbackDetail: String? = null
        val cargo = findCargo()

        for (input in plan.inputs) {
            val run = if (cargo == null) {
                MetadataRun.Failure("cargo executable not found")
            } else {
                runMetadata(cargo, input)
            }
            when (run) {
                is MetadataRun.Success -> {
                    val metadataRoots = CargoMetadata.dependencySourceDirectories(run.json)
                    val usable = metadataRoots.filter(::isUsableRoot)
                    val missing = metadataRoots.filterNot(::isUsableRoot)
                    roots += usable
                    // metadata 指向的 registry 目录可能在网络中断后只解压了一半，
                    // 缺完成标记时再从其他镜像的完整副本补齐。
                    if (missing.isNotEmpty()) {
                        val fromLock = lockSourceDirectories(input)
                        roots += fromLock
                        if (uncoveredRoots(missing, fromLock).isEmpty()) {
                            fallbackDetail = "incomplete registry extraction; resolved from Cargo.lock"
                        } else {
                            failures += "${input.manifestPath}: incomplete registry extraction"
                        }
                    }
                }
                is MetadataRun.Failure -> {
                    // 镜像索引不同步或锁文件刚更新时 metadata 可能失败，
                    // 锁文件里已记录的包仍可从本地 registry 源码目录直接定位。
                    val fromLock = lockSourceDirectories(input)
                    if (fromLock.isEmpty()) {
                        failures += "${input.manifestPath}: ${run.detail}"
                    } else {
                        roots += fromLock
                        fallbackDetail = "metadata unavailable; resolved from Cargo.lock"
                    }
                }
            }
        }
        val valid = roots.filter(::isUsableRoot)
        val detail = if (failures.isNotEmpty()) failures.joinToString("; ") else fallbackDetail
        return RefreshResult(valid, failed = failures.isNotEmpty(), detail = detail)
    }

    /**
     * registry 源码目录必须带 `.cargo-ok` 才算完整；其它依赖根（path、git）只看目录是否存在。
     */
    private fun isUsableRoot(path: String): Boolean {
        val directory = File(path)
        if (!directory.isDirectory) return false
        if (!normalize(directory.path).contains("/registry/src/")) return true
        return File(directory, ".cargo-ok").isFile
    }

    private fun lockSourceDirectories(input: ManifestInput): List<String> {
        val lock = File(File(input.manifestPath).parentFile, CARGO_LOCK)
        val text = runCatching { lock.readText() }.getOrNull() ?: return emptyList()
        val packages = CargoLock.packages(text)
        if (packages.isEmpty()) return emptyList()
        return CargoLock.sourceDirectories(packages, CargoLock.cargoHome())
            .filter { File(it).isDirectory }
    }

    private fun runMetadata(cargo: String, input: ManifestInput): MetadataRun {
        val commandLine = GeneralCommandLine(
            listOf(cargo) + CargoMetadata.arguments(input.manifestPath, input.locked),
        ).withCharset(Charsets.UTF_8)
        File(input.manifestPath).parentFile?.let { commandLine.setWorkDirectory(it) }

        val output = try {
            CapturingProcessHandler(commandLine).runProcess(TIMEOUT_MS)
        } catch (e: Exception) {
            return MetadataRun.Failure("failed to start: ${e.javaClass.simpleName}")
        }
        if (output.isTimeout || output.exitCode != 0) {
            val reason = if (output.isTimeout) "timeout" else "exit=${output.exitCode}"
            val message = (output.stderr.ifBlank { output.stdout }).lineSequence()
                .map { it.replace(ANSI_ESCAPE, "").trim() }
                .firstOrNull { it.isNotEmpty() }
                ?.take(200)
            return MetadataRun.Failure(if (message == null) reason else "$reason: $message")
        }
        return MetadataRun.Success(output.stdout)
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

        val stamps = valid.map { manifest ->
            val file = File(manifest.path)
            "${normalize(manifest.path)}:${file.lastModified()}:${file.length()}"
        } + workspaceRoots.map { manifest ->
            val lock = manifest.parent?.let { File(it.path, CARGO_LOCK) }
            val path = lock?.path?.let(::normalize) ?: ""
            "$path:${lock?.lastModified()}:${lock?.length()}"
        }
        return RefreshPlan(RefreshKey(stamps.sorted()), inputs)
    }

    private fun hasAncestorManifest(manifest: VirtualFile, allPaths: Set<String>): Boolean =
        hasAncestorManifest(normalize(manifest.path), allPaths)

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
            lastFailed = false
            lastFailureAt = 0L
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

    companion object {
        private val LOG = logger<CargoDependencySources>()

        /** 从祖父目录开始向上找，避免把 manifest 自己算成祖先而漏掉全部 workspace 根。 */
        internal fun hasAncestorManifest(manifestPath: String, allPaths: Set<String>): Boolean {
            var directory = File(manifestPath).parentFile?.parentFile
            while (directory != null) {
                if ("${normalize(directory.path)}/$CARGO_TOML" in allPaths) return true
                directory = directory.parentFile
            }
            return false
        }

        /** metadata 中缺失的 registry 源码目录是否都能由锁文件定位到的同名包目录替代。 */
        internal fun uncoveredRoots(missing: List<String>, replacements: List<String>): List<String> {
            if (missing.isEmpty()) return emptyList()
            val covered = replacements.mapTo(HashSet()) { File(it).name }
            return missing.filter { path ->
                if (!normalize(path).contains("/registry/src/")) return@filter true
                File(path).name !in covered
            }
        }

        private fun normalize(path: String): String = FileUtil.toSystemIndependentName(path)
        private const val CARGO_TOML = "Cargo.toml"
        private const val CARGO_LOCK = "Cargo.lock"
        private const val TIMEOUT_MS = 20_000
        private const val RETRY_DELAY_MS = 60_000L
        private val ANSI_ESCAPE = Regex("\u001B\\[[;\\d]*m")
    }
}
