# ReVenera · Windows

[WinUI 3 主窗口](./App/ReaderWindow.cs)使用系统 [NavigationView](https://learn.microsoft.com/en-us/windows/apps/develop/ui/controls/navigationview) 和 Fluent 控件。搜索和导入放在内容区上方，折叠导航窗格后仍可用。支持 Mica 的系统使用原生窗口背景，其他系统沿用系统背景。卡片、正文和控件使用主题资源。间距以 4 个有效像素为基准，窄窗和宽窗分别留 16 和 24 个有效像素的页边距。

<p>
  <a href="../docs/images/windows-library.png"><img src="../docs/images/windows-library.png" width="49%" alt="展开导航窗格后的首页，显示四个快捷入口、续读和书架"></a>
  <a href="../docs/images/windows-pdf.png"><img src="../docs/images/windows-pdf.png" width="49%" alt="阅读第二页的灯塔，工具栏提供翻页、放大和适应窗口"></a>
</p>

## 本地功能

### 首页和模块

- 在「设置 → 首页模块」里启停、移动和添加模块。点「保存」应用调整，「取消」放弃草稿。「恢复默认」后保存可回到快捷入口和继续阅读。隐藏全部模块仍可进入本地书库、设置和首页编辑器。
- 每日推荐可以从书库、收藏或阅读历史选书。书库和收藏支持「仅未读」，未读指本机没有已保存页码。推荐列表按本机日期轮换，候选超过显示数量时可点「换一批」。
- 可添加多份阅读排行。每份单独选择来源、视图、显示数量并授权。首页最多容纳 128 个模块，包含内置模块。更换来源需要重新授权。撤销授权或移除一份排行后保存，其他排行保留原配置。按本机成功打开漫画的次数排序，翻页和缩放不计入次数。旧版没有记录的次数从零开始。
- 推荐和排行都可选网格、列表或横向轮播。轮播采用 WinUI 的 `FlipView` 和 `PipsPager`，可以横向滑动、按左右键或点击下方圆点选书。从详情返回保留当前书目。升级时沿用每份模块原先的网格或列表设置。
- 「设置 → 外观」可切换跟随系统、浅色和深色。追更、图片收藏和网络漫画源目前只提供入口和状态说明。网络账号、远程推荐和外部模块包见[后续计划](../TODO.md#客户端功能与验收)。

### 书库与历史

- Ctrl+O 通过系统文件面板打开 PDF、CBZ、ZIP、CB7 或 7Z。单选校验后直接阅读，多选逐本导入并汇总失败记录。取消、拒绝权限、压缩包损坏或同名冲突均不会覆盖已有书目。应用保存副本，后续可以断开外部存储设备。格式转换和导出尚未接入。
- 在「本地漫画」或空书库首页选择「导入图片文件夹」。系统文件夹面板一次选择一个目录，确认后把图片按子目录分章，在应用内创建一本以文件夹命名的 CBZ。原目录和图片保留。发现重名、损坏图片或链接时导入失败。
- Ctrl+F 搜索书名、原文件名或本地来源。书名优先使用手动编辑值，再取压缩包的 `metadata.json` 标题，没有标题时使用文件名。编辑书名不会重命名文件。右键菜单提供阅读、收藏、改名、清除阅读记录和移除书目。Alt+← 或 Esc 返回。
- 历史可单独清除、选择多条或全部清空。确认后清除进度、阅读次数和历史，保留收藏和漫画文件。选择「从书库移除」并确认还会删除应用内副本和收藏。两种操作都保留导入时选择的外部原件。

### 阅读器

- 使用章节下拉框跳到指定分组和章节，页码框按整本书从 1 开始计数。单页、双页和连续模式均可从左向右、从右向左或从上向下阅读。双页不会跨章拼接。可用放大、缩小、适应窗口和触控缩放。
- 阅读区获得焦点时，方向键按阅读方向翻页，Page Up / Page Down 切换上一页和下一页。在原始倍率下，滚轮用于分页或连续滚动。连续模式保留当前页和相邻页，放大后可平移。
- 归档按成员路径恢复阅读位置，优先定位原图。章节重排后自动更新页码，原页缺失时提示并回退到可用页码。加载失败时保留旧进度，修复书库副本或恢复权限后可重试。PDF 沿用原页码和 PDFium 渲染。

漫画副本保存在 `%LOCALAPPDATA%\ReVenera\Reader\Books`，旁边的 `Library.json` 保存书名、收藏、历史、零起始页码、归档页路径、阅读偏好、模块布局、授权与窗口位置。旧版 PDF 书库无需重新导入。损坏或版本过新的设置受写保护。当前只支持一个应用进程写入，升级前请关闭应用。请勿把个人书库作为测试附件提交。

## 构建

在目标架构的 Windows 上安装 Visual Studio 的 C++ 桌面生成工具和 Windows SDK、.NET 10 SDK、Rust MSVC 1.89 或更高版本、Python 3 及 PowerShell 7.4 或更高版本。使用 x64 或 ARM64 原生工具链。构建会给目标架构的 Rust DLL [静态链接 C 运行库](https://doc.rust-lang.org/reference/linkage.html#static-and-dynamic-c-runtimes)，并检查是否仍依赖 VCRUNTIME140。从仓库根目录执行以下命令。

```powershell
python -m pip install -r protocol/home/v1/requirements.txt
./windows/build.ps1 -Platform x64 -Review
```

ARM64 主机改用 `-Platform ARM64`。脚本下载目标架构的 [PDFium 8244 无 V8 版](https://github.com/bblanchon/pdfium-binaries/releases/tag/chromium%2F8244)，核对压缩包的 SHA-256，再把 DLL 和第三方许可一起放进应用目录。脚本检查 Rust DLL、C# 和 13 个 C1 场景，在 `windows/out/Release` 输出[自包含应用](https://learn.microsoft.com/en-us/windows/apps/package-and-deploy/self-contained-deploy/deploy-self-contained-apps)。解压完整 ZIP，保留同目录下的运行库。使用 Inno Setup 6.7 构建当前用户安装包时，另执行 `./windows/installer.ps1 -Platform x64`，ARM64 主机同样换用 `-Platform ARM64`。测试构建未签名。

## 接口约定

[LibraryImport](https://learn.microsoft.com/en-us/dotnet/standard/native-interop/pinvoke-source-generation) 调用 [rv_layout_v1](./native/src/lib.rs)。C# 持有并固定两块不重叠的内存。首次用空输出查询长度，第二次传入足够空间。Rust 借用数据至本次调用返回，输出不足时返回所需字节数并保持原缓冲区不变。入参只包含模块位置，UTF-8 JSON 上限 64 KiB。负值区分格式、ID、重复、内部错误和未来版本。同步计算前、两次调用间及返回后检查取消，无跨语言异步回调。

[归档适配器](./Core/Archive.cs)通过 [rv_comic_v1](./native/src/comic.rs) 调用共享的漫画索引和页面接口。请求返回索引 JSON、单页的编码图片或文件夹打包成功标记。C# 复制后在 `finally` 中调用 `rv_free_comic_v1` 归还同一指针和长度。导入时校验归档内的图片，打开和重试时重新解析目录。WinUI 用系统解码器读取图像，缩略图和正文独立缩放。

[检查程序](./Checks/Program.cs)验证 ABI、错误、并发、取消、布局持久化、重名、权限拒绝和窗口位置校正。另用[两卷漫画](../protocol/reading/chapters.cbz)核对图片文件夹导入、章节跳转、插入新章后按图片路径续读、原页缺失、清理历史和删除副本，以及每日过滤、两份排行的授权隔离和隐藏全部模块后重启。测试使用临时文件。共享场景经 [C1 输入准备](../apple/prepare_samples.py)去掉期望结果，由 [C# 重放](./Checks/Replay.cs)后交给独立验收器比较。正式应用不带样例书目。

## 验收

`-Review` 额外运行 [Debug 应用检查](./App/Review.cs)，使用两卷 CBZ 和两本临时生成的两页 PDF。它只捕获本应用的 XAML 内容。检查从空书库开始，依次核对损坏文件、中文书名、第二页画面、缩放与适应窗口、星标、上下文菜单、筛选、返回、窄窗、隐藏全部模块和重建书库。CBZ 检查会暂移并还原临时书库内的副本，验证失败重试、切换章节、方向和阅读模式，核对从首页重开后卷二的绿色页面，以及连续滚动到下一页的蓝色画面。模块检查会给两份排行设置不同的数据源和视图，撤销其中一份授权并检查另一份仍可显示，再验证两个轮播互不影响和从详情返回后的选中项。测试漫画仅随检查程序和 Debug 构建分发。日志和截图保存在 `windows/out/Review`。

[原生双架构运行记录](https://github.com/gwx90/ReVenera-Android/actions/runs/53026592028)覆盖 Windows x64（26100）和 ARM64（26200）。应用把 Esc 发给本窗口中已获得键盘焦点的控件，检查筛选条件和书目焦点。上下文菜单通过辅助功能接口调用。安装检查把同一组可执行文件打成 0.0.9、0.1.0 两个测试版本，确认升级后 PDF 和书库元数据的校验值相同。安装后的 Release 从应用目录加载 CoreCLR、WinUI、PDFium 和 Rust，检查窗口正常退出和卸载后书库数据保留。仍须单独验收旧版数据迁移及无开发环境的系统。

回归时遇到过首次显示导航窗格就退出的问题。针对 [Windows App SDK 对未打包发布的资源遗漏记录](https://github.com/microsoft/WindowsAppSDK/issues/6720)，项目将应用资源索引和 App.xbf 一起放入发布目录并检查两者存在。另一次检查里，页码正确而画面只显示一个角。现在先按可用区域适应整页，测试核对第二页独有的月亮图案和窄窗搜索框的位置。

在没有硬件加速的 x64 环境，阅读器退出时曾出现间歇性崩溃。[诊断记录](https://github.com/gwx90/ReVenera-Android/actions/runs/53025765024/job/164189759540)显示 Windows.Data.Pdf 在进程卸载时清理 Direct3D 设备，软件光栅化程序 WARP 调度任务时报出 0xC000000D。[当前绘制逻辑](./App/PdfSource.cs)用 PDFium 在后台串行生成位图，显式释放页面、文档和绘图资源。界面与安装回归都检查退出码。

[窄窗深色设置](../docs/images/windows-settings.png)和[高对比度书库](../docs/images/windows-contrast.png)分别用应用的深色资源和 Windows 系统对比度主题检查。测试只在一次性的 GitHub 托管 Windows 环境中切换系统对比度，单独启动阅读器，结束后复原系统设置。

手动复查时，在两台缩放比例不同的显示器间移动窗口，打开高对比度主题，使用 Tab、Shift+Tab、Enter 和 Esc 完成导入、取消、检索和阅读。检查焦点框、长书名、页面缩放和返回位置。断开副屏后重开，确认窗口可见。另在没有 SDK 和开发工具的干净 Windows 系统上复测安装、升级、启动和卸载。
