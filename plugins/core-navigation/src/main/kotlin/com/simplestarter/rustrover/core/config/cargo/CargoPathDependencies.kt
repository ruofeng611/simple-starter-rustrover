package com.simplestarter.rustrover.core.config.cargo

/**
 * 从 Cargo.toml 中提取 `path = "..."` 形式的依赖路径。
 *
 * 只处理依赖/补丁表，避免把 `[lib] path = "src/lib.rs"` 这类源码路径当作目录扫描。
 */
object CargoPathDependencies {

    fun parse(text: String): List<String> {
        if (!text.contains("path")) return emptyList()
        val paths = LinkedHashSet<String>()
        var inDependencySection = false
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (trimmed.startsWith("[")) {
                val header = trimmed.substringAfter('[').substringBefore(']')
                inDependencySection = header.contains("dependencies") || header.contains("patch")
                continue
            }
            if (!inDependencySection) continue
            val match = TABLE_PATH.find(trimmed) ?: INLINE_PATH.find(trimmed) ?: continue
            paths += match.groupValues[1]
        }
        return paths.toList()
    }

    private val TABLE_PATH = Regex("""^path\s*=\s*"([^"]+)"""")

    private val INLINE_PATH =
        Regex("""^(?:[A-Za-z0-9_-]+|"[^"]+")\s*=\s*\{[^}]*\bpath\s*=\s*"([^"]+)"""")
}
