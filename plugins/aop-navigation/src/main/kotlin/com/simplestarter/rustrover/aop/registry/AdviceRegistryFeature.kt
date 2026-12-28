package com.simplestarter.rustrover.aop.registry

import com.simplestarter.rustrover.aop.AspectMacros
import com.simplestarter.rustrover.aop.model.AdviceImplSummary
import com.simplestarter.rustrover.aop.model.AdviceRegistryFragment
import com.simplestarter.rustrover.aop.model.AdviceSnapshot
import com.simplestarter.rustrover.aop.parse.RustAdviceParser
import com.simplestarter.rustrover.core.base.api.InjectionRules
import com.simplestarter.rustrover.core.base.api.RegistryFeature
import com.simplestarter.rustrover.core.base.model.TraitImpl

private data class AdviceImplStructure(
    val typeName: String,
    val traitName: String,
    val methodNames: Set<String>,
)

private data class AdviceRegistryStructure(
    val aspectTypes: Set<String>,
    val traitImpls: List<TraitImpl>,
    val adviceImpls: List<AdviceImplStructure>,
)

/** 把 AOP 解析结果接入 core 统一注册表的扩展。 */
class AdviceRegistryFeature : RegistryFeature {

    override val id: String = ID

    override fun mayHaveData(text: String): Boolean = AspectMacros.sourceMayContainAdviceData(text)

    override fun parse(text: String): Any? {
        val source = RustAdviceParser.parse(text)
        if (source.aspectTypes.isEmpty() &&
            source.traitImpls.isEmpty() &&
            source.adviceImpls.isEmpty()
        ) {
            return null
        }
        return AdviceRegistryFragment(
            aspectTypes = source.aspectTypes,
            traitImpls = source.traitImpls,
            adviceImpls = source.adviceImpls,
        )
    }

    override fun buildSnapshot(fragments: Map<String, Any>): Any? {
        if (fragments.isEmpty()) return null
        val aspectTypes = LinkedHashSet<String>()
        val traitImpls = ArrayList<TraitImpl>()
        val adviceTraitImpls = LinkedHashMap<String, MutableSet<String>>()
        val adviceImpls = ArrayList<AdviceImplSummary>()
        for ((path, raw) in fragments) {
            val fragment = raw as? AdviceRegistryFragment ?: continue
            aspectTypes += fragment.aspectTypes
            traitImpls += fragment.traitImpls
            fragment.adviceImpls.forEachIndexed { index, impl ->
                adviceTraitImpls.getOrPut(impl.typeName) { LinkedHashSet() } += impl.traitName
                adviceImpls += AdviceImplSummary(
                    filePath = path,
                    typeName = impl.typeName,
                    traitName = impl.traitName,
                    methodNames = impl.methodOffsets.keys,
                    index = index,
                )
            }
        }
        return AdviceSnapshot(
            aspectTypes = aspectTypes.toSet(),
            traitImpls = traitImpls.distinct(),
            adviceTraitImpls = adviceTraitImpls.mapValuesTo(LinkedHashMap()) { (_, values) -> values.toSet() },
            adviceImpls = adviceImpls,
        )
    }

    override fun injectionRules(snapshot: Any?): InjectionRules {
        val advice = snapshot as? AdviceSnapshot ?: return InjectionRules.NONE
        return InjectionRules(
            traitImpls = advice.traitImpls,
            excludedConcreteTypes = advice.aspectTypes,
        )
    }

    override fun structuralKey(fragment: Any): Any? {
        val data = fragment as? AdviceRegistryFragment ?: return fragment
        return AdviceRegistryStructure(
            aspectTypes = data.aspectTypes,
            traitImpls = data.traitImpls,
            adviceImpls = data.adviceImpls.map { impl ->
                AdviceImplStructure(
                    typeName = impl.typeName,
                    traitName = impl.traitName,
                    methodNames = impl.methodOffsets.keys,
                )
            },
        )
    }

    override val snapshotDependsOnOffsets: Boolean get() = false

    companion object {
        const val ID = "advice"
    }
}
