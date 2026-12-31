# ReVenera-Core

这个独立的 Rust crate 目前只通过 UniFFI 导出 [`resolve_layout`](./src/lib.rs)。宿主按默认顺序传入已注册模块和一份可空的布局 v1，得到顺序、隐藏项、可见项、可添加项和保存权限。注册、权限、编辑和持久化都留在客户端。计算不访问网络或数据库。

## 版本与兼容性

| 项目 | 固定版本 | 约束位置 |
|---|---|---|
| 核心与 Android 桥接库 | `0.1.0` | [Cargo.toml](./Cargo.toml)、[Android 版本目录](../gradle/libs.versions.toml)、[对照工具](../tools/home-layout/Cargo.toml) |
| UniFFI 库及绑定生成器 | `0.29.5` | 同一份 [Cargo.lock](./Cargo.lock) 与 [绑定配置](./uniffi.toml) |
| JNA | `5.17.0` | Android 使用 AAR，JVM 测试另加开发机的 JAR |

升级核心时同步更新三处版本和两个 Cargo 锁文件。[生成脚本](./build_bindings.py)先检查 Android 请求的版本，再从同一份库生成 Kotlin 和 Swift 代码。生成的代码、动态库和 AAR 仅写入构建目录。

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

脚本运行 Rust 测试、协议校验和 [Kotlin 绑定测试](../core/rustbridge/src/test/kotlin/com/github/gwx90/revenera/core/rustbridge/BindingsTest.kt)。[布局对照](../tools/home-layout/README.md)同时检查 Kotlin 参考实现、Rust 命令行工具和 Android 绑定。最后检查 AAR 中的 Kotlin 类和两种架构的核心库，以及 FOSS、FCM 共四个调试 APK 中的 Rust 和 JNA 动态库。

只构建桥接库或试用 Android 客户端时，可分别运行以下命令。

```sh
./gradlew :core:rustbridge:assembleRelease
./gradlew -PreveneraRustLayout=true :app:assembleFossDebug
```

[:core:rustbridge](../core/rustbridge/build.gradle.kts) 使用项目指定的 NDK 和最低 API 编译动态库，产物为 `core/rustbridge/build/outputs/aar/rustbridge-release.aar`。[首页模块](../feature/home/build.gradle.kts)仅在开启开关时引用该 AAR 和 Android 版 JNA，并选用 [Rust 适配器](../feature/home/src/rust/kotlin/com/github/gwx90/revenera/feature/home/ui/PlatformHomeLayout.kt)。去掉参数重建应用即可切回 Kotlin。默认的 `:app` 构建与 `:feature:home` 测试无需 Rust。直接构建桥接库或运行覆盖所有模块的聚合任务时需安装 Rust。

### Swift

安装 Swift 编译器后可独立运行以下命令。本次使用 Linux 上的 Swift 6.1.2。

```sh
ReVenera-Core/verify-swift.sh
```

[验证脚本](./verify-swift.sh)生成 `target/bindings/swift/` 下的 Swift 源码、C 头文件和模块映射，编译[测试程序](./tests/main.swift)并链接开发机动态库。两种语言读取相同的 [5 组样例](./tests/bindings.json)，检查空配置、隐藏与缺失项、未来版本、中文 ID 的错误回传和重复注册。iOS、macOS 客户端和设备验收见[后续计划](../TODO.md)。
