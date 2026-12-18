# core-navigation 实现原理

本文说明插件如何建立「配置、组件注册、注入点」的索引，以及每个编辑动作在 IDEA 生命周期中的触发点。所有结论对应 `plugins/core-navigation/src/main` 下的现有实现。

## 1. 设计前提

| 约束 | 处理方式 |
|------|----------|
| RustRover 不公开 Rust PSI | 按文本 + 字符偏移解析 `*.rs` 与 `*.toml` |
| 编辑器 Document 使用 LF，VFS 原文可能是 CRLF | 所有解析入口先 `normalizeLineSeparators`，保证偏移与 Document 一致 |
| 索引与 PSI 只能在读锁下访问 | 快照服务要求调用方持有 read action；启动预热使用 `ReadAction.nonBlocking` |
| 索引构建期间数据不完整 | 依赖索引的导航、补全、检查在 `DumbService.isDumb` 时直接返回空结果 |
| 全量扫描源码成本高 | 用项目级快照缓存，按 VFS 修改计数惰性失效 |
| `cargo metadata` 需要锁文件且依赖已下载 | 只在 Cargo.lock 存在时以 `--offline --locked` 解析；失败后按 Cargo.lock 在 registry 源码目录中直接定位，仍失败退回本地 path 扫描 |

## 2. 分层与数据流

| 包 | 职责 |
|----|------|
| `config.text` | TOML 键扫描（`TomlKeys`）、光标所在键（`TomlKeyAtCaret`）、换行归一 |
| `config.rust` | Rust 结构体/字段/类型形状解析（`RustConfigStructs`）、调用点前缀绑定（`RustConfigBindings`）、路径解析（`ConfigStructResolver`） |
| `config.cargo` | 提取 Cargo.toml 中的 path 依赖；通过 cargo metadata 解析 path / crates.io / git 依赖源码根，metadata 失败时按 Cargo.lock 定位本地 registry 源码 |
| `config.index` | 平台文件索引 `ApplicationTomlIndex`、查询入口 `ConfigKeyIndex`、配置结构体快照 `ConfigStructIndexService` |
| `config.navigation` / `config.completion` | 配置跳转与补全扩展点 |
| `config.icon` | 命中项目时 `application*.toml` 的文件图标提供器（`SimpleStarterTomlIconProvider`） |
| `inject.model` | 注入相关源码模型：注册项、trait 实现、注入站点、AOP advice 列表、被代理方法与 advice 实现方法位置 |
| `inject.index` | 组件与注入站点快照 `InjectionIndexService` |
| `inject.resolve` | 注入目标解析、反向聚合、按名候选、advice 解析/补全候选与实现方法目标 |
| `inject.navigation` / `inject.completion` / `inject.inspection` | 注入跳转、图标、补全、检查扩展点 |
| `facet` | Cargo.toml 依赖探测 |
| `startup` / `action` / `navigation` | 启动回执、Tools 动作、统一跳转目标 |

```mermaid
flowchart LR
    subgraph files["项目文件"]
        T["application*.toml"]
        R["*.rs"]
        C["Cargo.toml"]
        L["Cargo.lock"]
    end

    T -->|平台索引阶段| FI["ApplicationTomlIndex<br/>点分路径 → 出现位置"]
    R --> SS["项目快照服务<br/>ConfigStructIndexService<br/>InjectionIndexService"]
    C --> M["CargoDependencySources<br/>cargo metadata"]
    L --> M
    M --> SS

    subgraph ext["编辑器扩展"]
        N1["配置双向跳转"]
        N2["TOML 字段补全"]
        N3["注入跳转 / gutter 图标"]
        N4["注入名补全 / 检查"]
        N5["启动探测 / Tools 通知"]
        N6["advice 跳转 / 补全 / 被代理方法图标"]
    end

    FI --> N1
    SS --> N1
    SS --> N2
    SS --> N3
    SS --> N4
    C --> N5
    SS --> N6
```

## 3. 索引构建时机

插件有两类索引：**平台文件索引**由 IDEA 管理生命周期，**项目快照**由插件服务惰性构建。

