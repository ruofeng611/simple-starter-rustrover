# core-navigation 功能介绍

`core-navigation` 为 simple-starter 核心框架的宏声明提供编辑器内导航、补全与检查。插件不改变编译结果，只把宏在源码中留下的「字符串前缀、注册名、注入类型」与真实声明关联起来。

## 功能一览

| 功能 | 触发方式 | 效果 |
|------|----------|------|
| 项目识别 | 打开项目自动执行 / Tools 菜单 | 日志回执；通知列出命中的 Cargo.toml 与 crate |
| 配置文件图标 | 打开项目自动应用 | 命中 simple-starter 时 `application*.toml` 在项目树、标签等位置显示专属图标 |
| Rust → TOML | `#[configuration]` / 配置 API 字符串上 `Ctrl+B` | 跳到 `application*.toml` 的对应表或键 |
| TOML → Rust | TOML 表头或键上 `Ctrl+B` | 跳到 `#[configuration]` 结构体或字段 |
| TOML 配置补全 | 表头下键入字段名时 `Ctrl+Space` / 自动弹出 | 补全配置结构体字段，选中后插入 `字段 = ` |
| 注入正向导航 | `#[inject]` 字段或 provider 参数上 `Ctrl+B` / 点击橙色插头 | 跳到提供该组件的声明 |
| 注入反向导航 | `#[component]` / `#[provider]` / `#[configuration]` 名称上 `Ctrl+B` / 点击蓝色反向插头 | 列出注入该组件的全部站点 |
| 注入名称补全 | `#[inject("…")]` / `#[inject(name = "…")]` 字符串内 | 列出可注入的组件名 |
| 注入名称检查 | 守护分析自动执行 | 名称解析不到时警告，并给出改名快速修复 |
| AOP advice 导航 | `#[aspect(advice = [...])]` / `#[advise(...)]` 类型上 `Ctrl+B` | 跳到提供该 advice 类型的组件声明 |
| AOP advice 补全 | advice 列表内键入类型名时 `Ctrl+Space` / 自动弹出 | 按切面 `mode` 补全实现 `Around` / `SimpleAspect` 的组件类型 |
| 被代理方法 advice 实现 | `#[aspect]` impl 内方法行首点击紫色图标 | 跳到该方法的 `Around::around` 或 `SimpleAspect::before/after` 实现 |

> 支持限定路径属性（如 `#[simple_starter_core::inject]`）、`#[component("…")]` / `#[provider("…")]` 位置简写，以及 `#[provider]` 同步函数与直接返回组件类型 `T` 的写法。

## 1. 项目识别

插件通过 `Cargo.toml` 文本判断项目是否使用 simple-starter：

- 普通依赖：`simple-starter-xxx = "..."`
- 改名依赖：`alias = { package = "simple-starter-xxx", ... }`

命中后：

- 项目打开且索引就绪时输出日志 `simple-starter detected: crates=…, manifests=…`，随后预热依赖源码根、配置结构体索引与注入索引，并分别输出 `config struct index ready: …`、`injection index ready: …` 两条回执（包含扫描文件数、依赖源码根与注册/注入站点统计）；
- 探测结果会缓存，命中后 `application.toml` / `application-{profile}.toml` 在项目树、编辑器标签、Search Everywhere 等文件展示处显示专属图标；手动重新探测结果变化后同样刷新；
- 预热前会调用 `cargo metadata --offline --locked` 定位 simple-starter 依赖源码根，让 crates.io / git 依赖也参与索引；解析失败时按 Cargo.lock 中的包名与版本在 `CARGO_HOME/registry/src` 下找已下载源码，仍未找到才退回本地 `path` 依赖；
- **Tools → Simple Starter → Show Detection Status** 可随时重新探测，弹出通知列出每个命中的 manifest 及其依赖名，并刷新依赖源码根（Cargo.toml / Cargo.lock 在会话中变化后可用它补救）。

