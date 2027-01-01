using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private Task<SourceShelf>? sourceSession;
    private readonly Dictionary<string, string> periods = [];
    private string? expandedSource;

    private async void CloseSources()
    {
        if (sourceSession == null) return;
        try { (await sourceSession).Dispose(); }
        catch (Exception) { } // Initialization had already failed.
    }

    private void ShowSources(bool discover)
    {
        if (discover) page.Children.Add(Heading("来源排行榜", true));
        var view = new SourcePane(this, change.Token, discover);
        page.Children.Add(view.Panel);
        view.Load();
    }

    // One pane per navigation. A rank request owns a shorter lifetime so the
    // source/period selectors remain usable while the network is busy.
    private sealed partial class SourcePane(ReaderWindow owner, CancellationToken token, bool discover)
    {
        private readonly ContentControl content = new() { HorizontalContentAlignment = HorizontalAlignment.Stretch };
        private readonly InfoBar status = new() { IsClosable = true };
        private readonly ProgressBar progress = new() { IsIndeterminate = true, Visibility = Visibility.Collapsed };
        private CancellationTokenSource? ranking;
        private SourceShelf shelf = null!;
        private bool busy;
        private string? retryProbe;
        internal StackPanel Panel { get; } = new() { Spacing = 8 };

        internal void Load()
        {
            Panel.Children.Add(status);
            Panel.Children.Add(progress);
            Panel.Children.Add(content);
            Identify(progress, "sources.loading", "正在处理漫画源");
            Run(async () =>
            {
                if (owner.sourceSession is not { IsFaulted: false })
                    owner.sourceSession = Task.Run(() => SourceSession.Open(owner.library.SourceRoot));
                shelf = await owner.sourceSession;
                await Redraw();
            });
        }

        private async void Run(Func<Task> action, string? focus = null)
        {
            if (busy || token.IsCancellationRequested || owner.picking) return;
            busy = true;
            ranking?.Cancel();
            status.IsOpen = false;
            progress.Visibility = Visibility.Visible;
            content.IsEnabled = false;
            try { await action(); }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { }
            catch (Exception error)
            {
                if (token.IsCancellationRequested) return;
                // A failed toggle or source change must reflect the saved state.
                if (shelf != null)
                    try { await Redraw(); }
                    catch (Exception) { }
                if (token.IsCancellationRequested) return;
                Report(error is SourceFailure failure ? failure.Message : "操作失败，请检查文件和访问权限后重试。");
                if (content.Content == null)
                    content.Content = owner.ActionButton("重试", "\uE72C", () => owner.Show(owner.here), "sources.retry");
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
            await Redraw(state);
        }

        private async Task Redraw(ShelfState? state = null)
        {
            token.ThrowIfCancellationRequested();
            state ??= await shelf.Run<ShelfState>(new { op = "state" }, token);
            token.ThrowIfCancellationRequested();
            foreach (var id in owner.controls.Keys.Where(k => k.StartsWith("sources.", StringComparison.Ordinal)).ToArray())
                owner.controls.Remove(id);
            var body = new StackPanel { Spacing = 12 };
            content.Content = body;
            if (!state.Persistent)
                body.Children.Add(new InfoBar { IsOpen = true, IsClosable = false, Severity = InfoBarSeverity.Warning,
                    Message = "无法使用 Windows 账号保护密钥。登录信息和源设置只会保留到应用关闭。" });
            if (discover) Discover(body, state);
            else Manage(body, state);
        }

        private void Manage(StackPanel body, ShelfState state)
        {
            var add = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
            add.Children.Add(Command("添加 Komga", "sources.komga", Komga, true));
            add.Children.Add(Command("添加 xkcd", "sources.xkcd", () => Install(new { op = "prepare", builtin = "xkcd" }, script: false)));
            if (state.External)
            {
                add.Children.Add(Command("从目录添加", "sources.catalog", Catalog));
                add.Children.Add(Command("从网址添加", "sources.url", FromUrl));
                add.Children.Add(Command("导入 JS 文件", "sources.file", FromFile));
            }
            if (state.External && state.Items.Any(i => i.Builtin.Length == 0))
                add.Children.Add(Command("检查更新", "sources.updates", () => CheckUpdates(state)));
            Arrange(add, 148, add.Children.Count);
            body.Children.Add(add);
            if (!state.External) body.Children.Add(Text("当前分发渠道仅支持内置来源。"));
            if (state.Items.Length == 0)
                body.Children.Add(Text("尚未添加来源。可连接自己的 Komga 服务器，或添加公开漫画 xkcd。"));
            else
                body.Children.Add(Heading("已添加的来源", true));
            foreach (var item in state.Items)
            {
                string key = item.Key;
                bool selected = key == state.Selected;
                var header = new StackPanel { Spacing = 4 };
                header.Children.Add(Text(item.Name + (selected ? "  ·  当前来源" : ""), "BodyStrongTextBlockStyle"));
                header.Children.Add(Text($"{item.Key}  ·  {item.Version}  ·  {item.AccountStatus}", "CaptionTextBlockStyle"));
                var details = new StackPanel { Spacing = 12 };
                var expander = Identify(new Expander
                {
                    Header = header, Content = details, IsExpanded = owner.expandedSource == key,
                    HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch
                }, "sources.item." + key, $"{item.Name}，{item.AccountStatus}" + (selected ? "，当前来源" : ""));
                expander.Expanding += (_, _) => owner.expandedSource = key;
                expander.Collapsed += (_, _) => { if (owner.expandedSource == key) owner.expandedSource = null; };
                owner.controls["sources.item." + key] = expander;
                body.Children.Add(expander);
                var enabled = Identify(new ToggleSwitch { Header = "启用来源", IsOn = item.Enabled },
                    "sources.enable." + key, "启用来源 " + item.Name);
                owner.controls["sources.enable." + key] = enabled;
                enabled.Toggled += (_, _) => Run(() => Change(new { op = "enable", key, value = enabled.IsOn }, key),
                    "sources.enable." + key);
                details.Children.Add(enabled);
                if (item.Origins.Length > 0)
                    details.Children.Add(Text("允许访问的站点\n" + string.Join("\n", item.Origins)));
                if (item.Ranking.Length > 0)
                {
                    var grant = Identify(new ToggleSwitch { Header = "允许排行榜读取此来源", IsOn = item.Granted,
                        IsEnabled = item.Enabled || item.Granted }, "sources.grant." + key, "允许排行榜读取 " + item.Name);
                    grant.Toggled += (_, _) => Run(() => Change(new { op = "grant", key, value = grant.IsOn }, key),
                        "sources.grant." + key);
                    owner.controls["sources.grant." + key] = grant;
                    details.Children.Add(grant);
                }
                else details.Children.Add(Text("此来源没有排行榜。"));
                var actions = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
                if (item.Enabled)
                {
                    if (selected)
                        actions.Children.Add(owner.ButtonFor("前往发现", "前往发现", () => owner.Navigate(
                            new(Section.Explore), "sources.discover"), "sources.discover"));
                    else actions.Children.Add(Command("设为当前来源", "sources.select." + key,
                        () => Change(new { op = "select", key }, key)));
                    if (item.Search || item.Ranking.Length != 0)
                        actions.Children.Add(Command("测试连接", "sources.probe." + key, () => Probe(item)));
                    Accounts(actions, item);
                }
                if (item.Logged)
                    actions.Children.Add(Command("退出登录", "sources.logout." + key,
                        () => Change(new { op = "logout", key }, key)));
                StackPanel? settings = null;
                if (state.External && item.Builtin.Length == 0)
                {
                    if (item.Url.Length != 0)
                        details.Children.Add(Text("更新地址 · " + item.Url, "CaptionTextBlockStyle"));
                    if (item.Enabled)
                    {
                        settings = new StackPanel { Spacing = 12 };
                        actions.Children.Add(Command("源设置", "sources.settings." + key,
                            () => EditSettings(key, settings)));
                    }
                    actions.Children.Add(Command("编辑脚本", "sources.edit." + key, () => EditScript(item)));
                }
                actions.Children.Add(Command("移除", "sources.remove." + key, async () =>
                {
                    if (await Confirm("移除 " + item.Name + "？", Text("将删除此来源、登录信息和读取权限。"), "移除"))
                        await Change(new { op = "remove", key }, key);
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
                var book = await shelf.Run<SourceBook>(new { op = "probe", key = item.Key }, token, item.Key);
                if (!token.IsCancellationRequested)
                    Report("已连接 " + item.Name + (book.Title.Length == 0 ? "" : " · " + book.Title), true);
            }
            catch (SourceFailure error) when (error.Code is "login_required" or "login_expired")
            {
                retryProbe = item.Key;
                throw;
            }
        }

        private void Discover(StackPanel body, ShelfState state)
        {
            body.Children.Add(owner.ActionButton("管理漫画源", Destinations[Section.Sources].Icon,
                () => owner.Navigate(new(Section.Sources), "sources.manage"), "sources.manage"));
            var item = state.Items.FirstOrDefault(s => s.Key == state.Selected) ?? state.Items.FirstOrDefault();
            if (item == null)
            {
                body.Children.Add(Text(new SourceFailure("no_source").Message));
                return;
            }
            var choices = new Grid { RowSpacing = 8, ColumnSpacing = 12 };
            choices.Children.Add(owner.Choice("sources.selector", "漫画源",
                state.Items.Select(s => $"{s.Name} · {s.AccountStatus}").ToArray(),
                Array.IndexOf(state.Items, item), index =>
                {
                    var target = state.Items[index];
                    if (target.Key != state.Selected)
                        Run(() => Choose(target), "sources.selector");
                }));
            string key = item.Key;
            var periods = item.Ranking.Select(p => p.Split('-', 2)).ToArray();
            int selected = Math.Max(0, Array.FindIndex(periods, p => p[0] == owner.periods.GetValueOrDefault(key)));
            var result = new StackPanel { Spacing = 8 };
            if (periods.Length != 0)
                choices.Children.Add(owner.Choice("sources.period", "榜单", periods.Select(p => p[^1]).ToArray(),
                    selected, index =>
                    {
                        owner.periods[key] = periods[index][0];
                        Rank(result, item);
                    }));
            Arrange(choices, 240, 2);
            body.Children.Add(choices);
            body.Children.Add(result);
            if (state.Selected != key && item.Enabled)
                result.Children.Add(Command("设为当前来源", "sources.choose", () => Choose(item)));
            else Rank(result, item);
        }

        private async Task Choose(SourceItem item)
        {
            if (!item.Enabled)
            {
                if (!await Confirm("启用 " + item.Name + "？", Text("将启用此来源并切换到它的排行榜。"), "启用"))
                {
                    await Redraw();
                    return;
                }
                await shelf.Run<ShelfState>(new { op = "enable", key = item.Key, value = true }, token, item.Key);
            }
            await Change(new { op = "select", key = item.Key }, item.Key);
        }

        private async void Rank(StackPanel result, SourceItem item)
        {
            ranking?.Cancel();
            using var scope = CancellationTokenSource.CreateLinkedTokenSource(token);
            ranking = scope;
            var active = scope.Token;
            string key = item.Key;
            result.Children.Clear();
            try
            {
                if (!item.Enabled) throw new SourceFailure("disabled");
                if (item.Ranking.Length == 0) throw new SourceFailure("no_ranking");
                if (!item.Granted) throw new SourceFailure("denied");
                var period = owner.periods.GetValueOrDefault(key);
                if (!item.Ranking.Any(p => p.Split('-', 2)[0] == period))
                    period = item.Ranking[0].Split('-', 2)[0];
                result.Children.Add(Identify(new ProgressBar { IsIndeterminate = true }, "sources.rank.loading", "正在读取排行榜"));
                var data = await shelf.Run<SourceRanking>(new { op = "rank", key, period }, active, key);
                active.ThrowIfCancellationRequested();
                result.Children.Clear();
                int number = 0;
                foreach (var book in data.Comics)
                    result.Children.Add(Text($"{++number:00}    {book.Title}", "BodyStrongTextBlockStyle"));
                if (number == 0) result.Children.Add(Text("这个榜单暂时没有漫画。"));
                result.Children.Add(owner.ActionButton("刷新", "\uE72C", () => Rank(result, item), "sources.refresh"));
            }
            catch (Exception error)
            {
                if (active.IsCancellationRequested) return;
                result.Children.Clear();
                var failure = error as SourceFailure ?? new SourceFailure("source_error");
                var message = Text(failure.Code == "no_ranking" && item.Search
                    ? "此来源没有排行榜，可以预览一部作品。" : failure.Message);
                AutomationProperties.SetLiveSetting(message, AutomationLiveSetting.Polite);
                result.Children.Add(message);
                if (failure.Code == "denied")
                    result.Children.Add(Command("允许排行榜读取此来源", "sources.allow",
                        () => Change(new { op = "grant", key, value = true }, key), true));
                else if (failure.Code == "disabled")
                    result.Children.Add(Command("启用并切换", "sources.enable", () => Choose(item)));
                else if (failure.Code == "no_ranking" && item.Search)
                {
                    result.Children.Add(Command(item.Builtin == "xkcd" ? "查看最新一期" : "预览一部作品",
                        "sources.preview", () => Probe(item)));
                    if (item.HasAccount && !item.Logged)
                    {
                        var signIn = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
                        Accounts(signIn, item);
                        Arrange(signIn, 152, 4);
                        result.Children.Add(signIn);
                    }
                }
                else if (failure.Code is "login_required" or "login_expired")
                {
                    var actions = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
                    Accounts(actions, item);
                    Arrange(actions, 152, 4);
                    result.Children.Add(actions);
                }
                else if (failure.Code is not ("no_source" or "no_ranking"))
                    result.Children.Add(owner.ActionButton("重试", "\uE72C", () => Rank(result, item), "sources.retry"));
            }
            finally { if (ReferenceEquals(ranking, scope)) ranking = null; }
        }
    }
}