### 3.1 平台文件索引：`ApplicationTomlIndex`

在 `plugin.xml` 中注册为 `fileBasedIndex`。平台在项目索引阶段扫描所有匹配文件，并在文件新增/修改/删除后做增量更新，结果持久化在平台索引存储中：

- `getIndexer().map(FileContent)`：每个 `application*.toml` 在建立或更新索引时调用一次，`TomlKeys.parse` 后按点分路径分组，值为文件内的出现位置（表头/键、偏移、长度）；
- `getInputFilter()`：只接受 `application.toml` 与 `application-<profile>.toml`；
- `dependsOnFileContent() = true`：平台在索引初始化及文件更新时读取该值，表示索引数据由文件内容决定。为 `true` 时文件内容变化会重新调用 `map()`；为 `false` 时索引可只依据文件名/属性建立，内容变化不触发重建；
- `getVersion() = 2`：平台在加载持久化索引时与存储中的版本比较，不一致就丢弃旧数据并全量重建，不会在每次查询时调用。修改 `DataExternalizer` 格式或索引语义时应递增；
- 保存在值中的偏移是**LF 归一后的字符偏移**，与编辑器 Document 对齐。

查询只通过 `ConfigKeyIndex.lookup(project, path, preferTable)`：

1. 用 `FileBasedIndex.processValues` 在 `projectScope` 内取该路径的全部命中，避免命中依赖库中的同名文件；
2. 按调用语义（表优先或键优先）选择一类，为空时回退到另一类；
3. 排序时 `application.toml` 最前，其次文件路径与偏移，保证候选顺序稳定。

```mermaid
sequenceDiagram
    participant P as IDEA 平台
    participant IDX as ApplicationTomlIndex
    participant V as VirtualFile

    P->>V: 项目打开 / 文件内容变化
    P->>IDX: getIndexer().map(FileContent)
    IDX->>IDX: TomlKeys.parse 并按路径分组
    IDX-->>P: 路径 → KeyOccurrences（持久化）
    Note over P: 索引阶段结束，进入智能模式
```

### 3.2 项目快照：`ConfigStructIndexService` / `InjectionIndexService`

两个服务都是项目级 `@Service`，`snapshot()` 的构建策略相同：

1. 读取 `VirtualFileManager.modificationCount` 和 `CargoDependencySources.currentVersion()`；
2. 两个值都与缓存时一致则直接返回不可变快照（无锁快路径）；
3. 任一不一致时进入 `synchronized` 双重检查并执行 `scan()`，完成后记录新计数与本次实际使用的依赖根版本。

没有定时器，也没有按文件粒度的失效：**任意 VFS 修改（应用级修改计数）或依赖根版本变化都会让下一次查询重建快照**。快照内部是普通集合，调用期间只读，因此可以在多个守护线程间共享。

扫描范围一致：

- `ProjectFileIndex.iterateContent` 遍历项目内容根，读取 `*.rs`，并收集 `Cargo.toml`；
- `CargoDependencySources` 对这些 manifest 调用 `cargo metadata --format-version 1 --offline --locked`，过滤 `simple-starter` / `simple-starter-*` 包，把 `manifest_path` 所在目录加入扫描根。crates.io 与 git 依赖由此进入索引；只解析顶层 workspace manifest（自 manifest 的祖父目录向上查找祖先 Cargo.toml，避免把自身误判为成员 crate），避免成员 crate 重复执行。metadata 失败时（镜像索引未同步、cargo 不可用、锁文件刚更新等），读取 Cargo.lock 中的包名与版本，在 `CARGO_HOME/registry/src/*/<包名>-<版本>` 下取第一个带 `.cargo-ok` 标记的完整源码目录（半解压目录会被跳过）；两者都没有时才不产生额外根；
- cargo metadata 的结果按 Cargo.toml / Cargo.lock 修改戳缓存，进程在后台线程执行；索引只比较 `currentVersion()`，不会因为保存一个 Rust 文件就重启 cargo。解析失败时输出 INFO 日志并保留失败标记，后续查询按 60 秒冷却重试，让首次构建后下载完成的依赖源码自动进入索引；源码根变化后自动重启守护分析，已打开的 Rust 文件的注入图标随之更新；
- 本地 path 扫描作为兜底：「依赖/补丁表」指 Cargo.toml 中表头包含 `dependencies` 或 `patch` 的段，例如 `[dependencies]`、`[dev-dependencies]`、`[build-dependencies]`、`[target.'cfg(...)'.dependencies]`、`[patch.crates-io]`。插件提取其中的 `path = "…"`（独立行或内联表 `alias = { path = "…" }`），相对 manifest 所在目录解析；
- 解析出的目录若已在项目内容根内，`iterateContent` 已覆盖，不再重复；若在内容根外（本地框架仓库、cargo registry、git checkout），加入待扫描队列，随后用显式栈（`ArrayDeque`）遍历，跳过 `target` 与点目录，并继续收集其中 Cargo.toml 的 path 依赖；
- 用已见路径集合避免重复读取。

