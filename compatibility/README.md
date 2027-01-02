# B5 兼容性回归

[matrix.json](./matrix.json) 记录本仓库当前的构建目标、协议版本和回归样本。版本变化时，先核对构建文件和协议声明，再更新矩阵与对应测试。

| 范围 | 检查内容 |
| --- | --- |
| 共享核心 | Cargo 声明与四份锁文件、Gradle 版本目录、UniFFI 版本、Rust 与 Kotlin 的布局输入版本。布局输入和首页实例布局分别版本化。 |
| 协议与工具 | 首页清单、宿主 API、实例布局、RVP 和 C1 样本，B1 规则与 B2 漫画源的样本版本，QuickJS-NG 源码版本。独立模块 SDK 尚未发布，版本留空。工具清单指向 [v1 开发脚本](../protocol/home/v1/)。 |
| 书库 | [书库交换 v1](../protocol/library/v1/README.md)、Android Room v4、[同书跨卷重号样例](../protocol/library/v1/multi-chapter.json)、四页分卷原件、旧版提交与 Linux 包版本。Android 和共享核心必须使用同一份文件。 |
| 客户端 | Android 的 FOSS、FCM 和目标 ABI，iOS、iPadOS 和 macOS 的构建号、部署目标及本地测试签名方式，Windows 安装包默认版本和目标架构，Linux 的 GTK、Libadwaita 需求和 Debian 预览包版本。 |

`sourceAppVersion` 单独记录漫画源脚本看到的兼容版本，同时核对 Android 的 `DEFAULT_APP_VERSION` 和 Rust 宿主注入的 `globalThis.appVersion`。它与客户端安装包版本独立。

`signedModules` 表示能否在应用内从文件安装签名声明式模块。目前仅 Android 启用。各平台的构建配置不能代替商店渠道审查、发布签名或实际安装验收。

## 本地复跑

