# 漫画源接口 v1

[Android 宿主](../../../core/jsengine/SOURCE-HOST.md)和[跨平台宿主](../../../ReVenera-Core/src/sources.rs)使用同一份 QuickJS-NG 源码和 [init.js](../../../core/jsengine/src/main/assets/init.js)。[source.js](./source.js) 和 [second.js](./second.js) 是两个本地模拟源。它们都有 ID 为 `007` 的漫画，分别对应不同的书。用 **源键和原始漫画 ID** 一起标识作品。不要把 ID 转成数字，也不要解析或改写下一页游标。

## 请求与响应

一个会话绑定一个源。[cases.json](./cases.json) 中的 38 条请求按顺序运行，前后共享登录状态。每条请求给出 `operation`、位置参数数组 `args` 以及预期的 `result` 或 `error`。调用方只能使用下表中的操作。页码从 1 开始，范围为正的 32 位有符号整数。游标为字符串，首页传 `null`。

| 操作 | 参数示例 | 返回值 |
| --- | --- | --- |
| `search.load` | `["风", ["reverse"], 1]` | 漫画列表与可选总页数 |
| `search.loadNext` | `["风", [], "2:+/风"]` | 漫画列表与下一页游标 |
| `categoryComics.ranking.load` | `["day", 1]` | 指定榜单的一页 |
| `categoryComics.ranking.loadWithNext` | `["day", null]` | 榜单列表与下一页游标 |
| `comic.loadInfo` | `["007"]` | 作品详情及可选章节目录，保留分组和章节 ID |
| `comic.loadEp` | `["007", "e/2"]` | 章节图片列表，无分章作品的第二个参数传 `null` |
| `account.login` | `["fixture", "accept"]` | 布尔值。沿用 Android 的约定，脚本明确返回 `false` 表示拒绝 |
| `isLogged` | `[]` | 当前源的登录状态 |
| `account.logout` | `[]` | 清除本地账号状态并返回 `null` |

返回数据只包含 JSON 值。回调和二进制对象从对象字段中移除，在数组中以 `null` 占位。调用方按 `invalid_arguments`、`unsupported`、`login_required`、`source_error` 分别处理参数错误、缺少能力、登录问题和其他源错误。脚本异常文本可能含敏感信息，接口只传错误码。取消对应 `cancelled`，页面应丢弃该次请求的结果。Android 通过取消调用协程处理，Android 内部的验证页面仍可处理原始异常。

## 找书与账号样例