```mermaid
stateDiagram-v2
    state "未构建" as Empty
    state "构建中" as Building
    state "已缓存" as Cached

    [*] --> Empty
    Empty --> Building: 首次 snapshot()
    Building --> Cached: scan 完成并记录修改计数
    Cached --> Cached: 修改计数与依赖根版本未变，直接返回
    Cached --> Building: 修改计数或依赖根版本变化后的下一次 snapshot()
```

`ConfigStructIndexService` 额外做两步：

- 每个文件都解析 `get_config_to_struct` 调用点，得到「结构体名 → 前缀」绑定；
- 对没有 `#[configuration]` 的结构体（框架内建配置），按每个前缀复制一份带前缀的结构体加入 `configs`，原始声明保留在 `structsByName` 中供嵌套解析。

`InjectionIndexService` 的差异：

- 读取文件前先做关键词粗筛（`component` / `provider` / `injectable` / `configuration` / `aspect` / `advise` / `Around` / `SimpleAspect`）；
- `RustInjectionModel.parse` 一次产出注册项、`#[injectable]` 与 `#[aspect]` 的 trait 实现映射、被 `#[aspect]` 代理的类型集合、注入站点、`#[aspect(advice = [...])]` / `#[advise(...)]` 的 advice 类型列表（类型区间与模式）、被代理方法及其生效 advice 类型，以及 `impl Around / impl SimpleAspect` 的声明与实现方法偏移；
- 反向关系 `reverseSites` 是 `Snapshot` 的 `by lazy` 字段：只有第一次反向查询（反向图标或反向 `Ctrl+B`）时才构建，构建一次后随快照复用。

### 3.3 启动期预热

`SimpleStarterStartupActivity` 注册为 `postStartupActivity`，平台在项目打开后的启动活动阶段调用一次 `ProjectActivity.execute(project)`：

```mermaid
sequenceDiagram
    participant P as IDEA 平台
    participant A as SimpleStarterStartupActivity
    participant D as SimpleStarterFacetDetector
    participant B as 线程池 / ReadAction
    participant M as CargoDependencySources
    participant S as ConfigStructIndexService
    participant I as InjectionIndexService

    P->>A: execute(project)（项目启动活动）
    A->>D: detect()（readAction）
    alt 命中 simple-starter
        A->>A: INFO 日志输出 crates / manifests
        A->>B: executeOnPooledThread
        B->>M: warmUp()
        M->>M: cargo metadata（offline + locked）
        M-->>B: 依赖源码根已缓存
        B->>S: snapshot()（ReadAction.nonBlocking）
        S-->>B: Snapshot
        B->>B: INFO 日志输出 configs / files / roots
        B->>I: snapshot()（ReadAction.nonBlocking）
        I-->>B: Snapshot
        B->>B: INFO 日志输出 registrations / files / roots
    else 未命中
        A->>A: DEBUG 日志
    end
```

