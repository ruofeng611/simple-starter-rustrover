package com.simplestarter.rustrover.core.base.macro

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacroRegistryTest {

    @Test
    fun `roles derive attribute sets`() {
        assertEquals(
            setOf("component", "provider", "configuration"),
            MacroRegistry.registrationAttributes,
        )
        assertEquals(setOf("inject"), MacroRegistry.injectAttributes)
        assertEquals(setOf("inject", "provider"), MacroRegistry.injectionUsageAttributes)
        assertTrue(MacroRegistry.hasRole("component", MacroRole.COMPONENT))
        assertFalse(MacroRegistry.hasRole("component", MacroRole.PROVIDER))
    }

    @Test
    fun `source prefilter covers all injection triggers`() {
        val triggers = listOf(
            "component",
            "provider",
            "injectable",
            "configuration",
        )
        for (trigger in triggers) {
            assertTrue(MacroRegistry.sourceMayContainInjectionData("fn f() { $trigger }"), trigger)
        }
        assertFalse(MacroRegistry.sourceMayContainInjectionData("fn plain() {}"))
        assertFalse(MacroRegistry.sourceMayContainInjectionData("fn inject() {}"))
    }

    @Test
    fun `mention checks accept qualified attributes and role groups`() {
        val text = "#[simple_starter_core::inject(name = \"A\")]\n#[other::provider]"
        assertTrue(MacroRegistry.mentionsAttribute(text, "inject"))
        assertTrue(MacroRegistry.mentionsAnyAttribute(text, MacroRegistry.injectAttributes))
        assertTrue(MacroRegistry.mentionsAnyAttribute(text, MacroRegistry.injectionUsageAttributes))
        assertTrue(MacroRegistry.mentionsAnyAttribute(text, MacroRegistry.registrationAttributes))
        assertFalse(MacroRegistry.mentionsAttribute(text, "component"))
    }

    @Test
    fun `config path rules describe accepted argument kinds`() {
        val configuration = assertNotNull(ConfigPathAttributeRegistry.rule("configuration"))
        assertTrue(configuration.preferTable)
        assertTrue(configuration.accepts(AttributeArgumentKind.Positional))
        assertTrue(configuration.accepts(AttributeArgumentKind.Named("prefix")))
        assertFalse(configuration.accepts(AttributeArgumentKind.Named("path")))
        assertFalse(configuration.accepts(AttributeArgumentKind.Named("name")))
        assertFalse(configuration.accepts(AttributeArgumentKind.Other))

        val value = assertNotNull(ConfigPathAttributeRegistry.rule("value"))
        assertFalse(value.preferTable)
        assertTrue(value.accepts(AttributeArgumentKind.Positional))
        assertTrue(value.accepts(AttributeArgumentKind.Named("path")))
        assertFalse(value.accepts(AttributeArgumentKind.Named("prefix")))
        assertFalse(value.accepts(AttributeArgumentKind.Other))

        assertNull(ConfigPathAttributeRegistry.rule("component"))
    }
}
