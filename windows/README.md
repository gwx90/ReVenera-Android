# ReVenera · Windows

[WinUI 3 主窗口](./App/ReaderWindow.cs)使用系统 [NavigationView](https://learn.microsoft.com/en-us/windows/apps/develop/ui/controls/navigationview) 和 Fluent 控件。搜索和导入放在内容区上方，折叠导航窗格后仍可用。支持 Mica 的系统使用原生窗口背景，其他系统沿用系统背景。卡片、正文和控件使用主题资源。间距以 4 个有效像素为基准，窄窗和宽窗分别留 16 和 24 个有效像素的页边距。

## 使用范围

- Ctrl+O 打开本机 PDF，选择文件后会校验副本。取消、拒绝权限和损坏文件不入库。同名文件不会替换原书。阅读时可翻页、缩放和返回。
- Ctrl+F 搜索本机书名或来源。右键菜单可以阅读或收藏。Alt+← 或 Esc 返回。发现显示现有书目，分类按来源浏览。
- 设置可调整快捷入口和最近阅读的顺序、可见性并恢复默认。隐藏全部模块后保留窗格、书库和设置。追更、图片收藏、网络漫画源仅提供入口和状态说明。[完整功能计划](../TODO.md#客户端功能与验收)另列多章、离线下载和真实漫画源。
- PDF 副本放在 `%LOCALAPPDATA%\ReVenera\Reader\Books`，收藏、历史、零起始 PDF 页码、布局与窗口位置放在旁边的 `Library.json`。损坏或版本过新的设置受写保护。当前只支持一个应用进程写入，升级前请关闭应用。请勿把个人书库作为测试附件提交。

## 构建

在目标架构的 Windows 上安装 Visual Studio 的 C++ 桌面生成工具和 Windows SDK、.NET 10 SDK、Rust MSVC 1.89 或更高版本、Python 3 及 PowerShell 7.4 或更高版本。使用 x64 或 ARM64 原生工具链。构建会给目标架构的 Rust DLL [静态链接 C 运行库](https://doc.rust-lang.org/reference/linkage.html#static-and-dynamic-c-runtimes)，并检查是否仍依赖 VCRUNTIME140。从仓库根目录执行以下命令。

```powershell
python -m pip install -r protocol/home/v1/requirements.txt
./windows/build.ps1 -Platform x64 -Review
```

ARM64 主机改用 `-Platform ARM64`。脚本检查 Rust DLL、C# 和 13 个 C1 场景，在 `windows/out/Release` 输出[自包含应用](https://learn.microsoft.com/en-us/windows/apps/package-and-deploy/self-contained-deploy/deploy-self-contained-apps)。解压完整 ZIP，保留同目录下的运行库。使用 Inno Setup 6.7 构建当前用户安装包时，另执行 `./windows/installer.ps1 -Platform x64`。测试构建未签名。

## 接口和验收

[LibraryImport](https://learn.microsoft.com/en-us/dotnet/standard/native-interop/pinvoke-source-generation) 调用 [rv_layout_v1](./native/src/lib.rs)。C# 持有并固定两块不重叠的内存。首次用空输出查询长度，第二次传入足够空间。Rust 借用数据至本次调用返回，输出不足时返回所需字节数并保持原缓冲区不变。入参只包含模块位置，UTF-8 JSON 上限 64 KiB。负值区分格式、ID、重复、内部错误和未来版本。同步计算前、两次调用间及返回后检查取消，无跨语言异步回调。

[检查程序](./Checks/Program.cs)验证 ABI、错误、并发、取消、布局持久化、重名、权限拒绝和窗口位置校正。测试使用临时文件。共享场景经 [C1 输入准备](../apple/prepare_samples.py)去掉期望结果，由 [C# 重放](./Checks/Replay.cs)后交给独立验收器比较。正式应用不带样例书目。

## 验收

`-Review` 额外运行 [Debug 应用检查](./App/Review.cs)，临时生成两本两页 PDF。它只捕获本应用的 XAML 内容。检查从空书库开始，依次核对导入、第二页、星标、右键菜单命令、筛选、返回、窄窗、隐藏全部模块和重建书库。日志和截图保存在 `windows/out/Review`。

手动复查时，在两台缩放比例不同的显示器间移动窗口，打开高对比度主题，使用 Tab、Shift+Tab、Enter 和 Esc 完成导入、取消、检索和阅读。检查焦点框、长书名、页面缩放和返回位置。断开副屏后重开，确认窗口可见。另在没有 SDK 和开发工具的干净 Windows 系统上复测安装、升级、启动和卸载。
