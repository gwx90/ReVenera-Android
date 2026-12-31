# ReVenera 首页原型 · iPhone 与 iPad

Mac 用户请看[独立的 macOS 工程和操作说明](./macOS/README.md)。两个工程复用 Swift 数据、封面、首页书目组件和详情页。

这个 SwiftUI 工程面向 iOS / iPadOS 16 及以上版本。打开首页可点「继续阅读」或两份「本周热门」，底部的场景按钮可以切换 [C1 的 13 个场景](../protocol/home/v1/samples/README.md)。应用只使用随包数据，详情页和续读页展示实际解析出的跳转目标。样例不含漫画正文，不连接站点，也不接受外部模块安装。

用 Xcode 26 或更高版本构建并在 iOS / iPadOS 26 或更高版本运行，场景按钮采用系统 Liquid Glass。旧系统、旧编译器、开启「降低透明度」或「增强对比度」时，该按钮使用实底和描边。页面共用[排版与颜色规则](./Shared/ReadingLayout.swift)和[原生样式](./App/ReadingStyle.swift)。

## 运行原型

在装有完整 Xcode 和 iOS 模拟器运行时的 Mac 上准备 Rust 1.89 或更高版本、Cargo、Python 3 和 Xcode 命令行工具。从仓库根目录运行以下命令。

```sh
rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios
apple/prepare.sh
open apple/ReVenera.xcodeproj
```

选择 `ReVenera` 方案，选择 iPhone 或 iPad 模拟器后运行。真机调试需在 Xcode 中选择自己的开发团队和可用的 Bundle ID。工程不含证书。首次构建需下载锁定的 Cargo 依赖，准备好以后原型可离线使用。修改核心、样例或应用图标后重新运行 [prepare.sh](./prepare.sh)。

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

[每个窗口](./App/ReVeneraApp.swift)通过 `SceneStorage` 保存场景、实例、来源和作品 ID。[恢复时](./Shared/HomeSession.swift)按当前数据重新核对授权和阅读位置。过期目标留在首页。切换场景会清除旧的选中项。

在 Mac 上先完成 `apple/prepare.sh`，再运行以下命令。

```sh
apple/test-ios.sh
```

脚本先构建未签名的通用 iOS 目标，随后按当前 SDK 各选择一台 iPhone 和 iPad 模拟器，运行[界面测试](./Tests/UI/HomeUITests.swift)。本机请在 Xcode 中提前创建这两类设备。结果与截图保存在 `apple/build/Tests.*/` 下的两个 `.xcresult` 包里。通用目标编译成功也需要另做真机测试。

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