未命中时只写 DEBUG 日志，不打扰普通 Rust 项目。

## 2. 配置双向导航

### 2.1 Rust 字符串 → TOML

光标停在下列字符串内按 `Ctrl+B`（或 `Ctrl+Click`），可跳到 `application.toml` / `application-<profile>.toml` 中对应位置：

| 上下文 | 示例 | 优先目标 |
|--------|------|----------|
| `#[configuration]` 前缀 | `#[configuration("user_database")]` | 表 `[user_database]` |
| 结构体反序列化 | `ctx.get_config_to_struct::<WebConfig>("web")` | 表 |
| 按路径取值 | `ctx.get_config_value_by_path("logger.level")` | 键 `logger.level` |
| 条件表达式 | `ComponentCondition::on_property("cron.jobs.x.enabled")` | 键 |

行为细节：

- 路径必须是合法点分标识符；
- 同时命中表与键时按调用语义优先，另一类作为兜底（例如 `#[configuration("logger")]` 实际指向表）；
- 多个 profile 文件都命中时全部列出，`application.toml` 排在最前；
- 候选不止一个时弹出选择框，命中的表在名称上带方括号以区别于键。

### 2.2 TOML → Rust

在 `application*.toml` 的表头或键上按 `Ctrl+B`：

- `[user_database]` → `UserDbConfig`（结构体声明）；
- `[user_database]` 下的 `pool_size` → `UserDbConfig.pool_size`（字段）；
- 嵌套结构按字段类型递归下钻：`Option<T>` / `Vec<T>` 自动展开，`HashMap` 的动态键会被跳过，继续用值类型解析。例如 `[cron.jobs.<任务名>]` 的 `every` 能落到 `JobConfig.every`，任务名本身落到 `CronConfig.jobs`。

框架内建配置（`app`、`logger`、`web`、`runtime`、`cron`）的结构体不带 `#[configuration]`，前缀只出现在 `get_config_to_struct` 调用处。插件会扫描这些调用点，把「结构体 → 前缀」绑定补进索引，因此同样可以反跳。

该能力依赖框架源码处于扫描范围：本地 `path` 依赖，或 `cargo metadata --offline --locked` 解析出的 crates.io / git 依赖包。解析失败时，插件会读取 Cargo.lock 里的 simple-starter 包名与版本，在 `CARGO_HOME/registry/src/*/<包名>-<版本>` 中定位已下载源码（只接受带 `.cargo-ok` 完成标记的目录，网络中断留下的半解压目录会被跳过）；两者都不可用时退化为只扫描本地 path 依赖，内建配置的反跳与补全可能缺失。

## 3. TOML 配置补全

在配置表的字段位置键入时，插件按表路径找到对应的 Rust 结构体，补全字段名：

```toml
[user_database]
poo…        # 补全 pool_size，类型提示 u32，选中后插入 "pool_size = "
```

规则：

- 只在「空行或仅含字段名」的位置补全；出现 `=`、引号、方括号、注释后不再触发；
- 已存在的键不重复出现；
- 同一前缀命中多个结构体时合并字段并按名去重；
- 不处理 serde 重命名、动态 map 键与值补全。

## 4. 组件注入导航

### 4.1 正向：注入点 → 提供者

`#[inject]` 字段（以及 `#[provider]` 函数的参数，框架同样按注入处理）行首显示**橙色插头**：

- 悬停显示 `Injected from <组件名>`；
- 单击 / `Ctrl+B` 跳到提供该组件的 `#[provider]` / `#[component]` 声明；
- 解析出多个候选时弹出列表，条件无法静态判定的候选标注 `(conditional)`。

### 4.2 反向：注册声明 → 注入点

`#[component]` / `#[provider]` / `#[configuration]` 的名称行首显示**蓝色反向插头**：

- 悬停显示 `Injected into <宿主>.<字段>`（条件未知时为 `May be injected into …`）；
- 单击 / `Ctrl+B` 列出所有注入该组件的站点，选择后跳到字段或参数名；
- 没有任何站点注入时不显示图标。

