package com.simplestarter.rustrover.core.base.cargo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CargoDependencySourcesTest {

    @Test
    fun `single manifest is its own workspace root`() {
        val manifest = "D:/work/test-practice/Cargo.toml"
        assertFalse(CargoDependencySources.hasAncestorManifest(manifest, setOf(manifest)))
    }

    @Test
    fun `nested crate has an ancestor workspace manifest`() {
        val root = "D:/work/simple-starter/Cargo.toml"
        val nested = "D:/work/simple-starter/crates/core/Cargo.toml"
        assertTrue(CargoDependencySources.hasAncestorManifest(nested, setOf(root, nested)))
    }

    @Test
    fun `sibling crates without a workspace manifest are both roots`() {
        val first = "D:/work/app/crates/a/Cargo.toml"
        val second = "D:/work/app/crates/b/Cargo.toml"
        val all = setOf(first, second)
        assertFalse(CargoDependencySources.hasAncestorManifest(first, all))
        assertFalse(CargoDependencySources.hasAncestorManifest(second, all))
    }

    @Test
    fun `backslash manifest path matches normalized ancestor`() {
        val root = "D:/work/simple-starter/Cargo.toml"
        val nested = "D:\\work\\simple-starter\\crates\\web\\Cargo.toml"
        assertTrue(CargoDependencySources.hasAncestorManifest(nested, setOf(root)))
    }

    @Test
    fun `lock fallback must cover every missing metadata root`() {
        val web = "C:/cargo/registry/src/mirror-a/simple-starter-web-0.5.0"
        val core = "C:/cargo/registry/src/mirror-a/simple-starter-core-0.5.0"
        val partial = listOf("C:/cargo/registry/src/mirror-b/simple-starter-web-0.5.0")
        val complete = partial + "C:/cargo/registry/src/mirror-b/simple-starter-core-0.5.0"

        assertEquals(listOf(core), CargoDependencySources.uncoveredRoots(listOf(web, core), partial))
        assertTrue(CargoDependencySources.uncoveredRoots(listOf(web, core), complete).isEmpty())
        assertTrue(CargoDependencySources.uncoveredRoots(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `deleted path dependency is not covered by same named registry directory`() {
        val pathDependency = "D:/work/simple-starter/crates/simple-starter-web-0.5.0"
        val registry = "C:/cargo/registry/src/mirror-a/simple-starter-web-0.5.0"

        assertEquals(
            listOf(pathDependency),
            CargoDependencySources.uncoveredRoots(listOf(pathDependency), listOf(registry)),
        )
    }
}
