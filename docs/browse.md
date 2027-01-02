# F5 在线找书与阅读

## 试读一部漫画

在 [iPhone 或 iPad](../apple/README.md#f5-在线找书与阅读)、[Mac](../apple/macOS/README.md#f5-在线找书与阅读)、[Windows](../windows/README.md#在线找书与阅读) 和 [Linux](../linux/README.md) 中，先到[漫画源管理](./sources.md)添加来源。个人书库仍可独立使用。

1. 添加 **xkcd**，确认允许访问 `xkcd.com` 和 `imgs.xkcd.com`。已安装 1.0.0 的用户需要重新添加，确认新版所需的图片站点。无需登录。
2. 在「发现」查看最新一期，或在搜索页选择在线搜索和 xkcd，输入 `614`。按期号可查往期，其他关键词只匹配最新一期的标题和简介。此源没有分类或排行。
3. 打开搜索结果，查看标题、作者与简介，选择「开始阅读」。关闭阅读器，再返回搜索结果，核对关键词与列表位置。

有自己的 **Komga** 服务器时，添加 HTTPS 地址并登录。在「分类」选择[书库](https://komga.org/docs/openapi/get-libraries/)，或直接[搜索系列](https://komga.org/docs/openapi/get-series/)。可按标题、最近更新或最近添加排序，在「发现」授权查看最近入库和最近更新。打开[系列详情](https://komga.org/docs/openapi/get-series-by-id/)，从[分册列表](https://komga.org/docs/openapi/get-books-by-series-id/)选一本，再按[页码](https://komga.org/docs/openapi/get-book-pages/)读取[正文](https://komga.org/docs/openapi/get-book-page-by-number/)。若使用旧版随包源，请重新添加并登录。

## 多源查找

- 选择单个或多个来源，提交关键词。自选范围内的来源全部不可用时，需重新选择。各来源独立显示结果、筛选项、错误和下一页。某一组失败时，可只重试该组。各端最多保留 50 个有效关键词。再次搜索会将该词置顶，旧记录可以逐条删除或全部清空。私密阅读期间不会添加搜索记录。
- 有些来源可以通过作品编号或链接直达详情。编号保留前导零。链接只交给域名匹配的来源解析，不写入历史，也不会当作关键词转发给其他来源。私密和多源搜索的输入建议只查本地词库。确认搜索后，选中的来源才能收到关键词。
- 漫画源提供的栏目名、筛选项、排行周期和标签按界面语言显示。没有译文时保留源文本。漫画屏蔽词与评论屏蔽词各自生效。当前页全被屏蔽时，仍可按来源提供的下一页继续浏览。
- 分类带上原参数和排序。排行需要单独授权。从详情点标签时优先按漫画源指定的分类、参数和排序打开。来源没有指定分类时可在原来源搜索。语言选项沿用 [Android 的条件](../protocol/rules/v1/README.md)，手动指定 `language:` 时保留原查询。
- 在详情里查看来源提供的标签、评分、预览、评论和相关推荐。选卷、调整章节顺序后打开正文。再进入同一部作品，可接着上次的章节和页码读。不同来源即使使用相同编号，也各自记录。
- 详情、章节和榜单入口取决于源的能力。评分和评论目前只读。封面与正文支持来源提供的请求头、带请求体的取图、失败后更换地址、字节处理和拼图裁剪。外部脚本仍受[渠道限制](./distribution.md)和[图片大小及站点限制](../ReVenera-Core/README.md#漫画源管理器)约束。首页可以使用本地书库或已选的在线来源。管理收藏、追更和离线阅读见 [F6 和 F7 操作说明](./collections.md)。

## 界面截图

截图使用同一套离线书目。封面和正文用纯色与条纹区分作品和页码，便于核对选章和续读。

- **iPhone**　[《风眼》详情](./images/apple-iphone-online-detail.png)显示上次读到下卷「归途」第 2 页。点「继续阅读」可回到[蓝紫色的末页](./images/apple-iphone-online-reader.png)。
- **iPad**　[作品详情](./images/apple-ipad-online-detail.png)保留侧栏，右侧显示分卷目录、预览、评论和相关推荐。进入[阅读器](./images/apple-ipad-online-reader.png)后，正文占满可用高度。
- **Mac**　[发现页](./images/apple-mac-online-discover.png)保留侧栏。用内容选择器切换发现和排行榜，各窗口独立选择栏目。
- **Windows**　[多源搜索](./images/windows-online-search.png)按来源分组。进入[作品详情](./images/windows-online-detail.png)切换章节顺序，选择下卷「归途」打开[正文第 1 页](./images/windows-online-reader.png)。
- **Linux**　查看[发现与排行授权](./images/linux-online-discover.png)、[多源检索](./images/linux-online-search.png)和[窄窗口的详情与选章](./images/linux-online-detail.png)。在 [GNOME 和 KDE](../linux/README.md#f5-找书与详情) 上均使用 GTK 4 和 Libadwaita。

## 离线复查

使用[允许外部脚本的构建](./distribution.md)和独立测试目录，导入[云帆](../protocol/source/v1/browse.js)与[第二个源](../protocol/source/v1/second.js)。不需要真实账号。

| 操作 | 可核对的结果 |
|---|---|
| 分别输入 `007` 和 `https://books.example/007` | 云帆可打开《风眼》。换成 `https://books.example.invalid/007` 后不能直达，也不会出现在历史里 |
| 将界面切换到英语，打开云帆设置和榜单 | 宽屏开关显示 Wide，日榜显示 Daily。排序显示 Order 和可选译名 |
| 打开宽屏，用样例账号 `first` 和口令 `accept` 登录。搜索 `whoami` | 显示语言、`first`、`true`。换号时输入错误口令仍保留 `first`。用 `second` 和 `accept` 换号，重开后显示 `second`。搜索 `expired` 触发过期处理 |
| 单选云帆并输入 `draft`，随后在私密或多源模式下重试 | 只有普通单源输入会出现 `script suggestion`。在简体中文单源模式输入 `wind language:汉语`，点选对应标签后得到 `wind language=chinese` |
| 屏蔽「风眼」，搜索「风」 | 正序第一页的作品被隐藏，加载下一页仍能看到《风向》。检查后移除屏蔽词 |
| 同时搜索「风」 | 两边的 ID 都是 `007`。云帆返回《风眼》，另一源显示《另一部》，后者没有详情入口 |
| 切换正序与倒序，再加载更多 | 倒序先显示《风向》，下一页才是《风眼》。取消检索或换条件后，迟到的结果不能替换当前页 |
| 搜索 `error` | 云帆报告失败，另一源仍返回自己的结果 |
| 在发现加载第二页，在「冒险」分类切换排序，授权日榜 | 发现使用游标，分类使用参数 `genre` 和页码。日榜首项是《风眼》 |
| 在《风眼》点「冒险」 | 打开同源「冒险」分类，按漫画源给出的逆序排列，第一部是《风向》。返回后仍是《风眼》 |
| 在《风眼》分别点「题材 · 海洋」和「风格 · 海洋」 | 前者在本来源搜索，后者进入分类。返回原书后，相关推荐可打开《风向》 |
| 打开下卷「归途」第 1 页 | 应为绿色底、三条浅色横线，与[测试归档](../protocol/reading/chapters.cbz)里的 `卷二/第10话/2.png` 一致 |
| 翻到下一页，返回列表并重开作品 | 原查询条件和位置保留。续读进入下卷第 2 页，显示蓝紫色页面 |

[各平台验证记录](./client-coverage.md#f5-验证记录)区分了离线样本、公开联网检查、模拟服务和待测安装包。复跑共享核心可使用[漫画源测试命令](./sources.md#复查命令)。
