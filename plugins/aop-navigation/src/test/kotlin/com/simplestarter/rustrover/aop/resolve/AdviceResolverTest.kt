package com.simplestarter.rustrover.aop.resolve

import com.simplestarter.rustrover.aop.model.AdviceMention
import com.simplestarter.rustrover.aop.model.AspectMode
import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.base.model.ConditionSpec
import com.simplestarter.rustrover.core.base.model.RegistrationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AdviceResolverTest {

    private fun component(
        typeName: String,
        name: String = typeName,
        condition: ConditionSpec = ConditionSpec.Unconditional,
    ) = ComponentRegistration(
        typeName = typeName,
        name = name,
        primary = false,
        kind = RegistrationKind.COMPONENT,
        declarationOffset = 0,
        condition = condition,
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
            AdviceResolver.candidates(AspectMode.TYPED, registrations, emptyMap(), impls),
        )
        assertEquals(
            listOf(AdviceCandidate("SimpleGlobalAspect")),
            AdviceResolver.candidates(AspectMode.SIMPLE, registrations, emptyMap(), impls),
        )
    }

    @Test
    fun `filters backed-off registrations from advice candidates and resolution`() {
        val fallback = component("FallbackAspect", condition = ConditionSpec.MissingTrait("Around"))
        val user = component("UserAspect")
        val registrations = listOf(fallback, user)
        val traitImpls = mapOf(
            "FallbackAspect" to setOf("Around"),
            "UserAspect" to setOf("Around"),
        )

        assertEquals(
            listOf(AdviceCandidate("UserAspect")),
            AdviceResolver.candidates(AspectMode.TYPED, registrations, traitImpls, traitImpls),
        )
        val fallbackMention = AdviceMention("FallbackAspect", 0, 14, AspectMode.TYPED)
        assertTrue(AdviceResolver.resolve(fallbackMention, registrations, traitImpls, traitImpls).isEmpty())
    }

    @Test
    fun `resolves advice mention by concrete type regardless of component name`() {
        val registrations = listOf(
            component("GlobalFirstAspect", name = "FirstAdvice"),
            component("OtherAspect"),
        )
        val impls = mapOf(
            "GlobalFirstAspect" to setOf("Around"),
            "OtherAspect" to setOf("Around"),
        )
        val mention = AdviceMention("GlobalFirstAspect", 0, 18, AspectMode.TYPED)

        assertEquals(
            listOf(registrations[0]),
            AdviceResolver.resolve(mention, registrations, emptyMap(), impls),
        )
        assertTrue(
            AdviceResolver.resolve(
                AdviceMention("MissingAspect", 0, 13, AspectMode.TYPED),
                registrations,
                emptyMap(),
                impls,
            ).isEmpty(),
        )
    }

    @Test
    fun `resolution requires the target advice trait for the aspect mode`() {
        val registrations = listOf(component("GlobalFirstAspect"))
        val impls = mapOf("GlobalFirstAspect" to setOf("Around"))

        val typed = AdviceMention("GlobalFirstAspect", 0, 18, AspectMode.TYPED)
        assertEquals(
            registrations,
            AdviceResolver.resolve(typed, registrations, emptyMap(), impls),
        )
        val simple = AdviceMention("GlobalFirstAspect", 0, 18, AspectMode.SIMPLE)
        assertTrue(AdviceResolver.resolve(simple, registrations, emptyMap(), impls).isEmpty())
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
