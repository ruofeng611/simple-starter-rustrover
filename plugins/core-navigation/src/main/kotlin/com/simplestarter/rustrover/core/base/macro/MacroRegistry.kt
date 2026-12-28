package com.simplestarter.rustrover.core.base.macro

/** simple-starter 宏属性名常量；描述符、绑定规则与配置路径规则共用。 */
internal object MacroAttributes {
    const val COMPONENT = "component"
    const val PROVIDER = "provider"
    const val CONFIGURATION = "configuration"
    const val INJECTABLE = "injectable"
    const val INJECT = "inject"
    const val VALUE = "value"
}

/** simple-starter 宏在插件解析链路中承担的角色。 */
enum class MacroRole {
    COMPONENT,
    PROVIDER,
    CONFIGURATION,
    INJECTABLE,
    INJECT,
    VALUE,
}

internal data class MacroDescriptor(
    val attributeName: String,
    val roles: Set<MacroRole>,
    /** 单独出现该属性时是否可能让 `RustInjectionModel.parse` 产出注入数据。 */
    val indexTrigger: Boolean = true,
)

/**
 * simple-starter 宏属性的单一登记处。
 *
 * 源码解析、索引粗筛、编辑器快速剪枝都从同一组描述符派生，新增宏属性时在描述符表登记角色并补充对应解析逻辑。
 */
object MacroRegistry {

    private val descriptors = listOf(
        MacroDescriptor(MacroAttributes.COMPONENT, setOf(MacroRole.COMPONENT)),
        MacroDescriptor(MacroAttributes.PROVIDER, setOf(MacroRole.PROVIDER)),
        MacroDescriptor(MacroAttributes.CONFIGURATION, setOf(MacroRole.CONFIGURATION)),
        MacroDescriptor(MacroAttributes.INJECTABLE, setOf(MacroRole.INJECTABLE)),
        MacroDescriptor(MacroAttributes.INJECT, setOf(MacroRole.INJECT), indexTrigger = false),
        MacroDescriptor(MacroAttributes.VALUE, setOf(MacroRole.VALUE), indexTrigger = false),
    )

    private val rolesByName: Map<String, Set<MacroRole>> =
        descriptors.associate { it.attributeName to it.roles }

    private val attributesByRole: Map<MacroRole, Set<String>> = run {
        val result = HashMap<MacroRole, MutableSet<String>>()
        for (descriptor in descriptors) {
            for (role in descriptor.roles) {
                result.getOrPut(role) { LinkedHashSet() } += descriptor.attributeName
            }
        }
        result
    }

    private val mentionPatterns: Map<String, Regex> =
        descriptors.associate { it.attributeName to mentionRegex(it.attributeName) }

    private val sourceKeywords: List<String> =
        descriptors.filter { it.indexTrigger }.map { it.attributeName }

    val registrationAttributes: Set<String> =
        roles(MacroRole.COMPONENT, MacroRole.PROVIDER, MacroRole.CONFIGURATION)

    val injectAttributes: Set<String> =
        roles(MacroRole.INJECT)

    /** 可能引入注入点的属性：显式 `#[inject]`，或参数隐式注入的 `#[provider]`。 */
    val injectionUsageAttributes: Set<String> =
        roles(MacroRole.INJECT, MacroRole.PROVIDER)

    fun hasRole(attributeName: String, role: MacroRole): Boolean =
        rolesByName[attributeName]?.contains(role) == true

    fun attributes(role: MacroRole): Set<String> = attributesByRole[role].orEmpty()

    fun sourceMayContainInjectionData(text: String): Boolean =
        sourceKeywords.any { text.contains(it) }

    fun mentionsAnyAttribute(text: String, names: Set<String>): Boolean =
        names.any { mentionsAttribute(text, it) }

    fun mentionsAttribute(text: String, name: String): Boolean =
        mentionPatterns[name]?.containsMatchIn(text) == true

    private fun roles(vararg roles: MacroRole): Set<String> {
        val result = LinkedHashSet<String>()
        for (role in roles) result += attributes(role)
        return result
    }

    private fun mentionRegex(name: String): Regex =
        Regex("""#\[\s*(?:::\s*)?(?:[A-Za-z_][A-Za-z0-9_]*\s*::\s*)*$name\b""")
}
