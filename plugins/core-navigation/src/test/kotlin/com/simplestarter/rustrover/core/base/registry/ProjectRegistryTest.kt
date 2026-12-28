package com.simplestarter.rustrover.core.base.registry

import com.simplestarter.rustrover.core.base.api.InjectionRules
import com.simplestarter.rustrover.core.base.api.RegistryFeature
import com.simplestarter.rustrover.core.base.model.TraitImpl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ProjectRegistryTest {

    @Test
    fun `merges config and injection records into one snapshot`() {
        val config = FileRecord.parse(
            "src/config.rs",
            """
                struct WebConfig {
                    port: u16,
                }

                #[configuration("database")]
                struct DbConfig {
                    path: String,
                }
            """.trimIndent(),
        )
        val service = FileRecord.parse(
            "src/service.rs",
            """
                #[component]
                struct Service {
                    #[inject]
                    db: Arc<DbConfig>,
                }

                #[injectable]
                impl SomeTrait for Service {}

                fn load() {
                    let cfg: WebConfig = get_config_to_struct(config, "web")?;
                }
            """.trimIndent(),
        )

        val snapshot = ProjectRegistry(listOf(config, service)).snapshot()

        assertEquals(setOf("src/config.rs", "src/service.rs"), snapshot.files.keys)
        assertEquals("database", snapshot.configs.single { it.name == "DbConfig" }.configurationPrefix)

        val bound = snapshot.configs.single { it.name == "WebConfig" }
        assertEquals("web", bound.configurationPrefix)
        assertEquals("src/config.rs", snapshot.configPathOf(bound))
        assertEquals("src/config.rs", snapshot.configPathOf(snapshot.structsByName.getValue("WebConfig")))

        assertEquals(listOf("DbConfig", "Service"), snapshot.registrations.map { it.typeName })
        val registration = snapshot.registrations.single { it.typeName == "Service" }
        assertEquals("src/service.rs", snapshot.injectionPathOf(registration))
        assertEquals(
            "src/config.rs",
            snapshot.injectionPathOf(snapshot.registrations.single { it.typeName == "DbConfig" }),
        )
        assertEquals(setOf("SomeTrait"), snapshot.traitImpls["Service"])
        assertTrue(snapshot.excludedConcreteTypes.isEmpty())

        val site = snapshot.sites.single()
        assertEquals("src/service.rs", site.filePath)
        assertEquals("db", site.site.fieldName)
    }

    @Test
    fun `position-only edits preserve structure version and reuse snapshot`() {
        var snapshotBuilds = 0
        val feature = object : RegistryFeature {
            override val id = "position"
            override val snapshotDependsOnOffsets: Boolean = false
            override fun mayHaveData(text: String) = text.contains("sample_marker")
            override fun parse(text: String): Any? {
                val match = Regex("""sample_marker\((\w+)\)""").find(text) ?: return null
                return match.groupValues[1] to match.range.first
            }

            override fun structuralKey(fragment: Any): Any? = (fragment as Pair<*, *>).first

            override fun buildSnapshot(fragments: Map<String, Any>): Any {
                snapshotBuilds++
                return fragments.values.map { (it as Pair<*, *>).first as String }.toSet()
            }
        }

        val first = FileRecord.parse(
            "src/lib.rs",
            "fn load() { sample_marker(GreetingAspect); }\n",
            features = listOf(feature),
        )
        val registry = ProjectRegistry(listOf(first), features = listOf(feature))
        val before = registry.snapshot()
        val beforeFeature = before.feature<Set<String>>("position")

        val shifted = FileRecord.parse(
            "src/lib.rs",
            "\n\n\nfn load() { sample_marker(GreetingAspect); }\n",
            features = listOf(feature),
        )
        assertTrue(registry.put(shifted))
        val afterShift = registry.snapshot()

        assertEquals(before.structureVersion, afterShift.structureVersion)
        assertSame(beforeFeature, afterShift.feature("position"))
        assertEquals(1, snapshotBuilds)

        val changed = FileRecord.parse(
            "src/lib.rs",
            "fn load() { sample_marker(OtherAspect); }\n",
            features = listOf(feature),
        )
        assertTrue(registry.put(changed))
        val afterChange = registry.snapshot()

        assertEquals(before.structureVersion + 1, afterChange.structureVersion)
        assertEquals(setOf("OtherAspect"), afterChange.feature<Set<String>>("position"))
        assertEquals(2, snapshotBuilds)
    }

    @Test
    fun `aggregates feature fragments and merges injection rules`() {
        val feature = object : RegistryFeature {
            override val id = "sample"
            override fun mayHaveData(text: String) = text.contains("sample_marker")
            override fun parse(text: String): Any? =
                Regex("""sample_marker\((\w+)\)""").find(text)?.groupValues?.get(1)

            override fun buildSnapshot(fragments: Map<String, Any>): Any =
                fragments.values.map { it.toString() }.toSet()

            override fun injectionRules(snapshot: Any?): InjectionRules =
                InjectionRules(
                    traitImpls = listOf(TraitImpl("Service", "ProxiedTrait")),
                    excludedConcreteTypes = setOf("Service"),
                )
        }

        val record = FileRecord.parse(
            "src/service.rs",
            """
                #[component]
                struct Service {}

                fn load() { sample_marker(GreetingAspect); }
            """.trimIndent(),
            features = listOf(feature),
        )
        val plain = FileRecord.parse("src/plain.rs", "fn main() {}\n", features = listOf(feature))

        assertEquals(setOf("sample"), record.features.keys)
        assertTrue(plain.features.isEmpty())

        val snapshot = ProjectRegistry(listOf(record, plain), features = listOf(feature)).snapshot()

        assertEquals(setOf("GreetingAspect"), snapshot.feature<Set<String>>("sample"))
        assertEquals(setOf("ProxiedTrait"), snapshot.traitImpls["Service"])
        assertEquals(setOf("Service"), snapshot.excludedConcreteTypes)
    }

    @Test
    fun `removing a feature strips fragments and invalidates cached snapshot`() {
        val feature = object : RegistryFeature {
            override val id = "sample"
            override fun mayHaveData(text: String) = text.contains("sample_marker")
            override fun parse(text: String): Any? =
                Regex("""sample_marker\((\w+)\)""").find(text)?.groupValues?.get(1)

            override fun buildSnapshot(fragments: Map<String, Any>): Any =
                fragments.values.map { it.toString() }.toSet()
        }
        val record = FileRecord.parse(
            "src/service.rs",
            "fn load() { sample_marker(GreetingAspect); }\n",
            features = listOf(feature),
        )
        val registry = ProjectRegistry(listOf(record), features = listOf(feature))
        val before = registry.snapshot()
        assertEquals(setOf("GreetingAspect"), before.feature<Set<String>>("sample"))

        assertTrue(registry.removeFeature("sample"))
        assertFalse(registry.removeFeature("sample"))
        val after = registry.snapshot()

        assertNotSame(before, after)
        assertNull(after.feature<Any>("sample"))
        assertTrue(after.files.getValue("src/service.rs").features.isEmpty())
        assertEquals(before.structureVersion + 1, after.structureVersion)
    }

    @Test
    fun `updates and removes individual file records`() {
        val config = FileRecord.parse(
            "src/config.rs",
            """
                struct WebConfig {
                    port: u16,
                }

                #[configuration("database")]
                struct DbConfig {
                    path: String,
                }
            """.trimIndent(),
        )
        val service = FileRecord.parse(
            "src/service.rs",
            """
                #[component]
                struct Service {
                    #[inject]
                    db: Arc<DbConfig>,
                }

                fn load() {
                    let cfg: WebConfig = get_config_to_struct(config, "web")?;
                }
            """.trimIndent(),
        )

        val registry = ProjectRegistry()
        assertTrue(registry.put(config))
        val configOnly = registry.snapshot()
        assertEquals(setOf("src/config.rs"), configOnly.files.keys)
        assertTrue(configOnly.configs.none { it.name == "WebConfig" })
        assertSame(configOnly, registry.snapshot())

        assertFalse(registry.put(config))
        assertSame(configOnly, registry.snapshot())

        assertTrue(registry.put(service))
        val merged = registry.snapshot()
        assertNotSame(configOnly, merged)
        assertEquals(setOf("src/config.rs", "src/service.rs"), merged.files.keys)
        assertEquals("web", merged.configs.single { it.name == "WebConfig" }.configurationPrefix)
        assertEquals(
            "src/service.rs",
            merged.injectionPathOf(merged.registrations.single { it.typeName == "Service" }),
        )

        val updatedService = FileRecord.parse(
            "src/service.rs",
            """
                #[component]
                struct Controller {
                    #[inject]
                    repo: Arc<DbConfig>,
                }
            """.trimIndent(),
        )
        assertTrue(registry.put(updatedService))
        val serviceUpdated = registry.snapshot()
        assertNotSame(merged, serviceUpdated)
        assertTrue(serviceUpdated.registrations.any { it.typeName == "Controller" })
        assertTrue(serviceUpdated.registrations.none { it.typeName == "Service" })
        assertEquals(
            "src/service.rs",
            serviceUpdated.injectionPathOf(serviceUpdated.registrations.single { it.typeName == "Controller" }),
        )
        assertTrue(serviceUpdated.sites.any { it.site.fieldName == "repo" })
        assertTrue(serviceUpdated.sites.none { it.site.fieldName == "db" })
        assertTrue(serviceUpdated.configs.none { it.name == "WebConfig" })

        // 旧快照不受后续记录更新影响。
        assertTrue(merged.registrations.any { it.typeName == "Service" })
        assertTrue(merged.sites.any { it.site.fieldName == "db" })

        val updatedConfig = FileRecord.parse(
            "src/config.rs",
            """
                #[configuration("database")]
                struct DbConfig {
                    path: String,
                }
            """.trimIndent(),
        )
        assertTrue(registry.put(updatedConfig))
        val configUpdated = registry.snapshot()
        assertNotSame(serviceUpdated, configUpdated)
        assertFalse(configUpdated.structsByName.containsKey("WebConfig"))
        assertEquals(listOf("DbConfig"), configUpdated.configs.map { it.name })

        assertTrue(registry.remove("src/service.rs"))
        assertFalse(registry.remove("src/service.rs"))
        val afterRemove = registry.snapshot()
        assertNotSame(configUpdated, afterRemove)
        assertEquals(setOf("src/config.rs"), afterRemove.files.keys)
        assertEquals(listOf("DbConfig"), afterRemove.registrations.map { it.typeName })
        assertTrue(afterRemove.sites.isEmpty())
        assertSame(afterRemove, registry.snapshot())
    }
}
