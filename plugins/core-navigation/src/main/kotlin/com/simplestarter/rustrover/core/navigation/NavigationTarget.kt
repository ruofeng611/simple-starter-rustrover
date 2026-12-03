package com.simplestarter.rustrover.core.navigation

import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.FakePsiElement
import javax.swing.Icon

/**
 * 跳转弹窗中的目标。
 *
 * 直接返回叶子 PSI 时，平台只能展示叶子文本（如 `[`），多个命中无法区分；
 * 这里用伪 PSI 元素提供可读名称，并自行按字符偏移打开文件。
 * 配置跳转与注入跳转共用该目标类型。
 */
class NavigationTarget(
    private val file: PsiFile,
    private val label: String,
    private val location: String,
    private val offset: Int,
) : FakePsiElement() {

    override fun getContainingFile(): PsiFile = file

    override fun getParent(): PsiElement? = null

    override fun getProject(): Project = file.project

    override fun getName(): String = label

    override fun getTextOffset(): Int = offset

    override fun getPresentation(): ItemPresentation = object : ItemPresentation {
        override fun getPresentableText(): String = label

        override fun getLocationString(): String = location

        override fun getIcon(unused: Boolean): Icon? = file.getIcon(0)
    }

    override fun canNavigate(): Boolean = true

    override fun canNavigateToSource(): Boolean = true

    override fun toString(): String = if (location.isEmpty()) label else "$label — $location"

    override fun navigate(requestFocus: Boolean) {
        val virtualFile = file.virtualFile ?: return
        OpenFileDescriptor(file.project, virtualFile, offset).navigate(requestFocus)
    }
}

internal fun relativePath(file: VirtualFile, baseDir: VirtualFile?): String =
    if (baseDir == null) file.path else VfsUtilCore.getRelativePath(file, baseDir, '/') ?: file.path
