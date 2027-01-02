using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private sealed partial class SourcePane
    {
        private async Task CheckUpdates(ShelfState state)
        {
            if (!state.Items.Any(i => i.Builtin.Length == 0 && i.Url.Length != 0))
            {
                Report(L("已安装的脚本没有提供更新地址。", "No update URLs provided by installed scripts."));
                return;
            }
            var updates = await shelf.Run<AvailableUpdates>(new { op = "updates" }, token);
            token.ThrowIfCancellationRequested();
            int failed = updates.Failed.Length;
            string failures = failed == 0 ? "" : L($"有 {failed} 个来源检查失败，可稍后重试。", $"Could not check {failed} sources. Try again later.");
            if (updates.Items.Length == 0)
            {
                Report(L("未发现可用更新。", "No updates found.") + failures, failed == 0);
                return;
            }
            var versions = state.Items.ToDictionary(i => i.Key, i => i.Version);
            var select = new ComboBox
            {
                Header = L("选择一个来源进行更新", "Choose a source to update"), HorizontalAlignment = HorizontalAlignment.Stretch,
                ItemsSource = updates.Items.Select(i => $"{i.Name} · {i.Key}  {versions.GetValueOrDefault(i.Key)} → {i.Version}").ToArray(),
                SelectedIndex = 0
            };
            var panel = new StackPanel { Spacing = 12, Children = { select } };
            if (failed != 0) panel.Children.Add(Text(failures));
            if (!await Confirm(L($"有 {updates.Items.Length} 个来源可更新", $"Updates available for {updates.Items.Length} sources"), panel, L("预览更新", "Preview update"))) return;
            var entry = updates.Items[select.SelectedIndex];
            await Install(new { op = "prepare", key = entry.Key, url = entry.Url, minimum = entry.Version });
        }

        private async Task EditScript(SourceItem item)
        {
            var source = await shelf.Run<SourceScript>(new { op = "script", key = item.Key, item.ScriptDigest }, token, item.Key);
            token.ThrowIfCancellationRequested();
            var editor = new TextBox
            {
                Header = L($"保留标识 {item.Key}。确认更新后须重新登录和授权。", $"Keep the ID {item.Key}. Sign in again and grant permissions after the update."),
                Text = source.Script, AcceptsReturn = true, TextWrapping = TextWrapping.NoWrap,
                FontFamily = new FontFamily("Consolas"), IsSpellCheckEnabled = false, IsTextPredictionEnabled = false,
                Height = Math.Clamp(owner.nav.ActualHeight - 304, 176, 420)
            };
            ScrollViewer.SetHorizontalScrollBarVisibility(editor, ScrollBarVisibility.Auto);
            ScrollViewer.SetVerticalScrollBarVisibility(editor, ScrollBarVisibility.Auto);
            if (!await Confirm(L("编辑脚本 · ", "Edit script · ") + item.Name, editor, L("预览修改", "Preview changes"))) return;
            string script = editor.Text.ReplaceLineEndings("\n");
            if (script != source.Script.ReplaceLineEndings("\n"))
                await Install(new { op = "prepare", key = item.Key, script });
        }

        private async Task EditSettings(SourceItem item, StackPanel panel)
        {
            string key = item.Key;
            string prefix = $"sources.field.{key}.";
            void Clear()
            {
                foreach (var id in owner.controls.Keys.Where(i => i.StartsWith(prefix, StringComparison.Ordinal)).ToArray())
                    owner.controls.Remove(id);
                panel.Children.Clear();
            }
            if (panel.Children.Count > 0) { Clear(); return; }
            var sessionId = item.SessionId;
            var fields = await shelf.Run<SourceSetting[]>(new { op = "settings", key, item.ScriptDigest, sessionId }, token, key);
            token.ThrowIfCancellationRequested();
            // A callback can change the options in other rows. Rebuild from the
            // host response but keep unsaved text in this expanded panel only.
            var drafts = new Dictionary<string, string>();
            void Save(SourceSetting field, string input, string focus)
            {
                Run(async () =>
                {
                    try
                    {
                        fields = await shelf.Run<SourceSetting[]>(new
                            { op = "setting", key, item.ScriptDigest, sessionId, field = field.Key, input }, token, key);
                        owner.sourceRevision[key] = owner.sourceRevision.GetValueOrDefault(key) + 1;
                        var state = await shelf.Browse<ShelfState>(new { op = "state" }, token);
                        sessionId = state.Items.First(i => i.Key == key).SessionId;
                        drafts.Remove(field.Key);
                    }
                    catch (SourceFailure failure)
                    {
                        Report(failure.Code == "invalid_arguments" ? L("输入格式不正确，请检查后重试。", "Check the input format and try again.") : SourceMessage(failure));
                    }
                    if (!token.IsCancellationRequested) Render();
                }, focus);
            }

            void Render()
            {
                Clear();
                panel.Children.Add(Heading(L("源设置", "Source settings"), true));
                if (fields.Length == 0) panel.Children.Add(Text(L("此来源没有可调整的设置。", "No settings available for this source.")));
                foreach (var field in fields)
                {
                    string id = prefix + field.Key;
                    switch (field.Type)
                    {
                        case "switch":
                            var toggle = Identify(new ToggleSwitch { Header = field.Title, IsOn = field.Value == "true" },
                                id, field.Title);
                            toggle.Toggled += (_, _) => Save(field, toggle.IsOn ? "true" : "false", id);
                            owner.controls[id] = toggle;
                            panel.Children.Add(toggle);
                            break;
                        case "select":
                            var options = field.Options;
                            panel.Children.Add(owner.Choice(id, field.Title, options.Select(o => o.Text).ToArray(),
                                Array.FindIndex(options, o => o.Value == field.Value), index =>
                                {
                                    if (options[index].Value != field.Value) Save(field, options[index].Value, id);
                                }));
                            break;
                        case "input":
                            var input = Identify(new TextBox
                            {
                                Header = field.Title, Text = drafts.GetValueOrDefault(field.Key, field.Value),
                                IsSpellCheckEnabled = false, IsTextPredictionEnabled = false
                            }, id, field.Title);
                            input.TextChanged += (_, _) => drafts[field.Key] = input.Text;
                            owner.controls[id] = input;
                            panel.Children.Add(input);
                            panel.Children.Add(owner.ButtonFor(L("保存", "Save"), L("保存 ", "Save ") + field.Title,
                                () => Save(field, input.Text, id), id + ".save"));
                            break;
                        case "callback":
                            panel.Children.Add(Text(field.Title));
                            string label = field.ButtonText.Length > 0 ? field.ButtonText : L("执行", "Run");
                            panel.Children.Add(owner.ButtonFor(label, field.Title + " · " + label,
                                () => Save(field, "", id), id));
                            break;
                    }
                }
            }
            Render();
        }
    }
}