预热先刷新依赖源码根，再依次构建配置结构体与注入索引，避免首次 TOML 反跳、注入图标在守护线程上全量扫描。两条回执分别输出 `config struct index ready` 与 `injection index ready`，包含扫描文件数和实际依赖源码根，用于确认 cargo 依赖是否进入索引范围；`LOG.info` 只写入 IDE 日志文件（`runIde` 为沙箱 `log_runIde/idea.log`，安装版为 `Help → Show Log in Explorer`），Gradle 控制台不显示。

## 4. 动作与 IDEA 触发周期

`plugin.xml` 中的扩展点与触发方法一一对应：

| 功能 | 扩展点 | IDEA 触发周期 | 入口方法 | 作用 | 使用的索引 |
|------|--------|---------------|----------|------|------------|
| 打开项目探测 | `postStartupActivity` | 项目打开后的启动活动，一次 | `ProjectActivity.execute(Project)` | 输出探测回执；命中时预热依赖源码根与配置、注入快照 | 即时扫描 Cargo.toml；cargo metadata；配置与注入快照 |
| 手动探测 | `AnAction` | 菜单展示 / 点击 | `update(AnActionEvent)` / `actionPerformed(AnActionEvent)` | 重新扫描依赖并弹出通知；结果变化时刷新文件图标 | 即时扫描，结果回写缓存 |
| 文件图标 | `fileIconProvider` | 文件展示（项目树、标签、搜索等）每次取图标 | `FileIconProvider.getIcon(VirtualFile, int, Project?)` | 命中项目时为 `application*.toml` 返回专属图标 | 探测缓存（不触发扫描） |
| TOML 键索引 | `fileBasedIndex` | 项目索引与增量索引阶段 | `DataIndexer.map(FileContent)` | 为配置前向跳转提供持久化的键位置 | 自身即索引 |
| Rust → TOML | `gotoDeclarationHandler` | 光标处 `Ctrl+B` / `Ctrl+Click` | `getGotoDeclarationTargets(...)` | 识别配置路径并跳到 TOML 表或键 | `ApplicationTomlIndex` |
| TOML → Rust | `gotoDeclarationHandler` | 光标处 `Ctrl+B` / `Ctrl+Click` | `getGotoDeclarationTargets(...)` | 把表头或键解析到配置结构体、字段 | `ConfigStructIndexService` |
| TOML 字段补全 | `completion.contributor` | `Ctrl+Space` / 输入触发自动弹出 | `CompletionProvider.addCompletions(...)` | 按表路径给出字段候选并插入 ` = ` | `ConfigStructIndexService` |
| 注入正向跳转 | `gotoDeclarationHandler` | 光标处 `Ctrl+B` / `Ctrl+Click` | `getGotoDeclarationTargets(...)` | 解析注入形态并跳到提供者声明 | `InjectionIndexService` |
| 注入反向跳转 | `gotoDeclarationHandler` | 光标处 `Ctrl+B` / `Ctrl+Click` | `getGotoDeclarationTargets(...)` | 列出注入当前注册项的全部站点 | `InjectionIndexService`（反向映射） |
| 注入 gutter 图标 | `codeInsight.lineMarkerProvider` | 守护分析（文件打开、编辑后重新高亮） | `collectSlowLineMarkers(...)` | 为注入点与注册名绘制双向图标、tooltip 与跳转 | `InjectionIndexService`（正向 + 反向） |
| AOP advice gutter 图标 | `codeInsight.lineMarkerProvider` | 守护分析（文件打开、编辑后重新高亮） | `collectSlowLineMarkers(...)` | 为被代理方法绘制紫色图标、tooltip 与 advice 实现跳转 | `InjectionIndexService`（advice 实现位置） |
| 注入名补全 | `completion.contributor` | `Ctrl+Space` / 自动弹出 | `CompletionProvider.addCompletions(...)` | 按 trait 或具体类型列出可注入组件名 | `InjectionIndexService` |
| 注入名检查 | `localInspection` | 守护分析 / 批量检查 | `buildVisitor(...)` → `visitFile(PsiFile)` | 标记解析不到的名字并提供改名快速修复 | `InjectionIndexService` |
| AOP advice 跳转 | `gotoDeclarationHandler` | 光标处 `Ctrl+B` / `Ctrl+Click` | `getGotoDeclarationTargets(...)` | 解析 advice 类型并跳到对应组件声明 | `InjectionIndexService` |
| AOP advice 补全 | `completion.contributor` | `Ctrl+Space` / 自动弹出 | `CompletionProvider.addCompletions(...)` | 按切面 `mode` 列出实现 `Around` / `SimpleAspect` 的注册类型 | `InjectionIndexService` |
| Tools 菜单 | `<actions>` | 菜单构建 / 点击 | `update` / `actionPerformed` | 控制动作可用性并触发探测通知 | 无索引 |

