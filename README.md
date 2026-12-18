# Simple Starter RustRover 插件

为 simple-starter Rust 框架提供 IDE 支持的 RustRover 插件工程。框架大量依赖声明式宏（`#[component]`、`#[provider]`、`#[configuration]`、`#[inject]`、`#[injectable]`），这些宏在运行前不可见，插件负责把「声明 ↔ 注入点 ↔ 配置文件」之间的引用关系补回编辑器。

> 本仓库是**多模块插件工程**：每个插件模块对应框架的一项能力。当前已完成 `core-navigation`（核心框架的配置与注入导航），后续能力按需拆分为新的子模块，共用同一套构建与发布流程。

## 已实现模块

| 模块 | 状态 | 能力 |
|------|------|------|
| `plugins/core-navigation` | 0.3.0，可用 | 项目依赖探测；`application*.toml` 专属文件图标；Rust ↔ `application*.toml` 双向跳转与 TOML 补全；`#[inject]` 与注册声明的双向跳转、gutter 图标、组件名补全与检查；`#[aspect]` 代理的 trait 注入解析；`#[aspect(advice = [...])]` / `#[advise(...)]` 的 advice 跳转与补全；被代理方法的 advice 实现跳转图标 |

模块详情：

- [功能说明](plugins/core-navigation/README.md)
- [实现原理](plugins/core-navigation/IMPLEMENTATION.md)

## 仓库结构

```text
simple-starter-rustrover/
├── settings.gradle.kts          # 多模块聚合入口
├── gradle/
│   └── libs.versions.toml       # Kotlin / IntelliJ Platform 版本目录
└── plugins/
    └── core-navigation/         # 核心导航模块
        ├── build.gradle.kts
        └── src/
            ├── main/kotlin/com/simplestarter/rustrover/core/
            ├── main/resources/META-INF/plugin.xml
            └── test/kotlin/
```

## 环境要求

- RustRover 2026.3（平台构建号 263；插件 `sinceBuild` / `untilBuild` 均为 263）
- JDK 21 及以上
- 构建机需能定位 RustRover 安装目录，通过 Gradle 属性 `rustRoverHome` 传入

`rustRoverHome` 可写在 `~/.gradle/gradle.properties`：

```properties
rustRoverHome=C:/path/to/RustRover
```

也可以在命令行上临时指定。

## 构建与验证

```bash
# 单元测试（纯函数测试，不启动 IDE）
./gradlew :plugins:core-navigation:test

# 打包插件
./gradlew :plugins:core-navigation:buildPlugin

# 本地启动沙箱 IDE 调试（可用 --args 直接打开示例工程）
./gradlew :plugins:core-navigation:runIde \
  -PrustRoverHome=D:/RustRover/RustRover \
  --args="D:/GitHubProject/test-practice"
```

打包产物：

```text
plugins/core-navigation/build/distributions/simple-starter-core-navigation-0.3.0.zip
```

本地安装：RustRover → `Settings` → `Plugins` → 齿轮菜单 → `Install Plugin from Disk...`，选择上述 zip，重启 IDE。

### 查看启动日志

`LOG.info` 回执只写入 IDE 日志文件，不输出到 Gradle 控制台。`runIde` 启动后 Gradle 会打印日志路径：

```text
[org.jetbrains.intellij.platform] IDE logs: .../.intellijPlatform/sandbox/core-navigation/<build>/log_runIde/idea.log
```

```bash
# 追踪本插件的启动回执
tail -f .intellijPlatform/sandbox/core-navigation/*/log_runIde/idea.log \
  | grep -E "simple-starter detected|config struct index ready|injection index ready|cargo metadata source roots"
```

已安装到日常 IDE 时，日志位于 `%LOCALAPPDATA%\JetBrains\RustRover2026.3\log\idea.log`，也可用 `Help → Show Log in Explorer` 打开。

## 设计约定

- RustRover 未公开 Rust PSI，插件按**文本 + 偏移**解析源码与 TOML；所有文件偏移先归一为 LF，保证与编辑器 Document 一致。
- 扫描范围是项目内容根，以及 `cargo metadata --offline --locked` 解析出的 simple-starter 依赖源码（本地 `path`、crates.io、git）；metadata 失败时按 Cargo.lock 在 `CARGO_HOME/registry/src` 下定位已下载源码，再退回本地 `path` 依赖扫描。没有 Cargo.lock、cargo 不可用、离线解析失败或依赖源码未下载时，只扫描内容根与本地 path 依赖。
- 平台索引不可用（dumb mode）时所有导航、补全、检查主动放弃，避免阻塞索引构建。
- 模块内按能力划分包：`config` 负责配置导航，`inject` 负责组件注入导航，`facet` 负责项目探测，`startup` / `action` / `navigation` 提供通用入口与跳转目标。
