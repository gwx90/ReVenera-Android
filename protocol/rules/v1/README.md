# 内容规则 v1

[固定样本](cases.json)供 [Rust 核心](../../../ReVenera-Core/src/rules.rs) 和 [Android 适配器](../../../core/model/src/main/kotlin/com/github/gwx90/revenera/core/model/ContentRules.kt) 共用。每个函数只接收本次计算所需的值并返回结果。网络请求、登录状态、缓存、历史和下载记录的读写仍由宿主处理。样本使用虚构数据。

## 每日推荐

书籍身份为 `[源键, 漫画 ID]`。不同源的同号漫画可以并存。返回的下标都从 0 开始，分别指向当前函数的输入列表。为便于核对，样本把三步结果都换算成原始 `wave` 的下标。

1. `daily_candidates` 对一批候选使用带符号 32 位种子，按 Kotlin `shuffled(Random(seed))` 的顺序选取启用源中的第一份副本。先去重，再过滤内容。先前批次的 `selected` 计入 24 本上限。Android 仍负责逐源取样和生成每批种子，同一批输入与种子可重放。
2. `daily_eligible` 排除未启用的源、本地漫画、空白 ID 或标题。逐字段检查标题、副标题、简介和各标签，忽略空白屏蔽词，按不区分大小写的子串匹配。上次展示的 `previous` 移到新书后，同类内保留顺序。样本覆盖中文、希腊语、土耳其语和德语字符。Unicode 大小写映射随运行时版本可能有差异。
3. 宿主只查询通过筛选的条目。`daily_picks` 根据历史和下载记录的键排除已读和已下载漫画，按顺序保留前 10 本。缓存命中和换批无结果时也要重新筛选。

## 搜索

- `search_sources` 按选择顺序去重并剔除不可用的源。`null` 表示使用全部可用源，空列表表示全部取消。
- `search_keyword` 仅对 `nhentai` 和 `ehentai` 启用所选的中、英、日语言过滤。启用后先去掉首尾空白。空关键词或已含 `language:` 的查询无需追加。
- `search_selection` 按位置用非空白选项覆盖默认值。无默认值时保留全部传入选项。
- `search_has_more` 对游标分页检查下一游标是否非空白。页码分页优先比较总页数，总页数未知时检查当前页是否含结果。

## 章节定位

`locate_chapter` 接收按显示顺序排列的 `[章节 ID, 话序号, 分组序号]`。话序号和分组序号从 1 开始。样本的 `lookups` 每行附加第四项，表示预期的从 0 开始的下标或 `null`。

- 有 ID 时，唯一匹配优先，重复 ID 需匹配分组。ID 消失时返回 `null`，避免把旧页码应用到另一话。单卷的空字符串可以匹配无 ID 章节。
- 无 ID 时，无分组按全书位置并限制在有效范围。有分组先找组内序号，再兼容旧版保存的全书位置，仍须属于同组。越界用该组末话，不存在该组时用全书首话。空目录返回 `null`。

## 验证

Android 通过 UniFFI 调用 Rust 的八项规则。Kotlin 只负责转换参数和接收结果。所有构建都依赖原生绑定，加载或调用失败时不会改用另一套算法。首页布局和[阅读规则](../../../ReVenera-Core/src/reader.rs)也通过同一份原生库执行。

按[构建说明](../../../README.md#从源码构建)准备工具链，再从仓库根目录运行以下命令。

```sh
cargo test --manifest-path ReVenera-Core/Cargo.toml --locked --no-default-features --test rules
cargo test --manifest-path ReVenera-Core/Cargo.toml --locked --no-default-features --features ffi --test rules
./gradlew :core:rustbridge:testDebugUnitTest :core:model:testDebugUnitTest --tests '*ContentRulesTest*'
./gradlew :app:assembleFossDebug
```

[回归测试](../../../core/model/src/test/kotlin/com/github/gwx90/revenera/core/model/ContentRulesTest.kt)先核对固定样本和推荐上限，再以 `0x425231` 为种子生成 1,000 轮输入。迁移前已逐轮比对 [Kotlin 旧实现](https://github.com/gwx90/ReVenera-Android/blob/85789e1/core/model/src/main/kotlin/com/github/gwx90/revenera/core/model/ContentRules.kt) 和 Rust 的八项返回值。每轮按上文函数顺序写成紧凑 JSON 数组，对连续的 UTF-8 字节计算 SHA-256。现在直接把 Rust 结果与保存的旧版摘要比较。若校验失败，先排查输入生成、序列化和规则变化。

[模拟器测试](../../../compatibility/README.md#android-模拟器切换测试)用两种首页布局的 APK 分别运行全部八项规则。
