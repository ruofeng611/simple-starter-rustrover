package com.simplestarter.rustrover.core.inject.navigation

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.ui.awt.RelativePoint
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.model.ComponentRegistration
import com.simplestarter.rustrover.core.inject.model.ConditionSpec
import com.simplestarter.rustrover.core.inject.model.InjectionSite
import com.simplestarter.rustrover.core.inject.model.RegistrationKind
import com.simplestarter.rustrover.core.inject.model.RustInjectionModel
import com.simplestarter.rustrover.core.inject.resolve.InjectKind
import com.simplestarter.rustrover.core.inject.resolve.InjectionResolver
import com.simplestarter.rustrover.core.navigation.NavigationTarget
import java.awt.event.MouseEvent

/**
 * 注入的双向 gutter 图标。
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
        val hasInjectUsage = text.contains("#[inject")
        val hasRegistration = REGISTRATION_ATTRIBUTES.any { text.contains(it) }
        if (!hasInjectUsage && !hasRegistration) return
        val source = RustInjectionModel.parse(text)
        if (source.sites.isEmpty() && source.registrations.isEmpty()) return

        val snapshot = project.service<InjectionIndexService>().snapshot()
        if (snapshot.registrations.isEmpty()) return
        val anchors = anchorsByOffset(elements)

        for (site in source.sites) {
            val kind = InjectionResolver.kindOf(site)
            if (kind == InjectKind.Unsupported) continue
            val registrations = InjectionResolver.resolve(kind, snapshot.registrations, snapshot.traitImpls)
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
            "Injected from ${describe(registrations[0])}"
        } else {
            "Injected from ${registrations.size} components: " +
                registrations.take(4).joinToString(", ") { it.name } +
                if (registrations.size > 4) ", …" else ""
        }
        val range = TextRange(site.nameOffset, site.nameOffset + site.fieldName.length)
        return LineMarkerInfo(
            anchor,
            range,
            ICON,
            { _: PsiElement -> tooltip },
            { event: MouseEvent, _: PsiElement -> navigate(targets, "Injected From", event) },
            GutterIconRenderer.Alignment.LEFT,
            { "Injected component" },
        )
    }

    private fun reverseMarker(
        anchor: PsiElement,
        registration: ComponentRegistration,
        occurrences: List<InjectionIndexService.SiteOccurrence>,
        targets: List<NavigationTarget>,
    ): LineMarkerInfo<PsiElement> {
        val prefix = if (registration.condition == ConditionSpec.Unknown) {
            "May be injected into"
        } else {
            "Injected into"
        }
        val tooltip = if (occurrences.size == 1) {
            "$prefix ${describeSite(occurrences[0].site)}"
        } else {
            "$prefix ${occurrences.size} places: " +
                occurrences.take(4).joinToString(", ") { describeSite(it.site) } +
                if (occurrences.size > 4) ", …" else ""
        }
        val range = TextRange(
            registration.declarationOffset,
            registration.declarationOffset + registration.typeName.length,
        )
        return LineMarkerInfo(
            anchor,
            range,
            REVERSE_ICON,
            { _: PsiElement -> tooltip },
            { event: MouseEvent, _: PsiElement -> navigate(targets, "Injected Into", event) },
            GutterIconRenderer.Alignment.LEFT,
            { "Injected into" },
        )
    }

    private fun navigate(targets: List<NavigationTarget>, title: String, event: MouseEvent?) {
        if (targets.isEmpty()) return
        if (targets.size == 1) {
            targets[0].navigate(true)
            return
        }
        val entries = targets.map { PopupEntry(it.toString(), it) }
        val popup = JBPopupFactory.getInstance()
            .createPopupChooserBuilder(entries)
            .setTitle(title)
            .setItemChosenCallback { it.target.navigate(true) }
            .createPopup()
        if (event != null) {
            popup.show(RelativePoint(event))
        } else {
            popup.showInFocusCenter()
        }
    }

    private fun anchorsByOffset(elements: List<PsiElement>): Map<Int, PsiElement> {
        val anchors = HashMap<Int, PsiElement>()
        for (element in elements) {
            val offset = element.textRange.startOffset
            val existing = anchors[offset]
            if (existing == null || (existing.firstChild != null && element.firstChild == null)) {
                anchors[offset] = element
            }
        }
        return anchors
    }

    private fun describe(registration: ComponentRegistration): String = when (registration.kind) {
        RegistrationKind.COMPONENT -> "component ${registration.name}"
        RegistrationKind.PROVIDER -> "provider ${registration.name}"
        RegistrationKind.CONFIGURATION -> "configuration ${registration.name}"
    }

    private fun describeSite(site: InjectionSite): String = "${site.ownerName}.${site.fieldName}"

    private data class PopupEntry(val label: String, val target: NavigationTarget) {
        override fun toString(): String = label
    }

    private companion object {
        private val ICON = IconLoader.getIcon("/icons/simpleStarterInject.svg", InjectLineMarkerProvider::class.java)
        private val REVERSE_ICON =
            IconLoader.getIcon("/icons/simpleStarterInjectReverse.svg", InjectLineMarkerProvider::class.java)
        private val REGISTRATION_ATTRIBUTES = listOf("#[component", "#[provider", "#[configuration")
    }
}
