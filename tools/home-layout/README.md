# 首页布局对照验证

[Android 首页](../../feature/home/src/main/kotlin/com/github/gwx90/revenera/feature/home/ui/HomeLayoutDraft.kt)通过 UniFFI 调用 [ReVenera-Core](../../ReVenera-Core/README.md)。命令行工具在开发机上调用同一份 Rust 注册与布局接口，和 Android 绑定分别对照测试目录中冻结的旧版行为。校验覆盖布局计算接口 v1。[A1 迁移](../../TODO.md#a--android-首个可安装模块)后，Android 将本机 v2 自定义布局的实例 ID 传给该接口，再将结果映射回已注册模块和暂不可用的条目。

## 计算边界

1. 宿主提供可信内置身份，Rust 的 `register_layout` 完成注册、冲突处理和默认排序。测试用 `registered` 记录入选项在原始候选数组中的下标，以便确认同名候选中谁被选中。测试数据的 `builtIn` 只用于还原宿主已知的内置对象，外部插件不能声明它。
2. Rust 的 `resolve_layout` 接收已去重且按默认顺序排列的 ID、各项默认隐藏标记和已保存的配置。计算过程不访问存储、网络或界面。
3. 比较 `order`、`hidden`、`visibleIds`、`addableIds`、`canSave`。只有 `hidden` 按集合比较。仅出现在隐藏列表里的 ID 按首次出现顺序补入布局。暂时不可用的 ID 保留位置。未来版本仅展示默认布局，禁止覆盖。

[共享样例](../../protocol/home/layout-v1-cases.json)中的 `input` 包含候选模块与配置，`expected` 是手工固定的预期结果。常规 Android 首页测试会用真实注册表核对这些样例。构建时会编译共享 Rust 核心，只有开启布局对照才会启动独立的命令行工具。Rust 测试独立读取同一文件。

## 运行

在仓库根目录按[构建说明](../../README.md#从源码构建)配置 Android 工具链，准备 Rust 和 Cargo。本次验证使用 Rust 1.89.0。

```sh
cargo test --locked --manifest-path tools/home-layout/Cargo.toml
./gradlew :feature:home:testDebugUnitTest --tests '*HomeLayoutContractTest' -PverifyRustLayout=true
```

第二条命令启动一个 Rust 进程。每行输入和输出各一个 JSON 对象。[对照测试](../../feature/home/src/test/kotlin/com/github/gwx90/revenera/feature/home/HomeLayoutContractTest.kt)先检查 14 组固定样例，再用 `java.util.Random(0x52455631L)` 生成 10,000 组输入。旧版行为、命令行工具与 Android 绑定处理同一份输入，覆盖冲突、非法 ID、同序排序、缺失模块、隐藏项、64 项列表和不同版本。

成功时在 `feature/home/build/reports/home-layout/result.txt` 记录数量与种子。结果不一致时测试失败，日志给出样例名或种子和从 0 开始的序号。工具保存 `original.json`，逐项移除模块、排序和隐藏条目，并尝试恢复默认版本和自定义标记，直到再删除单项或恢复标记就无法复现。该目录下的 `minimal.json` 可直接重放，`kotlin.json` 和 `rust.json` 记录缩减后两端的结果。

```sh
cargo run --locked --quiet --manifest-path tools/home-layout/Cargo.toml \
  < feature/home/build/reports/home-layout/minimal.json
```

若要同时检查插件协议，请先安装[校验器依赖](../../protocol/home/v1/requirements.txt)，再运行 [scripts/verify-home.sh](../../scripts/verify-home.sh)。按[桥接说明](../../ReVenera-Core/README.md)准备两个 Android 目标后，可运行 [scripts/verify-rustbridge.sh](../../scripts/verify-rustbridge.sh)，额外验证实际打包的 AAR 和两种 ABI 的 APK。若差异仅出现在绑定路径，测试会将复现输入与两端结果单独写到报告目录的 `uniffi/` 下。
