package com.simplestarter.rustrover.core.config.rust

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RustConfigBindingsTest {

    @Test
    fun `reads turbofish call sites including multiline receiver`() {
        val text = """
            async fn finalize(ctx: &mut AppContext) {
                let config: CronConfig = ctx.get_config_to_struct::<CronConfig>("cron")?;
                let web_config: WebConfig = ctx
                    .get_config_to_struct::<WebConfig>("web")
                    .context("Failed to load 'web' config section")?;
            }
        """.trimIndent()

        assertEquals(
            listOf(
                ConfigStructBinding("CronConfig", "cron"),
                ConfigStructBinding("WebConfig", "web"),
            ),
            RustConfigBindings.parse(text),
        )
    }

    @Test
    fun `reads let annotated function call with nested argument parens`() {
        val text = """
            fn init_tracing(&mut self) -> anyhow::Result<()> {
                let logger_config: LoggerConfig = get_config_to_struct(self.context.config(), "logger")?;
                let app_config: AppConfig = match get_config_to_struct(self.context.config(), "app") {
                    Ok(value) => value,
                    Err(_) => AppConfig::default(),
                };
            }
        """.trimIndent()

        val bindings = RustConfigBindings.parse(text)
        assertTrue(ConfigStructBinding("LoggerConfig", "logger") in bindings)
        assertTrue(ConfigStructBinding("AppConfig", "app") in bindings)
    }

    @Test
    fun `uses simple name for qualified types`() {
        val text = """let c: crate::config::WebConfig = get_config_to_struct(config, "web")?;"""

        assertEquals(listOf(ConfigStructBinding("WebConfig", "web")), RustConfigBindings.parse(text))
    }

    @Test
    fun `ignores unrelated config lookups`() {
        val text = """
            let level = ctx.get_config_value_by_path("logger.level")?;
            let name = get_config_value_by_path(config, "app.name")?;
        """.trimIndent()

        assertEquals(emptyList(), RustConfigBindings.parse(text))
    }

    @Test
    fun `deduplicates repeated bindings`() {
        val text = """
            let a: WebConfig = get_config_to_struct::<WebConfig>("web")?;
            let b: WebConfig = get_config_to_struct::<WebConfig>("web")?;
        """.trimIndent()

        assertEquals(listOf(ConfigStructBinding("WebConfig", "web")), RustConfigBindings.parse(text))
    }
}
