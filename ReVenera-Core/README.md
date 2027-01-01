# ReVenera-Core

首页的纯计算入口是 [`resolve_layout`](./src/lib.rs)。宿主按默认顺序传入已注册模块和一份可空的布局 v1，得到顺序、隐藏项、可见项、可添加项和保存权限。注册、权限、编辑和持久化都留在客户端。计算不访问网络或数据库。

## 内容规则和漫画源

[规则 v1](../protocol/rules/v1/README.md)将每日推荐、搜索和章节定位拆为八个[纯计算函数](./src/rules.rs)。输入为当前数据和随机种子，返回候选下标、查询条件或章节位置。Android 通过 [UniFFI 适配器](../core/model/src/main/kotlin/com/github/gwx90/revenera/core/model/ContentRules.kt)直接调用这些函数，已移除 Kotlin 规则副本。

[漫画源接口 v1](../protocol/source/v1/README.md)通过可选的 `sources` 特性编译仓库已有的 QuickJS-NG。使用 C11 编译器，在仓库根目录运行下列命令。生成的绑定与库要使用相同的特性组合。Android 继续用原有 JNI 宿主。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,sources
python3 -B ReVenera-Core/build_swift.py --sources
```

使用 `SourceSession` 加载可信的模拟源，按源保持独立状态。调用方在后台线程传入操作名、参数 JSON 和取消令牌。默认不提供网络、Cookie 或持久化。Apple、Windows 和 Linux 客户端使用下述管理器接入网络和账号。Swift [测试程序](./tests/sources.swift)展示了请求、取消及反向调用宿主的流程。

## 漫画源管理器

用 `--features ffi,shelf` 构建库，Swift 绑定、iOS 设备和模拟器框架都使用 `--shelf`。测试和手动联网命令见 [F4 复查步骤](../docs/sources.md#复查命令)。不需要平台界面或网络时仍可单独使用 `sources`。`REVENERA_CORE_TARGET` 可为独立主机验证指定构建目录，Xcode 工程默认读取 `ReVenera-Core/target`。

在后台线程为每个本地配置目录打开一个 [`SourceShelf`](./src/shelf.rs)，所有窗口共用。传入目录、渠道是否允许外部源和系统安全存储中的 32 字节随机密钥。传空密钥时只在内存保存会话。调用 `perform(request_json)` 得到 `{"ok":true,"data":…}` 或 `{"ok":false,"error":"…"}`，不要记录原始请求。按源调用 `cancel(key)`，空键取消前台查询，保留队列和追更检查。取消会使结果立即失效，已经发出的同步网络请求可能等到网络时限才退出。

| 请求 | 行为 |
|---|---|
| `state`、`catalog` | 读取渠道可见的来源和授权，或读取原版、社区、HTTPS 目录 |
| `prepare`、`commit` | 对内置源、URL 或本地脚本生成一次性预览票据。确认后在独立 VM 中检查实际标识、版本与能力。确认前不执行脚本 |
| `script`、`updates` | 读取待编辑脚本文本，或检查已启用的外部源版本。检查更新不会修改已安装代码 |
| `settings`、`setting` | 读取声明的选项、开关、输入和按钮。只接受已声明的字段，验证和回调在限时 VM 内执行 |
| `select`、`enable`、`remove`、`grant` | 设置当前来源、启停、移除、授予或撤销该源的排行权限 |
| `login`、`cookies`、`web`、`logout` | 执行源声明的账号流程。本地退出先清理账号与 Cookie，保留用户设置 |
| `probe`、`rank` | 主动测试连接返回一部作品，排行按已授权的源和指定周期返回首屏标题与 ID |
| `browseInfo`、`suggest` | 用 `kind` 标明搜索、发现、详情或分类。只在分类入口加载动态分类列表。分类选定后再传 `channel` 获取适用于该分类的筛选项 |
| `feed` | 按 `kind` 读取 `discover`、`category`、`rank` 或 `search`。排行要求授权。请求含源键、频道或关键词、筛选值和从 1 开始的页码。仅当 `more` 为真时继续，成功后才递增页码并传回原样的 `cursor` |
| `detail`、`pages`、`image` | 用来源和作品 ID 打开详情。按章节 ID 获取有序图片引用。把引用作为 `url` 交回同一来源，成功时 `bytes` 为 Base64 编码的 PNG 或 JPEG |

[浏览请求](./src/shelf/browse.rs)的可选 `lane` 在同一漫画源内标识一次可被替换的操作。重新使用同一值会取消前一个请求。不同窗口、查询和图片要使用不同值或省略它。界面更新前仍需核对本地请求版本。按来源、作品、分组、章节和页码恢复阅读，重开时重新获取目录和图片引用。

[在线图片引用](./src/shelf/media.rs)只在内存中有效，退出、禁用或替换来源后失效。最多保留 16,384 项或 16 MiB，先淘汰最早的引用。网络取图限获准的 HTTPS 站点，单张图片上限 16 MiB。脚本的 GET 地址和请求头在宿主内处理。详见 [F5 验证步骤](../docs/browse.md#离线复查)。

[传输](./src/shelf/network.rs)按来源和 HTTPS 源站隔离 Cookie，不自动跳转，网络超时 10 秒，普通请求响应上限 4 MiB。Linux 优先使用系统 PEM 根证书，其余使用 WebPKI 根证书。[存储](./src/shelf/storage.rs)使用 ring 的 AES-256-GCM 和系统随机数，凭据和用户设置以密文保存，脚本、来源信息和授权状态保存在应用私有目录。版本未知或文件损坏时拒绝覆盖。详细输入输出可核对[管理器测试](./tests/shelf.rs)、[传输用例](./src/shelf/tests.rs)和 [Swift 调用](../apple/Tests/SourceShelf/main.swift)。

## 收藏与离线存储

B3、F6 和 F7 复用同一个 `SourceShelf`。每个应用数据目录只打开一个实例，多个窗口共享。接口为同步调用，在平台后台线程执行。除单独注明的操作外，成功时返回 `library` 快照。宿主按 `revision` 丢弃迟到的旧快照，避免一次缓慢的下载更新覆盖刚才的暂停或删除。

| 请求 | 输入和结果 |
|---|---|
| `library` | 返回文件夹、收藏、图片、下载、阅读后顺序、新增位置和内存缓存字节数。`@local` 保留给宿主本地书库 |
| `folder`、`removeFolder` | 传 `folder` 创建，另传 `name` 改名。删除时合并到「默认收藏」，不删除漫画文件 |
| `favorite`、`unfavorite` | 添加时传 F5 的 `book`、`chapters`、`updateTime` 和目标 `folder`。指定 `from` 移动，`copy` 为真则保留原记录。移除时使用来源、作品编号和文件夹 |
| `transfer`、`reorder` | 在一个文件夹内批量选择 `books` 的来源与编号，传 `from`、`folder` 和 `copy`。调整顺序时使用从 0 开始的文件夹内索引 |
| `order`、`insert`、`read` | `order` 取 `first`、`last` 或 `keep`。`insert` 的 `value` 取 `first` 或 `last`。首次成功显示正文后发送一次 `read`，按来源与作品编号调整所有所属文件夹的顺序 |
| `follow`、`checkUpdates`、`markRead` | 按来源、作品编号启停追更。可按 `folder` 检查，空字符串表示全部。记录新章节或更新日期，失败数见 `failures`。标为已读不触发重排 |
| `remoteFolders`、`remoteList` | 返回来源实际提供的文件夹、成员状态及可用操作。按页码或游标列出作品，保留可选的 `favoriteId` |
| `remoteFavorite`、`remoteCreate`、`remoteDelete` | 使用来源脚本回调修改服务端，宿主先确认。无相应能力时不应提供入口 |
| `syncFolder` | 传来源、远程文件夹编号和本地 `name`，可用 `limit` 限制到 1–200 页，省略则读取全部。逐页核对关联再写入，返回 `added`。无关同名文件夹返回 `conflict` |
| `exportFolder`、`importFolder` | 交换 `content` 字符串，参照 [Android JSON](../protocol/source/v1/favorites.json)。导入创建独立文件夹，返回 `imported`。不采用导入文件中的封面路径 |
| `picture`、`removePicture` | 保存时传作品、分卷章节、0 起始页码和正在显示的图片引用。独立副本可在移除下载后查看 |
| `enqueue`、`step` | 传 `book` 和选中的 `chapters` 入队。分批选章时另传 `positions`，与所选各章一一对应，值为完整目录中从 0 开始的位置。离线目录按原顺序排列。宿主选取首个 `queued` 任务，每次用 `job` 推进一步。暂停、失败和完成状态不会被自动取走 |
| `pause`、`resume`、`prioritize`、`cancelDownload` | 按 `job` 暂停、恢复或重试、提前、取消或移除。已完成的章节只有显式删除才清理 |
| `offlineDetail`、`offlinePages`、`image` | 使用 `key` 和 `id` 查已完成的章节。按 `chapter` 与 `group` 获取本地图片引用，读图仍校验来源。无需登录或运行脚本 |
| `clearCache` | 清空临时图片，保留个人数据。各平台另外释放自己的解码缓存 |

[队列](./src/shelf/personal/transfers.rs)先[写页文件](./src/shelf/personal/files.rs)，再原子替换 `personal/library.json`。文件名由本机随机生成。重启后清理未提交的孤立文件，缺页或读图校验失败时从受影响的页恢复。仅在内存中保存在线图片引用。若重新请求得到的图片列表摘要改变，重新下载这一章，避免新旧页面混排。个人目录包含书目、来源与章节标识和已保存的图片，按应用私有数据管理。此目录不写 Android 的 Room 数据库。

空请求体的 GET 遇到断网、超时或 HTTP 502–504 时最多重试一次。不会自动重放失败的 POST。图片传输上限 16 MiB，解码尺寸单边最多 32,768 像素，面积最多 33,554,432 像素，解码器分配限额 128 MiB。引用缓存和图片缓存分别计量。图片缓存按 Base64 字节数限制为 32 MiB，最多 128 项。此限制不包括原生界面的纹理、解码缓冲和用户主动下载的文件。见[复查记录](../docs/client-coverage.md#b3f6f7-验证记录)。

## 书库迁移与手动同步

[书库交换 v1](../protocol/library/v1/README.md)分开可迁移记录和设备权限。宿主通过 `backupExport`、`backupInspect`、`backupApply` 交换进度和存储清单，预览修订号过期时拒绝写入。重试合并不会重复添加同一作品或下载。已完成的下载在另一设备恢复为暂停计划，需自行恢复来源与授权。

`syncPull`、`syncPush` 使用单个 HTTPS 文件和条件请求，不使用来源 Cookie，不跟随跳转。离线开关和网络超时在网络层检查。应用锁、系统凭据与文件选择由客户端负责。Android 的 Room 数据库只由 Android 写入。样本和故障注入用例见 [shelf.rs](./tests/shelf.rs)。

## 本地漫画

Apple、Windows 和 Linux 用[同一个读取器](./src/comics.rs)打开宿主选定的 ZIP、CBZ、7z、CB7 副本。Android 已使用 [ComicPages](../core/storage/src/main/kotlin/com/github/gwx90/revenera/core/storage/ComicPages.kt)，布局工具和 Android 绑定关闭默认的 `comics` 特性。文件选择、导入、删除和持久化由宿主处理。

- `comic_from_folder(path, destination)` 接收用户选定的一本漫画的图片目录和宿主的全新暂存路径，按原有子目录写入 CBZ。只复制图片与 `metadata.json`。跳过隐藏项，拒绝符号链接，失败清理暂存，保留原件和同名文件。
- `comic_index(path, verify, saved_key, fallback)` 在导入时传入 `verify=true` 逐图解码，打开时只读目录和元数据。返回 JSON 含 `title`、`cover`、`pages`、`resume` 和 `missing`。页键是完整成员名。先按目录再按文件名自然排序，根目录或公共外层的独立封面不计入正文。支持连续页段及能完整覆盖正文的旧版章节序号。
- `resume` 和 `fallback` 从 0 开始。找不到非空键时标记 `missing` 并把旧位置限制在现有页数内。界面应提示读者确认。分组取上层目录，章名取末级目录或元数据。
- `comic_page(path, key)` 只返回选定图片的字节，不在磁盘展开归档。JPEG、PNG 保留原编码，GIF、WebP 和 BMP 取首帧转为 PNG。暂不支持加密归档、AVIF、HEIC 和 HEIF。文件和累计解压量分别限制为 8 GiB，最多 65,536 个条目，单个成员 256 MiB，单个 7z 块 1 GiB，元数据 4 MiB，索引 32 MiB。固实压缩包随机跳页需要先解码同块前面的数据。

[测试用书](../protocol/reading/chapters.cbz)由 [Python 脚本](../protocol/reading/fixtures.py)生成。第 3 页是卷二第 10 话第 1 页，有三条浅色横线。用[读取测试](./tests/comics.rs)复查颜色、目录、损坏、重排及固实 7z，再用 [Swift 消费测试](./tests/main.swift)复查跨语言读取。

## 版本与兼容性

| 项目 | 固定版本 | 约束位置 |
|---|---|---|
| 核心与 Android 桥接库 | `0.1.0` | [Cargo.toml](./Cargo.toml)、[Android 版本目录](../gradle/libs.versions.toml)、[对照工具](../tools/home-layout/Cargo.toml) |
| UniFFI 库及绑定生成器 | `0.29.5` | 同一份 [Cargo.lock](./Cargo.lock) 与 [绑定配置](./uniffi.toml) |
| JNA | `5.17.0` | Android 使用 AAR，JVM 测试另加开发机的 JAR |

升级核心时按[兼容矩阵](../compatibility/README.md)同步检查各端声明，以及核心、布局工具、Windows 和 Linux 的四份 Cargo 锁文件。[生成脚本](./build_bindings.py)先检查 Android 请求的版本，再从同一份库生成 Kotlin 和 Swift 代码。生成的代码、动态库和 AAR 仅写入构建目录。

没有已保存的布局时，传入 `null` 或 `nil` 即可采用默认值。未来版本只读。遇到注册表中的无效 ID 或重复 ID，返回 `InvalidId` 或 `DuplicateId`，包含从 0 开始的位置和原始 ID。旧配置里的无效 ID 按 Android 布局 v1 规则忽略，暂时不可用的合法 ID 保留位置。

## 验证

以下命令均从仓库根目录运行。准备 Rust 1.89 或更高版本、Cargo 和 Python 3。初次运行需要下载锁定的依赖。单独测试纯计算无需 Android 和 Swift 工具链。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml
```

