package com.simplestarter.rustrover.core.config.completion

import com.simplestarter.rustrover.core.config.rust.RustConfigStructs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConfigCompletionFieldsTest {

    private val source = """
        #[configuration("cron")]
        pub struct CronConfig {
            pub enabled: bool,
            pub jobs: Option<HashMap<String, JobConfig>>,
        }

        pub struct JobConfig {
            pub every: String,
            pub name: String,
        }

        #[configuration("web")]
        pub struct WebConfig {
            pub port: u16,
            pub security: SecurityConfig,
        }

        pub struct SecurityConfig {
            pub token: String,
        }
    """.trimIndent()

    private val structs = RustConfigStructs.parse(source)
    private val configs = structs.filter { it.configurationPrefix != null }
    private val structsByName = structs.associateBy { it.name }

    private fun fieldNames(vararg path: String): List<String> =
        ConfigCompletionFields.fieldsFor(path.toList(), configs, structsByName).map { it.name }

    @Test
    fun `root table suggests configuration struct fields`() {
        assertEquals(listOf("port", "security"), fieldNames("web"))
    }

    @Test
    fun `dynamic map key table suggests value struct fields`() {
        assertEquals(listOf("every", "name"), fieldNames("cron", "jobs", "free_function_task"))
    }

    @Test
    fun `map table itself suggests value struct fields`() {
        assertEquals(listOf("every", "name"), fieldNames("cron", "jobs"))
    }

    @Test
    fun `nested struct table suggests nested struct fields`() {
        assertEquals(listOf("token"), fieldNames("web", "security"))
    }

    @Test
    fun `scalar field table suggests nothing`() {
        assertTrue(fieldNames("web", "port").isEmpty())
    }

    @Test
    fun `unknown table suggests nothing`() {
        assertTrue(fieldNames("database").isEmpty())
    }
}
