package com.simplestarter.rustrover.core.config.completion

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbService
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext
import com.simplestarter.rustrover.core.config.index.ApplicationTomlIndex
import com.simplestarter.rustrover.core.config.index.ConfigStructIndexService
import com.simplestarter.rustrover.core.config.rust.RustField

/**
 * `application*.toml` 中按当前表头补全配置结构体的字段名，选中后插入 `字段 = `。
 *
 * 只补字段键名：serde 重命名、动态 map 键与值补全不在范围内。
 */
class ConfigKeyCompletionContributor : CompletionContributor() {

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement(),
            object : CompletionProvider<CompletionParameters>() {
                override fun addCompletions(
                    parameters: CompletionParameters,
                    context: ProcessingContext,
                    result: CompletionResultSet,
                ) {
                    val file = parameters.originalFile.virtualFile ?: return
                    if (!ApplicationTomlIndex.isApplicationToml(file.name)) return
                    val project = parameters.position.project
                    if (DumbService.isDumb(project)) return
                    val document = parameters.editor.document
                    val current = TomlCompletionContexts.find(document.charsSequence.toString(), parameters.offset) ?: return

                    val snapshot = project.service<ConfigStructIndexService>().snapshot()
                    val fields = ConfigCompletionFields.fieldsFor(
                        current.tablePath,
                        snapshot.configs,
                        snapshot.structsByName,
                    )
                    if (fields.isEmpty()) return

                    val lookupResult = result.withPrefixMatcher(current.typedPrefix)
                    for (field in fields) {
                        if (field.name in current.existingKeys) continue
                        lookupResult.addElement(lookupElement(field))
                    }
                }
            },
        )
    }

    private fun lookupElement(field: RustField): LookupElementBuilder =
        LookupElementBuilder.create(field.name)
            .withTypeText(field.type, true)
            .withInsertHandler { context, _ ->
                // tailOffset 是跟踪偏移，插入后会自行前移，必须先取值
                val tail = context.tailOffset
                context.document.insertString(tail, " = ")
                context.tailOffset = tail + 3
                context.editor.caretModel.moveToOffset(tail + 3)
            }
}
