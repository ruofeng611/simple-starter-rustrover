# core-navigation

`core-navigation` 为 simple-starter 核心框架的宏声明提供编辑器内导航、补全与检查。插件不改变编译结果，只把宏在源码中留下的「配置路径、注册名、注入类型、事件发布与监听关系」与真实声明关联起来。

## 功能说明

### 功能一览

| 功能 | 触发方式 | 效果 |
|------|----------|------|
| 项目识别 | 打开项目自动执行 / Tools 菜单 | 日志回执；通知列出命中的 Cargo.toml 与 crate |
| 配置文件图标 | 打开项目自动应用 | 命中 simple-starter 时 `application*.toml` 在项目树、标签等位置显示专属图标 |
| Rust → TOML | `#[configuration]` / `#[value]` / 配置 API 字符串上 `Ctrl+B` | 跳到 `application*.toml` 的对应表或键 |
| TOML → Rust | TOML 表头或键上 `Ctrl+B` | 跳到 `#[configuration]` 结构体或字段 |
| TOML 配置补全 | 表头下键入字段名时 `Ctrl+Space` / 自动弹出 | 补全配置结构体字段，选中后插入 `字段 = ` |
| 注入正向导航 | `#[inject]` 字段或未标记 `#[value]` 的 provider 参数上 `Ctrl+B` / 点击橙色插头 | 跳到提供该组件的声明 |
| 注入反向导航 | `#[component]` / `#[provider]` / `#[configuration]` 名称上 `Ctrl+B` / 点击蓝色反向插头 | 列出注入该组件的全部站点 |
| 事件正向导航 | `.publish_event(...)` / `.publish(...)` 调用名或显式事件类型上 `Ctrl+B` / 点击青色广播图标 | 跳到监听该事件的 `#[event_listener]` 实现 |
| 事件反向导航 | `#[event_listener] impl EventListener<E>` 的事件类型 `E` 上 `Ctrl+B` / 点击青色反向图标 | 列出发布该事件的全部位置 |
| 注入名称补全 | `#[inject("…")]` / `#[inject(name = "…")]` 字符串内 | 列出可注入的组件名 |
| 注入名称检查 | 守护分析自动执行 | 静态索引解析不到时给出弱警告（可能为动态定义），并给出改名快速修复 |

> 支持限定路径属性（如 `#[simple_starter_core::inject]`）、`#[component("…")]` / `#[provider("…")]` 位置简写，以及 `#[provider]` 同步函数与直接返回组件类型 `T` 的写法。

AOP 相关能力（`#[aspect]` / `#[advise]` 的导航、补全与 gutter 图标）由独立插件 [aop-navigation](../aop-navigation/README.md) 提供，需先安装本插件。

### 1. 项目识别

插件通过 `Cargo.toml` 文本判断项目是否使用 simple-starter：

- 普通依赖：`simple-starter-xxx = "..."`
- 改名依赖：`alias = { package = "simple-starter-xxx", ... }`

命中后：

- 项目打开且索引就绪时输出日志 `simple-starter detected: crates=…, manifests=…`，随后预热依赖源码根与统一注册表，并分别输出 `config struct index ready: …`、`injection index ready: …` 两条回执（包含扫描文件数、依赖源码根与注册/注入站点统计）；
- 探测结果会缓存，命中后 `application.toml` / `application-{profile}.toml` 在项目树、编辑器标签、Search Everywhere 等文件展示处显示专属图标；手动重新探测结果变化后同样刷新；
- 预热前会调用 `cargo metadata --format-version 1 --manifest-path … --offline --locked` 定位 simple-starter 依赖源码根：只处理内容根中含 `Cargo.lock` 的 workspace 根，让 crates.io / git 依赖参与索引；metadata 失败或 registry 源码缺 `.cargo-ok` 时，按 `Cargo.lock` 中的 simple-starter 包名与版本在 `CARGO_HOME/registry/src/<registry>/<包名>-<版本>`（未设置 `CARGO_HOME` 时为 `~/.cargo/registry/src/<registry>/<包名>-<版本>`）定位带 `.cargo-ok` 的已下载源码。内容与外部依赖清单中的本地 `path = "…"` 依赖始终由注册表递归展开扫描，不依赖 metadata 是否成功；
- **Tools → Simple Starter → Show Detection Status** 可随时重新探测，弹出通知列出每个命中的 manifest 及其依赖名；后台线程探测完成后，命中时触发依赖源码根刷新，命中状态发生变化时刷新 `application*.toml` 图标。