几个平台细节：

- `GotoDeclarationHandler` 会被平台依次询问，任一处理器返回非空数组即展示候选；插件在非目标文件、非目标上下文、dumb mode 下都返回 `null`，把跳转交还给平台。
- `LineMarkerProvider.getLineMarkerInfo` 返回 `null`，全部工作在 **slow pass** 的 `collectSlowLineMarkers` 中完成，因为需要整份文件文本与全项目快照。
- `AnAction.getActionUpdateThread()` 返回 `BGT`，`update` 在后台线程执行；点击后探测放到线程池并加读锁，通知切回 EDT 发送。
- 补全扩展注册为 `CompletionType.BASIC`，是否弹出由平台根据输入与设置决定，插件只负责提供候选。

### 4.1 配置跳转时序

```mermaid
sequenceDiagram
    actor U as 用户
    participant G as GotoDeclarationHandler
    participant P as 文本定位器
    participant I as 索引

    U->>G: 在 .rs / .toml 中 Ctrl+B
    G->>G: 校验扩展名、application*.toml、DumbService
    alt Rust → TOML
        G->>P: RustConfigPathAtCaret.find(text, offset)
        P-->>G: ConfigPathRef(path, preferTable)
        G->>I: ConfigKeyIndex.lookup(...)
        I-->>G: ConfigKeyLocation 列表
    else TOML → Rust
        G->>P: TomlKeyAtCaret.find(text, offset)
        P-->>G: TomlKeyRef(path, kind)
        G->>I: ConfigStructIndexService.snapshot()
        I-->>G: configs / structsByName
        G->>G: ConfigStructResolver.resolve(path, ...)
    end
    G-->>U: NavigationTarget 数组（多个时弹窗）
```

`RustConfigPathAtCaret` 只在光标附近（前后 2000 字符）定位字符串字面量，支持普通串、原始串、转义、注释与嵌套括号；识别两类上下文：

- `#[configuration(...)]` 的直接位置参数或 `prefix =` 参数（括号深度必须为 1）；
- `get_config_to_struct` / `get_config_value_by_path` / `on_property` / `on_property_eq` 的路径参数，按「方法调用第 0 个参数、自由/关联函数第 1 个参数」定位。

### 4.2 注入导航与图标时序

```mermaid
sequenceDiagram
    actor U as 用户
    participant L as InjectLineMarkerProvider
    participant G as 注入 GotoDeclarationHandler
    participant I as InjectionIndexService
    participant R as InjectionResolver

    Note over L: 守护分析 collectSlowLineMarkers
    L->>I: snapshot()
    I-->>L: registrations / traitImpls / sites / adviceImpls
    L->>R: kindOf + resolve（正向）
    L->>I: injectionSitesAt（反向） / adviceImplsFor
    R-->>L: 注册项
    I-->>L: 注入站点 / advice 实现位置
    L-->>U: 橙色正向图标 / 蓝色反向图标 / 紫色 advice 图标 + tooltip

    U->>G: Ctrl+B 或点击图标
    G->>I: snapshot()
    G->>R: resolve 或 injectionSitesAt
    R-->>G: 目标注册项 / 站点
    G-->>U: 单个直接跳转，多个弹出候选列表
```

正向图标锚在注入字段或参数名上，反向图标锚在注册名上，advice 图标锚在 `#[aspect]` impl 内被代理方法的名称上；文件内元素的起始偏移被收集为 `offset → PsiElement` 映射，优先选择叶子元素作为锚点。图标本身只携带 tooltip 与点击回调，跳转目标由 `NavigationTarget`（伪 PSI）提供可读名称与偏移。

