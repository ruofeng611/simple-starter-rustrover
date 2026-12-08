plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.intellij.platform)
}

version = "0.1.1"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        local(providers.gradleProperty("rustRoverHome").get())
    }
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
    archiveBaseName.set("simple-starter-core-navigation")
}
