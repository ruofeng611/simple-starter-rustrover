package com.simplestarter.rustrover.core.config.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RustConfigPathAtCaretTest {

    private fun refAt(text: String, target: String): ConfigPathRef? {
        val index = text.indexOf(target)
        require(index >= 0) { "target not found: $target" }
        return RustConfigPathAtCaret.find(text, index + target.length / 2)
    }

    @Test
    fun `configuration attribute with positional path prefers table`() {
        val text = "#[configuration(\"database\")]\nstruct DatabaseConfig;\n"

        val ref = assertNotNull(refAt(text, "\"database\""))
        assertEquals("database", ref.path)
        assertTrue(ref.preferTable)
    }

    @Test
    fun `configuration attribute prefix argument prefers table`() {
        val text = "#[configuration(prefix = \"web\", condition = SimpleCondition::new())]\n"

        val ref = assertNotNull(refAt(text, "\"web\""))
        assertEquals("web", ref.path)
        assertTrue(ref.preferTable)
    }

    @Test
    fun `configuration attribute name argument is not a path`() {
        val text = "#[configuration(name = \"http_config\", prefix = \"server.http\")]\n"

        assertNull(refAt(text, "\"http_config\""))
        val ref = assertNotNull(refAt(text, "\"server.http\""))
        assertEquals("server.http", ref.path)
        assertTrue(ref.preferTable)
    }

    @Test
    fun `free get_config_to_struct second argument prefers table`() {
        val text = "let cfg: AppConfig = get_config_to_struct(config, \"app\")?;\n"

        val ref = assertNotNull(refAt(text, "\"app\""))
        assertEquals("app", ref.path)
        assertTrue(ref.preferTable)
    }

    @Test
    fun `method get_config_to_struct with turbofish prefers table`() {
        val text = "let cfg: CronConfig = ctx.get_config_to_struct::<CronConfig>(\"cron\")?;\n"

        val ref = assertNotNull(refAt(text, "\"cron\""))
        assertEquals("cron", ref.path)
        assertTrue(ref.preferTable)
    }

    @Test
    fun `free get_config_value_by_path second argument targets a key`() {
        val text = "let v = get_config_value_by_path(&config, \"logger.level\");\n"

        val ref = assertNotNull(refAt(text, "\"logger.level\""))
        assertEquals("logger.level", ref.path)
        assertFalse(ref.preferTable)
    }

    @Test
    fun `method get_config_value_by_path first argument targets a key`() {
        val text = "let v = ctx.get_config_value_by_path(\"security.log_warn\");\n"

        val ref = assertNotNull(refAt(text, "\"security.log_warn\""))
        assertEquals("security.log_warn", ref.path)
        assertFalse(ref.preferTable)
    }

    @Test
    fun `condition property first argument targets a key but expected value does not`() {
        val text = "let c = ComponentCondition::on_property_eq(\"feature.enabled\", \"true\");\n"

        val ref = assertNotNull(refAt(text, "\"feature.enabled\""))
        assertEquals("feature.enabled", ref.path)
        assertFalse(ref.preferTable)

        assertNull(refAt(text, "\"true\""))
    }

    @Test
    fun `on_property first argument targets a key`() {
        val text = "let c = ComponentCondition::on_property(\"feature.enabled\");\n"

        val ref = assertNotNull(refAt(text, "\"feature.enabled\""))
        assertEquals("feature.enabled", ref.path)
        assertFalse(ref.preferTable)
    }

    @Test
    fun `unregistered config api names are ignored`() {
        val text = "let v = get_config_to_struct_extra(config, \"app\");\n"

        assertNull(refAt(text, "\"app\""))
    }

    @Test
    fun `string inside condition expression is still handled as a condition key`() {
        val text = "#[configuration(condition = ComponentCondition::on_property(\"feature.enabled\"), " +
            "prefix = \"database\")]\n"

        val condition = assertNotNull(refAt(text, "\"feature.enabled\""))
        assertEquals("feature.enabled", condition.path)
        assertFalse(condition.preferTable)

        val prefix = assertNotNull(refAt(text, "\"database\""))
        assertEquals("database", prefix.path)
        assertTrue(prefix.preferTable)
    }

    @Test
    fun `raw string literal is recognized`() {
        val text = "let v = get_config_value_by_path(&config, r#\"app.name\"#);\n"

        val ref = assertNotNull(refAt(text, "r#\"app.name\"#"))
        assertEquals("app.name", ref.path)
        assertFalse(ref.preferTable)
    }

    @Test
    fun `value attribute positional path targets a key`() {
        val text = "#[value(\"service.name\")]\nname: String,\n"

        val ref = assertNotNull(refAt(text, "\"service.name\""))
        assertEquals("service.name", ref.path)
        assertFalse(ref.preferTable)
    }

    @Test
    fun `value attribute path argument targets a key`() {
        val text = "#[value(path = \"web.port\")]\nport: u16,\n"

        val ref = assertNotNull(refAt(text, "\"web.port\""))
        assertEquals("web.port", ref.path)
        assertFalse(ref.preferTable)
    }

    @Test
    fun `qualified value attribute with raw string path is recognized`() {
        val text = "#[simple_starter_core::value(r#\"app.name\"#)]\n"

        val ref = assertNotNull(refAt(text, "r#\"app.name\"#"))
        assertEquals("app.name", ref.path)
        assertFalse(ref.preferTable)
    }

    @Test
    fun `value attribute non-path arguments and nested calls are ignored`() {
        val text = "#[value(name = \"service.name\", prefix = \"service\")]\n"

        assertNull(refAt(text, "\"service.name\""))
        assertNull(refAt(text, "\"service\""))
        assertNull(refAt("#[value(concat!(\"service\", \".name\"))]\n", "\"service\""))
    }

    @Test
    fun `unrelated strings are ignored`() {
        assertNull(refAt("println!(\"hello world\");\n", "\"hello world\""))
        assertNull(refAt("let name = \"database\";\n", "\"database\""))
    }

    @Test
    fun `escaped quote literal before call does not break detection`() {
        val text = "let quote = '\\'';\nlet cfg: AppConfig = get_config_to_struct(config, \"app\")?;\n"

        val ref = assertNotNull(refAt(text, "\"app\""))
        assertEquals("app", ref.path)
        assertTrue(ref.preferTable)
    }

    @Test
    fun `comment between callee and argument list is ignored`() {
        val text = "let v = get_config_value_by_path /* note */ (&config, \"logger.level\");\n"

        val ref = assertNotNull(refAt(text, "\"logger.level\""))
        assertEquals("logger.level", ref.path)
        assertFalse(ref.preferTable)
    }

    @Test
    fun `whitespace before turbofish separator is supported`() {
        val text = "let cfg: CronConfig = ctx.get_config_to_struct ::<CronConfig>(\"cron\")?;\n"

        val ref = assertNotNull(refAt(text, "\"cron\""))
        assertEquals("cron", ref.path)
        assertTrue(ref.preferTable)
    }

    @Test
    fun `generic argument comma does not shift path argument index`() {
        val text = "let cfg: WebConfig = get_config_to_struct(make::<A, B>(), \"web\")?;\n"

        val ref = assertNotNull(refAt(text, "\"web\""))
        assertEquals("web", ref.path)
        assertTrue(ref.preferTable)
    }

    @Test
    fun `comparison operators before path argument do not hide top level comma`() {
        val text = "let cfg: WebConfig = get_config_to_struct(if a < b { c } else { d }, \"web\")?;\n"

        val ref = assertNotNull(refAt(text, "\"web\""))
        assertEquals("web", ref.path)
        assertTrue(ref.preferTable)
    }

    @Test
    fun `comments containing config attributes or calls are ignored`() {
        assertNull(refAt("// #[configuration(\"fake\")]\n", "\"fake\""))
        assertNull(refAt("/* get_config_to_struct(config, \"fake\") */\n", "\"fake\""))
    }
}
