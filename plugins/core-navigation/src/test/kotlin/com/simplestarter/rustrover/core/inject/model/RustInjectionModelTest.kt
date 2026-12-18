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

    @Test
    fun `parses aspect impl as trait impl and records proxied type`() {
        val text = """
            #[component]
            pub struct GreetingServiceImpl;

            #[aspect(advice = [GlobalFirstAspect], mode = "simple")]
            #[async_trait]
            impl GreetingService for GreetingServiceImpl {
                #[advise(LocalFirstAspect)]
                async fn greet(&self) -> anyhow::Result<String> {
                    Ok("hello".to_string())
                }
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(listOf(TraitImpl("GreetingServiceImpl", "GreetingService")), source.traitImpls)
        assertEquals(setOf("GreetingServiceImpl"), source.aspectTypes)
        assertEquals(listOf("GreetingServiceImpl"), source.registrations.map { it.typeName })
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
    fun `parses aspect advice lists and method advise with offsets`() {
        val text = """
            #[aspect(mode = "simple", advice = [SimpleGlobalAspect, crate::aop::SimpleLocalAspect])]
            #[async_trait]
            impl SimpleGreetingService for SimpleGreetingServiceImpl {
                #[advise(SimpleLocalAspect)]
                async fn greet(&self) {}
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(2, source.adviceLists.size)
        val aspectList = source.adviceLists[0]
        assertEquals(AspectMode.SIMPLE, aspectList.mode)
        assertEquals(listOf("SimpleGlobalAspect", "SimpleLocalAspect"), aspectList.mentions.map { it.typeName })
        assertEquals(
            listOf("SimpleGlobalAspect", "crate::aop::SimpleLocalAspect"),
            aspectList.mentions.map { text.substring(it.start, it.end) },
        )
        assertTrue(aspectList.mentions.all { it.mode == AspectMode.SIMPLE })

        val adviseList = source.adviceLists[1]
        assertEquals(AspectMode.SIMPLE, adviseList.mode)
        val advise = adviseList.mentions.single()
        assertEquals("SimpleLocalAspect", advise.typeName)
        assertEquals("SimpleLocalAspect", text.substring(advise.start, advise.end))
        assertTrue(source.aspectTypes.contains("SimpleGreetingServiceImpl"))
        val method = source.proxiedMethods.single()
        assertEquals("greet", method.methodName)
        assertEquals(AspectMode.SIMPLE, method.mode)
        assertEquals(listOf("SimpleGlobalAspect", "SimpleLocalAspect"), method.adviceTypeNames)
        assertEquals(text.indexOf("greet"), method.nameOffset)
    }

    @Test
    fun `parses multiline typed advice lists and defaults to typed mode`() {
        val text = """
            #[aspect(advice = [
                GlobalFirstAspect,
                GlobalSecondAspect,
            ])]
            #[async_trait]
            impl GreetingService for GreetingServiceImpl {
                #[advise(LocalFirstAspect, LocalSecondAspect)]
                async fn greet(&self) {}
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(2, source.adviceLists.size)
        val aspectList = source.adviceLists[0]
        assertEquals(AspectMode.TYPED, aspectList.mode)
        assertEquals(listOf("GlobalFirstAspect", "GlobalSecondAspect"), aspectList.mentions.map { it.typeName })
        assertEquals(
            listOf("GlobalFirstAspect", "GlobalSecondAspect"),
            aspectList.mentions.map { text.substring(it.start, it.end) },
        )
        val adviseList = source.adviceLists[1]
        assertEquals(AspectMode.TYPED, adviseList.mode)
        assertEquals(listOf("LocalFirstAspect", "LocalSecondAspect"), adviseList.mentions.map { it.typeName })
        assertTrue(source.adviceLists.flatMap { it.mentions }.all { it.mode == AspectMode.TYPED })
    }

    @Test
    fun `parses empty advice list ranges for completion`() {
        val text = """
            #[aspect(advice = [])]
            impl GreetingService for GreetingServiceImpl {
                #[advise()]
                async fn greet(&self) {}
            }
        """.trimIndent()

        val lists = RustInjectionModel.parse(text).adviceLists

        assertEquals(2, lists.size)
        assertTrue(lists.all { it.mentions.isEmpty() })
        assertTrue(lists.all { it.start == it.end })
        assertEquals(text.indexOf("advice = [") + "advice = [".length, lists[0].start)
        assertEquals(text.indexOf("#[advise(") + "#[advise(".length, lists[1].start)
    }

    @Test
    fun `records plain Around and SimpleAspect impls without marking them injectable`() {
        val text = """
            #[component]
            pub struct GlobalFirstAspect;

            #[async_trait]
            impl Around for GlobalFirstAspect {
                async fn around(&self) {}
            }

            #[component]
            pub struct SimpleGlobalAspect;

            #[async_trait]
            impl SimpleAspect for SimpleGlobalAspect {
                async fn before(&self) {}
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(
            listOf(
                TraitImpl("GlobalFirstAspect", "Around"),
                TraitImpl("SimpleGlobalAspect", "SimpleAspect"),
            ),
            source.adviceImpls.map { TraitImpl(it.typeName, it.traitName) },
        )
        assertTrue(source.traitImpls.isEmpty())
    }

    @Test
    fun `records advice impl declaration and implemented method offsets`() {
        val text = """
            #[component]
            pub struct GlobalFirstAspect;

            #[async_trait]
            impl Around for GlobalFirstAspect {
                async fn around(&self) {}
            }

            #[component]
            pub struct SimpleGlobalAspect;

            #[async_trait]
            impl SimpleAspect for SimpleGlobalAspect {
                async fn before(&self) {}
                async fn after(&self) {}
            }
        """.trimIndent()

        val source = RustInjectionModel.parse(text)

        assertEquals(2, source.adviceImpls.size)
        val around = source.adviceImpls[0]
        assertEquals("GlobalFirstAspect", around.typeName)
        assertEquals("Around", around.traitName)
        assertEquals(text.indexOf("GlobalFirstAspect", text.indexOf("impl Around")), around.declarationOffset)
        assertEquals(mapOf("around" to text.indexOf("around(")), around.methodOffsets)

        val simple = source.adviceImpls[1]
        assertEquals("SimpleGlobalAspect", simple.typeName)
        assertEquals("SimpleAspect", simple.traitName)
        assertEquals(
            mapOf(
                "before" to text.indexOf("before("),
                "after" to text.indexOf("after("),
            ),
            simple.methodOffsets,
        )
    }

    @Test
    fun `records proxied methods with combined advice and skips nested functions`() {
        val text = """
            #[aspect(advice = [GlobalFirstAspect])]
            #[async_trait]
            impl GreetingService for GreetingServiceImpl {
                #[advise(LocalFirstAspect)]
                async fn greet(&self) {
                    fn nested() {}
                }

                async fn raw(&self) {}
            }
        """.trimIndent()

        val methods = RustInjectionModel.parse(text).proxiedMethods

        assertEquals(listOf("greet", "raw"), methods.map { it.methodName })
        assertEquals(listOf("GlobalFirstAspect", "LocalFirstAspect"), methods[0].adviceTypeNames)
        assertEquals(listOf("GlobalFirstAspect"), methods[1].adviceTypeNames)
        assertTrue(methods.all { it.mode == AspectMode.TYPED })
        assertEquals(text.indexOf("greet(&self)"), methods[0].nameOffset)
        assertEquals(text.indexOf("raw(&self)"), methods[1].nameOffset)
    }

    @Test
    fun `skips commented and macro quoted advise attributes inside aspect impl`() {
        val text = """
            #[aspect(advice = [RealAspect])]
            impl GreetingService for GreetingServiceImpl {
                // #[advise(CommentedAspect)]
                #[allow(dead_code)]
                async fn greet(&self) {
                    let _ = quote! {
                        #[advise(QuotedAspect)]
                        fn generated() {}
                    };
                }
            }

            #[advise(OutsideAspect)]
            fn helper() {}
        """.trimIndent()

        val lists = RustInjectionModel.parse(text).adviceLists

        assertEquals(1, lists.size)
        assertEquals(listOf("RealAspect"), lists.single().mentions.map { it.typeName })
    }

    @Test
    fun `mentions attributes with plain and qualified paths`() {
        val plain = "#[inject]\nfield: Arc<T>"
        val qualified = "#[simple_starter_core::inject(name = \"x\")]\nfield: Arc<T>"
        val docExample = "/// 示例：\n/// #[inject]\nfield: Arc<T>"

        assertTrue(mentionsAttribute(plain, "inject"))
        assertTrue(mentionsAttribute(qualified, "inject"))
        assertTrue(mentionsAttribute("#[::simple_starter_core::component]", "component"))
        assertTrue(!mentionsAttribute(plain, "provider"))
        // 只做保守剪枝：文档注释里的示例命中后由解析阶段忽略
        assertTrue(mentionsAttribute(docExample, "inject"))
        assertTrue(!mentionsAttribute("fn component_name() {}", "component"))
    }
}
