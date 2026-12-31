# ReVenera Apple 端界面规范

这份规范适用于 [iPhone 和 iPad](../apple/README.md) 与 [Mac](../apple/macOS/README.md)。常用页面应从主导航直接进入。用户打开作品、切换页面或缩窄窗口时，要能回到原来的列表和阅读位置。文中的场景选择器用于测试内置样例。

## iPhone 和 iPad 主导航

依照 Apple 的[标签栏](https://developer.apple.com/design/human-interface-guidelines/tab-bars)、[侧栏](https://developer.apple.com/design/human-interface-guidelines/sidebars)和 [SwiftUI 标签导航示例](https://developer.apple.com/documentation/swiftui/enhancing-your-app-content-with-tab-navigation)组织[阅读窗口](../apple/App/ReaderWindow.swift)。系统决定控件位置、材质和安全区。插画和书目保持内容本身的颜色，不额外绘制玻璃背景。

| 情况 | 交互规则 |
|---|---|
| 手机与紧凑窗口 | 首页、收藏、发现、分类保持固定顺序。搜索有独立目的地。iOS 18 起使用系统搜索角色，较早系统使用带放大镜的标签。iOS 26 及以上由系统渲染悬浮标签栏。 |
| 宽窗口 | iPad 窗口宽度达到 744 pt 且系统允许常规宽度布局时使用系统分栏。更窄的窗口显示标签栏，避免侧栏覆盖内容。侧栏列出主要页面、书库、追更、漫画源与设置。用侧栏之外的实际可用宽度决定内容列数。 |
| 首次启动 | 用一幅打开的书本插画表示空书库，以「导入漫画」为主要操作。插画不参与朗读。即使隐藏快捷入口，仍有独立路径进入本地漫画、漫画源和设置。 |
| 编辑 | 原生表单提供取消和完成。编辑中保留草稿，取消不改动首页。 |
| 选书与阅读 | 详情保留来源、作品名、收藏和打开操作。全屏阅读时隐藏标签栏及侧栏，关闭后回到原详情。 |
| 窗口恢复 | 每个窗口独立保存当前页面、各页路径和搜索词。iOS 17 起额外保存书目列表的可见作品 ID。恢复时按来源和作品 ID 核对目标。书库和收藏在窗口间共享，样例不写入这些数据。 |

## 设计依据与取舍

| 依据 | 在本项目中的决定 |
|---|---|
| [Apple HIG](https://developer.apple.com/design/human-interface-guidelines/) 的[材质](https://developer.apple.com/design/human-interface-guidelines/materials)和[布局](https://developer.apple.com/design/human-interface-guidelines/layout) | 系统导航、返回、取消和表单使用原生控件。触屏的场景操作和 Mac 的工具栏编辑按钮使用原生玻璃。书目、进度和状态消息使用实底。 |
| [Apple 排版](https://developer.apple.com/design/human-interface-guidelines/typography)与[辅助功能](https://developer.apple.com/design/human-interface-guidelines/accessibility) | 使用系统字体样式和阅读顺序。触屏上自定义点按目标至少 44 × 44 pt，普通文字对比度目标至少 4.5∶1。 |
| [Fluent 2 布局](https://fluent2.microsoft.design/layout)与[排版](https://fluent2.microsoft.design/typography) | 用一个基础单位协调页边距、列距和内容间距，字体按含义分工。所有尺寸在 Apple 端以 pt 定义。 |
| [Carbon 网格](https://carbondesignsystem.com/elements/2x-grid/overview/)与[字体层级](https://carbondesignsystem.com/elements/typography/overview/) | 采用固定间距、弹性列宽、按倍数分栏以及可复用文字样式。列数从 1 到 2 再到 4，不另引入第二套尺寸。 |
| [Material 自适应布局](https://developer.android.com/develop/ui/compose/layouts/adaptive/canonical-layouts) | 按当前窗口可用宽度决定单栏与并排，选中的作品和场景独立于布局。iPad 窄窗口也走单栏路径。 |

这些是 ReVenera 对指南的具体取舍。下列数值由[布局代码](../apple/Shared/ReadingLayout.swift)和[样式代码](../apple/App/ReadingStyle.swift)统一定义。系统原生控件保留自己的安全区、字距、行高与内边距。

## 间距、网格与尺寸

应用自己设置的间距统一从 4 pt 递增。相邻项按关系紧密程度选用下表的值，避免同类间距出现多个近似数值。

| 名称 | pt | 用途 |
|---|---:|---|
| `tight` | 4 | 图标内的紧密关系，预留最小间距 |
| `related` | 8 | 同一作品的标题、元数据、进度和操作，普通单栏列表行的上下留白 |
| `item` | 12 | 标题与内容、列表行内元素，双栏和大字号列表行的上下留白 |
| `inset` | 16 | 卡片内边距、封面网格列间距、窄窗口页边距 |
| `section` | 24 | 模块之间、双栏之间、宽窗口页边距 |
| `page` | 32 | 宽屏详情的封面与文字之间 |

- 取当前窗口安全区内的宽度。小于 600 pt 时四周各留 16 pt，其他情况各留 24 pt。内容宽度上限 1024 pt，超出部分两侧平分。
- 主导航的首页插画宽度上限为 320 pt。快捷入口使用 12 pt 的行距和列距。内容区能容纳双栏时每行放四个入口，其他窗口每行放两个。字号超过 XXL 时每行只放一个。设置与漫画源入口使用系统列表或整行按钮。
- 默认两份周榜各需 336 pt，之间留 24 pt，加左右页边距共 744 pt。达到此宽度且动态字体不大于 XXL 时并排，其他情况纵排。双栏顶部对齐，顺序始终来自模块布局。
- 普通网格按所在模块宽度选择能放下的 1、2 或 4 列，每列至少 128 pt，列距与行距均为 16 pt。两份周榜并排时根据各自的宽度计算。单条数据也保留网格对齐线。
- 字号超过 XXL 时，续读和详情改为上下排列，榜单转成单列文字行。保留来源、标题、名次和操作，隐藏会挤压文字的缩略图。正文允许换行。
- 封面比例统一为 3∶4。榜单缩略图宽 40 pt，双栏时 72 pt，整行可点。续读封面宽 96 pt，宽屏 120 pt。详情最大宽 240 pt，大字时 120 pt。封面圆角 12 pt，内容容器圆角 20 pt。插画内部的坐标只用于图形绘制。

下表给出默认字号下的实际排版。断点同时作用于 iPhone 横屏和 iPad 窗口。判断网格列数时要先分配周榜的宽度，窗口变宽时每份周榜也可能变窄。

| 可用窗口宽度 | 内容宽度 | 两份周榜 | 每份周榜宽度 | 单份封面网格 |
|---:|---:|---|---:|---:|
| 280 pt | 248 pt | 纵排 | 248 pt | 1 列 |
| 390 pt | 358 pt | 纵排 | 358 pt | 2 列 |
| 743 pt | 695 pt | 纵排 | 695 pt | 4 列 |
| 744 pt | 696 pt | 并排 | 336 pt | 2 列 |
| 1024 pt | 976 pt | 并排 | 476 pt | 2 列 |
| 1366 pt | 1024 pt | 并排 | 500 pt | 2 列 |

## 字体、颜色与操作

| 语义 | SwiftUI 样式 | 使用位置 |
|---|---|---|
| 作品主标题 | `largeTitle.bold()` | 详情与续读位置的作品名 |
| 分区标题 | `title2.bold()` | 首页模块、续读书名、资源加载失败 |
| 重点信息 | `headline` | 作品列表、网格、章节位置和场景按钮 |
| 正文 | `body` | 场景选项、来源、错误与空态 |
| 补充信息 | `subheadline`、`footnote` | 页码、章节 ID、样例说明 |
| 名次 | `headline` 配合圆角等宽数字 | 排行序号。始终用数字表达名次 |

使用系统分组背景与正文色。用于实底的强调色为浅色 `#5035AE`、深色 `#C6B9FF`，辅助文字为浅色 `#545160`、深色 `#C5C3D1`。场景选项使用系统 `label` 色，只有勾选标记使用强调色。开启增强对比度时，两种自定义颜色都使用系统主文字色，并为内容容器增加轮廓。勾选、名次、授权状态和阅读进度均有文字或符号，不依赖颜色识别。

### Liquid Glass

按 Apple 的[采用指南](https://developer.apple.com/documentation/TechnologyOverviews/adopting-liquid-glass)和 [GlassButtonStyle](https://developer.apple.com/documentation/swiftui/glassbuttonstyle) 分配材质。使用 Xcode 26 及以上版本构建且运行在 iOS 或 iPadOS 26 及以上时，正常启动由原生 `TabView`、`NavigationSplitView` 和工具栏提供玻璃材质。浮动标签栏和搜索位置随系统版本及窗口变化。

以下场景按钮仅在 Debug 的 `-homeSamples` 下出现，使用 `.buttonStyle(.glass)`。导航栏、返回键和场景面板交给系统渲染。场景按钮独占滚动区下方的一行，按钮随字号增高时也不能遮住榜单标题和书目。

- 降低透明度、增强对比度或版本不支持时，场景按钮改用不透明胶囊和描边。玻璃上的文字使用系统前景色。
- 减弱动态效果开启时，应用关闭额外动画。系统导航仍使用原生行为。
- 书目和续读卡只有一个点按目标。辅助功能标签读出书名和漫画源，按用途附加名次或完整阅读位置。封面不重复朗读。场景按钮提供当前值，选中行提供勾选符号和选中状态。

## iPad 分屏与焦点顺序

在支持多窗口的 iPad 上，首页工具栏提供「新建窗口」。[主导航分屏实测](./images/apple-ipad-navigation-split.png)中，左侧窗口显示宽屏侧栏和本地漫画，右侧窗口显示窄屏标签栏和设置。用 ⌘N 新建窗口后，每个窗口保留独立的选中页、返回路径和选书状态。按[系统窗口控件](https://support.apple.com/zh-cn/125309)左右平铺后，应依据各自窗口的可用宽度排版。在 `-homeSamples` 的测试中将窗口从 1376 pt 缩到 375 pt，两个周榜改为上下排列。平铺后两窗各宽 683 pt。把左窗扩大到 928.5 pt 后，双榜重新并排，右窗仍隐藏 A 榜。见[分屏示例和复跑方法](../apple/README.md#模拟器专项测试)。

一次双栏测试中，VoiceOver 先读完 A、B 两个标题才开始读 A 榜作品。为此，[书目组件](../apple/App/HomePanel.swift)把每个模块的标题和条目放进同一个辅助功能容器，保留每个按钮的独立焦点。用 [VoiceOver 测试服务](https://developer.apple.com/documentation/xcuiautomation/xcuivoiceoverservice)逐项向前移动，依次检查续读标题与记录、A 榜标题与四部作品、B 榜标题与四部作品、场景按钮。隐藏 A 榜后，焦点应从续读记录直接移到 B 榜标题。

键盘导航交给 [iPadOS 的焦点系统](https://developer.apple.com/design/human-interface-guidelines/focus-and-selection/)。在「隐藏 A 源」中，Tab 和 ⇧Tab 应能往返工具栏与书架，方向键应能在可见书目和场景按钮之间移动，空格打开当前作品。Esc 关闭面板并保留场景。按[键盘复跑说明](../apple/README.md#esc-与全键盘控制)核对系统焦点框和最后打开的作品。

### 本地 PDF 阅读

用 PDFKit 显示本地书页。iPhone、iPad 提供系统底部工具栏和方向键，读屏标签包含当前页和总页数。等视图完成首次布局，再跳转到保存位置，避免初始的第一页通知覆盖旧进度。关闭后回到详情，书库列表和阅读按钮显示续读页码。[界面测试](../apple/Tests/UI/ReaderUITests.swift)需要同时核对阅读器控件和页面内部印刷的页数。

## macOS 窗口和操作

个人书库保留 Android 的主要目的地和书库入口。使用 [Apple 的设置约定](https://developer.apple.com/design/human-interface-guidelines/settings)提供应用菜单和 ⌘,，搜索固定在工具栏。⌘O 打开 PDF，⌘I 预览布局。下面两张图来自同一份本地文件，主窗口展示已保存的第二页，进入阅读后自动收起侧栏，返回时恢复原状态。

<p align="center">
  <a href="./images/apple-mac-library.png"><img src="./images/apple-mac-library.png" width="49%" alt="个人首页的侧栏、搜索、快捷入口、继续阅读和书架"></a>
  <a href="./images/apple-mac-pdf.png"><img src="./images/apple-mac-pdf.png" width="49%" alt="收起侧栏后显示 PDF 的第二页与工具栏翻页操作"></a>
</p>


[Mac 客户端](../apple/macOS/README.md)遵循 Apple 的 [macOS 设计指南](https://developer.apple.com/design/human-interface-guidelines/designing-for-macos)。书目、详情和续读保持相同的阅读顺序、封面比例、语义字体和 4 pt 间距体系。窗口、侧栏、工具栏和菜单保留 Mac 的原生尺寸。侧栏小封面宽 24 pt，圆角 4 pt，标题下保留来源。用系统分隔色描出实底卡片的轮廓。44 pt 的触控约束适用于 iPhone 和 iPad 上自定义的点按目标。

| 界面 | 实现与检查 |
|---|---|
| [窗口](https://developer.apple.com/design/human-interface-guidelines/windows) | 系统窗口可独立缩放。初始大小 1104 × 800 pt，最小 600 × 420 pt。把分栏后的内容区宽度传给共享排版规则，达到 744 pt 时允许相邻两榜并排。窗口变窄时重排书目，不重建选择。 |
| [侧栏](https://developer.apple.com/design/human-interface-guidelines/sidebars) | 个人书库按浏览、书库、来源分组。样例回归另列可见模块和上榜作品。以来源和作品 ID 区分同名或同 ID 作品。隐藏或失去授权的内容不留快捷入口。 |
| [工具栏](https://developer.apple.com/design/human-interface-guidelines/toolbars) | 返回、搜索、打开 PDF 和编辑使用标准工具栏项。场景选择仅出现在样例模式。macOS 26 及以上的编辑按钮选用 `.buttonStyle(.glass)`，并关闭该项的共享背景以避免叠加材质。降低透明度、增强对比度或旧系统使用原生描边样式。 |
| [菜单](https://developer.apple.com/design/human-interface-guidelines/menus)与[键盘](https://developer.apple.com/design/human-interface-guidelines/keyboards) | 使用当前窗口的选择执行命令。禁用无效的返回、续读或保存操作。关闭编辑器前按 Esc 取消，按 Return 保存。 |
| [布局编辑器](../apple/macOS/App/LayoutEditor.swift) | 勾选框表达显示状态，移动按钮有文字说明。两个窗口同时编辑时提示冲突，保留旧草稿并禁止覆盖。文件由[系统授权面板](https://developer.apple.com/documentation/security/accessing-files-from-the-macos-app-sandbox)选择，导入预览也需点击保存。 |

<p align="center">
  <a href="./images/apple-mac-home.png"><img src="./images/apple-mac-home.png" width="49%" alt="浅色 Mac 窗口，作品侧栏和两份周榜并排，右上角是场景和布局操作"></a>
  <a href="./images/apple-mac-home-dark.png"><img src="./images/apple-mac-home-dark.png" width="49%" alt="深色 Mac 窗口，续读进度和排行名次使用浅色强调"></a>
</p>

在 Apple 芯片 Mac 上用 Xcode 27.3、macOS 27.3.1 构建并检查应用。上图为 Debug 样例模式下应用自己的窗口原图。把窗口从 1104 pt 缩到 640 pt 后，[《山间来信》仍处于选中状态](./images/apple-mac-narrow.png)。尝试在两个窗口保存不同顺序或隐藏状态时，[旧草稿的保存按钮停用](./images/apple-mac-conflict.png)。快捷键检查将事件发送给当前应用，由系统验证菜单状态。深色截图还核对窗口实际采用的外观。

## iPhone 与 iPad 逐页检查

| 页面或组件 | 已处理的不一致 | 检查方法 |
|---|---|---|
| [首页和场景入口](../apple/App/HomeView.swift) | 去掉标题旁的空白图片位与重复场景入口，修复底部按钮遮住第二份周榜标题的问题。长标题在空间不足时显示短标签，完整名称仍可朗读。 | 测量滚动区下缘、第二份周榜标题及最后一项和按钮的位置，检查浅深背景上的辨识度。 |
| [续读卡](../apple/App/HomePanel.swift) | 统一封面比例、书名层级和进度间距。宽屏把续读操作移到行尾，大字模式改为上下排列。 | 从首页进入第 2 组第 12 话第 38 页，退到后台再返回。 |
| [排行榜、网格与回退列表](../apple/App/HomePanel.swift) | 统一卡片内边距、标题基线和列距，按容器宽度分栏。 | 核对两源同 ID 的详情，检查 `unknown-view` 的通用列表、顺序与点击。 |
| [场景面板](../apple/App/HomeView.swift) | 使用原生列表、选中状态和取消操作，放大字号时允许多行。 | 读出当前项，滚动到拒绝授权并选中。检查点按前有足够可见区域。 |
| [作品详情和续读位置](../apple/App/BookView.swift) | 共用页面宽度、封面和文字层级，宽屏并列。详情展示来源和名次，续读展示分组、话数、页码和章节 ID。 | 查看两个同 ID 的详情、深色外观、续读落点及返回行为。 |
| [空态与错误](../apple/App/HomePanel.swift) | 空历史、无榜单、缺源、未授权和未来版本分别说明。错误模块不保留旧作品或动作。 | 检查 `empty`、`denied` 和其他错误场景，核对未受影响的模块仍可打开。 |
| [加载、资源失败与操作失败](../apple/App/ReVeneraApp.swift) | 加载使用系统进度指示，无法读取内置资源时显示原因和处理办法，操作失败使用系统警告。 | 审查加载、缺资源与失败路径。正式验收另在设备上检查朗读和焦点。 |

## 从模拟器截图发现的问题

第一版在 iOS 18.5 上验证了跳转和恢复。为核对 Liquid Glass，又用 Xcode 26.6 在 26.5 的模拟器上[重新测试](https://github.com/gwx90/ReVenera-Android/actions/runs/52944979421)。当时八项界面测试均通过，逐张检查截图仍发现两处问题。

1. 在 iPhone 17 Pro 上，首屏第二份周榜的标题被场景按钮遮了一部分。只预留滚动到底时的安全区，仍会让中间的文字经过按钮下方。现在两个区域分别布局，单栏榜单也缩小了缩略图和上下留白。回归测试检查滚动范围与按钮的边界，以及末项是否能完整滚到按钮上方。
2. 在 iPad Pro 13 英寸（M5）的深色面板上，场景文字继承了列表按钮的蓝色。换成系统正文色后，保留选中项右侧的强调色勾选。下表按原尺寸 sRGB 截图的字形实心区域与相邻行底色计算，避开抗锯齿边缘。结果只代表该行的静止状态。

| iPad 场景选项 | 文字 | 行背景 | 对比度 |
|---|---|---|---:|
| 深色，修正前 | `#0091FF` | `#2C2C2E` | 4.31∶1 |
| 深色，修正后 | `#FFFFFF` | `#2C2C2E` | 13.94∶1 |
| 浅色，辅助功能大字号 | `#000000` | `#FFFFFF` | 21∶1 |

### 修正后的界面

<p align="center">
  <a href="./images/apple-iphone-home.png"><img src="./images/apple-iphone-home.png" width="25%" alt="iPhone 浅色首页，第二份周榜的标题完整显示在场景按钮上方"></a>
  <a href="./images/apple-iphone-scenes-dark.png"><img src="./images/apple-iphone-scenes-dark.png" width="25%" alt="深色场景面板，白色正文和独立的选中标记"></a>
  <a href="./images/apple-ipad-home-dark.png"><img src="./images/apple-ipad-home-dark.png" width="41%" alt="iPad 深色首页，上方为续读卡，下方两份周榜并排显示"></a>
</p>

以上是[构建 `ba50b49`](https://github.com/gwx90/ReVenera-Android/actions/runs/52949777972)导出的模拟器原图，点击可放大。Xcode 26.6 构建的 iPhone 17 Pro 和 iPad Pro 13 英寸（M5）在 26.5 上各通过 4 项界面测试，两个平台共复查 22 张截图。用同一方法复测 iPhone 上的场景选项，浅色和深色结果与 iPad 一致。

本轮覆盖了正常字号和辅助功能大字号、深色、空数据、授权拒绝、组件回退、两个源的同 ID 详情、续读位置和后台返回。实底、高对比度和减弱动态效果通过调试开关触发。加载、资源损坏和操作失败按代码路径复查。截图无法验证触觉、VoiceOver 的实际朗读和玻璃动态效果。

## 复查方法

在仓库根目录运行 `apple/verify.sh`。[布局测试](../apple/Tests/Layout/main.swift)检查 280 至 1600 pt 的每个整数宽度和两类字号，验证分栏、网格下限和对比度。浅色参考底为 `#FFFFFF`、`#F2F2F7`，深色参考底为 `#000000`、`#1C1C1E`、`#2C2C2E`。五种实底与相应自定义文字色组合的最低对比度为 6.91∶1。该结果仅覆盖固定实底，玻璃背景、系统文字和插画需单独复查。

在 Mac 上按[运行说明](../apple/README.md)准备工程，运行 `apple/test-ios.sh`。对照[界面测试](../apple/Tests/UI/HomeUITests.swift)保存浅色、深色、大字号、授权状态、场景选择、空态、列表回退、详情和续读截图。另用 `apple/test-ios.sh inputs` 测试模拟器的窗口、VoiceOver 和键盘输入。按[设备验收表](../apple/README.md#设备验收)记录系统设置、外接键盘、真机触控和窗口恢复。
