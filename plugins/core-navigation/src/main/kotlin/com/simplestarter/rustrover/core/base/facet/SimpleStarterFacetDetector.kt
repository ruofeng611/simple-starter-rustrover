package com.simplestarter.rustrover.core.base.facet

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import java.io.IOException

/**
 * 项目级 simple-starter 依赖探测。
 *
 * RustRover 的 Rust 支持没有公开 PSI，无法按语法树解析 Cargo.toml，
 * 因此这里采用文本扫描：遍历项目内容根中的 Cargo.toml，识别依赖声明。
 * 只依赖 VFS 与纯文本，不需要 Rust 插件参与，也不受索引状态影响。
 *
 * 以轻量服务形式注册（[@Service] 注解，项目级），首次访问时由平台注入 [Project] 并实例化。
 */
@Service(Service.Level.PROJECT)
class SimpleStarterFacetDetector(private val project: Project) {

    @Volatile
    private var lastDetection: SimpleStarterDetection? = null

    /**
     * 扫描当前项目内容根下的全部 Cargo.toml，并缓存结果供高频只读调用。
     *
     * 调用方需持有读锁（read action）；本方法不自行加锁。
     */
    fun detect(): SimpleStarterDetection {
        val hits = mutableListOf<SimpleStarterManifest>()
        // iterateContent 只遍历项目内容根，天然跳过 .git、构建产物等非项目文件
        ProjectFileIndex.getInstance(project).iterateContent { file ->
            if (!file.isDirectory && file.name == CARGO_TOML) {
                val crates = readDependencyNames(file)
                if (crates.isNotEmpty()) {
                    hits += SimpleStarterManifest(file, crates)
                }
            }
            // 返回 true 表示继续遍历，返回 false 会提前结束
            true
        }
        return if (hits.isEmpty()) {
            SimpleStarterDetection.NOT_DETECTED
        } else {
            // 按路径排序，保证通知和日志的输出顺序稳定
            SimpleStarterDetection(hits.sortedBy { it.manifest.path })
        }.also { lastDetection = it }
    }

    /**
     * 最近一次探测结果，尚未探测时为 null。
     *
     * 只读内存缓存，不触碰 VFS 与索引，可在图标绘制等高频路径上调用。
     */
    fun cachedDetection(): SimpleStarterDetection? = lastDetection

    /**
     * 从单个 Cargo.toml 中提取 simple-starter 系依赖名。
     *
     * 读取失败（文件被删除、IO 异常等）按"无依赖"处理，
     * 避免单个坏文件中断整个项目的探测。
     */
    private fun readDependencyNames(file: VirtualFile): List<String> {
        val text = try {
            VfsUtilCore.loadText(file)
        } catch (_: IOException) {
            return emptyList()
        }
        return SimpleStarterDependencyNames.parse(text)
    }

    companion object {
        private const val CARGO_TOML = "Cargo.toml"
    }
}
