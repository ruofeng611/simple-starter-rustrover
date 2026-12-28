package com.simplestarter.rustrover.core.base.macro

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BindingRegistryTest {

    private fun attr(raw: String): MacroAttribute =
        parseMacroAttribute(raw, 0, raw.lastIndexOf(']'))

    @Test
    fun `inject binding records requested name and offsets`() {
        val bareText = "#[inject]"
        val bare = BindingRegistry.parse(listOf(attr(bareText))) as ExplicitBinding.Container
        assertNull(bare.requestedName)
        assertEquals(0, bare.attributeStart)
        assertEquals(bareText.length, bare.attributeEnd)
        assertEquals(-1, bare.nameStart)
        assertEquals(-1, bare.nameEnd)

        val namedText = "#[simple_starter_core::inject(name = \"JsonParser\")]"
        val named = BindingRegistry.parse(listOf(attr(namedText))) as ExplicitBinding.Container
        assertEquals("JsonParser", named.requestedName)
        assertEquals(0, named.attributeStart)
        assertEquals(namedText.length, named.attributeEnd)
        assertEquals("JsonParser", namedText.substring(named.nameStart, named.nameEnd))

        val positionalText = "#[inject(\"CsvParser\")]"
        val positional = BindingRegistry.parse(listOf(attr(positionalText))) as ExplicitBinding.Container
        assertEquals("CsvParser", positional.requestedName)
        assertEquals("CsvParser", positionalText.substring(positional.nameStart, positional.nameEnd))
    }

    @Test
    fun `value binding is parsed as config binding`() {
        assertEquals(
            ExplicitBinding.Config("service.name"),
            BindingRegistry.parse(listOf(attr("#[value(\"service.name\")]"))),
        )
        assertEquals(
            ExplicitBinding.Config("web.port"),
            BindingRegistry.parse(listOf(attr("#[simple_starter_core::value(path = \"web.port\")]"))),
        )
    }

    @Test
    fun `conflicting or repeated binding attributes are invalid`() {
        assertEquals(
            ExplicitBinding.Invalid,
            BindingRegistry.parse(listOf(attr("#[inject]"), attr("#[value(\"service.name\")]"))),
        )
        assertEquals(
            ExplicitBinding.Invalid,
            BindingRegistry.parse(listOf(attr("#[inject]"), attr("#[inject(name = \"A\")]"))),
        )
    }

    @Test
    fun `unknown attributes do not affect binding parsing`() {
        val binding = BindingRegistry.parse(
            listOf(attr("#[serde(default)]"), attr("#[inject(name = \"A\")]")),
        ) as ExplicitBinding.Container
        assertEquals("A", binding.requestedName)
    }

    @Test
    fun `resolve applies implicit container policy and default policy`() {
        val implicitContainer = BindingRegistry.resolve(
            ExplicitBinding.None,
            ImplicitBinding.CONTAINER,
        ) as ResolvedBinding.Container
        assertNull(implicitContainer.requestedName)
        assertEquals(-1, implicitContainer.nameStart)
        assertEquals(-1, implicitContainer.attributeStart)

        assertEquals(
            ResolvedBinding.Default,
            BindingRegistry.resolve(ExplicitBinding.None, ImplicitBinding.DEFAULT),
        )
        assertEquals(
            ResolvedBinding.Config("a.b"),
            BindingRegistry.resolve(ExplicitBinding.Config("a.b"), ImplicitBinding.CONTAINER),
        )
        assertEquals(
            ResolvedBinding.Invalid,
            BindingRegistry.resolve(ExplicitBinding.Invalid, ImplicitBinding.CONTAINER),
        )
    }

    @Test
    fun `resolve preserves explicit container range`() {
        val explicit = ExplicitBinding.Container("A", 10, 11, 2, 20)
        assertEquals(
            ResolvedBinding.Container("A", 10, 11, 2, 20),
            BindingRegistry.resolve(explicit, ImplicitBinding.DEFAULT),
        )
    }
}