### Kotlin 和 Android

按[构建说明](../README.md#从源码构建)配置 Android 工具链。准备两种 Rust 编译目标和协议校验依赖后，运行[桥接验证](../scripts/verify-rustbridge.sh)。

```sh
rustup target add aarch64-linux-android x86_64-linux-android
python3 -m pip install -r protocol/home/v1/requirements.txt
scripts/verify-rustbridge.sh
```

脚本运行 Rust 测试、协议校验和 [Kotlin 绑定测试](../core/rustbridge/src/test/kotlin/com/github/gwx90/revenera/core/rustbridge/BindingsTest.kt)。[布局对照](../tools/home-layout/README.md)同时检查 Kotlin 参考实现、Rust 命令行工具和 Android 绑定。脚本还检查 AAR 中的 Kotlin 类、两种架构的核心库和四个调试 APK 中的 Rust、JNA 动态库，并依次验证调试对照、Rust 主路径和切回 Kotlin。

只构建桥接库或试用 Android 客户端时，可分别运行以下命令。

```sh
./gradlew :core:rustbridge:assembleRelease
./gradlew -PreveneraRustLayout=true :app:assembleFossDebug
```

[:core:rustbridge](../core/rustbridge/build.gradle.kts) 使用项目指定的 NDK 和最低 API 编译动态库，产物为 `core/rustbridge/build/outputs/aar/rustbridge-release.aar`。[:core:model](../core/model/build.gradle.kts) 在所有构建中引入该 AAR 和 Android 版 JNA。JVM 测试从同一组绑定加载宿主机动态库。Gradle 会在编译时生成所需文件。

### 调试对照和回退

下表只控制[首页布局](../feature/home/build.gradle.kts)是否使用 [Rust 适配器](../feature/home/src/rust/kotlin/com/github/gwx90/revenera/feature/home/ui/PlatformHomeLayout.kt)。每日推荐、搜索和章节定位在三种模式下都调用 Rust。

| Gradle 参数 | Debug | Release |
|---|---|---|
| 不传或 `-PreveneraRustLayout=false` | Kotlin | Kotlin |
| `-PreveneraRustLayout=shadow` | Kotlin 返回结果，后台用 Rust 对照 | Kotlin，不运行对照 |
| `-PreveneraRustLayout=true` | Rust 优先 | Rust 优先 |

[对照逻辑](../feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeLayoutRollout.kt)仅向后台传递模块列表和已保存配置的副本，比较完整编辑草稿。编辑、订阅、查询和保存始终由同一个宿主执行。日志标签为 `ReVeneraLayout`，只记录首次成功或失败状态，不记录书名、源、模块 ID 或错误原文。

- `SHADOW_MATCH` 表示首次对照一致。`MISMATCH` 表示发现差异，本进程停止对照，继续使用 Kotlin。排除差异前不要扩大试用。
- `RUST_ACTIVE` 表示 Rust 主路径首次计算成功。`UNAVAILABLE` 表示加载或调用失败，本次与后续布局计算改用 Kotlin。进程崩溃等致命错误无法由此机制恢复。
- 首页布局回退时用 `-PreveneraRustLayout=false` 重建并覆盖安装，保留数据。正式分发时沿用签名并递增版本号。[回退测试](../feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomeLayoutRolloutTest.kt)覆盖双向编辑、隐藏项、暂时缺失的 ID、未来版本只读和异常处理。

### 发布与测量

先在联网环境准备 Gradle 和 Cargo 依赖。以下发布脚本使用离线模式，默认生成未签名 APK。默认使用 Kotlin 首页布局，传入 `--rust` 则启用 Rust 首页布局。每种布局都要检查两套图标、FOSS 与 FCM 渠道和两种 ABI。每个 APK 都必须包含 Rust 核心、JNA 及 R8 处理后的完整绑定类。[发布检查](../scripts/verify-release.py)还会验证 APK 的 ZIP 对齐、打包前后每个 ELF 的架构和 16 KB 段对齐。

```sh
scripts/build-release.sh
scripts/build-release.sh --rust
python3 scripts/measure_home.py sizes app/build/phase5-release/default app/build/phase5-release-rust/default
```

用专用测试设备，分别安装相同渠道、架构、图标和签名的两种首页布局包。每次安装后先启动一次，完成初始化并保持相同的首页布局、数据和解锁状态。测量会强制停止该测试应用，经过默认桌面图标 `LauncherWrite` 启动，结束后保留应用数据。请先选用默认的「合写」图标。以下示例选择 FOSS 版。

```sh
# 安装并初始化 Kotlin 布局版后运行
python3 scripts/measure_home.py cold --serial "$ANDROID_SERIAL" --runs 3
# 覆盖安装并初始化 Rust 布局版后运行
python3 scripts/measure_home.py cold --serial "$ANDROID_SERIAL" --runs 3 --rust
# 覆盖安装 Kotlin 布局版后复测回退路径
python3 scripts/measure_home.py cold --serial "$ANDROID_SERIAL" --runs 3
```

[测量工具](../scripts/measure_home.py)按 APK 文件字节数计算差值。冷启动记录 `am start -W -S` 的 `TotalTime` 及中位数，只接受返回成功、启动类型为 `COLD` 且目标正确的样本。Rust 测试还会按进程核对启动日志。首次展示耗时与推荐内容加载耗时分别看待。

在速度较慢的模拟器上，`am start -W` 可能在首帧绘制前超时。可给上面三条冷启动命令都加上 `--frame`，使用设备单调时钟，独立测量新进程的 `am_proc_start` 到 `MainActivity` 首个 `FrameCompleted` 的间隔。此模式要求设备保持唤醒，且能读取 Android 事件日志和 `dumpsys gfxinfo` 的完整首帧记录。它不计进程创建前的等待时间，也不使用超时返回的 `WaitTime`。两种口径的样本不能混合统计。

### R3 验证记录

以下是 B1 统一内容规则前的历史数据。当前两种布局均已包含 Rust 和 JNA，表中的包体增量只适用于当时的版本。

以 R2 完成后的 Kotlin 版本 `bc01007` 为基线，对照开启 Rust 的 `e728de2`。下表为相同默认图标配置下未签名发布 APK 的字节数。八个包均通过 ZIP 和 ELF 的 16 KB 对齐检查。四个 Rust 包都包含桥接类、核心库和 JNA，四个 Kotlin 包均未包含它们。

| 渠道 | 架构 | Kotlin | Rust | 增加 |
|---|---|---:|---:|---:|
| FOSS | ARM64 | 17,966,082 | 18,785,786 | 819,704 |
| FOSS | x86_64 | 18,998,269 | 19,801,583 | 803,314 |
| FCM | ARM64 | 18,341,696 | 19,161,400 | 819,704 |
| FCM | x86_64 | 19,373,883 | 20,177,197 | 803,314 |

在 Android 13 x86_64 模拟器上使用同一测试签名，按下表顺序覆盖安装 FOSS 版，保留应用数据。每个版本先启动一次，再用 `--frame` 记录三次冷启动，单位为毫秒。预热不计入结果。

| 布局实现 | 第一次 | 第二次 | 第三次 | 中位数 |
|---|---:|---:|---:|---:|
| Kotlin 基线 | 29,158 | 32,464 | 30,368 | 30,368 |
| Rust | 36,732 | 22,302 | 25,832 | 25,832 |
| 切回 Kotlin | 15,554 | 23,799 | 14,329 | 15,554 |

三个 Rust 进程均记录 `RUST_ACTIVE`。切回后首页可启动，取回的 APK 与原 Kotlin 测试包逐字节一致。两种实现相互读取编辑结果另由[布局回退测试](../feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomeLayoutRolloutTest.kt)验证。

模拟器使用纯软件模拟，启动时曾遇到系统服务超时。采样期间延长了系统服务的等待时间。相同 Kotlin 包的两轮结果相差很大，无法据此判断哪种实现更快。此次未测 ARM64 真机、FCM 设备启动或无白龙娘图标的发布包。首页布局默认仍用 Kotlin，扩大试用前需在真机上复测。

### Swift

安装 Swift 编译器后可独立运行以下命令。本次使用 Linux 上的 Swift 6.1.2。

```sh
ReVenera-Core/verify-swift.sh
```

[验证脚本](./verify-swift.sh)把锁定版本的 UniFFI 绑定和 Rust 静态库编译为 `target/bindings/host/` 下的 `ReVeneraCore` 动态库及 Swift 模块。原始绑定保留在 `target/bindings/swift/`。独立的[测试程序](./tests/main.swift)只需导入 `ReVeneraCore` 即可调用 `resolveLayout`，无需另配 C 头文件或模块映射。Kotlin 与 Swift 共用 [5 组样例](./tests/bindings.json)，检查空配置、隐藏与缺失项、未来版本、中文 ID 的错误回传和重复注册。

### macOS 应用

[Mac 首页原型](../apple/macOS/README.md)在 `apple/verify.sh` 中构建本机架构的 Swift 模块和 `libReVeneraCore.dylib`，Rust 与 Swift 的最低部署版本都设为 macOS 14。运行 `apple/macOS/build.sh` 后，动态库随应用嵌入 `Contents/Frameworks` 并签名。Xcode 从 `@executable_path/../Frameworks` 加载它。

### iOS XCFramework

在装有完整 Xcode 的 Mac 上，从仓库根目录运行以下命令。

```sh
rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios
ReVenera-Core/build-apple.sh
```

[打包脚本](./build_swift.py)先运行上述开发机测试，再分别构建 iOS 16.0 及以上版本的真机框架（arm64）和模拟器框架（arm64、x86_64）。每种架构都会编译并链接同一测试程序。将生成的 `ReVenera-Core/target/apple/ReVeneraCore.xcframework` 在应用目标中设为 **Embed & Sign**，运行路径包含 `@executable_path/Frameworks`，Swift 代码即可 `import ReVeneraCore`。

在 Linux 上安装相同的 Rust 目标后，可用 `ReVenera-Core/build-apple.sh --rust-only` 单独检查三种架构的静态库构建。此命令跳过 Swift 编译和 XCFramework 打包。模拟器及真机运行仍需在 Mac 上验证。
