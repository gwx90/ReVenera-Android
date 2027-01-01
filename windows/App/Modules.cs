using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private static readonly string[] SourceNames = ["本地书库", "收藏", "阅读历史"];
    private int dailyBatch;
    private readonly Dictionary<string, string> carouselSelection = [];
    private static readonly int[] Limits = [1, 3, 6, 9];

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
        string kind = feed.Id == HomeFeed.Daily ? "每日推荐" : "阅读排行";
        string source = SourceNames[(int)feed.Source];
        page.Children.Add(Heading($"{kind} · {source}", true));
        void Configure()
        {
            Select(Section.Settings);
            if (controls.TryGetValue("source." + feed.Id, out var box))
                box.Loaded += (_, _) => { box.Focus(FocusState.Keyboard); box.StartBringIntoView(); };
        }
        if (!feed.Granted)
        {
            page.Children.Add(Text($"此模块尚未获准访问{source}。"));
            page.Children.Add(ActionButton("配置模块", "\uE713", Configure, "edit." + feed.Id));
            return;
        }
        var titles = library.Picks(feed.Id, DateOnly.FromDateTime(DateTime.Today), dailyBatch).ToArray();
        var actions = Row(ActionButton(feed.Id == HomeFeed.Daily ? "选择来源" : "配置排行",
            "\uE713", Configure, "edit." + feed.Id));
        if (feed.Id == HomeFeed.Daily && library.CanShuffle(feed))
        {
            actions.Children.Add(ActionButton("换一批", "\uE72C", () =>
            {
                dailyBatch++;
                carouselSelection.Remove(feed.Id);
                double position = scroll.VerticalOffset;
                Show(here);
                scroll.UpdateLayout();
                scroll.ChangeView(null, position, null, true);
                controls["shuffle"].Focus(FocusState.Keyboard);
            }, "shuffle"));
        }
        page.Children.Add(actions);
        if (titles.Length == 0)
        {
            page.Children.Add(Text(feed.UnreadOnly ? $"{source}暂时没有未读漫画。" : $"{source}暂时没有漫画。"));
            var section = feed.Source switch
            {
                LocalSource.Favorites => Section.Favorites, LocalSource.History => Section.History, _ => Section.Local
            };
            page.Children.Add(ActionButton("前往" + source, Destinations[section].Icon, () => Select(section), "go." + feed.Id));
            return;
        }
        var cards = titles.Select((book, index) => BookButton(book, prefix: feed.Id + ".",
            rank: feed.Id == HomeFeed.Daily ? 0 : index + 1, carousel: feed.View == FeedView.Carousel)).ToArray();
        if (feed.View == FeedView.Carousel)
        {
            Carousel(feed.Id, $"{kind} · {source}", titles, cards);
            return;
        }
        var picks = new Grid { RowSpacing = 12, ColumnSpacing = 12 };
        foreach (var card in cards) picks.Children.Add(card);
        Arrange(picks, 272, feed.View == FeedView.Grid ? 3 : 1);
        page.Children.Add(picks);
    }

    private void Carousel(string id, string title, string[] books, Button[] cards)
    {
        // Let the native FlipView handle horizontal swipe, arrow keys and mouse.
        // The current book is keyed by file name so reordering never changes it.
        var token = change.Token;
        int selected = Math.Max(0, Array.IndexOf(books, carouselSelection.GetValueOrDefault(id)));
        var view = Identify(new FlipView { Height = 216 }, "carousel." + id, title + "横向轮播");
        controls["carousel." + id] = view;
        double inset = cards.Length > 1 ? 36 : 4;
        foreach (var card in cards)
        {
            card.Margin = new Thickness(inset, 4, inset, 4);
            view.Items.Add(card);
        }
        view.SelectedIndex = selected;
        page.Children.Add(view);
        if (cards.Length == 1) return;
        var pager = Identify(new PipsPager
        {
            NumberOfPages = cards.Length, SelectedPageIndex = selected,
            HorizontalAlignment = HorizontalAlignment.Center
        }, "pager." + id, title + "选择漫画");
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
        page.Children.Add(pager);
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
        page.Children.Add(Heading("首页模块", true));
        page.Children.Add(Text("调整后选择保存。每份排行单独授权，更换来源后需要重新授权。关闭所有模块仍可打开书库和设置。"));
        var order = library.State.Layout?.OrderedIds.ToList() ?? Library.Modules.Select(slot => slot.Id).ToList();
        var hidden = library.State.Layout?.HiddenIds.ToHashSet() ?? [];
        var feeds = library.State.Feeds.ToDictionary(f => f.Id);
        var group = new StackPanel { Spacing = 16 };

        void Add(HomeFeed feed)
        {
            if (order.Count >= Library.MaxInstances) { Warn($"首页最多容纳 {Library.MaxInstances} 个模块。"); return; }
            feeds.Add(feed.Id, feed);
            order.Add(feed.Id);
            Refresh(feed.Id);
        }
        Button daily = null!;
        daily = ActionButton("每日推荐", "\uE710", () => Add(new(HomeFeed.Daily)), "add.daily");
        var rank = ActionButton("阅读排行", "\uE710", () => Add(HomeFeed.Ranking()), "add.rank");
        page.Children.Add(Row(daily, rank));

        void Refresh(string? focus = null)
        {
            daily.IsEnabled = !feeds.ContainsKey(HomeFeed.Daily);
            group.Children.Clear();
            int ranking = 0;
            foreach (var id in order)
            {
                string label = id switch
                {
                    "local.shortcuts" => "快捷入口", "local.recent" => "继续阅读",
                    HomeFeed.Daily => "每日推荐", _ => $"阅读排行 {++ranking}"
                };
                int index = order.IndexOf(id);
                var visible = Identify(new CheckBox { Content = label, IsChecked = !hidden.Contains(id) }, id, label);
                controls[id] = visible;
                visible.Click += (_, _) =>
                {
                    if (visible.IsChecked == true) hidden.Remove(id);
                    else hidden.Add(id);
                };
                void Move(int delta)
                {
                    order.RemoveAt(index);
                    order.Insert(index + delta, id);
                    Refresh(id);
                }
                var up = ButtonFor(Icon("\uE74A"), "上移" + label, () => Move(-1), "up." + id);
                up.IsEnabled = index > 0;
                ToolTipService.SetToolTip(up, "上移");
                var down = ButtonFor(Icon("\uE74B"), "下移" + label, () => Move(1), "down." + id);
                down.IsEnabled = index < order.Count - 1;
                ToolTipService.SetToolTip(down, "下移");
                var row = Row(visible, up, down);
                group.Children.Add(row);
                if (!feeds.TryGetValue(id, out var feed)) continue;
                var remove = ButtonFor(Icon("\uE74D"), "移除" + label, () =>
                {
                    order.Remove(id);
                    hidden.Remove(id);
                    feeds.Remove(id);
                    Refresh(order[Math.Min(index, order.Count - 1)]);
                }, "remove." + id);
                ToolTipService.SetToolTip(remove, "移除");
                row.Children.Add(remove);
                var grant = Identify(new ToggleSwitch
                {
                    Header = "允许此模块访问选定来源", OnContent = "已授权", OffContent = "未授权", IsOn = feed.Granted
                }, "grant." + id, "允许" + label + "访问选定来源");
                controls["grant." + id] = grant;
                grant.Toggled += (_, _) => feeds[id] = feeds[id] with { Granted = grant.IsOn };
                CheckBox? unread = null;
                if (id == HomeFeed.Daily)
                {
                    unread = Identify(new CheckBox
                    {
                        Content = "仅未读", IsChecked = feed.UnreadOnly, IsEnabled = feed.Source != LocalSource.History
                    }, "unread", "每日推荐仅显示未读漫画");
                    controls["unread"] = unread;
                    unread.Click += (_, _) => feeds[id] = feeds[id] with { UnreadOnly = unread.IsChecked == true };
                    group.Children.Add(unread);
                }
                var fields = new Grid { ColumnSpacing = 12, RowSpacing = 8 };
                fields.Children.Add(Choice("source." + id, "来源", SourceNames, (int)feed.Source, selected =>
                {
                    feeds[id] = feeds[id].From((LocalSource)selected);
                    grant.IsOn = feeds[id].Granted;
                    if (unread != null)
                    {
                        unread.IsEnabled = feeds[id].Source != LocalSource.History;
                        unread.IsChecked = feeds[id].UnreadOnly;
                    }
                }));
                fields.Children.Add(Choice("view." + id, "视图", ["网格", "列表", "横向轮播"], (int)feed.View,
                    selected => feeds[id] = feeds[id] with { View = (FeedView)selected }));
                fields.Children.Add(Choice("limit." + id, "显示数量", Limits.Select(n => n + " 本").ToArray(),
                    Array.IndexOf(Limits, feed.Limit), selected => feeds[id] = feeds[id] with { Limit = Limits[selected] }));
                fields.Children.Add(grant);
                Arrange(fields, 172, 4);
                group.Children.Add(fields);
            }
            if (focus != null) controls[focus].Focus(FocusState.Keyboard);
        }
        Refresh();
        page.Children.Add(group);
        var save = ActionButton("保存", "\uE74E", () =>
        {
            try
            {
                var previous = library.State.Feeds;
                library.Configure(new(1, order.ToArray(), hidden.ToArray()), feeds.Values.ToArray());
                foreach (var feed in previous)
                {
                    if (feeds.GetValueOrDefault(feed.Id) == feed) continue;
                    carouselSelection.Remove(feed.Id);
                    if (feed.Id == HomeFeed.Daily) dailyBatch = 0;
                }
                Select(Section.Home);
            }
            catch (Exception e) { Warn(e.Message); }
        }, "save", true);
        var reset = ActionButton("恢复默认", "\uE777", () =>
        {
            order = Library.Modules.Select(slot => slot.Id).ToList();
            hidden.Clear();
            feeds.Clear();
            Refresh();
        }, "reset");
        page.Children.Add(Row(save, reset, ButtonFor("取消", "取消更改", () => Show(here), "cancel")));
        page.Children.Add(Heading("外观", true));
        var theme = Choice("theme", "应用主题", ["跟随系统", "浅色", "深色"], (int)library.State.Theme, selected =>
        {
            try { library.SetTheme((ColorMode)selected); ApplyTheme(); }
            catch (Exception e) { Warn(e.Message); }
        });
        theme.IsEnabled = !library.ReadOnly;
        page.Children.Add(theme);
        page.Children.Add(Heading("漫画源与账号", true));
        page.Children.Add(Card("管理漫画源", Destinations[Section.Sources].Icon,
            () => Navigate(new(Section.Sources), "manage.sources"), "manage.sources"));
        page.Children.Add(Heading("收藏、追更与下载", true));
        foreach (var section in new[] { Section.Favorites, Section.Updates, Section.Downloads })
        {
            string id = "settings." + section;
            string title = section switch
            {
                Section.Favorites => "收藏文件夹和阅读后排序",
                Section.Updates => "追更与通知",
                _ => "下载队列与缓存"
            };
            page.Children.Add(Card(title, Destinations[section].Icon, () =>
            {
                if (section == Section.Favorites) remoteKey = null;
                Navigate(new(section), id);
            }, id));
        }
        page.Children.Add(Heading("本地书库", true));
        page.Children.Add(Text($"已导入 {library.Books.Length} 本漫画。漫画副本、收藏、历史和阅读位置保存在本机。"));
        page.Children.Add(Text("Ctrl+O 打开漫画     Ctrl+F 搜索     Alt+← 或 Esc 返回"));
    }
}
