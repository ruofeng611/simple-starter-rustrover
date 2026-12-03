package com.simplestarter.rustrover.core.config.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TomlKeyAtCaretTest {

    private val text = """
        [database]
        path = "./data.db"

        [cron.jobs.free_function_task]
        every = "30s"
    """.trimIndent()

    @Test
    fun `caret on table header yields table path`() {
        val offset = text.indexOf("[database]") + 2
        assertEquals(TomlKeyRef("database", TomlKeyKind.TABLE), TomlKeyAtCaret.find(text, offset))
    }

    @Test
    fun `caret at table header end still yields table`() {
        val header = text.indexOf("[database]")
        assertEquals(
            TomlKeyRef("database", TomlKeyKind.TABLE),
            TomlKeyAtCaret.find(text, header + "[database]".length),
        )
    }

    @Test
    fun `caret on key yields full dotted path`() {
        val offset = text.indexOf("path")
        assertEquals(TomlKeyRef("database.path", TomlKeyKind.KEY), TomlKeyAtCaret.find(text, offset + 1))
        assertEquals(TomlKeyRef("database.path", TomlKeyKind.KEY), TomlKeyAtCaret.find(text, offset + 4))
    }

    @Test
    fun `caret on nested key yields table prefixed path`() {
        val offset = text.indexOf("every")
        assertEquals(
            TomlKeyRef("cron.jobs.free_function_task.every", TomlKeyKind.KEY),
            TomlKeyAtCaret.find(text, offset + 1),
        )
    }

    @Test
    fun `caret on value does not match`() {
        assertNull(TomlKeyAtCaret.find(text, text.indexOf("./data.db") + 2))
        assertNull(TomlKeyAtCaret.find(text, text.indexOf("30s") + 1))
    }
}
