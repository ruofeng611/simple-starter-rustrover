package com.simplestarter.rustrover.core.config.cargo

import java.io.File

/**
 * 从 Cargo.lock 定位已下载的依赖源码目录。
 *
 * `cargo metadata --offline --locked` 在镜像索引未同步、锁文件刚更新等情况下可能失败，
 * 而锁文件已经记录了确切的包名与版本，可以直接在 CARGO_HOME 的 registry 源码目录中找到，
 * 不需要启动 cargo，也不访问网络。
 */
object CargoLock {

    data class PackageRef(val name: String, val version: String)

    /** 提取锁文件中 simple-starter 系的包（按名称、版本去重排序）。 */
    fun packages(
        text: String,
        prefix: String = CargoMetadata.DEFAULT_PACKAGE_PREFIX,
    ): List<PackageRef> {
        val result = LinkedHashSet<PackageRef>()
        var name: String? = null
        var version: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("[")) {
                addIfDependency(result, name, version, prefix)
                name = null
                version = null
                continue
            }
            val separator = line.indexOf('=')
            if (separator <= 0) continue
            val key = line.substring(0, separator).trim()
            val value = line.substring(separator + 1).trim().trim('"')
            when (key) {
                "name" -> name = value
                "version" -> version = value
            }
        }
        addIfDependency(result, name, version, prefix)
        return result.sortedWith(compareBy({ it.name }, { it.version }))
    }

    /**
     * 在 [cargoHome] 的 registry 源码目录中定位包目录。
     *
     * 同一版本可能同时存在于多个镜像源目录，按路径排序取第一个带 `.cargo-ok`
     * 完成标记的目录；网络中断留下的半解压目录没有该标记，会被跳过并尝试下一个镜像。
     */
    fun sourceDirectories(packages: List<PackageRef>, cargoHome: File): List<String> {
        val registries = File(cargoHome, "registry/src")
            .listFiles { file -> file.isDirectory }
            ?.sortedBy { it.path }
            ?: return emptyList()
        val roots = LinkedHashSet<String>()
        for (pkg in packages) {
            val directoryName = "${pkg.name}-${pkg.version}"
            for (registry in registries) {
                val directory = File(registry, directoryName)
                if (directory.isDirectory && File(directory, EXTRACTED_MARKER).isFile) {
                    roots += directory.path
                    break
                }
            }
        }
        return roots.toList()
    }

    /** 与 cargo 保持一致：优先 CARGO_HOME，未设置时退回 `~/.cargo`。 */
    fun cargoHome(): File {
        val configured = System.getenv("CARGO_HOME")
        if (!configured.isNullOrBlank()) return File(configured)
        return File(System.getProperty("user.home") ?: ".", ".cargo")
    }

    private fun addIfDependency(
        result: MutableSet<PackageRef>,
        name: String?,
        version: String?,
        prefix: String,
    ) {
        if (name == null || version == null) return
        if (name != prefix && !name.startsWith("$prefix-")) return
        result += PackageRef(name, version)
    }

    private const val EXTRACTED_MARKER = ".cargo-ok"
}
