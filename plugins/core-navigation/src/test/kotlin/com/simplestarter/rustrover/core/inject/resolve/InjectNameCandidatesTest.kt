package com.simplestarter.rustrover.core.inject.resolve

import com.simplestarter.rustrover.core.inject.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.model.ConditionSpec
import com.simplestarter.rustrover.core.inject.model.InjectionSite
import com.simplestarter.rustrover.core.inject.model.RegistrationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InjectNameCandidatesTest {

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

    private fun site(type: String, requestedName: String? = null) = InjectionSite(
        ownerName = "Owner",
        fieldName = "field",
        nameOffset = 0,
        attributeStart = 0,
        attributeEnd = 0,
        type = type,
        requestedName = requestedName,
    )

    private val traitImpls = mapOf(
        "JsonParser" to setOf("FileParser"),
        "CsvParser" to setOf("FileParser"),
        "Unrelated" to setOf("Other"),
    )

    @Test
    fun `trait injection lists implementations by name`() {
        val registrations = listOf(
            component("JsonParser"),
            component("CsvParser", "CsvFileParser"),
            component("Unrelated"),
        )

        val kind = InjectionResolver.kindOf(site("Arc<dyn FileParser>", "JsonParser"))
        val names = InjectNameCandidates.forKind(kind, registrations, traitImpls).map { it.name }
        assertEquals(listOf("CsvFileParser", "JsonParser"), names)
    }

    @Test
    fun `concrete injection lists registrations of the same type`() {
        val registrations = listOf(
            component("ConnPool"),
            component("ConnPool", "userPool"),
            component("OtherPool", "otherPool"),
        )

        val kind = InjectionResolver.kindOf(site("Arc<ConnPool>", "missing"))
        val names = InjectNameCandidates.forKind(kind, registrations, traitImpls).map { it.name }
        assertEquals(listOf("ConnPool", "userPool"), names)
    }

    @Test
    fun `backed off defaults are not offered as names`() {
        val registrations = listOf(
            component("ConnPool", "ConnPool", ConditionSpec.MissingType("ConnPool")),
            component("ConnPool", "userPool"),
        )

        val kind = InjectionResolver.kindOf(site("Arc<ConnPool>", "ConnPool"))
        val names = InjectNameCandidates.forKind(kind, registrations, traitImpls).map { it.name }
        assertEquals(listOf("userPool"), names)
    }

    @Test
    fun `all-of-trait and unsupported kinds have no name candidates`() {
        val registrations = listOf(component("JsonParser"))

        assertTrue(
            InjectNameCandidates.forKind(
                InjectionResolver.kindOf(site("Vec<Arc<dyn FileParser>>")),
                registrations,
                traitImpls,
            ).isEmpty(),
        )
        assertTrue(
            InjectNameCandidates.forKind(
                InjectionResolver.kindOf(site("String")),
                registrations,
                traitImpls,
            ).isEmpty(),
        )
    }

    @Test
    fun `concrete candidates exclude aspect-proxied types`() {
        val registrations = listOf(component("GreetingServiceImpl"))
        val impls = mapOf("GreetingServiceImpl" to setOf("GreetingService"))

        val traitKind = InjectionResolver.kindOf(site("Arc<dyn GreetingService>", "missing"))
        val concreteKind = InjectionResolver.kindOf(site("Arc<GreetingServiceImpl>", "missing"))

        assertEquals(
            listOf("GreetingServiceImpl"),
            InjectNameCandidates.forKind(traitKind, registrations, impls, setOf("GreetingServiceImpl"))
                .map { it.name },
        )
        assertTrue(
            InjectNameCandidates.forKind(concreteKind, registrations, impls, setOf("GreetingServiceImpl"))
                .isEmpty(),
        )
    }
}
