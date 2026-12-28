package com.simplestarter.rustrover.core.base.parse

import com.simplestarter.rustrover.core.base.macro.MacroRegistry
import com.simplestarter.rustrover.core.base.model.ConditionSpec
import com.simplestarter.rustrover.core.base.model.InjectionSite
import com.simplestarter.rustrover.core.base.model.RegistrationKind
import com.simplestarter.rustrover.core.base.model.TraitImpl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RustInjectionModelTest {

    @Test
    fun `parses component fields with inject variants`() {
        val text = """
            #[component(name = "FileParserController")]
            pub struct FileParserController {
                #[inject]
                all_parsers: Vec<Arc<dyn FileParser>>,

                /// 按名称注入
                #[inject(name = "JsonParser")]
                pub json_parser: Arc<dyn FileParser>, // 行尾注释

                #[inject("CsvFileParser")]
                csv_parser: Arc<dyn FileParser>,

                not_injected: usize,
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(1, source.registrations.size)
        val registration = source.registrations.single()
        assertEquals("FileParserController", registration.typeName)
        assertEquals("FileParserController", registration.name)
        assertEquals(RegistrationKind.COMPONENT, registration.kind)

        assertEquals(listOf("all_parsers", "json_parser", "csv_parser"), source.sites.map { it.fieldName })
        assertEquals(listOf(null, "JsonParser", "CsvFileParser"), source.sites.map { it.requestedName })
        assertEquals("Vec<Arc<dyn FileParser>>", source.sites[0].type)
        assertEquals("Arc<dyn FileParser>", source.sites[1].type)
        assertTrue(source.sites.all { it.ownerName == "FileParserController" })
    }

    @Test
    fun `reports inject name literal content ranges`() {
        val text = """
            #[component]
            pub struct Controller {
                #[inject(name = "JsonParser")]
                json_parser: Arc<dyn FileParser>,

                #[inject("CsvFileParser")]
                csv_parser: Arc<dyn FileParser>,

                #[inject(name = "")]
                empty_name: Arc<dyn FileParser>,

                #[inject]
                bare: Arc<dyn FileParser>,
            }
        """.trimIndent()

        val sites = RustInjectionModel.parse(text).sites

        fun content(site: InjectionSite) = text.substring(site.nameStart, site.nameEnd)
        assertEquals("JsonParser", content(sites[0]))
        assertEquals("CsvFileParser", content(sites[1]))
        assertEquals("", content(sites[2]))
        assertEquals(sites[2].nameStart, sites[2].nameEnd)
        assertEquals(-1, sites[3].nameStart)
        assertEquals(-1, sites[3].nameEnd)
    }

    @Test
    fun `parses provider parameters and primary flag`() {
        val text = """
            #[provider(name = "userTxPrimary", primary)]
            pub async fn user_tx_manager(
                cfg: Arc<UserDbConfig>,
                #[inject(name = "SqlDialect")] mut dialect: Arc<SqlDialect>,
            ) -> anyhow::Result<TxManager> {
                Ok(TxManager { name: "user".to_string() })
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        val registration = source.registrations.single()
        assertEquals("TxManager", registration.typeName)
        assertEquals("userTxPrimary", registration.name)
        assertTrue(registration.primary)
        assertEquals(RegistrationKind.PROVIDER, registration.kind)

        assertEquals(listOf("cfg", "dialect"), source.sites.map { it.fieldName })
        assertEquals(listOf(null, "SqlDialect"), source.sites.map { it.requestedName })
        assertEquals("Arc<UserDbConfig>", source.sites[0].type)
        assertTrue(source.sites.all { it.ownerName == "user_tx_manager" })
    }

    @Test
    fun `excludes value bound provider parameters and component fields from injection sites`() {
        val text = """
            #[component]
            pub struct UserService {
                #[inject]
                repository: Arc<dyn UserRepository>,

                #[value("service.name")]
                name: String,

                #[value(path = "service.timeout")]
                timeout: u64,
            }

            #[provider(name = "pool")]
            pub fn pool_factory(
                cfg: Arc<DbConfig>,
                #[inject(name = "SqlDialect")] dialect: Arc<SqlDialect>,
                #[value("service.name")] service_name: String,
                #[simple_starter_core::value(path = "service.port")] port: u16,
            ) -> ConnPool {
                let _ = (service_name, port);
                ConnPool
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(listOf("UserService", "ConnPool"), source.registrations.map { it.typeName })
        assertEquals(listOf("UserService", "pool"), source.registrations.map { it.name })
        assertEquals(listOf("repository", "cfg", "dialect"), source.sites.map { it.fieldName })
        assertEquals(
            listOf("UserService", "pool_factory", "pool_factory"),
            source.sites.map { it.ownerName },
        )
        assertEquals(listOf(null, null, "SqlDialect"), source.sites.map { it.requestedName })
    }

    @Test
    fun `provider name defaults to return type short name`() {
        val text = """
            #[provider]
            async fn db_factory(cfg: Arc<DbConfig>) -> Result<DatabaseConnection, DbErr> {
                let _ = cfg;
                Ok(DatabaseConnection)
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        val registration = source.registrations.single()
        assertEquals("DatabaseConnection", registration.typeName)
        assertEquals("DatabaseConnection", registration.name)
        assertEquals("cfg", source.sites.single().fieldName)
    }

    @Test
    fun `parses injectable impl and configuration struct`() {
        val text = """
            #[injectable]
            impl FileParser for JsonParser {
                fn parse(&self, content: &str) -> String {
                    content.to_string()
                }
            }

            #[derive(Deserialize)]
            #[configuration("database")]
            struct DbConfig {
                path: String,
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(listOf(TraitImpl("JsonParser", "FileParser")), source.traitImpls)
        val registration = source.registrations.single()
        assertEquals("DbConfig", registration.typeName)
        assertEquals("DbConfig", registration.name)
        assertEquals(RegistrationKind.CONFIGURATION, registration.kind)
        assertTrue(source.sites.isEmpty())
    }

    @Test
    fun `ignores inject fields outside component structs`() {
        val text = """
            struct Plain {
                #[inject]
                value: Arc<Something>,
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertTrue(source.sites.isEmpty())
        assertTrue(source.registrations.isEmpty())
    }

    @Test
    fun `scans inline modules but skips macro token trees`() {
        val text = """
            mod inner {
                #[component]
                pub struct RealComponent;
            }

            quote! {
                #[component]
                pub struct GeneratedComponent;
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(listOf("RealComponent"), source.registrations.map { it.typeName })
    }

    @Test
    fun `parses registration conditions`() {
        val text = """
            #[provider(name = "ConnPool", condition = ComponentCondition::on_missing_type::<ConnPool>())]
            async fn default_conn_pool() -> anyhow::Result<ConnPool> {
                Ok(ConnPool)
            }

            #[component(condition = simple_starter_core::ComponentCondition::on_missing_trait::<dyn CacheService>())]
            struct DefaultCache;

            #[configuration(prefix = "web", condition = ComponentCondition::on_property("feature.enabled"))]
            struct WebConfig {
                path: String,
            }
        """.trimIndent()

        val registrations = RustInjectionModel.parse(text).registrations

        assertEquals(ConditionSpec.MissingType("ConnPool"), registrations[0].condition)
        assertEquals(ConditionSpec.MissingTrait("CacheService"), registrations[1].condition)
        assertEquals(ConditionSpec.Unknown, registrations[2].condition)
    }

    @Test
    fun `parses positional component and provider names`() {
        val text = """
            #[component("UserReportService")]
            pub struct ReportService;

            #[provider("userPool", primary)]
            pub fn pool_factory() -> ConnPool {
                ConnPool
            }

            #[configuration("database")]
            struct DbConfig {
                path: String,
            }
        """.trimIndent()

        val registrations = RustInjectionModel.parse(text).registrations

        assertEquals("UserReportService", registrations[0].name)
        assertEquals("userPool", registrations[1].name)
        assertTrue(registrations[1].primary)
        // 配置的位置参数是前缀，组件名仍取结构体名
        assertEquals("DbConfig", registrations[2].name)
    }

    @Test
    fun `parses qualified path attributes`() {
        val text = """
            #[simple_starter_core::component(name = "QualifiedService")]
            pub struct QualifiedService {
                #[simple_starter_core::inject(name = "JsonParser")]
                parser: Arc<dyn FileParser>,
            }

            #[simple_starter_core::provider("qualifiedPool")]
            pub fn pool() -> ConnPool {
                ConnPool
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(listOf("QualifiedService", "qualifiedPool"), source.registrations.map { it.name })
        assertEquals(listOf("JsonParser"), source.sites.map { it.requestedName })
    }

    @Test
    fun `parses sync provider returning component type directly`() {
        val text = """
            #[provider]
            pub fn simple_pool(cfg: Arc<DbConfig>) -> ConnPool {
                ConnPool::new(&cfg)
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        val registration = source.registrations.single()
        assertEquals("ConnPool", registration.typeName)
        assertEquals("ConnPool", registration.name)
        assertEquals(listOf("cfg"), source.sites.map { it.fieldName })
    }

    @Test
    fun `mentions attributes with plain and qualified paths`() {
        val plain = "#[inject]\nfield: Arc<T>"
        val qualified = "#[simple_starter_core::inject(name = \"x\")]\nfield: Arc<T>"
        val docExample = "/// 示例：\n/// #[inject]\nfield: Arc<T>"

        assertTrue(MacroRegistry.mentionsAttribute(plain, "inject"))
        assertTrue(MacroRegistry.mentionsAttribute(qualified, "inject"))
        assertTrue(MacroRegistry.mentionsAttribute("#[::simple_starter_core::component]", "component"))
        assertTrue(!MacroRegistry.mentionsAttribute(plain, "provider"))
        // 只做保守剪枝：文档注释里的示例命中后由解析阶段忽略
        assertTrue(MacroRegistry.mentionsAttribute(docExample, "inject"))
        assertTrue(!MacroRegistry.mentionsAttribute("fn component_name() {}", "component"))
    }

    @Test
    fun `provider registration uses function name as declaration text`() {
        val text = """
            #[provider(name = "pool")]
            pub async fn pool_factory() -> ConnPool {
                ConnPool
            }
        """.trimIndent()

        val registration = RustInjectionModel.parse(text).registrations.single()

        assertEquals("ConnPool", registration.typeName)
        assertEquals("pool_factory", registration.declarationName)
        val offset = text.indexOf("pool_factory")
        assertEquals(offset, registration.declarationOffset)
        assertEquals(
            "pool_factory",
            text.substring(registration.declarationOffset, registration.declarationOffset + registration.declarationName.length),
        )
    }

    @Test
    fun `strips raw identifier prefix from provider parameters`() {
        val text = """
            #[provider]
            fn make(#[inject] r#type: Arc<FileParser>) -> ConnPool {
                let _ = r#type;
                ConnPool
            }
        """.trimIndent()

        val site = RustInjectionModel.parse(text).sites.single()

        assertEquals("type", site.fieldName)
        assertEquals("Arc<FileParser>", site.type)
        assertEquals("type", text.substring(site.nameOffset, site.nameOffset + site.fieldName.length))
    }

    @Test
    fun `clears pending attributes after macro token trees`() {
        val text = """
            #[component]
            quote! {
                struct Generated;
            }
            struct Plain;
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertTrue(source.registrations.isEmpty())
    }

    @Test
    fun `rejects nested or lookalike condition markers and preserves dyn boundaries`() {
        val text = """
            #[component(condition = ComponentCondition::on_property(custom(on_missing_type::<Fake>()))) ]
            struct Nested;

            #[component(condition = ComponentCondition::on_property(foo_on_missing_type::<Fake>()))]
            struct Lookalike;

            #[component(condition = ComponentCondition::on_missing_trait::<dyn_mod>())]
            struct DynIdent;

            #[component(condition = ComponentCondition::on_missing_trait::<dyn (dyn_mod::Client)>())]
            struct DynParen;
        """.trimIndent()

        val registrations = RustInjectionModel.parse(text).registrations

        assertEquals(ConditionSpec.Unknown, registrations[0].condition)
        assertEquals(ConditionSpec.Unknown, registrations[1].condition)
        assertEquals(ConditionSpec.MissingTrait("dyn_mod"), registrations[2].condition)
        assertEquals(ConditionSpec.MissingTrait("Client"), registrations[3].condition)
    }

    @Test
    fun `const clears pending component attribute and r b c identifiers keep keyword boundaries`() {
        val text = """
            #[component]
            const LIMIT: u32 = 1;
            struct Plain {}

            #[injectable]
            impl bfor for Target {}
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertTrue(source.registrations.isEmpty())
        assertEquals(listOf(TraitImpl("Target", "bfor")), source.traitImpls)
    }

    @Test
    fun `provider return type containing where-like identifier is not truncated`() {
        val text = """
            #[provider]
            fn make() -> bwhere {
                bwhere
            }
        """.trimIndent()

        val registration = RustInjectionModel.parse(text).registrations.single()

        assertEquals("bwhere", registration.typeName)
    }
}
