package com.simplestarter.rustrover.aop.registry

import com.simplestarter.rustrover.aop.model.AdviceRegistryFragment
import com.simplestarter.rustrover.aop.model.AdviceSnapshot
import com.simplestarter.rustrover.core.base.api.InjectionRules
import com.simplestarter.rustrover.core.base.model.TraitImpl
import com.simplestarter.rustrover.core.base.registry.FileRecord
import com.simplestarter.rustrover.core.base.registry.ProjectRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AdviceRegistryFeatureTest {

    private val feature = AdviceRegistryFeature()

    @Test
    fun `contributes trait impls excluded concrete types and advice snapshot`() {
        val service = FileRecord.parse(
            "src/service.rs",
            """
                #[component]
                pub struct GreetingServiceImpl;

                #[aspect(advice = [GlobalFirstAspect])]
                impl GreetingService for GreetingServiceImpl {
                    #[advise(LocalFirstAspect)]
                    async fn greet(&self) {}
                }
            """.trimIndent(),
            features = listOf(feature),
        )
        val aspect = FileRecord.parse(
            "src/aspect.rs",
            """
                #[component]
                pub struct GlobalFirstAspect;

                #[async_trait]
                impl Around for GlobalFirstAspect {
                    async fn around(&self) {}
                }
            """.trimIndent(),
            features = listOf(feature),
        )
        val plain = FileRecord.parse("src/plain.rs", "fn main() {}\n", features = listOf(feature))

        assertTrue(plain.features.isEmpty())

        val snapshot = ProjectRegistry(listOf(service, aspect, plain), features = listOf(feature)).snapshot()

        assertEquals(setOf("GreetingService"), snapshot.traitImpls["GreetingServiceImpl"])
        assertEquals(setOf("GreetingServiceImpl"), snapshot.excludedConcreteTypes)

        val advice = assertNotNull(snapshot.feature<AdviceSnapshot>(AdviceRegistryFeature.ID))
        assertEquals(setOf("GreetingServiceImpl"), advice.aspectTypes)
        assertEquals(listOf(TraitImpl("GreetingServiceImpl", "GreetingService")), advice.traitImpls)
        assertEquals(setOf("Around"), advice.adviceTraitImpls["GlobalFirstAspect"])
        assertEquals(
            listOf("src/aspect.rs"),
            advice.adviceImpls.map { it.filePath },
        )
    }

    @Test
    fun `stores only registry fragment and reuses snapshot on position-only edits`() {
        val source = """
            #[aspect(advice = [GlobalFirstAspect])]
            impl GreetingService for GreetingServiceImpl {
                #[advise(LocalFirstAspect)]
                async fn greet(&self) {}
            }

            #[async_trait]
            impl Around for GlobalFirstAspect {
                async fn around(&self) {}
            }
        """.trimIndent()
        val shiftedSource = "\n\n$source"

        val first = FileRecord.parse("src/service.rs", source, features = listOf(feature))
        val fragment = assertNotNull(first.features[AdviceRegistryFeature.ID] as? AdviceRegistryFragment)
        assertEquals(setOf("GreetingServiceImpl"), fragment.aspectTypes)
        assertEquals(listOf("GreetingServiceImpl"), fragment.traitImpls.map { it.typeName })
        assertEquals(setOf("around"), fragment.adviceImpls.single().methodOffsets.keys)

        val shifted = FileRecord.parse("src/service.rs", shiftedSource, features = listOf(feature))
        val shiftedFragment = assertNotNull(shifted.features[AdviceRegistryFeature.ID] as? AdviceRegistryFragment)
        assertEquals(feature.structuralKey(fragment), feature.structuralKey(shiftedFragment))

        val registry = ProjectRegistry(listOf(first), features = listOf(feature))
        val before = registry.snapshot()
        val beforeAdvice = assertNotNull(before.feature<AdviceSnapshot>(AdviceRegistryFeature.ID))

        assertTrue(registry.put(shifted))
        val afterShift = registry.snapshot()
        assertEquals(before.structureVersion, afterShift.structureVersion)
        assertSame(beforeAdvice, afterShift.feature<AdviceSnapshot>(AdviceRegistryFeature.ID))

        val addedMethod = FileRecord.parse(
            "src/service.rs",
            shiftedSource.replace(
                "async fn around(&self) {}",
                "async fn around(&self) {}\n    async fn extra(&self) {}",
            ),
            features = listOf(feature),
        )
        assertTrue(registry.put(addedMethod))
        val afterChange = registry.snapshot()
        assertEquals(before.structureVersion + 1, afterChange.structureVersion)
        val changedAdvice = assertNotNull(afterChange.feature<AdviceSnapshot>(AdviceRegistryFeature.ID))
        assertEquals(setOf("around", "extra"), changedAdvice.adviceImpls.single().methodNames)
    }

    @Test
    fun `preserves duplicate advice impl summaries with fragment indices`() {
        val source = """
            #[async_trait]
            impl Around for DuplicateAspect {
                async fn around(&self) {}
            }

            #[async_trait]
            impl Around for DuplicateAspect {
                async fn around(&self) {}
            }
        """.trimIndent()
        val record = FileRecord.parse("src/duplicate.rs", source, features = listOf(feature))
        val snapshot = ProjectRegistry(listOf(record), features = listOf(feature)).snapshot()
        val advice = assertNotNull(snapshot.feature<AdviceSnapshot>(AdviceRegistryFeature.ID))

        assertEquals(listOf(0, 1), advice.adviceImpls.map { it.index })
        assertEquals(listOf("DuplicateAspect", "DuplicateAspect"), advice.adviceImpls.map { it.typeName })
        assertEquals(listOf("Around", "Around"), advice.adviceImpls.map { it.traitName })
    }

    @Test
    fun `produces no feature snapshot or injection rules without advice data`() {
        assertFalseSourceMayHaveData(feature, "fn main() {}\n")
        assertNull(feature.buildSnapshot(emptyMap()))
        assertEquals(InjectionRules.NONE, feature.injectionRules(null))
        assertEquals(InjectionRules.NONE, feature.injectionRules("unexpected"))
    }

    private fun assertFalseSourceMayHaveData(feature: AdviceRegistryFeature, text: String) {
        assertEquals(false, feature.mayHaveData(text))
        assertNull(feature.parse(text))
    }
}
