package com.simplestarter.rustrover.core.startup

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.simplestarter.rustrover.core.base.cargo.CargoDependencySources
import com.simplestarter.rustrover.core.config.icon.SimpleStarterTomlIconProvider
import com.simplestarter.rustrover.core.config.index.ConfigStructIndexService
import com.simplestarter.rustrover.core.base.facet.SimpleStarterFacetDetector
import com.simplestarter.rustrover.core.inject.index.InjectionIndexService

/**
 * 项目打开后的探测回执。
 *
 * 平台在项目打开、索引就绪后调用 [execute]（注册见 plugin.xml 的 postStartupActivity）。
 * 探测需要读取 VFS 与项目索引，因此用读锁包住；命中时打 INFO 作为可观测回执，
 * 未命中属于常态，降为 DEBUG，避免普通项目刷日志。
 */
class SimpleStarterStartupActivity : ProjectActivity {

    override suspend fun execute(project: Project) {
        // 探测只读状态，读锁即可
        val detection = readAction {
            project.service<SimpleStarterFacetDetector>().detect()
        }
        if (detection.detected) {
            LOG.info(
                "simple-starter detected: crates=${detection.crates}, " +
                    "manifests=${detection.hits.map { it.manifest.path }}"
            )
            // 缓存刚写入，重绘项目树与标签让 application*.toml 换成专属图标
            SimpleStarterTomlIconProvider.refresh(project)
            warmUpConfigIndex(project)
        } else {
            LOG.debug("No simple-starter dependency found")
        }
    }

    /**
     * 后台预建配置结构体与注入索引，避免首次反跳在 EDT 上全量扫描源码。
     *
     * 先解析依赖源码根（cargo metadata / Cargo.lock 回退），让 crates.io / git 依赖
     * 也参与首次扫描；两条回执都输出实际扫描的依赖根与文件数，便于确认扫描范围。
     */
    private fun warmUpConfigIndex(project: Project) {
        ApplicationManager.getApplication().executeOnPooledThread {
            project.service<CargoDependencySources>().warmUp()
            val configs = ReadAction.nonBlocking<ConfigStructIndexService.Snapshot> {
                project.service<ConfigStructIndexService>().snapshot()
            }.executeSynchronously()
            LOG.info(
                "config struct index ready: configs=${configs.configs.map { "${it.name}@${it.configurationPrefix}" }}, " +
                    "files=${configs.scannedFiles}, roots=${configs.scannedRoots}"
            )
            val injection = ReadAction.nonBlocking<InjectionIndexService.Snapshot> {
                project.service<InjectionIndexService>().snapshot()
            }.executeSynchronously()
            LOG.info(
                "injection index ready: registrations=${injection.registrations.size}, " +
                    "traitTypes=${injection.traitImpls.size}, sites=${injection.sites}, " +
                    "files=${injection.scannedFiles}, roots=${injection.scannedRoots}"
            )
        }
    }

    companion object {
        private val LOG = logger<SimpleStarterStartupActivity>()
    }
}
