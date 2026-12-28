package com.simplestarter.rustrover.core.base.registry

import com.simplestarter.rustrover.core.base.api.RegistryFeature
import com.simplestarter.rustrover.core.base.macro.MacroRegistry
import com.simplestarter.rustrover.core.base.model.ConfigStructBinding
import com.simplestarter.rustrover.core.base.model.ConditionSpec
import com.simplestarter.rustrover.core.base.model.InjectionSource
import com.simplestarter.rustrover.core.base.model.RegistrationKind
import com.simplestarter.rustrover.core.base.model.RustStruct
import com.simplestarter.rustrover.core.base.model.RustTypeShape
import com.simplestarter.rustrover.core.base.model.TraitImpl
import com.simplestarter.rustrover.core.base.parse.RustConfigBindings
import com.simplestarter.rustrover.core.base.parse.RustConfigStructs
import com.simplestarter.rustrover.core.base.parse.RustInjectionModel
import com.simplestarter.rustrover.core.base.parse.normalizeLineSeparators

internal data class StructStructure(
    val name: String,
    val fields: List<FieldStructure>,
    val configurationPrefix: String?,
)

internal data class FieldStructure(
    val name: String,
    val type: String,
    val shape: RustTypeShape,
)

internal data class RegistrationStructure(
    val typeName: String,
    val name: String,
    val primary: Boolean,
    val kind: RegistrationKind,
    val declarationName: String,
    val condition: ConditionSpec,
)

internal data class SiteStructure(
    val ownerName: String,
    val fieldName: String,
    val type: String,
    val requestedName: String?,
    val hasNameRange: Boolean,
)

internal data class FileStructure(
    val structs: List<StructStructure>,
    val bindings: List<ConfigStructBinding>,
    val registrations: List<RegistrationStructure>,
    val traitImpls: List<TraitImpl>,
    val sites: List<SiteStructure>,
    val featureStructures: Map<String, Any?>,
) {
    fun withoutFeature(featureId: String): FileStructure {
        if (featureId !in featureStructures) return this
        return copy(featureStructures = featureStructures - featureId)
    }
}

private fun buildFileStructure(
    structs: List<RustStruct>,
    bindings: List<ConfigStructBinding>,
    injection: InjectionSource,
    featureStructures: Map<String, Any?>,
): FileStructure = FileStructure(
    structs = structs.map { struct ->
        StructStructure(
            name = struct.name,
            fields = struct.fields.map { field ->
                FieldStructure(field.name, field.type, field.shape)
            },
            configurationPrefix = struct.configurationPrefix,
        )
    },
    bindings = bindings.toList(),
    registrations = injection.registrations.map { registration ->
        RegistrationStructure(
            typeName = registration.typeName,
            name = registration.name,
            primary = registration.primary,
            kind = registration.kind,
            declarationName = registration.declarationName,
            condition = registration.condition,
        )
    },
    traitImpls = injection.traitImpls.toList(),
    sites = injection.sites.map { site ->
        SiteStructure(
            ownerName = site.ownerName,
            fieldName = site.fieldName,
            type = site.type,
            requestedName = site.requestedName,
            hasNameRange = site.nameStart >= 0,
        )
    },
    featureStructures = featureStructures,
)

/**
 * 单个 Rust 源码文件在项目注册表中的解析记录。
 *
 * 配置结构体、配置前缀绑定与注入模型都从同一份源码文本解析，扩展插件通过
 * [features] 附带各自类型的解析结果，供 [ProjectRegistry] 汇总为统一快照。
 */
class FileRecord private constructor(
    val path: String,
    val structs: List<RustStruct>,
    val bindings: List<ConfigStructBinding>,
    val injection: InjectionSource,
    val features: Map<String, Any>,
    internal val structure: FileStructure,
) {

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FileRecord) return false
        return path == other.path &&
            structs == other.structs &&
            bindings == other.bindings &&
            injection == other.injection &&
            features == other.features
    }

    override fun hashCode(): Int {
        var result = path.hashCode()
        result = 31 * result + structs.hashCode()
        result = 31 * result + bindings.hashCode()
        result = 31 * result + injection.hashCode()
        result = 31 * result + features.hashCode()
        return result
    }

    internal fun withoutFeature(featureId: String): FileRecord {
        if (featureId !in features) return this
        return FileRecord(
            path = path,
            structs = structs,
            bindings = bindings,
            injection = injection,
            features = features - featureId,
            structure = structure.withoutFeature(featureId),
        )
    }

    companion object {
        fun parse(
            path: String,
            rawText: String,
            features: List<RegistryFeature> = emptyList(),
        ): FileRecord {
            val text = normalizeLineSeparators(rawText)
            val injection = if (MacroRegistry.sourceMayContainInjectionData(text)) {
                RustInjectionModel.parse(text)
            } else {
                InjectionSource(emptyList(), emptyList(), emptyList())
            }
            val structs = if (text.contains("struct")) {
                RustConfigStructs.parse(text)
            } else {
                emptyList()
            }
            val featureData = if (features.isEmpty()) {
                emptyMap()
            } else {
                val parsed = LinkedHashMap<String, Any>()
                for (feature in features) {
                    if (!feature.mayHaveData(text)) continue
                    val data = feature.parse(text) ?: continue
                    parsed[feature.id] = data
                }
                parsed
            }
            val featureStructures = if (features.isEmpty()) {
                emptyMap()
            } else {
                val result = LinkedHashMap<String, Any?>()
                for (feature in features) {
                    val data = featureData[feature.id] ?: continue
                    result[feature.id] = feature.structuralKey(data)
                }
                result
            }
            val bindings = RustConfigBindings.parse(text)
            return FileRecord(
                path = path,
                structs = structs,
                bindings = bindings,
                injection = injection,
                features = featureData,
                structure = buildFileStructure(structs, bindings, injection, featureStructures),
            )
        }
    }
}
