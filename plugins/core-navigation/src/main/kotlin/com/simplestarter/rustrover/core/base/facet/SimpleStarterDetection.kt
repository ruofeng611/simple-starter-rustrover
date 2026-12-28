package com.simplestarter.rustrover.core.base.facet

import com.intellij.openapi.vfs.VirtualFile

/**
 * 单个 Cargo.toml 的探测结果。
 *
 * [manifest] 保存命中的文件，供通知展示和后续跳转使用；
 * [crates] 是该文件内识别到的 simple-starter 系依赖名（已去重排序）。
 */
data class SimpleStarterManifest(
    val manifest: VirtualFile,
    val crates: List<String>,
)

/**
 * 整个项目的探测汇总。
 *
 * 只保存命中项，其余状态由 [hits] 派生，
 * 避免"布尔标记与列表内容不同步"的冗余状态。
 */
data class SimpleStarterDetection(
    val hits: List<SimpleStarterManifest>,
) {
    /** 任一处 manifest 命中即视为项目依赖 simple-starter。 */
    val detected: Boolean get() = hits.isNotEmpty()

    /** 跨 manifest 去重后的依赖名，用于通知和启动日志的汇总展示。 */
    val crates: List<String> get() = hits.flatMap { it.crates }.distinct().sorted()

    companion object {
        /** 未命中时的共享空结果，调用方无需自己构造空列表。 */
        val NOT_DETECTED = SimpleStarterDetection(emptyList())
    }
}
