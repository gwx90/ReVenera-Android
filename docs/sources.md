# F4 漫画源与账号

## 第一次使用

可以先不添加任何漫画源，直接导入本机漫画。没有账号也可以测试公开源。

| 客户端 | 管理入口 | 查看榜单 |
|---|---|---|
| [Android](../feature/sources/) | 首页的漫画源菜单或设置 | 首页已授权的排行模块。遇到登录提示点「去登录」，返回后重试原周期 |
| [iPhone、iPad](../apple/README.md#f4-漫画源与账号) | 设置，或 iPad 侧栏的「管理漫画源」 | 从「发现」打开在线发现与排行 |
| [Mac](../apple/macOS/README.md#f4-漫画源与账号) | 侧栏的「管理漫画源」 | 从「发现」打开排行榜。各窗口可以使用不同周期 |
| [Windows](../windows/README.md#漫画源与账号) | 导航窗格或设置中的「漫画源与账号」 | 「发现」里的漫画源排行 |
| [Linux](../linux/README.md#漫画源与账号) | 侧栏的「管理漫画源」，或在「发现」中打开管理页 | 按 Ctrl+3 打开「发现」，选择漫画源和榜单 |

Apple、Windows、Linux 提供两个随包源。打开「管理漫画源」后添加，核对站点并确认。

- **xkcd** 通过[公开接口](https://xkcd.com/json.html)读取最新一期和指定期号。按[试读步骤](./browse.md#试读一部漫画)查找第 614 期。旧版用户需要重新添加，才能授权图片站点。此源无需登录，也没有排行榜。
- **Komga** 使用自己的 HTTPS 服务器地址，可以包含端口和部署子路径。不要在地址中填写用户名、密码或令牌。账号密码用于[核对当前用户](https://komga.org/docs/openapi/get-current-user/)。测试连接用[系列列表](https://komga.org/docs/openapi/get-series/)，授权排行后可以选[最近入库](https://komga.org/docs/openapi/get-series-new/)或[最近更新](https://komga.org/docs/openapi/get-series-updated/)。当前可配置一台服务器，替换时需要重新登录、重新授权。

在[允许外部脚本的渠道](./distribution.md)，还可以打开随包的原版、社区目录，输入自定义 HTTPS 目录或脚本地址，或选择本机 UTF-8 JS 文件。两个随包目录是 Android 的离线快照。选择条目时才会下载脚本。安装前查看标识、版本和允许访问的站点。**只给信任的脚本提供账号和 Cookie。** 网站列表是从脚本文本中提取的建议，按实际需要核对。脚本可以接触交给它的登录信息，并向获准站点发出请求。

在管理页点「检查更新」可以一次检查所有已启用且有更新地址的外部源。逐个核对待更新的脚本和站点，再决定是否安装。也可经目录或文件重新导入。标识不匹配、低于目录下限或已装版本时拒绝更新。替换成功后清除先前会话和授权。停用会撤销排行授权，移除会删除该源及本地登录数据。登录本身不会授予排行权限。

源详情支持按脚本声明切换选项、开关、填写输入或点按回调按钮。编辑外部脚本时，可取消修改。保存走同一套预览和确认流程。更新时用户设置也会重置。调试控制台和首页可执行扩展不在 F4 范围内。

### 操作截图

- 在 [iPhone](./images/apple-iphone-source.png) 和 [iPad](./images/apple-ipad-source.png) 上打开 xkcd 的详情，可以确认来源版本、访问站点和启用状态。这个流程不需要连接真实站点。
- 在 [Windows ARM64](./images/windows-source-ranking.png) 和 [Linux](./images/linux-source-ranking.png) 中打开离线测试源的日榜，登录后第一项都是「风向」。Linux 另有[源详情](./images/linux-source-details.png)和[自定义设置](./images/linux-source-settings.png)示例。

## 登录与恢复

| 看到的状态 | 可以采取的操作 |
|---|---|
| 没有可用的漫画源 | 添加来源或启用已有来源。本地书库仍可用 |
| 未授权 | 为所选源单独允许读取排行。可随时在源详情中撤销 |
| 未登录或登录已过期 | 从原榜单进入账号页。登录后继续原周期，切换漫画源时丢弃未完成的旧结果 |
| 没有对应榜单 | 选择源实际提供的周期或换源。只有搜索能力的源可在详情中测试连接 |
| 断网或请求超时 | 恢复网络后重试。站点拒绝、证书错误、脚本不兼容也可能导致连接失败 |

账号页按源能力展示用户名与密码、Cookie 字段、网页登录和注册入口。网页使用独立的临时会话。确认后只向对应来源提供当前 HTTPS 页面匹配的 Cookie、页面地址与标题、本站本地存储。跨站登录必须回到获准的原站点才能提交。确认前如果脚本或 Komga 服务器已经更换，请重新打开账号页。脚本拒绝登录时，先前成功的登录仍可用。密码登录遇到过期提示时最多自动重新登录一次。Cookie 或网页登录需要再次确认。需要 WebKit、WebView2 或 WebKitGTK 6 的平台依赖见各客户端说明。

Apple 钥匙串、Windows 用户级数据保护和 Linux Secret Service 保护设备上的密钥。[共享存储](../ReVenera-Core/src/shelf/storage.rs)用该密钥加密会话，按源、脚本、允许站点和服务地址绑定。系统密钥不可用时，新登录只在本次会话有效。退出会先清除本地会话，服务器端的其他登录设备由对应服务管理。Android 使用原有账号存储，导入旧备份前仍需留意其中的登录信息。

## 换号与源设置

在已登录来源的账号页可更换账号。取消或登录失败时仍使用原账号。确认更换后请重新搜索，原账号的下一页游标不再有效。登录过期后仍可查看其他来源的结果。可以用[离线样例](./browse.md#离线复查)测试成功换号、拒绝和过期。

源设置使用平台的开关、菜单、输入框和按钮。界面语言决定字段和选项的译名，搜索语言筛选单独设置。切换语言不会改写选项值或搜索关键词。已关闭或未实现的能力不会因为脚本只声明了同名对象就自动启用。

## 验收范围

- [Android 首页回归](../feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomePackageRuntimeTest.kt)核对登录提示、重试、翻页、同一包的多份实例与切源。Android 使用原有宿主和模块权限。其余平台当前对内置的「发现」排行逐源授权，本地首页推荐和阅读榜继续使用个人书库。
- [共享核心](../ReVenera-Core/tests/shelf.rs)验证凭据隔离、重启、错误密钥、更新、撤权、站点限制和受限渠道。[网络测试](../ReVenera-Core/src/shelf/tests.rs)模拟 Komga、目录、离线和延迟响应。公开 xkcd 另有自愿联网测试。没有使用私人账号。
- [Swift](../apple/Tests/SourceShelf/main.swift)、[Windows](../windows/Checks/SourceChecks.cs) 与 [Linux](../linux/tests/wayland.py) 使用[同一离线源](../protocol/source/v1/source.js)。授权后用测试账号 `fixture` 和密码 `accept` 登录，日榜首项应为「风向」。切到[另一个源](../protocol/source/v1/second.js)，同为 `007` 的作品应显示「另一部」。测试数据仅用于离线脚本。
- 脚本须提供可在执行前读取的名称、标识与版本。当前适配 [B2 接口](../protocol/source/v1/README.md)，不支持依赖完整 Android 宿主、任意原生回调、HTTP 明文或自动重定向的脚本。目录可浏览不代表其中每个站点均已验证。[在线找书、分页、详情与选章](./browse.md)已接入 F5，下载及离线阅读在 F7，安装包和实际服务验收见 [C6](../TODO.md#客户端功能与验收)。

## 复查命令

在仓库根目录执行，手动联网检查可单独跳过。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf
python3 -B ReVenera-Core/build_swift.py --shelf
apple/test-sources.sh
./gradlew :core:jsengine:testDebugUnitTest :feature:sources:testDebugUnitTest :feature:home:testDebugUnitTest --tests '*HomePackageRuntimeTest*'
```

仅检查 xkcd 公开接口时执行以下命令，无需账号。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf --test shelf public_xkcd -- --ignored
```
