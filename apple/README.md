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

## 设备验收

Linux 上已用 Swift 6.1.2 和 Rust 1.89 验证 5 组绑定用例、13 个场景、17 次查询、68 个点击目标及其位置恢复。另测了两窗口隔离和失效目标。已用 `ReVenera-Core/build-apple.sh --rust-only` 交叉编译三种 Rust 静态库。

[Xcode 16.4 首次完整验收](https://github.com/gwx90/ReVenera-Android/actions/runs/52940949826)完成 XCFramework 打包和未签名应用构建。iOS 18.5 的 iPhone 16 Pro、iPad Pro 11 英寸（M4）模拟器各通过 4 项界面测试。以下是仍需人工核对的项目，最新自动化结果见仓库根目录的 TODO。

| 项目 | 通过条件 | 模拟器 | 真机 |
|---|---|---|---|
| iPhone、iPad 触控 | 打开两个源的同 ID 作品与续读卡，核对来源、分组、章节 ID 和页码。切换视图后作品顺序不变 | 待验 | 待验 |
| 窄屏、宽屏和错误提示 | 核对 `home`、`unknown-view`、`denied` 截图。可用宽度达到 744 pt 且字号不超过 XXL 时默认两榜并排，其余情况纵向排列 | 待验 | 待验 |
| 动态字体 | 调到辅助功能大号字体，检查书名、阅读位置和错误提示能换行，仍可滚动、切换场景和返回 | 待验 | 待验 |
| VoiceOver 与键盘 | 检查标题、来源、排名、动作及焦点顺序。`hide-one` 中隐藏的实例不可聚焦 | 待验 | 待验 |
| iPad 多任务 | 拖动分屏边界，检查两榜重新排版。打开两个窗口，分别选不同场景，缩放或切换窗口后保留各自的选择 | 待验 | 待验 |
| 后台恢复 | 在续读位置、B 源详情分别切到后台再返回，核对场景和作品。系统恢复窗口时再核对一次 | 待验 | 待验 |

记录提交、Xcode 版本、系统、设备、输入方式、场景和结果，保留对应的结果包与截图。真机验收前 C2 保持未勾选。

## 自动检查

[GitHub Actions 工作流](../.github/workflows/ios-home.yml)在 `main` 收到 Apple 工程、共享核心、首页协议、图标或工作流的变更时运行，也可手动触发。查看 [iOS home prototype](https://github.com/gwx90/ReVenera-Android/actions/workflows/ios-home.yml) 的运行记录，下载 `ios-home-results-iPhone` 或 `ios-home-results-iPad` 查看重放结果和模拟器测试包。结果保留 7 天。

自动检查使用 macOS 26。手动触发时还可选择 macOS 15 的 Apple 芯片或 Intel 运行器。各运行器都构建三种架构。iPhone 和 iPad 测试在独立任务里运行，分别保存日志，截图在 `*-attachments` 目录。可在 Mac 上用 `apple/test-ios.sh iPhone` 或 `apple/test-ios.sh iPad` 单独复跑。

调试版用 `-reviewDark` 检查深色外观，用 `-reviewReduced` 检查应用的实底、高对比度和减少动效分支。两者都不修改设备设置。系统辅助功能仍需在设备上手动验证。
