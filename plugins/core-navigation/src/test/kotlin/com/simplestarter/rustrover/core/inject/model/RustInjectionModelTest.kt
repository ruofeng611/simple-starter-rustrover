package com.simplestarter.rustrover.core.inject.model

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
}
