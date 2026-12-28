package com.simplestarter.rustrover.core.base.parse

import com.simplestarter.rustrover.core.base.model.ConfigStructBinding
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
    fun `reads free turbofish call using second argument as prefix`() {
        val text = """let cfg = get_config_to_struct::<WebConfig>(config, "web")?;"""

        assertEquals(listOf(ConfigStructBinding("WebConfig", "web")), RustConfigBindings.parse(text))
    }

    @Test
    fun `ignores non struct binding config apis and wrong argument position`() {
        val text = """
            let level = ctx.get_config_value_by_path("logger.level")?;
            let enabled = ComponentCondition::on_property("feature.enabled");
            let cfg: WebConfig = get_config_to_struct("web", config)?;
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

    @Test
    fun `ignores config-looking calls in comments strings and raw strings`() {
        val text = """
            // let c: LineConfig = get_config_to_struct::<LineConfig>("line");
            /* get_config_to_struct::<BlockConfig>("block") */
            let raw = r#"get_config_to_struct::<RawConfig>("raw")"#;
            let text = "let x: StrConfig = get_config_to_struct::<StrConfig>(\"str\")";
            let real: WebConfig = get_config_to_struct::<WebConfig>("web")?;
        """.trimIndent()

        assertEquals(listOf(ConfigStructBinding("WebConfig", "web")), RustConfigBindings.parse(text))
    }

    @Test
    fun `annotated binding does not cross statement boundary or override turbofish generic`() {
        val text = """
            let first: FirstConfig = placeholder();
            let second: SecondConfig = get_config_to_struct::<ThirdConfig>("third")?;
            let fourth: FourthConfig = something_else(config, "fourth");
        """.trimIndent()

        assertEquals(
            listOf(ConfigStructBinding("ThirdConfig", "third")),
            RustConfigBindings.parse(text),
        )
    }

    @Test
    fun `ignores config lookups nested in wrappers blocks and macros`() {
        val text = """
            let first: FirstConfig = wrap(get_config_to_struct(config, "first"));
            let second: SecondConfig = {
                let _ = get_config_to_struct(config, "second");
                SecondConfig::default()
            };
            let third: ThirdConfig = SomeMacro!(get_config_to_struct(config, "third"));
            let fourth: FourthConfig = SomeStruct { inner: get_config_to_struct(config, "fourth") };
            let direct: DirectConfig = match get_config_to_struct(config, "direct") {
                Ok(value) => value,
                Err(_) => DirectConfig::default(),
            };
        """.trimIndent()

        assertEquals(
            listOf(ConfigStructBinding("DirectConfig", "direct")),
            RustConfigBindings.parse(text),
        )
    }
}
