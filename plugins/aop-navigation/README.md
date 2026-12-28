# aop-navigation

`aop-navigation` 为 simple-starter 的 AOP 宏提供编辑器内导航、补全与 gutter 图标，并把 `#[aspect]` 相关的注入语义贡献给统一注册表。本插件依赖 `core-navigation` 插件，复用其统一注册表与组件查询，不单独扫描源码。

## 功能说明

### 功能一览

| 功能 | 触发方式 | 效果 |
|------|----------|------|
| AOP advice 导航 | `#[aspect(advice = [...])]` / `#[advise(...)]` 的类型上 `Ctrl+B` | 跳到提供该 advice 类型的组件声明 |
| AOP advice 补全 | advice 列表内键入类型名时 `Ctrl+Space` / 自动弹出 | 按切面 `mode` 补全实现 `Around` / `SimpleAspect` 的组件类型 |
| 被代理方法 advice 实现 | `#[aspect]` impl 内被代理方法行首点击紫色图标 | 跳到该方法的 `Around::around` 或 `SimpleAspect::before/after` 实现 |
| trait 注入解析 | 统一注册表/注入导航自动生效 | `#[aspect]` impl 计入 trait 实现，被代理类型从具体类型注入与按名候选中排除 |

> 支持限定路径类型（如 `aop::GlobalFirstAspect`）；`#[aspect(mode = "simple")]` 与 `#[advise(...)]` 分别按所在列表的 `mode` 解析，默认 `typed`。

### 1. AOP advice 导航与补全

`#[aspect(advice = [...])]` 的类型列表，以及 `#[aspect]` impl 内方法上的 `#[advise(...)]` 参数支持：

- **跳转**：光标停在 advice 类型上按 `Ctrl+B` 跳到提供该类型的组件声明。advice 按具体类型解析，与组件名无关；同类型存在多个注册项时全部列出。
- **补全**：在列表内键入类型名时补全 advice 组件类型。`mode = "simple"` 只列实现 `SimpleAspect` 的组件，默认 `typed` 只列实现 `Around` 的组件。
- 列表为空（如 `#[advise()]`）时同样提供补全候选；方法级 `#[advise]` 继承所在 `#[aspect]` 的 `mode`。

### 2. 被代理方法的 advice 实现跳转

`#[aspect]` 修饰的 `impl` 内，被代理方法的名称行首显示**紫色圆圈箭头图标**：

- 悬停显示生效的 advice 实现：通常为 `类型.方法`，未覆写时显示 `类型 (Trait)`；多个实现时列出数量与前几项；
- 单击跳到 advice 实现；存在多个目标时弹出候选列表；
- 生效的 advice 由 impl 级 `advice = [...]` 与方法级 `#[advise(...)]` 合并去重得到，只保留存在组件注册且源码可见的 advice 类型；
- 强类型切面定位到 `impl Around` 的 `around` 方法；轻量切面定位到 `impl SimpleAspect` 的 `before` / `after` 方法；若类型未覆写对应方法，则退回跳转到 `impl` 声明处的类型名；
- 同一目标按文件与偏移去重，不显示图标的情况包括方法未生效任何已注册 advice，或其实现不在扫描范围内。

### 3. 对注入解析的贡献

`#[aspect]` 修饰的 `impl Trait for Type` 在框架中会生成代理组件，本插件把相关规则提交给统一注册表：

- `impl Trait for Type` 计入 trait 实现，`Arc<dyn Trait>` 可以解析到 `Type` 的组件注册声明；
- `Type` 作为被代理类型被排除在 `Arc<T>` 具体类型注入目标与按名候选之外；
- 未安装或未启用本插件时，统一注册表不包含这两项贡献，core 的注入能力按普通声明处理。

### 4. 安装与使用

依赖关系：本插件通过 `plugin.xml` 声明 `<depends>com.simplestarter.rustrover.core</depends>`，本地安装时**先安装 `simple-starter-core-navigation-0.5.0.zip` 并重启 IDE，再安装 `simple-starter-aop-navigation-0.5.0.zip`**。只使用配置/注入/事件基础能力时无需安装本插件。

```bash
# 单元测试
./gradlew :plugins:aop-navigation:test

# 打包
./gradlew :plugins:aop-navigation:buildPlugin

# 沙箱运行（沙箱会同时装载 core-navigation 依赖）
./gradlew :plugins:aop-navigation:runIde \
  -PrustRoverHome=D:/RustRover/RustRover \
  --args="D:/GitHubProject/test-practice"
```

产物：`plugins/aop-navigation/build/distributions/simple-starter-aop-navigation-0.5.0.zip`。

适用于 RustRover 2026.3（平台 263）。插件只依赖平台模块与 `core-navigation`，不修改 Rust 插件的解析行为。

### 5. 已知限制

- **基于文本解析**：RustRover 未公开 Rust PSI，advice 列表、代理方法与 advice 实现均从源码文本解析；宏展开后才出现的声明不可见。
- **advice 按具体类型解析**：不按组件名匹配；同类型存在多个组件注册时全部列出。
- **被代理方法 advice 图标**：只按源码中可见的 `impl Around / impl SimpleAspect` 定位实现方法；未覆写的方法退回 `impl` 声明处，宏展开或扫描范围外实现的 advice 不产生图标。
- **补全候选**：只列出存在组件注册且实现对应 advice trait 的具体类型，按类型名去重排序。
- **强依赖 core 插件**：未安装或禁用 `core-navigation` 时本插件无法加载；核心插件缺失时不会退化为独立扫描。
- **dumb mode**：平台索引构建期间导航、补全与图标全部暂停，索引完成后自动恢复。

## 实现原理

### 统一注册表扩展