### 4.3 按容器规则解析

插件按 simple-starter 容器 `get_component*` 的顺序解析，而不是按最近声明：

| 注入写法 | 解析结果 |
|----------|----------|
| `Vec<Arc<dyn Trait>>` | 全部实现该 trait 的组件 |
| `Arc<dyn Trait>` | 实现该 trait 的组件；带 `name` 时按名过滤 |
| `Arc<T>`（无 name） | primary → 与类型同名的注册 → 同类型唯一/全部 |
| `Arc<T>`（有 name） | 同类型中按名匹配 |

带 `#[aspect]` 的 `impl Trait for Type` 会生成代理组件，插件把它按 `#[injectable]` 同样计入 trait 实现：`Arc<dyn Trait>` 可以解析到被代理组件的注册声明；但代理组件的运行期类型是代理类型，`Arc<T>` 具体类型注入在框架中不可用，插件不会把它列为具体类型注入的目标与按名候选。

注册条件参与过滤：

- `on_missing_type::<T>()`：存在其他实例（不同名）提供 `T` 时，该注册退位，不参与解析；
- `on_missing_trait::<dyn Trait>()`：存在其他实例实现该 trait 时退位；
- 其余条件无法静态判定，保留为候选。若同类型注册中存在这类「条件未知」项，正向导航会列出全部候选而不是猜测唯一目标，避免给出错误跳转。

例如示例工程中，`DbService.conn_pool: Arc<ConnPool>` 会解析到用户提供的 `userPool`，而不是已退位的默认 `default_conn_pool`。

### 4.4 AOP advice 导航与补全

`#[aspect(advice = [...])]` 的类型列表，以及 `#[aspect]` impl 内方法上的 `#[advise(...)]` 参数支持：

- **跳转**：光标停在 advice 类型上按 `Ctrl+B` 跳到提供该类型的组件声明。advice 按具体类型解析，与组件名无关；同类型存在多个注册项时全部列出。
- **补全**：在列表内键入类型名时补全 advice 组件类型。`mode = "simple"` 只列实现 `SimpleAspect` 的组件，默认 `typed` 只列实现 `Around` 的组件。
- 支持限定路径类型（如 `aop::GlobalFirstAspect`）；方法级 `#[advise]` 继承所在 `#[aspect]` 的 `mode`。

### 4.5 被代理方法的 advice 实现跳转

`#[aspect]` 修饰的 `impl` 内，被代理方法的名称行首显示**紫色圆圈箭头图标**：

- 悬停显示生效的 advice 实现（`类型.方法`），多个实现时列出数量与前几项；
- 单击跳到 advice 实现；存在多个目标时弹出候选列表；
- 生效的 advice 由 impl 级 `advice = [...]` 与方法级 `#[advise(...)]` 合并去重得到，只保留存在组件注册且源码可见的 advice 类型；
- 强类型切面定位到 `impl Around` 的 `around` 方法；轻量切面定位到 `impl SimpleAspect` 的 `before` / `after` 方法；若类型未覆写对应方法，则退回跳转到 `impl` 声明处的类型名；
- 同一目标按文件与偏移去重，不显示图标的情况包括方法未生效任何已注册 advice，或其实现不在扫描范围内。

## 5. 注入名称补全与检查

在 `#[inject("…")]` 或 `#[inject(name = "…")]` 的字符串内补全组件名：

- `Arc<dyn Trait>` 只列实现该 trait 的组件；
- `Arc<T>` 只列同类型组件；
- `Vec<Arc<dyn Trait>>` 不支持按名收窄，不提供候选。

字符串中的名字无法按上述规则解析时，守护分析给出警告「未找到名为 "xxx" 的注入组件」，并提供快速修复：改为某个实际可用的组件名。

## 6. 交互与图标汇总

