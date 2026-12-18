package com.simplestarter.rustrover.core.inject.resolve

import com.simplestarter.rustrover.core.inject.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.model.ConditionSpec
import com.simplestarter.rustrover.core.inject.model.InjectionSite
import com.simplestarter.rustrover.core.inject.model.RegistrationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class InjectionResolverTest {

    private fun component(
        type: String,
        name: String = type,
        condition: ConditionSpec = ConditionSpec.Unconditional,
    ) = ComponentRegistration(
        typeName = type,
        name = name,
        primary = false,
        kind = RegistrationKind.COMPONENT,
        declarationOffset = 0,
        condition = condition,
    )

    private fun provider(
        type: String,
        name: String = type,
        primary: Boolean = false,
        condition: ConditionSpec = ConditionSpec.Unconditional,
    ) = ComponentRegistration(
        typeName = type,
        name = name,
        primary = primary,
        kind = RegistrationKind.PROVIDER,
        declarationOffset = 0,
        condition = condition,
    )

    private fun site(type: String, requestedName: String? = null) = InjectionSite(
        ownerName = "Owner",
        fieldName = "field",
        nameOffset = 0,
        attributeStart = 0,
        attributeEnd = 0,
        type = type,
        requestedName = requestedName,
    )

    @Test
    fun `vec of trait collects every implementation`() {
        val registrations = listOf(
            component("XmlParser"),
            component("JsonParser"),
            component("CsvParser", "CsvFileParser"),
            component("Unrelated"),
        )
        val traitImpls = mapOf(
            "XmlParser" to setOf("FileParser"),
            "JsonParser" to setOf("FileParser"),
            "CsvParser" to setOf("FileParser"),
        )

        val kind = InjectionResolver.kindOf(site("Vec<Arc<dyn FileParser>>"))
        assertIs<InjectKind.AllOfTrait>(kind)
        assertEquals(
            listOf("XmlParser", "JsonParser", "CsvParser"),
            InjectionResolver.resolve(kind, registrations, traitImpls).map { it.typeName },
        )
    }

    @Test
    fun `trait injection narrows by name`() {
        val registrations = listOf(component("JsonParser"), component("CsvParser", "CsvFileParser"))
        val traitImpls = mapOf(
            "JsonParser" to setOf("FileParser"),
            "CsvParser" to setOf("FileParser"),
        )

        val kind = InjectionResolver.kindOf(site("Arc<dyn FileParser>", "CsvFileParser"))
        assertEquals(listOf("CsvParser"), InjectionResolver.resolve(kind, registrations, traitImpls).map { it.typeName })
    }

    @Test
    fun `trait injection without name returns all implementations`() {
        val registrations = listOf(component("JsonParser"), component("XmlParser"))
        val traitImpls = mapOf(
            "JsonParser" to setOf("FileParser"),
            "XmlParser" to setOf("FileParser"),
        )

        val kind = InjectionResolver.kindOf(site("Arc<dyn FileParser + Send + Sync>"))
        assertIs<InjectKind.Trait>(kind)
        assertEquals(2, InjectionResolver.resolve(kind, registrations, traitImpls).size)
    }

    @Test
    fun `concrete injection prefers primary`() {
        val registrations = listOf(
            provider("TxManager", "TxManager"),
            provider("TxManager", "userTxPrimary", primary = true),
            provider("TxManager", "userTxBackup"),
        )

        val kind = InjectionResolver.kindOf(site("Arc<TxManager>"))
        assertEquals(
            listOf("userTxPrimary"),
            InjectionResolver.resolve(kind, registrations, emptyMap()).map { it.name },
        )
    }

    @Test
    fun `concrete injection prefers registration named after the type`() {
        val registrations = listOf(
            provider("ConnPool", "ConnPool"),
            provider("ConnPool", "userPool"),
        )

        val kind = InjectionResolver.kindOf(site("Arc<ConnPool>"))
        assertEquals(
            listOf("ConnPool"),
            InjectionResolver.resolve(kind, registrations, emptyMap()).map { it.name },
        )
    }

    @Test
    fun `concrete injection honors explicit name`() {
        val registrations = listOf(
            provider("ConnPool", "ConnPool"),
            provider("ConnPool", "userPool"),
        )

        val kind = InjectionResolver.kindOf(site("Arc<ConnPool>", "userPool"))
        assertEquals(
            listOf("userPool"),
            InjectionResolver.resolve(kind, registrations, emptyMap()).map { it.name },
        )
    }

    @Test
    fun `concrete injection falls back to unique registration`() {
        val registrations = listOf(provider("SqlDialect", "plugin-sqlite"))

        val kind = InjectionResolver.kindOf(site("std::sync::Arc<SqlDialect>"))
        assertEquals(
            listOf("plugin-sqlite"),
            InjectionResolver.resolve(kind, registrations, emptyMap()).map { it.name },
        )
    }

    @Test
    fun `unsupported types yield no kind`() {
        assertIs<InjectKind.Unsupported>(InjectionResolver.kindOf(site("String")))
        assertTrue(InjectionResolver.resolve(InjectKind.Unsupported, emptyList(), emptyMap()).isEmpty())
    }

    @Test
    fun `missing-type default backs off when another instance exists`() {
        val fallback = provider("ConnPool", "ConnPool", condition = ConditionSpec.MissingType("ConnPool"))
        val user = provider("ConnPool", "userPool")
        val registrations = listOf(fallback, user)

        val unnamed = InjectionResolver.kindOf(site("Arc<ConnPool>"))
        assertEquals(listOf("userPool"), InjectionResolver.resolve(unnamed, registrations, emptyMap()).map { it.name })

        val namedFallback = InjectionResolver.kindOf(site("Arc<ConnPool>", "ConnPool"))
        assertTrue(InjectionResolver.resolve(namedFallback, registrations, emptyMap()).isEmpty())
    }

    @Test
    fun `missing-trait default backs off when another implementation exists`() {
        val fallback = component("DefaultCache", condition = ConditionSpec.MissingTrait("CacheService"))
        val redis = component("RedisCache")
        val traitImpls = mapOf(
            "DefaultCache" to setOf("CacheService"),
            "RedisCache" to setOf("CacheService"),
        )

        val kind = InjectionResolver.kindOf(site("Arc<dyn CacheService>"))
        assertEquals(
            listOf("RedisCache"),
            InjectionResolver.resolve(kind, listOf(fallback, redis), traitImpls).map { it.name },
        )

        val sole = InjectionResolver.resolve(kind, listOf(fallback), traitImpls)
        assertEquals(listOf("DefaultCache"), sole.map { it.name })
    }

    @Test
    fun `unknown condition makes same-type injection list candidates`() {
        val plain = provider("Cache", "Cache")
        val custom = provider("Cache", "customCache", condition = ConditionSpec.Unknown)
        val registrations = listOf(plain, custom)

        val kind = InjectionResolver.kindOf(site("Arc<Cache>"))
        assertEquals(
            listOf("Cache", "customCache"),
            InjectionResolver.resolve(kind, registrations, emptyMap()).map { it.name },
        )

        val primaryConditional = provider("Cache", "primaryCache", primary = true, condition = ConditionSpec.Unknown)
        val withPrimary = InjectionResolver.resolve(kind, listOf(plain, primaryConditional), emptyMap())
        assertEquals(listOf("primaryCache", "Cache"), withPrimary.map { it.name })
    }

    @Test
    fun `aspect-proxied component resolves for trait injection but not concrete injection`() {
        val registrations = listOf(component("GreetingServiceImpl"))
        val traitImpls = mapOf("GreetingServiceImpl" to setOf("GreetingService"))
        val aspectTypes = setOf("GreetingServiceImpl")

        val traitKind = InjectionResolver.kindOf(site("Arc<dyn GreetingService>"))
        assertEquals(
            listOf("GreetingServiceImpl"),
            InjectionResolver.resolve(traitKind, registrations, traitImpls, aspectTypes).map { it.name },
        )

        val concreteKind = InjectionResolver.kindOf(site("Arc<GreetingServiceImpl>"))
        assertTrue(
            InjectionResolver.resolve(concreteKind, registrations, traitImpls, aspectTypes).isEmpty(),
        )
    }
}
