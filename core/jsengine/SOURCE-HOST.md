# Android 漫画源宿主

[SourceHost](src/main/kotlin/com/github/gwx90/revenera/core/jsengine/SourceHost.kt) 是不依赖 Android 类型的 Kotlin 接口。每个实例绑定一个已安装的漫画源，`key` 标识该源。调用方按 [v1 样例](../../protocol/source/v1/cases.json) 指定操作名和参数列表，始终用源标识与原始漫画 ID 一起定位作品。分组名、章节 ID 和游标保留脚本给出的顺序和文本，包括前导零。

```kotlin
suspend fun firstPage(host: SourceHost, query: String): Any? =
    host.sourceRequest("search.load", listOf(query, emptyList<String>(), 1))
```

- 接口允许搜索、排行、详情、章节图片、账号登录与退出、查询登录状态。章节目录取自 `comic.loadInfo` 的 `chapters` 字段。无分章作品的 `comic.loadEp` 传入漫画 ID 和 `null`。
- 参数在进入脚本前校验。返回值仅含 JSON 数据。对象中的回调和二进制字段会移除，数组相应位置保留为 `null`。宿主负责释放回调。
- `SourceRequestException.error.code` 区分无效参数、未支持的操作、需要登录和源错误。脚本抛出的文本可能包含凭据，接口不传递这些文本。取消调用协程后，调用方按协程取消处理，对应共享样例的 `cancelled`。
- [ComicSource](src/main/kotlin/com/github/gwx90/revenera/core/jsengine/ComicSourceParser.kt) 实现该接口。Android 的搜索、排行榜与详情共用 `invokeSourceData`，保留应用内处理 Cloudflare 验证时所需的原始异常。图片处理等仍需回调的操作继续走原有接口。

Android 沿用现有 QuickJS-NG JNI、账号存储、HTTP 和 Cookie 处理。精简的 Rust 绑定负责[参数、版本与会话写入](../../ReVenera-Core/src/source_host.rs)、[目录](../../ReVenera-Core/src/source_catalog.rs)、[分页与跳转](../../ReVenera-Core/src/source_browse.rs)和[图片请求](../../ReVenera-Core/src/source_media.rs)。Android 不链接第二份脚本运行时。

[每次调用](src/main/kotlin/com/github/gwx90/revenera/core/jsengine/SourceSession.kt)携带已挂载的来源。脚本初始化、密码、Cookie 与网页登录先暂存数据，确认时复查是否仍在使用该来源。拒绝或取消时不提交草稿。注销后，较早发出的读取不能再写回账号。登录钩子新增的会话字段名随原有数据文件一起保存，保留常规脚本数据与设置。调用方无法借助操作名直接访问私有源数据或任意脚本方法。这个限制只约束客户端请求。脚本本身仍在已安装源的运行环境中执行，只应安装可信来源的脚本。

## 漫画源和找书

[init.js](src/main/assets/init.js)只探测可调用的方法路径。Android 和其他端把路径交给同一份 [Rust 能力表](../../ReVenera-Core/src/source_content.rs)。安装时读取脚本声明，表单和选项按[共享规则](../../ReVenera-Core/src/source_forms.rs)整理。跨语言传输的值不包含回调句柄。按钮回调和动态分类加载器仍由所属的 VM 调用。

浏览操作使用 `browseRevision` 绑定脚本与账号。切换账号或改变设置时作废旧的下一页。保留原账号的自动续登不打断当前分页。聚合和私密模式不向脚本请求输入建议。链接只交给域名匹配的来源。历史读写参见 [Rust 8 验收记录](../../TODO.md#rust-8-验收记录)。

## 验证

在仓库根目录使用 Android SDK、NDK、CMake 和 JDK 运行以下测试。

```sh
./gradlew :core:jsengine:testDebugUnitTest :feature:details:testDebugUnitTest :feature:search:testDebugUnitTest
```

测试通过 Robolectric 和宿主机编译的 QuickJS-NG JNI 库安装两个[离线模拟源](../../protocol/source/v1/)。它们使用同一个漫画 ID，分别返回不同作品。测试核对旧调用与新接口的数据，验证登录状态隔离、取消挂起的请求后继续使用同一会话，以及 Android 端章节映射与搜索重试。样例使用虚构账号和保留域名，无需真实站点或用户凭据。
