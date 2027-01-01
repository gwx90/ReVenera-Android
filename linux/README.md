# ReVenera for Linux

原生 GTK 4 与 Libadwaita 客户端，使用 [gtk4-rs](https://gtk-rs.org/) 直接调用 [ReVenera-Core](../ReVenera-Core) 计算首页布局。首次启动打开空书库，按 **Ctrl+O** 选择一本本机 PDF 即可阅读。程序会保存独立副本，导入后可以移走外部原件。测试漫画只在隔离测试环境中生成。

<p>
  <img alt="宽窗口的首页、续读卡和书架" src="../docs/images/linux-home.png" width="66%">
  <img alt="两列快捷入口与窄窗口书架" src="../docs/images/linux-narrow.png" width="24%">
</p>

[展开侧栏](../docs/images/linux-sidebar.png) · [首页模块设置](../docs/images/linux-settings.png) · [第二页实图](../docs/images/linux-reader.png) · [深色高对比度](../docs/images/linux-contrast.png)

## 本机使用

| 操作 | 入口 |
|---|---|
| 切换页面 | 侧栏或 Ctrl+1 至 Ctrl+5 进入首页、收藏、发现、分类和追更。F9 切换侧栏 |
| 找书 | Ctrl+F 按书名或来源筛选，回车打开当前批次第一本。书目有右键菜单，也可用 Shift+F10 |
| 阅读 | 详情里打开，左右方向键或 Page Up / Page Down 翻页，+ 放大，0 适应窗口。在详情或阅读时按 Ctrl+D 切换收藏 |
| 返回 | Esc 先关闭菜单或窄窗侧栏，再返回上一页。Alt+← 也可返回。Ctrl+Q 退出 |
| 编辑首页 | 从首页或侧栏进入设置，也可按 Ctrl+,。调整快捷入口和最近阅读的顺序与可见性，支持取消和恢复默认 |

首页最多列出八本书，更多书目从「查看全部」进入。书库每次显示 24 本，返回时保留批次和原书焦点。首页模块全部关闭后，书架、侧栏、搜索和导入仍可使用。发现、分类与搜索只用本地书目。追更、图片收藏、漫画源管理提供入口并说明当前限制。真实源、账号、下载、压缩包、多章节和跨设备同步按[后续计划](../TODO.md#客户端功能与验收)推进。

[导航](src/ui.rs)遵循 GNOME 的[侧栏](https://developer.gnome.org/hig/patterns/nav/sidebars.html)、[自适应布局](https://developer.gnome.org/hig/guidelines/adaptive.html)和[键盘操作](https://developer.gnome.org/hig/guidelines/keyboard.html)指引。窗口宽度不超过 760 sp 时，[OverlaySplitView](https://gnome.pages.gitlab.gnome.org/libadwaita/doc/main/class.OverlaySplitView.html) 收起侧栏，快捷入口改为两列。使用系统字体、颜色、焦点与对比度。文件选择使用 [GtkFileDialog](https://docs.gtk.org/gtk4/class.FileDialog.html)。

## 构建与打包

目标为 Debian 13 x86_64。需要 Rust 1.89 或更新的稳定版，以及 GTK 4.12+、Libadwaita 1.5+ 和 Poppler GLib。下列命令从仓库根目录运行。开发依赖可用发行版包管理器安装。

```sh
sudo apt install build-essential pkg-config libgtk-4-dev libadwaita-1-dev libpoppler-glib-dev \
    desktop-file-utils python3 python3-jsonschema fonts-noto-cjk
rustup component add rustfmt clippy
linux/verify.sh
linux/target/release/revenera
```

运行 `linux/package.sh` 在 `linux/out/` 生成 amd64 测试用 deb、x86_64 tar.gz 和 `SHA256SUMS.txt`。两个包使用相同的动态链接程序，依赖系统库。deb 提供桌面入口，压缩包可解压后直接运行 `bin/revenera`。无须在系统中安装应用即可检查包内程序。

```sh
linux/package.sh
(cd linux/out && sha256sum -c SHA256SUMS.txt)
dpkg-deb -x linux/out/revenera_*_amd64.deb linux/target/unpacked
linux/tests/wayland.sh linux/target/unpacked/usr/bin/revenera
```

## 验收

`linux/verify.sh` 检查格式、Clippy、Rust 单元测试、[Android 入口覆盖](../scripts/test_client_coverage.py)、桌面文件、Release 构建和 [C1 重放](examples/replay.rs)。重放沿用[校验输入的脚本](../apple/prepare_samples.py)，只把剔除了预期结果的输入交给 Rust，由独立验收程序比较 13 个场景。程序本身不附带重放工具、示例漫画或测试数据。

完整界面验证还需要以下依赖。用普通用户运行，撤销文件权限的检查需要用户权限实际生效。

```sh
sudo apt install sway grim wtype dbus-daemon at-spi2-core gir1.2-atspi-2.0 \
    python3-gi python3-cairo
linux/verify.sh --wayland
```

[测试脚本](tests/wayland.sh)启动独立的 D-Bus、Sway 无头合成器与临时用户目录。只操作这个 Wayland 会话。用虚拟键盘和 AT-SPI 驱动实际窗口，截图和应用日志保存在 `linux/target/Review/`。重跑会更新同名截图。

本次使用 Debian 13 x86_64、GTK 4.18.6、Libadwaita 1.7.6、Poppler 25.03.0 和 Sway 1.10.1。以下项目可按[实际操作顺序](tests/wayland.py)复查。

| 范围 | 通过条件 |
|---|---|
| 文件 | 在 GTK 选择器中取消、选择损坏或无权限的文件，再重新选择。失败不留副本，重名不覆盖。撤销书库副本权限时保留进度，恢复权限后重试 |
| 离线阅读 | [测试 PDF](tests/fixtures.py) 的第一页有列车，第二页有灯塔。删除外部原件后重启，从首页、收藏、历史与书目菜单回到第二页。核对画面中月亮的像素和缩放变化 |
| 窗口与焦点 | 从 1140×810 缩至 320×630，再用 400×760 逻辑尺寸和 2 倍输出。F9 打开侧栏后用方向键和回车切换到收藏，重新展开时高亮当前页。另检查 Adwaita 深色高对比度预览 |
| 搜索与书架 | 返回后保留筛选和焦点。在 26 本的书库切换到第二批，打开书目，Alt+← 返回同一批和同一本书 |
| 布局 | 验证取消、调序、全部隐藏、重启与恢复默认。关闭全部模块后，重新启动，逐项用键盘进入侧栏其余九个页面，再从书架进入本地漫画 |

**冷启动回归**　曾在有六本 PDF 和续读卡的书库启动时遇到间歇崩溃，调用栈显示 Poppler 在多个工作线程同时处理颜色配置。[PDF 后台任务](src/pdf.rs)现按顺序完成文档打开、绘制与释放。执行以下命令可用单独的临时书库连续启动和正常退出 50 次。每次均检查续读卡和书架。

```sh
REVENERA_COLD_STARTS=50 linux/tests/wayland.sh linux/target/release/revenera
```

另在相同的隔离环境用虚拟鼠标右键点书目，再左键选择「加入收藏」，检查星标与原书焦点。自动化用 Shift+F10 打开同一菜单。AT-SPI 检查覆盖名称、焦点和操作，Orca 实际朗读、物理显示器跨屏缩放与发行版安装升级仍需单独复查。

## 数据与发布边界

数据目录为 `$XDG_DATA_HOME/io.github.gwx90.ReVenera/`，默认在 `~/.local/share/` 下。PDF 在 `Books/`，书目按副本文件名识别。收藏、历史、页码、窗口大小、当前分区和首页布局写入 `Library.json`。请在应用退出后一起备份这两项。重名文件需要先改名。损坏、版本过新或页码越界的记录会保留原文件并停用记录写入。

本轮只生成 Debian 测试包。Flatpak 暂缓，待验证沙盒内文件门户授权与撤销、断网启动、更新时保留书库和分发签名。C6 继续记录正式安装与联网阅读。