未命中时只写 DEBUG 日志，不打扰普通 Rust 项目。

### 2. 配置双向导航

#### 2.1 Rust 字符串 → TOML

光标停在下列字符串内按 `Ctrl+B`（或 `Ctrl+Click`），可跳到 `application.toml` / `application-<profile>.toml` 中对应位置：

| 上下文 | 示例 | 优先目标 |
|--------|------|----------|
| `#[configuration]` 前缀 | `#[configuration("user_database")]` | 表 `[user_database]` |
| `#[value]` 配置值绑定 | `#[value("service.name")]` / `#[value(path = "service.port")]` | 键 |
| 结构体反序列化 | `ctx.get_config_to_struct::<WebConfig>("web")` / `get_config_to_struct(config, "app")` | 表 |
| 按路径取值 | `ctx.get_config_value_by_path("logger.level")` / `get_config_value_by_path(config, "logger.level")` | 键 `logger.level` |
| 条件表达式 | `ComponentCondition::on_property("cron.jobs.x.enabled")` / `ComponentCondition::on_property_eq("cron.jobs.x.enabled", "true")` | 键 |

行为细节：

- 路径为非空点分路径，每段只能包含字母、数字、`_`、`-`，总长度不超过 256 个字符；
- 配置 API 既支持方法调用，也支持自由函数 / 关联函数调用：方法调用路径参数下标为 0（如 `ctx.get_config_to_struct::<WebConfig>("web")`、`ctx.get_config_value_by_path("logger.level")`），自由函数调用路径参数下标为 1（如 `get_config_to_struct(config, "app")`、`get_config_value_by_path(config, "logger.level")`）；`on_property` / `on_property_eq` 在两种形态下路径参数下标均为 0；
- `#[configuration]` 支持位置参数与具名 `prefix`，`#[value]` 支持位置参数与具名 `path`；同时提供具名参数与位置参数时优先取具名参数；
- 同时命中表与键时按调用语义优先，另一类作为兜底（例如 `#[configuration("logger")]` 实际指向表，`#[value("service.name")]` 优先指向键）；
- 多个 profile 文件都命中时全部列出，`application.toml` 排在最前；
- 候选不止一个时弹出选择框，命中的表在名称上带方括号以区别于键。

#### 2.2 TOML → Rust

在 `application*.toml` 的表头或键上按 `Ctrl+B`：

- `[user_database]` → `UserDbConfig`（结构体声明）；
- `[user_database]` 下的 `pool_size` → `UserDbConfig.pool_size`（字段）；
- 嵌套结构按字段类型递归下钻：`Option<T>` / `Vec<T>` 自动展开，`HashMap` 的动态键会被跳过，继续用值类型解析。例如 `[cron.jobs.<任务名>]` 的 `every` 能落到 `JobConfig.every`，任务名本身落到 `CronConfig.jobs`。

多数框架内建配置（如 `app`、`logger`、`web`、`runtime`、`cron`、`security`）的结构体不带 `#[configuration]`，前缀只出现在 `get_config_to_struct` 调用处。插件会扫描这些调用点，把「结构体 → 前缀」绑定补进索引，因此同样可以反跳。

该能力依赖框架源码处于扫描范围：项目内容根与本地 `path` 依赖始终会被递归扫描；crates.io / git 依赖由内容根中带 `Cargo.lock` 的 workspace 根通过 `cargo metadata --format-version 1 --manifest-path … --offline --locked` 解析，metadata 失败或 registry 源码缺 `.cargo-ok` 时按 `Cargo.lock` 中的 simple-starter 包名与版本在 `CARGO_HOME/registry/src/*/<包名>-<版本>` 中定位带 `.cargo-ok` 完成标记的目录（网络中断留下的半解压目录会被跳过）。若 crates.io / git 依赖源码不可用且框架只在其中，内建配置的反跳与补全可能缺失；本地 `path` 依赖与项目源码不受影响。

`#[value]` 绑定仅支持 Rust → TOML 正向跳转，不参与 TOML → Rust 反跳与 TOML 字段补全。

#### 2.3 配置值绑定（`#[value]`）

框架允许在 `#[component]` 字段和 `#[provider]` 参数上使用 `#[value("path")]` 或 `#[value(path = "path")]` 直接绑定配置值。插件将该路径与 `#[configuration]` / 配置 API 一样识别为配置路径：

