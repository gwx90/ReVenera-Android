# 首页模块协议 v1

[清单示例](./examples/manifest.json)声明「本周热门」所需的宿主能力。[布局示例](./examples/layout.json)把同一个插件放到首页两次。第一份显示 A 源的列表，第二份保留 B 源的网格设置并处于隐藏状态。修改其中一份无需改动插件包。

Android 的「设置 → 模块」可管理内置模块和本地签名包。[A4](../../../TODO.md#a--android-首个可安装模块) 已支持在首页为每一份单独选择数据、授权和原生视图。包只声明能力，宿主负责取数、渲染与导航。

## Android 签名安装包

在「设置 → 模块 → 从文件安装模块」中选择下表的文件。首次安装每个包时，请通过可信渠道核对完整的发布者公钥指纹。签名可验证清单内容和后续版本的发布者是否一致，无法单独证明作者身份。

| 测试包 | 验证步骤 |
|---|---|
| [继续阅读 1.0.0](./signed/continue-reading-1.0.0.rvp) | 添加 `demo.home`，在首页点「配置」授权读取最近阅读。此包只声明 `resume`，点书名和续读按钮都从当前记录继续。 |
| [本周热门 1.2.0](./signed/weekly-ranking-1.2.0.rvp) | 添加 `community.weekly`，选择支持排行的漫画源和周期，按下文步骤验证两份排行。 |
| [本周热门 1.3.0](./signed/weekly-ranking-1.3.0.rvp) | 点按 1.2.0 的包名并选择「从文件更新」，确认需要重新授权。再次选择 1.2.0 应被拒绝。 |

这三个样例使用同一把测试公钥。其 SHA-256 指纹为 `acf97fc8 1fa364a3 ffd5e988 cce9ced9 730ce874 24808910 41bccb96 7e2c9ffd`。应用不会自动信任它。

同名更新只接受相同公钥和更高版本，保留停用状态。安装和设置中的授权仅限默认实例，副本要在首页单独授权。更新不继承旧授权，停用或卸载会撤销全部实例的授权。卸载会删除包内容和各实例的配置，本机仍记录该 ID 的公钥指纹、最高版本和清单摘要。重装相同版本时清单须完全一致。每台设备可同时安装 32 个包，最多记录 128 个包 ID。

### 在 Android 验证双实例

1. 安装周榜后进入「自定义首页 → 添加模块」，选 `community.weekly`。再打开「添加模块」，选「再添加一份 community.weekly」。
2. 点「完成」，分别点两份的「配置」。第一份选 A 源和「排行列表」，第二份选 B 源和「漫画网格」。分别选择周期、勾选授权并保存。打开各自的作品，确认详情页的漫画源正确。
3. 点「加载更多」，切换显示方式，确认已加载的页仍在。换源后需要重新授权。撤销第一份的授权，第二份仍应能正常浏览和翻页。
4. 拖动第二份，隐藏第一份，点「完成」。重进编辑器后从「添加模块」找回第一份，确认顺序和配置不变。移除一份并保存会清除这一份的配置。
5. 停用整包后两份都应消失。重新启用或保留位置卸载再重装后，两份应回到原位置，授权为空。勾选「同时清除首页位置」卸载后再重装，需要重新添加。

首页和探索页使用同一套[排行查询](../../../feature/details/src/main/kotlin/com/github/gwx90/revenera/feature/details/data/Ranking.kt)。周期来自漫画源声明的原始键和显示名。未指定周期时只尝试已声明的 `week`，否则等待用户选择。源不支持已选周期时暂停查询。页码从 1 开始，游标首请求传 `null`，后续原样传回上一次的游标。空白或重复游标结束翻页。失败时保留已加载的作品，重试仅影响本实例。

### 制作自己的包

参照[周榜清单](./examples/manifest.json)编写清单，为包、提供者和组件换用自己的 ID。请保管好发布者私钥，使用存放在仓库外的 RSA-3072 PEM 文件，公钥指数为 65537。使用加密的私钥时，[签名工具](./sign.py)会提示输入密码。以下命令从仓库根目录运行。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
mkdir -p build
python3 -B protocol/home/v1/sign.py path/to/manifest.json \
  --key "$HOME/.config/revenera/publisher.pem" --out build/my-module.rvp
```

工具输出发布者指纹，拒绝覆盖已有文件。发布时只分发签名包，并通过可信渠道公布指纹。可用[签名测试](./test_sign.py)核对样例与原始清单。

### 文件格式与安装过程

Android v1 只接受不超过 32 KiB 的无压缩 ZIP。根目录按顺序放入以下三个普通文件，不允许其他条目、额外字段、注释、数据描述符或尾随内容。

1. `manifest.json` 为紧凑的 UTF-8 JSON，最多 16 KiB。v1 仅用 ASCII 标识符，版本号最多 96 个字符。宿主只接受已登记的数据和动作，至少要有一组兼容的提供者与组件。
2. `publisher.der` 为 DER 编码的 SubjectPublicKeyInfo，最多 512 字节。对该文件计算 SHA-256 得到发布者指纹。
3. `signature.bin` 为 384 字节的 RSA PKCS#1 v1.5 签名。签名输入由 ASCII 字符串 `ReVenera RVP v1`、一个零字节和清单原始字节依次拼接，由 [Rust 校验器](../../../ReVenera-Core/src/package/archive.rs)使用 `ring` 验证 SHA-256 与 RSA-3072 签名。

共享核心在内存中校验文件头、目录、长度、CRC、签名和[清单](../../../ReVenera-Core/src/package.rs)，不解包到磁盘，不执行包内代码。确认时使用已核验的同一份内容。包、发布者记录和本次授权通过独立的 [DataStore](https://developer.android.com/reference/kotlin/androidx/datastore/core/DataStore) 一起写入。校验未通过、写入失败或提交前中断时保留原版本。

## 离线交互样例

在仓库根目录运行以下命令，然后用浏览器打开 `build/home-samples.html`。页面使用固定数据，可以离线运行。切换场景后点按卡片、作品或「查看查询」，即可查看宿主返回的指令。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
python3 -B protocol/home/v1/samples.py --preview build/home-samples.html
python3 -B protocol/home/v1/samples.py --case home
python3 -B -m unittest discover -s protocol/home/v1
```

| 样例包 | 预期行为 |
|---|---|
| [continue-reading.rvp](./samples/continue-reading.rvp) | 点按《远行》，请求 A 源作品 `42` 的第 2 组、第 12 话、第 38 页，章节 ID 为 `ep12`。 |
| [weekly-ranking.rvp](./samples/weekly-ranking.rvp) | [布局](./samples/layout.json)同时显示 A 源列表和 B 源网格。两份周榜的榜首 ID 都是 `42`，分别打开《远行》和《山间来信》。更换视图不影响授权，换源需要重新授权。 |

### 在其他客户端重放

1. 读取两个包和[本机布局](./samples/layout.json)。这里的 `.rvp` 是仅在根目录包含一个 UTF-8 `manifest.json` 的无压缩 ZIP。包内不含历史、漫画源、授权或脚本。它们仅供 P4 离线测试，Android 会拒绝安装这些未签名文件。
2. 每个场景从原始布局与[模拟宿主](./samples/host.json)重新开始。历史和排行已经按源的返回顺序排列。周榜请求携带 `filters.period = ["week"]`。缺源或没有周榜时不发出查询，也不借用日榜或其他源的数据。
3. 从 [cases.json](./samples/cases.json) 选取场景。用 `instances` 按实例 ID 覆盖指定字段，用 `history` 替换历史，用 `sources` 按源替换可用周期和数据，值为 `null` 表示缺源。`deny` 移除指定实例的授权，`grant` 添加明确列出的授权。`unsupported` 指定宿主不认识的可选能力。`layoutVersion` 和 `manifestVersion` 分别覆盖布局版本和周榜清单格式版本。
4. 按布局顺序展示可见实例，逐项模拟点击。对照 `expect` 中列出的字段，`null` 实例表示不应展示。每个 `commands` 元素与同位置的 `items` 元素对应。清单过新只影响该包的实例，布局过新时只返回 `host` 错误。预览页展示[参考宿主](./samples.py)预先逐项验证过的指令，不执行实际导航或网络请求。

可用 `--case denied` 或 `--case grant-source` 单独检查场景。修改[续读清单](./samples/continue-reading.json)或[周榜清单](./examples/manifest.json)后，运行 `python3 -B protocol/home/v1/samples.py --pack` 重建两个包。[样例测试](./test_samples.py)会比对打包结果和场景预期。

## 跨端验收包

在仓库根目录运行以下命令。只需要 Python 和本目录的依赖。校验器先核对[六个文件的 SHA-256](./samples/suite.json)，再重放全部 13 个场景并逐字段比对[已保存的预期结果](./samples/expected.json)。通过后生成可离线传递的 ZIP。这里的两个 `.rvp` 仅用于测试，真机安装请用上方的 [Android 签名包](#android-签名安装包)。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
python3 -B protocol/home/v1/acceptance.py --pack build/home-acceptance-v1.zip
```

客户端按[包内说明](./samples/README.md)独立重放，输出 `client-results.json`。下面的命令比对完整结果，缺少场景或顺序、类型、目标有差异时返回非零退出码。例如，`$.cases.home[0].commands[0].page` 指向第一张续读卡点击后的页码。

```sh
python3 -B protocol/home/v1/acceptance.py --check client-results.json
```

打包与比对都不会重新生成预期结果。调整用例时，先审阅输入、展示与动作差异，再同步更新预期结果和校验清单。文件使用 UTF-8 和 LF，ZIP 条目的顺序、时间和权限固定。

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
| [layout.json](./layout.schema.json) | `layoutVersion` | 外部模块的多实例布局样例使用 2。 |

`instances` 数组顺序就是首页顺序。每项保存 `sourceKey`、`filters`、`componentId`、`sort` 和 `hidden`。不需要指定漫画源时使用 `null`。筛选键对应字符串列表，排序保存字段和方向。允许空布局和全部隐藏。清单不能写入设备的实例设置。

Android 的[本机布局](../../../core/datastore/src/main/kotlin/com/github/gwx90/revenera/core/datastore/HomeLayoutStore.kt)独立版本化。`homeLayoutV2` 记录自定义标记及按顺序排列的 `instanceId`、`moduleId`、`hidden`。默认实例沿用 A1 的稳定 ID，外部包的额外副本以 `local.copy_` 开头，包含显示序号和随机标识。移除后重新添加可以复用序号，实例 ID 会更新。拖动和隐藏不改变 ID。内置模块不能创建副本，外部包不能使用 `revenera.*`。上述外部布局样例不能直接写入 Android 的本机记录。

含副本时，A1、A2 客户端会将该布局视为无法识别，回退显示内置布局并拒绝写入。返回 A3 或更新版本后可继续使用原布局。

A4 将提供者、视图、漫画源、周期和授权保存在独立的[本机模块包记录](../../../core/datastore/src/main/kotlin/com/github/gwx90/revenera/core/datastore/HomePackageStore.kt)，不写入布局或备份。旧版的默认实例授权仍有效。保存过 A4 的实例配置后，A3 无法读取含 `instances` 的模块包记录，首页仍可使用内置模块。回到 A4 可重新读取这些配置。

## 数据与展示

提供者按实例返回[数据快照](./snapshot.schema.json)。`instanceId` 和 `providerId` 必须与布局一致，`kind` 必须匹配清单中提供者的能力。快照只描述数据和状态。宿主根据实例选中的组件、可用能力、窗口和输入设备决定展示方式。隐藏实例无需快照。

| 数据能力 | `ready` 时每项内容 | 可选的原生组件 | 通用展示 |
|---|---|---|---|
| `data.recent-reading` | 漫画及 `progress` 阅读位置 | `ContinueReading`、`ComicGrid` | `ComicList` |
| `data.shortcut-counts` | `entry` 入口和非负整数 `count` | `ActionGroup` | `ActionList` |
| `data.daily-recommendations` | 漫画 | `ComicCarousel`、`ComicGrid` | `ComicList` |
| `data.source-ranking` | 漫画及从 1 开始的 `rank` | `RankedList`、`ComicGrid`、`ComicCarousel` | `ComicList` |

[四份快照](./examples/snapshots.json)中，最近阅读停在第 2 组第 12 话第 38 页。话数和页码必填，从 1 开始。已知时保留章节 ID、从 1 开始的分组和总页数。漫画包含 `sourceKey`、`comicId`、`title` 和可选的 `cover`。同一份快照按源和漫画 ID 的组合去重，不同源可以有同名 ID。指定了漫画源时，所有漫画都须来自该源。快捷入口 `history`、`local`、`follow`、`images` 分别表示历史、本地、追更未读和图片收藏，每种最多出现一次。计数为 0 也能正常展示。

### 状态与重试

| `state` | 附加字段 | 宿主行为 |
|---|---|---|
| `loading` | 无 | 在当前实例显示加载状态 |
| `ready` | 非空 `items` | 保留提供者返回的顺序和字段 |
| `empty` | 无 | 显示空态 |
| `error` | `error` 含 `code`、`message`、`retryable` | 显示失败信息，仅在可重试时提供重试入口 |
| `retrying` | 无 | 等待本次重试，禁用重复提交 |

[参考实现](./presentation.py)的 `retry` 接受可重试的失败快照，保留实例和提供者身份，移除上次错误，返回 `retrying`。宿主负责请求并用新的 `ready`、`empty` 或 `error` 快照结束等待。协议校验无需网络或数据库。

### 窗口、输入与回退

[组件表](./presentation.json)的 `accepts` 限制数据类型。`columns` 按窄、中、宽三档给出建议列数，横向轮播取同时可见的卡片数。逻辑窗口宽度沿用 [Android 断点](../../../core/designsystem/src/main/kotlin/com/github/gwx90/revenera/core/designsystem/ReVeneraLayout.kt)，不超过 600 为窄屏，超过 1300 为宽屏。触控使用默认列数，鼠标可用 `pointerColumns`，键盘使用焦点导航。调整窗口或输入方式时复用原快照。

必需能力缺失、引用未声明的组件、已知组件与数据类型不兼容时，校验失败。缺少已声明的可选组件时，宿主使用上表的通用列表，保留原始数据和实例偏好。缺少数据能力时无法用展示回退补足。通过校验不授予数据访问权限。

## 操作与授权

宿主维护[动作登记表](./actions.json)。清单中每个提供者可在 `actions` 声明所需动作，省略时仅展示数据。声明的动作必须属于该类提供者。宿主按包 ID、包版本、实例 ID、提供者 ID、权限名称和漫画源核对授权。清单、自定义参数和点击事件均不能自行授予权限。

| 数据能力 | 所需授权 | 可声明的动作 |
|---|---|---|
| `data.recent-reading` | `history.read` | `open-details`、`resume` |
| `data.shortcut-counts` | `shortcuts.read` | `open-shortcut` |
| `data.daily-recommendations` | `recommendations.read` | `open-details` |
| `data.source-ranking` | 仅指定漫画源的 `ranking.query` | `query-ranking`、`open-details` |

[动作请求](./action.schema.json)只携带登记的动作名、`instanceId`、`providerId`、宿主发出的 `requestId` 和目标键。任意网址、脚本、路由、书名、页码及额外参数都会被拒绝。以[周榜请求](./examples/actions.json)为例，A 源实例只请求 A 源的排行查询权，直接使用宿主保存的筛选和排序。打开排行中的作品无需读取历史。

### 宿主处理顺序

1. 每个可见实例创建一个 [ActionHost](./actions.py)。授权集合由宿主维护。查询前调用 `authorize_load`，结果返回和点击时再次核对当前授权。撤权、隐藏、卸载或切换配置后，宿主废弃旧绑定。编辑状态由宿主传入，编辑中拒绝模块操作。
2. 每次加载、换批或重试由宿主分配新的 `requestId`，在实例生命周期内保持唯一。用 `refresh` 清空旧结果，将请求标识与任务一起保存。调用 `accept` 时带回任务启动时的标识。迟到的结果和旧卡片的点击都会被拒绝。
3. 打开详情或续读时，按 `sourceKey + comicId` 在当前已验证的结果中重新查找。快捷入口也必须仍在当前列表内。宿主只执行返回的结构化指令，不执行插件代码。
4. 续读位置取自当前历史。宿主可传入该书按源顺序排列的章节 ID 列表，分组目录使用列表的列表。优先匹配章节 ID，跨组同名时再用原分组消歧。已知 ID 消失或仍有歧义时拒绝跳转。旧记录缺少 ID 时按组内话数定位，未分组的旧序号按全目录计数。分组、话数和页码从 1 开始。目录尚未取得时，保留原 ID、分组、话数和页码供阅读器解析。

可在仓库根目录试跑周榜的查询与详情操作。这里使用固定的测试授权和快照。

```sh
(cd protocol/home/v1 && python3 -B - <<'PY'
from actions import ActionHost
from validate import ROOT, read_json
examples = ROOT / "examples"
instance = read_json(examples / "layout.json")["instances"][0]
query, details = read_json(examples / "actions.json")
grants = set()
host = ActionHost([read_json(examples / "manifest.json")], instance, "batch-7", grants)
grants.add(host.permission)
print(host.dispatch(query))
host.accept("batch-7", read_json(examples / "snapshots.json")[-1])
print(host.dispatch(details))
PY
)
```

## 离线校验

在仓库根目录运行。首次使用需准备 Python 3 和[项目依赖](./requirements.txt)。

```sh
python3 -m pip install -r protocol/home/v1/requirements.txt
python3 -B protocol/home/v1/validate.py protocol/home/v1/examples/manifest.json \
  --layout protocol/home/v1/examples/layout.json
python3 -B -m unittest discover -s protocol/home/v1
```

四个 Schema 使用 JSON Schema 2020-12。[校验器](./validate.py)还检查同名声明、命名空间、跨文件引用、动作登记和能力兼容性。可以传多个清单并省略 `--layout`。提供布局时，应传入它引用的所有包。每项能力只能在 `requiredCapabilities` 或 `optionalCapabilities` 中声明一次。缺包将得到诊断，工具不会写入或删除任何布局。

在同一份周榜上试用可选网格和通用列表。下面的命令应依次输出 `ComicGrid`（5 列）和 `ComicList`（1 列）。

```sh
cd protocol/home/v1
python3 -B - <<'PY'
from presentation import plan
from validate import EXAMPLE_HOST, ROOT, read_json
examples = ROOT / "examples"
plugin = read_json(examples / "manifest.json")
instance = read_json(examples / "layout.json")["instances"][0]
instance["componentId"] = "community.weekly.grid"
ranking = read_json(examples / "snapshots.json")[-1]
for host in (EXAMPLE_HOST, EXAMPLE_HOST - {"view.comic-grid"}):
    result = plan([plugin], instance, ranking, 900, "pointer", host)
    print(result["component"], result["layout"]["columns"])
PY
```
