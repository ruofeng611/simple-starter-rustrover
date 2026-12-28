package com.simplestarter.rustrover.aop

/** simple-starter AOP 宏属性与 advice trait 名称。 */
object AspectMacros {

    const val ASPECT = "aspect"
    const val ADVISE = "advise"
    const val AROUND = "Around"
    const val SIMPLE_ASPECT = "SimpleAspect"

    val adviceTraits: List<String> = listOf(AROUND, SIMPLE_ASPECT)
    val adviceTraitSet: Set<String> = adviceTraits.toSet()

    /** `#[aspect(advice = [...])]` 与 `#[advise(...)]` 属性名。 */
    val attributes: Set<String> = setOf(ASPECT, ADVISE)

    private val sourceKeywords: List<String> = listOf(ASPECT, ADVISE, AROUND, SIMPLE_ASPECT)

    private val mentionPatterns: Map<String, Regex> =
        attributes.associateWith { mentionRegex(it) }

    fun isAspectAttribute(name: String): Boolean = name == ASPECT

    fun isAdviseAttribute(name: String): Boolean = name == ADVISE

    fun sourceMayContainAdviceData(text: String): Boolean =
        sourceKeywords.any { text.contains(it) }

    fun mentionsAnyAttribute(text: String, names: Set<String> = attributes): Boolean =
        names.any { mentionsAttribute(text, it) }

    fun mentionsAttribute(text: String, name: String): Boolean =
        mentionPatterns[name]?.containsMatchIn(text) == true

    private fun mentionRegex(name: String): Regex =
        Regex("""#\[\s*(?:::\s*)?(?:[A-Za-z_][A-Za-z0-9_]*\s*::\s*)*$name\b""")
}