- 本插件实现 core 提供的 `com.simplestarter.rustrover.core.registryFeature` 扩展点，注册 `AdviceRegistryFeature`。`ProjectRegistryService` 读取项目内全部 `RegistryFeature` 实例，随 core 的文件解析与快照构建统一驱动：
  - 单文件解析：`FileRecord.parse` 先调用 `mayHaveData` 判断源码是否可能包含 `aspect` / `advise` / `Around` / `SimpleAspect`，命中后调用 `RustAdviceParser.parse`，只把注册表聚合所需的精简片段 `AdviceRegistryFragment`（`aspectTypes`、`traitImpls`、`adviceImpls`）存入 `FileRecord.features["advice"]`；编辑器专用的 advice 列表与被代理方法由 `AdviceLocalParseService` 按需解析当前文档，不长期保存在 `FileRecord` 中；片段中的 `adviceImpls` 保留实现声明与方法偏移，供按摘要下标解析实现位置；
  - 快照构建：`ProjectRegistry.buildSnapshot` 按文件汇集各文件的 AOP 片段，调用 `AdviceRegistryFeature.buildSnapshot` 聚合为结构化的 `AdviceSnapshot`（`aspectTypes`、`traitImpls`、`adviceTraitImpls`、`adviceImpls` 摘要包含文件路径、类型名、trait 名、方法名集合与同文件 `AdviceImpl` 下标，不含偏移），再通过 `injectionRules` 把 `traitImpls` 与 `excludedConcreteTypes` 合并进统一快照；`AdviceRegistryFeature` 声明快照不依赖偏移并提供不含偏移的结构键，仅位置变化时 core 直接复用旧 `AdviceSnapshot`；
  - 编辑器侧解析：跳转、补全与 gutter 图标通过项目级 `AdviceLocalParseService` 解析当前文档文本，按文件路径、修改戳、长度与文本哈希校验的有限容量 LRU 缓存（最多 16 条）复用结果，不常驻整份源码文本，避免每次高亮/补全都重新解析；
  - 共享服务：`AdviceIndexService` 是项目级查询视图，直接读取 core `ProjectRegistryService` 当前快照中的 AOP 扩展快照与组件注册列表，并按 core 快照对象身份缓存转换结果，同时监听 core 快照失效回调清除自身缓存；查询 advice 实现偏移时按摘要下标从当前 `FileRecord.features["advice"]` 中的 `AdviceImpl` 定位（支持同一文件多个同类型实现），不复用旧偏移。本插件不注册 VFS/Document 监听，也不维护第二份 `FileRecord`。
- `AdviceResolver` 只做纯数据解析：按具体类型匹配组件注册、按切面 `mode` 过滤补全候选，并把 advice trait 映射到 `around` / `before` / `after` 的已实现方法名与偏移。
- 导航与图标使用 core 基础层公开的 `NavigationTarget` 与 `navigationTarget` 生成跳转目标（advice 组件跳转复用 core 的 `navigationTargets`）；图标资源 `/icons/simpleStarterAdvice.svg` 随本插件打包。

### 操作触发与数据更新

| RustRover 操作 | 触发内容 | 数据更新 |
|----------------|----------|----------|
| 打开项目 | core 的启动预热扫描 Rust 源码时通过扩展点调用本插件解析 | core 全量扫描生成 `FileRecord` 时同步写入 `features["advice"]`；本插件首次查询时从 core 快照取出聚合后的 `AdviceSnapshot` |
| 保存、新增、删除、重命名 Rust 文件/目录 | core 服务记录受影响路径，下一次查询重建对应 `FileRecord`；`RegistryFeature` 为动态扩展点 | 被改动文件重新经过 `mayHaveData` 与 `RustAdviceParser.parse`，未改动文件保留原记录；快照重建时重新聚合 AOP 片段与注入规则，结构未变时复用旧 AOP 快照；安装/启用本插件时 core 标记扩展待刷新，下一次 `snapshot()` 刷新扩展列表并重解析全部受跟踪文件；卸载/禁用时 core 同步剥离本扩展的 `FileRecord` 片段与快照缓存并通知 `AdviceIndexService` 清空缓存 |
| 编辑尚未保存的 Rust 文本 | core 的 `DocumentListener` 仅对当前项目跟踪文件标记路径，守护分析或跳转重新查询 | 下一次查询按编辑器当前文本重新解析该文件的精简 advice 片段并替换记录；结构签名未变时复用旧快照，编辑器侧解析由本地缓存复用 |
| 在 advice 列表内补全或跳转 | 通过 `AdviceLocalParseService` 解析当前文档文本，缓存命中时直接复用 | 读取 `AdviceIndexService.snapshot()` 的组件注册与 `adviceTraitImpls`，解析候选或跳转目标，不修改注册表 |
| 被代理方法 gutter 图标刷新 | 行标记提供者通过 `AdviceLocalParseService` 读取当前文件被代理方法 | 按被代理方法合并 impl 级与方法级 advice，从 AOP 扩展快照查 `impl Around / impl SimpleAspect` 摘要，再按摘要下标从当前 `FileRecord` 片段解析方法偏移，不修改注册表 |
| 修改 `Cargo.toml` / `Cargo.lock` 或重新探测依赖 | core 服务核对并刷新依赖源码根与文件记录 | 本插件无独立注册表缓存，下一次查询自动使用 core 更新后的统一快照；本地解析缓存按修改戳、长度与哈希校验，文件改动后自然失效。用户可见文案统一由 `SimpleStarterAopBundle` 消息资源提供 |
| 处于 dumb mode | 跳转、补全、图标直接返回空结果 | 不读取、不构建快照；索引完成后平台重新触发 |
