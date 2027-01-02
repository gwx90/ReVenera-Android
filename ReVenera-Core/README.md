# ReVenera-Core

[首页注册与编辑](./src/layout_editor.rs)和[布局解析](./src/lib.rs)使用同一份 Rust 核心。宿主提供候选模块、受信任的内置身份与已保存布局，按返回的顺序、可见项、可添加项和编辑权限渲染。核心只处理快照。网络、磁盘事务、授权记录和原生交互由宿主负责。

## 内容规则和漫画源

[规则 v1](../protocol/rules/v1/README.md)将每日推荐、搜索和章节定位拆为八个[纯计算函数](./src/rules.rs)。输入为当前数据和随机种子，返回候选下标、查询条件或章节位置。Android 通过 [UniFFI 适配器](../core/model/src/main/kotlin/com/github/gwx90/revenera/core/model/ContentRules.kt)直接调用这些函数，已移除 Kotlin 规则副本。

[阅读规则](./src/reader.rs)按来源和书目、分组和章节生成可移植标识。目录定位区分手动选择、未读、成功恢复和无法恢复。缺少分组的旧标记只有在完整目录内唯一时才可推断。平台将本地页码换算成从零开始的逻辑下标，使用同一套翻页、双页和偏好继承规则。

[历史规则](./src/history.rs)用 `reader_history` 在同一批输入里选出每章位置与每书最近位置。传入作品、卷章和排序值，返回指向原输入的两组下标。同值保持输入顺序，私密阅读忽略新事件，删除按作品处理。书名与可重开标识只留在宿主，`reader_title` 筛掉不应写入本地索引的网址等信息。备份不需要携带该索引。

`reader_positions` 按每条摘要返回目录下标，`reader_chapter_marks` 按目录返回每章优先采用的进度下标。缺失或有歧义时为 `-1`。两者与 `reader_target` 共用匹配规则，支持目录重排、跨卷重号和不完整的离线目录。见[测试](./tests/history.rs)和[交换格式](../protocol/library/v1/README.md)。

