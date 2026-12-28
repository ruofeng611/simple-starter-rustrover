package com.simplestarter.rustrover.aop

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AspectMacrosTest {

    @Test
    fun `prefilter covers aspect macros and advice trait implementations`() {
        assertTrue(AspectMacros.sourceMayContainAdviceData("#[aspect] impl T for S {}"))
        assertTrue(AspectMacros.sourceMayContainAdviceData("#[advise(Local)] fn f() {}"))
        assertTrue(AspectMacros.sourceMayContainAdviceData("impl Around for A {}"))
        assertTrue(AspectMacros.sourceMayContainAdviceData("impl SimpleAspect for A {}"))
        assertFalse(AspectMacros.sourceMayContainAdviceData("#[component] struct S;"))
    }

    @Test
    fun `mention checks accept plain and qualified attributes`() {
        assertTrue(AspectMacros.mentionsAttribute("#[aspect]", "aspect"))
        assertTrue(AspectMacros.mentionsAttribute("#[simple_starter_core::advise(Local)]", "advise"))
        assertTrue(AspectMacros.mentionsAnyAttribute("#[simple_starter_core::aspect(advice = [A])]"))
        assertFalse(AspectMacros.mentionsAttribute("fn aspect_name() {}", "aspect"))
        assertFalse(AspectMacros.mentionsAnyAttribute("#[component] struct S;"))
    }
}