### 4.3 补全与检查时序

```mermaid
sequenceDiagram
    actor U as 用户
    participant C as CompletionContributor
    participant S as 项目快照
    participant R as 解析器
    participant D as 守护分析 / Inspection

    U->>C: Ctrl+Space / 自动弹出
    C->>C: 文件类型、dumb、上下文判定
    C->>S: snapshot()
    S-->>C: 结构体或注册项
    C->>R: fieldsFor / forKind
    R-->>C: 候选
    C-->>U: LookupElement

    D->>S: snapshot()
    D->>R: InjectNameCandidates.forKind
    D-->>U: 未命中名字的警告 + 快速修复
```

advice 跳转与补全使用编辑器当前文本解析出的 `AdviceList` 区间定位光标：跳转在 `Snapshot.registrations` 中按类型名匹配目标，补全再用 `Snapshot.adviceTraitImpls` 按切面 `mode` 过滤候选；方法级 `#[advise]` 在解析 `#[aspect]` 修饰的 `impl` 时一并扫描。被代理方法图标按方法生效的 advice 类型查询 `Snapshot.adviceImplsFor(typeName, trait)`，再按切面模式取 `Around::around` 或 `SimpleAspect::before/after` 的偏移生成目标；未解析到实现方法时退回 `impl` 声明的类型名偏移。

## 5. 核心算法

### 5.1 文本扫描与偏移一致性

- `VfsUtilCore.loadText` 保留原始换行，编辑器 Document 使用 LF。若直接混用，CRLF 文件的行偏移会逐行累积误差，因此 TOML 键扫描和 Rust 解析都先归一换行。
- Rust 扫描器会跳过行注释、块注释、普通/原始字符串、字符字面量、宏调用体与 `macro_rules` 体，只在代码区域识别 `struct` / `fn` / `impl` 与属性，降低字符串中同名关键词造成的误判。
- TOML 扫描器不构建完整语法树，只维护「表头 + 键」和跨行字符串/数组/内联表状态，足够支撑定位。

### 5.2 配置路径解析：`ConfigStructResolver`

1. 选出前缀最长且满足 `path == prefix` 或 `path.startsWith(prefix + ".")` 的配置结构体；
2. 去掉前缀后按 `.` 分段，从结构体字段逐段下钻；
3. 类型形状只关心能否继续定位：`Option<T>` / `Vec<T>` / `Box<T>` 等透明包装递归展开，`HashMap` 的键段被跳过、用值类型继续；
4. 某一段无法继续时停在最近一次命中的字段（fallback），因此动态 map 键能落在 map 字段本身；
5. 用 `visited` 集合防止递归类型导致死循环；多个结构体命中时合并结果。

### 5.3 注入解析：`InjectionResolver`

解析分为「形态判定 → 条件过滤 → 选优」三步：

| 类型写法 | 形态 | 选优规则 |
|----------|------|----------|
| `Vec<Arc<dyn T>>` | `AllOfTrait` | 全部实现 `T` 的注册项 |
| `Arc<dyn T>` | `Trait` | 实现 `T` 的注册项；有 name 时按名过滤 |
| `Arc<T>` | `Concrete` | 有 name 按名；无 name 时 primary → 类型同名 → 同类型唯一/全部 |
| 其他 | `Unsupported` | 不提供导航与候选 |

条件过滤在选优前执行，`on_missing_type` / `on_missing_trait` 的注册项若存在「不同名的其他实例」提供该类型或实现该 trait，则退位。条件表达式无法识别时记为 `Unknown`：

- `Unknown` 不参与退位判断；
- 具体类型注入若存在同类型的 `Unknown` 注册项，返回全部候选并按「primary 优先、类型同名优先」排序，而不是强行选一个。

`#[aspect]` 代理的组件在运行期以代理类型登记，`Arc<T>` 具体类型注入不可用，因此 `Concrete` 形态会排除被代理类型；`Arc<dyn Trait>` 与 `Vec<Arc<dyn Trait>>` 通过 trait 实现映射仍可解析到原注册项。

