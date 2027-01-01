using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;

namespace ReVenera;

internal sealed partial class ReaderWindow
{
    private SourcePane? onlinePane;
    private (double Offset, string? Focus)? restoreOnline;
    private bool OnlineSearch => here is { Section: Section.Search, Browse: not null, Online: null, Book: null };

    private readonly record struct SourceStamp(int Revision, string Version, bool Logged, bool Granted);

    private sealed class BrowseView
    {
        internal const string All = "*";
        internal string Source = "";
        internal string Draft = "";
        internal string Keyword = "";
        internal readonly Dictionary<string, (SourceStamp Revision, OnlineFeed Feed)> Feeds = [];
    }

    private sealed class Work(OnlineBook book)
    {
        internal OnlineBook Book => book;
        internal OnlineDetails? Detail;
        internal SourceStamp Revision;
        internal bool Reversed;
    }

    private void OpenSearch(string keyword, string source, string? focus)
    {
        SaveSearch(keyword);
        Navigate(new(Section.Search, Browse: new() { Keyword = keyword, Draft = keyword, Source = source }), focus);
    }

    private void SaveSearch(string keyword)
    {
        if (library.ReadOnly) return;
        try { library.RememberSearch(keyword); }
        catch (Exception) { Warn("无法保存搜索历史，请检查可用空间。"); }
    }

    private void RestoreOnline()
    {
        if (restoreOnline is not { } previous) return;
        if (previous.Focus != null && !controls.ContainsKey(previous.Focus)) return;
        restoreOnline = null;
        Restore(previous.Offset, previous.Focus);
    }

    private sealed partial class SourcePane
    {
        private ShelfState? sourceState;
        private BrowseView View => owner.here.Browse!;
        private readonly string suggestionsLane = Guid.NewGuid().ToString("N");
        private CancellationTokenSource? typing;
        private SourceStamp Revision(SourceItem item) =>
            new(owner.sourceRevision.GetValueOrDefault(item.Key), item.Version, item.Logged, item.Granted);

        private OnlineFeed Feed(SourceItem item)
        {
            var version = Revision(item);
            if (!View.Feeds.TryGetValue(item.Key, out var entry) || entry.Revision != version)
                View.Feeds[item.Key] = entry = (version, new(item.Key));
            return entry.Feed;
        }

        internal void Submit(string text)
        {
            if (token.IsCancellationRequested || !owner.OnlineSearch) return;
            string query = text.Trim();
            typing?.Cancel();
            View.Draft = View.Keyword = query;
            owner.SaveSearch(query);
            foreach (var (_, feed) in View.Feeds.Values) feed.Reset();
            owner.Show(owner.here);
        }

        internal async void Suggest(string draft)
        {
            if (token.IsCancellationRequested || !owner.OnlineSearch) return;
            typing?.Cancel();
            View.Draft = draft;
            if (draft.Length == 0 && View.Keyword.Length != 0) { Submit(""); return; }
            string keyword = draft.Trim();
            var item = sourceState?.Items.FirstOrDefault(i => i.Key == View.Source && i.Enabled);
            var info = item == null ? null : Feed(item).Info;
            var local = owner.library.State.Searches.Concat(info?.Tags ?? [])
                .Where(s => s.Contains(keyword, StringComparison.CurrentCultureIgnoreCase)).Distinct().Take(10).ToArray();
            owner.search.ItemsSource = local;
            if (keyword.Length == 0 || item == null || info?.Suggest != true) return;
            using var current = CancellationTokenSource.CreateLinkedTokenSource(token);
            typing = current;
            try
            {
                await Task.Delay(240, current.Token);
                var hints = await shelf.Browse<Suggestions>(
                    new { op = "suggest", key = item.Key, keyword, lane = suggestionsLane }, current.Token);
                if (!current.IsCancellationRequested && View.Draft == draft)
                    owner.search.ItemsSource = hints.Tags.Concat(local).Distinct().Take(12).ToArray();
            }
            catch (Exception) { } // Offline suggestions must not block explicit searches.
            finally { if (typing == current) typing = null; }
        }

