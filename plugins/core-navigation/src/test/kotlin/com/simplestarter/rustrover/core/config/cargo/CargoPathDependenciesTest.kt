package com.simplestarter.rustrover.core.config.cargo

import kotlin.test.Test
import kotlin.test.assertEquals

class CargoPathDependenciesTest {

    @Test
    fun `collects inline and table path dependencies`() {
        val text = """
            [package]
            name = "sample"

            [dependencies]
            a = { path = "../a" }
            "quoted-dep" = { version = "1", path = "../b" }

            [dev-dependencies.c]
            path = "../c"

            [target.'cfg(unix)'.dependencies]
            d = { path = "../d" }

            [workspace.dependencies]
            e = { path = "../e" }
        """.trimIndent()

        assertEquals(
            listOf("../a", "../b", "../c", "../d", "../e"),
            CargoPathDependencies.parse(text),
        )
    }

    @Test
    fun `ignores lib source path and non dependency tables`() {
        val text = """
            [lib]
            path = "src/lib.rs"

            [package]
            name = "sample"

            [dependencies]
            serde = "1.0"
        """.trimIndent()

        assertEquals(emptyList(), CargoPathDependencies.parse(text))
    }
}
