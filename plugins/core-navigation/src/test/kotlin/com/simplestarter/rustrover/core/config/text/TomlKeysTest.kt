package com.simplestarter.rustrover.core.config.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TomlKeysTest {

    @Test
    fun `offsets follow normalized line separators`() {
        val raw = "[database]\r\npath = \"./data.db\"\r\n"
        val normalized = raw.replace("\r\n", "\n")
        val entries = TomlKeys.parse(raw)

        val table = entries.single { it.kind == TomlKeyKind.TABLE }
        val key = entries.single { it.kind == TomlKeyKind.KEY }
        assertEquals("[database]", normalized.substring(table.offset, table.offset + table.length))
        assertEquals("path", normalized.substring(key.offset, key.offset + key.length))
    }

    @Test
    fun `parses table headers dotted keys and quoted keys`() {
        val text = """
            [app]
            name = "Application"
            "quoted.key" = 1
            dotted.sub = true
            # comment
            [cron.jobs.free_function_task]
            every = "30s"
        """.trimIndent()

        val entries = TomlKeys.parse(text)

        assertEquals(
            listOf("app", "cron.jobs.free_function_task"),
            entries.filter { it.kind == TomlKeyKind.TABLE }.map { it.path },
        )
        val keyPaths = entries.filter { it.kind == TomlKeyKind.KEY }.map { it.path }
        assertTrue("app.name" in keyPaths)
        assertTrue("app.quoted.key" in keyPaths)
        assertTrue("app.dotted.sub" in keyPaths)
        assertTrue("cron.jobs.free_function_task.every" in keyPaths)
    }

    @Test
    fun `ignores keys inside multiline strings and arrays`() {
        val text = "[a]\n" +
            "note = \"\"\"\n" +
            "[fake.table]\n" +
            "key = 1\n" +
            "\"\"\"\n" +
            "list = [\n" +
            "    { x = 1 },\n" +
            "]\n" +
            "real = 2\n"

        val entries = TomlKeys.parse(text)
        val paths = entries.map { it.path }

        assertTrue("a.note" in paths)
        assertTrue("a.list" in paths)
        assertTrue("a.real" in paths)
        assertTrue("fake.table" !in paths)
        assertTrue("fake.table.key" !in paths)
        assertTrue("a.x" !in paths)
    }

    @Test
    fun `offsets point at the key and table header starts`() {
        val text = "[app]\nname = \"x\"\n"

        val entries = TomlKeys.parse(text)
        val table = entries.single { it.kind == TomlKeyKind.TABLE }
        val key = entries.single { it.kind == TomlKeyKind.KEY }

        assertEquals(0, table.offset)
        assertEquals(5, table.length)
        assertEquals(text.indexOf("name"), key.offset)
        assertEquals(4, key.length)
    }

    @Test
    fun `supports array of tables and nested tables`() {
        val text = "[[cron.jobs.task]]\nevery = \"1s\"\n[[cron.jobs.task]]\nalias = \"b\"\n"

        val entries = TomlKeys.parse(text)

        assertEquals(4, entries.size)
        assertEquals(
            listOf("cron.jobs.task.every", "cron.jobs.task.alias"),
            entries.filter { it.kind == TomlKeyKind.KEY }.map { it.path },
        )
    }
}
