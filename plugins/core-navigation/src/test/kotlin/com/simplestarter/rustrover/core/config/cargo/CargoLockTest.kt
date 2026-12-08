package com.simplestarter.rustrover.core.config.cargo

import java.io.File
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertEquals

class CargoLockTest {

    private val lock = """
        version = 4

        [[package]]
        name = "app"
        version = "0.1.0"
        dependencies = [
         "simple-starter-core",
        ]

        [[package]]
        name = "simple-starter-core"
        version = "0.1.0"
        source = "registry+https://github.com/rust-lang/crates.io-index"
        checksum = "abc"

        [[package]]
        name = "simple-starter-web"
        version = "0.1.0"
        source = "registry+https://github.com/rust-lang/crates.io-index"

        [[package]]
        name = "simple-starter-core"
        version = "0.1.0"
    """.trimIndent()

    @Test
    fun `extracts dependency packages and ignores unrelated entries`() {
        assertEquals(
            listOf(
                CargoLock.PackageRef("simple-starter-core", "0.1.0"),
                CargoLock.PackageRef("simple-starter-web", "0.1.0"),
            ),
            CargoLock.packages(lock),
        )
    }

    @Test
    fun `resolves downloaded source in the first registry directory`() {
        val cargoHome = Files.createTempDirectory("cargo-lock-test").toFile()
        try {
            val first = extracted(cargoHome, "a-mirror", "simple-starter-core-0.1.0")
            extracted(cargoHome, "b-mirror", "simple-starter-core-0.1.0")
            val web = extracted(cargoHome, "a-mirror", "simple-starter-web-0.1.0")

            assertEquals(
                listOf(first.toFile().path, web.toFile().path),
                CargoLock.sourceDirectories(CargoLock.packages(lock), cargoHome),
            )
        } finally {
            cargoHome.deleteRecursively()
        }
    }

    @Test
    fun `skips incomplete extraction and falls back to another mirror`() {
        val cargoHome = Files.createTempDirectory("cargo-lock-test").toFile()
        try {
            // 网络中断留下的半解压目录：没有 .cargo-ok
            Files.createDirectories(
                cargoHome.resolve("registry/src/a-mirror/simple-starter-core-0.1.0").toPath(),
            )
            val complete = extracted(cargoHome, "b-mirror", "simple-starter-core-0.1.0")

            assertEquals(
                listOf(complete.toFile().path),
                CargoLock.sourceDirectories(
                    listOf(CargoLock.PackageRef("simple-starter-core", "0.1.0")),
                    cargoHome,
                ),
            )
        } finally {
            cargoHome.deleteRecursively()
        }
    }

    @Test
    fun `skips packages that are not downloaded`() {
        val cargoHome = Files.createTempDirectory("cargo-lock-test").toFile()
        try {
            assertEquals(emptyList(), CargoLock.sourceDirectories(CargoLock.packages(lock), cargoHome))
        } finally {
            cargoHome.deleteRecursively()
        }
    }

    private fun extracted(cargoHome: File, registry: String, directory: String) =
        cargoHome.resolve("registry/src/$registry/$directory").toPath()
            .createDirectories()
            .also { it.resolve(".cargo-ok").toFile().createNewFile() }
}
