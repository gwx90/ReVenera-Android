# D3 分发渠道与功能边界

这份评估适用于当前源码。应用商店的要求会变化，提交前要用拟发布的包复查。下表中的“受限”只说明客户端对漫画源的选择，尚未向商店提交审核。

## 用户能安装什么

- **声明式首页模块**只描述内容、展示和允许的操作。Android 的 [`.rvp` 安装流程](../README.md#安装本地模块包)会核对签名、版本和权限。其余客户端提供内置模块与离线布局编辑，暂未开放 `.rvp`。内置推荐与排行只能读取当前渠道可用且用户明确授权的来源。导入布局不能代替安装和授权。
- **漫画源**负责请求网站数据并解释响应。[F4](./sources.md) 将账号会话和排行授权分开管理。Apple、Windows 和 Linux 受限构建仍含运行随包源的 QuickJS-NG。目录、网址和文件添加外部脚本的功能关闭。切回受限构建时，已有外部源不会出现在列表中，也不能通过源键调用。
- **可执行扩展**包括外部原生库、动态应用代码和可执行首页插件。所有渠道均未提供此类插件安装接口。漫画源没有加载本机动态库的权限，首页模块不能取得漫画源的密码或 Cookie。

## 按渠道核对

| 平台和渠道 | 当前源码或候选策略 | 发布前还要验证什么 |
|---|---|---|
| Android，GitHub APK | FOSS、FCM 沿用 Android 自己的漫画源宿主和签名模块，支持外部源。两种构建的差别包含通知服务 | 逐个 ABI 检查升级、脚本来源提示、权限、账号清理和模块签名。这里的 F4 变化在主分支，旧安装包不会自动获得 |
| Android，Google Play | 未建立 Play 专用构建。建议先限制为随包源和内置模块，关闭外部源、调试执行与独立应用更新入口 | [设备与网络滥用政策](https://support.google.com/googleplay/android-developer/answer/9888379?hl=en)对运行时解释型代码也要求防止违规行为。[动态代码加载指引](https://developer.android.com/privacy-and-security/risks/dynamic-code-loading)要求审视必要性、来源和完整性。单独检查远程提供的内容、原生桥接和隐私披露 |
| Android，F-Droid | 仅评估 FOSS，排除依赖 Firebase 的 FCM 版。目前无收录结论 | 依照[收录政策](https://f-droid.org/en/docs/Inclusion_Policy/)复查全部构建依赖、源码可用性、自由许可证、可复现的构建步骤与依赖外部服务的功能 |
| iOS / iPadOS，开发与模拟器 | Debug 可明确确认外部源。Release 受限，`REVENERA_STORE` 也可强制受限 | 比较同一数据目录在两种配置下的行为。模拟器验收和真机验收分别记录 |
| iOS / iPadOS，TestFlight 与 App Store | 以受限 Release 为候选，保留本地阅读与离线编辑。未提交 | 对照 [Apple 审核指南](https://developer.apple.com/app-store/review/guidelines/) 2.5.2、4.7 和 5.1 说明随包脚本、可访问能力、内容权利与账号数据用途。若未来申请开放外部插件，还要逐项处理内容治理、年龄限制、逐次同意、原生 API 权限、索引和通用链接。TestFlight 验证不能代替正式审核 |
| macOS，直接分发 | 当前开发构建支持外部源，沙盒允许客户端网络连接。测试使用本地签名 | 用 [Developer ID 与公证流程](https://developer.apple.com/macos/distribution/)复核安装包、隔离属性、首次启动、钥匙串和签名升级 |
| macOS，Mac App Store | 指定 `REVENERA_STORE`，只保留随包源 | 同时复核 [Apple 审核指南](https://developer.apple.com/app-store/review/guidelines/) 2.4.5 的沙盒与更新约束、用户选取文件权限和账号迁移 |
| Windows，便携包与当前用户安装程序 | 未打包的 WinUI 3 应用默认 `SourceChannel=Direct`，支持外部源 | 复测 x64 与 ARM64 上的升级、DPAPI、WebView2 运行时缺失与隐私模式、卸载时的数据保留选择 |
| Windows，Microsoft Store | 使用 `-p:SourceChannel=Store` 选择受限入口。尚无送审包 | 依据 [Microsoft Store 政策 10.2.2](https://learn.microsoft.com/en-us/windows/apps/publish/store-policies)核对动态内容是否改变申报功能、权限或引入违规行为，复核签名、打包方式与商店描述 |
| Linux，直接安装 | GTK 4 与 libadwaita 默认支持外部源。WebKitGTK 6 用于网页登录，密钥由 Secret Service 保存。依赖缺失时提示可用的登录方式和会话期限 | 在 GNOME、KDE 分别核对文件选择、系统密钥服务、网页依赖和无网络启动 |
| Linux，Flatpak / Flathub | 用 `--features restricted-sources` 构建受限候选。目前没有上架结论 | 按 [Flatpak 沙盒权限](https://docs.flatpak.org/en/latest/sandbox-permissions.html)及 [Flathub 收录要求](https://github.com/flathub-infra/documentation/blob/main/docs/02-for-app-authors/02-requirements.md)审核网络、文件门户、密钥访问和运行时依赖。在沙盒内检查缺少宿主工具时的降级，避免直接授权整个用户目录 |

## 复查步骤

1. 建立独立测试目录，按[客户端说明](./sources.md)添加一个随包源。断网后确认仍能打开本机书库、调整首页布局。
2. 用开放外部源的构建导入[离线样本](../protocol/source/v1/source.js)，明确授权并登录。切到受限构建，验证脚本、目录和已保存的外部源都不可调用。再用原构建确认数据未被误删。核心自动化见[渠道回归](../ReVenera-Core/tests/shelf.rs)。
3. 核对最终签名包、权限声明、架构、脚本清单、许可、账号删除和隐私说明。确认审核人员能用测试账号完成声明的核心操作，且不需要导入个人备份。
4. 每次提交记录版本、签名包摘要、渠道、审核时间、结论和剩余限制。未获确认的能力继续保持关闭，已有直装包的行为不能作为商店许可依据。
