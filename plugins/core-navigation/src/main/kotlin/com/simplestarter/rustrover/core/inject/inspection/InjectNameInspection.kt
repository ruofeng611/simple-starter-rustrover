package com.simplestarter.rustrover.core.inject.inspection

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import com.simplestarter.rustrover.core.base.macro.MacroRegistry
import com.simplestarter.rustrover.core.i18n.SimpleStarterCoreBundle
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.resolve.InjectKind
import com.simplestarter.rustrover.core.inject.resolve.InjectNameCandidates
import com.simplestarter.rustrover.core.inject.resolve.InjectionResolver

/**
 * 标记 `#[inject(name = "…")]` 中静态索引解析不到的名字，给出可能由动态定义提供的弱警告并提供改名快速修复。
 */
class InjectNameInspection : LocalInspectionTool() {

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor =
        object : PsiElementVisitor() {
            override fun visitFile(file: PsiFile) {
                inspect(file, holder)
            }
        }

    private fun inspect(file: PsiFile, holder: ProblemsHolder) {
        val virtualFile = file.virtualFile ?: return
        if (virtualFile.extension != "rs") return
        if (DumbService.isDumb(file.project)) return
        val text = file.text
        if (!MacroRegistry.mentionsAnyAttribute(text, MacroRegistry.injectAttributes)) return

        val snapshot = file.project.service<InjectionIndexService>().snapshot()
        val sites = snapshot.recordOf(virtualFile)?.injection?.sites ?: return
        if (sites.none { it.requestedName != null && it.nameStart >= 0 }) return

        for (site in sites) {
            val requested = site.requestedName ?: continue
            if (site.nameStart < 0) continue
            val kind = InjectionResolver.kindOf(site)
            if (kind is InjectKind.AllOfTrait || kind == InjectKind.Unsupported) continue

            val candidates = InjectNameCandidates.forKind(
                kind,
                snapshot.registrations,
                snapshot.traitImpls,
                snapshot.excludedConcreteTypes,
            )
            if (candidates.any { it.name == requested }) continue

            val leaf = file.findElementAt(site.nameStart) ?: continue
            val leafStart = leaf.textRange.startOffset
            val rangeStart = site.nameStart - leafStart
            val rangeEnd = site.nameEnd - leafStart
            if (rangeStart < 0 || rangeEnd < rangeStart || rangeEnd > leaf.textLength) continue
            val highlightEnd = if (rangeEnd <= rangeStart) {
                (rangeStart + 1).coerceAtMost(leaf.textLength)
            } else {
                rangeEnd
            }
            if (highlightEnd <= rangeStart) continue

            holder.registerProblem(
                leaf,
                SimpleStarterCoreBundle.text("injection.inspection.unknown", requested),
                ProblemHighlightType.WEAK_WARNING,
                TextRange(rangeStart, highlightEnd),
                *candidates.map { RenameInjectNameFix(it.name, rangeStart, rangeEnd) }.toTypedArray(),
            )
        }
    }

    @Suppress("DialogTitleCapitalization")
    private class RenameInjectNameFix(
        private val name: String,
        private val replacementStart: Int,
        private val replacementEnd: Int,
    ) : LocalQuickFix {
        override fun getFamilyName(): String = SimpleStarterCoreBundle.text("injection.rename.family")

        override fun getName(): String = SimpleStarterCoreBundle.text("injection.rename.name", name)

        override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
            val element = descriptor.psiElement ?: return
            val document = PsiDocumentManager.getInstance(project).getDocument(element.containingFile) ?: return
            val base = element.textRange.startOffset
            WriteCommandAction.runWriteCommandAction(
                project,
                SimpleStarterCoreBundle.text("injection.rename.command"),
                null,
                {
                    document.replaceString(base + replacementStart, base + replacementEnd, name)
                    PsiDocumentManager.getInstance(project).commitDocument(document)
                },
                element.containingFile,
            )
        }
    }
}
