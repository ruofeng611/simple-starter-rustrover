# Simple Starter RustRover 插件

为 simple-starter Rust 框架提供 IDE 支持的 RustRover 插件工程。框架大量依赖声明式宏（`#[component]`、`#[provider]`、`#[configuration]`、`#[inject]`、`#[value]`、`#[injectable]`、`#[event_listener]` 以及 AOP 的 `#[aspect]`、`#[advise]`），这些宏在运行前不可见，插件负责把「声明 ↔ 注入点 ↔ 配置文件 ↔ advice ↔ 事件发布/监听」之间的引用关系补回编辑器。

> 本仓库是**多模块插件工程**：`core-navigation` 提供核心框架的配置、注入与事件导航及统一注册表基础设施；`aop-navigation` 作为独立插件依赖 `core-navigation`，提供 AOP advice 导航与补全。两个模块共用同一套构建与发布流程。

## 已实现模块

| 模块 | 插件 ID | 状态 | 能力 |
|------|---------|------|------|
| `plugins/core-navigation` | `com.simplestarter.rustrover.core` | 0.5.0，可用 | 项目依赖探测；`application*.toml` 专属文件图标；`#[configuration]` / `#[value]` / 配置 API → `application*.toml` 跳转，TOML → `#[configuration]` 结构体/字段反跳与 TOML 补全；`#[inject]` 与注册声明的双向跳转、gutter 图标、组件名补全与检查（`#[value]` 不计入注入点）；`#[event_listener]` 与 `.publish_event` / `.publish` 的双向跳转与 gutter 图标；统一注册表与 `RegistryFeature` 扩展点 |
| `plugins/aop-navigation` | `com.simplestarter.rustrover.aop` | 0.5.0，可用（需先安装 `core-navigation`） | `#[aspect]` 代理的 trait 注入解析；`#[aspect(advice = [...])]` / `#[advise(...)]` 的 advice 跳转与补全；被代理方法的 advice 实现跳转图标 |

模块详情：

- [plugins/core-navigation/README.md](plugins/core-navigation/README.md)
- [plugins/aop-navigation/README.md](plugins/aop-navigation/README.md)

## 仓库结构

```text
simple-starter-rustrover/
├── settings.gradle.kts          # 多模块聚合入口
├── gradle/
│   └── libs.versions.toml       # Kotlin / IntelliJ Platform 版本目录
└── plugins/
    ├── core-navigation/         # 核心导航模块（基础层 + 配置/注入/事件功能层）
    │   ├── build.gradle.kts
    │   └── src/
    │       ├── main/kotlin/com/simplestarter/rustrover/core/
    │       │   ├── base/        # 基础层：模型、文本解析、宏规则、统一注册表、扩展点
    │       │   ├── config/      # 配置导航
    │       │   ├── inject/      # 注入导航
    │       │   ├── event/       # 事件监听与发布导航
    │       │   └── startup/ action/ ...
    │       ├── main/resources/META-INF/plugin.xml
    │       └── test/kotlin/
    └── aop-navigation/          # AOP 导航模块（依赖 core-navigation）
        ├── build.gradle.kts
        └── src/
            ├── main/kotlin/com/simplestarter/rustrover/aop/
            ├── main/resources/META-INF/plugin.xml
            └── test/kotlin/
```

## 环境要求

- RustRover 2026.3（平台构建号 263；插件 `sinceBuild` 为 `263`，`untilBuild` 为 `263.*`）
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
./gradlew :plugins:core-navigation:test :plugins:aop-navigation:test

# 打包两个插件
./gradlew :plugins:core-navigation:buildPlugin :plugins:aop-navigation:buildPlugin

# 本地启动沙箱 IDE 调试 core（可用 --args 直接打开示例工程）
./gradlew :plugins:core-navigation:runIde \
  -PrustRoverHome=D:/RustRover/RustRover \
  --args="D:/GitHubProject/test-practice"

# 本地启动沙箱 IDE 调试 AOP（沙箱会同时装载 core-navigation 依赖）
./gradlew :plugins:aop-navigation:runIde \
  -PrustRoverHome=D:/RustRover/RustRover \
  --args="D:/GitHubProject/test-practice"
```

打包产物：

```text
plugins/core-navigation/build/distributions/simple-starter-core-navigation-0.5.0.zip
plugins/aop-navigation/build/distributions/simple-starter-aop-navigation-0.5.0.zip
```

本地安装：RustRover → `Settings` → `Plugins` → 齿轮菜单 → `Install Plugin from Disk...`。两个插件是独立的 zip，本地安装时**先安装 core zip 并重启 IDE，再安装 aop zip**；只使用核心配置/注入/事件能力时仅安装 core 即可。`aop-navigation` 的 zip 不包含 core 的类，两个插件在 IDE 中共享同一份 core 服务和统一注册表。

### 查看启动日志

`LOG.info` 回执只写入 IDE 日志文件，不输出到 Gradle 控制台。`runIde` 启动后 Gradle 会打印日志路径：

```text
[org.jetbrains.intellij.platform] IDE logs: .../.intellijPlatform/sandbox/core-navigation/<build>/log_runIde/idea.log
```

```bash
# 追踪启动回执
tail -f .intellijPlatform/sandbox/core-navigation/*/log_runIde/idea.log \
  | grep -E "simple-starter detected|config struct index ready|injection index ready|cargo metadata source roots"
```

已安装到日常 IDE 时，日志位于 `%LOCALAPPDATA%\JetBrains\RustRover2026.3\log\idea.log`，也可用 `Help → Show Log in Explorer` 打开。

## 设计约定

- RustRover 未公开 Rust PSI，插件按**文本 + 偏移**解析源码与 TOML；所有文件偏移先归一为 LF，保证与编辑器 Document 一致。
- 扫描范围是项目内容根、内容与外部依赖清单中 `path = "…"` 的本地依赖（递归展开），以及内容根中带 `Cargo.lock` 的 workspace 根通过 `cargo metadata --format-version 1 --manifest-path … --offline --locked` 解析出的 simple-starter 依赖源码（`path`、crates.io、git）；metadata 失败或 registry 源码缺 `.cargo-ok` 时，按 `Cargo.lock` 中的 simple-starter 包名与版本在 `CARGO_HOME/registry/src`（未设置 `CARGO_HOME` 时为 `~/.cargo/registry/src`）定位带 `.cargo-ok` 的已下载源码。没有 `Cargo.lock`、cargo 不可用、离线解析失败或 crates.io / git 依赖源码未下载时，这些外部依赖不参与索引，项目内容根与本地 `path` 依赖仍照常扫描。
- 平台索引不可用（dumb mode）时所有导航、补全、检查主动放弃，避免阻塞索引构建。
- `core-navigation` 内部分为基础层 `base` 与功能层 `config` / `inject` / `event`：基础层提供模型、文本解析、宏规则与统一注册表，不依赖配置/注入/事件导航功能；配置导航围绕统一快照与平台 TOML 索引工作，注入与事件功能读取统一快照。其他插件通过 `base.api.RegistryFeature` 扩展点向统一注册表贡献解析结果与注入规则，通过依赖 core 插件复用同一份 `ProjectRegistryService`，不重复扫描源码或监听文件变更。
- 模块内按能力划分包：`config` 负责配置导航，`base/macro` 集中登记宏属性、绑定、配置路径与配置 API 调用规则，`inject` 负责组件注入导航，`event` 负责事件监听与发布导航，`base/registry` 按文件生成 `FileRecord` 并汇总为统一的 `ProjectRegistry` 快照，`facet` 负责项目探测，`startup` / `action` / `base/navigation` 提供通用入口与跳转目标。
