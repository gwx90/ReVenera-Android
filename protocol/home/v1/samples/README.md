# ReVenera 首页跨端验收包 v1

用相同的数据检查各端打开的漫画和阅读位置。测试不需要账号、网络、数据库或真实漫画源。两个 `.rvp` 是 P4 的无签名样例，只供测试宿主读取。请勿导入 Android 的模块管理器。

## 输入

1. 先检查 [suite.json](./suite.json) 的 `suiteVersion` 为 1。按文件原始字节计算 SHA-256，核对表中全部六项。缺文件、校验失败或版本未知时停止。需要核对来源时，使用可信版本库中的 `suite.json`。
2. [继续阅读](./continue-reading.rvp)和[本周热门](./weekly-ranking.rvp)各为一个无压缩 ZIP，根目录只有 UTF-8 的 `manifest.json`。读取清单，不安装包、不写入用户数据。
3. 对 [cases.json](./cases.json) 中的每个场景，重新加载两份清单、[布局](./layout.json)和[模拟宿主](./host.json)。只用输入计算结果。忽略 P4 的 `expect`，客户端运行时无需读取 [expected.json](./expected.json)。
4. 按下表应用场景修改，未提及的字段不变。以布局顺序处理可见实例。按完整授权记录核对包、版本、实例、提供者、权限名和源。

| 场景字段 | 应用方式 |
|---|---|
| `instances` | 按实例 ID 覆盖列出的字段。隐藏实例从结果中省略，不发起查询。 |
| `history`、`sources` | 前者替换全部历史，后者逐源替换周期和数据。值为 `null` 表示缺源。 |
| `grant`、`deny` | 将新增授权加入宿主表，再移除拒绝列表中各实例的全部授权。 |
| `unsupported` | 从宿主移除列出的可选能力。缺少网格时用通用列表，保留书目和动作。 |
| `manifestVersion`、`layoutVersion` | 前者只覆盖周榜清单版本，后者覆盖布局版本。过新的包保留错误位置，过新的布局只返回 `host` 错误。 |

## 客户端结果

输出一份 UTF-8 JSON，顶层含 `suiteVersion` 和 `cases`。前者为整数 1，后者以场景 ID 为键，每个值是按显示顺序排列的实例数组。对象字段顺序不限。数组顺序、字段集合、类型、空数组和 `null` 都参与比对。可用以下单个场景了解格式，完整验收需提交全部 13 个场景。

```json
{
  "suiteVersion": 1,
  "cases": {
    "future-layout": [
      {"instanceId": "host", "state": "error", "error": "future-layout", "query": null, "items": [], "commands": []}
    ]
  }
}
```

- `instanceId` 使用样例布局里的 ID。记录实际解析的 `component`、选择的 `sourceKey`、`state` 和 `error`。未来版本按 [expected.json](./expected.json) 中的错误结构输出。
- `query` 记录发送给模拟源的完整指令，包含源、筛选和排序。缺源、无周榜或未授权时为 `null`，不借用其他榜单。查询成功但无数据时仍保留查询指令。
- `items` 按实际展示顺序输出。逐项触发点击，依次记录宿主给出的 `commands`，无需访问真实站点。没有作品时两个数组都为空。
- `home` 中先展示续读，再展示 A 源列表和 B 源网格。两榜顺序分别为 `42, 57, 31, 90` 和 `42, 18, 66, 11`，ID 都用字符串。两本 `42` 分别打开《远行》和《山间来信》。续读应打开 A 源《远行》的第 2 组、第 12 话（`ep12`）第 38 页，分组、话数和页码从 1 开始。

在仓库根目录用以下命令比对客户端结果。出现差异时，命令返回非零退出码，指出首个不同的字段或数组位置。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
python3 -B protocol/home/v1/acceptance.py --check client-results.json
```

## 各端的界面验收

每个平台分别保存客户端版本、系统与设备、输入方式、场景 ID、结果 JSON 和以下证据。界面按各端习惯设计，无需跨平台逐像素比对。

| 检查 | 操作与通过条件 |
|---|---|
| 截图 | 保存 `home` 的窄屏和宽屏截图，再保存 `unknown-view` 和 `denied`。核对列表、网格、回退及错误位置，拒绝授权后无旧书目。 |
| 辅助功能 | 放大字体，用屏幕阅读器和平台支持的键盘导航逐项检查标题、来源、顺序与可执行动作。`hide-one` 中隐藏实例不能得到焦点。 |
| 交互 | 用本机支持的触控、鼠标或键盘打开两本同 ID 作品和续读卡，记录落点。切换视图后顺序不变，换源后须重新授权，另一份仍可操作。 |
