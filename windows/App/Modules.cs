using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private static string[] SourceNames => [L("本地书库", "Local library"), L("收藏", "Favorites"), L("阅读历史", "History")];
    private int dailyBatch;
    private HomeRotation? onlineRotation;
    private readonly Dictionary<string, string> carouselSelection = [];
    private DateOnly dailyDate;
    private DateOnly HomeDate()
    {
        var today = DateOnly.FromDateTime(DateTime.Today);
        if (today != dailyDate)
        {
            dailyDate = today;
            dailyBatch = 0;
            onlineRotation = null;
            carouselSelection.Remove(HomeFeed.Daily);
        }
        return today;
    }

    private ComboBox Choice(string id, string label, string[] choices, int selected, Action<int> changed)
    {
        var box = Identify(new ComboBox { ItemsSource = choices, SelectedIndex = selected, Header = label,
                                        HorizontalAlignment = HorizontalAlignment.Stretch }, id, label);
        box.SelectionChanged += (_, _) =>
        {
            if (box.SelectedIndex >= 0) changed(box.SelectedIndex);
        };
        controls[id] = box;
        return box;
    }

    private void Feed(HomeFeed feed)
    {
        string kind = feed.Id == HomeFeed.Daily ? L("每日推荐", "Daily picks") : L("阅读排行", "Most read");
        string source = feed.Online == null ? SourceNames[(int)feed.Source] : HomeLabel(feed.Online);
        var token = change.Token;
        var date = HomeDate();
        page.Children.Add(Heading($"{kind} · {source}", true));
        void Configure()
        {
            Select(Section.Settings);
            if (controls.TryGetValue("source." + feed.Id, out var box))
                box.Loaded += (_, _) => { box.Focus(FocusState.Keyboard); box.StartBringIntoView(); };
        }
        if (!library.Permits(feed, "read"))
        {
            page.Children.Add(Text(L($"此模块尚未获准访问{source}。", $"This module needs permission to access {source}.")));
            page.Children.Add(ActionButton(L("配置模块", "Configure module"), "\uE713", Configure, "edit." + feed.Id));
            return;
        }
        if (feed.Online != null)
        {
            var area = new StackPanel { Spacing = 12 };
            page.Children.Add(ActionButton(L("配置模块", "Configure module"), "\uE713", Configure, "edit." + feed.Id));
            page.Children.Add(area);
            new SourcePane(this, token, true).HomeSection(area, feed, date);
            return;
        }
        var picks = library.LocalPicks(feed, date, dailyBatch);
        var titles = picks.Books;
        var actions = Row(ActionButton(feed.Id == HomeFeed.Daily ? L("选择来源", "Choose source") : L("配置排行", "Configure ranking"),
            "\uE713", Configure, "edit." + feed.Id));
        if (picks.CanShuffle)
        {
            actions.Children.Add(ActionButton(L("换一批", "Shuffle"), "\uE72C", () =>
            {
                if (token.IsCancellationRequested || !library.Permits(feed, "refresh")) return;
                dailyBatch = dailyBatch == int.MaxValue ? 0 : dailyBatch + 1;
                carouselSelection.Remove(feed.Id);
                double position = scroll.VerticalOffset;
                Show(here);
                scroll.UpdateLayout();
                scroll.ChangeView(null, position, null, true);
                controls.GetValueOrDefault("shuffle")?.Focus(FocusState.Keyboard);
            }, "shuffle"));
        }
        page.Children.Add(actions);
        if (titles.Length == 0)
        {
            page.Children.Add(Text(feed.UnreadOnly ? L($"{source}暂时没有未读漫画。", $"No unread comics in {source}.") : L($"{source}暂时没有漫画。", $"No comics in {source}.")));
            var section = feed.Source switch
            {
                LocalSource.Favorites => Section.Favorites, LocalSource.History => Section.History, _ => Section.Local
            };
            page.Children.Add(ActionButton(L("前往", "Go to ") + source, Destinations[section].Icon, () => Select(section), "go." + feed.Id));
            return;
        }
        var cards = titles.Select((book, index) => BookButton(book, prefix: feed.Id + ".",
            rank: feed.Id == HomeFeed.Daily ? 0 : index + 1, carousel: feed.View == FeedView.Carousel, feed: feed)).ToArray();
        if (feed.View == FeedView.Carousel)
        {
            Carousel(page, feed.Id, $"{kind} · {source}", titles, cards);
            return;
        }
        var grid = new Grid { RowSpacing = 12, ColumnSpacing = 12 };
        foreach (var card in cards) grid.Children.Add(card);
        Arrange(grid, 272, feed.View == FeedView.Grid ? 3 : 1);
        page.Children.Add(grid);
    }

    private void Carousel(StackPanel area, string id, string title, string[] books, Button[] cards)
    {
        // Let the native FlipView handle horizontal swipe, arrow keys and mouse.
        // Keep the file name or source-qualified book identity across reorders.
        var token = change.Token;
        int selected = Math.Max(0, Array.IndexOf(books, carouselSelection.GetValueOrDefault(id)));
        var view = Identify(new FlipView { Height = 216 }, "carousel." + id, title + L("横向轮播", "Carousel"));
        controls["carousel." + id] = view;
        double inset = cards.Length > 1 ? 36 : 4;
        foreach (var card in cards)
        {
            card.Margin = new Thickness(inset, 4, inset, 4);
            view.Items.Add(card);
        }
        view.SelectedIndex = selected;
        area.Children.Add(view);
        if (cards.Length == 1) return;
        var pager = Identify(new PipsPager
        {
            NumberOfPages = cards.Length, SelectedPageIndex = selected,
            HorizontalAlignment = HorizontalAlignment.Center
        }, "pager." + id, title + L("选择漫画", "Choose a comic"));
        controls["pager." + id] = pager;
        view.SelectionChanged += (_, _) =>
        {
            int index = view.SelectedIndex;
            if (token.IsCancellationRequested || index < 0 || index >= books.Length) return;
            carouselSelection[id] = books[index];
            if (pager.SelectedPageIndex != index) pager.SelectedPageIndex = index;
        };
        pager.SelectedIndexChanged += (_, _) =>
        {
            int index = pager.SelectedPageIndex;
            if (!token.IsCancellationRequested && index >= 0 && index < books.Length && view.SelectedIndex != index)
                view.SelectedIndex = index;
        };
        area.Children.Add(pager);
    }

    private void Settings()
    {
        var entries = new Grid { ColumnSpacing = 12, RowSpacing = 8 };
        entries.Children.Add(Card(L("应用、阅读与隐私", "App, reading and privacy"), "\uE713",
            () => Navigate(new(Section.Settings, SettingsPage: "preferences"), "settings.preferences"), "settings.preferences"));
        entries.Children.Add(Card(L("备份与同步", "Backup and sync"), "\uE895",
            () => Navigate(new(Section.Settings, SettingsPage: "backup"), "settings.backup"), "settings.backup"));
        Arrange(entries, 288, 2);
        page.Children.Add(entries);
        page.Children.Add(Heading(L("首页模块", "Home modules"), true));
        page.Children.Add(Text(L("调整后选择保存。每份排行单独授权，更换来源后需要重新授权。关闭所有模块仍可打开书库和设置。", "Save to apply changes. Grant access separately for each ranking and after changing its source. You can access Library and Settings even with all modules hidden.")));
        var draft = library.State.Layout ?? Layout.Default(Library.Modules);
        var feeds = library.State.Feeds.ToDictionary(f => f.Id);
        var group = new StackPanel { Spacing = 16 };

        void Add(HomeFeed feed, string? copyOf = null)
        {
            var edited = copyOf == null ? draft.Edit(LayoutChange.Add, feed.Id, feeds.Keys)
                : draft.Edit(LayoutChange.Copy, copyOf, feeds.Keys, feed.Id);
            if (edited.OrderedIds.Length == draft.OrderedIds.Length) return;
            draft = edited;
            feeds.Add(feed.Id, feed);
            Refresh(feed.Id);
        }
        Button daily = null!, rank = null!;
        daily = ActionButton(L("每日推荐", "Daily picks"), "\uE710", () => Add(HomeFeed.Recommendations()), "add.daily");
        rank = ActionButton(L("阅读排行", "Most read"), "\uE710", () => Add(HomeFeed.Ranking()), "add.rank");
        page.Children.Add(Row(daily, rank));

        void Refresh(string? focus = null)
        {
            daily.IsEnabled = !library.ReadOnly && draft.CanAdd(HomeFeed.Daily);
            rank.IsEnabled = !library.ReadOnly && draft.CanAdd("", repeatable: true);
            group.Children.Clear();
            var order = draft.OrderedIds;
            int ranking = 0;
            foreach (var id in order)
            {
                string label = id switch
                {
                    "local.shortcuts" => L("快捷入口", "Shortcuts"), "local.recent" => L("继续阅读", "Continue reading"),
                    HomeFeed.Daily => L("每日推荐", "Daily picks"), _ => L("阅读排行 ", "Most read ") + ++ranking
                };
                int index = Array.IndexOf(order, id);
                var visible = Identify(new CheckBox { Content = label, IsChecked = !draft.HiddenIds.Contains(id), IsEnabled = !library.ReadOnly }, id, label);
                controls[id] = visible;
                visible.Click += (_, _) =>
                {
                    draft = draft.Edit(visible.IsChecked == true ? LayoutChange.Show : LayoutChange.Hide, id, feeds.Keys);
                    Refresh(id);
                };
                void Move(int delta)
                {
                    draft = draft.Edit(LayoutChange.Move, id, feeds.Keys, order[index + delta]);
                    Refresh(id);
                }
                var up = ButtonFor(Icon("\uE74A"), L("上移", "Move up") + label, () => Move(-1), "up." + id);
                up.IsEnabled = !library.ReadOnly && index > 0;
                ToolTipService.SetToolTip(up, L("上移", "Move up"));
                var down = ButtonFor(Icon("\uE74B"), L("下移", "Move down") + label, () => Move(1), "down." + id);
                down.IsEnabled = !library.ReadOnly && index < order.Length - 1;
                ToolTipService.SetToolTip(down, L("下移", "Move down"));
                var row = Row(visible, up, down);
                group.Children.Add(row);
                if (!feeds.TryGetValue(id, out var feed)) continue;
                var remove = ButtonFor(Icon("\uE74D"), L("移除", "Remove") + label, () =>
                {
                    draft = draft.Edit(LayoutChange.Remove, id, feeds.Keys);
                    if (draft.OrderedIds.Contains(id)) return;
                    feeds.Remove(id);
                    Refresh(draft.OrderedIds[Math.Min(index, draft.OrderedIds.Length - 1)]);
                }, "remove." + id);
                ToolTipService.SetToolTip(remove, L("移除", "Remove"));
                row.Children.Add(remove);
                if (id != HomeFeed.Daily)
                {
                    var copy = ButtonFor(Icon("\uE8C8"), L("复制", "Duplicate ") + label,
                        () => Add(feeds[id].WithGrant(false) with { Id = HomeFeed.Ranking().Id }, id), "copy." + id);
                    copy.IsEnabled = rank.IsEnabled && visible.IsChecked == true;
                    ToolTipService.SetToolTip(copy, L("复制排行，需单独授权", "Duplicate ranking with access turned off"));
                    row.Children.Add(copy);
                }
                var online = ActionButton(feed.IsRanking ? L("选择漫画源和排行", "Choose source and ranking")
                    : L("选择漫画源和栏目", "Choose source and feed"), "\uE774", async () =>
                    {
                        var current = feeds[id];
                        if (await ChooseHomeSource(current) is not { } origin || !feeds.TryGetValue(id, out current)) return;
                        feeds[id] = current.From(origin);
                        Refresh("grant." + id);
                        controls["grant." + id].StartBringIntoView();
                    }, "online." + id);
                online.IsEnabled = !library.ReadOnly;
                group.Children.Add(online);
                if (feed.Online != null)
                    group.Children.Add(Text(feed.IsRanking
                        ? L("另需在漫画源设置中允许排行榜读取此来源。", "Also allow rankings to access this source under Sources.")
                        : L("在线推荐会排除已读、已下载和已屏蔽的漫画。", "Online picks exclude read, downloaded and blocked comics.")));
                if (feed.Online is { UsesDailyPlan: true } origin)
                {
                    group.Children.Add(Text(L("选中的漫画源 · ", "Selected sources · ") +
                        string.Join(", ", origin.Bindings.Select(binding => binding.Key))));
                    if (origin.Tags is { Length: > 0 } tags)
                        group.Children.Add(Text(L("标签 · ", "Tags · ") + string.Join(", ", tags)));
                }
                var grant = Identify(new ToggleSwitch
                {
                    Header = L("允许此模块访问选定来源", "Allow this module to access selected sources"), OnContent = L("已授权", "Allowed"), OffContent = L("未授权", "Blocked"), IsOn = feed.Allowed
                }, "grant." + id, L("允许", "Allow ") + label + L("访问选定来源", " to access selected source"));
                controls["grant." + id] = grant;
                grant.Toggled += (_, _) => feeds[id] = feeds[id].WithGrant(grant.IsOn);
                CheckBox? unread = null;
                if (id == HomeFeed.Daily && feed.Online == null)
                {
                    unread = Identify(new CheckBox
                    {
                        Content = L("仅未读", "Unread only"), IsChecked = feed.UnreadOnly, IsEnabled = feed.Source != LocalSource.History
                    }, "unread", L("每日推荐仅显示未读漫画", "Show unread comics only in Daily picks"));
                    controls["unread"] = unread;
                    unread.Click += (_, _) => feeds[id] = feeds[id] with { UnreadOnly = unread.IsChecked == true };
                    group.Children.Add(unread);
                }
                var fields = new Grid { ColumnSpacing = 12, RowSpacing = 8 };
                string[] names = feed.Online == null ? SourceNames : [.. SourceNames, HomeLabel(feed.Online)];
                fields.Children.Add(Choice("source." + id, L("来源", "Source"), names,
                    feed.Online == null ? (int)feed.Source : names.Length - 1, selected =>
                {
                    if (selected >= SourceNames.Length) return;
                    feeds[id] = feeds[id].From((LocalSource)selected);
                    if (feed.Online != null) { Refresh("source." + id); return; }
                    grant.IsOn = feeds[id].Allowed;
                    if (unread != null)
                    {
                        unread.IsEnabled = feeds[id].Source != LocalSource.History;
                        unread.IsChecked = feeds[id].UnreadOnly;
                    }
                }));
                fields.Children.Add(Choice("view." + id, L("视图", "Layout"), [L("网格", "Grid"), L("列表", "List"), L("横向轮播", "Carousel")], (int)feed.View,
                    selected => feeds[id] = feeds[id] with { View = (FeedView)selected }));
                fields.Children.Add(Choice("limit." + id, L("显示数量", "Items to show"), HomeFeed.Limits.Select(n => n + L(" 本", " items")).ToArray(),
                    Array.IndexOf(HomeFeed.Limits, feed.Limit), selected => feeds[id] = feeds[id] with { Limit = HomeFeed.Limits[selected] }));
                fields.Children.Add(grant);
                Arrange(fields, 172, 4);
                group.Children.Add(fields);
            }
            if (focus != null) controls[focus].Focus(FocusState.Keyboard);
        }
        Refresh();
        page.Children.Add(group);
        var save = ActionButton(L("保存", "Save"), "\uE74E", () =>
        {
            try
            {
                var previous = library.State.Feeds;
                library.Configure(draft, feeds.Values.ToArray());
                foreach (var feed in previous)
                {
                    if (feeds.GetValueOrDefault(feed.Id) == feed) continue;
                    carouselSelection.Remove(feed.Id);
                    if (feed.Id == HomeFeed.Daily)
                    {
                        dailyBatch = 0;
                        onlineRotation = null;
                    }
                }
                Select(Section.Home);
            }
            catch (Exception e) { Warn(e.Message); }
        }, "save", true);
        var reset = ActionButton(L("恢复默认", "Reset"), "\uE777", () =>
        {
            draft = Layout.Default(Library.Modules);
            feeds.Clear();
            Refresh();
        }, "reset");
        save.IsEnabled = reset.IsEnabled = !library.ReadOnly;
        page.Children.Add(Row(save, reset, ButtonFor(L("取消", "Cancel"), L("取消更改", "Discard changes"), () => Show(here), "cancel")));
        page.Children.Add(Heading(L("外观", "Appearance"), true));
        var theme = Choice("theme", L("应用主题", "App theme"), [L("跟随系统", "System"), L("浅色", "Light"), L("深色", "Dark")], (int)library.State.Theme, selected =>
        {
            try { library.SetTheme((ColorMode)selected); ApplyTheme(); }
            catch (Exception e) { Warn(e.Message); }
        });
        theme.IsEnabled = !library.ReadOnly;
        page.Children.Add(theme);
        page.Children.Add(Heading(L("漫画源与账号", "Sources and accounts"), true));
        page.Children.Add(Card(L("管理漫画源", "Manage sources"), Destinations[Section.Sources].Icon,
            () => Navigate(new(Section.Sources), "manage.sources"), "manage.sources"));
        page.Children.Add(Heading(L("收藏、追更与下载", "Favorites, updates and downloads"), true));
        foreach (var section in new[] { Section.Favorites, Section.Updates, Section.Downloads })
        {
            string id = "settings." + section;
            string title = section switch
            {
                Section.Favorites => L("收藏文件夹和阅读后排序", "Favorites folders and sorting"),
                Section.Updates => L("追更与通知", "Updates and notifications"),
                _ => L("下载队列与缓存", "Downloads and cache")
            };
            page.Children.Add(Card(title, Destinations[section].Icon, () =>
            {
                if (section == Section.Favorites) remoteKey = null;
                Navigate(new(section), id);
            }, id));
        }
        page.Children.Add(Heading(L("本地书库", "Local library"), true));
        page.Children.Add(Text(L($"已导入 {library.Books.Length} 本漫画。漫画副本、收藏、历史和阅读位置保存在本机。", $"Imported {library.Books.Length} comics. The library, favorites, history and reading positions are stored on this device.")));
        page.Children.Add(Text(L("Ctrl+O 打开漫画     Ctrl+F 搜索     Alt+← 或 Esc 返回", "Ctrl+O Open     Ctrl+F Search     Alt+← or Esc Back")));
    }
}
