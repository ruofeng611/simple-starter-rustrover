package com.simplestarter.rustrover.core.config.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.guessProjectDir
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.simplestarter.rustrover.core.config.index.ConfigKeyIndex
import com.simplestarter.rustrover.core.config.text.TomlKeyKind
import com.simplestarter.rustrover.core.navigation.NavigationTarget
import com.simplestarter.rustrover.core.navigation.relativePath

/**
 * Rust 配置字符串 → `application*.toml` 的单向跳转。
 *
 * 只处理光标落在配置路径字符串上的情况；其余位置返回 null，把跳转交还给平台。
 * 索引查询依赖智能模式，dumb mode 下直接放弃，避免阻塞索引构建。
 */
class ConfigGotoDeclarationHandler : GotoDeclarationHandler {

    override fun getGotoDeclarationTargets(
        sourceElement: PsiElement?,
        offset: Int,
        editor: Editor,
    ): Array<PsiElement>? {
        val project = editor.project ?: return null
        val file = editor.virtualFile ?: return null
        if (file.extension != "rs") return null
        if (DumbService.isDumb(project)) return null

        val reference = RustConfigPathAtCaret.find(editor.document.text, offset) ?: return null
        val locations = ConfigKeyIndex.lookup(project, reference.path, reference.preferTable)
        if (locations.isEmpty()) return null

        val psiManager = PsiManager.getInstance(project)
        val baseDir = project.guessProjectDir()
        val targets = locations.mapNotNull { location ->
            val psiFile = psiManager.findFile(location.file) ?: return@mapNotNull null
            val locationText = relativePath(location.file, baseDir)
            val label = when (location.kind) {
                TomlKeyKind.TABLE -> "[${reference.path}] — $locationText"
                TomlKeyKind.KEY -> "${reference.path} — $locationText"
            }
            NavigationTarget(psiFile, label, locationText, location.offset)
        }
        return targets.takeIf { it.isNotEmpty() }?.toTypedArray()
    }
}
