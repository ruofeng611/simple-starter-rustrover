package com.simplestarter.rustrover.core.config.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.guessProjectDir
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.simplestarter.rustrover.core.config.index.ApplicationTomlIndex
import com.simplestarter.rustrover.core.config.index.ConfigStructIndexService
import com.simplestarter.rustrover.core.config.rust.ConfigStructResolver
import com.simplestarter.rustrover.core.config.text.TomlKeyAtCaret
import com.simplestarter.rustrover.core.navigation.NavigationTarget
import com.simplestarter.rustrover.core.navigation.relativePath

/**
 * `application*.toml` 的键/表头 → `#[configuration]` 结构体或字段。
 *
 * 光标落在值上、路径无法解析或项目内没有对应结构体时返回 null，
 * 让平台继续处理其他跳转来源。
 */
class ConfigReverseGotoHandler : GotoDeclarationHandler {

    override fun getGotoDeclarationTargets(
        sourceElement: PsiElement?,
        offset: Int,
        editor: Editor,
    ): Array<PsiElement>? {
        val project = editor.project ?: return null
        val file = editor.virtualFile ?: return null
        if (file.extension != "toml" || !ApplicationTomlIndex.isApplicationToml(file.name)) return null
        if (DumbService.isDumb(project)) return null

        val key = TomlKeyAtCaret.find(editor.document.text, offset) ?: return null
        val service = project.service<ConfigStructIndexService>()
        val snapshot = service.snapshot()
        val resolved = ConfigStructResolver.resolve(key.path, snapshot.configs, snapshot.structsByName)
        if (resolved.isEmpty()) return null

        val psiManager = PsiManager.getInstance(project)
        val baseDir = project.guessProjectDir()
        val seen = HashSet<String>()
        val targets = resolved.mapNotNull { target ->
            val virtualFile = snapshot.fileOf(target.struct) ?: return@mapNotNull null
            val targetOffset = target.rustField?.nameOffset ?: target.struct.nameOffset
            if (!seen.add("${virtualFile.path}@$targetOffset")) return@mapNotNull null

            val psiFile = psiManager.findFile(virtualFile) ?: return@mapNotNull null
            val location = relativePath(virtualFile, baseDir)
            NavigationTarget(psiFile, "${target.display} — $location", location, targetOffset)
        }
        return targets.takeIf { it.isNotEmpty() }?.toTypedArray()
    }
}