[漫画源接口 v1](../protocol/source/v1/README.md)通过可选的 `sources` 特性编译仓库已有的 QuickJS-NG。使用 C11 编译器，在仓库根目录运行下列命令。生成的绑定与库要使用相同的特性组合。Android 以 `--no-default-features --features ffi` 使用[校验与会话规则](./src/source_host.rs)，脚本仍交给唯一的 JNI 宿主。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,sources
python3 -B ReVenera-Core/build_swift.py --sources
```

使用 `SourceSession` 加载可信的模拟源，按源保持独立状态。调用方在后台线程传入操作名、参数 JSON 和取消令牌。默认不提供网络、Cookie 或持久化。Apple、Windows 和 Linux 客户端使用下述管理器接入网络和账号。Swift [测试程序](./tests/sources.swift)展示了请求、取消及反向调用宿主的流程。

### 漫画源与搜索规则

Android 的精简绑定和 `shelf` 共用[输入与历史](./src/source_input.rs)、[能力与书目解析](./src/source_content.rs)、[表单和筛选](./src/source_forms.rs)、[分类与分页](./src/source_browse.rs)和[词典](./src/tags.rs)。客户端按原位置取回封面和交互对象。传给 `source_visible` 的标签可以同时包含原始值和译名，返回的索引指向未过滤的书目。先用完整页面计算续页，再过滤展示。

`search_history` 的输入为从新到旧的字符串。读取时传空操作即可整理旧数据，写入时传新增词、删除词或清空标志。返回最多 50 个有效词。私密模式由宿主跳过新增。链接在识别、搜索和写历史三个入口分别检查，避免把私密网址当作普通关键字。

Android 按需读入简繁标签资源。启用 `shelf` 时相同资源随库构建，并在来源启用翻译或补全时延迟解析。脚本正则由 `regex-lite` 限制大小并执行。含前后查找或反向引用等不支持的表达式不能用于直达或表单校验。

## 首页内容和模块

[本地书库与在线列表](./src/home.rs)使用不同的候选类型。宿主传入当地日期距 1970-01-01 的天数、种子、显示数量和从零开始的批次。返回值是输入列表的下标和截取前的总数。阅读榜同分时按来源、作品 ID 的 UTF-8 字节序排序。在线排行保留原顺序。每日推荐在去重、过滤后换批，手动刷新可传入上一批的书目标识。

[每日推荐计划](./src/daily.rs)只访问明确选择的范围，标签先匹配分类，找不到时才使用允许搜索的来源。每次最多六个列表请求，每组三个，按计划顺序合并，最多保留 24 个候选。Android 将批次和选中的书目写入本机缓存。缓存键包括日期、来源版本与脚本摘要、登录状态和选择条件，读取时重新应用当前历史、下载和屏蔽词。

[模块包校验](./src/package.rs)使用宿主传入的渠道开关和能力列表。仅接受[约定的三个文件](./src/package/archive.rs)，在内存中检查目录、CRC、清单、签名与发布者记录。持久化由宿主执行。操作前用 `home_permits` 比较渲染时与当前的实例、版本、范围、能力、动作和授权，编辑中、隐藏或已撤权时拒绝。版本只反映这一份实例的变化。具体场景见[测试方法](../TODO.md#复跑-rust-3)。

## 漫画源管理器

用 `--features ffi,shelf` 构建库，Swift 绑定、iOS 设备和模拟器框架都使用 `--shelf`。测试和手动联网命令见 [F4 复查步骤](../docs/sources.md#复查命令)。不需要平台界面或网络时仍可单独使用 `sources`。`REVENERA_CORE_TARGET` 可为独立主机验证指定构建目录，Xcode 工程默认读取 `ReVenera-Core/target`。

在后台线程为每个本地配置目录打开一个 [`SourceShelf`](./src/shelf.rs)，所有窗口共用。传入目录、渠道是否允许外部源和系统安全存储中的 32 字节随机密钥。传空密钥时只在内存保存会话。调用 `perform(request_json)` 得到 `{"ok":true,"data":…}` 或 `{"ok":false,"error":"…"}`，不要记录原始请求。按源调用 `cancel(key)`，空键取消前台查询，保留队列和追更检查。取消会使结果立即失效，已经发出的同步网络请求可能等到网络时限才退出。

Rust 宿主可以通过 `SourceShelf::with_adapters` 分别提供 `SourceNetwork` 和 `SourceRegistryStore`。前者收到已核准的 HTTP 请求，后者只读写序列化的注册信息和密封的会话。持久化失败时保留上次成功的状态，见[失败注入测试](./tests/source_store.rs)。单独使用 `SourceSession` 时通过 `SourceTransport` 处理脚本的网络和 Cookie 请求。原生账号窗口和分页请求带上从 `state` 取得的 `scriptDigest` 和 `sessionId`。前者识别脚本与服务地址，后者隔离不同登录和设置版本。任一不匹配时返回 `stale`。会话标识只在本次运行有效，不能代替登录凭据。用 `uiLanguage` 指定界面语言，搜索的 `language` 只负责关键词筛选。

| 请求 | 行为 |
|---|---|
| `state`、`catalog` | 读取渠道可见的来源和授权，或读取原版、社区、HTTPS 目录 |
| `prepare`、`commit` | 对内置源、URL 或本地脚本生成一次性预览票据。确认后在独立 VM 中检查实际标识、版本与能力。确认前不执行脚本 |
| `script`、`updates` | 读取待编辑脚本文本，或检查已启用的外部源版本。检查更新不会修改已安装代码 |
| `settings`、`setting` | 读取声明的选项、开关、输入和按钮。只接受已声明的字段，验证和回调在限时 VM 内执行 |
| `select`、`enable`、`remove`、`grant` | 设置当前来源、启停、移除、授予或撤销该源的排行权限 |
| `login`、`cookies`、`web`、`logout` | 执行源声明的账号流程。本地退出先清理账号与 Cookie，保留用户设置 |
| `probe`、`rank` | 主动测试连接返回一部作品，排行按已授权的源和指定周期返回首屏标题与 ID |
| `direct` | 将 `keyword` 按来源声明的编号规则或链接域名匹配。返回 `link`、`details` 和可空的 `id`。链接不能继续走关键词搜索 |
| `suggest`、`tagInput` | 建议保留原值，`tagLabels` 提供译名。私密和多源草稿只向一个启用 `tagSuggestions` 的来源传 `localOnly=true`，不启动脚本。多源另传 `interactive=false`。仅在点选 `customTags` 中的词时调用 `tagInput` |
| `browseInfo` | 返回带原始 ID 和显示标题的排行、分类和选项。用 `kind` 标明搜索、发现、详情或分类。只在分类入口加载动态分类列表。分类选定后再传 `channel` 获取适用于该分类的筛选项 |
| `homeDaily` | [多源与标签推荐](./src/shelf/daily.rs)。传入已授权的 `origins`，每个含 `key`、`scriptDigest`、`logged` 及可选的 `channel`，另传 `tags`、`day`、`seed`、`batch`。空频道使用首个发现频道。有标签时按分类或搜索取数。可按实例指定 `lane`。结果与 `feed` 同形，交给 `home_online` 结合本机阅读和下载记录筛选 |
| `feed` | 按 `kind` 读取 `discover`、`category`、`rank` 或 `search`。排行要求授权。请求含源键、频道或关键词、筛选值和从 1 开始的页码。仅当 `more` 为真时继续。成功后才递增页码，按原样传回 `cursor`，保留本次查询的 `knownCursors` 和 `lastPage`。重复游标会停止翻页 |
| `tagTarget` | 将详情标签的 `keyword` 与 `namespace` 交给同一来源。按返回值进入搜索或带初始筛选项的分类 |
| `detail`、`pages`、`image` | 用来源和作品 ID 打开详情。按章节 ID 获取有序图片引用。把引用作为 `url` 交回同一来源，成功时 `bytes` 为 Base64 编码的 PNG 或 JPEG |

[浏览请求](./src/shelf/browse.rs)的可选 `lane` 在同一漫画源内标识一次可被替换的操作。重新使用同一值会取消前一个请求。不同窗口、查询和图片要使用不同值或省略它。界面更新前仍需核对本地请求版本。按来源、作品、分组、章节和页码恢复阅读，重开时重新获取目录和图片引用。

[在线图片引用](./src/shelf/media.rs)只在内存中有效，退出、禁用或替换来源后失效。最多保留 16,384 项或 16 MiB，先淘汰最早的引用。网络取图限获准的 HTTPS 站点，单张图片上限 16 MiB。[请求规则](./src/source_media.rs)校验地址、方法、请求头和请求体。取图失败时，`onLoadFailed` 最多替换请求 5 次，每次都复查站点。传入 `onResponse` 的图片须小于 6 MiB。`modifyImage` 的绘制指令由[受限画布](./src/shelf/media/canvas.rs)检查尺寸、坐标和面积后执行。详见 [F5 验证步骤](../docs/browse.md#离线复查)。

[传输](./src/shelf/network.rs)按来源和 HTTPS 源站隔离 Cookie，不自动跳转，网络超时 10 秒，普通请求响应上限 4 MiB。Linux 优先使用系统 PEM 根证书，其余使用 WebPKI 根证书。[存储](./src/shelf/storage.rs)使用 ring 的 AES-256-GCM 和系统随机数，凭据和用户设置以密文保存，脚本、来源信息和授权状态保存在应用私有目录。版本未知或文件损坏时拒绝覆盖。详细输入输出可核对[管理器测试](./tests/shelf.rs)、[传输用例](./src/shelf/tests.rs)和 [Swift 调用](../apple/Tests/SourceShelf/main.swift)。

## 收藏与离线存储

B3、F6 和 F7 复用同一个 `SourceShelf`。每个应用数据目录只打开一个实例，多个窗口共享。接口为同步调用，在平台后台线程执行。除单独注明的操作外，成功时返回 `library` 快照。宿主按 `revision` 丢弃迟到的旧快照，避免一次缓慢的下载更新覆盖刚才的暂停或删除。

| 请求 | 输入和结果 |
|---|---|
| `library` | 返回文件夹、收藏、图片、下载、按优先级排列的可运行任务 ID `queuedJobs`、阅读后顺序、新增位置和内存缓存字节数。`@local` 保留给宿主本地书库 |
| `folder`、`removeFolder` | 传 `folder` 创建，另传 `name` 改名。删除时合并到「默认收藏」，不删除漫画文件 |
| `favorite`、`unfavorite` | 添加时传 F5 的 `book`、`chapters`、`updateTime` 和目标 `folder`。指定 `from` 移动，`copy` 为真则保留原记录。移除时使用来源、作品编号和文件夹 |
| `transfer`、`reorder` | 在一个文件夹内批量选择 `books` 的来源与编号，传 `from`、`folder` 和 `copy`。调整顺序时使用从 0 开始的文件夹内索引 |
| `order`、`insert`、`read` | `order` 取 `first`、`last` 或 `keep`。`insert` 的 `value` 取 `first` 或 `last`。首次成功显示正文后发送一次 `read`，按来源与作品编号调整所有所属文件夹的顺序。每次打开创建一个 `visit`，同一次换章复用。进程内记住最近 256 个访问标识 |
| `follow`、`checkUpdates`、`markRead` | 按来源、作品编号启停追更。可按 `folder` 检查，空字符串表示全部。记录新章节或更新日期，失败数见 `failures`。标为已读不触发重排 |
| `remoteFolders`、`remoteList` | 返回来源实际提供的文件夹、成员状态及可用操作。按页码或游标列出作品，保留可选的 `favoriteId` |
| `remoteFavorite`、`remoteCreate`、`remoteDelete` | 使用来源脚本回调修改服务端，宿主先确认。无相应能力时不应提供入口 |
| `syncFolder` | 传来源、远程文件夹编号和本地 `name`，可用 `limit` 限制到 1–200 页，省略则读取全部。逐页核对关联再写入，返回 `added`。无关同名文件夹返回 `conflict` |
| `exportFolder`、`importFolder` | 交换 `content` 字符串，参照 [Android JSON](../protocol/source/v1/favorites.json)。导入创建独立文件夹，返回 `imported`。不采用导入文件中的封面路径 |
| `picture`、`removePicture` | 保存时传作品、分卷章节、0 起始页码和正在显示的图片引用。独立副本可在移除下载后查看 |
| `archives` | 详情中 `archives` 为真时传入来源 `key` 和作品 `id`。返回 `items` 和 `scriptDigest`。整包入队传 `book`、所选 `archive` ID 和该摘要。签名地址只在核心内解析。已有同书下载时无法加入整包 |
| `enqueue`、`step` | 传 `book` 和选中的 `chapters` 入队。分批选章时另传 `positions`，与所选各章一一对应，值为完整目录中从 0 开始的位置。离线目录按原顺序排列。宿主按 `queuedJobs` 选择任务，传 `job` 推进一页或流式接收一个整包。暂停、失败和完成状态不会被自动取走 |
| `pause`、`resume`、`prioritize`、`cancelDownload` | 按 `job` 暂停、恢复或重试、提前、取消或移除。已完成的章节只有显式删除才清理 |
| `offlineDetail`、`offlinePages`、`image` | 使用 `key` 和 `id` 查已完成的章节。按 `chapter` 与 `group` 获取本地图片引用，读图仍校验来源。无需登录或运行脚本 |
| `clearCache` | 清空临时图片，保留个人数据。各平台另外释放自己的解码缓存 |

[整包下载](./src/shelf/personal/transfers/archive.rs)只接受已授权的 HTTPS 地址，最多 8 GiB。宿主读取 `archive`、`bytes` 和 `totalBytes` 显示进度，长度未知时总量为 0。断点由原地址、最终地址、长度和强 ETag 的摘要标识。核心直接在已校验的块上定位和解码，验证完整目录后一次替换为各章的离线记录。重试损坏的章节只替换对应章节。书库交换 v1 与 Android 一致，排除整包和本地生成的章节 ID。

[队列](./src/shelf/personal/transfers.rs)先[写页文件](./src/shelf/personal/files.rs)，再原子替换 `personal/library.json`。文件名由本机随机生成。重启后清理未提交的孤立文件，缺页或读图校验失败时从受影响的页恢复。仅在内存中保存在线图片引用。若重新请求得到的图片列表摘要改变，重新下载这一章，避免新旧页面混排。个人目录包含书目、来源与章节标识和已保存的图片，按应用私有数据管理。此目录不写 Android 的 Room 数据库。

空请求体的 GET 遇到断网、超时或 HTTP 502–504 时最多重试一次。不会自动重放失败的 POST。图片传输上限 16 MiB，解码尺寸单边最多 32,768 像素，面积最多 33,554,432 像素，解码器分配限额 128 MiB。引用缓存和图片缓存分别计量。图片缓存按 Base64 字节数限制为 32 MiB，最多 128 项。此限制不包括原生界面的纹理、解码缓冲和用户主动下载的文件。见[复查记录](../docs/client-coverage.md#b3f6f7-验证记录)。

## 书库迁移与手动同步

[书库交换 v1](../protocol/library/v1/README.md)分开可迁移记录和设备权限。[计划](./src/backup.rs)统一校验、范围、去重和回滚类别。[文件匹配](./src/backup_match.rs)返回待计算摘要的副本索引和准确页序。Android 精简绑定通过 `backup_plan` 使用同一套规则。[历史格式适配](./src/legacy.rs)核对旧章节序号、页码、来源及原生备份的表和文件清单。Apple、Windows 和 Linux 通过 `backupExport`、`backupInspect`、`backupApply` 交换进度和存储清单，预览修订号过期时拒绝写入。重试合并不会重复添加同一作品或下载。按源章节创建的下载在另一设备恢复为暂停计划，需自行恢复来源与授权。

`syncPull`、`syncPush` 使用单个 HTTPS 文件和条件请求，不使用来源 Cookie，不跟随跳转。[条件写入与记录核对](./src/sync.rs)在合并完成后检查所选类别与实际导出内容。离线开关和网络超时在网络层检查。应用锁、系统凭据与文件选择由客户端负责。Android 的 Room 数据库只由 Android 写入。样本和故障注入用例见 [shelf.rs](./tests/shelf.rs)。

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
| 核心与 Android 桥接库 | `0.1.0` | [Cargo.toml](./Cargo.toml)、[Android 版本目录](../gradle/libs.versions.toml) |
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

脚本运行 Rust 测试、协议校验和 [Kotlin 绑定测试](../core/rustbridge/src/test/kotlin/com/github/gwx90/revenera/core/rustbridge/BindingsTest.kt)。[布局测试](./tests/layout.rs)和 Android 的真实注册表共用 [14 组固定输入](../protocol/home/layout-v1-cases.json)。Android 另用 10,000 组生成输入复查迁移前的输出摘要，详见[贡献指南](../CONTRIBUTING.md#回归排查)。脚本还验证布局迁移、模块重装、实例授权和 AAR、四个调试 APK 内的绑定类、原生导出及各 ABI 的 Rust 和 JNA 库。

单独构建桥接库或 Android 客户端时，可分别运行以下命令。

```sh
./gradlew :core:rustbridge:assembleRelease
./gradlew :app:assembleFossDebug
```

[:core:rustbridge](../core/rustbridge/build.gradle.kts) 使用项目指定的 NDK 和最低 API 编译动态库，产物为 `core/rustbridge/build/outputs/aar/rustbridge-release.aar`。[:core:model](../core/model/build.gradle.kts) 在所有构建中引入该 AAR 和 Android 版 JNA。JVM 测试从同一组绑定加载宿主机动态库。Gradle 会在编译时生成所需文件。

### 首页布局与升级

Android 调试和发布包都通过 UniFFI 执行首页注册、解析和编辑。生产代码没有 Kotlin 布局算法、后台对照或回退开关。

- [注册表](../feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeModule.kt)只向 `register_layout` 传递宿主认定的内置身份。重复注册时，仅有一个可信内置实现的组由该实现胜出，其他冲突组全部隔离。通过校验的候选按默认序号和 ID 排序。
- `resolve_layout` 接收布局 v1。Android 保留[本机实例格式 v2](../core/datastore/src/main/kotlin/com/github/gwx90/revenera/core/datastore/HomeLayoutStore.kt)和旧版原始记录。宿主先将不符合 v1 语法的旧名称映射为稳定实例标识，再将结果映回原名称。缺失模块保留位置与隐藏状态，未来版本禁止覆盖。
- [编辑草稿](../feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeLayoutDraft.kt)从 `layout_choices` 获取可见项、可添加项、可复制项和实际要保存的布局。安装后尚未放到首页的包不占用 128 个实例名额。拖动只重排可见位置。副本编号可以复用，每次新建的实例标识都不同。保存时宿主核对原始快照，成功后才清理已删除实例的授权。
- [离线模拟器脚本](../compatibility/emulator.sh)使用旧版 APK 和当前 APK 检查真实升级。重放方法见[兼容性说明](../compatibility/README.md#android-模拟器切换测试)。

### 发布与测量

先在联网环境准备 Gradle 和 Cargo 依赖。发布脚本离线构建，默认生成未签名 APK，覆盖两套图标、FOSS 与 FCM 和两种 ABI。[发布检查](../scripts/verify-release.py)验证 R8 处理后的绑定类、原生导出、APK 的 ZIP 对齐，以及打包前后每个 ELF 的架构和 16 KB 段对齐。

```sh
scripts/build-release.sh
python3 scripts/measure_home.py sizes app/build/phase5-release/default app/build/phase5-release/no-dragon
```

[测量工具](../scripts/measure_home.py)按 APK 文件字节数计算两组同名安装包的差值。冷启动测试使用专用测试设备。先启动一次完成初始化，选择默认的「合写」图标，保持首页布局、数据和解锁状态一致。脚本强制停止测试应用，从默认桌面图标 `LauncherWrite` 启动，保留应用数据。

```sh
python3 scripts/measure_home.py cold --serial "$ANDROID_SERIAL" --runs 3
```

冷启动记录 `am start -W -S` 的 `TotalTime` 及中位数，只接受返回成功、启动类型为 `COLD`、目标正确且进程未重启的样本。首次展示耗时与推荐内容加载耗时分别看待。

在速度较慢的模拟器上，`am start -W` 可能在首帧绘制前超时。可给上述冷启动命令加上 `--frame`，使用设备单调时钟，独立测量新进程的 `am_proc_start` 到 `MainActivity` 首个 `FrameCompleted` 的间隔。此模式要求设备保持唤醒，且能读取 Android 事件日志和 `dumpsys gfxinfo` 的完整首帧记录。它不计进程创建前的等待时间，也不使用超时返回的 `WaitTime`。两种口径的样本不能混合统计。

### R3 验证记录

以下是 B1 统一内容规则前的历史数据。当前每个 Android 安装包都包含 Rust 和 JNA，表中的包体增量只适用于当时的版本。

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

当时切回后首页可启动，取回的 APK 与原 Kotlin 测试包逐字节一致。

模拟器使用纯软件模拟，启动时曾遇到系统服务超时。采样期间延长了系统服务的等待时间。相同 Kotlin 包的两轮结果相差很大，无法据此判断哪种实现更快。此次未测 ARM64 真机、FCM 设备启动或无白龙娘图标的发布包。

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
