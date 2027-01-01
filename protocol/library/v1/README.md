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

- 以上为请求中的 `host` 对象。另有可选的本地图片收藏数组 `pictures`，字段与 `local` 相同。四个键均可缺省，导入缺失字段时保留当前值。数组按最近阅读在前排序。上限为本地 10000、在线 2048 条。页码统一从 1 开始，`total` 未知为 0。所有非必填字符串均可省略或为空。
- 本地条目只要求 `id` 和 `page`。`id` 为副本文件名（含扩展名，不含路径），优先使用 `digest` 匹配实际文件的 SHA-256 小写十六进制摘要。只能映射到书库内已知副本，缺失时允许保留待匹配记录。单本覆盖用 `mode`，仅在找到本机书目时应用。优先按归档内部 `pageKey` 恢复。`page` 为归档全书页序或 PDF 页序。
- 在线条目要求 `book`、`chapter`、`page`。两个标识与 Apple BrowsePreferences.key 一致。把第一段 UTF-8 字节长度的十进制文本、一个 ASCII 冒号、第一段与第二段连接后取 SHA-256 小写十六进制。作品用来源键与作品 ID，章节用分组名与章节 ID。只在阅读器内恢复，不尝试还原原文。旧格式索引在升级后继续可用。
- 可同步偏好只有全局阅读模式 `mode`（`ltr`、`rtl`、`vertical`、`spread`、`spread-rtl`、`paged-vertical`、`scroll-ltr`、`scroll-rtl`）、启动页 `start`（`home`、`favorites`、`explore`、`categories`、`follow`、`library`、`history`）和主题 `theme`（`system`、`light`、`dark`）。语言、显示器、通知、自动同步、代理和应用锁是设备选项。

## SourceShelf.perform

接口复用 F4 的 JSON 请求与错误封装。下表为请求字段和成功时的 `data`。大小、格式、冲突、存储及网络错误使用 `limit`、`invalid_arguments`、`unsupported`、`conflict`、`storage`、`network` 等现有错误。

| op | 输入 | 返回与作用 |
|---|---|---|
| `backupExport` | `host` 与可选的 `exclude` 字符串数组，可以排除 `history`、`favorites`、`downloads`、`pictures`、`preferences` | `{content:String}`，为可直接保存的 JSON 文本 |
| `backupInspect` | `content` | `{host,revision,localFavorites,summary:{local,online,folders,favorites,downloads,pictures}}`，数量和修订号均为整数。只读，用于展示和确认 |
| `backupApply` | 同一 `content` 与预览返回的 `revision` | 返回完整的 `library` 快照。合并文件夹、收藏和下载计划，保留现有本地文件、图片和任务。不覆盖已有书目的追更授权。预览后书库变化则返回 `conflict` |
| `syncPull` | `url` 为完整 HTTPS 文件 URL，可选 `username`、`password` | `{content:String,etag:String}`。读取后仍需预览和确认，不自动写入 |
| `syncPush` | 同上，另传 `content` 和 `etag` | `{etag:String}`。空 etag 表示只新建，覆盖必须传最近读取该文件时的强 ETag。冲突时重新拉取并确认 |

`backupExport`、`backupInspect`、`backupApply` 均支持 `exclude`。检查和应用须使用相同的选择。导出时可传 `localMap` 将设备内部 ID 映射为文件名。预览返回的 `localFavorites` 列出需要匹配的文件名，应用时传入反向的 `localMap`。顶层的 `pictures` 是已保存的在线图片，包含作品、章节、页码以及 Base64 图片，和本地页签分开处理。

确认后宿主先保留旧值，再写入本地进度与偏好，最后调用 `backupApply`。在写入或应用失败时恢复旧值。保留未导入的本机条目，用备份中相同作品的进度覆盖本机进度，其他设备权限须重新授予。下载或文件写入中断不得发布成功提示。
