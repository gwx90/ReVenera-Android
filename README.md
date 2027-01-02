<p align="center">
  <img src="./docs/images/logo.png" width="96" height="96" alt="ReVenera 白龙娘图标">
</p>
<h1 align="center">ReVenera</h1>

<p align="center">面向 Android 13–17 的原生漫画阅读器，采用 Kotlin、Jetpack Compose 与 Material 3 Expressive，承接 <a href="https://github.com/gwx90/ReVenera">ReVenera</a> 并在 Android 端独立演进。</p>

<p align="center">
  <a href="https://github.com/gwx90/ReVenera-Android/releases/tag/v0.2.0"><img src="https://img.shields.io/badge/Release-v0.2.0-6546B7" alt="Release v0.2.0"></a>
  <img src="https://img.shields.io/badge/Android-13%2B-24684F" alt="Android 13+">
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-565267" alt="GPL-3.0"></a>
</p>
<p align="center">
  <a href="https://github.com/gwx90/ReVenera-Android/releases/download/v0.2.0/ReVenera-0.2.0-foss.apk"><strong>下载 FOSS · ARM64</strong></a> ·
  <a href="https://github.com/gwx90/ReVenera-Android/releases/download/v0.2.0/ReVenera-0.2.0-fcm.apk"><strong>下载 FCM · ARM64</strong></a> ·
  <a href="#选择版本">x86_64 与版本选择</a> ·
  <a href="#与原版的区别">与原版的区别</a> ·
  <a href="#升级与迁移">升级与迁移</a> ·
  <a href="#开发路线图">开发路线图</a> ·
  <a href="./tools/fcm_relay_go/README.md">自建追更</a>
</p>

<p align="center">
  <a href="./docs/images/home.png"><img src="./docs/images/home.png" width="30%" alt="新版首页的漫画源菜单、每日推荐、快捷入口和继续阅读"></a>&nbsp;
  <a href="./docs/images/home-edit.png"><img src="./docs/images/home-edit.png" width="30%" alt="深色模式下编辑首页，隐藏每日推荐并将快捷入口移到顶部"></a>&nbsp;
  <a href="./docs/images/appearance.png"><img src="./docs/images/appearance.png" width="30%" alt="从外观设置进入自定义首页，切换图标、主题色和悬浮底栏"></a>
</p>
<p align="center"><sub>点击查看大图。示例书目、封面和阅读记录均为演示制作，应用不附带这些内容。</sub></p>

## 选择版本

**大多数手机选 ARM64，日常阅读推荐 FOSS。** 如果设备或模拟器的 CPU 架构是 `x86_64`，请下载右侧对应的安装包。两种架构的功能相同，每台设备只需安装一个 APK。

