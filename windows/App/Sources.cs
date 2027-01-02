using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private Task<SourceShelf>? sourceSession;
    private readonly Dictionary<string, int> sourceRevision = [];
    private string? expandedSource;

    private async void CloseSources()
    {
        if (sourceSession == null) return;
        try { (await sourceSession).Dispose(); }
        catch (Exception) { } // Initialization had already failed.
    }

    private void ShowSources(bool discover)
    {
        var view = new SourcePane(this, change.Token, discover);
        if (discover) onlinePane = view;
        page.Children.Add(view.Panel);
        view.Load();
    }

    // The account actions and the content which requested them share a pane.
    private sealed partial class SourcePane(ReaderWindow owner, CancellationToken token, bool discover)
    {
        private readonly ContentControl content = new() { HorizontalContentAlignment = HorizontalAlignment.Stretch };
        private readonly InfoBar status = new() { IsClosable = true };
        private readonly ProgressBar progress = new() { IsIndeterminate = true, Visibility = Visibility.Collapsed };
        private CancellationTokenSource? browsing;
        private SourceShelf shelf = null!;
        private bool busy;
        private string? retryProbe;
        internal StackPanel Panel { get; } = new() { Spacing = 8 };

        internal void Load()
        {
            Panel.Children.Add(status);
            Panel.Children.Add(progress);
            Panel.Children.Add(content);
            Identify(progress, "sources.loading", L("正在处理漫画源", "Working on source"));
            Run(async () =>
            {
                shelf = await owner.OpenShelf();
                await Redraw();
            });
        }

        private async void Run(Func<Task> action, string? focus = null)
        {
            if (busy || token.IsCancellationRequested || owner.picking) return;
            busy = true;
            status.IsOpen = false;
            progress.Visibility = Visibility.Visible;
            content.IsEnabled = false;
            try { await action(); }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { }
            catch (Exception error)
            {
                if (token.IsCancellationRequested) return;
                // A failed toggle or source change must reflect the saved state.
                if (shelf != null && !owner.here.Reading)
                    try { await Redraw(); }
                    catch (Exception) { }
                if (token.IsCancellationRequested) return;
                Report(error is SourceFailure failure ? SourceMessage(failure) : L("操作失败，请检查文件和访问权限后重试。", "Check the file and permissions, then try again."));
                if (content.Content == null)
                    content.Content = owner.ActionButton(L("重试", "Retry"), "\uE72C", () => owner.Show(owner.here), "sources.retry");
            }
            finally
            {
                busy = false;
                if (!token.IsCancellationRequested)
                {
                    progress.Visibility = Visibility.Collapsed;
                    content.IsEnabled = true;
                    if (focus != null)
                    {
                        string fallback = discover ? "sources.selector" : "sources.item." + owner.expandedSource;
                        var control = owner.controls.GetValueOrDefault(focus) ?? owner.controls.GetValueOrDefault(fallback);
                        control?.Focus(FocusState.Keyboard);
                    }
                }
            }
        }

        private void Report(string message, bool success = false)
        {
            status.Message = message;
            status.Severity = success ? InfoBarSeverity.Success : InfoBarSeverity.Warning;
            status.IsOpen = true;
            status.StartBringIntoView();
        }

        private Button Command(string title, string id, Func<Task> action, bool primary = false) =>
            owner.ButtonFor(title, title, () => Run(action, id), id, primary ? "AccentButtonStyle" : null);

        private async Task Change(object request, string key)
        {
            var state = await shelf.Run<ShelfState>(request, token, key);
            token.ThrowIfCancellationRequested();
            owner.sourceRevision[key] = owner.sourceRevision.GetValueOrDefault(key) + 1;
            owner.library.RevokeObsoleteFeeds(key, state.Items.FirstOrDefault(item => item.Key == key));
            if (owner.here.Reading) { owner.Show(owner.here); return; }
            await Redraw(state);
        }

        private async Task Redraw(ShelfState? state = null)
        {
            token.ThrowIfCancellationRequested();
            state ??= await shelf.Browse<ShelfState>(new { op = "state" }, token);
            token.ThrowIfCancellationRequested();
            foreach (var id in owner.controls.Keys.Where(k => k.StartsWith("sources.", StringComparison.Ordinal)
                || k.StartsWith("online.", StringComparison.Ordinal)
                || k.StartsWith("saved.", StringComparison.Ordinal)).ToArray())
                owner.controls.Remove(id);
            var body = new StackPanel { Spacing = 12 };
            content.Content = body;
            if (!state.Persistent)
                body.Children.Add(new InfoBar { IsOpen = true, IsClosable = false, Severity = InfoBarSeverity.Warning,
                    Message = L("无法使用 Windows 账号保护密钥。登录信息和源设置只会保留到应用关闭。", "Cannot protect the key with your Windows account. Sign-in and source settings will be lost when the app closes.") });
            if (discover)
            {
                browsing?.Cancel();
                browsing?.Dispose();
                browsing = CancellationTokenSource.CreateLinkedTokenSource(token);
                if (owner.here.Online is { } work) Details(body, state, work, browsing.Token);
                else if (owner.InCollection) await ShowCollection(body, state, browsing.Token);
                else Browse(body, state, browsing.Token);
            }
            else Manage(body, state);
        }

        private void Manage(StackPanel body, ShelfState state)
        {
            var add = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
            add.Children.Add(Command(L("添加 Komga", "Add Komga"), "sources.komga", Komga, true));
            add.Children.Add(Command(L("添加 xkcd", "Add xkcd"), "sources.xkcd", () => Install(new { op = "prepare", builtin = "xkcd" }, script: false)));
            if (state.External)
            {
                add.Children.Add(Command(L("从目录添加", "Add from catalog"), "sources.catalog", Catalog));
                add.Children.Add(Command(L("从网址添加", "Add from URL"), "sources.url", FromUrl));
                add.Children.Add(Command(L("导入 JS 文件", "Import JS file"), "sources.file", FromFile));
            }
            if (state.External && state.Items.Any(i => i.Builtin.Length == 0))
                add.Children.Add(Command(L("检查更新", "Check for updates"), "sources.updates", () => CheckUpdates(state)));
            Arrange(add, 148, add.Children.Count);
            body.Children.Add(add);
            if (!state.External) body.Children.Add(Text(L("当前分发渠道仅支持内置来源。", "This edition supports built-in sources only.")));
            if (state.Items.Length == 0)
                body.Children.Add(Text(L("尚未添加来源。可连接自己的 Komga 服务器，或添加公开漫画 xkcd。", "Connect to your Komga server or add the public xkcd source to get started.")));
            else
                body.Children.Add(Heading(L("已添加的来源", "Installed sources"), true));
            foreach (var item in state.Items)
            {
                string key = item.Key;
                bool selected = key == state.Selected;
                var header = new StackPanel { Spacing = 4 };
                header.Children.Add(Text(item.Name + (selected ? L("  ·  当前来源", "  ·  Current source") : ""), "BodyStrongTextBlockStyle"));
                header.Children.Add(Text($"{item.Key}  ·  {item.Version}  ·  {AccountLabel(item)}", "CaptionTextBlockStyle"));
                var details = new StackPanel { Spacing = 12 };
                var expander = Identify(new Expander
                {
                    Header = header, Content = details, IsExpanded = owner.expandedSource == key,
                    HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch
                }, "sources.item." + key, $"{item.Name}，{AccountLabel(item)}" + (selected ? L("，当前来源", ", current source") : ""));
                expander.Expanding += (_, _) => owner.expandedSource = key;
                expander.Collapsed += (_, _) => { if (owner.expandedSource == key) owner.expandedSource = null; };
                owner.controls["sources.item." + key] = expander;
                body.Children.Add(expander);
                var enabled = Identify(new ToggleSwitch { Header = L("启用来源", "Enable source"), IsOn = item.Enabled },
                    "sources.enable." + key, L("启用来源 ", "Enable source ") + item.Name);
                owner.controls["sources.enable." + key] = enabled;
                enabled.Toggled += (_, _) => Run(() => Change(new { op = "enable", key, item.ScriptDigest, value = enabled.IsOn }, key),
                    "sources.enable." + key);
                details.Children.Add(enabled);
                if (item.Origins.Length > 0)
                    details.Children.Add(Text(L("允许访问的站点\n", "Allowed sites\n") + string.Join("\n", item.Origins)));
                if (item.Ranking.Length > 0)
                {
                    var grant = Identify(new ToggleSwitch { Header = L("允许排行榜读取此来源", "Allow rankings to read this source"), IsOn = item.Granted,
                        IsEnabled = item.Enabled || item.Granted }, "sources.grant." + key, L("允许排行榜读取 ", "Allow rankings to read ") + item.Name);
                    grant.Toggled += (_, _) => Run(() => Change(new { op = "grant", key, item.ScriptDigest, value = grant.IsOn }, key),
                        "sources.grant." + key);
                    owner.controls["sources.grant." + key] = grant;
                    details.Children.Add(grant);
                }
                else details.Children.Add(Text(L("此来源没有排行榜。", "This source has no rankings.")));
                var actions = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
                if (item.Enabled)
                {
                    if (selected)
                        actions.Children.Add(owner.ButtonFor(L("前往发现", "Explore"), L("前往发现", "Explore"), () => owner.Navigate(
                            new(Section.Explore), "sources.discover"), "sources.discover"));
                    else actions.Children.Add(Command(L("设为当前来源", "Use this source"), "sources.select." + key,
                        () => Change(new { op = "select", key, item.ScriptDigest }, key)));
                    if (item.Search || item.Ranking.Length != 0)
                        actions.Children.Add(Command(L("测试连接", "Test connection"), "sources.probe." + key, () => Probe(item)));
                    Accounts(actions, item);
                }
                if (item.Logged)
                    actions.Children.Add(Command(L("退出登录", "Sign out"), "sources.logout." + key,
                        () => Change(new { op = "logout", key, item.ScriptDigest, item.SessionId }, key)));
                StackPanel? settings = null;
                if (state.External && item.Builtin.Length == 0)
                {
                    if (item.Url.Length != 0)
                        details.Children.Add(Text(L("更新地址 · ", "Update URL · ") + item.Url, "CaptionTextBlockStyle"));
                    if (item.Enabled)
                    {
                        settings = new StackPanel { Spacing = 12 };
                        actions.Children.Add(Command(L("源设置", "Source settings"), "sources.settings." + key,
                            () => EditSettings(item, settings)));
                    }
                    actions.Children.Add(Command(L("编辑脚本", "Edit script"), "sources.edit." + key, () => EditScript(item)));
                }
                actions.Children.Add(Command(L("移除", "Remove"), "sources.remove." + key, async () =>
                {
                    if (await Confirm(L("移除 ", "Remove ") + item.Name + "？", Text(L("将删除此来源、登录信息和读取权限。", "The source, account session and permissions will be removed.")), L("移除", "Remove")))
                        await Change(new { op = "remove", key, item.ScriptDigest }, key);
                }));
                Arrange(actions, 152, 4);
                details.Children.Add(actions);
                if (settings != null) details.Children.Add(settings);
            }
        }

        private async Task Probe(SourceItem item)
        {
            retryProbe = null;
            try
            {
                var book = await shelf.Run<SourceBook>(new { op = "probe", key = item.Key, item.ScriptDigest }, token, item.Key);
                if (!token.IsCancellationRequested)
                    Report(L("已连接 ", "Connected to ") + item.Name + (book.Title.Length == 0 ? "" : " · " + book.Title), true);
            }
            catch (SourceFailure error) when (error.Code is "login_required" or "login_expired")
            {
                retryProbe = item.Key;
                throw;
            }
        }

        private async Task Choose(SourceItem item)
        {
            if (!item.Enabled)
            {
                if (!await Confirm(L("启用 ", "Enable ") + item.Name + "？", Text(L("将启用并切换到此来源。", "This will enable and switch to this source.")), L("启用", "Enable")))
                {
                    await Redraw();
                    return;
                }
                await shelf.Run<ShelfState>(new { op = "enable", key = item.Key, item.ScriptDigest, value = true }, token, item.Key);
            }
            await Change(new { op = "select", key = item.Key, item.ScriptDigest }, item.Key);
        }

    }
}
