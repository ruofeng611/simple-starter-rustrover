package com.simplestarter.rustrover.core.config.cargo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CargoMetadataTest {

    private val metadata = """
        {
          "workspace_root": "C:/work/app",
          "packages": [
            {"name":"app","manifest_path":"C:/work/app/Cargo.toml"},
            {"name":"simple-starter-core","manifest_path":"C:/cargo/registry/src/index/simple-starter-core-0.1.0/Cargo.toml"},
            {"name":"simple-starter-web","manifest_path":"C:/cargo/git/checkouts/framework/simple-starter-web/Cargo.toml"}
          ]
        }
    """.trimIndent()

    @Test
    fun `parses packages and workspace root`() {
        val parsed = CargoMetadata.parse(metadata)

        assertEquals("C:/work/app", parsed?.workspaceRoot)
        assertEquals(
            listOf("app", "simple-starter-core", "simple-starter-web"),
            parsed?.packages?.map { it.name },
        )
    }

    @Test
    fun `filters simple starter packages and maps manifest to source directory`() {
        assertEquals(
            listOf(
                "C:/cargo/registry/src/index/simple-starter-core-0.1.0",
                "C:/cargo/git/checkouts/framework/simple-starter-web",
            ),
            CargoMetadata.dependencySourceDirectories(metadata),
        )
    }

    @Test
    fun `does not match packages with a longer non separator suffix`() {
        val json = """
            {"packages":[
              {"name":"simple-starterfoo","manifest_path":"C:/x/foo/Cargo.toml"},
              {"name":"other-simple-starter","manifest_path":"C:/x/other/Cargo.toml"}
            ]}
        """.trimIndent()

        assertEquals(emptyList(), CargoMetadata.dependencySourceDirectories(json))
    }

    @Test
    fun `matches the exact simple starter package name`() {
        val json = """
            {"packages":[
              {"name":"simple-starter","manifest_path":"C:/x/framework/Cargo.toml"}
            ]}
        """.trimIndent()

        assertEquals(listOf("C:/x/framework"), CargoMetadata.dependencySourceDirectories(json))
    }

    @Test
    fun `supports windows manifest paths`() {
        val json = """
            {"packages":[
              {"name":"simple-starter-core","manifest_path":"C:\\repo\\framework\\core\\Cargo.toml"}
            ]}
        """.trimIndent()

        assertEquals(
            listOf("C:\\repo\\framework\\core"),
            CargoMetadata.dependencySourceDirectories(json),
        )
    }

    @Test
    fun `builds offline locked metadata arguments`() {
        assertEquals(
            listOf(
                "metadata",
                "--format-version",
                "1",
                "--manifest-path",
                "C:/work/app/Cargo.toml",
                "--offline",
                "--locked",
            ),
            CargoMetadata.arguments("C:/work/app/Cargo.toml", locked = true),
        )
    }

    @Test
    fun `omits locked when the project has no lock file`() {
        assertEquals(
            listOf(
                "metadata",
                "--format-version",
                "1",
                "--manifest-path",
                "C:/work/app/Cargo.toml",
                "--offline",
            ),
            CargoMetadata.arguments("C:/work/app/Cargo.toml", locked = false),
        )
    }

    @Test
    fun `returns null for malformed json`() {
        assertNull(CargoMetadata.parse("{"))
    }
}

