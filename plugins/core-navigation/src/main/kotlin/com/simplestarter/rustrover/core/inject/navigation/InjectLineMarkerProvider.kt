package com.simplestarter.rustrover.core.inject.navigation

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.simplestarter.rustrover.core.base.macro.MacroRegistry
import com.simplestarter.rustrover.core.base.model.ComponentRegistration
import com.simplestarter.rustrover.core.base.model.ConditionSpec
import com.simplestarter.rustrover.core.base.model.InjectionSite
import com.simplestarter.rustrover.core.base.model.RegistrationKind
import com.simplestarter.rustrover.core.base.navigation.NavigationTarget
import com.simplestarter.rustrover.core.base.navigation.anchorsByOffset
import com.simplestarter.rustrover.core.base.navigation.navigateToTargets
import com.simplestarter.rustrover.core.i18n.SimpleStarterCoreBundle
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.resolve.InjectKind
import com.simplestarter.rustrover.core.inject.resolve.InjectionResolver
import java.awt.event.MouseEvent

/**
 * 注入的 gutter 图标。
 *
 * - `#[inject]` 字段 / provider 参数：橙色插头，点击跳转到提供该组件的声明；
 * - `#[component]` / `#[provider]` / `#[configuration]` 声明：蓝色反向插头，点击列出注入该组件的站点。
 */
class InjectLineMarkerProvider : LineMarkerProvider {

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
        val hasInjectUsage = MacroRegistry.mentionsAnyAttribute(text, MacroRegistry.injectAttributes)
        val hasRegistration = MacroRegistry.mentionsAnyAttribute(text, MacroRegistry.registrationAttributes)
        if (!hasInjectUsage && !hasRegistration) return

        val snapshot = project.service<InjectionIndexService>().snapshot()
        if (snapshot.registrations.isEmpty()) return
        val source = snapshot.recordOf(virtualFile)?.injection ?: return
        if (source.sites.isEmpty() && source.registrations.isEmpty()) return
        val anchors = anchorsByOffset(elements)

        for (site in source.sites) {
            val kind = InjectionResolver.kindOf(site)
            if (kind == InjectKind.Unsupported) continue
            val registrations = InjectionResolver.resolve(
                kind,
                snapshot.registrations,
                snapshot.traitImpls,
                snapshot.excludedConcreteTypes,
            )
            if (registrations.isEmpty()) continue
            val anchor = anchors[site.nameOffset] ?: continue
            val targets = navigationTargets(project, registrations, snapshot)
            result += marker(anchor, site, registrations, targets)
        }

        for (registration in source.registrations) {
            val occurrences = snapshot.injectionSitesAt(
                virtualFile,
                registration.declarationOffset,
                registration.typeName,
            )
            if (occurrences.isEmpty()) continue
            val anchor = anchors[registration.declarationOffset] ?: continue
            val targets = injectionNavigationTargets(project, occurrences)
            if (targets.isEmpty()) continue
            result += reverseMarker(anchor, registration, occurrences, targets)
        }
    }

    private fun marker(
        anchor: PsiElement,
        site: InjectionSite,
        registrations: List<ComponentRegistration>,
        targets: List<NavigationTarget>,
    ): LineMarkerInfo<PsiElement> {
        val tooltip = if (registrations.size == 1) {
            SimpleStarterCoreBundle.text("injection.from.single", describe(registrations[0]))
        } else {
            SimpleStarterCoreBundle.text(
                "injection.from.multiple",
                registrations.size,
                registrations.take(4).joinToString(", ") { it.name },
                if (registrations.size > 4) ", …" else "",
            )
        }
        val range = TextRange(site.nameOffset, site.nameOffset + site.fieldName.length)
        return LineMarkerInfo(
            anchor,
            range,
            ICON,
            { _: PsiElement -> tooltip },
            {
                event: MouseEvent, _: PsiElement ->
                navigateToTargets(targets, SimpleStarterCoreBundle.text("injection.from.title"), event)
            },
            GutterIconRenderer.Alignment.LEFT,
            { SimpleStarterCoreBundle.text("injection.from.accessible") },
        )
    }

    private fun reverseMarker(
        anchor: PsiElement,
        registration: ComponentRegistration,
        occurrences: List<InjectionIndexService.SiteOccurrence>,
        targets: List<NavigationTarget>,
    ): LineMarkerInfo<PsiElement> {
        val conditional = registration.condition == ConditionSpec.Unknown
        val key = if (occurrences.size == 1) {
            if (conditional) "injection.into.maybe.single" else "injection.into.single"
        } else {
            if (conditional) "injection.into.maybe.multiple" else "injection.into.multiple"
        }
        val tooltip = if (occurrences.size == 1) {
            SimpleStarterCoreBundle.text(key, describeSite(occurrences[0].site))
        } else {
            SimpleStarterCoreBundle.text(
                key,
                occurrences.size,
                occurrences.take(4).joinToString(", ") { describeSite(it.site) },
                if (occurrences.size > 4) ", …" else "",
            )
        }
        val range = TextRange(
            registration.declarationOffset,
            registration.declarationOffset + registration.declarationName.length,
        )
        return LineMarkerInfo(
            anchor,
            range,
            REVERSE_ICON,
            { _: PsiElement -> tooltip },
            {
                event: MouseEvent, _: PsiElement ->
                navigateToTargets(targets, SimpleStarterCoreBundle.text("injection.into.title"), event)
            },
            GutterIconRenderer.Alignment.LEFT,
            { SimpleStarterCoreBundle.text("injection.into.accessible") },
        )
    }

    private fun describe(registration: ComponentRegistration): String = when (registration.kind) {
        RegistrationKind.COMPONENT ->
            SimpleStarterCoreBundle.text("component.kind.component", registration.name)

        RegistrationKind.PROVIDER ->
            SimpleStarterCoreBundle.text("component.kind.provider", registration.name)

        RegistrationKind.CONFIGURATION ->
            SimpleStarterCoreBundle.text("component.kind.configuration", registration.name)
    }

    private fun describeSite(site: InjectionSite): String = "${site.ownerName}.${site.fieldName}"

    private companion object {
        private val ICON = IconLoader.getIcon("/icons/simpleStarterInject.svg", InjectLineMarkerProvider::class.java)
        private val REVERSE_ICON =
            IconLoader.getIcon("/icons/simpleStarterInjectReverse.svg", InjectLineMarkerProvider::class.java)
    }
}
