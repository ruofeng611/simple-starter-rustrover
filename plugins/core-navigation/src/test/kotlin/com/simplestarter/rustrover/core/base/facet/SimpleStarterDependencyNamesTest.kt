package com.simplestarter.rustrover.core.base.facet

import kotlin.test.Test
import kotlin.test.assertEquals

class SimpleStarterDependencyNamesTest {

    @Test
    fun `finds plain quoted and renamed inline dependencies`() {
        val text = """
            [package]
            name = "sample"

            [dependencies]
            simple-starter-core = "0.5"
            "simple-starter-web" = { version = "0.5" }
            my_core = { package = "simple-starter-core", path = "../core" }
            serde = { package = "serde", version = "1" }
        """.trimIndent()

        assertEquals(
            listOf("simple-starter-core", "simple-starter-web"),
            SimpleStarterDependencyNames.parse(text),
        )
    }

    @Test
    fun `finds dependency and patch subtables`() {
        val text = """
            [dependencies.simple-starter-core]
            path = "../core"

            [dev-dependencies.alias]
            package = "simple-starter-web"

            [build-dependencies]
            aliased = { package = "simple-starter-schedule" }

            [patch.crates-io]
            simple-starter-security = { path = "../security" }

            [patch.crates-io.other]
            package = "simple-starter-web"
        """.trimIndent()

        assertEquals(
            listOf(
                "simple-starter-core",
                "simple-starter-schedule",
                "simple-starter-security",
                "simple-starter-web",
            ),
            SimpleStarterDependencyNames.parse(text),
        )
    }

    @Test
    fun `finds workspace and target dependencies but ignores other tables`() {
        val text = """
            [workspace]
            members = []

            [workspace.dependencies]
            simple-starter-core = { path = "../core" }

            [workspace.dependencies.other]
            package = "simple-starter-web"

            [target.'cfg(unix)'.dependencies]
            alias = { package = "simple-starter-schedule" }

            [target.'cfg(windows)'.dependencies.simple-starter-security]
            path = "../security"

            [lib]
            path = "src/lib.rs"

            [package.metadata.dependencies]
            fake = { package = "simple-starter-core" }
        """.trimIndent()

        assertEquals(
            listOf(
                "simple-starter-core",
                "simple-starter-schedule",
                "simple-starter-security",
                "simple-starter-web",
            ),
            SimpleStarterDependencyNames.parse(text),
        )
    }

    @Test
    fun `ignores non matching names and comments`() {
        val text = """
            # simple-starter-core = "0.5"
            [dependencies]
            simple-starterish = "0.5"
            my-simple-starter = "0.5"
            serde = "1.0" # simple-starter-web = "0.5"
        """.trimIndent()

        assertEquals(emptyList(), SimpleStarterDependencyNames.parse(text))
    }

    @Test
    fun `inline table stops before closing brace and trailing comment`() {
        val text = """
            [dependencies]
            foo = { version = "0.1" } # package = "simple-starter-core"
            bar = { description = "package = 'simple-starter-web'", version = "0.1" }
            baz = { package = "simple-starter-schedule" } # package = "simple-starter-core"
        """.trimIndent()

        assertEquals(listOf("simple-starter-schedule"), SimpleStarterDependencyNames.parse(text))
    }

    @Test
    fun `quoted table keys containing closing bracket and array tables`() {
        val text = """
            [dependencies."x]y"]
            package = "simple-starter-web"

            ["dependencies"]
            simple-starter-core = "0.5"

            [[dependencies.array_table]]
            package = "simple-starter-security"
        """.trimIndent()

        assertEquals(
            listOf("simple-starter-core", "simple-starter-web"),
            SimpleStarterDependencyNames.parse(text),
        )
    }

    @Test
    fun `reads quoted package keys in dependency subtables`() {
        val text = """
            [dependencies.core_alias]
            "package" = "simple-starter-core"

            [dependencies.web_alias]
            'package' = 'simple-starter-web'
        """.trimIndent()

        assertEquals(
            listOf("simple-starter-core", "simple-starter-web"),
            SimpleStarterDependencyNames.parse(text),
        )
    }

    @Test
    fun `reads dotted dependency keys`() {
        val text = """
            [dependencies]
            simple-starter-core.version = "0.5"
            "simple-starter-web".features = ["macros"]
            alias.package = "simple-starter-schedule"
            other.package = "serde"
        """.trimIndent()

        assertEquals(
            listOf("simple-starter-core", "simple-starter-schedule", "simple-starter-web"),
            SimpleStarterDependencyNames.parse(text),
        )
    }
}
