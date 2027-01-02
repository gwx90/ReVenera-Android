# 书库交换 v1

用于 Apple、Windows、Linux 和 Android 的书目迁移与手动同步。文件名建议 `ReVenera.json`，UTF-8，最大 16 MiB。端侧先校验文件大小。源脚本、账号、文件授权、隐私开关和设备密钥均不参与。保留本机的原件和下载文件。跨设备的下载只恢复为暂停的任务，不会自行发起网络请求。

参见[完整交换样本](./reading.json)。配套的[四页分卷漫画](../../reading/chapters.cbz)最后一页为蓝紫色、四条白带。在线样本为来源 `f5_a` 的作品 `007`、下卷 `e/2` 第 2 页。

## 宿主数据

```json
{
  "local": [
    {"id":"chapters.cbz","digest":"82222b9152c434029faddda653da23b0555f58e7c227c6a6641e6945fbaf1ac9","title":"分卷样本","page":4,"total":4,"pageKey":"卷二/第10话/10.png","group":"卷二","chapter":"第10话","mode":"rtl"}
  ],
  "online": [
    {"book":"70bca23d840ba932db71013fbe1235e3bf6ad127c5b150418af00e6aedff55f0","chapter":"27064a53a4442f57b4e424d75a29f763965a95e69b423fc147d81960b71752f8","page":2,"total":2}
  ],
  "preferences":{"mode":"ltr","start":"home","theme":"system"}
}
```

- 以上为请求中的 `host` 对象。另有可选的本地图片收藏数组 `pictures`，字段与 `local` 相同。四个键均可缺省，导入缺失字段时保留当前值。数组按最近阅读在前排序。上限为本地 10000、在线 2048 条。页码统一从 1 开始，`total` 未知为 0。非必填字符串可省略或留空。旧版在宿主数据中用 `null` 表示未设置的可选字段，读入时按缺省处理。必填字段和未知键仍会校验。
- 本地条目只要求 `id` 和 `page`。`id` 为副本文件名（含扩展名，不含路径），优先使用 `digest` 匹配实际文件的 SHA-256 小写十六进制摘要。只能映射到书库内已知副本，缺失时允许保留待匹配记录。单本覆盖用 `mode`，仅在找到本机书目时应用。若带有归档内部 `pageKey`，要求在目标归档中唯一命中。没有该键时按 `page` 的全书页序或 PDF 页序定位。缺页时中止恢复，避免静默跳到别的画面。
- 在线条目要求 `book`、`chapter`、`page`。两个标识与 Apple BrowsePreferences.key 一致。把第一段 UTF-8 字节长度的十进制文本、一个 ASCII 冒号、第一段与第二段连接后取 SHA-256 小写十六进制。作品用来源键与作品 ID，章节用分组名与章节 ID。只在获取真实目录后恢复，不尝试从摘要还原原文。旧格式索引在升级后继续可用。
- Android 新记录使用真实卷名和章节 ID。旧记录缺少卷名时，使用空字符串和章节 ID 计算摘要。只有在完整目录里该 ID 唯一时，才能把无卷名的记录配给一个分卷。精确匹配的卷章位置优先。缺章或重号无法判断时保留待匹配的记录，不把页码套到其他章节。
- Android 可附加 `android` 对象，包含 `key`、`id`、`title`、`eid`、从 1 开始的 `ep`、可选的组序号 `group`、对应的可选卷名 `groupName` 和已读标记 `read`。按来源及作品、卷名及章节重新计算的摘要必须与外层相符。该对象含明文书目。新版能读缺少卷名的旧文件，旧版严格校验器可能拒绝含 `groupName` 的文件。跨设备传输前请先升级接收端。
- 可同步偏好只有全局阅读模式 `mode`（`ltr`、`rtl`、`vertical`、`spread`、`spread-rtl`、`paged-vertical`、`scroll-ltr`、`scroll-rtl`）、启动页 `start`（`home`、`favorites`、`explore`、`categories`、`follow`、`library`、`history`）和主题 `theme`（`system`、`light`、`dark`）。语言、显示器、通知、自动同步、代理和应用锁是设备选项。

## SourceShelf.perform

接口复用 F4 的 JSON 请求与错误封装。下表为请求字段和成功时的 `data`。大小、格式、冲突、存储及网络错误使用 `limit`、`invalid_arguments`、`unsupported`、`conflict`、`storage`、`network` 等现有错误。

