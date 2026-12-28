package com.simplestarter.rustrover.core.base.registry

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCopyEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.simplestarter.rustrover.core.base.api.RegistryFeature
import com.simplestarter.rustrover.core.base.cargo.CargoDependencySources
import com.simplestarter.rustrover.core.base.cargo.CargoPathDependencies
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference

/**
 * 项目级注册表服务。
 *
 * 首次查询时扫描项目内容与 simple-starter 依赖源码根，按文件生成 [FileRecord] 并汇总为
 * [ProjectRegistry.Snapshot]。之后通过 VFS 变更事件、未保存 Document 变化与依赖根版本
 * 增量更新受影响的文件记录和依赖根；调用方需持有读锁（read action）。
 */
@Service(Service.Level.PROJECT)
class ProjectRegistryService(private val project: Project) {

    fun interface SnapshotInvalidationListener {
        fun onSnapshotInvalidated()
    }

    private class ExternalRoot(val root: VirtualFile) {
        val files = LinkedHashSet<String>()
        val manifests = LinkedHashMap<String, VirtualFile>()
    }

    class Snapshot internal constructor(
        val registry: ProjectRegistry.Snapshot,
        private val filesByPath: Map<String, VirtualFile>,
        val scannedRoots: List<String>,
        val scannedFiles: Int,
    ) {
        fun fileOf(path: String): VirtualFile? = filesByPath[path]

        fun recordOf(file: VirtualFile): FileRecord? =
            registry.files[FileUtil.toSystemIndependentName(file.path)]

        fun pathOf(file: VirtualFile): String? {
            val path = FileUtil.toSystemIndependentName(file.path)
            return path.takeIf { registry.files.containsKey(it) }
        }
    }

    private var features: List<RegistryFeature> = RegistryFeature.EP_NAME.extensionList
    private var featuresDirty = false
    private val stateLock = Any()
    private val invalidationListeners = ArrayList<WeakReference<SnapshotInvalidationListener>>()
    private val registry = ProjectRegistry(features = features)
    private val filesByPath = LinkedHashMap<String, VirtualFile>()
    private val contentFiles = LinkedHashSet<String>()
    private val contentManifests = LinkedHashMap<String, VirtualFile>()
    private val externalRoots = LinkedHashMap<String, ExternalRoot>()
    private val manifestDeps = HashMap<String, Set<String>>()
    private val dirtyFiles = LinkedHashSet<String>()
    private val dirtyDirs = LinkedHashSet<String>()
    private var contentRootPaths: List<String> = emptyList()
    private var contentRootsDirty = false
    private var rootsDirty = false
    private var initialized = false

    @Volatile
    private var pendingVersion = 0L

    @Volatile
    private var processedVersion = 0L

    @Volatile
    private var dependencyVersion = -1L

    @Volatile
    private var cached: Snapshot? = null

