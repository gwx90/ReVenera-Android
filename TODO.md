# ReVenera 首页模块化与多平台 TODO

**首个插件版本的目标**是在 Android 上从文件安装一个「本周热门」模块，添加两次，分别选用不同漫画源和展示方式。隐藏其中一个，另一个仍可点击进入详情。重启后布局不变，移除所有模块后仍能进入设置、添加模块和恢复默认。

**跨端验收**用同一份模块包、固定数据和操作用例验证各端。相同操作应打开同一本书的同一章节和页码。视觉、手势、窗口布局由客户端决定。Android 可以持续发版，其他端按各自进度接入。

## 技术路线与开发顺序

[开发路线图](./README.md#开发路线图)按里程碑汇总进度。Android 工程保留 Kotlin、Compose、Material 3 Expressive 和阅读器交互。先把可独立测试的业务规则逐项移到 Rust。插件声明数据、语义组件和动作，客户端负责原生渲染、导航及系统权限。首版插件无需自带脚本。

| 顺序 | 交付物 | 启动条件 |
|---|---|---|
| 1 | H1–H3，Android 首页按需加载 | 已完成，保留现有 Kotlin 实现 |
| 2 | P1–P4，模块协议与两个样例。R1–R3，Rust 布局验证 | 已完成，生产切换见[共享核心迁移](#共享核心迁移) |
| 3 | A1–A5，Android 离线安装与多实例 | 已完成，见[首版验收](#复跑-a5-首版验收) |
| 4 | C1–C5，原型与主导航 | C1 和 C3 原型已完成，C2 真机验收暂缓。移动端主导航 C2.1 和 Mac 主导航 C3.1 已接通。Windows C4、C4.1 自动化验收通过，物理键鼠与双屏复查暂缓。Linux 已完成 C5、C5.1 的 x86_64 Wayland 验证 |
| 5 | [F1–F8，逐端实现阅读功能](#客户端功能与验收)。C6 逐端验收 | F1–F3 已接入本地书库和多章节归档。[B1、B2 和 B5 基础测试](#b--按业务逐步共享)已就绪。[F4](./docs/sources.md) 已接入漫画源与账号，[D3](./docs/distribution.md) 已完成渠道初评。[F5](./docs/browse.md) 已接入在线找书、详情与选章阅读。[B3、F6 和 F7](./docs/collections.md) 已接入收藏、追更和离线阅读。[B4、F8](./docs/library-transfer.md) 已支持跨平台书库和手动同步，[B5、C6](./docs/client-coverage.md#b4f8b5c6-验证记录) 已验证指定版本的升级、回退与公开源离线阅读，设备和发行渠道继续分项验收 |
| 6 | S1–S2，可编程扩展 | 仅在有声明式模块无法满足的用例时启动 |

**目前可以验证什么。** 在 [iPhone、iPad](./apple/README.md)、[Mac](./apple/macOS/README.md)、[Windows](./windows/README.md) 和 [Linux](./linux/README.md) 上用自己的书库配置首页，导入 PDF 或多章节漫画，读到指定图片后从首页续读。也可添加 xkcd 搜索期号 `614` 并打开正文，或用[离线样本](./docs/browse.md#离线复查)核对同 ID 作品、分页和跨卷续读。还可[下载下卷并断网重开](./docs/collections.md#试读与离线重开)，通过图片收藏回到原页。用[四页分卷样本](./docs/library-transfer.md#试一份不含个人数据的备份)可以在不同客户端核对恢复后的章节和画面。C2 [真机验收](./apple/README.md#设备验收)暂缓。按 Android 逐项核对的入口与限制见[跨端功能对照表](./docs/client-coverage.md)。

## 共享核心迁移

Rust 1–8 记录已接入的共享规则。[T1–T3](#t1t3-测试整理)整理回归测试，[Rust 7–12](#rust-712-迁移计划)按业务跟踪下一轮迁移。R1–R3 是早期布局验证。B1–B5、F1–F8 仍记录各项功能和兼容性验收。

| 层 | 职责和边界 |
|---|---|
| 共享 Rust 核心 | 接收目录、权限、时间、能力和操作等明确输入，返回领域状态、执行计划和错误。核心负责身份、排序、兼容与冲突处理，存储和网络通过受限接口调用。 |
| 平台适配器 | Android 与 Apple 通过 UniFFI、Windows 通过原生桥、Linux 直接链接同一库。适配旧数据格式和系统文件授权、网络、凭据、WebView、通知、后台额度、图片及 PDF 能力。写入或外部请求只执行一次。 |
| 原生前端 | Android 用 Compose 与 Material 3 Expressive，Apple 用 SwiftUI、Liquid Glass 与 AppKit，Windows 用 WinUI 3 与 Fluent，Linux 用 GTK 4 与 Libadwaita。保留原生导航、布局、手势、辅助技术和渲染。 |

先固化输入、预期结果和旧版样本，再验证核心、桥接和实际客户端调用。对照测试只重放输入，不重复联网或写入用户数据。切换生产路径后删除重复算法，保留旧格式读取与失败恢复。每阶段核对相同输入的业务结果，允许不同的显示密度和交互。

- [x] **Rust 1　首页布局。** 统一注册冲突、默认顺序、隐藏、复制、删除、版本与保存条件。Android 移除旧布局计算、后台对照和切换开关。复跑 14 个固定样例和 10,000 组随机输入，验证升级、全部隐藏、缺失模块重装、独立副本、重启与未来版本防覆盖。
  - [注册与编辑](./ReVenera-Core/src/layout_editor.rs)区分可信内置模块和扩展，按默认序号与 ID 排序。客户端提交能力清单和实例快照，授权仍按实例分别保存。Android 继续读取布局 v1 和本机实例格式 v2，安装后还没放置的包不消耗实例名额。旧布局算法和迁移对照工具已在 T1 清理。
- [x] **Rust 2　书目与阅读。** 统一来源与作品、分组与章节身份，兼容历史标记和不同页码起点。覆盖未读、手选、续读和原章不可用，目录重排、同 ID 分卷、部分下载、已读标记、书签、上下章、自动停止、双页边界和单本／设备／全局逐字段继承。缺少分组时只在完整目录内按唯一 ID 回退。
  - [共享阅读规则](./ReVenera-Core/src/reader.rs)按 UTF-8 字节长度编码二元组并计算 SHA-256，兼容旧记录。精确分卷记录优先。只有 Android 的下载书架允许在原章节不可用时另开已下载章节，并从第一页起读。在线手动上下章限当前分卷，跨卷请从目录选章。自动翻页在章节末尾停止，已有界面的功能范围仍见[各端对照](./docs/client-coverage.md)。
  - [回归用例](./ReVenera-Core/tests/reader.rs)覆盖同源重排、跨源同 ID、分卷歧义、目录不完整、单页封面、奇数尾页和显式关闭偏好。Android 的脚本和历史页码仍从 1 开始，核心统一使用从 0 开始的页索引。
- [x] **Rust 3　首页内容与模块协议。** 分开建模本地和在线推荐，统一来源、过滤、换批、排行并列和缓存失效。共享模块包、清单、版本、授权与动作校验，保留渠道限制。固定日期、种子、数量和批次后结果一致，撤销一个实例的授权立即阻止其旧动作，其他实例不受影响。
- [x] **Rust 4　漫画源与媒体。** 拆分脚本传输、网络与注册信息存储。Android 通过精简绑定接入读取、安装和会话写入规则，保留唯一的 QuickJS-NG JNI 宿主。统一发现、分类、排行、搜索、详情标签、分页、更新、重试、取消、图片请求和缓存键。参见[验收记录](#rust-4-验收记录)。
- [x] **Rust 5　个人书库与离线。** 统一收藏夹、图片定位、阅读后排序、追更冲突、队列调度、断点与归档目录规则。各端按本机存储能力执行发布和清理。见[验收记录](#rust-5-验收记录)。
- [x] **Rust 6　备份与同步。** 各端共用备份校验、预览、匹配、去重、回滚计划、同步范围和 WebDAV 条件写入。旧版数据和原生存储继续由各端读写。见[验收记录](#rust-6-验收记录)。

### T1–T3 测试整理

- [x] **T1　移除迁移期的双实现。** 删除旧 Kotlin 布局算法、独立 Cargo 工具和临时 Gradle 开关。[Rust 布局测试](./ReVenera-Core/tests/layout.rs)和 [Android 注册表](./feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomeLayoutContractTest.kt)读取[同一批样例](./protocol/home/layout-v1-cases.json)。删除前用 14 个固定样例和 10,000 组生成输入核对三条路径，之后 Android 只调用生产绑定，按旧版输出摘要复查生成输入。
- [x] **T2　按行为组织 Android 测试。** 首页、详情、发现、搜索通过 `testImplementation` 复用 [Room、DataStore 和 QuickJS 环境](./testing/source/src/main/kotlin/com/github/gwx90/revenera/testing/source/SourceTestEnvironment.kt)。首页 65 条、追更 87 条、阅读器 63 条、导航 39 条按功能拆为 26 个测试类。共享准备与释放逻辑，每条用例独立初始化。
- [x] **T3　把共享规则的边界测试放在 Rust。** 核心测试覆盖布局容错和容量、[推荐换批](./ReVenera-Core/tests/home.rs)、[去重与数量上限](./ReVenera-Core/tests/rules.rs)、[多图与页码映射](./ReVenera-Core/tests/reader.rs)。客户端验证参数和返回值转换、持久化、授权与实际交互。保留旧库升级、备份恢复、进度、收藏顺序及历史缺陷回归。见[贡献指南](./CONTRIBUTING.md)与[持续集成](./.github/workflows/shared-core.yml)。

#### T1–T3 验收记录

基于 [`b84399b`](https://github.com/gwx90/ReVenera-Android/tree/b84399b) 在 Linux 主机验证。本轮调整测试与构建检查，原有业务入口保持不变。

- **测试规模**　四个原测试类的 254 个方法逐一对应到新的 JUnit 报告，每条各运行一次。拆分涉及的最长文件从 2,535 行降到 527 行。Kotlin 文件合计净增 421 行，其中 `import` 净增 467 行。共享了初始化和清理代码，移除了旧布局算法与临时工具，保留跨端回归。
- **共享核心**　最小入门命令通过 29 项，精简 `ffi` 构建通过 79 项，`ffi,shelf` 构建通过 169 项。另行通过 4,096 页 CBZ 内存测试和公开源 xkcd 联网测试。格式检查和 Clippy 通过。各组合有重叠，分开计数。
- **Android**　库和 FOSS 应用共 1,312 项单测通过，零跳过。另行复查 A3 客户端兼容 4 项、模块存储 14 项与布局迁移 10 项。重放 10,000 组首页和 1,000 轮内容输入，摘要均与迁移前一致。四个功能模块的测试依赖包含 `:testing:source`，FOSS 和 FCM 的 Debug、Release 运行时依赖均不包含它。AAR 及两种版本的 ARM64、x86_64 四个调试 APK 通过绑定检查，APK 的 DEX 中未发现测试环境类。紧凑和宽屏首页均生成了验收截图。
- **其他客户端**　Linux 客户端 52 项测试通过。Swift 主机测试和 Windows C# 数据层与原生桥接检查通过。三组客户端各自通过 13 个首页场景。Python 兼容性、协议、脚本和 Apple 工具共 75 项通过。本轮未复测设备和桌面界面，已知数据缺口仍按下列计划跟踪。

### Rust 7–12 迁移计划

以 [`b84399b`](https://github.com/gwx90/ReVenera-Android/tree/b84399b) 为核对起点。Android 使用精简 `ffi` 构建，仍有自己的脚本宿主、存储和归档读取路径。Apple 使用 `ffi,shelf`，Windows 与 Linux 使用 `shelf`。Linux 客户端里的独有规则也要迁入共享库。逐项对齐 Android 已验证的行为，其他端已有的多章节进度、PDF 等能力也要反向核对。

- [x] **Rust 7 · P0　历史、阅读进度与恢复。** 同书各卷各章独立保存页码，历史与首页按每书最近一次阅读展示。统一已读合并、目录匹配、私密阅读和删除规则。[验收记录](#rust-7-验收记录) · [复跑方法](#复跑-rust-7)
  - 旧备份只恢复书名的反馈仍待确认文件格式。无法用跨平台 JSON 的双章缺陷解释所有旧备份。
  - Android 模拟器与 Windows 已验证升级和带书库副本回退。真机、系统权限和其他安装包组合继续在 C6 和 Rust 12 验收。
- [x] **Rust 8 · P0　漫画源、账号与找书。** 共用脚本能力、语言和动态设置、会话、列表解析、标签、链接和编号识别、聚合搜索、分类、排行、历史与屏蔽规则。保留各端的原生界面、脚本回调、凭据和系统网络适配。[验收记录](#rust-8-验收记录) · [复跑方法](#复跑-rust-8)
- [ ] **Rust 9 · P1　详情、互动、收藏与追更。** 按来源能力统一评论、回复、章末评论、点赞、投票、评分、网络收藏、图片收藏统计与筛选、追更订阅和推送去重。客户端保留编辑器、通知授权、系统调度和推送服务。
  - 以跨源同编号、同章不同卷和失效会话核对目标。模拟重试、撤销和重复通知，一次用户操作至多产生一次有效写入，撤销后不再投递。核实收藏面板、卡片状态和本地优先等设置的实际效果。
- [ ] **Rust 10 · P1　阅读器、图片与首页模块。** 统一在线和本地的阅读模式、自动翻页、首屏单图、横竖屏每屏图片数、预加载与图片处理策略，补齐 Apple 在线阅读。按[渠道限制](./docs/distribution.md)接入签名模块的安装、升级、停用、撤权和卸载。
  - 旋转、调整窗口、分屏和重启后仍定位到同一原图，自动翻页不越章。校验副本授权隔离、升级失败回滚和卸载重装。受限渠道要能解释哪些操作不可用。
- [ ] **Rust 11 · P1　下载、本地书库与数据传输。** 统一排队、并发、断点、发布与清理，整库重建、归档和 PDF 读取、CBZ／EPUB／PDF 导出、EhViewer 与 `.venera`、`.picadata` 旧数据转换、图片文件、WebDAV 冲突处理和自动同步计划。文件许可、后台额度和网络执行由系统适配器提供。
  - 同一套脱敏旧库和离线样本在六端导入、重启、再导出后逐项核对。覆盖在线图片收藏的独立文件、断网、进程中断、空间不足、远端冲突和回退。失败不发布半本书，重试不重复写入。
- [ ] **Rust 12 · P2　清理与六端发行验收。** 按[跨端功能对照表](./docs/client-coverage.md)追踪 Android、iOS、iPadOS、macOS、Windows、Linux 的生产入口，检查残留规则、旧开关与重复测试。逐项确认列表翻页、启动时检查更新等设置从保存到生效的行为。验证安装、升级、回退、离线重开、原生导航、键盘与辅助技术。
  - 每项分别记录共享规则、客户端接入和设备或发行包的证据。区分模拟器、真机、桌面会话与受限渠道。暂缓或缺少环境的项目保留未勾选状态。

每阶段先补复现用例和可比较的结果，随后接通六端实际入口并验证旧数据，最后删除对应旧算法与临时对照。一次写入只由一个实现执行。界面布局、交互、渲染及系统权限继续由各端实现。

### Rust 8 验收记录

**复现。** 在[上一版](https://github.com/gwx90/ReVenera-Android/tree/ad98a56)重放[同一离线源](./protocol/source/v1/browse.js)，英语界面收到「宽屏」和「题材 · 海洋」，也没有按原始编号直达的能力声明。旧版 Android 会读出空白、重复词和链接。Linux 在第 25 条开始丢弃较旧的有效搜索，Windows 上限为 30 条。

- **搜索与隐私**　[历史规则](./ReVenera-Core/src/source_input.rs)沿用 Android 和 Apple 的 50 条上限。按最近使用顺序去掉首尾空白和完全重复的词，区分大小写。过滤空词、链接、控制字符和超过 256 个 Unicode 标量的词。保留旧库中仍存在的有效记录。删除、清空和重启均走同一规则。私密阅读期间不新增。多源或私密模式下，未提交的关键词只查本地词库。
- **脚本与账号**　两种宿主共用[能力与内容识别](./ReVenera-Core/src/source_content.rs)、[动态设置和筛选](./ReVenera-Core/src/source_forms.rs)。缺少方法时禁用对应操作。换号失败保留原会话。换号成功、注销、过期或修改源设置后，旧查询不能继续翻页。密码会话自动续登最多一次。脚本回调留在原虚拟机，账号输入、WebView 和密钥存储留在平台。
- **找书与标签**　按来源和原始 ID 区分作品，先检查链接主机。来源失败时可单独重试。按[屏蔽前的完整页面](./ReVenera-Core/src/source_browse.rs)判断能否继续翻页。分类的原始参数、排行周期和同名标签的命名空间在翻译后保持不变。[简繁词典](./ReVenera-Core/src/tags.rs)按源声明启用。源给出建议时优先使用，只有点选才调用自定义补全。
- **客户端**　Android 在 Compose 页面使用精简的 Rust 绑定，保留一份 QuickJS-NG JNI。iPhone、iPad 和 Mac 共用 [SwiftUI 搜索](./apple/Shared/Sources/BrowseSearch.swift)。[Windows](./windows/App/Browse.cs) 使用 WinUI 控件，[Linux](./linux/src/ui/sources/) 使用 GTK 和 Adwaita。各端都保留原有书库与账户存储。
- **共享测试**　`ffi,shelf` 离线测试 199 项通过，Android 精简 `ffi` 100 项通过。格式和 Clippy 全目标通过。兼容性、首页协议和构建脚本共 65 项通过。单独运行 [xkcd 联网检查](./docs/sources.md#复查命令)，从第 614 期的搜索结果取得详情、章节和正文图片。
- **Android**　Linux 上复用宿主版 Rust 绑定和 QuickJS-NG，运行 `verifyShiftLeft` 及相关 8 个模块的 392 项单测，零跳过。覆盖动态分类、回调释放、登录续期与换号、搜索历史、译名屏蔽和整页隐藏后加载更多。
- **[共享构建](https://github.com/gwx90/ReVenera-Android/actions/runs/53330081401)**　Linux 和 Windows 的 Rust 测试通过。Android 通过 A3 升级检查、库与 FOSS 应用全量单测，两个调试包的 arm64-v8a 和 x86_64 都包含共享核心与 JNA。Swift 通过 38 条漫画源请求，完成 iOS 设备与模拟器框架链接。
- **Windows**　Rust 桥 9 项和 .NET Checks 通过。安装验收工具未设置界面语言时，严格编译曾报 CS0649。[补上默认值](https://github.com/gwx90/ReVenera-Android/commit/cbfeb98db78005f583fe471cd1447b7230644a4d)后，[x64](https://github.com/gwx90/ReVenera-Android/actions/runs/53330081370/job/165158326739) 和 [ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53330081370/job/165158327029) 均通过原生窗口、高对比度、安装、升级、回退、xkcd 第 614 期下载及离线重开。
- **Linux**　默认和限制外部脚本两种配置各 59 项通过。独立 Sway 会话累计通过 62 项 [GTK 实窗检查](./linux/tests/wayland.py)，包含搜索与切换账号 18 项、来源和设置 13 项、找书与首页 31 项。
- **iPhone 和 iPad**　[公共界面任务](https://github.com/gwx90/ReVenera-Android/actions/runs/53328675389)排队 15 分钟后取消，未执行用例。改用本地 Xcode 27.3 的两台独立模拟器验收 [15fb827](https://github.com/gwx90/ReVenera-Android/tree/15fb827)，每台各通过 20 项。新增的[按编号直达测试](./apple/Tests/UI/ReaderUITests.swift)输入 `007` 后，核对来源、详情标题和阅读入口。两份日志均出现线程优先级等待警告，未引起断言失败。
- **macOS**　在 macOS 27.3.1 本地直接运行调试版应用。[原生窗口验收](./apple/macOS/review.py)的首页和阅读两组均通过，记录 20 个画面。核对在线发现、详情、混合来源和离线书库，验证前台快捷键、双窗口焦点以及 PDF、文件夹和 JSON 面板的取消操作。
- **验证范围**　[离线样例](./docs/browse.md#离线复查)使用虚构账号和保留域名。登录过期、同名标签和分页可重复验证。外部脚本仍受[渠道](./docs/distribution.md)限制。真实第三方站点的登录风控、真机与辅助技术继续在 C6、Rust 12 核对。评论写入、评分、收藏和追更归 Rust 9。

#### 复跑 Rust 8

在仓库根目录运行以下命令。两个特性组合覆盖范围重叠。Apple 和 Windows 的验收入口分别见 [SourceShelf](./apple/Tests/SourceShelf/main.swift) 和 [BrowseChecks](./windows/Checks/BrowseChecks.cs)。Linux 可按 [Wayland 步骤](./linux/README.md#验收)运行 `REVENERA_SEARCH_ONLY=1` 和 `REVENERA_BROWSE_ONLY=1`。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --no-default-features --features ffi
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf
./gradlew verifyShiftLeft :core:common:testDebugUnitTest :core:datastore:testDebugUnitTest :core:jsengine:testDebugUnitTest :core:model:testDebugUnitTest :feature:details:testDebugUnitTest :feature:sources:testDebugUnitTest :feature:explore:testDebugUnitTest :feature:search:testDebugUnitTest
```

### Rust 7 验收记录

**复现与修复。** 在 [迁移前版本](https://github.com/gwx90/ReVenera-Android/tree/241a69f) 导入同书两章，Android 恢复计划只留下 1 条。Linux 预览 2 条、跳过 0 条，写入、重开后再导出只有 1 条。[公共样本](./protocol/library/v1/multi-chapter.json)让上卷和下卷都使用 `e/2`。修复后重新打开并导出仍有 2 条，最近位置是下卷第 2 页，选上卷则读第 1 页。

- **共享核心**　[历史规则](./ReVenera-Core/src/history.rs)按来源、作品、卷章合并，返回每章进度和每书最近条目。设备校时后也优先保留本次写入的页码。私密阅读不移动原位置，删除阅读记录会清除同源同书各章进度。[目录匹配](./ReVenera-Core/src/reader.rs)优先使用卷名和章节 ID，旧版无分组标识只在完整目录中唯一命中时回退。缺章保留原位置，不能把页码借给另一卷。
- **Android**　Room v4 保留 `history` 当前章，增加可选卷名和关联的 `chapter_progress` 表。旧库和原生备份仍能读取。跨平台导入遇到纯摘要时先保留，取得完整目录后再匹配。详见[数据库迁移](./core/database/src/test/kotlin/com/github/gwx90/revenera/core/database/MigrationSearchTest.kt)和[备份测试](./core/storage/src/test/kotlin/com/github/gwx90/revenera/core/storage/PortableBackupTest.kt)。
- **Linux**　[旧 JSON 的每书记录](./linux/src/browse.rs)继续保存最近阅读，其他章按序另存。旧编号转成通用标识时保留原阅读时间，避免把已导入的新页码换回旧值。[书库测试](./linux/src/library/backup.rs)覆盖提交、重开、手动选章、离线目录重排与再次导出。
- **Apple 与 Windows**　[Swift 共用模型](./apple/Shared/Sources/BrowseModels.swift)和 [WinUI 数据层](./windows/Core/History.cs)把在线阅读加入最近列表。仅凭摘要不能反推作品编号，需从已知书目或对应来源的详情中匹配。打开私密阅读后，已有位置保留在本机。
- **备份与同步**　[交换格式](./protocol/library/v1/README.md)继续使用 v1。跨平台备份中的独立文件仍按全书页序和页键恢复。漫画源及其离线章节按卷章恢复。缺少任一原章时，[WebDAV 测试](./ReVenera-Core/src/shelf/tests/dav.rs)要求发送请求前就拒绝覆盖。只存旧序号或额外已读标记时，接收端会提示无法完整移植的书目数。

**本轮验证**

- 共享核心在 Rust 1.89 下，Android 精简构建 88 项通过，完整构建 180 项通过。两种构建均通过 Clippy。公网 xkcd 和大归档内存测试需单独启用，本轮未运行。
- Android 运行完整单测任务，按各模块最新的 XML 汇总 1,335 项，无失败和跳过。检查 291 个文件无违规。[阅读器](./feature/reader/src/test/kotlin/com/github/gwx90/revenera/feature/reader/ReaderProgressTest.kt)覆盖分卷重排、离线同号章节、私密选章、晚到的翻页和书库重开。首页图标与阅读器画布测试曾因虚拟时钟快于后台读写而超时，改为等待设置就绪并让解码线程在两帧之间运行，原断言均通过。
- [跨端往返](./compatibility/library-exchange.sh)通过。Android 导出，Windows 数据层导入并再导出，最后在全新的 Android Room 库恢复。上下卷进度分别回到第 1、2 页，改名的本地漫画仍指向原归档第 4 页。两条收藏与一个暂停的下载计划一并保留。
- Android 两种架构的 FOSS Debug APK 和测试 APK 已构建。签名与包名、16 KiB 对齐、arm64-v8a 和 x86_64 原生库及 [Rust 桥接](./scripts/android_bridge.py)检查通过。[调试包回退](./compatibility/library-emulator.sh)要求旧版与升级前的停机副本配对。
- Linux 通过 56 项单测、13 项首页协议检查、格式检查和 Clippy。独立 Sway 会话中的 [GTK 实窗脚本](./linux/tests/wayland.py)通过 12 项历史、5 项缺章与 12 项备份检查。移除来源后重启，已下载的下卷仍从第 2 页打开。
- 在 Linux 上运行 Apple 的 Swift 数据层和 Windows 的 .NET 检查程序，验证两章导入、重启、重新导出、离线定位、私密模式和清除历史。Windows 原生桥接 9 项通过。WinUI 的 C# 界面代码完成 Debug、Release 交叉编译。

**[主分支 3780b20](https://github.com/gwx90/ReVenera-Android/commit/3780b202181467aef4efa8a7d0872593aee413f4) 的平台验收**

- [共享核心兼容性](https://github.com/gwx90/ReVenera-Android/actions/runs/53310231196)通过 Ubuntu、Windows、Linux 原生客户端及 Apple 设备和模拟器框架检查。[Android 构建](https://github.com/gwx90/ReVenera-Android/actions/runs/53310231196/job/165095509289)另通过 28 项 A3 兼容检查、完整单测任务及双架构打包验证。
- [Android 13 模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53310281415/job/165095664716)通过正式版覆盖检查。另用独立调试包从 `b2a8baa` 升级，合并前保持第一话第 1 页，恢复并重启后由首页打开第二话第 2 页。带升级前停机副本回退到旧版，再切回新版副本，分别回到各自的页码。五次检查使用不同应用进程。
- [iPhone 模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53310231111/job/165095509435)通过 19 项界面测试。覆盖退出重启后从首页和历史续读、手选另一卷、移除来源后离线重开、备份恢复到第二个书库及 PDF 进度。
- iPad 在 Xcode 27.3 的全新模拟器上通过全部 19 项。[跨卷续读用例](./apple/Tests/UI/ReaderUITests.swift)重启后从首页回到下卷第 2 页，手动切回上卷后仍在该卷第 2 页，再从历史和详情打开都回到上卷。[托管环境首轮](https://github.com/gwx90/ReVenera-Android/actions/runs/53310231111/job/165095509500)有 7 项在 XCTest 启动应用时获取后台断言超时。同一提交[复跑](https://github.com/gwx90/ReVenera-Android/actions/runs/53310231111/job/165118923658)通过 19 项。
- [macOS](https://github.com/gwx90/ReVenera-Android/actions/runs/53310231111/job/165095509145)通过两种构建配置和原生窗口检查，重开书库后核对阅读页与星标。
- Windows [x64](https://github.com/gwx90/ReVenera-Android/actions/runs/53310231146/job/165095509822) 和 [ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53310231146/job/165095509463) 通过原生窗口、安装、升级与带副本回退检查。安装版从收藏和本地书架断网重开，联网后核对图像摘要相同。卸载保留原 PDF 和阅读记录。

**待复查的兼容性问题**

- [ ] 在 Intel Mac 和 Xcode 16.4 上复查模拟器启动。额外的两项检查均在 35 分钟后超时。[iPhone](https://github.com/gwx90/ReVenera-Android/actions/runs/53315830117/job/165113081355) 停在系统启动阶段的 `Waiting on System App`，尚未运行用例。[iPad](https://github.com/gwx90/ReVenera-Android/actions/runs/53315830117/job/165113081064) 录屏显示白屏后返回系统桌面，跨卷用例未进入阅读器。需先查明应用启动失败原因，再核对页码。

#### 复跑 Rust 7

先用同一份样本检查精简核心和完整书库，再按[跨端操作步骤](./docs/client-coverage.md#分章续读)核对客户端实际存储。以下命令从仓库根目录运行。往返脚本需要 Linux 下的 Android 构建环境和 .NET 10。

```sh
(cd ReVenera-Core && cargo test --locked --no-default-features --features ffi && cargo test --locked --features ffi,shelf)
python3 -B -m unittest discover -s compatibility
./gradlew :core:database:testDebugUnitTest :core:storage:testDebugUnitTest :feature:reader:testDebugUnitTest :feature:details:testDebugUnitTest
cargo test --locked --manifest-path linux/Cargo.toml
apple/verify.sh
python3 -B ReVenera-Core/build_swift.py --shelf
apple/test-sources.sh
compatibility/library-exchange.sh --max-workers=2
```

### Rust 6 验收记录

- **选择与确认**　[共享计划](./ReVenera-Core/src/backup.rs)先校验整份文件，再选择阅读记录、收藏夹与收藏、图片、按章下载计划和偏好。预览列出跳过的项目，同一文件可以重复合并。确认时重新核对范围、内容、当前书库和对应的文件副本。各端使用 Material 3、SwiftUI、WinUI 3 和 Adwaita 原生设置与确认界面。
- **定位原页**　[副本和页码测试](./ReVenera-Core/tests/backup_match.rs)覆盖同名异书、改名、多份相同副本、仅导入收藏、归档重排和缺页。只有唯一匹配的副本才能接收进度。Android 的独立 ZIP 和 CBZ 可单独迁移本地图片书签，保留原图所在章和页，不移动阅读进度。在线图片副本仍只在 Apple、Windows 和 Linux 间交换。
- **旧备份与回滚**　[历史格式规则](./ReVenera-Core/src/legacy.rs)区分缺少进度与明确读到第一页。旧版只有书名时保留同源同书原进度，不向其他来源借用位置。[Android 恢复测试](./core/storage/src/test/kotlin/com/github/gwx90/revenera/core/storage/LegacyRecoveryTest.kt)复查分组、页码越界、发布失败、重启和旧恢复日志。先在迁移前版本复现四项失败，再以同一组测试复测。Rust 6 当时沿用 Room v3、DataStore、原生备份与[书库交换 v1](./protocol/library/v1/README.md)，本阶段无需转换已有数据库。
- **手动同步**　[覆盖检查](./ReVenera-Core/src/sync.rs)核对实际导出是否仍包含刚合并的进度、图片、收藏和章节计划。首次上传只新建，替换已有文件需先完整合并，并使用强 ETag 尝试一次条件写入。[冲突测试](./ReVenera-Core/src/shelf/tests/dav.rs)覆盖改换目标、范围变化、记录丢失、取消、并发请求和远端版本改变。个人 WebDAV 服务与真机复查留在 C6。

#### Rust 6 各端验证

- **[共享核心](https://github.com/gwx90/ReVenera-Android/actions/runs/53287064726)**　完整构建通过 166 项测试，Android 精简绑定通过 76 项。格式和两套 Clippy 检查通过，另跑了公开 xkcd 联网、4,096 页 CBZ、64 项脚本与兼容性检查和 10 项 Apple 工具测试。两种构建都覆盖[旧版可空字段、格式与范围](./ReVenera-Core/tests/backup.rs)以及[条件请求与覆盖检查](./ReVenera-Core/tests/sync.rs)。
- **Linux**　52 项单测、Clippy 和受限构建通过。独立 Sway 会话[执行 15 项检查](./linux/tests/wayland.py)，确认取消无写入，改名归档显示第 4 页，在线下卷 `e/2` 恢复到第 2 页。移除漫画源并重启后已下载章节仍可读。将本地进度改到第 3 页再导出，空书库能重新打开第 3 页。
- **Android**　[跨平台书库](./core/storage/src/test/kotlin/com/github/gwx90/revenera/core/storage/PortableBackupTest.kt)和旧版恢复分别通过 13、7 项测试。核对只有收藏、仅恢复本地图片书签、预览后替换文件、设备选项保留，以及原件改名后的实际页图。
- **Android 构建**　Mac 临时检出 FOSS 全量单测 1,312 项通过，零跳过。Linux 分模块复跑 541 项，检查 FOSS 和 FCM 的 arm64-v8a、x86_64 调试包与测试 APK。这两轮有重叠，分别计数。[未签名发布构建](./scripts/build-release.sh)覆盖两个版本、两套图标与两种架构，8 个 APK 全部通过 R8 后绑定、FOSS 依赖、16 KiB 对齐及校验和检查。
- **[Android 13 模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53287071688/job/165022845093)**　验证已发布包的覆盖安装。另从 `b2a8baa` 升级到 `5109b80`，在设置中关闭阅读记录，核对本地与在线进度预览均为 0，取消后仍在原页。重新开启并确认合并，冷启动、回退旧版和再次升级均回到第 2 话第 2 页。
- **iPhone 和 [iPad 模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53287064665/job/165022820066)**　各 19 项界面测试全部通过。[第二书库恢复](./apple/Tests/UI/ReaderUITests.swift)确认原生预览、合并、重新启动和从首页回到卷二第 10 话第 1 页。这个用例在导出前保存的是全书第 3 页。
- **Apple 模拟器联网与回退**　[iPad](https://github.com/gwx90/ReVenera-Android/actions/runs/53287119784/job/165023000259) 和 iPhone 的公开源断网重启、重连、旧版安装、升级和回退均通过。GitHub 托管的 iPhone 扩展验收未分配到机器，改用自托管 Mac 的临时模拟器执行同一提交的界面、联网和[升级检查](./apple/test-upgrade.sh)，完成后删除临时书库和构建。
- **[macOS 原生窗口](https://github.com/gwx90/ReVenera-Android/actions/runs/53287064665/job/165022819640)**　Debug、Release 和 Swift 书库检查通过。验证隔离书库间的改名匹配、暂停计划、过期预览、PDF 历史回滚和恢复到第 2 页。[联网及跨版本复查](https://github.com/gwx90/ReVenera-Android/actions/runs/53287119784/job/165023000504)核对 xkcd 离线与重连，旧版、升级和回退均保留收藏并恢复正确的分卷、章节和页码。
- **[Android → Windows → Android 往返](./compatibility/library-exchange.sh)**　在 Linux 上用 Android 的 Room、DataStore 与 Windows 的 .NET 书库适配器交换实际导出的文件。每次从空书库加入改名的分卷归档后恢复，核对卷二第 10 话第 2 页的画面、在线下卷 `e/2` 第 2 页、两条收藏和暂停的下载计划。返回 Android 后重复合并没有新增重复项。
- **Windows 书库适配器**　Linux x64 上运行 [Windows .NET 10 检查](./windows/Checks/BackupChecks.cs)与原生桥，核对旧版可空偏好、关闭单类传输、预览过期、文件变化和失败回退。
- **Windows [x64](https://github.com/gwx90/ReVenera-Android/actions/runs/53287064671/job/165022819792) 和 [ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53287064671/job/165022820044)**　两个架构都通过了书库合并、高对比度、安装、升级和回退。断网后退出已安装的 Release，再从首页打开 CBZ，核对全书第 4 页字节一致。移除来源后仍可从收藏和本地书库打开已下载的 xkcd。

### 复跑 Rust 6

在仓库根目录执行。跨端往返需要 Linux、Android 构建环境、Rust、.NET 10 和 Python。测试只使用[公开样本](./protocol/library/v1/reading.json)与临时书库。Linux 窗口测试另需 [GTK 和 Wayland 测试环境](./linux/README.md#验收)。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --no-default-features --features ffi
./gradlew :core:storage:testDebugUnitTest :core:datastore:testDebugUnitTest :feature:settings:testDebugUnitTest
compatibility/library-exchange.sh
cargo build --locked --manifest-path linux/Cargo.toml
REVENERA_F8_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/debug/revenera"
REVENERA_POSITION_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/debug/revenera"
```

操作步骤与各端支持范围见[换设备指南](./docs/library-transfer.md)。

### Rust 5 验收记录

- **收藏与追更**　[共享规则](./ReVenera-Core/src/favorites.rs)处理文件夹重名、批量去重、新增和阅读后的位置、章节定位及更新日期。翻页、换章、恢复同一次阅读都不重复移动。取消追更或删除后重新收藏，晚到的旧请求不能改动新记录。Rust 5 当时保持 Room v3，沿用原书库和备份格式。
- **图片收藏**　两卷可以各有编号为 `1` 的第 7 页。Android 在原有图片收藏中保留分卷信息，旧记录缺少分组时按唯一编号或已有序号定位。其他端同时验证在线图片引用、来源、作品、分组、章节与页码。[回归用例](./ReVenera-Core/src/shelf/tests/favorites.rs)覆盖错页、错卷和重复阅读。
- **队列**　[优先级与状态转换](./ReVenera-Core/src/downloads.rs)区分排队、暂停、失败和完成。重试先校验已提交的页和图片列表。暂停、取消及重新开始后，旧请求无权发布。队列调序不改变离线目录。[断点测试](./ReVenera-Core/tests/downloads.rs)包含同长度损坏、运行中缺页和重启。
- **分章与整包**　[目录规则](./ReVenera-Core/src/archive.rs)按自然顺序排列页，保留封面、分章边界与原始路径。SwiftUI、WinUI 和 Adwaita 增加整包选择与字节进度。[整包测试](./ReVenera-Core/src/shelf/tests/archives.rs)用本地响应覆盖强 ETag 续传、版本变化、错误偏移、截断、撤销、修复单章和移除源后离线重开。所有页面通过验证后才发布。实际第三方整包地址与真机后台时限留在 C6。
- **大归档**　Linux 独立测试进程生成 403,257,110 字节 CBZ，64 章各 64 页，校验全部图片、按路径续读并读取末页。复测时进程峰值常驻内存为 13,340 KiB，含生成样本的开销。此数值只反映该归档和测试进程，不代表原生窗口或其他图片尺寸的内存上限。

#### Rust 5 各端验证

[共享实现和 Android](https://github.com/gwx90/ReVenera-Android/commit/677f22418b7c437736788cd66ac5b7e83e178348)保留 v3 数据结构。后续分别补齐了 [Windows 同名分章测试的起始页标记](https://github.com/gwx90/ReVenera-Android/commit/da3d729cddca94ca0284b1b496e8763e1e0893eb)和 [Apple 作品详情的整包能力字段](https://github.com/gwx90/ReVenera-Android/commit/7ac71fe6359654f077e62515ba074d0a53ea5e2e)。

- **[核心与传输](https://github.com/gwx90/ReVenera-Android/actions/runs/53275648406)**　Linux 完整构建 144 项、精简绑定 59 项通过，另跑公开 xkcd 联网测试、格式检查、Clippy 和 64 项协议及脚本检查。用本地 HTTPS 服务提供 12,588,624 字节的四页 CBZ，发送 5 MiB 后断开。重开书库从 4 MiB 处请求后续字节。关闭服务、移除来源、重启后，四页 PNG 均与原件逐字节一致，未留下压缩块。
- **Android**　Mac 上的 FOSS 全量单测 1,302 项全部通过，零跳过。Linux 针对个人书库、追更、详情、首页、阅读和绑定复查 710 项。FOSS 和 FCM 的 arm64-v8a、x86_64 四个调试包均有 43 个绑定类、JNA 和 59 个 Rust 导出函数。[绑定对照](https://github.com/gwx90/ReVenera-Android/actions/runs/53275648406/job/164986324576)另核对 14 组布局样例和 10,000 组随机输入。
- **[Android 发布构建](./scripts/build-release.sh)**　FOSS 和 FCM 各构建两套图标、两种架构，共 8 个未签名 APK。通过 R8 优化后的绑定、图标、依赖和 SHA-256 检查。核对 72 个包内动态库和对应的未剥离文件，ZIP 与 ELF 均满足 16 KiB 对齐要求。未发布新版本。
- **Android 13**　[覆盖安装与回退](https://github.com/gwx90/ReVenera-Android/actions/runs/53274666393)验证恢复、冷启动续读、回退和再次升级。[布局与阅读规则升级](https://github.com/gwx90/ReVenera-Android/actions/runs/53274663841)复查实例权限、分卷续读和离线来源隔离。[联网模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53274661194)搜索、阅读、收藏并下载 xkcd 第 614 期，清缓存、断网冷启动后从收藏和本地打开，再联网续读。
- **Android 数据兼容**　用原有 v3 数据库验证新旧收藏共存、同秒取消后重加、全文检索和重新打开。用原生 `.venera` 文件复查同编号分卷图片往返，旧追更结果不能覆盖恢复后的记录。
- **Linux**　51 项单测、Clippy 和受限构建检查通过。在独立 Sway 会话中执行 26 项收藏与离线检查、7 项整包检查。用键盘在分章与整包之间切换，验证仅整包源、拒绝无效地址、列表加载失败回退分章，清缓存和移除来源后重启仍回到原页。用 [Debian 安装包](./linux/README.md#b5-和-c6-复查)通过 19 项隔离安装检查。清缓存、移除漫画源并断网重启后，xkcd 第 614 期离线页与在线原图逐像素一致。卸载后保留用户书库。另通过 9 项升级与回退检查。从 `b2a8baa` 的 preview2 覆盖升级到 preview3 后，原下载回到下卷第 2 页。回退时同步恢复旧版数据快照。
- **[iPhone](https://github.com/gwx90/ReVenera-Android/actions/runs/53275648482/job/164986324388) 与 [iPad](https://github.com/gwx90/ReVenera-Android/actions/runs/53275648482/job/164986324664)**　模拟器各通过 19 项界面测试。确认原生下载方式选择器出现后，按章下载《风眼》。清除缓存并离线重启，从下载页读到下卷第 2 页，收藏图片后翻回第 1 页，再从图片收藏准确打开第 2 页。真机测试暂缓。
- **Apple 模拟器联网与回退**　[iPhone](https://github.com/gwx90/ReVenera-Android/actions/runs/53276522363/job/164989161929) 和 [iPad](https://github.com/gwx90/ReVenera-Android/actions/runs/53276522363/job/164989161855) 在不含内置样本的构建中下载 xkcd 第 614 期。清除缓存、离线重启后，从收藏和下载打开原页，重连后仍可续读。两台模拟器另用[旧版覆盖测试](./apple/Tests/Upgrade/ReaderUITests.swift)验证实际页码。旧版读到第 3 页，升级后从第 3 页继续，翻到第 4 页后冷启动和回退旧版都停在第 4 页。
- **[Mac](https://github.com/gwx90/ReVenera-Android/actions/runs/53275648482/job/164986324625)**　Debug、Release 和 Swift 绑定通过。原生窗口留存 20 张截图，覆盖下载管理、续读、窄窗口、书库和恢复。绑定另测整包选项、入队、暂停和取消。[联网和升级专项](https://github.com/gwx90/ReVenera-Android/actions/runs/53276522363/job/164989161564)在独立书库中验证公网、离线、重连及旧版升级与回退。
- **Windows [x64](https://github.com/gwx90/ReVenera-Android/actions/runs/53275223109/job/164984999808) 与 [ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53275223109/job/164984999593)**　WinUI 实窗检查收藏、追更、图片定位、无源离线阅读和高对比度。两种架构均完成旧版安装、升级、回退和恢复。清除缓存后，从收藏和本地打开已下载的 xkcd 第 614 期，重连后图片摘要一致。在 Linux x64 另用 .NET 10 调用 Rust 动态库，验证整包选项、入队、暂停、恢复和取消，通过 13 个首页回放场景。

### 复跑 Rust 5

从仓库根目录运行。第二条在 Linux 生成约 385 MiB 的临时归档，结束后自动删除。Android 需要 SDK、NDK、CMake 和 JDK。各端入口见[收藏与离线阅读](./docs/collections.md)。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf --test comics large_archive_peak_rss -- --ignored --nocapture
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --no-default-features --features ffi
scripts/verify-rustbridge.sh
```

Linux 在安装 [GTK 与 Wayland 测试依赖](./linux/README.md#验收)后，使用默认构建目录执行以下检查。

```sh
cargo build --locked --manifest-path linux/Cargo.toml
REVENERA_COLLECTION_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/debug/revenera"
REVENERA_ARCHIVE_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/debug/revenera"
```

### Rust 4 验收记录

- **安装和更新**　[目录解析](./ReVenera-Core/src/source_catalog.rs)和[版本比较](./ReVenera-Core/src/source_host.rs)同时检查已安装版本和目录声明的下限。确认窗口绑定脚本内容。即使版本号没变，换脚本或更改 Komga 服务路径后都要重新打开登录窗口。
- **会话和取消**　[Android 宿主](./core/jsengine/SOURCE-HOST.md)保留原有脚本对象、Room 和数据文件。初始化、密码、Cookie 与网页登录先暂存写入。测试覆盖拒绝、取消、替换和退出后旧请求返回。其余端由 [SourceShelf](./ReVenera-Core/src/shelf.rs) 管理会话，可独立替换网络和注册信息存储。[写盘失败](./ReVenera-Core/tests/source_store.rs)时仍读取上次成功的状态。密码过期最多重登一次。
- **浏览与详情**　[翻页规则](./ReVenera-Core/src/source_browse.rs)保留每次查询的页数和游标历史。重复游标停止翻页，失败后可用原参数重试。[离线样本](./docs/browse.md#离线复查)含两个来源的 `007`。一个来源失败时另一个仍可用。详情点「冒险」进入倒序分类。「题材 · 海洋」和「风格 · 海洋」分别进入搜索和分类。
- **图片**　[共享规则](./ReVenera-Core/src/source_media.rs)处理方法、请求头、重试上限、裁剪和缓存键。[宿主测试](./ReVenera-Core/src/shelf/tests/images.rs)覆盖带请求体的取图、更换地址、字节回调、拼图、越界、账号切换和迟到响应。更新阅读次数不影响正在加载的图片。
- **验证范围**　用公开 xkcd 检查真实请求，用离线模拟源和临时 HTTPS 站点验证登录，不使用私人账号。外部脚本沿用[渠道限制](./docs/distribution.md)。第三方站点兼容、真机以及各渠道安装验收仍按 [C6](#客户端功能与验收) 单独跟踪。

#### Rust 4 各端验证

[实现版本 60d47c5](https://github.com/gwx90/ReVenera-Android/commit/60d47c5d2ed40ba9f1ed4fd60fc6a75b4a5267b7) 在 Android 重导入时复用原安装文件。回归曾发现注销误删脚本的初始化标记、运行时对象丢失后无法重导入。保留原断言，增加重载后只有一份脚本、无重复授权以及取消登录后不能再写回账号的检查。

- **[共享核心](https://github.com/gwx90/ReVenera-Android/actions/runs/53267663623)**　完整构建通过 115 项离线测试，精简构建通过 46 项。Linux 单独通过公开 xkcd 联网用例。格式、Clippy 和 64 项脚本、协议及兼容性检查通过。Android 绑定再次核对 14 组布局样例和 10,000 组随机输入，结果一致。
- **Android**　在 Mac 运行 FOSS 调试版全量单测，1,290 项通过，零跳过。Linux 针对漫画源、网络、取图、搜索、发现、详情、首页和绑定复查 472 项。FOSS、FCM 的 arm64-v8a 和 x86_64 四个调试包均检查了 35 个绑定类、JNA 和 42 个 Rust 导出函数。打包检查还会拒绝包含第二套 SourceSession 构造函数的 Rust 库。
- **[Android 发布包检查](./scripts/build-release.sh)**　FOSS、FCM 各构建两套图标和两种架构，共 8 个未签名 APK。R8 优化后检查了绑定与导出函数、72 个随包动态库及对应的剥离符号前文件、ZIP 和 ELF 的 16 KiB 对齐、图标及 SHA-256。检查通过，未发布新版本。
- **Android 13**　[联网模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53267670500)搜索 xkcd 第 614 期，阅读、收藏、下载、清缓存，离线冷启动后分别从收藏和本地打开，再重连。[另一台模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53267673220)从 `25871f7` 覆盖升级，复查布局、模块授权、分卷续读和两个来源的登录隔离。
- **[iPhone](https://github.com/gwx90/ReVenera-Android/actions/runs/53267663549/job/164960746997) 与 [iPad](https://github.com/gwx90/ReVenera-Android/actions/runs/53267663549/job/164960747026)**　两台模拟器各通过 19 项界面测试。新增用例从《风眼》点「冒险」，确认倒序分类首项为《风向》，且仍有下一页。此次未跑 Apple 公网专项。真机测试暂缓。
- **[Mac](https://github.com/gwx90/ReVenera-Android/actions/runs/53267663549/job/164960746772)**　Debug、Release、原生窗口与阅读器检查通过。Swift 还复查了 38 个协议用例、网络回调、账号过期、脚本更新、分类排序和两个同名标签的不同目标。[设备和模拟器框架](https://github.com/gwx90/ReVenera-Android/actions/runs/53267663623/job/164960746934)均成功链接。
- **[Windows](https://github.com/gwx90/ReVenera-Android/actions/runs/53267663544)**　x64 和 ARM64 各通过 8 项桥接测试、13 个回放场景和 WinUI 窗口验证。从详情标签进入分类后保持倒序。安装、覆盖升级、回滚、恢复候选版本以及 xkcd 离线重开与重连均通过，两个架构读到相同页面哈希。
- **[Linux](./linux/README.md#验收)**　49 项单测及 29 个 Sway 浏览检查点通过，其中包含在 420 × 800 的 Adwaita 窗口区分同名标签。另分组通过来源管理 13 项、混合推荐 9 项和 [WebKitGTK 登录](./linux/tests/wayland.sh) 2 项。临时 HTTPS 站点验证 HttpOnly Cookie、路径与网页存储，新开窗口没有保留上次数据。

### 复跑 Rust 4

在仓库根目录执行。第三条会连接 xkcd，最后一条需要 Linux 的 Sway 和 WebKitGTK 测试环境。Android 验证脚本还会构建两种调试包并检查导出的绑定。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --no-default-features --features ffi
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf --test shelf public_xkcd -- --ignored
scripts/verify-rustbridge.sh
linux/tests/wayland.sh --web-login
```

### Rust 3 验收记录

- **[推荐与排行](./ReVenera-Core/src/home.rs)**　同一批本地书按本机打开次数降序排列，同次数按来源和作品 ID 排序。用 [d、a、c、b 四本书](./ReVenera-Core/tests/home.rs)复查，打开次数依次为 1、2、2、2，榜单顺序为 a、b、c、d。当地日期为 2024-10-04、种子为 1、每批两本时，推荐依次为 b、c 和 d、a。
- **[来源和换批](./ReVenera-Core/src/daily.rs)**　先确定用户允许的来源，再读登录状态。指定来源失效时不扩大范围。在线推荐按来源和作品 ID 去重，过滤已读、已下载和屏蔽项。手动换批时即使可选作品变少，也优先返回新书。在线排行保留来源次序。Android 缓存命中后仍检查阅读、下载和屏蔽变化，同版本换脚本、登录状态变化或跨日会使旧缓存失效。
- **[多源和标签](./ReVenera-Core/src/shelf/daily.rs)**　Apple、Windows 和 Linux 的内置推荐可合并多个来源。按标签优先匹配分类，没有匹配时才搜索。两个来源返回同 ID、部分请求失败、筛选后为空、登录或脚本变化、并发换批和受限渠道可用[离线漫画源](./ReVenera-Core/tests/shelf.rs)与[模拟网络](./ReVenera-Core/src/shelf/tests.rs)复查。各端的设置和复查方法见[功能对照](./docs/client-coverage.md#首页推荐和排行)。
- **[签名和权限](./ReVenera-Core/src/package.rs)**　Android 的 FOSS 与 FCM 均由共享核心校验 [RVP v1](./protocol/home/v1/README.md#android-签名安装包)、发布者指纹、升级版本、能力和权限。系统文件选择、指纹确认和原子保存留在 Android。执行动作前核对当前实例和授权，隐藏、撤权、替换来源或升级会阻止旧动作。其他渠道保留内置模块限制。

#### 各端验证

[各端实现 560c0ef](https://github.com/gwx90/ReVenera-Android/commit/560c0ef52b33772bcfb6fcd6804ba18705c5e2e8)使用离线漫画源验证两个来源都返回编号 `007` 的情况。相同编号的两本书分别过滤和打开。[Android 修复 f5933b9](https://github.com/gwx90/ReVenera-Android/commit/f5933b9200debe8140aeac0618d037964cd53611)恢复损坏模块包的原有提示并补充重启回归。

- **共享核心**　[精简构建与完整构建](https://github.com/gwx90/ReVenera-Android/actions/runs/53260805950)分别通过 35 和 88 项测试。另有 1 项按需运行的 xkcd 联网测试未执行。Clippy、格式检查及 64 项脚本、协议与兼容性检查通过。
- **Android**　[A3 兼容性](https://github.com/gwx90/ReVenera-Android/actions/runs/53260805950/job/164939163269)通过 4 项跨版本读写、14 项模块存储及 10 项布局迁移测试。14 个布局样例与 10,000 组随机输入经 Android 绑定复查一致。Linux 与 Mac 均通过 1,277 项单测。FOSS 和 FCM 调试包的 arm64-v8a、x86_64 均通过绑定检查。Linux 的追更文件夹删除用例和 Mac 的慢加载占位用例各有一次失败，保留原断言复跑均通过。
- **[Android 发布包](./scripts/build-release.sh)**　FOSS 和 FCM 各有两种图标与两个架构，合计 8 个未签名 APK。R8 优化后核对了 28 个绑定类、JNA 和 27 个 Rust 导出函数。72 个随包动态库及剥离符号前的对应文件、ZIP 与 ELF 的 16 KiB 对齐、图标和 SHA-256 均通过检查。未发布新版本。
- **[Android 13 覆盖升级](https://github.com/gwx90/ReVenera-Android/actions/runs/53258431221)**　从 `25871f7` 覆盖安装新版，保留数据重启。第一次验收发现截断更新包被拒后提示文字变化。恢复原提示后，保持原验收脚本不变，验证拒绝截断包时已安装记录不变，两份排行仍按原来源、视图与授权工作。卸载重装、分卷续读和离线登录隔离均通过。
- **[iPhone 与 iPad](https://github.com/gwx90/ReVenera-Android/actions/runs/53260805988)**　模拟器各通过 18 项界面测试。双源卡片在重启后保留身份与授权，有详情的来源可打开，另一来源的同编号作品保持禁用。新增断言和模拟器截图确认，模块标题随应用语言显示。启用在线模块后，即使本地书库为空，推荐也排在导入入口之前。真机测试暂缓。
- **[Mac](https://github.com/gwx90/ReVenera-Android/actions/runs/53260805988/job/164939163371)**　Debug、Release 和原生窗口检查通过。单源与双源卡片均在实际窗口中显示，撤权后旧卡片失效。复查 [Apple 界面调整](https://github.com/gwx90/ReVenera-Android/commit/0c171e7e6d06738a0d9cd16af8f8193953f45023)后，空书库的在线模块出现在顶部，工具栏仍可导入漫画。Swift 还核对了来源、频道、标签、过滤、换批与重启恢复。
- **[Windows](https://github.com/gwx90/ReVenera-Android/actions/runs/53256995131)**　x64 和 ARM64 均通过 8 项桥接测试和 13 个重放场景。WinUI 窗口验证了换批、排行翻页、相同编号的两部作品和打开附加来源的详情。安装、覆盖升级、回滚和重新安装候选版本均通过。
- **[Linux](./linux/README.md#验收)**　47 项单元测试、13 个协议场景与 111 个实窗检查点通过。Sway 下本地、在线与双源推荐分别通过 49、28、8 项，KWin 的 Wayland 与 X11 各通过 13 项。复查时修正了旧脚本对快捷键跨卷的预期，改为验证卷末停止后手动选卷。使用 GTK 调试版与隔离桌面，完整 Plasma 会话下的文件门户和主题切换仍待验证。

### 复跑 Rust 3

在仓库根目录运行以下命令。第一条只跑首页和签名协议，第二条使用离线漫画源，最后一条验证 Android 绑定、存储和首页运行时。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --no-default-features --features ffi --test home --test daily --test package
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf
scripts/verify-rustbridge.sh
```

用[签名样例](./protocol/home/v1/README.md#在-android-验证双实例)验证两份排行和升级。原生端按 [Apple](./apple/README.md#重放与构建)、[Windows](./windows/README.md#验收) 和 [Linux](./linux/README.md#验收) 的步骤复跑。Windows 保留旧的显示数量，选择每批 10 本后回退到不认识这个数量的旧版时，旧版会只读保护档案。

### Rust 1 与 Rust 2 验收记录

[实现版本 ed55084](https://github.com/gwx90/ReVenera-Android/commit/ed550845469805652290b4835fdaac761c7d54af)保留既有布局和历史格式。该版本仅在测试中保留旧布局算法。

- **[共享核心](https://github.com/gwx90/ReVenera-Android/actions/runs/53227290252)**　精简构建通过 22 项测试，含归档和漫画源的构建通过 73 项，另有 1 项按需运行的 xkcd 联网测试未执行。14 组固定样例和 10,000 组随机输入在旧版 Kotlin 算法、Rust 命令行与 Android 绑定之间结果一致。
- **Android**　Linux 和 Mac 分别通过全部 1,275 项单测。FOSS 和 FCM 都验证了 arm64-v8a 与 x86_64 的调试包。两套图标配置共 8 个未签名发布包，均通过 R8 优化后的绑定检查、动态库导出、16 KiB 对齐和哈希校验。[Android 13 离线模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53227289891)从 `25871f7` 覆盖升级，重启后检查实例顺序、授权、卸载重装、分卷定位和漫画源登录隔离。
- **[Apple](https://github.com/gwx90/ReVenera-Android/actions/runs/53227290328)**　iPhone 与 iPad 模拟器各通过 17 项界面测试，覆盖卷末停止、手选下一卷、重启续读和离线重开。macOS 的 Debug 和 Release 构建、窗口恢复与阅读器检查通过。此次未跑 Apple 的在线专项和安装包升级回滚专项。真机测试继续暂缓。
- **Windows**　[x64 与 ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53227290586)均通过原生阅读器检查、安装、升级和回滚。从收藏与本地书库离线重开，重连后同一页图像哈希一致。
- **Linux**　39 项测试与 13 组首页回放通过。Wayland 下 PDF、在线浏览和本地导入三组共通过 109 个检查点，覆盖全隐藏重启、单独撤销副本授权、卷末停止、手选跨卷、重排续读和从右向左双页显示。

### 复跑 Rust 1 与 Rust 2

在仓库根目录执行共享测试。首条覆盖 Android 的精简功能集，第二条包含归档和漫画源。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --no-default-features --features ffi
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf
scripts/verify-rustbridge.sh
./gradlew :core:storage:testDebugUnitTest :feature:reader:testDebugUnitTest
```

原生客户端分别执行 [Apple 验证脚本](./apple/verify.sh)、[Windows 验证流程](./.github/workflows/windows-home.yml)和 [Linux 验证脚本](./linux/verify.sh)。[离线模拟器测试](./compatibility/emulator.sh)从 `25871f7` 构建旧版，签名一致地覆盖安装新版，重启后核对模块实例、授权和阅读规则。

## 已有基础

以 Android 提交 [`6015e34`](https://github.com/gwx90/ReVenera-Android/commit/6015e34) 为起点。当前 [Gradle 工程][modules] 有 21 个模块。Android 通过 `:core:rustbridge` 调用共享 Rust 内容规则。首页布局和阅读使用同一套 Rust 绑定。旧版布局读取和本机事务保留在 Android 适配器。

- [x] [模块注册表][registry] 已检查 ID、API 版本和冲突。[三个内置模块][builtins] 按每日推荐、快捷入口、继续阅读的顺序注册。
- [x] [布局算法][layout] 支持排序、隐藏、全部隐藏和恢复默认。测试已覆盖第四个模块移除后重新注册时恢复原位置。
- [x] [编辑器][editor] 与 [本机存储][store] 已处理并发写入冲突和未来版本防覆盖。当前布局按设备保存，不随备份迁移。
- [x] [设置 → 模块](./feature/settings/src/main/kotlin/com/github/gwx90/revenera/feature/settings/SettingsScreen.kt)从[首页注册表](./feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeModuleSettings.kt)读取可用模块。开关和编辑器共用本机布局。手机和宽屏均验证了全部关闭、重新打开设置、启用快捷入口和进入编辑器。原来的「外观 → 自定义首页」仍可用。

## H · 先让模块独立启停

[首页回归测试][home-tests] 使用内存中的 Room 数据库、DataStore、QuickJS 模拟漫画源和可计数的数据流。[解除整页等待](https://github.com/gwx90/ReVenera-Android/commit/659e4a1)和[按布局启停任务](https://github.com/gwx90/ReVenera-Android/commit/4bc9d97)分两次提交。验证步骤见[复跑 Android 基线](#复跑-android-基线)。

- [x] **H1 固定复现步骤。** 写入一条第 12 话第 38 页的历史，安装返回 3 本书的模拟源，保存三个模块全部隐藏的布局。新建首页并触发前台检查。`hiddenHomeDoesNotLoadHistoryCountsOrRecommendationsOnResume` 检查请求和页面数据，`savedVisibilitySharesAndStopsSubscriptionsWithoutPreviewLoads` 单独统计每路订阅。

  | 全隐藏冷启动 | 改动前（`6015e34`） | 改动后 |
  |---|---:|---:|
  | 可见模块 | 0 | 0 |
  | 推荐源调用 | 1 | 0 |
  | 首页持有的推荐条目 | 3 | 0 |
  | 首页持有的最近阅读条目 | 1 | 0 |
  | 可进入首页编辑 | 是 | 是 |

- [x] **H2 解除整页等待。** [首页界面][route] 只等待布局。历史未返回、推荐尚未检查缓存或源请求未结束时，仍可使用快捷入口、进入编辑和取消。全部隐藏后仍能使用设置、管理漫画源、添加模块和恢复默认。见 `editingIsAvailableWhileBothHistoryAndRecommendationsArePending` 和 `hiddenHomeKeepsSettingsAndSourceMenuAndOnlyLoadsOnSavedReset`。
- [x] **H3 按已保存布局管理任务。** [模块注册表][registry] 合并可见模块的数据需求，[首页状态管理][vm] 分别管理最近阅读、历史数量、本地漫画数量、图片收藏数量、追更未读数和每日推荐。全隐藏时这五路本地订阅均为 0。多个模块共享一项数据时只订阅一次。最后一个使用者隐藏后，取消任务、清空显示数据并丢弃迟到结果。见 `savedVisibilitySharesAndStopsSubscriptionsWithoutPreviewLoads` 和 `hidingDailyCancelsTheRequestAndIgnoresLateResultsAndDayChanges`。

继续阅读在空历史时仍接收第一次阅读事件。编辑草稿和取消编辑不会启动隐藏模块。恢复默认并保存后，推荐只刷新一次，同日返回复用已有结果。如果此时漫画源菜单已展开，等菜单收起再检查推荐，即使没有切换源也能完成首次加载。见 `restoringDailyDuringAnOpenMenuRunsOneDeferredCheckEvenWithoutToggles`。

## P · 定义首页模块协议 v1

- [x] **P1 定义身份和版本。** [插件清单](./protocol/home/v1/manifest.schema.json)和[实例布局](./protocol/home/v1/layout.schema.json)区分 `pluginId`、`instanceId`、`providerId` 和 `componentId`。清单格式、包版本、宿主 API 和布局分别版本化。[双实例样例](./protocol/home/v1/examples/layout.json)独立保存源、筛选、视图和排序。[12 项测试](./protocol/home/v1/test_contract.py)覆盖官方命名空间、重复身份、跨包引用、必需能力不兼容和可选能力缺失。外部模块的多实例布局供协议验证，Android 内置模块的本机记录见 A1。
- [x] **P2 拆开数据和展示。** [数据快照](./protocol/home/v1/snapshot.schema.json)覆盖[最近阅读、快捷计数、每日推荐和漫画源排行](./protocol/home/v1/examples/snapshots.json)。[组件表](./protocol/home/v1/presentation.json)声明 `ContinueReading`、`ActionGroup`、`ComicCarousel`、`RankedList`、`ComicGrid` 支持的数据类型。[8 项测试](./protocol/home/v1/test_presentation.py)验证加载、空、成功、失败与重试，检查实例和漫画源身份、窗口断点、触控、鼠标、键盘和通用列表回退。Android 的原生组件和真实数据接入见 A4。
- [x] **P3 约定操作和授权。** [动作登记表](./protocol/home/v1/actions.json)限定每类提供者能声明的动作。[宿主参考实现](./protocol/home/v1/actions.py)在取数、接收结果和点击时检查授权，按 `sourceKey + comicId` 重新查找，优先匹配章节 ID，保留分组、话数和页码。[10 项测试](./protocol/home/v1/test_actions.py)覆盖过期结果、撤权、越权、编辑状态、同 ID 不同源、目录重排和旧记录。[周榜请求](./protocol/home/v1/examples/actions.json)只使用指定源的查询权，无需读取历史。
- [x] **P4 交付两个可复用样例。** [继续阅读](./protocol/home/v1/samples/continue-reading.rvp)使用固定历史，点击请求第 12 话第 38 页。[本周热门](./protocol/home/v1/samples/weekly-ranking.rvp)同时展示 A 源列表和 B 源网格。两个榜首 ID 相同，点击后分别打开两本书。
  - [13 个场景与预期结果](./protocol/home/v1/samples/cases.json)覆盖空数据、缺源、无周榜、同 ID 不同源、未知组件、拒绝授权、未来版本、隐藏、换源和换视图。[8 项测试](./protocol/home/v1/test_samples.py)检查打包、展示和动作。[离线预览](./protocol/home/v1/README.md#离线交互样例)可查看每项点击对应的指令。

## R · 用首页布局验证 Rust 共享核心

- [x] **R1 先定替换边界。** 提取[布局计算接口](./ReVenera-Core/src/lib.rs)。从[注册与布局测试][registry-tests]提炼 [14 组共享样例](./protocol/home/layout-v1-cases.json)。[Android 回归测试](./feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomeLayoutContractTest.kt)还用固定种子 `0x52455631` 生成 10,000 组输入。迁移时逐项比对注册结果、顺序、隐藏集合、可见项、可添加项和保存权限。现在保留固定样例与生成结果摘要。
- [x] **R2 接入真实客户端。** [ReVenera-Core 0.1.0](./ReVenera-Core/README.md) 用 [UniFFI][uniffi] 0.29.5 生成 Kotlin、Swift 绑定。布局计算不访问网络或数据库。Android 已通过 [`:core:rustbridge` 的 AAR](./core/rustbridge/build.gradle.kts)接入内容规则和首页布局。
  - Kotlin/JVM 和 Linux Swift 通过[同一组 5 个用例](./ReVenera-Core/tests/bindings.json)，覆盖空配置、中文和结构化错误。在 Android 13 x86_64 模拟器上，单独用 ART 加载 AAR 中的绑定和调试 APK 中的动态库，复跑这 5 个用例也全部通过。
  - 开启 Rust 布局后，14 组固定样例及 10,000 组生成输入与 Kotlin 一致。FOSS、FCM 的 ARM64 和 x86_64 调试 APK 均含核心库和 JNA。
- [x] **R3 验证并灰度切换。** 灰度期已验证计算差异、库缺失和两种实现交替读写。Rust 1 完成生产切换，移除后台对照和进程内回退。见[当前布局与升级方式](./ReVenera-Core/README.md#首页布局与升级)。
  - [发布检查][release]验证核心库、JNA、绑定类与 [16 KB 对齐][android-pages]。R3 阶段，FOSS、FCM 的 ARM64 和 x86_64 各有两种布局的默认图标发布包，八个包全部通过。[实测记录](./ReVenera-Core/README.md#r3-验证记录)列出包体增量和设备验证范围。
  - Android 13 x86_64 模拟器上用同一测试签名覆盖安装 FOSS 版，按 Kotlin、Rust、Kotlin 的顺序测量冷启动。三个 Rust 样本均确认原生计算成功，切回后能重新打开首页。ARM64 真机冷启动复测暂缓。

## A · Android 首个可安装模块

- [x] **A1 升级本机布局。** [默认实例](./core/model/src/main/kotlin/com/github/gwx90/revenera/core/model/HomeLayoutConfig.kt)的 ID 与位置无关。[注册表][registry]用实例 ID 计算自定义布局，保留原模块 ID 以便重新注册。新扩展默认隐藏，用户主动添加或启用后才显示。
  - [本机存储][layout-store]首次读取有效的 `homeLayout` 时，在同一事务中复查并写入 `homeLayoutV2`。原记录保持不变，旧版的保存不会覆盖新版。重复的旧 ID 保留首次出现的位置，只在隐藏列表中出现的条目按原顺序补到末尾。保存时检查编辑基线，拒绝覆盖未来版本或无法识别的实例。
  - [迁移测试][migration-tests]覆盖旧版 64 项、单个 ID 96 字节、布局 16 KiB、全隐藏、并发、写入失败和回退重开。新版上限为 128 项、64 KiB，给实例信息和新增条目留出空间。[首页测试][home-tests]验证 64 个暂不可用的条目与三个内置模块和一个新扩展共存，恢复默认、重新启用后原条目不丢失。
  - 在 JVM 上用 [迁移前](https://github.com/gwx90/ReVenera-Android/commit/86233b2)和 [A1](https://github.com/gwx90/ReVenera-Android/commit/844ace1) 的代码交替读写同一份测试用 `implicit.preferences_pb`。旧版保存自定义顺序，新版迁移后全部隐藏，旧版再恢复默认。重新升级后仍全部隐藏，`homeLayoutV2` 逐字节一致。
- [x] **A2 实现本地安装。** [设置 → 模块][package-ui]可从文件安装[签名声明式包](./protocol/home/v1/README.md#android-签名安装包)，查看包信息、授权、停用、更新和卸载。
  - [校验器][package-verifier]只在内存读取固定路径的清单、公钥和签名，限制文件大小，拒绝脚本和额外文件。[清单检查][package-manifest]校验标识、版本、能力、组件和动作。首次安装由用户核对指纹。同名更新须使用相同公钥和更高版本。
  - [本机包存储][package-store]将已核验的内容、发布者记录和本次授权一起提交。权限默认关闭，周榜需指定漫画源。更新不继承旧授权，停用和卸载会撤销授权。安装不改动首页布局或备份。
  - [存储测试][package-tests]验证损坏包、无效签名、非法路径和同名冒用会被拒绝，并模拟并发更新、磁盘写满和写入中断。[界面测试][settings-tests]覆盖文件选择、取消、指纹确认、授权、周榜升级、停用和卸载。手机和宽屏入口见[导航测试][nav-tests]。
- [x] **A3 让注册表随安装变化。** [模块目录][catalog]将 Hilt 内置模块和本机已启用的签名包合并。首页、设置和编辑器随安装、升级、停用、启用及卸载更新，无需重启。
  - [实例编辑][draft]支持添加多份、分别拖动、隐藏和移除。移除一份不会停用其他实例。停用保留位置，卸载删除包内容、授权和漫画源选择，可同时清除全部位置。保留位置时重装可恢复布局，权限须重新确认。
  - [布局存储][layout-store]沿用 v2，给副本分配独立 ID。默认实例的授权不会传给副本。[迁移测试][migration-tests]检查多份读写、按包清理及拒绝非法绑定。
  - [集成测试][registration-tests]覆盖编辑中安装和升级、停用与重装、128 项上限及包记录损坏时的恢复。[首页测试][home-tests]验证无源时隐藏全部内置模块、增删副本和恢复默认。[导航测试][nav-tests]从系统文件选择器走到添加、保存、返回设置核对开关。
  - 在 JVM 上让 A3 写入两份周榜，再用 [A2](https://github.com/gwx90/ReVenera-Android/commit/498c2f736951fde1b6281ae9842c252d43446241) 读取同一份测试数据。A2 显示默认布局、拒绝覆盖，仍能修改本地排序。回到 A3 后副本顺序和隐藏状态保留，`homeLayoutV2` 原文逐字节一致。
- [x] **A4 接入真实数据与原生组件。** 首页每一份都有[配置入口][instance-dialog]。可选择包声明的数据和兼容视图，授权只对当前版本、实例、提供者及所选源有效。隐藏保留配置，移除保存后清除。停用和升级会撤销旧授权。
  - [原生组件][package-content]复用[续读动画和快捷入口][builtins]、[每日推荐][daily]和漫画卡片。只为已保存、可见且获授权的实例订阅数据。[界面测试][home-tests]用签名包验证真实历史的分组、话数和页码，切换快捷计数与推荐数据需重新授权。
  - [探索页][ranking]与[首页][package-runtime]共用[排行查询][ranking-api]，按源声明的周期和页码或游标翻页。[双实例测试][runtime-tests]覆盖同 ID 不同源、换视图保留分页、换周期丢弃旧响应、重试、重复游标和重载源脚本。
  - [品牌栏与源选择器测试][header-tests]替换原生视图后，设置、搜索、主题和漫画源管理仍由宿主处理。打开详情和续读时，[首页][route]重新核对权限和作品身份。模块故障时仍可通过宿主恢复默认布局。
  - 在 JVM 上用 [A3](https://github.com/gwx90/ReVenera-Android/commit/da85d2c) 安装周榜并授权 A 源，用 A4 给副本选择 B 源、网格和自定义周期。回退到 A3 时，模块包读取和更新校验会被拒绝，记录逐字节不变。回到 A4 后两份授权和副本配置仍在。
- [x] **A5 走通首版验收。** Android 13 x86_64 模拟器断网，在同一个 FOSS 调试 APK 上分三个进程完成[验收](#复跑-a5-首版验收)。
  - 安装签名周榜 1.2.0，添加两份并长按拖动换序。两份分别用列表和网格展示不同源。两源的漫画 ID 都是 `42`，一份切到故障榜时，另一份仍能打开正确的详情。隐藏一份后再次核对。
  - 强制停止再打开，核对可见性。提交损坏的 1.3.0 后，旧包记录逐字节不变。找回隐藏的一份，核对顺序、源、周期、视图和授权。卸载后重装恢复原位置，两份都需重新授权。
  - 再次卸载并清除位置，移除测试源。重启后从空首页添加模块、恢复默认，导入本地 CBZ 并读到第一页。
  - [首页测试][home-tests]另测翻页报错后的详情跳转和布局恢复。[存储测试][package-tests]用有效的 1.3.0 触发临时文件写入失败，重新打开磁盘文件后，1.2.0 的两份配置、授权和布局仍在。

### Android 体验优化

- [ ] **插件图标。** 让模块管理、添加菜单和首页中的同一个模块使用一致的图标。检查浅色和深色主题下的辨识度。
- [ ] **首页动画。** 优化模块加载、展开收起和拖动换序时的过渡，检查快速操作时有无跳动或闪烁，尊重系统减少动画设置。
- [x] **漫画源登录提示。** [排行模块](./feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomePackageContent.kt)区分未登录、会话过期和网络故障，保留未授权和无对应周期提示。点「去登录」直达该源，返回后仅重试对应实例。[回归](./feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomePackageRuntimeTest.kt)覆盖失败重试、切源和多实例。
- [x] **隐藏快捷入口后的书库访问。** [首页书库菜单](./feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeModuleList.kt)可进本地漫画、阅读历史、追更和图片收藏。下载队列从本地漫画打开。保持模块关闭时不订阅计数。[手机和宽屏测试][nav-tests]覆盖导航与重新启用，[离线用例](#复跑-a5-首版验收)覆盖冷启动后导入和阅读。

## C · 原生客户端与共用验收

C1 提供共用样例，C2–C5 分别验证各平台的首页原型。各端的主导航单独验收，测试场景保留在开发工具中。F 阶段交付页面和交互，B 阶段提供共享规则，C6 用真实数据检查阅读流程。

- [x] **C1 共享测试包。** [校验清单](./protocol/home/v1/samples/suite.json)固定 P4 两个无签名样例、布局、模拟宿主、场景及[完整预期结果](./protocol/home/v1/samples/expected.json)。13 个场景包含 17 次查询和 68 个点击目标。
  - [比对工具](./protocol/home/v1/acceptance.py)按显示顺序检查各实例、书目和点击指令。[回归测试](./protocol/home/v1/test_acceptance.py)覆盖文件变化、漏报场景、串源、顺序错误、续读偏移和越权展示。
  - Android [测试数据](./feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/SharedHomeSample.kt)使用清单一致的签名包、Room 历史和 QuickJS 模拟源。[Compose 测试][home-tests]在 420 dp 和 840 dp 两种宽度下重放 `home`，核对列表和网格，按显示顺序触发 9 次点击。A、B 源的 `42` 分别打开《远行》和《山间来信》，续读落在第 2 组第 12 话第 38 页。
  - 各端按[重放说明](./protocol/home/v1/samples/README.md)提交结果。截图、屏幕阅读器、键盘和触控按平台分别验收，见 C2–C5。
- [ ] **C2 iOS / iPadOS 首页原型。** [SwiftUI 工程](./apple/README.md)的 Debug 构建通过 `-homeSamples` 重放两个样例，外部安装按 D3 独立验收。
  - [x] 在 Linux 上用 [Swift 宿主](./apple/Shared/HomeLibrary.swift)调用独立的 `ReVeneraCore` 模块。[离线重放](./apple/verify.sh)的 13 个场景、17 次查询和 68 个点击目标与 C1 一致。验证全部目标的位置恢复、窗口隔离及过期授权拒绝。
  - [x] [构建脚本](./ReVenera-Core/README.md#ios-xcframework)已交叉编译真机 arm64、模拟器 arm64 和 x86_64 三种 Rust 静态库。
  - [x] [Xcode 16.4 构建及模拟器基线](https://github.com/gwx90/ReVenera-Android/actions/runs/52940949826)完成 XCFramework 打包和未签名 iOS 应用构建。Mac 和 Linux 的重放结果逐字节一致。iOS 18.5 的 iPhone 16 Pro 与 iPad Pro 11 英寸（M4）各通过 4 项界面测试，包括同 ID 分源、续读和后台返回、组件回退以及大字号下的授权拒绝。
  - [x] 统一[首页与场景面板](./apple/App/HomeView.swift)、[原生组件](./apple/App/HomePanel.swift)、[详情和续读位置](./apple/App/BookView.swift)的间距、字体和颜色。用[布局测试](./apple/Tests/Layout/main.swift)检查 280 到 1600 pt、两个字号区间、网格与固定实底对比度。
  - [x] [Xcode 26.6 验收](https://github.com/gwx90/ReVenera-Android/actions/runs/52949777972)完成 XCFramework 和未签名应用构建。iPhone 17 Pro 与 iPad Pro 13 英寸（M5）在 26.5 模拟器上各通过 4 项测试。复查 22 张截图，确认场景按钮与滚动区域分开，深色场景列表正文对比度从 4.31∶1 提高到 13.94∶1。见[截图与复查记录](./docs/apple-design.md#从模拟器截图发现的问题)。
  - [x] [Xcode 27.3 专项测试](./apple/README.md#模拟器专项测试)。用 `apple/test-ios.sh inputs` 新建 iOS 和 iPadOS 27.3 模拟器。iPhone 18 Pro 通过 2 项，iPad Pro 13 英寸（M5）通过 4 项。
  - [x] [iPad 分屏](./docs/images/apple-ipad-split.png)与[独立窗口](./docs/images/apple-ipad-windows.png)。用 ⌘N 打开新窗口，通过系统平铺和拖动检查两榜重排。两个窗口分别保留 A 源第 12 话第 38 页和 B 源同 ID 作品的详情。
  - [x] [VoiceOver 朗读](./apple/Tests/UI/SimulatorInputTests.swift)。修正并排时两个榜单标题可能连续朗读的问题，核对普通首页 13 项和隐藏 A 榜后 8 项的顺序、来源、名次、进度和操作提示。
  - [x] [iPad 快捷键](./apple/README.md#ipad-键盘)。检查场景选择、取消、续读、返回、新窗口及 B 源详情从后台返回。
  - [x] [合入后的常规回归](https://github.com/gwx90/ReVenera-Android/actions/runs/52974940570)。iPhone 和 iPad 在 26.5 模拟器上各通过 4 项。对比 22 张截图，除状态栏外，iPhone 画面未变，iPad 的差异仅在右上角的「新建窗口」按钮及其阴影范围内。
  - [x] [Esc 与全键盘控制](./apple/README.md#esc-与全键盘控制)。用 `apple/test-ios.sh keyboard` 在 iPadOS 27.3 模拟器上通过 2 项测试。Esc 关闭场景面板并保留选择。复查 12 张截图，Tab、⇧Tab 和方向键能前后移动，[焦点跳过隐藏的 A 榜](./docs/images/apple-ipad-keyboard-focus.png)。[按空格打开 B 源《花房日记》](./docs/images/apple-ipad-keyboard-selection.png)（ID 66）。[常规回归 8 项通过](https://github.com/gwx90/ReVenera-Android/actions/runs/52984777561)。与上次回归对比，22 张截图的应用区域均无变化。
  - [ ] 补齐[设备验收表](./apple/README.md#设备验收)里的运行中调整字号、系统重建窗口两项。分别验证字号变化后焦点仍在、重建后仍打开原作品，记录模拟器与真机各自的结果。
  - [ ] 真机验收暂缓。恢复时按[设备验收表](./apple/README.md#设备验收)分别记录 iPhone 和 iPad 触控、动态字体、VoiceOver、外接键盘、分屏、多窗口和系统重建后的状态。
- [x] **C2.1 iPhone 与 iPad 主导航。** 按[Apple 端界面规范](./docs/apple-design.md#iphone-和-ipad-主导航)实现，和 C2 的真机验收分开记录。见[复跑方法与范围](./apple/README.md#主导航验收)。
  - [x] [正常启动](./apple/App/ReVeneraApp.swift)打开本机书库，提供导入、管理漫画源和设置。Release 构建和专项测试包均不含 `HomeSamples`。Debug 下的 `-homeSamples` 保留 13 个 C1 场景，`-navigationDemo` 使用独立的内存书目。两者都不读写个人书库。
  - [x] [iPhone 原生浮动标签栏](./docs/images/apple-iphone-navigation.png)提供首页、收藏、发现、分类与独立搜索，支持的系统使用 Liquid Glass。[iPad 宽屏侧栏](./docs/images/apple-ipad-navigation.png)另列本地漫画、历史、追更、图片收藏、漫画源和设置。[平铺时](./docs/images/apple-ipad-navigation-tiled.png)每窗各宽 683 pt，均用标签栏。拉宽至 744 pt 且系统允许常规布局时切换到侧栏。关闭快捷入口后仍有本地入口，设置保留书库各页。
  - [x] [逐窗口保存导航](./apple/App/ReaderNavigation.swift)。在分类中筛选「山」，打开 B 源《山间来信》并收藏，切换页面后核对详情、[筛选](./docs/images/apple-ipad-filter.png)和滚动位置。全屏预览隐藏导航，关闭后返回原处。首页编辑可取消、完成或恢复默认。
  - [x] [模拟器验收](./apple/README.md#主导航验收)通过 12 项主导航与此前的 5 项专项测试，覆盖大字号末行、搜索键盘、进入后台再返回、VoiceOver、Esc、全键盘控制、分屏和双窗口。保留[原型测试](./apple/Tests/UI/HomeUITests.swift)与[主导航测试](./apple/Tests/UI/ReaderUITests.swift)各自的截图和断言。
- [x] **C3 macOS 首页原型。** [原生工程与构建说明](./apple/macOS/README.md)复用 Swift 宿主、Rust 布局、封面、书目、详情和续读组件。使用系统分栏、菜单与工具栏，macOS 26 及以上支持 Liquid Glass。
  - [x] [布局测试](./apple/Tests/MacLayout/main.swift)覆盖 13 个场景与 8 种隐藏组合、持久化、非法导入和过期草稿。[窗口测试](./apple/Tests/MacWindow/main.swift)覆盖独立选择、恢复、撤销访问及所有跳转目标。
  - [x] 在 Apple 芯片 Mac 上用 Xcode 27.3 和 macOS 27.3.1 完成 Debug、Release 构建和签名检查。[应用检查](./apple/macOS/App/MacReview.swift)通过应用菜单验证续读与返回，确认缩窄窗口后仍选中 B 源《山间来信》，第二个窗口的旧草稿被拒绝并可重载。见[界面验收截图](./docs/apple-design.md#macos-窗口和操作)。
  - [x] [系统文件面板](./apple/macOS/App/LayoutEditor.swift)仅在用户选择后读写 JSON。已验证沙盒签名权限和临时文件往返。系统面板的人工授权与取消、VoiceOver 实际朗读、旧版系统外观列入[手动复查](./apple/macOS/README.md#复查)。
- [x] **C3.1 Mac 主导航。** [个人书库](./apple/macOS/README.md)用原生侧栏、工具栏搜索和系统设置，Release 无样例。[可复跑的窗口检查](./apple/macOS/App/ReaderReview.swift)和[截图](./docs/apple-design.md#macos-窗口和操作)涵盖窄窗、收藏与 PDF 续读。
  - [x] 两个窗口打开不同漫画、折叠侧栏后切换焦点，⌘O 只选 PDF，⌘I 只选 JSON，分别取消并返回。已检查过期草稿、隐藏全部模块、重建书库后页码与星标，以及辅助功能树中的四个快捷入口和续读标签。
  - [ ] 人工复查 VoiceOver 实际播报、系统文件面板选定外部文件后的授权，以及旧系统外观。
- [x] **C4 Windows。** [构建与运行](./windows/README.md)使用 C#、WinUI 3 和 Rust DLL。
  - [x] [C 接口](./windows/native/src/lib.rs)与 [LibraryImport][windows] 使用调用方缓冲区，处理无效布局、错误码和取消。原生 x64 与 ARM64 已核对 [13 个 C1 场景](./windows/Checks/Replay.cs)和[书库恢复](./windows/Checks/Program.cs)。
  - [x] [两种架构的安装测试](https://github.com/gwx90/ReVenera-Android/actions/runs/53026592028)使用同一套二进制验证两个安装器版本。覆盖用户级升级、保留 PDF 和书库数据、安装后从应用目录加载运行库、启动、正常退出和卸载，复核卸载后书库不变。已排除 PATH 里的开发工具。
  - [x] 在 Windows ARM64 虚拟机（系统版本 `10.0.26300.10253`）复测 [aaad215](https://github.com/gwx90/ReVenera-Android/commit/aaad2151a88d90a76eed72cb80c67278299f1f3d)。未检测到 Visual Studio、Windows SDK、.NET SDK 或 Rust 工具链。使用独立测试书库，从应用目录加载 CoreCLR、WinUI、Rust DLL 和 PDFium。用同一套程序制作 0.0.9 和 0.1.0 两个测试安装包。升级和卸载后，两份 PDF 与书库元数据的校验值均未改变。
  - [x] 在 2940 × 1846 单屏、192 DPI（200% 缩放）下，模拟右键单击第二本书，从[上下文菜单](./windows/App/Books.cs)选择「加入收藏」。仅第二本书被收藏，重开后仍保留星标。
  - [ ] **人工复查暂缓。** 用物理键盘和鼠标切换书目，确认焦点框、右键菜单和实际收藏的书目一致。
- [x] **C4.1 Windows 主导航。** [窗口](./windows/App/ReaderWindow.cs)提供可折叠导航窗格、搜索、本地书库、设置和文件面板。
  - [x] [实际窗口检查](./windows/App/Review.cs)导入两本 PDF，核对第二页画面、收藏、上下文菜单、筛选、Esc、返回焦点、[窄窗深色界面](./docs/images/windows-settings.png)、[高对比度](./docs/images/windows-contrast.png)、隐藏全部模块及重新读取窗口位置。检查程序覆盖复制失败、权限拒绝、损坏文件、取消和重名。
  - [x] 在系统文件选择器中取消，书库保持为空。再次选定 PDF 后，导入副本与原文件的校验值一致。读到第二页，升级后从本地漫画重开仍显示第二页。
  - [x] 在 200% 缩放下检查窄窗（1100 × 1380）和宽窗（2048 × 1440），搜索框、导入按钮和两本书均可见。Tab 切换书目，Enter 打开详情，Esc 返回后焦点回到原书。将测试书库中的窗口坐标设为屏幕外的 (3290, −1400)，重开后窗口移至 (1780, 0)，完整显示在可用工作区内。
  - [ ] **人工复查暂缓。** 在两块缩放比例不同的显示器间移动窗口，核对缩放、阅读内容与书目焦点。关闭应用并断开副屏后重开，复查窗口位置与焦点。
- [x] **C5 Linux 首页与本地阅读。** 在 Debian 13 x86_64 使用 [gtk4-rs][gtk]、GTK 4 和 Libadwaita，[首页布局](./linux/src/library.rs)直接调用 Rust crate。
  - [x] [离线重放](./linux/examples/replay.rs)通过 13 个 C1 场景。[Wayland 测试](./linux/README.md#验收)使用独立 Sway 会话和真实 GTK 窗口，覆盖 1 倍与 2 倍输出、[深色高对比度](./docs/images/linux-contrast.png)、翻页和缩放。移走外部 PDF 并重启后，从首页、收藏和历史分别核对[第二页的灯塔](./docs/images/linux-reader.png)。
  - [x] 修复同时渲染多张封面引发的间歇启动崩溃。[后台 PDF 处理](./linux/src/pdf.rs)依次打开、绘制和释放文档。有六本书和续读卡的书库已连续通过 50 次冷启动与正常退出。
  - [x] 按 GNOME HIG 调整[封面书架](./docs/images/linux-library.png)和原生偏好设置。[沉浸阅读](./docs/images/linux-immersive.png)支持 F11、自动隐藏与常显工具栏。在 [KWin Wayland、X11](./linux/README.md#kde-窗口管理器复查)和 Sway 上复查。完整 Plasma 文件门户与主题切换留到 C6。
  - [x] [打包脚本](./linux/package.sh)生成 Debian amd64 测试包与 tar.gz。当前限本地验证，Flatpak 待复查沙盒文件门户、离线依赖与签名后再发布。
- [x] **C5.1 Linux 主导航。** 按 [Android 入口清单](./docs/client-coverage.md#linux-开工检查)核对[宽窗](./docs/images/linux-home.png)、[窄窗](./docs/images/linux-narrow.png)、[侧栏](./docs/images/linux-sidebar.png)与[模块设置](./docs/images/linux-settings.png)。
  - [x] [窗口回归](./linux/tests/wayland.py)覆盖 F9、方向键、搜索、Esc 和 Alt+←，切换窗口宽度后高亮仍跟随当前页。26 本书分批展示，返回保留原书焦点。验证调序、取消、隐藏全部模块后重启和恢复默认。
  - [x] 原生文件选择器中取消、选择损坏或无权读取的文件后可重新选择。同名不覆盖。副本失去权限时保留原进度，恢复权限后可重试。

### 客户端功能与验收

F1–F3 使用本机真实书目，F4–F7 接入按来源授权的在线数据和本地下载。F8 的设置、隐私和跨设备恢复按平台交付。各流程开发前先核对[样例限制和页面入口](./docs/client-coverage.md#从样例过渡到真实页面)。勾选表示该项所列功能已接入，C6 的安装、设备与联网验收单独记录。

| 工作项 | 用户可以完成的操作 | 如何验证 |
|---|---|---|
| **F1** 首页与模块 | 选择推荐源，使用每日推荐、快捷入口、继续阅读。在「设置 → 模块」启停、排序、添加、配置和恢复默认 | 断网隐藏全部模块并重启，仍能进书库、设置和编辑器。两份榜单分别设源、改视图、撤销授权，另一份仍可用。外部包另按 D3 验收 |
| **F2** 本地书库与历史 | 从系统文件面板导入漫画，管理书目、历史和阅读位置 | 取消导入、损坏文件、重复导入、撤销文件权限均可恢复。删除记录前明确是否删除文件，保留外部原件 |
| **F3** 阅读器 | 打开实际图片，切换章节、滚动或分页、调整方向与缩放，保存并继续阅读 | 读到指定分组、话数和页码，旋转或缩放窗口后退出并重启，从首页打开同一页。换章、加载失败重试、章节重排后均核对实际画面。接入 B3 |
| **F4** 漫画源与账号 | 管理来源，登录、退出、更新和处理授权。按 B2 接入真实源，按 D3 记录渠道支持范围 | 区分无源、未登录、会话过期、模块未授权、无对应榜单和断网。提供相应操作，登录后回到原处，切换源后丢弃过期结果 |
| **F5** 找书与详情 | 从发现、分类、排行、搜索或标签进入详情，选章节阅读。按 B1、B2 接入筛选和分页 | 两源同 ID 不串书。快速切换筛选或取消搜索不会显示旧结果。返回保留条件和列表位置。只显示源支持的操作 |
| **F6** 收藏与追更 | 收藏到指定文件夹，检索、移动、排序、直接阅读。接入网络收藏、图片收藏和更新列表 | 阅读后分别验证移至开头、末尾、保持不动。图片回到原页。拒绝通知仍能手动检查，点更新只打开对应作品 |
| **F7** 下载与离线 | 选择分章或整包下载，查看队列，暂停、恢复、重试、取消和清理。按 B3 管理缓存与文件 | 断网、重启或空间不足后可继续，未完成的章节不会标为可读。下载完成后断网阅读，清缓存保留书库与下载 |
| **F8** 设置、隐私与数据 | 管理启动页、显示、阅读偏好、语言、网络、应用锁、备份与同步。按 B4 核对数据边界 | 验证全局、设备和单本设置的继承与重置。恢复后实际打开原章节和页码。失败可回退，换设备不沿用本机权限。锁定时遮蔽内容 |

- [x] **F1 本地模块。** 默认保留快捷入口和继续阅读。添加每日推荐和两份阅读榜，一份选收藏列表，另一份选历史网格。阅读榜按本机打开次数排序。每份单独授权，改来源会撤销原授权。换一批、仅未读、关闭全部、取消修改及恢复默认均可离线使用。Android 的在线榜单与签名安装继续走 A2–A5。
- [x] **F2 本地书库与历史。** 可一次选多个漫画文件，也可选一个图片文件夹按子目录导入为一本 CBZ。校验副本后才入库，同名不覆盖。显示书名可改，历史与收藏按原文件标识关联。可多选或清空历史。清除记录保留文件与收藏，删除书库副本需另行确认。外部原件保留，失去原件访问权限也能继续读取已导入的副本。
- [x] **F3 本地漫画。** 用[共用 CBZ](./protocol/reading/chapters.cbz)核对封面与 4 页正文。切换到卷二第 10 话第 1 页，应看到绿色底和三条浅色横线。若前面插入一页，原图由第 3 页移到第 4 页。删除原图时提示位置变化，按旧页码回退至有效范围。测试覆盖 [Android](./core/storage/src/test/kotlin/com/github/gwx90/revenera/core/storage/ComicPagesTest.kt)、[Rust](./ReVenera-Core/tests/comics.rs) 和 [Swift](./apple/Tests/LocalContent/main.swift)。
- [x] **F4 漫画源与账号。** [客户端操作](./docs/sources.md)与[验收记录](./docs/client-coverage.md#f4-验证记录)覆盖源管理、按源授权、登录、更新和退出。Android 在首页返回原榜单，其他平台从「发现」选择来源和周期，个人书库与本地模块仍可离线使用。
  - [x] [共享管理器](./ReVenera-Core/src/shelf.rs)支持随包源、目录、HTTPS 与文件预览，确认后才执行外部脚本。支持按源设置、检查更新和编辑脚本。替换后须重新登录和授权。
  - [x] [离线用例](./ReVenera-Core/tests/shelf.rs)验证账号密码、Cookie、网页回传、会话过期、密钥错误和渠道隔离。[传输测试](./ReVenera-Core/src/shelf/tests.rs)核对 Komga 请求、目录下限、断网与切换时丢弃旧结果。xkcd 已单独联网验证。
  - [ ] **C6 联网复查。** 在拟发布包中使用自有 Komga 服务和受支持的外部源，检查账号恢复、网页验证与长期使用。按渠道分别记录结果，真机暂缓。

- [x] **F5 找书与详情。** [操作与测试步骤](./docs/browse.md)和[分平台记录](./docs/client-coverage.md#f5-验证记录)涵盖发现、分类、排行、单源与多源搜索、标签跳转、筛选、分页、详情、分卷阅读和进度恢复。
  - [x] Android 和[共享核心](./ReVenera-Core/src/shelf/browse.rs)读取[同一本漫画](./protocol/source/v1/browse.js)。检查两源同 ID、不同排序、页码和游标、分组与图片内容。用延迟响应检查查询被替换和并行请求。
  - [x] [原生界面复查](./docs/browse.md#界面截图)覆盖 iPhone 和 iPad 模拟器跨卷翻页与重启续读、Mac 发现与详情窗口、Windows x64 与 ARM64 的筛选和选章、Linux 下的焦点恢复和重启续读。
  - [x] [xkcd](./ReVenera-Core/src/shelf/xkcd.js) 已在共享核心和 [Linux 实窗](./linux/README.md#验收)联网核对期号、详情和正文。[Komga](./ReVenera-Core/src/shelf/komga.js) 用模拟服务核对书库、搜索、系列、选书和受保护的图片。
  - [ ] **C6 联网复查。** 用拟发行客户端连接实际书库，验证登录过期后返回原处、长章节与慢网重试。另按渠道核对外部源和图像处理兼容性。

- [x] **F6 收藏与追更。** [操作说明](./docs/collections.md#收藏夹和追更)覆盖本地和网络收藏、文件夹、检索、批量移动与复制、手动排序、直接阅读、原页收藏和更新提醒。
  - [x] 阅读后移首、移尾和保持原位分别检查。同编号作品按来源隔离。按文件夹检查更新，关闭通知仍可手动检查和标为已读。
  - [x] Android 与 Rust 对照[同一份收藏夹文件](./protocol/source/v1/favorites.json)。分页同步可重复执行，拒绝将另一来源的内容追加到同名文件夹。
  - [ ] **C6 实机复查。** 使用个人账号核对真实网络收藏和会话失效，按平台核对系统通知授权、投递和冷启动跳转。Android 的推送中继和其他平台的应用内检查分别记录。
- [x] **F7 下载与离线。** [选择章节或整包、管理队列、离线打开和清理](./docs/collections.md#下载与存储)。只有完整的章节可离线打开。暂停、重启、断网、写入失败和撤销来源授权后按已保存页恢复。
  - [x] [共享测试](./ReVenera-Core/tests/shelf.rs)下载下卷第 1 页后暂停、重开并完成第 2 页，清缓存并移除来源后比对原图。删除离线章节后保留独立收藏图片。见[各平台结果](./docs/client-coverage.md#b3f6f7-验证记录)。
  - [ ] **C6 实机复查。** 验证移动端后台时间耗尽、真实低存储和长任务，按渠道复测重启、登录过期与网络变化。按渠道复查提供整包下载的真实来源及较大归档的中途恢复。
- [x] **F8 设置、隐私与数据。** [换设备指南](./docs/library-transfer.md)覆盖启动页、主题、分层阅读偏好、应用锁、离线模式、备份和手动 WebDAV。每个平台使用自己的设置组件和窗口保护。
  - [x] [用同一份书库](./protocol/library/v1/reading.json)核对改名后的文件、分卷、章节和页码。按书、设备、全局的顺序取值，重置恢复继承。账号、授权、源脚本和本机锁不跨设备。
  - [x] 预览后检查冲突，下载计划以暂停状态合并。首次上传只新建，更新 WebDAV 文件时核对服务器版本。
  - [ ] **C6 设备与账号复查。** 在个人 WebDAV 服务、系统生物识别、通知中心和真机多任务界面复查。保留按平台分列的[设置差异](./docs/client-coverage.md#b4f8b5c6-验证记录)。

[本地读取器](./ReVenera-Core/README.md#本地漫画)支持 ZIP、CBZ、7z 和 CB7，原生客户端按各自平台呈现阅读控件。当前五端支持 JPEG、PNG，GIF、WebP、BMP 按静态图读取。加密包、AVIF、HEIC 和 HEIF 暂不支持。Android 继续用系统图片解码器。[存档备份恢复与跨设备同步](./docs/library-transfer.md)按 F8 验收。

**阅读方向。** 向左、向右、向下均可分页或连续滚动。横向分页可开启双页，同一组画面不会跨章节。书库内副本暂时不可读时保留进度，恢复权限后可重试。

**[漫画回归](./docs/client-coverage.md#复查记录)**　[iPhone](./docs/images/apple-iphone-comic-resume.png) 与 [iPad](./docs/images/apple-ipad-comic-resume.png) 模拟器[各通过 11 项测试](https://github.com/gwx90/ReVenera-Android/actions/runs/53115211578)。结束进程后，从首页打开同一页，重启前后的正文像素一致。[Windows x64 和 ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53115211495) 验证了读取失败后重试、从首页恢复[第 3 页](./docs/images/windows-comic-resume.png)、连续滚动至[第 4 页](./docs/images/windows-comic-scroll.png)和两份独立轮播。[Linux](./linux/README.md#验收) 实窗检查包括混合多选导入、章节重排、[双页顺序](./docs/images/linux-comic-spread.png)和权限恢复。

**PDF 回归。** [iPhone](./docs/images/apple-iphone-pdf-resume.png) 和 [iPad](./docs/images/apple-ipad-pdf-resume.png) 模拟器重开第二页时，前后截图逐像素一致。Mac 和 Windows 重新创建书库对象后核对页码与收藏。Windows ARM64 另验证安装包升级后从第二页续读。

**各端进度**按能复跑的用户操作更新，已有原型结果保留在 C2、C3。每次更新写明对应的 F 编号并附测试记录。

| 平台 | 主导航 | 本地导入与重启续读 | 真实源与离线阅读 | 可安装版本验收 |
|---|---|---|---|---|
| iPhone | [C2.1](./apple/README.md#主导航验收) | F1–F3 共享书库、模块编辑与章节阅读，见[重启测试](./apple/Tests/UI/ReaderUITests.swift) | F4 [管理与授权](./apple/README.md#f4-漫画源与账号)，F5 [搜索与选章](./apple/README.md#f5-在线找书与阅读)，[F6–F7 收藏与离线阅读](./docs/collections.md) | 模拟器通过 17 项界面测试和[升级回退](./apple/README.md#b5-与-c6-复查)。真机暂缓 |
| iPad | [C2.1](./apple/README.md#主导航验收) | F1–F3 支持自适应导航和同一份[重启测试](./apple/Tests/UI/ReaderUITests.swift) | F4 [共享账号与分窗排行](./apple/Shared/Sources/SourceDiscovery.swift)，F5 [分类与续读](./apple/README.md#f5-在线找书与阅读)，[F6–F7 收藏与离线阅读](./docs/collections.md) | 模拟器通过 17 项界面测试、升级与回退。宽窗切换侧栏可保留大字号目录的末行。真机暂缓 |
| Mac | [C3.1](./apple/macOS/README.md#复查) | F1–F3 共享书库、选章和[副本管理](./apple/Tests/ReaderLibrary/main.swift)，[实窗检查](https://github.com/gwx90/ReVenera-Android/actions/runs/53115211578/job/164477812648)覆盖快捷入口、续读按钮和双窗口 | F4 [管理与排行](./apple/macOS/README.md#f4-漫画源与账号)，F5 [分窗浏览与阅读](./apple/macOS/README.md#f5-在线找书与阅读)，[F6–F7 收藏与离线阅读](./docs/collections.md) | 本机临时签名，已复查升级和书库回退。发行公证待验 |
| Windows | [C4.1](./windows/README.md#验收) | F1–F3 支持多章阅读、模块授权与[本机数据检查](./windows/Checks/Program.cs) | F4 [登录与授权](./windows/README.md#漫画源与账号)，F5 [在线找书与阅读](./windows/README.md#在线找书与阅读)，[F6–F7 收藏与离线阅读](./docs/collections.md) | x64 与 ARM64 已验证用户级安装、升级和卸载。ARM64 已在未检测到开发工具的虚拟机上复测 |
| Linux | [C5.1](./linux/README.md#验收) | F1–F3 支持多章阅读与[实窗测试](./linux/tests/wayland.py)，覆盖重排和权限恢复 | F4 [管理、登录和日榜](./linux/README.md#漫画源与账号)，F5 [筛选、选章与续读](./linux/README.md#f5-找书与详情)，[F6–F7 收藏与离线阅读](./docs/collections.md) | Debian amd64 通过[隔离安装、升级、回退和卸载](./linux/README.md#b5-和-c6-复查)。完整 Plasma 文件门户待验 |

- [ ] **C6 按平台验收可用客户端。** 按[客户端验收记录](./docs/client-coverage.md#b4f8b5c6-验证记录)保留构建、系统版本、操作、已知差异和复测结果。
  - [x] **Android 模拟器公开源。** 在 [Android 13 的五次冷启动](https://github.com/gwx90/ReVenera-Android/actions/runs/53205652227/job/164762640053)中，用测试包里的 xkcd 搜索并阅读第 614 期、收藏和下载。断网清缓存后，从收藏与本地漫画分别打开。重连后核对续读页与下载摘要。见[复跑说明](./compatibility/README.md#android-公开源与断网阅读)。
  - [x] **Linux 键盘与读屏。** [Orca 48.1 静音检查](./linux/README.md#orca-与键盘导航)连续三轮各通过 10 项。修复首页入口重复获得焦点的问题，核对正向与反向导航、书库和设置提示。实际发音待验。
  - [x] **Mac 原生窗口。** 受限模式下使用公开源，收藏并下载后重启，离线检查收藏与书库，重连后核对阅读画面。受遮挡时只检查 AppKit 内容，前台快捷键另测。
  - [x] **iPhone 与 iPad 模拟器。** [各通过 17 项界面测试](https://github.com/gwx90/ReVenera-Android/actions/runs/53203462985)，包括跨库导入后从首页打开第二章的原页、锁定保护以及漫画和 PDF 冷启动续读。iPad 另核对了[大字号切页](./apple/Tests/UI/ReaderUITests.swift)、设置入口和搜索。
  - [x] **Apple 移动端公开源。** [无样例测试版](./apple/README.md#b5-与-c6-复查)在 iPhone 与 iPad 模拟器均通过 xkcd 搜索、阅读、收藏、下载、清缓存、应用内离线重启和重连。由收藏和本地书库分别打开离线正文。
  - [x] [Windows x64 和 ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53185245337) 与 [Linux amd64](./linux/README.md#b5-和-c6-复查) 实际安装后检查本地续读、公开源下载、断网打开、重连和回退。
  - [ ] **本地阅读。** 在无网络、无漫画源、无样例的全新安装中导入一本多章漫画，读到第二章中间一页，结束进程后从首页续读，核对书、分组、章节和画面。
  - [ ] **多章与设备断网。** 公开源第 614 期只有一页。再用有权限的多章书库选卷和章节，读到中间页，收藏并下载。切断设备网络后从收藏和本地书库分别打开，重连核对进度。
  - [ ] **交付复查。** 在可安装版本上检查升级、状态恢复、无障碍和渠道限制，复测隐藏全部模块与登录失效。验证通过的范围逐端标注，只有样例的版本仍标为原型。

## D · 插件开发与分发

- [ ] **D1 发布开发工具。** 提供 Schema、示例、类型定义及校验、预览、打包命令。用全新目录从模板生成周榜包，开发者无需改动宿主源码即可更换数据和视图。
- [ ] **D2 建立签名索引与更新流程。** 从静态索引开始。验证发布者、包签名、完整性和兼容范围。新增权限须再次授权。测试撤销、坏包隔离、离线启动、安全模式和回滚到上一可用版本。
- [ ] **D3 按分发渠道核对能力。** 在对外发布前，分别审查声明式内容、漫画源脚本与可执行扩展。对照 [Apple 审核指南 2.5.2 与 4.7][apple] 和 [Android 动态代码指引][android-code] 记录各渠道允许的能力。无法确认时保留内置模块与离线编辑路径。
  - [x] [渠道评估](./docs/distribution.md)覆盖 Android 直装、Play、F-Droid、Apple 开发与商店渠道、Mac 直接分发、Windows 双架构与 Microsoft Store、Linux 直接安装和 Flatpak / Flathub。区分随包源、外部脚本、声明式模块和可执行扩展。
  - [x] iPhone、iPad 的 Release 构建只提供随包源。Mac、Windows、Linux 可选择受限构建。共享核心拒绝在受限模式中使用已保存的外部源。
  - [ ] 逐个候选包复核签名、公证、权限、许可证、内容治理、升级与回退。Google Play 受限构建、商店审核和 Flatpak 沙盒实测待做。

## B · 按业务逐步共享

- [x] **B1 纯规则。** [内容规则 v1](./protocol/rules/v1/README.md)覆盖每日推荐的候选去重、屏蔽词、已读和下载过滤、搜索源与选项、语言过滤、分页和分组章节定位。Android 通过 UniFFI 调用共享 Rust 实现，已移除 Kotlin 副本、切换开关和运行时回退。网络、缓存和用户数据仍由宿主负责。
  - [x] [回归测试](./core/model/src/test/kotlin/com/github/gwx90/revenera/core/model/ContentRulesTest.kt)核对固定样例，重放 1,000 轮随机输入并比对迁移前 Kotlin 的输出摘要。另核对取样和缓存上限。
  - [x] **Android 打包。** [桥接检查](./scripts/verify-rustbridge.sh)验证 FOSS、FCM 的 ARM64 与 x86_64 调试包。四个包都需要布局、内容和阅读规则以及 JNA。[发布脚本](./scripts/build-release.sh)对两套图标配置的 8 个未签名包逐个检查 R8 保留的绑定类、动态库架构、16 KB 对齐和 SHA-256 校验。
- [x] **B2 漫画源。** [Android 宿主](./core/jsengine/SOURCE-HOST.md)和[可选的跨平台宿主](./protocol/source/v1/README.md)使用同一份 QuickJS-NG 和初始化脚本。Android、Rust、Swift 通过 38 个顺序用例，覆盖搜索、页码和游标、排行、详情、章节、登录退出、错误及取消。两个源中同为 `007` 的作品与账号状态分别隔离。B2 用例保持离线，真实数据、授权与页面恢复见 [F4](./docs/sources.md)。
- [x] **B3 阅读、下载与存储。** 在 F3 的归档校验、章节排序和位置恢复基础上，[共享层](./ReVenera-Core/README.md#收藏与离线存储)负责网络重试、逐页写入、进度恢复和缓存上限。各端保留手势、渲染、文件授权、调度和通知。已验证超时、断网、重启、暂停时的迟到响应、来源停用、写入限额、图片损坏和大图内存占用。Android 保留 Room 与现有下载服务。
- [x] **B4 数据迁移和写入边界。** [书库交换 v1](./protocol/library/v1/README.md)采用数据副本迁移，Room 独占 [revenera.db v3][db] 写入，其他端在自己的应用目录合并。每个数据库只有一个迁移负责人。
  - [x] 本地漫画按摘要、文件名与归档路径匹配，在线作品按来源、作品、分组和章节匹配。保护本机凭据与授权，已下载的正文不随计划复制。
  - [x] 共享核心和 Android 测试覆盖预览、重复合并、写入失败回退与重启。旧版 Android 原生备份继续独立读写。
  - [x] **手动同步保护。** Android、Apple、Windows 和 Linux 每次覆盖远端文件前都要确认完整合并，并核对服务器返回的强 ETag。跳过远端数据、改变同步范围或远端已更新时保留远端副本。
- [ ] **B5 稳定版本。** 跨端结果与回退方案验收后，再逐项删除重复实现。
  - [x] **基础测试。** [版本矩阵](./compatibility/matrix.json)核对核心、绑定、协议、引擎与各端构建目标。模块 SDK 尚未独立发布。[持续集成](./.github/workflows/shared-core.yml)运行离线协议、规则对照、漫画源、Swift 和 Android 回归。
  - [x] **模块包与配置迁移。** [复跑说明](./compatibility/README.md)记录协议矩阵检查和 27 项 Android 测试。当前实现可安装周榜 1.2.0，A3 可安装 1.3.0。升级需重新授权。A3 无法读取新版分实例配置，尝试写入后原文件仍逐字节相同，切回新版可恢复。
  - [x] **同版本切换。** [Android 13 x86_64 离线实测](https://github.com/gwx90/ReVenera-Android/actions/runs/53217841495/job/164801266321)先安装默认 FOSS 调试包，再覆盖安装同版本的 Rust 首页布局包。两次均在启动首页前通过八项 Rust 规则检查，重启后两个源及各自的登录状态均正确恢复。见[设备复跑步骤](./compatibility/README.md#android-模拟器切换测试)。
  - [x] **Android 跨主机复查。** Linux 和 Apple 芯片 Mac 均用 JDK 25、SDK 37 重跑 [`e470c53`](https://github.com/gwx90/ReVenera-Android/commit/e470c534088a7ecb47fe11841b5e84f8ba33863c) 的全部库模块和 FOSS Debug。两台主机各通过 1,281 项测试，未跳过。Rust 版本分别为 1.89 和 1.95。[Android CI](https://github.com/gwx90/ReVenera-Android/actions/runs/53217837476/job/164801247319)另通过 27 项存储兼容测试，检查了两种首页布局下的 ARM64 和 x86_64 FOSS 调试包。
  - [x] **Android 正式签名包升级。** Android 13 x86_64 模拟器断网，从 FOSS v0.1.0 升级到 v0.2.0。核对签名证书、已安装 APK 摘要、版本与应用 UID。正式版只查覆盖安装，未执行降级。见[复跑方法](./compatibility/README.md#android-历史安装包和跨版本恢复)。
  - [x] **Android 调试包回退。** [五次启动](https://github.com/gwx90/ReVenera-Android/actions/runs/53205731906/job/164762903725)验证旧版导入、新版合并前后页码、冷启动、换回旧版和再升级。后三次均由首页打开第二话第 2 页。
  - [x] **书库格式与桌面回退。** [对照矩阵](./compatibility/matrix.json)固定书库文件、Room schema 和历史基线。Windows 与 Linux 验证旧程序升级、新程序打开和旧程序配套副本回退。
  - [x] **iPhone 与 iPad 模拟器回退。** 隔离书库首次安装加入四页漫画，覆盖升级后读到第 4 页。关闭阅读器、冷启动和换回旧版后核对卷名、章名、页码与收藏。
  - [x] **Mac 测试版回退。** 两个版本使用独立的本机构建和共享的临时书库，复查分卷、收藏和第 3、4 页的画面。[另一次前台复测](https://github.com/gwx90/ReVenera-Android/actions/runs/53203462985/job/164755684270)已验证快捷键、窗口切换与文件面板。
  - [ ] **跨版本安装与设备。** 用历史发布包和新版本验证升级、设备断网、降级和恢复。逐端记录可读写的版本范围、权限变化和回退步骤。

## S · 按需开放脚本

- [ ] **S1 用一个真实的自定义推荐需求评估脚本。** 先验证已有数据提供者与原生组件是否足够。确需自定义计算时再引入 TypeScript 编译到 JavaScript，输出继续使用 P 阶段协议。
- [ ] **S2 隔离脚本能力。** 为首页脚本建立独立的受限运行环境和按实例授权的接口。[现有漫画源分发器][dispatcher] 可以访问 Cookie、HTTP 和剪贴板，首页脚本不继承这些能力。验证超时、内存超限、越权、撤权、异常和单模块停用，未通过的渠道保持关闭。

## 验证首页协议与布局

先按[构建说明](./README.md#从源码构建)准备 Android、Python 及 Rust 工具链。在仓库根目录运行以下命令。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
scripts/verify-home.sh
```

脚本先[检查跨端功能对照表](./docs/client-coverage.md#怎样避免再次遗漏)，再运行[协议与样例测试](./protocol/home/v1/README.md)，生成 `build/home-acceptance-v1.zip`，运行共享布局测试和 Android 绑定回归，验证紧凑与宽屏下的实际首页。只需要生成跨端测试包或比对某个客户端时，可[单独运行 C1](./protocol/home/v1/README.md#跨端验收包)，无需 Android 工具链。

Android 的两张 Robolectric 截图保存在 `feature/home/build/reports/home-acceptance/testDebugUnitTest/`。布局回归结果见 `feature/home/build/reports/tests/testDebugUnitTest/`。发现差异时按[回归排查步骤](./CONTRIBUTING.md#回归排查)缩小范围。

若要额外验证 Android 绑定、AAR 和四个调试 APK，运行以下命令。单独复跑 Swift 样例需要安装 `swiftc`。版本和构建产物见[核心说明](./ReVenera-Core/README.md)。

```sh
rustup target add aarch64-linux-android x86_64-linux-android
scripts/verify-rustbridge.sh
ReVenera-Core/verify-swift.sh
```

当前 Android 构建直接调用 Rust，无需布局开关。覆盖升级请使用[空白离线模拟器](./compatibility/README.md#android-模拟器切换测试)。发布检查和设备复测见[发布与测量](./ReVenera-Core/README.md#发布与测量)。

## 复跑 Android 基线

按[构建说明](./README.md#从源码构建)配置 Android、Python 及 Rust 工具链后，在仓库根目录运行以下命令。首页测试使用模拟漫画源，无需导入个人数据。

```sh
./gradlew :feature:home:testDebugUnitTest :feature:settings:testDebugUnitTest :core:datastore:testDebugUnitTest :verifyShiftLeft
```

单独复跑 A1 的存储迁移、注册表和设置联动测试。

```sh
./gradlew :core:datastore:testDebugUnitTest --tests '*HomeLayoutMigrationTest' --tests '*ImplicitDataStoreTest'
./gradlew :feature:home:testDebugUnitTest --tests '*HomeModuleRegistryTest' --tests '*HomeLayoutEditingTest.fullLegacyLayout*' --tests '*HomeLayoutEditingTest.moduleSettings*'
```

单独复跑 A2 的签名包校验、安装和设置交互测试。手动验证可按[安装说明](./README.md#安装本地模块包)依次选择两个周榜版本。

```sh
./gradlew :core:datastore:testDebugUnitTest --tests '*HomePackageStoreTest'
./gradlew :feature:settings:testDebugUnitTest --tests '*SettingsPlatformTest.signedModule*'
```

单独复跑 A3 的动态注册、多实例、离线恢复和应用导航测试。

```sh
./gradlew :core:datastore:testDebugUnitTest --tests '*HomeLayoutMigrationTest'
./gradlew :feature:home:testDebugUnitTest --tests '*HomePackageIntegrationTest' --tests '*HomePackageRouteTest.routeSigned*'
./gradlew :app:testFossDebugUnitTest --tests '*HomeNavHostTest.manageHomeModules*'
```

单独复跑 A4 的实例授权、真实数据、原生交互和排行查询测试。测试使用本机数据库与 QuickJS 测试源，不依赖线上漫画站点。

```sh
./gradlew :core:datastore:testDebugUnitTest --tests '*HomePackageStoreTest'
./gradlew :feature:home:testDebugUnitTest --tests '*HomePackageRuntimeTest' --tests '*HomePackageIntegrationTest' --tests '*HomePackageRouteTest.routeSigned*' --tests '*HomeHeaderSlotsTest'
./gradlew :feature:details:testDebugUnitTest --tests '*RankingSourceTest' :feature:explore:testDebugUnitTest
```

验证首页与应用导航的衔接，并构建两个调试版本。

```sh
./gradlew :app:testFossDebugUnitTest --tests '*NavHostTest.*ome*' --tests '*SettingsNavHostTest.settings*' --tests '*HomeShortcutsTest*'
./gradlew :app:assembleFossDebug :app:assembleFcmDebug
```

### 复跑 A5 首版验收

准备一台空白的 Android 13 或更高版本模拟器。等系统启动完成再开启飞行模式，确认移动数据和 Wi-Fi 均关闭并解锁屏幕。系统服务尚未就绪时，默认网络即使暂时为空，稍后也可能自动连上 LTE。将下方序列号换成 `adb devices` 列出的模拟器。建议使用硬件加速。

```sh
scripts/verify-home-android.sh emulator-5554
```

[脚本](./scripts/verify-home-android.sh)遇到已有的 FOSS 调试版或测试包会停止。它构建并安装应用与测试包，首尾比对应用 APK 的 SHA-256，在各阶段检查默认网络，强制停止应用后分别运行 `install`、`restart` 和 `offline`。三次都应输出对应的 `homePassed` 和 `OK (1 test)`。测试数据留在模拟器上。

只检查 F1–F3 的冷启动路径时，在另一台空白离线模拟器运行 `scripts/verify-home-android.sh emulator-5554 --reading`。Android 13 x86_64 已通过两阶段复测。第一阶段 `hideAll` 关闭所有模块，第二阶段 `readHidden` 重开后直接从「书库 → 本地漫画」导入 CBZ 并检查第 1 页。两阶段的进程号应不同。

[设备用例](./app/src/androidTest/kotlin/com/github/gwx90/revenera/HomeAcceptanceTest.kt)用两个本地 QuickJS 测试源，不访问线上站点。系统文件选择器由测试返回文件 URI，应用负责实际读包、验签、导入和图片解码。冷启动若提示读取设置超时，测试会点一次「重新读取」。

只复跑双实例交互和升级写入失败的回归测试可用以下命令。

```sh
./gradlew :feature:home:testDebugUnitTest --tests '*HomePackageRouteTest.routeSignedCopiesKeepTheirSourcesAndViewsAcrossFailureDragHideAndReopen'
./gradlew :core:datastore:testDebugUnitTest --tests '*HomePackageStoreTest.failedUpgradePreservesBothBindingsOnDiskAndReinstallKeepsLayoutWithoutGrants'
```

[modules]: settings.gradle.kts
[registry]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeModule.kt
[catalog]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeModuleCatalog.kt
[draft]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeLayoutDraft.kt
[registration-tests]: feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomePackageIntegrationTest.kt
[builtins]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/BuiltInHomeModules.kt
[layout]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeLayoutDraft.kt
[editor]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeLayoutEditor.kt
[store]: core/datastore/src/main/kotlin/com/github/gwx90/revenera/core/datastore/ImplicitDataStore.kt
[layout-store]: core/datastore/src/main/kotlin/com/github/gwx90/revenera/core/datastore/HomeLayoutStore.kt
[migration-tests]: core/datastore/src/test/kotlin/com/github/gwx90/revenera/core/datastore/HomeLayoutMigrationTest.kt
[package-ui]: feature/settings/src/main/kotlin/com/github/gwx90/revenera/feature/settings/ModulePackages.kt
[package-store]: core/datastore/src/main/kotlin/com/github/gwx90/revenera/core/datastore/HomePackageStore.kt
[package-verifier]: ReVenera-Core/src/package/archive.rs
[package-manifest]: ReVenera-Core/src/package.rs
[package-tests]: core/datastore/src/test/kotlin/com/github/gwx90/revenera/core/datastore/HomePackageStoreTest.kt
[settings-tests]: feature/settings/src/test/kotlin/com/github/gwx90/revenera/feature/settings/SettingsPlatformTest.kt
[nav-tests]: app/src/test/kotlin/com/github/gwx90/revenera/HomeNavHostTest.kt
[home-tests]: feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/
[registry-tests]: feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomeModuleRegistryTest.kt
[vm]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeViewModel.kt
[route]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeRoute.kt
[daily]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/DailyRecommendations.kt
[instance-dialog]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeInstanceDialog.kt
[package-content]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomePackageContent.kt
[package-runtime]: feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomePackageRuntime.kt
[runtime-tests]: feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomePackageRuntimeTest.kt
[header-tests]: feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomeHeaderSlotsTest.kt
[ranking-api]: feature/details/src/main/kotlin/com/github/gwx90/revenera/feature/details/data/Ranking.kt
[ranking]: feature/explore/src/main/kotlin/com/github/gwx90/revenera/feature/explore/ui/CategoryComicsViewModel.kt
[release]: scripts/verify-release.py
[db]: core/database/src/main/kotlin/com/github/gwx90/revenera/core/database/ReVeneraDatabase.kt
[dispatcher]: core/jsengine/src/main/kotlin/com/github/gwx90/revenera/core/jsengine/JsMessageDispatcher.kt
[uniffi]: https://mozilla.github.io/uniffi-rs/latest/
[android-pages]: https://developer.android.com/guide/practices/page-sizes
[windows]: https://learn.microsoft.com/en-us/dotnet/standard/native-interop/pinvoke-source-generation
[gtk]: https://gtk-rs.org/gtk4-rs/stable/latest/book/
[apple]: https://developer.apple.com/app-store/review/guidelines/
[android-code]: https://developer.android.com/privacy-and-security/risks/dynamic-code-loading
