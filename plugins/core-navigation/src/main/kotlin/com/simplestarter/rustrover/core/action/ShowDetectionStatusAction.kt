package com.simplestarter.rustrover.core.action

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.simplestarter.rustrover.core.base.cargo.CargoDependencySources
import com.simplestarter.rustrover.core.i18n.SimpleStarterCoreBundle
import com.simplestarter.rustrover.core.config.icon.SimpleStarterTomlIconProvider
import com.simplestarter.rustrover.core.base.facet.SimpleStarterDetection
import com.simplestarter.rustrover.core.base.facet.SimpleStarterFacetDetector

/**
 * Tools 菜单中的诊断动作：重新探测当前项目并弹出通知。
 *
 * 平台要求 Action 显式声明 update 所在线程；BGT 表示在后台线程更新，
 * 可以安全读取项目状态。点击后把探测放到线程池并加读锁，避免阻塞 UI 线程；
 * 通知再切回 UI 线程（invokeLater）发送。
 */
class ShowDetectionStatusAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        // 探测以项目为单位，没有打开项目时该动作无意义
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val detector = project.service<SimpleStarterFacetDetector>()
        val previous = detector.cachedDetection()
        // 扫描多个 Cargo.toml 可能耗时，放到线程池；访问 VFS/项目数据需要读锁
        ApplicationManager.getApplication().executeOnPooledThread {
            val detection = ApplicationManager.getApplication().runReadAction<SimpleStarterDetection> {
                detector.detect()
            }
            // 通知属于 UI 操作，必须回到 EDT 执行
            ApplicationManager.getApplication().invokeLater {
                notify(project, detection)
            }
            if (detection.detected) {
                // Cargo.toml / Cargo.lock 可能在会话中变化，顺手刷新依赖源码根
                project.service<CargoDependencySources>().refreshAsync()
            }
            if (previous?.detected != detection.detected) {
                SimpleStarterTomlIconProvider.refresh(project)
            }
        }
    }

    private fun notify(project: Project, detection: SimpleStarterDetection) {
        val content = if (detection.detected) {
            buildString {
                append(SimpleStarterCoreBundle.text("detection.detected"))
                append("<br>")
                append(SimpleStarterCoreBundle.text("detection.crates"))
                append(StringUtil.escapeXmlEntities(detection.crates.joinToString(", ")))
                for (hit in detection.hits) {
                    append("<br><b>")
                    append(StringUtil.escapeXmlEntities(hit.manifest.path))
                    append("</b> → ")
                    append(StringUtil.escapeXmlEntities(hit.crates.joinToString(", ")))
                }
            }
        } else {
            SimpleStarterCoreBundle.text("detection.notFound")
        }
        // 通知内容按 HTML 渲染，路径等动态文本先转义，避免被当成标签
        val notification = NotificationGroupManager.getInstance()
            .getNotificationGroup("SimpleStarterCore")
            .createNotification(
                SimpleStarterCoreBundle.text("detection.title"),
                content,
                NotificationType.INFORMATION,
            )
        Notifications.Bus.notify(notification, project)
    }
}
