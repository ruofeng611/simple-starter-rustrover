package com.simplestarter.rustrover.aop.navigation

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.simplestarter.rustrover.aop.AspectMacros
import com.simplestarter.rustrover.aop.model.ProxiedMethod
import com.simplestarter.rustrover.aop.parse.AdviceLocalParseService
import com.simplestarter.rustrover.aop.registry.AdviceIndexService
import com.simplestarter.rustrover.aop.i18n.SimpleStarterAopBundle
import com.simplestarter.rustrover.core.base.navigation.NavigationTarget
import com.simplestarter.rustrover.core.base.navigation.anchorsByOffset
import com.simplestarter.rustrover.core.base.navigation.navigateToTargets
import java.awt.event.MouseEvent

/**
 * `#[aspect]` 被代理方法的 gutter 图标。
 *
 * 行首显示紫色箭头，点击跳到该方法生效的 advice 实现（`Around::around` 或 `SimpleAspect::before/after`）。
 */
class AdviceLineMarkerProvider : LineMarkerProvider {

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

    override fun collectSlowLineMarkers(
        elements: MutableList<out PsiElement>,
        result: MutableCollection<in LineMarkerInfo<*>>,
    ) {
        val file = elements.firstOrNull()?.containingFile ?: return
        val virtualFile = file.virtualFile ?: return
        if (virtualFile.extension != "rs") return
        val project = file.project
        if (DumbService.isDumb(project)) return

        val text = file.text
        if (!AspectMacros.mentionsAnyAttribute(text)) return
        val source = project.service<AdviceLocalParseService>().parse(virtualFile, text)
        if (source.proxiedMethods.isEmpty()) return

        val snapshot = project.service<AdviceIndexService>().snapshot()
        if (snapshot.registrations.isEmpty()) return
        val anchors = anchorsByOffset(elements)

        for (method in source.proxiedMethods) {
            val anchor = anchors[method.nameOffset] ?: continue
            val targets = adviceNavigationTargets(project, method, snapshot)
            if (targets.isEmpty()) continue
            result += adviceMarker(anchor, method, targets)
        }
    }

    private fun adviceMarker(
        anchor: PsiElement,
        method: ProxiedMethod,
        targets: List<NavigationTarget>,
    ): LineMarkerInfo<PsiElement> {
        val tooltip = if (targets.size == 1) {
            SimpleStarterAopBundle.text("advice.target.single", targets[0].name)
        } else {
            SimpleStarterAopBundle.text(
                "advice.target.multiple",
                targets.size,
                targets.take(4).joinToString(", ") { it.name },
                if (targets.size > 4) ", …" else "",
            )
        }
        val range = TextRange(method.nameOffset, method.nameOffset + method.methodName.length)
        return LineMarkerInfo(
            anchor,
            range,
            ADVICE_ICON,
            { _: PsiElement -> tooltip },
            {
                event: MouseEvent, _: PsiElement ->
                navigateToTargets(targets, SimpleStarterAopBundle.text("advice.target.title"), event)
            },
            GutterIconRenderer.Alignment.LEFT,
            { SimpleStarterAopBundle.text("advice.target.accessible") },
        )
    }

    private companion object {
        private val ADVICE_ICON =
            IconLoader.getIcon("/icons/simpleStarterAdvice.svg", AdviceLineMarkerProvider::class.java)
    }
}
