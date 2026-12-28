package com.simplestarter.rustrover.core.base.registry

import com.simplestarter.rustrover.core.base.api.RegistryFeature
import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.base.model.ConfigStructBinding
import com.simplestarter.rustrover.core.base.model.InjectionSite
import com.simplestarter.rustrover.core.base.model.RustStruct
import java.util.IdentityHashMap

/** 一条注入站点及其所在的 Rust 源文件路径。 */
data class SiteLocation(val filePath: String, val site: InjectionSite)

/**
 * 按文件维护的项目注册表。
 *
 * 每个 [FileRecord] 只保存单个文件的原始解析结果，快照中的配置结构体、注册项、
 * trait 实现、注入站点与扩展快照均由这些记录统一汇总得到。增删文件记录后，
 * 下一次读取快照时按当前记录集合重建。
 */
class ProjectRegistry(
    records: Collection<FileRecord> = emptyList(),
    features: List<RegistryFeature> = emptyList(),
) {

    private val recordsByPath: LinkedHashMap<String, FileRecord> = LinkedHashMap<String, FileRecord>().apply {
        for (record in records) put(record.path, record)
    }

    private var featureList: List<RegistryFeature> = features
    private var structureVersion: Long = 0L
    private var cachedSnapshot: Snapshot? = null
    private var lastBuiltSnapshot: Snapshot? = null

    @Synchronized
    fun put(record: FileRecord): Boolean {
        val previous = recordsByPath[record.path]
        if (previous == record) return false
        if (previous == null || previous.structure != record.structure) {
            structureVersion++
            lastBuiltSnapshot = null
        }
        recordsByPath[record.path] = record
        cachedSnapshot = null
        return true
    }

    @Synchronized
    fun remove(path: String): Boolean {
        if (recordsByPath.remove(path) == null) return false
        structureVersion++
        lastBuiltSnapshot = null
        cachedSnapshot = null
        return true
    }

    @Synchronized
    fun updateFeatures(features: List<RegistryFeature>): Boolean {
        if (featureList == features) return false
        featureList = features
        structureVersion++
        lastBuiltSnapshot = null
        cachedSnapshot = null
        return true
    }

    @Synchronized
    fun removeFeature(featureId: String): Boolean {
        var changed = false
        val remainingFeatures = featureList.filterNot { it.id == featureId }
        if (remainingFeatures.size != featureList.size) {
            featureList = remainingFeatures
            changed = true
        }
        for ((path, record) in recordsByPath) {
            if (featureId in record.features) {
                recordsByPath[path] = record.withoutFeature(featureId)
                changed = true
            }
        }
        if (!changed) return false
        structureVersion++
        lastBuiltSnapshot = null
        cachedSnapshot = null
        return true
    }

    @Synchronized
    fun snapshot(): Snapshot {
        cachedSnapshot?.let { return it }
        val currentStructureVersion = structureVersion
        return buildSnapshot(LinkedHashMap(recordsByPath), lastBuiltSnapshot, currentStructureVersion).also {
            cachedSnapshot = it
            lastBuiltSnapshot = it
        }
    }

    class Snapshot internal constructor(
        val files: Map<String, FileRecord>,
        val configs: List<RustStruct>,
        val structsByName: Map<String, RustStruct>,
        private val structPaths: IdentityHashMap<RustStruct, String>,
        val registrations: List<ComponentRegistration>,
        val traitImpls: Map<String, Set<String>>,
        val excludedConcreteTypes: Set<String>,
        private val registrationPaths: IdentityHashMap<ComponentRegistration, String>,
        val sites: List<SiteLocation>,
        val featureSnapshots: Map<String, Any>,
        /** 结构修订号；仅当文件结构、变更的扩展或注册项集合变化时递增。 */
        val structureVersion: Long,
    ) {
        fun configPathOf(struct: RustStruct): String? = structPaths[struct]

        fun injectionPathOf(registration: ComponentRegistration): String? = registrationPaths[registration]

        @Suppress("UNCHECKED_CAST")
        fun <T : Any> feature(id: String): T? = featureSnapshots[id] as? T
    }

    private fun buildSnapshot(
        files: Map<String, FileRecord>,
        previous: Snapshot?,
        currentStructureVersion: Long,
    ): Snapshot {
        val configs = ArrayList<RustStruct>()
        val structsByName = LinkedHashMap<String, RustStruct>()
        val structPaths = IdentityHashMap<RustStruct, String>()
        val bindings = LinkedHashSet<ConfigStructBinding>()
        val registrations = ArrayList<ComponentRegistration>()
        val registrationPaths = IdentityHashMap<ComponentRegistration, String>()
        val traitImpls = LinkedHashMap<String, MutableSet<String>>()
        val excludedConcreteTypes = LinkedHashSet<String>()
        val sites = ArrayList<SiteLocation>()

        for ((path, record) in files) {
            for (struct in record.structs) {
                structsByName.putIfAbsent(struct.name, struct)
                structPaths[struct] = path
                if (struct.configurationPrefix != null) configs += struct
            }
            bindings += record.bindings

            val injection = record.injection
            for (registration in injection.registrations) {
                registrations += registration
                registrationPaths[registration] = path
            }
            for (impl in injection.traitImpls) {
                traitImpls.getOrPut(impl.typeName) { LinkedHashSet() } += impl.traitName
            }
            for (site in injection.sites) {
                sites += SiteLocation(path, site)
            }
        }

        val reusableFeatures = previous?.takeIf { it.structureVersion == currentStructureVersion }
        val featureSnapshots = LinkedHashMap<String, Any>()
        for (feature in featureList) {
            val reused = if (feature.snapshotDependsOnOffsets) {
                null
            } else {
                reusableFeatures?.featureSnapshots?.get(feature.id)
            }
            val featureSnapshot = if (reused != null) {
                reused
            } else {
                val fragments = LinkedHashMap<String, Any>()
                for ((path, record) in files) {
                    record.features[feature.id]?.let { fragments[path] = it }
                }
                feature.buildSnapshot(fragments)
            }
            if (featureSnapshot != null) featureSnapshots[feature.id] = featureSnapshot
            val rules = feature.injectionRules(featureSnapshot)
            for (impl in rules.traitImpls) {
                traitImpls.getOrPut(impl.typeName) { LinkedHashSet() } += impl.traitName
            }
            excludedConcreteTypes += rules.excludedConcreteTypes
        }

        applyBindings(bindings, configs, structsByName, structPaths)
        return Snapshot(
            files = files,
            configs = configs,
            structsByName = structsByName,
            structPaths = structPaths,
            registrations = registrations,
            traitImpls = traitImpls.mapValuesTo(LinkedHashMap()) { (_, values) -> values.toSet() },
            excludedConcreteTypes = excludedConcreteTypes.toSet(),
            registrationPaths = registrationPaths,
            sites = sites,
            featureSnapshots = featureSnapshots,
            structureVersion = currentStructureVersion,
        )
    }

    private fun applyBindings(
        bindings: Collection<ConfigStructBinding>,
        configs: MutableList<RustStruct>,
        structsByName: Map<String, RustStruct>,
        structPaths: IdentityHashMap<RustStruct, String>,
    ) {
        for (binding in bindings) {
            val base = structsByName[binding.structName] ?: continue
            if (base.configurationPrefix != null) continue
            if (configs.any { it.name == base.name && it.configurationPrefix == binding.prefix }) continue
            val path = structPaths[base] ?: continue
            val specialized = base.copy(configurationPrefix = binding.prefix)
            structPaths[specialized] = path
            configs += specialized
        }
    }
}