- 在字符串上按 `Ctrl+B`（或 `Ctrl+Click`）跳到 `application*.toml` 中的对应键，优先键，缺失时兜底到同名表；
- 支持限定路径属性（如 `#[simple_starter_core::value("app.name")]`）与原始字符串；
- 只有属性的直接路径参数生效；`#[value(name = "...")]`、`#[value(prefix = "...")]` 以及嵌套调用中的字符串不作为路径。

`#[value]` 是配置值绑定而不是容器注入点：插件不会为它生成注入图标、注入正向/反向跳转、注入名补全或名称检查。目前也不支持从 TOML 键反跳到 `#[value]` 字段/参数，以及基于 `#[value]` 目标类型的 TOML 字段补全（见 [已知限制](#9-已知限制)）。

### 3. TOML 配置补全

在配置表的字段位置键入时，插件按表路径找到对应的 Rust 结构体，补全字段名：

```toml
[user_database]
poo…        # 补全 pool_size，类型提示 u32，选中后插入 "pool_size = "
```

规则：

- 只在表体内「空行或仅含字段名（字母/数字/`_`）」的位置补全；出现 `=`、引号、方括号、花括号、逗号、点号、注释符或其它字符后不再触发，续行也不补全；
- 已存在的键不重复出现；
- 同一前缀命中多个结构体时合并字段并按名去重；
- 不处理 serde 重命名、动态 map 键与值补全。

### 4. 组件注入导航

#### 4.1 正向：注入点 → 提供者

`#[inject]` 字段，以及 `#[provider]` 函数中未标记 `#[value]` 的参数（框架默认按容器注入处理），解析出候选提供者时在行首显示**橙色插头**，无候选时不显示：

- 悬停显示注入来源；单候选为 `由 组件/提供者/配置组件 <名称> 注入`，多候选显示数量与前几项；
- 单击 / `Ctrl+B` 跳到提供该组件的 `#[provider]` / `#[component]` / `#[configuration]` 声明；
- 解析出多个候选时弹出列表，条件无法静态判定的候选名称后标注 `（条件未知）`。

`#[component]` 中未标记 `#[inject]` 的字段（包括 `#[value]` 字段）与 `#[provider]` 中标记 `#[value(...)]` 的参数不是注入站点，不显示图标，也不参与注入解析、反向聚合与检查。

#### 4.2 反向：注册声明 → 注入点

`#[component]` / `#[provider]` / `#[configuration]` 的名称行首，存在注入站点时显示**蓝色反向插头**：

- 悬停显示注入位置；单站点为 `被注入到 <宿主>.<字段>`（注册条件未知时为 `可能被注入到 …`），多站点显示站点数量与前几项；
- 单击 / `Ctrl+B` 列出所有注入该组件的站点，选择后跳到字段或参数名；
- 没有任何站点注入时不显示图标。

#### 4.3 按容器规则解析

插件按 simple-starter 容器 `get_component*` 的顺序解析，而不是按最近声明：

| 注入写法 | 解析结果 |
|----------|----------|
| `Vec<Arc<dyn Trait>>` | 全部实现该 trait 的组件 |
| `Arc<dyn Trait>` | 实现该 trait 的组件；带 `name` 时按名过滤 |
| `Arc<T>`（无 name） | primary → 与类型同名的注册 → 同类型唯一/全部 |
| `Arc<T>`（有 name） | 同类型中按名匹配 |

带 `#[aspect]` 的 `impl Trait for Type` 由 AOP 扩展插件通过 `RegistryFeature` 向统一注册表贡献：它按 `#[injectable]` 同样计入 trait 实现，使 `Arc<dyn Trait>` 可以解析到被代理组件的注册声明；同时贡献「被代理类型」排除项，使 `Arc<T>` 具体类型注入与按名候选不会选中代理组件。未安装 AOP 插件时注册表中没有这部分贡献。

注册条件参与过滤：

- `on_missing_type::<T>()`：存在其他实例（不同名且条件非未知）提供 `T` 时，该注册退位，不参与解析；
- `on_missing_trait::<dyn Trait>()`：存在其他条件非未知的实例实现该 trait 时退位；
- 其余条件无法静态判定，保留为候选；条件未知的同类注册不参与触发 `on_missing_*` 退位，避免把默认实现误判为一定退位。`Arc<T>` 具体类型注入在同类型注册中存在这类「条件未知」项时，会列出全部候选而不是猜测唯一目标，避免给出错误跳转。

例如示例工程中，`DbService.conn_pool: Arc<ConnPool>` 会解析到用户提供的 `userPool`，而不是已退位的默认 `default_conn_pool`。

### 5. 事件监听与发布导航

#### 5.1 正向：发布调用 → 事件监听器

光标停在下列位置按 `Ctrl+B`（或 `Ctrl+Click`），或在调用名行首点击**青色广播图标**，跳到监听该事件的 `#[event_listener]` 实现的 `on_event` 方法（未解析到方法位置时退回到实现类型声明）：

- `.publish_event(...)` / `.publish(...)` 的方法名上；
- 发布调用中显式写出的事件类型上：结构体字面量 `&UserLoginEvent { ... }`、类型路径 `UserLoginEvent::new(...)` 或 turbofish `publish_event::<UserLoginEvent>(...)`。

同一事件存在多个监听器时全部列出；悬停显示监听器数量与前几项，无监听器时不显示图标。

#### 5.2 反向：事件监听器 → 发布位置

在 `#[event_listener] impl EventListener<E> for Listener` 的事件类型 `E` 上按 `Ctrl+B`（或 `Ctrl+Click`），或在 `E` 行首点击**青色反向图标**，列出所有发布 `E` 的调用位置：

- 候选名称为宿主函数/方法名（`ImplType.method` 或自由函数名），附文件路径与行号；
- 支持限定路径写法（如 `simple_starter_core::EventListener<crate::event::OrderCreatedEvent>`）与 `#[async_trait::async_trait]` 属性；
- 没有发布调用时不显示图标。

#### 5.3 事件类型推断范围

- 发布调用支持：turbofish 显式类型、直接构造表达式（结构体/元组结构体字面量、`Type::new(...)`、枚举变体 `Type::Variant` 等类型路径调用），以及同函数内局部变量与参数的传递：
  - 函数参数显式类型：`event: &UserLoginEvent`；
  - `let` 显式类型或从构造表达式/已知变量推断：`let event: UserLoginEvent = ...`、`let event = &UserLoginEvent { ... }`、`let local = &event`；
  - 局部变量按块作用域跟踪，内层块遮蔽变量后离开块会恢复外层类型；发布调用与事件类型允许夹杂空白与注释；
- 跳过：泛型参数（函数、`trait` 与 `impl` 泛型，以及依赖泛型参数的变量、带泛型参数的监听器实现）、跨函数返回值推断（如 `make_event()`）、结构体字段（如 `self.event`）、未显式标注且无法从同函数内追踪的变量；后续重新赋值不会刷新已记录的变量类型；
- 函数体内宏调用 token tree 中的发布语句也会扫描（如 `json_response_wrap!(..., { publisher.publish_event(...) })`），但顶层及函数体内的 `macro_rules!` 定义与宏展开生成、源码中不存在的调用不解析；
- 监听器只识别 `#[event_listener]` 标记的 `impl EventListener<E> for Listener` 与其中的 `on_event` 方法；事件类型按短类型名（不含模块路径）聚合。

### 6. 注入名称补全与检查

在 `#[inject("…")]` 或 `#[inject(name = "…")]` 的字符串内补全组件名：

- `Arc<dyn Trait>` 只列实现该 trait 的组件；
- `Arc<T>` 只列同类型组件；
- `Vec<Arc<dyn Trait>>` 不支持按名收窄，不提供候选。

字符串中的名字无法按上述规则解析时，守护分析给出弱警告：`静态索引未找到名为 "xxx" 的注入组件，可能由动态定义提供`，并提供快速修复：改为某个实际可用的组件名。

### 7. 交互与图标汇总

| 位置 | 图标 | 点击行为 |
|------|------|----------|
| `#[inject]` 字段 / 未标记 `#[value]` 的 provider 参数 | 橙色正向插头（解析出候选时显示） | 跳到提供者（多候选弹窗） |
| 注册声明名 | 蓝色反向插头（存在注入站点时显示） | 跳到注入站点（多站点弹窗） |
| `.publish_event` / `.publish` 调用名 | 青色广播图标（存在监听器时显示） | 跳到事件监听器（多监听器弹窗） |
| `#[event_listener]` 的事件类型 `E` | 青色反向图标（存在发布调用时显示） | 跳到发布位置（多位置弹窗） |
| 配置字符串 / TOML 键 | 无专用图标 | `Ctrl+B` 双向跳转 |

所有跳转候选使用统一的目标类型（伪 PSI），展示名称与文件位置；Rust → TOML 跳转的名称为路径（表带方括号），TOML → Rust 跳转为 `结构体.字段` 或 `结构体`，注入正向为组件名（条件未知时追加 `（条件未知）`），注入反向为 `宿主.字段/参数`，事件正向为 `监听器类型.on_event`（无方法位置时为监听器类型），事件反向为 `宿主函数/方法`。

### 8. 安装与使用

```bash
./gradlew :plugins:core-navigation:buildPlugin
```

产物：`plugins/core-navigation/build/distributions/simple-starter-core-navigation-0.5.0.zip`。

RustRover → `Settings` → `Plugins` → `Install Plugin from Disk...` → 选择 zip → 重启。需要 AOP 能力时再安装 [aop-navigation](../aop-navigation/README.md) 的 zip。

#### 8.1 沙箱运行与启动日志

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

### 9. 已知限制

- **基于文本解析**：RustRover 未公开 Rust PSI，插件解析源码文本。宏展开后才出现的声明（例如在宏体内部生成的结构体）不可见。
- **动态定义**：`DefinitionTransformer` 在 `assemble` 阶段新增、替换或移除的组件定义由运行时元数据决定（例如按循环或配置生成组件名），静态注册表无法获取。注入名称检查因此只给出弱警告并提示可能由动态定义提供，不把这类名字判为错误；动态名称的跳转、补全与反向解析同样不可用。
- **扫描范围**：项目内容根、内容与外部依赖清单中 `path = "…"` 的本地依赖（递归展开），以及内容根中带 `Cargo.lock` 的 workspace 根通过 `cargo metadata --format-version 1 --manifest-path … --offline --locked` 解析出的 simple-starter 依赖源码（`path`、crates.io、git）。metadata 失败或 registry 源码缺 `.cargo-ok` 时，按 `Cargo.lock` 中的 simple-starter 包名与版本在 `CARGO_HOME/registry/src`（未设置时为 `~/.cargo/registry/src`）定位带 `.cargo-ok` 的已下载源码。没有 `Cargo.lock`、cargo 不可用、离线解析失败或依赖源码未下载时，只有 crates.io / git 外部依赖不参与索引，项目内容根与本地 `path` 依赖仍照常扫描；此时若框架内部声明（配置结构体、组件、trait 实现）只存在于缺失的外部依赖中，相应跨 crate 导航、内建配置补全与注入名检查会缺失目标。失败原因输出 INFO 日志，后续查询会在 60 秒冷却后重试；后台刷新发现源码根变化后自动重启守护分析。
- **快照更新粒度**：Rust 源码统一注册表按文件与受影响目录增量更新，只有被修改、新增、删除或移动的文件/目录会重新解析；解析结果附带去偏移的结构签名，结构签名未变（如仅偏移、注释或类型文本之外的空白变化）时保持结构修订号不变，不依赖偏移的扩展快照（如 AOP、事件）直接复用；结构、声明或扩展变化时修订号递增并重建对应派生数据。Cargo 依赖根变化时只扫描新增根并清理失效根，移除不再被内容根或其它依赖根覆盖的记录。`application*.toml` 的键位置由平台文件索引增量维护。
- **短名冲突**：组件注册、trait 实现、配置结构体按短类型名（不含模块/ crate 路径）建索引并匹配；不同 crate 或模块下同名的结构体、trait 会在统一索引中相互覆盖或合并，无法区分完整路径。跨模块同名类型需避免同名，或等待后续引入路径维度索引。
- **未保存的 `Cargo.toml`**：未保存编辑只即时更新本地 `path` 依赖；crates.io / git 依赖的元数据解析需保存后由后台 `cargo metadata` 刷新。
- **动态扩展**：`RegistryFeature` 扩展点是动态扩展点。运行期安装/启用扩展插件时，`ProjectRegistryService` 标记扩展待刷新，下一次 `snapshot()` 刷新扩展列表并重新解析全部受跟踪文件；卸载/禁用时在扩展回调中同步从扩展列表、所有 `FileRecord`、结构片段及快照缓存中清除该扩展数据并通知弱引用快照失效监听器，派生查询服务随即清空缓存（避免持有已卸载插件的类加载器）。编辑器内的通知、导航弹窗、gutter 提示、补全类型文本与快速修复文案统一由 core 的 `SimpleStarterCoreBundle` 与 aop 的 `SimpleStarterAopBundle` 消息资源提供。
- **条件近似**：只静态识别 `on_missing_type` / `on_missing_trait`，其他条件按「未知」处理并以候选列表呈现，且不触发默认实现的退位。
- **扩展能力按插件安装**：`#[aspect]` 相关的 trait 注入解析由独立插件 `aop-navigation` 贡献，未安装时被代理组件只按源码中普通注册项处理。
- **TOML 语义**：补全不识别 `#[serde(rename)]`，不补全动态 map 键与配置值。
- **`#[value]` 配置绑定**：只支持 Rust → TOML 正向跳转；TOML → Rust 反跳与基于 `#[value]` 目标类型的 TOML 字段补全未实现。`#[value]` 不参与注入相关能力。
- **事件类型推断**：发布调用只解析同函数内的静态类型信息（显式事件类型、构造表达式、参数与 `let` 局部变量）；泛型参数、跨函数返回值、结构体字段、重新赋值、其他方法名包装的发布调用及宏展开生成的内容不解析。事件类型与监听器类型按短名匹配，不同模块同名事件会合并展示。
- **图标刷新**：项目打开后探测完成才显示专属图标；会话中新增 simple-starter 依赖时，需执行一次 Show Detection Status 或重开项目。
- **dumb mode**：索引构建期间导航、补全、检查全部暂停，索引完成后自动恢复。

## 实现原理

### 统一注册表

- `ProjectRegistryService` 是项目级服务。首次查询时遍历项目内容根，并对 `CargoDependencySources` 返回的依赖根及本地 `path` 依赖递归扫描 `.rs` 文件生成 `FileRecord`（记录配置结构体、配置前缀绑定、注入模型，以及通过 `RegistryFeature` 收集的扩展数据），同时保存内容根 `Cargo.toml` 与外部依赖根的清单。
- 服务订阅 `VirtualFileManager.VFS_CHANGES`、编辑器 `DocumentListener`、`FileEditorManagerListener`、`ModuleRootListener` 以及 `RegistryFeature` 扩展点监听器：VFS/文档事件只把受影响的文件/目录路径和依赖根/内容根脏标记入队，扩展新增只标记扩展待刷新；真正读取文件、刷新扩展列表与重解析受跟踪文件、核对依赖根、重扫内容根与重建快照都在下一次 `snapshot()` 调用持有的读锁内完成。扩展移除在回调中同步从扩展列表、`ProjectRegistry` 中所有文件记录与结构片段及快照缓存中剥离该扩展数据，并通知派生缓存失效。
- `ProjectRegistry` 按路径维护 `FileRecord`：`put` / `remove` 增删单文件记录并清空快照缓存；每个 `FileRecord` 同时生成不含偏移的结构签名（配置结构体名称/字段名、类型与解析形状/配置前缀、配置前缀绑定、注册项、trait 实现、注入站点形态与扩展结构键），只有结构签名变化、文件增删或扩展集合变化才递增 `structureVersion`；`snapshot()` 由当前记录汇总生成只读快照，结构未变时复用不依赖偏移的扩展快照，跨文件应用配置前缀绑定，汇总配置结构体、组件注册项、trait 实现、注入站点与扩展快照，并按对象身份记录来源文件。`FileRecord` 只能经 `parse` 私有构造，`structure` 始终由解析结果构建，不允许外部指定空的默认结构。
- `ConfigStructIndexService`、`InjectionIndexService` 与 `EventIndexService` 保留/提供查询视图，作为统一快照的配置、注入与事件视图；配置反向跳转与 TOML 补全通过 `ConfigStructIndexService` 读取统一快照，注入导航、补全、图标和名称检查通过 `InjectionIndexService` 读取统一快照，事件正向/反向导航与 gutter 图标通过 `EventIndexService` 读取统一快照，配置正向跳转按编辑器当前文本识别路径后查询平台 `ApplicationTomlIndex`。注入正向/反向导航与图标直接复用 `FileRecord` 中的注入模型；AOP 编辑器内解析通过带容量上限的本地缓存复用结果。注入反向关系按 `structureVersion` 缓存，修订号未变时复用注册项到站点键的映射并按最新文件记录解析偏移。
- `base` 层提供模型、文本解析、宏规则与统一注册表，不依赖 `config` / `inject` / `event` 功能层；配置导航围绕统一快照与平台 TOML 索引工作，注入与事件功能读取统一快照。`base.api.RegistryFeature` 扩展点允许外部插件在单文件解析时附带自己的解析结果（`FileRecord.features`），并在快照构建时提交 `buildSnapshot` 与 `injectionRules`（额外 trait 实现、按具体类型注入排除项）；扩展可实现 `structuralKey` 返回去偏移的结构特征参与 `FileRecord` 结构签名，并设置 `snapshotDependsOnOffsets = false` 声明快照不依赖偏移，使仅位置变化、结构修订号不变时 core 直接复用旧扩展快照。`ProjectRegistryService` 在初始化时读取扩展点实例列表并监听动态扩展变化：新增/启用扩展在下一次 `snapshot()` 刷新列表并重解析全部受跟踪文件，卸载/禁用时同步清除 `FileRecord` 与快照中的扩展片段并通过 `SnapshotInvalidationListener` 通知查询服务失效缓存；`FileRecord.parse` 与 `ProjectRegistry.buildSnapshot` 统一驱动各扩展。扩展插件的查询服务直接复用 core 的 `ProjectRegistryService` 快照，不重复维护注册表、文件监听或全量源码扫描；core 自身的事件导航也通过内置的 `EventRegistryFeature` 接入该扩展点。
- `base.parse.RustText` 集中提供字符串、原始字符串、字符字面量与注释的跳过逻辑，供配置路径回溯、注入模型、配置绑定等解析器共享，避免各处维护不一致的词法扫描；各扫描循环遇到 `r` / `b` / `c` 时先用 `rawStringEnd` 识别原始字符串，未命中再按普通标识符字符继续处理，使 `r"…"`、`r#"…"#`、`br#"…"#`、`cr#"…"#` 不与普通标识符混淆。
- `ApplicationTomlIndex` 是独立的平台 `fileBasedIndex`，只负责 `application*.toml` 键位置的持久化与增量更新，查询由 `ConfigKeyIndex.lookup` 完成；它不参与 Rust 源码注册表的构建。
- 扫描根来源：项目内容根；从内容与外部依赖根清单中的 `path = "…"` 递归展开的本地依赖；以及 `CargoDependencySources` 的结果——仅对内容根中含 `Cargo.lock` 的 workspace 根执行 `cargo metadata --format-version 1 --manifest-path … --offline --locked`，metadata 失败或 registry 源码缺 `.cargo-ok` 时按 `Cargo.lock` 在 `CARGO_HOME/registry/src` 或 `~/.cargo/registry/src` 回退到带 `.cargo-ok` 的已下载源码。

### 操作触发与数据更新

| RustRover 操作 | 触发内容 | 数据更新 |
|----------------|----------|----------|
| 打开项目 | `postStartupActivity` 执行 `Cargo.toml` 探测并写入探测缓存；命中后刷新 `application*.toml` 图标，后台预热依赖源码根，再分别调用配置与注入快照并输出两条 `ready` 日志 | 首次 `snapshot()` 全量扫描项目内容与依赖源码根，生成 `FileRecord` 与统一快照；服务初始化时订阅 VFS、Document、编辑器关闭、模块根与动态扩展点事件，随后另一个视图复用同一份快照 |
| 跳转、补全、注入/事件图标、注入名称检查 | 读锁内按光标当前文档文本定位目标，再读取快照查询配置结构体、注册项、注入站点或事件监听/发布摘要（配置正向跳转查询平台 TOML 索引） | 只读快照；若存在文件/目录变更、依赖根版本变化或扩展待刷新，先按脏集合处理受影响项（扩展变化时重解析受跟踪文件），再返回更新后的快照 |
| 保存 Rust 文件，或新增、删除、移动、复制、重命名 Rust 文件/目录 | 平台产生 VFS 变更事件，服务记录受影响的文件路径或目录路径 | 下一次查询只重新读取受影响的 `.rs` 文件，替换或移除对应 `FileRecord`，再由当前记录汇总新快照；未受影响文件不重新读取或解析 |
| 编辑尚未保存的 Rust 文本 | 编辑器触发 `DocumentListener`，仅当文件属于当前项目跟踪范围时标记文件路径；守护分析重新执行 | 下一次查询读取该文件当前未保存的 Document 文本，更新对应 `FileRecord` 与快照；结构签名未变（如仅位置/注释变化）时复用结构修订号与不依赖偏移的扩展快照，关闭未保存文件时按当前文档或磁盘内容刷新 |
| 安装、卸载或禁用/启用扩展插件 | 动态扩展点 `RegistryFeature` 触发扩展变更回调 | 添加/启用时标记扩展待刷新，下一次 `snapshot()` 刷新扩展列表并强制重解析全部受跟踪文件；卸载/禁用时同步从扩展列表、所有 `FileRecord` 特征与结构片段及快照缓存中移除该扩展并通知派生服务缓存失效 |
| 修改模块结构或内容根 | `ModuleRootListener` 触发 `rootsChanged` | 标记内容根待刷新并重新扫描项目内容：纳入新增内容根下的 Rust 文件与 Cargo 清单，移除已不在内容根内的旧内容文件记录并刷新依赖根解析 |
| 编辑、保存、新增或删除 `application*.toml` | 平台文件索引在文件内容变更时重新调用 `ApplicationTomlIndex.map` | 平台只更新该 TOML 文件的键位置，其他文件索引数据保持不变 |
| 修改 `Cargo.toml` 或 `Cargo.lock`，或点击 Tools 菜单的 Show Detection Status | 服务标记依赖根待核对并重新计算内容 manifest 的 path 依赖；下一次查询调用 `CargoDependencySources.roots` 比较修改戳并在后台执行 cargo metadata 或按 Cargo.lock 回退；手动动作会重新探测依赖，命中时触发依赖源码根刷新，命中状态变化时刷新文件图标 | 依赖根变化时只扫描新增根、移除失效根及其不再被内容根或其它依赖根覆盖的 `FileRecord`；依赖根版本递增时下一次查询同步刷新，后台刷新发现根变化时平台重启守护分析 |
| 处于 dumb mode（平台索引构建中） | 需要快照的导航、补全、图标和检查直接返回空结果 | 不读取、不构建统一快照；索引完成后平台重新触发高亮与检查 |

实现细节补充：

- 事件监听线程只登记待处理路径、扩展新增标记与脏标记（VFS/文档变更只在下次查询处理；扩展卸载同步剥离记录片段与派生缓存），不读取或解析源码。服务内部不主动加读锁，调用方需在 read action 中调用，启动预热通过 `ReadAction.nonBlocking` 在后台线程执行。
- 未保存文档通过 `FileDocumentManager` 的缓存 Document 与 `isDocumentUnsaved` 读取当前文本；无脏文档时读取 VFS 内容。依赖根核对只走新增根与失效根，保留仍被内容根或其它依赖根覆盖的文件记录。
- `ProjectRegistry` 只按路径增删 `FileRecord`，快照由当前记录集合重建；同一路径记录内容未变时不替换快照缓存；结构签名未变时结构修订号不变，不依赖偏移的扩展快照直接复用，注入反向缓存继续复用键并按最新 `FileRecord` 解析偏移；结构修订号变化时重建派生数据。事件监听只处理当前项目内容根、外部依赖根及已跟踪文件路径，忽略其它项目或无关文件的编辑事件；服务初始化前的事件不进入待处理队列。内容根变化后按 `ProjectFileIndex` 重新扫描内容文件，清理失效内容记录并重置依赖根核对。
- `RustInjectionModel.parse` 会跳过注释、字符串与宏 token tree，并借助 `MacroRegistry` 与 `BindingRegistry` 登记宏属性、角色与字段绑定；`#[value]` 在绑定阶段被判定为配置绑定，因此不会进入注入站点。`RustConfigBindings` 读取 `ConfigApiRegistry` 的调用规则，`RustConfigStructs` 读取 `MacroRegistry` 与 `ConfigPathAttributeRegistry` 的属性规则；这些规则表集中维护，新增宏属性或配置 API 时在基础层规则表追加。
- `FileRecord.parse` 对传入的每个 `RegistryFeature` 先调用 `mayHaveData` 粗筛，再调用 `parse` 保存非空结果，并通过 `structuralKey` 收集去偏移的结构特征参与 `FileRecord` 结构签名；`ProjectRegistry.buildSnapshot` 按 feature id 汇集各文件片段调用 `buildSnapshot`，并把 `injectionRules` 合并进快照的 trait 实现表与具体类型注入排除集合。`ProjectRegistry.removeFeature(featureId)` 会剥离记录中的扩展特征与结构片段、递增结构修订号并清空快照缓存，供扩展卸载时同步调用。
- 事件导航的 `EventRegistryFeature` 单文件片段保存监听器与发布站点及其偏移，快照只保存 `filePath` / `eventType` / 列表索引摘要；`structuralKey` 仅保留监听器 `(eventType, listenerType)` 与发布事件类型序列，`snapshotDependsOnOffsets = false`，因此仅位置变化时直接复用事件快照。`EventIndexService` 在查询时按摘要索引从当前 `FileRecord.features["event"]` 解析监听器与发布调用偏移，并按事件类型建立监听器/发布站点映射；文件变更仍沿用统一注册表的 VFS、Document 与依赖根更新路径，不新增监听器。
