package com.simplestarter.rustrover.core.inject.resolve

import com.simplestarter.rustrover.core.inject.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.model.ConditionSpec
import com.simplestarter.rustrover.core.inject.model.InjectionSite
import com.simplestarter.rustrover.core.inject.model.shortTypeName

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
        aspectTypes: Set<String> = emptySet(),
    ): List<ComponentRegistration> =
        resolveAmong(kind, availableRegistrations(registrations, traitImpls), traitImpls, aspectTypes)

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
        aspectTypes: Set<String> = emptySet(),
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
            // `#[aspect]` 代理后的处理器以代理类型登记，具体类型注入在运行期解析不到
            val ofType = available.filter { it.typeName == kind.typeName && it.typeName !in aspectTypes }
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
            it !== registration && it.name != registration.name && it.typeName == condition.typeName
        }

        is ConditionSpec.MissingTrait -> registrations.any {
            it !== registration && it.name != registration.name &&
                traitImpls[it.typeName]?.contains(condition.traitName) == true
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
        val compact = typeText.filterNot { it.isWhitespace() }
        val vec = typeArgument(compact, "Vec")
        if (vec != null) {
            val arc = typeArgument(vec, "Arc") ?: return InjectKind.Unsupported
            val traitName = traitObjectName(arc) ?: return InjectKind.Unsupported
            return InjectKind.AllOfTrait(traitName)
        }
        val arc = typeArgument(compact, "Arc") ?: return InjectKind.Unsupported
        traitObjectName(arc)?.let { return InjectKind.Trait(it, requestedName) }
        val typeName = shortTypeName(arc)
        if (typeName.isEmpty()) return InjectKind.Unsupported
        return InjectKind.Concrete(typeName, requestedName)
    }

    private fun typeArgument(type: String, name: String): String? {
        val open = type.indexOf('<')
        if (open < 0 || !type.endsWith(">")) return null
        val head = type.substring(0, open).substringAfterLast("::").trim()
        if (head != name) return null
        return type.substring(open + 1, type.length - 1)
    }

    private fun traitObjectName(type: String): String? {
        if (!type.startsWith("dyn")) return null
        val rest = type.removePrefix("dyn").substringBefore('+')
        return shortTypeName(rest).ifEmpty { null }
    }
}
