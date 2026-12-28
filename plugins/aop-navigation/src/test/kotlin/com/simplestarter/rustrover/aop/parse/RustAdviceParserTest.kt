package com.simplestarter.rustrover.aop.parse

import com.simplestarter.rustrover.aop.model.AspectMode
import com.simplestarter.rustrover.core.base.model.TraitImpl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RustAdviceParserTest {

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

        val source = RustAdviceParser.parse(text)

        assertEquals(listOf(TraitImpl("GreetingServiceImpl", "GreetingService")), source.traitImpls)
        assertEquals(setOf("GreetingServiceImpl"), source.aspectTypes)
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

        val source = RustAdviceParser.parse(text)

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

        val source = RustAdviceParser.parse(text)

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

        val lists = RustAdviceParser.parse(text).adviceLists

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

        val source = RustAdviceParser.parse(text)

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

        val source = RustAdviceParser.parse(text)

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

        val methods = RustAdviceParser.parse(text).proxiedMethods

        assertEquals(listOf("greet", "raw"), methods.map { it.methodName })
        assertEquals(listOf("GlobalFirstAspect", "LocalFirstAspect"), methods[0].adviceTypeNames)
        assertEquals(listOf("GlobalFirstAspect"), methods[1].adviceTypeNames)
        assertTrue(methods.all { it.mode == AspectMode.TYPED })
        assertEquals(text.indexOf("greet(&self)"), methods[0].nameOffset)
        assertEquals(text.indexOf("raw(&self)"), methods[1].nameOffset)
    }

    @Test
    fun `records advice impl declaration at the short type name and ignores comments in advice lists`() {
        val text = """
            #[component]
            pub struct GlobalFirstAspect;

            #[aspect(advice = [GlobalFirstAspect /* note */])]
            impl GreetingService for GreetingServiceImpl {}

            #[async_trait]
            impl Around for crate::aop::GlobalFirstAspect {
                async fn around(&self) {}
            }
        """.trimIndent()

        val source = RustAdviceParser.parse(text)

        assertEquals(listOf("GlobalFirstAspect"), source.adviceLists.single().mentions.map { it.typeName })
        val impl = source.adviceImpls.single()
        val declaration = text.indexOf("GlobalFirstAspect", text.indexOf("impl Around"))
        assertEquals(declaration, impl.declarationOffset)
        assertEquals("GlobalFirstAspect", text.substring(impl.declarationOffset, impl.declarationOffset + "GlobalFirstAspect".length))
    }

    @Test
    fun `accepts trailing comments after aspect advice list`() {
        val text = """
            #[aspect(advice = [GlobalFirstAspect] /* trailing */)]
            impl GreetingService for GreetingServiceImpl {}
        """.trimIndent()

        val source = RustAdviceParser.parse(text)

        assertEquals(listOf("GlobalFirstAspect"), source.adviceLists.single().mentions.map { it.typeName })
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

        val lists = RustAdviceParser.parse(text).adviceLists

        assertEquals(1, lists.size)
        assertEquals(listOf("RealAspect"), lists.single().mentions.map { it.typeName })
    }

    @Test
    fun `const clears pending aspect attribute`() {
        val text = """
            #[aspect(advice = [LeakedAspect])]
            const LIMIT: u32 = 1;
            impl GreetingService for GreetingServiceImpl {}
        """.trimIndent()

        val source = RustAdviceParser.parse(text)

        assertTrue(source.traitImpls.isEmpty())
        assertTrue(source.aspectTypes.isEmpty())
        assertTrue(source.adviceLists.isEmpty())
    }

    @Test
    fun `cfn identifier inside impl body is not treated as method declaration`() {
        val text = """
            #[aspect(mode = "simple")]
            impl GreetingService for GreetingServiceImpl {
                fn real(&self) {}
                cfn fake(&self) {}
            }
        """.trimIndent()

        val methods = RustAdviceParser.parse(text).proxiedMethods

        assertEquals(listOf("real"), methods.map { it.methodName })
    }
}