| op | 输入 | 返回与作用 |
|---|---|---|
| `backupExport` | `host` 与可选的 `exclude` 字符串数组，可以排除 `history`、`favorites`、`downloads`、`pictures`、`preferences` | `{content:String}`，为可直接保存的 JSON 文本 |
| `backupInspect` | `content` | `{host,revision,localFavorites,summary:{local,online,folders,favorites,downloads,pictures}}`，另返回 `skipped`、`androidOnly`、`omitsData`、`fileHints`、`rollback`。仅预览，不写入 |
| `backupApply` | 同一 `content`、所选范围与预览返回的 `revision` | 返回完整的 `library` 快照。合并文件夹、收藏和下载计划，保留现有本地文件、图片和任务。不覆盖已有书目的追更授权。预览后书库变化则返回 `conflict` |
| `syncPull` | `url` 为完整 HTTPS 文件 URL，可选 `username`、`password` | `{content:String,etag:String}`。读取后仍需预览和确认，不自动写入 |
| `syncPush` | 同上，另传 `content`、`etag` 和与合并相同的 `exclude` | `{etag:String}`。空 etag 表示只新建，覆盖必须传最近读取该文件时的强 ETag。冲突时重新拉取并确认 |

`backupExport`、`backupInspect`、`backupApply` 均支持 `exclude`。检查和应用须使用相同的选择。导出时可传 `localMap` 将设备内部 ID 映射为文件名。预览返回的 `localFavorites` 列出需要匹配的文件名，应用时传入反向的 `localMap`。顶层的 `pictures` 是已保存的在线图片，包含作品、章节、页码以及 Base64 图片，和本地页签分开处理。

[传输计划](../../../ReVenera-Core/src/backup.rs)先验证原始文件，再按范围筛选和去重。按文件内顺序保留第一条相同位置。独立本地文件按书记录全书页序和页键。漫画源作品及其离线章节按作品摘要与卷章摘要去重，同一作品的第一条记录用于续读。图片书签按页，下载计划按来源、作品、分组和章节区分。`skipped` 统计排除、重复或不支持的记录和偏好字段，`omitsData` 表示有遗漏。各端还会单独检查本机缺少的副本。

[副本匹配](../../../ReVenera-Core/src/backup_match.rs)先检查同名文件，再按需寻找唯一的同摘要副本。`fileHints` 只给预览提供所选书目需要的摘要。例如跳过历史而导入收藏时，可以利用原文件里的历史摘要匹配改名后的副本。导出不会附带被排除的历史。传入显式 `localMap` 时，未列入映射的本地收藏会跳过。提交前须重新核对文件摘要。

`revision` 是绑定原文、选择和当前书库版本的整数。原样回传，不做递增或排序。`rollback` 列出可能写入的类别。确认后宿主先保留旧值，再写入本地进度与偏好，最后调用 `backupApply`。在写入或应用失败时恢复旧值。保留未导入的本机条目，仅更新备份中同一来源、作品、分卷和章节的进度，其他设备权限须重新授予。下载或文件写入中断不得发布成功提示。

[跨卷样例](./multi-chapter.json)使用[专门构造的测试目录](../../../docs/client-coverage.md#分章续读)，上卷和下卷的章节 ID 都是 `e/2`。预览有 2 条在线进度，跳过 0 条。重新打开后，历史只有 1 本书，默认续读下卷第 2 页，选上卷则回到第 1 页。再次导出两条都要在。v1 的本地和在线列表分别有序，缺少跨列表的时间戳。还原同批记录时本地在前，以后按实际阅读顺序显示。

`androidOnly` 统计 Apple、Windows、Linux 只靠进度摘要无法保留旧版分组序号或额外已读标记的书目数。这些书的章节位置仍参与合并，`omitsData` 为真时不能覆盖服务器原文件。Android 精简绑定的 `unsupportedPictures` 单列不支持的在线图片副本数，已计入 `skipped`。

[条件写入](../../../ReVenera-Core/src/sync.rs)逐章核对，允许翻页。即使原文件中只有一章，若导出少了这一章，也不能以另一章替代。新建使用 `If-None-Match: *`。覆盖只接受当前会话在同一目标读取的强 ETag，使用 `If-Match`。只有确认合并成功，选择未变且导出仍包含已合并的记录，才能尝试一次覆盖。取消同步、重新拉取或尝试上传会清除旧的写入资格。遇到 HTTP 412 需重新读取。

## 写入和回退

Android 通过 Room 事务合并，私有恢复目录按计划保存受影响的历史、收藏与图片书签表快照、将要插入的任务 ID、受影响的偏好和未匹配的在线书签。恢复标记存在时，下次启动先复原旧值。Room v4 使用 `history` 保存当前章，`chapter_progress` 保存同书其他章节。原生 v1 备份中的分章表可缺省。还原时先写主表，删除时先处理子表，旧快照仍可读取。

其他平台由各自宿主管理书目与偏好，Rust 仅写自身书库。新图片先写入独立文件，最后提交清单。写入失败则移除本轮新增图片。导入不会复制源脚本、授权或登录状态。旧版本应用应与该版本的停机副本配对回退。

[用户操作与样本预期](../../../docs/library-transfer.md) · [兼容性矩阵](../../../compatibility/matrix.json)