在仓库根目录运行。Python 3.11 及以上可使用首页协议的现有依赖。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
python3 -B -m unittest discover -s compatibility -v
```

[矩阵测试](./test_matrix.py)读取两份周榜签名包中的清单，用协议校验器核对正常展示、缺少可选网格时回退、缺少必需能力时拒绝，以及未来宿主 API 的处理。C1 离线重放期间禁止 Python 发起 DNS 查询或套接字连接，并逐项比对固定结果。B1、B2 的实际引擎对照由各自的测试运行。

Android 脚本需要 Bash、完整 Git 历史和[安卓构建环境](../README.md#从源码构建)。CI 检出设置 `fetch-depth: 0`。缺少历史基线时脚本会报错退出。Gradle 依赖已缓存时可追加 `--offline`。

[持续集成](../.github/workflows/shared-core.yml)缓存 Robolectric 运行时和依赖，并按 Gradle Wrapper 与版本目录分别缓存解析索引。只恢复 JAR 时，Gradle 仍可能向 Maven Central 发送 HEAD 请求。遇到 Maven Central 限流、临时网关错误或 Robolectric 运行时下载中断时，[测试命令](./gradle_ci.py)等待 60 秒后重试一次。报告中同时出现其他断言失败时直接报错。

```sh
compatibility/android.sh --max-workers=2
```

[脚本](./android.sh)从矩阵指定的 A3 提交读取 Android 的包校验、清单、布局和存储实现，临时改包名后与当前实现一起编译进 JVM 测试。两份实现都使用当前 Gradle 依赖。测试用临时 DataStore 文件，切换实现前关闭并重新打开文件。模块编译输出与日常单元测试隔离，报告保存在 `core/datastore/build/reports/compatibility/`。

[跨版本用例](./HomeCompatibilityTest.kt)使用仓库已有的周榜签名样例，其中新旧指包版本号的高低。

| 操作 | 必须观察到的结果 |
| --- | --- |
| 当前实现直接安装 1.2.0，A3 直接安装 1.3.0 | 两端都能验签、安装并重新打开，各自保留用户选择的授权范围。 |
| A3 安装 1.2.0，当前实现接管后升级到 1.3.0 | 原有授权可读取，升级后旧授权清空，新实例只获得本次批准的权限。 |
| 当前实现写入分实例配置，再由 A3 尝试读取和覆盖 | **A3 无法解析这份新配置**。读写报错后文件内容保持不变，切回当前实现可以恢复并拒绝安装低版本包。 |
| 未来清单或宿主 API | 两版解析器均拒绝。 |

同时运行 Android 现有的包存储和布局迁移测试，检查安装失败、权限隔离、写入中断和旧布局迁移。以上回归覆盖存储和协议层。完整 APK 覆盖安装、设备断网与降级体验、其他平台的安装迁移和跨端发布兼容性仍需单独验收。

## 持续集成

[Shared core compatibility](../.github/workflows/shared-core.yml) 在主分支推送、拉取请求和手动运行时复查。只改 Markdown 文档或文档插图时跳过自动运行。

- 兼容矩阵检查构建版本、协议声明、签名样例和离线结果，同时运行首页协议与工程脚本测试。
- Linux 与 Windows 使用 Rust 1.89 编译并执行[内容规则](../protocol/rules/v1/)和[漫画源](../protocol/source/v1/)样例。Linux 另测关闭默认功能的绑定、格式和 Clippy。独立的客户端任务安装 GTK、Libadwaita 和 Poppler，运行 Linux 客户端单元测试。
- macOS 在 Swift 消费端重放相同的漫画源请求，再构建并链接 iOS 设备和模拟器的框架。三个架构的链接检查不覆盖设备运行。
- Android 先复查 A3 数据，再按 Gradle 模块运行全部库的 Debug 单测和 FOSS 应用单测，包含 QuickJS JNI、各功能入口和原生导航。JVM 直接调用原生绑定，核对 14 组布局样例，重放 1,000 轮内容规则和 10,000 组布局输入并检查输出摘要。最后编译 FOSS 调试包，检查两种 ABI 的动态库、原生导出和绑定类。

## Android 模拟器切换测试

在 Android 开发工具链中安装 [Rust 和两个 Android 目标](../ReVenera-Core/README.md#kotlin-和-android)。使用包含 [25871f7](https://github.com/gwx90/ReVenera-Android/commit/25871f772f67a1410107366c366c1f40932f4c3c) 的完整仓库。启动专用的空白 Android 模拟器，关闭 Wi-Fi 和移动数据。用 `adb devices` 确认模拟器序列号，从仓库根目录运行以下命令。依赖已缓存时可以追加 `--offline`。

```sh
compatibility/emulator.sh emulator-5554 --max-workers=2
```

[切换脚本](./emulator.sh)检查模拟器、网络与安装状态。若设备已有 FOSS 调试版或其测试包，脚本在安装前退出。每次安装后核对应用与测试包的 SHA-256。覆盖前再次核对，确保只替换本次安装的包。

1. 在临时工作树构建旧版 `25871f7` 的 FOSS 调试包和配套测试包。安装后通过[真实首页](../app/src/androidTest/kotlin/com/github/gwx90/revenera/HomeAcceptanceTest.kt)添加两份签名排行模块，为两份实例设置不同的源、组件和独立授权，调整顺序并隐藏其中一份。再运行八项内容规则，安装两个同编号作品的模拟源，只登录第一个源。
2. 保留数据，覆盖安装当前 FOSS 调试包和测试包。[共享规则检查](../app/src/androidTest/kotlin/com/github/gwx90/revenera/SharedCoreDeviceTest.kt)复查八项内容规则、跨卷同编号章节的恢复，以及模拟源的搜索、登录、排行与章节图片。退出模拟账号并移除两个模拟源。
3. 重新启动首页，核对排序、隐藏状态、组件、授权及模块包更新失败后的原始配置。卸载重装后保留位置、重新申请授权。测试结束后清理临时工作树与构建产物，保留模拟器上的调试版和测试包以供排查。

两轮都会检查 ARM64 与 x86_64 APK 中的 Rust 和 JNA 库及实际定义的绑定类。当前包还要求包含布局和阅读规则的原生导出。日常 CI 编译并检查安装包。需要实际运行时，在 [Android library acceptance](../.github/workflows/android-acceptance.yml) 单独勾选 `rules`，或运行下方命令。跨版本安装用例另用空白模拟器。

```sh
gh workflow run android-acceptance.yml --ref main -f rules=true
```

## Android 历史安装包和跨版本恢复

[单独运行安装验收](../.github/workflows/android-acceptance.yml)使用一次性 Android 13 x86_64 模拟器。也可在已断网、空白的同类模拟器上复跑。主机需要 Git、GitHub CLI 和[完整的 Android 构建工具链](../README.md#从源码构建)。替换下方序列号，保证旧版和当前调试版由同一把调试密钥签名。

```bash
export PATH="$ANDROID_HOME/build-tools/37.0.0:$PATH"
serial=emulator-5556
compatibility/android-releases.sh "$serial"
work=$(mktemp -d)
git worktree add --detach "$work/previous" b2a8baa382742b718c0965949da825dee166db7b
(cd "$work/previous" && ./gradlew --max-workers=1 :app:assembleFossDebug)
cp "$work/previous/app/build/outputs/apk/foss/debug/app-foss-x86_64-debug.apk" "$work/prior.apk"
git worktree remove "$work/previous"
./gradlew --max-workers=1 :app:assembleFossDebug :app:assembleFossDebugAndroidTest
compatibility/library-emulator.sh "$serial" "$work/prior.apk"
rm "$work/prior.apk"
rmdir "$work"
```

- [发布包检查](./android-releases.sh)从本仓库下载 FOSS v0.1.0 和 v0.2.0，核对文件摘要与签名证书。安装后逐次核对设备上的 APK、版本号和 UID。此项只查官方包的覆盖安装，不启动账号、申请权限或降级正式版。
- [调试包检查](./library-emulator.sh)使用独立包名。旧版从书库导入[分卷漫画](../protocol/reading/chapters.cbz)，当前版本在设置中预览[跨端备份](../protocol/library/v1/reading.json)，确认合并前查原位置，随后重启并由首页恢复至第二话第 2 页。旧 APK 无法直接打开 Room v4。测试会强制停止调试应用，分别保留升级前后的数据库、关联文件及偏好。回退到 v3 副本时核对第一话第 1 页，切回 v4 副本再核对第二话第 2 页。只替代系统文件选择器，书库、确认和阅读均使用应用原有流程。
- 两种测试都拒绝接管现有安装。调试包验收与上面的实现切换测试需要各自的空白模拟器。同版本号的调试包往返只验证仓库中指定的版本组合。不要在个人设备上强制降级或卸载有书库数据的客户端。

## Android 公开源与断网阅读

在 [Android library acceptance](../.github/workflows/android-acceptance.yml) 手动选择 `live=true`。默认关闭，关闭时只执行上面的离线安装与升级检查。两个流程使用各自的一次性模拟器。公开源检查会在设备上开关飞行模式、Wi-Fi 和移动数据，请使用没有个人数据、已断网的全新模拟器。也可以在模拟器启动后执行以下命令。

```sh
./gradlew --max-workers=1 :app:assembleFossDebug :app:assembleFossDebugAndroidTest
compatibility/library-emulator.sh emulator-5556 --live
```

[测试代码](../app/src/androidTest/kotlin/com/github/gwx90/revenera/HomeAcceptanceTest.kt)通过漫画源管理器安装与其他平台相同的 [xkcd 脚本](../ReVenera-Core/src/shelf/xkcd.js)。脚本只进入测试 APK，运行前会与仓库原件逐字节对比。按以下顺序从五个新进程检查同一本书。

1. 分享期号 `614` 到应用的搜索页，进入《Woodpecker》详情并阅读，快速收藏后下载。比对在线缓存和下载文件，检查收藏夹、章节和页码是否已写入书库。
2. 关闭模拟器网络，重启应用后从设置清理图片缓存，确认在线缓存里已找不到原图。
3. 从收藏页把点击行为切换为直接阅读，打开离线页。
4. 再次重启，从「本地漫画」打开同一页。
5. 恢复网络，重新搜索并核对详情页的续读进度，再从该处打开正文。

脚本在每一步检查网络状态与 APK 摘要，并比对五次读取的下载文件 SHA-256。界面检查使用阅读器的页码和无障碍信息，未做 Android 屏幕像素比对。测试使用公开 HTTPS 接口，无需登录漫画源。
