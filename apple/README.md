# ReVenera · iPhone 与 iPad

Mac 用户请看[独立的 macOS 工程和操作说明](./macOS/README.md)。两个工程的样例模式复用 Swift 数据、封面、首页书目组件和详情页。

这个 SwiftUI 工程面向 iOS / iPadOS 16 及以上版本。正常启动进入自己的书库。iPhone 底部提供首页、收藏、发现、分类和独立搜索，iPad 宽窗口在侧栏显示这些入口、书库、追更、漫画源和设置。缩窄窗口后可从首页和设置访问书库。iOS 和 iPadOS 26 及以上使用系统 Liquid Glass，较早版本沿用系统标签栏与分栏。

<p>
  <a href="../docs/images/apple-iphone-navigation.png"><img src="../docs/images/apple-iphone-navigation.png" width="27%" alt="iPhone 空书库首页，底部为系统悬浮标签栏"></a>
  <a href="../docs/images/apple-ipad-navigation.png"><img src="../docs/images/apple-ipad-navigation.png" width="44%" alt="iPad 宽窗口，书库与设置可从左侧栏直接进入"></a>
</p>

## 试用主导航

1. 轻点「导入漫画」，在系统文件面板选择一份或多份 PDF、CBZ、ZIP、CB7、7Z。书库会校验后保存副本，保留原文件。重名或损坏项会单独提示。取消面板不更改书库。在「本地漫画 → 导入图片文件夹」选择一个目录，应用会将图片和子目录按章节保存为一本同名 CBZ，保留原目录与文件。
2. 从分类进入本地漫画，搜索书名，打开详情。切换到收藏再切回分类，核对当前作品，返回列表检查搜索条件。iPad 可以打开新窗口。不同窗口共享书库，各自保存选中的页面和路径。
3. 在首页工具栏或「设置 → 模块」管理首页。取消会放弃修改。关闭所有模块后仍可进入本地漫画、设置与编辑器。

## F1–F3 本地阅读

- **首页。** 默认显示快捷入口和继续阅读。可添加每日推荐与多份本地阅读榜，调整顺序、启停、移除或恢复默认。最多保留 128 个模块，含隐藏项。来源可选本地书库、收藏或阅读历史，视图有列表、网格与横向书架。每日推荐可以仅看未读或换一批。榜单按本机打开次数排序，每份单独授权，切换来源后需要重新授权。在线排行从「发现」进入，首页仍使用本地数据。
- **书库与历史。** 详情页可以收藏、编辑书名和恢复原书名。显示名称优先使用本机修改，其次使用压缩包或图片目录内 `metadata.json` 的 `title`，最后使用文件名。改名不移动文件，也不改变续读位置。「阅读历史 → 管理」可选择多项或全选。清除记录会清除历史、打开次数和进度，保留收藏和文件。另一个操作「从书库移除」经确认后才会删除书库副本、收藏和记录。两个操作都保留外部原件。
- **压缩包阅读。** 点页码选择分组和章节，或输入全书页码。阅读设置提供向左、向右、向下的分页与连续滚动。向左、向右分页时可开启双页显示，章末不跨章拼页。支持缩放、方向键和失败重试。首页点书名打开详情，点「接着读」直接续读。成功显示图片才会保存进度，重新打开时优先匹配包内图片路径。路径消失时提示并按旧页码定位，超出范围则停在最后一页。
- **PDF。** 沿用系统 PDFKit，保留旧书库的收藏、历史和页码。压缩包的章节和阅读方式仅用于图像归档。