    init {
        val connection = project.messageBus.connect(project)
        connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                onVfsEvents(events)
            }
        })
        connection.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
            override fun rootsChanged(event: ModuleRootEvent) {
                onModuleRootsChanged()
            }
        })
        connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
                if (isRegistryFileName(file.name)) markFileDirty(file.path)
            }
        })
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                if (isRegistryFileName(file.name)) markFileDirty(file.path)
            }
        }, connection)
        RegistryFeature.EP_NAME.addExtensionPointListener(object : ExtensionPointListener<RegistryFeature> {
            override fun extensionAdded(extension: RegistryFeature, pluginDescriptor: PluginDescriptor) {
                markFeaturesDirty()
            }

            override fun extensionRemoved(extension: RegistryFeature, pluginDescriptor: PluginDescriptor) {
                onFeatureRemoved(extension.id)
            }
        }, connection)
    }

    fun addSnapshotInvalidationListener(listener: SnapshotInvalidationListener) {
        synchronized(invalidationListeners) {
            invalidationListeners.removeAll { it.get() == null }
            invalidationListeners += WeakReference(listener)
        }
    }

    private fun notifySnapshotInvalidated() {
        val active = synchronized(invalidationListeners) {
            invalidationListeners.removeAll { it.get() == null }
            invalidationListeners.mapNotNull { it.get() }
        }
        for (listener in active) listener.onSnapshotInvalidated()
    }

    fun snapshot(): Snapshot {
        val currentDependencyVersion = project.service<CargoDependencySources>().currentVersion()
        val current = cached
        if (current != null &&
            processedVersion == pendingVersion &&
            dependencyVersion == currentDependencyVersion
        ) {
            return current
        }

        synchronized(stateLock) {
            val recheckedDependencyVersion = project.service<CargoDependencySources>().currentVersion()
            val rechecked = cached
            if (rechecked != null &&
                processedVersion == pendingVersion &&
                dependencyVersion == recheckedDependencyVersion
            ) {
                return rechecked
            }
            if (!initialized) {
                initialize()
                return buildSnapshot().also { cached = it }
            }
            if (applyPendingChanges(recheckedDependencyVersion)) {
                return buildSnapshot().also { cached = it }
            }
            return cached ?: buildSnapshot().also { cached = it }
        }
    }

    private fun markFileDirty(path: String) {
        val normalized = normalizePath(path)
        synchronized(stateLock) {
            if (!initialized || !isTrackedPath(normalized)) return
            if (dirtyFiles.add(normalized)) pendingVersion++
        }
    }

    private fun markFeaturesDirty() {
        synchronized(stateLock) {
            featuresDirty = true
            pendingVersion++
        }
    }

    private fun onFeatureRemoved(featureId: String) {
        synchronized(stateLock) {
            features = features.filterNot { it.id == featureId }
            registry.removeFeature(featureId)
            cached = null
            pendingVersion++
        }
        notifySnapshotInvalidated()
    }

    private fun onModuleRootsChanged() {
        synchronized(stateLock) {
            if (!initialized) return
            refreshContentRoots()
            contentRootsDirty = true
            rootsDirty = true
            pendingVersion++
        }
    }

    private fun onVfsEvents(events: List<VFileEvent>) {
        synchronized(stateLock) {
            if (!initialized) return
            var changed = false
            for (event in events) {
                when (event) {
                    is VFileCreateEvent -> {
                        val path = normalizePath(event.path)
                        if (!isTrackedPath(path)) continue
                        if (event.isDirectory) {
                            if (dirtyDirs.add(path)) changed = true
                        } else if (isRegistryFileName(fileName(path)) && dirtyFiles.add(path)) {
                            changed = true
                        }
                    }
                    is VFileDeleteEvent -> {
                        val path = normalizePath(event.path)
                        if (!isTrackedPath(path)) continue
                        val isDirectory = runCatching { event.file.isDirectory }.getOrDefault(false)
                        if (isDirectory || !isRegistryFileName(fileName(path))) {
                            if (dirtyDirs.add(path)) changed = true
                        } else if (dirtyFiles.add(path)) {
                            changed = true
                        }
                    }
                    is VFileContentChangeEvent -> {
                        val path = normalizePath(event.path)
                        if (!isTrackedPath(path)) continue
                        if (isRegistryFileName(fileName(path)) && dirtyFiles.add(path)) changed = true
                    }
                    is VFileMoveEvent -> {
                        if (markMovedPath(event.file, event.oldPath, event.newPath)) changed = true
                    }
                    is VFilePropertyChangeEvent -> {
                        if (event.isRename && markMovedPath(event.file, event.oldPath, event.newPath)) changed = true
                    }
                    is VFileCopyEvent -> {
                        val path = joinPath(event.newParent.path, event.newChildName)
                        if (!isTrackedPath(path)) continue
                        if (event.file.isDirectory) {
                            if (dirtyDirs.add(path)) changed = true
                        } else if (isRegistryFileName(fileName(path)) && dirtyFiles.add(path)) {
                            changed = true
                        }
                    }
                }
            }
            if (changed) pendingVersion++
        }
    }

    private fun markMovedPath(file: VirtualFile, oldPath: String, newPath: String): Boolean {
        val oldNormalized = normalizePath(oldPath)
        val newNormalized = normalizePath(newPath)
        val oldRelevant = isTrackedPath(oldNormalized)
        val newRelevant = isTrackedPath(newNormalized)
        if (!oldRelevant && !newRelevant) return false
        val relevant = isRegistryFileName(fileName(oldNormalized)) || isRegistryFileName(fileName(newNormalized))
        val isDirectory = runCatching { file.isDirectory }.getOrDefault(false)
        return if (isDirectory || !relevant) {
            var changed = false
            if (oldRelevant && dirtyDirs.add(oldNormalized)) changed = true
            if (newRelevant && dirtyDirs.add(newNormalized)) changed = true
            changed
        } else {
            var changed = false
            if (oldRelevant && dirtyFiles.add(oldNormalized)) changed = true
            if (newRelevant && dirtyFiles.add(newNormalized)) changed = true
            changed
        }
    }

    private fun initialize() {
        refreshContentRoots()
        features = RegistryFeature.EP_NAME.extensionList
        featuresDirty = false
        registry.updateFeatures(features)
        val projectFileIndex = ProjectFileIndex.getInstance(project)
        projectFileIndex.iterateContent { file ->
            if (file.isValid && !file.isDirectory) {
                val path = normalizePath(file.path)
                when {
                    file.extension == "rs" -> {
                        contentFiles.add(path)
                        loadRecord(file)
                    }
                    file.name == CARGO_TOML -> {
                        contentManifests[path] = file
                        manifestDeps[path] = resolveManifestDeps(file)
                    }
                }
            }
            true
        }
        rootsDirty = true
        reconcileExternalRoots()
        initialized = true
        dirtyFiles.clear()
        dirtyDirs.clear()
        contentRootsDirty = false
        rootsDirty = false
        processedVersion = pendingVersion
    }

    private fun applyPendingChanges(latestDependencyVersion: Long): Boolean {
        val eventVersion = pendingVersion
        val changedFiles = dirtyFiles.toList()
        dirtyFiles.clear()
        val changedDirs = dirtyDirs.toList()
        dirtyDirs.clear()

        var changed = false
        if (featuresDirty) {
            features = RegistryFeature.EP_NAME.extensionList
            featuresDirty = false
            registry.updateFeatures(features)
            changed = true
            for ((path, file) in filesByPath.toList()) {
                if (file.isValid && !file.isDirectory) {
                    if (loadRecord(file, force = true)) changed = true
                } else if (removeRustPath(path)) {
                    changed = true
                }
            }
        }
        for (path in changedFiles) {
            if (applyDirtyFile(path)) changed = true
        }
        for (path in changedDirs) {
            if (applyDirtyDir(path)) changed = true
        }
        if (contentRootsDirty) {
            contentRootsDirty = false
            if (rescanContentRoots()) changed = true
        }
        if (rootsDirty || latestDependencyVersion != dependencyVersion) {
            if (reconcileExternalRoots()) changed = true
        }
        rootsDirty = false
        processedVersion = eventVersion
        return changed
    }

    private fun applyDirtyFile(path: String): Boolean {
        val name = fileName(path)
        return when {
            name == CARGO_LOCK -> {
                rootsDirty = true
                false
            }
            name == CARGO_TOML -> applyDirtyManifest(path)
            isRustFileName(name) -> applyDirtyRustFile(path)
            else -> false
        }
    }

    private fun applyDirtyRustFile(path: String): Boolean {
        val file = findFile(path)
        if (file == null || !file.isValid || file.isDirectory) {
            return removeRustPath(path)
        }
        val normalized = normalizePath(file.path)
        if (isInContentFile(file)) {
            var changed = false
            if (contentFiles.add(normalized)) changed = true
            for (data in externalRoots.values) {
                if (data.files.remove(normalized)) changed = true
            }
            if (loadRecord(file, force = true)) changed = true
            return changed
        }
        val roots = matchingExternalRoots(normalized)
        if (roots.isEmpty()) {
            return removeRustPath(path)
        }
        var changed = false
        if (contentFiles.remove(path)) changed = true
        val matchingPaths = roots.mapTo(HashSet()) { it.first }
        for ((_, data) in roots) {
            if (data.files.add(normalized)) changed = true
        }
        for ((rootPath, data) in externalRoots) {
            if (rootPath !in matchingPaths && data.files.remove(path)) changed = true
        }
        if (loadRecord(file, force = true)) changed = true
        return changed
    }

    private fun applyDirtyManifest(path: String): Boolean {
        val file = findFile(path)
        if (file == null || !file.isValid || file.isDirectory) {
            return removeManifest(path)
        }
        val normalized = normalizePath(file.path)
        if (!isInContentFile(file) && matchingExternalRoots(normalized).isEmpty()) {
            return removeManifest(path)
        }
        val changed = updateManifest(file)
        rootsDirty = true
        return changed
    }

    private fun updateManifest(file: VirtualFile): Boolean {
        val path = normalizePath(file.path)
        val inContent = isInContentFile(file)
        val matchingRoots = if (inContent) emptyList() else matchingExternalRoots(path)
        if (!inContent && matchingRoots.isEmpty()) {
            return removeManifest(path)
        }
        var changed = false
        var rootsAffected = false
        if (inContent) {
            val previous = contentManifests.put(path, file)
            if (previous !== file) {
                changed = true
                rootsAffected = true
            }
            for (data in externalRoots.values) {
                if (data.manifests.remove(path) != null) {
                    changed = true
                    rootsAffected = true
                }
            }
        } else {
            if (contentManifests.remove(path) != null) {
                changed = true
                rootsAffected = true
            }
            val matchingPaths = matchingRoots.mapTo(HashSet()) { it.first }
            for ((_, data) in matchingRoots) {
                val previous = data.manifests.put(path, file)
                if (previous !== file) {
                    changed = true
                    rootsAffected = true
                }
            }
            for ((rootPath, data) in externalRoots) {
                if (rootPath !in matchingPaths && data.manifests.remove(path) != null) {
                    changed = true
                    rootsAffected = true
                }
            }
        }
        val previousDeps = manifestDeps[path]
        val deps = resolveManifestDeps(file)
        manifestDeps[path] = deps
        if (previousDeps != deps) {
            changed = true
            rootsAffected = true
        }
        if (rootsAffected) rootsDirty = true
        return changed
    }

    private fun removeManifest(path: String): Boolean {
        var changed = false
        if (contentManifests.remove(path) != null) {
            changed = true
            rootsDirty = true
        }
        for (data in externalRoots.values) {
            if (data.manifests.remove(path) != null) {
                changed = true
                rootsDirty = true
            }
        }
        if (manifestDeps.remove(path) != null) {
            changed = true
            rootsDirty = true
        }
        return changed
    }

    private fun applyDirtyDir(path: String): Boolean {
        val directory = findFile(path)
        if (directory != null && directory.isValid) {
            if (!directory.isDirectory) return false
            if (!isDirectoryInScope(directory)) return false
            return scanDirectory(directory, isInContentFile(directory))
        }
        return removeTrackedUnder(path)
    }

    private fun isDirectoryInScope(directory: VirtualFile): Boolean {
        if (!isScannableDirectory(directory.name)) return false
        if (isInContentFile(directory)) return true
        val directoryPath = normalizePath(directory.path)
        return externalRoots.keys.any { isPathUnderRoot(directoryPath, it, includeRoot = true) }
    }

    private fun scanDirectory(directory: VirtualFile, contentScope: Boolean): Boolean {
        var changed = false
        val seenFiles = HashSet<String>()
        val seenManifests = HashSet<String>()
        val stack = ArrayDeque<VirtualFile>()
        stack.addLast(directory)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            for (child in current.children) {
                if (child.isDirectory) {
                    if (isScannableDirectory(child.name)) stack.addLast(child)
                } else {
                    val path = normalizePath(child.path)
                    when {
                        child.extension == "rs" -> seenFiles += path
                        child.name == CARGO_TOML -> seenManifests += path
                    }
                    if (scanFileEntry(child, contentScope)) changed = true
                }
            }
        }
        val directoryPath = normalizePath(directory.path)
        val prefix = "$directoryPath/"
        val staleFiles = filesByPath.keys.filter {
            (it == directoryPath || it.startsWith(prefix)) && it !in seenFiles
        }
        for (stalePath in staleFiles) {
            if (removeRustPath(stalePath)) changed = true
        }
        val trackedManifests = LinkedHashSet<String>()
        trackedManifests += contentManifests.keys
        for (data in externalRoots.values) trackedManifests += data.manifests.keys
        for (manifestPath in trackedManifests) {
            if ((manifestPath == directoryPath || manifestPath.startsWith(prefix)) && manifestPath !in seenManifests) {
                if (removeManifest(manifestPath)) changed = true
            }
        }
        return changed
    }

    private fun rescanContentRoots(): Boolean {
        var changed = false
        val seenFiles = HashSet<String>()
        val seenManifests = HashSet<String>()
        val projectFileIndex = ProjectFileIndex.getInstance(project)
        projectFileIndex.iterateContent { file ->
            if (file.isValid && !file.isDirectory) {
                val path = normalizePath(file.path)
                when {
                    file.extension == "rs" -> {
                        seenFiles += path
                        if (scanFileEntry(file, contentScope = true)) changed = true
                    }
                    file.name == CARGO_TOML -> {
                        seenManifests += path
                        if (scanFileEntry(file, contentScope = true)) changed = true
                    }
                    file.name == CARGO_LOCK -> {
                        if (scanFileEntry(file, contentScope = true)) changed = true
                    }
                }
            }
            true
        }
        for (path in contentFiles.toList()) {
            if (path in seenFiles) continue
            if (externalRoots.values.any { path in it.files }) {
                if (contentFiles.remove(path)) changed = true
            } else if (removeRustPath(path)) {
                changed = true
            }
        }
        for (path in contentManifests.keys.toList()) {
            if (path in seenManifests) continue
            contentManifests.remove(path)
            if (externalRoots.values.none { path in it.manifests }) {
                manifestDeps.remove(path)
            }
            rootsDirty = true
            changed = true
        }
        return changed
    }

    private fun scanExternalRoot(root: VirtualFile) {
        val stack = ArrayDeque<VirtualFile>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val directory = stack.removeLast()
            for (child in directory.children) {
                if (child.isDirectory) {
                    if (isScannableDirectory(child.name)) stack.addLast(child)
                } else {
                    scanFileEntry(child, contentScope = false)
                }
            }
        }
    }

    private fun scanFileEntry(file: VirtualFile, contentScope: Boolean): Boolean {
        if (!file.isValid || file.isDirectory) return false
        val path = normalizePath(file.path)
        when {
            file.extension == "rs" -> {
                if (contentScope || isInContentFile(file)) {
                    var changed = contentFiles.add(path)
                    if (loadRecord(file)) changed = true
                    return changed
                }
                val roots = matchingExternalRoots(path)
                if (roots.isEmpty()) return false
                var changed = false
                for ((_, data) in roots) {
                    if (data.files.add(path)) changed = true
                }
                if (loadRecord(file)) changed = true
                return changed
            }
            file.name == CARGO_TOML -> return updateManifest(file)
            file.name == CARGO_LOCK -> {
                if (contentScope || isInContentFile(file) || matchingExternalRoots(path).isNotEmpty()) {
                    rootsDirty = true
                }
                return false
            }
            else -> return false
        }
    }

    private fun loadRecord(file: VirtualFile, force: Boolean = false): Boolean {
        val path = normalizePath(file.path)
        if (!force && filesByPath[path] === file) return false
        val text = readCurrentText(file) ?: return removeRustPath(path)
        val record = FileRecord.parse(path, text, features)
        val recordChanged = registry.put(record)
        val previousFile = filesByPath.put(path, file)
        return recordChanged || previousFile !== file
    }

    private fun removeRustPath(path: String): Boolean {
        var changed = false
        if (contentFiles.remove(path)) changed = true
        for (data in externalRoots.values) {
            if (data.files.remove(path)) changed = true
        }
        if (registry.remove(path)) changed = true
        if (filesByPath.remove(path) != null) changed = true
        return changed
    }

    private fun removeTrackedUnder(path: String): Boolean {
        val prefix = "$path/"
        var changed = false
        val tracked = filesByPath.keys.filter { it == path || it.startsWith(prefix) }
        for (trackedPath in tracked) {
            if (contentFiles.remove(trackedPath)) changed = true
            for (data in externalRoots.values) {
                if (data.files.remove(trackedPath)) changed = true
            }
            if (registry.remove(trackedPath)) changed = true
            if (filesByPath.remove(trackedPath) != null) changed = true
        }
        val contentManifestPaths = contentManifests.keys.filter { it == path || it.startsWith(prefix) }
        for (manifestPath in contentManifestPaths) {
            contentManifests.remove(manifestPath)
            manifestDeps.remove(manifestPath)
            changed = true
            rootsDirty = true
        }
        for (data in externalRoots.values) {
            val manifestPaths = data.manifests.keys.filter { it == path || it.startsWith(prefix) }
            for (manifestPath in manifestPaths) {
                data.manifests.remove(manifestPath)
                manifestDeps.remove(manifestPath)
                changed = true
                rootsDirty = true
            }
        }
        val staleDeps = manifestDeps.keys.filter { it == path || it.startsWith(prefix) }
        for (manifestPath in staleDeps) {
            manifestDeps.remove(manifestPath)
            changed = true
            rootsDirty = true
        }
        if (externalRoots.keys.any { it == path || it.startsWith(prefix) }) {
            rootsDirty = true
        }
        return changed
    }

    private fun reconcileExternalRoots(): Boolean {
        refreshContentRoots()
        val dependencySnapshot = project.service<CargoDependencySources>().roots(contentManifests.values.toList())
        val queue = ArrayDeque<String>()
        val enqueued = HashSet<String>()
        val visited = HashSet<String>()
        val desired = LinkedHashSet<String>()

        fun enqueue(path: String) {
            val normalized = normalizePath(path)
            if (enqueued.add(normalized)) queue.addLast(normalized)
        }

        for ((manifestPath, manifest) in contentManifests) {
            val deps = manifestDeps[manifestPath] ?: resolveManifestDeps(manifest).also {
                manifestDeps[manifestPath] = it
            }
            for (dep in deps) enqueue(dep)
        }
        for (root in dependencySnapshot.roots) {
            if (!root.isValid || !root.isDirectory || isInContentFile(root)) continue
            enqueue(root.path)
        }

        var changed = false
        val staleRoots = ArrayList<ExternalRoot>()

        while (queue.isNotEmpty()) {
            val rootPath = queue.removeFirst()
            if (!visited.add(rootPath)) continue
            val existing = externalRoots[rootPath]
            val directory = if (existing != null && existing.root.isValid && existing.root.isDirectory) {
                existing.root
            } else {
                findFile(rootPath)
            }
            if (directory == null || !directory.isValid || !directory.isDirectory || isInContentFile(directory)) {
                continue
            }
            val rootData = if (existing != null && existing.root === directory) {
                existing
            } else {
                if (existing != null) {
                    externalRoots.remove(rootPath)
                    staleRoots += existing
                }
                val created = ExternalRoot(directory)
                externalRoots[rootPath] = created
                changed = true
                scanExternalRoot(directory)
                created
            }
            desired += rootPath
            for (manifest in rootData.manifests.values) {
                val manifestPath = normalizePath(manifest.path)
                val deps = manifestDeps[manifestPath] ?: resolveManifestDeps(manifest).also {
                    manifestDeps[manifestPath] = it
                }
                for (dep in deps) enqueue(dep)
            }
        }

        val stalePaths = externalRoots.keys.filter { it !in desired }
        for (rootPath in stalePaths) {
            val removed = externalRoots.remove(rootPath) ?: continue
            staleRoots += removed
            changed = true
        }

        for (stale in staleRoots) {
            for (filePath in stale.files.toList()) {
                if (!isPathCovered(filePath) && removeRustPath(filePath)) {
                    changed = true
                }
            }
            for (manifestPath in stale.manifests.keys.toList()) {
                if (!isManifestCovered(manifestPath)) {
                    manifestDeps.remove(manifestPath)
                }
            }
        }

        dependencyVersion = dependencySnapshot.version
        return changed
    }

    private fun isPathCovered(path: String): Boolean {
        if (path in contentFiles) return true
        return externalRoots.values.any { path in it.files }
    }

    private fun isTrackedPath(path: String): Boolean {
        if (path in contentFiles || path in contentManifests || path in filesByPath) return true
        for (data in externalRoots.values) {
            if (path in data.files || path in data.manifests) return true
        }
        if (contentRootPaths.any { isPathUnderRoot(path, it, includeRoot = true) }) return true
        return externalRoots.keys.any { isPathUnderRoot(path, it, includeRoot = true) }
    }

    private fun isManifestCovered(path: String): Boolean {
        if (path in contentManifests) return true
        return externalRoots.values.any { path in it.manifests }
    }

    private fun matchingExternalRoots(path: String): List<Pair<String, ExternalRoot>> {
        var matches: MutableList<Pair<String, ExternalRoot>>? = null
        for ((rootPath, data) in externalRoots) {
            if (!data.root.isValid || !data.root.isDirectory) continue
            if (isPathUnderRoot(path, rootPath)) {
                if (matches == null) matches = ArrayList()
                matches += rootPath to data
            }
        }
        return matches ?: emptyList()
    }

    private fun isInContentFile(file: VirtualFile): Boolean {
        val path = normalizePath(file.path)
        if (path in contentFiles) return true
        if (ProjectFileIndex.getInstance(project).isInContent(file)) return true
        return contentRootPaths.any { isPathUnderRoot(path, it, includeRoot = true) }
    }

    private fun refreshContentRoots() {
        contentRootPaths = ProjectRootManager.getInstance(project).contentRoots.map { normalizePath(it.path) }
    }

    private fun buildSnapshot(): Snapshot = Snapshot(
        registry = registry.snapshot(),
        filesByPath = LinkedHashMap(filesByPath),
        scannedRoots = externalRoots.keys.toList(),
        scannedFiles = filesByPath.size,
    )

    private fun isPathUnderRoot(path: String, rootPath: String, includeRoot: Boolean = false): Boolean {
        val root = rootPath.trimEnd('/')
        if (path == root) return includeRoot
        val prefix = "$root/"
        if (!path.startsWith(prefix)) return false
        val relative = path.substring(prefix.length)
        return relative.split('/').none { it == TARGET_DIR || it.startsWith(".") }
    }

    private fun readCurrentText(file: VirtualFile): String? {
        val documentManager = FileDocumentManager.getInstance()
        val document = documentManager.getCachedDocument(file)
        if (document != null && documentManager.isDocumentUnsaved(document)) {
            return document.text
        }
        return try {
            VfsUtilCore.loadText(file)
        } catch (_: IOException) {
            null
        }
    }

    private fun resolveManifestDeps(manifest: VirtualFile): Set<String> {
        if (!manifest.isValid) return emptySet()
        val text = readCurrentText(manifest) ?: return emptySet()
        val deps = LinkedHashSet<String>()
        for (relative in CargoPathDependencies.parse(text)) {
            val directory = resolveDirectory(manifest.parent, relative) ?: continue
            if (!isInContentFile(directory)) {
                deps += normalizePath(directory.path)
            }
        }
        return deps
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

    private fun findFile(path: String): VirtualFile? =
        LocalFileSystem.getInstance().findFileByPath(normalizePath(path))

    private fun joinPath(parent: String, child: String): String =
        normalizePath(parent.trimEnd('/') + "/" + child)

    private fun normalizePath(path: String): String = FileUtil.toSystemIndependentName(path)

    private fun fileName(path: String): String = path.substringAfterLast('/')

    private fun isRustFileName(name: String): Boolean = name.endsWith(".rs")

    private fun isRegistryFileName(name: String): Boolean =
        isRustFileName(name) || name == CARGO_TOML || name == CARGO_LOCK

    private fun isScannableDirectory(name: String): Boolean =
        name != TARGET_DIR && !name.startsWith(".")

    companion object {
        private const val CARGO_TOML = "Cargo.toml"
        private const val CARGO_LOCK = "Cargo.lock"
        private const val TARGET_DIR = "target"
    }
}
