<p align="center">
  <img src="./docs/images/logo.png" width="96" height="96" alt="ReVenera 白龙娘图标">
</p>
<h1 align="center">ReVenera</h1>

<p align="center">面向 Android 13–17 的原生漫画阅读器，采用 Kotlin、Jetpack Compose 与 Material 3 Expressive，承接 <a href="https://github.com/gwx90/ReVenera">ReVenera</a> 并在 Android 端独立演进。</p>

<p align="center">
  <a href="https://github.com/gwx90/ReVenera-Android/releases/tag/v0.1.0"><img src="https://img.shields.io/badge/Release-v0.1.0-6546B7" alt="Release v0.1.0"></a>
  <img src="https://img.shields.io/badge/Android-13%2B-24684F" alt="Android 13+">
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-565267" alt="GPL-3.0"></a>
</p>
<p align="center">
  <a href="https://github.com/gwx90/ReVenera-Android/releases/latest"><strong>下载最新版</strong></a> ·
  <a href="#选择版本">选择版本</a> ·
  <a href="#从旧版迁移">从旧版迁移</a> ·
  <a href="./tools/fcm_relay_go/README.md">自建追更</a>
</p>

<p align="center">
  <a href="./docs/images/home.png"><img src="./docs/images/home.png" width="30%" alt="首页的每日推荐、继续阅读与悬浮底栏"></a>&nbsp;
  <a href="./docs/images/details.png"><img src="./docs/images/details.png" width="30%" alt="深色模式下的作品简介、评分、标签和章节"></a>&nbsp;
  <a href="./docs/images/appearance.png"><img src="./docs/images/appearance.png" width="30%" alt="外观设置中的图标、主题色、悬浮底栏和触感反馈"></a>
</p>
<p align="center"><sub>点击查看大图。示例书目、封面和阅读记录均为演示制作，应用不附带这些内容。</sub></p>

## 选择版本

两版都支持离线阅读和本机定时检查更新。日常阅读可选 **FOSS**，需要接入自己的 Firebase 项目时选 **FCM**。

| 版本 | 包名 | 追更方式 |
| --- | --- | --- |
| **FOSS** | `com.github.gwx90.revenera.foss` | 不含 GMS 或 Firebase。可连接自建服务器，按需启用 UnifiedPush，支持 Sunup、ntfy 等分发器。 |
| **FCM** | `com.github.gwx90.revenera.fcm` | 使用自己的 Firebase 项目和私人 FCM 中继。未配对时不初始化 Firebase。 |

安装后，从首页「本地 → 导入」打开漫画归档，或进入「漫画源」从目录选择来源。请只安装可信脚本。

## 从旧版迁移

**先备份，再卸载。** 原生版使用独立的正式签名，无法覆盖安装同包名的 Flutter 版。

1. 在旧版导出 `.venera` 备份，确认文件已保存到应用目录之外。另行保存需要保留的本地漫画和下载文件。
2. 如果新旧包名相同，确认备份可用后再卸载旧版。安装 [v0.1.0](https://github.com/gwx90/ReVenera-Android/releases/tag/v0.1.0) 中所选版本的 APK。
3. 打开「设置 → 应用 → 导入备份」，选择 `.venera` 文件。也可在这里导入 PicaComic 的 `.picadata` 备份。导入后核对收藏、历史和设置。

迁移为单向导入，会覆盖新版中备份所含的对应数据，并载入源脚本。备份可能含有 Cookie 和登录信息，请妥善保管，只导入可信文件。

## 阅读与管理

- **界面**　可切换动态取色、深浅主题和悬浮底栏，按需开启硬件触感反馈。
- **阅读**　双画布支持连续滚动与分页阅读。在兼容设备上支持 Display P3 广色域，并适配 LTPO 可变刷新率。
- **本地漫画**　可导入 CBZ、ZIP、7z 和 CB7，导出为 CBZ、EPUB 或 PDF。使用 Android 原生 ImageDecoder 解码图片，支持 AVIF 和动图。
- **来源与检索**　通过 QuickJS-NG 运行漫画源脚本，结合全文索引与 OpenCC 繁简归一检索本地书目。
- **下载**　用 MediaStore 保存图片。Android 14 及以上使用用户发起的数据传输任务（UIDT）批量下载，Android 13 使用前台服务。
- **隐私与语言**　开启生物识别锁后隐藏最近任务中的应用截图。可为应用单独设置语言。

## 自建追更

本机定时检查默认关闭，无需部署服务器即可启用。希望由服务器代为检查时，可按 [Go 追更中继部署指南](./tools/fcm_relay_go/README.md) 配置并配对。中继只检查作品更新，不下载漫画图片。

使用 UnifiedPush 时，请先安装分发器。部分国产系统会冻结后台应用，如推送延迟，请允许分发器自启动和后台运行，并将其移出冻结列表。

## 从源码构建

使用 JDK 17 或更高版本启动 Gradle，项目指定 Gradle 守护进程使用 JDK 25。安装 Android SDK 37、NDK 28.2.13676358 和 CMake 3.22.1，配置 `ANDROID_HOME` 或在 `local.properties` 中设置 `sdk.dir`。

```sh
./gradlew :app:assembleFossRelease :app:assembleFcmRelease
```

产物位于 `app/build/outputs/apk/`，支持 `arm64-v8a` 和 `x86_64`。如只需「合写」和「经典 V」图标，在命令末尾加上 `-PreveneraDragonIcon=false`，即可排除白龙娘资源和解锁入口。

默认生成未签名的 Release APK。如需签名，请在本地同时设置 `REVENERA_KEYSTORE`、`REVENERA_STORE_PASSWORD`、`REVENERA_KEY_ALIAS` 和 `REVENERA_KEY_PASSWORD`。请将签名文件保存在仓库外，勿提交凭据。

## 协议与致谢

项目代码采用 [GNU GPL v3](./LICENSE)。感谢 [Venera](https://github.com/venera-app/venera)、[ReVenera](https://github.com/gwx90/ReVenera) 的贡献者、漫画源作者与 [EhTagTranslation](https://github.com/EhTagTranslation/Database) 翻译社区。悬浮底栏的交互设计参考了 [PixelPlayer](https://github.com/PixelPlayerHQ/PixelPlayer)。

白龙娘角色原设来自 [ZipZipPipe《龙娘三视图》](https://www.bilibili.com/opus/1238613841710940181)，图标经 AI 辅助改绘。默认安装包中的[白龙娘图标](./app/src/dragonIcons/res/drawable-xxxhdpi)及本页使用的相应图像仅供非商业使用，与代码许可分开。
