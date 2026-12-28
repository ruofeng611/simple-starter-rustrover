package com.simplestarter.rustrover.core.config.icon

import com.intellij.ide.FileIconProvider
import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import com.simplestarter.rustrover.core.config.index.ApplicationTomlIndex
import com.simplestarter.rustrover.core.base.facet.SimpleStarterFacetDetector
import javax.swing.Icon

/**
 * 为 simple-starter 项目的 `application*.toml` 显示专属文件图标。
 *
 * 文件展示会高频调用 [getIcon]（项目树、标签、搜索等），这里只读探测缓存与文件名，
 * 不触发扫描；探测结果更新后由 [refresh] 重绘。
 */
class SimpleStarterTomlIconProvider : FileIconProvider {

    override fun getIcon(file: VirtualFile, flags: Int, project: Project?): Icon? {
        if (project == null || project.isDisposed) return null
        if (!ApplicationTomlIndex.isApplicationToml(file.name)) return null
        val detected = project.service<SimpleStarterFacetDetector>().cachedDetection()?.detected == true
        return if (detected) ICON else null
    }

    companion object {
        private val ICON =
            IconLoader.getIcon("/icons/simpleStarterConfig.svg", SimpleStarterTomlIconProvider::class.java)

        /** 探测结果变化后重绘项目树与编辑器标签；可在任意线程调用。 */
        fun refresh(project: Project) {
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                ProjectView.getInstance(project).refresh()
                FileEditorManagerEx.getInstanceEx(project).refreshIcons()
            }
        }
    }
}
