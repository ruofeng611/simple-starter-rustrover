plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.intellij.platform)
}

version = "0.5.0"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        local(providers.gradleProperty("rustRoverHome").get())
        localPlugin(project(":plugins:core-navigation"))
    }
    // core 类由 core 插件提供，不打包进本插件
    compileOnly(project(":plugins:core-navigation"))
    testImplementation(project(":plugins:core-navigation"))
    // 纯函数单测不依赖平台 fixture，JUnit4 跑即可
    testImplementation(kotlin("test-junit"))
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
            untilBuild = "263.*"
        }
    }
    buildSearchableOptions = false
}

tasks.named<Zip>("buildPlugin") {
    archiveBaseName.set("simple-starter-aop-navigation")
}