### 5.4 反向聚合：`reverseInjectionUses`

反向关系不单独解析，而是复用正向结果：

1. 先对全部注册项做一次条件过滤，得到可用集合；
2. 遍历全项目注入站点，计算每个站点的正向解析结果；
3. 把站点登记到其每个解析目标的身份键（`IdentityHashMap`，避免同名同偏移的声明互相覆盖）下。

因此「正向跳到谁」与「反向列出谁注入我」天然一致。快照中的 `reverseSites` 惰性构建；`injectionSitesAt(file, declarationOffset, typeName)` 先用文件 + 声明偏移 + 类型名找到注册项，再取反向站点列表。

### 5.5 AOP advice 解析：`RustInjectionModel` / `AdviceResolver`

- `#[aspect]` 的 `mode` 取字符串参数，缺省为 `typed`，`"simple"` 为轻量切面；`advice = [Type, ...]` 按顶层逗号切分类型项，保留每项在源码中的区间，供光标命中和补全前缀计算使用。
- 方法级 `#[advise(Type, ...)]` 只在 `#[aspect]` 修饰的 `impl` 体内扫描，跳过注释、字符串与宏调用 token tree；方法级 advice 的 `mode` 继承所在 `#[aspect]`。扫描记录 impl 顶层方法名与偏移，跳过方法体（含嵌套 `fn` 与宏体），避免把方法内部声明误认为被代理方法。
- `ProxiedMethod` 保存方法名、名称偏移、切面模式以及合并 impl 级与 `#[advise]` 后的生效 advice 类型；`AdviceImpl` 保存 `impl Around / impl SimpleAspect` 的类型名、trait 名、类型名偏移与实现方法偏移，索引按 `(typeName, traitName)` 分组供方法图标查询。
- advice 实现目标只保留存在组件注册的 advice 类型，`Around` 取 `around`，`SimpleAspect` 取 `before` 后 `after`，同文件同偏移去重；没有可定位方法时退回 `impl` 声明的类型名。
- 跳转按 advice 类型名匹配 `ComponentRegistration.typeName`（框架同样按具体类型 `get_component_by_type` 解析，与组件名无关），同类型多个注册项全部列出。
- 补全候选只取已在源码中注册的类型：`typed` 要求存在 `impl Around for Type`，`simple` 要求存在 `impl SimpleAspect for Type`；候选按类型名去重并排序。`impl Around / SimpleAspect` 单独记录，不混入 `#[injectable]` 的 trait 实现映射。

## 6. 线程、锁与失效

- **读锁**：快照服务内部不主动加读锁，调用方负责。启动预热使用 `ReadAction.nonBlocking`；守护分析、跳转、补全本身运行在读锁内。
- **dumb mode**：所有需要索引的入口先检查 `DumbService.isDumb`，构建期间返回空结果，索引就绪后平台会重新触发高亮/检查。
- **快照失效**：以 `VirtualFileManager.modificationCount` 和依赖根版本为准。前者是应用级的 VFS 修改计数，粒度是「任意文件变化」；后者在 cargo metadata 后台刷新完成且源码根变化时递增。重建成本是一次全量文本扫描，收益是无需维护文件级监听，也不会读到半更新状态。
- **依赖根缓存**：cargo metadata 的结果按 Cargo.toml / Cargo.lock 修改戳缓存，只有根版本变化才让快照重建；cargo 进程在后台线程执行，不放在读锁内，避免保存文件时阻塞编辑。刷新完成且根版本变化时重启守护分析，触发注入图标重算；
- **不可变快照**：重建时构造新对象整体替换，读线程不会观察到部分构建的集合。
- **反向映射惰性**：只有反向功能会触发全量反向聚合，普通前向导航不承担这部分成本。

## 7. 边界与取舍

