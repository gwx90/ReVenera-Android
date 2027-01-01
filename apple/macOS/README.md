# ReVenera · macOS

Mac 默认打开个人书库。按 ⌘O 选择一份或多份 PDF、CBZ、ZIP、CB7 或 7Z，打开后用方向键翻页。收藏和最近阅读由所有窗口共享，搜索、选书和返回操作各自独立。关掉所有首页模块后仍可用侧栏、菜单与工具栏。本地书架保留书目，便于继续找书。

[查看首页](../../docs/images/apple-mac-library.png) · [收起侧栏的详情](../../docs/images/apple-mac-reader-narrow.png) · [实际 PDF 第二页](../../docs/images/apple-mac-pdf.png)

「发现」保留已有书籍，「分类」按来源浏览。追更和图片收藏提供状态说明和返回入口。图片收藏操作、下载和外部模块仍见[功能对照](../../docs/client-coverage.md)。本地文件使用文件名标识，重名时保留书库中的原文件，需更名后再导入。

## F4 漫画源与账号

从侧栏「管理漫画源」添加内置的 xkcd 或 Komga。Mac 直接分发构建还允许使用漫画源目录、HTTPS 地址或本地脚本。请在确认前检查版本和网站。打开源详情可以启停、登录、退出、管理排行授权、检查更新或删除。需要联网的请求使用沙盒的出站网络权限。使用 `REVENERA_STORE` Swift 编译条件构建时仅开放内置源，商店分发另按 D3 评估。

直接分发构建的外部漫画源还可通过「源设置」调整参数，或选择「编辑脚本」在原生编辑器中修改。脚本标识必须保持不变。在管理页点按「检查更新」后逐个确认版本与允许访问的网站。保存脚本和更新都会清除原有登录信息与授权。

