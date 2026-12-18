package com.simplestarter.rustrover.core.inject.resolve

import com.simplestarter.rustrover.core.inject.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.model.ConditionSpec
import com.simplestarter.rustrover.core.inject.model.InjectionSite
import com.simplestarter.rustrover.core.inject.model.RegistrationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InjectionReverseTest {

    private fun component(
        type: String,
        name: String = type,
        primary: Boolean = false,
        condition: ConditionSpec = ConditionSpec.Unconditional,
    ) = ComponentRegistration(
        typeName = type,
        name = name,
        primary = primary,
        kind = RegistrationKind.COMPONENT,
        declarationOffset = 0,
        condition = condition,
    )

    private fun site(owner: String, field: String, type: String, requestedName: String? = null) = InjectionSite(
        ownerName = owner,
        fieldName = field,
        nameOffset = 0,
        attributeStart = 0,
        attributeEnd = 0,
        type = type,
        requestedName = requestedName,
    )

    private fun reverse(
        sites: List<InjectionSite>,
        registrations: List<ComponentRegistration>,
        traitImpls: Map<String, Set<String>> = emptyMap(),
    ): Map<ComponentRegistration, List<String>> = reverseInjectionUses(
        sites.map { InjectionUse(it.fieldName, it) },
        registrations,
        traitImpls,
    )

    @Test
    fun `unnamed trait sites land on every implementation`() {
        val json = component("JsonParser")
        val csv = component("CsvParser", "CsvFileParser")
        val sites = listOf(
            site("Controller", "all", "Vec<Arc<dyn FileParser>>"),
            site("Controller", "single", "Arc<dyn FileParser>"),
            site("Controller", "named", "Arc<dyn FileParser>", "CsvFileParser"),
        )

        val result = reverse(
            sites,
            listOf(json, csv),
            mapOf("JsonParser" to setOf("FileParser"), "CsvParser" to setOf("FileParser")),
        )

        assertEquals(listOf("all", "single"), result[json])
        assertEquals(listOf("all", "single", "named"), result[csv])
    }

    @Test
    fun `concrete sites follow forward resolution`() {
        val named = component("ConnPool", "ConnPool")
        val pool = component("ConnPool", "userPool")
        val primary = component("TxManager", "userTxPrimary", primary = true)
        val backup = component("TxManager", "userTxBackup")
        val sites = listOf(
            site("Service", "pool", "Arc<ConnPool>"),
            site("Service", "explicit", "Arc<ConnPool>", "userPool"),
            site("Service", "tx", "Arc<TxManager>"),
        )

        val result = reverse(sites, listOf(named, pool, primary, backup))

        assertEquals(listOf("pool"), result[named])
        assertEquals(listOf("explicit"), result[pool])
        assertEquals(listOf("tx"), result[primary])
        assertTrue(result[backup].isNullOrEmpty())
    }

    @Test
    fun `unsupported sites never match`() {
        val registration = component("JsonParser")
        val result = reverse(listOf(site("Service", "raw", "String")), listOf(registration))

        assertTrue(result.isEmpty())
    }

    @Test
    fun `backed off default receives no injection sites`() {
        val fallback = component("ConnPool", "ConnPool", condition = ConditionSpec.MissingType("ConnPool"))
        val user = component("ConnPool", "userPool")
        val result = reverse(listOf(site("DbService", "conn_pool", "Arc<ConnPool>")), listOf(fallback, user))

        assertTrue(result[fallback].isNullOrEmpty())
        assertEquals(listOf("conn_pool"), result[user])
    }

    @Test
    fun `structurally identical registrations stay separate by identity`() {
        val first = component("JsonParser")
        val second = component("JsonParser")
        val result = reverse(listOf(site("Service", "parser", "Arc<JsonParser>")), listOf(first, second))

        assertEquals(2, result.size)
        assertTrue(result.keys.any { it === first })
        assertTrue(result.keys.any { it === second })
    }

    @Test
    fun `aspect-proxied registration receives trait sites only`() {
        val impl = component("GreetingServiceImpl")
        val sites = listOf(
            site("Consumer", "service", "Arc<dyn GreetingService>"),
            site("Consumer", "concrete", "Arc<GreetingServiceImpl>"),
        )
        val result = reverseInjectionUses(
            sites.map { InjectionUse(it.fieldName, it) },
            listOf(impl),
            mapOf("GreetingServiceImpl" to setOf("GreetingService")),
            setOf("GreetingServiceImpl"),
        )

        assertEquals(listOf("service"), result[impl])
    }
}