| v0.2.0 | ARM64（arm64-v8a，默认） | x86_64 |
| --- | --- | --- |
| **FOSS** | [下载 · 17.15 MiB](https://github.com/gwx90/ReVenera-Android/releases/download/v0.2.0/ReVenera-0.2.0-foss.apk) | [下载 · 18.13 MiB](https://github.com/gwx90/ReVenera-Android/releases/download/v0.2.0/ReVenera-0.2.0-foss-x86_64.apk) |
| **FCM** | [下载 · 17.51 MiB](https://github.com/gwx90/ReVenera-Android/releases/download/v0.2.0/ReVenera-0.2.0-fcm.apk) | [下载 · 18.49 MiB](https://github.com/gwx90/ReVenera-Android/releases/download/v0.2.0/ReVenera-0.2.0-fcm-x86_64.apk) |

- **FOSS**（`com.github.gwx90.revenera.foss`）不含 GMS 或 Firebase。可连接自建服务器，按需启用 UnifiedPush，支持 Sunup、ntfy 等分发器。
- **FCM**（`com.github.gwx90.revenera.fcm`）适合已有 Firebase 项目和私人 FCM 中继的用户。未配对时不初始化 Firebase。

两版都支持离线阅读和本机定时追更。文件名未注明架构的 APK 为 ARM64 版。校验值见 [v0.2.0 发布页](https://github.com/gwx90/ReVenera-Android/releases/tag/v0.2.0)。

安装后，从首页「本地 → 导入」打开漫画归档，或进入「漫画源」从目录选择来源。请只安装可信脚本。

## 自定义首页

从 `main` 构建的 Android 版可在「设置 → 模块」直接开关「每日推荐」「快捷入口」和「继续阅读」。开关自动保存到本机，重新启用时保留原来的位置。即使全部关闭，也能在这里找回。

展开顶部的「漫画源」菜单，就能选择参与推荐的源，或进入「管理漫画源」安装新源。

想打开应用就接着读？进入「设置 → 模块 → 自定义首页」，按住左侧的拖动手柄，把「继续阅读」移到最上方，再点「完成」。也可以长按首页空白处，或从「设置 → 外观」进入同一个编辑器。

点模块右侧的「×」可隐藏这一份并保留位置，从底栏「添加模块」可以找回。即使全部隐藏，首页仍保留「自定义首页」和设置入口。离线时也能点「恢复默认 → 完成」，恢复三个内置模块的出厂顺序，移除额外副本。已安装的包会留在设置里。

首页布局只保存在本机。升级时会保留模块顺序、隐藏状态和暂不可用模块的位置。回退到 A1 之前的版本会读取迁移前的布局，期间做的调整不会合并回新版。若布局包含额外副本，A1 和 A2 会显示默认布局并拒绝覆盖，回到 A3 后可继续使用原布局。

### 推荐和排行

来自漫画源的每日推荐会跳过已读、已下载和屏蔽的作品。点「换一批」时，优先显示上一批没出现的书。两个漫画源即使用了相同的作品编号，也会分开处理。在线排行沿用漫画源给出的顺序。

在 [iPhone 和 iPad](./apple/README.md#f1f3-本地阅读)、[Mac](./apple/macOS/README.md#本地书库与阅读器)、[Windows](./windows/README.md#首页和模块) 和 [Linux](./linux/README.md#首页模块) 上，可以保留本地书库推荐，也可以在首页模块设置里选择漫画源。选好来源，授权并保存后，首页才会读取内容。可以指定发现频道、混合多个来源，或填写标签。填写标签时优先查找匹配的分类，匹配不到再搜索。在线排行还需在漫画源管理中允许读取排行。

在 iPhone、iPad 和 Mac 上，启用在线模块后，即使本地书库为空也会优先显示已配置的内容。可以从 iPhone 与 iPad 的模块下方、Mac 的工具栏导入本地漫画。

每份模块单独授权。撤销一份后，之前显示的卡片也不能再打开，其他已授权的副本仍可用。Apple、Windows 和 Linux 只提供内置模块，具体支持范围见[各端对照](./docs/client-coverage.md#首页推荐和排行)。

### 安装本地模块包

从 `main` 构建的 Android 版可以安装签名的 `.rvp`，安装后无需重启。**同一个模块可以用多份，每一份单独配置和授权。** 例如，第一份用列表看 A 源的排行，第二份用封面网格看 B 源。

1. 打开「设置 → 模块 → 从文件安装模块」，选择[签名样例](./protocol/home/v1/README.md#android-签名安装包)中的「本周热门」1.2.0。P4 离线预览包没有签名，安装时会被拒绝。
2. 对照可信渠道提供的完整指纹，核对包名、版本和所需能力。首次安装要手动确认指纹。权限默认关闭，可以先不授权。
3. 在「设置 → 模块」打开「显示 community.weekly」，或进入「自定义首页 → 添加模块」选择 `community.weekly`。首次安装不会自动占用首页位置。
4. 再点「添加模块 → 再添加一份 community.weekly」，点「完成」保存。副本不会继承第一份的授权。
5. 回到首页，点第一份的「配置」，选择「排行列表」、已启用的漫画源和该源提供的排行周期，勾选「允许这一份查询所选源的排行」，点「保存」。第二份可以选「漫画网格」和另一个源。

只有支持排行的漫画源会出现在列表中。如果需要登录，点「去登录」进入对应源，登录后返回会自动重试原榜单。没有周榜时，选该源实际提供的周期。换显示方式会保留已加载的排行，换源要重新授权。点作品可打开对应源的详情。也可以安装「继续阅读」样例，授权后点书名即可从上次读到的位置继续。

在首页点「配置」可撤销这一份的授权。编辑时隐藏会保留配置，点垃圾桶再保存会移除这一份及其配置。「设置 → 模块 → 本地模块包」管理默认实例的授权和整包的启停、更新及卸载。

更新到 1.3.0 时需重新授权。停用会撤销所有实例的授权并暂时移走它们。卸载还会清除包内容和已选漫画源，默认保留布局，重装后可恢复位置。若不想保留位置，可在卸载时勾选「同时清除首页位置」。本机仍保留发布者指纹和版本记录，防止同名换签或降级。

**回退提醒**　保存过 A4 的实例配置后，回退到 A3 会暂时看不到已安装的外部模块。内置模块仍可使用，回到 A4 后可重新读取原配置。

## 开发路线图

Android 首页模块已通过[首版验收](./TODO.md#复跑-a5-首版验收)。[iPhone 和 iPad](./apple/README.md)、[Mac](./apple/macOS/README.md)、[Windows](./windows/README.md) 和 [Linux](./linux/README.md) 现在可以从本机书库推荐漫画，导入单本图片文件夹、ZIP、CBZ、7z、CB7 或 PDF，按章节和页码继续阅读。[下载四页测试漫画](./protocol/reading/chapters.cbz)即可离线试用。

主分支已加入[跨平台书库与手动同步](./docs/library-transfer.md)。Android 可在「设置 → 应用 → 跨平台传输范围」选择要合并的内容。用[测试书库与漫画样本](./docs/library-transfer.md#试一份不含个人数据的备份)可以核对改名后能否恢复到卷二第 10 话第 2 页。Android 已发布的 0.2.0 安装包早于这项改动。

**升级前请保留原备份。** Android 会把原书库升级到 Room v4。新备份中的分卷记录带卷名，跨设备传输前请先更新接收端。旧文件中已经丢失的章节页码无法从书名推算。[查看分章续读和恢复说明](./docs/library-transfer.md#分章续读)。

勾选表示代码已合入 `main`。安装包包含哪些功能，请以 [Releases](https://github.com/gwx90/ReVenera-Android/releases) 为准。各项的依赖、测试方法和验收条件见 [完整 TODO](./TODO.md)。

### 共享核心与原生界面

同一本书在不同设备上应能回到同一章、同一页。[ReVenera-Core](./ReVenera-Core/README.md) 用 Rust 维护业务规则和格式兼容。平台适配器提供文件授权、网络、凭据、通知、后台任务和图像解码。界面提交用户操作，按核心返回的结果显示内容、导航和提示。

Android 使用 Kotlin、Compose 和 Material 3 Expressive。iPhone、iPad 和 Mac 使用 SwiftUI 与系统 Liquid Glass，Mac 按需使用 AppKit。Windows 使用 WinUI 3 与 Fluent，Linux 使用 GTK 4 与 Libadwaita。窗口、键盘、手势、动效和无障碍遵循各平台习惯。

[共享核心迁移与验收](./TODO.md#共享核心迁移)按业务逐步替换现有代码。这里的 Rust 迁移与早期布局验证 R1–R3 分开记录。[前两阶段的验收记录](./TODO.md#rust-1-与-rust-2-验收记录)包括 Android 旧版覆盖升级、各端分卷续读和安装包检查。

- [x] **Rust 1**　[首页布局](./ReVenera-Core/src/layout_editor.rs)。统一注册、排序、隐藏、副本和保存条件。Android 的调试包和发布包使用同一实现。
- [x] **Rust 2**　[书目与阅读](./ReVenera-Core/src/reader.rs)。统一续读定位、已读标记、书签、翻页和偏好继承。双页不混排两个章节。原章缺失或分卷不明时不把进度带到其他章节。
- [x] **Rust 3**　[首页内容与模块](./TODO.md#rust-3-验收记录)。共享本地与在线推荐、排行、换批和过滤规则。Rust 校验签名包、升级版本和每份模块的操作权限。[各端验收记录](./TODO.md#各端验证)涵盖跨源同编号、重启恢复、撤销授权和损坏的升级包。
- [x] **Rust 4**　[漫画源与媒体](./TODO.md#rust-4-验收记录)。共享目录安装、登录过期、浏览分页和取图规则。详情标签可按来源指定的分类和排序打开。[各端验证](./TODO.md#rust-4-各端验证)覆盖切换账号、更新脚本、同名标签跳转和离线重连。
- [x] **Rust 5**　[个人书库与离线](./TODO.md#rust-5-验收记录)。一次阅读只调整一次收藏顺序，图片收藏区分同编号的分卷。各端共用追更、下载队列和归档目录规则。支持整包的漫画源可在[下载方式](./docs/collections.md#下载与存储)中选择版本。[各端验证](./TODO.md#rust-5-各端验证)覆盖分卷续读、断点续传、清缓存后离线阅读和版本回退。
- [x] **Rust 6**　[备份、恢复与手动同步](./TODO.md#rust-6-验收记录)。各端共用传输范围、文件匹配、去重、回滚计划和 WebDAV 覆盖检查。Android 可单独迁移本地图片书签。读入旧版备份时，只有书名的记录会保留同源同书已有的阅读位置。[各端验证](./TODO.md#rust-6-各端验证) · [复跑方法](./TODO.md#复跑-rust-6)

### 测试与维护

- [x] **T1**　移除迁移用的 Kotlin 布局算法和临时命令行工具。Rust 与 Android 共用[布局样例](./protocol/home/layout-v1-cases.json)。
- [x] **T2**　首页、详情、发现、搜索共享隔离的 Android 测试环境。按功能拆分首页、追更、阅读器和导航测试。
- [x] **T3**　共享业务规则在 Rust 中验证，各端保留桥接、存储升级和原生交互测试。首次参与开发可按[贡献指南](./CONTRIBUTING.md)选择最小验证范围。

### Rust 7–12 迁移进度

[完整计划与验收条件](./TODO.md#rust-712-迁移计划)按业务列出六端的接入范围。下一步是对齐详情互动、收藏与追更。

- [x] **Rust 7**　[历史与分章续读](./TODO.md#rust-7-验收记录)。历史中每本书只显示一次，另存每卷每章读到的页码。修复 Android 恢复和 Linux 写回时只保留一章的问题。[同书两章样本](./protocol/library/v1/multi-chapter.json)经 Android → Windows → Android 往返，上卷第 1 页、下卷第 2 页都能恢复。[Android 模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53310281415/job/165095664716)已验证升级、重启和带书库副本回退。
- [x] **Rust 8**　[漫画源、账号与找书](./TODO.md#rust-8-验收记录)。六端共用漫画源能力、筛选、分类跳转、标签、屏蔽和搜索历史规则。可用编号或受支持的链接找书。换号后旧分页失效，私密搜索不新增记录。各端保留最近 50 个有效关键词。[离线复查](./docs/browse.md#离线复查)
  - [Android 双架构与共享核心](https://github.com/gwx90/ReVenera-Android/actions/runs/53330081401)、[Windows x64 与 ARM64 安装升级](https://github.com/gwx90/ReVenera-Android/actions/runs/53330081370)通过。iPhone、iPad 模拟器各通过 20 项，macOS 原生窗口和 Linux 实窗检查通过。
- [ ] **Rust 9**　统一详情、评论、评分、收藏、图片统计和追更订阅。
- [ ] **Rust 10**　补齐高级阅读模式、图片处理和首页模块的安装、升级与授权管理。
- [ ] **Rust 11**　统一下载执行、本地书库、导入导出、旧备份转换与同步。
- [ ] **Rust 12**　清理残余重复实现，逐端验收业务一致性、原生交互和发行包升级与回退。

### 首页与模块

- [x] **H1**　用模拟漫画源和阅读记录复现首页等待、模块全隐藏后仍请求数据的问题，加入回归测试。
- [x] **H2**　布局读完就能编辑首页、使用快捷入口。历史和推荐各自加载。
- [x] **H3**　按保存的布局加载数据。多个模块共用一份订阅，最后一个隐藏后停止加载。预览和取消编辑不会发起新请求。
- [x] **P1**　发布[模块清单与版本规则](./protocol/home/v1/README.md)。[双实例样例](./protocol/home/v1/examples/layout.json)展示同一插件如何分别保存漫画源、筛选、视图和排序。
- [x] **P2**　为最近阅读、快捷计数、每日推荐和漫画源排行定义[数据格式与五种展示组件](./protocol/home/v1/README.md#数据与展示)。同一份排行可以换成网格或列表，缺少可选组件时回退到通用列表。
- [x] **P3**　约定[模块操作和授权](./protocol/home/v1/README.md#操作与授权)。周榜只查询指定漫画源。续读按漫画源和作品 ID 重新查找，优先用章节 ID 定位，保留页码。
- [x] **P4**　提供「继续阅读」和「本周热门」两个[离线交互样例](./protocol/home/v1/README.md#离线交互样例)。可点按续读卡核对第 12 话第 38 页，同时查看 A 源列表和 B 源网格，切换 13 个测试场景。
- [x] **R1**　提取首页布局计算接口。[14 组固定样例](./protocol/home/layout-v1-cases.json)和 10,000 组生成输入在切换前后结果一致。
- [x] **R2**　Android 通过 AAR 调用 [ReVenera-Core](./ReVenera-Core/README.md) 计算首页布局。Kotlin 和 Swift 绑定通过了[同一组样例](./ReVenera-Core/tests/bindings.json)。
- [x] **R3**　完成布局算法的灰度对照、冷启动和回退验证。[历史测试记录](./ReVenera-Core/README.md#r3-验证记录)保留当时的测试范围。当前构建已统一使用 Rust。
- [x] **A1**　[升级本机布局](./TODO.md#a--android-首个可安装模块)。三个内置模块各有固定的默认实例，全部隐藏也能保留。新注册的扩展默认隐藏，由用户启用。
- [x] **A2**　[从文件安装模块](#安装本地模块包)，查看包信息并管理授权。更新前检查发布者、版本和文件内容，失败时保留已安装版本。
- [x] **A3**　安装后即可添加多份，分别排序、隐藏或移除。停用和重装可保留位置，离线可恢复默认布局。
- [x] **A4**　接入最近阅读、快捷计数、每日推荐和漫画源排行。每份模块独立授权和选择视图，排行可单独选源、选周期和翻页。
- [x] **A5**　在同一 APK 上验证双实例互不干扰、重启保留布局、更新失败保留旧版、重装需重新授权。断网且没有外部模块时仍能编辑首页、导入并阅读本地漫画。

Android 的首页注册、布局和编辑均调用共享核心。[布局回归](./ReVenera-Core/tests/layout.rs)可在开发机单独运行。[升级检查](./ReVenera-Core/README.md#首页布局与升级)覆盖已有顺序、隐藏状态、模块副本和独立授权。

Android 关闭「快捷入口」后仍可从首页的「书库」打开本地漫画、历史、追更和图片收藏。下载队列在本地漫画的工具栏中。[体验优化](./TODO.md#android-体验优化)记录了排行登录提示和待优化的插件图标、首页动画。

### 多平台阅读

Apple 客户端采用 SwiftUI，在支持的系统上使用原生 Liquid Glass。Mac 还使用 AppKit 提供快捷入口和续读按钮。Windows 使用 WinUI 3，Linux 使用 GTK 4 和 Libadwaita。各端保留各自的导航、窗口和阅读手势，共享[本地归档与续读规则](./ReVenera-Core/README.md#本地漫画)。个人书库与 [13 个调试样例](./protocol/home/v1/samples/README.md)分开。联网数据和外部模块分发的进度见[跨端功能对照表](./docs/client-coverage.md)。

查看 C2 的样例模式截图（iOS 和 iPadOS 26.5），包括 [iPhone 单栏首页](./docs/images/apple-iphone-home.png)、[深色场景选择](./docs/images/apple-iphone-scenes-dark.png)和 [iPad 双栏首页](./docs/images/apple-ipad-home-dark.png)。[界面检查记录](./docs/apple-design.md#从模拟器截图发现的问题)说明了标题遮挡和深色文字对比度的修正。

- [x] **C1**　[共享测试包 v1](./protocol/home/v1/README.md#跨端验收包)固定两个样例和 13 个场景。各端可以离线核对作品顺序、同 ID 不同源的详情跳转，以及第 12 话第 38 页的续读位置。
- [ ] **C2**　[SwiftUI 原型](./apple/README.md)复用 Rust 布局，按 [Apple 端界面规范](./docs/apple-design.md)适配动态字体和宽窄窗口，iOS 26 和 iPadOS 26 起使用原生 Liquid Glass。模拟器通过了 [8 项常规测试](https://github.com/gwx90/ReVenera-Android/actions/runs/52984777561)和 [6 项窗口、朗读与快捷键测试](./apple/README.md#模拟器专项测试)，包括 iPad [分屏](./docs/images/apple-ipad-split.png)和[双窗口独立选书](./docs/images/apple-ipad-windows.png)。[2 项键盘测试](./apple/README.md#esc-与全键盘控制)验证了 Esc 取消和全键盘控制。查看[焦点选中《花房日记》](./docs/images/apple-ipad-keyboard-focus.png)与[按空格打开详情](./docs/images/apple-ipad-keyboard-selection.png)的截图。真机验收暂缓。
- [x] **C2.1**　[iPhone 悬浮标签栏](./docs/images/apple-iphone-navigation.png)提供首页、收藏、发现、分类和独立搜索。[iPad 宽屏侧栏](./docs/images/apple-ipad-navigation.png)还可进入书库与设置，[分屏窄窗口](./docs/images/apple-ipad-navigation-tiled.png)改用标签栏。支持的系统使用原生 Liquid Glass。见[主导航操作与验收记录](./apple/README.md#主导航验收)。
- [x] **C3**　[Mac 首页原型](./apple/macOS/README.md)支持独立窗口、可隐藏侧栏、菜单快捷键和布局文件导入导出。两个窗口同时编辑会提示冲突。macOS 26 及以上使用原生 Liquid Glass。查看[浅色首页](./docs/images/apple-mac-home.png)、[深色首页](./docs/images/apple-mac-home-dark.png)和[冲突提示](./docs/images/apple-mac-conflict.png)。
- [x] **C3.1**　[Mac 个人书库](./docs/images/apple-mac-library.png)支持工具栏搜索、系统设置和[按页续读](./docs/images/apple-mac-pdf.png)。⌘O 打开漫画，⌘I 导入布局。[双窗口检查](./apple/macOS/README.md#复查)覆盖命令、取消和草稿冲突。实际 VoiceOver 朗读待复查。
- [x] **C4**　[Windows 客户端](./windows/README.md)在 x64 和 ARM64 上均通过[安装、升级、卸载与书库保留检查](https://github.com/gwx90/ReVenera-Android/actions/runs/53026592028)。在未检测到开发工具的 ARM64 虚拟机上，应用从安装目录加载 WinUI 3 和 Rust DLL。200% 缩放下，模拟右键操作只收藏了选中的漫画。物理键鼠复查暂缓。
- [x] **C4.1**　[Windows 首页](./docs/images/windows-library.png)支持折叠导航窗格、搜索、[自定义首页](./docs/images/windows-settings.png)和 [PDF 阅读](./docs/images/windows-pdf.png)。已验证系统文件选择器的导入与取消、升级后续读第二页、键盘导航和 Esc 返回时的焦点恢复。已复查宽窄窗口和[系统高对比度](./docs/images/windows-contrast.png)。模拟窗口位置超出屏幕时，重开可恢复到可见区域。跨屏缩放与断开副屏后的恢复暂缓。
- [x] **C5**　[Linux 客户端](./linux/README.md)使用 GTK 4、Libadwaita 和 Rust。在 Debian 13 x86_64 的独立 Wayland 会话中验证了原生文件选择、[PDF 离线续读](./docs/images/linux-reader.png)、[沉浸阅读](./docs/images/linux-immersive.png)、缩放与[深色高对比度](./docs/images/linux-contrast.png)。已复查 [KWin Wayland 和 X11](./linux/README.md#kde-窗口管理器复查)，暂缓 Flatpak 发布。
- [x] **C5.1**　[Linux 首页](./docs/images/linux-home.png)提供[自适应书架](./docs/images/linux-library.png)、[窄窗](./docs/images/linux-narrow.png)与[折叠侧栏](./docs/images/linux-sidebar.png)，可搜索、收藏和[管理首页模块](./docs/images/linux-settings.png)。[主导航验收](./linux/README.md#验收)覆盖键盘返回、焦点恢复、取消选取与失去权限后重试。
- [x] **F1**　[本地首页与模块](./TODO.md#客户端功能与验收)。从书库、收藏或历史选取每日推荐和阅读榜。可以添加多份榜单，分别选择来源、切换视图或撤销授权。关闭全部模块后仍能进入书库、设置和编辑器。
- [x] **F2**　管理书库和历史。通过系统文件面板一次导入多本漫画，修改显示书名、批量清除历史或移除副本，保留所选原件。
- [x] **F3**　多章节漫画可从目录跳转，支持单页、双页和连续阅读、方向切换、缩放与重试。续读优先按原图在压缩包中的路径定位，前面插入新章节也能回到同一页。PDF 继续按页码恢复。

  用同一本四页漫画对照 [iPhone](./docs/images/apple-iphone-comic-resume.png)、[iPad](./docs/images/apple-ipad-comic-resume.png) 和 [Windows](./docs/images/windows-comic-resume.png) 的卷二第 10 话。在 [Linux 双页模式](./docs/images/linux-comic-spread.png)下从右向左读，绿页在右，蓝紫页在左。[Mac 首页](./docs/images/apple-mac-local-home.png)展示从个人书库续读 PDF 的入口。详见[各端实测范围和已知差异](./docs/client-coverage.md#f1f3-本地功能)。

- [x] **F4**　[管理漫画源与账号](./docs/sources.md)，按源启停、登录、退出、更新和授权。Apple、Windows 和 Linux 可用 xkcd 测试连接，或接入自己的 Komga 服务器，在「发现」查看最近入库和更新。外部脚本入口取决于分发渠道。查看[各端截图](./docs/sources.md#操作截图)和[实测记录](./docs/client-coverage.md#f4-验证记录)。
- [x] **F5**　[在线找书与阅读](./docs/browse.md)。从发现、分类、排行、搜索结果或标签打开作品。支持多源搜索、各源独立筛选和翻页、按卷选章、返回原列表和重开续读。添加 xkcd 后可搜索期号 `614` 试读。查看[各端界面](./docs/browse.md#界面截图)和[实测记录](./docs/client-coverage.md#f5-验证记录)。
- [x] **F6**　[收藏与追更](./docs/collections.md#收藏夹和追更)。按文件夹检索、批量整理和直接阅读，选择阅读后移到开头、末尾或保持原位。可以从图片收藏回到原页，按来源能力管理网络收藏、同步书目和手动检查更新。
- [x] **F7**　[按章或整包下载与离线阅读](./docs/collections.md#试读与离线重开)。可暂停、继续、优先下载、重试或取消。只有完整章节才可离线打开，清缓存会保留下载和图片收藏。查看[各端截图](./docs/collections.md#界面截图)和[实测范围与差异](./docs/client-coverage.md#b3f6f7-验证记录)。
- [x] **F8**　[设置、隐私与书库迁移](./docs/library-transfer.md)。阅读偏好分全局、设备和单本三层。支持界面锁定、合并前预览和手动 WebDAV 同步。[查看跨平台差异](./docs/client-coverage.md#b4f8b5c6-验证记录)。
- [ ] **C6**　[逐端验收记录](./docs/client-coverage.md#b4f8b5c6-验证记录)。[Android 13 模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53205652227/job/164762640053)、Windows x64 和 ARM64、Linux amd64 已验证本地续读、公开源下载、断网重启和重新联网。Mac 测试版、iPhone 和 iPad 模拟器使用应用内离线模式复查了相同流程。个人账号、系统授权及真机另行复查。

### 社区开发与共享功能

- [ ] **D1–D2**　提供模块模板、校验、预览和打包工具，支持签名验证、更新与回滚。
- [ ] **D3**　[各平台渠道初评](./docs/distribution.md)已完成。iOS 与 iPadOS 的 Release 仅开放随包源。Mac、Windows 和 Linux 提供受限构建选项。商店提交和最终签名包验收待完成。
- [x] **B1**　[共享每日推荐、搜索和章节定位规则](./protocol/rules/v1/README.md)。Android 直接调用共享 Rust 核心，八项规则只维护一份实现。固定样例和 1,000 轮随机输入的结果与旧版 Kotlin 一致。
- [x] **B2**　[漫画源接口 v1](./protocol/source/v1/README.md)用两个离线模拟源验证搜索、分页、排行、章节和登录。Android、Rust 和 Swift 通过同一批 38 个用例。F4 在此基础上增加有站点限制的网络请求和账号存储。
- [x] **B3**　[阅读、下载与存储](./ReVenera-Core/README.md#收藏与离线存储)。各端共用队列、断点和归档分章规则。Apple、Windows 和 Linux 还共享逐页保存、整包校验、网络重试和图片缓存。各端保留自己的文件选择、阅读手势、任务调度和通知。
- [x] **B4**　[书库交换 v1](./protocol/library/v1/README.md)迁移阅读进度、收藏、下载计划和可移植偏好。Android 的数据库仍由 Room 独占写入。发生冲突时重新预览，写入失败时回退。
- [ ] **B5**　[稳定版本兼容性](./compatibility/README.md)。[Android 13](https://github.com/gwx90/ReVenera-Android/actions/runs/53205731906) 已核对 FOSS 正式签名包从 v0.1.0 到 v0.2.0 的覆盖升级。Android 调试版、iPhone 和 iPad 模拟器、Mac、Windows 和 Linux 已复查书库升级与回退。保留旧版数据读取路径和 Android 首页布局的回退开关。
  - [x] [基础测试](./compatibility/README.md)覆盖版本矩阵、签名模块包互换和 Android 新旧存储实现。[持续集成](https://github.com/gwx90/ReVenera-Android/actions/runs/53217837476)同时检查规则和漫画源。
  - [x] [Android 13 离线实测](https://github.com/gwx90/ReVenera-Android/actions/runs/53217841495/job/164801266321)在切换首页布局前后都通过了八项 Rust 规则检查。覆盖安装后两个模拟源及各自登录状态均可恢复。[复跑步骤](./compatibility/README.md#android-模拟器切换测试)。
- [ ] **S1–S2**　如果现有组件无法满足实际需求，再评估带权限隔离的自定义脚本。

欢迎在 [Issues](https://github.com/gwx90/ReVenera-Android/issues) 分享你想放在首页的内容、使用的平台和具体阅读场景。

## 与原版的区别

以下对比 [Venera v1.6.3](https://github.com/venera-app/venera/releases/tag/v1.6.3) 和 ReVenera Android v0.2.0 的 Android 版。两者都支持漫画源脚本、离线阅读、图片收藏和 CBZ、EPUB、PDF 导出。

| 项目 | Venera v1.6.3 | ReVenera Android v0.2.0 |
| --- | --- | --- |
| [首页](https://github.com/venera-app/venera/blob/v1.6.3/lib/pages/home_page.dart) | Flutter 界面，首页按固定顺序展示历史、本地漫画等内容 | 原生 Compose 界面，可重排或隐藏模块，为每日推荐选择漫画源 |
| 追更 | 检查本地收藏夹的作品更新 | 支持本机定时检查，也可配对[自建中继](#自建追更)，自动同步漫画源的安装与删除 |
| 收藏搜索 | 关键词匹配，支持繁简转换 | 用 SQLite 全文索引检索收藏，统一处理繁简字 |
| 阅读显示 | 启动时请求高刷新率 | 在兼容设备上启用广色域，Android 15 及以上滑动时请求高刷新率，静止后恢复 |
| 批量下载 | 应用内调度下载任务 | Android 14 及以上交给系统的用户发起数据传输任务，Android 13 使用前台服务 |
| 网络 | Dio 与 rhttp | OkHttp 与内置 Cronet，网络配置允许时可使用 HTTP/3 |
| 应用图标 | 固定图标 | 可选「合写」「经典 V」，默认构建还可解锁「白龙娘」 |
| ARM64 安装包 | 17.03 MiB | FOSS 17.15 MiB，FCM 17.51 MiB |

## 升级与迁移

**已安装 Android 原生版**　选择相同版本（FOSS 或 FCM）和适配设备的架构即可覆盖安装，无需卸载。已安装 v0.2.0 通用包的用户可以继续使用，拆分仅减少下载体积。

**从 Flutter 版迁移**　原生版使用独立签名，无法覆盖安装同包名的 Flutter 版。请先备份。

1. 在旧版导出 `.venera` 备份，确认文件已保存到应用目录之外。另行保存需要保留的本地漫画和下载文件。
2. 如果新旧包名相同，确认备份可用后再卸载旧版。安装[所选版本](#选择版本)的 APK。
3. 打开「设置 → 应用 → 导入备份」，选择 `.venera` 文件。也可在这里导入 PicaComic 的 `.picadata` 备份。导入后核对收藏、历史和设置。

迁移为单向导入，会覆盖新版中备份所含的对应数据，并载入源脚本。备份可能含有 Cookie 和登录信息，请妥善保管，只导入可信文件。

## 阅读与管理

- **界面**　可切换动态取色、深浅主题和悬浮底栏，按需开启硬件触感反馈。
- **阅读**　从[作品详情](./docs/images/details.png)选择章节，支持连续滚动与分页阅读。在兼容设备上支持 Display P3 广色域，并适配 LTPO 可变刷新率。
- **本地漫画**　可导入 CBZ、ZIP、7z 和 CB7，导出为 CBZ、EPUB 或 PDF。使用 Android 原生 ImageDecoder 解码图片，支持 AVIF 和动图。
- **来源与检索**　通过 QuickJS-NG 运行漫画源脚本，结合全文索引与 OpenCC 繁简归一检索本地书目。
- **下载**　用 MediaStore 保存图片。Android 14 及以上使用用户发起的数据传输任务（UIDT）批量下载，Android 13 使用前台服务。
- **隐私与语言**　开启生物识别锁后隐藏最近任务中的应用截图。可为应用单独设置语言。

## 自建追更

本机定时检查默认关闭，无需部署服务器即可启用。希望由服务器代为检查时，可按 [Go 追更中继部署指南](./tools/fcm_relay_go/README.md) 配置并配对。中继只检查作品更新，不下载漫画图片。

**FOSS 和 FCM 共用漫画源同步逻辑。** 配对支持自动登记的中继后，手机安装漫画源时会自动登记，删除时同步撤销。只同步已安装的源。即使还没有收藏作品也会登记，此时不会上传登录凭据或创建检查任务。服务器尚未信任的脚本只登记标识、版本和摘要，作品仍由手机检查。

使用 UnifiedPush 时，请先安装分发器。部分国产系统会冻结后台应用，如推送延迟，请允许分发器自启动和后台运行，并将其移出冻结列表。

## 从源码构建

首次 Fork 可先阅读[贡献指南](./CONTRIBUTING.md)。只修改共享业务规则时，可以先在本机用 Cargo 运行对应测试。

使用 JDK 17 或更高版本启动 Gradle，项目指定 Gradle 守护进程使用 JDK 25。安装 Android SDK 37、NDK 28.2.13676358 和 CMake 3.22.1，配置 `ANDROID_HOME` 或在 `local.properties` 中设置 `sdk.dir`。

Android 的调试版和发布版都包含 [Rust 核心](./ReVenera-Core/README.md#kotlin-和-android)。安装 Python 3、Rust 1.89 或更高版本及 Cargo，添加两个 Android 编译目标。首次构建会下载依赖，Gradle 会自动生成绑定并打包动态库。

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew :app:assembleFossRelease :app:assembleFcmRelease
```

产物位于 `app/build/outputs/apk/{foss,fcm}/release/`。每个版本分别生成 `arm64-v8a` 和 `x86_64` 两个独立 APK，无需安装额外组件。如只需「合写」和「经典 V」图标，在命令末尾加上 `-PreveneraDragonIcon=false`，即可排除白龙娘资源和解锁入口。

默认生成未签名的 Release APK。如需签名，请在本地同时设置 `REVENERA_KEYSTORE`、`REVENERA_STORE_PASSWORD`、`REVENERA_KEY_ALIAS` 和 `REVENERA_KEY_PASSWORD`。请将签名文件保存在仓库外，勿提交凭据。

## 协议与致谢

项目代码采用 [GNU GPL v3](./LICENSE)。感谢 [Venera](https://github.com/venera-app/venera)、[ReVenera](https://github.com/gwx90/ReVenera) 的贡献者、漫画源作者与 [EhTagTranslation](https://github.com/EhTagTranslation/Database) 翻译社区。悬浮底栏的交互设计参考了 [PixelPlayer](https://github.com/PixelPlayerHQ/PixelPlayer)。

白龙娘角色原设来自 [ZipZipPipe《龙娘三视图》](https://www.bilibili.com/opus/1238613841710940181)，图标经 AI 辅助改绘。默认安装包中的[白龙娘图标](./app/src/dragonIcons/res/drawable-xxxhdpi)及本页使用的相应图像仅供非商业使用，与代码许可分开。
