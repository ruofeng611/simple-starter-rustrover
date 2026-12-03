package com.simplestarter.rustrover.core.config.completion

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TomlCompletionContextTest {

    private val text = """
        [web]
        port = 8080

        [cron.jobs.free_function_task]
        every = "30s"
    """.trimIndent()

    private fun caretAfter(anchor: String): Int = text.indexOf(anchor) + anchor.length

    @Test
    fun `blank line in table yields table path and existing keys`() {
        val offset = text.indexOf("\n\n[cron") + 1
        val context = TomlCompletionContexts.find(text, offset)!!
        assertEquals(listOf("web"), context.tablePath)
        assertEquals("", context.typedPrefix)
        assertEquals(setOf("port"), context.existingKeys)
    }

    @Test
    fun `typed partial name is used as prefix`() {
        val document = "[web]\npo"
        val context = TomlCompletionContexts.find(document, document.length)!!
        assertEquals(listOf("web"), context.tablePath)
        assertEquals("po", context.typedPrefix)
        assertTrue(context.existingKeys.isEmpty())
    }

    @Test
    fun `nested map table resolves to its own path`() {
        val document = "[cron.jobs.free_function_task]\nev"
        val context = TomlCompletionContexts.find(document, document.length)!!
        assertEquals(listOf("cron", "jobs", "free_function_task"), context.tablePath)
        assertEquals("ev", context.typedPrefix)
    }

    @Test
    fun `caret after equals is not a key position`() {
        val document = "[web]\nport = "
        assertNull(TomlCompletionContexts.find(document, document.length))
    }

    @Test
    fun `caret inside table header is not a key position`() {
        val document = "[web"
        assertNull(TomlCompletionContexts.find(document, document.length))
    }

    @Test
    fun `quoted or dotted input is rejected`() {
        val quoted = "[web]\n\"po"
        assertNull(TomlCompletionContexts.find(quoted, quoted.length))
        val dotted = "[web]\nweb.po"
        assertNull(TomlCompletionContexts.find(dotted, dotted.length))
    }

    @Test
    fun `file without table header has no context`() {
        assertNull(TomlCompletionContexts.find("po", 2))
    }

    @Test
    fun `keys of other tables are not treated as existing`() {
        val document = "[web]\nport = 1\n\n[app]\nna"
        val context = TomlCompletionContexts.find(document, document.length)!!
        assertEquals(listOf("app"), context.tablePath)
        assertTrue(context.existingKeys.isEmpty())
    }
}
