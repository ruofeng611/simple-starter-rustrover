package com.simplestarter.rustrover.core.base.parse

import com.simplestarter.rustrover.core.base.model.RustTypeShape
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
    fun `reads qualified configuration prefix and ignores other attributes`() {
        val text = """
            #[simple_starter_core::configuration(prefix = "qualified")]
            struct Qualified {
                value: u8,
            }

            #[configuration(condition = ComponentCondition::on_property("feature.enabled"))]
            struct ConditionOnly {
                value: u8,
            }

            #[value("not.a.struct.prefix")]
            struct ValueMarked {
                value: u8,
            }
        """.trimIndent()

        val structs = RustConfigStructs.parse(text).associateBy { it.name }
        assertEquals("qualified", structs.getValue("Qualified").configurationPrefix)
        assertNull(structs.getValue("ConditionOnly").configurationPrefix)
        assertNull(structs.getValue("ValueMarked").configurationPrefix)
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

    @Test
    fun `strips inline comments from field types`() {
        val text = """
            struct Commented {
                first: String, // 行尾注释
                second: u32 /* 块注释 */
            }
        """.trimIndent()

        val fields = RustConfigStructs.parse(text).single().fields.associateBy { it.name }

        assertEquals("String", fields.getValue("first").type)
        assertEquals("u32", fields.getValue("second").type)
    }

    @Test
    fun `const clears pending prefix and r b c identifiers are not keywords`() {
        val text = """
            #[configuration("leaked")]
            const LIMIT: u32 = 1;
            struct Plain {
                value: u8,
            }

            cstruct NotAStruct {
                value: i32,
            }
        """.trimIndent()

        val structs = RustConfigStructs.parse(text)

        assertEquals(listOf("Plain"), structs.map { it.name })
        assertNull(structs.single().configurationPrefix)
    }
}
