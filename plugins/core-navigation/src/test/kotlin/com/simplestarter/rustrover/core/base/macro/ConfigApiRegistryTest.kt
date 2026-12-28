package com.simplestarter.rustrover.core.base.macro

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigApiRegistryTest {

    @Test
    fun `rules describe path argument positions and target preference`() {
        val structApi = assertNotNull(ConfigApiRegistry.rule("get_config_to_struct"))
        assertTrue(structApi.preferTable)
        assertTrue(structApi.bindsConfigStruct)
        assertEquals(0, structApi.pathArgumentIndex(isMethod = true))
        assertEquals(1, structApi.pathArgumentIndex(isMethod = false))

        val valueApi = assertNotNull(ConfigApiRegistry.rule("get_config_value_by_path"))
        assertFalse(valueApi.preferTable)
        assertFalse(valueApi.bindsConfigStruct)
        assertEquals(0, valueApi.pathArgumentIndex(isMethod = true))
        assertEquals(1, valueApi.pathArgumentIndex(isMethod = false))

        for (name in listOf("on_property", "on_property_eq")) {
            val conditionApi = assertNotNull(ConfigApiRegistry.rule(name))
            assertFalse(conditionApi.preferTable)
            assertFalse(conditionApi.bindsConfigStruct)
            assertEquals(0, conditionApi.pathArgumentIndex(isMethod = true))
            assertEquals(0, conditionApi.pathArgumentIndex(isMethod = false))
        }

        assertNull(ConfigApiRegistry.rule("get_config_value"))
        assertEquals(
            listOf("get_config_to_struct"),
            ConfigApiRegistry.structBindingRules.map { it.functionName },
        )
    }
}
