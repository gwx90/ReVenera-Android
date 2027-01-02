# 参与 ReVenera 开发

从仓库根目录运行以下命令。先选与改动相关的最小测试集，再检查实际客户端。开发顺序和验收条件见 [TODO](./TODO.md#共享核心迁移)，功能差距见[跨端对照表](./docs/client-coverage.md)。

## 第一次运行

修改推荐、搜索、布局或阅读规则时，安装 Rust 1.89 或更新的稳定版、Cargo 和本机 C 工具链即可开始。第一次运行需要下载锁定依赖。

```sh
cargo test --locked --manifest-path ReVenera-Core/Cargo.toml --no-default-features \
  --test rules --test home --test layout --test layout_editor --test reader
```

例如修复同一作品在两个分卷里有相同章节编号的问题，先在 [reader.rs](./ReVenera-Core/tests/reader.rs) 写出能够复现的目录和预期页码。涉及持久化时，再用客户端测试保存、关闭、重开和再次导出。只比较预览条数无法发现写入时覆盖其他章节的错误。

## 测试放在哪里

| 变更 | 首要验证位置 | 客户端需要验证什么 |
|---|---|---|
| 身份、排序、分页、去重、数量上限、冲突与错误 | [核心测试](./ReVenera-Core/tests/) | 字段、枚举、下标与错误类型能否准确往返 |
| 多端都要使用的输入和预期 | [协议目录](./protocol/)，例如[内容规则](./protocol/rules/v1/cases.json)和[布局](./protocol/home/layout-v1-cases.json) | 用生产绑定读取同一份样例，保留原生类型转换检查 |
| 数据库、文件、旧备份、账号和系统任务 | 各端实际适配器，跨版本用例见[兼容性说明](./compatibility/README.md) | 中断与重试、升级和回退、落盘、重开，写入只执行一次 |
| 导航、窗口、手势、外观、键盘和辅助功能 | 各平台的界面测试 | 真实控件和系统行为，分别说明已验证的设备和运行环境 |

同一个业务决定由共享核心实现一次。迁移时先锁定旧版结果，再接入客户端。确认替代测试能检出原缺陷后，删除旧实现和临时对照工具。保留能发现桥接、数据迁移和用户操作问题的回归用例。样本请使用虚构书库，去掉 Cookie、令牌、个人服务器地址和私人文件。

## 按改动复查

**共享核心**需要检查 Android 使用的精简功能组合和包含书库、漫画源的完整组合。联网和大归档测试默认跳过，按需分别运行 [公开源](./TODO.md#复跑-rust-4)与[归档](./TODO.md#复跑-rust-5)用例。

```sh
cd ReVenera-Core
cargo test --locked --no-default-features --features ffi
cargo test --locked --features ffi,shelf
cargo fmt --check
cargo clippy --locked --all-features --all-targets -- -D warnings
cd ..
```

**协议与工具**需要 Python 3.11 或更新版本。建议使用虚拟环境。以下检查无需 Android SDK。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
python3 -B -m unittest discover -s protocol/home/v1
python3 -B -m unittest discover -s compatibility
python3 -B -m unittest discover -s scripts
```

**Android** 按[构建说明](./README.md#从源码构建)准备 JDK、SDK、NDK 和 Rust 目标。首页、详情、发现和搜索通过 `testImplementation` 使用 [`:testing:source`](./testing/source/)。每次测试新建 `SourceTestEnvironment`，用 `use` 或 `@After` 关闭。共享测试类提供准备、断言辅助和清理方法，具体用例按用户操作分组。

| Android 测试目录 | 从这些用例开始 |
|---|---|
| [首页](./feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/) | 推荐与换批看 `HomeRecommendationsTest`，布局编辑看 `HomeLayoutEditingTest`，签名包交互看 `HomePackageRouteTest`。 |
| [追更](./feature/follow/src/test/kotlin/com/github/gwx90/revenera/feature/follow/) | 订阅、撤销与通知分别看 `FollowSubscriptionTest`、`FollowRevocationTest`、`FollowNotificationTest`。 |
| [阅读器](./feature/reader/src/test/kotlin/com/github/gwx90/revenera/feature/reader/) | 续读看 `ReaderContractTest`，收藏看 `ReaderFavoritesTest`，图片加载和画布手势看 `ReaderImagePipelineTest`、`ReaderCanvasInteractionTest`。 |
| [应用导航](./app/src/test/kotlin/com/github/gwx90/revenera/) | 首页、悬浮底栏、设置、封面过渡和外部跳转分在五个 `*NavHostTest` 类中。 |

```sh
# 针对一个功能，例如首页编辑或应用导航
./gradlew :feature:home:testDebugUnitTest --tests '*HomeLayoutEditingTest'
./gradlew :app:testFossDebugUnitTest --tests '*NavHostTest'

# 与 CI 一致的库和 FOSS 应用单测
./gradlew --max-workers=2 verifyShiftLeft testDebugUnitTest :app:testFossDebugUnitTest
```

[首页脚本](./scripts/verify-home.sh)会生成验收包和两种宽度的截图。[完整桥接脚本](./scripts/verify-rustbridge.sh)还会构建 AAR、FOSS 和 FCM 调试 APK，检查两个 ABI 和 DEX 中的绑定类，若 APK 含测试环境类则失败。涉及模块存储升级时用完整克隆运行 [A3 兼容检查](./compatibility/android.sh)。

**其他客户端**按[Apple](./apple/README.md#重放与构建)、[Windows](./windows/README.md#验收)或[Linux](./linux/README.md#验收)的环境要求选择 `apple/verify.sh`、`./windows/build.ps1 -Platform x64 -Review` 或 `linux/verify.sh`。主机数据层测试与设备界面验收分开记录。

## 回归排查

- 固定样例失败时按样例名定位输入。先直接跑 Cargo，再跑对应客户端。只有客户端失败时，检查桥接参数、页面编号、状态保存和重开路径。
- Android 的布局与内容规则测试还会重放固定种子，分别为 `0x52455631` 的 10,000 组布局和 `0x425231` 的 1,000 轮内容输入。布局使用 [`b84399b` 的旧版结果](https://github.com/gwx90/ReVenera-Android/blob/b84399b/feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomeLayoutContractTest.kt)，将隐藏集合排序后按顺序拼接各次输出的紧凑 UTF-8 JSON，计算 SHA-256。内容规则的编码见[规则说明](./protocol/rules/v1/README.md#验证)。
- 摘要不一致时先核对生成器和序列化。需要追溯时，从 Git 历史取出旧版，在临时工作树按同一种子比较，找到首个差异后补成可读的固定样例。避免直接用失败运行的输出覆盖预期。

提交前运行 `git diff --check`，确认只包含本次改动。清理自己生成的构建产物、截图和临时工作树。说明改动解决的场景、运行过的命令和未验证范围。
