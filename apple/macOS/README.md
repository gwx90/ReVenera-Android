# ReVenera · macOS 首页原型

Mac 端用 SwiftUI 和 AppKit 展示与 [iPhone、iPad](../README.md) 相同的两个离线模块，包含 13 个[内置场景](../../protocol/home/v1/samples/README.md)。可以核对来源、排行榜、章节与续读页码，调整首页布局。这套样例没有漫画正文、网络漫画源和外部插件安装功能。

## 在 Mac 上运行

应用部署目标为 macOS 14。请在能运行完整 Xcode 26 或更高版本的 Mac 上准备 Python 3 和 Rust 1.89 或更高版本。从仓库根目录执行以下命令。首次运行需要下载锁定版本的依赖。

```sh
python3 -m venv apple/build/venv
source apple/build/venv/bin/activate
python3 -m pip install -r protocol/home/v1/requirements.txt
apple/verify.sh
apple/macOS/build.sh
open apple/build/macOS/ReVenera.app
```

打开 [ReVeneraMac.xcodeproj](./ReVeneraMac.xcodeproj)，使用 `ReVeneraMac` 方案和「我的 Mac」也可调试。修改核心或样例后重新运行上面的验证与构建步骤。用 `apple/macOS/build.sh Release` 构建本机架构的发行配置。产物使用本机临时签名，未做 Developer ID 签名和公证。

在 macOS 26 及以上，窗口采用系统分栏、可隐藏侧栏和原生 Liquid Glass 工具栏。开启降低透明度、增强对比度或使用旧系统时，编辑按钮切换为标准描边样式。详见 [Apple 端界面规范](../../docs/apple-design.md)。

## 浏览与键盘

在侧栏选择「首页」、单个模块或上榜作品。点击续读卡进入第 2 组、第 12 话、第 38 页。选择「同 ID 不同源」场景，点击两份榜单的第一项，分别打开《远行》和《山间来信》。每个窗口单独记住场景、选中的模块和作品。收起侧栏或缩放窗口不会切换作品。

| 操作 | 快捷键 |
|---|---|
| 新窗口 | ⌘N |
| 首页 | ⌘1 |
| 继续阅读 | ⌘↩ |
| 返回 | ⌘[ |
| 编辑首页布局 | ⇧⌘L |
| 导入首页布局 | ⌘O |
| 导出首页布局 | ⇧⌘E |
| 保存或取消编辑 | ↩ 或 Esc |

## 布局、冲突和文件授权

点击「编辑布局」后，可勾选模块、上下移动或恢复默认，保存后对同一应用的所有窗口生效。关闭全部模块时仍能进入编辑。隐藏某个模块后，其他窗口会退出该模块的详情，其他模块的选中项保持不变。

同时在两个窗口开始编辑，先在第一个窗口调整顺序并保存。第二个窗口会保留自己的草稿，提示有新布局，禁止覆盖。选择「重新载入布局」会放弃本窗口的修改并取得最新布局。取消编辑不会写盘。冲突检查针对同一进程的多个窗口，保存前还会核对沙盒里的文件有无变化。

通过「文件」菜单选择 JSON 文件。应用只在系统打开或保存面板授予访问后读写所选文件，随后释放权限。导入先进入编辑预览，点击保存才应用。导出只包含模块顺序和隐藏状态，不会带出阅读记录、漫画源、授权或本机路径。

```json
{
  "schemaVersion": 1,
  "orderedIds": ["local.read", "local.weekly_a", "local.weekly_b"],
  "hiddenIds": ["local.weekly_a"]
}
```

仅支持 64 KiB 以内的普通 UTF-8 JSON 文件。三个内置实例都要出现且只能出现一次，隐藏项只能来自这三个实例。未知字段、重复项及未来版本都会被拒绝。这是 Mac 原型的布局文件，与 Android 备份分开使用。

## 复查

- `apple/verify.sh` 在 Linux 和 Mac 上核对 Swift 与 Rust、C1 重放、窗口恢复、布局冲突、受限导入和文件写入失败。Mac 构建脚本还会核对签名、沙盒权限、内嵌动态库和样例文件。
- 在已登录图形会话的 Mac 上完成 Debug 构建后，执行 `python3 apple/macOS/review.py`。应用会短暂打开自己的窗口并退出。检查用内存布局，通过应用菜单分发快捷键。截图要求 macOS 14.4 或更高版本，使用 [ScreenCaptureKit 的当前进程接口](https://developer.apple.com/documentation/screencapturekit/scshareablecontent/getcurrentprocessshareablecontent%28completionhandler%3A%29)获取指定的应用窗口，在 `apple/build/MacReview/` 中保存 PNG。
- 手动验证系统授权时，从「文件」菜单导出到自己选择的文件夹，重新导入并取消一次，再导入并保存。检查取消时布局不变，无效文件有明确提示。用 VoiceOver 检查侧栏选中项、书名、来源、进度和冲突提示。在系统设置中切换增强对比度、降低透明度及减少动态效果并复查。
