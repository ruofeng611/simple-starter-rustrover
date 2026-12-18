package com.simplestarter.rustrover.core.inject.resolve

import com.simplestarter.rustrover.core.inject.model.AdviceMention
import com.simplestarter.rustrover.core.inject.model.AspectMode
import com.simplestarter.rustrover.core.inject.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.model.RegistrationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AdviceResolverTest {

    private fun component(typeName: String, name: String = typeName) = ComponentRegistration(
        typeName = typeName,
        name = name,
        primary = false,
        kind = RegistrationKind.COMPONENT,
        declarationOffset = 0,
    )

    @Test
    fun `filters candidates by aspect mode and sorts unique registration types`() {
        val registrations = listOf(
            component("GlobalSecondAspect"),
            component("GlobalFirstAspect"),
            component("GlobalFirstAspect", name = "RenamedGlobalFirst"),
            component("SimpleGlobalAspect"),
            component("PlainComponent"),
        )
        val impls = mapOf(
            "GlobalFirstAspect" to setOf("Around"),
            "GlobalSecondAspect" to setOf("Around"),
            "SimpleGlobalAspect" to setOf("SimpleAspect"),
            "UnregisteredAspect" to setOf("Around"),
        )

        assertEquals(
            listOf(
                AdviceCandidate("GlobalFirstAspect"),
                AdviceCandidate("GlobalSecondAspect"),
            ),
            AdviceResolver.candidates(AspectMode.TYPED, registrations, impls),
        )
        assertEquals(
            listOf(AdviceCandidate("SimpleGlobalAspect")),
            AdviceResolver.candidates(AspectMode.SIMPLE, registrations, impls),
        )
    }

    @Test
    fun `resolves advice mention by concrete type regardless of component name`() {
        val registrations = listOf(
            component("GlobalFirstAspect", name = "FirstAdvice"),
            component("OtherAspect"),
        )
        val mention = AdviceMention("GlobalFirstAspect", 0, 18, AspectMode.TYPED)

        assertEquals(
            listOf(registrations[0]),
            AdviceResolver.resolve(mention, registrations),
        )
        assertTrue(
            AdviceResolver.resolve(AdviceMention("MissingAspect", 0, 13, AspectMode.TYPED), registrations)
                .isEmpty(),
        )
    }

    @Test
    fun `maps advice trait mode to implemented method offsets`() {
        assertEquals(
            listOf("around" to 120),
            AdviceResolver.methodTargets("Around", mapOf("around" to 120)),
        )
        assertEquals(
            listOf("before" to 30, "after" to 80),
            AdviceResolver.methodTargets(
                "SimpleAspect",
                mapOf("after" to 80, "before" to 30, "helper" to 140),
            ),
        )
        assertEquals(
            listOf("before" to 30),
            AdviceResolver.methodTargets("SimpleAspect", mapOf("before" to 30)),
        )
        assertTrue(AdviceResolver.methodTargets("Around", emptyMap()).isEmpty())
        assertTrue(AdviceResolver.methodTargets("Unknown", mapOf("around" to 1)).isEmpty())
    }
}