[云帆](./browse.js)和[第二个书架](./second.js)扩展了上面的离线用例。它们用于测试客户端的漫画源管理器，保留现有 38 条会话请求。具体输入和结果见[离线复查](../../../docs/browse.md#离线复查)。

- `APP.locale` 取当前界面语言。源翻译优先查区域键，再查语言键。标签按原始命名空间和关键词跳转，选择筛选或排行周期时传原始选项 ID。
- `comic.idMatch` 匹配原始文本。只有声明的域名才会触发 `comic.link.linkToId`。也兼容旧版顶层声明。来源缺少详情方法时不提供可打开的详情。
- `search.suggest` 可返回关键词列表。单选云帆时用 `draft` 验证是否触发脚本。聚合或私密输入只做本地补全。`enableTagsSuggestions` 和 `enableTagsTranslate` 分别控制词典补全和中文标签翻译。
- `first` 和 `second` 是虚构用户。脚本只接受测试口令 `accept`。`whoami` 返回语言、测试用户名和宽屏设置，`expired` 模拟续登后依然过期。勿在样例中使用真实凭据。

## 跨平台宿主

在 Rust 启用 `sources`，生成 Swift 绑定时使用 `--sources`。Apple、Windows 和 Linux 构建使用包含此特性的 `shelf`，Swift 开关为 `--shelf`。Android 使用精简的 Rust 绑定和现有的 QuickJS-NG JNI。两种宿主先用[相同的请求校验](../../../ReVenera-Core/src/source_host.rs)，再调用脚本。目录版本下限、过期重登、分页、详情标签和媒体规则可单独在没有脚本引擎的构建中测试。漫画源与声明式首页模块的安装、授权彼此独立。

- 在后台线程创建 `SourceSession`，传入期望的源键、可信脚本文本和可选的 `SourceTransport`。初始化核对源键、名称、版本与最低应用版本，失败可返回 `invalid_source`。用 `metadata()` 读取能力和榜单选项。每个会话有自己的执行线程、脚本环境和内存数据。
- 调用 `call(operation, arguments_json, cancel)` 时传 JSON 数组文本和新的 `SourceCancellation`。返回值为 JSON 文本。会话一次只接受一项操作，重入或并发请求返回 `busy`。其他线程可以调用 `cancel()`。取消不会回滚脚本已完成的操作。失控脚本持续产生待执行任务时，宿主会终止该会话，需重新创建。
- 脚本和请求参数分别限制为 4 MiB，返回值限制为 8 MiB。每个虚拟机使用 64 MiB 堆上限和 512 KiB 栈上限。单次脚本执行限时 15 秒。输入输出超限和超时分别对应 `limit` 和 `timeout`。同步的宿主回调必须自行设置网络时限并响应取消。
- 未提供传输实现时，HTTP 和 Cookie 请求返回 `offline`。启用后，宿主将受信的会话源键、来自脚本的请求 JSON 和取消令牌传给 `exchange`。客户端负责校验目标地址、重定向和授权，按源隔离 Cookie。返回 JSON 文本，写入成功可返回 `"null"`，拒绝或断网返回空字符串。测试仅注入本地响应。
- 单独使用 `SourceSession` 时，仅在会话内保存登录参数。源明确报告登录过期时，允许使用本次会话的登录参数重试一次。禁用、删除或切换账号时丢弃会话。不要记录凭据、请求头或 Cookie。

这组测试覆盖上表操作。[F4 管理器](../../../docs/sources.md)另行验证真实站点、账号持久化、网页登录回传和安装更新。参见 [D3 分发范围](../../../docs/distribution.md)。脚本接口没有开放文件、剪贴板或系统界面访问。

## F5 找书与阅读样本

[云帆](./browse.js)与[第二个源](./second.js)共享作品 ID `007`。前者提供游标发现、分类、按页搜索、日榜、详情和两个分卷。四张正文取自[测试漫画](../../reading/chapters.cbz)，可逐字节核对下卷的第一张图片。后者只返回搜索标题。具体步骤见[离线复查](../../../docs/browse.md#离线复查)。这组检查独立于 B2 的 38 个用例。

## 收藏夹与网络收藏

[云帆](./browse.js)提供两个网络收藏文件夹和两部作品。`favorites.loadFolders` 返回文件夹及指定作品已加入的文件夹编号。`loadComics(page, folder)` 使用数字页码，游标型来源可改用 `loadNext(cursor, folder)`。调用 `addOrDelFavorite(id, folder, enabled, favoriteId)` 时保留来源分配的收藏记录编号。新建和删除文件夹取决于 `addFolder` 和 `deleteFolder`。此样本的状态仅保存在测试源自己的存储中。管理接口、清缓存和按章下载见[共享核心说明](../../../ReVenera-Core/README.md#收藏与离线存储)。

[收藏夹样本](./favorites.json)同时含有《风眼》和一个本地归档编号。Android 的 [FavoriteFolderJson](../../../feature/favorites/src/main/kotlin/com/github/gwx90/revenera/feature/favorites/ui/FavoriteFolderJson.kt) 和 [Rust 读写器](../../../ReVenera-Core/src/shelf/personal/exchange.rs)独立读写并逐字段对照。优先使用 `sourceKey`，旧数据缺少该字段时按已知来源和旧版类型编号解析。没有唯一匹配时拒绝导入。书目传输不含阅读进度、账号和实际漫画文件。

## 复跑

从仓库根目录分别运行 [Rust 用例](../../../ReVenera-Core/tests/sources.rs)、[Swift 消费测试](../../../ReVenera-Core/tests/sources.swift) 和 Android JNI 测试。运行 Rust 用例需要 C11 编译器，绑定与 Android 工具链见[核心构建说明](../../../ReVenera-Core/README.md#验证)。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,sources --test sources
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --features ffi,shelf --test shelf
python3 -B ReVenera-Core/build_swift.py --sources
./gradlew :core:jsengine:testDebugUnitTest :feature:details:testDebugUnitTest :feature:search:testDebugUnitTest :feature:favorites:testDebugUnitTest
```
