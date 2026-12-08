package com.simplestarter.rustrover.core.config.cargo

import kotlin.test.Test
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
}
