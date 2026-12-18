package com.simplestarter.rustrover.core.inject.completion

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
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.model.RustInjectionModel
import com.simplestarter.rustrover.core.inject.model.mentionsAttribute
import com.simplestarter.rustrover.core.inject.resolve.InjectKind
import com.simplestarter.rustrover.core.inject.resolve.InjectNameCandidates
import com.simplestarter.rustrover.core.inject.resolve.InjectionResolver

/**
 * `#[inject("…")]` / `#[inject(name = "…")]` 字符串内补全可注入的组件名。
 *
 * 候选与容器按名解析一致：trait 注入只列实现该 trait 的组件，具体类型只列同类型组件。
 */
class InjectNameCompletionContributor : CompletionContributor() {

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
                    if (file.extension != "rs") return
                    val project = parameters.position.project
                    if (DumbService.isDumb(project)) return
                    val text = parameters.editor.document.text
                    if (!mentionsAttribute(text, "inject")) return

                    val offset = parameters.offset
                    val site = RustInjectionModel.parse(text).sites.firstOrNull {
                        it.nameStart >= 0 && offset in it.nameStart..it.nameEnd
                    } ?: return
                    val kind = InjectionResolver.kindOf(site)
                    if (kind is InjectKind.AllOfTrait || kind == InjectKind.Unsupported) return

                    val snapshot = project.service<InjectionIndexService>().snapshot()
                    val candidates = InjectNameCandidates.forKind(
                        kind,
                        snapshot.registrations,
                        snapshot.traitImpls,
                        snapshot.aspectTypes,
                    )
                    if (candidates.isEmpty()) return

                    val typed = text.substring(site.nameStart, minOf(offset, site.nameEnd))
                    val lookup = result.withPrefixMatcher(typed)
                    candidates.forEach { candidate ->
                        lookup.addElement(
                            LookupElementBuilder.create(candidate.name)
                                .withTypeText(candidate.kind.name.lowercase()),
                        )
                    }
                }
            },
        )
    }
}
