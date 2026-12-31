# 首页模块协议 v1 · 身份与版本

[清单示例](./examples/manifest.json)声明「本周热门」所需的宿主能力。[布局示例](./examples/layout.json)把同一个插件放到首页两次。第一份显示 A 源的列表，第二份保留 B 源的网格设置并处于隐藏状态。修改其中一份无需改动插件包。

这些文件供协议开发和测试使用。Android 目前仍使用内置模块和原有布局。[TODO](../../../TODO.md) 的 P3 跟踪操作授权，A1 和 A2 跟踪旧布局迁移与插件安装。

## 身份归属

| 字段 | 由谁定义 | 规则 |
|---|---|---|
| `pluginId` | 插件作者 | 同一组已安装的插件中，包 ID 唯一。升级沿用原 ID。 |
| `providerId` | 插件清单 | 绑定一种 `data.*` 能力。示例中的 `community.weekly.ranking` 提供排行。 |
| `componentId` | 插件清单 | 绑定一种 `view.*` 能力。实例通过选择不同组件切换视图。 |
| `instanceId` | 客户端 | 在同一设备的布局内唯一。移动或隐藏实例时保持不变。 |

外部 ID 最长 96 个 ASCII 字符，至少两段，以点分隔。每段以小写字母开头，后续可用小写字母、数字、下划线和连字符。`revenera.*` 留给宿主。每个提供者和组件的 ID 必须是本包的 `pluginId` 加一个子段。包、提供者和组件的声明 ID 不能重复。实例引用必须在指定包内按类型解析，多个实例可以复用相同的声明。

## 版本与设置

| 文件 | 字段 | 当前约定 |
|---|---|---|
| [manifest.json](./manifest.schema.json) | `manifestVersion` | 清单格式为 1。 |
| 同上 | `pluginVersion` | 包版本为三段非负整数，如 `1.2.0`。除 0 外不允许前导零。 |
| 同上 | `hostApiVersion` | 本版要求宿主 API 1。更换包版本不会改变 API 要求。 |
| [layout.json](./layout.schema.json) | `layoutVersion` | 多实例布局样例使用 2，与 Android 的 `HomeLayoutConfig.schemaVersion = 1` 分开。 |

`instances` 数组顺序就是首页顺序。每项保存 `sourceKey`、`filters`、`componentId`、`sort` 和 `hidden`。不需要指定漫画源时使用 `null`。筛选键对应字符串列表，排序保存字段和方向。允许空布局和全部隐藏。清单不能写入设备的实例设置。

## 离线校验

在仓库根目录运行。首次使用需准备 Python 3 和 [jsonschema](./requirements.txt)。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
python3 -B protocol/home/v1/validate.py protocol/home/v1/examples/manifest.json \
  --layout protocol/home/v1/examples/layout.json
python3 -B -m unittest discover -s protocol/home/v1
```

两个 Schema 使用 JSON Schema 2020-12，分别检查结构、版本、ID 和字段类型。[校验器](./validate.py)还检查同名声明、命名空间、跨文件引用和能力兼容性。可以传多个清单并省略 `--layout`。提供布局时，应传入它引用的所有包。缺包将得到诊断，工具不会写入或删除任何布局。

示例宿主识别 `data.source-ranking`、`view.ranked-list`、`view.comic-grid`。每项能力只可在 `requiredCapabilities` 或 `optionalCapabilities` 中声明一次。缺少必需能力时拒绝清单。缺少可选能力时仍可接受清单，校验具体实例时会指出不可用的选择。展示回退由 P2 定义。通过校验不授予任何数据访问权限。
