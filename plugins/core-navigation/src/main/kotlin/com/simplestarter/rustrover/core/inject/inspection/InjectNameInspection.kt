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
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService
import com.simplestarter.rustrover.core.inject.model.RustInjectionModel
import com.simplestarter.rustrover.core.inject.model.mentionsAttribute
import com.simplestarter.rustrover.core.inject.resolve.InjectKind
import com.simplestarter.rustrover.core.inject.resolve.InjectNameCandidates
import com.simplestarter.rustrover.core.inject.resolve.InjectionResolver

/**
 * 标记 `#[inject(name = "…")]` 中容器按名解析不到的名字，并提供改为可用名字的快速修复。
 */
class InjectNameInspection : LocalInspectionTool() {

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor =
        object : PsiElementVisitor() {
            override fun visitFile(file: PsiFile) {
                inspect(file, holder)
            }
        }

    private fun inspect(file: PsiFile, holder: ProblemsHolder) {
        if (file.virtualFile?.extension != "rs") return
        if (DumbService.isDumb(file.project)) return
        val text = file.text
        if (!mentionsAttribute(text, "inject")) return
        val sites = RustInjectionModel.parse(text).sites
        if (sites.none { it.requestedName != null && it.nameStart >= 0 }) return

        val snapshot = file.project.service<InjectionIndexService>().snapshot()
        for (site in sites) {
            val requested = site.requestedName ?: continue
            if (site.nameStart < 0) continue
            val kind = InjectionResolver.kindOf(site)
            if (kind is InjectKind.AllOfTrait || kind == InjectKind.Unsupported) continue

            val candidates = InjectNameCandidates.forKind(
                kind,
                snapshot.registrations,
                snapshot.traitImpls,
                snapshot.aspectTypes,
            )
            if (candidates.any { it.name == requested }) continue

            val leaf = file.findElementAt(site.nameStart) ?: continue
            val leafStart = leaf.textRange.startOffset
            val rangeStart = site.nameStart - leafStart
            var rangeEnd = site.nameEnd - leafStart
            if (rangeEnd <= rangeStart) rangeEnd = rangeStart + 1
            if (rangeStart < 0 || rangeEnd > leaf.textLength) continue

            holder.registerProblem(
                leaf,
                "未找到名为 \"$requested\" 的注入组件",
                ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
                TextRange(rangeStart, rangeEnd),
                *candidates.map { RenameInjectNameFix(it.name) }.toTypedArray(),
            )
        }
    }

    @Suppress("DialogTitleCapitalization")
    private class RenameInjectNameFix(private val name: String) : LocalQuickFix {
        override fun getFamilyName(): String = "改为可用的组件名"

        override fun getName(): String = "改为 \"$name\""

        override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
            val element = descriptor.psiElement ?: return
            val range = descriptor.textRangeInElement ?: return
            val document = PsiDocumentManager.getInstance(project).getDocument(element.containingFile) ?: return
            val start = element.textRange.startOffset + range.startOffset
            val end = element.textRange.startOffset + range.endOffset
            WriteCommandAction.runWriteCommandAction(project, "Rename Injected Component", null, {
                document.replaceString(start, end, name)
                PsiDocumentManager.getInstance(project).commitDocument(document)
            }, element.containingFile)
        }
    }
}