- 宏展开后生成的声明不在源码文本中，插件无法索引；只识别源码里直接书写的宏。`DefinitionTransformer` 在运行期新增、替换或移除的定义同样不可见。
- `#[aspect]` 代理的组件只支持按 trait 解析，具体类型注入不提供目标。
- advice 跳转按具体类型匹配源码中可扫描到的注册项；宏展开或扫描范围外提供的 advice 类型无目标。补全只列源码中可见的 `impl Around / impl SimpleAspect`，且按类型名去重。被代理方法图标只定位源码中可见的 advice 实现方法，未覆写的方法退回 `impl` 声明。
- 扫描范围是项目内容根 + `cargo metadata` 解析出的 simple-starter 依赖源码（本地 `path`、crates.io、git）。metadata 只在 Cargo.lock 存在时以 `--offline --locked` 执行，不联网也不改写锁文件；metadata 失败时按 Cargo.lock 记录的包名与版本在 `CARGO_HOME/registry/src` 下定位已下载源码。crates.io 源码未下载、没有锁文件、cargo 不可用或离线解析失败时退回本地 path 扫描，此时框架内部声明不参与索引，跨 crate 导航、内建配置补全与注入名检查会缺少目标或产生误报。
- 文件图标依赖启动探测写下的缓存：项目打开瞬间先显示默认 TOML 图标，探测完成后重绘项目树与标签；会话中新增依赖需重新探测或重开项目。
- 注入只支持 `Arc<T>` / `Arc<dyn T>` / `Vec<Arc<dyn T>>`，`Option<Arc<T>>`、引用、其他包装类型视为不支持。
- provider 的注册类型取返回值 `Result<T, _>` 的内层 `T`，直接返回 `T` 时取 `T` 本身；其他返回包装不做拆解。
- TOML 补全不处理 serde 重命名与动态 map 键，只补字段名。
- 条件静态近似仅覆盖 `on_missing_type` / `on_missing_trait`；其余条件按未知处理，以候选列表代替单一跳转。

## 8. 测试覆盖

纯函数部分不依赖平台 fixture，使用 JUnit 直接测试：

| 测试 | 覆盖点 |
|------|--------|
| `TomlKeysTest` / `TomlKeyAtCaretTest` | 表头、点分键、引号键、多行字符串、跨行值与光标命中 |
| `CargoPathDependenciesTest` | 依赖/补丁表中的 path 提取 |
| `CargoMetadataTest` | simple-starter 包过滤、manifest → 源码目录、Windows 路径、离线锁定参数、非法 JSON |
| `CargoLockTest` | Cargo.lock 包解析去重、多镜像完整目录选择、半解压目录跳过 |
| `CargoDependencySourcesTest` | workspace 根判定：单 manifest、嵌套 crate、并列 crate、Windows 反斜杠路径 |
| `RustConfigStructsTest` / `RustConfigBindingsTest` | 结构体、字段、类型形状、调用点前缀绑定 |
| `RustConfigPathAtCaretTest` | 属性参数、配置 API、方法/函数参数位置识别 |
| `ConfigCompletionFieldsTest` / `TomlCompletionContextTest` | 表路径字段合并、补全上下文判定 |
| `RustInjectionModelTest` | 组件/提供者/配置注册、位置简写/限定路径属性、trait 实现与 `#[aspect]` 代理、同步直接返回的 provider、注入站点与条件解析、advice 列表/空区间/`Around` 与 `SimpleAspect` 实现及方法偏移、被代理方法生效 advice 与嵌套函数跳过 |
| `InjectionResolverTest` | 各种注入形态、primary、条件退位、未知条件候选、AOP 代理具体类型排除 |
| `InjectionReverseTest` | 正向结果到反向站点的聚合、AOP 代理站点过滤 |
| `InjectNameCandidatesTest` | 按名候选的过滤与排序、AOP 代理具体类型排除 |
| `AdviceResolverTest` | 按切面模式筛选 advice 候选、类型去重排序、按具体类型解析 advice、按 trait 取实现方法偏移与顺序 |

```bash
./gradlew :plugins:core-navigation:test
```

索引、守护高亮、跳转弹窗等 IDE 内行为需在 RustRover 沙箱（`runIde`）中结合示例工程验证。
