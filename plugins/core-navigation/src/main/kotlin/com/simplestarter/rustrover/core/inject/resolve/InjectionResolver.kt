package com.simplestarter.rustrover.core.inject.resolve

import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.base.model.ConditionSpec
import com.simplestarter.rustrover.core.base.model.InjectionSite
import com.simplestarter.rustrover.core.base.parse.shortTypeName

sealed interface InjectKind {
    data class AllOfTrait(val traitName: String) : InjectKind

    data class Trait(val traitName: String, val requestedName: String?) : InjectKind

    data class Concrete(val typeName: String, val requestedName: String?) : InjectKind

    data object Unsupported : InjectKind
}

/**
 * 按 simple-starter 容器 `get_component*` 的解析顺序计算注入目标。
 *
 * 先剔除可静态判定的条件退位项，再按注入形态解析：
 * - `Vec<Arc<dyn T>>`：全部 trait 实现
 * - `Arc<dyn T>`：按名匹配 trait 实现，或返回全部（唯一时即框架命中的那条）
 * - `Arc<T>`：primary → 与类型同名的注册 → 同类型唯一/全部；
 *   条件未知的同类型注册存在时改为返回全部候选
 */
object InjectionResolver {

    fun kindOf(site: InjectionSite): InjectKind = parseKind(site.type, site.requestedName)

    fun resolve(
        kind: InjectKind,
        registrations: List<ComponentRegistration>,
        traitImpls: Map<String, Set<String>>,
        excludedConcreteTypes: Set<String> = emptySet(),
    ): List<ComponentRegistration> =
        resolveAmong(kind, availableRegistrations(registrations, traitImpls), traitImpls, excludedConcreteTypes)

    /**
     * 按注册期条件剔除可静态判定的退位项。
     *
     * 仅处理 `on_missing_type` / `on_missing_trait`：与框架一致，以注册全量快照判断
     * "是否有其他实例"；其余条件无法静态判定，保留为候选。
     */
    fun availableRegistrations(
        registrations: List<ComponentRegistration>,
        traitImpls: Map<String, Set<String>>,
    ): List<ComponentRegistration> {
        if (registrations.none { it.condition != ConditionSpec.Unconditional }) return registrations
        return registrations.filter { !backsOff(it, registrations, traitImpls) }
    }

    internal fun resolveAmong(
        kind: InjectKind,
        available: List<ComponentRegistration>,
        traitImpls: Map<String, Set<String>>,
        excludedConcreteTypes: Set<String> = emptySet(),
    ): List<ComponentRegistration> = when (kind) {
        InjectKind.Unsupported -> emptyList()

        is InjectKind.AllOfTrait ->
            available.filter { implementsTrait(it, kind.traitName, traitImpls) }

        is InjectKind.Trait -> {
            val candidates = available.filter { implementsTrait(it, kind.traitName, traitImpls) }
            if (kind.requestedName == null) {
                candidates
            } else {
                candidates.filter { it.name == kind.requestedName }
            }
        }

        is InjectKind.Concrete -> {
            // 被扩展排除的具体类型在运行期无法按类型解析
            val ofType = available.filter { it.typeName == kind.typeName && it.typeName !in excludedConcreteTypes }
            when {
                kind.requestedName != null -> ofType.filter { it.name == kind.requestedName }

                ofType.any { it.condition == ConditionSpec.Unknown } -> ofType.sortedWith(CANDIDATE_ORDER)

                else -> {
                    val primary = ofType.filter { it.primary }
                    primary.ifEmpty {
                        ofType.filter { it.name == it.typeName }.ifEmpty { ofType }
                    }
                }
            }
        }
    }

    private fun backsOff(
        registration: ComponentRegistration,
        registrations: List<ComponentRegistration>,
        traitImpls: Map<String, Set<String>>,
    ): Boolean = when (val condition = registration.condition) {
        ConditionSpec.Unconditional, ConditionSpec.Unknown -> false

        is ConditionSpec.MissingType -> registrations.any {
            it !== registration && it.name != registration.name && it.typeName == condition.typeName &&
                it.condition != ConditionSpec.Unknown
        }

        is ConditionSpec.MissingTrait -> registrations.any {
            it !== registration && it.name != registration.name &&
                traitImpls[it.typeName]?.contains(condition.traitName) == true &&
                it.condition != ConditionSpec.Unknown
        }
    }

    private val CANDIDATE_ORDER =
        compareByDescending<ComponentRegistration> { it.primary }
            .thenByDescending { it.name == it.typeName }

    private fun implementsTrait(
        registration: ComponentRegistration,
        traitName: String,
        traitImpls: Map<String, Set<String>>,
    ): Boolean = traitImpls[registration.typeName]?.contains(traitName) == true

    private fun parseKind(typeText: String, requestedName: String?): InjectKind {
        val type = typeText.trim()
        val vec = typeArgument(type, "Vec")
        if (vec != null) {
            val arc = typeArgument(vec, "Arc") ?: return InjectKind.Unsupported
            val traitName = traitObjectName(arc) ?: return InjectKind.Unsupported
            return InjectKind.AllOfTrait(traitName)
        }
        val arc = typeArgument(type, "Arc") ?: return InjectKind.Unsupported
        traitObjectName(arc)?.let { return InjectKind.Trait(it, requestedName) }
        val typeName = shortTypeName(arc)
        if (typeName.isEmpty()) return InjectKind.Unsupported
        return InjectKind.Concrete(typeName, requestedName)
    }

    private fun typeArgument(type: String, name: String): String? {
        val value = type.trim()
        val open = value.indexOf('<')
        if (open < 0 || !value.endsWith(">")) return null
        val head = value.substring(0, open).substringAfterLast("::").trim()
        if (head != name) return null
        return value.substring(open + 1, value.length - 1).trim()
    }

    private fun traitObjectName(raw: String): String? {
        val type = raw.trim()
        if (!type.startsWith("dyn") || type.length == 3) return null
        val boundary = type[3]
        if (!boundary.isWhitespace() && boundary != '(') return null
        var rest = type.substring(3).trim()
        if (rest.startsWith("(")) {
            val close = rest.lastIndexOf(')')
            rest = (if (close > 0) rest.substring(1, close) else rest.substring(1)).trim()
        }
        rest = rest.substringBefore('+').trim()
        return shortTypeName(rest).ifEmpty { null }
    }
}
