package com.simplestarter.rustrover.core.config.resolve

import com.simplestarter.rustrover.core.base.parse.RustConfigStructs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConfigStructResolverTest {

    private val source = """
        #[configuration("database")]
        struct DbConfig {
            path: String,
        }

        #[configuration("user_database")]
        struct UserDbConfig {
            pool_size: u32,
        }

        struct JobConfig {
            expr: String,
            every: Option<String>,
            enabled: bool,
        }

        #[configuration("cron")]
        struct CronConfig {
            shutdown_grace_ms: Option<u64>,
            jobs: Option<HashMap<String, JobConfig>>,
        }

        #[configuration("web")]
        struct WebConfig {
            port: u16,
        }

        #[configuration("web.inner")]
        struct WebInner {
            x: u8,
        }
    """.trimIndent()

    private val structs = RustConfigStructs.parse(source)
    private val byName = structs.associateBy { it.name }
    private val configs = structs.filter { it.configurationPrefix != null }

    private fun display(path: String): String? =
        ConfigStructResolver.resolve(path, configs, byName).singleOrNull()?.display

    @Test
    fun `table header resolves to struct declaration`() {
        assertEquals("DbConfig", display("database"))
        assertEquals("CronConfig", display("cron"))
    }

    @Test
    fun `direct field resolves to field`() {
        assertEquals("DbConfig.path", display("database.path"))
        assertEquals("UserDbConfig.pool_size", display("user_database.pool_size"))
        assertEquals("WebConfig.port", display("web.port"))
    }

    @Test
    fun `map key stops at map field and map value descends into nested struct`() {
        assertEquals("CronConfig.jobs", display("cron.jobs"))
        assertEquals("CronConfig.jobs", display("cron.jobs.free_function_task"))
        assertEquals("JobConfig.every", display("cron.jobs.free_function_task.every"))
    }

    @Test
    fun `longest configuration prefix wins`() {
        assertEquals("WebInner.x", display("web.inner.x"))
        assertEquals("WebConfig.port", display("web.port"))
    }

    @Test
    fun `unknown keys do not produce targets`() {
        assertTrue(ConfigStructResolver.resolve("cron.unknown", configs, byName).isEmpty())
        assertTrue(ConfigStructResolver.resolve("other.path", configs, byName).isEmpty())
    }
}
