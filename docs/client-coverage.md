# 从 Android 到原生客户端的功能对照

[开发顺序与验收](../TODO.md#客户端功能与验收)按用户操作拆分。这里记录每项工作要覆盖哪些入口、已有原型能证明什么，以及需要补测的行为。平台共用作品标识、权限与阅读结果，导航位置、手势和系统服务按平台设计。

## 桌面端对齐基线

对照版本 `532cd85` 的 Android 路由、书库快捷入口和设置清单。当时的 Mac 只提供样例侧栏和布局文件，⌘O 用于布局。Windows 当时尚无客户端。先按 C2.1 已经能操作的内容补齐桌面入口，后续按 F1–F8 替换仍依赖漫画源、章节、下载和账号的页面。

| 操作 | Mac 验收 | Windows 验收 |
|---|---|---|
| 启动、浏览与查找 | 默认打开个人书库，从侧栏进入首页、收藏、发现、分类和追更，用工具栏搜索 | 默认打开个人书库，在导航窗格切换这些页面，缩窄后仍能搜索、返回和进设置 |
| 独立于首页的操作 | 隐藏全部模块后可进本地、历史、追更、图片收藏、源管理、系统设置和布局编辑 | 同样逐项检查。用键盘与右键进入详情、收藏和阅读 |
| 文件与阅读 | ⌘O 选择 PDF，⌘I 选布局。两窗口选不同书，切换焦点后取消、返回、保存过期草稿 | Ctrl+O 导入 PDF，拒绝授权、重复、损坏或取消后仍可使用原书库 |
| 恢复与辅助功能 | 重开能查到书、星标与历史，收起侧栏后键盘仍可用，复查 VoiceOver | 重开检查窗口、阅读位置、焦点和历史。检查对比度、跨屏缩放、安装与升级 |

### Linux 开工检查

在 Android 版本 `6f33bde` 上核对 [主页面与路由](../app/src/main/kotlin/com/github/gwx90/revenera/AppRoutes.kt)、[书库入口](../core/designsystem/src/main/kotlin/com/github/gwx90/revenera/core/designsystem/LibraryStrip.kt)及[设置分区](../feature/settings/src/main/kotlin/com/github/gwx90/revenera/feature/settings/SettingsCatalog.kt)。此时仓库还没有 Linux 客户端。以 Mac、Windows 已可操作的本地流程为 C5 验收范围。

| Android 入口 | Linux 验收方式 |
|---|---|
| 首页、收藏、发现、分类、追更 | 原生侧栏可达。收窄后能从标题栏重新打开，选中页面后自动收起 |
| 历史、本地、追更、图收 | 首页提供四个快捷入口。隐藏所有模块后仍能从侧栏访问，追更与图片收藏说明服务状态 |
| 搜索、来源、设置和模块 | 搜索后进详情再返回，保留关键词和焦点。可从侧栏进来源与设置，编辑模块时可取消、重排和恢复默认 |
| 本地导入、详情和阅读 | 验证选择文件、取消、失去访问权、重新选择和重名。断网重启后从首页、收藏与历史打开同一本书并核对实页 |
| 在线数据、下载、账号与备份 | 按 F4–F8 分别补齐。C1 只重放离线协议，不能证明真实源可用 |

## 当前差距

| 操作 | Android 基准 | iPhone 和 iPad | Mac | Windows | Linux |
|---|---|---|---|---|---|
| 初次打开 | 首页、收藏、发现、分类，宽屏另有追更 | 五个标签含搜索，iPad 宽屏侧栏另列书库和设置 | 原生侧栏含五个常用页面和书库，工具栏搜索，系统设置 | 导航窗格含五个页面、书库和设置，搜索在内容上方 | 宽窗侧栏含五个常用页面、书库和管理入口，窄窗用 F9 展开，标题栏搜索 |
| 管理首页 | 可安装包、添加副本和分开授权 | 设置 → 模块，支持列表、网格和横向书架 | 系统设置与窗口编辑器共用个人布局，保留冲突检查 | 设置里可选来源、调序并切换列表、网格和轮播 | 在原生偏好设置中启停、排序、添加和配置，取消时放弃草稿 |
| 本地找书与阅读 | 导入、详情和选章 | 系统文件面板导入、分卷选章、滚动、翻页和缩放 | ⌘O 选书，工具栏搜索，方向键翻页 | Ctrl+O 选书，按书名搜索、上下文菜单收藏，支持双页 | Ctrl+O 选书，右键或 Shift+F10 打开书目菜单，F11 全屏阅读，工具栏常显或自动隐藏 |
| [在线找书与阅读](./browse.md) | 推荐、排行、分类、搜索、标签、详情与选章 | 发现与排行、在线分类和多源搜索，分卷、轻扫与缩放 | 工具栏打开在线搜索和分类，方向键翻页，Esc 关闭 | 导航窗格进入在线搜索，按来源重试，章节菜单和页码框定位 | Ctrl+3 发现，Ctrl+4 分类，Ctrl+F 选搜索范围，按 Esc 回到原封面 |
| [收藏与追更](./collections.md#收藏夹和追更) | 多文件夹、图片收藏、网络同步与更新提醒 | 在收藏页整理书目，长按作品操作，阅读工具栏收藏图片 | 侧栏显示更新，右键整理书目，原生分享和导出 | Ctrl+F 过滤收藏，管理菜单批量移动或复制，系统分享 | 侧栏打开追更，从原生偏好设置调整收藏行为，保存图片或复制到剪贴板 |
| [下载与离线](./collections.md#下载与存储) | 章节与整包下载，使用系统服务 | 从收藏、设置或侧栏进下载管理，后台受系统时限约束 | 侧栏查看多窗口共享的下载队列 | 从本地书库或导航窗格管理队列，最小化继续下载 | 从侧栏管理离线章节、队列和缓存，重启接续 |
| [备份与隐私](./library-transfer.md) | 保留原生备份，另可导入导出 JSON | 系统认证和任务切换遮蔽 | 保护窗口与设置面板 | Windows Hello 和窗口遮蔽 | Adwaita 设置、本机密码和 Ctrl+L |
| 关闭后再打开 | 保存章节、收藏与下载 | 保存星标、最近阅读、布局、页码和归档页键 | 共享书库和历史，各窗口独立保存选择 | 恢复书库、星标、历史、页键、布局和窗口位置 | 恢复书库、星标、历史、页键、布局、窗口尺寸和分区 |

### 漫画源与搜索

用[云帆和第二个书架](./browse.md#离线复查)在六端复查。编号 `007`、同名标签、不同账号和分页各有独立的测试输入。[Rust 8 验收记录](../TODO.md#rust-8-验收记录)区分共享规则、客户端接入和原生测试。

1. 普通搜索添加 51 个不同关键词，再次输入其中一项，重启应保留最近 50 个且没有重复项。删除一个应剩 49 个。清空并重开应为 0。私密搜索不改变旧记录。
2. 检查换号前后的分页。错误口令不改变当前账户。换号成功后旧结果不能接到新账户下。聚合搜索中一个源过期，其他来源仍可打开。
3. 切换简体、繁体与英文界面，核对标签标题、分类参数和排行榜周期。用鼠标、触摸或键盘选择同名的两个「海洋」，分别进入搜索和分类。

### 分章续读

在空白测试书库里用[同书两章的备份](../protocol/library/v1/multi-chapter.json)复查。复制一份[离线测试源「云帆」](../protocol/source/v1/browse.js)，只把目录里的 `'01': '启程'` 改为 `'e/2': '启程'`，让「风眼」的上下卷使用同一章节编号。保留原文件供其他测试使用。各端测试程序已按此构造目录。[查看验收记录](../TODO.md#rust-7-验收记录)

1. 导入预览应显示 2 条在线进度。取消后检查原书库未变。确认合并后重启，再导出核对两个章节标识和页码。
2. 在漫画源中打开对应作品，让目录匹配备份中的摘要。首页和历史只显示一本。继续阅读应到下卷第 2 页，从目录点上卷应到第 1 页。反转卷序后再试。
3. 切到另一个同编号作品，确认不会沿用本书进度。只下载一卷时，缺失的另一卷不得把页码写到当前卷。
4. 开启私密阅读，翻页后退出，检查原位置和历史顺序。清除一部作品的历史后，复查两章都已移除，其他来源的同编号作品和收藏仍在。

### 首页推荐和排行

Android 在每日推荐中选源和标签，通过签名模块配置排行。iPhone、iPad、Mac、Windows 和 Linux 使用内置在线推荐与排行，保留本地书库、收藏和历史范围。各端使用同一套 [Rust 规则](../ReVenera-Core/README.md#首页内容和模块)。Apple 用 SwiftUI，Windows 用 WinUI 3，Linux 用 GTK 4 和 Adwaita。

1. 在编辑器里选源后取消，确认首页没有读取草稿的列表。授权并保存后验证默认发现频道，再指定其他频道。Apple 和 Linux 只在已授权模块加载过频道后才显示可选频道。
2. 选择两个来源，检查同 ID 的两本书可以分别打开。添加标签，核对分类优先、无匹配分类时搜索和单源请求失败时的表现。让其中一本已读、下载或命中屏蔽词，刷新后确认它从推荐消失。
3. 放置两份排行，分别选择来源、周期和视图。确认未授权、需要登录、加载更多、隐藏和重启。撤销其中一份的授权后操作它的旧卡片，确认无法打开，另一份仍可用。
4. 停用或替换来源，再尝试打开旧卡片。确认不会改用其他来源。检查[渠道限制](./distribution.md)，受限构建不能通过已有配置读取外部脚本。

### F1–F3 本地功能

[iPhone 和 iPad](../apple/README.md#f1f3-本地阅读)、[Mac](../apple/macOS/README.md#本地书库与阅读器)、[Windows](../windows/README.md#验收) 和 [Linux](../linux/README.md#验收) 使用平台原生界面。首页支持 128 个模块实例，包含已隐藏的实例。以下用例只需要本地书目。

1. **F1** 在模块设置添加每日推荐和两份本地阅读榜，分别选择收藏列表和历史网格。为两份榜单授权后撤销其中一份，确认另一份仍能打开作品。再改来源，确认原授权不会沿用。关闭全部模块并重启，从书库进入漫画，再回设置恢复默认。
2. **F2** 取消系统面板，再分别选择损坏文件、[测试书](../protocol/reading/chapters.cbz)和同名文件。检查只有一份有效副本。同时选择有效书、同名书和损坏的压缩包，核对成功项、失败项和外部原件。改显示书名、收藏、移走外部原件，确认仍可阅读。恢复书名时优先用 `metadata.json` 的标题，其次用文件名。多选清除部分历史，检查未选记录的进度不变，保留所有书和收藏。单独确认删除书库副本，检查原件仍在。
3. **F3** 从目录打开卷二第 10 话。第一张是三条浅色横线的绿页，第二张是四条横线的蓝紫页。分别按向左、向右、向下切换分页和连续模式。横向双页检查阅读顺序与章末单页。放大后改变窗口尺寸，重开并从首页、收藏、历史逐一对照图片。前面插入一页后检查稳定页键。让副本暂时不可读再恢复权限，重试后核对进度。

[共享读取器](../ReVenera-Core/README.md#本地漫画)按包内路径找回图片，支持 ZIP、CBZ、7z、CB7 和单本图片目录。PDF 继续使用各端原有阅读器。这五个客户端暂未接入 Android 的整库重建、旧版数据库导入和 CBZ、EPUB、PDF 导出。GIF 与 WebP 仅读取首帧，暂不支持 AVIF、HEIC、HEIF 和加密包。F4 的在线排行按源授权，本地推荐与阅读榜继续使用个人书库。下载、备份和跨设备同步分别按 F7 和 F8 验收。

#### 复查记录

| 平台 | 已复查的流程 | 复查范围 |
|---|---|---|
| Android | API 33 x86_64 空白模拟器启用飞行模式，先隐藏三个模块，再结束进程。新进程从「书库」导入并打开 CBZ 第 1 页。两阶段均通过，首尾 APK 校验值一致 | [离线脚本](../TODO.md#复跑-a5-首版验收)在各阶段检查无默认网络。选择器由测试提供文件 URI。手机与宽屏导航、隐藏模块不订阅计数、压缩包与书库另通过 35 项测试 |
| iPhone 和 iPad | [iPhone 测试](https://github.com/gwx90/ReVenera-Android/actions/runs/53115211578/job/164477812857)和 [iPad 测试](https://github.com/gwx90/ReVenera-Android/actions/runs/53115211578/job/164477812795)各通过 11 项。退出应用并重启，从首页打开卷二第 10 话。比较 [iPhone](./images/apple-iphone-comic-resume.png) 和 [iPad](./images/apple-ipad-comic-resume.png) 各自重启前后的正文，绿底与三条浅色横线相同，正文内差异为 0 像素 | [重启用例](../apple/Tests/UI/ReaderUITests.swift)将测试书预放进独立书库。导入另由[书库测试](../apple/Tests/ReaderLibrary/main.swift)覆盖。比较截图附件 `Reader-ThirdComicPage` 和 `Reader-ReopenedComicPage`，只比较漫画区域。状态栏和控件未计入。真机暂缓 |
| Mac | [原生窗口](./images/apple-mac-local-home.png)检查 4 个快捷入口、续读按钮的可访问名称，点击后验证打开 PDF 第 2 页。Debug 与 Release 构建通过 | [实窗测试](../apple/macOS/App/ReaderReview.swift)另覆盖双窗口、文件面板取消和布局冲突。多卷图片、调序和缺页由共享 Swift 测试核对 |
| Windows | [x64 和 ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53115211495) 均通过模块视图迁移、独立授权、轮播和续读验证。比较[章首绿页](./images/windows-comic-resume.png)和[滚动后的蓝紫页](./images/windows-comic-scroll.png) | 实窗使用隔离书库，另验高对比度、安装和升级。物理键鼠及跨屏缩放暂缓 |
| Linux | [原生文件面板、章节与书目管理](../linux/README.md#验收)通过 87 项 Wayland 窗口检查，另通过 12 项 Rust 单元测试和 13 个协议场景 | 另用 KWin Wayland 和 X11 复查显示、隐藏、唤回和退出，各通过 6 项检查。使用 GTK 文件面板，完整 Plasma 的文件门户待验 |

**Android 关闭快捷入口时**，[书库菜单](../feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeModuleList.kt)仍能打开本地漫画、阅读历史、追更与图片收藏。[下载队列从本地漫画进入][shell]。使用[手机和宽屏测试][tests]检查关闭期间的导航，使用[离线模拟器](../TODO.md#复跑-a5-首版验收)验证冷启动后导入。

[iOS 启动代码](../apple/App/ReVeneraApp.swift)默认打开本机书库。[主导航测试](../apple/Tests/UI/ReaderUITests.swift)从空书库和独立测试书目检查找书路径。[原型回归](../apple/Tests/UI/HomeUITests.swift)显式启用 `-homeSamples`。测试书目、布局和阅读记录不写入个人书库。[Mac 启动代码](../apple/macOS/App/ReVeneraMac.swift)沿用这套隔离方式，Release 不包含 `HomeSamples`。[Windows 检查程序](../windows/Checks/Replay.cs)和 [Linux 示例程序](../linux/examples/replay.rs)独立重放离线场景。

[原型窗口恢复](../apple/Shared/HomeSession.swift)和[续读目标](../apple/App/BookView.swift)继续用于协议回归。个人书库使用[实际阅读器](../apple/App/ComicReader.swift)。验收时须核对图片，不能只看目标页码。

### 从样例过渡到真实页面

[内容规则](../protocol/rules/v1/README.md)已覆盖推荐、搜索和章节定位。[漫画源接口](../protocol/source/v1/README.md)已用离线脚本验证两源同 ID、账号隔离与取消。[F4](./sources.md) 已将管理、登录和授权接到各端原生入口。[F5](./browse.md) 在这些来源上支持找书、查看详情和按章阅读。[F6 和 F7](./collections.md)支持收藏与追更、图片管理和离线阅读。[Rust 5](../TODO.md#rust-5-验收记录) 加入整包选项、共用下载队列规则和归档分章。[Rust 4](../TODO.md#rust-4-验收记录) 后，各端共用漫画源安装、会话写入、标签跳转、分页、图片请求和缓存规则。Android 保留 JNI 和原有存储，Apple、Windows 和 Linux 用 SourceShelf 管理漫画源与下载。受限构建只显示随包源，详见[分发渠道](./distribution.md)。

### F4 验证记录

应用代码对应 [`06b79f0`](https://github.com/gwx90/ReVenera-Android/commit/06b79f05f1863e5ec83033b60e9005902ed52c67)。[共享核心流水线](https://github.com/gwx90/ReVenera-Android/actions/runs/53133157818)在 Linux、Windows 上运行 Rust 和 QuickJS-NG 测试，另检查 Android、Swift 绑定及 iOS 设备与模拟器框架。[后续提交](https://github.com/gwx90/ReVenera-Android/commit/868ad28d373e6a4d2f5f3dbcbfa66cbc21ea0ac7)只改动 Apple 的界面测试，[共享核心复查](https://github.com/gwx90/ReVenera-Android/actions/runs/53139417383)的 5 项任务均通过。可按[操作截图](./sources.md#操作截图)对照原生界面。

| 平台 | 已验证 | 后续复查 |
|---|---|---|
| Android | 63 项 JS 引擎、49 项漫画源、5 项首页排行测试通过，FOSS Debug Kotlin 编译成功。[Android 回归](https://github.com/gwx90/ReVenera-Android/actions/runs/53133157818/job/164533999672)同时通过迁移和双架构检查。未登录可直达源详情 | 真机上的网络切换、第三方网页和登录过期 |
| iPhone、iPad、Mac | [Swift 真实绑定](../apple/Tests/SourceShelf/main.swift)覆盖目录、登录方式、周期、同 ID 隔离、重启和受限模式。[Mac](https://github.com/gwx90/ReVenera-Android/actions/runs/53133157717/job/164533999243) 的 Debug 和 Release 均编译成功，另验证双窗口与恢复 | 新页面 VoiceOver、设备钥匙串、真实站点网页登录，移动真机暂缓 |
| Windows | [C# 通过原生桥接](../windows/Checks/SourceChecks.cs)验证授权、切换、更新、过期、取消和受限渠道。[x64](https://github.com/gwx90/ReVenera-Android/actions/runs/53133157715/job/164533999055) 和 [ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53133157715/job/164533999352) 均验证原生登录、返回原榜、保护密钥、退出、无榜预览和安装升级 | 真实网站和 WebView2 缺失时的恢复 |
| Linux | Release 的[完整实窗测试](../linux/tests/wayland.py)通过 100 项。漫画源相关 13 项验证安装、授权、错误密码重试、返回日榜、切换、停用与删除。临时 HTTPS 服务验证 WebKitGTK 和 Secret Service 重启恢复。KWin Wayland、X11 分别验证 xkcd 安装和无榜提示 | 完整 Plasma 会话中的文件门户和主题，Flatpak 沙盒 |

**Apple 模拟器回归**

[iPhone 17 Pro](https://github.com/gwx90/ReVenera-Android/actions/runs/53139417499/job/164565354478) 和 [iPad Pro 13 英寸](https://github.com/gwx90/ReVenera-Android/actions/runs/53139417499/job/164553535375) 在 iOS 和 iPadOS 26.5 上各通过 13 项，包括离线添加 xkcd、大字号下进入漫画源管理、取消文件夹导入和重启恢复首页。

iPad 的[首次运行](https://github.com/gwx90/ReVenera-Android/actions/runs/53133157717/job/164533998981)没有等到导入图片文件夹的「取消」按钮。[复跑](https://github.com/gwx90/ReVenera-Android/actions/runs/53133157717/job/164543764932)成功取消了导入，但 XCTest 在定位首页开关时多次重试，整个用例超出 3 分钟。两次均通过了漫画源测试。随后将两个流程拆成[独立用例](../apple/Tests/UI/ReaderUITests.swift)，分别检查默认快捷入口和隐藏所有模块后的入口。单项时限保持不变。首次未出现弹窗的原因仍待确认。

iPhone 在[拆分后的首次运行](https://github.com/gwx90/ReVenera-Android/actions/runs/53139417499/job/164553534936)中，旧样例的后台状态检查失败。录屏显示已回到系统主屏幕。保留原断言，在同一提交上单独复跑通过。未确定首次失败的原因。

共享核心已联网读取 xkcd，Komga 按公开接口用受控响应验证。目录内各第三方站点的兼容性、真实私人账号、完整联网阅读和离线重开由 C6 分别记录。

### F5 验证记录

先按[离线步骤](./browse.md#离线复查)复查同一批作品，核对作品归属与正文图片。联网验证另列。

| 范围 | 已核对的行为 |
|---|---|
| Android | [QuickJS 对照](../feature/details/src/test/kotlin/com/github/gwx90/revenera/feature/details/DetailsContractTest.kt)检查发现游标、分类参数、搜索排序、日榜、详情与上下卷，解码下卷第 1 页并与原 CBZ 字节比对。发现、搜索、详情、阅读器共 249 项在单个 Gradle 工作进程中复跑通过。[Android CI](https://github.com/gwx90/ReVenera-Android/actions/runs/53154157096/job/164599875900)通过 A3 迁移、JNI 回归、双架构编译及 FOSS 调试包构建 |
| 共享核心 | [接口](../ReVenera-Core/tests/shelf.rs)和[模拟传输](../ReVenera-Core/src/shelf/tests.rs)验证重复游标、旧版分类链接、选项、同源并发、迟到响应、图片引用跨源与重装失效。动态分类故障不影响发现和搜索。35 项离线测试通过，另有 xkcd 联网测试。[兼容性检查](https://github.com/gwx90/ReVenera-Android/actions/runs/53154157096)通过 Linux、Windows 和 Swift 绑定验证 |
| iPhone、iPad 和 Mac | [Swift 模型](../apple/Tests/Sources/main.swift)与[实际绑定](../apple/Tests/SourceShelf/main.swift)验证筛选、过期响应、分页重试、跨源隔离、选章与四张 PNG |
| iPhone 和 iPad 模拟器 | [iPhone](https://github.com/gwx90/ReVenera-Android/actions/runs/53154157082/job/164599875858) 和 [iPad](https://github.com/gwx90/ReVenera-Android/actions/runs/53154157082/job/164599875880) 各通过 14 项界面测试。分开正文和按钮的触控范围，修复点「下一页」误收起工具栏的问题。[跨卷测试](../apple/Tests/UI/ReaderUITests.swift)核对翻页按钮至少为 44 × 44 点，从上卷第 1 页翻到下卷第 2 页。终止应用后重开同一本书，两端的[正文区域](./browse.md#界面截图)均与各自退出前的截图逐像素一致 |
| Mac 窗口 | [Debug、Release 和实窗检查](https://github.com/gwx90/ReVenera-Android/actions/runs/53154157082/job/164599875606)通过。先在[发现页](./images/apple-mac-online-discover.png)的辅助功能树中定位《风眼》，再用搜索得到的作品标识呈现详情，核对「开始阅读」按钮。单独的测试窗口显式启用辅助功能环境。实际 VoiceOver 朗读另验 |
| Windows | [C# 与 Rust 互调](../windows/Checks/BrowseChecks.cs)验证两源搜索、筛选、取消、排行、分卷、页图字节、进度重开与清空历史。[x64](https://github.com/gwx90/ReVenera-Android/actions/runs/53153550837/job/164597954317) 和 [ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53153550837/job/164597954624) 的 WinUI 实窗验证自选范围、取消、切换章节顺序、下卷第 2 页续读和返回两页搜索结果。两者均通过高对比度、安装和升级检查 |
| Linux | [Wayland 实窗](../linux/tests/wayland.py)共通过 120 项，其中 20 项 F5 离线检查覆盖分类、同 ID 作品、标签与相关推荐、跨卷和返回焦点。重启前后下卷第 2 页截图一致。[KWin](../linux/tests/kwin.py) 的 Wayland 和 X11 各通过 7 项 |

共享核心已联网读取 xkcd 第 614 期、详情和 PNG。[Linux Release](../linux/README.md#验收) 从添加来源、输入期号到实际显示正文、工具栏自动隐藏和返回后焦点恢复，5 项联网检查通过。Komga 使用受控响应核对书库、搜索、分册和图片请求。未连接真实私人服务器。在线收藏、下载和离线重开见 [F6、F7](./collections.md)。实际发行包和各渠道联网能力留在 C6。

### B3、F6、F7 验证记录

先看[分平台入口和复测步骤](./collections.md)。以下用例区分本地应用运行、模拟器、真实公网与受控数据。

| 范围 | 可复查的结果 |
|---|---|
| Android | [Room 与收藏测试](../feature/favorites/src/test/kotlin/com/github/gwx90/revenera/feature/favorites/RemoteFavoritesTest.kt)对照同一份网络收藏脚本和文件。修复重命名时 Room 先发布新列表导致选中项丢失的问题。该用例另连续复跑 4 次通过。数据库、收藏、追更、下载、阅读器和详情共 215 项通过。A3 迁移另通过 27 项。[Android 构建](https://github.com/gwx90/ReVenera-Android/actions/runs/53165168466/job/164634434802)还验证了两种 ABI 和切换 Rust 规则后的调试包 |
| 共享核心 | [来源和存储](../ReVenera-Core/tests/shelf.rs)、[受控传输](../ReVenera-Core/src/shelf/tests.rs)等共 51 项离线测试通过。模拟超时、断网、写入限额、缺页和图片损坏。暂停、删除和撤销来源权限后，迟到的响应不会使未完成章节变成可读。另联网下载 xkcd 第 614 期，清缓存、移除来源并重开后逐字节对照正文 |
| 跨端顺序与追更 | 先下载下卷再补上卷，或在两卷入队后优先下载下卷，均按原目录离线阅读。按 Android 的[日期规则](../feature/follow/src/main/kotlin/com/github/gwx90/revenera/feature/follow/FollowChecks.kt)读取作品更新时间和中英文标签日期，核对跨日、位数变化和无效日期 |
| 大图与缓存 | Linux 单独运行 `large_pages_are_decoded_individually_and_cache_is_bounded`，解码 4096 × 4096 RGB 图片并拒绝宽 32,769 像素的输入。写入 24 个各 2 MiB 的缓存条目后保留 32 MiB，撤销后归零。此测试进程峰值 RSS 为 57,848 KiB，实际设备的渲染内存需分开测量 |
| Apple 绑定 | [Swift 回放](../apple/Tests/SourceShelf/main.swift)和[框架构建](https://github.com/gwx90/ReVenera-Android/actions/runs/53165168466/job/164634434853)通过。测试对照同编号作品、三种阅读后排序、跨文件夹转移、JSON 往返、网络同步冲突、下载暂停重启、停源后阅读和独立图片副本 |
| iPhone 和 iPad 模拟器 | iOS 和 iPadOS 26.5 的 [iPhone](https://github.com/gwx90/ReVenera-Android/actions/runs/53161557369/job/164623053802) 和 [iPad](https://github.com/gwx90/ReVenera-Android/actions/runs/53167800687/job/164642730195) 各通过 15 项界面测试。[离线重启用例](../apple/Tests/UI/ReaderUITests.swift)下载两卷，清缓存、结束进程、停用测试源，重开下卷后收藏第 2 页。翻回第 1 页退出，再从图片收藏打开。两端的正文区域分别为 1206 × 1608、1815 × 2420 像素，同一设备两次显示的第 2 页逐像素一致 |
| Mac | [原生窗口检查](https://github.com/gwx90/ReVenera-Android/actions/runs/53167311520/job/164641203615)核对单独下载下卷、离线阅读入口、双窗口及恢复。Debug 和 Release 均通过 |
| Windows | [.NET 与 Rust](../windows/Checks/CollectionChecks.cs)核对旧星标、缺少原件的收藏、文件往返、分页同步、三种阅读后排序、授权中断与恢复、断网后原图和收藏图片。[x64](https://github.com/gwx90/ReVenera-Android/actions/runs/53164235890/job/164631506589) 和 [ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53164235890/job/164631506348) 实窗均通过收藏标签筛选、网络文件夹、手动查更、卸源后离线阅读和图片书签检查。高对比度、用户级安装和升级保留书库均通过 |
| Linux | [GTK 实窗](../linux/tests/wayland.py)验证阅读后排序、手动检查、网络收藏与本地书目、原页定位，清缓存并删除来源后在离线进程重新打开下卷第 2 页。隔离 D-Bus 会话验证追更动作在运行中和冷启动时的跳转及返回。Sway 分组通过 158 项离线检查，其中收藏和离线流程、书单交换及通知分别为 24、9、4 项。[KWin](../linux/tests/kwin.py) 的 Wayland 与 X11 各通过 9 项 |
| Linux 公网 | 从 [Debian 包](../linux/README.md#验收)解出的 Release 程序搜索并下载 xkcd 第 614 期。清缓存、移除来源并重启后，通过下载页打开。线上与离线两张完整窗口截图逐像素一致。共通过 7 项检查 |

iPhone 的[后续构建](https://github.com/gwx90/ReVenera-Android/actions/runs/53164235945/job/164631507026)通过了离线重启和原页收藏检查。另一个在线跨卷用例在等待下卷第 1 页时超时。录屏显示的是绿色三条纹，XCTest 在超时后取得的辅助功能标签同样为「下卷 · 归途 · 第 1 / 2 页」。iPad 使用相同的应用和测试代码通过了这两项。[iPhone 保留原断言重跑](https://github.com/gwx90/ReVenera-Android/actions/runs/53167800687/job/164659276666)也通过全部 15 项。

**仍需在目标设备验收。** 真机测试按计划暂缓。联网用例没有访问私人 Komga 或个人网络收藏账号。真实账号、系统通知投递和冷启动点击、后台时间耗尽、用户文件选择与系统分享面板等按平台留在 C6。移动商店构建不加载云帆脚本。Android 继续支持推送中继，其他客户端使用应用内检查。各端可选按章或整包下载，具体选项取决于漫画源。整包传输用本地响应和真实归档验证，第三方整包服务仍需单独复查。

### 后续页面检查

| 现有行为 | 实施时怎么检查 |
|---|---|
| [本地书库](../apple/App/LibraryScreens.swift)读取独立封面、第一张正文或 PDF 首页。[样例封面](../apple/App/ReadingStyle.swift)用来源与作品 ID 选择[内置插画](../apple/App/CoverArt.swift) | F2、F5 加载本地和远程封面。使用两本 ID 相同但封面不同的书快速滚动、断网和重试，确认缓存不串图，失败有占位，样例插画不出现在用户书库 |
| [调试样例的排行榜](../apple/Shared/HomeLibrary.swift)只接受周榜，[标题和错误提示](../apple/App/HomePanel.swift)写在组件里 | F1、F4 根据源实际提供的榜单和周期显示标题。测试只提供日榜的源。缺源能去管理，缺授权能配置，需要登录能去登录，网络错误可单独重试 |
| [原型测试](../apple/Tests/UI/HomeUITests.swift)按总宽判断双栏，主导航按实际内容区排快捷入口 | F1 接入榜单时用侧栏展开后剩余的内容区验证[双栏条件](../apple/Shared/ReadingLayout.swift)。在同一 iPad 窗口开合侧栏，让可用宽度跨过 744 pt，检查重排、焦点、最后一行和选书状态 |
| [Mac 文件菜单](../apple/macOS/App/ReVeneraMac.swift)将 ⌘O 留给漫画，⌘I 导入布局 | 两个窗口选择不同漫画，依次验证漫画文件和 JSON 类型、取消、返回及布局冲突。另测授权读写后重新打开 |
| [Mac 布局](../apple/macOS/Model/MacLayout.swift)分别保存个人实例和样例草稿 | F1 验证增加副本、暂时缺失、卸载和恢复后的顺序。遇到不支持的文件版本保留原件，导入不能授予历史或漫画源权限 |
| [Windows 导航](../windows/App/ReaderWindow.cs)根据窗口宽度收起窗格 | 关闭主页模块，从侧栏进入本地漫画。在窄窗口中筛选、右键收藏、打开、返回，切换显示器后复查焦点和缩放 |
| [Linux 侧栏](../linux/src/ui.rs)在宽窄窗口间切换 | 从窄窗侧栏选收藏，按 Ctrl+1 回首页后拉宽窗口，检查标题、选中行和实际内容。撤销书库副本的读取权限，检查重试与返回 |

### B4、F8、B5、C6 验证记录

[迁移与设置指南](./library-transfer.md)列出各端入口和可携带的字段。B4、F8 记录实现和有样本可复现的行为。B5、C6 继续按实际运行的系统、安装渠道与授权范围验收。

| 平台 | 本地阅读、恢复和回退 | 公开源与离线 |
|---|---|---|
| [Android 13 x86_64](https://github.com/gwx90/ReVenera-Android/actions/runs/53205731906/job/164762903725) | 离线安装 FOSS v0.1.0 后升级至 v0.2.0，签名与安装文件摘要吻合，UID 保持不变。独立包名的调试版从 b2a8baa 升级到 c1201fb，在设置里合并书库，重启、回退、再升级均从首页续读到第二话第 2 页。Room v3 样本覆盖改名、归档第 4 页、在线重名章节、冲突和存储错误。原生备份与跨平台书库分开测试。覆盖原生历史时清除上次迁移留待匹配的进度。Apple 芯片 Mac 上以 JDK 25、SDK 37 运行 c1201fb 的 FOSS Debug 与全部库模块的 1,281 项测试，无失败和跳过。规则检查 290 个文件无违规 | [五次启动](https://github.com/gwx90/ReVenera-Android/actions/runs/53205652227/job/164762640053)在 c1201fb 上用测试 APK 的 xkcd 脚本搜索、阅读、收藏和下载第 614 期。模拟器断网后清理图片缓存，分别从收藏与本地漫画离线打开，再联网搜索并续读。在线缓存与下载原图逐字节相同，五次启动的下载摘要一致 |
| iPhone | Xcode 27.3 模拟器及[托管模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53203462985/job/164755683889)均通过 17/17 项，含锁定保护、跨库恢复、PDF 和漫画重启续读。另用[三次覆盖安装](../apple/Tests/Upgrade/ReaderUITests.swift)验证 b2a8baa → b52c139 → b2a8baa。不带样例，首次导入后收藏，升级时续读第 3 页，读到第 4 页后关闭、冷启动、回退均保持原页 | 689e815 在无样例的受限模式中通过[公开源测试](../apple/Tests/UI/ReaderUITests.swift)。搜索并阅读 xkcd 第 614 期，加入默认收藏、下载、重启和清缓存。开启离线模式后重启，从收藏与本地书库打开，重连后显示继续阅读。真机暂缓 |
| iPad | Xcode 27.3 模拟器及[托管模拟器](https://github.com/gwx90/ReVenera-Android/actions/runs/53203462985/job/164755684140)在 40b6da3 均通过 17/17 项，含设置、锁定、备份恢复和 PDF 重启续读。宽窗口下[各页保留独立分栏](../apple/App/ReaderWindow.swift)，使用辅助功能特大字号滚到「发现」末尾，切至「收藏」再返回，末行完整可见并能打开。b2a8baa → 646d760 → b2a8baa 验证升级、冷启动和回退，恢复后卷名、页码及收藏均正确 | 40b6da3 在宽屏侧栏完成同一组公开源测试，重启后由收藏及本地书库分别离线打开，重连后续读。真机暂缓 |
| Mac | Debug 与 Release 均可构建。macOS 27.3.1、Xcode 27.3 使用临时书库运行 b2a8baa → b52c139 → b2a8baa。第 3 页升级前后的截图完全相同，第 4 页回退前后也相同。窗口被遮挡时仅核对 AppKit 应用内容 | [受限构建](../apple/macOS/App/ReaderReview.swift)在原生窗口中搜索、打开、收藏并下载 xkcd 第 614 期。在线、离线重启、重连三次生成的阅读截图逐字节一致。[前台窗口](https://github.com/gwx90/ReVenera-Android/actions/runs/53203462985/job/164755684270)在 40b6da3 已验证菜单快捷键、双窗焦点和三种文件对话框取消 |
| [Windows x64](https://github.com/gwx90/ReVenera-Android/actions/runs/53185245337/job/164697882565)、[ARM64](https://github.com/gwx90/ReVenera-Android/actions/runs/53185245337/job/164697882862) | 使用 b2a8baa 的真实二进制安装、升级、配套书库回退和新版恢复。安装版不带样例，验证第二章第 4 页、首页续读及隐藏所有模块后的书库入口 | 安装目录里的绑定调用 xkcd 第 614 期，搜索、详情、收藏、下载、清缓存。关闭后从 WinUI 收藏和本地书库打开离线页，重连后摘要一致 |
| [Linux amd64](../linux/README.md#b5-和-c6-复查) | Debian 隔离 dpkg 根目录使用系统运行库，preview2 到 preview3 验证截断包拒绝、升级、还原和回退共 9 项。无来源和网络时导入六页 CBZ，重启后第二章中段第 5 页像素一致 | 安装、联网、离线与卸载 19 项。xkcd 第 614 期下载后仅保留回环接口，收藏及本地书库均能读原页。重连后进度保持，移除来源后再次离线打开。Sway 分组复查 184 项，KWin Wayland 与 X11 各 12 项。[Orca 48.1](../linux/README.md#orca-与键盘导航)在独立 X11 会话核对 10 项朗读文本和键盘操作，连续三轮通过 |

[Linux 原生备份页](./images/linux-backup.png)与[确认前的预览](./images/linux-backup-preview.png)来自实际应用。Linux 首轮实窗使用 8cb64bd 的共享核心，后续补测 WebDAV 覆盖限制和收藏直接阅读。83c3544 重新制作 preview3，复跑 19 项安装与离线检查、9 项升级与回退检查均通过。默认和受限构建各通过 38 项单测，包含缺失未读收藏的原件、合并后只允许一次覆盖。Sway 调试版另通过 4 项跨端进度检查，并重跑了 11 项设置与恢复检查。批量导入曾遇到文件选择器焦点不稳定，调整等待逻辑后单独重跑 7 项通过。

**范围说明。** Windows 与 Linux 的回退使用对应的封存书库。即使指定的测试版本能共用同一份书库，旧版也可能丢弃无法识别的字段。正式使用时请在升级前保留副本。测试没有连接个人 WebDAV、Komga 或登录账号。系统认证、通知投递、低存储、完整 Plasma 门户、Orca 实际发音、跨屏和真机等仍按平台记录。此轮不会移除旧的读写路径。


## 从入口逐项核对

以 [Android 路由声明][routes]、[实际导航][shell]和[首页操作][home]为准。表中各项为实施计划。各端先验证入口和返回路径，具体页面随 F1–F8 交付。桌面端分别记录键鼠、文件权限和窗口行为。

| 用户操作 | 工作项 | 需要核对的行为 | 源码标识 |
|---|---|---|---|
| 启动和切换主页面 | C2.1、C3.1、C4.1、C5.1 | 从指定启动页进入。切换标签、缩窄窗口、返回或恢复窗口后，选中项和列表位置各自保留。搜索只有一个主要入口 | `MainTabRoute` `MainTab.HOME` |
| 管理首页 | F1 | 能选择推荐源、管理源、切换主题和打开设置。切换推荐源不改动搜索范围和每份排行的授权。关掉全部模块后仍可恢复布局，快速切换时不重复请求 | `:feature:home` |
| 本地漫画 | F2 | 选择文件导入、打开、重新授权和移除。先用 CBZ 验证，再记录 ZIP、7z、CB7、目录、批量导入及 CBZ、EPUB、PDF 导出的支持范围 | `:feature:library` `LibraryRoute` `LibraryEntry.LOCAL` |
| 历史 | F2、F3 | 续读、选择多条、删除或清空。取消删除后恢复，清空后首页同步更新，外部文件保留 | `HistoryRoute` `LibraryEntry.HISTORY` |
| 读正文 | F3 | 单卷和分组章节都能跳页、跨章和恢复。章节顺序变化时优先按章节 ID 定位，缺章时提示。大图、双页、连续滚动与缩放分别验证 | `:feature:reader` `ReaderRootRoute` |
| 添加或管理漫画源 | F4、D3 | 核对目录、添加、更新、登录、重登、退出与删除。禁用或删除后，相关权限和旧请求不再生效。没有可用源仍可本地阅读 | `:feature:sources` `SourcesRoute` `SourceCatalogRoute` `SourceDetailRoute` |
| 发现与排行 | F5 | 分源浏览，切换榜单周期、筛选、刷新、翻页。失效登录能回到对应源，失败重试不重复上一页 | `:feature:explore` `MainTab.EXPLORE` |
| 分类 | F5 | 从分类进入列表，保留来源、参数、排序和筛选。切换源后不混入上一次的结果 | `MainTab.CATEGORIES` `CategoryComicsRoute` |
| 搜索 | F5 | 默认目标、单源与多源、搜索历史、标签建议、语言和过滤。一个源失败时仍可点开其他源的结果 | `:feature:search` `SearchRoute` |
| 作品详情 | F5、F3 | 标题、封面、作者、标签、章节分组与顺序、阅读进度、收藏、下载。按源能力提供缩略图、相关推荐、评分和评论。A、B 源同 ID 分开处理 | `:feature:details` `ComicDetailsRoute` |
| 作品收藏 | F6 | 区分本地与网络收藏，检查文件夹、搜索、排序、多选移动或复制、导入导出及同步冲突。直接阅读和打开详情分别验证 | `:feature:favorites` `MainTab.FAVORITES` |
| 图片收藏 | F6、F3 | 从阅读器收藏，检索、预览、保存、分享或回到原章原页。原书不可用时保留可用信息 | `ImageFavoritesRoute` `LibraryEntry.IMAGES` |
| 追更 | F6 | 手机从快捷入口进，宽屏可直接选。核对追更文件夹、手动检查、未读数和标为已读。通知冷启动与应用内返回都保留正确的上级页面 | `:feature:follow` `MainTab.FOLLOW` `FollowRoute` `LibraryEntry.FOLLOW` |
| 下载管理 | F7 | 从详情按章或整本下载，从本地书库查看队列。调整优先级、中断、取消和重试后核对文件和进度 | `DownloadsRoute` |
| 设置 | F8、C2.1、C3.1 | 窄屏逐层返回，宽屏保留分区和选中项。隐藏快捷入口后仍有稳定路径到本地书库、历史、图片收藏、追更、模块和漫画源 | `:feature:settings` `SettingsRoute` `SettingsSectionRoute` |

## 首页能否脱离样例运行

[协议组件表](../protocol/home/v1/presentation.json)给出四类数据、五种组件和兼容关系。[Swift 宿主](../apple/Shared/HomeLibrary.swift)目前识别的组合是历史配续读卡、排行配列表或网格。还要验证下列组合，以及[动作](../protocol/home/v1/actions.json)在取数、回包、点击时的授权边界。

| 内容 | 工作项 | 需要核对的行为 | 源码标识 |
|---|---|---|---|
| 每日推荐 | F1、F5 | 切换参与推荐的漫画源、过滤已读和屏蔽项、刷新。轮播和网格都能打开正确的源与作品 | `MODULE_DAILY` `data.daily-recommendations` `view.comic-carousel` `open-details` |
| 快捷入口 | F1 | 历史、本地、追更和图片收藏的计数与去向一致。计数加载失败时仍能导航。组件缺失时回退为可操作列表 | `MODULE_SHORTCUTS` `data.shortcut-counts` `view.action-group` `open-shortcut` |
| 继续阅读 | F1、F3 | 历史配续读卡或网格。首次阅读后出现，清除历史后消失。详情与续读分开验证，回到正确的来源、分组、章节和页码 | `MODULE_CONTINUE` `data.recent-reading` `view.continue-reading` `resume` |
| 排行与多实例 | F1、F4 | 同包两份使用不同源，列表、网格和轮播可切换。换源重新授权，区分未授权与未登录。撤权、隐藏、坏包或翻页失败不影响其他实例 | `data.source-ranking` `view.ranked-list` `view.comic-grid` `query-ranking` |

**安装范围按渠道核对。** 支持安装的渠道另测签名包、权限说明、升级失败保留旧版、升级后重新授权、停用、卸载与重装。仅支持内置模块的渠道保留离线编辑与恢复默认，隐藏不可用的安装入口。模块包、漫画源脚本和样例布局文件各走独立流程。Mac 的[布局 JSON](../apple/macOS/README.md#布局冲突和文件授权)只交换模块位置与可见性。

## 设置和系统入口

参照 [Android 设置分区][settings]和[实际设置页][options]。逐项复查默认值、修改后实际生效、进程重启、重置以及是否跟随备份。按平台记录替代方式或暂缓原因。

| 设置 | 工作项 | 需要核对的行为 | 源码标识 |
|---|---|---|---|
| 发现 | F5、F8 | 启动页、卡片和列表、发现与分类顺序、搜索范围、语言、屏蔽词、收藏与阅读标记 | `Section.DISCOVER` |
| 阅读 | F3、F8 | 全局、设备和单本覆盖规则。方向、翻页、缩放、预载、页码、单双页、自动翻页、章末评论和图片操作 | `Section.READER` |
| 外观 | C2.1、C3.1、F8 | 主题、字号、导航和搜索、触感与减少动画。按平台检查图标和系统材质，回到原页不能丢失选择 | `Section.APPEARANCE` |
| 模块 | F1 | 设置与编辑器共用布局。取消编辑不落盘，支持非拖拽排序。保存失败保留草稿，其他窗口不能覆盖新布局 | `Section.MODULES` |
| 本地收藏 | F6 | 默认文件夹、新增位置、点按行为、阅读后排序和追更文件夹。分别从详情、收藏和续读进入，核对顺序 | `Section.FAVORITES` |
| 应用 | F8 | 语言、存储、缓存、应用锁、导入导出、WebDAV 和同步排除项。按支持的备份格式核对书名、来源、章节、页码和设置 | `Section.APP` |
| 网络 | F4、F7、F8 | 漫画源目录、代理、DNS 和下载并发按平台核对。无效配置可恢复，离线不影响已导入的漫画 | `Section.NETWORK` |
| 关于 | F8 | 版本、许可、更新渠道和已知差异与当前安装包相符 | `Section.ABOUT` |
| 调试 | F8、D3 | 场景重放与日志脱敏独立检查。脚本调试、图片处理脚本按渠道单独评估 | `Section.DEBUG` `DebugEvaluatorRoute` |

- [系统入口][launch]还包括分享文本、作品链接和追更通知。支持时分别测冷启动、前台、锁定与取消解锁。解锁后只处理一次，错误链接不改变当前书目。拒绝通知仍能在应用内查看更新。
- [备份与同步][backup]用已知格式的脱敏样本核对。先确认原文件是否含有进度，再验证恢复和冲突回退。书库备份、收藏夹 JSON、布局文件与实际漫画文件分别记录可恢复内容。
- Android 的音量键、动态取色、后台下载服务、UnifiedPush 和 FCM 等按用途核对。其他端分别记录支持方式与限制，通知或后台任务不可用时保留前台操作。

## 怎样避免再次遗漏

在仓库根目录运行 [入口检查](../scripts/test_client_coverage.py) `python3 -B scripts/test_client_coverage.py`，或运行包含这一步的 [首页验证脚本](../scripts/verify-home.sh)。检查会比对 Gradle 功能模块、路由、主页面、快捷入口、设置分区、内置模块和协议的数据类型、组件、动作。它还从 Android 的主页面和书库入口派生出桌面端必需的页面，核对 Mac 与 Linux 侧栏、Windows 导航窗格、各自的页面分支以及搜索与设置入口。新增标识未分配工作项、已移除标识残留或工作项不存在时会报错。它只能核对声明。已有页面内新增的按钮、设置项和系统入口仍需检查实际操作。

复查每个页面时，记录从哪里进入、无数据时能做什么、遇到失败如何恢复、完成或取消后回到哪里。按照[Apple 端界面规范](./apple-design.md)逐页检查原生控件、间距、字体、对比度、降低透明度与减少动画。各端都要核对大字号、键盘与屏幕阅读器、前后台、窗口宽度变化和重启。提交验收证据时区分样例、模拟器、真机与实际可安装版本，按平台更新 [TODO](../TODO.md#客户端功能与验收)。

用以下命令复跑现有 [Android 导航回归][tests]、Swift 离线验证和 [Linux 窗口测试](../linux/README.md#验收)。它们覆盖当前实现，新增页面还需补充对应的界面测试。

```sh
./gradlew :app:testFossDebugUnitTest --tests '*AppRoutesTest' --tests '*NavHostTest' --tests '*HomeShortcutsTest'
apple/verify.sh
linux/verify.sh --wayland
```

[routes]: ../app/src/main/kotlin/com/github/gwx90/revenera/AppRoutes.kt
[shell]: ../app/src/main/kotlin/com/github/gwx90/revenera/ReVeneraAppShell.kt
[home]: ../feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeRoute.kt
[launch]: ../app/src/main/kotlin/com/github/gwx90/revenera/MainActivity.kt
[settings]: ../feature/settings/src/main/kotlin/com/github/gwx90/revenera/feature/settings/SettingsCatalog.kt
[options]: ../feature/settings/src/main/kotlin/com/github/gwx90/revenera/feature/settings/SettingsScreen.kt
[backup]: ../core/storage/src/main/kotlin/com/github/gwx90/revenera/core/storage/LibraryBackup.kt
[tests]: ../app/src/test/kotlin/com/github/gwx90/revenera/
