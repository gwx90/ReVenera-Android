# ReVenera for Linux

原生 GTK 4 与 Libadwaita 客户端，使用 [gtk4-rs](https://gtk-rs.org/) 直接调用 [ReVenera-Core](../ReVenera-Core) 计算首页布局、解析漫画压缩包并运行漫画源。首次启动打开空书库，按 **Ctrl+O** 选择一个或多个本地 PDF、ZIP、CBZ、7Z 或 CB7 文件，或按 **Ctrl+Shift+O** 选择单本漫画的图片文件夹。程序会保存独立副本，导入后可以移走外部原件。测试漫画只在隔离测试环境中生成。

<p>
  <img alt="宽窗口的首页、续读卡和书架" src="../docs/images/linux-home.png" width="66%">
  <img alt="两列快捷入口与窄窗口书架" src="../docs/images/linux-narrow.png" width="24%">
</p>

[首次打开](../docs/images/linux-empty.png) · [封面书架](../docs/images/linux-library.png) · [展开侧栏](../docs/images/linux-sidebar.png) · [偏好设置](../docs/images/linux-settings.png) · [深色高对比度](../docs/images/linux-contrast.png)

<p>
  <img alt="阅读器显示标题栏和翻页控件" src="../docs/images/linux-reader.png" width="48%">
  <img alt="工具栏收起后显示完整的漫画页面" src="../docs/images/linux-immersive.png" width="48%">
</p>

## 本机使用

| 操作 | 入口 |
|---|---|
| 切换页面 | 侧栏或 Ctrl+1 至 Ctrl+5 进入首页、收藏、发现、分类和追更。F9 切换侧栏 |
| 找书 | Ctrl+F 进入搜索。本地按书名或来源筛选，回车打开当前批次第一本。选在线漫画源后，回车提交关键词。本地书目菜单也可用 Shift+F10 打开 |
| 阅读 | 单击页码或按 G，选择分组章节、章内页码和阅读方式。按 `[` 或 `]` 切换章节，Page Up / Page Down 前后翻页。+ 放大，0 适应窗口。Ctrl+D 切换本地漫画收藏，Ctrl+Shift+D 收藏当前页 |
| 书库 | Ctrl+2 进入收藏，Ctrl+5 进入追更，Ctrl+J 管理下载。首页或侧栏可进入图片收藏 |
| 阅读方向 | 单页和连续滚动可选从左到右、从右到左或从上到下，双页可选从左到右或从右到左。方向键沿当前轴翻页或滚动，阅读方式也能从设置更改 |
| 书目与历史 | 在详情或书目菜单编辑书名、清除单本阅读记录，或从「阅读历史 → 选择记录」勾选多本一起清除，也可清空全部进度。以上操作都保留收藏和文件。「删除书库副本」会同时清理该书的收藏和阅读记录，外部原件保留 |
| 沉浸阅读 | F11 切换全屏。静置 2.5 秒后收起工具栏。移动鼠标或按 Tab 唤回，轻点页面或在画布上按空格可切换。工具栏获得键盘焦点时保持可见 |
| 返回 | Esc 优先退出全屏、关闭菜单或窄窗侧栏，再返回上一页。Alt+← 也可返回。Ctrl+Q 退出 |
| 设置 | 从首页或侧栏进入设置，也可按 Ctrl+,。调整模块的顺序、来源、视图和可见性，或关闭「自动隐藏工具栏」。选择「保存」后生效，支持取消和恢复默认 |

首页书架最多列出八本书，更多书目从「查看全部」进入。书库每次显示 24 本，返回时保留批次和原书焦点。首页模块全部关闭后，书架、侧栏、搜索和导入仍可使用。「发现」「分类」和搜索可以进入在线漫画的详情页并选章阅读。收藏夹、图片、追更和离线章节可从侧栏的「书库」分组与收藏页访问。跨设备备份与同步见[后续计划](../TODO.md#客户端功能与验收)。

### 本地模块

首页默认保留快捷入口和最近阅读。进入「设置 → 首页模块」可以添加一份每日推荐和多份本地阅读榜。含快捷入口和最近阅读在内，最多保留 128 个实例。展开对应的配置，选择本地书库、收藏或阅读历史，再选择列表、网格或轮播。每个实例分别授权并保存。更换来源会取消原授权，关闭授权或移除实例不影响其他榜单。恢复默认后再保存会移除新增实例和授权。

每日推荐按本地日期轮换，支持只看未读和手动刷新。本地阅读榜按在这台设备上打开书目的次数降序排列。翻页、缩放和换章不重复计数，清除阅读记录会同时清除次数。每个模块最多展示四本，点击书目打开详情。首页续读卡会直接打开上次阅读的页面。

### 漫画压缩包与进度

点击「导入漫画」后可多选文件。只选一本时，导入成功会自动打开。批量导入时可继续浏览，结束后会显示成功数量，并列出失败文件和原因。重名或损坏的文件不会阻止其他文件入库。批量导入不写入阅读历史，切换页面后可通过通知里的「查看详情」查看失败项。

点击标题栏的「导入图片文件夹」，选择单本漫画的目录。应用将其中的图片打包为 `文件夹名.cbz`，保留原来的子目录和文件。子目录可区分卷和章节。导入失败不留下半成品。

[压缩包索引](../ReVenera-Core/src/comics.rs)按目录和文件名自然排序。比如 `卷二/第10话/2.png` 位于同一话的 `10.png` 前。支持的压缩包中可以包含多组章节和独立封面。导入时检查临时副本，成功后才写入书库，重名不会覆盖。压缩包内的图片按需读取。目前支持 JPEG、PNG、GIF、WebP 和 BMP，含 AVIF 或 HEIC 漫画页的压缩包会报告导入失败。

[阅读器](src/ui/reader.rs)按图片在压缩包中的路径恢复进度。插入其他章节后仍可回到原图。原图缺失时提示并暂时显示相邻页，翻页前保留原记录。副本暂时不可读时，恢复权限后可在原页重试。PDF 沿用原有页码。

[导航](src/ui.rs)遵循 GNOME 的[侧栏](https://developer.gnome.org/hig/patterns/nav/sidebars.html)、[自适应布局](https://developer.gnome.org/hig/guidelines/adaptive.html)和[键盘操作](https://developer.gnome.org/hig/guidelines/keyboard.html)指引。窗口宽度不超过 760 sp 时，[OverlaySplitView](https://gnome.pages.gitlab.gnome.org/libadwaita/doc/main/class.OverlaySplitView.html) 收起侧栏，快捷入口改为两列。使用系统字体、颜色、焦点与对比度。文件选择使用 [GtkFileDialog](https://docs.gtk.org/gtk4/class.FileDialog.html)。

## 界面设计

首页与书库参考 [Komikku](https://apps.gnome.org/Komikku/) 的漫画浏览方式和 GNOME HIG 的[网格视图](https://developer.gnome.org/hig/patterns/containers/grid-views.html)。[封面组件](src/ui/cover.rs)按照分配到的宽度预留 3∶4 位置，封面载入时淡入，书名和进度保持原位。320 像素宽仍能显示两列，长标题省略显示，辅助技术可读出完整书名。品牌使用项目图标和[原创书库插画](assets/first-book.svg)。

[阅读器](src/ui/reader.rs)参考 [Papers](https://apps.gnome.org/Papers/) 的文档视图，单独展示画布，使用原生 [ToolbarView](https://gnome.pages.gitlab.gnome.org/libadwaita/doc/main/class.ToolbarView.html) 控制上下栏。[设置](src/ui/settings.rs)使用 [PreferencesPage](https://gnome.pages.gitlab.gnome.org/libadwaita/doc/main/class.PreferencesPage.html)、开关行与可展开的快捷键列表。工具栏、封面和阅读视图的过渡使用 Adwaita 与 GTK 动画机制。

## 漫画源与账号

1. 在侧栏选择「管理漫画源」，也可以按 Ctrl+3，从「发现」进入管理页。内置源可选公开的 xkcd 和自建的 Komga 服务器。两个内置目录支持离线浏览，选择其中的脚本后才会下载。也能输入其他 HTTPS 目录或脚本地址，或从本机导入 UTF-8 编码的 JS 文件，最大 4 MiB。
2. 确认安装前核对标识、版本与允许访问的 HTTPS 站点。脚本可以读取交给此源的登录信息。只安装可信脚本，按需删减允许访问的站点。同标识的脚本可以从网址或文件更新，更新后要重新登录和授权。
3. 在漫画源详情里测试连接、切换当前源、启用或停用、退出账号及移除来源。登录方式由来源提供，包括账号密码、Cookie 和网页。网页在独立的 [WebKitGTK](https://webkitgtk.org/) 临时会话中打开，点击「完成登录」时仅交给此源当前同源网址可用的 Cookie 和本站本地存储。
4. 「发现」里的排行榜需要逐源授权，在对应来源的详情页可撤销。登录后自动重试原来的榜单。没有发现栏目和榜单但支持搜索的来源可以按需预览一本漫画。

已安装脚本后，在「管理漫画源」点「检查更新」，应用会检查已启用且提供更新地址的脚本。检查失败会显示数量。选择具体更新后，每个脚本都要单独确认版本和允许访问的站点。在脚本详情点「编辑脚本」可直接修改代码，保存时会再次核对标识和站点。取消编辑不会改动原脚本。

进入已启用脚本的「源设置」可以修改开关、下拉选项和文本。文本默认遮盖，编辑后按回车应用。脚本提供的操作按钮仅在手动激活时执行。更新脚本会清除该源保存的设置、登录信息和授权。Komga 在「发现」中提供「最近入库」和「最近更新」。

登录信息和源设置由共享库加密保存，32 字节随机密钥通过 `secret-tool` 存入桌面环境的 Secret Service。密钥环不可用时仅在内存中维持登录和设置，界面会在登录前说明。GNOME 和 KDE 均可使用提供此服务的密钥环。需要网页登录时安装 Python 的 GObject、Adwaita 和 WebKitGTK 6 绑定。

```sh
sudo apt install libsecret-tools python3-gi gir1.2-adw-1 gir1.2-webkit-6.0
```

默认的 Debian 测试包和 tar.gz 可以导入外部脚本。仅提供内置源的渠道可在 `linux/` 下使用 `cargo build --locked --release --features restricted-sources`。该版本隐藏外部源及目录、文件和网址入口，共享库也会拒绝外部脚本和目录请求。用 `cargo test --locked --features restricted-sources` 验证限制和内置源安装。此开关不代表已通过任何商店审核。

## F5 找书与详情

- **发现与分类**　按 Ctrl+3 选择漫画源、发现栏目或榜单周期，按 Ctrl+4 浏览该源的分类和筛选项。可单独刷新栏目或加载下一页。返回列表时保留筛选、已加载的页和原书焦点。
- **搜索**　按 Ctrl+F 可选本地漫画、一个已启用的漫画源或多个源。展开「选择漫画源」可指定范围，点「设为默认」后重启仍生效。切换搜索范围不会更改「发现」的当前源。点击标签会用提供标签的漫画源搜索。支持建议的源会在输入短暂停顿后收到关键词，按回车提交完整搜索。
- **结果与重试**　每个源分别显示结果、筛选、加载更多和重试。语言条件只对支持它的 nhentai 和 ehentai 显示。xkcd 可以直接输入期号，例如 614。按 Esc 离开搜索后，迟到的结果不会覆盖当前页面。需要登录时，可在对应源下完成登录并重试。
- **阅读与续读**　选择支持详情的封面，查看作者、简介、标签和分卷章节。源提供的评分、预览、评论和相关推荐也会显示。可以调换章节顺序，长目录每 48 章分段。点「继续阅读」回到原页，直接选章从该章第一页开始。使用与本地漫画相同的阅读方式和快捷键，分页阅读时可在章末翻到下一章。页面加载失败后可以重试。
- **本机记录**　默认范围、最近 24 条在线搜索和阅读进度保存在 `Library.json`。清空在线搜索框后可清除搜索历史。进度按漫画源与作品标识分开保存，恢复时匹配分卷、章节标识和页码。在线进度键只存摘要。普通图片引用只在本次运行有效，已收藏和下载的图片通过共享库的离线引用读取。在线阅读进度目前从该书详情页恢复，本地阅读历史单独管理。

## F6 收藏与追更

- **本地收藏**　按 Ctrl+2。来自不同漫画源的同名或同 ID 漫画可与本地文件一起收藏。可以按书名、作者或标签搜索，按书名或来源排序。默认点封面打开详情，点播放按钮直接阅读。「设置 → 收藏与追更」可交换这两个操作，也能设置默认收藏夹、新增位置、阅读后移至开头或末尾，或保持原位。查看调序效果时请选择「收藏夹顺序」。
- **收藏夹**　点书目下方的更多按钮管理收藏、调整书目位置或移入其他文件夹。选择具体收藏夹后，右上角菜单可批量移动或复制、重命名、删除，或导出 Android 兼容的 JSON 书单。删除收藏夹会把书目移到默认收藏。导入接受最大 16 MiB 的 UTF-8 JSON，同名另建，忽略外部封面路径。书单不含漫画文件、登录信息和阅读进度，缺少本地副本的条目会保留书名。
- **网络收藏**　从详情加入或移出，按 Ctrl+2 切换到「网络收藏」查看。添加、删除文件夹等操作按漫画源能力提供。「同步到本地收藏」会把该来源、该文件夹中缺少的作品添加到本机，可限制数量。首次选择新名称，再次同步沿用同一名称。遇到同名且来源不同的收藏夹，请另选名称。同步保留本地已有条目，服务器上的书单也会保留。
- **图片收藏**　按 Ctrl+Shift+D 或点阅读器的书签。在线页会另存图片，本地文件记录页码及归档内路径。从「图片收藏」检索、预览，或用图片菜单另存、复制到剪贴板和移除。点图片返回对应分卷、章节和页码。原来源不可用时，已保存的图片仍可查看，有对应离线章节时还能继续阅读。
- **追更**　按 Ctrl+5，按收藏夹筛选、逐本开关追更、手动检查、查看未读数或标记已读。实际打开章节后清除该作品的更新标记。外部导入的书单默认关闭追更。「自动检查追更」和「新章节桌面通知」可分别开启，默认均关闭。打开自动检查后，应用启动时及运行期间每小时检查一次。通知会显示书名。拒绝通知仍可手动检查。
- **通知跳转**　点击通知打开对应作品，返回时恢复原页面。从 Debian 安装包经 D-Bus 冷启动时返回追更页。便携包没有固定安装路径，仅支持应用运行中的跳转。桌面环境是否允许投递和保留通知由系统决定。

## F7 下载与离线阅读

在漫画详情点下载图标，勾选需要的章节或全选。按 Ctrl+J 进入「下载」，查看每章进度、下载大小与临时缓存。可优先处理、暂停、继续、重试或取消。书库可在下载期间继续浏览。任务由运行中的应用逐页处理，退出后停止，重新打开后接续未完成的队列。暂停的任务需自行继续。

一章的全部页面就绪后才列入「离线阅读」。点该章可在断网、退出账号或移除来源后阅读，页码按作品和分卷章节恢复。文件缺失或磁盘空间不足时，检查可用空间和目录权限后重试。清理缓存保留收藏、进度、下载和书库副本。删除下载另行确认，保留已收藏的图片。

## 构建与打包

目标为 Debian 13 x86_64。需要 Rust 1.89 或更新的稳定版，以及 GTK 4.12+、Libadwaita 1.5+ 和 Poppler GLib。下列命令从仓库根目录运行。开发依赖可用发行版包管理器安装。

```sh
sudo apt install build-essential pkg-config libgtk-4-dev libadwaita-1-dev libpoppler-glib-dev \
    desktop-file-utils python3 python3-jsonschema fonts-noto-cjk librsvg2-common
rustup component add rustfmt clippy
linux/verify.sh
linux/target/release/revenera
```

运行 `linux/package.sh` 在 `linux/out/` 生成 amd64 测试用 deb、x86_64 tar.gz 和 `SHA256SUMS.txt`。两个包使用相同的动态链接程序，依赖系统库。deb 提供桌面入口，压缩包可解压后直接运行 `bin/revenera`。无须在系统中安装应用即可检查包内程序。

```sh
linux/package.sh
(cd linux/out && sha256sum -c SHA256SUMS.txt)
dpkg-deb -x linux/out/revenera_0.1.0~preview2_amd64.deb linux/target/unpacked
linux/tests/wayland.sh "$PWD/linux/target/unpacked/usr/bin/revenera"
```

## 验收

`linux/verify.sh` 检查格式、Clippy、Rust 单元测试、[Android 入口覆盖](../scripts/test_client_coverage.py)、桌面文件、Release 构建和 [C1 重放](examples/replay.rs)。重放沿用[校验输入的脚本](../apple/prepare_samples.py)，只把剔除了预期结果的输入交给 Rust，由独立验收程序比较 13 个场景。程序本身不附带重放工具、示例漫画或测试数据。

完整界面验证还需要以下依赖。用普通用户运行，撤销文件权限的检查需要用户权限实际生效。

```sh
sudo apt install sway grim wtype dbus-daemon dbus-bin libglib2.0-bin at-spi2-core gir1.2-atspi-2.0 \
    python3-gi python3-cairo
linux/verify.sh --wayland
```

[测试脚本](tests/wayland.sh)启动独立的 D-Bus、Sway 无头合成器与临时用户目录。只操作这个 Wayland 会话。用虚拟键盘和 AT-SPI 驱动实际窗口，截图和应用日志保存在 `linux/target/Review/`。重跑会更新同名截图。可用 `REVENERA_SOURCES_ONLY=1 linux/tests/wayland.sh linux/target/release/revenera` 单独运行漫画源用例，使用[离线协议样例](../protocol/source/v1)和测试账号。检查双目录、取消和确认安装、连接、授权、登录失败与原榜单重试、同 ID 分源、更新、停用、移除、重启、手动预览、脚本编辑和源设置。

只检查找书、详情与在线阅读时可执行以下命令。使用[云帆](../protocol/source/v1/browse.js)和[另一个书架](../protocol/source/v1/second.js)的离线协议样例，封面和章节图为便于复核像素的色块。测试不会使用个人书库或账号。

```sh
REVENERA_BROWSE_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/release/revenera"
```

联网环境还可以单独测试随包 xkcd。以下检查在独立目录中安装该源，搜索期号 `614`，核对标题、作者、阅读器内实际绘制的图像和工具栏自动隐藏，再返回并确认原封面获得焦点。下载该期后清理缓存、移除来源、退出并重新打开应用，比较离线和在线阅读时的完整窗口像素。此测试已在 Debian 测试包解出的 Release 程序上通过，默认离线检查不访问该站点。

```sh
REVENERA_PUBLIC_XKCD=1 linux/tests/wayland.sh "$PWD/linux/target/release/revenera"
```

可单独复查收藏、离线下载、书单交换和通知跳转。通知复查在私有会话总线上调用应用实际注册的动作，验证运行中和冷启动的目标与返回路径。它不要求桌面通知权限。系统通知中心的展示和点击仍需在实际桌面复测。

```sh
REVENERA_COLLECTION_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/release/revenera"
REVENERA_EXCHANGE_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/release/revenera"
REVENERA_NOTIFICATIONS_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/release/revenera"
```

另在隔离的 Wayland 会话中用 GNOME Keyring、WebKitGTK 6 和仅供本次测试的 HTTPS 环回站点检查过网页登录和 Cookie 登录。网页确认只返回当前路径可用的 Cookie，重启应用后能通过系统密钥环恢复登录。上述联网流程使用模拟账号，公开目录中各站点的实际兼容性仍待逐一验证。

本次使用 Debian 13 x86_64、GTK 4.18.6、Libadwaita 1.7.6、Poppler 25.03.0 和 Sway 1.10.1。以下项目可按[实际操作顺序](tests/wayland.py)复查。

| 范围 | 通过条件 |
|---|---|
| 文件 | 在 GTK 选择器中取消、选择损坏或无权限的文件，再重新选择。失败不留副本，重名不覆盖。撤销书库副本权限时保留进度，恢复权限后重试 |
| 批量导入 | 选择有效 PDF 和 CBZ、重名文件和损坏的 ZIP。核对成功数量、失败项、保留的原件和已有书库副本，以及导入前后的阅读记录、次数与收藏。再同时导入有效 7Z、CB7 和 ZIP，核对全部成功的通知。支持文件租约的系统还会暂停一次导入，切换至分类后验证完成通知与详情 |
| 书目管理 | 用选择器将包含子目录的图片文件夹导入为一本书。导入带标题的 CBZ，编辑书名后保留副本标识和原进度。从三本中勾选两本清除，核对未选中书目的进度和次数。分别取消和确认清除记录与删除副本，核对外部原件 |
| 章节与图像 | 用[两卷测试漫画](../protocol/reading/chapters.cbz)切换章节，缩窄窗口后放大。重启后分别从首页、收藏和历史核对第三页的绿色像素。插入前置章节后原图变成第 4 页。移除该图时保留记录，恢复后能再次续读。另检查右翻、双页顺序和纵向连续滚动 |
| 在线找书 | 发现用游标翻页，授权后独立翻动日榜。切换分类与排序，检查 420 像素窄窗布局。点击标签后核对单源范围，再查多源同 ID 作品，检查无详情来源、独立失败和重试、取消搜索、返回焦点、默认范围及清除历史 |
| 在线阅读 | 验证封面、评分、评论、预览、两卷章节倒序和无章节编号的推荐作品。键盘跨章后对比原图、放大和重启续读的第四页像素。单元测试另覆盖 8192 像素长图、右翻双页、连续模式、缺页与停用后失效 |
| 收藏与追更 | 从本地和在线详情加入收藏，验证阅读后移至开头、末尾与保持原位。管理网络收藏、移动书目、停用通知后手动检查并点开新章节。脚本仅更新中文日期标签时，核对首页未读数和标为已读 |
| 书单 | 通过 GTK 选择器导入和导出 Android 收藏夹，批量移动后重启。核对缺失的本地副本仍有书名，稍后导入文件能恢复收藏。检查直接阅读偏好和重复同步去重 |
| 离线章节与图片 | 下载指定分卷，清缓存、移除来源并重启。核对离线页像素与返回原页，再删除下载，预览、另存、复制和移除已存图片。单元测试覆盖未完成的章节、重启与缺页 |
| 推荐与榜单 | 新建两份榜单，将收藏设为网格，将历史设为列表，添加每日推荐并刷新。只撤销其中一份榜单的授权，另一份仍可用。恢复默认后实例和授权一起清除 |
| 离线阅读 | [测试 PDF](tests/fixtures.py) 的第一页有列车，第二页有灯塔。删除外部原件后重启，从首页、收藏、历史与书目菜单回到第二页。核对画面中月亮的像素和缩放变化 |
| 窗口与焦点 | 从 1140×810 缩至 320×630，再用 400×760 逻辑尺寸和 2 倍输出。F9 打开侧栏后用方向键和回车切换到收藏，重新展开时高亮当前页。另检查 Adwaita 深色高对比度预览 |
| 搜索与书架 | 返回后保留筛选和焦点。在 26 本的书库切换到第二批，打开书目，Alt+← 返回同一批和同一本书 |
| 布局 | 验证取消、调序、全部隐藏、重启与恢复默认。关闭全部模块后，重新启动，逐项用键盘进入侧栏其余十个页面，再从书架进入本地漫画 |

可以分别复测 PDF 与主界面、归档与本地书库（含批量导入），或只跑批量导入。

```sh
REVENERA_PDF_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/release/revenera"
REVENERA_LOCAL_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/release/revenera"
REVENERA_BATCH_ONLY=1 linux/tests/wayland.sh "$PWD/linux/target/release/revenera"
```

**冷启动回归**　曾在有六本 PDF 和续读卡的书库启动时遇到间歇崩溃，调用栈显示 Poppler 在多个工作线程同时处理颜色配置。[PDF 后台任务](src/pdf.rs)现按顺序完成文档打开、绘制与释放。执行以下命令可用单独的临时书库连续启动和正常退出 50 次。每次均检查续读卡和书架。

```sh
REVENERA_COLD_STARTS=50 linux/tests/wayland.sh "$PWD/linux/target/release/revenera"
```

另在相同的隔离环境用虚拟鼠标右键点书目，再左键选择「加入收藏」，检查星标与原书焦点。自动化用 Shift+F10 打开同一菜单。AT-SPI 检查覆盖名称、焦点和操作，Orca 实际朗读、物理显示器跨屏缩放与发行版安装升级仍需单独复查。

### KDE 窗口管理器复查

[独立复查脚本](tests/kwin.sh)在 Xvfb 中分别启动嵌套的 KWin Wayland 和 KWin X11。每轮使用独立的 D-Bus、数据目录和虚拟输入。以下命令用于 Debian 13。

```sh
sudo apt install kwin-wayland kwin-x11 xvfb xauth x11-utils xdotool imagemagick
linux/tests/kwin.sh linux/target/release/revenera
```

KWin 6.3.6 两种后端都已检查打开书库、取消文件选择、翻页、全屏、鼠标静置隐藏、移动唤回、单击切换、打开设置与退出。两种后端也通过了从文件安装云帆、分类进入详情、键盘跨卷翻页、返回详情核对进度、加入收藏、全选章节下载以及离线打开第二卷。复查使用 GTK 文件选择器。完整 Plasma 会话下的 KDE 文件门户授权与撤销、主题切换仍待验收。桌面运行无需设置 `GDK_BACKEND` 或 `XDG_CURRENT_DESKTOP`，这些环境变量仅用于隔离测试。

## 数据与发布边界

数据目录为 `$XDG_DATA_HOME/io.github.gwx90.ReVenera/`，默认在 `~/.local/share/` 下。漫画副本在 `Books/`，书目按副本文件名识别。导入时优先使用压缩包内的标题，缺失时显示文件名。编辑书名只更改书库记录。本地收藏标记、图片书签、历史、章节和页码、窗口大小、当前分区、阅读方式、工具栏偏好、首页布局和本地模块授权写入 `Library.json`。共享书库的收藏夹、追更状态、图片副本和下载存储在 `Sources/personal/` 中。请在应用退出后备份完整数据目录。重名文件需要先改名。损坏、版本过新或页码越界的记录会保留原文件并停用记录写入。

漫画源清单、脚本和权限保存在 `Sources/` 子目录下，`SourceKey.id` 仅记录密钥环条目标识。复制数据目录到其他设备后，需要在对应的漫画源重新登录。

本轮只生成 Debian 测试包。Flatpak 暂缓，待验证沙盒内文件门户授权与撤销、断网启动、更新时保留书库和分发签名。C6 继续记录正式安装与联网阅读。
