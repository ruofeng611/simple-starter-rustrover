package com.simplestarter.rustrover.core.config.cargo

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * `cargo metadata --format-version 1` 输出中与源码扫描相关的字段。
 *
 * 只依赖 JSON 文本，不启动进程，便于单元测试；进程执行由
 * [CargoDependencySources] 负责。
 */
object CargoMetadata {

    const val DEFAULT_PACKAGE_PREFIX = "simple-starter"

    data class Package(val name: String, val manifestPath: String)

    data class Metadata(val workspaceRoot: String?, val packages: List<Package>)

    /** 离线且锁定 Cargo.lock，避免打开项目时访问网络或改写用户锁文件。 */
    fun arguments(manifestPath: String, locked: Boolean): List<String> = buildList {
        add("metadata")
        add("--format-version")
        add("1")
        add("--manifest-path")
        add(manifestPath)
        add("--offline")
        if (locked) add("--locked")
    }

    fun parse(json: String): Metadata? {
        val root = runCatching { JsonParser.parseString(json) }.getOrNull()
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?: return null
        val packages = root.get("packages")
            ?.takeIf { it.isJsonArray }
            ?.asJsonArray
            ?: return null
        return Metadata(
            workspaceRoot = root.string("workspace_root"),
            packages = packages.mapNotNull { element ->
                val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val name = obj.string("name") ?: return@mapNotNull null
                val manifestPath = obj.string("manifest_path") ?: return@mapNotNull null
                Package(name, manifestPath)
            },
        )
    }

    /** simple-starter 依赖包的源码根；按 manifest 所在目录去重。 */
    fun dependencySourceDirectories(
        json: String,
        packagePrefix: String = DEFAULT_PACKAGE_PREFIX,
    ): List<String> {
        val metadata = parse(json) ?: return emptyList()
        return metadata.packages.asSequence()
            .filter { isDependencyPackage(it.name, packagePrefix) }
            .mapNotNull { parentDirectory(it.manifestPath) }
            .distinct()
            .toList()
    }

    /** 同时兼容 Windows 反斜杠与 Unix 正斜杠，返回 null 表示没有父目录。 */
    fun parentDirectory(manifestPath: String): String? {
        val end = manifestPath.lastIndexOfAny(charArrayOf('/', '\\'))
        return if (end > 0) manifestPath.substring(0, end) else null
    }

    private fun isDependencyPackage(name: String, prefix: String): Boolean =
        name == prefix || name.startsWith("$prefix-")

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString
}