从「发现」查看漫画源排行榜。有本地书籍时，点按工具栏的排行榜按钮。每个窗口可分别选周期。没有排行榜但支持搜索的漫画源可手动预览作品。所有窗口共享漫画源、登录与授权。网页登录使用独立的临时 WebKit 会话，钥匙串不可用时退出应用会清除本次登录。[登录和验证步骤](../README.md#f4-漫画源与账号)与 iPhone、iPad 共用。

## 在 Mac 上运行

应用部署目标为 macOS 14。请在能运行完整 Xcode 26 或更高版本的 Mac 上准备 Python 3 和 Rust 1.89 或更高版本。从仓库根目录执行以下命令。首次运行需要下载锁定版本的依赖。

```sh
python3 -m venv apple/build/venv
source apple/build/venv/bin/activate
python3 -m pip install -r protocol/home/v1/requirements.txt
apple/verify.sh
apple/macOS/build.sh
open apple/build/macOS/Debug/ReVenera.app
```

打开 [ReVeneraMac.xcodeproj](./ReVeneraMac.xcodeproj)，使用 `ReVeneraMac` 方案和「我的 Mac」也可调试。修改核心或样例后重新运行上面的验证与构建步骤。用 `apple/macOS/build.sh Release` 构建本机架构的发行配置，输出到 `apple/build/macOS/Release/ReVenera.app`。产物使用本机临时签名，未做 Developer ID 签名和公证。

在 macOS 26 及以上，窗口采用系统分栏、可隐藏侧栏和原生 Liquid Glass 工具栏。开启降低透明度、增强对比度或使用旧系统时，编辑按钮切换为标准描边样式。详见 [Apple 端界面规范](../../docs/apple-design.md)。

## 浏览与键盘

从侧栏切换首页、收藏、发现、分类、本地漫画、历史、追更、图片收藏和源管理。工具栏搜索书名或来源。打开「ReVenera → 设置」管理模块或设置 PDF 是否适应页宽。右键点按书目可加入收藏或直接阅读。文件菜单把漫画复制到应用沙盒，校验成功后才加入书库。损坏、加密或同名文件不会覆盖已导入的书。页码从 1 开始显示，重开会按当前文档页数校正。

| 操作 | 快捷键 |
|---|---|
| 新窗口 | ⌘N |
| 首页 | ⌘1 |
| 继续阅读 | ⌘↩ |
| 返回 | ⌘[ |
| 编辑首页布局 | ⇧⌘L |
| 打开漫画 | ⌘O |
| 导入图片文件夹 | ⇧⌘O |
| 导入首页布局 | ⌘I |
| 设置 | ⌘, |
| 上一页、下一页 | ←、→ |
| 导出首页布局 | ⇧⌘E |
| 保存或取消编辑 | ↩ 或 Esc |

## 本地书库与阅读器

选择「文件 → 导入图片文件夹」会将一个目录及子目录的图片按章节保存为一本同名 CBZ，原件留在原处。

在详情页编辑书名、恢复原书名、清除记录或移除副本。书名优先使用本机修改，其次为包内标题和文件名。历史页可批量清除记录、阅读次数与进度，保留收藏和文件。删除书库副本时会另行确认，同时移除对应收藏与记录。两个操作都保留外部原件。

压缩包阅读时，点击页码可切换章节或指定全书页码，阅读设置提供向左、向右、向下三种方向的分页与连续滚动和缩放选项。横向分页可使用双页显示，章末不跨章拼页。页面加载失败可重试。首页「继续阅读」或 ⌘↩ 优先按包内图片路径定位，章节重排后仍可找到原页。PDF 沿用 PDFKit。详细范围见[共用本地阅读说明](../README.md#f1f3-本地阅读)。

## 布局、冲突和文件授权

点击「自定义首页」或「设置 → 管理模块」，可添加、移除、启停、上下移动或恢复默认。每日推荐和每份本地阅读榜可独立选择书库、历史或收藏，以及列表、网格或横向书架。切换榜单来源会撤销这份授权。保存后所有窗口同步更新。关闭全部模块时仍能进入编辑。

同时在两个窗口开始编辑，先在第一个窗口调整顺序并保存。第二个窗口会保留自己的草稿，提示有新布局，禁止覆盖。选择「重新载入布局」会放弃本窗口的修改并取得最新布局。取消编辑不会写盘。冲突检查针对同一进程的多个窗口，保存前还会核对沙盒里的文件有无变化。

通过「文件」菜单选择 JSON 文件。应用只在系统打开或保存面板授予访问后读写所选文件，随后释放权限。导入先进入编辑预览，点击保存才应用。导出沿用 v1 格式，只包含快捷入口和继续阅读的顺序与隐藏状态。推荐、附加榜单、阅读记录、授权与本机路径不会导出。个人布局在应用沙盒内另行保存，兼容已有的 v1 文件。

```json
{
  "schemaVersion": 1,
  "orderedIds": ["local.shortcuts", "local.recent"],
  "hiddenIds": ["local.recent"]
}
```

仅支持 64 KiB 以内的普通 UTF-8 JSON 文件。交换文件中的两个实例都要出现且只能出现一次，隐藏项只能来自这两个实例。未知字段、重复项及未来版本都会被拒绝。这是 Mac 原型的布局文件，与 Android 备份分开使用。

## 样例回归

使用 Debug 构建，执行 `open -n apple/build/macOS/Debug/ReVenera.app --args -homeSamples` 查看 13 个[内置场景](../../protocol/home/v1/samples/README.md)。在「同 ID 不同源」中分别选择榜首，应打开《远行》和《山间来信》。样例布局只有三个预设实例，使用独立的内存草稿。个人布局不接受样例布局的文件，原有 C3 数据保留。Release 不打包 HomeSamples。

## 复查

此前在 Apple 芯片 Mac、macOS 27.3.1 和 Xcode 27.3 上跑过 Debug 与 Release。个人书库检查用[临时生成的两份 PDF](./App/ReaderReview.swift)，验证第二页、续读、收藏、历史、窄窗、两窗口焦点切换、PDF 和 JSON 文件面板的类型及取消、过期草稿和全隐藏。重建书库对象时再次检查书名、星标和页码。

在调试窗口里单独设置 [SwiftUI 的辅助功能环境](https://developer.apple.com/documentation/swiftui/environmentvalues/accessibilityenabled)，不更改 Mac 的系统偏好。检查会遍历滚动内容，要求同时找到四个快捷入口和「继续阅读，远行，第 2 页」标签。此检查不覆盖 VoiceOver 的实际朗读。

- `apple/verify.sh` 在 Linux 和 Mac 上核对 Swift 与 Rust、C1 重放、窗口恢复、布局冲突、授权隔离、受限导入和文件写入失败。还会用四页 CBZ 比对插入章节前后定位的图片，并在 Mac 上运行书库导入、改名和删除测试。Mac 构建脚本还会核对签名、沙盒权限、内嵌动态库和样例文件。
- 在已登录图形会话的 Mac 上完成 Debug 构建后，执行 `python3 apple/macOS/review.py`。应用会短暂打开自己的窗口并退出。检查用内存布局，通过应用菜单分发快捷键。截图要求 macOS 14.4 或更高版本，使用 [ScreenCaptureKit 的当前进程接口](https://developer.apple.com/documentation/screencapturekit/scshareablecontent/getcurrentprocessshareablecontent%28completionhandler%3A%29)获取指定的应用窗口，在 `apple/build/MacReview/` 中保存 PNG。
- 手动验证系统授权时，从「文件」菜单导出到自己选择的文件夹，重新导入并取消一次，再导入并保存。检查取消时布局不变，无效文件有明确提示。用 VoiceOver 检查侧栏选中项、书名、来源、进度和冲突提示。在系统设置中切换增强对比度、降低透明度及减少动态效果并复查。
