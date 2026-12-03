package com.simplestarter.rustrover.core.config.rust

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RustConfigStructsTest {

    private val source = """
        #[configuration("database")]
        pub struct DbConfig {
            /// 数据库文件路径
            pub path: String,
        }

        #[configuration(prefix = "user_database", condition = "db_ready")]
        struct UserDbConfig {
            #[serde(default)]
            pub pool_size: u32,
        }

        struct JobConfig {
            expr: String,
            every: Option<String>,
            enabled: bool,
        }

        #[configuration("cron")]
        pub(crate) struct CronConfig {
            shutdown_grace_ms: Option<u64>,
            jobs: Option<HashMap<String, JobConfig>>,
        }
    """.trimIndent()

    @Test
    fun `parses configuration prefixes struct names and field offsets`() {
        val structs = RustConfigStructs.parse(source)
        val byName = structs.associateBy { it.name }

        assertEquals("database", byName.getValue("DbConfig").configurationPrefix)
        assertEquals("user_database", byName.getValue("UserDbConfig").configurationPrefix)
        assertEquals("cron", byName.getValue("CronConfig").configurationPrefix)
        assertNull(byName.getValue("JobConfig").configurationPrefix)

        val path = byName.getValue("DbConfig").fields.single()
        assertEquals("path", path.name)
        assertEquals("String", path.type)
        assertEquals("path", source.substring(path.nameOffset, path.nameOffset + path.name.length))

        val struct = byName.getValue("DbConfig")
        assertEquals("DbConfig", source.substring(struct.nameOffset, struct.nameOffset + struct.name.length))
    }

    @Test
    fun `skips doc comments attributes and visibility`() {
        val structs = RustConfigStructs.parse(source).associateBy { it.name }
        val user = structs.getValue("UserDbConfig").fields.single()
        assertEquals("pool_size", user.name)
        assertEquals("u32", user.type)
    }

    @Test
    fun `normalizes nested option sequence and map types`() {
        val text = """
            struct Types {
                a: Vec<Option<String>>,
                b: BTreeMap<String, crate::cfg::JobConfig>,
                c: Arc<Foo>,
                d: &'static str,
                e: HashMap<String, Vec<JobConfig>>,
            }
        """.trimIndent()

        val fields = RustConfigStructs.parse(text).single().fields.associateBy { it.name }

        assertEquals(
            RustTypeShape.Sequence(RustTypeShape.Optional(RustTypeShape.Unknown)),
            fields.getValue("a").shape,
        )
        assertEquals(
            RustTypeShape.MapValue(RustTypeShape.Named("JobConfig")),
            fields.getValue("b").shape,
        )
        assertEquals(RustTypeShape.Named("Foo"), fields.getValue("c").shape)
        assertEquals(RustTypeShape.Unknown, fields.getValue("d").shape)
        assertEquals(
            RustTypeShape.MapValue(RustTypeShape.Sequence(RustTypeShape.Named("JobConfig"))),
            fields.getValue("e").shape,
        )
    }

    @Test
    fun `keeps configuration prefix across other attributes and where clauses`() {
        val text = """
            #[configuration("web")]
            #[derive(Debug, Default)]
            pub struct WebConfig<T> where T: Copy {
                port: u16,
                value: T,
            }
        """.trimIndent()

        val struct = RustConfigStructs.parse(text).single()
        assertEquals("web", struct.configurationPrefix)
        assertEquals(listOf("port", "value"), struct.fields.map { it.name })
    }

    @Test
    fun `does not treat name only attribute argument as prefix`() {
        val text = """
            #[configuration(name = "custom")]
            struct NamedOnly {
                value: u8,
            }
        """.trimIndent()

        val struct = RustConfigStructs.parse(text).single()
        assertNull(struct.configurationPrefix)
        assertEquals("value", struct.fields.single().name)
    }

    @Test
    fun `offsets follow normalized line separators`() {
        val raw = "#[configuration(\"x\")]\r\nstruct Sample {\r\n    /// 注释\r\n    value: u8,\r\n}\r\n"
        val normalized = raw.replace("\r\n", "\n")

        val struct = RustConfigStructs.parse(raw).single()
        val field = struct.fields.single()
        assertEquals("Sample", normalized.substring(struct.nameOffset, struct.nameOffset + struct.name.length))
        assertEquals("value", normalized.substring(field.nameOffset, field.nameOffset + field.name.length))
    }
}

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
