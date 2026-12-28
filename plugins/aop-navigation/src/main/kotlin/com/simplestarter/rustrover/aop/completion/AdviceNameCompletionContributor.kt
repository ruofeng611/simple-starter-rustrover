package com.simplestarter.rustrover.aop.completion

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
import com.simplestarter.rustrover.aop.AspectMacros
import com.simplestarter.rustrover.aop.i18n.SimpleStarterAopBundle
import com.simplestarter.rustrover.aop.parse.AdviceLocalParseService
import com.simplestarter.rustrover.aop.registry.AdviceIndexService
import com.simplestarter.rustrover.aop.resolve.AdviceResolver
import com.simplestarter.rustrover.core.base.parse.isIdentifierPart

/**
 * `#[aspect(advice = [...])]` 与 `#[advise(...)]` 列表内补全 advice 组件类型。
 *
 * 强类型切面只列实现 `Around` 的注册类型，轻量切面只列实现 `SimpleAspect` 的注册类型。
 */
class AdviceNameCompletionContributor : CompletionContributor() {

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
                    if (!AspectMacros.mentionsAnyAttribute(text)) return

                    val offset = parameters.offset
                    val source = project.service<AdviceLocalParseService>().parse(file, text)
                    val list = source.adviceLists.firstOrNull {
                        offset in it.start..it.end
                    } ?: return
                    val snapshot = project.service<AdviceIndexService>().snapshot()
                    val candidates = AdviceResolver.candidates(
                        list.mode,
                        snapshot.registrations,
                        snapshot.traitImpls,
                        snapshot.adviceTraitImpls,
                    )
                    if (candidates.isEmpty()) return

                    val prefixStart = typedPrefixStart(text, list.start, offset)
                    val lookup = result.withPrefixMatcher(text.substring(prefixStart, offset))
                    candidates.forEach { candidate ->
                        lookup.addElement(
                            LookupElementBuilder.create(candidate.typeName)
                                .withTypeText(SimpleStarterAopBundle.text("advice.type")),
                        )
                    }
                }
            },
        )
    }

    private fun typedPrefixStart(text: String, min: Int, offset: Int): Int {
        var start = offset
        while (start > min && isIdentifierPart(text[start - 1])) start--
        return start
    }
}