| 位置 | 图标 | 点击行为 |
|------|------|----------|
| `#[inject]` 字段 / provider 参数 | 橙色正向插头 | 跳到提供者（多候选弹窗） |
| 注册声明名 | 蓝色反向插头 | 跳到注入站点（多站点弹窗） |
| `#[aspect]` impl 内被代理方法名 | 紫色圆圈箭头 | 跳到生效的 advice 实现（多候选弹窗） |
| 配置字符串 / TOML 键 | 无专用图标 | `Ctrl+B` 双向跳转 |

所有跳转候选使用统一的目标类型（伪 PSI），展示名称与文件位置；配置跳转的名称携带路径信息，注入跳转的站点点位精确到字段或参数名。

## 7. 安装与使用

```bash
./gradlew :plugins:core-navigation:buildPlugin
```

产物：`plugins/core-navigation/build/distributions/simple-starter-core-navigation-0.3.0.zip`。

RustRover → `Settings` → `Plugins` → `Install Plugin from Disk...` → 选择 zip → 重启。

### 7.1 沙箱运行与启动日志

```bash
./gradlew :plugins:core-navigation:runIde \
  -PrustRoverHome=D:/RustRover/RustRover \
  --args="D:/GitHubProject/test-practice"
```

`LOG.info` 回执只写入 IDE 日志，Gradle 控制台只会显示 WARN/ERROR。启动时 Gradle 会打印日志位置：

```text
[org.jetbrains.intellij.platform] IDE logs: .../.intellijPlatform/sandbox/core-navigation/<build>/log_runIde/idea.log
```

```bash
tail -f .intellijPlatform/sandbox/core-navigation/*/log_runIde/idea.log \
  | grep -E "simple-starter detected|config struct index ready|injection index ready|cargo metadata source roots"
```

已安装到日常 IDE 时日志位于 `%LOCALAPPDATA%\JetBrains\RustRover2026.3\log\idea.log`，也可用 `Help → Show Log in Explorer` 打开。

适用于 RustRover 2026.3（平台 263）。插件只依赖平台模块，不修改 Rust 插件的解析行为。

## 8. 已知限制

- **基于文本解析**：RustRover 未公开 Rust PSI，插件解析源码文本。宏展开后才出现的声明（例如在宏体内部生成的结构体）不可见。
- **动态定义**：`DefinitionTransformer` 在运行期新增、替换或移除的组件定义无法静态获取，插件只反映源码中的声明。
- **扫描范围**：项目内容根 + `cargo metadata --offline --locked` 解析出的 simple-starter 依赖源码（本地 `path`、crates.io、git）。`cargo metadata` 失败时，按 Cargo.lock 中的包名与版本在 `CARGO_HOME/registry/src` 下定位已下载源码；两者都失败时退回 Cargo.toml 中 `path = "…"` 的本地路径依赖。没有 Cargo.lock、cargo 不在 PATH、离线解析失败或依赖源码未下载时，框架内部声明（配置结构体、组件、trait 实现）不参与索引，跨 crate 导航、内建配置补全与注入名检查会缺失目标；失败原因会输出 INFO 日志，依赖下载完成后，后续查询会在 60 秒冷却后自动重试，源码根变化后自动刷新守护分析结果。
- **条件近似**：只静态识别 `on_missing_type` / `on_missing_trait`，其他条件按「未知」处理并以候选列表呈现。
- **被代理方法 advice 图标**：只按源码中可见的 `impl Around / impl SimpleAspect` 定位实现方法；未覆写的方法退回 `impl` 声明处，宏展开或扫描范围外实现的 advice 不产生图标。
- **TOML 语义**：补全不识别 `#[serde(rename)]`，不补全动态 map 键与配置值。
- **图标刷新**：项目打开后探测完成才显示专属图标；会话中新增 simple-starter 依赖时，需执行一次 Show Detection Status 或重开项目。
- **dumb mode**：索引构建期间导航、补全、检查全部暂停，索引完成后自动恢复。