        private void Browse(StackPanel body, ShelfState state, CancellationToken active)
        {
            sourceState = state;
            bool search = owner.OnlineSearch;
            SourceItem[] items = search ? state.Items.Where(i => i.Enabled && i.Search).ToArray() : state.Items;
            var top = new Grid { RowSpacing = 8, ColumnSpacing = 12 };
            body.Children.Add(top);
            bool aggregate = search && items.Length > 1;
            if (items.Length != 0)
            {
                if (!search || View.Source == "")
                    View.Source = items.FirstOrDefault(i => i.Key == state.Selected)?.Key ?? items[0].Key;
                if (View.Source == BrowseView.All && !aggregate) View.Source = items[0].Key;
                string[] labels = items.Select(i => $"{i.Name} · {i.AccountStatus}").ToArray();
                if (aggregate) labels = [.. labels, $"全部可搜索来源（{items.Length}）"];
                int selected = View.Source == BrowseView.All ? items.Length : Array.FindIndex(items, i => i.Key == View.Source);
                top.Children.Add(owner.Choice("sources.selector", "漫画源", labels, selected, index =>
                {
                    if (active.IsCancellationRequested || index == selected) return;
                    if (!search) Run(() => Choose(items[index]), "sources.selector");
                    else
                    {
                        View.Source = index == items.Length ? BrowseView.All : items[index].Key;
                        owner.Show(owner.here);
                        owner.Restore(0, "sources.selector");
                    }
                }));
            }
            var manage = owner.ActionButton("管理漫画源", Destinations[Section.Sources].Icon,
                () => owner.Navigate(new(Section.Sources), "sources.manage"), "sources.manage");
            manage.VerticalAlignment = VerticalAlignment.Bottom;
            top.Children.Add(manage);
            if (!search && items.Any(i => i.Enabled && i.Search))
            {
                var find = owner.ActionButton("在线搜索", Destinations[Section.Search].Icon,
                    () => owner.OpenSearch("", items.FirstOrDefault(i => i.Key == View.Source && i.Search)?.Key ?? "",
                        "sources.search"), "sources.search");
                find.VerticalAlignment = VerticalAlignment.Bottom;
                top.Children.Add(find);
            }
            Arrange(top, 212, 3);
            if (search)
            {
                body.Children.Add(owner.ActionButton("搜索", "\uE721", () => Submit(owner.search.Text), "online.submit", true));
                if (View.Keyword.Length == 0)
                {
                    SearchHistory(body);
                    if (owner.restoreOnline == null && View.Draft.Length == 0)
                        owner.search.Focus(FocusState.Programmatic);
                }
                else body.Children.Add(Heading("搜索结果 · " + View.Keyword, true));
            }
            var selectedItems = items.Where(i => i.Key == View.Source || View.Source == BrowseView.All).ToArray();
            if (selectedItems.Length == 0)
                body.Children.Add(Text(search ? "请选择支持搜索的已启用来源。" : new SourceFailure("no_source").Message));
            foreach (var item in selectedItems)
            {
                if (selectedItems.Length > 1) body.Children.Add(Heading(item.Name, true));
                if (!item.Enabled)
                {
                    Failure(body, item, new SourceFailure("disabled"), null);
                    continue;
                }
                FeedSection(body, item, active);
            }
            owner.RestoreOnline();
        }

        private void SearchHistory(StackPanel panel)
        {
            if (owner.library.State.Searches.Length == 0) return;
            panel.Children.Add(Heading("搜索历史", true));
            var history = new Grid { RowSpacing = 8, ColumnSpacing = 8 };
            int index = 0;
            foreach (var word in owner.library.State.Searches)
                history.Children.Add(owner.ButtonFor(Text(word), "搜索 " + word, () => Submit(word), "online.history." + index++));
            Arrange(history, 168, 5);
            panel.Children.Add(history);
            if (!owner.library.ReadOnly)
                panel.Children.Add(owner.ButtonFor("清空搜索历史", "清空搜索历史", () =>
                {
                    try { owner.library.ClearSearches(); owner.Show(owner.here); }
                    catch (Exception) { owner.Warn("无法清空搜索历史。"); }
                }, "online.history.clear"));
        }

        private void Failure(StackPanel area, SourceItem item, Exception error, Action? retry)
        {
            if (token.IsCancellationRequested) return;
            string key = item.Key;
            var failure = error as SourceFailure ?? new SourceFailure("source_error");
            bool preview = failure.Code == "no_ranking" && item.Search;
            var message = Text(preview ? "此来源没有排行榜，可以预览一部作品。" : failure.Message);
            AutomationProperties.SetLiveSetting(message, AutomationLiveSetting.Polite);
            area.Children.Add(message);
            if (failure.Code == "denied" && item.Ranking.Length > 0 && !item.Granted)
                area.Children.Add(Command("允许排行榜读取此来源", "sources.allow",
                    () => Change(new { op = "grant", key, value = true }, key), true));
            else if (failure.Code == "disabled")
                area.Children.Add(Command("启用并切换", "sources.enable", () => Choose(item)));
            else if (preview)
                area.Children.Add(Command(item.Builtin == "xkcd" ? "查看最新一期" : "预览一部作品",
                    "sources.preview", () => Probe(item)));
            if (failure.Code is "login_required" or "login_expired" || (preview && !item.Logged))
            {
                var actions = new Grid { ColumnSpacing = 8, RowSpacing = 8 };
                Accounts(actions, item);
                if (actions.Children.Count > 0) { Arrange(actions, 152, 4); area.Children.Add(actions); }
            }
            else if (retry != null && failure.Code is not ("no_source" or "disabled" or "no_ranking" or "denied"))
                area.Children.Add(owner.ActionButton("重试", "\uE72C", retry, "online.retry." + key));
        }
    }
}