[本地书库](./App/ReaderLibrary.swift)与[压缩包阅读器](./App/ComicReader.swift)由 iPhone、iPad 和 Mac 共用。文件导出、在线收藏与跨设备恢复仍待开发，见[客户端规划](../TODO.md#客户端功能与验收)。

## F4 漫画源与账号

1. 从「设置 → 管理漫画源」或 iPad 侧栏进入管理页。选择「添加漫画源」，可以添加 xkcd 或填写自己的 Komga 服务器 HTTPS 地址。iOS 和 iPadOS 的 Release 构建只开放内置源。Debug 还可浏览原版、社区和自定义目录，或通过 HTTPS 地址和本地 UTF-8 文件导入脚本，文件上限 4 MB。
2. 安装前检查名称、标识、版本和允许访问的网站。脚本可以读取你交给它的账号信息，请仅安装可信来源。点按已安装的源，可以启停、切换、测试连接、登录或退出、管理排行榜授权、检查有更新地址的脚本，或删除该源。更新前要重新确认网站，更新后需重新登录和授权。
3. 打开「发现」。若已导入本地漫画，点按工具栏的「在线发现与排行」。允许当前源提供榜单后，选择该源支持的周期。需要登录或会话过期时，可以从榜单登录。登录和授权由所有窗口共享，各窗口分别选择周期。
4. 登录方式由漫画源提供。网页登录使用独立的临时 WebKit 会话，确认后将当前网址匹配的 Cookie 和该网站的本地存储交给漫画源。账号数据的加密密钥保存在本机钥匙串，钥匙串不可用时仅保留本次会话。

允许外部脚本时，打开源详情中的「源设置」调整开关、选项和文本。脚本声明的操作只在点按按钮后执行。钥匙串不可用时，设置仅在本次会话生效。「编辑脚本」提供多行编辑和取消。保留原有标识，检查修改并确认网站后才会更新。管理页的「检查更新」汇总有更新地址的源，标出失败数量，逐个选择并确认更新。

[共享界面与请求](./Shared/Sources/)同时供 Mac 使用。[主机测试](./Tests/SourceShelf/main.swift)使用[离线脚本](../protocol/source/v1/)检查安装确认、账号隔离、授权、切换、重启与禁用。用以下命令在 Linux 或 macOS 上复查。请在普通的 Swift 主机验证之后运行，以免默认绑定覆盖带漫画源功能的绑定。

```sh
python3 -B ReVenera-Core/build_swift.py --shelf
apple/test-sources.sh
```

`apple/prepare.sh` 和 `apple/macOS/build.sh` 已包含这项验证。模拟器测试另用临时目录添加内置源。真实外部网站、不同服务器的登录和会话失效需按渠道单独验收。

## F5 在线找书与阅读

- 在「发现」选择漫画源，再切换推荐频道或排行周期。在「分类」点按「在线分类」查看对应源提供的分类、排序和筛选。可以分别刷新和加载更多。
- 「搜索」默认查找本地漫画。点按工具栏的「在线搜索」，展开漫画源列表，选择一个或多个来源。下次沿用所选范围。已选来源都不可用时，需要重新选择才能发送搜索词。每个源的条件、结果、翻页和失败重试相互独立。搜索历史可以删除单条或清空。语言筛选沿用 Android 的 B1 规则，只有支持语言条件的来源才显示。xkcd 支持按期号查找，例如 614。关键词只匹配最新一期的标题和简介。
- 从结果打开详情。页面按漫画源能力显示封面、作者、简介、标签、评分、章节、预览、相关推荐与评论。点按标签可在同一来源继续搜索，返回保留之前的列表。支持分组的作品可以选卷、切换章节顺序。预览图片不会改动阅读进度。
- 点按「开始阅读」或章节名打开大图。左右轻扫、点按箭头或使用方向键翻页，抵达卷末后可继续到下一章。捏合缩放，点按图片收起或显示控件，点按页码选择章节和页码。只有图片加载成功才会记录位置，重开同一来源的作品可从原卷、原章、原页继续。最多保留最近 2048 个章节的位置，作品和章节标识仅保存为 SHA-256 摘要。图片通过共享核心读取，内存缓存区分漫画源和会话，离线下载另见 F7。

[Swift 模型测试](./Tests/Sources/main.swift)检查筛选变化、迟到响应、分页重试、历史清空和同名章节定位。[Swift 绑定测试](./Tests/SourceShelf/main.swift)加载[云帆](../protocol/source/v1/browse.js)和[第二个源](../protocol/source/v1/second.js)，检查同 ID 作品隔离、标签建议、普通分页和游标、分类、排行授权、详情和两卷四张不同的 PNG。[模拟器界面测试](./Tests/UI/ReaderUITests.swift)使用独立测试目录，检查从「发现」进入详情、跨卷翻页和重启续读。脚本夹具只放在 Debug 的 HomeSamples 中，Release 构建会排除整个目录。上述回放使用离线数据，真实站点的登录、网络切换和移动真机另按 C6 验收。

## 测试数据与正常启动

在 Xcode 的 Run → Arguments 中选择一种启动方式，测试结束后取消勾选。两个测试参数仅限 Debug。

| 启动参数 | 用途 |
|---|---|
| 无 | 使用本机书库。系统恢复窗口时按当前可用书目检查目标，失效的详情退回上一级 |
| `-navigationDemo` | 在主导航内使用两份测试书目，检查同 ID 不同源的详情、收藏和分类搜索。测试数据仅留在内存 |
| `-homeSamples` | 运行 [C1 的 13 个场景](../protocol/home/v1/samples/README.md)，保留原来的「切换场景」、续读位置和两份周榜 |

下文的 C2 场景截图、场景快捷键和设备验收表对应样例模式。测试时可加 `-freshScene` 忽略窗口上次的路径。三种启动方式分别保存导航状态。页面共用[排版与颜色规则](./Shared/ReadingLayout.swift)和[原生样式](./App/ReadingStyle.swift)。

## 构建并运行

在装有完整 Xcode 和 iOS 模拟器运行时的 Mac 上准备 Rust 1.89 或更高版本、Cargo、Python 3 和 Xcode 命令行工具。从仓库根目录运行以下命令。

```sh
rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios
apple/prepare.sh
open apple/ReVenera.xcodeproj
```

选择 `ReVenera` 方案，选择 iPhone 或 iPad 模拟器后运行。真机调试需在 Xcode 中选择自己的开发团队和可用的 Bundle ID。工程不含证书。首次构建需下载锁定的 Cargo 依赖，准备好以后原型可离线使用。修改核心、样例或应用图标后重新运行 [prepare.sh](./prepare.sh)。

启用 `-homeSamples` 后可复查以下样例。

- 点续读卡应看到 A 源《远行》的第 2 组、第 12 话（`ep12`）、第 38 页。点榜单中的同一本书应进入详情。
- 在「同 ID 不同源」场景点两份榜单的第一本书。ID 都是 `42`，A 源打开《远行》，B 源打开《山间来信》。
- 在「换源待授权」场景，第一份没有书目，第二份仍能点击。切换到「换源后授权」后，两份都可打开 B 源作品。
- 「未知组件」会把网格退回列表。「拒绝授权」隐藏无权访问的内容。选「续读和双源周榜」可回到默认场景。

## 重放与构建

在 Linux 或 macOS 上用 Swift 编译器检查同一套宿主、跳转和恢复逻辑。建议在 Python 虚拟环境中安装协议校验依赖。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
apple/verify.sh
```

[资源准备](./prepare_samples.py)逐一核对 C1 固定的六个文件，只把两个包中的清单、布局、模拟宿主和移除 `expect` 的场景写到 `apple/build/HomeSamples/`。预期结果不进应用。[Swift 宿主](./Shared/HomeLibrary.swift)将实例 ID 和隐藏状态交给 [ReVeneraCore](../ReVenera-Core/README.md#ios-xcframework) 计算显示顺序，自己处理授权、来源和动作。重放结果写入 `apple/build/client-results.json`，由 C1 独立逐字段核对。

在样例模式下，[每个窗口](./App/ReVeneraApp.swift)通过 `SceneStorage` 保存场景、实例、来源和作品 ID。[恢复时](./Shared/HomeSession.swift)按当前数据重新核对授权和阅读位置。过期目标留在首页。切换场景会清除旧的选中项。

在 Mac 上先完成 `apple/prepare.sh`，再运行以下命令。

```sh
apple/test-ios.sh
```

脚本先构建未签名的 Release 通用 iOS 目标，核对应用包中没有 `HomeSamples`。随后按当前 SDK 各选择一台 iPhone 和 iPad 模拟器，运行 [C2 原型](./Tests/UI/HomeUITests.swift)和 [C2.1 主导航](./Tests/UI/ReaderUITests.swift)两组界面测试。本机请在 Xcode 中提前创建这两类设备。结果与截图保存在 `apple/build/Tests.*/` 下的两个 `.xcresult` 包里。通用目标编译成功也需要另做真机测试。

## 主导航验收

运行 `apple/verify.sh` 会用[两卷四页样本](../protocol/reading/chapters.cbz)检查实际页图、缺页回退、重试和图片目录转换，再在最前面插入一章，逐字节核对恢复的图片。还会检查两份榜单的独立授权、切换来源、保存与全部隐藏。Mac 上额外通过正式导入器检查混合批次、外部文件移走后的解码、改名和清除记录与删除副本的差异。

准备好工程后，在 Xcode 运行 `ReaderUITests/testResumeComicAfterProcessRestart`。测试从首页打开独立的临时书库，跨章翻到卷二第 10 话第 1 页，结束进程并再次启动，从首页直接续读。核对 `ThirdComicPage` 和 `ReopenedComicPage` 两张附件，画面应为三条浅纹的绿色页。样本只随测试包提供。

[导航单元测试](./Tests/Navigation/main.swift)检查窗口独立性、返回路径、搜索条件、列表锚点和无效目标。iOS 17 及以上使用系统滚动位置绑定。Mac 上的 `apple/verify.sh` 还会在临时目录生成两页 PDF，调用[书库代码](./App/ReaderLibrary.swift)验证文件复制、损坏和重名处理、重新打开后的历史、收藏、PDF 页码与越界处理。测试结束会清理临时书库。

[按页续读测试](./Tests/UI/ReaderUITests.swift)在独立的模拟器临时书库中写入一本两页 PDF。第一页为紫色，第二页为青色，页内另印书名和页数。用下一页翻到第二页，结束应用进程，再从首页打开同一本书，核对恢复的页码与画面，最后返回第一页。测试数据只在模拟器 Debug 下生成，使用单独的偏好设置。

此前在 Xcode 27.3 的 iPhone 18 Pro 和 iPad Pro 13 英寸（M5）模拟器上，主导航各通过 6 项常规测试，包括结束进程后重开 PDF。两台模拟器的第二页截图分别与重开后的截图逐像素一致。查看 [iPhone 重开画面](../docs/images/apple-iphone-pdf-resume.png)与 [iPad 重开画面](../docs/images/apple-ipad-pdf-resume.png)。C2 原型回归各通过 4 项。iPad 的侧栏切换最初会清空分类路径。iPadOS 26.5 还出现过侧栏已选「收藏」、内容仍是上一本书的情况。每个主页面现在用自己的系统分栏显示详情，窗口保留侧栏状态和各页路径。回归时先检查收藏列表可见、原详情已收起，再切回分类核对原详情，返回时仍需看到[筛选词和对应书目](../docs/images/apple-ipad-filter.png)。

无样例包的 5 项专项测试也已通过。两台设备的 VoiceOver 都依次读到七个目标。iPad 另通过双窗口平铺与缩放、Esc 取消、全键盘控制选中目标三项检查。复查 10 张焦点截图，确认[选中本地漫画](../docs/images/apple-ipad-navigation-focus.png)后按空格进入对应页面。这里记录的是模拟器结果。运行中改变系统字号、由系统重建窗口和真机操作仍保留在 C2 设备验收中。

从仓库根目录运行以下命令复查主导航。后两条命令需要 Xcode 27.3 及配套的模拟器运行时。它们分别新建临时设备，核对模拟器应用包中没有样例目录，退出时删除测试设备。旧版样例测试继续使用下文的 `inputs` 和 `keyboard`。

```sh
apple/test-ios.sh
apple/test-ios.sh reader-inputs
apple/test-ios.sh reader-keyboard
```

| 验收路径 | 复查要点 |
|---|---|
| 正常启动 | 空书库显示导入、设置和管理漫画源。取消不保存首页改动，关闭快捷入口后仍可从本地入口导入。大字号下能点到最后一行。 |
| 列表与详情 | 发现页滚到最后一本，切换收藏再回来打开它。分类中筛选「山」，在 B 源《山间来信》上加星。进入收藏再切回分类，核对详情、筛选词和阅读预览退出位置。 |
| 搜索 | 从独立搜索入口输入关键词，切到后台再返回，搜索词仍在。 |
| VoiceOver | 在 iPhone、iPad 上逐项检查首页正文、导入、本地漫画、阅读历史、追更、图片收藏和管理漫画源。 |
| 窗口 | iPad 横屏缩窄到显示标签栏，用 ⌘N 打开新窗口。[左右平铺](../docs/images/apple-ipad-navigation-tiled.png)后两窗各宽 683 pt，均显示标签栏。分别停在本地漫画与设置，[拖动分隔条](../docs/images/apple-ipad-navigation-split.png)后仍能操作相应页面。 |
| 键盘 | ⇧⌘L 打开自定义首页，Esc 取消。启用全键盘控制，用 Tab、⇧Tab、方向键移动焦点，再按空格打开本地漫画。 |

## 模拟器专项测试

在 Mac 上用 Xcode 27.3 和 iOS 27.3 模拟器运行时复跑。先按上面的说明准备 Rust 和应用资源，再从仓库根目录运行以下命令。

```sh
apple/test-ios.sh inputs
```

[脚本](./test-ios.sh)为 iPhone 18 Pro 和 iPad Pro 13 英寸（M5）各新建一台临时模拟器。它只清理自己创建的设备，测试结果保留在 `apple/build/Tests.*/`。在 Xcode 里打开对应的 `.xcresult` 可查看测试步骤和附件。普通构建和常规测试不启用[这组测试](./Tests/UI/SimulatorInputTests.swift)。

在[提交 8b86cb1](https://github.com/gwx90/ReVenera-Android/commit/8b86cb1a9593ae1987257866d5bd381bb31409bd)上，两台模拟器各通过两项 VoiceOver 测试。iPad 另通过键盘和双窗口两项测试。iPhone 跳过这两项 iPad 专用测试。共通过 6 项，失败 0 项。

朗读检查使用 [XCTest 的 VoiceOver 服务](https://developer.apple.com/documentation/xcuiautomation/xcuivoiceoverservice)。在首页和「隐藏 A 源」两个场景逐项移动焦点，保存 VoiceOver 返回的朗读文本。隐藏 A 源榜单后，A 源的续读记录仍应可读。核对文本与焦点顺序时，还要检查作品名、来源、名次或进度，以及按钮的动作提示。语音发音、语速和上手体验留待人工复查。

### iPad 键盘

| 快捷键 | 模拟器验证结果 |
|---|---|
| ⇧⌘L | 在首页打开场景选择器 |
| ⌘. | 取消选择并回到原场景 |
| ⇧⌘R | 从续读卡打开《远行》第 2 组第 12 话第 38 页 |
| ⌘[ | 从续读页或作品详情返回，保留所选场景 |
| ⌘N | 从首页打开独立窗口 |

### Esc 与全键盘控制

用 Xcode 27.3 和 iPadOS 27.3 在临时 iPad Pro 13 英寸（M5）上验证。准备好前述构建资源后，在仓库根目录运行以下命令。

```sh
apple/test-ios.sh keyboard
```

原先用 XCTest 的 `typeKey` 发送 Esc 和 Tab 时，场景面板仍在，焦点也没有移动。接入虚拟硬件键盘后，同一版应用能正常取消。启用[全键盘控制](https://support.apple.com/zh-cn/guide/ipad/ipad5f765d6f/27/ipados/27)后，在 XCTest 会话内逐键操作时，焦点仍会停在滚动区域。把按键操作放在两次 XCTest 会话之间，系统焦点能正常移动。应用沿用原生按钮和系统焦点顺序。

1. [第一项测试](./Tests/UI/SimulatorInputTests.swift)在默认场景和「隐藏 A 源」分别按 Esc，确认面板关闭、原场景保留。随后在临时设备的设置中打开全键盘控制并核对开关状态。
2. [测试脚本](./test-ios.sh)重新激活同一个窗口。Tab 进入续读卡，⇧Tab 回到工具栏，再按 Tab 回到续读卡。↓ 进入 B 榜《雨停之前》，→ 到《花房日记》，← 返回《雨停之前》。↓ 到场景按钮，↑ 回到原书，→ 再选《花房日记》，空格打开详情。隐藏的 A 榜没有获得焦点。
3. 第二项测试读取当前页面，核对《花房日记》、漫画源 B 和 ID 66。两项均通过。按序复查 `apple/build/Tests.*/Focus-*.png` 的 12 张截图，可以看到每次按键前后的系统焦点。两个测试结果分别保存在 `iPad.xcresult` 和 `Selection.xcresult`。

[虚拟键盘工具](./Tests/SimulatorKeyboard.m)参考 [idb 的模拟器键盘实现](https://github.com/meta/idb/commit/2ada75055661c33eb7f6a47b2c36be2966da3864)，仅在 Mac 上单独编译，未链接到应用或 UI 测试包。工具核对本次临时模拟器的名称和 UUID，只向它发送测试键。它依赖 Xcode 27 的非公开模拟器接口，升级 Xcode 后需复查。脚本退出时删除临时设备。真机外接键盘验收暂缓。

### iPad 分屏与多窗口

在支持多窗口的 iPad 上，用首页工具栏的「新建窗口」或 ⌘N 打开第二个窗口。按住系统窗口控件，选择[左右平铺](https://support.apple.com/zh-cn/125309)。测试用例使用横向 13 英寸 iPad 的窗口手柄和分隔条，按实际窗口坐标检查以下变化。

1. 将首页从 1376 pt 缩到 375 pt，确认相邻榜单从并排改为上下排列。
2. 选择「隐藏 A 源」，新建窗口并平铺。两个窗口各宽 683 pt，左侧为默认场景，右侧只保留 B 榜和续读卡。
3. 拖动分隔条，左窗超过 744 pt 后两榜恢复并排。右窗的隐藏设置不变。
4. 左窗打开《远行》的续读位置，右窗打开《山间来信》的详情。把分隔条拖回左侧，核对左窗仍是第 2 组第 12 话第 38 页，右窗仍是 B 源作品。两本书的 ID 都是 42。

<p align="center">
  <a href="../docs/images/apple-ipad-split.png"><img src="../docs/images/apple-ipad-split.png" width="49%" alt="两个 iPad 窗口等分屏幕，左侧有两个周榜，右侧隐藏了 A 榜"></a>
  <a href="../docs/images/apple-ipad-windows.png"><img src="../docs/images/apple-ipad-windows.png" width="49%" alt="再次拖动分隔条，左侧保留续读页码，右侧显示 B 源详情"></a>
</p>

## 设备验收

Linux 上已用 Swift 6.1.2 和 Rust 1.89 验证 5 组绑定用例、13 个场景、17 次查询、68 个点击目标及其位置恢复。另测了两窗口隔离和失效目标。已用 `ReVenera-Core/build-apple.sh --rust-only` 交叉编译三种 Rust 静态库。

[Xcode 16.4 首次构建](https://github.com/gwx90/ReVenera-Android/actions/runs/52940949826)完成 XCFramework 打包和未签名应用构建。iOS 18.5 的 iPhone 16 Pro、iPad Pro 11 英寸（M4）模拟器各通过 4 项界面测试。下表区分[常规回归](https://github.com/gwx90/ReVenera-Android/actions/runs/52974940570)、Xcode 27.3 专项测试和仍待人工验证的项目。

| 项目 | 通过条件 | 模拟器 | 真机 |
|---|---|---|---|
| iPhone、iPad 触控 | 打开两个源的同 ID 作品与续读卡，核对来源、分组、章节 ID 和页码 | 模拟点击和跳转通过 | 暂缓 |
| 窄屏、宽屏和错误提示 | 核对 `home`、`unknown-view`、`denied` 截图和 744 pt 切换条件 | 通过 | 暂缓 |
| 动态字体 | 调到辅助功能大号字体，检查换行、滚动、场景切换和返回 | 大字号启动与操作通过，系统内实时调节待验 | 暂缓 |
| VoiceOver | 检查标题、来源、排名、动作及焦点顺序。`hide-one` 中隐藏的榜单不可聚焦 | 两台均通过，默认首页 13 项、隐藏后 8 项 | 暂缓 |
| iPad 键盘 | 检查场景面板、续读、返回、新窗口和焦点导航 | [5 个快捷键](#ipad-键盘)、[Esc 与全键盘控制](#esc-与全键盘控制)均通过 | 暂缓 |
| iPad 分屏 | 拖动分屏边界，检查两榜重新排版 | 通过 | 暂缓 |
| iPad 多窗口 | 打开两个窗口，分别选不同场景和作品，切换和缩放窗口后保留各自的选择 | 通过 | 暂缓 |
| 后台恢复 | 在续读位置、B 源详情分别切到后台再返回。系统恢复窗口时再核对一次 | 续读和 B 源详情返回通过，系统重建待验 | 暂缓 |

记录提交、Xcode 版本、系统、设备、输入方式、场景和结果，保留对应的结果包与截图。真机验收前 C2 保持未勾选。

## 自动检查

[GitHub Actions 工作流](../.github/workflows/ios-home.yml)在 `main` 收到 Apple 工程、共享核心、首页协议、图标或工作流的变更时运行，也可手动触发。查看 [iOS home prototype](https://github.com/gwx90/ReVenera-Android/actions/workflows/ios-home.yml) 的运行记录，下载 `ios-home-results-iPhone` 或 `ios-home-results-iPad` 查看重放结果和模拟器测试包。结果保留 7 天。

自动检查使用 macOS 26。手动触发时还可选择 macOS 15 的 Apple 芯片或 Intel 运行器。各运行器都构建三种架构。iPhone 和 iPad 测试在独立任务里运行，分别保存日志，截图在 `*-attachments` 目录。可在 Mac 上用 `apple/test-ios.sh iPhone` 或 `apple/test-ios.sh iPad` 单独复跑。

调试版用 `-reviewDark` 检查深色外观，用 `-reviewReduced` 检查应用的实底、高对比度和减少动效分支。两者都不修改设备设置。系统辅助功能仍需在设备上手动验证。
